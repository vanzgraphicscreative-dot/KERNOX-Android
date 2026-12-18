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

    /** The key has the right shape but is missing part of its signature, usually a cut-off copy. */
    INCOMPLETE,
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
 *
 * Keys are often pasted from terminals or chat apps, which may add headers, line breaks, trailing
 * text, non-breaking spaces or typographic dashes. [verify] therefore pulls `KX1...` out of the
 * pasted text, maps the common lookalike characters back to ASCII, ignores whitespace, and tries the
 * few possible ECDSA signature lengths when extra words follow the key.
 */
object LicenseVerifier {
    const val PREFIX = "KX1"
    private const val PAYLOAD_SIZE = 9

    // A DER ECDSA P-256 signature is 68..72 bytes, which is 91/92/94/95/96 unpadded base64url chars.
    private const val MIN_SIG_BYTES = 68
    private const val MAX_SIG_BYTES = 72
    private const val MIN_SIG_CHARS = 91
    private const val MAX_SIG_CHARS = 96
    private val PLAUSIBLE_SIG_LENGTHS = intArrayOf(96, 95, 94, 92, 91)

    /** Base64 of the SubjectPublicKeyInfo DER for the KERNOX signing key. */
    const val PUBLIC_KEY_BASE64 = "MFkwEwYHKoZIzj0CAQYIKoZIzj0DAQcDQgAEpx5TTOJjv4lPNjjtiuEJKJ+QF7xa95iaUtrJ/M6cnGtB6std05gCrpthTj74GyuP+Eambs0pdRaQVFd47iN0pA=="

    /**
     * Pulls the key out of pasted text and returns the clean `KX1.<payload>.<signature>` form.
     * When the input already verifies, the exact signed spelling is returned. Otherwise this returns
     * the first key-shaped run (or the compacted text) so the user can see and edit it.
     */
    fun cleanInput(input: String): String {
        val candidates = extractCandidates(input)
        for (candidate in candidates) {
            val check = verify(candidate)
            if (check is LicenseCheck.Valid) return check.key.canonical
        }
        return candidates.firstOrNull() ?: compactForDisplay(input)
    }

    fun verify(input: String, publicKeyBase64: String = PUBLIC_KEY_BASE64): LicenseCheck {
        if (normalizeCharacters(input).isBlank()) return LicenseCheck.Invalid(LicenseError.EMPTY)

        val candidates = extractCandidates(input)
        if (candidates.isEmpty()) return LicenseCheck.Invalid(LicenseError.MALFORMED)

        val firstParts = candidates.first().split('.')
        val payloadPart = firstParts[1]
        val firstSignaturePart = firstParts[2]
        if (firstSignaturePart.isEmpty()) return LicenseCheck.Invalid(LicenseError.MALFORMED)

        val payload = decodeBase64Url(payloadPart) ?: return LicenseCheck.Invalid(LicenseError.MALFORMED)
        if (payload.size != PAYLOAD_SIZE) {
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

        val key = try {
            publicKey(publicKeyBase64)
        } catch (_: Exception) {
            return LicenseCheck.Invalid(LicenseError.BAD_SIGNATURE)
        }

        var longestSignature = 0
        for (candidate in candidates) {
            val signaturePart = candidate.substringAfterLast('.')
            if (signaturePart.length > longestSignature) longestSignature = signaturePart.length
            val signatureBytes = decodeBase64Url(signaturePart) ?: continue
            if (signatureBytes.size !in MIN_SIG_BYTES..MAX_SIG_BYTES) continue

            val valid = try {
                val verifier = Signature.getInstance("SHA256withECDSA")
                verifier.initVerify(key)
                verifier.update("$PREFIX.$payloadPart".toByteArray(StandardCharsets.US_ASCII))
                verifier.verify(signatureBytes)
            } catch (_: Exception) {
                false
            }
            if (valid) {
                return LicenseCheck.Valid(
                    LicenseKey(
                        plan = plan,
                        issuedAtSeconds = issuedAt,
                        id = id,
                        canonical = candidate,
                    )
                )
            }
        }

        if (longestSignature < MIN_SIG_CHARS) {
            return LicenseCheck.Invalid(LicenseError.INCOMPLETE)
        }
        return LicenseCheck.Invalid(LicenseError.BAD_SIGNATURE)
    }

    /** Maps common keyboard/chat lookalikes to ASCII and turns all whitespace into plain spaces. */
    private fun normalizeCharacters(input: String): String {
        val out = StringBuilder(input.length)
        for (raw in input) {
            val ch = when (raw) {
                in '\uFF01'..'\uFF5E' -> (raw.code - 0xFEE0).toChar() // fullwidth ASCII
                '\u2010', '\u2011', '\u2012', '\u2013', '\u2014', '\u2015', '\u2212',
                '\uFE58', '\uFE63', '\uFF0D' -> '-'
                '\uFF3F' -> '_'
                '\u00A0', '\u2007', '\u202F' -> ' '
                '\u200B', '\u200C', '\u200D', '\u2060', '\uFEFF' -> continue // zero-width
                else -> raw
            }
            out.append(if (ch.isWhitespace()) ' ' else ch)
        }
        return out.toString()
    }

    private fun compactForDisplay(input: String): String = normalizeCharacters(input)
        .filterNot { it == ' ' || it == '=' }

    /**
     * Finds `KX1.<payload>.<signature>` inside arbitrary pasted text. Whitespace (including line
     * breaks) is skipped inside the key, surrounding text before `KX1.` is ignored, and if words
     * follow the signature they are trimmed off by trying the plausible signature lengths.
     */
    private fun extractCandidates(input: String): List<String> {
        val cleaned = normalizeCharacters(input)
        val start = cleaned.indexOf("$PREFIX.", ignoreCase = true)
        if (start < 0) return emptyList()

        var i = start + PREFIX.length + 1
        val payload = StringBuilder()
        while (i < cleaned.length && cleaned[i] != '.') {
            val c = cleaned[i++]
            if (c == ' ' || c == '=') continue
            if (!isBase64Url(c)) return emptyList()
            payload.append(c)
        }
        if (i >= cleaned.length || cleaned[i] != '.') return emptyList()
        i++

        val signature = StringBuilder()
        while (i < cleaned.length && signature.length < MAX_SIG_CHARS) {
            val c = cleaned[i++]
            if (c == ' ' || c == '=') continue
            if (!isBase64Url(c)) break
            signature.append(c)
        }

        val payloadPart = payload.toString()
        val fullSignature = signature.toString()
        if (payloadPart.isEmpty() || fullSignature.isEmpty()) {
            return listOf("$PREFIX.$payloadPart.$fullSignature")
        }

        val lengths = ArrayList<Int>(PLAUSIBLE_SIG_LENGTHS.size + 1)
        if (fullSignature.length <= MAX_SIG_CHARS) lengths.add(fullSignature.length)
        for (length in PLAUSIBLE_SIG_LENGTHS) {
            if (length < fullSignature.length) lengths.add(length)
        }
        return lengths.distinct().map { length ->
            "$PREFIX.$payloadPart.${fullSignature.take(length)}"
        }
    }

    private fun isBase64Url(c: Char): Boolean =
        c in 'A'..'Z' || c in 'a'..'z' || c in '0'..'9' || c == '-' || c == '_'

    private fun decodeBase64Url(text: String): ByteArray? = try {
        Base64.getUrlDecoder().decode(text)
    } catch (_: IllegalArgumentException) {
        null
    }

    private fun publicKey(base64: String): PublicKey = KeyFactory.getInstance("EC")
        .generatePublic(X509EncodedKeySpec(Base64.getDecoder().decode(base64)))
}
