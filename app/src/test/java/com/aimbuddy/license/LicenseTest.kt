package com.aimbuddy.license

import com.aimbuddy.InMemoryPreferences
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LicenseTest {

    // Generated with: node tools/kernox-keygen.mjs key --plan trial|week|year|lifetime
    private val trialKey = "KX1.AVRrJIMxZgZ2.MEUCIQDLPMB6QFYzYztPGKUvujwaKP7JKnXft1wVCoGfx2vsAgIgEWWwIqjDd4fyxJ7wBVh6kNlCTnFQ60gYlOEnGGnoxGo"
    private val weekKey = "KX1.AVdrJIMxYP8e.MEUCIEc-E_Cu6Bp2TiGOmhxJ_jZ68rWXFCBva8ZEUwyapCH1AiEAl1mkA0OGMTL51gReCtB4evouMs33jHwQ9xe0VpcumoQ"
    private val yearKey = "KX1.AVlrJIMx01OT.MEYCIQDzLwOa9z4SdGBLaSUu9P9oCLWyhszCiWrCgDJdOlEiKgIhAO-ut5VKY65r1vZSn93bM6jvYkQoLs9lmC5t8F-T1T6a"
    private val lifetimeKey = "KX1.AUxrJIz1XcOK.MEUCIB8cnctkQ9wV4jMMNkc9Bht_j56CYTk65BNmAMeJhdflAiEAnmMYN8eTXSNSV9W5lOP_2l1m5Y2thlodth8RjLcDhMc"

    /** Wall clock, monotonic boot clock and boot id that a test can move independently. */
    private class FakeTime {
        var wall = 1_800_000_000_000L
        var elapsed = 5_000L
        var boot = "boot-1"

        fun advance(millis: Long) {
            wall += millis
            elapsed += millis
        }

        fun repository(prefs: InMemoryPreferences, records: InMemoryPreferences? = null) = LicenseRepository(
            prefs = prefs,
            clock = { wall },
            elapsedClock = { elapsed },
            bootId = { boot },
            records = records,
        )
    }

    @Test
    fun verifiesEachPlan() {
        val trial = LicenseVerifier.verify(trialKey) as LicenseCheck.Valid
        assertEquals(LicensePlan.TRIAL, trial.key.plan)
        assertEquals(1, trial.key.plan.days)

        val week = LicenseVerifier.verify(weekKey) as LicenseCheck.Valid
        assertEquals(LicensePlan.WEEK, week.key.plan)
        assertEquals(7, week.key.plan.days)

        val year = LicenseVerifier.verify(yearKey) as LicenseCheck.Valid
        assertEquals(LicensePlan.YEAR, year.key.plan)
        assertEquals(365, year.key.plan.days)

        val lifetime = LicenseVerifier.verify(lifetimeKey) as LicenseCheck.Valid
        assertEquals(LicensePlan.LIFETIME, lifetime.key.plan)
        assertTrue(lifetime.key.plan.isLifetime)
    }

    @Test
    fun lifetimeKeyNeverExpires() {
        val time = FakeTime()
        val repository = time.repository(InMemoryPreferences())

        val activated = repository.activateKey(lifetimeKey) as ActivationResult.Success
        assertTrue(activated.status.active)
        assertTrue(activated.status.isLifetime)
        assertEquals(LicensePlan.LIFETIME, activated.status.plan)
        assertEquals(Long.MAX_VALUE, activated.status.expiresAtMillis)
        assertEquals(Int.MAX_VALUE, activated.status.daysLeft(time.wall))

        // A hundred years later it is still active.
        time.advance(100L * 365L * LicenseStatus.DAY_MILLIS)
        val later = repository.status()
        assertTrue(later.active)
        assertTrue(later.isLifetime)
        assertEquals(Int.MAX_VALUE, later.daysLeft(time.wall))
    }

    @Test
    fun lifetimeKeyUpgradesTimedPlanAndIsNotDowngraded() {
        val time = FakeTime()
        val repository = time.repository(InMemoryPreferences())

        repository.activateKey(weekKey)
        val upgraded = repository.activateKey(lifetimeKey) as ActivationResult.Success
        assertTrue(upgraded.status.isLifetime)
        assertEquals(Long.MAX_VALUE, upgraded.status.expiresAtMillis)

        // Adding a timed key afterwards leaves the lifetime license in place.
        val afterYear = repository.activateKey(yearKey) as ActivationResult.Success
        assertTrue(afterYear.status.isLifetime)
        assertEquals(LicensePlan.LIFETIME, afterYear.status.plan)
        assertEquals(Long.MAX_VALUE, afterYear.status.expiresAtMillis)
    }

    @Test
    fun acceptsWhitespaceLineBreaksAndLowercasePrefix() {
        val broken = "  kx1.${weekKey.split('.')[1]}\n.${weekKey.split('.')[2]}  "
        val check = LicenseVerifier.verify(broken)
        assertTrue(check is LicenseCheck.Valid)
        assertEquals(LicensePlan.WEEK, (check as LicenseCheck.Valid).key.plan)
    }

    @Test
    fun rejectsMalformedKeys() {
        assertEquals(LicenseError.EMPTY, (LicenseVerifier.verify("   ") as LicenseCheck.Invalid).error)
        assertEquals(LicenseError.MALFORMED, (LicenseVerifier.verify("hello") as LicenseCheck.Invalid).error)
        assertEquals(LicenseError.MALFORMED, (LicenseVerifier.verify("KX1.abc") as LicenseCheck.Invalid).error)
        assertEquals(LicenseError.MALFORMED, (LicenseVerifier.verify("KX2.${weekKey.split('.')[1]}.${weekKey.split('.')[2]}") as LicenseCheck.Invalid).error)
    }

    @Test
    fun rejectsTamperedSignature() {
        val parts = yearKey.split('.')
        val tampered = "KX1.${parts[1]}.${parts[2].dropLast(1)}A"
        val check = LicenseVerifier.verify(tampered)
        assertTrue(check is LicenseCheck.Invalid)
        assertEquals(LicenseError.BAD_SIGNATURE, (check as LicenseCheck.Invalid).error)
    }

    @Test
    fun verifiesKeyPastedWithHeaderWrappedLinesAndLookalikes() {
        val parts = weekKey.split('.')
        // Typographic dashes and a fullwidth underscore, as chat apps or phone keyboards may produce.
        val typographic = parts[2].replace('-', '\u2013').replace('_', '\uFF3F')
        val pasted = "# KERNOX 1 Week (7 days) - generated 2026-12-18\r\n" +
            "KX1.${parts[1]}\u00A0.\r\n$typographic\r\n"
        val check = LicenseVerifier.verify(pasted)
        assertTrue(check is LicenseCheck.Valid)
        assertEquals(LicensePlan.WEEK, (check as LicenseCheck.Valid).key.plan)
        assertEquals(weekKey, check.key.canonical)
    }

    @Test
    fun verifiesKeyWithTrailingProse() {
        val check = LicenseVerifier.verify("$weekKey\nThis is my key, keep it safe")
        assertTrue(check is LicenseCheck.Valid)
        assertEquals(weekKey, (check as LicenseCheck.Valid).key.canonical)
    }

    @Test
    fun truncatedKeyIsReportedAsIncomplete() {
        val check = LicenseVerifier.verify(weekKey.dropLast(10))
        assertTrue(check is LicenseCheck.Invalid)
        assertEquals(LicenseError.INCOMPLETE, (check as LicenseCheck.Invalid).error)
    }

    @Test
    fun cleanInputExtractsKeyFromClipboardText() {
        assertEquals(weekKey, LicenseVerifier.cleanInput("  # KERNOX note\n${weekKey}\n"))
        assertEquals(weekKey, LicenseVerifier.cleanInput("$weekKey thanks"))
    }

    @Test
    fun trialStartsOnceAndExpiresAfterOneDay() {
        val time = FakeTime()
        val repository = time.repository(InMemoryPreferences())

        assertFalse(repository.status().active)
        assertFalse(repository.status().trialUsed)

        val started = repository.startTrial() as ActivationResult.Success
        assertTrue(started.status.active)
        assertEquals(LicensePlan.TRIAL, started.status.plan)
        assertEquals(time.wall + LicenseStatus.DAY_MILLIS, started.status.expiresAtMillis)
        assertEquals(1, started.status.daysLeft(time.wall))

        time.advance(23 * 60 * 60 * 1000L)
        assertTrue(repository.status().active)
        assertEquals(1, repository.status().daysLeft(time.wall))

        time.advance(2 * 60 * 60 * 1000L)
        val expired = repository.status()
        assertFalse(expired.active)
        assertTrue(expired.trialUsed)
        assertEquals(LicenseError.TRIAL_USED, (repository.startTrial() as ActivationResult.Failure).error)
    }

    @Test
    fun weekKeyRunsForSevenDaysFromActivation() {
        val time = FakeTime()
        val repository = time.repository(InMemoryPreferences())

        val activated = repository.activateKey(weekKey) as ActivationResult.Success
        assertTrue(activated.status.active)
        assertEquals(LicensePlan.WEEK, activated.status.plan)
        assertEquals(time.wall + 7 * LicenseStatus.DAY_MILLIS, activated.status.expiresAtMillis)
        assertEquals(7, activated.status.daysLeft(time.wall))

        time.advance(6 * LicenseStatus.DAY_MILLIS)
        assertEquals(1, repository.status().daysLeft(time.wall))

        time.advance(2 * LicenseStatus.DAY_MILLIS)
        assertFalse(repository.status().active)
    }

    @Test
    fun yearKeyRunsFor365Days() {
        val time = FakeTime()
        val repository = time.repository(InMemoryPreferences())

        val activated = repository.activateKey(yearKey) as ActivationResult.Success
        assertEquals(LicensePlan.YEAR, activated.status.plan)
        assertEquals(365, activated.status.daysLeft(time.wall))
        assertEquals(time.wall + 365 * LicenseStatus.DAY_MILLIS, activated.status.expiresAtMillis)
    }

    @Test
    fun reenteringAKeyNeverExtendsOrRestartsIt() {
        val time = FakeTime()
        val repository = time.repository(InMemoryPreferences())

        val first = repository.activateKey(weekKey) as ActivationResult.Success
        time.advance(3 * LicenseStatus.DAY_MILLIS)
        val again = repository.activateKey(weekKey) as ActivationResult.Success
        assertEquals(first.status.expiresAtMillis, again.status.expiresAtMillis)

        time.advance(5 * LicenseStatus.DAY_MILLIS)
        assertFalse(repository.status().active)
        assertEquals(LicenseError.KEY_EXPIRED, (repository.activateKey(weekKey) as ActivationResult.Failure).error)
    }

    @Test
    fun newKeyExtendsFromCurrentExpiry() {
        val time = FakeTime()
        val repository = time.repository(InMemoryPreferences())

        repository.activateKey(weekKey)
        val afterWeek = time.wall + 7 * LicenseStatus.DAY_MILLIS
        time.advance(LicenseStatus.DAY_MILLIS)
        val extended = repository.activateKey(yearKey) as ActivationResult.Success
        assertEquals(afterWeek + 365 * LicenseStatus.DAY_MILLIS, extended.status.expiresAtMillis)
    }

    @Test
    fun rejectsShortOrUnknownKey() {
        val time = FakeTime()
        val repository = time.repository(InMemoryPreferences())
        assertEquals(LicenseError.MALFORMED, (repository.activateKey("KX1.aaaaaaaa.bbbbbbbb") as ActivationResult.Failure).error)
    }

    // ---------------------------------------------------------------------------------------
    // Monotonic clock and reboot behaviour
    // ---------------------------------------------------------------------------------------

    @Test
    fun clockRollbackDoesNotExtendTimedKey() {
        val time = FakeTime()
        val repository = time.repository(InMemoryPreferences())
        repository.activateKey(weekKey)

        // The user moves the wall clock back 3 days, but 3 real days have passed.
        time.advance(3 * LicenseStatus.DAY_MILLIS)
        time.wall -= 6 * LicenseStatus.DAY_MILLIS
        val rolledBack = repository.status()
        assertTrue(rolledBack.active)
        assertEquals(4, rolledBack.daysLeft(time.wall))
        assertEquals(time.wall + 4 * LicenseStatus.DAY_MILLIS, rolledBack.expiresAtMillis)

        // The remaining 4 real days still run out, and moving the clock further back does not help.
        time.elapsed += 4 * LicenseStatus.DAY_MILLIS
        time.wall -= 30 * LicenseStatus.DAY_MILLIS
        assertFalse(repository.status().active)
        assertEquals(LicenseError.KEY_EXPIRED, (repository.activateKey(weekKey) as ActivationResult.Failure).error)
    }

    @Test
    fun clockForwardDoesNotExpireTimedKeyEarly() {
        val time = FakeTime()
        val repository = time.repository(InMemoryPreferences())
        repository.activateKey(weekKey)

        // The wall clock jumps 30 days ahead, but only one real hour has passed.
        time.wall += 30 * LicenseStatus.DAY_MILLIS
        time.elapsed += 60 * 60 * 1000L
        val status = repository.status()
        assertTrue(status.active)
        assertEquals(7 * LicenseStatus.DAY_MILLIS - 60 * 60 * 1000L, status.expiresAtMillis - time.wall)

        // Six real days later the key is still active; one more real day ends it.
        time.elapsed += 6 * LicenseStatus.DAY_MILLIS
        assertTrue(repository.status().active)
        time.elapsed += LicenseStatus.DAY_MILLIS
        assertFalse(repository.status().active)
    }

    @Test
    fun rebootCountsTimeWithWallClock() {
        val time = FakeTime()
        val repository = time.repository(InMemoryPreferences())
        repository.activateKey(weekKey)

        // Two days pass, then the phone reboots: the monotonic clock restarts and the boot id changes.
        time.advance(2 * LicenseStatus.DAY_MILLIS)
        time.boot = "boot-2"
        time.elapsed = 60_000L
        val afterBoot = repository.status()
        assertTrue(afterBoot.active)
        assertEquals(5 * LicenseStatus.DAY_MILLIS, afterBoot.expiresAtMillis - time.wall)
        assertEquals(5, afterBoot.daysLeft(time.wall))

        // A later wall-clock change on the new boot is ignored again.
        time.wall -= 5 * LicenseStatus.DAY_MILLIS
        time.elapsed += 3 * LicenseStatus.DAY_MILLIS
        assertEquals(2 * LicenseStatus.DAY_MILLIS, repository.status().expiresAtMillis - time.wall)
    }

    @Test
    fun rebootWithRolledBackClockNeverGrantsExtraTime() {
        val time = FakeTime()
        val repository = time.repository(InMemoryPreferences())
        repository.activateKey(weekKey)

        // The phone was off while the clock was moved back before booting again.
        time.wall -= 2 * LicenseStatus.DAY_MILLIS
        time.boot = "boot-2"
        time.elapsed = 1_000L
        val afterBoot = repository.status()
        assertTrue(afterBoot.active)
        // It never gets more than the 7 days it had before the reboot.
        assertEquals(7 * LicenseStatus.DAY_MILLIS, afterBoot.expiresAtMillis - time.wall)

        // Time then passes normally on the new boot.
        time.elapsed += 7 * LicenseStatus.DAY_MILLIS
        assertFalse(repository.status().active)
    }

    @Test
    fun trialClockRollbackDoesNotExtendTrial() {
        val time = FakeTime()
        val repository = time.repository(InMemoryPreferences())
        repository.startTrial()

        // Move the clock back half a day while half a real day passes: half a day is left.
        time.advance(12 * 60 * 60 * 1000L)
        time.wall -= LicenseStatus.DAY_MILLIS
        val half = repository.status()
        assertTrue(half.active)
        assertTrue(half.fromTrial)
        assertEquals(12 * 60 * 60 * 1000L, half.expiresAtMillis - time.wall)

        // Another half day of real time ends the trial even though the wall clock is a day behind.
        time.elapsed += 12 * 60 * 60 * 1000L
        val expired = repository.status()
        assertFalse(expired.active)
        assertTrue(expired.trialUsed)
        assertEquals(LicenseError.TRIAL_USED, (repository.startTrial() as ActivationResult.Failure).error)
    }

    // ---------------------------------------------------------------------------------------
    // Mirrored used-key / trial record and migration
    // ---------------------------------------------------------------------------------------

    @Test
    fun mirroredRecordKeepsTrialUsedAndKeySpentWhenMainPrefsAreLost() {
        val time = FakeTime()
        val prefs = InMemoryPreferences()
        val record = InMemoryPreferences()
        val repository = time.repository(prefs, record)
        repository.startTrial()
        repository.activateKey(weekKey)

        time.advance(8 * LicenseStatus.DAY_MILLIS)
        // Simulate the main license file being lost or corrupted while the record file survives.
        prefs.edit().clear().commit()

        val recovered = time.repository(prefs, record)
        val status = recovered.status()
        assertFalse(status.active)
        assertTrue(status.trialUsed)
        assertEquals(LicenseError.TRIAL_USED, (recovered.startTrial() as ActivationResult.Failure).error)
        assertEquals(LicenseError.KEY_EXPIRED, (recovered.activateKey(weekKey) as ActivationResult.Failure).error)
    }

    @Test
    fun recordsFromOlderInstallAreCopiedIntoMirror() {
        val time = FakeTime()
        val prefs = InMemoryPreferences()
        val record = InMemoryPreferences()
        val oldInstall = time.repository(prefs)
        oldInstall.startTrial()
        oldInstall.activateKey(weekKey)
        time.advance(8 * LicenseStatus.DAY_MILLIS)

        // First run after updating: the record file is empty and gets filled from the main file.
        val updated = time.repository(prefs, record)
        assertFalse(updated.status().active)
        assertTrue(record.getLong("trial_started_at", 0L) > 0L)
        assertTrue(record.all.keys.any { it.startsWith("used_") })

        // The mirror now protects the records if the main file is later lost.
        prefs.edit().clear().commit()
        val recovered = time.repository(prefs, record)
        assertTrue(recovered.status().trialUsed)
        assertEquals(LicenseError.KEY_EXPIRED, (recovered.activateKey(weekKey) as ActivationResult.Failure).error)
    }

    @Test
    fun legacyWallClockStateUpgradesToMonotonicAccounting() {
        val time = FakeTime()
        val prefs = InMemoryPreferences()
        prefs.edit()
            .putString("plan", LicensePlan.WEEK.name)
            .putLong("expires_at", time.wall + 3 * LicenseStatus.DAY_MILLIS)
            .putLong("trial_started_at", time.wall - 2 * LicenseStatus.DAY_MILLIS)
            .commit()

        val repository = time.repository(prefs)
        val migrated = repository.status()
        assertTrue(migrated.active)
        assertEquals(LicensePlan.WEEK, migrated.plan)
        assertEquals(3, migrated.daysLeft(time.wall))
        assertTrue(migrated.trialUsed)

        // Once migrated, wall-clock changes no longer move the expiry.
        time.wall -= 5 * LicenseStatus.DAY_MILLIS
        time.elapsed += 3 * LicenseStatus.DAY_MILLIS
        assertFalse(repository.status().active)
    }
}
