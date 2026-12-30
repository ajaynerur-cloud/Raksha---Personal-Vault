package com.securevault.app.ui

import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.filled.QrCode2
import androidx.compose.material.icons.filled.QrCodeScanner
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.TextButton
import androidx.compose.ui.Alignment
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.text.style.TextAlign
import com.journeyapps.barcodescanner.ScanContract
import com.journeyapps.barcodescanner.ScanOptions
import com.securevault.app.sync.SyncProtocol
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
    var confirmDeleteAccount by remember { mutableStateOf(false) }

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

    val scanLauncher = rememberLauncherForActivityResult(ScanContract()) { result ->
        vm.externalActivityOpen = false
        result.contents?.let { vm.syncWithScanned(it) }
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
                Text(
                    "Signed in as  ${vm.currentUser ?: ""}",
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.primary,
                )
                SettingsCard("Sync devices") {
                    BodyText(
                        "Keep the same passwords on your phone, tablet and laptop. Sign in to the same user ID on both " +
                            "devices and put them on the same Wi-Fi, " +
                            "then show the QR code on one and scan it with the other. Data goes directly between your " +
                            "devices, encrypted with a one-time key – never through the internet."
                    )
                    Button(
                        onClick = {
                            vm.externalActivityOpen = true
                            scanLauncher.launch(
                                ScanOptions()
                                    .setDesiredBarcodeFormats(ScanOptions.QR_CODE)
                                    .setPrompt("Scan the QR code shown on your laptop or other device")
                                    .setBeepEnabled(false)
                                    .setOrientationLocked(false)
                            )
                        },
                        enabled = !vm.syncing && !vm.busy,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Icon(Icons.Filled.QrCodeScanner, contentDescription = null)
                        Text("  Scan QR code")
                    }
                    OutlinedButton(
                        onClick = vm::startHosting,
                        enabled = !vm.syncing && !vm.busy,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Icon(Icons.Filled.QrCode2, contentDescription = null)
                        Text("  Show QR code (phone ↔ tablet)")
                    }
                    if (vm.syncing) {
                        LinearProgressIndicator(Modifier.fillMaxWidth())
                        BodyText("Syncing…")
                    }
                }

                SettingsCard("Change master password") {
                    PasswordField(
                        value = current, onValueChange = { current = it; vm.clearAuthError() },
                        label = "Current master password", imeAction = ImeAction.Next,
                        isError = pendingImport == null && !confirmDeleteAccount && vm.authError != null,
                        supportingText = if (pendingImport == null && !confirmDeleteAccount) vm.authError else null,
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
                            "• Each user's passwords are in a separate file, encrypted with their own master password.\n" +
                            "• Network access is used only for Wi-Fi sync between your own devices, encrypted with a one-time key. Nothing is ever sent to the internet or any server."
                    )
                }

                SettingsCard("Delete my account") {
                    BodyText(
                        "Permanently deletes your account and all its passwords from this device. Other users are " +
                            "not affected. Export a backup first if you might need them."
                    )
                    OutlinedButton(
                        onClick = { vm.clearAuthError(); confirmDeleteAccount = true },
                        enabled = !vm.busy,
                        modifier = Modifier.fillMaxWidth(),
                    ) { Text("Delete my account…", color = MaterialTheme.colorScheme.error) }
                }
            }
        }
    }

    if (confirmDeleteAccount) {
        MasterPasswordDialog(
            title = "Delete account?",
            message = "This permanently deletes the account \"${vm.currentUser}\" and ALL its saved passwords " +
                "from this device. Other users are not affected. Enter your master password to confirm.",
            busy = vm.busy,
            error = vm.authError,
            confirmLabel = "Delete forever",
            onConfirm = { pw -> vm.deleteAccount(pw) { confirmDeleteAccount = false } },
            onDismiss = { confirmDeleteAccount = false; vm.clearAuthError() },
        )
    }

    vm.syncHost?.let { host ->
        val qr = remember(host.uri) { SyncProtocol.qrBitmap(host.uri).asImageBitmap() }
        AlertDialog(
            onDismissRequest = {},
            title = { Text("Scan to sync") },
            text = {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Text("On the other device open Raksha → Settings → Sync devices → Scan QR code.")
                    Image(
                        bitmap = qr,
                        contentDescription = "Sync QR code",
                        modifier = Modifier.size(260.dp).background(Color.White),
                    )
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
                        Text("Waiting for a device…  (${host.address})", style = MaterialTheme.typography.bodySmall)
                    }
                    Text(
                        "Works once and expires in 3 minutes.",
                        style = MaterialTheme.typography.bodySmall,
                        textAlign = TextAlign.Center,
                    )
                }
            },
            confirmButton = {},
            dismissButton = { TextButton(onClick = vm::cancelHosting) { Text("Cancel") } },
        )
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
