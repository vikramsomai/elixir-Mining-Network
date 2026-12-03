package network.lynx.app;

import com.google.firebase.database.DataSnapshot;

/**
 * Safe RTDB snapshot readers for legacy v1.0 / partially-migrated user records.
 *
 * Firebase's typed {@code DataSnapshot.getValue(Class)} returns null (never throws) on a
 * type mismatch - e.g. a field written as a Long by an old client read back via
 * {@code getValue(Double.class)}. That null then silently falls through to whatever default
 * the caller happens to pick, which for a balance/rate field is indistinguishable from "this
 * user genuinely has zero" - the "0.00 LYX on legacy accounts" symptom. These helpers coerce
 * across the numeric/boolean/string representations Firebase can actually hand back instead
 * of assuming one exact type, and only fall back to {@code defaultValue} when the field is
 * truly absent or unparseable.
 */
public final class UserDataSanitizer {

    private UserDataSanitizer() {}

    public static double getDoubleSafe(DataSnapshot snapshot, String key, double defaultValue) {
        if (snapshot == null || key == null) return defaultValue;
        return coerceDouble(snapshot.child(key).getValue(), defaultValue);
    }

    public static long getLongSafe(DataSnapshot snapshot, String key, long defaultValue) {
        if (snapshot == null || key == null) return defaultValue;
        return coerceLong(snapshot.child(key).getValue(), defaultValue);
    }

    public static String getStringSafe(DataSnapshot snapshot, String key, String defaultValue) {
        if (snapshot == null || key == null) return defaultValue;
        Object raw = snapshot.child(key).getValue();
        if (raw == null) return defaultValue;
        if (raw instanceof String) {
            String s = (String) raw;
            return s.isEmpty() ? defaultValue : s;
        }
        // A string field that was ever written as a number (rare, but seen on legacy nodes)
        return String.valueOf(raw);
    }

    public static boolean getBooleanSafe(DataSnapshot snapshot, String key, boolean defaultValue) {
        if (snapshot == null || key == null) return defaultValue;
        return coerceBoolean(snapshot.child(key).getValue(), defaultValue);
    }

    /** Overload for callers that already hold the raw Object (e.g. from a Transaction MutableData). */
    public static boolean coerceBoolean(Object raw, boolean defaultValue) {
        if (raw == null) return defaultValue;
        if (raw instanceof Boolean) return (Boolean) raw;
        if (raw instanceof Number) return ((Number) raw).intValue() != 0;
        if (raw instanceof String) {
            String s = ((String) raw).trim();
            if ("true".equalsIgnoreCase(s) || "1".equals(s)) return true;
            if ("false".equalsIgnoreCase(s) || "0".equals(s)) return false;
        }
        return defaultValue;
    }

    /** Overload for callers that already hold the raw Object (e.g. from a Transaction MutableData). */
    public static double coerceDouble(Object raw, double defaultValue) {
        if (raw == null) return defaultValue;
        if (raw instanceof Number) return ((Number) raw).doubleValue();
        if (raw instanceof String) {
            try {
                return Double.parseDouble(((String) raw).trim());
            } catch (NumberFormatException ignored) {
                return defaultValue;
            }
        }
        if (raw instanceof Boolean) return ((Boolean) raw) ? 1.0 : 0.0;
        return defaultValue;
    }

    public static long coerceLong(Object raw, long defaultValue) {
        if (raw == null) return defaultValue;
        if (raw instanceof Number) return ((Number) raw).longValue();
        if (raw instanceof String) {
            try {
                // Tolerate "123.0"-style numeric strings, not just pure integers.
                return (long) Double.parseDouble(((String) raw).trim());
            } catch (NumberFormatException ignored) {
                return defaultValue;
            }
        }
        if (raw instanceof Boolean) return ((Boolean) raw) ? 1L : 0L;
        return defaultValue;
    }
}
