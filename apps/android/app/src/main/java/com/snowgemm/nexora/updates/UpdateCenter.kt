package com.snowgemm.nexora.updates

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import com.snowgemm.nexora.BuildConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URI
import java.net.URL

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
    val sha256: String,
    val sizeBytes: Long,
    val releasePageUrl: String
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

        val releasePageUrl = release.optString("html_url")
        UpdateEndpointPolicy.requireReleasePage(releasePageUrl, channel.tag)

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
            sha256 = sha256,
            sizeBytes = sizeBytes,
            releasePageUrl = releasePageUrl
        )
    }

    /**
     * Opens the canonical GitHub release page. Nexora deliberately does not install
     * its own APK; the user downloads the asset and confirms installation in Android.
     */
    fun openReleasePage(activityContext: Context, update: AppUpdate) {
        val releaseUri = UpdateEndpointPolicy.requireReleasePage(
            update.releasePageUrl,
            update.channel.tag
        )
        val intent = Intent(Intent.ACTION_VIEW, Uri.parse(releaseUri.toString()))
        try {
            activityContext.startActivity(intent)
        } catch (failure: android.content.ActivityNotFoundException) {
            throw IOException("No browser or app can open the official Nexora release page.", failure)
        }
    }

    private fun installedVersionCode(): Long {
        val installed = context.packageManager.getPackageInfo(context.packageName, 0)
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            installed.longVersionCode
        } else {
            @Suppress("DEPRECATION") installed.versionCode.toLong()
        }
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
        const val MAX_REDIRECTS = 5
    }
}
