package com.snowgemm.nexora.updates

import android.content.Context
import android.content.Intent
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import androidx.core.content.FileProvider
import com.snowgemm.nexora.BuildConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URI
import java.net.URL
import java.security.MessageDigest

enum class UpdateChannel(val tag: String, val label: String) {
    NIGHTLY("nightly", "Nightly"),
    STABLE("stable", "Stable")
}

data class AppUpdate(
    val channel: UpdateChannel,
    val versionName: String,
    val versionCode: Int,
    val commit: String,
    val notes: String,
    val fileName: String,
    val downloadUrl: String,
    val sha256: String,
    val sizeBytes: Long
)

object UpdatePreferences {
    private const val PREFS = "nexora_updates"
    private const val NIGHTLY_OPT_IN = "nightly_opt_in"

    fun receivesNightly(context: Context): Boolean =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getBoolean(NIGHTLY_OPT_IN, BuildConfig.FLAVOR == "nightly")

    fun setReceivesNightly(context: Context, enabled: Boolean) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(NIGHTLY_OPT_IN, enabled)
            .apply()
    }
}

class UpdateCenter(private val context: Context) {
    suspend fun checkForUpdate(channel: UpdateChannel): AppUpdate? = withContext(Dispatchers.IO) {
        val release = getJson("https://api.github.com/repos/snowgemm/Nexora/releases/tags/${channel.tag}")
        val expectedPrerelease = channel == UpdateChannel.NIGHTLY
        if (release.optString("tag_name") != channel.tag ||
            release.optBoolean("draft", true) ||
            release.optBoolean("prerelease") != expectedPrerelease
        ) {
            throw IOException("GitHub returned release metadata for the wrong update channel.")
        }

        val assets = release.optJSONArray("assets")
            ?: throw IOException("Release metadata has no assets.")
        val manifestName = "Nexora-${channel.label}-Update.json"
        val manifestUrl = (0 until assets.length())
            .map { assets.getJSONObject(it) }
            .firstOrNull { it.optString("name") == manifestName }
            ?.optString("browser_download_url")
            ?.takeIf(String::isNotBlank)
            ?: throw IOException("The ${channel.label} update manifest is not published yet.")
        UpdateEndpointPolicy.requireReleaseAsset(manifestUrl, channel.tag, manifestName)

        val manifest = JSONObject(getText(manifestUrl))
        if (manifest.optInt("schemaVersion") != 1 ||
            manifest.optString("channel") != channel.tag
        ) {
            throw IOException("The update manifest is invalid or belongs to another channel.")
        }

        val versionCode = manifest.optLong("versionCode", -1L)
        val versionName = manifest.optString("versionName")
        val commit = manifest.optString("commit")
        if (versionCode !in 1..Int.MAX_VALUE.toLong() ||
            !versionName.matches(VERSION_NAME_PATTERN) ||
            !commit.matches(COMMIT_PATTERN)
        ) {
            throw IOException("The update manifest has invalid version metadata.")
        }
        if (versionCode <= installedVersionCode()) return@withContext null

        val abi = Build.SUPPORTED_ABIS.firstOrNull { it == "arm64-v8a" || it == "x86_64" }
            ?: throw IOException("This device ABI is not supported by Nexora builds.")
        val asset = manifest.optJSONObject("assets")?.optJSONObject(abi)
            ?: throw IOException("No APK is available for this device architecture.")
        val expectedFileName = "Nexora-${channel.label}-$abi.apk"
        val fileName = asset.optString("file")
        val downloadUrl = asset.optString("url")
        val sha256 = asset.optString("sha256").lowercase()
        val sizeBytes = asset.optLong("sizeBytes", -1L)
        UpdateEndpointPolicy.requireReleaseAsset(downloadUrl, channel.tag, expectedFileName)

        if (fileName != expectedFileName ||
            !sha256.matches(SHA256_PATTERN) ||
            sizeBytes !in 1L..MAX_APK_BYTES
        ) {
            throw IOException("The update manifest contains invalid APK metadata.")
        }

        AppUpdate(
            channel = channel,
            versionName = versionName,
            versionCode = versionCode.toInt(),
            commit = commit,
            notes = release.optString("body").take(MAX_CHANGELOG_CHARS),
            fileName = fileName,
            downloadUrl = downloadUrl,
            sha256 = sha256,
            sizeBytes = sizeBytes
        )
    }

    suspend fun pruneStaleDownloads() = withContext(Dispatchers.IO) {
        val directory = File(context.cacheDir, "updates")
        val files = directory.listFiles() ?: return@withContext
        val now = System.currentTimeMillis()
        for (file in files) {
            val maxAge = when {
                file.name.endsWith(".part") -> PARTIAL_MAX_AGE_MS
                file.extension.equals("apk", ignoreCase = true) -> VERIFIED_MAX_AGE_MS
                else -> continue
            }
            if (now - file.lastModified() > maxAge) file.delete()
        }
    }

