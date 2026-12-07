package com.snowgemm.nexora.updates

import java.io.IOException
import java.net.URI
import org.junit.Assert.assertEquals
import org.junit.Test

class UpdateEndpointPolicyTest {
    @Test
    fun acceptsOfficialGithubMetadataAndAssetHosts() {
        assertEquals(
            "api.github.com",
            UpdateEndpointPolicy.requireTrustedHttps("https://api.github.com/repos/snowgemm/Nexora").host
        )
        assertEquals(
            "release-assets.githubusercontent.com",
            UpdateEndpointPolicy.requireTrustedHttps("https://release-assets.githubusercontent.com/download?id=abc").host
        )
        assertEquals(
            "objects.githubusercontent.com",
            UpdateEndpointPolicy.requireTrustedHttps("https://objects.githubusercontent.com/objects/abc").host
        )
    }

    @Test(expected = IOException::class)
    fun rejectsLookalikeHosts() {
        UpdateEndpointPolicy.requireTrustedHttps("https://github.com.evil.example/Nexora.apk")
    }

    @Test(expected = IOException::class)
    fun rejectsCredentialsInUrlAuthority() {
        UpdateEndpointPolicy.requireTrustedHttps("https://github.com@evil.example/Nexora.apk")
    }

    @Test(expected = IOException::class)
    fun rejectsNonHttpsRedirects() {
        UpdateEndpointPolicy.requireTrustedHttps("http://github.com/Nexora.apk")
    }

    @Test(expected = IOException::class)
    fun rejectsUnexpectedPorts() {
        UpdateEndpointPolicy.requireTrustedHttps("https://github.com:8443/Nexora.apk")
    }

    @Test
    fun validatesExactReleaseAssetPathAndChannel() {
        val uri = UpdateEndpointPolicy.requireReleaseAsset(
            "https://github.com/snowgemm/Nexora/releases/download/nightly/Nexora-Nightly-arm64-v8a.apk",
            "nightly",
            "Nexora-Nightly-arm64-v8a.apk"
        )
        assertEquals("github.com", uri.host)
    }

    @Test(expected = IOException::class)
    fun rejectsCrossChannelOrPathTraversalAssets() {
        UpdateEndpointPolicy.requireReleaseAsset(
            "https://github.com/snowgemm/Nexora/releases/download/stable/Nexora-Stable-arm64-v8a.apk",
            "nightly",
            "Nexora-Nightly-arm64-v8a.apk"
        )
    }

    @Test
    fun acceptsOnlyTheCanonicalNexoraReleasePage() {
        val uri = UpdateEndpointPolicy.requireReleasePage(
            "https://github.com/snowgemm/Nexora/releases/tag/nightly",
            "nightly"
        )
        assertEquals("github.com", uri.host)
    }

    @Test(expected = IOException::class)
    fun rejectsNonCanonicalReleasePages() {
        UpdateEndpointPolicy.requireReleasePage(
            "https://github.com/someone-else/Nexora/releases/tag/nightly",
            "nightly"
        )
    }

    @Test
    fun resolvesOnlyTrustedRedirectDestinations() {
        val from = URI("https://github.com/snowgemm/Nexora/releases/download/nightly/app.apk")
        val next = UpdateEndpointPolicy.resolveRedirect(
            from,
            "https://release-assets.githubusercontent.com/signed/app.apk?token=example"
        )
        assertEquals("release-assets.githubusercontent.com", next.host)
        assertEquals("token=example", next.rawQuery)
    }

    @Test(expected = IOException::class)
    fun rejectsRedirectsToUntrustedHosts() {
        UpdateEndpointPolicy.resolveRedirect(
            URI("https://github.com/release"),
            "https://example.com/collect"
        )
    }
}
