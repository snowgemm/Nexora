package com.snowgemm.nexora.storage.shizuku

import android.content.ComponentName
import android.content.Context
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.os.IBinder
import com.snowgemm.nexora.BuildConfig
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import org.json.JSONObject
import rikka.shizuku.Shizuku

internal data class ShizukuProbeLocation(
    val id: String,
    val exists: Boolean,
    val isDirectory: Boolean,
    val readable: Boolean,
    val listable: Boolean,
    val entryCount: Int,
    val worldCandidates: Int,
    val truncated: Boolean
)

internal data class ShizukuProbeReport(
    val serviceUid: Int,
    val locations: List<ShizukuProbeLocation>
)

internal data class ShizukuStorageUiState(
    val binderAvailable: Boolean = false,
    val permissionGranted: Boolean = false,
    val serverUid: Int? = null,
    val isConnecting: Boolean = false,
    val isChecking: Boolean = false,
    val showPermissionRationale: Boolean = false,
    val message: String? = null,
    val report: ShizukuProbeReport? = null
)

internal class ShizukuStorageProbeController(context: Context) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val mutableState = MutableStateFlow(ShizukuStorageUiState())
    val state: StateFlow<ShizukuStorageUiState> = mutableState.asStateFlow()

    private var registered = false
    private var serviceBound = false
    @Volatile private var remote: INexoraStorageProbe? = null

    private val serviceArgs = Shizuku.UserServiceArgs(
        ComponentName(context.applicationContext, NexoraShizukuUserService::class.java)
    )
        .daemon(false)
        .processNameSuffix("storage-probe")
        .tag("nexora-storage-probe-v1")
        .version(BuildConfig.VERSION_CODE)

    private val binderReceivedListener = Shizuku.OnBinderReceivedListener {
        refresh()
    }

    private val binderDeadListener = Shizuku.OnBinderDeadListener {
        remote = null
        serviceBound = false
        mutableState.update {
            it.copy(
                binderAvailable = false,
                permissionGranted = false,
                serverUid = null,
                isConnecting = false,
                isChecking = false,
                report = null,
                message = "Shizuku connection was lost. Start it again and refresh."
            )
        }
    }

    private val permissionResultListener =
        Shizuku.OnRequestPermissionResultListener { requestCode, grantResult ->
            if (requestCode == REQUEST_CODE) {
                refresh()
                mutableState.update {
                    it.copy(
                        showPermissionRationale = false,
                        message = if (grantResult == PackageManager.PERMISSION_GRANTED) {
                            "Shizuku permission granted. Run the read-only folder check when ready."
                        } else {
                            "Shizuku permission was not granted. SAF remains available."
                        }
                    )
                }
            }
        }

    private val serviceConnection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName, binder: IBinder) {
            if (!binder.pingBinder()) {
                mutableState.update {
                    it.copy(
                        isConnecting = false,
                        message = "Shizuku returned an inactive UserService binder."
                    )
                }
                return
            }
            val connected = INexoraStorageProbe.Stub.asInterface(binder)
            remote = connected
            serviceBound = true
            runProbe(connected)
        }

        override fun onServiceDisconnected(name: ComponentName) {
            remote = null
            serviceBound = false
            mutableState.update {
                it.copy(
                    isConnecting = false,
                    isChecking = false,
                    message = "The Shizuku probe service disconnected."
                )
            }
        }
    }

    fun register() {
        if (registered) return
        registered = true
        Shizuku.addBinderReceivedListenerSticky(binderReceivedListener)
        Shizuku.addBinderDeadListener(binderDeadListener)
        Shizuku.addRequestPermissionResultListener(permissionResultListener)
        refresh()
    }

    fun refresh() {
        if (!Shizuku.pingBinder()) {
            mutableState.update {
                it.copy(
                    binderAvailable = false,
                    permissionGranted = false,
                    serverUid = null,
                    isConnecting = false,
                    isChecking = false,
                    message = "Shizuku/Sui is not running. Start it in its own app, then refresh."
                )
            }
            return
        }

        if (Shizuku.isPreV11()) {
            mutableState.update {
                it.copy(
                    binderAvailable = true,
                    permissionGranted = false,
                    serverUid = null,
                    message = "This Shizuku server is too old. UserService requires Shizuku API 11 or later."
                )
            }
            return
        }

        try {
            val granted = Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED
            val uid = if (granted) runCatching { Shizuku.getUid() }.getOrNull() else null
            mutableState.update {
                it.copy(
                    binderAvailable = true,
                    permissionGranted = granted,
                    serverUid = uid,
                    message = if (granted) {
                        "Shizuku is connected. No files have been read yet."
                    } else {
                        "Shizuku is running, but Nexora has not been granted Shizuku permission."
                    }
                )
            }
        } catch (failure: RuntimeException) {
            mutableState.update {
                it.copy(
                    binderAvailable = true,
                    permissionGranted = false,
                    serverUid = null,
                    message = failure.message ?: "Could not query Shizuku permission state."
                )
            }
        }
    }

    fun requestPermission() {
        refresh()
        if (!mutableState.value.binderAvailable) return

        try {
            if (Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED) {
                refresh()
                return
            }
            if (Shizuku.shouldShowRequestPermissionRationale()) {
                mutableState.update { it.copy(showPermissionRationale = true) }
            } else {
                requestPermissionAfterRationale()
            }
        } catch (failure: RuntimeException) {
            mutableState.update {
                it.copy(message = failure.message ?: "Could not request Shizuku permission.")
            }
        }
    }

    fun confirmPermissionRationale() {
        mutableState.update { it.copy(showPermissionRationale = false) }
        requestPermissionAfterRationale()
    }

    fun dismissPermissionRationale() {
        mutableState.update { it.copy(showPermissionRationale = false) }
    }

    private fun requestPermissionAfterRationale() {
        try {
            if (!Shizuku.pingBinder() || Shizuku.isPreV11()) {
                refresh()
                return
            }
            Shizuku.requestPermission(REQUEST_CODE)
            mutableState.update {
                it.copy(message = "Waiting for your decision in the Shizuku permission dialog.")
            }
        } catch (failure: RuntimeException) {
            mutableState.update {
                it.copy(message = failure.message ?: "Could not request Shizuku permission.")
            }
        }
    }

    fun probeMinecraftWorlds() {
        refresh()
        val current = mutableState.value
        if (!current.binderAvailable || !current.permissionGranted) {
            if (current.binderAvailable) {
                mutableState.update {
                    it.copy(message = "Grant Shizuku permission before running the read-only check.")
                }
            }
            return
        }
        if (current.isConnecting || current.isChecking) return

        remote?.let {
            runProbe(it)
            return
        }

        mutableState.update {
            it.copy(
                isConnecting = true,
                isChecking = false,
                report = null,
                message = "Starting the read-only Shizuku UserService…"
            )
        }
        try {
            Shizuku.bindUserService(serviceArgs, serviceConnection)
            serviceBound = true
        } catch (failure: RuntimeException) {
            serviceBound = false
            mutableState.update {
                it.copy(
                    isConnecting = false,
                    message = failure.message ?: "Could not start the Shizuku UserService."
                )
            }
        }
    }

    private fun runProbe(service: INexoraStorageProbe) {
        mutableState.update {
            it.copy(
                isConnecting = false,
                isChecking = true,
                report = null,
                message = "Checking only Minecraft's two known external worlds-folder locations…"
            )
        }
        scope.launch(Dispatchers.IO) {
            val parsed = try {
                parseReport(service.inspectMinecraftWorlds()) to null
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                null to (failure.message ?: "The read-only folder check failed.")
            }

            mutableState.update {
                it.copy(
                    isChecking = false,
                    report = parsed.first,
                    message = if (parsed.first != null) {
                        "Read-only check completed. Nexora did not modify any files."
                    } else {
                        parsed.second
                    }
                )
            }
        }
    }

    private fun parseReport(payload: String): ShizukuProbeReport {
        val root = JSONObject(payload)
        val locationsJson = root.getJSONArray("locations")
        val locations = buildList {
            for (index in 0 until locationsJson.length()) {
                val item = locationsJson.getJSONObject(index)
                add(
                    ShizukuProbeLocation(
                        id = item.getString("id"),
                        exists = item.optBoolean("exists"),
                        isDirectory = item.optBoolean("directory"),
                        readable = item.optBoolean("readable"),
                        listable = item.optBoolean("listable"),
                        entryCount = item.optInt("entryCount"),
                        worldCandidates = item.optInt("worldCandidates"),
                        truncated = item.optBoolean("truncated")
                    )
                )
            }
        }
        return ShizukuProbeReport(
            serviceUid = root.getInt("uid"),
            locations = locations
        )
    }

    fun dispose() {
        if (registered) {
            Shizuku.removeBinderReceivedListener(binderReceivedListener)
            Shizuku.removeBinderDeadListener(binderDeadListener)
            Shizuku.removeRequestPermissionResultListener(permissionResultListener)
            registered = false
        }
        if (serviceBound && Shizuku.pingBinder()) {
            runCatching {
                Shizuku.unbindUserService(serviceArgs, serviceConnection, true)
            }
        }
        serviceBound = false
        remote = null
        scope.cancel()
    }

    private companion object {
        const val REQUEST_CODE = 8301
    }
}
