package com.securevault.app.ui

import androidx.compose.runtime.Composable
import com.securevault.app.Screen
import com.securevault.app.VaultViewModel

@Composable
fun SecureVaultApp(vm: VaultViewModel) {
    when (val screen = vm.screen) {
        Screen.CreateAccount -> CreateAccountScreen(vm)
        Screen.SignIn -> SignInScreen(vm)
        Screen.Home -> HomeScreen(vm)
        is Screen.Edit -> EditScreen(vm, screen.entryId)
        Screen.Settings -> SettingsScreen(vm)
        Screen.Share -> ShareScreen(vm)
    }
}
