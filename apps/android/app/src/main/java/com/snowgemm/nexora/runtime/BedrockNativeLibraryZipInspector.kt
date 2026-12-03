package com.snowgemm.nexora.runtime

import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.charset.StandardCharsets

internal data class BedrockApkNativeLibraryZipLayout(
    val compressionMethod: Int,
    val dataOffsetBytes: Long?,
    val is16KbDataAligned: Boolean?,
    val failure: String?
)

/**
 * Reads ZIP central-directory and local-file-header metadata without extracting entries.
 * This is deliberately limited to ARM64 shared-library entries in installed APKs.
 */
internal object BedrockNativeLibraryZipInspector {
    private const val END_OF_CENTRAL_DIRECTORY_SIGNATURE = 0x06054b50L
    private const val CENTRAL_DIRECTORY_HEADER_SIGNATURE = 0x02014b50L
    private const val LOCAL_FILE_HEADER_SIGNATURE = 0x04034b50L
    private const val ZIP64_SENTINEL_16 = 0xffff
    private const val ZIP64_SENTINEL_32 = 0xffff_ffffL
    private const val MAX_EOCD_SEARCH_BYTES = 22L + 65_535L
    private const val MAX_DIRECTORY_ENTRIES = 100_000
    private const val CENTRAL_DIRECTORY_HEADER_BYTES = 46L
    private const val LOCAL_FILE_HEADER_BYTES = 30L
    private const val PAGE_SIZE_16_KB = 16L * 1024L
    private val ABI_PATTERN = Regex("[A-Za-z0-9_-]{1,32}")

