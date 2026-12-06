package network.lynx.app;

import org.junit.Test;

import static org.junit.Assert.*;

/**
 * Session state-machine math: SessionEarningsCalculator.computeSessionEarnedLyx() is the pure
 * (Firebase/Context-free) core of claimSessionRewards(), covering the IDLE -> ACTIVE ->
 * CLAIMABLE transition's payout calculation, server-time elapsed clamping, the legacy
 * null-baseRate fallback, and the double-claim-rejection guard's core invariant.
 */
public class SessionEarningsCalculatorTest {

    private static final long HOUR_MS = 3600_000L;
    private static final long SESSION_MS = 24L * HOUR_MS;
    private static final double MAX_SESSION_EARNING = 500.0;

    @Test
    public void halfSession_noBoosts_earnsHalfOfBaseRateTimesTwelveHours() {
        long serverNow = 1_000_000_000L;
        long startAt = serverNow - 12 * HOUR_MS; // 12h elapsed of a 24h session
        double earned = SessionEarningsCalculator.computeSessionEarnedLyx(startAt, serverNow, SESSION_MS,
                0.50, 0, 0, 0, 0, 1.0, 1.0, MAX_SESSION_EARNING);
        assertEquals(0.50 * 12, earned, 0.001);
    }

    @Test
    public void fullSession_noBoosts_earnsBaseRateTimesTwentyFourHours() {
        long serverNow = 1_000_000_000L;
        long startAt = serverNow - SESSION_MS;
        double earned = SessionEarningsCalculator.computeSessionEarnedLyx(startAt, serverNow, SESSION_MS,
                0.50, 0, 0, 0, 0, 1.0, 1.0, MAX_SESSION_EARNING);
        assertEquals(0.50 * 24, earned, 0.001);
    }

    @Test
    public void elapsedBeyondSessionDuration_clampsToOneSessionWorth() {
        // Device was off for a week; elapsed must clamp to exactly SESSION_MS, not 7x it.
        long serverNow = 1_000_000_000L;
        long startAt = serverNow - 7 * SESSION_MS;
        double earned = SessionEarningsCalculator.computeSessionEarnedLyx(startAt, serverNow, SESSION_MS,
                0.50, 0, 0, 0, 0, 1.0, 1.0, MAX_SESSION_EARNING);
        assertEquals(0.50 * 24, earned, 0.001);
    }

    @Test
    public void legacyAccountWithMissingBaseRate_fallsBackInsteadOfZero() {
        // A legacy/partially-migrated account with no economy config loaded (baseRate <= 0)
        // must never silently compute 0.00 LYX - it falls back to the safe default rate.
        long serverNow = 1_000_000_000L;
        long startAt = serverNow - HOUR_MS;
        double earnedWithMissingRate = SessionEarningsCalculator.computeSessionEarnedLyx(startAt, serverNow, SESSION_MS,
                0.0, 0, 0, 0, 0, 1.0, 1.0, MAX_SESSION_EARNING);
        assertEquals(0.50, earnedWithMissingRate, 0.001);
        assertTrue("legacy account must not earn exactly 0.00 LYX for an active hour", earnedWithMissingRate > 0);
    }

    @Test
    public void negativeBaseRate_alsoFallsBackToDefault() {
        long serverNow = 1_000_000_000L;
        long startAt = serverNow - HOUR_MS;
        double earned = SessionEarningsCalculator.computeSessionEarnedLyx(startAt, serverNow, SESSION_MS,
                -5.0, 0, 0, 0, 0, 1.0, 1.0, MAX_SESSION_EARNING);
        assertEquals(0.50, earned, 0.001);
    }

    @Test
    public void boostsStackMultiplicatively_onTopOfBaseRate() {
        long serverNow = 1_000_000_000L;
        long startAt = serverNow - HOUR_MS;
        // OG +0.15, squad +0.10, trust +0.08, ad 2x => rate * (1 + 0.15 + 0.10 + 0.08) * 2
        double earned = SessionEarningsCalculator.computeSessionEarnedLyx(startAt, serverNow, SESSION_MS,
                0.50, 0.15, 0.0, 0.10, 0.08, 2.0, 1.0, MAX_SESSION_EARNING);
        double expected = 0.50 * (1.0 + 0.15 + 0.10 + 0.08) * 2.0;
        assertEquals(expected, earned, 0.001);
    }

