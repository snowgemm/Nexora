package com.snowgemm.nexora.ui.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.snowgemm.nexora.packages.BedrockInstallationStatus
import com.snowgemm.nexora.packages.BedrockWorldScanner
import com.snowgemm.nexora.packages.BedrockWorldSummary

@Composable
internal fun BedrockCard(
    status: BedrockInstallationStatus?,
    isChecking: Boolean,
    isBusy: Boolean,
    error: String?,
    isInspectingSource: Boolean,
    sourceStatus: String?,
    sourceError: String?,
    launchError: String?,
    onLaunchMinecraft: () -> Unit,
    onInspectSource: () -> Unit,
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
                    onClick = onLaunchMinecraft,
                    enabled = !isChecking && !isBusy && !isInspectingSource,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text("Play Minecraft")
                }
                Text(
                    text = "Opens the installed Minecraft app. The game runs separately; Nexora's in-process Bedrock runtime is still under development.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                if (launchError != null) {
                    Text(
                        text = launchError,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error
                    )
                }
                if (isInspectingSource) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        CircularProgressIndicator(
                            modifier = Modifier.height(20.dp),
                            strokeWidth = 2.dp
                        )
                        Text("Inspecting installed APKs — no game files are copied.")
                    }
                } else {
                    OutlinedButton(
                        onClick = onInspectSource,
                        enabled = !isChecking && !isBusy,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text("Inspect installed source (no copy)")
                    }
                }
            }
            if (status == BedrockInstallationStatus.NotDetected) {
                Text(
                    text = "Install Minecraft Bedrock on this Android profile first. Nexora can launch the installed game; it does not include or download the game itself.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            if (error != null) {
                Text(
                    text = error,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error
                )
            }
            if (sourceStatus != null) {
                Text(
                    text = sourceStatus,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            if (sourceError != null) {
                Text(
                    text = sourceError,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error
                )
            }
            OutlinedButton(
                onClick = onCheckAgain,
                enabled = !isChecking && !isInspectingSource && !isBusy,
                modifier = Modifier.fillMaxWidth()
            ) {
                Text(if (isChecking) "Checking…" else "Check again")
            }
            Text(
                text = "Nexora inspects the installed base/split APK paths in place. It does not copy or download the game, read Minecraft private data, or verify purchase/licensing. The in-process runtime adapter is still under development.",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}
@Composable
internal fun BedrockWorldsCard(
    isConnected: Boolean,
    isConnecting: Boolean,
    isDisconnecting: Boolean,
    isScanning: Boolean,
    isBusy: Boolean,
    worlds: List<BedrockWorldSummary>,
    status: String?,
    folderError: String?,
    scanError: String?,
    onChooseFolder: () -> Unit,
    onDisconnect: () -> Unit,
    onScan: () -> Unit,
    onImportWorld: () -> Unit,
    onExportWorld: (BedrockWorldSummary) -> Unit,
    onCancel: () -> Unit
) {
    var searchQuery by rememberSaveable { mutableStateOf("") }
    var sortDescending by rememberSaveable { mutableStateOf(false) }
    var showStorageAccessHelp by rememberSaveable { mutableStateOf(false) }
    val filteredWorlds = BedrockWorldScanner.searchAndSort(
        worlds = worlds,
        query = searchQuery,
        descending = sortDescending
    )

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
                text = "Bedrock worlds",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold
            )
            Text(
                text = if (isConnected) {
                    "A user-selected worlds folder is connected."
                } else {
                    "Choose an accessible folder that directly contains your world folders."
                },
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Button(
                    onClick = onChooseFolder,
                    enabled = !isConnecting && !isDisconnecting && !isScanning && !isBusy,
                    modifier = Modifier.weight(1f)
                ) {
                    Text(if (isConnecting) "Connecting…" else if (isConnected) "Change folder" else "Choose folder")
                }
                if (isConnected) {
                    OutlinedButton(
                        onClick = onDisconnect,
                        enabled = !isConnecting && !isDisconnecting && !isScanning && !isBusy
                    ) {
                        Text(if (isDisconnecting) "Disconnecting…" else "Disconnect")
                    }
                }
            }
            if (isConnected && !isScanning) {
                Button(
                    onClick = onScan,
                    enabled = !isConnecting && !isDisconnecting && !isBusy,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text("Scan worlds")
                }
                OutlinedButton(
                    onClick = onImportWorld,
                    enabled = !isConnecting && !isDisconnecting && !isBusy,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text("Import .mcworld")
                }
            }
            if (isScanning) {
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
                        Text("Cancel scan")
                    }
                }
            }
            if (status != null) {
                Text(
                    text = status,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            if (folderError != null || scanError != null) {
                Text(
                    text = folderError ?: scanError.orEmpty(),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error
                )
            }
            if (worlds.isNotEmpty()) {
                OutlinedTextField(
                    value = searchQuery,
                    onValueChange = { searchQuery = it },
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true,
                    label = { Text("Search worlds") }
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "${filteredWorlds.size} of ${worlds.size} worlds",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    TextButton(onClick = { sortDescending = !sortDescending }) {
                        Text(if (sortDescending) "Sort: Z–A" else "Sort: A–Z")
                    }
                }
            }
            if (worlds.isNotEmpty() && filteredWorlds.isEmpty()) {
                Text(
                    text = "No worlds match this search.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            filteredWorlds.take(12).forEach { world ->
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(
                        text = world.displayName,
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Medium
                    )
                    val metadata = buildList {
                        if (world.hasWorldIcon) add("Icon")
                        if (world.hasBehaviorPacks) add("Behavior packs")
                        if (world.hasResourcePacks) add("Resource packs")
                    }.joinToString(" • ")
                    if (metadata.isNotEmpty()) {
                        Text(
                            text = metadata,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    if (world.folderName != world.displayName) {
                        Text(
                            text = "Folder: ${world.folderName}",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    OutlinedButton(
                        onClick = { onExportWorld(world) },
                        enabled = isConnected && !isScanning && !isDisconnecting && !isBusy,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text("Export .mcworld")
                    }
                }
            }
            if (filteredWorlds.size > 12) {
                Text(
                    text = "Showing 12 of ${filteredWorlds.size} matches. Refine your search to narrow the list.",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            Text(
                text = "Nexora validates .mcworld archives and never changes the source world during export. Choose a worlds folder that the system picker allows.",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Text(
                text = "Android 11+ (API 30+) hides Android/data and Android/obb in the system folder picker. This is an Android restriction, not a missing Nexora permission.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            TextButton(
                onClick = { showStorageAccessHelp = true },
                modifier = Modifier.fillMaxWidth()
            ) {
                Text("Why can't I choose Android/data?")
            }
            if (showStorageAccessHelp) {
                AlertDialog(
                    onDismissRequest = { showStorageAccessHelp = false },
                    title = { Text("Android protects app-specific folders") },
                    text = {
                        Text(
                            "Since Android 11 (API 30), the system folder picker cannot grant access to Android/data or Android/obb. " +
                                "All files access does not unlock another app's app-specific folder.\n\n" +
                                "When Minecraft stores a world in its private app storage, use Minecraft's world export option " +
                                "when available to create a .mcworld archive. Then import that archive into a destination folder " +
                                "that is accessible to both Nexora and Minecraft."
                        )
                    },
                    confirmButton = {
                        TextButton(onClick = { showStorageAccessHelp = false }) {
                            Text("Got it")
                        }
                    }
                )
            }
        }
    }
}
