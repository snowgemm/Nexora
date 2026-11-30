package com.snowgemm.nexora.ui

import android.content.ActivityNotFoundException
import android.content.Context
import android.os.CancellationSignal
import android.os.OperationCanceledException
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.snowgemm.nexora.NexoraOperations
import com.snowgemm.nexora.packages.BedrockInstallationDetector
import com.snowgemm.nexora.packages.BedrockInstallationStatus
import com.snowgemm.nexora.core.NexoraNative
import com.snowgemm.nexora.formatBytes
import com.snowgemm.nexora.saf.CreateDocumentContract
import com.snowgemm.nexora.saf.CreateDocumentRequest
import com.snowgemm.nexora.saf.PickDocumentContract
import com.snowgemm.nexora.saf.PickDocumentsContract
import com.snowgemm.nexora.saf.PickTreeContract
import com.snowgemm.nexora.saf.SafPersistedGrant
import com.snowgemm.nexora.saf.SafPickerSelection
import com.snowgemm.nexora.saf.SafTreeGateway
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private const val STORAGE_PREFS = "nexora_storage"
private const val TREE_URI_KEY = "tree_uri"
private const val TREE_FLAGS_KEY = "tree_flags"

@Composable
fun NexoraApp() {
    val activityContext = LocalContext.current
    val context = activityContext.applicationContext
    val scope = rememberCoroutineScope()

    val operations = remember(context) { NexoraOperations(context) }

    var isLoading by remember { mutableStateOf(false) }
    var isConnected by remember { mutableStateOf(false) }
    var rootEntryCount by remember { mutableIntStateOf(0) }
    var storageMessage by remember { mutableStateOf<String?>(null) }
    var coreVersion by remember { mutableStateOf<String?>(null) }
    var isOperationRunning by remember { mutableStateOf(false) }
    var operationStatus by remember { mutableStateOf("No operations yet") }
    var operationResult by remember { mutableStateOf<String?>(null) }
    var operationError by remember { mutableStateOf<String?>(null) }
    var activeCancellation by remember { mutableStateOf<CancellationSignal?>(null) }
    var pendingRestoreSelection by remember { mutableStateOf<SafPickerSelection?>(null) }
    var pendingRestoreGrant by remember { mutableStateOf<SafPersistedGrant?>(null) }
    var bedrockStatus by remember { mutableStateOf<BedrockInstallationStatus?>(null) }
    var isCheckingBedrock by remember { mutableStateOf(false) }
    var bedrockCheckError by remember { mutableStateOf<String?>(null) }
    var bedrockLaunchError by remember { mutableStateOf<String?>(null) }

    DisposableEffect(Unit) {
        onDispose { activeCancellation?.cancel() }
    }

    fun startOperation(
        initialStatus: String,
        action: (onStatus: (String) -> Unit, cancellationSignal: CancellationSignal) -> String
    ): Boolean {
        if (isOperationRunning) return false
        val cancellationSignal = CancellationSignal()
        scope.launch {
            isOperationRunning = true
            activeCancellation = cancellationSignal
            operationStatus = initialStatus
            operationResult = null
            operationError = null
            try {
                val summary = withContext(Dispatchers.IO) {
                    action(
                        { nextStatus -> scope.launch { operationStatus = nextStatus } },
                        cancellationSignal
                    )
                }
                operationResult = summary
                operationStatus = "Completed"
            } catch (_: OperationCanceledException) {
                operationStatus = "Operation cancelled"
            } catch (cancelled: CancellationException) {
                operationStatus = "Operation cancelled"
                throw cancelled
            } catch (failure: Exception) {
                operationStatus = "Operation failed"
                operationError = failure.message ?: "The operation failed."
            } finally {
                activeCancellation = null
                isOperationRunning = false
            }
        }
        return true
    }

    val folderPicker = rememberLauncherForActivityResult(PickTreeContract()) { selection ->
        if (selection != null) {
            scope.launch {
                isLoading = true
                storageMessage = null
                val result = withContext(Dispatchers.IO) {
                    runCatching {
                        val grant = SafPersistedGrant.persist(
                            resolver = context.contentResolver,
                            selection = selection,
                            requireRead = true,
                            requireTree = true
                        )
                        try {
                            val entryCount = SafTreeGateway(context, grant).listChildren().size
                            saveGrant(context, grant.uriString, grant.modeFlags)
                            entryCount
                        } catch (failure: Exception) {
                            runCatching { grant.release(context.contentResolver) }
                            throw failure
                        }
                    }
                }
                result.onSuccess { count ->
                    isConnected = true
                    rootEntryCount = count
                    storageMessage = null
                }.onFailure { failure ->
                    storageMessage = failure.message ?: "Could not read the selected folder."
                }
                isLoading = false
            }
        }
    }

    val backupPicker = rememberLauncherForActivityResult(CreateDocumentContract()) { destination ->
        if (destination != null) {
            val saved = readGrant(context)
            if (saved == null) {
                operationError = "Choose a source folder before creating a backup."
            } else {
                val sourceGrant = SafPersistedGrant(saved.first, saved.second, isTree = true)
                val started = startOperation("Preparing backup…") { onStatus, cancellationSignal ->
                    operations.createBackupFromTree(
                        sourceGrant,
                        destination,
                        onStatus = onStatus,
                        onTransferProgress = { files, bytes, path ->
                            onStatus("Staging $files files • ${formatBytes(bytes)} • $path")
                        },
                        cancellationSignal = cancellationSignal
                    )
                }
                if (!started) operationError = "Another operation is already running."
            }
        }
    }

    val verifyPicker = rememberLauncherForActivityResult(
        PickDocumentContract()
    ) { selection ->
        if (selection != null) {
            val started = startOperation("Preparing backup verification…") { onStatus, cancellationSignal ->
                operations.verifyBackup(selection, onStatus, cancellationSignal)
            }
            if (!started) operationError = "Another operation is already running."
        }
    }

    val apkPicker = rememberLauncherForActivityResult(
        PickDocumentsContract()
    ) { selections ->
        if (!selections.isNullOrEmpty()) {
            val started = startOperation("Preparing APK set inspection…") { onStatus, cancellationSignal ->
                operations.inspectApkSet(selections, onStatus, cancellationSignal)
            }
            if (!started) operationError = "Another operation is already running."
        }
    }

    val restoreDestinationPicker = rememberLauncherForActivityResult(PickTreeContract()) { destination ->
        val sourceSelection = pendingRestoreSelection
        val sourceGrant = pendingRestoreGrant
        pendingRestoreSelection = null
        pendingRestoreGrant = null

        if (sourceSelection != null && sourceGrant != null) {
            if (destination == null) {
                scope.launch(Dispatchers.IO) {
                    runCatching { sourceGrant.release(context.contentResolver) }
                }
                operationStatus = "Restore cancelled before writing"
            } else {
                scope.launch {
                    val destinationResult = withContext(Dispatchers.IO) {
                        runCatching {
                            SafPersistedGrant.persist(
                                resolver = context.contentResolver,
                                selection = destination,
                                requireRead = true,
                                requireWrite = true,
                                requireTree = true
                            )
                        }
                    }
                    destinationResult.onSuccess { destinationGrant ->
                        val savedTree = readGrant(context)
                        val destinationIsSavedTree =
                            savedTree?.first == destinationGrant.uriString
                        savedTree?.takeIf { it.first == destinationGrant.uriString }?.let { saved ->
                            saveGrant(
                                context,
                                destinationGrant.uriString,
                                saved.second or destinationGrant.modeFlags
                            )
                        }

                        val started = startOperation("Preparing restore…") { onStatus, cancellationSignal ->
                            try {
                                operations.restoreBackup(
                                    sourceSelection,
                                    destinationGrant,
                                    onStatus = onStatus,
                                    onTransferProgress = { files, bytes, path ->
                                        onStatus("Restoring $files files • ${formatBytes(bytes)} • $path")
                                    },
                                    cancellationSignal = cancellationSignal
                                )
                            } finally {
                                runCatching { sourceGrant.release(context.contentResolver) }
                                if (!destinationIsSavedTree) {
                                    runCatching { destinationGrant.release(context.contentResolver) }
                                }
                            }
                        }
                        if (!started) {
                            runCatching { sourceGrant.release(context.contentResolver) }
                            if (!destinationIsSavedTree) {
                                runCatching { destinationGrant.release(context.contentResolver) }
                            }
                            operationError = "Another operation is already running."
                        }
                    }.onFailure { failure ->
                        withContext(Dispatchers.IO) {
                            runCatching { sourceGrant.release(context.contentResolver) }
                        }
                        operationError = failure.message ?: "Could not access the restore destination."
                    }
                }
            }
        }
    }

    val restorePicker = rememberLauncherForActivityResult(
        PickDocumentContract()
    ) { selection ->
        if (selection != null) {
            scope.launch {
                val result = withContext(Dispatchers.IO) {
                    runCatching {
                        SafPersistedGrant.persist(
                            resolver = context.contentResolver,
                            selection = selection,
                            requireRead = true
                        )
                    }
                }
                result.onSuccess { grant ->
                    pendingRestoreGrant = grant
                    pendingRestoreSelection = SafPickerSelection(grant.uri, grant.modeFlags)
                    operationStatus = "Choose where the restored files should be placed."
                    restoreDestinationPicker.launch(null)
                }.onFailure { failure ->
                    operationError = failure.message ?: "Could not read the selected backup."
                }
            }
        }
    }

    fun openBedrock() {
        bedrockLaunchError = null
        val launchIntent = activityContext.packageManager.getLaunchIntentForPackage(
            BedrockInstallationDetector.PACKAGE_NAME
        )
        if (launchIntent == null) {
            bedrockLaunchError = "Android could not find a launchable Minecraft activity. Check the installation again."
            return
        }
        try {
            activityContext.startActivity(launchIntent)
        } catch (_: ActivityNotFoundException) {
            bedrockLaunchError = "Minecraft is no longer available to open. Check the installation again."
        } catch (_: SecurityException) {
            bedrockLaunchError = "Android blocked the request to open Minecraft."
        }
    }

    suspend fun refreshBedrockStatus() {
        isCheckingBedrock = true
        bedrockCheckError = null
        bedrockLaunchError = null
        try {
            bedrockStatus = withContext(Dispatchers.IO) {
                operations.detectBedrockInstallation()
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            bedrockCheckError = failure.message ?: "Could not inspect the installed package."
        } finally {
            isCheckingBedrock = false
        }
    }

    LaunchedEffect(Unit) {
        refreshBedrockStatus()
        coreVersion = withContext(Dispatchers.IO) {
            NexoraNative.coreVersionOrNull()
        }

        val saved = readGrant(context)
        if (saved != null) {
            val restored = withContext(Dispatchers.IO) {
                runCatching {
                    val grant = SafPersistedGrant(
                        uriString = saved.first,
                        modeFlags = saved.second,
                        isTree = true
                    )
                    val count = SafTreeGateway(context, grant).listChildren().size
                    count
                }
            }
            restored.onSuccess { count ->
                isConnected = true
                rootEntryCount = count
                storageMessage = null
            }.onFailure {
                clearGrant(context)
                isConnected = false
                storageMessage = "Folder access expired. Select the folder again."
            }
        }
    }

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background
    ) { contentPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(contentPadding)
                .padding(horizontal = 22.dp, vertical = 24.dp),
            verticalArrangement = Arrangement.spacedBy(18.dp)
        ) {
            Header()
            HeroCard()
            SectionLabel("GAME DETECTION")
            BedrockCard(
                status = bedrockStatus,
                isChecking = isCheckingBedrock,
                error = bedrockCheckError,
                launchError = bedrockLaunchError,
                onOpen = ::openBedrock,
                onCheckAgain = { scope.launch { refreshBedrockStatus() } }
            )
            SectionLabel("YOUR LIBRARY")
            StorageCard(
                isConnected = isConnected,
                isLoading = isLoading,
                isBusy = isOperationRunning,
                rootEntryCount = rootEntryCount,
                message = storageMessage,
                onChooseFolder = { folderPicker.launch(null) },
                onDisconnect = {
                    scope.launch {
                        isLoading = true
                        withContext(Dispatchers.IO) {
                            readGrant(context)?.let { (uri, flags) ->
                                runCatching {
                                    context.contentResolver.releasePersistableUriPermission(
                                        android.net.Uri.parse(uri),
                                        flags
                                    )
                                }
                            }
                            clearGrant(context)
                        }
                        isConnected = false
                        rootEntryCount = 0
                        storageMessage = null
                        isLoading = false
                    }
                }
            )
            SectionLabel("PLATFORM CORE")
            CoreCard(coreVersion)
            OperationsCard(
                isConnected = isConnected,
                isBusy = isOperationRunning,
                status = operationStatus,
                result = operationResult,
                error = operationError,
                onCancel = {
                    activeCancellation?.cancel()
                    operationStatus = "Stopping after the current operation boundary…"
                },
                onInspectApk = {
                    apkPicker.launch(
                        arrayOf("application/vnd.android.package-archive", "application/octet-stream")
                    )
                },
                onCreateBackup = {
                    backupPicker.launch(
                        CreateDocumentRequest(
                            displayName = "nexora-backup-${System.currentTimeMillis()}.zip"
                        )
                    )
                },
                onVerifyBackup = {
                    verifyPicker.launch(arrayOf("application/zip", "application/octet-stream"))
                },
                onRestoreBackup = {
                    restorePicker.launch(arrayOf("application/zip", "application/octet-stream"))
                }
            )
            Text(
                text = "Offline-first foundation • Minecraft files remain under your control.",
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 4.dp, bottom = 12.dp)
            )
        }
    }
}