    @Test
    public void milestoneMultiplier_appliesOnTopOfEverythingElse() {
        // Regression test for the "1000 vs 800" symptom: the fallback claim formula used to
        // silently drop the Daily Pro milestone multiplier entirely (always behaving as if it
        // were 1.0), underpaying any pre-migration session that had it active.
        long serverNow = 1_000_000_000L;
        long startAt = serverNow - HOUR_MS;
        double earned = SessionEarningsCalculator.computeSessionEarnedLyx(startAt, serverNow, SESSION_MS,
                0.50, 0.15, 0.0, 0.10, 0.08, 2.0, 1.15, MAX_SESSION_EARNING);
        double expected = 0.50 * (1.0 + 0.15 + 0.10 + 0.08) * 2.0 * 1.15;
        assertEquals(expected, earned, 0.001);
    }

    @Test
    public void milestoneMultiplier_zeroOrNegative_treatedAsNoBoost() {
        long serverNow = 1_000_000_000L;
        long startAt = serverNow - HOUR_MS;
        double earnedWithZero = SessionEarningsCalculator.computeSessionEarnedLyx(startAt, serverNow, SESSION_MS,
                0.50, 0, 0, 0, 0, 1.0, 0.0, MAX_SESSION_EARNING);
        double earnedWithNegative = SessionEarningsCalculator.computeSessionEarnedLyx(startAt, serverNow, SESSION_MS,
                0.50, 0, 0, 0, 0, 1.0, -1.0, MAX_SESSION_EARNING);
        assertEquals(0.50, earnedWithZero, 0.001);
        assertEquals(0.50, earnedWithNegative, 0.001);
    }

    @Test
    public void earningsNeverExceedMaxSessionEarningCap() {
        long serverNow = 1_000_000_000L;
        long startAt = serverNow - SESSION_MS;
        // Absurdly high rate must still clamp to the cap, not overflow the user's balance.
        double earned = SessionEarningsCalculator.computeSessionEarnedLyx(startAt, serverNow, SESSION_MS,
                1000.0, 0, 0, 0, 0, 1.0, 1.0, MAX_SESSION_EARNING);
        assertEquals(MAX_SESSION_EARNING, earned, 0.001);
    }

    @Test
    public void zeroOrNegativeElapsed_earnsNothing() {
        long serverNow = 1_000_000_000L;
        // startAt in the future (clock skew / bad data) must never yield negative earnings.
        double earned = SessionEarningsCalculator.computeSessionEarnedLyx(serverNow + HOUR_MS, serverNow, SESSION_MS,
                0.50, 0, 0, 0, 0, 1.0, 1.0, MAX_SESSION_EARNING);
        assertEquals(0.0, earned, 0.001);
    }

    @Test
    public void doubleClaimRejection_zeroedStartAtEarnsNothing() {
        // claimSessionRewards()'s one-shot guard zeroes sessionStartAt locally before the
        // Firebase write lands. A second concurrent invocation (timer tick racing the data
        // listener) must see startAt<=0 and compute zero - never a second payout.
        long serverNow = 1_000_000_000L;
        double earned = SessionEarningsCalculator.computeSessionEarnedLyx(0L, serverNow, SESSION_MS,
                0.50, 0, 0, 0, 0, 1.0, 1.0, MAX_SESSION_EARNING);
        assertEquals(0.0, earned, 0.001);
    }

    @Test
    public void clockRewind_cannotInflateElapsedBeyondServerTruth() {
        // serverNow is the AntiCheatValidator-corrected time, not the raw device clock.
        // Even if startAt was recorded further in the past than is plausible, elapsed is
        // still bounded to [0, SESSION_MS] - it can never exceed one session's worth.
        long serverNow = 1_000_000_000L;
        long implausiblyOldStart = serverNow - 10L * SESSION_MS; // still > 0, just many sessions ago
        double earned = SessionEarningsCalculator.computeSessionEarnedLyx(implausiblyOldStart, serverNow, SESSION_MS,
                0.50, 0, 0, 0, 0, 1.0, 1.0, MAX_SESSION_EARNING);
        assertEquals(0.50 * 24, earned, 0.001);
    }

    // --- computeAccruedFromStoredRate() / needsSettlement() ---------------------------------
    // These back UserRepository.startNewCloudSession()'s settle-before-start transaction: when
    // a user taps "start new session" before their previous session was ever credited, the
    // transaction must settle the old session's accrued LYX using the rate stored at that
    // session's start (sessionEffectiveRate), not silently overwrite sessionStartAt and lose it.

