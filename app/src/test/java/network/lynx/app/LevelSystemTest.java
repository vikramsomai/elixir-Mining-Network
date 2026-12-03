package network.lynx.app;

import org.junit.Test;

import static org.junit.Assert.*;

public class LevelSystemTest {

    // ==================== getNewLevel boundary values ====================

    @Test
    public void getNewLevel_coinsExactly1000_returnsLevel3() {
        assertEquals(3, LevelSystem.getNewLevel(1000.0, 0));
    }

    @Test
    public void getNewLevel_coinsExactly500_returnsLevel3() {
        assertEquals(3, LevelSystem.getNewLevel(500.0, 0));
    }

    @Test
    public void getNewLevel_coinsExactly250_returnsLevel2() {
        assertEquals(2, LevelSystem.getNewLevel(250.0, 0));
    }

    @Test
    public void getNewLevel_coinsExactly100_returnsLevel2() {
        assertEquals(2, LevelSystem.getNewLevel(100.0, 0));
    }

    @Test
    public void getNewLevel_coinsExactly1_returnsLevel1() {
        assertEquals(1, LevelSystem.getNewLevel(1.0, 0));
    }

    @Test
    public void getNewLevel_negativeCoins_returnsLevel1() {
        assertEquals(1, LevelSystem.getNewLevel(-100.0, 0));
    }

    @Test
    public void getNewLevel_zeroCoins_returnsLevel1() {
        assertEquals(1, LevelSystem.getNewLevel(0.0, 0));
    }

    // ==================== referrals parameter (currently ignored — bug) ====================

    @Test
    public void getNewLevel_highReferrals_boostsLevel() {
        // With 150 referrals, user should reach level 10 even with low coins
        assertEquals(10, LevelSystem.getNewLevel(50.0, 150));
    }

    @Test
    public void getNewLevel_15Referrals_reachesLevel5() {
        assertEquals(5, LevelSystem.getNewLevel(50.0, 15));
    }

    @Test
    public void getNewLevel_30Referrals_reachesLevel6() {
        assertEquals(6, LevelSystem.getNewLevel(50.0, 30));
    }

    // ==================== getLevelBenefits coverage ====================

    @Test
    public void getLevelBenefits_level1_returnsEncouragement() {
        assertEquals("• Keep going to unlock rewards!", LevelSystem.getLevelBenefits(1));
    }

    @Test
    public void getLevelBenefits_level2_returnsBoostAndBonus() {
        assertEquals("• Boost Speed x1.2\n• Daily Bonus +10%", LevelSystem.getLevelBenefits(2));
    }

    @Test
    public void getLevelBenefits_level3_returnsBoostAndBonus() {
        assertEquals("• Boost Speed x1.5\n• Daily Bonus +20%", LevelSystem.getLevelBenefits(3));
    }

    @Test
    public void getLevelBenefits_level4_returnsBoostAndAdFree() {
        assertEquals("• Boost Speed x2\n• Ad-free Experience", LevelSystem.getLevelBenefits(4));
    }

    @Test
    public void getLevelBenefits_level5_returnsVipAndPremium() {
        assertEquals("• VIP Badge\n• Access to Premium Features", LevelSystem.getLevelBenefits(5));
    }

    @Test
    public void getLevelBenefits_level6_returnsBoostAndSupport() {
        assertEquals("• Boost Speed x2.5\n• Priority Support", LevelSystem.getLevelBenefits(6));
    }

    @Test
    public void getLevelBenefits_level10_returnsVipStatus() {
        assertEquals("• Boost Speed x5\n• Lifetime VIP Status", LevelSystem.getLevelBenefits(10));
    }
}
