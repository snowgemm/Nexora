package com.snowgemm.nexora.ui.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.snowgemm.nexora.storage.shizuku.ShizukuProbeLocation
import com.snowgemm.nexora.storage.shizuku.ShizukuStorageUiState

@Composable
internal fun ShizukuStorageCard(
    state: ShizukuStorageUiState,
    onRefresh: () -> Unit,
    onRequestPermission: () -> Unit,
    onConfirmPermissionRationale: () -> Unit,
    onDismissPermissionRationale: () -> Unit,
    onProbe: () -> Unit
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
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "Shizuku (optional)",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold
                )
                Text(
                    text = when {
                        !state.binderAvailable -> "NOT RUNNING"
                        !state.permissionGranted -> "NOT GRANTED"
                        state.serverUid == 0 -> "ROOT"
                        state.serverUid == 2000 -> "SHELL"
                        else -> "CONNECTED"
                    },
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.primary,
                    fontWeight = FontWeight.Bold
                )
            }

            Text(
                text = when {
                    !state.binderAvailable ->
                        "Start Shizuku or Sui in its own app. Nexora will not start it or request access automatically."
                    !state.permissionGranted ->
                        "Shizuku is available, but Nexora has not been granted its separate Shizuku permission."
                    state.serverUid == 0 ->
                        "Connected through a root-backed service. This probe still checks only the two fixed Minecraft world locations."
                    state.serverUid == 2000 ->
                        "Connected through the ADB shell identity (UID 2000). Access to Android/data depends on this device and Android build."
                    else ->
                        "Connected. The current service identity is UID ${state.serverUid ?: "unknown"}."
                },
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            if (state.isConnecting || state.isChecking) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    CircularProgressIndicator()
                    Text(
                        text = if (state.isConnecting) "Connecting to Shizuku…" else "Checking folder access…",
                        style = MaterialTheme.typography.bodySmall
                    )
                }
            }

            if (state.message != null) {
                Text(
                    text = state.message,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

            when {
                !state.binderAvailable -> {
                    OutlinedButton(
                        onClick = onRefresh,
                        enabled = !state.isConnecting && !state.isChecking,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text("Refresh Shizuku status")
                    }
                }
                !state.permissionGranted -> {
                    Button(
                        onClick = onRequestPermission,
                        enabled = !state.isConnecting && !state.isChecking,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text("Grant Shizuku permission")
                    }
                }
                else -> {
                    Button(
                        onClick = onProbe,
                        enabled = !state.isConnecting && !state.isChecking,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text("Test Minecraft folder access")
                    }
                }
            }

            state.report?.let { report ->
                Text(
                    text = when (report.serviceUid) {
                        0 -> "Probe identity: root (UID 0)"
                        2000 -> "Probe identity: ADB shell (UID 2000)"
                        else -> "Probe identity: UID ${report.serviceUid}"
                    },
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.primary,
                    fontWeight = FontWeight.SemiBold
                )
                ProbeLocationRow(
                    title = "Minecraft app-specific worlds",
                    location = report.locations.firstOrNull { it.id == "minecraft_app_external" }
                )
                ProbeLocationRow(
                    title = "Legacy shared worlds",
                    location = report.locations.firstOrNull { it.id == "minecraft_legacy_external" }
                )
                Text(
                    text = "This probe checks directory metadata and world markers only. It does not open world files, copy, modify, or delete anything.",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }

    if (state.showPermissionRationale) {
        AlertDialog(
            onDismissRequest = onDismissPermissionRationale,
            title = { Text("Allow Shizuku access?") },
            text = {
                Text(
                    "Shizuku runs Nexora's probe under the identity provided by Shizuku or Sui. " +
                        "Nexora will use it only to inspect two fixed Minecraft worlds-folder locations. " +
                        "The check is read-only; it will not copy, change, or delete files. " +
                        "You can cancel and continue using SAF."
                )
            },
            confirmButton = {
                TextButton(onClick = onConfirmPermissionRationale) {
                    Text("Continue")
                }
            },
            dismissButton = {
                TextButton(onClick = onDismissPermissionRationale) {
                    Text("Cancel")
                }
            }
        )
    }
}

@Composable
private fun ProbeLocationRow(
    title: String,
    location: ShizukuProbeLocation?
) {
    Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
        Text(
            text = title,
            style = MaterialTheme.typography.bodyMedium,
            fontWeight = FontWeight.Medium
        )
        val status = when {
            location == null -> "No result"
            !location.exists -> "Not found or not visible to this service identity"
            !location.isDirectory -> "The path exists but is not a directory"
            !location.readable -> "The directory is not readable"
            !location.listable -> "The directory exists, but Android denied listing it"
            location.worldCandidates > 0 ->
                "Readable • ${location.worldCandidates} world candidate(s) found"
            else -> "Readable • no world candidates found in ${location.entryCount} direct entries"
        }
        Text(
            text = status,
            style = MaterialTheme.typography.bodySmall,
            color = if (location?.listable == true) {
                MaterialTheme.colorScheme.primary
            } else {
                MaterialTheme.colorScheme.onSurfaceVariant
            }
        )
        if (location?.truncated == true) {
            Text(
                text = "Only the first 512 entries were inspected.",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}
