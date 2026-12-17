package dev.homedroid

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.File
import java.security.cert.CertificateException
import java.security.cert.X509Certificate
import java.util.Collections
import javax.net.ssl.X509TrustManager

class LegacyTrustCoreTest {
    private val bundle = File("src/main/assets/cacert.pem")

    @Test
    fun bundleLoadsAndHoldsLetsEncryptRoots() {
        val store = bundle.inputStream().use { LegacyTrustCore.keyStore(it) }
        val subjects = Collections.list(store.aliases()).map { (store.getCertificate(it) as X509Certificate).subjectX500Principal.name }
        assertTrue(subjects.size > 100)
        assertTrue(subjects.any { "CN=ISRG Root X1" in it })
        assertTrue(subjects.any { "CN=ISRG Root X2" in it })
    }

    @Test
    fun everyPemBlockIsLoaded() {
        val text = bundle.readText()
        val blocks = LegacyTrustCore.pemBlocks(text)
        assertEquals(Regex("BEGIN CERTIFICATE").findAll(text).count(), blocks.size)
        val store = text.byteInputStream().use { LegacyTrustCore.keyStore(it) }
        assertEquals(blocks.size, store.size())
    }

    @Test
    fun pemBlocksIgnoreTextBetweenCertificates() {
        val one = LegacyTrustCore.pemBlocks(bundle.readText()).first()
        val text = "# label\n$one\n\n\nnoise\r\n$one\n"
        assertEquals(listOf(one, one), LegacyTrustCore.pemBlocks(text))
    }

    @Test
    fun emptyPemGivesEmptyStore() {
        val store = LegacyTrustCore.keyStore(ByteArray(0).inputStream())
        assertEquals(0, store.size())
    }

    @Test
    fun contextBuildsFromBundle() {
        val ctx = bundle.inputStream().use { LegacyTrustCore.context(it) }
        assertEquals("TLS", ctx.protocol)
    }

    private class Fixed(val ok: Boolean, val issuers: Array<X509Certificate> = emptyArray()) : X509TrustManager {
        var calls = 0
        val error = CertificateException("rejected ${if (ok) "never" else "always"}")
        override fun checkClientTrusted(chain: Array<X509Certificate>, authType: String) = check()
        override fun checkServerTrusted(chain: Array<X509Certificate>, authType: String) = check()
        private fun check() { calls++; if (!ok) throw error }
        override fun getAcceptedIssuers() = issuers
    }

    @Test
    fun serverChainTrustedWhenPrimaryAccepts() {
        val fallback = Fixed(false)
        LegacyTrustCore.Either(Fixed(true), fallback).checkServerTrusted(emptyArray(), "RSA")
        assertEquals(0, fallback.calls)
    }

    @Test
    fun serverChainTrustedWhenOnlyFallbackAccepts() {
        LegacyTrustCore.Either(Fixed(false), Fixed(true)).checkServerTrusted(emptyArray(), "RSA")
    }

    @Test
    fun primaryErrorReportedWhenBothReject() {
        val primary = Fixed(false)
        try {
            LegacyTrustCore.Either(primary, Fixed(false)).checkServerTrusted(emptyArray(), "RSA")
            fail("expected CertificateException")
        } catch (e: CertificateException) {
            assertSame(primary.error, e)
        }
    }

    @Test
    fun clientChainsUseOnlyPrimary() {
        val fallback = Fixed(true)
        try {
            LegacyTrustCore.Either(Fixed(false), fallback).checkClientTrusted(emptyArray(), "RSA")
            fail("expected CertificateException")
        } catch (_: CertificateException) {
        }
        assertFalse(fallback.calls > 0)
    }

    @Test
    fun recheckOnlyForUnknownRootAloneOnOldAndroid() {
        val untrusted = LegacyTrustCore.SSL_UNTRUSTED
        assertTrue(LegacyTrustCore.mayRecheck(setOf(untrusted), 22))
        assertTrue(LegacyTrustCore.mayRecheck(setOf(untrusted), 24))
        assertFalse(LegacyTrustCore.mayRecheck(setOf(untrusted), 25))
        assertFalse(LegacyTrustCore.mayRecheck(setOf(untrusted, 1), 22)) // also expired
        assertFalse(LegacyTrustCore.mayRecheck(setOf(2), 22)) // wrong host
        assertFalse(LegacyTrustCore.mayRecheck(emptySet(), 22))
    }

    @Test
    fun sameLeafNeedsIdenticalNonEmptyBytes() {
        val a = byteArrayOf(1, 2, 3)
        assertTrue(LegacyTrustCore.sameLeaf(a, byteArrayOf(1, 2, 3)))
        assertFalse(LegacyTrustCore.sameLeaf(a, byteArrayOf(1, 2, 4)))
        assertFalse(LegacyTrustCore.sameLeaf(null, a))
        assertFalse(LegacyTrustCore.sameLeaf(a, null))
        assertFalse(LegacyTrustCore.sameLeaf(ByteArray(0), ByteArray(0)))
    }
}
