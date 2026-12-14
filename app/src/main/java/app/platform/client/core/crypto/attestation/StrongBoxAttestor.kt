package app.platform.client.core.crypto.attestation

import android.app.KeyguardManager
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.security.keystore.StrongBoxUnavailableException
import androidx.biometric.BiometricManager
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.MessageDigest
import java.security.cert.X509Certificate
import java.util.Base64

/**
 * Silicon Hardware Attestation Engine.
 *
 * Interfaces directly with the Android Keymaster / KeyMint HAL to generate
 * tamper-resistant keys backed by Google StrongBox or TEE hardware.
 */
class StrongBoxAttestor {

    data class DeviceSecurityStatus(
        val isDeviceSecure: Boolean,
        val hasBiometricEnrolled: Boolean,
        val isStrongBoxAvailable: Boolean,
        val securityMessage: String
    )

    data class PostSignupAttestationBundle(
        val attestationNonce: String?,
        val certificateChainBase64: List<String>,
        val playIntegrityToken: String?
    ) {
        val attestationStatementCsv: String?
            get() = certificateChainBase64.takeIf { it.isNotEmpty() }?.joinToString(",")
    }

    companion object {
        private const val ANDROID_KEYSTORE = "AndroidKeyStore"
        private const val ATTESTATION_KEY_ALIAS = "sovereign_hardware_attestation_key"

        /**
         * Derives the deterministic 32-byte Keymaster attestation challenge expected by
         * backend [MobileAttestationVerifier.computeExpectedChallenge].
         */
        internal fun deriveAttestationChallengeBytes(
            serverNonce: String?,
            dpopJkt: String?,
            bindingMaterial: String
        ): ByteArray {
            val cleanBinding = bindingMaterial.trim()
            if (!serverNonce.isNullOrBlank()) {
                val cleanDpop = dpopJkt?.trim().orEmpty()
                val composite = "${serverNonce.trim()}:$cleanDpop:$cleanBinding"
                return MessageDigest.getInstance("SHA-256")
                    .digest(composite.toByteArray(Charsets.UTF_8))
            }
            return cleanBinding.toByteArray(Charsets.UTF_8)
        }

        internal fun decodeHexNonceOrNull(hexNonce: String?): ByteArray? {
            val clean = hexNonce?.trim().orEmpty()
            if (clean.isEmpty() || clean.length % 2 != 0) return null
            if (!clean.all { it in '0'..'9' || it in 'a'..'f' || it in 'A'..'F' }) return null
            return ByteArray(clean.length / 2) { idx ->
                val hi = Character.digit(clean[idx * 2], 16)
                val lo = Character.digit(clean[idx * 2 + 1], 16)
                ((hi shl 4) or lo).toByte()
            }
        }

        /**
         * Collects an ephemeral Hardware KeyStore attestation certificate chain + Play Integrity
         * verdict for high-risk post-signup events (login, sovereign recovery, signed prekey rotation).
         */
        suspend fun collectPostSignupAttestation(
            context: Context? = null,
            bindingMaterial: String,
            fallbackIntegrityMaterial: String,
            serverNonce: String? = null,
            nonceFetcher: (suspend () -> String?)? = null,
            explicitChallengeBytes: ByteArray? = null,
            isDebugBuild: Boolean = app.platform.client.core.network.NetworkEnvironmentConfig.isDebugBuild,
            dpopJktProvider: () -> String? = {
                try {
                    app.platform.client.core.network.dpop.DPoPProofSigner.getJwkThumbprint()
                } catch (_: Exception) {
                    null
                }
            },
            attestationFactory: (ByteArray, Context?) -> List<String> = { challengeBytes, ctx ->
                StrongBoxAttestor().generateAttestation(
                    challengeNonce = challengeBytes,
                    context = ctx
                ).certificateChainBase64
            },
            integrityRequester: suspend (Context?, String?, String) -> PlayIntegrityAttestationResult = { ctx, nonce, fallback ->
                val nonNullCtx = ctx
                    ?: throw IllegalStateException("Android Context is required for Play Integrity verification.")
                PlayIntegrityAttestor.requestIntegrityVerdict(
                    context = nonNullCtx,
                    serverNonce = nonce,
                    fallbackMaterial = fallback
                )
            }
        ): PostSignupAttestationBundle {
            val effectiveNonce = serverNonce?.trim()?.takeIf { it.isNotBlank() }
                ?: runCatching { nonceFetcher?.invoke()?.trim()?.takeIf { it.isNotBlank() } }.getOrNull()

            if (!isDebugBuild && effectiveNonce.isNullOrBlank()) {
                throw SecurityException(
                    "FAIL-CLOSED RELEASE POLICY: Ephemeral server attestation nonce is required."
                )
            }

            val challengeBytes = explicitChallengeBytes ?: deriveAttestationChallengeBytes(
                serverNonce = effectiveNonce,
                dpopJkt = dpopJktProvider(),
                bindingMaterial = bindingMaterial
            )

            val certChain = try {
                attestationFactory(challengeBytes, context)
            } catch (e: Exception) {
                if (!isDebugBuild) {
                    throw SecurityException(
                        "FAIL-CLOSED RELEASE POLICY: Hardware KeyStore attestation is required (${e.message}).",
                        e
                    )
                }
                emptyList()
            }

            if (!isDebugBuild && certChain.isEmpty()) {
                throw SecurityException(
                    "FAIL-CLOSED RELEASE POLICY: StrongBox/TEE certificate chain cannot be empty."
                )
            }

            val integrityResult = integrityRequester(
                context,
                effectiveNonce,
                fallbackIntegrityMaterial
            )
            if (!isDebugBuild && integrityResult.token.isNullOrBlank()) {
                throw SecurityException(
                    integrityResult.failureReason
                        ?: "FAIL-CLOSED RELEASE POLICY: Valid Google Play Integrity token is required."
                )
            }

            return PostSignupAttestationBundle(
                attestationNonce = effectiveNonce,
                certificateChainBase64 = certChain,
                playIntegrityToken = integrityResult.token
            )
        }

        /**
         * Inspects whether the host Android device enforces physical screen lock & biometrics.
         */
        fun checkDeviceSecurity(context: Context): DeviceSecurityStatus {
            val keyguardManager = context.getSystemService(Context.KEYGUARD_SERVICE) as? KeyguardManager
            val isSecure = keyguardManager?.isDeviceSecure == true

            val biometricManager = BiometricManager.from(context)
            val biometricStatus = biometricManager.canAuthenticate(
                BiometricManager.Authenticators.BIOMETRIC_STRONG
            )
            val hasBiometrics = biometricStatus == BiometricManager.BIOMETRIC_SUCCESS

            val hasStrongBox = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                context.packageManager.hasSystemFeature(PackageManager.FEATURE_STRONGBOX_KEYSTORE)
            } else {
                false
            }

            val message = when {
                !isSecure -> "Screen lock (PIN/Password/Pattern) is not enabled on this device."
                !hasBiometrics -> "Biometrics (Fingerprint/Face) not enrolled. Device credential will be used."
                !hasStrongBox -> "Dedicated StrongBox HSM chip unavailable. Operating inside TEE enclave."
                else -> "Hardware StrongBox HSM and Biometric lock active."
            }

            return DeviceSecurityStatus(
                isDeviceSecure = isSecure,
                hasBiometricEnrolled = hasBiometrics,
                isStrongBoxAvailable = hasStrongBox,
                securityMessage = message
            )
        }
    }

    data class AttestationResult(
        val keyPair: KeyPair,
        val certificateChain: List<X509Certificate>,
        val certificateChainBase64: List<String>,
        val hardwareFingerprintHash: String,
        val securityLevel: KeymasterExtension.SecurityLevel,
        val isDeviceLocked: Boolean = true,
        val verifiedBootState: String = "VERIFIED",
        val isDeviceSecure: Boolean = true,
        val hasBiometrics: Boolean = false
    )

    /**
     * Generates a hardware-attested keypair bound to the server's ephemeral nonce.
     *
     * @param challengeNonce Ephemeral nonce received from backend (anti-replay).
     * @param context Optional Android Context to evaluate device lock & biometric readiness.
     * @return AttestationResult containing the X.509 cert chain and hardware fingerprint.
     */
    fun generateAttestation(challengeNonce: ByteArray, context: Context? = null): AttestationResult {
        val keyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }

        val secStatus = context?.let { checkDeviceSecurity(it) }

        // Clean up any stale alias
        if (keyStore.containsAlias(ATTESTATION_KEY_ALIAS)) {
            keyStore.deleteEntry(ATTESTATION_KEY_ALIAS)
        }

        val keyPair = try {
            // 1. Attempt generation in dedicated StrongBox HSM (Titan M2 / Secure Element)
            generateEcKey(
                alias = ATTESTATION_KEY_ALIAS,
                challenge = challengeNonce,
                useStrongBox = Build.VERSION.SDK_INT >= Build.VERSION_CODES.P
            )
        } catch (_: Exception) {
            // 2. Fallback to TEE / software keystore when StrongBox is unavailable
            generateEcKey(ATTESTATION_KEY_ALIAS, challengeNonce, useStrongBox = false)
        }

        // 3. Extract X.509 Certificate Chain
        val rawChain = keyStore.getCertificateChain(ATTESTATION_KEY_ALIAS)
            ?: throw IllegalStateException("KeyStore did not return an attestation certificate chain.")

        val certChain = rawChain.filterIsInstance<X509Certificate>()
        if (certChain.isEmpty()) {
            throw IllegalStateException("Certificate chain contained no valid X509Certificates.")
        }

        // 4. Inspect leaf certificate to verify security level
        val leafCert = certChain.first()
        val attestationData = KeymasterExtension.parse(leafCert)
            ?: throw IllegalStateException("Leaf certificate lacks Keymaster attestation extension.")

        // 5. Compute immutable Hardware Fingerprint (SHA-256 of leaf public key)
        val hardwareFingerprint = computeSha256Hex(leafCert.publicKey.encoded)

        // 6. Encode certificates to Base64 DER for network transmission
        val chainBase64 = certChain.map { cert ->
            Base64.getEncoder().encodeToString(cert.encoded)
        }

        return AttestationResult(
            keyPair = keyPair,
            certificateChain = certChain,
            certificateChainBase64 = chainBase64,
            hardwareFingerprintHash = hardwareFingerprint,
            securityLevel = attestationData.attestationSecurityLevel,
            isDeviceLocked = attestationData.isDeviceLocked,
            verifiedBootState = attestationData.verifiedBootState,
            isDeviceSecure = secStatus?.isDeviceSecure ?: true,
            hasBiometrics = secStatus?.hasBiometricEnrolled ?: false
        )
    }

    private fun generateEcKey(alias: String, challenge: ByteArray, useStrongBox: Boolean): KeyPair {
        val kpg = KeyPairGenerator.getInstance(KeyProperties.KEY_ALGORITHM_EC, ANDROID_KEYSTORE)

        val specBuilder = KeyGenParameterSpec.Builder(
            alias,
            KeyProperties.PURPOSE_SIGN or KeyProperties.PURPOSE_VERIFY
        )
            .setDigests(KeyProperties.DIGEST_SHA256)
            .setAttestationChallenge(challenge)

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P && useStrongBox) {
            specBuilder.setIsStrongBoxBacked(true)
        }

        kpg.initialize(specBuilder.build())
        return kpg.generateKeyPair()
    }

    private fun computeSha256Hex(data: ByteArray): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(data)
        return digest.joinToString("") { "%02x".format(it) }
    }
}