    suspend fun downloadAndVerify(
        update: AppUpdate,
        onProgress: suspend (downloaded: Long, total: Long) -> Unit
    ): File = withContext(Dispatchers.IO) {
        UpdateEndpointPolicy.requireReleaseAsset(
            update.downloadUrl,
            update.channel.tag,
            update.fileName
        )
        val supportedAbi = Build.SUPPORTED_ABIS.firstOrNull {
            it == "arm64-v8a" || it == "x86_64"
        } ?: throw IOException("This device ABI is not supported by Nexora builds.")
        val expectedFileName = "Nexora-${update.channel.label}-$supportedAbi.apk"
        if (update.fileName != expectedFileName ||
            !update.sha256.matches(SHA256_PATTERN) ||
            update.sizeBytes !in 1L..MAX_APK_BYTES
        ) {
            throw IOException("The update details are invalid.")
        }

        val directory = File(context.cacheDir, "updates")
        if (!directory.exists() && !directory.mkdirs()) {
            throw IOException("Could not create the update cache directory.")
        }
        if (!directory.isDirectory) throw IOException("The update cache path is not a directory.")

        val cacheFileName = "${update.channel.tag}-${update.versionCode}-${update.sha256.take(12)}-${update.fileName}"
        val destination = File(directory, cacheFileName)
        val partial = File(directory, "$cacheFileName.${System.nanoTime()}.part")
        val connection = openConnection(update.downloadUrl)
        try {
            val announcedSize = connection.contentLength.toLong()
            if (announcedSize > 0 && announcedSize != update.sizeBytes) {
                throw IOException("The APK size does not match the update manifest.")
            }
            connection.inputStream.use { input ->
                partial.outputStream().buffered().use { output ->
                    val buffer = ByteArray(64 * 1024)
                    var downloaded = 0L
                    var lastReported = 0L
                    while (true) {
                        currentCoroutineContext().ensureActive()
                        val count = input.read(buffer)
                        if (count < 0) break
                        downloaded += count
                        if (downloaded > update.sizeBytes || downloaded > MAX_APK_BYTES) {
                            throw IOException("The APK exceeds its declared size limit.")
                        }
                        output.write(buffer, 0, count)
                        if (downloaded - lastReported >= PROGRESS_STEP_BYTES) {
                            lastReported = downloaded
                            withContext(Dispatchers.Main) {
                                onProgress(downloaded, update.sizeBytes)
                            }
                        }
                    }
                    output.flush()
                    if (downloaded != update.sizeBytes) {
                        throw IOException("The APK download is incomplete.")
                    }
                    withContext(Dispatchers.Main) {
                        onProgress(downloaded, update.sizeBytes)
                    }
                }
            }

            if (!sha256(partial).equals(update.sha256, ignoreCase = true)) {
                throw IOException("SHA-256 verification failed. The downloaded APK was rejected.")
            }
            verifyPackageIdentity(partial, update)
            if (destination.exists()) {
                if (sha256(destination).equals(update.sha256, ignoreCase = true)) {
                    verifyPackageIdentity(destination, update)
                    partial.delete()
                    return@withContext destination
                }
                if (!destination.delete()) {
                    throw IOException("Could not replace the corrupted cached APK.")
                }
            }
            if (!partial.renameTo(destination)) {
                throw IOException("Could not finalize the verified APK download.")
            }
            destination
        } catch (failure: Exception) {
            partial.delete()
            throw failure
        } finally {
            connection.disconnect()
        }
    }

