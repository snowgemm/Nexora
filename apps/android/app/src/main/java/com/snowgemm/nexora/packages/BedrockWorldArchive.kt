package com.snowgemm.nexora.packages

import android.os.CancellationSignal
import com.snowgemm.nexora.saf.PortableDocumentName
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.FilterOutputStream
import java.io.IOException
import java.io.OutputStream
import java.util.Locale
import java.util.zip.Deflater
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

internal data class BedrockWorldArchiveReport(
    val fileCount: Int,
    val directoryCount: Int,
    val totalSizeBytes: Long,
    val archiveSizeBytes: Long
)

/**
 * Creates portable .mcworld files from a private SAF staging directory.
 *
 * Source files are bounded, path-validated, checked for symlinks and copied
 * into a new archive. It never edits the original world tree.
 */
internal object BedrockWorldArchive {
    const val MAX_ARCHIVE_BYTES = 1024L * 1024 * 1024
    const val MAX_TOTAL_BYTES = 3L * 1024 * 1024 * 1024
    private const val MAX_FILE_BYTES = 1024L * 1024 * 1024
    private const val MAX_ENTRIES = 50_000
    private const val MAX_DEPTH = 128
    private const val BUFFER_SIZE = 64 * 1024

    fun validateWorldDirectory(directory: File) {
        if (!directory.isDirectory) {
            throw IOException("The selected folder is not a Bedrock world directory.")
        }
        val absoluteRoot = directory.absoluteFile
        val canonicalRoot = directory.canonicalFile
        if (absoluteRoot.path != canonicalRoot.path) {
            throw IOException("The world directory resolves through a symbolic link.")
        }

        val levelData = File(canonicalRoot, "level.dat")
        val database = File(canonicalRoot, "db")
        requireSafeChild(canonicalRoot, levelData)
        requireSafeChild(canonicalRoot, database)
        if (!levelData.isFile || levelData.length() <= 0L || !database.isDirectory) {
            throw IOException("This is not a complete Bedrock world: level.dat and db/ are required.")
        }
        val databaseFiles = database.listFiles()
            ?: throw IOException("Could not read the Bedrock world database directory.")
        if (databaseFiles.none { it.isFile }) {
            throw IOException("The Bedrock world database directory contains no data files.")
        }
    }

    fun readWorldDisplayName(directory: File, fallback: String): String {
        val metadata = File(directory, "levelname.txt")
        if (!metadata.exists()) return fallback
        return try {
            requireSafeChild(directory.canonicalFile, metadata)
            if (!metadata.isFile || metadata.length() !in 0..BedrockWorldScanner.MAX_LEVEL_NAME_BYTES.toLong()) {
                return fallback
            }
            val bytes = ByteArray(BedrockWorldScanner.MAX_LEVEL_NAME_BYTES + 1)
            var count = 0
            FileInputStream(metadata).use { input ->
                while (count < bytes.size) {
                    val read = input.read(bytes, count, bytes.size - count)
                    if (read < 0) break
                    if (read == 0) {
                        val single = input.read()
                        if (single < 0) break
                        bytes[count++] = single.toByte()
                    } else {
                        count += read
                    }
                }
            }
            if (count > BedrockWorldScanner.MAX_LEVEL_NAME_BYTES) fallback
            else BedrockWorldScanner.readDisplayName(bytes.copyOf(count), fallback)
        } catch (_: Exception) {
            fallback
        }
    }

    fun suggestedFileName(worldName: String): String = safeName(worldName) + ".mcworld"

    fun estimateArchiveBytes(uncompressedBytes: Long, fileCount: Int): Long {
        require(uncompressedBytes >= 0L) { "Uncompressed world size cannot be negative." }
        require(fileCount >= 0) { "World file count cannot be negative." }
        val baseBytes = uncompressedBytes.coerceAtMost(MAX_ARCHIVE_BYTES)
        val overhead = uncompressedBytes / 100L + fileCount.toLong() * 512L + 1024L * 1024L
        val estimated = if (baseBytes > Long.MAX_VALUE - overhead) {
            Long.MAX_VALUE
        } else {
            baseBytes + overhead
        }
        return estimated.coerceAtMost(MAX_ARCHIVE_BYTES)
    }

