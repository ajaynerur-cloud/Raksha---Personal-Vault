package com.securevault.app.ui

import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.QrCode2
import androidx.compose.material.icons.filled.QrCodeScanner
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.journeyapps.barcodescanner.ScanContract
import com.journeyapps.barcodescanner.ScanOptions
import com.securevault.app.VaultViewModel
import com.securevault.app.sync.SyncProtocol

/** What to do once the master password has been confirmed. */
private enum class PendingAction { SCAN, SHOW_QR }

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ShareScreen(vm: VaultViewModel) {
    val entries by vm.entries.collectAsStateWithLifecycle()
    val selected = remember { mutableStateListOf<String>() }
    var pending by remember { mutableStateOf<PendingAction?>(null) }
    val host = remember { SnackbarHostState() }
    VmSnackbarEffect(vm, host)
    BackHandler(enabled = !vm.busy) { vm.goHome() }

    val scanLauncher = rememberLauncherForActivityResult(ScanContract()) { result ->
        vm.externalActivityOpen = false
        result.contents?.let { vm.shareWithScanned(it, selected.toSet()) }
    }
    val launchScanner = {
        vm.externalActivityOpen = true
        scanLauncher.launch(
            ScanOptions()
                .setDesiredBarcodeFormats(ScanOptions.QR_CODE)
                .setPrompt("Scan the other person's Raksha share code")
                .setBeepEnabled(false)
                .setOrientationLocked(false)
        )
    }
    // Sending passwords to someone else requires the master password; only receiving doesn't.
    val start = { action: PendingAction ->
        if (selected.isEmpty()) {
            if (action == PendingAction.SCAN) launchScanner() else vm.startShareHost(emptySet())
        } else {
            vm.clearAuthError()
            pending = action
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Share with another person") },
                navigationIcon = {
                    IconButton(onClick = vm::goHome) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
                    }
                },
            )
        },
        snackbarHost = { SnackbarHost(host) },
    ) { padding ->
        Column(
            Modifier.padding(padding).fillMaxSize(),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Column(Modifier.widthIn(max = 640.dp).fillMaxWidth().weight(1f)) {
                Text(
                    "Tick the passwords you want to send (or none, if you only want to receive). The other " +
                        "person can send you theirs in the same step. Nothing is saved until each of you " +
                        "reviews and accepts it.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                )
                Row(Modifier.padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        "${selected.size} selected",
                        style = MaterialTheme.typography.labelLarge,
                        modifier = Modifier.padding(start = 8.dp).weight(1f),
                    )
                    TextButton(onClick = { selected.clear(); selected.addAll(entries.map { it.id }) }) { Text("All") }
                    TextButton(onClick = { selected.clear() }) { Text("None") }
                }
                LazyColumn(Modifier.weight(1f), contentPadding = PaddingValues(bottom = 8.dp)) {
                    items(entries, key = { it.id }) { e ->
                        val checked = e.id in selected
                        Row(
                            Modifier
                                .fillMaxWidth()
                                .clickable { if (checked) selected.remove(e.id) else selected.add(e.id) }
                                .padding(horizontal = 8.dp, vertical = 2.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Checkbox(checked = checked, onCheckedChange = { on ->
                                if (on) selected.add(e.id) else selected.remove(e.id)
                            })
                            Column(Modifier.weight(1f)) {
                                Text(e.site, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Text(
                                    e.username.ifEmpty { "—" },
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                        HorizontalDivider(Modifier.padding(start = 56.dp))
                    }
                }
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    if (vm.sharing) LinearProgressIndicator(Modifier.fillMaxWidth())
                    Button(
                        onClick = { start(PendingAction.SCAN) },
                        enabled = !vm.sharing && !vm.busy,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Icon(Icons.Filled.QrCodeScanner, contentDescription = null)
                        Text("  Scan their QR code")
                    }
                    OutlinedButton(
                        onClick = { start(PendingAction.SHOW_QR) },
                        enabled = !vm.sharing && !vm.busy,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Icon(Icons.Filled.QrCode2, contentDescription = null)
                        Text("  Show my QR code")
                    }
                }
            }
        }
    }

    pending?.let { action ->
        MasterPasswordDialog(
            title = "Confirm sharing",
            message = "You are about to send ${selected.size} password(s) to another person. " +
                "Enter your master password to confirm.",
            busy = vm.busy,
            error = vm.authError,
            confirmLabel = "Confirm",
            onConfirm = { pw ->
                vm.confirmMaster(pw) {
                    pending = null
                    if (action == PendingAction.SCAN) launchScanner() else vm.startShareHost(selected.toSet())
                }
            },
            onDismiss = { pending = null; vm.clearAuthError() },
        )
    }

    vm.shareHost?.let { h ->
        val qr = remember(h.uri) { SyncProtocol.qrBitmap(h.uri).asImageBitmap() }
        AlertDialog(
            onDismissRequest = {},
            title = { Text("Ask them to scan this") },
            text = {
                Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text("On their phone or tablet: Raksha → Share → tick what they want to send you → Scan their QR code.")
                    Image(bitmap = qr, contentDescription = "Share QR code", modifier = Modifier.size(260.dp).background(Color.White))
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
                        Text(
                            if (selected.isEmpty()) "Waiting… (only receiving)" else "Waiting… sending ${selected.size}",
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                    Text("Works once and expires in 3 minutes.", style = MaterialTheme.typography.bodySmall, textAlign = TextAlign.Center)
                }
            },
            confirmButton = {},
            dismissButton = { TextButton(onClick = vm::cancelShareHost) { Text("Cancel") } },
        )
    }

    vm.incomingShare?.let { result ->
        val keep = remember(result) { mutableStateListOf<Int>().apply { addAll(result.received.indices) } }
        val peer = result.peerUser.ifBlank { "Someone" }
        AlertDialog(
            onDismissRequest = {},
            title = { Text("$peer sent you ${result.received.size} password(s)") },
            text = {
                Column {
                    Text(
                        "From $peer (${result.peerDevice})." +
                            (if (result.sent > 0) " You sent ${result.sent}." else "") +
                            " Tick the ones to keep.",
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    Spacer(Modifier.height(8.dp))
                    LazyColumn(Modifier.heightIn(max = 340.dp)) {
                        itemsIndexed(result.received) { i, item ->
                            Row(
                                Modifier.fillMaxWidth().clickable { if (i in keep) keep.remove(i) else keep.add(i) },
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Checkbox(checked = i in keep, onCheckedChange = { on -> if (on) keep.add(i) else keep.remove(i) })
                                Column(Modifier.weight(1f)) {
                                    Text(item.site, style = MaterialTheme.typography.bodyLarge)
                                    Text(
                                        listOf(item.username, item.description).filter { it.isNotBlank() }.joinToString(" · "),
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                            }
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { vm.acceptIncoming(keep.sorted().map { result.received[it] }) }) {
                    Text("Save selected (${keep.size})")
                }
            },
            dismissButton = { TextButton(onClick = vm::discardIncoming) { Text("Discard") } },
        )
    }
}
