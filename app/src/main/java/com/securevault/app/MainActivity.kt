package com.securevault.app

import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import com.securevault.app.ui.SecureVaultApp
import com.securevault.app.ui.theme.SecureVaultTheme

class MainActivity : ComponentActivity() {

    private val vm: VaultViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Blocks screenshots, screen recording and the preview in the "recent apps" view.
        window.setFlags(WindowManager.LayoutParams.FLAG_SECURE, WindowManager.LayoutParams.FLAG_SECURE)
        enableEdgeToEdge()
        setContent {
            SecureVaultTheme {
                SecureVaultApp(vm)
            }
        }
    }

    override fun onStop() {
        super.onStop()
        // Lock as soon as the user leaves the app (but not on rotation).
        if (!isChangingConfigurations) vm.onAppBackgrounded()
    }
}