    fun uniqueFolderName(worldName: String, existingNames: Collection<String>): String {
        val base = safeName(worldName)
        val existing = existingNames.map { it.lowercase(Locale.ROOT) }.toHashSet()
        if (base.lowercase(Locale.ROOT) !in existing) return base

        var suffix = 2
        while (suffix < 100_000) {
            val ending = " ($suffix)"
            val candidate = base.take(100 - ending.length).trimEnd('.', ' ') + ending
            if (candidate.lowercase(Locale.ROOT) !in existing) return candidate
            suffix += 1
        }
        throw IOException("Could not choose a unique destination folder name.")
    }

    fun createArchive(
        sourceDirectory: File,
        destination: File,
        cancellationSignal: CancellationSignal? = null,
        onProgress: (filesCompleted: Int, totalBytes: Long, relativePath: String) -> Unit = { _, _, _ -> }
    ): BedrockWorldArchiveReport {
        validateWorldDirectory(sourceDirectory)
        val root = sourceDirectory.canonicalFile
        val rootPrefix = root.path + File.separator
        val destinationCanonical = destination.absoluteFile.canonicalFile
        if (destinationCanonical.path == root.path || destinationCanonical.path.startsWith(rootPrefix)) {
            throw IOException("The .mcworld output must be outside the source world directory.")
        }
        if (destination.parentFile?.isDirectory != true) {
            throw IOException("The private archive destination directory is missing.")
        }
        if (!destination.createNewFile()) {
            throw IOException("The .mcworld destination already exists.")
        }

        val state = ArchiveState(onProgress)
        try {
            FileOutputStream(destination).use { raw ->
                val limited = LimitedOutputStream(raw, MAX_ARCHIVE_BYTES)
                ZipOutputStream(BufferedOutputStream(limited, BUFFER_SIZE)).use { zip ->
                    zip.setLevel(Deflater.DEFAULT_COMPRESSION)
                    addDirectory(
                        directory = root,
                        root = root,
                        segments = emptyList(),
                        zip = zip,
                        state = state,
                        cancellationSignal = cancellationSignal
                    )
                    cancellationSignal?.throwIfCanceled()
                }
            }
            if (destination.length() !in 1..MAX_ARCHIVE_BYTES) {
                throw IOException("The generated .mcworld archive is empty or exceeds the 1 GiB limit.")
            }
            return BedrockWorldArchiveReport(
                fileCount = state.fileCount,
                directoryCount = state.directoryCount,
                totalSizeBytes = state.totalBytes,
                archiveSizeBytes = destination.length()
            )
        } catch (failure: Exception) {
            destination.delete()
            throw failure
        }
    }

