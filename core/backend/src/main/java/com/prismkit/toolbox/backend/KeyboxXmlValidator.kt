package com.prismkit.toolbox.backend

import com.prismkit.toolbox.model.KeyboxSummary
import java.io.StringReader
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import java.util.Base64
import java.util.Locale
import org.xmlpull.v1.XmlPullParser
import org.xmlpull.v1.XmlPullParserException
import org.xmlpull.v1.XmlPullParserFactory

/**
 * Validates TrickyStore `keybox.xml` payloads using XXE-hardened `XmlPullParser` and
 * `X.509` `CertificateFactory`. Never returns or embeds raw `<PrivateKey>` material in outputs.
 */
object KeyboxXmlValidator {
    const val MAX_KEYBOX_BYTES = 512 * 1024

    private val SUPPORTED_ALGORITHMS = setOf("ecdsa", "rsa")
    private val BUILTIN_XML_ENTITIES = setOf("lt", "gt", "amp", "quot", "apos")
    private val FORBIDDEN_DTD_REGEX = Regex("<!(?:DOCTYPE|ENTITY)\\b", RegexOption.IGNORE_CASE)
    private val PEM_PRIVATE_KEY_REGEX =
        Regex(
            pattern = "-----BEGIN ([A-Z0-9 ]*PRIVATE KEY)-----([\\s\\S]+?)-----END \\1-----",
        )
    private val REDACT_PRIVATE_KEY_ELEMENT_REGEX =
        Regex(
            pattern = "(<PrivateKey\\b[^>]*>)([\\s\\S]*?)(</PrivateKey>)",
            option = RegexOption.IGNORE_CASE,
        )
    private val REDACT_PRIVATE_KEY_REGEX =
        Regex(
            pattern = "(-----BEGIN [A-Z0-9 ]*PRIVATE KEY-----)([\\s\\S]*?)(-----END [A-Z0-9 ]*PRIVATE KEY-----)",
            option = RegexOption.IGNORE_CASE,
        )
    private val REDACT_UNCLOSED_PEM_REGEX =
        Regex(
            pattern = "(-----BEGIN [A-Z0-9 ]*PRIVATE KEY-----)[\\s\\S]*$",
            option = RegexOption.IGNORE_CASE,
        )

    fun validate(rawXml: String): KeyboxSummary {
        val trimmed = rawXml.trim()
        if (trimmed.isEmpty()) {
            return KeyboxSummary(present = false, valid = false, parseError = "Keybox XML is empty")
        }
        val utf8Bytes = rawXml.toByteArray(Charsets.UTF_8)
        if (utf8Bytes.size > MAX_KEYBOX_BYTES) {
            return KeyboxSummary(
                present = true,
                valid = false,
                parseError = "Keybox XML exceeds maximum allowed size ($MAX_KEYBOX_BYTES bytes)",
            )
        }
        if (FORBIDDEN_DTD_REGEX.containsMatchIn(rawXml)) {
            return KeyboxSummary(
                present = true,
                valid = false,
                parseError = "DOCTYPE and external entity declarations are forbidden",
            )
        }

        return try {
            parseAndValidate(rawXml)
        } catch (e: XmlPullParserException) {
            val line = e.lineNumber.coerceAtLeast(0)
            val col = e.columnNumber.coerceAtLeast(0)
            KeyboxSummary(
                present = true,
                valid = false,
                parseError = "Malformed Keybox XML at line $line, column $col",
            )
        } catch (err: Throwable) {
            KeyboxSummary(
                present = true,
                valid = false,
                parseError = err.message?.ifBlank { "Invalid keybox XML" } ?: "Invalid keybox XML",
            )
        }
    }

    /**
     * Replaces sensitive `<PrivateKey>` element contents and PEM key blocks before displaying XML
     * inside UI dialogs, even if the key material is malformed or non-PEM.
     */
    fun redactForDisplay(rawXml: String): String {
        val afterElements =
            REDACT_PRIVATE_KEY_ELEMENT_REGEX.replace(rawXml) { match ->
                "${match.groupValues[1]}\n[REDACTED PRIVATE KEY]\n${match.groupValues[3]}"
            }
        val afterCompletePem =
            REDACT_PRIVATE_KEY_REGEX.replace(afterElements) { match ->
                "${match.groupValues[1]}\n[REDACTED PRIVATE KEY]\n${match.groupValues[3]}"
            }
        return REDACT_UNCLOSED_PEM_REGEX.replace(afterCompletePem) { match ->
            "${match.groupValues[1]}\n[REDACTED PRIVATE KEY]"
        }
    }

