package com.securevault.app.data

import android.content.Context
import android.util.AtomicFile
import com.securevault.app.crypto.CryptoManager
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.io.File
import java.io.OutputStream
import java.security.GeneralSecurityException
import java.security.MessageDigest
import java.util.UUID

/** What the list screen shows. The password itself is NOT here – it stays encrypted. */
data class VaultEntry(
    val id: String,
    val site: String,
    val username: String,
    val description: String,
    val updatedAt: Long,
)

/** How an entry is stored on disk: every field is AES-256-GCM encrypted (Base64). */
private data class EncryptedRecord(
    val id: String,
    val site: String,
    val username: String,
    val description: String,
    val password: String,
    val updatedAt: Long,
    /** Deleted entries are kept as empty markers so the deletion also syncs to other devices. */
    val deleted: Boolean = false,
)

/** A password being shared with another person (plain text, only kept in memory). */
data class ShareItem(val site: String, val username: String, val password: String, val description: String)

/** Result of merging entries received from another device. */
data class SyncStats(val added: Int, val updated: Int, val deleted: Int)

private class VaultHeader(
    val salt: ByteArray,
    val iterations: Int,
    /** The random vault key, encrypted with the key derived from the master password. */
    val wrappedKey: ByteArray,
)

/**
 * Stores the vault in a single file in the app's private storage.
 *
 * Design (envelope encryption):
 *   master password --PBKDF2--> password key --unwraps--> random 256-bit vault key
 *   vault key --AES-256-GCM--> every field of every entry
 *
 * The vault key only lives in memory while the app is unlocked and is wiped on lock.
 * Changing the master password only re-wraps the vault key; entries are untouched.
 */
class VaultRepository(context: Context) {

    // Multi-user: each user has their own vault file in users/, named by a hash of the user ID
    // and encrypted with that user's own master password.
    private val usersDir = File(context.filesDir, "users")
    private var file: AtomicFile? = null

    /** The signed-in user's ID (normalized), or null when locked. */
    var currentUser: String? = null
        private set

    private var vaultKey: ByteArray? = null
    private var header: VaultHeader? = null
    private var records: MutableList<EncryptedRecord> = mutableListOf()

    private val _entries = MutableStateFlow<List<VaultEntry>>(emptyList())
    val entries: StateFlow<List<VaultEntry>> = _entries.asStateFlow()

    val isUnlocked: Boolean get() = vaultKey != null

    fun anyUserExists(): Boolean = usersDir.listFiles { f -> f.name.endsWith(".json") }?.isNotEmpty() == true

    fun userExists(userId: String): Boolean = fileFor(userId).exists()

    private fun fileFor(userId: String) = File(usersDir, "${userKey(userId)}.json")

    private fun requireFile(): AtomicFile = file ?: throw IllegalStateException("Not signed in")

    @Synchronized
    fun create(userId: String, masterPassword: CharArray) {
        val target = fileFor(userId)
        require(!target.exists()) { "This user ID is already taken on this device" }
        usersDir.mkdirs()
        file = AtomicFile(target)
        currentUser = normalizeUser(userId)
        val salt = CryptoManager.randomBytes(CryptoManager.SALT_BYTES)
        val iterations = CryptoManager.DEFAULT_ITERATIONS
        val newKey = CryptoManager.randomBytes(CryptoManager.KEY_BYTES)
        val passwordKey = CryptoManager.deriveKey(masterPassword, salt, iterations)
        masterPassword.fill('\u0000')
        val wrapped = try {
            CryptoManager.encrypt(passwordKey, newKey)
        } finally {
            passwordKey.fill(0)
        }
        header = VaultHeader(salt, iterations, wrapped)
        records = mutableListOf()
        vaultKey = newKey
        persist()
        publish()
    }

    /** Returns false if the user ID doesn't exist or the master password is wrong. */
    @Synchronized
    fun unlock(userId: String, masterPassword: CharArray): Boolean {
        val target = fileFor(userId)
        if (!target.exists()) {
            // Same delay as a real attempt, so user IDs can't be discovered by timing.
            CryptoManager.deriveKey(masterPassword, ByteArray(CryptoManager.SALT_BYTES), CryptoManager.DEFAULT_ITERATIONS)
            masterPassword.fill('\u0000')
            return false
        }
        val candidate = AtomicFile(target)
        val json = parse(candidate.readFully())
        val h = readHeader(json)
        val key = unwrap(h, masterPassword) ?: return false
        records = readRecords(json)
        header = h
        vaultKey = key
        file = candidate
        currentUser = normalizeUser(userId)
        publish()
        return true
    }

