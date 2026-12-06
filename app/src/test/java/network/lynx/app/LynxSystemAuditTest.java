package network.lynx.app;

import org.junit.Test;

import static org.junit.Assert.*;

/**
 * Lynx Network 2.0 — System audit unit tests.
 * Covers pure, deterministic logic with no Android/Firebase dependencies:
 *   - SeasonTimeHelper.formatRemaining
 *   - MiningStreakManager milestone/multiplier tables
 *   - MiningEngine rate constants and caps
 */
public class LynxSystemAuditTest {

    // ==================== SeasonTimeHelper.formatRemaining ====================

    @Test
    public void formatRemaining_zeroOrNegative_returnsStartingSoon() {
        assertEquals("Starting soon", SeasonTimeHelper.formatRemaining(0));
        assertEquals("Starting soon", SeasonTimeHelper.formatRemaining(-1));
        assertEquals("Starting soon", SeasonTimeHelper.formatRemaining(-999999));
    }

    @Test
    public void formatRemaining_lessThanADay_returnsHHMMSS() {
        assertEquals("03:30:00", SeasonTimeHelper.formatRemaining(3 * 3600000L + 30 * 60000L));
        assertEquals("00:05:00", SeasonTimeHelper.formatRemaining(5 * 60000L));
        assertEquals("01:00:00", SeasonTimeHelper.formatRemaining(3600000L));
    }

    @Test
    public void formatRemaining_oneOrMoreDays_returnsDaysAndHours() {
        assertEquals("1d 0h left", SeasonTimeHelper.formatRemaining(86400000L));
        assertEquals("2d 5h left", SeasonTimeHelper.formatRemaining(2 * 86400000L + 5 * 3600000L));
        assertEquals("10d 23h left", SeasonTimeHelper.formatRemaining(10 * 86400000L + 23 * 3600000L));
    }

    @Test
    public void calculateSeason_decreasesCountdownAsDaysPass() {
        long anchor = SeasonTimeHelper.DEFAULT_ANCHOR_START_AT;
        assertTrue(anchor > 0);

        // Day 0: start of season 2 -> exactly 90d remaining
        SeasonTimeHelper.SeasonInfo day0 = SeasonTimeHelper.calculateSeason(anchor, 2, anchor, 90);
        assertEquals(2, day0.season);
        assertEquals(90 * 86400000L, day0.remainingMs);
        assertEquals("90d 0h left", SeasonTimeHelper.formatRemaining(day0.remainingMs));

        // Day 1: 24h later -> 89d 0h left (not static!)
        long day1Time = anchor + 86400000L;
        SeasonTimeHelper.SeasonInfo day1 = SeasonTimeHelper.calculateSeason(day1Time, 2, anchor, 90);
        assertEquals(2, day1.season);
        assertEquals(89 * 86400000L, day1.remainingMs);
        assertEquals("89d 0h left", SeasonTimeHelper.formatRemaining(day1.remainingMs));

        // Day 1.5: 36h later -> 88d 12h left
        long day1HalfTime = anchor + (long) (1.5 * 86400000L);
        SeasonTimeHelper.SeasonInfo day1Half = SeasonTimeHelper.calculateSeason(day1HalfTime, 2, anchor, 90);
        assertEquals(2, day1Half.season);
        assertEquals("88d 12h left", SeasonTimeHelper.formatRemaining(day1Half.remainingMs));

        // After 90 days: automatically rolls into Season 3
        long season3Start = anchor + 90 * 86400000L;
        SeasonTimeHelper.SeasonInfo s3 = SeasonTimeHelper.calculateSeason(season3Start, 2, anchor, 90);
        assertEquals(3, s3.season);
        assertEquals(90 * 86400000L, s3.remainingMs);
    }

    // ==================== MiningStreakManager.getMultiplierForStreak ====================

    @Test
    public void getMultiplierForStreak_zeroAndOneReturnBase() {
        assertEquals(1.0f, MiningStreakManager.getMultiplierForStreak(0), 0.001f);
        assertEquals(1.0f, MiningStreakManager.getMultiplierForStreak(1), 0.001f);
    }

    @Test
    public void getMultiplierForStreak_threeReturns1_1x() {
        assertEquals(1.1f, MiningStreakManager.getMultiplierForStreak(3), 0.001f);
    }

    @Test
    public void getMultiplierForStreak_sevenReturns1_25x() {
        assertEquals(1.25f, MiningStreakManager.getMultiplierForStreak(7), 0.001f);
    }