    private fun parseAndValidate(rawXml: String): KeyboxSummary {
        val factory = XmlPullParserFactory.newInstance().apply {
            isNamespaceAware = false
            isValidating = false
        }
        val parser = factory.newPullParser()
        runCatching { parser.setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, false) }
        runCatching { parser.setFeature(XmlPullParser.FEATURE_VALIDATION, false) }
        runCatching { parser.setFeature(XmlPullParser.FEATURE_PROCESS_DOCDECL, false) }
        if (runCatching { parser.getFeature(XmlPullParser.FEATURE_PROCESS_DOCDECL) }.getOrDefault(false)) {
            throw SecurityException("XML parser must not enable DOCTYPE processing")
        }
        parser.setInput(StringReader(rawXml))

        val certFactory = CertificateFactory.getInstance("X.509")
        val algorithms = linkedSetOf<String>()
        var firstDeviceId = ""
        var rootSeen = false
        var rootClosed = false
        var declaredKeyboxes: Int? = null
        var keyboxCount = 0
        var totalKeyCount = 0
        var totalCertCount = 0

        val stack = ArrayDeque<String>()
        var inKeybox = false
        var inKey = false
        var inCertChain = false

        var currentKeyHasPrivateKey = false
        var currentKeyDeclaredCerts: Int? = null
        var currentKeyCertCount = 0
        var currentKeyHasChain = false
        var currentKeyboxHasKey = false

        val textBuffer = StringBuilder()

