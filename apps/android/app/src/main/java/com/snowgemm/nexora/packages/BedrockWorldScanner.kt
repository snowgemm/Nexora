package com.snowgemm.nexora.packages

import java.util.Locale

internal data class BedrockWorldChild(
    val displayName: String,
    val isDirectory: Boolean,
    val isVirtualDocument: Boolean = false
)

internal data class BedrockWorldSummary(
    val folderName: String,
    val displayName: String,
    val hasWorldIcon: Boolean,
    val hasBehaviorPacks: Boolean,
    val hasResourcePacks: Boolean
)

internal data class BedrockWorldScanReport(
    val worlds: List<BedrockWorldSummary>,
    val scannedFolders: Int,
    val skippedFolders: Int
)

internal object BedrockWorldScanner {
    const val MAX_ROOT_ENTRIES = 5_000
    const val MAX_WORLD_FOLDERS_TO_SCAN = 256
    const val MAX_CHILD_ENTRIES_PER_WORLD = 2_048
    const val MAX_LEVEL_NAME_BYTES = 4_096
    private const val MAX_DISPLAY_NAME_LENGTH = 80

    fun identify(
        folderName: String,
        children: List<BedrockWorldChild>
    ): BedrockWorldSummary? {
        val files = children.asSequence()
            .filterNot { it.isDirectory || it.isVirtualDocument }
            .map { it.displayName.lowercase(Locale.ROOT) }
            .toSet()
        val directories = children.asSequence()
            .filter { it.isDirectory && !it.isVirtualDocument }
            .map { it.displayName.lowercase(Locale.ROOT) }
            .toSet()

        if ("level.dat" !in files || "db" !in directories) return null

        val safeFolderName = folderName.ifBlank { "Unnamed world folder" }
        return BedrockWorldSummary(
            folderName = safeFolderName,
            displayName = safeFolderName,
            hasWorldIcon = "world_icon.jpeg" in files,
            hasBehaviorPacks = "behavior_packs" in directories,
            hasResourcePacks = "resource_packs" in directories
        )
    }

    fun searchAndSort(
        worlds: List<BedrockWorldSummary>,
        query: String,
        descending: Boolean = false
    ): List<BedrockWorldSummary> {
        val normalizedQuery = query.trim().lowercase(Locale.ROOT)
        val sorted = worlds.asSequence()
            .filter { world ->
                normalizedQuery.isEmpty() ||
                    world.displayName.lowercase(Locale.ROOT).contains(normalizedQuery) ||
                    world.folderName.lowercase(Locale.ROOT).contains(normalizedQuery)
            }
            .sortedWith(
                compareBy<BedrockWorldSummary> { it.displayName.lowercase(Locale.ROOT) }
                    .thenBy { it.folderName.lowercase(Locale.ROOT) }
            )
            .toList()
        return if (descending) sorted.asReversed() else sorted
    }

    fun readDisplayName(bytes: ByteArray, fallback: String): String {
        require(bytes.size <= MAX_LEVEL_NAME_BYTES) {
            "World name metadata exceeds the supported 4 KiB limit"
        }
        val firstLine = bytes.toString(Charsets.UTF_8).substringBefore('\n')
        val normalized = firstLine
            .replace("\r", "")
            .replace("\u0000", "")
            .filter { it >= ' ' && it != '\u007f' }
            .trim()
            .take(MAX_DISPLAY_NAME_LENGTH)
        return normalized.ifBlank { fallback.ifBlank { "Unnamed world" } }
    }
}
