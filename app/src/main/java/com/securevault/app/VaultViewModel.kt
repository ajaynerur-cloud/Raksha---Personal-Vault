package com.securevault.app

import android.app.Application
import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.PersistableBundle
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.securevault.app.data.SyncStats
import com.securevault.app.data.VaultEntry
import com.securevault.app.data.VaultRepository
import com.securevault.app.sync.SyncProtocol
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.IOException
import java.security.GeneralSecurityException
import kotlin.math.min

sealed interface Screen {
    data object CreateAccount : Screen
    data object SignIn : Screen
    data object Home : Screen
    data class Edit(val entryId: String?) : Screen
    data object Settings : Screen
}

class VaultViewModel(app: Application) : AndroidViewModel(app) {

    private val repo = VaultRepository(app)
    private val prefs = app.getSharedPreferences("security_state", Context.MODE_PRIVATE)
    private var clipboardJob: Job? = null

    val entries: StateFlow<List<VaultEntry>> = repo.entries

    var screen by mutableStateOf<Screen>(if (repo.anyUserExists()) Screen.SignIn else Screen.CreateAccount)
        private set
    /** The signed-in user ID, or null. */
    var currentUser by mutableStateOf<String?>(null)
        private set
    /** Pre-filled on the sign-in screen. */
    var lastUser by mutableStateOf(prefs.getString(KEY_LAST_USER, "") ?: "")
        private set
    var busy by mutableStateOf(false)
        private set
    /** Error shown under a master-password field (unlock screen or dialogs). */
    var authError by mutableStateOf<String?>(null)
        private set
    /** One-off message shown as a snackbar. */
    var snackbar by mutableStateOf<String?>(null)

    /** True while a system file picker or the QR scanner is open, so leaving the app doesn't lock it. */
    var externalActivityOpen = false

    /** Non-null while this device is showing a sync QR code. */
    var syncHost by mutableStateOf<SyncProtocol.Host?>(null)
        private set
    var syncing by mutableStateOf(false)
        private set
    private var hostJob: Job? = null
    private var hostCancelled = false
    private val deviceName: String = Build.MODEL ?: "Android"

    // ------------------------------------------------------------ navigation

    fun openEditor(entryId: String?) { screen = Screen.Edit(entryId) }
    fun showCreateAccount() { authError = null; screen = Screen.CreateAccount }
    fun showSignIn() { authError = null; screen = Screen.SignIn }
    fun anyUserExists(): Boolean = repo.anyUserExists()
    fun userTaken(userId: String): Boolean = repo.userExists(userId)
    fun openSettings() { authError = null; screen = Screen.Settings }
    fun goHome() { authError = null; screen = Screen.Home }
    fun clearAuthError() { authError = null }
    fun findEntry(id: String): VaultEntry? = entries.value.firstOrNull { it.id == id }

    // ------------------------------------------------------------ vault lifecycle

    fun createAccount(userId: String, masterPassword: String) = launchBusy {
        withContext(Dispatchers.Default) { repo.create(userId, masterPassword.toCharArray()) }
        onSignedIn(userId)
    }

    fun signIn(userId: String, masterPassword: String) {
        val uid = VaultRepository.normalizeUser(userId)
        if (blockedByLockout(uid)) return
        launchBusy {
            val ok = withContext(Dispatchers.Default) { repo.unlock(uid, masterPassword.toCharArray()) }
            if (ok) {
                onSignedIn(uid)
            } else {
                // Same message for an unknown user ID and a wrong password.
                authError = registerFailure(uid).replace("Wrong master password", "Wrong user ID or master password")
            }
        }
    }

    private fun onSignedIn(userId: String) {
        val uid = VaultRepository.normalizeUser(userId)
        resetFailures(uid)
        currentUser = uid
        lastUser = uid
        prefs.edit().putString(KEY_LAST_USER, uid).apply()
        authError = null
        screen = Screen.Home
    }

    /** Locks the vault and signs the user out. */
    fun lock() {
        cancelHosting()
        repo.lock()
        currentUser = null
        authError = null
        screen = if (repo.anyUserExists()) Screen.SignIn else Screen.CreateAccount
    }

