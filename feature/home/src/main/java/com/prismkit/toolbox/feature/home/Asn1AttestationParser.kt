package com.prismkit.toolbox.feature.home

import com.prismkit.toolbox.model.AttestationReport
import com.prismkit.toolbox.model.AttestationSecurityLevel
import com.prismkit.toolbox.model.VerifiedBootState

object Asn1AttestationParser {
    const val KEY_ATTESTATION_OID = "1.3.6.1.4.1.11129.2.1.17"

    private const val TAG_CLASS_UNIVERSAL = 0
    private const val TAG_CLASS_CONTEXT = 2

    private const val TAG_BOOLEAN = 1
    private const val TAG_INTEGER = 2
    private const val TAG_OCTET_STRING = 4
    private const val TAG_ENUMERATED = 10
    private const val TAG_SEQUENCE = 16

    private const val AUTH_TAG_ROOT_OF_TRUST = 704
    private const val AUTH_TAG_OS_PATCH_LEVEL = 706
    private const val MAX_DER_DEPTH = 32

    fun parseExtensionValue(rawExtensionBytes: ByteArray): AttestationReport =
        runCatching {
            require(rawExtensionBytes.isNotEmpty()) { "Empty attestation extension" }
            val outer = readTlv(rawExtensionBytes, 0, rawExtensionBytes.size, 0)
            require(outer.end == rawExtensionBytes.size) { "Trailing bytes after outer DER TLV" }

            val keyDescriptionBytes =
                if (outer.isUniversal(TAG_OCTET_STRING)) {
                    rawExtensionBytes.copyOfRange(outer.valueStart, outer.end)
                } else {
                    rawExtensionBytes
                }
            parseKeyDescription(keyDescriptionBytes)
        }.getOrElse { err ->
            AttestationReport(
                securityLevel = AttestationSecurityLevel.UNAVAILABLE,
                error = err.message ?: "Failed to parse attestation extension",
            )
        }

    fun parseKeyDescription(derBytes: ByteArray): AttestationReport =
        runCatching {
            require(derBytes.isNotEmpty()) { "Empty KeyDescription DER" }
            val root = readTlv(derBytes, 0, derBytes.size, 0)
            require(root.end == derBytes.size) { "Trailing bytes after KeyDescription" }
            require(root.isUniversal(TAG_SEQUENCE, constructed = true)) {
                "KeyDescription must be a DER SEQUENCE"
            }

            val fields = readChildren(derBytes, root.valueStart, root.end, 1)
            require(fields.size >= 8) { "KeyDescription expected at least 8 fields, found ${fields.size}" }

            val attestationVersion = readDerInt(derBytes, fields[0])
            val attestationSecurityLevel = mapSecurityLevel(readDerEnumeratedOrInt(derBytes, fields[1]))
            val keymasterVersion = readDerInt(derBytes, fields[2])
            val keymasterSecurityLevel = mapSecurityLevel(readDerEnumeratedOrInt(derBytes, fields[3]))

            val softwareEnforced = parseAuthorizationList(derBytes, fields[6], 2)
            val teeEnforced = parseAuthorizationList(derBytes, fields[7], 2)

            val rootOfTrust = teeEnforced.rootOfTrust ?: softwareEnforced.rootOfTrust
            val patchLevel = teeEnforced.osPatchLevel ?: softwareEnforced.osPatchLevel

            AttestationReport(
                bootloaderLocked = rootOfTrust?.deviceLocked,
                verifiedBootState = rootOfTrust?.verifiedBootState ?: VerifiedBootState.UNKNOWN,
                verifiedBootHashHex = rootOfTrust?.verifiedBootHashHex,
                securityLevel = attestationSecurityLevel,
                keymasterSecurityLevel = keymasterSecurityLevel,
                attestationVersion = attestationVersion,
                keymasterVersion = keymasterVersion,
                osPatchLevel = patchLevel,
                error = null,
            )
        }.getOrElse { err ->
            AttestationReport(
                securityLevel = AttestationSecurityLevel.UNAVAILABLE,
                error = err.message ?: "Malformed KeyDescription DER",
            )
        }

    private data class RootOfTrustData(
        val deviceLocked: Boolean,
        val verifiedBootState: VerifiedBootState,
        val verifiedBootHashHex: String?,
    )

    private data class AuthListData(
        val rootOfTrust: RootOfTrustData? = null,
        val osPatchLevel: String? = null,
    )

    private data class DerTlv(
        val tagClass: Int,
        val constructed: Boolean,
        val tagNumber: Int,
        val valueStart: Int,
        val end: Int,
    ) {
        fun isUniversal(
            tag: Int,
            constructed: Boolean = false,
        ): Boolean = tagClass == TAG_CLASS_UNIVERSAL && this.constructed == constructed && tagNumber == tag
    }

