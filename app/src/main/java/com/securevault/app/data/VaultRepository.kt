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
)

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

    private val file = AtomicFile(File(context.filesDir, "vault.json"))

    private var vaultKey: ByteArray? = null
    private var header: VaultHeader? = null
    private var records: MutableList<EncryptedRecord> = mutableListOf()

    private val _entries = MutableStateFlow<List<VaultEntry>>(emptyList())
    val entries: StateFlow<List<VaultEntry>> = _entries.asStateFlow()

    val isUnlocked: Boolean get() = vaultKey != null

    fun exists(): Boolean = file.baseFile.exists()

    @Synchronized
    fun create(masterPassword: CharArray) {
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

    /** Returns false if the master password is wrong. */
    @Synchronized
    fun unlock(masterPassword: CharArray): Boolean {
        val json = parse(file.readFully())
        val h = readHeader(json)
        val key = unwrap(h, masterPassword) ?: return false
        records = readRecords(json)
        header = h
        vaultKey = key
        publish()
        return true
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
        _entries.value = emptyList()
    }

    /** Decrypts a single password. Only called after [verify] succeeded. */
    @Synchronized
    fun revealPassword(id: String): String {
        val key = requireKey()
        val record = records.first { it.id == id }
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
        requireKey()
        records.removeAll { it.id == id }
        persist()
        publish()
    }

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
        out.write(file.readFully())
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
        writeFile(toJson(h, recs).toString().toByteArray(Charsets.UTF_8))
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
        _entries.value = records.map {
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
        writeFile(toJson(h, records).toString().toByteArray(Charsets.UTF_8))
    }

    /** Atomic write: a crash mid-save can never leave a half-written vault. */
    private fun writeFile(bytes: ByteArray) {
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
                    )
                }
            })
        }

    companion object {
        private const val FORMAT = "securevault-v1"
        private const val NOT_A_VAULT = "Not a valid SecureVault backup file"
    }
}