    fun inspect(
        apkFile: File,
        abi: String = "arm64-v8a"
    ): Map<String, BedrockApkNativeLibraryZipLayout> {
        if (!ABI_PATTERN.matches(abi)) {
            throw IOException("The requested native-library ABI is invalid.")
        }
        if (!apkFile.isFile || !apkFile.canRead()) {
            throw IOException("APK is not a readable regular file.")
        }

        RandomAccessFile(apkFile, "r").use { input ->
            val endRecordOffset = findEndOfCentralDirectory(input)
            input.seek(endRecordOffset + 4L)
            val diskNumber = input.readUnsignedShortLe()
            val centralDirectoryDisk = input.readUnsignedShortLe()
            val entriesOnDisk = input.readUnsignedShortLe()
            val totalEntries = input.readUnsignedShortLe()
            val centralDirectorySize = input.readUnsignedIntLe()
            val centralDirectoryOffset = input.readUnsignedIntLe()
            val commentLength = input.readUnsignedShortLe()

            if (diskNumber != 0 || centralDirectoryDisk != 0 || entriesOnDisk != totalEntries) {
                throw IOException("Multi-disk ZIP archives are not supported.")
            }
            if (entriesOnDisk == ZIP64_SENTINEL_16 ||
                totalEntries == ZIP64_SENTINEL_16 ||
                centralDirectorySize == ZIP64_SENTINEL_32 ||
                centralDirectoryOffset == ZIP64_SENTINEL_32
            ) {
                throw IOException("ZIP64 APK directory metadata is not supported by this bounded audit.")
            }
            if (endRecordOffset + 22L + commentLength.toLong() != input.length()) {
                throw IOException("ZIP end-of-central-directory comment length is inconsistent.")
            }
            if (totalEntries > MAX_DIRECTORY_ENTRIES) {
                throw IOException("ZIP central directory exceeds the inspection entry limit.")
            }
            if (centralDirectoryOffset > endRecordOffset ||
                centralDirectorySize > endRecordOffset - centralDirectoryOffset
            ) {
                throw IOException("ZIP central directory is outside the APK.")
            }

            val centralDirectoryEnd = centralDirectoryOffset + centralDirectorySize
            val layouts = LinkedHashMap<String, BedrockApkNativeLibraryZipLayout>()
            val libraryPrefix = "lib/$abi/"
            var cursor = centralDirectoryOffset
            var directoryEntryIndex = 0
            while (directoryEntryIndex < totalEntries) {
                directoryEntryIndex += 1
                if (cursor > centralDirectoryEnd - CENTRAL_DIRECTORY_HEADER_BYTES) {
                    throw IOException("ZIP central directory ended before its declared entry count.")
                }
                input.seek(cursor)
                if (input.readUnsignedIntLe() != CENTRAL_DIRECTORY_HEADER_SIGNATURE) {
                    throw IOException("ZIP central directory contains an invalid entry signature.")
                }

                input.seek(cursor + 8L)
                val flags = input.readUnsignedShortLe()
                val compressionMethod = input.readUnsignedShortLe()

                input.seek(cursor + 20L)
                val compressedSize = input.readUnsignedIntLe()
                val uncompressedSize = input.readUnsignedIntLe()
                val nameLength = input.readUnsignedShortLe()
                val extraLength = input.readUnsignedShortLe()
                val entryCommentLength = input.readUnsignedShortLe()
                val startDisk = input.readUnsignedShortLe()
                input.seek(cursor + 42L)
                val localHeaderOffset = input.readUnsignedIntLe()

                val variableLength = nameLength.toLong() +
                    extraLength.toLong() + entryCommentLength.toLong()
                val recordLength = CENTRAL_DIRECTORY_HEADER_BYTES + variableLength
                if (recordLength > centralDirectoryEnd - cursor) {
                    throw IOException("ZIP central-directory entry exceeds its declared bounds.")
                }
                val entryNameBytes = ByteArray(nameLength)
                input.seek(cursor + CENTRAL_DIRECTORY_HEADER_BYTES)
                input.readFully(entryNameBytes)
                cursor += recordLength

                if (startDisk != 0) {
                    throw IOException("Multi-disk native-library ZIP entries are not supported.")
                }
                val entryName = String(entryNameBytes, StandardCharsets.ISO_8859_1)
                if (!isNativeLibraryPath(entryName, libraryPrefix)) continue

                val layout = when {
                    localHeaderOffset == ZIP64_SENTINEL_32 ->
                        BedrockApkNativeLibraryZipLayout(
                            compressionMethod, null, null, "ZIP64 local-header offsets are not supported"
                        )
                    else -> {
                        val inspected = runCatching {
                            inspectLocalHeader(
                                input = input,
                                localHeaderOffset = localHeaderOffset,
                                centralDirectoryOffset = centralDirectoryOffset,
                                centralEntryName = entryNameBytes,
                                centralFlags = flags,
                                centralCompressionMethod = compressionMethod,
                                compressedSize = compressedSize
                            )
                        }.getOrElse { failure ->
                            BedrockApkNativeLibraryZipLayout(
                                compressionMethod = compressionMethod,
                                dataOffsetBytes = null,
                                is16KbDataAligned = null,
                                failure = failure.message ?: "ZIP local-file-header inspection failed"
                            )
                        }
                        if (compressedSize == ZIP64_SENTINEL_32 ||
                            uncompressedSize == ZIP64_SENTINEL_32
                        ) {
                            inspected.copy(
                                is16KbDataAligned = null,
                                failure = "ZIP64 native-library size fields are not supported"
                            )
                        } else {
                            inspected
                        }
                    }
                }

                if (layouts.containsKey(entryName)) {
                    layouts[entryName] = BedrockApkNativeLibraryZipLayout(
                        compressionMethod = compressionMethod,
                        dataOffsetBytes = null,
                        is16KbDataAligned = null,
                        failure = "Duplicate central-directory entries make this library path ambiguous."
                    )
                } else {
                    layouts[entryName] = layout
                }
            }
            return layouts
        }
    }

