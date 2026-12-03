package network.lynx.app;

import org.junit.Test;
import static org.junit.Assert.*;

import java.util.Calendar;
import java.util.TimeZone;

public class SmartReminderSchedulerTest {

    @Test
    public void testQuietHoursAdjustment_LateNightDefersToNextMorning() {
        // 23:15 at night (11:15 PM) on Nov 28
        Calendar cal = Calendar.getInstance(TimeZone.getTimeZone("UTC"));
        cal.set(2026, Calendar.NOVEMBER, 28, 23, 15, 0);
        cal.set(Calendar.MILLISECOND, 0);
        long lateNight = cal.getTimeInMillis();

        long adjusted = SmartReminderScheduler.adjustForQuietHours(lateNight, cal);

        Calendar res = Calendar.getInstance(TimeZone.getTimeZone("UTC"));
        res.setTimeInMillis(adjusted);

        assertEquals(2026, res.get(Calendar.YEAR));
        assertEquals(Calendar.NOVEMBER, res.get(Calendar.MONTH));
        assertEquals(29, res.get(Calendar.DAY_OF_MONTH)); // Next day
        assertEquals(8, res.get(Calendar.HOUR_OF_DAY));    // 08:30
        assertEquals(30, res.get(Calendar.MINUTE));
    }

    @Test
    public void testQuietHoursAdjustment_EarlyMorningDefersToSameMorning() {
        // 04:30 AM on Nov 29
        Calendar cal = Calendar.getInstance(TimeZone.getTimeZone("UTC"));
        cal.set(2026, Calendar.NOVEMBER, 29, 4, 30, 0);
        cal.set(Calendar.MILLISECOND, 0);
        long earlyMorning = cal.getTimeInMillis();

        long adjusted = SmartReminderScheduler.adjustForQuietHours(earlyMorning, cal);

        Calendar res = Calendar.getInstance(TimeZone.getTimeZone("UTC"));
        res.setTimeInMillis(adjusted);

        assertEquals(29, res.get(Calendar.DAY_OF_MONTH)); // Same day
        assertEquals(8, res.get(Calendar.HOUR_OF_DAY));    // 08:30
        assertEquals(30, res.get(Calendar.MINUTE));
    }

    @Test
    public void testQuietHoursAdjustment_DaytimeUnchanged() {
        // 14:00 (2:00 PM) on Nov 29
        Calendar cal = Calendar.getInstance(TimeZone.getTimeZone("UTC"));
        cal.set(2026, Calendar.NOVEMBER, 29, 14, 0, 0);
        cal.set(Calendar.MILLISECOND, 0);
        long daytime = cal.getTimeInMillis();

        long adjusted = SmartReminderScheduler.adjustForQuietHours(daytime, cal);
        assertEquals(daytime, adjusted);
    }

    @Test
    public void testFrequencyCap_MaxTwoPerDay() {
        long now = 1000000000L;
        long oneHourAgo = now - (60L * 60L * 1000L);
        long twoHoursAgo = now - (2L * 60L * 60L * 1000L);
        long twentyFiveHoursAgo = now - (25L * 60L * 60L * 1000L);

        // Case 1: 0 previous notifications
        assertTrue(SmartReminderScheduler.checkFrequencyCap(0, 0, now));

        // Case 2: 1 notification within 24h
        assertTrue(SmartReminderScheduler.checkFrequencyCap(oneHourAgo, 0, now));

        // Case 3: 2 notifications within 24h -> CAPPED
        assertFalse(SmartReminderScheduler.checkFrequencyCap(oneHourAgo, twoHoursAgo, now));

        // Case 4: 1 old (>24h) and 1 recent (<24h) -> NOT CAPPED (can send 2nd)
        assertTrue(SmartReminderScheduler.checkFrequencyCap(oneHourAgo, twentyFiveHoursAgo, now));
    }

    @Test
    public void testAutoBackoffThreshold() {
        // Ignored cycles < 3 allows reminders
        assertFalse(SmartReminderScheduler.shouldTriggerWinBackOnly(0));
        assertFalse(SmartReminderScheduler.shouldTriggerWinBackOnly(1));
        assertFalse(SmartReminderScheduler.shouldTriggerWinBackOnly(2));

        // Ignored cycles >= 3 switches to win-back only
        assertTrue(SmartReminderScheduler.shouldTriggerWinBackOnly(3));
        assertTrue(SmartReminderScheduler.shouldTriggerWinBackOnly(5));
    }
}
