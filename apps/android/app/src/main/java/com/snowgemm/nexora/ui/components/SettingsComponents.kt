package com.snowgemm.nexora.ui.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp

@Composable
internal fun StorageAccessSection(
    libraryFolderGranted: Boolean,
    worldsFolderGranted: Boolean
) {
    SectionLabel("STORAGE ACCESS")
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
            StorageStatusRow(
                label = "Library folder (SAF)",
                connected = libraryFolderGranted
            )
            StorageStatusRow(
                label = "Bedrock worlds folder (SAF)",
                connected = worldsFolderGranted
            )
            Text(
                text = "Nexora uses Android's Storage Access Framework: you choose folders " +
                    "with the system picker and access persists until you or Android revokes it. " +
                    "SAF is the default and only storage provider Nexora uses. If Android revokes " +
                    "a grant in the background, reconnect the folder here or on its card.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Text(
                text = "Android 11+ cannot grant any app access to Android/data or Android/obb " +
                    "through the folder picker. Nexora does not request All files access " +
                    "(MANAGE_EXTERNAL_STORAGE) and does not use Shizuku or root — neither would " +
                    "unlock another app's private data. For Minecraft worlds stored there, export " +
                    "a .mcworld from Minecraft and import that file instead.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

@Composable
private fun StorageStatusRow(label: String, connected: Boolean) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurface
        )
        Text(
            text = if (connected) "GRANTED" else "NOT GRANTED",
            style = MaterialTheme.typography.labelSmall,
            color = if (connected) Color(0xFF4D9A76) else MaterialTheme.colorScheme.onSurfaceVariant,
            fontWeight = FontWeight.Bold
        )
    }
}

@Composable
internal fun DiagnosticsSection(
    status: String?,
    error: String?,
    onExport: () -> Unit
) {
    SectionLabel("DIAGNOSTICS")
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(22.dp),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surface
        )
    ) {
        Column(
            modifier = Modifier.padding(18.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Text(
                text = "Export an offline diagnostics report: app and device versions, storage " +
                    "grant status, the latest operation result, and tails of local crash reports. " +
                    "Paths and content URIs are redacted, the report contains no world data, and " +
                    "nothing is uploaded — it is written only to the file you choose.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            OutlinedButton(
                onClick = onExport,
                modifier = Modifier.fillMaxWidth()
            ) {
                Text("Export diagnostics report")
            }
            status?.let { message ->
                Text(
                    text = message,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.primary
                )
            }
            error?.let { message ->
                Text(
                    text = message,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error
                )
            }
        }
    }
}
