package com.snowgemm.nexora.runtime

import java.io.File
import java.io.IOException
import java.io.RandomAccessFile

internal data class Elf64NativeLibraryReport(
    val soname: String?,
    val neededLibraries: List<String>,
    val loadSegmentCount: Int,
    val minimumLoadSegmentAlignmentBytes: Long,
    val is16KbLoadSegmentAligned: Boolean,
    val relroSegmentCount: Int,
    val is16KbRelroCompliant: Boolean
)

/** Bounded, read-only inspection of an installed ELF64 shared object. */
internal object Elf64NativeLibraryInspector {
    private const val ELF_HEADER_SIZE = 64L
    private const val ELF_PROGRAM_HEADER_SIZE = 56L
    private const val ET_DYN = 3
    private const val EM_AARCH64 = 183
    private const val PT_LOAD = 1L
    private const val PT_DYNAMIC = 2L
    private const val PT_GNU_RELRO = 0x6474e552L
    private const val PF_W = 0x2L
    private const val DT_NULL = 0L
    private const val DT_NEEDED = 1L
    private const val DT_STRTAB = 5L
    private const val DT_STRSZ = 10L
    private const val DT_SONAME = 14L
    private const val MAX_PROGRAM_HEADERS = 256
    private const val MAX_DYNAMIC_ENTRIES = 65_536
    private const val MAX_STRING_TABLE_BYTES = 16L * 1024L * 1024L
    private const val MAX_STRING_BYTES = 4 * 1024
    private const val PAGE_SIZE_16_KB = 16L * 1024L

    private data class ProgramHeader(
        val type: Long,
        val flags: Long,
        val fileOffset: Long,
        val virtualAddress: Long,
        val fileSize: Long,
        val memorySize: Long,
        val alignment: Long
    )

    fun inspect(file: File): Elf64NativeLibraryReport {
        if (!file.isFile || !file.canRead()) {
            throw IOException("Native library is not a readable regular file.")
        }
        return RandomAccessFile(file, "r").use { input ->
            inspect(ElfReader(input, baseOffset = 0L, length = input.length()))
        }
    }

    /** Inspects an uncompressed ZIP entry directly in its parent APK without extracting it. */
    fun inspectStoredApkEntry(
        apkFile: File,
        dataOffsetBytes: Long,
        entrySizeBytes: Long
    ): Elf64NativeLibraryReport {
        if (!apkFile.isFile || !apkFile.canRead()) {
            throw IOException("APK is not a readable regular file.")
        }
        if (dataOffsetBytes < 0L || entrySizeBytes < ELF_HEADER_SIZE) {
            throw IOException("Stored ELF entry has an invalid offset or is shorter than its header.")
        }
        return RandomAccessFile(apkFile, "r").use { input ->
            val apkLength = input.length()
            if (dataOffsetBytes > apkLength || entrySizeBytes > apkLength - dataOffsetBytes) {
                throw IOException("Stored ELF entry is outside the APK file.")
            }
            inspect(ElfReader(input, baseOffset = dataOffsetBytes, length = entrySizeBytes))
        }
    }