    /** Permanently deletes the signed-in account after re-checking the master password. */
    fun deleteAccount(masterPassword: String, onDone: () -> Unit) {
        val uid = currentUser ?: return
        if (blockedByLockout(uid)) return
        launchBusy {
            val ok = withContext(Dispatchers.Default) {
                if (repo.verify(masterPassword.toCharArray())) {
                    repo.deleteCurrentAccount(); true
                } else false
            }
            if (ok) {
                resetFailures(uid)
                if (lastUser == uid) {
                    lastUser = ""
                    prefs.edit().remove(KEY_LAST_USER).apply()
                }
                onDone()
                lock()
                snackbar = "Account \"$uid\" was deleted from this device"
            } else {
                authError = registerFailure(uid)
            }
        }
    }

    /** Called from MainActivity.onStop(): leaving the app locks it immediately. */
    fun onAppBackgrounded() {
        if (!externalActivityOpen && repo.isUnlocked) lock()
    }

    // ------------------------------------------------------------ entries

    /** Asks for the master password again, then decrypts just this one password. */
    fun revealPassword(entryId: String, masterPassword: String, onRevealed: (String) -> Unit) {
        if (blockedByLockout()) return
        launchBusy {
            val plain = withContext(Dispatchers.Default) {
                if (repo.verify(masterPassword.toCharArray())) repo.revealPassword(entryId) else null
            }
            if (plain != null) {
                resetFailures()
                authError = null
                onRevealed(plain)
            } else {
                authError = registerFailure()
            }
        }
    }

    fun saveEntry(id: String?, site: String, username: String, password: String?, description: String) =
        launchBusy {
            withContext(Dispatchers.Default) { repo.upsert(id, site, username, password, description) }
            screen = Screen.Home
            snackbar = "Saved – password encrypted"
        }

    fun deleteEntry(id: String) = launchBusy {
        withContext(Dispatchers.Default) { repo.delete(id) }
        snackbar = "Deleted"
    }

    // ------------------------------------------------------------ settings

    fun changeMasterPassword(current: String, new: String, onDone: () -> Unit) {
        if (blockedByLockout()) return
        launchBusy {
            val ok = withContext(Dispatchers.Default) {
                repo.changeMasterPassword(current.toCharArray(), new.toCharArray())
            }
            if (ok) {
                resetFailures()
                authError = null
                snackbar = "Master password changed"
                onDone()
            } else {
                authError = registerFailure()
            }
        }
    }

    fun exportBackup(uri: Uri) = launchBusy {
        withContext(Dispatchers.IO) {
            val out = getApplication<Application>().contentResolver.openOutputStream(uri, "wt")
                ?: throw IllegalStateException("Could not open the selected file")
            out.use { repo.exportTo(it) }
        }
        snackbar = "Encrypted backup saved"
    }

    fun importBackup(uri: Uri, masterPassword: String, onDone: () -> Unit) {
        val uid = currentUser ?: return
        if (blockedByLockout(uid)) return
        launchBusy {
            val bytes = withContext(Dispatchers.IO) {
                getApplication<Application>().contentResolver.openInputStream(uri)?.use { it.readBytes() }
                    ?: throw IllegalStateException("Could not open the selected file")
            }
            val ok = withContext(Dispatchers.Default) { repo.importBackup(bytes, masterPassword.toCharArray()) }
            if (ok) {
                resetFailures(uid)
                onDone()
                lock()
                snackbar = "Backup restored. Sign in with the backup's master password."
            } else {
                authError = registerFailure(uid)
            }
        }
    }

    // ------------------------------------------------------------ device sync

    /** Shows a QR code and waits for a phone/tablet/laptop on the same Wi-Fi to scan it. */
    fun startHosting() {
        if (hostJob != null) return
        hostCancelled = false
        hostJob = viewModelScope.launch {
            try {
                val host = withContext(Dispatchers.IO) { SyncProtocol.Host.open(deviceName, currentUser ?: "") }
                syncHost = host
                val (stats, peer) = host.awaitSync(repo, deviceName)
                snackbar = describe(stats, peer)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (!hostCancelled) snackbar = e.message ?: "Sync failed"
            } finally {
                syncHost?.close()
                syncHost = null
                hostJob = null
            }
        }
    }

    fun cancelHosting() {
        hostCancelled = true
        syncHost?.close() // unblocks the waiting socket
        hostJob?.cancel()
    }

