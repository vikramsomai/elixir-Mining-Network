package network.lynx.app;

import org.junit.Test;

import static org.junit.Assert.*;

/**
 * Safe numeric/boolean coercion used to parse legacy v1.0 / partially-migrated RTDB
 * nodes where a field may have been written as a different numeric type than the
 * current code expects, or may be entirely absent.
 */
public class UserDataSanitizerTest {

    // ==================== coerceDouble ====================

    @Test
    public void coerceDouble_fromLong_coerces() {
        assertEquals(632000.0, UserDataSanitizer.coerceDouble(632000L, -1.0), 0.001);
    }

    @Test
    public void coerceDouble_fromInteger_coerces() {
        assertEquals(42.0, UserDataSanitizer.coerceDouble(42, -1.0), 0.001);
    }

    @Test
    public void coerceDouble_fromDouble_passesThrough() {
        assertEquals(10.5, UserDataSanitizer.coerceDouble(10.5, -1.0), 0.001);
    }

    @Test
    public void coerceDouble_fromNumericString_coerces() {
        assertEquals(99.25, UserDataSanitizer.coerceDouble("99.25", -1.0), 0.001);
    }

    @Test
    public void coerceDouble_fromNull_returnsDefault() {
        assertEquals(-1.0, UserDataSanitizer.coerceDouble(null, -1.0), 0.001);
    }

    @Test
    public void coerceDouble_fromGarbageString_returnsDefault() {
        assertEquals(-1.0, UserDataSanitizer.coerceDouble("not-a-number", -1.0), 0.001);
    }

    @Test
    public void coerceDouble_fromBoolean_coercesToZeroOrOne() {
        assertEquals(1.0, UserDataSanitizer.coerceDouble(true, -1.0), 0.001);
        assertEquals(0.0, UserDataSanitizer.coerceDouble(false, -1.0), 0.001);
    }

    @Test
    public void coerceDouble_legacyBalanceNeverSilentlyDroppedToZero() {
        // A legacy account's balance stored as a Long must never collapse to a
        // "missing field" default of 0 - that's the literal "0.00 LYX" bug.
        Object legacyBalanceAsLong = 1250000L;
        double result = UserDataSanitizer.coerceDouble(legacyBalanceAsLong, 0.0);
        assertEquals(1250000.0, result, 0.001);
        assertNotEquals(0.0, result, 0.001);
    }

    // ==================== coerceLong ====================

    @Test
    public void coerceLong_fromDouble_truncates() {
        assertEquals(42L, UserDataSanitizer.coerceLong(42.9, -1L));
    }

    @Test
    public void coerceLong_fromNumericString_coerces() {
        assertEquals(123L, UserDataSanitizer.coerceLong("123", -1L));
    }

    @Test
    public void coerceLong_fromDecimalString_coerces() {
        assertEquals(123L, UserDataSanitizer.coerceLong("123.0", -1L));
    }

    @Test
    public void coerceLong_fromNull_returnsDefault() {
        assertEquals(-1L, UserDataSanitizer.coerceLong(null, -1L));
    }

    @Test
    public void coerceLong_fromGarbage_returnsDefault() {
        assertEquals(-1L, UserDataSanitizer.coerceLong("nope", -1L));
    }

    // ==================== coerceBoolean ====================

    @Test
    public void coerceBoolean_fromBoolean_passesThrough() {
        assertTrue(UserDataSanitizer.coerceBoolean(true, false));
        assertFalse(UserDataSanitizer.coerceBoolean(false, true));
    }

    @Test
    public void coerceBoolean_fromNumber_treatsNonzeroAsTrue() {
        assertTrue(UserDataSanitizer.coerceBoolean(1L, false));
        assertFalse(UserDataSanitizer.coerceBoolean(0L, true));
    }

    @Test
    public void coerceBoolean_fromString_parsesCommonForms() {
        assertTrue(UserDataSanitizer.coerceBoolean("true", false));
        assertTrue(UserDataSanitizer.coerceBoolean("1", false));
        assertFalse(UserDataSanitizer.coerceBoolean("false", true));
        assertFalse(UserDataSanitizer.coerceBoolean("0", true));
    }

    @Test
    public void coerceBoolean_fromNull_returnsDefault() {
        assertTrue(UserDataSanitizer.coerceBoolean(null, true));
        assertFalse(UserDataSanitizer.coerceBoolean(null, false));
    }
}
