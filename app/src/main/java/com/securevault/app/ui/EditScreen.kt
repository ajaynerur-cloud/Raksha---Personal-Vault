package com.securevault.app.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.securevault.app.VaultViewModel
import com.securevault.app.crypto.PasswordGenerator

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun EditScreen(vm: VaultViewModel, entryId: String?) {
    val existing = remember(entryId) { entryId?.let { vm.findEntry(it) } }
    val isNew = existing == null

    var site by rememberSaveable { mutableStateOf(existing?.site ?: "") }
    var username by rememberSaveable { mutableStateOf(existing?.username ?: "") }
    var description by rememberSaveable { mutableStateOf(existing?.description ?: "") }
    // Not saveable on purpose: plaintext passwords never go into saved state.
    var password by remember { mutableStateOf("") }
    var showErrors by remember { mutableStateOf(false) }
    val host = remember { SnackbarHostState() }
    VmSnackbarEffect(vm, host)

    BackHandler(enabled = !vm.busy) { vm.goHome() }

    val siteError = showErrors && site.isBlank()
    val passwordError = showErrors && isNew && password.isEmpty()
    val save = {
        showErrors = true
        if (site.isNotBlank() && (!isNew || password.isNotEmpty())) {
            vm.saveEntry(
                id = existing?.id,
                site = site.trim(),
                username = username.trim(),
                password = password.ifEmpty { null },
                description = description.trim(),
            )
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(if (isNew) "Add password" else "Edit password") },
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
                OutlinedTextField(
                    value = site,
                    onValueChange = { site = it },
                    label = { Text("Site / App name *") },
                    placeholder = { Text("e.g. Gmail, Netflix, SBI Net Banking") },
                    singleLine = true,
                    isError = siteError,
                    supportingText = if (siteError) {
                        { Text("Please enter a name") }
                    } else null,
                    keyboardOptions = KeyboardOptions(
                        capitalization = KeyboardCapitalization.Words,
                        imeAction = ImeAction.Next,
                    ),
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = username,
                    onValueChange = { username = it },
                    label = { Text("Username / Email / Phone") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Email, imeAction = ImeAction.Next),
                    modifier = Modifier.fillMaxWidth(),
                )
                PasswordField(
                    value = password,
                    onValueChange = { password = it },
                    label = if (isNew) "Password *" else "New password",
                    imeAction = ImeAction.Next,
                    isError = passwordError,
                    supportingText = when {
                        passwordError -> "Please enter a password"
                        !isNew -> "Leave empty to keep the current password"
                        else -> null
                    },
                )
                Row(Modifier.fillMaxWidth()) {
                    TextButton(onClick = { password = PasswordGenerator.generate() }) {
                        Icon(Icons.Filled.AutoAwesome, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Generate a strong password")
                    }
                }
                OutlinedTextField(
                    value = description,
                    onValueChange = { description = it },
                    label = { Text("Description – what is it & where to use it") },
                    placeholder = { Text("e.g. Personal savings account. Use on onlinesbi.sbi and the YONO app.") },
                    minLines = 3,
                    keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
                    modifier = Modifier.fillMaxWidth(),
                )
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Icon(
                        Icons.Filled.Lock,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.tertiary,
                        modifier = Modifier.size(16.dp),
                    )
                    Text(
                        "Everything is encrypted with AES-256 the moment you tap Save.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Button(onClick = save, enabled = !vm.busy, modifier = Modifier.fillMaxWidth()) {
                    if (vm.busy) CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                    else Text("Save")
                }
            }
        }
    }
}
