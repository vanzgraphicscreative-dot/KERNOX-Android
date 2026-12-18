package com.aimbuddy.license

import java.nio.charset.StandardCharsets
import java.security.KeyFactory
import java.security.PublicKey
import java.security.Signature
import java.security.spec.X509EncodedKeySpec
import java.util.Base64
import java.util.Locale

/** What a KERNOX product key unlocks and for how many days from the moment it is activated. */
enum class LicensePlan(val code: Char, val days: Int, val label: String) {
    TRIAL('T', 1, "1-Day Trial"),
    WEEK('W', 7, "1 Week"),
    YEAR('Y', 365, "1 Year"),

    /** Never expires once activated. [days] is 0 because it has no end date. */
    LIFETIME('L', 0, "Lifetime");

    val isLifetime: Boolean get() = this == LIFETIME
}

enum class LicenseError {
    EMPTY,
    MALFORMED,
    UNSUPPORTED_VERSION,
    UNKNOWN_PLAN,
    BAD_SIGNATURE,
    KEY_EXPIRED,
    TRIAL_USED,
}

/** A product key whose signature has been checked. */
data class LicenseKey(
    val plan: LicensePlan,
    val issuedAtSeconds: Long,
    val id: String,
    val canonical: String,
)

sealed interface LicenseCheck {
    data class Valid(val key: LicenseKey) : LicenseCheck
    data class Invalid(val error: LicenseError) : LicenseCheck
}

/**
 * Offline product-key verification.
 *
 * A key looks like `KX1.<payload>.<signature>`. The payload is 9 bytes (version, plan letter
 * `T`/`W`/`Y`/`L`, 4-byte issue time, 3-byte id) as unpadded base64url. The signature is an ASN.1 DER ECDSA P-256
 * / SHA-256 signature over the ASCII text `KX1.<payload>`, also unpadded base64url.
 *
 * The matching private key is kept out of the repository (see tools/kernox-keygen.mjs). The public
 * key below can be shipped inside the APK: it verifies keys but cannot create them.
 */
object LicenseVerifier {
    const val PREFIX = "KX1"
    private const val PAYLOAD_SIZE = 9

    /** Base64 of the SubjectPublicKeyInfo DER for the KERNOX signing key. */
    const val PUBLIC_KEY_BASE64 = "MFkwEwYHKoZIzj0CAQYIKoZIzj0DAQcDQgAEpx5TTOJjv4lPNjjtiuEJKJ+QF7xa95iaUtrJ/M6cnGtB6std05gCrpthTj74GyuP+Eambs0pdRaQVFd47iN0pA=="

    private val whitespace = Regex("\\s+")

    fun verify(input: String, publicKeyBase64: String = PUBLIC_KEY_BASE64): LicenseCheck {
        val compact = input.trim().replace(whitespace, "")
        if (compact.isEmpty()) return LicenseCheck.Invalid(LicenseError.EMPTY)

        val parts = compact.split('.')
        if (parts.size != 3 || !parts[0].equals(PREFIX, ignoreCase = true)) {
            return LicenseCheck.Invalid(LicenseError.MALFORMED)
        }
        val payload = decodeBase64Url(parts[1]) ?: return LicenseCheck.Invalid(LicenseError.MALFORMED)
        val signatureBytes = decodeBase64Url(parts[2]) ?: return LicenseCheck.Invalid(LicenseError.MALFORMED)
        if (payload.size != PAYLOAD_SIZE || signatureBytes.isEmpty()) {
            return LicenseCheck.Invalid(LicenseError.MALFORMED)
        }
        if ((payload[0].toInt() and 0xFF) != 1) {
            return LicenseCheck.Invalid(LicenseError.UNSUPPORTED_VERSION)
        }

        val plan = when (payload[1].toInt().toChar()) {
            LicensePlan.TRIAL.code -> LicensePlan.TRIAL
            LicensePlan.WEEK.code -> LicensePlan.WEEK
            LicensePlan.YEAR.code -> LicensePlan.YEAR
            LicensePlan.LIFETIME.code -> LicensePlan.LIFETIME
            else -> return LicenseCheck.Invalid(LicenseError.UNKNOWN_PLAN)
        }
        val issuedAt = ((payload[2].toLong() and 0xFF) shl 24) or
            ((payload[3].toLong() and 0xFF) shl 16) or
            ((payload[4].toLong() and 0xFF) shl 8) or
            (payload[5].toLong() and 0xFF)
        val id = payload.copyOfRange(6, 9).joinToString("") { byte ->
            String.format(Locale.US, "%02x", byte.toInt() and 0xFF)
        }

        val payloadPart = parts[1]
        val signaturePart = parts[2]
        val valid = try {
            val verifier = Signature.getInstance("SHA256withECDSA")
            verifier.initVerify(publicKey(publicKeyBase64))
            verifier.update("$PREFIX.$payloadPart".toByteArray(StandardCharsets.US_ASCII))
            verifier.verify(signatureBytes)
        } catch (_: Exception) {
            false
        }
        if (!valid) return LicenseCheck.Invalid(LicenseError.BAD_SIGNATURE)

        return LicenseCheck.Valid(
            LicenseKey(
                plan = plan,
                issuedAtSeconds = issuedAt,
                id = id,
                canonical = "$PREFIX.$payloadPart.$signaturePart",
            )
        )
    }

    private fun decodeBase64Url(text: String): ByteArray? = try {
        Base64.getUrlDecoder().decode(text)
    } catch (_: IllegalArgumentException) {
        null
    }

    private fun publicKey(base64: String): PublicKey = KeyFactory.getInstance("EC")
        .generatePublic(X509EncodedKeySpec(Base64.getDecoder().decode(base64)))
}
