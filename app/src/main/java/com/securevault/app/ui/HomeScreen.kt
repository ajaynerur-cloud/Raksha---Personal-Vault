package com.securevault.app.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.automirrored.filled.Logout
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.Sync
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ElevatedCard
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.securevault.app.R
import com.securevault.app.VaultViewModel
import com.securevault.app.data.VaultEntry
import kotlinx.coroutines.delay

private const val AUTO_HIDE_MS = 30_000L

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HomeScreen(vm: VaultViewModel) {
    val entries by vm.entries.collectAsStateWithLifecycle()
    var query by rememberSaveable { mutableStateOf("") }
    // Decrypted passwords currently on screen. Never saved; gone when the screen closes.
    val revealed = remember { mutableStateMapOf<String, String>() }
    var askPasswordFor by remember { mutableStateOf<VaultEntry?>(null) }
    var confirmDelete by remember { mutableStateOf<VaultEntry?>(null) }
    val host = remember { SnackbarHostState() }
    VmSnackbarEffect(vm, host)

    val filtered = remember(entries, query) {
        val q = query.trim()
        if (q.isEmpty()) entries
        else entries.filter {
            it.site.contains(q, ignoreCase = true) ||
                it.username.contains(q, ignoreCase = true) ||
                it.description.contains(q, ignoreCase = true)
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Image(
                            painter = painterResource(R.drawable.raksha_logo),
                            contentDescription = null,
                            modifier = Modifier.size(32.dp),
                        )
                        Spacer(Modifier.width(10.dp))
                        Text("रक्षा")
                        Text(
                            "  ${vm.currentUser ?: ""}",
                            style = MaterialTheme.typography.titleSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                },
                actions = {
                    IconButton(onClick = vm::openShare) {
                        Icon(Icons.Filled.Share, contentDescription = "Share with another person")
                    }
                    IconButton(onClick = vm::openSettings) {
                        Icon(Icons.Filled.Sync, contentDescription = "Sync devices")
                    }
                    IconButton(onClick = vm::openSettings) {
                        Icon(Icons.Filled.Settings, contentDescription = "Settings")
                    }
                    IconButton(onClick = vm::lock) {
                        Icon(Icons.AutoMirrored.Filled.Logout, contentDescription = "Sign out")
                    }
                },
            )
        },
        floatingActionButton = {
            ExtendedFloatingActionButton(
                onClick = { vm.openEditor(null) },
                icon = { Icon(Icons.Filled.Add, contentDescription = null) },
                text = { Text("Add password") },
            )
        },
        snackbarHost = { SnackbarHost(host) },
    ) { padding ->
        Column(Modifier.padding(padding).fillMaxSize()) {
            if (entries.isNotEmpty()) {
                OutlinedTextField(
                    value = query,
                    onValueChange = { query = it },
                    placeholder = { Text("Search site, username or description") },
                    leadingIcon = { Icon(Icons.Filled.Search, contentDescription = null) },
                    trailingIcon = {
                        if (query.isNotEmpty()) {
                            IconButton(onClick = { query = "" }) {
                                Icon(Icons.Filled.Clear, contentDescription = "Clear search")
                            }
                        }
                    },
                    singleLine = true,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 8.dp),
                )
            }
            when {
                entries.isEmpty() -> EmptyState("No passwords yet", "Tap \"Add password\" to save your first one.")
                filtered.isEmpty() -> EmptyState("No matches", "Nothing matches \"${query.trim()}\".")
                else -> LazyVerticalGrid(
                    // 1 column on phones, 2–3 columns on tablets automatically.
                    columns = GridCells.Adaptive(minSize = 340.dp),
                    contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 96.dp),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                    modifier = Modifier.fillMaxSize(),
                ) {
                    items(filtered, key = { it.id }) { entry ->
                        EntryCard(
                            entry = entry,
                            revealedPassword = revealed[entry.id],
                            onView = { vm.clearAuthError(); askPasswordFor = entry },
                            onHide = { revealed.remove(entry.id) },
                            onCopyUsername = { vm.copyToClipboard("Username", entry.username, sensitive = false) },
                            onCopyPassword = { pw -> vm.copyToClipboard("Password", pw, sensitive = true) },
                            onEdit = { vm.openEditor(entry.id) },
                            onDelete = { confirmDelete = entry },
                        )
                    }
                }
            }
        }
    }

    askPasswordFor?.let { entry ->
        MasterPasswordDialog(
            title = "View password",
            message = "Enter your master password to see the password for \"${entry.site}\".",
            busy = vm.busy,
            error = vm.authError,
            confirmLabel = "View",
            onConfirm = { pw ->
                vm.revealPassword(entry.id, pw) { plain ->
                    revealed[entry.id] = plain
                    askPasswordFor = null
                }
            },
            onDismiss = { askPasswordFor = null; vm.clearAuthError() },
        )
    }

    confirmDelete?.let { entry ->
        AlertDialog(
            onDismissRequest = { confirmDelete = null },
            icon = { Icon(Icons.Filled.Delete, contentDescription = null) },
            title = { Text("Delete \"${entry.site}\"?") },
            text = { Text("This password will be permanently removed from this device.") },
            confirmButton = {
                TextButton(onClick = {
                    revealed.remove(entry.id)
                    vm.deleteEntry(entry.id)
                    confirmDelete = null
                }) { Text("Delete", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = { TextButton(onClick = { confirmDelete = null }) { Text("Cancel") } },
        )
    }
}

@Composable
private fun EmptyState(title: String, body: String) {
    Column(
        Modifier.fillMaxSize().padding(32.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Image(
            painter = painterResource(R.drawable.raksha_logo),
            contentDescription = null,
            modifier = Modifier.size(80.dp),
        )
        Spacer(Modifier.height(16.dp))
        Text(title, style = MaterialTheme.typography.titleLarge)
        Text(
            body,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
        )
    }
}

@Composable
private fun EntryCard(
    entry: VaultEntry,
    revealedPassword: String?,
    onView: () -> Unit,
    onHide: () -> Unit,
    onCopyUsername: () -> Unit,
    onCopyPassword: (String) -> Unit,
    onEdit: () -> Unit,
    onDelete: () -> Unit,
) {
    var menuOpen by remember { mutableStateOf(false) }

    // Hide the password again automatically.
    LaunchedEffect(revealedPassword) {
        if (revealedPassword != null) {
            delay(AUTO_HIDE_MS)
            onHide()
        }
    }

    ElevatedCard(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    Modifier
                        .size(44.dp)
                        .background(MaterialTheme.colorScheme.primaryContainer, CircleShape),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        entry.site.trim().take(1).uppercase().ifEmpty { "?" },
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.onPrimaryContainer,
                    )
                }
                Spacer(Modifier.width(12.dp))
                Text(
                    entry.site,
                    style = MaterialTheme.typography.titleMedium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                Box {
                    IconButton(onClick = { menuOpen = true }) {
                        Icon(Icons.Filled.MoreVert, contentDescription = "More options")
                    }
                    DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                        DropdownMenuItem(
                            text = { Text("Edit") },
                            leadingIcon = { Icon(Icons.Filled.Edit, contentDescription = null) },
                            onClick = { menuOpen = false; onEdit() },
                        )
                        DropdownMenuItem(
                            text = { Text("Delete") },
                            leadingIcon = { Icon(Icons.Filled.Delete, contentDescription = null) },
                            onClick = { menuOpen = false; onDelete() },
                        )
                    }
                }
            }

            if (entry.description.isNotBlank()) {
                Spacer(Modifier.height(8.dp))
                Text(
                    entry.description,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            Spacer(Modifier.height(8.dp))
            FieldRow(label = "Username", value = entry.username.ifEmpty { "—" }) {
                if (entry.username.isNotEmpty()) {
                    IconButton(onClick = onCopyUsername) {
                        Icon(Icons.Filled.ContentCopy, contentDescription = "Copy username")
                    }
                }
            }
            FieldRow(
                label = "Password",
                value = revealedPassword ?: "••••••••••",
                monospace = revealedPassword != null,
            ) {
                if (revealedPassword != null) {
                    IconButton(onClick = { onCopyPassword(revealedPassword) }) {
                        Icon(Icons.Filled.ContentCopy, contentDescription = "Copy password")
                    }
                    IconButton(onClick = onHide) {
                        Icon(Icons.Filled.VisibilityOff, contentDescription = "Hide password")
                    }
                } else {
                    TextButton(onClick = onView) {
                        Icon(Icons.Filled.Visibility, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("View")
                    }
                }
            }
            if (revealedPassword != null) {
                Text(
                    "Hides automatically in 30 seconds",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
private fun FieldRow(
    label: String,
    value: String,
    monospace: Boolean = false,
    actions: @Composable () -> Unit,
) {
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.weight(1f).padding(vertical = 4.dp)) {
            Text(label, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
            Text(
                value,
                style = MaterialTheme.typography.bodyLarge,
                fontFamily = if (monospace) FontFamily.Monospace else null,
            )
        }
        actions()
    }
}