    private fun inspect(input: ElfReader): Elf64NativeLibraryReport {
        val fileLength = input.length
        if (fileLength < ELF_HEADER_SIZE) {
            throw IOException("ELF file is shorter than its header.")
        }

        val identity = ByteArray(16)
        input.seek(0L)
        input.readFully(identity)
        if (identity[0] != 0x7f.toByte() ||
            identity[1] != 'E'.code.toByte() ||
            identity[2] != 'L'.code.toByte() ||
            identity[3] != 'F'.code.toByte()
        ) {
            throw IOException("Invalid ELF magic.")
        }
        if ((identity[4].toInt() and 0xff) != 2 ||
            (identity[5].toInt() and 0xff) != 1 ||
            (identity[6].toInt() and 0xff) != 1
        ) {
            throw IOException("ELF must be 64-bit, little-endian and version 1.")
        }

        input.seek(16L)
        val type = input.readUnsignedShortLe()
        val machine = input.readUnsignedShortLe()
        val headerVersion = input.readUnsignedIntLe()
        if (type != ET_DYN || machine != EM_AARCH64 || headerVersion != 1L) {
            throw IOException("ELF is not an AArch64 shared object.")
        }

        input.seek(32L)
        val programHeaderOffset = input.readUnsignedLongLe()
        input.seek(52L)
        val headerSize = input.readUnsignedShortLe()
        val programHeaderEntrySize = input.readUnsignedShortLe()
        val programHeaderCount = input.readUnsignedShortLe()
        if (headerSize < ELF_HEADER_SIZE ||
            programHeaderEntrySize < ELF_PROGRAM_HEADER_SIZE ||
            programHeaderCount !in 1..MAX_PROGRAM_HEADERS
        ) {
            throw IOException("ELF program-header table has invalid dimensions.")
        }

        val tableSize = programHeaderEntrySize.toLong() * programHeaderCount.toLong()
        requireRange(programHeaderOffset, tableSize, fileLength, "program-header table")

        val loadSegments = ArrayList<ProgramHeader>()
        val dynamicSegments = ArrayList<ProgramHeader>()
        val relroSegments = ArrayList<ProgramHeader>()
        repeat(programHeaderCount) { index ->
            val entryOffset = programHeaderOffset + programHeaderEntrySize.toLong() * index
            input.seek(entryOffset)
            val segmentType = input.readUnsignedIntLe()
            val segmentFlags = input.readUnsignedIntLe()
            val fileOffset = input.readUnsignedLongLe()
            val virtualAddress = input.readUnsignedLongLe()
            input.readUnsignedLongLe()
            val fileSize = input.readUnsignedLongLe()
            val memorySize = input.readUnsignedLongLe()
            val alignment = input.readUnsignedLongLe()

            if (segmentType == PT_LOAD ||
                segmentType == PT_DYNAMIC ||
                segmentType == PT_GNU_RELRO
            ) {
                requireRange(fileOffset, fileSize, fileLength, "ELF segment")
                if (memorySize < fileSize) {
                    throw IOException("ELF segment memory size is smaller than its file size.")
                }
                if (alignment > 1L) {
                    if (!alignment.isPowerOfTwo()) {
                        throw IOException("ELF segment alignment is not a power of two.")
                    }
                    if (fileOffset % alignment != virtualAddress % alignment) {
                        throw IOException("ELF segment file and virtual addresses are not congruent.")
                    }
                }
            }

            val segment = ProgramHeader(
                type = segmentType,
                flags = segmentFlags,
                fileOffset = fileOffset,
                virtualAddress = virtualAddress,
                fileSize = fileSize,
                memorySize = memorySize,
                alignment = alignment
            )
            when (segmentType) {
                PT_LOAD -> loadSegments += segment
                PT_DYNAMIC -> dynamicSegments += segment
                PT_GNU_RELRO -> relroSegments += segment
            }
        }

        if (loadSegments.isEmpty() || dynamicSegments.size != 1) {
            throw IOException("ELF must contain loadable segments and exactly one dynamic segment.")
        }

        val dynamic = dynamicSegments.single()
        if (dynamic.fileSize == 0L || dynamic.fileSize % 16L != 0L) {
            throw IOException("ELF dynamic table has an invalid size.")
        }
        val dynamicEntryCount = dynamic.fileSize / 16L
        if (dynamicEntryCount > MAX_DYNAMIC_ENTRIES) {
            throw IOException("ELF dynamic table exceeds the inspection limit.")
        }

        val neededOffsets = ArrayList<Long>()
        var sonameOffset: Long? = null
        var stringTableAddress: Long? = null
        var stringTableSize: Long? = null
        var dynamicTableTerminated = false

        repeat(dynamicEntryCount.toInt()) { index ->
            if (dynamicTableTerminated) return@repeat
            input.seek(dynamic.fileOffset + index * 16L)
            val tag = input.readLongLe()
            val value = input.readUnsignedLongLe()
            when (tag) {
                DT_NULL -> dynamicTableTerminated = true
                DT_NEEDED -> neededOffsets += value
                DT_STRTAB -> stringTableAddress = value
                DT_STRSZ -> stringTableSize = value
                DT_SONAME -> sonameOffset = value
            }
        }
        if (!dynamicTableTerminated) {
            throw IOException("ELF dynamic table has no DT_NULL terminator.")
        }

        val hasStringReferences = neededOffsets.isNotEmpty() || sonameOffset != null
        if (!hasStringReferences) {
            return createReport(
                soname = null,
                neededLibraries = emptyList(),
                loadSegments = loadSegments,
                relroSegments = relroSegments
            )
        }

        val strtabAddress = stringTableAddress
            ?: throw IOException("ELF dynamic table has no DT_STRTAB entry.")
        val strtabSize = stringTableSize
            ?: throw IOException("ELF dynamic table has no DT_STRSZ entry.")
        if (strtabSize <= 0L || strtabSize > MAX_STRING_TABLE_BYTES) {
            throw IOException("ELF string table size is outside the inspection limit.")
        }

        val stringTableFileOffset = mapVirtualAddressToFileOffset(
            strtabAddress,
            strtabSize,
            loadSegments
        )
        val neededLibraries = neededOffsets.map { offset ->
            readDynamicString(input, stringTableFileOffset, strtabSize, offset)
        }.distinct()
        val soname = sonameOffset?.let { offset ->
            readDynamicString(input, stringTableFileOffset, strtabSize, offset)
        }

        return createReport(
            soname = soname,
            neededLibraries = neededLibraries,
            loadSegments = loadSegments,
            relroSegments = relroSegments
        )
    }

