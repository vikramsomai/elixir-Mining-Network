package network.lynx.app;

import org.junit.Test;

import static org.junit.Assert.*;

public class BadgeServiceTest {

    // ==================== evaluateBadges condition logic ====================

    @Test
    public void evaluateBadges_ogLegend_identifiesOGPioneer() {
        BadgeService svc = newTestService();
        svc.evaluateBadges(true, 0, 1, 0, 0, 0, false, false);
        assertTrue(svc.isBadgeUnlockedById("og_pioneer"));
    }

    @Test
    public void evaluateBadges_legacyCoins_identifiesOGPioneer() {
        BadgeService svc = newTestService();
        svc.evaluateBadges(false, 100.0, 1, 0, 0, 0, false, false);
        assertTrue(svc.isBadgeUnlockedById("og_pioneer"));
    }

    @Test
    public void evaluateBadges_noOgLegacy_noOGPioneer() {
        BadgeService svc = newTestService();
        svc.evaluateBadges(false, 0, 1, 0, 0, 0, false, false);
        assertFalse(svc.isBadgeUnlockedById("og_pioneer"));
    }

    @Test
    public void evaluateBadges_season1_identifiesEarlyAdopter() {
        BadgeService svc = newTestService();
        svc.evaluateBadges(false, 0, 1, 0, 0, 0, false, false);
        assertTrue(svc.isBadgeUnlockedById("early_adopter"));
    }

    @Test
    public void evaluateBadges_season2_identifiesEarlyAdopter() {
        BadgeService svc = newTestService();
        svc.evaluateBadges(false, 0, 2, 0, 0, 0, false, false);
        assertTrue(svc.isBadgeUnlockedById("early_adopter"));
    }

    @Test
    public void evaluateBadges_season3_notEarlyAdopter() {
        BadgeService svc = newTestService();
        svc.evaluateBadges(false, 0, 3, 0, 0, 0, false, false);
        assertFalse(svc.isBadgeUnlockedById("early_adopter"));
    }

    @Test
    public void evaluateBadges_season0_notEarlyAdopter() {
        BadgeService svc = newTestService();
        svc.evaluateBadges(false, 0, 0, 0, 0, 0, false, false);
        assertFalse(svc.isBadgeUnlockedById("early_adopter"));
    }

    @Test
    public void evaluateBadges_streak7_identifiesStreak7() {
        BadgeService svc = newTestService();
        svc.evaluateBadges(false, 0, 1, 7, 0, 0, false, false);
        assertTrue(svc.isBadgeUnlockedById("streak_7"));
    }

    @Test
    public void evaluateBadges_streak6_notStreak7() {
        BadgeService svc = newTestService();
        svc.evaluateBadges(false, 0, 1, 6, 0, 0, false, false);
        assertFalse(svc.isBadgeUnlockedById("streak_7"));
    }

    @Test
    public void evaluateBadges_coreCircle5_identifiesCoreCircle5() {
        BadgeService svc = newTestService();
        svc.evaluateBadges(false, 0, 1, 0, 5, 0, false, false);
        assertTrue(svc.isBadgeUnlockedById("core_circle_5"));
    }

    @Test
    public void evaluateBadges_coreCircle4_notCoreCircle5() {
        BadgeService svc = newTestService();
        svc.evaluateBadges(false, 0, 1, 0, 4, 0, false, false);
        assertFalse(svc.isBadgeUnlockedById("core_circle_5"));
    }

    @Test
    public void evaluateBadges_verifiedReferrals10_identifiesSquad10() {
        BadgeService svc = newTestService();
        svc.evaluateBadges(false, 0, 1, 0, 0, 10, false, false);
        assertTrue(svc.isBadgeUnlockedById("squad_10"));
    }

    @Test
    public void evaluateBadges_verifiedReferrals9_notSquad10() {
        BadgeService svc = newTestService();
        svc.evaluateBadges(false, 0, 1, 0, 0, 9, false, false);
        assertFalse(svc.isBadgeUnlockedById("squad_10"));
    }

    @Test
    public void evaluateBadges_isAmbassador_identifiesAmbassador() {
        BadgeService svc = newTestService();
        svc.evaluateBadges(false, 0, 1, 0, 0, 0, true, false);
        assertTrue(svc.isBadgeUnlockedById("ambassador"));
    }

    @Test
    public void evaluateBadges_notAmbassador_noAmbassadorBadge() {
        BadgeService svc = newTestService();
        svc.evaluateBadges(false, 0, 1, 0, 0, 0, false, false);
        assertFalse(svc.isBadgeUnlockedById("ambassador"));
    }

    // ==================== Idempotency ====================

    @Test
    public void evaluateBadges_calledTwice_onlyUnlocksOnce() {
        BadgeService svc = newTestService();
        svc.evaluateBadges(true, 0, 1, 0, 0, 0, false, false);
        svc.evaluateBadges(true, 0, 1, 0, 0, 0, false, false);
        assertEquals(2, svc.getUnlockedCount());
    }

    // ==================== getTotalCount ====================

    @Test
    public void getTotalCount_returnsAllBadges() {
        BadgeService svc = newTestService();
        assertEquals(BadgeService.BadgeType.values().length, svc.getTotalCount());
    }

    @Test
    public void evaluateBadges_tokenTiers_unlockAppropriately() {
        BadgeService svc = newTestService();
        svc.evaluateBadges(false, 0, 3, 0, 0, 0, false, false, 1500.0);
        assertTrue(svc.isBadgeUnlockedById("token_tier_bronze"));
        assertTrue(svc.isBadgeUnlockedById("token_tier_silver"));
        assertTrue(svc.isBadgeUnlockedById("token_tier_gold"));
        assertFalse(svc.isBadgeUnlockedById("token_tier_platinum"));
    }

    @Test
    public void evaluateBadges_emailVerified_identifiesVerifiedEmail() {
        BadgeService svc = newTestService();
        svc.evaluateBadges(false, 0, 1, 0, 0, 0, false, true);
        assertTrue(svc.isBadgeUnlockedById("verified_email"));
    }

    @Test
    public void evaluateBadges_emailNotVerified_noVerifiedEmailBadge() {
        BadgeService svc = newTestService();
        svc.evaluateBadges(false, 0, 1, 0, 0, 0, false, false);
        assertFalse(svc.isBadgeUnlockedById("verified_email"));
    }

    // ==================== Test helper ====================

    private BadgeService newTestService() {
        // BadgeService.getInstance() is now a real singleton (it used to construct a fresh
        // instance on every call, which was itself the double-credit-risk bug fixed elsewhere -
        // see BadgeService's getInstance() doc). Reset it explicitly before each test for
        // isolation. Context is null — FirebaseAuth.getCurrentUser() returns null, so userRef
        // stays null; evaluateBadges must still work without Firebase.
        BadgeService.resetInstance();
        return BadgeService.getInstance(null);
    }
}
