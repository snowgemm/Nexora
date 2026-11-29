package com.snowgemm.nexora.ui

import android.content.Context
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
import com.snowgemm.nexora.core.NexoraNative
import com.snowgemm.nexora.saf.PickTreeContract
import com.snowgemm.nexora.saf.SafPersistedGrant
import com.snowgemm.nexora.saf.SafTreeGateway
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private const val STORAGE_PREFS = "nexora_storage"
private const val TREE_URI_KEY = "tree_uri"
private const val TREE_FLAGS_KEY = "tree_flags"

@Composable
fun NexoraApp() {
    val context = LocalContext.current.applicationContext
    val scope = rememberCoroutineScope()

    var isLoading by remember { mutableStateOf(false) }
    var isConnected by remember { mutableStateOf(false) }
    var rootEntryCount by remember { mutableIntStateOf(0) }
    var storageMessage by remember { mutableStateOf<String?>(null) }
    var coreVersion by remember { mutableStateOf<String?>(null) }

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
                    // Keep the previously saved folder active if a replacement selection fails.
                    storageMessage = failure.message ?: "Could not read the selected folder."
                }
                isLoading = false
            }
        }
    }

    LaunchedEffect(Unit) {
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
            SectionLabel("YOUR LIBRARY")
            StorageCard(
                isConnected = isConnected,
                isLoading = isLoading,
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
            RecentOperationsCard()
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
                        modifier = Modifier.weight(1f)
                    ) {
                        Text(if (isConnected) "Change folder" else "Choose folder")
                    }
                    if (isConnected) {
                        OutlinedButton(onClick = onDisconnect) {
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
                text = "Portable validation and file-safety logic.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

@Composable
private fun RecentOperationsCard() {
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
                text = "Recent activity",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold
            )
            Text(
                text = "No operations yet",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Text(
                text = "Backup, restore and pack management will appear here as they are integrated.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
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
