package com.aimbuddy.license

import android.content.Context
import android.content.SharedPreferences
import android.os.SystemClock
import android.provider.Settings
import java.io.File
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
 * Stores the activated plan, its remaining time and the one free 24-hour trial in the app's private
 * preferences. Keys are verified offline by [LicenseVerifier]; a key counts from the moment it is
 * first activated and re-entering the same key never restarts its time.
 *
 * Time is counted with the monotonic boot clock (`SystemClock.elapsedRealtime()`), so moving the
 * phone's wall clock forwards or backwards does not shorten or extend a license while the phone
 * stays on. Across a reboot the wall clock is used once to account for the time the phone was off;
 * time is never given back if that clock was moved backwards. The expiry and anchor are re-saved
 * periodically so a sudden reboot loses at most [REBASE_INTERVAL_MS] of that accounting.
 *
 * Used-key and trial records are also mirrored into a second preferences file ([RECORD_PREFS_NAME]),
 * so losing or corrupting the main file does not hand out a fresh trial or make a used key work
 * again. Clearing the app's data or root access still removes both stores: this remains an offline
 * gate, and stopping that would need a server-side check.
 */
class LicenseRepository internal constructor(
    private val prefs: SharedPreferences,
    private val clock: () -> Long,
    private val elapsedClock: () -> Long,
    private val bootId: () -> String,
    private val records: SharedPreferences? = null,
) {
    constructor(context: Context) : this(
        prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE),
        clock = System::currentTimeMillis,
        elapsedClock = { SystemClock.elapsedRealtime() },
        bootId = { readBootId(context) },
        records = context.applicationContext.getSharedPreferences(RECORD_PREFS_NAME, Context.MODE_PRIVATE),
    )

    private val lock = Any()

    fun status(): LicenseStatus = synchronized(lock) {
        val now = clock()
        val elapsedNow = elapsedClock()
        val bootNow = bootId()
        syncRecordsFromMirror()

        val trial = readTrial(now, elapsedNow, bootNow)
        if (trial != null) saveTrialIfDue(trial, elapsedNow)
        val paid = readPaid(now, elapsedNow, bootNow)
        if (paid != null) savePaidIfDue(paid, elapsedNow)

        val trialStarted = trial?.started ?: 0L
        val trialActive = trial != null && trial.remaining > 0L
        val trialUsed = trialStarted > 0L && !trialActive

        if (paid != null && (paid.plan.isLifetime || paid.remaining > 0L)) {
            val expiresAt = if (paid.plan.isLifetime) {
                Long.MAX_VALUE
            } else {
                addWall(now, paid.remaining)
            }
            LicenseStatus(
                active = true,
                plan = paid.plan,
                expiresAtMillis = expiresAt,
                trialUsed = trialUsed,
                fromTrial = false,
            )
        } else if (trialActive && trial != null) {
            LicenseStatus(
                active = true,
                plan = LicensePlan.TRIAL,
                expiresAtMillis = addWall(now, trial.remaining),
                trialUsed = false,
                fromTrial = true,
            )
        } else {
            LicenseStatus(
                active = false,
                plan = null,
                expiresAtMillis = 0L,
                trialUsed = trialStarted > 0L,
                fromTrial = false,
            )
        }
    }

    /** Starts the one free 24-hour trial. It cannot be restarted once it has run out. */
    fun startTrial(): ActivationResult = synchronized(lock) {
        val now = clock()
        val elapsedNow = elapsedClock()
        val bootNow = bootId()
        syncRecordsFromMirror()

        val trialStarted = prefs.getLong(KEY_TRIAL_STARTED, 0L)
        if (trialStarted > 0L) {
            val current = status()
            return@synchronized if (current.active && current.fromTrial) {
                ActivationResult.Success(current)
            } else {
                ActivationResult.Failure(LicenseError.TRIAL_USED)
            }
        }

        prefs.edit()
            .putLong(KEY_TRIAL_STARTED, now)
            .putLong(KEY_TRIAL_REMAINING, LicenseStatus.DAY_MILLIS)
            .putLong(KEY_TRIAL_ANCHOR_ELAPSED, elapsedNow)
            .putLong(KEY_TRIAL_ANCHOR_WALL, now)
            .putString(KEY_TRIAL_ANCHOR_BOOT, bootNow)
            .commit()
        records?.edit()?.putLong(KEY_TRIAL_STARTED, now)?.commit()
        ActivationResult.Success(status())
    }

    /** Checks and activates a product key, or extends an active license by the key's duration. */
    fun activateKey(input: String): ActivationResult = synchronized(lock) {
        val key = when (val check = LicenseVerifier.verify(input)) {
            is LicenseCheck.Invalid -> return@synchronized ActivationResult.Failure(check.error)
            is LicenseCheck.Valid -> check.key
        }

        val now = clock()
        val elapsedNow = elapsedClock()
        val bootNow = bootId()
        syncRecordsFromMirror()

        val fingerprint = sha256Hex(key.canonical).take(16)
        val usedBefore = maxOf(
            prefs.getLong(KEY_USED_PREFIX + fingerprint, 0L),
            records?.getLong(KEY_USED_PREFIX + fingerprint, 0L) ?: 0L,
        )
        if (usedBefore > 0L) {
            // A key can only be activated once. While its license is still active, re-entering it is a no-op.
            val current = status()
            return@synchronized if (current.active) {
                ActivationResult.Success(current)
            } else {
                ActivationResult.Failure(LicenseError.KEY_EXPIRED)
            }
        }

        val paid = readPaid(now, elapsedNow, bootNow)
        val currentRemaining = if (paid != null && (paid.plan.isLifetime || paid.remaining > 0L)) {
            paid.remaining
        } else {
            0L
        }
        val remaining = when {
            // A lifetime key upgrades any active plan and never runs out.
            key.plan.isLifetime -> EXPIRES_NEVER
            // Nothing outlasts lifetime, so a timed key added afterwards leaves it unchanged.
            currentRemaining == EXPIRES_NEVER -> EXPIRES_NEVER
            else -> addTimed(currentRemaining, key.plan.days.toLong() * LicenseStatus.DAY_MILLIS)
        }
        val plan = if (remaining == EXPIRES_NEVER) LicensePlan.LIFETIME else key.plan

        prefs.edit()
            .putLong(KEY_USED_PREFIX + fingerprint, now)
            .putString(KEY_PLAN, plan.name)
            .putLong(KEY_PAID_REMAINING, remaining)
            .putLong(KEY_PAID_ANCHOR_ELAPSED, elapsedNow)
            .putLong(KEY_PAID_ANCHOR_WALL, now)
            .putString(KEY_PAID_ANCHOR_BOOT, bootNow)
            .commit()
        records?.edit()?.putLong(KEY_USED_PREFIX + fingerprint, now)?.commit()
        ActivationResult.Success(status())
    }

    // ---------------------------------------------------------------------------------------
    // Monotonic accounting
    // ---------------------------------------------------------------------------------------

    private data class PaidState(
        val plan: LicensePlan,
        val remaining: Long,
        val anchorElapsed: Long,
        val anchorWall: Long,
        val anchorBoot: String,
    )

    private data class TrialState(
        val started: Long,
        val remaining: Long,
        val anchorElapsed: Long,
        val anchorWall: Long,
        val anchorBoot: String,
    )

    /**
     * Time left after the time since the anchor. On the same boot the monotonic clock is trusted
     * and wall-clock changes are ignored; after a reboot (or a monotonic clock that went backwards)
     * the wall-clock difference is used and is never allowed to be negative.
     */
    private fun consume(
        remainingAtAnchor: Long,
        anchorElapsed: Long,
        anchorWall: Long,
        anchorBoot: String,
        hasAnchor: Boolean,
        nowWall: Long,
        nowElapsed: Long,
        nowBoot: String,
    ): Long {
        if (!hasAnchor) return remainingAtAnchor.coerceAtLeast(0L)
        if (remainingAtAnchor <= 0L) return 0L
        val consumed = if (nowBoot == anchorBoot && nowElapsed >= anchorElapsed) {
            nowElapsed - anchorElapsed
        } else {
            (nowWall - anchorWall).coerceAtLeast(0L)
        }
        return if (consumed >= remainingAtAnchor) 0L else remainingAtAnchor - consumed
    }

    private fun readPaid(now: Long, elapsedNow: Long, bootNow: String): PaidState? {
        val planName = prefs.getString(KEY_PLAN, null) ?: return null
        val plan = LicensePlan.entries.firstOrNull { it.name == planName } ?: return null
        val hasAnchor = prefs.contains(KEY_PAID_ANCHOR_BOOT)
        val storedRemaining: Long
        var anchorElapsed = elapsedNow
        var anchorWall = now
        var anchorBoot = bootNow
        if (hasAnchor) {
            storedRemaining = prefs.getLong(KEY_PAID_REMAINING, 0L)
            anchorElapsed = prefs.getLong(KEY_PAID_ANCHOR_ELAPSED, 0L)
            anchorWall = prefs.getLong(KEY_PAID_ANCHOR_WALL, 0L)
            anchorBoot = prefs.getString(KEY_PAID_ANCHOR_BOOT, "") ?: ""
        } else {
            // Upgrade from the wall-clock-only format written by earlier KERNOX builds.
            storedRemaining = if (plan.isLifetime) {
                EXPIRES_NEVER
            } else {
                (prefs.getLong(LEGACY_KEY_EXPIRES_AT, 0L) - now).coerceAtLeast(0L)
            }
        }
        val remaining = if (plan.isLifetime) {
            EXPIRES_NEVER
        } else {
            consume(storedRemaining, anchorElapsed, anchorWall, anchorBoot, hasAnchor, now, elapsedNow, bootNow)
        }
        return PaidState(plan, remaining, elapsedNow, now, bootNow)
    }

    private fun readTrial(now: Long, elapsedNow: Long, bootNow: String): TrialState? {
        val started = prefs.getLong(KEY_TRIAL_STARTED, 0L)
        if (started <= 0L) return null
        val hasAnchor = prefs.contains(KEY_TRIAL_ANCHOR_BOOT)
        val storedRemaining: Long
        var anchorElapsed = elapsedNow
        var anchorWall = now
        var anchorBoot = bootNow
        if (hasAnchor) {
            storedRemaining = prefs.getLong(KEY_TRIAL_REMAINING, 0L)
            anchorElapsed = prefs.getLong(KEY_TRIAL_ANCHOR_ELAPSED, 0L)
            anchorWall = prefs.getLong(KEY_TRIAL_ANCHOR_WALL, 0L)
            anchorBoot = prefs.getString(KEY_TRIAL_ANCHOR_BOOT, "") ?: ""
        } else {
            // Upgrade from the wall-clock-only format written by earlier KERNOX builds.
            val remainingAtStart = if (started > Long.MAX_VALUE - LicenseStatus.DAY_MILLIS) {
                Long.MAX_VALUE
            } else {
                started + LicenseStatus.DAY_MILLIS
            }
            storedRemaining = (remainingAtStart - now).coerceAtLeast(0L)
        }
        val remaining = consume(storedRemaining, anchorElapsed, anchorWall, anchorBoot, hasAnchor, now, elapsedNow, bootNow)
        return TrialState(started, remaining, elapsedNow, now, bootNow)
    }

    private fun savePaidIfDue(state: PaidState, elapsedNow: Long) {
        val due = if (!prefs.contains(KEY_PAID_ANCHOR_BOOT)) {
            true
        } else {
            val oldRemaining = prefs.getLong(KEY_PAID_REMAINING, -1L)
            val oldElapsed = prefs.getLong(KEY_PAID_ANCHOR_ELAPSED, 0L)
            val oldBoot = prefs.getString(KEY_PAID_ANCHOR_BOOT, "") ?: ""
            oldBoot != state.anchorBoot ||
                elapsedNow < oldElapsed ||
                state.remaining <= 0L ||
                (state.remaining == EXPIRES_NEVER && oldRemaining != EXPIRES_NEVER) ||
                (oldRemaining > 0L && state.remaining < oldRemaining && elapsedNow - oldElapsed >= REBASE_INTERVAL_MS)
        }
        if (due) savePaid(state)
    }

    private fun savePaid(state: PaidState) {
        prefs.edit()
            .putString(KEY_PLAN, state.plan.name)
            .putLong(KEY_PAID_REMAINING, state.remaining)
            .putLong(KEY_PAID_ANCHOR_ELAPSED, state.anchorElapsed)
            .putLong(KEY_PAID_ANCHOR_WALL, state.anchorWall)
            .putString(KEY_PAID_ANCHOR_BOOT, state.anchorBoot)
            .apply()
    }

    private fun saveTrialIfDue(state: TrialState, elapsedNow: Long) {
        val due = if (!prefs.contains(KEY_TRIAL_ANCHOR_BOOT)) {
            true
        } else {
            val oldRemaining = prefs.getLong(KEY_TRIAL_REMAINING, -1L)
            val oldElapsed = prefs.getLong(KEY_TRIAL_ANCHOR_ELAPSED, 0L)
            val oldBoot = prefs.getString(KEY_TRIAL_ANCHOR_BOOT, "") ?: ""
            oldBoot != state.anchorBoot ||
                elapsedNow < oldElapsed ||
                state.remaining <= 0L ||
                (oldRemaining > 0L && state.remaining < oldRemaining && elapsedNow - oldElapsed >= REBASE_INTERVAL_MS)
        }
        if (due) saveTrial(state)
    }

    private fun saveTrial(state: TrialState) {
        prefs.edit()
            .putLong(KEY_TRIAL_STARTED, state.started)
            .putLong(KEY_TRIAL_REMAINING, state.remaining)
            .putLong(KEY_TRIAL_ANCHOR_ELAPSED, state.anchorElapsed)
            .putLong(KEY_TRIAL_ANCHOR_WALL, state.anchorWall)
            .putString(KEY_TRIAL_ANCHOR_BOOT, state.anchorBoot)
            .apply()
    }

    // ---------------------------------------------------------------------------------------
    // Mirrored used-key / trial record
    // ---------------------------------------------------------------------------------------

    /** Keeps the trial-start and used-key markers in both preference files, whichever one still has them. */
    private fun syncRecordsFromMirror() {
        val mirror = records ?: return
        val primaryEdit = prefs.edit()
        val mirrorEdit = mirror.edit()
        var primaryChanged = false
        var mirrorChanged = false

        val primaryStart = prefs.getLong(KEY_TRIAL_STARTED, 0L)
        val mirrorStart = mirror.getLong(KEY_TRIAL_STARTED, 0L)
        val earliestStart = when {
            primaryStart > 0L && mirrorStart > 0L -> minOf(primaryStart, mirrorStart)
            primaryStart > 0L -> primaryStart
            else -> mirrorStart
        }
        if (earliestStart > 0L) {
            if (primaryStart != earliestStart) {
                primaryEdit.putLong(KEY_TRIAL_STARTED, earliestStart)
                primaryChanged = true
            }
            if (mirrorStart != earliestStart) {
                mirrorEdit.putLong(KEY_TRIAL_STARTED, earliestStart)
                mirrorChanged = true
            }
        }

        for ((key, value) in prefs.all) {
            if (!key.startsWith(KEY_USED_PREFIX)) continue
            val timestamp = (value as? Long) ?: continue
            if (timestamp <= 0L) continue
            if (mirror.getLong(key, 0L) <= 0L) {
                mirrorEdit.putLong(key, timestamp)
                mirrorChanged = true
            }
        }
        for ((key, value) in mirror.all) {
            if (!key.startsWith(KEY_USED_PREFIX)) continue
            val timestamp = (value as? Long) ?: continue
            if (timestamp <= 0L) continue
            if (prefs.getLong(key, 0L) <= 0L) {
                primaryEdit.putLong(key, timestamp)
                primaryChanged = true
            }
        }

        if (primaryChanged) primaryEdit.commit()
        if (mirrorChanged) mirrorEdit.commit()
    }

    private fun sha256Hex(text: String): String = MessageDigest.getInstance("SHA-256")
        .digest(text.toByteArray(Charsets.US_ASCII))
        .joinToString("") { byte -> String.format(Locale.US, "%02x", byte.toInt() and 0xFF) }

    private fun addTimed(a: Long, b: Long): Long =
        if (a > MAX_TIMED_REMAINING - b) MAX_TIMED_REMAINING else a + b

    private fun addWall(now: Long, remaining: Long): Long =
        if (remaining > Long.MAX_VALUE - now) Long.MAX_VALUE else now + remaining

    companion object {
        const val PREFS_NAME = "kernox_license"

        /** Second private preferences file that mirrors used-key and trial-start markers. */
        const val RECORD_PREFS_NAME = "kernox_license_records"

        /** How often an active anchor is re-saved so a reboot only loses a small amount of accounting. */
        const val REBASE_INTERVAL_MS = 60_000L

        private const val KEY_PLAN = "plan"
        private const val KEY_PAID_REMAINING = "paid_remaining_ms"
        private const val KEY_PAID_ANCHOR_ELAPSED = "paid_anchor_elapsed"
        private const val KEY_PAID_ANCHOR_WALL = "paid_anchor_wall"
        private const val KEY_PAID_ANCHOR_BOOT = "paid_anchor_boot"

        /** Expiry field written by builds before monotonic accounting; read once to migrate. */
        private const val LEGACY_KEY_EXPIRES_AT = "expires_at"

        private const val KEY_TRIAL_STARTED = "trial_started_at"
        private const val KEY_TRIAL_REMAINING = "trial_remaining_ms"
        private const val KEY_TRIAL_ANCHOR_ELAPSED = "trial_anchor_elapsed"
        private const val KEY_TRIAL_ANCHOR_WALL = "trial_anchor_wall"
        private const val KEY_TRIAL_ANCHOR_BOOT = "trial_anchor_boot"
        private const val KEY_USED_PREFIX = "used_"

        /** Stored remaining time of a lifetime license. */
        private const val EXPIRES_NEVER = Long.MAX_VALUE

        /** Largest finite remaining time, kept one below the lifetime sentinel. */
        private const val MAX_TIMED_REMAINING = Long.MAX_VALUE - 1L

        /** Identifies the current boot so a reboot is noticed even when uptime passes the previous anchor. */
        private fun readBootId(context: Context): String {
            val fromProc = try {
                File("/proc/sys/kernel/random/boot_id").readText().trim()
            } catch (_: Exception) {
                ""
            }
            if (fromProc.isNotEmpty()) return fromProc
            val bootCount = try {
                Settings.Global.getInt(context.contentResolver, "boot_count", -1)
            } catch (_: Exception) {
                -1
            }
            return if (bootCount >= 0) "boot-count:$bootCount" else "unknown"
        }
    }
}
