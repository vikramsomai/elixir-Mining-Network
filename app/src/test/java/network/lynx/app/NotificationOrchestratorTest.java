package network.lynx.app;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import org.junit.Test;

/** Pure unit tests for {@link NotificationOrchestrator} frequency cap + dedupe. */
public class NotificationOrchestratorTest {

    private static final long DAY = 24L * 60L * 60L * 1000L;

    @Test
    public void withinCap_emptyAllows() {
        assertTrue(NotificationOrchestrator.withinCap(Collections.<Long>emptyList(), 1_000_000L));
    }

    @Test
    public void withinCap_oneRecentAllows() {
        List<Long> times = Arrays.asList(1_000_000L - 1000L);
        assertTrue(NotificationOrchestrator.withinCap(times, 1_000_000L));
    }

    @Test
    public void withinCap_twoRecentBlocksThird() {
        long now = 1_000_000L;
        List<Long> times = Arrays.asList(now - 1000L, now - 2000L);
        assertFalse(NotificationOrchestrator.withinCap(times, now));
    }

    @Test
    public void withinCap_oldTimestampsDoNotCount() {
        long now = 1_000_000L;
        List<Long> times = Arrays.asList(now - DAY - 5000L, now - DAY - 9000L);
        assertTrue(NotificationOrchestrator.withinCap(times, now));
    }

    @Test
    public void isDuplicate_detectsExistingId() {
        Set<String> ids = new HashSet<>(Arrays.asList("a", "b"));
        assertTrue(NotificationOrchestrator.isDuplicate(ids, "a"));
        assertFalse(NotificationOrchestrator.isDuplicate(ids, "c"));
    }

    @Test
    public void isDuplicate_nullSafe() {
        assertFalse(NotificationOrchestrator.isDuplicate(null, "a"));
        assertFalse(NotificationOrchestrator.isDuplicate(new HashSet<String>(), null));
    }
}