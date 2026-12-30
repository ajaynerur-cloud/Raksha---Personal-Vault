package com.securevault.app.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.securevault.app.R
import com.securevault.app.VaultViewModel
import com.securevault.app.data.VaultRepository

const val MIN_MASTER_LENGTH = 8

/** Centered, width-limited column so forms look right on both phones and tablets. */
@Composable
fun CenteredForm(content: @Composable () -> Unit) {
    Box(
        Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .imePadding(),
        contentAlignment = Alignment.TopCenter,
    ) {
        Column(
            Modifier
                .widthIn(max = 520.dp)
                .fillMaxWidth()
                .padding(24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) { content() }
    }
}

@Composable
private fun AppLogo(subtitle: String) {
    Spacer(Modifier.height(32.dp))
    Image(
        painter = painterResource(R.drawable.raksha_logo),
        contentDescription = "Raksha logo",
        modifier = Modifier.size(112.dp),
    )
    Text("रक्षा", style = MaterialTheme.typography.displaySmall, color = MaterialTheme.colorScheme.primary)
    Text(
        "RAKSHA · your passwords, protected",
        style = MaterialTheme.typography.labelLarge,
        letterSpacing = 2.sp,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    Text(
        subtitle,
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        textAlign = TextAlign.Center,
    )
}

@Composable
fun CreateAccountScreen(vm: VaultViewModel) {
    var userId by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var confirm by remember { mutableStateOf("") }
    var showErrors by remember { mutableStateOf(false) }
    val host = remember { SnackbarHostState() }
    VmSnackbarEffect(vm, host)
    val canSignIn = remember { vm.anyUserExists() }

    val userError = VaultRepository.userIdError(userId)
        ?: if (vm.userTaken(userId)) "This user ID is already taken on this device" else null
    val tooShort = password.length < MIN_MASTER_LENGTH
    val mismatch = password != confirm
    val submit = {
        showErrors = true
        if (userError == null && !tooShort && !mismatch) vm.createAccount(userId, password)
    }

    Scaffold(snackbarHost = { SnackbarHost(host) }) { padding ->
        Box(Modifier.padding(padding)) {
            CenteredForm {
                AppLogo("Create your account. Everyone on this device gets their own user ID, master password and separately encrypted passwords.")
                OutlinedTextField(
                    value = userId,
                    onValueChange = { userId = it.trim() },
                    label = { Text("User ID") },
                    placeholder = { Text("e.g. ravi") },
                    singleLine = true,
                    isError = showErrors && userError != null,
                    supportingText = if (showErrors && userError != null) {
                        { Text(userError) }
                    } else null,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Email, imeAction = ImeAction.Next),
                    enabled = !vm.busy,
                    modifier = Modifier.fillMaxWidth(),
                )
                PasswordField(
                    value = password,
                    onValueChange = { password = it },
                    label = "Master password",
                    imeAction = ImeAction.Next,
                    isError = showErrors && tooShort,
                    supportingText = if (showErrors && tooShort) "Use at least $MIN_MASTER_LENGTH characters"
                    else "Tip: a short sentence is strong and easy to remember",
                    enabled = !vm.busy,
                )
                PasswordField(
                    value = confirm,
                    onValueChange = { confirm = it },
                    label = "Confirm master password",
                    onImeAction = submit,
                    isError = showErrors && mismatch,
                    supportingText = if (showErrors && mismatch) "Passwords do not match" else null,
                    enabled = !vm.busy,
                )
                Card(
                    colors = CardDefaults.cardColors(
                        containerColor = MaterialTheme.colorScheme.errorContainer,
                        contentColor = MaterialTheme.colorScheme.onErrorContainer,
                    )
                ) {
                    Row(Modifier.padding(16.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        Icon(Icons.Filled.Warning, contentDescription = null)
                        Text(
                            "There is no way to recover a forgotten master password – not even by the developer. " +
                                "Write it down and keep it somewhere safe.",
                            style = MaterialTheme.typography.bodyMedium,
                        )
                    }
                }
                Button(onClick = submit, enabled = !vm.busy, modifier = Modifier.fillMaxWidth()) {
                    if (vm.busy) CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                    else Text("Create account")
                }
                if (canSignIn) {
                    TextButton(onClick = vm::showSignIn, enabled = !vm.busy) {
                        Text("Already have an account? Sign in")
                    }
                }
            }
        }
    }
}

@Composable
fun SignInScreen(vm: VaultViewModel) {
    var userId by remember { mutableStateOf(vm.lastUser) }
    var password by remember { mutableStateOf("") }
    val host = remember { SnackbarHostState() }
    VmSnackbarEffect(vm, host)
    val submit = { if (userId.isNotBlank() && password.isNotEmpty() && !vm.busy) vm.signIn(userId, password) }

    Scaffold(snackbarHost = { SnackbarHost(host) }) { padding ->
        Box(Modifier.padding(padding)) {
            CenteredForm {
                AppLogo("Sign in with your user ID and master password.")
                OutlinedTextField(
                    value = userId,
                    onValueChange = { userId = it.trim(); vm.clearAuthError() },
                    label = { Text("User ID") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Email, imeAction = ImeAction.Next),
                    enabled = !vm.busy,
                    modifier = Modifier.fillMaxWidth(),
                )
                PasswordField(
                    value = password,
                    onValueChange = { password = it; vm.clearAuthError() },
                    label = "Master password",
                    onImeAction = submit,
                    isError = vm.authError != null,
                    supportingText = vm.authError,
                    enabled = !vm.busy,
                )
                Button(
                    onClick = submit,
                    enabled = userId.isNotBlank() && password.isNotEmpty() && !vm.busy,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    if (vm.busy) CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                    else Text("Sign in")
                }
                TextButton(onClick = vm::showCreateAccount, enabled = !vm.busy) {
                    Text("New user? Create an account")
                }
            }
        }
    }
}
