package com.snowgemm.nexora.ui.components

import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.TextButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.snowgemm.nexora.R
import com.snowgemm.nexora.ui.SetupGuideProgress

@Composable
internal fun Header() {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Image(
                painter = painterResource(R.drawable.ic_nexora_mark),
                contentDescription = null,
                modifier = Modifier.height(42.dp)
            )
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
internal fun HeroCard() {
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
internal fun SectionLabel(label: String) {
    Text(
        text = label,
        style = MaterialTheme.typography.labelLarge,
        color = MaterialTheme.colorScheme.primary,
        fontWeight = FontWeight.SemiBold,
        letterSpacing = MaterialTheme.typography.labelLarge.letterSpacing
    )
}

@Composable
internal fun StorageCard(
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
                    else -> "Choose a folder Nexora can access. This grant is limited to that folder; it does not expose Minecraft’s Android/data directory."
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
internal fun CoreCard(coreVersion: String?) {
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
internal fun OperationsCard(
    isConnected: Boolean,
    isBusy: Boolean,
    installPermissionRequired: Boolean,
    status: String,
    result: String?,
    error: String?,
    onCancel: () -> Unit,
    onInspectApk: () -> Unit,
    onInstallApkSet: () -> Unit,
    onRequestInstallPermission: () -> Unit,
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
                text = "Inspect APK metadata, update an existing Minecraft Bedrock installation from a matching signed split set, create a verified backup, verify an archive, or restore into a new folder.",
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
                text = "Inspect APK metadata and split consistency. Updates require the official Minecraft Bedrock package and the same current signer as the installed game.",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            OutlinedButton(
                onClick = onInstallApkSet,
                enabled = !isBusy,
                modifier = Modifier.fillMaxWidth()
            ) {
                Text("Update Minecraft Bedrock")
            }
            if (installPermissionRequired) {
                Text(
                    text = "Android requires you to allow Nexora as an install source. This is a separate Android setting and can be revoked at any time.",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                OutlinedButton(
                    onClick = onRequestInstallPermission,
                    enabled = !isBusy,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text("Open install permission settings")
                }
            }
            Text(
                text = "Android checks the Minecraft package again and asks you to confirm. Other APKs remain inspection-only. Nexora checks the installed game's signer and never installs a fresh or mismatched package.",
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

@Composable
internal fun FirstRunSetupCard(
    progress: SetupGuideProgress,
    minecraftStatus: String,
    isCheckingMinecraft: Boolean,
    isBusy: Boolean,
    onCheckMinecraft: () -> Unit,
    onChooseWorldsFolder: () -> Unit,
    onChooseBackupSource: () -> Unit,
    onCreateFirstBackup: () -> Unit,
    onDismiss: () -> Unit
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
                Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                    Text(
                        text = "First-run setup",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold
                    )
                    Text(
                        text = "${progress.completedSteps} of ${progress.totalSteps} setup steps complete",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Surface(
                    color = MaterialTheme.colorScheme.surface,
                    shape = RoundedCornerShape(50)
                ) {
                    Text(
                        text = "${(progress.fraction * 100).toInt()}%",
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.primary,
                        fontWeight = FontWeight.Bold
                    )
                }
            }
            LinearProgressIndicator(
                progress = { progress.fraction },
                modifier = Modifier.fillMaxWidth()
            )

            SetupGuideStep(
                title = "Minecraft Bedrock",
                detail = minecraftStatus,
                action = if (progress.gameDetectionChecked) "Check again" else "Check now",
                isComplete = progress.gameDetectionChecked,
                completedLabel = "CHECKED",
                enabled = !isBusy && !isCheckingMinecraft,
                onClick = onCheckMinecraft
            )
            SetupGuideStep(
                title = "World library folder",
                detail = if (progress.worldsFolderConnected) {
                    "A user-selected folder is connected."
                } else {
                    "Choose the folder that directly contains your Bedrock world folders."
                },
                action = if (progress.worldsFolderConnected) "Change" else "Choose",
                isComplete = progress.worldsFolderConnected,
                completedLabel = "CONNECTED",
                enabled = !isBusy,
                onClick = onChooseWorldsFolder
            )
            SetupGuideStep(
                title = "Backup source folder",
                detail = if (progress.backupSourceConnected) {
                    "A readable source folder is connected."
                } else {
                    "Choose a folder whose contents you want Nexora to back up."
                },
                action = if (progress.backupSourceConnected) "Change" else "Choose",
                isComplete = progress.backupSourceConnected,
                completedLabel = "CONNECTED",
                enabled = !isBusy,
                onClick = onChooseBackupSource
            )

            if (progress.backupSourceConnected) {
                Button(
                    onClick = onCreateFirstBackup,
                    enabled = !isBusy,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text("Create first backup")
                }
            }
            Text(
                text = "Access is limited to the folders you select. Android/data and Android/obb remain restricted; Nexora does not bypass Android storage rules.",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            TextButton(
                onClick = onDismiss,
                modifier = Modifier.align(Alignment.End)
            ) {
                Text("Hide setup guide")
            }
        }
    }
}

@Composable
private fun SetupGuideStep(
    title: String,
    detail: String,
    action: String,
    isComplete: Boolean,
    completedLabel: String,
    enabled: Boolean,
    onClick: () -> Unit
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(3.dp)
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.SemiBold
            )
            Text(
                text = detail,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Text(
                text = if (isComplete) completedLabel else "SETUP NEEDED",
                style = MaterialTheme.typography.labelSmall,
                color = if (isComplete) MaterialTheme.colorScheme.primary
                else MaterialTheme.colorScheme.onSurfaceVariant,
                fontWeight = FontWeight.SemiBold
            )
        }
        OutlinedButton(
            onClick = onClick,
            enabled = enabled
        ) {
            Text(action)
        }
    }
}



@Composable
internal fun RuntimePrototypeCard(onOpen: () -> Unit) {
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
                text = "GameActivity host",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold
            )
            Text(
                text = "A native surface/input/lifecycle test. This prototype does not launch Minecraft yet.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            OutlinedButton(
                onClick = onOpen,
                modifier = Modifier.fillMaxWidth()
            ) {
                Text("Open runtime test")
            }
        }
    }
}
