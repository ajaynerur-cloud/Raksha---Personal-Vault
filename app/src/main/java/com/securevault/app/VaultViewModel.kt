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
import com.securevault.app.data.VaultEntry
import com.securevault.app.data.VaultRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.min

sealed interface Screen {
    data object Setup : Screen
    data object Unlock : Screen
    data object Home : Screen
    data class Edit(val entryId: String?) : Screen
    data object Settings : Screen
}

class VaultViewModel(app: Application) : AndroidViewModel(app) {

    private val repo = VaultRepository(app)
    private val prefs = app.getSharedPreferences("security_state", Context.MODE_PRIVATE)
    private var clipboardJob: Job? = null

    val entries: StateFlow<List<VaultEntry>> = repo.entries

    var screen by mutableStateOf<Screen>(if (repo.exists()) Screen.Unlock else Screen.Setup)
        private set
    var busy by mutableStateOf(false)
        private set
    /** Error shown under a master-password field (unlock screen or dialogs). */
    var authError by mutableStateOf<String?>(null)
        private set
    /** One-off message shown as a snackbar. */
    var snackbar by mutableStateOf<String?>(null)

    /** True while a system file picker is open, so leaving the app doesn't lock it. */
    var externalActivityOpen = false

    // ------------------------------------------------------------ navigation

    fun openEditor(entryId: String?) { screen = Screen.Edit(entryId) }
    fun openSettings() { authError = null; screen = Screen.Settings }
    fun goHome() { authError = null; screen = Screen.Home }
    fun clearAuthError() { authError = null }
    fun findEntry(id: String): VaultEntry? = entries.value.firstOrNull { it.id == id }

    // ------------------------------------------------------------ vault lifecycle

    fun createVault(masterPassword: String) = launchBusy {
        withContext(Dispatchers.Default) { repo.create(masterPassword.toCharArray()) }
        resetFailures()
        screen = Screen.Home
    }

    fun unlock(masterPassword: String) {
        if (blockedByLockout()) return
        launchBusy {
            val ok = withContext(Dispatchers.Default) { repo.unlock(masterPassword.toCharArray()) }
            if (ok) {
                resetFailures()
                authError = null
                screen = Screen.Home
            } else {
                authError = registerFailure()
            }
        }
    }

    fun lock() {
        repo.lock()
        authError = null
        screen = if (repo.exists()) Screen.Unlock else Screen.Setup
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
        if (blockedByLockout()) return
        launchBusy {
            val bytes = withContext(Dispatchers.IO) {
                getApplication<Application>().contentResolver.openInputStream(uri)?.use { it.readBytes() }
                    ?: throw IllegalStateException("Could not open the selected file")
            }
            val ok = withContext(Dispatchers.Default) { repo.importBackup(bytes, masterPassword.toCharArray()) }
            if (ok) {
                resetFailures()
                authError = null
                onDone()
                screen = Screen.Unlock
                snackbar = "Backup restored. Unlock with the backup's master password."
            } else {
                authError = registerFailure()
            }
        }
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

    private fun lockoutSecondsRemaining(): Long {
        val until = prefs.getLong(KEY_LOCK_UNTIL, 0L)
        return ((until - System.currentTimeMillis()) / 1000).coerceAtLeast(0)
    }

    private fun blockedByLockout(): Boolean {
        val wait = lockoutSecondsRemaining()
        if (wait > 0) authError = "Too many wrong attempts. Try again in ${wait + 1} seconds."
        return wait > 0
    }

    /** After 5 wrong attempts: 30 s timeout, doubling each time, up to 15 minutes. */
    private fun registerFailure(): String {
        val failures = prefs.getInt(KEY_FAILURES, 0) + 1
        val lockSeconds = if (failures >= FREE_ATTEMPTS) {
            min(30L shl min(failures - FREE_ATTEMPTS, 5), 900L)
        } else 0L
        prefs.edit()
            .putInt(KEY_FAILURES, failures)
            .putLong(KEY_LOCK_UNTIL, System.currentTimeMillis() + lockSeconds * 1000)
            .apply()
        return if (lockSeconds > 0) "Wrong master password. Locked for $lockSeconds seconds."
        else "Wrong master password. ${FREE_ATTEMPTS - failures} attempt(s) left before a timeout."
    }

    private fun resetFailures() {
        prefs.edit().putInt(KEY_FAILURES, 0).putLong(KEY_LOCK_UNTIL, 0L).apply()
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
        const val FREE_ATTEMPTS = 5
        const val CLIPBOARD_CLEAR_MS = 30_000L
    }
}
