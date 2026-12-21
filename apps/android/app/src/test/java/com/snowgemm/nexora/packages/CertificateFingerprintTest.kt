package com.snowgemm.nexora.packages

import org.junit.Assert.assertEquals
import org.junit.Test

class CertificateFingerprintTest {
    @Test
    fun producesCanonicalUppercaseSha256Fingerprints() {
        val fingerprint = CertificateFingerprint.sha256("Nexora signing certificate".toByteArray())

        assertEquals(
            "5BD448CA100E9FB94ED9AEB3DB129FDA64E482EE622150A9D66A0B0B4D088D91",
            fingerprint
        )
        assertEquals(fingerprint, fingerprint.uppercase())
    }

    @Test
    fun sameCertificateBytesAlwaysProduceTheSameCanonicalValue() {
        val certificate = byteArrayOf(0x00, 0x01, 0x7f, 0x80.toByte(), 0xff.toByte())

        assertEquals(
            CertificateFingerprint.sha256(certificate),
            CertificateFingerprint.sha256(certificate.copyOf())
        )
    }
}
