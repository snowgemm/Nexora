package com.snowgemm.nexora.packages

import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.content.pm.Signature
import android.content.pm.SigningInfo
import android.os.Build
import android.os.CancellationSignal
import java.io.File
import java.io.FileInputStream
import java.io.IOException
import java.security.MessageDigest
import java.util.Locale
import java.util.zip.ZipFile

internal enum class ApkSignatureVerification {
    VERIFIED_BY_ANDROID,
    UNAVAILABLE_ON_THIS_ANDROID_VERSION,
    FAILED
}

internal data class ApkInspectionReport(
    val appLabel: String,
    val packageName: String,
    val versionName: String?,
    val versionCode: Long,
    val minSdkVersion: Int?,
    val targetSdkVersion: Int,
    val manifestSplitName: String?,
    val configForSplit: String?,
    val isFeatureSplit: Boolean?,
    val nativeAbis: Set<String>,
    val deviceAbis: List<String>,
    val apkSha256: String,
    val certificateSha256: List<String>,
    val currentSignerSha256: Set<String>,
    val signatureVerification: ApkSignatureVerification,
    val signatureVerificationDetail: String
) {
    fun formatSummary(fileSizeBytes: Long): String = buildString {
        appendLine("APK inspection — metadata, not a safety verdict")
        appendLine("App: " + appLabel)
        appendLine("Package: " + packageName)
        appendLine("Version: " + (versionName ?: "not declared") + " (code " + versionCode + ")")
        appendLine("Minimum Android SDK: " + (minSdkVersion?.toString() ?: "not exposed on this Android version"))
        appendLine("Target Android SDK: " + targetSdkVersion)
        appendLine("File size: " + fileSizeBytes + " bytes")
        appendLine("Manifest split name: " + (manifestSplitName ?: "(base APK)"))
        appendLine("Configuration target: " + (configForSplit ?: "not declared"))
        appendLine(
            "Split role: " + when {
                manifestSplitName == null -> "base"
                isFeatureSplit == true -> "feature"
                isFeatureSplit == false -> "configuration"
                else -> "unknown split type"
            }
        )
        appendLine(
            "Native ABIs in this APK: " +
                if (nativeAbis.isEmpty()) "no native .so libraries found"
                else nativeAbis.sorted().joinToString()
        )
        val matchingAbis = nativeAbis.intersect(deviceAbis.toSet())
        appendLine(
            "Device ABI match: " +
                when {
                    nativeAbis.isEmpty() -> "not applicable (no native libraries)"
                    matchingAbis.isNotEmpty() -> matchingAbis.sorted().joinToString()
                    else -> "no match in this APK; another split may be required"
                }
        )
        appendLine("Signing-certificate SHA-256 fingerprints (history where available):")
        if (certificateSha256.isEmpty()) {
            appendLine("  unavailable")
        } else {
            certificateSha256.forEach { appendLine("  " + it) }
        }
        appendLine("Current signer SHA-256: " + currentSignerSha256.sorted().joinToString().ifBlank { "unavailable" })
        appendLine("Android signature verification: " + signatureVerificationDetail)
        appendLine("APK SHA-256: " + apkSha256)
        append("Scope: metadata and one-file inspection only. This is not a malware, provenance, licensing, or installability verdict.")
    }
}

