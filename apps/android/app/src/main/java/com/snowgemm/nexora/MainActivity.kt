package com.snowgemm.nexora

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.mutableStateOf
import com.snowgemm.nexora.diagnostics.CrashReporter
import com.snowgemm.nexora.packages.ApkInstallStatusContract
import com.snowgemm.nexora.packages.ApkInstallUiResult
import com.snowgemm.nexora.ui.NexoraApp
import com.snowgemm.nexora.ui.NexoraTheme

class MainActivity : ComponentActivity() {
    private val installResultState = mutableStateOf<ApkInstallUiResult?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        CrashReporter.install(this)
        installResultState.value = ApkInstallStatusContract.readResult(intent)
        enableEdgeToEdge()
        setContent {
            NexoraTheme {
                NexoraApp(
                    installResult = installResultState.value,
                    onDismissInstallResult = { installResultState.value = null }
                )
            }
        }
    }

    override fun onNewIntent(intent: android.content.Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        installResultState.value = ApkInstallStatusContract.readResult(intent)
    }
}