@Composable
private fun Header() {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(
                text = "NEXORA",
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.Bold,
                letterSpacing = MaterialTheme.typography.titleLarge.letterSpacing
            )
            Text(
                text = "ONE LAUNCHER. EVERY WORLD.",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        Surface(
            color = MaterialTheme.colorScheme.surfaceVariant,
            shape = RoundedCornerShape(50)
        ) {
            Text(
                text = "PRE-ALPHA",
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.primary,
                fontWeight = FontWeight.SemiBold
            )
        }
    }
}

@Composable
private fun HeroCard() {
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(26.dp),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surface
        )
    ) {
        Column(
            modifier = Modifier.padding(22.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Text(
                text = "YOUR WORLDS,\nONE LIBRARY.",
                style = MaterialTheme.typography.headlineMedium,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.onSurface
            )
            Text(
                text = "A home for your Minecraft Java and Bedrock installations, worlds and packs.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

@Composable
private fun BedrockCard(
    status: BedrockInstallationStatus?,
    isChecking: Boolean,
    error: String?,
    launchError: String?,
    onOpen: () -> Unit,
    onCheckAgain: () -> Unit
) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(22.dp),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceVariant
        )
    ) {
        Column(
            modifier = Modifier.padding(18.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Text(
                text = "Minecraft Bedrock Edition",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold
            )
            Text(
                text = when {
                    isChecking -> "Checking installed package metadata…"
                    error != null -> "Could not check this Android profile."
                    status is BedrockInstallationStatus.Installed -> "Installed"
                    status == BedrockInstallationStatus.NotDetected -> "Not detected on this Android profile"
                    else -> "Not checked"
                },
                style = MaterialTheme.typography.bodyMedium,
                color = if (status is BedrockInstallationStatus.Installed) {
                    Color(0xFF4D9A76)
                } else {
                    MaterialTheme.colorScheme.onSurfaceVariant
                },
                fontWeight = FontWeight.Medium
            )
            val installed = status as? BedrockInstallationStatus.Installed
            if (installed != null) {
                val versionName = installed.metadata.versionName
                    ?.takeIf { it.isNotBlank() } ?: "unknown"
                Text(
                    text = "Version $versionName • code ${installed.metadata.versionCode}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Button(
                    onClick = onOpen,
                    enabled = !isChecking,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text("Open Minecraft")
                }
            }
            if (error != null) {
                Text(
                    text = error,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error
                )
            }
            if (launchError != null) {
                Text(
                    text = launchError,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error
                )
            }
            OutlinedButton(
                onClick = onCheckAgain,
                enabled = !isChecking,
                modifier = Modifier.fillMaxWidth()
            ) {
                Text(if (isChecking) "Checking…" else "Check again")
            }
            Text(
                text = "Reads only the package ID and version metadata. It does not access Minecraft's private data or verify ownership. Opening the game happens only after you tap Open Minecraft.",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

@Composable
private fun SectionLabel(label: String) {
    Text(
        text = label,
        style = MaterialTheme.typography.labelLarge,
        color = MaterialTheme.colorScheme.primary,
        fontWeight = FontWeight.SemiBold,
        letterSpacing = MaterialTheme.typography.labelLarge.letterSpacing
    )
}

@Composable
private fun StorageCard(
    isConnected: Boolean,
    isLoading: Boolean,
    isBusy: Boolean,
    rootEntryCount: Int,
    message: String?,
    onChooseFolder: () -> Unit,
    onDisconnect: () -> Unit
) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(22.dp),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceVariant
        )
    ) {
        Column(
            modifier = Modifier.padding(18.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "Storage access",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold
                )
                Text(
                    text = if (isConnected) "CONNECTED" else "NOT CONNECTED",
                    style = MaterialTheme.typography.labelSmall,
                    color = if (isConnected) Color(0xFF4D9A76) else MaterialTheme.colorScheme.onSurfaceVariant,
                    fontWeight = FontWeight.Bold
                )
            }
            Text(
                text = when {
                    isLoading -> "Checking the selected folder…"
                    isConnected -> "$rootEntryCount items in the selected folder"
                    else -> "Choose a folder that you can access. Nexora stores only the permission you grant."
                },
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            if (message != null) {
                Text(
                    text = message,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error
                )
            }
            if (isLoading) {
                CircularProgressIndicator(
                    modifier = Modifier.height(24.dp),
                    strokeWidth = 2.dp
                )
            } else {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Button(
                        onClick = onChooseFolder,
                        enabled = !isBusy,
                        modifier = Modifier.weight(1f)
                    ) {
                        Text(if (isConnected) "Change folder" else "Choose folder")
                    }
                    if (isConnected) {
                        OutlinedButton(
                            onClick = onDisconnect,
                            enabled = !isBusy
                        ) {
                            Text("Disconnect")
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun CoreCard(coreVersion: String?) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(22.dp),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surface
        )
    ) {
        Column(
            modifier = Modifier.padding(18.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Text(
                text = "Rust Core",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold
            )
            Text(
                text = coreVersion ?: "Native bridge unavailable",
                style = MaterialTheme.typography.bodyMedium,
                color = if (coreVersion != null) {
                    MaterialTheme.colorScheme.primary
                } else {
                    MaterialTheme.colorScheme.error
                }
            )
            Text(
                text = "Backup, verification, restore and portable path validation.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

@Composable
private fun OperationsCard(
    isConnected: Boolean,
    isBusy: Boolean,
    status: String,
    result: String?,
    error: String?,
    onCancel: () -> Unit,
    onInspectApk: () -> Unit,
    onCreateBackup: () -> Unit,
    onVerifyBackup: () -> Unit,
    onRestoreBackup: () -> Unit
) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(22.dp),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surface
        )
    ) {
        Column(
            modifier = Modifier.padding(18.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Text(
                text = "Backup & restore",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold
            )
            Text(
                text = "Inspect an APK or split set, create a verified backup, verify an archive, or restore into a new folder.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Text(
                text = "PACKAGE INSPECTION",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.primary,
                fontWeight = FontWeight.SemiBold
            )
            OutlinedButton(
                onClick = onInspectApk,
                enabled = !isBusy,
                modifier = Modifier.fillMaxWidth()
            ) {
                Text("Inspect APK / split set")
            }
            Text(
                text = "Select the base APK and any splits. Nexora checks manifest roles, package/version/signing consistency and ABI hints; it does not certify installability or safety.",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Text(
                text = "BACKUP & RESTORE",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.primary,
                fontWeight = FontWeight.SemiBold
            )
            if (isBusy) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    CircularProgressIndicator(
                        modifier = Modifier.height(22.dp),
                        strokeWidth = 2.dp
                    )
                    OutlinedButton(onClick = onCancel) {
                        Text("Cancel")
                    }
                }
            }
            Text(
                text = status,
                style = MaterialTheme.typography.bodyMedium,
                color = if (error != null) MaterialTheme.colorScheme.error
                else MaterialTheme.colorScheme.onSurface
            )
            if (result != null) {
                Text(
                    text = result,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.primary
                )
            }
            if (error != null) {
                Text(
                    text = error,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error
                )
            }
            Button(
                onClick = onCreateBackup,
                enabled = isConnected && !isBusy,
                modifier = Modifier.fillMaxWidth()
            ) {
                Text("Create backup from selected folder")
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                OutlinedButton(
                    onClick = onVerifyBackup,
                    enabled = !isBusy,
                    modifier = Modifier.weight(1f)
                ) {
                    Text("Verify backup")
                }
                OutlinedButton(
                    onClick = onRestoreBackup,
                    enabled = !isBusy,
                    modifier = Modifier.weight(1f)
                ) {
                    Text("Restore backup")
                }
            }
        }
    }
}

private fun saveGrant(context: Context, uriString: String, modeFlags: Int) {
    context.getSharedPreferences(STORAGE_PREFS, Context.MODE_PRIVATE)
        .edit()
        .putString(TREE_URI_KEY, uriString)
        .putInt(TREE_FLAGS_KEY, modeFlags)
        .apply()
}

private fun readGrant(context: Context): Pair<String, Int>? {
    val preferences = context.getSharedPreferences(STORAGE_PREFS, Context.MODE_PRIVATE)
    val uri = preferences.getString(TREE_URI_KEY, null) ?: return null
    return uri to preferences.getInt(TREE_FLAGS_KEY, 0)
}

private fun clearGrant(context: Context) {
    context.getSharedPreferences(STORAGE_PREFS, Context.MODE_PRIVATE)
        .edit()
        .remove(TREE_URI_KEY)
        .remove(TREE_FLAGS_KEY)
        .apply()
}