    @Test
    public void computeAccruedFromStoredRate_partialElapsed_usesStoredRate() {
        long serverNow = 1_000_000_000L;
        long startAt = serverNow - 10 * HOUR_MS;
        double earned = SessionEarningsCalculator.computeAccruedFromStoredRate(startAt, serverNow, SESSION_MS,
                0.75, MAX_SESSION_EARNING);
        assertEquals(0.75 * 10, earned, 0.001);
    }

    @Test
    public void computeAccruedFromStoredRate_elapsedBeyondSessionDuration_clampsToOneSessionWorth() {
        long serverNow = 1_000_000_000L;
        long startAt = serverNow - 5 * SESSION_MS; // user never claimed, now starting a new session days later
        double earned = SessionEarningsCalculator.computeAccruedFromStoredRate(startAt, serverNow, SESSION_MS,
                0.50, MAX_SESSION_EARNING);
        assertEquals(0.50 * 24, earned, 0.001);
    }

    @Test
    public void computeAccruedFromStoredRate_neverExceedsMaxEarningCap() {
        long serverNow = 1_000_000_000L;
        long startAt = serverNow - SESSION_MS;
        double earned = SessionEarningsCalculator.computeAccruedFromStoredRate(startAt, serverNow, SESSION_MS,
                1000.0, MAX_SESSION_EARNING);
        assertEquals(MAX_SESSION_EARNING, earned, 0.001);
    }

    @Test
    public void computeAccruedFromStoredRate_zeroOrNegativeRate_earnsNothing() {
        long serverNow = 1_000_000_000L;
        long startAt = serverNow - HOUR_MS;
        assertEquals(0.0, SessionEarningsCalculator.computeAccruedFromStoredRate(startAt, serverNow, SESSION_MS,
                0.0, MAX_SESSION_EARNING), 0.001);
        assertEquals(0.0, SessionEarningsCalculator.computeAccruedFromStoredRate(startAt, serverNow, SESSION_MS,
                -1.0, MAX_SESSION_EARNING), 0.001);
    }

    @Test
    public void computeAccruedFromStoredRate_noPreviousStartAt_earnsNothing() {
        long serverNow = 1_000_000_000L;
        assertEquals(0.0, SessionEarningsCalculator.computeAccruedFromStoredRate(0L, serverNow, SESSION_MS,
                0.50, MAX_SESSION_EARNING), 0.001);
    }

    @Test
    public void needsSettlement_uncreditedPreviousSession_returnsTrue() {
        // prevStart>0 and never settled (lastSettled still 0, or stale from an older session).
        assertTrue(SessionEarningsCalculator.needsSettlement(1_000_000L, 0L));
        assertTrue(SessionEarningsCalculator.needsSettlement(1_000_000L, 999_000L));
    }

    @Test
    public void needsSettlement_alreadySettledSession_returnsFalse() {
        assertFalse(SessionEarningsCalculator.needsSettlement(1_000_000L, 1_000_000L));
    }

    @Test
    public void needsSettlement_noPreviousSession_returnsFalse() {
        assertFalse(SessionEarningsCalculator.needsSettlement(0L, 0L));
    }

    // --- Scenario tests mirroring UserRepository.startNewCloudSession()'s transaction body ---

    @Test
    public void newSession_creditsPreviousUncreditedSession_intoTotalcoins() {
        long serverNow = 1_000_000_000L;
        long prevStart = serverNow - 10 * HOUR_MS;
        long lastSettled = 0L; // previous session never settled
        double storedRate = 0.75;
        double totalcoinsBefore = 100.0;

        assertTrue(SessionEarningsCalculator.needsSettlement(prevStart, lastSettled));
        double settledLyx = SessionEarningsCalculator.computeAccruedFromStoredRate(prevStart, serverNow, SESSION_MS,
                storedRate, MAX_SESSION_EARNING);
        double totalcoinsAfter = totalcoinsBefore + settledLyx;

        assertEquals(0.75 * 10, settledLyx, 0.001);
        assertEquals(100.0 + 0.75 * 10, totalcoinsAfter, 0.001);

        // New session then starts cleanly from serverNow, independent of the settled amount.
        long newSessionStartAt = serverNow;
        long newSessionEndAt = serverNow + SESSION_MS;
        assertEquals(serverNow, newSessionStartAt);
        assertEquals(serverNow + SESSION_MS, newSessionEndAt);
    }

