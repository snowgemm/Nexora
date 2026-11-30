package com.snowgemm.nexora.packages

import android.os.CancellationSignal
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.charset.StandardCharsets
import java.util.zip.ZipFile

internal data class ApkManifestMetadata(
    val packageName: String,
    val splitName: String?,
    val configForSplit: String?,
    val isFeatureSplit: Boolean?
)

/** Reads only the manifest root attributes needed to identify an APK split. */
internal object ApkManifestParser {
    private const val RES_XML_TYPE = 0x0003
    private const val RES_STRING_POOL_TYPE = 0x0001
    private const val RES_XML_START_ELEMENT_TYPE = 0x0102
    private const val UTF8_FLAG = 0x00000100
    private const val TYPE_STRING = 0x03
    private const val TYPE_INT_BOOLEAN = 0x12
    private const val MAX_MANIFEST_BYTES = 4 * 1024 * 1024
    private const val MAX_STRING_COUNT = 100_000
    private const val MAX_ATTRIBUTES = 1_024
    private const val MAX_XML_CHUNKS = 20_000

    fun readFromApk(
        apk: File,
        cancellationSignal: CancellationSignal? = null
    ): ApkManifestMetadata {
        ZipFile(apk).use { zip ->
            cancellationSignal?.throwIfCanceled()
            val matches = zip.entries().asSequence()
                .filter { it.name == "AndroidManifest.xml" && !it.isDirectory }
                .toList()
            if (matches.size != 1) {
                throw IOException("APK must contain exactly one AndroidManifest.xml entry")
            }
            val entry = matches.single()
            if (entry.size > MAX_MANIFEST_BYTES) {
                throw IOException("AndroidManifest.xml exceeds the 4 MiB inspection limit")
            }

            val bytes = ByteArrayOutputStream()
            zip.getInputStream(entry).use { input ->
                val buffer = ByteArray(8 * 1024)
                while (true) {
                    cancellationSignal?.throwIfCanceled()
                    val read = input.read(buffer)
                    if (read < 0) break
                    if (read == 0) continue
                    if (bytes.size() > MAX_MANIFEST_BYTES - read) {
                        throw IOException("AndroidManifest.xml exceeds the 4 MiB inspection limit")
                    }
                    bytes.write(buffer, 0, read)
                }
            }
            cancellationSignal?.throwIfCanceled()
            return parse(bytes.toByteArray())
        }
    }

    internal fun parse(bytes: ByteArray): ApkManifestMetadata {
        if (bytes.size < 8) throw IOException("Android manifest is truncated")
        val buffer = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        val xmlType = readU16(buffer, 0)
        val xmlHeaderSize = readU16(buffer, 2)
        val xmlSize = readU32(buffer, 4)
        if (xmlType != RES_XML_TYPE || xmlHeaderSize < 8 ||
            xmlSize < xmlHeaderSize || xmlSize > bytes.size
        ) {
            throw IOException("Android manifest has an invalid binary XML header")
        }

        var strings: List<String>? = null
        var offset = xmlHeaderSize
        var chunksRead = 0
        while (offset < xmlSize) {
            if (++chunksRead > MAX_XML_CHUNKS) {
                throw IOException("Android manifest contains too many XML chunks")
            }
            if (offset > xmlSize - 8) {
                throw IOException("Android manifest contains a truncated XML chunk")
            }

            val type = readU16(buffer, offset)
            val headerSize = readU16(buffer, offset + 2)
            val chunkSize = readU32(buffer, offset + 4)
            if (headerSize < 8 || chunkSize < headerSize || chunkSize > xmlSize - offset) {
                throw IOException("Android manifest contains an invalid XML chunk size")
            }
            val chunkEnd = offset + chunkSize

            when (type) {
                RES_STRING_POOL_TYPE -> strings =
                    parseStringPool(buffer, offset, headerSize, chunkEnd)

                RES_XML_START_ELEMENT_TYPE -> {
                    val pool = strings
                        ?: throw IOException("Android manifest is missing its string pool")
                    val name = readString(pool, readI32(buffer, offset + 20))
                    if (name == "manifest") {
                        return parseManifestAttributes(
                            buffer = buffer,
                            chunkOffset = offset,
                            headerSize = headerSize,
                            chunkEnd = chunkEnd,
                            strings = pool
                        )
                    }
                }
            }
            offset = chunkEnd
        }
        throw IOException("Android manifest does not contain a manifest root element")
    }