    /**
     * Returns false after opening Android's per-app install permission screen.
     * The user can return and tap Install again once permission has been granted.
     */
    fun openInstaller(activityContext: Context, apk: File): Boolean {
        if (!apk.isFile) throw IOException("The verified update APK is no longer available.")
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O &&
            !activityContext.packageManager.canRequestPackageInstalls()
        ) {
            val settings = Intent(
                android.provider.Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                Uri.parse("package:${activityContext.packageName}")
            )
            activityContext.startActivity(settings)
            return false
        }
        val uri = FileProvider.getUriForFile(
            activityContext, "${activityContext.packageName}.updates", apk
        )
        val install = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, "application/vnd.android.package-archive")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        activityContext.startActivity(install)
        return true
    }

    private fun installedVersionCode(): Long {
        val installed = context.packageManager.getPackageInfo(context.packageName, 0)
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            installed.longVersionCode
        } else {
            @Suppress("DEPRECATION") installed.versionCode.toLong()
        }
    }

    private fun verifyPackageIdentity(apk: File, update: AppUpdate) {
        val flags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            PackageManager.GET_SIGNING_CERTIFICATES
        } else {
            @Suppress("DEPRECATION") PackageManager.GET_SIGNATURES
        }
        val downloaded = context.packageManager.getPackageArchiveInfo(apk.absolutePath, flags)
            ?: throw IOException("Android could not read the downloaded APK manifest.")
        val apkVersionCode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            downloaded.longVersionCode
        } else {
            @Suppress("DEPRECATION") downloaded.versionCode.toLong()
        }
        if (downloaded.packageName != context.packageName ||
            apkVersionCode != update.versionCode.toLong() ||
            downloaded.versionName != update.versionName
        ) {
            throw IOException("The APK package identity or version does not match the update manifest.")
        }

        val installed = context.packageManager.getPackageInfo(context.packageName, flags)
        if (signerDigests(downloaded) != signerDigests(installed)) {
            throw IOException("The APK signing certificate does not match the installed Nexora app.")
        }
    }

    @Suppress("DEPRECATION")
    private fun signerDigests(info: PackageInfo): Set<String> {
        val signatures = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            info.signingInfo?.apkContentsSigners
        } else {
            info.signatures
        } ?: throw IOException("Could not read the APK signing certificate.")
        return signatures.map { signature ->
            MessageDigest.getInstance("SHA-256").digest(signature.toByteArray())
                .joinToString("") { "%02x".format(it) }
        }.toSet()
    }

    private fun sha256(file: File): String = file.inputStream().buffered().use { input ->
        val digest = MessageDigest.getInstance("SHA-256")
        val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
        while (true) {
            val count = input.read(buffer)
            if (count < 0) break
            digest.update(buffer, 0, count)
        }
        digest.digest().joinToString("") { "%02x".format(it) }
    }

    private fun getJson(url: String): JSONObject = JSONObject(getText(url))

    private fun getText(url: String): String {
        val connection = openConnection(url)
        return try {
            connection.inputStream.bufferedReader(Charsets.UTF_8).use { reader ->
                val output = StringBuilder()
                val buffer = CharArray(8192)
                while (true) {
                    val count = reader.read(buffer)
                    if (count < 0) break
                    if (output.length + count > MAX_METADATA_CHARS) {
                        throw IOException("GitHub update metadata is unexpectedly large.")
                    }
                    output.append(buffer, 0, count)
                }
                output.toString()
            }
        } finally {
            connection.disconnect()
        }
    }

    private fun openConnection(rawUrl: String): HttpURLConnection {
        var currentUrl: URI = UpdateEndpointPolicy.requireTrustedHttps(rawUrl)
        for (redirectCount in 0..MAX_REDIRECTS) {
            val connection = (URL(currentUrl.toString()).openConnection() as HttpURLConnection).apply {
                instanceFollowRedirects = false
                connectTimeout = 15_000
                readTimeout = 30_000
                requestMethod = "GET"
                setRequestProperty("Accept", "application/vnd.github+json")
                setRequestProperty("User-Agent", "Nexora-Updater")
            }
            val status = try {
                connection.responseCode
            } catch (failure: Exception) {
                connection.disconnect()
                throw failure
            }
            if (status in REDIRECT_STATUS_CODES) {
                val location = connection.getHeaderField("Location")
                connection.disconnect()
                if (redirectCount == MAX_REDIRECTS) {
                    throw IOException("GitHub redirected the update request too many times.")
                }
                currentUrl = UpdateEndpointPolicy.resolveRedirect(currentUrl, location)
                continue
            }
            if (status !in 200..299) {
                connection.disconnect()
                throw IOException("GitHub update service returned HTTP $status.")
            }
            return connection
        }
        throw IOException("GitHub update service returned too many redirects.")
    }

    private companion object {
        val VERSION_NAME_PATTERN = Regex("^[0-9A-Za-z][0-9A-Za-z.+-]{0,63}$")
        val COMMIT_PATTERN = Regex("^[a-f0-9]{40}$")
        val SHA256_PATTERN = Regex("^[a-f0-9]{64}$")
        val REDIRECT_STATUS_CODES = setOf(301, 302, 303, 307, 308)
        const val MAX_APK_BYTES = 256L * 1024L * 1024L
        const val MAX_METADATA_CHARS = 1_000_000
        const val MAX_CHANGELOG_CHARS = 64_000
        const val PROGRESS_STEP_BYTES = 256L * 1024L
        const val MAX_REDIRECTS = 5
        const val PARTIAL_MAX_AGE_MS = 24L * 60 * 60 * 1000
        const val VERIFIED_MAX_AGE_MS = 14L * 24 * 60 * 60 * 1000
    }
}