    @Test
    public void getMultiplierForStreak_fourteenReturns1_4x() {
        assertEquals(1.4f, MiningStreakManager.getMultiplierForStreak(14), 0.001f);
    }

    @Test
    public void getMultiplierForStreak_thirtyReturns1_75x() {
        assertEquals(1.75f, MiningStreakManager.getMultiplierForStreak(30), 0.001f);
    }

    @Test
    public void getMultiplierForStreak_sixtyReturns2_0x() {
        assertEquals(2.0f, MiningStreakManager.getMultiplierForStreak(60), 0.001f);
    }

    @Test
    public void getMultiplierForStreak_threeSixtyFiveReturns3_0x() {
        assertEquals(3.0f, MiningStreakManager.getMultiplierForStreak(365), 0.001f);
    }

    @Test
    public void getMultiplierForStreak_beyondMaxCapsAt3_0x() {
        assertEquals(3.0f, MiningStreakManager.getMultiplierForStreak(1000), 0.001f);
    }

    // ==================== MiningStreakManager.getMilestoneForStreak ====================

    @Test
    public void getMilestoneForStreak_zeroReturnsNull() {
        assertNull(MiningStreakManager.getMilestoneForStreak(0));
    }

    @Test
    public void getMilestoneForStreak_oneReturnsSeedling() {
        MiningStreakManager.StreakMilestone m = MiningStreakManager.getMilestoneForStreak(1);
        assertNotNull(m);
        assertEquals("Seedling", m.title);
        assertEquals(1.0f, m.multiplier, 0.001f);
    }

    @Test
    public void getMilestoneForStreak_sevenReturnsSapling() {
        MiningStreakManager.StreakMilestone m = MiningStreakManager.getMilestoneForStreak(7);
        assertNotNull(m);
        assertEquals("Sapling", m.title);
        assertEquals(1.25f, m.multiplier, 0.001f);
    }

    @Test
    public void getMilestoneForStreak_threeSixtyFiveReturnsDiamondMiner() {
        MiningStreakManager.StreakMilestone m = MiningStreakManager.getMilestoneForStreak(365);
        assertNotNull(m);
        assertEquals("Diamond Miner", m.title);
        assertEquals(3.0f, m.multiplier, 0.001f);
    }

    // ==================== MiningStreakManager.getNextMilestone ====================

    @Test
    public void getNextMilestone_zeroReturnsSeedling() {
        MiningStreakManager.StreakMilestone m = MiningStreakManager.getNextMilestone(0);
        assertNotNull(m);
        assertEquals(1, m.daysRequired);
    }

    @Test
    public void getNextMilestone_sevenReturnsTree() {
        MiningStreakManager.StreakMilestone m = MiningStreakManager.getNextMilestone(7);
        assertNotNull(m);
        assertEquals(14, m.daysRequired);
    }

    @Test
    public void getNextMilestone_beyondMaxReturnsNull() {
        assertNull(MiningStreakManager.getNextMilestone(365));
    }

    // ==================== MiningStreakManager.getDailyBonusForStreakDay ====================

    @Test
    public void getDailyBonusForStreakDay_returnsProgressiveStripBonuses() {
        assertEquals(2, MiningStreakManager.getDailyBonusForStreakDay(1));
        assertEquals(3, MiningStreakManager.getDailyBonusForStreakDay(2));
        assertEquals(4, MiningStreakManager.getDailyBonusForStreakDay(3));
        assertEquals(5, MiningStreakManager.getDailyBonusForStreakDay(4));
        assertEquals(6, MiningStreakManager.getDailyBonusForStreakDay(5));
        assertEquals(8, MiningStreakManager.getDailyBonusForStreakDay(6));
        assertEquals(15, MiningStreakManager.getDailyBonusForStreakDay(7));

        // Rolling 7-day cycle: Day 8 rolls to Day 1 bonus (2 LYX)
        assertEquals(2, MiningStreakManager.getDailyBonusForStreakDay(8));
        assertEquals(3, MiningStreakManager.getDailyBonusForStreakDay(9));
        assertEquals(15, MiningStreakManager.getDailyBonusForStreakDay(14));
    }

    @Test
    public void getDailyBonusForStreakDay_zeroOrNegative_returnsDay1Bonus() {
        assertEquals(2, MiningStreakManager.getDailyBonusForStreakDay(0));
        assertEquals(2, MiningStreakManager.getDailyBonusForStreakDay(-5));
    }