    /** Permanently deletes the signed-in user's vault from this device. */
    @Synchronized
    fun deleteCurrentAccount() {
        val f = requireFile()
        lock()
        f.delete()
    }

    /** Checks the master password again (used before showing a password). */
    @Synchronized
    fun verify(masterPassword: CharArray): Boolean {
        val h = header ?: return false
        val key = unwrap(h, masterPassword) ?: return false
        key.fill(0)
        return true
    }

    @Synchronized
    fun lock() {
        vaultKey?.fill(0)
        vaultKey = null
        header = null
        records = mutableListOf()
        file = null
        currentUser = null
        _entries.value = emptyList()
    }

    /** Decrypts a single password. Only called after [verify] succeeded. */
    @Synchronized
    fun revealPassword(id: String): String {
        val key = requireKey()
        val record = records.first { it.id == id && !it.deleted }
        return CryptoManager.decryptString(key, record.password)
    }

    /**
     * Adds a new entry (id == null) or updates an existing one.
     * For an update, a null/empty [password] keeps the existing encrypted password.
     */
    @Synchronized
    fun upsert(id: String?, site: String, username: String, password: String?, description: String) {
        val key = requireKey()
        val existingIndex = if (id == null) -1 else records.indexOfFirst { it.id == id }
        val existing = records.getOrNull(existingIndex)
        val encryptedPassword = when {
            !password.isNullOrEmpty() -> CryptoManager.encryptString(key, password)
            existing != null -> existing.password
            else -> throw IllegalArgumentException("Password is required")
        }
        val record = EncryptedRecord(
            id = existing?.id ?: UUID.randomUUID().toString(),
            site = CryptoManager.encryptString(key, site),
            username = CryptoManager.encryptString(key, username),
            description = CryptoManager.encryptString(key, description),
            password = encryptedPassword,
            updatedAt = System.currentTimeMillis(),
        )
        if (existingIndex >= 0) records[existingIndex] = record else records.add(record)
        persist()
        publish()
    }

    @Synchronized
    fun delete(id: String) {
        val key = requireKey()
        val index = records.indexOfFirst { it.id == id }
        if (index >= 0) records[index] = tombstone(key, id, System.currentTimeMillis())
        persist()
        publish()
    }

    // ---------------------------------------------------------------- sync

    /** All records decrypted (incl. deleted markers). Only ever sent inside the encrypted sync channel. */
    @Synchronized
    fun exportPlain(): JSONArray {
        val key = requireKey()
        return JSONArray().apply {
            records.forEach { r ->
                put(
                    JSONObject()
                        .put("id", r.id)
                        .put("site", CryptoManager.decryptString(key, r.site))
                        .put("username", CryptoManager.decryptString(key, r.username))
                        .put("description", CryptoManager.decryptString(key, r.description))
                        .put("password", CryptoManager.decryptString(key, r.password))
                        .put("updatedAt", r.updatedAt)
                        .put("deleted", r.deleted)
                )
            }
        }
    }

    /** Merges records from another device. For each entry the most recent edit wins. */
    @Synchronized
    fun mergePlain(incoming: JSONArray): SyncStats {
        val key = requireKey()
        var added = 0
        var updated = 0
        var deleted = 0
        for (i in 0 until incoming.length()) {
            val p = incoming.getJSONObject(i)
            val id = p.getString("id")
            val ts = p.optLong("updatedAt")
            val isDeleted = p.optBoolean("deleted", false)
            val index = records.indexOfFirst { it.id == id }
            val old = records.getOrNull(index)
            if (old != null && ts <= old.updatedAt) continue
            val record = if (isDeleted) tombstone(key, id, ts) else EncryptedRecord(
                id = id,
                site = CryptoManager.encryptString(key, p.getString("site")),
                username = CryptoManager.encryptString(key, p.getString("username")),
                description = CryptoManager.encryptString(key, p.getString("description")),
                password = CryptoManager.encryptString(key, p.getString("password")),
                updatedAt = ts,
            )
            if (old == null) {
                records.add(record)
                if (!isDeleted) added++
            } else {
                records[index] = record
                when {
                    isDeleted && !old.deleted -> deleted++
                    !isDeleted && old.deleted -> added++
                    !isDeleted -> updated++
                }
            }
        }
        persist()
        publish()
        return SyncStats(added, updated, deleted)
    }

    // ---------------------------------------------------------------- sharing with another person

