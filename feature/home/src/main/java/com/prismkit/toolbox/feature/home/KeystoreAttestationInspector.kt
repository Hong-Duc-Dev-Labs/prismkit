package com.prismkit.toolbox.feature.home

import android.content.Context
import android.content.pm.PackageManager
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import com.prismkit.toolbox.model.AttestationReport
import com.prismkit.toolbox.model.AttestationSecurityLevel
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.SecureRandom
import java.security.cert.X509Certificate
import java.security.spec.ECGenParameterSpec
import java.util.UUID
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

open class KeystoreAttestationInspector {
    open suspend fun inspect(context: Context): AttestationReport =
        withContext(Dispatchers.IO) {
            val challenge = ByteArray(16).also { SecureRandom().nextBytes(it) }
            val hasStrongBox = context.packageManager.hasSystemFeature(PackageManager.FEATURE_STRONGBOX_KEYSTORE)

            if (hasStrongBox) {
                try {
                    val strongBoxReport =
                        generateAndParse(
                            alias = newAlias(),
                            useStrongBox = true,
                            challenge = challenge,
                        )
                    if (strongBoxReport.securityLevel != AttestationSecurityLevel.UNAVAILABLE &&
                        strongBoxReport.error == null
                    ) {
                        return@withContext strongBoxReport
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    // Fall back to TEE when StrongBox is unavailable or throws HAL/Keystore errors.
                }
            }

            try {
                generateAndParse(
                    alias = newAlias(),
                    useStrongBox = false,
                    challenge = challenge,
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                unavailableReport(e.message ?: e.javaClass.simpleName)
            }
        }

    private fun generateAndParse(
        alias: String,
        useStrongBox: Boolean,
        challenge: ByteArray,
    ): AttestationReport {
        val keyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
        try {
            val builder =
                KeyGenParameterSpec
                    .Builder(alias, KeyProperties.PURPOSE_SIGN)
                    .setDigests(KeyProperties.DIGEST_SHA256)
                    .setAlgorithmParameterSpec(ECGenParameterSpec("secp256r1"))
                    .setAttestationChallenge(challenge)
            if (useStrongBox) {
                builder.setIsStrongBoxBacked(true)
            }

            val kpg = KeyPairGenerator.getInstance(KeyProperties.KEY_ALGORITHM_EC, ANDROID_KEYSTORE)
            kpg.initialize(builder.build())
            kpg.generateKeyPair()

            val chain = keyStore.getCertificateChain(alias)
            if (chain.isNullOrEmpty()) {
                return unavailableReport("Keystore returned an empty certificate chain")
            }

            val leaf = chain[0] as? X509Certificate
                ?: return unavailableReport("Leaf certificate is not X.509", chain.size)

            val extBytes = leaf.getExtensionValue(Asn1AttestationParser.KEY_ATTESTATION_OID)
                ?: return unavailableReport(
                    "Key attestation extension (OID ${Asn1AttestationParser.KEY_ATTESTATION_OID}) missing",
                    chain.size,
                )

            return Asn1AttestationParser
                .parseExtensionValue(extBytes)
                .copy(certificateChainSize = chain.size)
        } finally {
            runCatching {
                if (keyStore.containsAlias(alias)) {
                    keyStore.deleteEntry(alias)
                }
            }
        }
    }

    private fun unavailableReport(
        error: String,
        certificateChainSize: Int = 0,
    ): AttestationReport =
        AttestationReport(
            securityLevel = AttestationSecurityLevel.UNAVAILABLE,
            certificateChainSize = certificateChainSize,
            error = error,
        )

    private fun newAlias(): String = "$ALIAS_PREFIX${UUID.randomUUID()}"

    companion object {
        private const val ANDROID_KEYSTORE = "AndroidKeyStore"
        private const val ALIAS_PREFIX = "prismkit_attest_"
    }
}
