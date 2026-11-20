package com.prismkit.toolbox.backend

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class KeyboxXmlValidatorTest {
    @Test
    fun validatesSyntheticEcdsaAndRsaKeyboxWithIndentedPem() {
        val xml = TestKeyboxFixtures.createValidKeyboxXml(deviceId = "PRISM-TEST-999")
        val summary = KeyboxXmlValidator.validate(xml)

        assertTrue("Expected valid summary, got error: ${summary.parseError}", summary.valid)
        assertTrue(summary.present)
        assertEquals("PRISM-TEST-999", summary.deviceId)
        assertEquals(2, summary.keyCount)
        assertEquals(setOf("ecdsa", "rsa"), summary.algorithms)
        assertEquals(3, summary.certCount)
        assertNull(summary.parseError)
    }

    @Test
    fun rejectsXxeDoctypeCustomEntityAndOversizedPayload() {
        val validXml = TestKeyboxFixtures.createValidKeyboxXml(deviceId = "PRISM-TEST-999")
        val xxePayload =
            """
            <?xml version="1.0"?>
            <!DOCTYPE foo [
              <!ENTITY xxe SYSTEM "file:///etc/passwd">
            ]>
            <AndroidAttestation><Keybox DeviceID="&xxe;"><Key algorithm="ecdsa"/></Keybox></AndroidAttestation>
            """.trimIndent()

        val summary = KeyboxXmlValidator.validate(xxePayload)
        assertFalse(summary.valid)
        assertNotNull(summary.parseError)
        assertFalse(summary.parseError!!.contains("PRIVATE KEY"))

        val entityAttrXml = validXml.replace("PRISM-TEST-999", "&customEntity;")
        assertFalse(KeyboxXmlValidator.validate(entityAttrXml).valid)

        val entityTextXml =
            validXml.replace("<NumberOfKeyboxes>1</NumberOfKeyboxes>", "<NumberOfKeyboxes>&customEntity;</NumberOfKeyboxes>")
        assertFalse(KeyboxXmlValidator.validate(entityTextXml).valid)

        val oversized = "<AndroidAttestation>" + "A".repeat(KeyboxXmlValidator.MAX_KEYBOX_BYTES + 128) + "</AndroidAttestation>"
        val oversizedSummary = KeyboxXmlValidator.validate(oversized)
        assertFalse(oversizedSummary.valid)
        assertTrue(oversizedSummary.parseError.orEmpty().contains("size"))
    }

    @Test
    fun rejectsCorruptCertificateMismatchedCountsAndMissingPrivateKey() {
        val validXml = TestKeyboxFixtures.createValidKeyboxXml()

        val corruptCert =
            validXml.replaceFirst(
                "-----BEGIN CERTIFICATE-----",
                "-----BEGIN CERTIFICATE-----\nNOT_VALID_BASE64_CERT!!!",
            )
        val corruptCertSummary = KeyboxXmlValidator.validate(corruptCert)
        assertFalse(corruptCertSummary.valid)
        assertFalse(corruptCertSummary.parseError.orEmpty().contains("BEGIN PRIVATE KEY"))

        val mismatchedCertCount =
            validXml.replace("<NumberOfCertificates>1</NumberOfCertificates>", "<NumberOfCertificates>3</NumberOfCertificates>")
        assertFalse(KeyboxXmlValidator.validate(mismatchedCertCount).valid)

        val missingPrivateKey =
            validXml.replace(
                Regex("<PrivateKey[\\s\\S]*?</PrivateKey>"),
                "",
            )
        assertFalse(KeyboxXmlValidator.validate(missingPrivateKey).valid)
    }

    @Test
    fun redactForDisplayStripsPrivateKeyBodiesWhileKeepingCertificates() {
        val validXml = TestKeyboxFixtures.createValidKeyboxXml()
        val privateKeyLine =
            validXml.lineSequence()
                .dropWhile { !it.contains("-----BEGIN PRIVATE KEY-----") }
                .drop(1)
                .first()
                .trim()
        assertTrue(privateKeyLine.isNotEmpty())

        val redacted = KeyboxXmlValidator.redactForDisplay(validXml)

        assertTrue(redacted.contains("[REDACTED PRIVATE KEY]"))
        assertTrue(redacted.contains("-----BEGIN CERTIFICATE-----"))
        assertFalse(redacted.contains(privateKeyLine))

        val rawBodySecret = "<AndroidAttestation><Keybox DeviceID=\"X\"><Key algorithm=\"ecdsa\"><PrivateKey>RAW_UNMARKED_SECRET</PrivateKey></Key></Keybox></AndroidAttestation>"
        val redactedRaw = KeyboxXmlValidator.redactForDisplay(rawBodySecret)
        assertFalse(redactedRaw.contains("RAW_UNMARKED_SECRET"))
        assertTrue(redactedRaw.contains("[REDACTED PRIVATE KEY]"))

        val unclosedPem = "<PrivateKey>\n-----BEGIN PRIVATE KEY-----\nUNCLOSED_SECRET_BODY"
        val redactedUnclosed = KeyboxXmlValidator.redactForDisplay(unclosedPem)
        assertFalse(redactedUnclosed.contains("UNCLOSED_SECRET_BODY"))
        assertTrue(redactedUnclosed.contains("[REDACTED PRIVATE KEY]"))
    }

    @Test
    fun rejectsDuplicateElementsAndSanitizesXmlSyntaxErrorsWithoutKeyLeakage() {
        val validXml = TestKeyboxFixtures.createValidKeyboxXml()
        val duplicateChain =
            validXml.replace(
                "</CertificateChain>",
                "</CertificateChain><CertificateChain><Certificate format=\"pem\"></Certificate></CertificateChain>",
            )
        assertFalse(KeyboxXmlValidator.validate(duplicateChain).valid)

        val brokenNearPrivateKey =
            validXml.replace(
                "-----BEGIN PRIVATE KEY-----",
                "SECRET_TOKEN_SHOULD_NOT_LEAK</BrokenTag>",
            )
        val brokenSummary = KeyboxXmlValidator.validate(brokenNearPrivateKey)
        assertFalse(brokenSummary.valid)
        assertFalse(brokenSummary.parseError.orEmpty().contains("SECRET_TOKEN_SHOULD_NOT_LEAK"))
        assertTrue(brokenSummary.parseError.orEmpty().contains("line"))
    }
}