    private fun createReport(
        soname: String?,
        neededLibraries: List<String>,
        loadSegments: List<ProgramHeader>,
        relroSegments: List<ProgramHeader>
    ): Elf64NativeLibraryReport = Elf64NativeLibraryReport(
        soname = soname,
        neededLibraries = neededLibraries,
        loadSegmentCount = loadSegments.size,
        minimumLoadSegmentAlignmentBytes = loadSegments.minOf { it.alignment },
        is16KbLoadSegmentAligned = loadSegments.all(::is16KbAligned),
        relroSegmentCount = relroSegments.size,
        is16KbRelroCompliant = is16KbRelroCompliant(loadSegments, relroSegments)
    )

    /**
     * Android's 16 KiB RELRO rule: a writable LOAD may continue after RELRO
     * only when the RELRO end itself is 16 KiB aligned. Ending at the LOAD
     * boundary is also valid because no writable data follows in that segment.
     */
    private fun is16KbRelroCompliant(
        loadSegments: List<ProgramHeader>,
        relroSegments: List<ProgramHeader>
    ): Boolean = relroSegments.all { relro ->
        val relroEnd = checkedAdd(relro.virtualAddress, relro.memorySize, "GNU_RELRO end")
        val writableLoad = loadSegments.firstOrNull { load ->
            load.flags and PF_W != 0L &&
                relro.virtualAddress >= load.virtualAddress &&
                relroEnd <= checkedAdd(load.virtualAddress, load.memorySize, "PT_LOAD end")
        } ?: throw IOException("GNU_RELRO is not contained in a writable PT_LOAD segment.")

        val writableLoadEnd = checkedAdd(
            writableLoad.virtualAddress,
            writableLoad.memorySize,
            "writable PT_LOAD end"
        )
        relroEnd == writableLoadEnd || relroEnd % PAGE_SIZE_16_KB == 0L
    }

    private fun checkedAdd(left: Long, right: Long, label: String): Long {
        if (left < 0L || right < 0L || left > Long.MAX_VALUE - right) {
            throw IOException("ELF $label overflows the supported address range.")
        }
        return left + right
    }