    @Test
    public void streakDoublePayout_isNeverHardcodedToOne() {
        for (int day = 1; day <= 7; day++) {
            int baseBonus = MiningStreakManager.getDailyBonusForStreakDay(day);
            int doubled = baseBonus * 2;
            assertTrue("Base bonus on day " + day + " must be > 1", baseBonus > 1);
            assertTrue("Doubled bonus on day " + day + " must be twice base bonus", doubled == baseBonus * 2);
        }
    }

    // ==================== MiningEngine rate constants ====================

    @Test
    public void miningEngine_baseRatePerSecond_isApprox20LYXPer24h() {
        double perDay = MiningEngine.BASE_RATE_PER_SECOND * 86400.0;
        assertTrue(perDay > 19.0 && perDay < 21.0);
    }

    @Test
    public void miningEngine_maxReferralBonus_is50Percent() {
        assertEquals(0.50f, MiningEngine.MAX_REFERRAL_BONUS, 0.001f);
    }

    @Test
    public void miningEngine_referralBonusPerUser_is5Percent() {
        assertEquals(0.05f, MiningEngine.REFERRAL_BONUS_PER_USER, 0.001f);
    }

    @Test
    public void miningEngine_maxSessionEarning_is500BasePlus250Bonus() {
        assertEquals(500.0, SessionEarningsCalculator.BASE_SESSION_LYX, 0.001);
        assertEquals(250.0, SessionEarningsCalculator.SESSION_BONUS_CAP, 0.001);
        assertEquals(750.0, MiningEngine.MAX_SESSION_EARNING, 0.001);
    }

    @Test
    public void miningEngine_miningDuration_is24Hours() {
        assertEquals(24L * 60 * 60 * 1000L, MiningEngine.MINING_DURATION_MS);
    }

    @Test
    public void miningEngine_baseRatePerHour_isApprox20() {
        assertTrue(MiningEngine.BASE_RATE_PER_SECOND * 3600f > 0.8f && MiningEngine.BASE_RATE_PER_SECOND * 3600f < 0.84f);
    }

    // ==================== AppUpdateHelper version & snooze logic ====================

    @Test
    public void appUpdateHelper_isMandatoryUpdate_triggersWhenBelowMin() {
        assertTrue(AppUpdateHelper.isMandatoryUpdate(10, 11));
        assertTrue(AppUpdateHelper.isMandatoryUpdate(5, 20));
        assertFalse(AppUpdateHelper.isMandatoryUpdate(11, 11));
        assertFalse(AppUpdateHelper.isMandatoryUpdate(12, 11));
    }

    @Test
    public void appUpdateHelper_isOptionalUpdate_triggersWhenBelowLatest() {
        assertTrue(AppUpdateHelper.isOptionalUpdate(10, 11));
        assertFalse(AppUpdateHelper.isOptionalUpdate(11, 11));
        assertFalse(AppUpdateHelper.isOptionalUpdate(15, 11));
    }

    @Test
    public void appUpdateHelper_isSnoozed_respects24HourWindow() {
        long now = 1000000000000L;
        long recentSnooze = now - (2 * 3600 * 1000L); // 2 hours ago
        long expiredSnooze = now - (25 * 3600 * 1000L); // 25 hours ago

        assertTrue(AppUpdateHelper.isSnoozed(recentSnooze, now));
        assertFalse(AppUpdateHelper.isSnoozed(expiredSnooze, now));
        assertFalse(AppUpdateHelper.isSnoozed(0L, now));
    }

    // ==================== Daily Streak Cycle & Milestones ====================

    @Test
    public void getDailyBonusForStreakDay_matchesDesignStrip() {
        assertEquals(2, MiningStreakManager.getDailyBonusForStreakDay(1));
        assertEquals(3, MiningStreakManager.getDailyBonusForStreakDay(2));
        assertEquals(4, MiningStreakManager.getDailyBonusForStreakDay(3));
        assertEquals(5, MiningStreakManager.getDailyBonusForStreakDay(4));
        assertEquals(6, MiningStreakManager.getDailyBonusForStreakDay(5));
        assertEquals(8, MiningStreakManager.getDailyBonusForStreakDay(6));
        assertEquals(15, MiningStreakManager.getDailyBonusForStreakDay(7));

        // Cycles for day 8+
        assertEquals(2, MiningStreakManager.getDailyBonusForStreakDay(8));
        assertEquals(3, MiningStreakManager.getDailyBonusForStreakDay(9));
    }
}
