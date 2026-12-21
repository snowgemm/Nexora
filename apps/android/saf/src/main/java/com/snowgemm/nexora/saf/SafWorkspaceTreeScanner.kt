package com.snowgemm.nexora.saf

import android.os.CancellationSignal
import java.io.File
import java.io.IOException
import java.util.Locale

internal data class SafWorkspaceEntry(
    val file: File,
    val relativePath: String,
    val isDirectory: Boolean,
    val sizeBytes: Long
)

internal data class SafWorkspaceTree(
    val entries: List<SafWorkspaceEntry>,
    val fileCount: Int,
    val totalBytes: Long
)

/** Preflights a private workspace before any document is created in a SAF provider. */
internal object SafWorkspaceTreeScanner {
    fun scan(
        sourceDirectory: File,
        workspaceBase: File,
        limits: SafImportLimits,
        cancellationSignal: CancellationSignal? = null
    ): SafWorkspaceTree {
        limits.validate()
        val canonicalBase = workspaceBase.canonicalFile
        val root = sourceDirectory.canonicalFile
        val basePrefix = canonicalBase.path + File.separator

        // Compare canonical paths only: on Android the app data root itself is
        // reached through the /data/user/0 symlink, so absolute and canonical
        // paths legitimately differ for every directory. Escapes are still
        // rejected here (canonical prefix) and per child in walk().
        if (!canonicalBase.isDirectory ||
            !root.path.startsWith(basePrefix) ||
            !root.isDirectory
        ) {
            throw IOException("Restore source must be a real directory inside Nexora's private workspace")
        }

        val state = ScanState(limits)
        cancellationSignal?.throwIfCanceled()
        walk(root, emptyList(), 0, canonicalBase, state, cancellationSignal)
        return SafWorkspaceTree(
            entries = state.entries,
            fileCount = state.fileCount,
            totalBytes = state.totalBytes
        )
    }

    private fun walk(
        directory: File,
        parentSegments: List<String>,
        depth: Int,
        workspaceBase: File,
        state: ScanState,
        cancellationSignal: CancellationSignal?
    ) {
        if (depth > state.limits.maxDepth) {
            throw IOException("Restore source exceeded the configured directory depth")
        }
        val children = directory.listFiles()?.sortedBy { it.name }
            ?: throw IOException("Could not list restore source directory")

        for (child in children) {
            cancellationSignal?.throwIfCanceled()
            val absolute = child.absoluteFile
            val canonical = child.canonicalFile
            val basePrefix = workspaceBase.path + File.separator
            if (canonical.path != absolute.path || !canonical.path.startsWith(basePrefix)) {
                throw IOException("Restore source contains a symbolic link or escaped workspace path")
            }

            val name = try {
                PortableDocumentName.validateSegment(child.name)
            } catch (failure: IllegalArgumentException) {
                throw IOException("Restore source contains an invalid document name", failure)
            }
            val segments = parentSegments + name
            val relativePath = try {
                PortableDocumentName.validateRelativePath(segments)
            } catch (failure: IllegalArgumentException) {
                throw IOException("Restore source contains a non-portable relative path", failure)
            }
            if (state.entries.size >= state.limits.maxEntries) {
                throw SafTransferEntryLimitException(relativePath, state.limits.maxEntries)
            }

            val key = relativePath.lowercase(Locale.ROOT)
            if (!state.seenPaths.add(key)) {
                throw IOException("Restore source contains duplicate or case-colliding names")
            }

            if (child.isDirectory) {
                state.entries += SafWorkspaceEntry(
                    file = child,
                    relativePath = relativePath,
                    isDirectory = true,
                    sizeBytes = 0L
                )
                walk(child, segments, depth + 1, workspaceBase, state, cancellationSignal)
                continue
            }

            if (!child.isFile) {
                throw IOException("Restore source contains an unsupported filesystem entry")
            }
            val size = child.length()
            if (size > state.limits.maxFileBytes) {
                throw SafTransferLimitException(relativePath, state.limits.maxFileBytes)
            }
            val remainingTotal = state.limits.maxTotalBytes - state.totalBytes
            if (size > remainingTotal) {
                throw SafTransferLimitException(relativePath, state.limits.maxTotalBytes)
            }
            val newTotal = state.totalBytes + size
            if (newTotal > state.limits.maxTotalBytes) {
                throw SafTransferLimitException(relativePath, state.limits.maxTotalBytes)
            }
            if (state.fileCount >= state.limits.maxFiles) {
                throw SafTransferEntryLimitException(relativePath, state.limits.maxFiles)
            }

            state.totalBytes = newTotal
            state.fileCount += 1
            state.entries += SafWorkspaceEntry(
                file = child,
                relativePath = relativePath,
                isDirectory = false,
                sizeBytes = size
            )
        }
    }

    private class ScanState(val limits: SafImportLimits) {
        val entries = ArrayList<SafWorkspaceEntry>()
        val seenPaths = HashSet<String>()
        var fileCount = 0
        var totalBytes = 0L
    }
}