    private fun mapVirtualAddressToFileOffset(
        address: Long,
        size: Long,
        loadSegments: List<ProgramHeader>
    ): Long {
        val segment = loadSegments.firstOrNull { candidate ->
            address >= candidate.virtualAddress &&
                address - candidate.virtualAddress <= candidate.fileSize &&
                size <= candidate.fileSize - (address - candidate.virtualAddress)
        } ?: throw IOException("ELF string table is not contained in a file-backed load segment.")
        return segment.fileOffset + (address - segment.virtualAddress)
    }

    private fun readDynamicString(
        input: ElfReader,
        tableOffset: Long,
        tableSize: Long,
        stringOffset: Long
    ): String {
        if (stringOffset < 0L || stringOffset >= tableSize) {
            throw IOException("ELF dynamic string offset is outside DT_STRSZ.")
        }
        val remaining = minOf(tableSize - stringOffset, MAX_STRING_BYTES.toLong())
        val bytes = ByteArray(remaining.toInt())
        input.seek(tableOffset + stringOffset)
        var count = 0
        var terminated = false
        while (count < bytes.size) {
            val value = input.read()
            if (value < 0) throw IOException("ELF string table ended unexpectedly.")
            if (value == 0) {
                terminated = true
                break
            }
            bytes[count++] = value.toByte()
        }
        if (!terminated) {
            throw IOException("ELF dynamic string is not terminated within the inspection limit.")
        }
        if (count == 0) throw IOException("ELF dynamic string is empty.")
        val decoded = String(bytes, 0, count, Charsets.UTF_8)
        if (decoded.any(Char::isISOControl)) {
            throw IOException("ELF dynamic string contains control characters.")
        }
        return decoded
    }

    private fun is16KbAligned(segment: ProgramHeader): Boolean =
        segment.alignment >= PAGE_SIZE_16_KB &&
            segment.fileOffset % PAGE_SIZE_16_KB == segment.virtualAddress % PAGE_SIZE_16_KB

    private fun requireRange(offset: Long, size: Long, fileLength: Long, label: String) {
        if (offset < 0L || size < 0L || offset > fileLength || size > fileLength - offset) {
            throw IOException("ELF $label is outside the file.")
        }
    }

    private fun Long.isPowerOfTwo(): Boolean = this > 0L && (this and (this - 1L)) == 0L

    private class ElfReader(
        private val file: RandomAccessFile,
        private val baseOffset: Long,
        val length: Long
    ) {
        private var position = 0L

        fun seek(offset: Long) {
            if (offset < 0L || offset > length || baseOffset > Long.MAX_VALUE - offset) {
                throw IOException("ELF read offset is outside the inspected region.")
            }
            file.seek(baseOffset + offset)
            position = offset
        }

        fun read(): Int {
            if (position >= length) return -1
            val value = file.read()
            if (value >= 0) position += 1L
            return value
        }

        fun readFully(bytes: ByteArray) {
            if (bytes.size.toLong() > length - position) {
                throw IOException("ELF data ended outside the inspected region.")
            }
            file.readFully(bytes)
            position += bytes.size.toLong()
        }

        fun readUnsignedShortLe(): Int {
            val low = read()
            val high = read()
            if (low < 0 || high < 0) throw IOException("Unexpected end of ELF region.")
            return low or (high shl 8)
        }

        fun readUnsignedIntLe(): Long {
            val low = readUnsignedShortLe().toLong()
            val high = readUnsignedShortLe().toLong()
            return low or (high shl 16)
        }

        fun readLongLe(): Long {
            val low = readUnsignedIntLe()
            val high = readUnsignedIntLe()
            return low or (high shl 32)
        }

        fun readUnsignedLongLe(): Long {
            val value = readLongLe()
            if (value < 0L) {
                throw IOException("ELF unsigned value exceeds the supported file range.")
            }
            return value
        }
    }
}
