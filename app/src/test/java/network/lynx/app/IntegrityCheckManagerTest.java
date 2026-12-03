package network.lynx.app;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

/** Pure unit tests for {@link IntegrityCheckManager#shouldCheck} scoping. */
public class IntegrityCheckManagerTest {

    @Test
    public void highStakesStagesRequireCheck() {
        assertTrue(IntegrityCheckManager.shouldCheck(IntegrityCheckManager.Stage.ACCOUNT_REGISTRATION));
        assertTrue(IntegrityCheckManager.shouldCheck(IntegrityCheckManager.Stage.REFERRAL_REDEMPTION));
        assertTrue(IntegrityCheckManager.shouldCheck(IntegrityCheckManager.Stage.HIGH_VALUE_REWARD));
    }

    @Test
    public void routineStagesNeverCheck() {
        assertFalse(IntegrityCheckManager.shouldCheck(IntegrityCheckManager.Stage.ROUTINE_SCREEN));
        assertFalse(IntegrityCheckManager.shouldCheck(IntegrityCheckManager.Stage.LEADERBOARD_READ));
    }
}