        while (true) {
            val token = parser.nextToken()
            when (token) {
                XmlPullParser.END_DOCUMENT -> break

                XmlPullParser.DOCDECL ->
                    throw SecurityException("DOCTYPE declarations are forbidden in keybox XML")

                XmlPullParser.ENTITY_REF -> {
                    val entityName = parser.name
                    if (entityName == null || (entityName !in BUILTIN_XML_ENTITIES && !entityName.startsWith("#"))) {
                        throw SecurityException("External or custom XML entity references are forbidden")
                    }
                    val resolved = parser.text
                    if (resolved != null && stack.isNotEmpty()) {
                        textBuffer.append(resolved)
                    }
                }

                XmlPullParser.TEXT, XmlPullParser.CDSECT -> {
                    if (stack.isNotEmpty()) {
                        textBuffer.append(parser.text.orEmpty())
                    }
                }

                XmlPullParser.START_TAG -> {
                    textBuffer.clear()
                    val tag = parser.name
                    if (!rootSeen) {
                        if (tag != "AndroidAttestation") {
                            throw IllegalArgumentException("Expected root element <AndroidAttestation>, found <$tag>")
                        }
                        rootSeen = true
                    } else if (rootClosed) {
                        throw IllegalArgumentException("Unexpected trailing element <$tag> after </AndroidAttestation>")
                    }

                    stack.addLast(tag)
                    val parentTag = stack.getOrNull(stack.size - 2)
                    when (tag) {
                        "NumberOfKeyboxes" -> {
                            if (parentTag != "AndroidAttestation") {
                                throw IllegalArgumentException("<NumberOfKeyboxes> must be a direct child of <AndroidAttestation>")
                            }
                        }

                        "Keybox" -> {
                            if (parentTag != "AndroidAttestation") {
                                throw IllegalArgumentException("<Keybox> must be a direct child of <AndroidAttestation>")
                            }
                            val deviceId =
                                (parser.getAttributeValue(null, "DeviceID")
                                    ?: parser.getAttributeValue(null, "deviceId"))
                                    ?.trim()
                                    .orEmpty()
                            if (deviceId.isEmpty()) {
                                throw IllegalArgumentException("<Keybox> requires a non-empty DeviceID attribute")
                            }
                            if (firstDeviceId.isEmpty()) {
                                firstDeviceId = deviceId
                            }
                            inKeybox = true
                            currentKeyboxHasKey = false
                            keyboxCount++
                        }

                        "Key" -> {
                            if (parentTag != "Keybox" || !inKeybox || inKey) {
                                throw IllegalArgumentException("<Key> must appear directly inside <Keybox>")
                            }
                            val algorithm =
                                parser.getAttributeValue(null, "algorithm")?.trim()?.lowercase(Locale.ROOT).orEmpty()
                            if (algorithm !in SUPPORTED_ALGORITHMS) {
                                throw IllegalArgumentException(
                                    "<Key> has unsupported or missing algorithm attribute",
                                )
                            }
                            algorithms += algorithm
                            inKey = true
                            currentKeyboxHasKey = true
                            currentKeyHasPrivateKey = false
                            currentKeyHasChain = false
                            currentKeyDeclaredCerts = null
                            currentKeyCertCount = 0
                            totalKeyCount++
                        }

                        "PrivateKey" -> {
                            if (parentTag != "Key" || !inKey || inCertChain) {
                                throw IllegalArgumentException("<PrivateKey> must appear directly inside <Key>")
                            }
                            if (currentKeyHasPrivateKey) {
                                throw IllegalArgumentException("Key #$totalKeyCount contains duplicate <PrivateKey> elements")
                            }
                            val format = parser.getAttributeValue(null, "format")?.trim()
                            if (!format.isNullOrEmpty() && !format.equals("pem", ignoreCase = true)) {
                                throw IllegalArgumentException("Unsupported <PrivateKey> format: $format")
                            }
                        }

                        "CertificateChain" -> {
                            if (parentTag != "Key" || !inKey || inCertChain) {
                                throw IllegalArgumentException("<CertificateChain> must appear directly inside <Key>")
                            }
                            if (currentKeyHasChain) {
                                throw IllegalArgumentException("Key #$totalKeyCount contains duplicate <CertificateChain> elements")
                            }
                            currentKeyDeclaredCerts = null
                            currentKeyCertCount = 0
                            inCertChain = true
                        }

                        "NumberOfCertificates" -> {
                            if (parentTag != "CertificateChain" || !inCertChain) {
                                throw IllegalArgumentException("<NumberOfCertificates> must appear directly inside <CertificateChain>")
                            }
                        }

                        "Certificate" -> {
                            if (parentTag != "CertificateChain" || !inCertChain) {
                                throw IllegalArgumentException("<Certificate> must appear directly inside <CertificateChain>")
                            }
                            val format = parser.getAttributeValue(null, "format")?.trim()
                            if (!format.isNullOrEmpty() && !format.equals("pem", ignoreCase = true)) {
                                throw IllegalArgumentException("Unsupported <Certificate> format: $format")
                            }
                        }
                    }
                }

                XmlPullParser.END_TAG -> {
                    val tag = parser.name
                    val expected = stack.removeLastOrNull()
                    if (expected != tag) {
                        throw IllegalArgumentException("Mismatched closing tag </$tag>")
                    }
                    val text = textBuffer.toString()
                    textBuffer.clear()

                    when (tag) {
                        "NumberOfKeyboxes" -> {
                            if (stack.size == 1 && stack[0] == "AndroidAttestation") {
                                val parsed =
                                    text.trim().toIntOrNull()
                                        ?: throw IllegalArgumentException("<NumberOfKeyboxes> must be an integer")
                                if (parsed <= 0) {
                                    throw IllegalArgumentException("<NumberOfKeyboxes> must be positive")
                                }
                                declaredKeyboxes = parsed
                            }
                        }

                        "PrivateKey" -> {
                            validatePemPrivateKey(text, keyIndex = totalKeyCount)
                            currentKeyHasPrivateKey = true
                        }

                        "NumberOfCertificates" -> {
                            if (inCertChain) {
                                val parsed =
                                    text.trim().toIntOrNull()
                                        ?: throw IllegalArgumentException("<NumberOfCertificates> must be an integer")
                                if (parsed <= 0) {
                                    throw IllegalArgumentException("<NumberOfCertificates> must be positive")
                                }
                                currentKeyDeclaredCerts = parsed
                            }
                        }

                        "Certificate" -> {
                            val certNum = currentKeyCertCount + 1
                            validateX509Certificate(text, certFactory, totalKeyCount, certNum)
                            currentKeyCertCount = certNum
                            totalCertCount++
                        }

                        "CertificateChain" -> {
                            if (currentKeyCertCount <= 0) {
                                throw IllegalArgumentException(
                                    "<CertificateChain> in Key #$totalKeyCount has no <Certificate> entries",
                                )
                            }
                            if (currentKeyDeclaredCerts != null && currentKeyDeclaredCerts != currentKeyCertCount) {
                                throw IllegalArgumentException(
                                    "Key #$totalKeyCount declared $currentKeyDeclaredCerts certificates, found $currentKeyCertCount",
                                )
                            }
                            currentKeyHasChain = true
                            inCertChain = false
                        }

                        "Key" -> {
                            if (!currentKeyHasPrivateKey) {
                                throw IllegalArgumentException("Key #$totalKeyCount is missing <PrivateKey>")
                            }
                            if (!currentKeyHasChain) {
                                throw IllegalArgumentException("Key #$totalKeyCount is missing <CertificateChain>")
                            }
                            inKey = false
                        }

                        "Keybox" -> {
                            if (!currentKeyboxHasKey) {
                                throw IllegalArgumentException("Keybox #$keyboxCount has no <Key> elements")
                            }
                            inKeybox = false
                        }

                        "AndroidAttestation" -> {
                            rootClosed = true
                        }
                    }
                }
            }
        }

