package com.prismkit.toolbox.feature.home

import com.prismkit.toolbox.model.AttestationSecurityLevel
import com.prismkit.toolbox.model.VerifiedBootState
import java.io.ByteArrayOutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class Asn1AttestationParserTest {
    @Test
    fun parsesStrongBoxLockedWithVerifiedBootHash() {
        val bootHash = ByteArray(32) { 0xAB.toByte() }
        val rootOfTrust =
            derSequence(
                derOctetString(ByteArray(32) { 0x11 }),
                derBoolean(true),
                derEnumerated(0),
                derOctetString(bootHash),
            )
        val teeAuth =
            derSequence(
                derExplicitContextTag(704, rootOfTrust),
                derExplicitContextTag(706, derInteger(202611)),
            )
        val keyDescription =
            derSequence(
                derInteger(200),
                derEnumerated(2),
                derInteger(200),
                derEnumerated(2),
                derOctetString("challenge".encodeToByteArray()),
                derOctetString(byteArrayOf()),
                derSequence(),
                teeAuth,
            )
        val extensionOctetWrapper = derOctetString(keyDescription)

        val report = Asn1AttestationParser.parseExtensionValue(extensionOctetWrapper)

        assertNull(report.error)
        assertEquals(AttestationSecurityLevel.STRONGBOX, report.securityLevel)
        assertEquals(AttestationSecurityLevel.STRONGBOX, report.keymasterSecurityLevel)
        assertEquals(200, report.attestationVersion)
        assertEquals(200, report.keymasterVersion)
        assertEquals(true, report.bootloaderLocked)
        assertEquals(VerifiedBootState.VERIFIED, report.verifiedBootState)
        assertEquals("ab".repeat(32), report.verifiedBootHashHex)
        assertEquals("2026-11", report.osPatchLevel)
    }

    @Test
    fun parsesTeeUnlockedDeviceWithoutBootHash() {
        val rootOfTrust =
            derSequence(
                derOctetString(ByteArray(32) { 0x22 }),
                derBoolean(false),
                derEnumerated(2), // UNVERIFIED
            )
        val teeAuth =
            derSequence(
                derExplicitContextTag(704, rootOfTrust),
                derExplicitContextTag(706, derInteger(202509)),
            )
        val keyDescription =
            derSequence(
                derInteger(4),
                derEnumerated(1),
                derInteger(41),
                derEnumerated(1),
                derOctetString("nonce".encodeToByteArray()),
                derOctetString(byteArrayOf(0x01, 0x02)),
                derSequence(),
                teeAuth,
            )

        val report = Asn1AttestationParser.parseExtensionValue(keyDescription)

        assertNull(report.error)
        assertEquals(AttestationSecurityLevel.TRUSTED_ENVIRONMENT, report.securityLevel)
        assertEquals(AttestationSecurityLevel.TRUSTED_ENVIRONMENT, report.keymasterSecurityLevel)
        assertEquals(4, report.attestationVersion)
        assertEquals(41, report.keymasterVersion)
        assertFalse(report.bootloaderLocked!!)
        assertEquals(VerifiedBootState.UNVERIFIED, report.verifiedBootState)
        assertNull(report.verifiedBootHashHex)
        assertEquals("2025-09", report.osPatchLevel)
    }

    @Test
    fun handlesMissingRootOfTrustAndFallsBackToSoftwarePatchLevel() {
        val softwareAuth =
            derSequence(
                derExplicitContextTag(706, derInteger(202412)),
            )
        val keyDescription =
            derSequence(
                derInteger(3),
                derEnumerated(0),
                derInteger(4),
                derEnumerated(0),
                derOctetString(byteArrayOf(0x01)),
                derOctetString(byteArrayOf()),
                softwareAuth,
                derSequence(),
            )

        val report = Asn1AttestationParser.parseExtensionValue(derOctetString(keyDescription))

        assertNull(report.error)
        assertEquals(AttestationSecurityLevel.SOFTWARE, report.securityLevel)
        assertNull(report.bootloaderLocked)
        assertEquals(VerifiedBootState.UNKNOWN, report.verifiedBootState)
        assertNull(report.verifiedBootHashHex)
        assertEquals("2024-12", report.osPatchLevel)
    }

    @Test
    fun returnsErrorSafelyOnTruncatedAndMalformedDer() {
        val malformedInputs =
            listOf(
                byteArrayOf(),
                byteArrayOf(0x30, 0x20, 0x02, 0x01), // truncated outer sequence
                byteArrayOf(0x02, 0x01, 0x01), // non-sequence root
                byteArrayOf(0x30, 0x80.toByte(), 0x00, 0x00), // indefinite BER length
                byteArrayOf(0x30, 0x03, 0xBF.toByte(), 0x85.toByte(), 0x40), // truncated high tag without length
            )

        for (bytes in malformedInputs) {
            val report = Asn1AttestationParser.parseExtensionValue(bytes)
            assertEquals(AttestationSecurityLevel.UNAVAILABLE, report.securityLevel)
            assertNotNull("Expected parse error for malformed DER", report.error)
            assertTrue(report.error!!.isNotBlank())
        }
    }

    private fun derSequence(vararg elements: ByteArray): ByteArray = derTlv(0x30, concat(*elements))

    private fun derOctetString(bytes: ByteArray): ByteArray = derTlv(0x04, bytes)

    private fun derBoolean(value: Boolean): ByteArray = derTlv(0x01, byteArrayOf(if (value) 0xFF.toByte() else 0x00))

    private fun derInteger(value: Int): ByteArray = derTlv(0x02, encodeSignedInt(value))

    private fun derEnumerated(value: Int): ByteArray = derTlv(0x0A, encodeSignedInt(value))

    private fun derExplicitContextTag(
        tagNumber: Int,
        inner: ByteArray,
    ): ByteArray {
        val tagBytes =
            if (tagNumber < 31) {
                byteArrayOf((0xA0 or tagNumber).toByte())
            } else {
                val vlq = mutableListOf<Byte>()
                var remaining = tagNumber
                vlq.add((remaining and 0x7F).toByte())
                remaining = remaining ushr 7
                while (remaining > 0) {
                    vlq.add(((remaining and 0x7F) or 0x80).toByte())
                    remaining = remaining ushr 7
                }
                vlq.reverse()
                byteArrayOf(0xBF.toByte()) + vlq.toByteArray()
            }
        return tagBytes + encodeDerLength(inner.size) + inner
    }

    private fun derTlv(
        tag: Int,
        content: ByteArray,
    ): ByteArray = byteArrayOf(tag.toByte()) + encodeDerLength(content.size) + content

    private fun encodeDerLength(length: Int): ByteArray =
        when {
            length < 128 -> byteArrayOf(length.toByte())
            length <= 0xFF -> byteArrayOf(0x81.toByte(), length.toByte())
            else -> byteArrayOf(0x82.toByte(), ((length ushr 8) and 0xFF).toByte(), (length and 0xFF).toByte())
        }

    private fun encodeSignedInt(value: Int): ByteArray {
        if (value == 0) return byteArrayOf(0x00)
        val raw = mutableListOf<Byte>()
        var current = value
        while (current != 0 && current != -1) {
            raw.add((current and 0xFF).toByte())
            current = current shr 8
        }
        if (raw.isEmpty()) {
            raw.add((current and 0xFF).toByte())
        }
        raw.reverse()
        if (value > 0 && (raw[0].toInt() and 0x80) != 0) {
            return byteArrayOf(0x00) + raw.toByteArray()
        }
        return raw.toByteArray()
    }

    private fun concat(vararg arrays: ByteArray): ByteArray {
        val out = ByteArrayOutputStream()
        for (arr in arrays) {
            out.write(arr)
        }
        return out.toByteArray()
    }
}
