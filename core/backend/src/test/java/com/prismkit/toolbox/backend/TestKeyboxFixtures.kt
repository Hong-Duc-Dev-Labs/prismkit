package com.prismkit.toolbox.backend

import java.io.ByteArrayOutputStream
import java.math.BigInteger
import java.security.KeyPairGenerator
import java.security.Signature
import java.security.spec.ECGenParameterSpec
import java.util.Base64

/**
 * Pure-JDK synthetic X.509 certificate & Keybox XML generator for unit/contract tests.
 * Uses ephemeral test keypairs only — never contains real or proprietary keybox data.
 */
object TestKeyboxFixtures {
    private val OID_COMMON_NAME = byteArrayOf(0x06, 0x03, 0x55, 0x04, 0x03) // 2.5.4.3
    private val OID_SHA256_WITH_ECDSA =
        byteArrayOf(0x06, 0x08, 0x2A, 0x86.toByte(), 0x48, 0xCE.toByte(), 0x3D, 0x04, 0x03, 0x02)
    private val OID_SHA256_WITH_RSA =
        byteArrayOf(0x06, 0x09, 0x2A, 0x86.toByte(), 0x48, 0x86.toByte(), 0xF7.toByte(), 0x0D, 0x01, 0x01, 0x0B)

    fun createValidKeyboxXml(deviceId: String = "TEST-DEVICE-001"): String {
        val (ecKeyPem, ecCertPem) = generateSelfSignedPem(algorithm = "EC", commonName = "PrismKit Test EC")
        val (rsaKeyPem, rsaCertPem) = generateSelfSignedPem(algorithm = "RSA", commonName = "PrismKit Test RSA")
        val (rsaLeafKeyPem, rsaLeafCertPem) = generateSelfSignedPem(algorithm = "RSA", commonName = "PrismKit Test RSA Root")
        val _unused = rsaLeafKeyPem // keep fixture multi-cert with distinct certs

        return buildString {
            appendLine("""<?xml version="1.0"?>""")
            appendLine("<AndroidAttestation>")
            appendLine("  <NumberOfKeyboxes>1</NumberOfKeyboxes>")
            appendLine("""  <Keybox DeviceID="$deviceId">""")
            appendLine("""    <Key algorithm="ecdsa">""")
            appendLine("""      <PrivateKey format="pem">""")
            append(indentPem(ecKeyPem, "        "))
            appendLine("      </PrivateKey>")
            appendLine("      <CertificateChain>")
            appendLine("        <NumberOfCertificates>1</NumberOfCertificates>")
            appendLine("""        <Certificate format="pem">""")
            append(indentPem(ecCertPem, "          "))
            appendLine("        </Certificate>")
            appendLine("      </CertificateChain>")
            appendLine("    </Key>")
            appendLine("""    <Key algorithm="rsa">""")
            appendLine("""      <PrivateKey format="pem">""")
            append(indentPem(rsaKeyPem, "        "))
            appendLine("      </PrivateKey>")
            appendLine("      <CertificateChain>")
            appendLine("        <NumberOfCertificates>2</NumberOfCertificates>")
            appendLine("""        <Certificate format="pem">""")
            append(indentPem(rsaCertPem, "          "))
            appendLine("        </Certificate>")
            appendLine("""        <Certificate format="pem">""")
            append(indentPem(rsaLeafCertPem, "          "))
            appendLine("        </Certificate>")
            appendLine("      </CertificateChain>")
            appendLine("    </Key>")
            appendLine("  </Keybox>")
            appendLine("</AndroidAttestation>")
        }
    }

    private fun generateSelfSignedPem(
        algorithm: String,
        commonName: String,
    ): Pair<String, String> {
        val keyPair =
            if (algorithm == "EC") {
                KeyPairGenerator.getInstance("EC").apply {
                    initialize(ECGenParameterSpec("secp256r1"))
                }.generateKeyPair()
            } else {
                KeyPairGenerator.getInstance("RSA").apply {
                    initialize(2048)
                }.generateKeyPair()
            }

        val sigAlgName = if (algorithm == "EC") "SHA256withECDSA" else "SHA256withRSA"
        val sigAlgDer =
            if (algorithm == "EC") {
                derSequence(OID_SHA256_WITH_ECDSA)
            } else {
                derSequence(OID_SHA256_WITH_RSA, byteArrayOf(0x05, 0x00))
            }

        val nameDer =
            derSequence(
                derSet(
                    derSequence(
                        OID_COMMON_NAME,
                        derTlv(0x0C, commonName.toByteArray(Charsets.UTF_8)),
                    ),
                ),
            )
        val validityDer =
            derSequence(
                derTlv(0x17, "260101000000Z".toByteArray(Charsets.US_ASCII)),
                derTlv(0x17, "360101000000Z".toByteArray(Charsets.US_ASCII)),
            )

        val tbsCertificate =
            derSequence(
                derTlv(0xA0, derTlv(0x02, byteArrayOf(0x02))), // v3
                derTlv(0x02, BigInteger.ONE.toByteArray()),
                sigAlgDer,
                nameDer,
                validityDer,
                nameDer,
                keyPair.public.encoded,
            )

        val sigBytes =
            Signature.getInstance(sigAlgName).run {
                initSign(keyPair.private)
                update(tbsCertificate)
                sign()
            }

        val certDer =
            derSequence(
                tbsCertificate,
                sigAlgDer,
                derTlv(0x03, byteArrayOf(0x00) + sigBytes),
            )

        val privateKeyPem = formatPem("PRIVATE KEY", keyPair.private.encoded)
        val certPem = formatPem("CERTIFICATE", certDer)
        return privateKeyPem to certPem
    }

    private fun formatPem(
        label: String,
        derBytes: ByteArray,
    ): String {
        val base64 = Base64.getMimeEncoder(64, "\n".toByteArray(Charsets.US_ASCII)).encodeToString(derBytes)
        return "-----BEGIN $label-----\n$base64\n-----END $label-----"
    }

    private fun indentPem(
        pem: String,
        indent: String,
    ): String =
        pem.lineSequence().joinToString(separator = "\n", postfix = "\n") { "$indent$it" }

    private fun derSequence(vararg elements: ByteArray): ByteArray = derTlv(0x30, concat(*elements))

    private fun derSet(vararg elements: ByteArray): ByteArray = derTlv(0x31, concat(*elements))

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

    private fun concat(vararg arrays: ByteArray): ByteArray {
        val out = ByteArrayOutputStream()
        for (arr in arrays) out.write(arr)
        return out.toByteArray()
    }
}
