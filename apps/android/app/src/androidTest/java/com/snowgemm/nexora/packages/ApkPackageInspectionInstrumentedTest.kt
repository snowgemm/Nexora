package com.snowgemm.nexora.packages

import android.content.pm.PackageManager
import android.os.Build
import android.os.CancellationSignal
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * On-device validation of APK metadata, certificate and split handling (roadmap items
 * "APK inspection for Android 11+" and "Validate base/feature/configuration APK
 * fixtures and compare results with PackageInstaller on devices and emulators").
 *
 * Every APK inspected here is either this app's own installed base/split APK set or a
 * synthetic in-memory fixture — never a third-party binary.
 */
@RunWith(AndroidJUnit4::class)
class ApkPackageInspectionInstrumentedTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext

    @Test
    fun inspectsTheInstalledBaseApkAndCrossChecksPackageManager() {
        val apk = File(context.applicationInfo.sourceDir)
        val report = ApkPackageInspector(context.packageManager).inspect(apk, CancellationSignal())

        assertEquals(context.packageName, report.packageName)

        val installed = requireNotNull(
            context.packageManager.getPackageInfo(context.packageName, 0)
        )
        val appInfo = requireNotNull(installed.applicationInfo)
        val expectedVersion = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            installed.longVersionCode
        } else {
            @Suppress("DEPRECATION")
            installed.versionCode.toLong()
        }
        assertEquals(expectedVersion, report.versionCode)

        // The reported APK SHA-256 matches an independent digest of the same file.
        val digest = MessageDigest.getInstance("SHA-256")
        apk.inputStream().use { input ->
            val buffer = ByteArray(8192)
            while (true) {
                val read = input.read(buffer)
                if (read < 0) break
                digest.update(buffer, 0, read)
            }
        }
        val expectedSha = digest.digest().joinToString("") { "%02x".format(it) }
        assertEquals(expectedSha, report.apkSha256)

        // Certificate metadata exists and agrees with PackageManager's signing info.
        assertTrue(report.certificateSha256.isNotEmpty())
        assertTrue(report.currentSignerSha256.isNotEmpty())
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            val signing = context.packageManager
                .getPackageInfo(context.packageName, PackageManager.GET_SIGNING_CERTIFICATES)
                .signingInfo
            val pmSigners = (signing?.apkContentsSigners ?: emptyArray())
                .map { sha256Hex(it.toByteArray()) }
                .toSet()
            assertTrue(
                "PackageManager signers $pmSigners must appear in the report " +
                    "(${report.currentSignerSha256})",
                pmSigners.any { it in report.currentSignerSha256 }
            )
        }
        // On this modern Android version the cryptographic verification path runs and
        // must not report a failed verification for our own, properly signed APK.
        assertNotEquals(ApkSignatureVerification.FAILED, report.signatureVerification)
        assertTrue(report.signatureVerificationDetail.isNotBlank())

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            assertEquals(appInfo.minSdkVersion, report.minSdkVersion ?: appInfo.minSdkVersion)
        }
        assertEquals(appInfo.targetSdkVersion, report.targetSdkVersion)
    }

    @Test
    fun rejectsFilesThatAreNotApks() {
        val garbage = File(context.cacheDir, "not-an-apk.bin").apply {
            writeBytes(ByteArray(64) { it.toByte() })
        }
        try {
            val failure = runCatching {
                ApkPackageInspector(context.packageManager).inspect(garbage, CancellationSignal())
            }.exceptionOrNull()
            assertTrue("Expected a rejection, got $failure", failure is IOException)
        } finally {
            garbage.delete()
        }
    }

    @Test
    fun parsesFeatureAndConfigurationSplitManifestsOnDevice() {
        // Synthetic base/feature/configuration fixtures validated on the emulator itself.
        val feature = ApkManifestParser.parse(
            manifestBytes(
                listOf(
                    Attribute("package", "com.example.game"),
                    Attribute("split", "feature_worlds"),
                    Attribute("isFeatureSplit", "true", boolean = true)
                )
            )
        )
        assertEquals("feature_worlds", feature.splitName)
        assertEquals(true, feature.isFeatureSplit)

        val config = ApkManifestParser.parse(
            manifestBytes(
                listOf(
                    Attribute("package", "com.example.game"),
                    Attribute("split", "config.arm64_v8a"),
                    Attribute("configForSplit", "base"),
                    Attribute("isFeatureSplit", "false", boolean = false)
                )
            )
        )
        assertEquals("config.arm64_v8a", config.splitName)
        assertEquals("base", config.configForSplit)
        assertEquals(false, config.isFeatureSplit)

        val base = ApkManifestParser.parse(
            manifestBytes(listOf(Attribute("package", "com.example.game")))
        )
        assertNull(base.splitName)
        assertNull(base.configForSplit)
    }

    @Test
    fun crossChecksInstalledSplitFilesAgainstPackageManagerAndValidator() {
        val pm = context.packageManager
        val info = requireNotNull(pm.getPackageInfo(context.packageName, 0))
        val appInfo = requireNotNull(info.applicationInfo)
        val installedFiles = listOfNotNull(appInfo.sourceDir) +
            appInfo.splitSourceDirs.orEmpty()

        val inspector = ApkPackageInspector(pm)
        val reports = installedFiles.map { path ->
            inspector.inspect(File(path), CancellationSignal())
        }

        // Exactly one base APK; the split set must agree with PackageManager's own
        // view (splitSourceDirs is the flag-independent source of truth, and
        // splitNames is compared whenever the platform exposes it).
        assertEquals(1, reports.count { it.manifestSplitName == null })
        val pmSplitCount = appInfo.splitSourceDirs?.size ?: 0
        val ourSplits = reports.mapNotNull { it.manifestSplitName }.toSet()
        assertEquals("PackageManager split count vs inspector", pmSplitCount, ourSplits.size)
        info.splitNames?.toSet()?.let { pmSplits ->
            assertEquals("PackageManager vs inspector split names", pmSplits, ourSplits)
        }

        // Every installed file parses with the installed package identity.
        reports.forEach { assertEquals(context.packageName, it.packageName) }

        // The install preflight validator accepts the device's own installed set.
        val artifacts = reports.mapIndexed { index, report ->
            ApkSplitArtifact(
                displayName = "installed-$index",
                packageName = report.packageName,
                versionCode = report.versionCode,
                splitName = report.manifestSplitName,
                configForSplit = report.configForSplit,
                isFeatureSplit = report.isFeatureSplit,
                currentSignerSha256 = report.currentSignerSha256,
                fileSha256 = report.apkSha256,
                fileSizeBytes = File(installedFiles[index]).length(),
                nativeAbis = report.nativeAbis,
                signatureVerification = report.signatureVerification
            )
        }
        val preflight = ApkSplitSetValidator.validate(artifacts, Build.SUPPORTED_ABIS.toSet())
        assertTrue(preflight.formatSummary(), preflight.isConsistent)
    }

    private fun sha256Hex(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes)
            .joinToString("") { "%02x".format(it) }

    private data class Attribute(
        val name: String,
        val value: String,
        val boolean: Boolean? = null
    )

    /** Minimal binary AndroidManifest.xml builder (same shape as the JVM unit tests). */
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