    /** Plain copies of the chosen entries, to send to another user. */
    @Synchronized
    fun exportItems(ids: Set<String>): List<ShareItem> {
        val key = requireKey()
        return records.filter { it.id in ids && !it.deleted }.map {
            ShareItem(
                site = CryptoManager.decryptString(key, it.site),
                username = CryptoManager.decryptString(key, it.username),
                password = CryptoManager.decryptString(key, it.password),
                description = CryptoManager.decryptString(key, it.description),
            )
        }
    }

    /** Saves received entries as new, independent entries. Exact duplicates are skipped. */
    @Synchronized
    fun importItems(items: List<ShareItem>, sharedBy: String): Int {
        val key = requireKey()
        val existing = records.filter { !it.deleted }.map {
            Triple(
                CryptoManager.decryptString(key, it.site).lowercase(),
                CryptoManager.decryptString(key, it.username),
                CryptoManager.decryptString(key, it.password),
            )
        }.toMutableSet()
        var added = 0
        for (item in items) {
            val signature = Triple(item.site.lowercase(), item.username, item.password)
            if (item.site.isBlank() || item.password.isEmpty() || signature in existing) continue
            val note = "shared by $sharedBy"
            val description = if (item.description.isBlank()) note.replaceFirstChar { it.uppercase() }
            else "${item.description.trim()} ($note)"
            records.add(
                EncryptedRecord(
                    id = UUID.randomUUID().toString(),
                    site = CryptoManager.encryptString(key, item.site),
                    username = CryptoManager.encryptString(key, item.username),
                    description = CryptoManager.encryptString(key, description),
                    password = CryptoManager.encryptString(key, item.password),
                    updatedAt = System.currentTimeMillis(),
                )
            )
            existing.add(signature)
            added++
        }
        if (added > 0) {
            persist()
            publish()
        }
        return added
    }

    private fun tombstone(key: ByteArray, id: String, ts: Long) = EncryptedRecord(
        id = id,
        site = CryptoManager.encryptString(key, ""),
        username = CryptoManager.encryptString(key, ""),
        description = CryptoManager.encryptString(key, ""),
        password = CryptoManager.encryptString(key, ""),
        updatedAt = ts,
        deleted = true,
    )

    /** Returns false if [oldPassword] is wrong. */
    @Synchronized
    fun changeMasterPassword(oldPassword: CharArray, newPassword: CharArray): Boolean {
        val h = header ?: return false
        val key = unwrap(h, oldPassword) ?: return false
        val salt = CryptoManager.randomBytes(CryptoManager.SALT_BYTES)
        val iterations = CryptoManager.DEFAULT_ITERATIONS
        val passwordKey = CryptoManager.deriveKey(newPassword, salt, iterations)
        newPassword.fill('\u0000')
        try {
            header = VaultHeader(salt, iterations, CryptoManager.encrypt(passwordKey, key))
        } finally {
            passwordKey.fill(0)
            key.fill(0)
        }
        persist()
        return true
    }

    /** The vault file is already fully encrypted, so a backup is simply a copy of it. */
    @Synchronized
    fun exportTo(out: OutputStream) {
        out.write(requireFile().readFully())
        out.flush()
    }

    /**
     * Replaces the current vault with a backup. Returns false if the master password
     * does not match the backup. Throws IllegalArgumentException for a non-backup file.
     * The vault is locked afterwards.
     */
    @Synchronized
    fun importBackup(bytes: ByteArray, masterPassword: CharArray): Boolean {
        val json = parse(bytes)
        val h = readHeader(json)
        val recs = readRecords(json)
        val key = unwrap(h, masterPassword) ?: return false
        try {
            // Make sure every value decrypts before we overwrite anything.
            recs.forEach { r ->
                listOf(r.site, r.username, r.description, r.password).forEach {
                    CryptoManager.decryptString(key, it)
                }
            }
        } catch (e: GeneralSecurityException) {
            throw IllegalArgumentException("Backup file is damaged")
        } finally {
            key.fill(0)
        }
        writeFile(requireFile(), toJson(h, recs).toString().toByteArray(Charsets.UTF_8))
        lock()
        return true
    }

    // ---------------------------------------------------------------- internals

    private fun requireKey(): ByteArray = vaultKey ?: throw IllegalStateException("Vault is locked")