internal class ApkPackageInspector(
    private val packageManager: PackageManager
) {
    fun inspect(
        apk: File,
        cancellationSignal: CancellationSignal? = null
    ): ApkInspectionReport {
        cancellationSignal?.throwIfCanceled()
        if (!apk.isFile || apk.length() <= 0L) {
            throw IOException("The selected APK is empty or is not a regular file")
        }

        val info = loadPackageInfo(apk)
            ?: throw IOException("Android could not parse this file as an APK")
        val applicationInfo = info.applicationInfo
            ?: throw IOException("APK metadata does not contain application information")

        applicationInfo.sourceDir = apk.absolutePath
        applicationInfo.publicSourceDir = apk.absolutePath
        val packageName = info.packageName
            ?: throw IOException("APK metadata does not contain a package name")
        val label = runCatching {
            packageManager.getApplicationLabel(applicationInfo).toString()
        }.getOrDefault(packageName).ifBlank { packageName }

        cancellationSignal?.throwIfCanceled()
        val manifest = ApkManifestParser.readFromApk(apk, cancellationSignal)
        if (manifest.packageName != packageName) {
            throw IOException("Android manifest package identity does not match PackageManager metadata")
        }
        val archiveAbis = ApkArchiveAnalyzer.readNativeAbis(apk, cancellationSignal)
        val verification = verifyWithAndroidWhenAvailable(apk)
        val fingerprints = readCertificateFingerprints(info).toMutableSet()
        fingerprints.addAll(verification.certificateFingerprints)
        val currentSignerFingerprints = readCurrentSignerFingerprints(info)

        return ApkInspectionReport(
            appLabel = label,
            packageName = packageName,
            versionName = info.versionName,
            versionCode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                info.longVersionCode
            } else {
                @Suppress("DEPRECATION")
                info.versionCode.toLong()
            },
            minSdkVersion = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                applicationInfo.minSdkVersion
            } else {
                null
            },
            targetSdkVersion = applicationInfo.targetSdkVersion,
            manifestSplitName = manifest.splitName,
            configForSplit = manifest.configForSplit,
            isFeatureSplit = manifest.isFeatureSplit,
            nativeAbis = archiveAbis,
            deviceAbis = Build.SUPPORTED_ABIS.toList(),
            apkSha256 = sha256(apk, cancellationSignal),
            certificateSha256 = fingerprints.sorted(),
            currentSignerSha256 = currentSignerFingerprints,
            signatureVerification = verification.status,
            signatureVerificationDetail = verification.detail
        )
    }

    private fun loadPackageInfo(apk: File): PackageInfo? {
        // Request the legacy signatures flag as well: some Android versions
        // (observed on API 29) do not populate signingInfo for archive paths.
        val flags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            PackageManager.GET_SIGNING_CERTIFICATES or
                @Suppress("DEPRECATION")
                PackageManager.GET_SIGNATURES
        } else {
            @Suppress("DEPRECATION")
            PackageManager.GET_SIGNATURES
        }
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            packageManager.getPackageArchiveInfo(
                apk.absolutePath,
                PackageManager.PackageInfoFlags.of(flags.toLong())
            )
        } else {
            @Suppress("DEPRECATION")
            packageManager.getPackageArchiveInfo(apk.absolutePath, flags)
        }
    }

    @Suppress("DEPRECATION")
    private fun readCertificateFingerprints(info: PackageInfo): Set<String> {
        val fromSigningInfo: List<Signature> = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            val signingInfo = info.signingInfo
            when {
                signingInfo == null -> emptyList()
                signingInfo.hasMultipleSigners() -> signingInfo.apkContentsSigners.orEmpty().toList()
                else -> signingInfo.signingCertificateHistory.orEmpty().toList()
            }
        } else {
            emptyList()
        }
        val signatures = fromSigningInfo.ifEmpty {
            @Suppress("DEPRECATION")
            info.signatures.orEmpty().toList()
        }
        return signatures.mapTo(LinkedHashSet()) { certificate ->
            CertificateFingerprint.sha256(certificate.toByteArray())
        }
    }

    @Suppress("DEPRECATION")
    private fun readCurrentSignerFingerprints(info: PackageInfo): Set<String> {
        val fromSigningInfo: List<Signature> = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            val signingInfo = info.signingInfo
            when {
                signingInfo == null -> emptyList()
                signingInfo.hasMultipleSigners() -> signingInfo.apkContentsSigners.orEmpty().toList()
                else -> listOfNotNull(signingInfo.signingCertificateHistory.orEmpty().lastOrNull())
            }
        } else {
            emptyList()
        }
        val currentSigners = fromSigningInfo.ifEmpty {
            @Suppress("DEPRECATION")
            info.signatures.orEmpty().toList()
        }
        return currentSigners.mapTo(LinkedHashSet()) { signer ->
            CertificateFingerprint.sha256(signer.toByteArray())
        }
    }

    @Suppress("NewApi")
    private fun verifyWithAndroidWhenAvailable(apk: File): VerificationResult {
        if (Build.VERSION.SDK_INT < 36) {
            return VerificationResult(
                status = ApkSignatureVerification.UNAVAILABLE_ON_THIS_ANDROID_VERSION,
                detail = "not available below Android API 36; certificate metadata only",
                certificateFingerprints = emptySet()
            )
        }

        return try {
            val verifiedInfo = PackageManager.getVerifiedSigningInfo(
                apk.absolutePath,
                SigningInfo.VERSION_SIGNING_BLOCK_V2
            )
            val signatures = if (verifiedInfo.hasMultipleSigners()) {
                verifiedInfo.apkContentsSigners.orEmpty().toList()
            } else {
                verifiedInfo.signingCertificateHistory.orEmpty().toList()
            }
            val fingerprints = signatures.mapTo(LinkedHashSet()) { signature ->
                CertificateFingerprint.sha256(signature.toByteArray())
            }
            VerificationResult(
                status = ApkSignatureVerification.VERIFIED_BY_ANDROID,
                detail = "verified by Android (minimum APK Signature Scheme v2)",
                certificateFingerprints = fingerprints
            )
        } catch (failure: Exception) {
            VerificationResult(
                status = ApkSignatureVerification.FAILED,
                detail = "Android verification failed: " +
                    (failure.message?.take(180) ?: failure.javaClass.simpleName),
                certificateFingerprints = emptySet()
            )
        }
    }

    private data class VerificationResult(
        val status: ApkSignatureVerification,
        val detail: String,
        val certificateFingerprints: Set<String>
    )

    private fun sha256(file: File, cancellationSignal: CancellationSignal?): String {
        val digest = MessageDigest.getInstance("SHA-256")
        FileInputStream(file).use { input ->
            val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
            while (true) {
                cancellationSignal?.throwIfCanceled()
                val read = input.read(buffer)
                if (read < 0) break
                if (read > 0) digest.update(buffer, 0, read)
            }
        }
        return digest.digest().toHex()
    }
}