    private fun parseStringPool(
        buffer: ByteBuffer,
        offset: Int,
        headerSize: Int,
        chunkEnd: Int
    ): List<String> {
        if (headerSize < 28 || offset > chunkEnd - 28) {
            throw IOException("Android manifest string pool header is invalid")
        }
        val stringCount = readU32(buffer, offset + 8)
        val styleCount = readU32(buffer, offset + 12)
        val flags = readU32(buffer, offset + 16)
        val stringsStart = readU32(buffer, offset + 20)

        if (stringCount > MAX_STRING_COUNT || styleCount > MAX_STRING_COUNT) {
            throw IOException("Android manifest string pool exceeds inspection limits")
        }
        val offsetsStart = offset + headerSize
        val offsetsBytes = stringCount.toLong() * 4L
        val styleOffsetsBytes = styleCount.toLong() * 4L
        val minimumDataOffset = headerSize.toLong() + offsetsBytes + styleOffsetsBytes
        if (offsetsStart.toLong() + offsetsBytes + styleOffsetsBytes > chunkEnd ||
            stringsStart.toLong() < minimumDataOffset ||
            stringsStart > chunkEnd - offset
        ) {
            throw IOException("Android manifest string pool offsets are invalid")
        }
        val stringDataStart = offset + stringsStart
        val utf8 = (flags and UTF8_FLAG) != 0
        val result = ArrayList<String>(stringCount)

        for (index in 0 until stringCount) {
            val relativeOffset = readU32(buffer, offsetsStart + index * 4)
            if (relativeOffset > chunkEnd - stringDataStart) {
                throw IOException("Android manifest string offset is outside the string pool")
            }
            val start = stringDataStart + relativeOffset
            result += if (utf8) {
                readUtf8String(buffer, start, chunkEnd)
            } else {
                readUtf16String(buffer, start, chunkEnd)
            }
        }
        return result
    }

    private fun readUtf8String(buffer: ByteBuffer, start: Int, limit: Int): String {
        val charLength = readLength8(buffer, start, limit)
        val byteLength = readLength8(buffer, charLength.nextOffset, limit)
        if (byteLength.length > limit - byteLength.nextOffset - 1) {
            throw IOException("Android manifest UTF-8 string is truncated")
        }
        if (buffer.get(byteLength.nextOffset + byteLength.length).toInt() != 0) {
            throw IOException("Android manifest UTF-8 string is not terminated")
        }
        val bytes = ByteArray(byteLength.length)
        val view = buffer.duplicate()
        view.position(byteLength.nextOffset)
        view.get(bytes)
        val value = String(bytes, StandardCharsets.UTF_8)
        if (value.length != charLength.length) {
            throw IOException("Android manifest UTF-8 string length does not match its contents")
        }
        return value
    }

    private fun readUtf16String(buffer: ByteBuffer, start: Int, limit: Int): String {
        val length = readLength16(buffer, start, limit)
        val byteLength = length.length.toLong() * 2L
        if (byteLength > Int.MAX_VALUE || byteLength > limit - length.nextOffset - 2L) {
            throw IOException("Android manifest UTF-16 string is truncated")
        }
        val end = length.nextOffset + byteLength.toInt()
        if (readU16(buffer, end) != 0) {
            throw IOException("Android manifest UTF-16 string is not terminated")
        }
        val bytes = ByteArray(byteLength.toInt())
        val view = buffer.duplicate()
        view.position(length.nextOffset)
        view.get(bytes)
        return String(bytes, StandardCharsets.UTF_16LE)
    }

    private data class DecodedLength(val length: Int, val nextOffset: Int)

    private fun readLength8(buffer: ByteBuffer, start: Int, limit: Int): DecodedLength {
        if (start < 0 || start >= limit) {
            throw IOException("Android manifest string length is truncated")
        }
        val first = buffer.get(start).toInt() and 0xFF
        return if ((first and 0x80) == 0) {
            DecodedLength(first, start + 1)
        } else {
            if (start + 1 >= limit) throw IOException("Android manifest string length is truncated")
            val second = buffer.get(start + 1).toInt() and 0xFF
            DecodedLength(((first and 0x7F) shl 8) or second, start + 2)
        }
    }

