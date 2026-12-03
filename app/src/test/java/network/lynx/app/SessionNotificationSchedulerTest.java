package network.lynx.app;

import org.junit.Test;

import static org.junit.Assert.*;

/**
 * SessionNotificationScheduler.scheduleSessionEnd() is the sole, canonical scheduler for the
 * 24h session-complete notification (SmartReminderScheduler.scheduleSessionComplete() was
 * removed - it double-booked the same event off a device-clock-vs-server-time subtraction,
 * the root cause of the ~8h-early notification bug). This guards the one literal that bug
 * class could reintroduce: a wrong duration constant (e.g. 16h instead of 24h).
 */
public class SessionNotificationSchedulerTest {

    @Test
    public void sessionDuration_isExactlyTwentyFourHoursInMillis() {
        assertEquals(86_400_000L, SessionNotificationScheduler.SESSION_DURATION_MS);
    }
}