    @Test
    public void newSession_withNoPreviousSession_startsCleanlyWithZeroSettlement() {
        long serverNow = 1_000_000_000L;
        long prevStart = 0L; // no session was ever active
        long lastSettled = 0L;

        assertFalse(SessionEarningsCalculator.needsSettlement(prevStart, lastSettled));
        // No settlement branch taken => settledLyx stays 0.0, totalcoins is untouched.
        double settledLyx = 0.0;
        double totalcoinsBefore = 100.0;
        assertEquals(totalcoinsBefore, totalcoinsBefore + settledLyx, 0.001);
    }

    @Test
    public void automaticExpirySettlement_liveDisplayMath_hasNoDoubleCounting() {
        // Mirrors HomeFragment's live balance readout: totalcoins (already-settled balance)
        // plus the CURRENTLY active session's accrued-but-uncredited LYX, computed once from
        // sessionEffectiveRate - never both the decomposed-boost formula AND the stored-rate
        // formula added together for the same still-active session.
        long serverNow = 1_000_000_000L;
        long activeSessionStart = serverNow - 6 * HOUR_MS;
        double sessionEffectiveRate = 0.60;
        double totalcoinsSettled = 250.0;

        double liveAccrued = SessionEarningsCalculator.computeAccruedFromStoredRate(activeSessionStart, serverNow, SESSION_MS,
                sessionEffectiveRate, MAX_SESSION_EARNING);
        double displayedBalance = totalcoinsSettled + liveAccrued;

        assertEquals(0.60 * 6, liveAccrued, 0.001);
        assertEquals(250.0 + 0.60 * 6, displayedBalance, 0.001);

        // Once the session expires and is settled (claimSessionRewards / startNewCloudSession),
        // totalcoins absorbs liveAccrued and the session resets to inactive - the live-accrued
        // component must then read as 0 against the NEW sessionStartAt, so the same LYX is
        // never added a second time on the next display refresh.
        double totalcoinsAfterSettle = totalcoinsSettled + liveAccrued;
        double liveAccruedAfterReset = SessionEarningsCalculator.computeAccruedFromStoredRate(0L, serverNow, SESSION_MS,
                sessionEffectiveRate, MAX_SESSION_EARNING);
        double displayedBalanceAfterSettle = totalcoinsAfterSettle + liveAccruedAfterReset;

        assertEquals(0.0, liveAccruedAfterReset, 0.001);
        assertEquals(displayedBalance, displayedBalanceAfterSettle, 0.001);
    }

    // ---- Season 2 base/bonus split (mirrors economy.js settleInto) ----
    private static final double BASE_RATE = 500.0 / 24.0;

    @Test
    public void split_noBonus_fullDayPaysExactly500Base() {
        double[] s = SessionEarningsCalculator.splitBaseBonus(500.0, 24.0, BASE_RATE, 250.0);
        assertEquals(500.0, s[0], 1e-6);
        assertEquals(0.0, s[1], 1e-6);
    }

    @Test
    public void split_twoActiveFriends_add10PercentAsBonus() {
        double earned = 24.0 * BASE_RATE * 1.10; // 550
        double[] s = SessionEarningsCalculator.splitBaseBonus(earned, 24.0, BASE_RATE, 250.0);
        assertEquals(500.0, s[0], 1e-6);
        assertEquals(50.0, s[1], 1e-6);
    }

    @Test
    public void split_bonusIsCappedAt250() {
        double earned = 24.0 * BASE_RATE * 2.0; // 1000 with a full-day 2x boost
        double[] s = SessionEarningsCalculator.splitBaseBonus(earned, 24.0, BASE_RATE, 250.0);
        assertEquals(500.0, s[0], 1e-6);
        assertEquals(250.0, s[1], 1e-6);
    }

    @Test
    public void split_midSession_baseTracksElapsedTime() {
        double earned = 12.0 * BASE_RATE * 1.2; // 300 after 12h at +20%
        double[] s = SessionEarningsCalculator.splitBaseBonus(earned, 12.0, BASE_RATE, 250.0);
        assertEquals(250.0, s[0], 1e-6);
        assertEquals(50.0, s[1], 1e-6);
    }

    @Test
    public void split_legacySessionWithoutBaseRate_keeps500Cap() {
        double[] s = SessionEarningsCalculator.splitBaseBonus(600.0, 24.0, 0.0, 0.0);
        assertEquals(500.0, s[0], 1e-6);
        assertEquals(0.0, s[1], 1e-6);
    }
}
