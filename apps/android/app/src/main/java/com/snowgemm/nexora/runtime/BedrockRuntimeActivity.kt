package com.snowgemm.nexora.runtime

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.util.Log
import android.view.WindowManager
import androidx.annotation.Keep
import com.google.androidgamesdk.GameActivity

@Keep
class BedrockRuntimeActivity : GameActivity() {
    companion object {
        private const val TAG = "NexoraRuntimeHost"
        const val EXTRA_INSTANCE_ID = "com.snowgemm.nexora.runtime.INSTANCE_ID"

        init {
            System.loadLibrary("nexora_runtime")
        }

        fun createIntent(context: Context, instanceId: String): Intent =
            Intent(context, BedrockRuntimeActivity::class.java)
                .putExtra(EXTRA_INSTANCE_ID, instanceId)
    }

    @Keep
    private external fun nativeSetInstanceStorage(
        instanceRootPath: String,
        gameDataPath: String,
        instanceId: String
    )

    override fun onCreate(savedInstanceState: Bundle?) {
        val instanceId = intent.getStringExtra(EXTRA_INSTANCE_ID)
        if (instanceId == null) {
            Log.e(TAG, "Missing instance ID; refusing to start the runtime host.")
            super.onCreate(savedInstanceState)
            finish()
            return
        }

        val layout = try {
            BedrockInstanceStorage.createLayout(filesDir, instanceId)
        } catch (failure: Exception) {
            Log.e(TAG, "Could not prepare the isolated instance storage.", failure)
            super.onCreate(savedInstanceState)
            finish()
            return
        }

        // Set paths before GameActivity starts its native application thread.
        nativeSetInstanceStorage(
            layout.root.absolutePath,
            layout.gameData.absolutePath,
            instanceId
        )
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
    }

    override fun onDestroy() {
        window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        super.onDestroy()
    }
}
