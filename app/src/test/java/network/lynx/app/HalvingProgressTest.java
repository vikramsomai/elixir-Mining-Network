package network.lynx.app;

import org.junit.Test;

import static org.junit.Assert.*;

/**
 * HalvingProgress is the pure core of the Halving Scarcity Bar (Home + Network):
 * currentUsersCount/nextHalvingAt as a clamped 0-100 percent.
 */
public class HalvingProgressTest {

    @Test
    public void zeroUsers_isZeroPercent() {
        assertEquals(0, HalvingProgress.computePercent(0L, 10_000L));
    }

    @Test
    public void partwayToHalving_computesExactPercent() {
        // 8,420 / 10,000 -> 84%
        assertEquals(84, HalvingProgress.computePercent(8_420L, 10_000L));
    }

    @Test
    public void exactlyAtThreshold_isOneHundredPercent() {
        assertEquals(100, HalvingProgress.computePercent(10_000L, 10_000L));
    }

    @Test
    public void pastThreshold_clampsToOneHundredPercent_doesNotOverflow() {
        assertEquals(100, HalvingProgress.computePercent(25_000L, 10_000L));
    }

    @Test
    public void zeroOrNegativeThreshold_isZeroPercent_avoidsDivideByZero() {
        assertEquals(0, HalvingProgress.computePercent(500L, 0L));
        assertEquals(0, HalvingProgress.computePercent(500L, -10L));
    }
}
