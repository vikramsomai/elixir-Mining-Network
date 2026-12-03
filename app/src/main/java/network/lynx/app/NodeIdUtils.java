package network.lynx.app;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;

/**
 * Deterministic "Node ID" generator — a permanent, zero-cost, client-only hex identifier
 * derived from a user's Firebase uid. Same uid always produces the same id, with zero extra
 * RTDB reads/writes. Display-only: never a crypto/wallet address, per Play policy.
 */
public final class NodeIdUtils {

    private static final String SALT_PREFIX = "lynx_node_v2:";
    private static final String FALLBACK_ID = "0x0000000000000000000000000000000000000000";

    private NodeIdUtils() {}

    /** "0x" + first 40 uppercase hex chars of SHA-256(SALT_PREFIX + uid.trim()). */
    public static String generateHexNodeId(String uid) {
        if (uid == null || uid.trim().isEmpty()) return FALLBACK_ID;
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] hash = digest.digest((SALT_PREFIX + uid.trim()).getBytes(StandardCharsets.UTF_8));
            StringBuilder hex = new StringBuilder(64);
            for (byte b : hash) {
                hex.append(String.format("%02X", b));
            }
            return "0x" + hex.substring(0, 40);
        } catch (NoSuchAlgorithmException e) {
            return FALLBACK_ID;
        }
    }

    /** "0x3F8A...B712" - first 6 chars + "..." + last 4 chars of the full "0x"+40-hex id. */
    public static String formatShortHexId(String fullHexId) {
        if (fullHexId == null || fullHexId.length() < 10) return FALLBACK_ID;
        return fullHexId.substring(0, 6) + "..." + fullHexId.substring(fullHexId.length() - 4);
    }
}
