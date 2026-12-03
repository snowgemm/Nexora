package com.snowgemm.nexora.runtime

import android.content.Context
import android.content.Intent
import android.content.res.AssetFileDescriptor
import android.content.res.Configuration
import android.content.res.loader.AssetsProvider
import android.content.res.loader.ResourcesLoader
import android.content.res.loader.ResourcesProvider
import android.os.Build
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import androidx.lifecycle.Lifecycle
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.util.UUID
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class BedrockRuntimeActivityTest {
    @Test
    fun nativeHostRendersProcessesInputAndSurvivesPauseResumeAndShutdown() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val uiAutomation = instrumentation.uiAutomation
        val instanceId = UUID.randomUUID().toString()
        val instanceRoot = File(context.filesDir, "bedrock/instances/$instanceId")
        val sessionFile = File(instanceRoot, "logs/runtime-session.json")
        val intent = Intent(context, BedrockRuntimeActivity::class.java)
            .putExtra(BedrockRuntimeActivity.EXTRA_INSTANCE_ID, instanceId)

        val scenario = ActivityScenario.launch<BedrockRuntimeActivity>(intent)
        try {
            val initial = awaitSession(sessionFile) {
                it.optInt("surfaceWidth") > 0 &&
                    it.optInt("surfaceHeight") > 0 &&
                    it.optLong("frames") > 0 &&
                    it.optBoolean("resumed")
            }

            assertEquals(1, initial.getInt("schemaVersion"))
            assertEquals(instanceId, initial.getString("instanceId"))
            assertEquals(
                File(instanceRoot, "game-data").canonicalPath,
                File(initial.getString("gameDataPath")).canonicalPath
            )

            var touchPoint = floatArrayOf(0f, 0f)
            scenario.onActivity { activity ->
                val view = activity.window.decorView
                assertTrue(
                    "Runtime view must have a visible surface.",
                    view.width > 0 && view.height > 0
                )
                val location = IntArray(2)
                view.getLocationOnScreen(location)
                touchPoint = floatArrayOf(
                    location[0] + view.width / 2f,
                    location[1] + view.height / 2f
                )
            }

            val downTime = SystemClock.uptimeMillis()
            val down = MotionEvent.obtain(
                downTime,
                downTime,
                MotionEvent.ACTION_DOWN,
                touchPoint[0],
                touchPoint[1],
                0
            ).apply {
                source = InputDevice.SOURCE_TOUCHSCREEN
            }
            try {
                assertTrue(
                    "UiAutomation must inject the touch-down event.",
                    uiAutomation.injectInputEvent(down, true)
                )
            } finally {
                down.recycle()
            }

            val up = MotionEvent.obtain(
                downTime,
                SystemClock.uptimeMillis(),
                MotionEvent.ACTION_UP,
                touchPoint[0],
                touchPoint[1],
                0
            ).apply {
                source = InputDevice.SOURCE_TOUCHSCREEN
            }
            try {
                assertTrue(
                    "UiAutomation must inject the touch-up event.",
                    uiAutomation.injectInputEvent(up, true)
                )
            } finally {
                up.recycle()
            }

            val keyDownTime = SystemClock.uptimeMillis()
            val keyDown = KeyEvent(
                keyDownTime,
                keyDownTime,
                KeyEvent.ACTION_DOWN,
                KeyEvent.KEYCODE_A,
                0
            ).apply {
                source = InputDevice.SOURCE_KEYBOARD
            }
            assertTrue(
                "UiAutomation must inject the key-down event.",
                uiAutomation.injectInputEvent(keyDown, true)
            )

            val keyUp = KeyEvent(
                keyDownTime,
                SystemClock.uptimeMillis(),
                KeyEvent.ACTION_UP,
                KeyEvent.KEYCODE_A,
                0
            ).apply {
                source = InputDevice.SOURCE_KEYBOARD
            }
            assertTrue(
                "UiAutomation must inject the key-up event.",
                uiAutomation.injectInputEvent(keyUp, true)
            )

            val withInput = awaitSession(sessionFile) {
                it.optLong("touchEvents") >= 2 && it.optLong("keyEvents") >= 1
            }
            assertTrue(withInput.getLong("frames") > 0)

            scenario.moveToState(Lifecycle.State.CREATED)
            val paused = awaitSession(sessionFile) {
                !it.optBoolean("resumed", true)
            }
            assertTrue(
                paused.getString("phase") in setOf("paused", "surface-stopped")
            )

            scenario.moveToState(Lifecycle.State.RESUMED)
            val resumed = awaitSession(sessionFile) {
                it.optBoolean("resumed") &&
                    it.optInt("surfaceWidth") > 0 &&
                    it.optInt("surfaceHeight") > 0 &&
                    it.optLong("frames") > 0
            }
            // ActivityScenario may recreate the Activity/native loop. Frame counts
            // belong to one native loop and are not expected to survive recreation.
            assertTrue(resumed.getLong("frames") > 0)
        } finally {
            scenario.close()
        }

        val stopped = awaitSession(sessionFile) {
            it.optString("phase") == "stopped"
        }
        assertEquals(instanceId, stopped.getString("instanceId"))
        assertFalse(stopped.getBoolean("resumed"))
    }


    @Test
    fun loadsSelfOwnedLibrariesDirectlyFromStoredApkOffsets() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val abi = Build.SUPPORTED_ABIS.firstOrNull()
            ?: throw AssertionError("The device did not report a supported ABI.")
        val apkPaths = listOfNotNull(context.applicationInfo.sourceDir) +
            context.applicationInfo.splitSourceDirs.orEmpty()

        data class ProbeLocation(
            val apk: File,
            val dependencyOffset: Long,
            val libraryOffset: Long
        )

        val probe = apkPaths.asSequence().mapNotNull { path ->
            val apk = File(path)
            val entries = runCatching {
                BedrockNativeLibraryZipInspector.inspect(apk, abi)
            }.getOrNull() ?: return@mapNotNull null
            val dependency = entries["lib/$abi/libnexora_apk_loader_probe_dep.so"]
                ?: return@mapNotNull null
            val library = entries["lib/$abi/libnexora_apk_loader_probe.so"]
                ?: return@mapNotNull null
            if (dependency.compressionMethod != 0 ||
                library.compressionMethod != 0 ||
                dependency.dataOffsetBytes == null ||
                library.dataOffsetBytes == null ||
                dependency.is16KbDataAligned != true ||
                library.is16KbDataAligned != true ||
                dependency.failure != null ||
                library.failure != null
            ) {
                throw AssertionError("The packaged probe libraries must be STORED and 16 KiB aligned.")
            }
            ProbeLocation(
                apk = apk,
                dependencyOffset = dependency.dataOffsetBytes,
                libraryOffset = library.dataOffsetBytes
            )
        }.firstOrNull() ?: throw AssertionError(
            "Could not locate both STORED, aligned probe libraries in the installed base/split APK set for $abi."
        )

        val instanceId = UUID.randomUUID().toString()
        val intent = Intent(context, BedrockRuntimeActivity::class.java)
            .putExtra(BedrockRuntimeActivity.EXTRA_INSTANCE_ID, instanceId)
        val scenario = ActivityScenario.launch<BedrockRuntimeActivity>(intent)
        try {
            var loadedValue = Long.MIN_VALUE
            scenario.onActivity {
                loadedValue = BedrockApkLibraryLoadProbe.load(
                    probe.apk.absolutePath,
                    probe.dependencyOffset,
                    probe.libraryOffset
                )
            }
            assertEquals(0x4E585231L, loadedValue)
        } finally {
            scenario.close()
        }
    }


    @Test
    fun loadsAssetsThroughPublicResourcesLoaderWithoutMutatingAppResources() {
        org.junit.Assume.assumeTrue(
            "ResourcesLoader requires Android 11 (API 30).",
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.R
        )

        val targetContext = ApplicationProvider.getApplicationContext<Context>()
        val baseResources = targetContext.resources
        val isolatedConfiguration = Configuration(baseResources.configuration)
        isolatedConfiguration.fontScale = baseResources.configuration.fontScale + 0.01f
        val resourcesContext = targetContext.createConfigurationContext(isolatedConfiguration)
        assertNotSame(
            "The loader probe must not mutate the application's shared Resources.",
            baseResources,
            resourcesContext.resources
        )
        assertNotSame(
            "The loader probe must use an isolated AssetManager.",
            baseResources.assets,
            resourcesContext.assets
        )

        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val testContext = instrumentation.context
        val assetName = "nexora-runtime-loader/probe.txt"
        val expected = testContext.assets.open(assetName).bufferedReader().use { it.readText() }
        val targetAlreadyHasAsset = runCatching {
            targetContext.assets.open(assetName).use { it.readBytes() }
        }.isSuccess
        assertFalse("The probe asset must exist only in the instrumentation APK.", targetAlreadyHasAsset)

        // AssetsProvider is the public API for serving file-based assets to a loader.
        // The callback must return a fresh descriptor because AssetManager owns it.
        val providerAsset = File(
            targetContext.cacheDir,
            "nexora-loader-${UUID.randomUUID()}.txt"
        ).apply { writeText(expected) }
        val assetsProvider = object : AssetsProvider {
            override fun loadAssetFd(
                path: String,
                accessMode: Int
            ): AssetFileDescriptor? {
                if (path != "assets/$assetName") return null
                val descriptor = ParcelFileDescriptor.open(
                    providerAsset,
                    ParcelFileDescriptor.MODE_READ_ONLY
                )
                return AssetFileDescriptor(descriptor, 0, providerAsset.length())
            }
        }
        val testApk = File(
            testContext.applicationInfo.sourceDir
                ?: throw AssertionError("Instrumentation APK path is unavailable.")
        )
        val provider = ParcelFileDescriptor.open(
            testApk,
            ParcelFileDescriptor.MODE_READ_ONLY
        ).use { descriptor ->
            ResourcesProvider.loadFromApk(descriptor, assetsProvider)
        }
        val loader = ResourcesLoader()
        try {
            instrumentation.runOnMainSync {
                loader.addProvider(provider)
                resourcesContext.resources.addLoaders(loader)
            }
            val actual = resourcesContext.assets.open(assetName).bufferedReader().use { it.readText() }
            assertEquals(expected, actual)
        } finally {
            instrumentation.runOnMainSync {
                resourcesContext.resources.removeLoaders(loader)
                loader.clearProviders()
            }
            provider.close()
            providerAsset.delete()
        }
    }

    private fun awaitSession(
        file: File,
        timeoutMs: Long = 15_000,
        predicate: (JSONObject) -> Boolean
    ): JSONObject {
        val deadline = SystemClock.elapsedRealtime() + timeoutMs
        var lastContents = "session file not created"
        while (SystemClock.elapsedRealtime() < deadline) {
            if (file.isFile) {
                val snapshot = runCatching {
                    JSONObject(file.readText())
                }.getOrNull()
                if (snapshot != null) {
                    lastContents = snapshot.toString()
                    if (predicate(snapshot)) return snapshot
                }
            }
            Thread.sleep(100)
        }
        throw AssertionError("Timed out waiting for runtime session state: $lastContents")
    }
}
