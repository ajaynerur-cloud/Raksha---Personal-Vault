package com.securevault.app.ui

import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Upload
import androidx.compose.material3.Button
import androidx.compose.material3.ElevatedCard
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import com.securevault.app.VaultViewModel
import java.time.LocalDate

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(vm: VaultViewModel) {
    val host = remember { SnackbarHostState() }
    VmSnackbarEffect(vm, host)
    BackHandler(enabled = !vm.busy) { vm.goHome() }

    var current by remember { mutableStateOf("") }
    var newPw by remember { mutableStateOf("") }
    var confirm by remember { mutableStateOf("") }
    var showErrors by remember { mutableStateOf(false) }
    var pendingImport by remember { mutableStateOf<Uri?>(null) }

    val exportLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("application/json")
    ) { uri ->
        vm.externalActivityOpen = false
        if (uri != null) vm.exportBackup(uri)
    }
    val importLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        vm.externalActivityOpen = false
        if (uri != null) { vm.clearAuthError(); pendingImport = uri }
    }

    val tooShort = newPw.length < MIN_MASTER_LENGTH
    val mismatch = newPw != confirm

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Settings") },
                navigationIcon = {
                    IconButton(onClick = vm::goHome, enabled = !vm.busy) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
                    }
                },
            )
        },
        snackbarHost = { SnackbarHost(host) },
    ) { padding ->
        Box(Modifier.padding(padding)) {
            CenteredForm {
                SettingsCard("Change master password") {
                    PasswordField(
                        value = current, onValueChange = { current = it; vm.clearAuthError() },
                        label = "Current master password", imeAction = ImeAction.Next,
                        isError = pendingImport == null && vm.authError != null,
                        supportingText = if (pendingImport == null) vm.authError else null,
                    )
                    PasswordField(
                        value = newPw, onValueChange = { newPw = it },
                        label = "New master password", imeAction = ImeAction.Next,
                        isError = showErrors && tooShort,
                        supportingText = if (showErrors && tooShort) "Use at least $MIN_MASTER_LENGTH characters" else null,
                    )
                    PasswordField(
                        value = confirm, onValueChange = { confirm = it },
                        label = "Confirm new master password",
                        isError = showErrors && mismatch,
                        supportingText = if (showErrors && mismatch) "Passwords do not match" else null,
                    )
                    Button(
                        onClick = {
                            showErrors = true
                            if (current.isNotEmpty() && !tooShort && !mismatch) {
                                vm.changeMasterPassword(current, newPw) {
                                    current = ""; newPw = ""; confirm = ""; showErrors = false
                                }
                            }
                        },
                        enabled = !vm.busy,
                        modifier = Modifier.fillMaxWidth(),
                    ) { Text("Change master password") }
                }

                SettingsCard("Backup & restore") {
                    BodyText(
                        "If you uninstall the app or change phones, your passwords are gone unless you have a backup. " +
                            "The backup file is fully encrypted – it can only be opened with your master password. " +
                            "Save it to Google Drive, a pen drive or your computer."
                    )
                    Button(
                        onClick = {
                            vm.externalActivityOpen = true
                            exportLauncher.launch("raksha-backup-${LocalDate.now()}.json")
                        },
                        enabled = !vm.busy,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Icon(Icons.Filled.Download, contentDescription = null)
                        Text("  Export encrypted backup")
                    }
                    OutlinedButton(
                        onClick = {
                            vm.externalActivityOpen = true
                            importLauncher.launch(arrayOf("application/json", "application/octet-stream", "text/plain"))
                        },
                        enabled = !vm.busy,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Icon(Icons.Filled.Upload, contentDescription = null)
                        Text("  Restore from backup")
                    }
                }

                SettingsCard("How your passwords are protected") {
                    BodyText(
                        "• Every entry is encrypted with AES-256-GCM.\n" +
                            "• The key comes from your master password (PBKDF2, 600,000 rounds) and is never stored.\n" +
                            "• Viewing a password asks for your master password again.\n" +
                            "• Shown passwords hide after 30 seconds; copied passwords are wiped from the clipboard after 30 seconds.\n" +
                            "• The app locks the moment you leave it, and blocks screenshots.\n" +
                            "• 5 wrong attempts trigger a timeout that grows each time.\n" +
                            "• The app has no internet permission – nothing ever leaves your device."
                    )
                }
            }
        }
    }

    pendingImport?.let { uri ->
        MasterPasswordDialog(
            title = "Restore backup?",
            message = "This REPLACES all passwords currently in the app with the ones in the backup. " +
                "Enter the master password that was in use when the backup was made.",
            busy = vm.busy,
            error = vm.authError,
            confirmLabel = "Restore",
            onConfirm = { pw -> vm.importBackup(uri, pw) { pendingImport = null } },
            onDismiss = { pendingImport = null; vm.clearAuthError() },
        )
    }
}

@Composable
private fun SettingsCard(title: String, content: @Composable () -> Unit) {
    ElevatedCard(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(title, style = MaterialTheme.typography.titleMedium)
            content()
        }
    }
}

@Composable
private fun BodyText(text: String) {
    Text(text, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
}
