package com.snowgemm.nexora.packages

import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.nio.charset.StandardCharsets
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ApkManifestParserTest {
    @get:Rule
    val temporaryFolder = TemporaryFolder()

    @Test
    fun parsesBaseManifestFromApkArchive() {
        val apk = File(temporaryFolder.root, "base.apk")
        writeApk(apk, listOf(
            Attribute("package", "com.example.game"),
            Attribute("versionCode", "17")
        ))

        val result = ApkManifestParser.readFromApk(apk)

        assertEquals("com.example.game", result.packageName)
        assertNull(result.splitName)
        assertNull(result.configForSplit)
        assertNull(result.isFeatureSplit)
    }

    @Test
    fun parsesFeatureAndConfigurationSplitMetadata() {
        val feature = ApkManifestParser.parse(manifestBytes(listOf(
            Attribute("package", "com.example.game"),
            Attribute("split", "feature_worlds"),
            Attribute("isFeatureSplit", "true", boolean = true)
        )))
        assertEquals("feature_worlds", feature.splitName)
        assertTrue(feature.isFeatureSplit == true)

        val config = ApkManifestParser.parse(manifestBytes(listOf(
            Attribute("package", "com.example.game"),
            Attribute("split", "config.arm64_v8a"),
            Attribute("configForSplit", "base"),
            Attribute("isFeatureSplit", "false", boolean = false)
        )))
        assertEquals("config.arm64_v8a", config.splitName)
        assertEquals("base", config.configForSplit)
        assertFalse(config.isFeatureSplit == true)
    }

    @Test(expected = java.io.IOException::class)
    fun rejectsTruncatedBinaryManifest() {
        ApkManifestParser.parse(byteArrayOf(3, 0, 8, 0, 16, 0, 0, 0))
    }

    private fun writeApk(file: File, attributes: List<Attribute>) {
        ZipOutputStream(FileOutputStream(file)).use { zip ->
            zip.putNextEntry(ZipEntry("AndroidManifest.xml"))
            zip.write(manifestBytes(attributes))
            zip.closeEntry()
        }
    }

    private data class Attribute(
        val name: String,
        val value: String,
        val boolean: Boolean? = null
    )

    private fun manifestBytes(attributes: List<Attribute>): ByteArray {
        val strings = linkedSetOf("manifest")
        attributes.forEach {
            strings += it.name
            if (it.boolean == null) strings += it.value
        }
        val stringList = strings.toList()
        val stringIndexes = stringList.withIndex().associate { it.value to it.index }

        val stringPool = ByteArrayOutputStream()
        stringPool.writeU16(0x0001)
        stringPool.writeU16(28)
        stringPool.writeInt(0)
        stringPool.writeInt(stringList.size)
        stringPool.writeInt(0)
        stringPool.writeInt(0x00000100)
        stringPool.writeInt(28 + stringList.size * 4)
        stringPool.writeInt(0)
        val offsets = ByteArrayOutputStream()
        val data = ByteArrayOutputStream()
        stringList.forEach { value ->
            offsets.writeInt(data.size())
            val bytes = value.toByteArray(StandardCharsets.UTF_8)
            data.writeLength8(value.length)
            data.writeLength8(bytes.size)
            data.write(bytes)
            data.write(0)
        }
        stringPool.write(offsets.toByteArray())
        stringPool.write(data.toByteArray())
        val poolBytes = stringPool.toByteArray()
        poolBytes.setInt(4, poolBytes.size)

        val startElement = ByteArrayOutputStream()
        val elementSize = 36 + attributes.size * 20
        startElement.writeU16(0x0102)
        startElement.writeU16(16)
        startElement.writeInt(elementSize)
        startElement.writeInt(1)
        startElement.writeInt(-1)
        startElement.writeInt(-1)
        startElement.writeInt(stringIndexes.getValue("manifest"))
        startElement.writeU16(20)
        startElement.writeU16(20)
        startElement.writeU16(attributes.size)
        startElement.writeU16(0)
        startElement.writeU16(0)
        startElement.writeU16(0)
        attributes.forEach { attribute ->
            startElement.writeInt(-1)
            startElement.writeInt(stringIndexes.getValue(attribute.name))
            startElement.writeInt(
                if (attribute.boolean == null) stringIndexes.getValue(attribute.value) else -1
            )
            startElement.writeU16(8)
            startElement.write(0)
            startElement.write(if (attribute.boolean == null) 0x03 else 0x12)
            startElement.writeInt(
                if (attribute.boolean == null) stringIndexes.getValue(attribute.value)
                else if (attribute.boolean) 1 else 0
            )
        }

        val body = poolBytes + startElement.toByteArray()
        val xml = ByteArrayOutputStream()
        xml.writeU16(0x0003)
        xml.writeU16(8)
        xml.writeInt(8 + body.size)
        xml.write(body)
        return xml.toByteArray()
    }

    private fun ByteArrayOutputStream.writeLength8(value: Int) {
        require(value in 0..127)
        write(value)
    }

    private fun ByteArrayOutputStream.writeU16(value: Int) {
        write(value and 0xFF)
        write((value ushr 8) and 0xFF)
    }

    private fun ByteArrayOutputStream.writeInt(value: Int) {
        write(value and 0xFF)
        write((value ushr 8) and 0xFF)
        write((value ushr 16) and 0xFF)
        write((value ushr 24) and 0xFF)
    }

    private fun ByteArray.setInt(offset: Int, value: Int) {
        this[offset] = (value and 0xFF).toByte()
        this[offset + 1] = ((value ushr 8) and 0xFF).toByte()
        this[offset + 2] = ((value ushr 16) and 0xFF).toByte()
        this[offset + 3] = ((value ushr 24) and 0xFF).toByte()
    }
}