    private fun readLength16(buffer: ByteBuffer, start: Int, limit: Int): DecodedLength {
        if (start < 0 || start > limit - 2) {
            throw IOException("Android manifest string length is truncated")
        }
        val first = readU16(buffer, start)
        return if ((first and 0x8000) == 0) {
            DecodedLength(first, start + 2)
        } else {
            if (start > limit - 4) throw IOException("Android manifest string length is truncated")
            val second = readU16(buffer, start + 2)
            DecodedLength(((first and 0x7FFF) shl 16) or second, start + 4)
        }
    }

    private fun parseManifestAttributes(
        buffer: ByteBuffer,
        chunkOffset: Int,
        headerSize: Int,
        chunkEnd: Int,
        strings: List<String>
    ): ApkManifestMetadata {
        if (headerSize < 16 || chunkOffset > chunkEnd - 36) {
            throw IOException("Android manifest start-element header is invalid")
        }

        val extensionStart = chunkOffset + headerSize
        val attributeStart = readU16(buffer, extensionStart + 8)
        val attributeSize = readU16(buffer, extensionStart + 10)
        val attributeCount = readU16(buffer, extensionStart + 12)
        if (attributeCount > MAX_ATTRIBUTES || attributeSize < 20) {
            throw IOException("Android manifest attribute table exceeds inspection limits")
        }
        val attributesOffset = extensionStart.toLong() + attributeStart
        val attributesBytes = attributeCount.toLong() * attributeSize
        if (attributesOffset > chunkEnd || attributesOffset + attributesBytes > chunkEnd) {
            throw IOException("Android manifest attribute table is outside its XML chunk")
        }

        val values = HashMap<String, AttributeValue>()
        for (index in 0 until attributeCount) {
            val base = attributesOffset.toInt() + index * attributeSize
            val nameIndex = readI32(buffer, base + 4)
            val name = readString(strings, nameIndex)
            if (values.containsKey(name)) {
                throw IOException("Android manifest contains a duplicate root attribute: $name")
            }
            val rawValueIndex = readI32(buffer, base + 8)
            val valueSize = readU16(buffer, base + 12)
            if (valueSize < 8) throw IOException("Android manifest attribute value is invalid")
            val dataType = buffer.get(base + 15).toInt() and 0xFF
            val data = readI32(buffer, base + 16)
            val rawValue = if (rawValueIndex >= 0) readString(strings, rawValueIndex) else null
            val stringValue = when {
                rawValue != null -> rawValue
                dataType == TYPE_STRING -> readString(strings, data)
                else -> null
            }
            val booleanValue = when {
                dataType == TYPE_INT_BOOLEAN -> data != 0
                stringValue.equals("true", ignoreCase = true) -> true
                stringValue.equals("false", ignoreCase = true) -> false
                else -> null
            }
            values[name] = AttributeValue(stringValue, booleanValue)
        }

        val packageName = values["package"]?.stringValue
            ?.takeIf(String::isNotBlank)
            ?: throw IOException("Android manifest does not declare a package name")
        return ApkManifestMetadata(
            packageName = packageName,
            splitName = values["split"]?.stringValue?.takeIf(String::isNotBlank),
            configForSplit = values["configForSplit"]?.stringValue?.takeIf(String::isNotBlank),
            isFeatureSplit = values["isFeatureSplit"]?.booleanValue
        )
    }

    private data class AttributeValue(
        val stringValue: String?,
        val booleanValue: Boolean?
    )

    private fun readString(strings: List<String>, index: Int): String {
        if (index < 0 || index >= strings.size) {
            throw IOException("Android manifest refers to an invalid string index")
        }
        return strings[index]
    }

    private fun readU16(buffer: ByteBuffer, offset: Int): Int {
        if (offset < 0 || offset > buffer.limit() - 2) {
            throw IOException("Android manifest is truncated")
        }
        return buffer.getShort(offset).toInt() and 0xFFFF
    }

    private fun readI32(buffer: ByteBuffer, offset: Int): Int {
        if (offset < 0 || offset > buffer.limit() - 4) {
            throw IOException("Android manifest is truncated")
        }
        return buffer.getInt(offset)
    }

    private fun readU32(buffer: ByteBuffer, offset: Int): Int {
        val value = readI32(buffer, offset)
        if (value < 0) throw IOException("Android manifest contains an unsupported unsigned size")
        return value
    }
}
