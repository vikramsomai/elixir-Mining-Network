package network.lynx.app;

import org.junit.Test;

import static org.junit.Assert.*;

public class EconomyConfigManagerTest {

    // ==================== Default fallback values ====================

    @Test
    public void getBaseRatePerHour_defaultReturnsZeroFive() {
        assertEquals(0.50, EconomyConfigManager.DEFAULT_BASE_RATE_PER_HOUR, 0.001);
    }

    @Test
    public void getReferralBonusLyx_defaultReturns150() {
        assertEquals(150.0, EconomyConfigManager.DEFAULT_REFERRAL_BONUS_LYX, 0.001);
    }

    @Test
    public void getMinFirstPayoutLyx_defaultReturns50000() {
        assertEquals(50000.0, EconomyConfigManager.DEFAULT_MIN_FIRST_PAYOUT_LYX, 0.001);
    }

    @Test
    public void getMinActiveDaysForCashout_defaultReturns60() {
        assertEquals(60, EconomyConfigManager.DEFAULT_MIN_ACTIVE_DAYS_FOR_CASHOUT);
    }

    // ==================== Edge cases that must fall back to defaults ====================

    @Test
    public void getBaseRatePerHour_zeroFallsBackToDefault() {
        EconomyConfigManager cfg = EconomyConfigManager.getInstance();
        cfg.setBaseRateForTesting(0.0);
        assertEquals(0.50, cfg.getBaseRatePerHour(), 0.001);
    }

    @Test
    public void getBaseRatePerHour_negativeFallsBackToDefault() {
        EconomyConfigManager cfg = EconomyConfigManager.getInstance();
        cfg.setBaseRateForTesting(-0.5);
        assertEquals(0.50, cfg.getBaseRatePerHour(), 0.001);
    }

    @Test
    public void getReferralBonusLyx_negativeFallsBackToDefault() {
        EconomyConfigManager cfg = EconomyConfigManager.getInstance();
        cfg.setReferralBonusForTesting(-100.0);
        assertEquals(150.0, cfg.getReferralBonusLyx(), 0.001);
    }

    @Test
    public void getMinFirstPayoutLyx_zeroFallsBackToDefault() {
        EconomyConfigManager cfg = EconomyConfigManager.getInstance();
        cfg.setMinFirstPayoutForTesting(0.0);
        assertEquals(50000.0, cfg.getMinFirstPayoutLyx(), 0.001);
    }

    @Test
    public void getMinFirstPayoutLyx_negativeFallsBackToDefault() {
        EconomyConfigManager cfg = EconomyConfigManager.getInstance();
        cfg.setMinFirstPayoutForTesting(-1000.0);
        assertEquals(50000.0, cfg.getMinFirstPayoutLyx(), 0.001);
    }

    @Test
    public void getMinActiveDaysForCashout_zeroFallsBackToDefault() {
        EconomyConfigManager cfg = EconomyConfigManager.getInstance();
        cfg.setMinActiveDaysForTesting(0);
        assertEquals(60, cfg.getMinActiveDaysForCashout());
    }

    @Test
    public void getMinActiveDaysForCashout_negativeFallsBackToDefault() {
        EconomyConfigManager cfg = EconomyConfigManager.getInstance();
        cfg.setMinActiveDaysForTesting(-5);
        assertEquals(60, cfg.getMinActiveDaysForCashout());
    }

    // ==================== Valid custom values pass through ====================

    @Test
    public void getBaseRatePer_hour_customValuePassesThrough() {
        EconomyConfigManager cfg = EconomyConfigManager.getInstance();
        cfg.setBaseRateForTesting(0.25);
        assertEquals(0.25, cfg.getBaseRatePerHour(), 0.001);
    }

    @Test
    public void getReferralBonusLyx_customValuePassesThrough() {
        EconomyConfigManager cfg = EconomyConfigManager.getInstance();
        cfg.setReferralBonusForTesting(200.0);
        assertEquals(200.0, cfg.getReferralBonusLyx(), 0.001);
    }

    @Test
    public void getMinFirstPayoutLyx_customValuePassesThrough() {
        EconomyConfigManager cfg = EconomyConfigManager.getInstance();
        cfg.setMinFirstPayoutForTesting(10000.0);
        assertEquals(10000.0, cfg.getMinFirstPayoutLyx(), 0.001);
    }

    @Test
    public void getMinActiveDaysForCashout_customValuePassesThrough() {
        EconomyConfigManager cfg = EconomyConfigManager.getInstance();
        cfg.setMinActiveDaysForTesting(14);
        assertEquals(14, cfg.getMinActiveDaysForCashout());
    }
}