        if (!rootSeen || !rootClosed) {
            throw IllegalArgumentException("Incomplete <AndroidAttestation> document")
        }
        if (keyboxCount <= 0) {
            throw IllegalArgumentException("No <Keybox> entries found")
        }
        if (declaredKeyboxes != null && declaredKeyboxes != keyboxCount) {
            throw IllegalArgumentException(
                "Declared $declaredKeyboxes keyboxes, found $keyboxCount",
            )
        }
        if (totalKeyCount <= 0 || totalCertCount <= 0) {
            throw IllegalArgumentException("Keybox must contain at least one key and certificate")
        }

        return KeyboxSummary(
            deviceId = firstDeviceId,
            keyCount = totalKeyCount,
            algorithms = algorithms.toSet(),
            certCount = totalCertCount,
            valid = true,
            parseError = null,
            present = true,
        )
    }

    private fun validatePemPrivateKey(
        rawText: String,
        keyIndex: Int,
    ) {
        val normalized = normalizePemLines(rawText)
        val match =
            PEM_PRIVATE_KEY_REGEX.find(normalized)
                ?: throw IllegalArgumentException("Key #$keyIndex <PrivateKey> is missing valid PEM boundaries")
        val bodyBase64 = match.groupValues[2].replace(Regex("\\s+"), "")
        if (bodyBase64.isEmpty()) {
            throw IllegalArgumentException("Key #$keyIndex <PrivateKey> PEM body is empty")
        }
        val decoded =
            runCatching { Base64.getDecoder().decode(bodyBase64) }.getOrElse {
                throw IllegalArgumentException("Key #$keyIndex <PrivateKey> has malformed Base64 payload")
            }
        if (decoded.size < 16) {
            throw IllegalArgumentException("Key #$keyIndex <PrivateKey> payload is too short")
        }
    }

    private fun validateX509Certificate(
        rawText: String,
        certFactory: CertificateFactory,
        keyIndex: Int,
        certIndex: Int,
    ) {
        val cleanedPem = normalizePemLines(rawText)
        if (!cleanedPem.contains("-----BEGIN CERTIFICATE-----") ||
            !cleanedPem.contains("-----END CERTIFICATE-----")
        ) {
            throw IllegalArgumentException(
                "Key #$keyIndex Certificate #$certIndex is missing PEM certificate markers",
            )
        }
        val cert =
            runCatching {
                cleanedPem.byteInputStream(Charsets.UTF_8).use { stream ->
                    certFactory.generateCertificate(stream)
                }
            }.getOrElse {
                throw IllegalArgumentException(
                    "Invalid X.509 certificate at Key #$keyIndex Certificate #$certIndex",
                )
            }
        if (cert !is X509Certificate) {
            throw IllegalArgumentException(
                "Key #$keyIndex Certificate #$certIndex is not an X.509 certificate",
            )
        }
    }

    private fun normalizePemLines(raw: String): String =
        raw.lineSequence()
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .joinToString("\n")
}
