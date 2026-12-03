package network.lynx.app;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

/** Pure unit tests for {@link RewardedAdCoordinator} cooldown + dispatch. */
public class RewardedAdCoordinatorTest {

    @Test
    public void canShow_trueAfterCooldown() {
        assertTrue(RewardedAdCoordinator.canShow(10_000L, 0L, 5_000L));
    }

    @Test
    public void canShow_falseWithinCooldown() {
        assertFalse(RewardedAdCoordinator.canShow(3_000L, 0L, 5_000L));
    }

    @Test
    public void tryShow_dispatchesThenCooldowns() {
        RewardedAdCoordinator coord = new RewardedAdCoordinator(null, 5_000L);
        final int[] calls = {0};
        RewardedAdCoordinator.RewardCallback cb = (placement, amount) -> calls[0]++;

        boolean first = coord.tryShow("spin", 2.0, cb);
        boolean second = coord.tryShow("spin", 2.0, cb);

        assertTrue(first);
        assertFalse(second);
        assertEquals(1, calls[0]);
    }
}