    /** Called with the text of a scanned QR code. */
    fun syncWithScanned(qrText: String) {
        if (syncing) return
        viewModelScope.launch {
            syncing = true
            try {
                val (stats, peer) = SyncProtocol.syncAsClient(repo, qrText, deviceName, currentUser ?: "")
                snackbar = describe(stats, peer)
            } catch (e: IllegalArgumentException) {
                snackbar = e.message ?: "Not a Raksha sync code"
            } catch (e: GeneralSecurityException) {
                snackbar = "Sync failed – please show a new QR code and scan again"
            } catch (e: IOException) {
                snackbar = "Could not reach the other device. Check both are on the same Wi-Fi and the QR code is still showing."
            } catch (e: Exception) {
                snackbar = "Sync failed: ${e.message ?: e.javaClass.simpleName}"
            } finally {
                syncing = false
            }
        }
    }

    private fun describe(s: SyncStats, peer: String) =
        "Synced with $peer: ${s.added} added, ${s.updated} updated, ${s.deleted} deleted"

    override fun onCleared() {
        cancelHosting()
        super.onCleared()
    }

    // ------------------------------------------------------------ clipboard

    /** Copies text; passwords are flagged sensitive and wiped from the clipboard after 30 s. */
    fun copyToClipboard(label: String, text: String, sensitive: Boolean) {
        val cm = getApplication<Application>().getSystemService(ClipboardManager::class.java)
        val clip = ClipData.newPlainText(label, text)
        if (sensitive && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            clip.description.extras = PersistableBundle().apply {
                putBoolean(ClipDescription.EXTRA_IS_SENSITIVE, true)
            }
        }
        cm.setPrimaryClip(clip)
        if (sensitive) {
            snackbar = "Password copied – clipboard clears in 30 seconds"
            clipboardJob?.cancel()
            clipboardJob = viewModelScope.launch {
                delay(CLIPBOARD_CLEAR_MS)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) cm.clearPrimaryClip()
                else cm.setPrimaryClip(ClipData.newPlainText("", ""))
            }
        } else if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
            snackbar = "$label copied"
        }
    }

    // ------------------------------------------------------------ brute-force protection

    // Wrong-password counters are kept per user account.
    private fun failuresKey(uid: String) = KEY_FAILURES + "_" + VaultRepository.userKey(uid)
    private fun lockUntilKey(uid: String) = KEY_LOCK_UNTIL + "_" + VaultRepository.userKey(uid)

    private fun lockoutSecondsRemaining(uid: String): Long {
        val until = prefs.getLong(lockUntilKey(uid), 0L)
        return ((until - System.currentTimeMillis()) / 1000).coerceAtLeast(0)
    }

    private fun blockedByLockout(uid: String = currentUser ?: ""): Boolean {
        val wait = lockoutSecondsRemaining(uid)
        if (wait > 0) authError = "Too many wrong attempts. Try again in ${wait + 1} seconds."
        return wait > 0
    }

    /** After 5 wrong attempts: 30 s timeout, doubling each time, up to 15 minutes. */
    private fun registerFailure(uid: String = currentUser ?: ""): String {
        val failures = prefs.getInt(failuresKey(uid), 0) + 1
        val lockSeconds = if (failures >= FREE_ATTEMPTS) {
            min(30L shl min(failures - FREE_ATTEMPTS, 5), 900L)
        } else 0L
        prefs.edit()
            .putInt(failuresKey(uid), failures)
            .putLong(lockUntilKey(uid), System.currentTimeMillis() + lockSeconds * 1000)
            .apply()
        return if (lockSeconds > 0) "Wrong master password. Locked for $lockSeconds seconds."
        else "Wrong master password. ${FREE_ATTEMPTS - failures} attempt(s) left before a timeout."
    }

    private fun resetFailures(uid: String = currentUser ?: "") {
        prefs.edit().remove(failuresKey(uid)).remove(lockUntilKey(uid)).apply()
    }

    private fun launchBusy(block: suspend () -> Unit) {
        if (busy) return
        viewModelScope.launch {
            busy = true
            try {
                block()
            } catch (e: IllegalArgumentException) {
                snackbar = e.message ?: "Invalid data"
            } catch (e: Exception) {
                snackbar = "Something went wrong: ${e.message ?: e.javaClass.simpleName}"
            } finally {
                busy = false
            }
        }
    }

    private companion object {
        const val KEY_FAILURES = "failed_attempts"
        const val KEY_LOCK_UNTIL = "lock_until"
        const val KEY_LAST_USER = "last_user"
        const val FREE_ATTEMPTS = 5
        const val CLIPBOARD_CLEAR_MS = 30_000L
    }
}
