package network.lynx.app;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.util.HashMap;
import java.util.Map;

import org.junit.Test;

/**
 * Pure unit tests for {@link AnalyticsManager#sanitize(Map)} parameter formatting.
 * No Android / Firebase dependencies are touched.
 */
public class AnalyticsManagerTest {

    @Test
    public void sanitize_nullReturnsEmpty() {
        assertTrue(AnalyticsManager.sanitize(null).isEmpty());
    }

    @Test
    public void sanitize_dropsNullValuesAndEmptyKeys() {
        Map<String, Object> raw = new HashMap<>();
        raw.put("a", null);
        raw.put("", "x");
        raw.put("ok", "y");
        Map<String, Object> out = AnalyticsManager.sanitize(raw);
        assertEquals(1, out.size());
        assertEquals("y", out.get("ok"));
    }

    @Test
    public void sanitize_truncatesLongStringsTo100() {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < 250; i++) sb.append('z');
        Map<String, Object> raw = new HashMap<>();
        raw.put("s", sb.toString());
        Object v = AnalyticsManager.sanitize(raw).get("s");
        assertTrue(v instanceof String);
        assertEquals(100, ((String) v).length());
    }

    @Test
    public void sanitize_coercesIntegerToLongAndFloatToDouble() {
        Map<String, Object> raw = new HashMap<>();
        raw.put("i", 5);
        raw.put("f", 1.5f);
        Map<String, Object> out = AnalyticsManager.sanitize(raw);
        assertTrue(out.get("i") instanceof Long);
        assertEquals(5L, out.get("i"));
        assertTrue(out.get("f") instanceof Double);
        assertEquals(1.5, (double) out.get("f"), 0.0001);
    }

    @Test
    public void sanitize_dropsUnsupportedTypes() {
        Map<String, Object> raw = new HashMap<>();
        raw.put("obj", new Object());
        raw.put("keep", true);
        Map<String, Object> out = AnalyticsManager.sanitize(raw);
        assertFalse(out.containsKey("obj"));
        assertTrue(out.containsKey("keep"));
    }

    @Test
    public void sanitize_capsParameterCountAt25() {
        Map<String, Object> raw = new HashMap<>();
        for (int i = 0; i < 40; i++) raw.put("k" + i, i);
        assertEquals(25, AnalyticsManager.sanitize(raw).size());
    }
}