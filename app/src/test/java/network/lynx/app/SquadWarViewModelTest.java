package network.lynx.app;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

/** Pure unit tests for {@link SquadWarViewModel} countdown + bonus split. */
public class SquadWarViewModelTest {

    @Test
    public void countdown_computesDaysHoursMinutes() {
        long now = 1_000_000L;
        long end = now + (2L * 24 * 60 * 60 * 1000L) + (3L * 60 * 60 * 1000L) + (4L * 60 * 1000L);
        SquadWarViewModel.Countdown c = SquadWarViewModel.computeCountdown(now, end);
        assertFalse(c.ended);
        assertEquals(2, c.days);
        assertEquals(3, c.hours);
        assertEquals(4, c.minutes);
    }

    @Test
    public void countdown_endedWhenPast() {
        SquadWarViewModel.Countdown c = SquadWarViewModel.computeCountdown(2_000_000L, 1_000_000L);
        assertTrue(c.ended);
    }

    @Test
    public void formatCountdown_matchesPattern() {
        SquadWarViewModel.Countdown c = new SquadWarViewModel.Countdown(12, 5, 30, false);
        assertEquals("Season Ends in: 12d 05h 30m", SquadWarViewModel.formatCountdown(c));
    }

    @Test
    public void top3Bonuses_split50_30_20() {
        double[] b = SquadWarViewModel.top3Bonuses(1000.0);
        assertEquals(500.0, b[0], 0.0001);
        assertEquals(300.0, b[1], 0.0001);
        assertEquals(200.0, b[2], 0.0001);
    }

    @Test
    public void top3Bonuses_zeroPool() {
        double[] b = SquadWarViewModel.top3Bonuses(0.0);
        assertEquals(0.0, b[0], 0.0001);
    }
}