    private fun inspectLocalHeader(
        input: RandomAccessFile,
        localHeaderOffset: Long,
        centralDirectoryOffset: Long,
        centralEntryName: ByteArray,
        centralFlags: Int,
        centralCompressionMethod: Int,
        compressedSize: Long
    ): BedrockApkNativeLibraryZipLayout {
        if (localHeaderOffset < 0L ||
            localHeaderOffset > centralDirectoryOffset - LOCAL_FILE_HEADER_BYTES
        ) {
            throw IOException("ZIP local-file-header offset is outside the file-data region.")
        }

        input.seek(localHeaderOffset)
        if (input.readUnsignedIntLe() != LOCAL_FILE_HEADER_SIGNATURE) {
            throw IOException("ZIP local-file-header signature is invalid.")
        }
        input.seek(localHeaderOffset + 6L)
        val localFlags = input.readUnsignedShortLe()
        val localCompressionMethod = input.readUnsignedShortLe()
        input.seek(localHeaderOffset + 26L)
        val localNameLength = input.readUnsignedShortLe()
        val localExtraLength = input.readUnsignedShortLe()

        if (localFlags != centralFlags || localCompressionMethod != centralCompressionMethod) {
            throw IOException("ZIP local and central entry flags or compression methods differ.")
        }
        if (localFlags and 0x0001 != 0) {
            throw IOException("Encrypted native-library ZIP entries are not supported.")
        }
        if (localNameLength != centralEntryName.size) {
            throw IOException("ZIP local and central entry names have different lengths.")
        }

        val localName = ByteArray(localNameLength)
        input.seek(localHeaderOffset + LOCAL_FILE_HEADER_BYTES)
        input.readFully(localName)
        if (!localName.contentEquals(centralEntryName)) {
            throw IOException("ZIP local and central entry names do not match.")
        }

        val dataOffset = checkedAdd(
            checkedAdd(localHeaderOffset, LOCAL_FILE_HEADER_BYTES, "local header"),
            localNameLength.toLong() + localExtraLength.toLong(),
            "local header fields"
        )
        if (dataOffset > centralDirectoryOffset) {
            throw IOException("ZIP native-library data begins outside the file-data region.")
        }
        if (compressedSize != ZIP64_SENTINEL_32 &&
            compressedSize > centralDirectoryOffset - dataOffset
        ) {
            throw IOException("ZIP native-library data exceeds the file-data region.")
        }

        val isAligned = if (centralCompressionMethod == 0) {
            dataOffset % PAGE_SIZE_16_KB == 0L
        } else {
            null
        }
        return BedrockApkNativeLibraryZipLayout(
            compressionMethod = centralCompressionMethod,
            dataOffsetBytes = dataOffset,
            is16KbDataAligned = isAligned,
            failure = null
        )
    }

    private fun findEndOfCentralDirectory(input: RandomAccessFile): Long {
        val fileLength = input.length()
        if (fileLength < 22L) {
            throw IOException("APK is too short to contain a ZIP end record.")
        }
        val tailLength = minOf(fileLength, MAX_EOCD_SEARCH_BYTES).toInt()
        val tail = ByteArray(tailLength)
        val tailOffset = fileLength - tailLength
        input.seek(tailOffset)
        input.readFully(tail)

        for (index in tail.size - 22 downTo 0) {
            if (readUnsignedIntLe(tail, index) != END_OF_CENTRAL_DIRECTORY_SIGNATURE) {
                continue
            }
            val commentLength = readUnsignedShortLe(tail, index + 20)
            if (index + 22 + commentLength == tail.size) {
                return tailOffset + index.toLong()
            }
        }
        throw IOException("ZIP end-of-central-directory record was not found.")
    }

    private fun isNativeLibraryPath(name: String, libraryPrefix: String): Boolean {
        if (!name.startsWith(libraryPrefix)) return false
        val libraryName = name.removePrefix(libraryPrefix)
        return libraryName.isNotBlank() && '/' !in libraryName && libraryName.endsWith(".so")
    }

    private fun checkedAdd(left: Long, right: Long, label: String): Long {
        if (left < 0L || right < 0L || left > Long.MAX_VALUE - right) {
            throw IOException("ZIP $label offset overflows the supported range.")
        }
        return left + right
    }

    private fun readUnsignedShortLe(bytes: ByteArray, offset: Int): Int {
        if (offset < 0 || offset > bytes.size - 2) {
            throw IOException("ZIP end record is truncated.")
        }
        return (bytes[offset].toInt() and 0xff) or
            ((bytes[offset + 1].toInt() and 0xff) shl 8)
    }

    private fun readUnsignedIntLe(bytes: ByteArray, offset: Int): Long {
        if (offset < 0 || offset > bytes.size - 4) {
            throw IOException("ZIP end record is truncated.")
        }
        return (bytes[offset].toLong() and 0xff) or
            ((bytes[offset + 1].toLong() and 0xff) shl 8) or
            ((bytes[offset + 2].toLong() and 0xff) shl 16) or
            ((bytes[offset + 3].toLong() and 0xff) shl 24)
    }

    private fun RandomAccessFile.readUnsignedShortLe(): Int {
        val low = read()
        val high = read()
        if (low < 0 || high < 0) throw IOException("Unexpected end of ZIP file.")
        return low or (high shl 8)
    }

    private fun RandomAccessFile.readUnsignedIntLe(): Long {
        val low = readUnsignedShortLe().toLong()
        val high = readUnsignedShortLe().toLong()
        return low or (high shl 16)
    }
}
