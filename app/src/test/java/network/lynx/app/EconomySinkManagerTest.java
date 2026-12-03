package network.lynx.app;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

/** Pure unit tests for {@link EconomySinkManager#validate} sink validation. */
public class EconomySinkManagerTest {

    @Test
    public void sufficientBalance_allows() {
        EconomySinkManager.SinkResult r = EconomySinkManager.validate(
                EconomySinkManager.ItemType.RATE_BOOST_24H, 100.0, false, true);
        assertTrue(r.ok);
        assertEquals(50.0, r.cost, 0.0001);
    }

    @Test
    public void insufficientBalance_blocks() {
        EconomySinkManager.SinkResult r = EconomySinkManager.validate(
                EconomySinkManager.ItemType.RATE_BOOST_7D, 10.0, false, true);
        assertFalse(r.ok);
        assertEquals("insufficient_balance", r.reason);
    }

    @Test
    public void ownedCosmetic_blocks() {
        EconomySinkManager.SinkResult r = EconomySinkManager.validate(
                EconomySinkManager.ItemType.AVATAR_FRAME_FLAME, 500.0, true, true);
        assertFalse(r.ok);
        assertEquals("already_owned", r.reason);
    }

    @Test
    public void squadWarEntry_requiresActiveWar() {
        EconomySinkManager.SinkResult r = EconomySinkManager.validate(
                EconomySinkManager.ItemType.SQUAD_WAR_ENTRY, 500.0, false, false);
        assertFalse(r.ok);
        assertEquals("no_active_war", r.reason);
    }

    @Test
    public void squadWarEntry_allowedWhenActive() {
        EconomySinkManager.SinkResult r = EconomySinkManager.validate(
                EconomySinkManager.ItemType.SQUAD_WAR_ENTRY, 500.0, false, true);
        assertTrue(r.ok);
        assertEquals(100.0, r.cost, 0.0001);
    }

    @Test
    public void nullItem_blocks() {
        EconomySinkManager.SinkResult r = EconomySinkManager.validate(null, 500.0, false, true);
        assertFalse(r.ok);
    }
}
