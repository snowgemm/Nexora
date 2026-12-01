package com.snowgemm.nexora.updates

import java.io.IOException
import java.net.URI
import java.net.URISyntaxException
import java.util.Locale

/**
 * Restricts updater requests and redirects to GitHub's HTTPS release infrastructure.
 * APK integrity is independently checked by SHA-256 and the installed signing certificate.
 */
internal object UpdateEndpointPolicy {
    private val allowedHosts = setOf(
        "api.github.com",
        "github.com",
        "release-assets.githubusercontent.com",
        "objects.githubusercontent.com"
    )

    @Throws(IOException::class)
    fun requireTrustedHttps(rawUrl: String): URI {
        val uri = try {
            URI(rawUrl).normalize()
        } catch (failure: URISyntaxException) {
            throw IOException("The update service returned an invalid URL.", failure)
        }
        val host = uri.host?.lowercase(Locale.ROOT)
            ?: throw IOException("The update URL has no valid host.")
        if (!uri.isAbsolute ||
            !uri.scheme.equals("https", ignoreCase = true) ||
            host !in allowedHosts ||
            uri.userInfo != null ||
            uri.port !in listOf(-1, 443) ||
            uri.fragment != null
        ) {
            throw IOException("The update URL is not on the trusted HTTPS allowlist.")
        }
        return uri
    }

    @Throws(IOException::class)
    fun requireReleaseAsset(
        rawUrl: String,
        releaseTag: String,
        fileName: String
    ): URI {
        val uri = requireTrustedHttps(rawUrl)
        val expectedPath = "/snowgemm/Nexora/releases/download/$releaseTag/$fileName"
        if (uri.host != "github.com" ||
            uri.rawPath != expectedPath ||
            uri.rawQuery != null
        ) {
            throw IOException("The update asset URL does not match the expected GitHub release.")
        }
        return uri
    }

    @Throws(IOException::class)
    fun resolveRedirect(current: URI, location: String?): URI {
        if (location.isNullOrBlank()) {
            throw IOException("GitHub returned a redirect without a destination.")
        }
        val resolved = try {
            current.resolve(URI(location)).normalize()
        } catch (failure: URISyntaxException) {
            throw IOException("GitHub returned an invalid redirect URL.", failure)
        }
        return requireTrustedHttps(resolved.toString())
    }
}