    private fun parseAuthorizationList(
        data: ByteArray,
        listTlv: DerTlv,
        depth: Int,
    ): AuthListData {
        require(listTlv.isUniversal(TAG_SEQUENCE, constructed = true)) {
            "AuthorizationList must be a SEQUENCE"
        }

        var rootOfTrust: RootOfTrustData? = null
        var osPatchLevel: String? = null

        val items = readChildren(data, listTlv.valueStart, listTlv.end, depth + 1)
        for (item in items) {
            if (item.tagClass != TAG_CLASS_CONTEXT) continue
            when (item.tagNumber) {
                AUTH_TAG_ROOT_OF_TRUST -> {
                    val inner = readSingleChild(data, item, depth + 2)
                    rootOfTrust = parseRootOfTrust(data, inner, depth + 3)
                }

                AUTH_TAG_OS_PATCH_LEVEL -> {
                    val inner = readSingleChild(data, item, depth + 2)
                    val patchInt = readDerInt(data, inner)
                    osPatchLevel = formatOsPatchLevel(patchInt)
                }
            }
        }
        return AuthListData(rootOfTrust = rootOfTrust, osPatchLevel = osPatchLevel)
    }

    private fun parseRootOfTrust(
        data: ByteArray,
        rotTlv: DerTlv,
        depth: Int,
    ): RootOfTrustData {
        require(rotTlv.isUniversal(TAG_SEQUENCE, constructed = true)) {
            "RootOfTrust must be a SEQUENCE"
        }
        val fields = readChildren(data, rotTlv.valueStart, rotTlv.end, depth + 1)
        require(fields.size >= 3) { "RootOfTrust expected at least 3 fields, found ${fields.size}" }

        // Field 0: verifiedBootKey OCTET STRING
        require(fields[0].isUniversal(TAG_OCTET_STRING)) {
            "RootOfTrust.verifiedBootKey must be OCTET STRING"
        }
        // Field 1: deviceLocked BOOLEAN
        val deviceLocked = readDerBoolean(data, fields[1])
        // Field 2: verifiedBootState ENUMERATED
        val bootState = mapVerifiedBootState(readDerEnumeratedOrInt(data, fields[2]))
        // Field 3 (optional, KM4+): verifiedBootHash OCTET STRING
        val bootHashHex = if (fields.size >= 4) parseVerifiedBootHash(data, fields[3]) else null

        return RootOfTrustData(
            deviceLocked = deviceLocked,
            verifiedBootState = bootState,
            verifiedBootHashHex = bootHashHex,
        )
    }

    private fun parseVerifiedBootHash(
        data: ByteArray,
        hashField: DerTlv,
    ): String? {
        require(hashField.isUniversal(TAG_OCTET_STRING)) {
            "RootOfTrust.verifiedBootHash must be OCTET STRING"
        }
        if (hashField.end <= hashField.valueStart) return null
        return buildString((hashField.end - hashField.valueStart) * 2) {
            for (i in hashField.valueStart until hashField.end) {
                append("%02x".format(data[i].toInt() and 0xFF))
            }
        }
    }

    private fun readSingleChild(
        data: ByteArray,
        explicitWrapper: DerTlv,
        depth: Int,
    ): DerTlv {
        require(explicitWrapper.constructed) { "Expected constructed EXPLICIT wrapper tag [${explicitWrapper.tagNumber}]" }
        val inner = readTlv(data, explicitWrapper.valueStart, explicitWrapper.end, depth)
        require(inner.end == explicitWrapper.end) { "Unexpected trailing bytes inside EXPLICIT wrapper" }
        return inner
    }

    private fun readChildren(
        data: ByteArray,
        start: Int,
        end: Int,
        depth: Int,
    ): List<DerTlv> {
        val result = mutableListOf<DerTlv>()
        var cursor = start
        while (cursor < end) {
            val child = readTlv(data, cursor, end, depth)
            result += child
            cursor = child.end
        }
        return result
    }

