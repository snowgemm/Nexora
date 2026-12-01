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
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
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
        val assets = release.optJSONArray("assets") ?: throw IOException("Release metadata has no assets.")
        val manifestName = "Nexora-${channel.label}-Update.json"
        val manifestUrl = (0 until assets.length())
            .map { assets.getJSONObject(it) }
            .firstOrNull { it.optString("name") == manifestName }
            ?.optString("browser_download_url")
            ?.takeIf(String::isNotBlank)
            ?: throw IOException("The ${channel.label} update manifest is not published yet.")

        val manifest = JSONObject(getText(manifestUrl))
        if (manifest.optInt("schemaVersion") != 1 || manifest.optString("channel") != channel.tag) {
            throw IOException("The update manifest is invalid or belongs to another channel.")
        }

        val abi = Build.SUPPORTED_ABIS.firstOrNull { it == "arm64-v8a" || it == "x86_64" }
            ?: throw IOException("This device ABI is not supported by Nexora builds.")
        val asset = manifest.optJSONObject("assets")?.optJSONObject(abi)
            ?: throw IOException("No APK is available for this device architecture.")
        val versionCode = manifest.optInt("versionCode", -1)
        val versionName = manifest.optString("versionName")
        if (versionCode <= 0 || versionName.isBlank()) throw IOException("The update manifest has no valid version.")
        if (versionCode <= BuildConfig.VERSION_CODE) return@withContext null

        val fileName = asset.optString("file")
        val downloadUrl = asset.optString("url")
        val sha256 = asset.optString("sha256").lowercase()
        val sizeBytes = asset.optLong("sizeBytes", -1L)
        val parsedUrl = Uri.parse(downloadUrl)
        val expectedPath = "/snowgemm/Nexora/releases/download/${channel.tag}/"
        if (!fileName.matches(Regex("^[A-Za-z0-9._-]+\\.apk$")) ||
            !fileName.startsWith("Nexora-${channel.label}-") ||
            parsedUrl.scheme != "https" ||
            parsedUrl.host != "github.com" ||
            !parsedUrl.path.orEmpty().startsWith(expectedPath) ||
            !sha256.matches(Regex("^[a-f0-9]{64}$")) ||
            sizeBytes !in 1L..MAX_APK_BYTES
        ) {
            throw IOException("The update manifest contains invalid APK metadata.")
        }

        AppUpdate(
            channel, versionName, versionCode, manifest.optString("commit"),
            release.optString("body"), fileName, downloadUrl, sha256, sizeBytes
        )
    }

    suspend fun downloadAndVerify(
        update: AppUpdate,
        onProgress: suspend (downloaded: Long, total: Long) -> Unit
    ): File = withContext(Dispatchers.IO) {
        val directory = File(context.cacheDir, "updates").apply { mkdirs() }
        if (!directory.isDirectory) throw IOException("Could not create the update cache directory.")
        val destination = File(directory, update.fileName)
        val connection = openConnection(update.downloadUrl)
        try {
            val announcedSize = connection.contentLength.toLong()
            if (announcedSize > 0 && announcedSize != update.sizeBytes) {
                throw IOException("The APK size does not match the update manifest.")
            }
            connection.inputStream.use { input ->
                destination.outputStream().buffered().use { output ->
                    val buffer = ByteArray(64 * 1024)
                    var downloaded = 0L
                    var lastReported = 0L
                    while (true) {
                        val count = input.read(buffer)
                        if (count < 0) break
                        downloaded += count
                        if (downloaded > update.sizeBytes || downloaded > MAX_APK_BYTES) {
                            throw IOException("The APK exceeds its declared size limit.")
                        }
                        output.write(buffer, 0, count)
                        if (downloaded - lastReported >= PROGRESS_STEP_BYTES) {
                            lastReported = downloaded
                            withContext(Dispatchers.Main) { onProgress(downloaded, update.sizeBytes) }
                        }
                    }
                    output.flush()
                    if (downloaded != update.sizeBytes) throw IOException("The APK download is incomplete.")
                    withContext(Dispatchers.Main) { onProgress(downloaded, update.sizeBytes) }
                }
            }
            if (!sha256(destination).equals(update.sha256, ignoreCase = true)) {
                throw IOException("SHA-256 verification failed. The downloaded APK was rejected.")
            }
            verifyPackageIdentity(destination, update)
            destination
        } catch (failure: Exception) {
            destination.delete()
            throw failure
        } finally {
            connection.disconnect()
        }
    }

    fun openInstaller(activityContext: Context, apk: File) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O &&
            !activityContext.packageManager.canRequestPackageInstalls()
        ) {
            val settings = Intent(
                android.provider.Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                Uri.parse("package:${activityContext.packageName}")
            )
            activityContext.startActivity(settings)
            return
        }
        val uri = FileProvider.getUriForFile(
            activityContext, "${activityContext.packageName}.updates", apk
        )
        val install = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, "application/vnd.android.package-archive")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        activityContext.startActivity(install)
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
            apkVersionCode != update.versionCode.toLong()
        ) throw IOException("The APK package identity or version does not match the update manifest.")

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
        val uri = Uri.parse(rawUrl)
        if (uri.scheme != "https" || uri.host !in setOf("api.github.com", "github.com")) {
            throw IOException("The update server URL is not trusted.")
        }
        val connection = URL(rawUrl).openConnection() as HttpURLConnection
        connection.instanceFollowRedirects = true
        connection.connectTimeout = 15_000
        connection.readTimeout = 30_000
        connection.requestMethod = "GET"
        connection.setRequestProperty("Accept", "application/vnd.github+json")
        connection.setRequestProperty("User-Agent", "Nexora-Updater")
        val status = connection.responseCode
        if (status !in 200..299) {
            connection.disconnect()
            throw IOException("GitHub update service returned HTTP $status.")
        }
        return connection
    }

    private companion object {
        const val MAX_APK_BYTES = 256L * 1024L * 1024L
        const val MAX_METADATA_CHARS = 1_000_000
        const val PROGRESS_STEP_BYTES = 256L * 1024L
    }
}
