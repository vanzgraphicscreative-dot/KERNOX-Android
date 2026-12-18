package com.aimbuddy.license

import android.content.Context
import android.content.SharedPreferences
import java.security.MessageDigest
import java.util.Locale

/** The activation state the app shows and gates on. */
data class LicenseStatus(
    val active: Boolean = false,
    val plan: LicensePlan? = null,
    val expiresAtMillis: Long = 0L,
    val trialUsed: Boolean = false,
    val fromTrial: Boolean = false,
) {
    /** True when a lifetime key is active: there is no expiry date. */
    val isLifetime: Boolean get() = active && plan?.isLifetime == true

    /** Whole or partial days left, rounded up, so the last partial day still counts as 1. */
    fun daysLeft(nowMillis: Long = System.currentTimeMillis()): Int {
        if (!active) return 0
        if (plan?.isLifetime == true) return Int.MAX_VALUE
        if (expiresAtMillis <= nowMillis) return 0
        val remaining = expiresAtMillis - nowMillis
        return ((remaining + DAY_MILLIS - 1) / DAY_MILLIS).toInt().coerceAtLeast(1)
    }

    companion object {
        const val DAY_MILLIS = 24L * 60L * 60L * 1000L
    }
}

sealed interface ActivationResult {
    data class Success(val status: LicenseStatus) : ActivationResult
    data class Failure(val error: LicenseError) : ActivationResult
}

/**
 * Stores the activated plan, its expiry and the one free 24-hour trial in the app's private
 * preferences. Keys are verified offline by [LicenseVerifier]; a key counts from the moment it is
 * first activated and re-entering the same key never restarts its time.
 *
 * This is an offline gate: somebody with root access to the phone (or who clears the app's data)
 * can remove the stored state. A server-side licence check would be needed to stop that.
 */
class LicenseRepository internal constructor(
    private val prefs: SharedPreferences,
    private val clock: () -> Long,
) {
    constructor(context: Context, clock: () -> Long = System::currentTimeMillis) : this(
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE),
        clock,
    )

    fun status(): LicenseStatus {
        val now = clock()
        val trialStarted = prefs.getLong(KEY_TRIAL_STARTED, 0L)
        val trialEnds = trialStarted + LicenseStatus.DAY_MILLIS
        val trialActive = trialStarted > 0L && now < trialEnds

        val expiresAt = prefs.getLong(KEY_EXPIRES_AT, 0L)
        val planName = prefs.getString(KEY_PLAN, null)
        val plan = LicensePlan.entries.firstOrNull { it.name == planName }
        if (plan != null && (expiresAt == EXPIRES_NEVER || expiresAt > now)) {
            return LicenseStatus(
                active = true,
                plan = plan,
                expiresAtMillis = expiresAt,
                trialUsed = trialStarted > 0L && !trialActive,
                fromTrial = false,
            )
        }
        if (trialActive) {
            return LicenseStatus(
                active = true,
                plan = LicensePlan.TRIAL,
                expiresAtMillis = trialEnds,
                trialUsed = false,
                fromTrial = true,
            )
        }
        return LicenseStatus(
            active = false,
            plan = null,
            expiresAtMillis = 0L,
            trialUsed = trialStarted > 0L,
            fromTrial = false,
        )
    }

    /** Starts the one free 24-hour trial. It cannot be restarted once it has run out. */
    fun startTrial(): ActivationResult {
        val now = clock()
        val trialStarted = prefs.getLong(KEY_TRIAL_STARTED, 0L)
        if (trialStarted > 0L) {
            val current = status()
            if (current.active && current.fromTrial) return ActivationResult.Success(current)
            return ActivationResult.Failure(LicenseError.TRIAL_USED)
        }
        prefs.edit().putLong(KEY_TRIAL_STARTED, now).apply()
        return ActivationResult.Success(status())
    }

    /** Checks and activates a product key, or extends an active license from its current expiry. */
    fun activateKey(input: String): ActivationResult {
        val check = LicenseVerifier.verify(input)
        val key = when (check) {
            is LicenseCheck.Invalid -> return ActivationResult.Failure(check.error)
            is LicenseCheck.Valid -> check.key
        }

        val now = clock()
        val fingerprint = sha256Hex(key.canonical).take(16)
        val usedBefore = prefs.getLong(KEY_USED_PREFIX + fingerprint, 0L)
        if (usedBefore > 0L) {
            // A key can only be activated once. While its license is still active, re-entering it is a no-op.
            val current = status()
            return if (current.active) ActivationResult.Success(current) else ActivationResult.Failure(LicenseError.KEY_EXPIRED)
        }

        val storedExpires = prefs.getLong(KEY_EXPIRES_AT, 0L)
        val expiresAt = when {
            // A lifetime key upgrades any active plan and never runs out.
            key.plan.isLifetime -> EXPIRES_NEVER
            // Nothing outlasts lifetime, so a timed key added afterwards leaves it unchanged.
            storedExpires == EXPIRES_NEVER -> EXPIRES_NEVER
            else -> maxOf(now, storedExpires) + key.plan.days.toLong() * LicenseStatus.DAY_MILLIS
        }
        val plan = if (expiresAt == EXPIRES_NEVER) LicensePlan.LIFETIME.name else key.plan.name
        prefs.edit()
            .putLong(KEY_USED_PREFIX + fingerprint, now)
            .putLong(KEY_EXPIRES_AT, expiresAt)
            .putString(KEY_PLAN, plan)
            .apply()
        return ActivationResult.Success(status())
    }

    private fun sha256Hex(text: String): String = MessageDigest.getInstance("SHA-256")
        .digest(text.toByteArray(Charsets.US_ASCII))
        .joinToString("") { byte -> String.format(Locale.US, "%02x", byte.toInt() and 0xFF) }

    companion object {
        const val PREFS_NAME = "kernox_license"
        private const val KEY_EXPIRES_AT = "expires_at"
        private const val KEY_PLAN = "plan"
        private const val KEY_TRIAL_STARTED = "trial_started_at"
        private const val KEY_USED_PREFIX = "used_"

        /** Stored expiry of a lifetime license. */
        private const val EXPIRES_NEVER = Long.MAX_VALUE
    }
}