    private fun addDirectory(
        directory: File,
        root: File,
        segments: List<String>,
        zip: ZipOutputStream,
        state: ArchiveState,
        cancellationSignal: CancellationSignal?
    ) {
        cancellationSignal?.throwIfCanceled()
        if (segments.size > MAX_DEPTH) {
            throw IOException("The Bedrock world exceeds the supported directory depth.")
        }
        val children = directory.listFiles()?.sortedBy { it.name }
            ?: throw IOException("Could not enumerate a world directory.")

        for (child in children) {
            cancellationSignal?.throwIfCanceled()
            val safeName = PortableDocumentName.validateSegment(child.name)
            val childSegments = segments + safeName
            val relativePath = PortableDocumentName.validateRelativePath(childSegments)
            requireSafeChild(root, child)
            state.entries += 1
            if (state.entries > MAX_ENTRIES) {
                throw IOException("The Bedrock world contains more than $MAX_ENTRIES entries.")
            }

            val collisionKey = relativePath.lowercase(Locale.ROOT)
            if (!state.paths.add(collisionKey)) {
                throw IOException("The Bedrock world contains duplicate or case-colliding paths.")
            }

            if (child.isDirectory) {
                zip.putNextEntry(ZipEntry("$relativePath/"))
                zip.closeEntry()
                state.directoryCount += 1
                addDirectory(
                    directory = child,
                    root = root,
                    segments = childSegments,
                    zip = zip,
                    state = state,
                    cancellationSignal = cancellationSignal
                )
                continue
            }
            if (!child.isFile) {
                throw IOException("Unsupported filesystem entry in Bedrock world: $relativePath")
            }

            val expectedSize = child.length()
            if (expectedSize !in 0..MAX_FILE_BYTES || expectedSize > MAX_TOTAL_BYTES - state.totalBytes) {
                throw IOException("World file exceeds the configured archive size limits: $relativePath")
            }

            zip.putNextEntry(ZipEntry(relativePath))
            var copied = 0L
            FileInputStream(child).buffered(BUFFER_SIZE).use { input ->
                val buffer = ByteArray(BUFFER_SIZE)
                while (true) {
                    cancellationSignal?.throwIfCanceled()
                    val count = input.read(buffer)
                    if (count < 0) break
                    copied += count
                    if (copied > expectedSize ||
                        copied > MAX_FILE_BYTES ||
                        copied > MAX_TOTAL_BYTES - state.totalBytes
                    ) {
                        throw IOException("World file grew beyond its verified size: $relativePath")
                    }
                    zip.write(buffer, 0, count)
                }
            }
            zip.closeEntry()
            if (copied != expectedSize || child.length() != expectedSize) {
                throw IOException("World file changed while it was being archived: $relativePath")
            }
            state.fileCount += 1
            state.totalBytes += copied
            state.onProgress(state.fileCount, state.totalBytes, relativePath)
        }
    }

    private fun requireSafeChild(root: File, child: File) {
        val canonicalRoot = root.canonicalFile
        val absolute = child.absoluteFile
        val canonical = child.canonicalFile
        val prefix = canonicalRoot.path + File.separator
        if (absolute.path != canonical.path || !canonical.path.startsWith(prefix)) {
            throw IOException("World entry resolves outside the selected directory: ${child.name}")
        }
    }

    private fun safeName(value: String): String {
        var candidate = value
            .replace(Regex("[\\\\/<>:\"|?*\\p{Cntrl}]"), "_")
            .trim()
            .trimEnd('.', ' ')
            .take(100)
            .trimEnd('.', ' ')
        if (candidate.isBlank()) return "Imported World"
        if (runCatching { PortableDocumentName.validateSegment(candidate) }.isSuccess) {
            return candidate
        }

        val prefixed = "_$candidate"
        if (runCatching { PortableDocumentName.validateSegment(prefixed) }.isSuccess) {
            return prefixed
        }

        while (candidate.isNotEmpty()) {
            candidate = candidate.dropLast(1).trimEnd('.', ' ')
            if (candidate.isNotEmpty() &&
                runCatching { PortableDocumentName.validateSegment(candidate) }.isSuccess
            ) {
                return candidate
            }
        }
        return "Imported World"
    }

    private class ArchiveState(
        val onProgress: (Int, Long, String) -> Unit
    ) {
        val paths = HashSet<String>()
        var entries = 0
        var fileCount = 0
        var directoryCount = 0
        var totalBytes = 0L
    }

    private class LimitedOutputStream(
        output: OutputStream,
        private val limitBytes: Long
    ) : FilterOutputStream(output) {
        private var writtenBytes = 0L

        override fun write(value: Int) {
            if (writtenBytes >= limitBytes) {
                throw IOException("Generated .mcworld archive exceeds the 1 GiB limit.")
            }
            out.write(value)
            writtenBytes += 1
        }

        override fun write(buffer: ByteArray, offset: Int, length: Int) {
            if (offset < 0 || length < 0 || length > buffer.size - offset) {
                throw IndexOutOfBoundsException()
            }
            if (length.toLong() > limitBytes - writtenBytes) {
                throw IOException("Generated .mcworld archive exceeds the 1 GiB limit.")
            }
            out.write(buffer, offset, length)
            writtenBytes += length.toLong()
        }
    }
}