    private fun readTlv(
        data: ByteArray,
        offset: Int,
        limit: Int,
        depth: Int,
    ): DerTlv {
        require(depth <= MAX_DER_DEPTH) { "DER nesting exceeds max depth ($MAX_DER_DEPTH)" }
        require(offset < limit) { "Truncated DER tag at offset $offset" }

        var cursor = offset
        val firstTag = data[cursor++].toInt() and 0xFF
        val tagClass = (firstTag ushr 6) and 0x03
        val constructed = (firstTag and 0x20) != 0
        val lowTag = firstTag and 0x1F

        val tagNumber =
            if (lowTag < 0x1F) {
                lowTag
            } else {
                var value = 0
                var firstSubByte = true
                while (true) {
                    require(cursor < limit) { "Truncated high-tag number at offset $cursor" }
                    val b = data[cursor++].toInt() and 0xFF
                    if (firstSubByte && b == 0x80) {
                        throw IllegalArgumentException("Non-canonical leading zero in DER high-tag")
                    }
                    firstSubByte = false
                    require(value <= (Int.MAX_VALUE - 127) ushr 7) { "DER tag number overflow" }
                    value = (value shl 7) or (b and 0x7F)
                    if ((b and 0x80) == 0) break
                }
                value
            }

        require(cursor < limit) { "Truncated DER length at offset $cursor" }
        val lenByte = data[cursor++].toInt() and 0xFF
        require(lenByte != 0x80) { "Indefinite DER length is not supported" }

        val contentLength =
            if ((lenByte and 0x80) == 0) {
                lenByte
            } else {
                val lenOctets = lenByte and 0x7F
                require(lenOctets in 1..4) { "Unsupported DER length octet count: $lenOctets" }
                require(lenOctets <= limit - cursor) { "Truncated multi-byte DER length at offset $cursor" }
                var len = 0
                for (i in 0 until lenOctets) {
                    val b = data[cursor++].toInt() and 0xFF
                    if (i == 0 && b == 0) {
                        throw IllegalArgumentException("Non-canonical leading zero in DER length")
                    }
                    require(len <= (Int.MAX_VALUE - b) ushr 8) { "DER length overflow" }
                    len = (len shl 8) or b
                }
                len
            }

        require(contentLength >= 0 && contentLength <= limit - cursor) {
            "Truncated DER value: need $contentLength bytes, only ${limit - cursor} available"
        }

        return DerTlv(
            tagClass = tagClass,
            constructed = constructed,
            tagNumber = tagNumber,
            valueStart = cursor,
            end = cursor + contentLength,
        )
    }

    private fun readDerBoolean(
        data: ByteArray,
        tlv: DerTlv,
    ): Boolean {
        require(tlv.isUniversal(TAG_BOOLEAN)) {
            "Expected DER BOOLEAN"
        }
        require(tlv.end - tlv.valueStart == 1) { "DER BOOLEAN must be 1 byte" }
        return data[tlv.valueStart].toInt() != 0
    }

    private fun readDerEnumeratedOrInt(
        data: ByteArray,
        tlv: DerTlv,
    ): Int {
        require(tlv.isUniversal(TAG_ENUMERATED) || tlv.isUniversal(TAG_INTEGER)) {
            "Expected DER ENUMERATED or INTEGER"
        }
        return decodeSignedLong(data, tlv.valueStart, tlv.end).toInt()
    }

    private fun readDerInt(
        data: ByteArray,
        tlv: DerTlv,
    ): Int {
        require(tlv.isUniversal(TAG_INTEGER)) {
            "Expected DER INTEGER"
        }
        return decodeSignedLong(data, tlv.valueStart, tlv.end).toInt()
    }

    private fun decodeSignedLong(
        data: ByteArray,
        start: Int,
        end: Int,
    ): Long {
        val len = end - start
        require(len in 1..8) { "Unsupported DER integer byte length: $len" }
        var value = if ((data[start].toInt() and 0x80) != 0) -1L else 0L
        for (i in start until end) {
            value = (value shl 8) or (data[i].toInt() and 0xFF).toLong()
        }
        return value
    }

    private fun mapSecurityLevel(code: Int): AttestationSecurityLevel =
        when (code) {
            0 -> AttestationSecurityLevel.SOFTWARE
            1 -> AttestationSecurityLevel.TRUSTED_ENVIRONMENT
            2 -> AttestationSecurityLevel.STRONGBOX
            else -> AttestationSecurityLevel.UNAVAILABLE
        }

    private fun mapVerifiedBootState(code: Int): VerifiedBootState =
        when (code) {
            0 -> VerifiedBootState.VERIFIED
            1 -> VerifiedBootState.SELF_SIGNED
            2 -> VerifiedBootState.UNVERIFIED
            3 -> VerifiedBootState.FAILED
            else -> VerifiedBootState.UNKNOWN
        }

    private fun formatOsPatchLevel(patchInt: Int): String =
        when (patchInt) {
            in 190001..299912 -> "%04d-%02d".format(patchInt / 100, patchInt % 100)
            in 19000101..29991231 ->
                "%04d-%02d-%02d".format(patchInt / 10000, (patchInt / 100) % 100, patchInt % 100)
            else -> patchInt.toString()
        }
}