internal object ApkArchiveAnalyzer {
    private const val MAX_ARCHIVE_ENTRIES = 100_000
    private val abiPattern = Regex("[A-Za-z0-9_-]{1,64}")

    fun readNativeAbis(
        apk: File,
        cancellationSignal: CancellationSignal? = null
    ): Set<String> {
        val abis = sortedSetOf<String>()
        ZipFile(apk).use { archive ->
            val entries = archive.entries()
            var scannedEntries = 0
            while (entries.hasMoreElements()) {
                cancellationSignal?.throwIfCanceled()
                if (++scannedEntries > MAX_ARCHIVE_ENTRIES) {
                    throw IOException("APK contains more than " + MAX_ARCHIVE_ENTRIES + " ZIP entries")
                }
                val entry = entries.nextElement()
                nativeAbiFromEntry(entry.name)?.let(abis::add)
            }
        }
        return abis
    }

    internal fun nativeAbiFromEntry(entryName: String): String? {
        val segments = entryName.split('/')
        if (segments.size < 3 || segments[0] != "lib") return null
        if (!segments.last().endsWith(".so", ignoreCase = true)) return null
        return segments[1].takeIf(abiPattern::matches)
    }
}

/**
 * Returns the currently installed package signer set, using the same rotation
 * semantics as the APK archive inspector. Used only to validate updates to an
 * existing Minecraft Bedrock installation.
 */
internal object InstalledPackageSigner {
    @Suppress("DEPRECATION")
    fun currentSignerSha256(
        packageManager: PackageManager,
        packageName: String
    ): Set<String> {
        val flags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            PackageManager.GET_SIGNING_CERTIFICATES
        } else {
            PackageManager.GET_SIGNATURES
        }
        val info = try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                packageManager.getPackageInfo(
                    packageName,
                    PackageManager.PackageInfoFlags.of(flags.toLong())
                )
            } else {
                packageManager.getPackageInfo(packageName, flags)
            }
        } catch (_: PackageManager.NameNotFoundException) {
            throw IOException(
                "Minecraft Bedrock is not installed. Install the official game first; Nexora only prepares updates to an existing installation."
            )
        }

        val signers = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            val signingInfo = info.signingInfo
                ?: throw IOException("Android did not expose Minecraft's installed signing information.")
            if (signingInfo.hasMultipleSigners()) {
                signingInfo.apkContentsSigners.orEmpty().toList()
            } else {
                listOfNotNull(signingInfo.signingCertificateHistory.orEmpty().lastOrNull())
            }
        } else {
            info.signatures.orEmpty().toList()
        }

        if (signers.isEmpty()) {
            throw IOException("Android did not expose the current Minecraft signing certificate.")
        }
        return signers.mapTo(LinkedHashSet()) { signer ->
            CertificateFingerprint.sha256(signer.toByteArray())
        }
    }
}

internal object CertificateFingerprint {
    /** Canonical uppercase SHA-256 encoding shared by APK and installed-package inspection. */
    fun sha256(certificateBytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(certificateBytes).toHex()
}

private fun ByteArray.toHex(): String = joinToString("") { byte ->
    "%02X".format(Locale.ROOT, byte.toInt() and 0xFF)
}