    private fun unwrap(h: VaultHeader, masterPassword: CharArray): ByteArray? {
        val passwordKey = CryptoManager.deriveKey(masterPassword, h.salt, h.iterations)
        masterPassword.fill('\u0000')
        return try {
            CryptoManager.decrypt(passwordKey, h.wrappedKey)
        } catch (e: GeneralSecurityException) {
            null // wrong password
        } finally {
            passwordKey.fill(0)
        }
    }

    private fun publish() {
        val key = vaultKey ?: return
        _entries.value = records.filter { !it.deleted }.map {
            VaultEntry(
                id = it.id,
                site = CryptoManager.decryptString(key, it.site),
                username = CryptoManager.decryptString(key, it.username),
                description = CryptoManager.decryptString(key, it.description),
                updatedAt = it.updatedAt,
            )
        }.sortedBy { it.site.lowercase() }
    }

    private fun persist() {
        val h = header ?: throw IllegalStateException("Vault is locked")
        writeFile(requireFile(), toJson(h, records).toString().toByteArray(Charsets.UTF_8))
    }

    /** Atomic write: a crash mid-save can never leave a half-written vault. */
    private fun writeFile(file: AtomicFile, bytes: ByteArray) {
        val out = file.startWrite()
        try {
            out.write(bytes)
            file.finishWrite(out)
        } catch (e: Exception) {
            file.failWrite(out)
            throw e
        }
    }

    private fun parse(bytes: ByteArray): JSONObject = try {
        JSONObject(String(bytes, Charsets.UTF_8)).also {
            if (it.optString("format") != FORMAT) throw IllegalArgumentException(NOT_A_VAULT)
        }
    } catch (e: JSONException) {
        throw IllegalArgumentException(NOT_A_VAULT)
    }

    private fun readHeader(json: JSONObject): VaultHeader = try {
        val kdf = json.getJSONObject("kdf")
        VaultHeader(
            salt = CryptoManager.fromBase64(kdf.getString("salt")),
            iterations = kdf.getInt("iterations"),
            wrappedKey = CryptoManager.fromBase64(json.getString("wrappedKey")),
        )
    } catch (e: Exception) {
        throw IllegalArgumentException(NOT_A_VAULT)
    }

    private fun readRecords(json: JSONObject): MutableList<EncryptedRecord> = try {
        val array = json.getJSONArray("entries")
        MutableList(array.length()) { i ->
            val o = array.getJSONObject(i)
            EncryptedRecord(
                id = o.getString("id"),
                site = o.getString("site"),
                username = o.getString("username"),
                description = o.getString("description"),
                password = o.getString("password"),
                updatedAt = o.optLong("updatedAt"),
                deleted = o.optBoolean("deleted", false),
            )
        }
    } catch (e: JSONException) {
        throw IllegalArgumentException(NOT_A_VAULT)
    }

    private fun toJson(h: VaultHeader, recs: List<EncryptedRecord>): JSONObject =
        JSONObject().apply {
            put("format", FORMAT)
            put("cipher", "AES-256-GCM")
            put(
                "kdf", JSONObject()
                    .put("algorithm", CryptoManager.KDF_ALGORITHM)
                    .put("iterations", h.iterations)
                    .put("salt", CryptoManager.toBase64(h.salt))
            )
            put("wrappedKey", CryptoManager.toBase64(h.wrappedKey))
            put("entries", JSONArray().apply {
                recs.forEach { r ->
                    put(
                        JSONObject()
                            .put("id", r.id)
                            .put("site", r.site)
                            .put("username", r.username)
                            .put("description", r.description)
                            .put("password", r.password)
                            .put("updatedAt", r.updatedAt)
                            .apply { if (r.deleted) put("deleted", true) }
                    )
                }
            })
        }

    companion object {
        private val USER_ID_REGEX = Regex("^[a-z0-9._@-]{3,32}$")

        fun normalizeUser(userId: String): String = userId.trim().lowercase()

        /** Returns an error message, or null if the user ID is valid. */
        fun userIdError(userId: String): String? =
            if (USER_ID_REGEX.matches(normalizeUser(userId))) null
            else "User ID must be 3–32 characters: letters, numbers, . _ - @"

        /** Same as the desktop app: first 32 hex chars of SHA-256(normalized user ID). */
        fun userKey(userId: String): String =
            MessageDigest.getInstance("SHA-256")
                .digest(normalizeUser(userId).toByteArray(Charsets.UTF_8))
                .joinToString("") { "%02x".format(it) }
                .take(32)

        private const val FORMAT = "securevault-v1"
        private const val NOT_A_VAULT = "Not a valid SecureVault backup file"
    }
}
