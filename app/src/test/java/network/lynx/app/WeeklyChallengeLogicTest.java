package network.lynx.app;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.util.Calendar;
import java.util.Locale;
import java.util.TimeZone;

public class WeeklyChallengeLogicTest {

    @Test
    public void testWeeklyChallengeConstants() {
        assertEquals(5, WeeklyChallengeManager.TARGET_SESSIONS);
        assertEquals(15.0, WeeklyChallengeManager.REWARD_LYX, 0.001);
    }

    @Test
    public void testWeekKeyGenerationAndMondayReset() {
        // Create Sunday 23:59:59 UTC
        Calendar calSun = Calendar.getInstance(TimeZone.getTimeZone("UTC"), Locale.US);
        calSun.setFirstDayOfWeek(Calendar.MONDAY);
        calSun.set(2026, Calendar.NOVEMBER, 29, 23, 59, 59); // Sunday

        // Create Monday 00:00:01 UTC
        Calendar calMon = Calendar.getInstance(TimeZone.getTimeZone("UTC"), Locale.US);
        calMon.setFirstDayOfWeek(Calendar.MONDAY);
        calMon.set(2026, Calendar.NOVEMBER, 30, 0, 0, 1); // Monday

        String sunKey = WeeklyChallengeManager.getCurrentWeekKey(calSun.getTimeInMillis());
        String monKey = WeeklyChallengeManager.getCurrentWeekKey(calMon.getTimeInMillis());

        // Keys must differ across the Monday UTC boundary
        assertNotEquals(sunKey, monKey);
    }

    @Test
    public void testStatusProgress() {
        WeeklyChallengeManager.ChallengeStatus status0 = new WeeklyChallengeManager.ChallengeStatus(
                "2026_W48", 0, false, "3d left");
        assertEquals(0.0f, status0.getProgressFraction(), 0.001f);
        assertFalse(status0.isCompleted());

        WeeklyChallengeManager.ChallengeStatus status3 = new WeeklyChallengeManager.ChallengeStatus(
                "2026_W48", 3, false, "2d left");
        assertEquals(0.6f, status3.getProgressFraction(), 0.001f);
        assertFalse(status3.isCompleted());

        WeeklyChallengeManager.ChallengeStatus status5 = new WeeklyChallengeManager.ChallengeStatus(
                "2026_W48", 5, true, "1d left");
        assertEquals(1.0f, status5.getProgressFraction(), 0.001f);
        assertTrue(status5.isCompleted());
    }

    @Test
    public void testTimeRemainingCalculation() {
        long now = System.currentTimeMillis();
        String text = WeeklyChallengeManager.getTimeRemainingText(now);
        assertTrue(text != null && text.contains("left"));
    }
}
