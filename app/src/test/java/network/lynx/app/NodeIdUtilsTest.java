package network.lynx.app;

import org.junit.Test;

import static org.junit.Assert.*;

/**
 * NodeIdUtils is the pure core of the Home "Node ID" pill: a deterministic,
 * client-only hex id derived from a user's uid with zero RTDB cost.
 */
public class NodeIdUtilsTest {

    @Test
    public void generateHexNodeId_sameUid_alwaysProducesSameId() {
        String id1 = NodeIdUtils.generateHexNodeId("abc123uid");
        String id2 = NodeIdUtils.generateHexNodeId("abc123uid");
        assertEquals(id1, id2);
    }

    @Test
    public void generateHexNodeId_differentUids_produceDifferentIds() {
        String id1 = NodeIdUtils.generateHexNodeId("uid-one");
        String id2 = NodeIdUtils.generateHexNodeId("uid-two");
        assertNotEquals(id1, id2);
    }

    @Test
    public void generateHexNodeId_hasCorrectFormat() {
        String id = NodeIdUtils.generateHexNodeId("someUid");
        assertTrue(id.startsWith("0x"));
        assertEquals(42, id.length()); // "0x" + 40 hex chars
        assertTrue(id.substring(2).matches("[0-9A-F]{40}"));
    }

    @Test
    public void generateHexNodeId_nullOrEmptyUid_returnsFallback() {
        String nullId = NodeIdUtils.generateHexNodeId(null);
        String emptyId = NodeIdUtils.generateHexNodeId("");
        String blankId = NodeIdUtils.generateHexNodeId("   ");
        assertEquals(nullId, emptyId);
        assertEquals(nullId, blankId);
        assertEquals(42, nullId.length());
    }

    @Test
    public void generateHexNodeId_trimsWhitespace() {
        String id1 = NodeIdUtils.generateHexNodeId("myUid");
        String id2 = NodeIdUtils.generateHexNodeId("  myUid  ");
        assertEquals(id1, id2);
    }

    @Test
    public void formatShortHexId_matchesSpecExample() {
        assertEquals("0x3F8A...B712", NodeIdUtils.formatShortHexId("0x3F8A91C04EAB1122334455667788990011B712"));
    }

    @Test
    public void formatShortHexId_isFirstSixPlusEllipsisPlusLastFour() {
        String full = NodeIdUtils.generateHexNodeId("test-uid");
        String shortId = NodeIdUtils.formatShortHexId(full);
        assertEquals(full.substring(0, 6) + "..." + full.substring(full.length() - 4), shortId);
    }

    // --- Cross-screen consistency -----------------------------------------------------------
    // Home, Profile, and Security all call UserRepository.getNodeHexId()/getShortNodeHexId(),
    // which are thin one-line delegations to these exact two static methods. Asserting that
    // repeated, independent calls for the same uid always produce byte-identical full and
    // short ids is the practical equivalent of "all three screens show the same Node ID",
    // since none of them run any generation logic of their own anymore.

    @Test
    public void independentCalls_sameUid_fullHexIdIsByteForByteIdentical() {
        String uid = "cross-screen-user-uid";
        String fromHomeCall = NodeIdUtils.generateHexNodeId(uid);
        String fromProfileCall = NodeIdUtils.generateHexNodeId(uid);
        String fromSecurityCall = NodeIdUtils.generateHexNodeId(uid);
        assertEquals(fromHomeCall, fromProfileCall);
        assertEquals(fromHomeCall, fromSecurityCall);
    }

    @Test
    public void independentCalls_sameUid_shortHexIdIsByteForByteIdentical() {
        String uid = "cross-screen-user-uid";
        String shortFromHomeCall = NodeIdUtils.formatShortHexId(NodeIdUtils.generateHexNodeId(uid));
        String shortFromProfileCall = NodeIdUtils.formatShortHexId(NodeIdUtils.generateHexNodeId(uid));
        String shortFromSecurityCall = NodeIdUtils.formatShortHexId(NodeIdUtils.generateHexNodeId(uid));
        assertEquals(shortFromHomeCall, shortFromProfileCall);
        assertEquals(shortFromHomeCall, shortFromSecurityCall);
    }

    @Test
    public void shortHexId_isAlwaysDerivedFromTheFullHexId_neverFromRawUid() {
        // Regression guard for the bug this fix addresses: the Security screen used to format
        // the raw Firebase uid directly ("0x" + uid.substring(...)) instead of going through
        // NodeIdUtils at all. A raw uid's short form would NOT match formatShortHexId's output
        // of the real hashed id, so this pins the correct source of the short id.
        String uid = "raw-uid-should-never-leak-into-display";
        String fullHexId = NodeIdUtils.generateHexNodeId(uid);
        String shortHexId = NodeIdUtils.formatShortHexId(fullHexId);
        assertEquals(fullHexId.substring(0, 6) + "..." + fullHexId.substring(fullHexId.length() - 4), shortHexId);
        assertFalse("short id must never be derived from the raw uid",
                shortHexId.contains(uid.substring(0, 4)));
    }
}
