package network.lynx.app;

import org.junit.Test;

import static org.junit.Assert.*;

/**
 * PingCooldown mirrors (client-side) the 24h per-target enforcement that
 * database.rules.json's pingCooldowns/$memberUid .validate rule enforces server-side.
 */
public class PingCooldownTest {

    @Test
    public void neverPinged_isReadyImmediately() {
        assertTrue(PingCooldown.isReady(0L, 1_000_000L));
        assertEquals(0L, PingCooldown.remainingMs(0L, 1_000_000L));
    }

    @Test
    public void pingedJustNow_notReady_fullCooldownRemaining() {
        long now = 1_000_000_000L;
        assertFalse(PingCooldown.isReady(now, now));
        assertEquals(PingCooldown.COOLDOWN_MS, PingCooldown.remainingMs(now, now));
    }

    @Test
    public void pingedTwentyThreeHoursAgo_stillOnCooldown() {
        long now = 1_000_000_000L;
        long lastPingAt = now - (23L * 60L * 60L * 1000L);
        assertFalse(PingCooldown.isReady(lastPingAt, now));
        assertEquals(1L * 60L * 60L * 1000L, PingCooldown.remainingMs(lastPingAt, now));
    }

    @Test
    public void pingedExactlyTwentyFourHoursAgo_isReady() {
        long now = 1_000_000_000L;
        long lastPingAt = now - PingCooldown.COOLDOWN_MS;
        assertTrue(PingCooldown.isReady(lastPingAt, now));
        assertEquals(0L, PingCooldown.remainingMs(lastPingAt, now));
    }

    @Test
    public void pingedOverTwentyFourHoursAgo_isReady() {
        long now = 1_000_000_000L;
        long lastPingAt = now - PingCooldown.COOLDOWN_MS - 60_000L;
        assertTrue(PingCooldown.isReady(lastPingAt, now));
    }
}
