package network.lynx.app;

import org.junit.Test;

import static org.junit.Assert.*;

/**
 * BoostActivator is the pure core of UserRepository.activateAd2xBoost() - the single,
 * server-time-correct write path for boostExpiresAt shared by HomeFragment's and
 * MiningFragment's boost buttons (MiningFragment's used to never write this field at all;
 * HomeFragment's used System.currentTimeMillis() instead of server time).
 */
public class BoostActivatorTest {

    @Test
    public void computeNewExpiry_isServerNowPlusTwoHours() {
        long serverNow = 1_000_000_000L;
        assertEquals(serverNow + BoostActivator.BOOST_DURATION_MS, BoostActivator.computeNewExpiry(serverNow));
    }

    @Test
    public void boostDuration_isExactlyTwoHoursInMillis() {
        assertEquals(2L * 60L * 60L * 1000L, BoostActivator.BOOST_DURATION_MS);
    }

    @Test
    public void computeNewExpiry_resultIsAlwaysAfterServerNow() {
        long serverNow = 5_000_000_000L;
        assertTrue(BoostActivator.computeNewExpiry(serverNow) > serverNow);
    }

    @Test
    public void computeNewExpiry_withEarningFormula_rateDoublesUntilExpiryThenReverts() {
        // End-to-end sanity check tying BoostActivator's expiry directly to
        // EarningFormula.isAd2xActive/calculateEffectiveRate, the actual consumer.
        long serverNow = 1_000_000_000L;
        long expiry = BoostActivator.computeNewExpiry(serverNow);

        assertTrue(EarningFormula.isAd2xActive(expiry, serverNow));
        double boosted = EarningFormula.calculateEffectiveRate(25.0, false, 0.0, 0.0,
                EarningFormula.isAd2xActive(expiry, serverNow));
        assertEquals(50.0, boosted, 0.001);

        long afterExpiry = expiry + 1_000L;
        assertFalse(EarningFormula.isAd2xActive(expiry, afterExpiry));
        double reverted = EarningFormula.calculateEffectiveRate(25.0, false, 0.0, 0.0,
                EarningFormula.isAd2xActive(expiry, afterExpiry));
        assertEquals(25.0, reverted, 0.001);
    }
}
