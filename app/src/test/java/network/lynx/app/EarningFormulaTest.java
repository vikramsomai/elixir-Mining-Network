package network.lynx.app;

import org.junit.Test;

import static org.junit.Assert.*;

/**
 * EarningFormula is the single source of truth for the halving-tier base rate lookup and the
 * cloud-session effective-rate formula, replacing 4 previously-duplicated inline
 * reimplementations (UserRepository, MiningFragment, HomeFragment x3). Covers the halving-tier
 * boundaries, the admin-override-wins-over-tier-lookup rule, and the shared 2x boost's expiry
 * math — all pure (Firebase/Context-free) and safe to test without Robolectric.
 */
public class EarningFormulaTest {

    private static final long HOUR_MS = 3_600_000L;

    // ==================== rateForUserCount ====================

    @Test
    public void rateForUserCount_belowTenThousand_isTierOne() {
        assertEquals(25.0, EarningFormula.rateForUserCount(0), 0.001);
        assertEquals(25.0, EarningFormula.rateForUserCount(1), 0.001);
        assertEquals(25.0, EarningFormula.rateForUserCount(9_999), 0.001);
    }

    @Test
    public void rateForUserCount_tenThousand_isTierTwo() {
        assertEquals(12.5, EarningFormula.rateForUserCount(10_000), 0.001);
        assertEquals(12.5, EarningFormula.rateForUserCount(49_999), 0.001);
    }

    @Test
    public void rateForUserCount_fiftyThousand_isTierThree() {
        assertEquals(6.25, EarningFormula.rateForUserCount(50_000), 0.001);
        assertEquals(6.25, EarningFormula.rateForUserCount(249_999), 0.001);
    }

    @Test
    public void rateForUserCount_twoHundredFiftyThousand_isTierFour() {
        assertEquals(3.125, EarningFormula.rateForUserCount(250_000), 0.001);
        assertEquals(3.125, EarningFormula.rateForUserCount(10_000_000), 0.001);
    }

    // ==================== resolveBaseRate ====================

    @Test
    public void resolveBaseRate_adminOverrideSet_takesPrecedenceOverTierLookup() {
        UserRepository.NetworkConfig config = new UserRepository.NetworkConfig();
        config.baseRate = 9.0; // explicit admin value in /config/network/baseRate
        config.currentUsersCount = 500_000; // would otherwise resolve to tier 4 (3.125)
        assertEquals(9.0, EarningFormula.resolveBaseRate(config), 0.001);
    }

    @Test
    public void resolveBaseRate_noAdminOverride_fallsBackToTierLookup() {
        UserRepository.NetworkConfig config = new UserRepository.NetworkConfig();
        config.baseRate = 0.0; // sentinel: not fetched / not overridden
        config.currentUsersCount = 75_000;
        assertEquals(6.25, EarningFormula.resolveBaseRate(config), 0.001);
    }

    @Test
    public void resolveBaseRate_freshDefaultConfig_resolvesToTierOne() {
        // Default-constructed NetworkConfig (before the RTDB listener ever fires):
        // baseRate=0.0, currentUsersCount=1 -> tier 1 -> 25.0.
        UserRepository.NetworkConfig config = new UserRepository.NetworkConfig();
        assertEquals(25.0, EarningFormula.resolveBaseRate(config), 0.001);
    }

    @Test
    public void resolveBaseRate_nullConfig_fallsBackToTierOne() {
        assertEquals(25.0, EarningFormula.resolveBaseRate(null), 0.001);
    }

    // ==================== isAd2xActive ====================

    @Test
    public void isAd2xActive_expiryInFuture_isActive() {
        long serverNow = 1_000_000_000L;
        assertTrue(EarningFormula.isAd2xActive(serverNow + HOUR_MS, serverNow));
    }

    @Test
    public void isAd2xActive_expiryInPast_isNotActive() {
        long serverNow = 1_000_000_000L;
        assertFalse(EarningFormula.isAd2xActive(serverNow - HOUR_MS, serverNow));
    }

    @Test
    public void isAd2xActive_expiryExactlyAtServerNow_isNotActive() {
        // Strict ">" per the shared boostExpiresAt convention used everywhere else in the app.
        long serverNow = 1_000_000_000L;
        assertFalse(EarningFormula.isAd2xActive(serverNow, serverNow));
    }

    // ==================== calculateEffectiveRate ====================

    @Test
    public void calculateEffectiveRate_noBoosts_equalsBaseRate() {
        double rate = EarningFormula.calculateEffectiveRate(25.0, false, 0.0, 0.0, false);
        assertEquals(25.0, rate, 0.001);
    }

    @Test
    public void calculateEffectiveRate_ogLegendOnly_addsFifteenPercent() {
        double rate = EarningFormula.calculateEffectiveRate(25.0, true, 0.0, 0.0, false);
        assertEquals(25.0 * 1.15, rate, 0.001);
    }

    @Test
    public void calculateEffectiveRate_ad2xActive_doublesFinalResult() {
        // Ad2xMultiplier is applied AFTER the (1 + boosts) sum, not before.
        double rate = EarningFormula.calculateEffectiveRate(25.0, true, 0.10, 0.25, true);
        assertEquals(25.0 * (1.0 + 0.15 + 0.10 + 0.25) * 2.0, rate, 0.001);
    }

    @Test
    public void calculateEffectiveRate_allBoostsStacked_matchesFullFormula() {
        double coreCircleBoost = 0.20; // 5 trust circle members * 0.04
        double activeSquadBoost = 10 * EarningFormula.SQUAD_BOOST_PER_MEMBER; // 10 verified referrals
        double rate = EarningFormula.calculateEffectiveRate(12.5, true, coreCircleBoost, activeSquadBoost, true);
        double expected = 12.5 * (1.0 + 0.15 + 0.20 + 0.50) * 2.0;
        assertEquals(expected, rate, 0.001);
    }
}
