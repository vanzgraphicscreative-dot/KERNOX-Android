package com.aimbuddy.license

import com.aimbuddy.InMemoryPreferences
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LicenseTest {

    // Generated with: node tools/kernox-keygen.mjs key --plan trial|week|year
    private val trialKey = "KX1.AVRrJIMxZgZ2.MEUCIQDLPMB6QFYzYztPGKUvujwaKP7JKnXft1wVCoGfx2vsAgIgEWWwIqjDd4fyxJ7wBVh6kNlCTnFQ60gYlOEnGGnoxGo"
    private val weekKey = "KX1.AVdrJIMxYP8e.MEUCIEc-E_Cu6Bp2TiGOmhxJ_jZ68rWXFCBva8ZEUwyapCH1AiEAl1mkA0OGMTL51gReCtB4evouMs33jHwQ9xe0VpcumoQ"
    private val yearKey = "KX1.AVlrJIMx01OT.MEYCIQDzLwOa9z4SdGBLaSUu9P9oCLWyhszCiWrCgDJdOlEiKgIhAO-ut5VKY65r1vZSn93bM6jvYkQoLs9lmC5t8F-T1T6a"
    private val lifetimeKey = "KX1.AUxrJIz1XcOK.MEUCIB8cnctkQ9wV4jMMNkc9Bht_j56CYTk65BNmAMeJhdflAiEAnmMYN8eTXSNSV9W5lOP_2l1m5Y2thlodth8RjLcDhMc"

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
        val prefs = InMemoryPreferences()
        var now = 1_800_000_000_000L
        val repository = LicenseRepository(prefs) { now }

        val activated = repository.activateKey(lifetimeKey) as ActivationResult.Success
        assertTrue(activated.status.active)
        assertTrue(activated.status.isLifetime)
        assertEquals(LicensePlan.LIFETIME, activated.status.plan)
        assertEquals(Long.MAX_VALUE, activated.status.expiresAtMillis)
        assertEquals(Int.MAX_VALUE, activated.status.daysLeft(now))

        // A hundred years later it is still active.
        now += 100L * 365L * LicenseStatus.DAY_MILLIS
        val later = repository.status()
        assertTrue(later.active)
        assertTrue(later.isLifetime)
        assertEquals(Int.MAX_VALUE, later.daysLeft(now))
    }

    @Test
    fun lifetimeKeyUpgradesTimedPlanAndIsNotDowngraded() {
        val prefs = InMemoryPreferences()
        var now = 1_800_000_000_000L
        val repository = LicenseRepository(prefs) { now }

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
    fun trialStartsOnceAndExpiresAfterOneDay() {
        val prefs = InMemoryPreferences()
        var now = 1_800_000_000_000L
        val repository = LicenseRepository(prefs) { now }

        assertFalse(repository.status().active)
        assertFalse(repository.status().trialUsed)

        val started = repository.startTrial() as ActivationResult.Success
        assertTrue(started.status.active)
        assertEquals(LicensePlan.TRIAL, started.status.plan)
        assertEquals(now + LicenseStatus.DAY_MILLIS, started.status.expiresAtMillis)
        assertEquals(1, started.status.daysLeft(now))

        now += 23 * 60 * 60 * 1000L
        assertTrue(repository.status().active)
        assertEquals(1, repository.status().daysLeft(now))

        now += 2 * 60 * 60 * 1000L
        val expired = repository.status()
        assertFalse(expired.active)
        assertTrue(expired.trialUsed)
        assertEquals(LicenseError.TRIAL_USED, (repository.startTrial() as ActivationResult.Failure).error)
    }

    @Test
    fun weekKeyRunsForSevenDaysFromActivation() {
        val prefs = InMemoryPreferences()
        var now = 1_800_000_000_000L
        val repository = LicenseRepository(prefs) { now }

        val activated = repository.activateKey(weekKey) as ActivationResult.Success
        assertTrue(activated.status.active)
        assertEquals(LicensePlan.WEEK, activated.status.plan)
        assertEquals(now + 7 * LicenseStatus.DAY_MILLIS, activated.status.expiresAtMillis)
        assertEquals(7, activated.status.daysLeft(now))

        now += 6 * LicenseStatus.DAY_MILLIS
        assertEquals(1, repository.status().daysLeft(now))

        now += 2 * LicenseStatus.DAY_MILLIS
        assertFalse(repository.status().active)
    }

    @Test
    fun yearKeyRunsFor365Days() {
        val prefs = InMemoryPreferences()
        val now = 1_800_000_000_000L
        val repository = LicenseRepository(prefs) { now }

        val activated = repository.activateKey(yearKey) as ActivationResult.Success
        assertEquals(LicensePlan.YEAR, activated.status.plan)
        assertEquals(365, activated.status.daysLeft(now))
        assertEquals(now + 365 * LicenseStatus.DAY_MILLIS, activated.status.expiresAtMillis)
    }

    @Test
    fun reenteringAKeyNeverExtendsOrRestartsIt() {
        val prefs = InMemoryPreferences()
        var now = 1_800_000_000_000L
        val repository = LicenseRepository(prefs) { now }

        val first = repository.activateKey(weekKey) as ActivationResult.Success
        now += 3 * LicenseStatus.DAY_MILLIS
        val again = repository.activateKey(weekKey) as ActivationResult.Success
        assertEquals(first.status.expiresAtMillis, again.status.expiresAtMillis)

        now += 5 * LicenseStatus.DAY_MILLIS
        assertFalse(repository.status().active)
        assertEquals(LicenseError.KEY_EXPIRED, (repository.activateKey(weekKey) as ActivationResult.Failure).error)
    }

    @Test
    fun newKeyExtendsFromCurrentExpiry() {
        val prefs = InMemoryPreferences()
        var now = 1_800_000_000_000L
        val repository = LicenseRepository(prefs) { now }

        repository.activateKey(weekKey)
        val afterWeek = now + 7 * LicenseStatus.DAY_MILLIS
        now += LicenseStatus.DAY_MILLIS
        val extended = repository.activateKey(yearKey) as ActivationResult.Success
        assertEquals(afterWeek + 365 * LicenseStatus.DAY_MILLIS, extended.status.expiresAtMillis)
    }

    @Test
    fun rejectsShortOrUnknownKey() {
        val prefs = InMemoryPreferences()
        val repository = LicenseRepository(prefs) { 1_800_000_000_000L }
        assertEquals(LicenseError.MALFORMED, (repository.activateKey("KX1.aaaaaaaa.bbbbbbbb") as ActivationResult.Failure).error)
    }
}
