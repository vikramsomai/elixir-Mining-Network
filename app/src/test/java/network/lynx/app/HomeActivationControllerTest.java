package network.lynx.app;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

/**
 * Pure unit tests for {@link HomeActivationController#plan(HomeActivationController.ActivationInput)}
 * state transitions (new user vs. returning user). No Android / Firebase deps.
 */
public class HomeActivationControllerTest {

    private HomeActivationController.ActivationInput input(
            boolean onboardingCompleted, boolean firstSessionCelebrated, boolean day1StreakClaimed,
            boolean oneTap, boolean day1Auto, boolean celebration) {
        return new HomeActivationController.ActivationInput(
                onboardingCompleted, firstSessionCelebrated, day1StreakClaimed,
                oneTap, day1Auto, celebration);
    }

    @Test
    public void newUser_showsOnboarding() {
        HomeActivationController.Plan p = HomeActivationController.plan(
                input(false, false, false, true, true, true));
        assertTrue(p.showOnboarding);
    }

    @Test
    public void returningUser_doesNotShowOnboarding() {
        HomeActivationController.Plan p = HomeActivationController.plan(
                input(true, false, false, true, true, true));
        assertFalse(p.showOnboarding);
    }

    @Test
    public void oneTapDisabled_neverShowsOnboarding() {
        HomeActivationController.Plan p = HomeActivationController.plan(
                input(false, false, false, false, true, true));
        assertFalse(p.showOnboarding);
    }

    @Test
    public void day1AutoStreak_grantedWhenEnabledAndNotClaimed() {
        HomeActivationController.Plan p = HomeActivationController.plan(
                input(true, false, false, true, true, true));
        assertTrue(p.autoDay1Streak);
    }

    @Test
    public void day1AutoStreak_skippedWhenAlreadyClaimed() {
        HomeActivationController.Plan p = HomeActivationController.plan(
                input(true, false, true, true, true, true));
        assertFalse(p.autoDay1Streak);
    }

    @Test
    public void celebration_runsOnceWhenEnabledAndNotCelebrated() {
        HomeActivationController.Plan p = HomeActivationController.plan(
                input(true, false, false, true, true, true));
        assertTrue(p.celebrateFirstSession);
    }

    @Test
    public void celebration_skippedWhenAlreadyCelebrated() {
        HomeActivationController.Plan p = HomeActivationController.plan(
                input(true, true, false, true, true, true));
        assertFalse(p.celebrateFirstSession);
    }

    @Test
    public void allFlagsOff_nothingHappens() {
        HomeActivationController.Plan p = HomeActivationController.plan(
                input(false, false, false, false, false, false));
        assertFalse(p.showOnboarding);
        assertFalse(p.autoDay1Streak);
        assertFalse(p.celebrateFirstSession);
    }
}