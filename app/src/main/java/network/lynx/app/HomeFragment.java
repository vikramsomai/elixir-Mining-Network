package network.lynx.app;

import android.app.Dialog;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.LocaleList;
import android.util.Log;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.ProgressBar;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.appcompat.app.AlertDialog;
import androidx.core.app.ActivityCompat;
import androidx.fragment.app.Fragment;

import com.google.android.material.button.MaterialButton;

import com.google.firebase.auth.FirebaseAuth;
import com.google.android.gms.ads.nativead.NativeAd;
import com.google.android.gms.ads.nativead.NativeAdView;

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;

public class HomeFragment extends Fragment {
    private static final String TAG = "HomeFragment";

    // Cached colors (avoid repeated Color.parseColor on main thread)
    private static final int COLOR_DONE = android.graphics.Color.parseColor("#10B981");
    private static final int COLOR_PENDING = android.graphics.Color.parseColor("#94A3B8");
    private static final int COLOR_LIT = android.graphics.Color.parseColor("#FFB800");
    private static final int COLOR_UNLIT = android.graphics.Color.parseColor("#94A3B8");
    private static final int COLOR_LOSS_AVERSION_AMBER = android.graphics.Color.parseColor("#F59E0B");
    private static final String PREFS_NAME = "home_prefs";
    private static final long SESSION_MS = 24L * 60L * 60L * 1000L; // 24h
    private static final double MAX_SESSION_EARNING = 500.0;
    private static final int REQ_NOTIFICATION_PERMISSION = 2002;

    // Views (Swiss-minimalist: Hero 24h Session + 3-item Daily Checklist + Monthly Pool banner)
    private TextView sessionTimer;
    private TextView sessionTimerSubtitle;
    private TextView sessionCardDescription;
    // Balance Hero & Top Dashboard
    private TextView checklistProgress;
    private TextView homeBalanceLifetime;
    private TextView homeBalanceSeason;
    private TextView txtStatusVerified;
    private TextView txtBalanceSubtitle;
    private FrameLayout slot1Circle, slot2Circle, slot3Circle;
    private TextView slot1Badge, slot2Badge, slot3Badge;
    private TextView txtSquadBoostTotalRate;
    private MaterialButton btnHomeInviteSquad;
    private MaterialButton btnClaimStreak;
    private View checklistStep1, checklistStep2;
    private ImageView checklistStep1Icon, checklistStep2Icon;
    private TextView checklistStep1Action, checklistStep2Action;
    private MaterialButton btnStartSession;
    private com.google.android.material.button.MaterialButton btnBoostState;
    private TextView txtBoostInlineNote;
    private TextView boostButtonSubtitle;
    private View boostStateContainer;

    // Phase 1: first-60-second activation (delegated to HomeActivationController)
    private HomeActivationController activationController;
    private View firstSessionCelebrationView;
    private TextView celebrationAmountView;
    private static final String PREFS_HOME = "home_prefs";
    private static final String KEY_FIRST_SESSION_DONE = "home_first_session_done";

    // Ways to Earn cards
    private View earnCardBoost, earnCardStreak, earnCardSquad, earnCardMilestones;

    // Active Season Pill
    private TextView homeSeasonPill;
    private SeasonTimeHelper seasonTimeHelper;

    // Daily Doubling Streak (server-verified via claimDailyStreak Cloud Function)
    private TextView streakCount;
    private TextView txtStreakClaimAmount;
    private TextView txtStreakPreview;
    private TextView txtStreakClaimedStatus;
    private TextView streakLossAversionText;
    private TextView btnStreakWatchAd2x;
    private DailyStreakManager.State currentStreakState = new DailyStreakManager.State(0, 0.0, 0L);
    private boolean streakClaimInFlight = false;
    private final Handler streakCooldownHandler = new Handler(Looper.getMainLooper());
    private Runnable streakCooldownTicker;

    // Share My Streak
    private View shareStreakCard;
    private ImageView shareStreakButton;
    private TextView shareStreakText;

    // Starter Checklist (4-step onboarding)
    private View starterChecklistCard;
    private TextView starterChecklistProgress;
    private View starterStep1, starterStep2, starterStep3, starterStep4;
    private ImageView starterStep1Icon, starterStep2Icon, starterStep3Icon, starterStep4Icon;
    private TextView starterStep1Subtitle, starterStep2Subtitle, starterStep3Subtitle, starterStep4Subtitle;

    // Squad Boost daily progress
    private View squadBoostProgressRow;
    private TextView squadBoostProgressText;

    // Native ad (Home dashboard)
    private View nativeAdHomeContainer;
    private boolean nativeAdHomeLoaded = false;
    private View nativeAdHomeMedia;
    private View nativeAdSecondaryContainer;
    private boolean nativeAdSecondaryLoaded = false;
    private TextView squadBoostLabel;
    private ProgressBar squadBoostProgressBar;

    // Streak Milestone progress
    private View streakMilestoneProgressRow;
    private TextView streakMilestoneProgressText;
    private ProgressBar streakMilestoneProgressBar;

    // Weekly Challenge
    private View cardWeeklyChallenge;
    private TextView txtWeeklyRewardPill;
    private View weeklySegment1, weeklySegment2, weeklySegment3, weeklySegment4, weeklySegment5;
    private TextView txtWeeklyProgressCount, txtWeeklyResetTime;

    // Scroll & Butter-smooth rendering performance
    private androidx.core.widget.NestedScrollView homeScrollView;
    private volatile boolean isUserScrolling = false;
    private volatile boolean pendingUserDataRefresh = false;
    private final Handler scrollIdleHandler = new Handler(Looper.getMainLooper());
    private final Runnable scrollIdleRunnable = () -> {
        isUserScrolling = false;
        flushPendingUserDataRefresh();
    };

    private void flushPendingUserDataRefresh() {
        if (pendingUserDataRefresh && isAdded() && userDataListener != null) {
            pendingUserDataRefresh = false;
            UserRepository.UserProfile u = UserRepository.getInstance().getCurrentUser();
            if (u != null) {
                try { userDataListener.onUserDataChanged(u); } catch (Exception ignored) {}
            }
        }
    }

    // Redundant setText() guards to eliminate measure/layout passes during scroll
    private String lastTimerText = "";
    private String lastTimerSubText = "";
    private String lastLifetimeBalanceText = "";
    private String lastSeasonBalanceText = "";

    // Session timer
    private Handler timerHandler = new Handler();
    private Runnable timerRunnable;
    private int timerTick = 0;
    private int lastSessionUiState = -1;
    private long lastMilestoneUiKey = Long.MIN_VALUE;

    private void setSafeText(TextView tv, String newText) {
        if (tv != null && newText != null) {
            CharSequence current = tv.getText();
            if (current == null || !newText.contentEquals(current)) {
                tv.setText(newText);
            }
        }
    }

    // Real email verification anti-fraud banner
    private View homeEmailVerifyBanner;

    // Maintenance Notice Strip (Remote Config: maintenance_notice_active / maintenance_notice_text)
    private View cardMaintenanceNotice;
    private TextView txtMaintenanceNotice;

    // Top profile header (rounded avatar + name + notification)
    private View homeProfileHeader;
    private androidx.cardview.widget.CardView homeAvatarCard;
    private TextView homeAvatarInitial;
    private TextView homeProfileName;
    private View homeEditProfileIcon;
    private TextView homeProfileHandle;
    private View homeNotificationButton;
    private View homeActionMenuButton;
    private TextView homeNotificationBadge;

    // Live announcement banner (/announcements/banner) + first-run spotlight tour
    private View cardAnnouncementBanner;
    private com.google.firebase.database.DatabaseReference announcementBannerRef;
    private com.google.firebase.database.ValueEventListener announcementBannerListener;
    private SpotlightTourView spotlightTour;
    private int tutorialAttempts = 0;
    private long announcementBannerUpdatedAt = 0L;
    private long latestSquadPublishedAt = 0L;
    private static final String PREF_TUTORIAL_DONE = "tutorial_v2_completed";
    private TextView txtSquadWinnersLivePill;
    private TextView homeNewsNewBadge;
    private com.google.firebase.database.Query squadWeeklyMetaQuery;
    private com.google.firebase.database.Query squadMonthlyMetaQuery;
    private com.google.firebase.database.ValueEventListener squadWeeklyMetaListener;
    private com.google.firebase.database.ValueEventListener squadMonthlyMetaListener;
    private com.google.firebase.database.Query homeLeaderboardQuery;
    private com.google.firebase.database.ValueEventListener homeLeaderboardListener;
    /** Bumped on each load and on detach, so a late reply (Supabase or Firebase) is dropped. */
    private int homeLeaderboardGeneration;
    private com.google.firebase.database.DatabaseReference homeNewsRef;
    private com.google.firebase.database.ValueEventListener homeNewsListener;

    // Daily Boost Milestone (0/5 -> 5/5)
    private View cardBoostMilestone;
    private TextView milestoneProgress;
    private TextView milestoneRemaining;
    private TextView milestoneCooldown;
    private View[] milestoneSegments;
    private MaterialButton btnMilestoneBoost;
    private View cardSpinEarn;
    private TextView spinRemainingPill;
    private View cardNetworkNews;
    private TextView homeNewsTitle;
    private TextView homeNewsSummary;
    private boolean homeNewsLoaded = false;
    private View referralJoinHighlightView;
    private View homeNodeIdPill;
    private TextView homeNodeIdText;
    private ImageView homeNodeIdCopyIcon;
    private final Handler nodeIdCopyResetHandler = new Handler(Looper.getMainLooper());
    private Runnable nodeIdCopyResetRunnable;
    private TextView homeMilestoneRate;
    private String lastHomeMilestoneRateText = "";
    private TextView homeBoostCountdown;
    private View homeSkeletonOverlay;
    // Home badge pill + next-milestone progress
    private View homeBadgePill;
    private ImageView homeBadgeIcon;
    private TextView homeBadgeTitle;
    private View homeMilestoneProgressCard;
    private TextView homeMilestoneLabel;
    private android.widget.ProgressBar homeMilestoneBar;
    private TextView homeRateSummary;
    private long lastBadgeUiKey = Long.MIN_VALUE;

    // Firebase listeners (removed on pause to prevent duplicate registration)
    private UserRepository.UserDataListener userDataListener;

    // Checklist & streak state
    private int checklistCompleted = 0;
    private int streakCountValue = 0;
    private static final String PREFS_CHECKLIST = "checklist_completed";
    private static final String PREFS_STREAK = "streak_count";
    private static final String PREFS_LAST_CLAIM = "last_claim_date";
    private static final String PREFS_CHECKLIST_DATE = "checklist_date";
    // Boost state tracking (max 10/day, UTC midnight reset, 30s cooldown, 24h duration)
    private static final String PREFS_BOOST = "boost_state";
    private static final String KEY_BOOST_DAILY_COUNT = "boost_daily_count";
    private static final String KEY_BOOST_EXPIRES_AT = "boost_expires_at";
    private static final String KEY_BOOST_COOLDOWN_END = "boost_cooldown_end";
    private static final String KEY_BOOST_RESET_DATE = "boost_reset_date";
    private static final int MAX_DAILY_BOOSTS = 10;
    private static final long BOOST_COOLDOWN_MS = 30 * 1000L;
    private static final long BOOST_DURATION_MS = 2L * 60L * 60L * 1000L;

    private int dailyBoostCount = 0;
    private long boostExpiresAt = 0L;
    private long boostCooldownEnd = 0L;
    private Handler boostTimerHandler = new Handler();
    private Runnable boostTimerRunnable;

    // One-time "Rewards → Network" notice flag
    private static final String PREFS_REWARDS_TO_NETWORK = "seen_rewards_to_network_notice";
    private AlertDialog rewardsNoticeDialog;
    // Starter checklist prefs
    private static final String PREFS_STARTER = "starter_checklist";
    private static final String PREFS_STARTER_STEP1 = "starter_step1";
    private static final String PREFS_STARTER_STEP2 = "starter_step2";
    private static final String PREFS_STARTER_STEP3 = "starter_step3";
    private static final String PREFS_STARTER_STEP4 = "starter_step4";
    private static final String PREFS_STARTER_HIDDEN = "starter_hidden";

    @Nullable
    private LiveFeedController liveFeed;

    @Override
    public View onCreateView(@NonNull LayoutInflater inflater, @Nullable ViewGroup container,
                             @Nullable Bundle savedInstanceState) {
        View view = inflater.inflate(R.layout.fragment_home, container, false);
        // Status bar top inset is applied once, at the shared fragment container in
        // MainActivity.setupViews() - applying it again here double-stacked the gap.
        initViews(view);
        setupClickListeners(view);
        loadChecklistProgress();
        reconcileChecklistWithRepository();
        updateChecklistUI();
        homeSkeletonOverlay = view.findViewById(R.id.homeSkeletonOverlay);
        if (homeSkeletonOverlay != null) SkeletonLoader.show(homeSkeletonOverlay);
        if (liveFeed != null) { liveFeed.stop(); }
        liveFeed = new LiveFeedController(view);
        liveFeed.start();
        LiveFeedController.reportCountry(requireContext());
        return view;
    }

    @Override
    public void onStart() {
        super.onStart();
        loadNativeAdHome();
        // The second ad sits far down the feed: load it only once the user scrolls near it.
        // Loading it on every Home visit fetched ads most users never saw (AdMob show rate 21%).
        if (homeScrollView != null) homeScrollView.post(this::maybeLoadNativeAdSecondary);
    }

    /** Loads the second native ad when its slot is within one screen of the visible area. */
    private void maybeLoadNativeAdSecondary() {
        if (nativeAdSecondaryLoaded || nativeAdSecondaryContainer == null || homeScrollView == null
                || homeScrollView.getHeight() == 0 || !isAdded()) return;
        int y = 0;
        View v = nativeAdSecondaryContainer;
        while (v != null && v != homeScrollView) {
            y += v.getTop();
            v = v.getParent() instanceof View ? (View) v.getParent() : null;
        }
        if (v == null) return; // not attached to the scroll view yet
        if (y <= homeScrollView.getScrollY() + 2 * homeScrollView.getHeight()) loadNativeAdSecondary();
    }

    private void loadNativeAdHome() {
        // isHidden(): onStart also fires for a hidden tab; never bind an ad nobody can see.
        if (nativeAdHomeContainer == null || nativeAdHomeLoaded || getContext() == null || isHidden()) return;
        // INVISIBLE (not GONE): a video creative's MediaView SurfaceView must go through a
        // real measure/layout pass at its final position while hidden, or its window-relative
        // bounds lag a frame behind when first revealed — rendering outside the NativeAdView
        // (the "advertiser assets outside native ad view" AdMob's validator flags).
        nativeAdHomeContainer.setVisibility(View.INVISIBLE);
        NativeAdView adView = nativeAdHomeContainer.findViewById(R.id.native_ad_view);
        if (adView == null) return;
        NativeAdManager.getInstance().loadNativeAd(requireContext(),
                NativeAdManager.NATIVE_AD_FEED,
                new NativeAdManager.NativeAdCallback() {
                    @Override
                    public void onAdLoaded(NativeAd nativeAd) {
                        if (!isAdded() || nativeAdHomeContainer == null) return;
                        nativeAdHomeLoaded = true;
                        NativeAdManager.getInstance().populateNativeAdView(nativeAd, adView);
                        nativeAdHomeMedia = adView.findViewById(R.id.ad_media);
                        nativeAdHomeContainer.requestLayout();
                        nativeAdHomeContainer.setVisibility(View.VISIBLE);
                    }
                    @Override
                    public void onAdLoadFailed(String error) {
                        if (nativeAdHomeContainer != null) {
                            nativeAdHomeContainer.setVisibility(View.GONE);
                        }
                    }
                });
    }

    /** Second, independent native ad instance further down the feed (distinct cache key —
     *  see NativeAdManager.loadNativeAd(ctx, adUnitId, cacheKey, callback)). Guarantees a
     *  passive ad impression for users who scroll past the primary earn actions without
     *  tapping anything. */
    private void loadNativeAdSecondary() {
        if (nativeAdSecondaryContainer == null || nativeAdSecondaryLoaded || getContext() == null || isHidden()) return;
        // INVISIBLE (not GONE): see loadNativeAdHome() above — avoids the MediaView
        // SurfaceView position-lag bug that renders a video creative outside the ad view.
        nativeAdSecondaryContainer.setVisibility(View.INVISIBLE);
        NativeAdView adView = nativeAdSecondaryContainer.findViewById(R.id.native_ad_view);
        if (adView == null) return;
        NativeAdManager.getInstance().loadNativeAd(requireContext(),
                NativeAdManager.NATIVE_AD_FEED,
                NativeAdManager.NATIVE_AD_HOME_SECONDARY_KEY,
                new NativeAdManager.NativeAdCallback() {
                    @Override
                    public void onAdLoaded(NativeAd nativeAd) {
                        if (!isAdded() || nativeAdSecondaryContainer == null) return;
                        nativeAdSecondaryLoaded = true;
                        NativeAdManager.getInstance().populateNativeAdView(nativeAd, adView);
                        nativeAdSecondaryContainer.requestLayout();
                        nativeAdSecondaryContainer.setVisibility(View.VISIBLE);
                    }
                    @Override
                    public void onAdLoadFailed(String error) {
                        if (nativeAdSecondaryContainer != null) {
                            nativeAdSecondaryContainer.setVisibility(View.GONE);
                        }
                    }
                });
    }

    @Override
    public void onStop() {
        super.onStop();
    }

    @Override
    public void onResume() {
        super.onResume();
        // Track last active time for inactivity FOMO engine
        UserRepository.getInstance().setLastActiveAt(System.currentTimeMillis());
        refreshUnreadBadge();
        refreshSquadWinnersBadge();

        // TIER 1 (Immediate: First-frame rendering in <16ms):
        populateBalanceUI();
        populateProfileHeader();
        setupBalanceListener();
        updateDailyStreakUI();
        updateWeeklyChallengeUI(WeeklyChallengeManager.getInstance(requireContext()).getCachedStatus());
        updateBoostButtonUI();
        refreshRewardsHubCard();
        startSessionTimer();

        // TIER 2 (Deferred: Post-draw tasks that do not block initial frame draw):
        View fragmentView = getView();
        if (fragmentView != null) {
            fragmentView.post(() -> {
                if (!isAdded() || getContext() == null) return;
                try {
                    SmartReminderScheduler.recordUserActivity(requireContext());
                    SmartReminderScheduler.initChannels(requireContext());
                    loadStreakData();
                    com.google.firebase.auth.FirebaseUser cu = com.google.firebase.auth.FirebaseAuth.getInstance().getCurrentUser();
                    if (cu != null) {
                        WeeklyChallengeManager.getInstance(requireContext()).syncFromFirebase(cu.getUid(), (status, justRewarded) -> {
                            if (isAdded() && getActivity() != null) {
                                getActivity().runOnUiThread(() -> updateWeeklyChallengeUI(status));
                            }
                        });
                    }
                    reconcileChecklistWithRepository();
                    updateChecklistUI();
                    updateSpinRemainingPill();
                    loadNetworkConfig();
                    checkRewardsToNetworkNotice();
                    updateMaintenanceNotice();
                    loadStarterChecklist();
                    loadBoostState();
                    updateMilestoneUI();
                    updateBadgeProgress();
                    checkEmailVerificationOnResume();
                    if (activationController != null) activationController.onHomeReady();
                } catch (Exception e) {
                    Log.w(TAG, "Error running deferred onResume tasks", e);
                }
            });
        }
    }

    /**
     * One-time guided Day-1 flow: pairs the welcome credit with a first 24h
     * session start and a free daily spin. Shown once per install.
     */
    private void showDay1OnboardingIfNeeded() {
        if (getContext() == null) return;
        SharedPreferences prefs = requireContext().getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
        if (prefs.getBoolean("day1_onboarding_complete", false)) return;

        SwissDialogs.confirm(requireActivity(),
                "Welcome to Lynx Network",
                "Start your first 24-hour mining session and claim a free spin to begin earning LYX today.",
                "Start Day 1",
                null,
                true,
                dialog -> {
                    prefs.edit().putBoolean("day1_onboarding_complete", true).apply();
                    DialogUtils.dismissSafe(dialog);
                    startSession();
                    markChecklistStep(1);
                    try {
                        DailySpinBottomSheet.show(getParentFragmentManager());
                    } catch (Exception ignored) {}
                });
    }

    private void checkEmailVerificationOnResume() {
        com.google.firebase.auth.FirebaseUser fbUser = com.google.firebase.auth.FirebaseAuth.getInstance().getCurrentUser();
        if (fbUser == null) return;
        if (fbUser.isEmailVerified()) {
            UserRepository.getInstance().getCurrentUser().emailVerified = true;
            if (homeEmailVerifyBanner != null) homeEmailVerifyBanner.setVisibility(View.GONE);
        } else {
            fbUser.reload().addOnCompleteListener(task -> {
                if (!isAdded()) return;
                if (fbUser.isEmailVerified()) {
                    EmailVerificationHelper.syncVerifiedToDatabase(requireContext(), fbUser.getUid());
                    UserRepository.getInstance().getCurrentUser().emailVerified = true;
                    if (homeEmailVerifyBanner != null) homeEmailVerifyBanner.setVisibility(View.GONE);
                }
            });
        }
    }

    @Override
    public void onHiddenChanged(boolean hidden) {
        super.onHiddenChanged(hidden);
        // Tabs use hide/show (not onPause), so stop timers while hidden to avoid
        // background main-thread work that janks scrolling on other pages.
        if (hidden) {
            stopSessionTimer();
            stopBoostTimer();
            stopStreakCooldownTicker();
            // Tab switching never calls onDestroyView: detach the native ad views so their
            // MediaView video surfaces can't float over the next tab, but keep the loaded
            // ads cached so showing this tab again reuses them instead of a new request.
            detachNativeAdsForHide();
        } else {
            startSessionTimer();
            updateBoostButtonUI();
            updateDailyStreakUI();
            updateMilestoneUI();
            updateBadgeProgress();
            NativeAdManager.getInstance().reattachAdView(nativeAdHomeContainer);
            NativeAdManager.getInstance().reattachAdView(nativeAdSecondaryContainer);
            // Served from NativeAdManager's cache; a new request only if it expired (30 min).
            loadNativeAdHome();
            loadNativeAdSecondary();
        }
    }

    private void detachNativeAdsForHide() {
        NativeAdManager.getInstance().detachAdView(nativeAdHomeContainer);
        NativeAdManager.getInstance().detachAdView(nativeAdSecondaryContainer);
        nativeAdHomeLoaded = false;
        nativeAdHomeMedia = null;
        nativeAdSecondaryLoaded = false;
    }

    @Override
    public void onPause() {
        super.onPause();
        stopSessionTimer();
        stopBoostTimer();
        stopStreakCooldownTicker();
        if (seasonTimeHelper != null) {
            seasonTimeHelper.stopLiveUpdates();
        }
        if (userDataListener != null) {
            UserRepository.getInstance().removeUserDataListener(userDataListener);
            userDataListener = null;
        }
        if (scrollIdleHandler != null) {
            scrollIdleHandler.removeCallbacks(scrollIdleRunnable);
        }
        isUserScrolling = false;
    }

    private void initViews(View view) {
        sessionTimer = view.findViewById(R.id.sessionTimer);
        sessionTimerSubtitle = view.findViewById(R.id.sessionTimerSubtitle);
        // Top profile header
        homeProfileHeader = view.findViewById(R.id.homeProfileHeader);
        homeAvatarCard = view.findViewById(R.id.homeAvatarCard);
        homeAvatarInitial = view.findViewById(R.id.homeAvatarInitial);
        homeProfileName = view.findViewById(R.id.homeProfileName);
        homeEditProfileIcon = view.findViewById(R.id.homeEditProfileIcon);
        homeProfileHandle = view.findViewById(R.id.homeProfileHandle);
        homeNotificationButton = view.findViewById(R.id.homeNotificationButton);
        homeNotificationBadge = view.findViewById(R.id.homeNotificationBadge);
        // Daily Boost Milestone
        cardBoostMilestone = view.findViewById(R.id.cardBoostMilestone);
        milestoneProgress = view.findViewById(R.id.milestoneProgress);
        milestoneRemaining = view.findViewById(R.id.milestoneRemaining);
        milestoneCooldown = view.findViewById(R.id.milestoneCooldown);
        milestoneSegments = new View[]{
                view.findViewById(R.id.milestoneSeg1),
                view.findViewById(R.id.milestoneSeg2),
                view.findViewById(R.id.milestoneSeg3),
                view.findViewById(R.id.milestoneSeg4),
                view.findViewById(R.id.milestoneSeg5)};
        btnMilestoneBoost = view.findViewById(R.id.btnMilestoneBoost);
        homeScrollView = view.findViewById(R.id.homeScrollView);
        if (homeScrollView != null) {
            homeScrollView.setNestedScrollingEnabled(true);
            homeScrollView.setSmoothScrollingEnabled(true);
            homeScrollView.setOnScrollChangeListener((androidx.core.widget.NestedScrollView.OnScrollChangeListener) (v, scrollX, scrollY, oldScrollX, oldScrollY) -> {
                isUserScrolling = true;
                if (!nativeAdSecondaryLoaded) maybeLoadNativeAdSecondary();
                scrollIdleHandler.removeCallbacks(scrollIdleRunnable);
                scrollIdleHandler.postDelayed(scrollIdleRunnable, 250);
            });
        }
        cardSpinEarn = view.findViewById(R.id.cardSpinEarn);
        spinRemainingPill = view.findViewById(R.id.spinRemainingPill);
        cardNetworkNews = view.findViewById(R.id.cardNetworkNews);
        homeNewsTitle = view.findViewById(R.id.homeNewsTitle);
        homeNewsSummary = view.findViewById(R.id.homeNewsSummary);
        homeNewsNewBadge = view.findViewById(R.id.homeNewsNewBadge);
        txtSquadWinnersLivePill = view.findViewById(R.id.txtSquadWinnersLivePill);
        referralJoinHighlightView = view.findViewById(R.id.includeReferralJoinHighlight);
        homeNodeIdPill = view.findViewById(R.id.homeNodeIdPill);
        homeNodeIdText = view.findViewById(R.id.homeNodeIdText);
        homeNodeIdCopyIcon = view.findViewById(R.id.homeNodeIdCopyIcon);
        homeMilestoneRate = view.findViewById(R.id.homeMilestoneRate);
        homeBoostCountdown = view.findViewById(R.id.homeBoostCountdown);
        homeBadgePill = view.findViewById(R.id.homeBadgePill);
        homeBadgeIcon = view.findViewById(R.id.homeBadgeIcon);
        homeBadgeTitle = view.findViewById(R.id.homeBadgeTitle);
        homeMilestoneProgressCard = view.findViewById(R.id.homeMilestoneProgressCard);
        homeMilestoneLabel = view.findViewById(R.id.homeMilestoneLabel);
        homeMilestoneBar = view.findViewById(R.id.homeMilestoneBar);
        homeRateSummary = view.findViewById(R.id.homeRateSummary);
        // Real email verification anti-fraud banner
        homeEmailVerifyBanner = view.findViewById(R.id.homeEmailVerifyBanner);
        cardMaintenanceNotice = view.findViewById(R.id.cardMaintenanceNotice);
        txtMaintenanceNotice = view.findViewById(R.id.txtMaintenanceNotice);
        if (homeEmailVerifyBanner != null) {
            homeEmailVerifyBanner.setOnClickListener(v ->
                    EmailVerificationHelper.showVerificationDialog(requireContext(), () -> {
                        if (homeEmailVerifyBanner != null) {
                            homeEmailVerifyBanner.setVisibility(View.GONE);
                        }
                    }));
        }
        // Balance Hero & Top Dashboard Cards
        checklistProgress = view.findViewById(R.id.checklistProgress);
        homeBalanceLifetime = view.findViewById(R.id.homeBalanceLifetime);
        if (homeBalanceLifetime != null) {
            homeBalanceLifetime.setOnClickListener(v -> {
                if (!isAdded() || isDetached() || isStateSaved()
                        || getActivity() == null || getActivity().isFinishing() || getActivity().isDestroyed()) {
                    return;
                }
                HapticUtil.lightClick(v);
                startActivity(new android.content.Intent(getActivity(), WalletActivity.class));
            });
        }
        homeBalanceSeason = view.findViewById(R.id.homeBalanceSeason);
        txtStatusVerified = view.findViewById(R.id.txtStatusVerified);
        txtBalanceSubtitle = view.findViewById(R.id.txtBalanceSubtitle);
        firstSessionCelebrationView = view.findViewById(R.id.firstSessionCelebration);
        celebrationAmountView = view.findViewById(R.id.celebrationAmount);
        activationController = new HomeActivationController(requireContext(), new HomeActivationController.Host() {
            @Override
            public android.app.Activity activity() {
                return getActivity();
            }

            @Override
            public void startFirstSession() {
                startSession();
            }

            @Override
            public void playBalanceCelebration(double fromBalance, double earned) {
                playFirstSessionCelebration(fromBalance, earned);
            }

            @Override
            public boolean isFirstSession() {
                return !requireContext().getSharedPreferences(PREFS_HOME, Context.MODE_PRIVATE)
                        .getBoolean(KEY_FIRST_SESSION_DONE, false);
            }
        });
        if (txtStatusVerified != null) {
            txtStatusVerified.setOnClickListener(v -> {
                HapticUtil.lightClick(v);
                UserRepository.UserProfile u = UserRepository.getInstance().getCurrentUser();
                if (u == null || !u.emailVerified) {
                    EmailVerificationHelper.showVerificationDialog(requireContext(), () -> {
                        if (homeEmailVerifyBanner != null) {
                            homeEmailVerifyBanner.setVisibility(View.GONE);
                        }
                    });
                }
            });
        }
        // Squad Boost card removed from Home; related views stay null (all usages are null-guarded).
        if (btnHomeInviteSquad != null) {
            btnHomeInviteSquad.setOnClickListener(v -> {
                HapticUtil.lightClick(v);
                switchTab(R.id.navSquad);
            });
        }
        btnClaimStreak = view.findViewById(R.id.btnClaimStreak);
        if (btnClaimStreak != null) {
            btnClaimStreak.setOnClickListener(v -> {
                HapticUtil.lightClick(v);
                claimStreak();
            });
        }
        checklistStep1 = view.findViewById(R.id.checklistStep1);
        checklistStep2 = view.findViewById(R.id.checklistStep2);
        checklistStep1Icon = view.findViewById(R.id.checklistStep1Icon);
        checklistStep2Icon = view.findViewById(R.id.checklistStep2Icon);
        checklistStep1Action = view.findViewById(R.id.checklistStep1Action);
        checklistStep2Action = view.findViewById(R.id.checklistStep2Action);
        btnStartSession = view.findViewById(R.id.btnStartSession);
        btnBoostState = view.findViewById(R.id.btnBoostState);
        txtBoostInlineNote = view.findViewById(R.id.txtBoostInlineNote);
        sessionCardDescription = view.findViewById(R.id.sessionCardDescription);
        boostButtonSubtitle = view.findViewById(R.id.boostButtonSubtitle);
        boostStateContainer = view.findViewById(R.id.boostStateContainer);
        // Ways to Earn cards
        earnCardBoost = view.findViewById(R.id.earnCardBoost);
        earnCardStreak = view.findViewById(R.id.earnCardStreak);
        earnCardSquad = view.findViewById(R.id.earnCardSquad);
        earnCardMilestones = view.findViewById(R.id.earnCardMilestones);

        // Daily Doubling Streak
        streakCount = view.findViewById(R.id.streakCount);
        txtStreakClaimAmount = view.findViewById(R.id.txtStreakClaimAmount);
        txtStreakPreview = view.findViewById(R.id.txtStreakPreview);
        txtStreakClaimedStatus = view.findViewById(R.id.txtStreakClaimedStatus);
        streakLossAversionText = view.findViewById(R.id.streakLossAversionText);
        btnStreakWatchAd2x = view.findViewById(R.id.btnStreakWatchAd2x);
        // Listener must be attached after the lookup above (it was previously set while the
        // field was still null, so the "Watch Ad 2x" streak button did nothing).
        if (btnStreakWatchAd2x != null) {
            btnStreakWatchAd2x.setOnClickListener(v -> {
                HapticUtil.lightClick(v);
                claimStreakAdBonus();
            });
        }

        // Share My Streak
        shareStreakCard = view.findViewById(R.id.shareStreakCard);
        shareStreakButton = view.findViewById(R.id.shareStreakButton);
        shareStreakText = view.findViewById(R.id.shareStreakText);

        // Starter Checklist
        starterChecklistCard = view.findViewById(R.id.starterChecklistCard);
        starterChecklistProgress = view.findViewById(R.id.starterChecklistProgress);
        starterStep1 = view.findViewById(R.id.starterStep1);
        starterStep2 = view.findViewById(R.id.starterStep2);
        starterStep3 = view.findViewById(R.id.starterStep3);
        starterStep4 = view.findViewById(R.id.starterStep4);
        starterStep1Icon = view.findViewById(R.id.starterStep1Icon);
        starterStep2Icon = view.findViewById(R.id.starterStep2Icon);
        starterStep3Icon = view.findViewById(R.id.starterStep3Icon);
        starterStep4Icon = view.findViewById(R.id.starterStep4Icon);
        starterStep1Subtitle = view.findViewById(R.id.starterStep1Subtitle);
        starterStep2Subtitle = view.findViewById(R.id.starterStep2Subtitle);
        starterStep3Subtitle = view.findViewById(R.id.starterStep3Subtitle);
        starterStep4Subtitle = view.findViewById(R.id.starterStep4Subtitle);

        // Squad Boost daily progress
        squadBoostProgressRow = view.findViewById(R.id.squadBoostProgressRow);
        squadBoostProgressText = view.findViewById(R.id.squadBoostProgressText);
        squadBoostLabel = view.findViewById(R.id.squadBoostLabel);
        squadBoostProgressBar = view.findViewById(R.id.squadBoostProgressBar);

        // Card 3: Squad Boost Status Slots & Invite Button
        // Squad Boost card removed from Home; related views stay null (all usages are null-guarded).
        if (btnHomeInviteSquad != null) {
            btnHomeInviteSquad.setOnClickListener(v -> {
                HapticUtil.lightClick(v);
                switchTab(R.id.navSquad);
            });
        }

        // Streak Milestone progress
        streakMilestoneProgressRow = view.findViewById(R.id.streakMilestoneProgressRow);
        streakMilestoneProgressText = view.findViewById(R.id.streakMilestoneProgressText);
        streakMilestoneProgressBar = view.findViewById(R.id.streakMilestoneProgressBar);

        // Active Season Pill
        homeSeasonPill = view.findViewById(R.id.homeSeasonPill);

        // Weekly Challenge
        cardWeeklyChallenge = view.findViewById(R.id.cardWeeklyChallenge);
        txtWeeklyRewardPill = view.findViewById(R.id.txtWeeklyRewardPill);
        weeklySegment1 = view.findViewById(R.id.weeklySegment1);
        weeklySegment2 = view.findViewById(R.id.weeklySegment2);
        weeklySegment3 = view.findViewById(R.id.weeklySegment3);
        weeklySegment4 = view.findViewById(R.id.weeklySegment4);
        weeklySegment5 = view.findViewById(R.id.weeklySegment5);
        txtWeeklyProgressCount = view.findViewById(R.id.txtWeeklyProgressCount);
        txtWeeklyResetTime = view.findViewById(R.id.txtWeeklyResetTime);

        // Native ad (Home dashboard)
        nativeAdHomeContainer = view.findViewById(R.id.nativeAdHome);
        nativeAdSecondaryContainer = view.findViewById(R.id.nativeAdHomeSecondary);
    }

    private void setupClickListeners(View view) {
        // Top profile header: avatar → profile tab, bell → notifications
        if (homeProfileHeader != null) {
            homeProfileHeader.setOnClickListener(v -> {
                HapticUtil.lightClick(v);
                switchTab(R.id.navProfile);
            });
        }
        if (homeEditProfileIcon != null) {
            homeEditProfileIcon.setOnClickListener(v -> {
                HapticUtil.lightClick(v);
                openUsernameEdit();
            });
        }
        if (homeNotificationButton != null) {
            homeNotificationButton.setOnClickListener(v -> {
                HapticUtil.lightClick(v);
                startActivity(new android.content.Intent(requireContext(), NotificationActivity.class));
            });
        }
        if (homeActionMenuButton != null) {
            homeActionMenuButton.setOnClickListener(v -> {
                HapticUtil.lightClick(v);
                showHomeActionMenu(v);
            });
        }
        View actionDailyFlip = view.findViewById(R.id.actionDailyFlip);
        if (actionDailyFlip != null) {
            actionDailyFlip.setOnClickListener(v -> {
                HapticUtil.lightClick(v);
                DailyFlipBottomSheet.show(getParentFragmentManager());
            });
        }
        View cardRewardsHub = view.findViewById(R.id.cardRewardsHub);
        if (cardRewardsHub != null) {
            cardRewardsHub.setOnClickListener(v -> {
                HapticUtil.lightClick(v);
                startActivity(new android.content.Intent(requireContext(), RewardsHubActivity.class));
            });
        }
        cardAnnouncementBanner = view.findViewById(R.id.cardAnnouncementBanner);
        if (cardAnnouncementBanner != null) {
            cardAnnouncementBanner.setOnClickListener(v -> openAnnouncements());
        }
        View cardSquadWinners = view.findViewById(R.id.cardSquadWinners);
        if (cardSquadWinners != null) {
            cardSquadWinners.setOnClickListener(v -> {
                if (!isAdded()) return;
                startActivity(new android.content.Intent(requireContext(), SquadLeaderboardActivity.class));
            });
        }
        attachAnnouncementBanner();
        attachSquadWinnersNewBadge();
        // Called from onCreateView (getView() is still null), so post on the given root.
        view.postDelayed(this::maybeStartTutorial, 1500L);

        View btnLbAll = view.findViewById(R.id.btnHomeLeaderboardAll);
        if (btnLbAll != null) {
            btnLbAll.setOnClickListener(v -> openLeaderboard(LeaderBoardActivity.TAB_GLOBAL));
        }
        View btnLbBadges = view.findViewById(R.id.btnHomeLeaderboardBadges);
        if (btnLbBadges != null) {
            btnLbBadges.setOnClickListener(v -> openLeaderboard(LeaderBoardActivity.TAB_BADGES));
        }
        View cardLb = view.findViewById(R.id.cardHomeLeaderboard);
        if (cardLb != null) {
            cardLb.setOnClickListener(v -> openLeaderboard(LeaderBoardActivity.TAB_GLOBAL));
        }
        loadHomeLeaderboard(view);

        // Tapping the balance opens the Wallet breakdown (it did nothing before).
        View balanceHero = view.findViewById(R.id.cardPrimaryHero);
        if (balanceHero != null) {
            balanceHero.setOnClickListener(v -> {
                HapticUtil.lightClick(v);
                startActivity(new android.content.Intent(requireContext(), WalletActivity.class));
            });
        }

        View actionLedger = view.findViewById(R.id.actionLedger);
        if (actionLedger != null) {
            actionLedger.setOnClickListener(v -> {
                HapticUtil.lightClick(v);
                startActivity(new android.content.Intent(requireContext(), WalletActivity.class));
            });
        }
        View actionSpin = view.findViewById(R.id.actionSpin);
        if (actionSpin != null) {
            actionSpin.setOnClickListener(v -> {
                HapticUtil.lightClick(v);
                DailySpinBottomSheet.show(getParentFragmentManager());
            });
        }
        View actionHowItWorks = view.findViewById(R.id.actionHowItWorks);
        if (actionHowItWorks != null) {
            actionHowItWorks.setOnClickListener(v -> {
                HapticUtil.lightClick(v);
                if (!isAdded()) return;
                startActivity(new android.content.Intent(requireContext(), EconomyGuideActivity.class));
            });
        }
        // Daily Boost Milestone CTA → same voluntary, opt-in 2x boost flow (with ad disclosure)
        if (btnMilestoneBoost != null) {
            btnMilestoneBoost.setOnClickListener(v -> {
                HapticUtil.lightClick(v);
                onBoostClicked();
            });
        }
        // Daily Spin entry
        if (cardSpinEarn != null) {
            cardSpinEarn.setOnClickListener(v -> {
                HapticUtil.lightClick(v);
                DailySpinBottomSheet.show(getParentFragmentManager());
            });
        }
        // Network News & Status entry
        if (cardNetworkNews != null) {
            cardNetworkNews.setOnClickListener(v -> {
                HapticUtil.lightClick(v);
                try {
                    startActivity(new android.content.Intent(requireContext(), NewsFeedActivity.class));
                } catch (Exception e) {
                    showHomeNewsFallback();
                }
            });
        }
        // News card hidden on Home (the Network tab has the same "Lynx ecosystem news" row);
        // skip its /config/news read too.

        if (homeNodeIdPill != null) {
            homeNodeIdPill.setOnClickListener(v -> copyNodeIdToClipboard());
        }
        if (homeNodeIdCopyIcon != null) {
            homeNodeIdCopyIcon.setOnClickListener(v -> copyNodeIdToClipboard());
        }
        if (homeNodeIdText != null) {
            homeNodeIdText.setText(UserRepository.getInstance().getShortNodeHexId());
        }
        // Badge pill / milestone progress → Season & Badges hub
        if (homeBadgePill != null) {
            homeBadgePill.setOnClickListener(v -> {
                HapticUtil.lightClick(v);
                startActivity(new android.content.Intent(requireContext(), SeasonHubActivity.class));
            });
        }
        if (homeMilestoneProgressCard != null) {
            homeMilestoneProgressCard.setOnClickListener(v -> {
                HapticUtil.lightClick(v);
                startActivity(new android.content.Intent(requireContext(), SeasonHubActivity.class));
            });
        }
        // Step 1: mining now only lives on the Mining tab (ad-gated start there)
        if (checklistStep1 != null) {
            checklistStep1.setOnClickListener(v -> {
                HapticUtil.lightClick(v);
                switchTab(R.id.navMining);
            });
        }
        // Step 2: 7-Day Streak (watch rewarded ad)
        if (checklistStep2 != null) {
            checklistStep2.setOnClickListener(v -> {
                HapticUtil.lightClick(v);
                claimStreak();
            });
        }
        // Start 1x Free Session
        if (btnStartSession != null) {
            btnStartSession.setOnClickListener(v -> {
                HapticUtil.lightClick(v);
                if (isSessionCurrentlyActive()) {
                    ToastUtils.showInfo(requireContext(), "24h session is already active");
                    updateSessionStateUI(true, getSessionRemainingMs());
                    return;
                }
                startSession();
            });
        }
        // Watch Ad for 2x Boost (state-driven button)
        if (btnBoostState != null) {
            btnBoostState.setOnClickListener(v -> {
                HapticUtil.lightClick(v);
                onBoostClicked();
            });
        }

        // Ways to Earn: 2x Speed Boost
        if (earnCardBoost != null) {
            earnCardBoost.setOnClickListener(v -> {
                HapticUtil.lightClick(v);
                onBoostClicked();
            });
        }
        // Ways to Earn: Daily Check-In Streak
        if (earnCardStreak != null) {
            earnCardStreak.setOnClickListener(v -> {
                HapticUtil.lightClick(v);
                claimStreak();
            });
        }
        // Ways to Earn: Active Squad Boost → Tab 3
        if (earnCardSquad != null) {
            earnCardSquad.setOnClickListener(v -> {
                HapticUtil.lightClick(v);
                switchTab(R.id.navSquad);
            });
        }
        // Ways to Earn: Pioneer Milestones → bottom sheet
        if (earnCardMilestones != null) {
            earnCardMilestones.setOnClickListener(v -> {
                HapticUtil.lightClick(v);
                showMilestonesBottomSheet();
            });
        }
        // Share My Streak → native share sheet
        if (shareStreakButton != null) {
            shareStreakButton.setOnClickListener(v -> shareMyStreak());
        }
        if (shareStreakCard != null) {
            shareStreakCard.setOnClickListener(v -> shareMyStreak());
        }

        // Starter Checklist Step 1: Set Your Username
        if (starterStep1 != null) {
            starterStep1.setOnClickListener(v -> {
                HapticUtil.lightClick(v);
                markStarterStep(1);
                if (isAdded()) {
                    openUsernameEdit();
                }
            });
        }
        // Starter Checklist Step 2: Start 24h Session
        if (starterStep2 != null) {
            starterStep2.setOnClickListener(v -> {
                HapticUtil.lightClick(v);
                if (btnStartSession != null) btnStartSession.performClick();
            });
        }
        // Starter Checklist Step 3: Join Community
        if (starterStep3 != null) {
            starterStep3.setOnClickListener(v -> {
                HapticUtil.lightClick(v);
                openCommunityLinks();
            });
        }
        // Starter Checklist Step 4: Invite 3 Friends
        if (starterStep4 != null) {
            starterStep4.setOnClickListener(v -> {
                HapticUtil.lightClick(v);
                switchTab(R.id.navSquad);
            });
        }
    }

    private void shareMyStreak() {
        if (getActivity() == null) return;
        String code = currentReferralCode();
        int streak = streakCountValue > 0 ? streakCountValue : 1;
        UserRepository.shareStreak(requireActivity(), streak, (code != null ? code : "LYNX"));
    }

    private String currentReferralCode() {
        SharedPreferences prefs = requireContext().getSharedPreferences("userData", Context.MODE_PRIVATE);
        return prefs.getString("referralCode", null);
    }

    /**
     * Google AdMob policy: disclose that a rewarded ad is about to play and
     * require explicit user confirmation before any ad request is made.
     */
    private void showAdDisclosureDialog(String rewardLabel, Runnable onWatchAd) {
        AdDisclosureDialog.show(getActivity(), rewardLabel, onWatchAd::run);
    }

    private void onBoostClicked() {
        if (getActivity() == null) return;

        // boostExpiresAt/boostCooldownEnd are both written in server time (see activateBoost()) -
        // comparing them against the device's raw clock here let clock drift report "already
        // active"/"cooldown" states that disagreed with the server-time-correct countdown badge
        // and rate calculations elsewhere in this same file.
        long now = AntiCheatValidator.getInstance(requireContext()).getServerTime();

        // Session must be active before boosting
        if (!isSessionCurrentlyActive()) {
            ToastUtils.showInfo(requireContext(), "Start your 24h session first before boosting");
            return;
        }

        // Boost currently active
        if (boostExpiresAt > now) {
            ToastUtils.showInfo(requireContext(), "2x Speed already active • " + formatRemainingTime(boostExpiresAt - now) + " left");
            return;
        }

        // Cooldown active
        if (boostCooldownEnd > now) {
            ToastUtils.showInfo(requireContext(), "Cooldown " + ((boostCooldownEnd - now) / 1000) + "s");
            return;
        }

        // Inline disclosure (no modal) then show the rewarded ad.
        if (txtBoostInlineNote != null) txtBoostInlineNote.setVisibility(View.VISIBLE);
        setBoostButtonLoading(true);
        final Context boostAppCtx = requireContext().getApplicationContext();
        final boolean[] rewardEarned = {false};
        AdManager.getInstance().showRewardedAd(
                getActivity(),
                AdManager.RewardedPlacementType.MINING_BOOST,
                new AdManager.RewardedAdCallback() {
                    @Override public void onAdShowed() {
                        setBoostButtonLoading(false);
                    }
                    @Override public void onRewardEarned(AdManager.RewardedPlacementType placement, double rewardAmount) {
                        rewardEarned[0] = true;
                        if (!isAdded() || getContext() == null) {
                            // Fragment went away during the ad: still grant the earned boost,
                            // but don't touch fragment UI / requireContext() (would crash).
                            DailyBoostMilestoneManager.getInstance(boostAppCtx).onBoostCompleted(boostAppCtx);
                            return;
                        }
                        activateBoost();
                        // The server grants the boost and counts it toward the 5/5 milestone.
                        DailyBoostMilestoneManager.getInstance(requireContext()).onBoostCompleted(requireContext(), () -> {
                            if (!isAdded()) return;
                            boostExpiresAt = UserRepository.getInstance().getCurrentUser().boostExpiresAt;
                            updateBoostButtonUI();
                            updateMilestoneUI();
                        });
                        ToastUtils.showSuccess(requireContext(), "2x Speed Active for 2 Hours");
                    }
                    @Override public void onAdDismissed() {
                        setBoostButtonLoading(false);
                        updateBoostButtonUI();
                        if (!rewardEarned[0] && isAdded()) {
                            ToastUtils.showInfo(requireContext(), "Watch full ad to activate 2x boost");
                        }
                    }
                    @Override public void onAdNotAvailable(String reason) {
                        setBoostButtonLoading(false);
                        if (isAdded()) ToastUtils.showInfo(requireContext(), reason);
                    }
                    @Override public void onAdLoading() {
                        setBoostButtonLoading(true);
                    }
                });
    }

    private void setBoostButtonLoading(boolean loading) {
        if (!isAdded()) return;
        if (loading) {
            if (btnBoostState != null) {
                btnBoostState.setText("Loading Ad...");
                btnBoostState.setEnabled(false);
                btnBoostState.setAlpha(0.7f);
            }
            // btnMilestoneBoost is the button users actually see and tap (btnBoostState is
            // a hidden 0dp compat view) - it previously showed zero feedback while the ad
            // loaded, which is most of why tapping Boost looked like nothing happened.
            if (btnMilestoneBoost != null) {
                btnMilestoneBoost.setText("Loading Ad...");
                btnMilestoneBoost.setEnabled(false);
                btnMilestoneBoost.setAlpha(0.7f);
            }
        } else {
            updateBoostButtonUI();
        }
    }

    /** Copies the full 42-char Node ID (not the shortened display form) to the clipboard. */
    private void copyNodeIdToClipboard() {
        if (getContext() == null) return;
        try {
            String fullHexId = UserRepository.getInstance().getNodeHexId();
            android.content.ClipboardManager clipboard = (android.content.ClipboardManager)
                    requireContext().getSystemService(Context.CLIPBOARD_SERVICE);
            if (clipboard == null) return;
            android.content.ClipData clip = android.content.ClipData.newPlainText("Lynx Node ID", fullHexId);
            clipboard.setPrimaryClip(clip);
            ToastUtils.showInfo(requireContext(), "Node ID copied");
            HapticUtil.lightClick(homeNodeIdPill);

            if (homeNodeIdCopyIcon != null) {
                homeNodeIdCopyIcon.setImageResource(R.drawable.ic_check);
                homeNodeIdCopyIcon.setColorFilter(android.graphics.Color.parseColor("#10B981"));
                if (nodeIdCopyResetRunnable != null) nodeIdCopyResetHandler.removeCallbacks(nodeIdCopyResetRunnable);
                nodeIdCopyResetRunnable = () -> {
                    if (!isAdded() || homeNodeIdCopyIcon == null) return;
                    homeNodeIdCopyIcon.setImageResource(R.drawable.ic_copy);
                    homeNodeIdCopyIcon.clearColorFilter();
                    homeNodeIdCopyIcon.setColorFilter(androidx.core.content.ContextCompat.getColor(requireContext(), R.color.colorPrimary));
                };
                nodeIdCopyResetHandler.postDelayed(nodeIdCopyResetRunnable, 1500L);
            }
        } catch (Exception e) {
            Log.e(TAG, "Error copying Node ID", e);
            if (getContext() != null) ToastUtils.showError(getContext(), "Failed to copy Node ID");
        }
    }

    private void activateBoost() {
        long now = getContext() != null ? AntiCheatValidator.getInstance(getContext()).getServerTime() : System.currentTimeMillis();
        double rateBeforeBoost = computeCurrentEffectiveRate();
        dailyBoostCount++;
        boostCooldownEnd = now + BOOST_COOLDOWN_MS;
        // Optimistic local window for the button; the server (recordBoostAd) writes the real
        // boostExpiresAt and the user listener corrects this if it differs.
        boostExpiresAt = Math.max(boostExpiresAt, now + BoostActivator.BOOST_DURATION_MS);
        saveBoostState();
        updateBoostButtonUI();
        startBoostTimer();
        if (homeMilestoneRate != null) {
            RateChangeAnimator.pulse(homeMilestoneRate, rateBeforeBoost, computeCurrentEffectiveRate(), "%.2f/h");
        }
    }

    /** Same EffectiveRate formula used by the session timer tick - isolated here so
     *  activateBoost() can snapshot the rate immediately before/after the boost write
     *  without touching that tick's own session-accrual-coupled computation. */
    private double computeCurrentEffectiveRate() {
        UserRepository.UserProfile user = UserRepository.getInstance().getCurrentUser();
        if (user == null || getContext() == null) return 0.0;
        double baseRate = EarningFormula.sessionBaseRate(UserRepository.getInstance().getCurrentConfig());
        int maxSquad = user.isAmbassador ? 50 : 10;
        int activeSquad = Math.max(0, Math.min(maxSquad, user.activeReferrals));
        double squadBoost = activeSquad * EarningFormula.SQUAD_BOOST_PER_MEMBER;
        double trustBoost = UserRepository.getInstance().getTrustCircleBoost();
        long serverNow = AntiCheatValidator.getInstance(requireContext()).getServerTime();
        boolean ad2xActive = EarningFormula.isAd2xActive(user.boostExpiresAt, serverNow);
        double milestoneMult = DailyBoostMilestoneManager.getInstance(requireContext())
                .getMultiplier(requireContext(), serverNow);
        return EarningFormula.calculateEffectiveRate(baseRate, user.isOgLegend, trustBoost, squadBoost, ad2xActive) * milestoneMult;
    }

    private void loadBoostState() {
        UserRepository.UserProfile user = UserRepository.getInstance().getCurrentUser();
        dailyBoostCount = user.dailyBoostCount;
        boostExpiresAt = user.boostExpiresAt;
        boostCooldownEnd = 0L;

        // boostExpiresAt is a server timestamp - must be checked against server time, not the
        // device's raw clock, to agree with every other boost-active check in this file.
        long now = getContext() != null
                ? AntiCheatValidator.getInstance(requireContext()).getServerTime()
                : System.currentTimeMillis();
        String todayUtc = getTodayUtcDate();
        String lastReset = getBoostPrefs().getString(KEY_BOOST_RESET_DATE, "");

        // Reset daily count on new UTC day
        if (!todayUtc.equals(lastReset)) {
            dailyBoostCount = 0;
            getBoostPrefs().edit().putString(KEY_BOOST_RESET_DATE, todayUtc).apply();
            saveBoostState();
        }

        // Reset daily count if boost expired
        if (boostExpiresAt > 0 && now >= boostExpiresAt) {
            boostExpiresAt = 0L;
        }

        // If boost expired, clear cooldown too
        if (boostExpiresAt == 0L) {
            boostCooldownEnd = 0L;
        }
    }

    private void saveBoostState() {
        // boostExpiresAt and dailyBoostCount are server-written (economy.js recordBoostAd);
        // nothing to persist here.
    }

    private SharedPreferences getBoostPrefs() {
        return requireContext().getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
    }

    private String getTodayUtcDate() {
        java.text.SimpleDateFormat sdf = new java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.US);
        sdf.setTimeZone(java.util.TimeZone.getTimeZone("UTC"));
        return sdf.format(new java.util.Date());
    }

    private void updateBoostButtonUI() {
        if (!isAdded()) return;
        // Keep the Daily Boost Milestone card (cooldown / remaining) in sync.
        updateMilestoneUI();
        // boostExpiresAt is a server timestamp - checking it against the device's raw clock
        // let clock drift end this method's own timer loop (startBoostTimer/stopBoostTimer)
        // before the real server-time expiry, which would silently stop the new countdown
        // badge early too since it updates inside that same per-second tick.
        long now = getContext() != null ? AntiCheatValidator.getInstance(getContext()).getServerTime() : System.currentTimeMillis();

        // Boost active → countdown
        if (boostExpiresAt > now) {
            if (btnBoostState != null) btnBoostState.setText("2x Active");
            if (boostButtonSubtitle != null) boostButtonSubtitle.setText(formatRemainingTime(boostExpiresAt - now) + " left");
            btnBoostState.setEnabled(false);
            btnBoostState.setAlpha(0.5f);
            if (boostTimerRunnable == null) startBoostTimer();
            return;
        }

        // Cooldown
        if (boostCooldownEnd > now) {
            if (btnBoostState != null) btnBoostState.setText("Cooldown " + Math.max(1, (boostCooldownEnd - now) / 1000) + "s");
            if (boostButtonSubtitle != null) boostButtonSubtitle.setText("Next in " + Math.max(1, (boostCooldownEnd - now) / 1000) + "s");
            btnBoostState.setEnabled(false);
            btnBoostState.setAlpha(0.5f);
            if (boostTimerRunnable == null) startBoostTimer();
            return;
        }

        // Ready
        if (btnBoostState != null) {
            btnBoostState.setText("Watch Ad (2x)");
            btnBoostState.setEnabled(true);
            btnBoostState.setAlpha(1.0f);
        }
        if (txtBoostInlineNote != null && isSessionCurrentlyActive()) {
            txtBoostInlineNote.setVisibility(View.VISIBLE);
        }
        if (boostButtonSubtitle != null) {
            boostButtonSubtitle.setText("2x Speed for 2 Hours");
        }
        stopBoostTimer();
    }

    private void updateMilestoneUI() {
        if (!isAdded() || milestoneProgress == null) return;
        int watched = DailyBoostMilestoneManager.getInstance().getWatchedToday(requireContext());
        int filled = DailyBoostMilestoneLogic.filledSegments(watched);
        boolean complete = DailyBoostMilestoneLogic.isComplete(watched);
        long now = getContext() != null ? AntiCheatValidator.getInstance(getContext()).getServerTime() : System.currentTimeMillis();
        boolean boostActive = boostExpiresAt > now;
        boolean cooling = boostCooldownEnd > now;

        // Only mutate views when the visual state changes — avoids per-second
        // view invalidation that janks scrolling on low-end devices.
        long stateKey = (filled * 1_000_000L)
                + (complete ? 100 : 0)
                + (boostActive ? 2 : 0) + (cooling ? 1 : 0);
        if (stateKey != lastMilestoneUiKey) {
            lastMilestoneUiKey = stateKey;

            milestoneProgress.setText(filled + "/" + DailyBoostMilestoneLogic.TARGET);

            if (milestoneSegments != null) {
                int activeColor = androidx.core.content.ContextCompat.getColor(requireContext(), R.color.colorPrimary);
                int inactiveColor = androidx.core.content.ContextCompat.getColor(requireContext(), R.color.surfaceVariant);
                for (int i = 0; i < milestoneSegments.length; i++) {
                    if (milestoneSegments[i] != null) {
                        milestoneSegments[i].setBackgroundColor(i < filled ? activeColor : inactiveColor);
                    }
                }
            }

            if (milestoneRemaining != null) {
                milestoneRemaining.setText(complete
                        ? "Today's bonus unlocked"
                        : (DailyBoostMilestoneLogic.TARGET - filled) + " boosts to bonus");
            }

            if (btnMilestoneBoost != null) {
                if (complete) {
                    btnMilestoneBoost.setText("Milestone unlocked");
                    btnMilestoneBoost.setEnabled(false);
                    btnMilestoneBoost.setAlpha(0.6f);
                } else if (cooling || boostActive) {
                    btnMilestoneBoost.setEnabled(false);
                    btnMilestoneBoost.setAlpha(0.5f);
                } else {
                    btnMilestoneBoost.setText("Watch Ad • 2x Speed (2h)");
                    btnMilestoneBoost.setEnabled(true);
                    btnMilestoneBoost.setAlpha(1.0f);
                }
            }
        }

        // Cooldown label is the only per-second field; update just this cheap TextView.
        if (milestoneCooldown != null) {
            if (cooling) {
                milestoneCooldown.setText("Next boost in " + Math.max(1, (boostCooldownEnd - now) / 1000) + "s");
                if (milestoneCooldown.getVisibility() != View.VISIBLE) milestoneCooldown.setVisibility(View.VISIBLE);
            } else if (milestoneCooldown.getVisibility() != View.GONE) {
                milestoneCooldown.setVisibility(View.GONE);
            }
        }

        // 2x-active countdown - distinct from milestoneCooldown above (that one tracks the
        // per-watch ad cooldown; this tracks the actual boostExpiresAt rate-doubling window).
        // Also a cheap per-second field, same reasoning as milestoneCooldown.
        if (homeBoostCountdown != null) {
            long remainingMs = boostExpiresAt - now;
            if (remainingMs > 0) {
                long totalSec = remainingMs / 1000;
                String text = String.format(Locale.US, "2x Boost Active · %02d:%02d:%02d",
                        totalSec / 3600, (totalSec % 3600) / 60, totalSec % 60);
                homeBoostCountdown.setText(text);
                if (homeBoostCountdown.getVisibility() != View.VISIBLE) homeBoostCountdown.setVisibility(View.VISIBLE);
            } else if (homeBoostCountdown.getVisibility() != View.GONE) {
                homeBoostCountdown.setVisibility(View.GONE);
            }
        }
    }

    private void updateSquadBoostIndicator(UserRepository.UserProfile user) {
        if (!isAdded()) return;
        int maxSquad = (user != null && user.isAmbassador) ? 50 : 10;
        int activeSquad = user != null ? Math.max(0, Math.min(maxSquad, user.activeReferrals)) : 0;
        if (squadBoostProgressRow != null) squadBoostProgressRow.setVisibility(View.VISIBLE);
        if (squadBoostProgressText != null) {
            squadBoostProgressText.setText(activeSquad + "/" + maxSquad);
        }
        if (squadBoostLabel != null) {
            int boostPct = activeSquad * 5;
            squadBoostLabel.setText("+" + boostPct + "% boost" + ((user != null && user.isAmbassador) ? " (Ambassador)" : ""));
        }
        if (squadBoostProgressBar != null) {
            squadBoostProgressBar.setMax(maxSquad);
            squadBoostProgressBar.setProgress(activeSquad);
        }

        // Update Card 3: 3 Circular Boost Slots (+4% each)
        int slotBoostTotal = Math.min(activeSquad, 3) * 4;
        if (txtSquadBoostTotalRate != null) {
            txtSquadBoostTotalRate.setText("+" + slotBoostTotal + "% Boost");
        }
        int activeAccent = android.graphics.Color.parseColor("#F2542D");
        int inactiveGray = android.graphics.Color.parseColor("#9CA3AF");

        if (slot1Circle != null) {
            slot1Circle.setBackgroundResource(activeSquad >= 1 ? R.drawable.bg_slot_circle_active : R.drawable.bg_slot_circle_empty);
        }
        if (slot1Badge != null) {
            slot1Badge.setTextColor(activeSquad >= 1 ? activeAccent : inactiveGray);
        }

        if (slot2Circle != null) {
            slot2Circle.setBackgroundResource(activeSquad >= 2 ? R.drawable.bg_slot_circle_active : R.drawable.bg_slot_circle_empty);
        }
        if (slot2Badge != null) {
            slot2Badge.setTextColor(activeSquad >= 2 ? activeAccent : inactiveGray);
        }

        if (slot3Circle != null) {
            slot3Circle.setBackgroundResource(activeSquad >= 3 ? R.drawable.bg_slot_circle_active : R.drawable.bg_slot_circle_empty);
        }
        if (slot3Badge != null) {
            slot3Badge.setTextColor(activeSquad >= 3 ? activeAccent : inactiveGray);
        }
    }

    private void startBoostTimer() {
        stopBoostTimer();
        boostTimerRunnable = new Runnable() {
            @Override
            public void run() {
                if (!isAdded() || getView() == null) return;
                // Skip boost UI repaint while scrolling (setText forces a full Home re-measure).
                if (!isUserScrolling) {
                    updateBoostButtonUI();
                }
                // updateBoostButtonUI() may have stopped this timer (boost/cooldown over); only
                // the current runnable may reschedule, or orphaned copies keep ticking forever.
                if (boostTimerRunnable == this && boostTimerHandler != null) {
                    boostTimerHandler.postDelayed(this, 1000);
                }
            }
        };
        if (boostTimerHandler != null) boostTimerHandler.post(boostTimerRunnable);
    }

    private void stopBoostTimer() {
        if (boostTimerRunnable != null) {
            if (boostTimerHandler != null) boostTimerHandler.removeCallbacks(boostTimerRunnable);
            boostTimerRunnable = null;
        }
    }

    // Re-entrancy guard: 4.7 crashed with StackOverflowError inside showDialogSafely, i.e. a
    // dialog.show() call path led back into showDialogSafely. A nested call is dropped instead.
    private boolean isShowingDialog = false;

    /** Show a dialog only while the fragment and host Activity are in a valid UI state. */
    private void showDialogSafely(android.app.Dialog dialog) {
        if (dialog == null || isShowingDialog) return;
        android.app.Activity a = getActivity();
        if (!isAdded() || isDetached() || a == null || a.isFinishing() || a.isDestroyed() || isStateSaved()) {
            return;
        }
        isShowingDialog = true;
        try {
            if (!dialog.isShowing()) {
                dialog.show();
            }
        } catch (Exception | StackOverflowError t) {
            // BadTokenException / IllegalStateException (host went away mid-build) or a
            // StackOverflowError: skip the dialog rather than crash the app.
            Log.w(TAG, "showDialogSafely failed", t);
        } finally {
            isShowingDialog = false;
        }
    }

    private String formatRemainingTime(long ms) {
        long seconds = ms / 1000L;
        long hours = seconds / 3600L;
        long mins = (seconds % 3600L) / 60L;
        long secs = seconds % 60L;
        if (hours > 0) {
            return String.format(Locale.US, "%02d:%02d:%02d", hours, mins, secs);
        }
        return String.format(Locale.US, "%02d:%02d", mins, secs);
    }

    private void claimStreak() {
        if (getActivity() == null || getContext() == null || streakClaimInFlight) return;
        long serverNow = AntiCheatValidator.getInstance(requireContext()).getServerTime();
        if (currentStreakState.cooldownRemainingMs(serverNow) > 0) {
            updateDailyStreakUI();
            return;
        }
        streakClaimInFlight = true;
        updateDailyStreakUI();

        final boolean[] rewardEarned = {false};
        AdManager.getInstance().showRewardedAd(
                getActivity(),
                AdManager.RewardedPlacementType.DAILY_STREAK_CLAIM,
                new AdManager.RewardedAdCallback() {
                    @Override
                    public void onAdShowed() {}

                    @Override
                    public void onRewardEarned(AdManager.RewardedPlacementType placement, double rewardAmount) {
                        rewardEarned[0] = true;
                        if (!isAdded() || getContext() == null) {
                            streakClaimInFlight = false;
                            return;
                        }
                        executeStreakClaim();
                    }

                    @Override
                    public void onAdDismissed() {
                        if (!rewardEarned[0]) {
                            streakClaimInFlight = false;
                            if (isAdded()) {
                                updateDailyStreakUI();
                                ToastUtils.showInfo(requireContext(), "Watch the full ad to claim your daily streak");
                            }
                        }
                    }

                    @Override
                    public void onAdNotAvailable(String reason) {
                        streakClaimInFlight = false;
                        if (isAdded()) {
                            updateDailyStreakUI();
                            String msg = (reason != null && !reason.trim().isEmpty())
                                    ? reason
                                    : "Ad is not ready right now. Please try again shortly.";
                            ToastUtils.showInfo(requireContext(), msg);
                        }
                    }

                    @Override
                    public void onAdLoading() {}
                });
    }

    private void executeStreakClaim() {
        if (getContext() == null) {
            streakClaimInFlight = false;
            return;
        }
        DailyStreakManager.getInstance().claim(requireContext(), new DailyStreakManager.ClaimCallback() {
            @Override
            public void onClaimed(double reward, int newStreak, double nextReward, long nextClaimAt, long expiresAt) {
                if (!isAdded() || getActivity() == null) return;
                requireActivity().runOnUiThread(() -> {
                    if (!isAdded()) return;
                    streakClaimInFlight = false;
                    streakCountValue = newStreak;
                    currentStreakState = new DailyStreakManager.State(newStreak, reward, nextClaimAt - DailyStreakManager.COOLDOWN_MS);
                    UserRepository.UserProfile user = UserRepository.getInstance().getCurrentUser();
                    if (user != null) {
                        user.streakCount = newStreak;
                        user.lastStreakReward = reward;
                        user.lastStreakClaimAt = nextClaimAt - DailyStreakManager.COOLDOWN_MS;
                    }
                    markChecklistStep(2);
                    updateDailyStreakUI();
                    populateBalanceUI();

                    SmartReminderScheduler.cancelStreakReminders(requireContext());
                    SmartReminderScheduler.recordUserActivity(requireContext());
                    SmartReminderScheduler.scheduleStreakExpiryWarning(requireContext(), newStreak, nextReward, expiresAt);

                    ToastUtils.showSuccess(requireContext(), "+" + formatStreakLyx(reward) + " LYX streak bonus • Day " + newStreak);
                });
            }

            @Override
            public void onCooldown(int currentStreak, double nextReward, long nextClaimAt) {
                if (!isAdded() || getActivity() == null) return;
                requireActivity().runOnUiThread(() -> {
                    if (!isAdded()) return;
                    streakClaimInFlight = false;
                    double resolvedLastReward = currentStreakState.lastStreakReward > 0
                            ? currentStreakState.lastStreakReward
                            : (nextReward > 0 ? (nextReward / 2.0) : DailyStreakManager.START_LYX);
                    long lastClaimAt = Math.max(0L, nextClaimAt - DailyStreakManager.COOLDOWN_MS);
                    currentStreakState = new DailyStreakManager.State(currentStreak, resolvedLastReward, lastClaimAt);
                    UserRepository.UserProfile user = UserRepository.getInstance().getCurrentUser();
                    if (user != null) {
                        user.streakCount = currentStreak;
                        user.lastStreakReward = resolvedLastReward;
                        user.lastStreakClaimAt = lastClaimAt;
                    }
                    AntiCheatValidator.getInstance(requireContext()).syncServerOffset(() -> {
                        if (!isAdded() || getActivity() == null) return;
                        requireActivity().runOnUiThread(() -> {
                            if (isAdded()) updateDailyStreakUI();
                        });
                    });
                    updateDailyStreakUI();
                });
            }

            @Override
            public void onError(String reason) {
                if (!isAdded()) return;
                streakClaimInFlight = false;
                updateDailyStreakUI();
                ToastUtils.showInfo(requireContext(), reason);
            }

            @Override
            public void onNeedSession(int currentStreak, double reward) {
                if (!isAdded() || getActivity() == null) return;
                requireActivity().runOnUiThread(() -> {
                    if (!isAdded()) return;
                    streakClaimInFlight = false;
                    updateDailyStreakUI();
                    SwissDialogs.confirm(requireActivity(), "Start mining first",
                            "Your streak reward (+" + formatStreakLyx(reward) + " LYX) unlocks once "
                                    + "today's 24-hour mining session is running.",
                            "Go to Mining", "Later", true, d -> {
                                DialogUtils.dismissSafe(d);
                                android.view.View nav = requireActivity().findViewById(R.id.bottomview);
                                if (nav instanceof com.google.android.material.bottomnavigation.BottomNavigationView) {
                                    ((com.google.android.material.bottomnavigation.BottomNavigationView) nav)
                                            .setSelectedItemId(R.id.navMining);
                                }
                            });
                });
            }
        });
    }

    /** Doubles today's already-claimed streak reward after a completed rewarded ad. */
    private void claimStreakAdBonus() {
        if (getActivity() == null || getContext() == null) return;
        DailyStreakManager.getInstance().requestAdGatedDouble(requireActivity(), new DailyStreakManager.AdBonusCallback() {
            @Override
            public void onBonusClaimed(double bonus) {
                if (!isAdded() || getActivity() == null) return;
                requireActivity().runOnUiThread(() -> {
                    if (!isAdded()) return;
                    if (btnStreakWatchAd2x != null) btnStreakWatchAd2x.setVisibility(View.GONE);
                    populateBalanceUI();
                    ToastUtils.showSuccess(requireContext(), "+" + formatStreakLyx(bonus) + " LYX bonus added");
                });
            }

            @Override
            public void onAlreadyClaimed() {
                if (!isAdded()) return;
                if (btnStreakWatchAd2x != null) btnStreakWatchAd2x.setVisibility(View.GONE);
            }

            @Override
            public void onError(String reason) {
                if (isAdded()) ToastUtils.showInfo(requireContext(), reason);
            }
        });
    }

    private String formatStreakLyx(double amount) {
        return amount == Math.floor(amount) ? String.valueOf((long) amount) : String.valueOf(amount);
    }

    /** Username dialog (was on the removed Account & security screen). */
    private void openUsernameEdit() {
        if (!isAdded()) return;
        UserRepository.UserProfile u = UserRepository.getInstance().getCurrentUser();
        new AccountActions(requireActivity()).editUsername(u != null ? u.username : "", null);
    }

    /** Compact Home card: single read of /config/news cached for 30 minutes to minimize RTDB reads. */
    private void loadHomeNetworkNews() {
        if (homeNewsLoaded || getContext() == null) return;
        SharedPreferences prefs = requireContext().getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
        long cachedAt = prefs.getLong("home_news_cache_at", 0L);
        if (cachedAt > 0L && (System.currentTimeMillis() - cachedAt) < 30 * 60 * 1000L) {
            String t = prefs.getString("home_news_cache_title", null);
            String s = prefs.getString("home_news_cache_summary", null);
            if (t != null && homeNewsTitle != null) homeNewsTitle.setText(t);
            if (s != null && homeNewsSummary != null) homeNewsSummary.setText(s);
            homeNewsLoaded = true;
            return;
        }
        detachHomeNewsListener();

        homeNewsRef = com.google.firebase.database.FirebaseDatabase.getInstance().getReference("config").child("news");
        homeNewsListener = new com.google.firebase.database.ValueEventListener() {
                    @Override
                    public void onDataChange(@NonNull com.google.firebase.database.DataSnapshot snapshot) {
                        if (!isAdded() || getView() == null) return;
                        homeNewsLoaded = true;
                        SharedPreferences p = requireContext().getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
                        if (!snapshot.exists()) {
                            p.edit().putLong("home_news_cache_at", System.currentTimeMillis()).apply();
                            return;
                        }

                        com.google.firebase.database.DataSnapshot latest = null;
                        long latestTime = 0;
                        for (com.google.firebase.database.DataSnapshot child : snapshot.getChildren()) {
                            Object ts = child.child("timestamp").getValue();
                            long t = ts instanceof Number ? ((Number) ts).longValue() : 0;
                            if (t > latestTime) {
                                latestTime = t;
                                latest = child;
                            }
                        }
                        if (latest != null) {
                            Object t = latest.child("title").getValue();
                            Object s = latest.child("summary").getValue();
                            if (t != null && homeNewsTitle != null) homeNewsTitle.setText(t.toString());
                            if (s != null && homeNewsSummary != null) homeNewsSummary.setText(s.toString());
                            p.edit().putLong("home_news_cache_at", System.currentTimeMillis())
                                    .putString("home_news_cache_title", t != null ? t.toString() : null)
                                    .putString("home_news_cache_summary", s != null ? s.toString() : null)
                                    .apply();
                        }
                    }

                    @Override
                    public void onCancelled(@NonNull com.google.firebase.database.DatabaseError error) {
                        Log.e(TAG, "Home network news load cancelled: " + error.getMessage());
                    }
                };
        homeNewsRef.addListenerForSingleValueEvent(homeNewsListener);
    }

    private void detachHomeNewsListener() {
        if (homeNewsRef != null && homeNewsListener != null) {
            homeNewsRef.removeEventListener(homeNewsListener);
        }
        homeNewsRef = null;
        homeNewsListener = null;
    }

    private void showHomeNewsFallback() {
        if (!isAdded() || isDetached() || getContext() == null) return;
        String title = homeNewsTitle != null ? homeNewsTitle.getText().toString() : "Lynx Ecosystem News";
        String body = homeNewsSummary != null ? homeNewsSummary.getText().toString()
                : "Official protocol updates, halving milestones & guides";
        AlertDialog dialog = new androidx.appcompat.app.AlertDialog.Builder(requireContext())
                .setTitle(title)
                .setMessage(body)
                .setCancelable(true)
                .setPositiveButton("Got It", null)
                .create();
        showDialogSafely(dialog);
    }

    private void startSession() {
        if (getContext() != null) {
            if (isSessionCurrentlyActive()) {
                ToastUtils.showInfo(requireContext(), "24h session is already active");
                updateSessionStateUI(true, getSessionRemainingMs());
                return;
            }

            // Contextual POST_NOTIFICATIONS permission request after "Start 24h Cloud Session" tap
            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.TIRAMISU) {
                if (requireContext().checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS)
                        != PackageManager.PERMISSION_GRANTED) {
                    requestPermissions(new String[]{android.Manifest.permission.POST_NOTIFICATIONS},
                            REQ_NOTIFICATION_PERMISSION);
                    return;
                }
            }

            doStartCloudSession();
        }
    }

    /** Starts the 24h cloud session. Never gated on notification permission. */
    private boolean sessionStartInFlight = false;
    // Offline, the start write's callback may not fire until reconnect; don't block taps forever.
    private long sessionStartInFlightAt = 0L;

    private void doStartCloudSession() {
        if (!isAdded() || getContext() == null) return;
        // Double-tap guard: the session only reads as active after the server write returns,
        // so a second tap meanwhile started a second session write (double toasts/notifications).
        if (sessionStartInFlight && System.currentTimeMillis() - sessionStartInFlightAt < 15_000L) return;
        sessionStartInFlight = true;
        sessionStartInFlightAt = System.currentTimeMillis();
        double rateForNewSession = computeCurrentEffectiveRate();
        Context appCtx = requireContext().getApplicationContext();
        UserRepository.getInstance().startNewCloudSession(appCtx, rateForNewSession,
                new UserRepository.SessionStartCallback() {
                    @Override
                    public void onStarted(long newSessionStartAt, long newSessionEndAt, double settledLyx) {
                        sessionStartInFlight = false;
                        DailyMiningActivationManager.getInstance(appCtx).activateDailyMining();
                        MiningSyncManager.getInstance(appCtx).startMining(
                                UserRepository.getInstance().getLiveLifetimeBalance(appCtx));
                        AnalyticsManager.getInstance(appCtx).logSessionStart();
                        SessionNotificationScheduler.scheduleSessionEnd(appCtx);
                        SmartReminderScheduler.recordUserActivity(appCtx);
                        NotificationHelper.getInstance(appCtx).showSessionStarted();

                        if (!isAdded()) return;
                        requireActivity().runOnUiThread(() -> {
                            if (!isAdded()) return;
                            SessionStartGuide.maybeShow(requireActivity());
                            markChecklistStep(1);
                            if (settledLyx > 0) {
                                ToastUtils.showSuccess(requireContext(), "+"
                                        + String.format(java.util.Locale.US, "%.2f", settledLyx)
                                        + " LYX added to your balance · New 24h session started");
                            } else {
                                ToastUtils.showSuccess(requireContext(), "24h rewards session active — 1x rate");
                            }

                            updateSessionStateUI(true, SESSION_MS);
                            startSessionTimer();
                            populateBalanceUI();
                        });
                    }

                    @Override
                    public void onError(Exception e) {
                        sessionStartInFlight = false;
                        Log.e(TAG, "Failed to start new Cloud Session", e);
                        if (isAdded() && getContext() != null) {
                            String msg = e.getMessage();
                            ToastUtils.showError(getContext(), msg != null && !msg.isEmpty()
                                    ? msg : "Could not start session - please try again.");
                        }
                    }
                });
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, @NonNull String[] permissions,
                                           @NonNull int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode == REQ_NOTIFICATION_PERMISSION) {
            boolean granted = grantResults.length > 0
                    && grantResults[0] == PackageManager.PERMISSION_GRANTED;
            if (!granted && getContext() != null) {
                ToastUtils.showInfo(requireContext(), "Notifications disabled. Enable in Settings to receive alerts.");
            }
            // Start the session either way - notifications are optional, mining is not.
            doStartCloudSession();
        }
    }

    private boolean isChecklistStepDone(int step) {
        SharedPreferences prefs = requireContext().getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
        return prefs.getBoolean(PREFS_CHECKLIST + step, false);
    }

    private void loadChecklistProgress() {
        SharedPreferences prefs = requireContext().getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
        checklistCompleted = 0;
        for (int i = 1; i <= 2; i++) {
            if (prefs.getBoolean(PREFS_CHECKLIST + i, false)) checklistCompleted++;
        }
    }

    private void markChecklistStep(int step) {
        if (isChecklistStepDone(step)) return;
        SharedPreferences prefs = requireContext().getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
        prefs.edit().putBoolean(PREFS_CHECKLIST + step, true).apply();
        checklistCompleted = Math.min(2, checklistCompleted + 1);
        updateChecklistUI();
    }

    private void updateChecklistUI() {
        if (checklistProgress != null) {
            checklistProgress.setText(checklistCompleted + "/2");
        }
        int done = COLOR_DONE;
        int pending = COLOR_PENDING;
        boolean step1Done = isChecklistStepDone(1);
        boolean step2Done = isChecklistStepDone(2);
        if (checklistStep1Icon != null) checklistStep1Icon.setColorFilter(step1Done ? done : pending);
        if (checklistStep2Icon != null) checklistStep2Icon.setColorFilter(step2Done ? done : pending);
        if (checklistStep1Action != null) {
            checklistStep1Action.setText(step1Done ? "Completed" : "Start");
            checklistStep1Action.setTextColor(step1Done ? done : COLOR_LIT);
        }
        if (checklistStep2Action != null) {
            checklistStep2Action.setText(step2Done ? "Completed" : "Claim");
            checklistStep2Action.setTextColor(step2Done ? done : COLOR_LIT);
        }
    }

    /**
     * Reconciles the Daily 2-Step Checklist with live UserRepository state:
     * Step 1 done when a 2x boost has been used today; Step 2 done when the
     * streak check-in has been claimed today.
     * Flags are reset at UTC midnight so the checklist starts fresh each day.
     */
    private void reconcileChecklistWithRepository() {
        if (getContext() == null) return;
        UserRepository.UserProfile user = UserRepository.getInstance().getCurrentUser();
        SharedPreferences prefs = requireContext().getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);

        String today = getTodayUtcDate();
        String storedDate = prefs.getString(PREFS_CHECKLIST_DATE, "");

        // Daily reset: clear checklist flags at UTC midnight
        if (!today.equals(storedDate)) {
            prefs.edit()
                    .putBoolean(PREFS_CHECKLIST + 1, false)
                    .putBoolean(PREFS_CHECKLIST + 2, false)
                    .putString(PREFS_CHECKLIST_DATE, today)
                    .apply();
            checklistCompleted = 0;
        }

        long checklistServerNow = AntiCheatValidator.getInstance(requireContext()).getServerTime();
        boolean step1 = user.dailyBoostCount > 0 || user.boostExpiresAt > checklistServerNow || isSessionCurrentlyActive();
        boolean step2 = today.equals(prefs.getString(PREFS_LAST_CLAIM, ""));

        if (step1) prefs.edit().putBoolean(PREFS_CHECKLIST + 1, true).apply();
        if (step2) prefs.edit().putBoolean(PREFS_CHECKLIST + 2, true).apply();
        loadChecklistProgress();
    }

    public boolean isSessionCurrentlyActive() {
        if (getContext() == null) return false;
        return UserRepository.getInstance().isSessionCurrentlyActive(requireContext());
    }

    /**
     * Single source of truth: the stored server-side sessionEndAt vs server time (see
     * UserRepository.getSessionRemainingMs). The previous max() over three independently
     * started timers kept showing "time left" after the real session had already ended.
     */
    public long getSessionRemainingMs() {
        if (getContext() == null) return 0;
        return UserRepository.getInstance().getSessionRemainingMs(requireContext());
    }

    private void updateSessionStateUI(boolean isActive, long remainingMs) {
        if (!isAdded() || btnStartSession == null) return;

        // Only mutate the button/description when the visual state actually changes.
        // This avoids per-second view invalidation that janks scrolling on low-end devices.
        boolean active = isActive && remainingMs > 0;
        // boostExpiresAt is a server timestamp - checking it against the device's raw clock
        // let clock drift disagree with every other boost-active check in this file (e.g.
        // computeCurrentEffectiveRate(), activateBoost(), updateMilestoneUI()), all of which
        // already compare it against server time.
        long sessionUiServerNow = AntiCheatValidator.getInstance(requireContext()).getServerTime();
        boolean boostActive = boostExpiresAt > sessionUiServerNow;
        int stateKey = active ? (boostActive ? 2 : 1) : 0;
        if (stateKey == lastSessionUiState) return;
        lastSessionUiState = stateKey;

        if (active) {
            btnStartSession.setText("Active");
            btnStartSession.setEnabled(false);
            int activeColor = androidx.core.content.ContextCompat.getColor(requireContext(), R.color.success_color);
            int cardBg = androidx.core.content.ContextCompat.getColor(requireContext(), R.color.cardBackground);
            btnStartSession.setTextColor(activeColor);
            btnStartSession.setStrokeColor(android.content.res.ColorStateList.valueOf(activeColor));
            btnStartSession.setBackgroundTintList(android.content.res.ColorStateList.valueOf(cardBg));

            if (sessionCardDescription != null) {
                if (boostActive) {
                    sessionCardDescription.setText("24h Rewards Session Active • 2x Boost Speed Active");
                } else {
                    sessionCardDescription.setText("24h Rewards Session Active • 1x Base Rate");
                }
            }
            markChecklistStep(1);
        } else {
            btnStartSession.setText("Start 24h Free");
            btnStartSession.setEnabled(true);
            int primaryColor = androidx.core.content.ContextCompat.getColor(requireContext(), R.color.textPrimary);
            int borderColor = androidx.core.content.ContextCompat.getColor(requireContext(), R.color.borderColor);
            int cardBg = androidx.core.content.ContextCompat.getColor(requireContext(), R.color.cardBackground);
            btnStartSession.setTextColor(primaryColor);
            btnStartSession.setStrokeColor(android.content.res.ColorStateList.valueOf(borderColor));
            btnStartSession.setBackgroundTintList(android.content.res.ColorStateList.valueOf(cardBg));

            if (sessionCardDescription != null) {
                sessionCardDescription.setText("Start your 24h rewards session for free, or watch an ad to double your speed to 2x.");
            }
        }
    }

    /** Home "Rewards & leagues" card: cached summary now, server refresh at most every 2 min. */
    private void refreshRewardsHubCard() {
        refreshRewardsHubCard(true);
    }

    private void refreshRewardsHubCard(boolean fetch) {
        if (!isAdded() || getView() == null) return;
        android.content.Context ctx = requireContext();
        TextView summary = getView().findViewById(R.id.txtRewardsHubSummary);
        TextView badge = getView().findViewById(R.id.txtRewardsHubBadge);
        String text = EngagementCache.summary(ctx);
        if (summary != null && text != null) summary.setText(text);
        TextView hubTitle = getView().findViewById(R.id.txtRewardsHubTitle);
        String level = EngagementCache.levelLabel(ctx);
        if (hubTitle != null && level != null) hubTitle.setText(level + " · Rewards");
        if (badge != null) badge.setVisibility(EngagementCache.hasSomethingToClaim(ctx) ? View.VISIBLE : View.GONE);
        if (!fetch || EngagementCache.isFresh(ctx)) return;
        EconomyApi.call("getEngagement", new EconomyApi.Callback() {
            @Override
            public void onSuccess(@NonNull java.util.Map<String, Object> result) {
                if (!isAdded()) return;
                EngagementCache.save(requireContext(), result);
                refreshRewardsHubCard(false);
            }

            @Override
            public void onError(@NonNull String message) {
                Log.w(TAG, "getEngagement failed: " + message);
            }
        });
    }

    private void startSessionTimer() {
        stopSessionTimer();
        timerRunnable = new Runnable() {
            @Override
            public void run() {
                if (!isAdded() || getView() == null) return;
                timerTick++;
                long remaining = getSessionRemainingMs();
                boolean isActive = remaining > 0;

                long days = remaining / (24 * 3600 * 1000L);
                long hours = (remaining % (24 * 3600 * 1000L)) / (3600 * 1000L);
                long mins = (remaining % (3600 * 1000L)) / (60 * 1000L);
                long secs = (remaining % (60 * 1000L)) / 1000L;

                if (isActive) {
                    // Defer the countdown repaint while scrolling. A setText invalidates the
                    // whole tall Home column and forces a full measure pass (Davey 1s+), which
                    // is exactly what janks the scroll. Minute granularity also avoids per-second
                    // layout passes when idle.
                    if (!isUserScrolling) {
                        String timerStr = (days > 0) ?
                                String.format(Locale.US, "%02d:%02d", (days * 24) + hours, mins) :
                                String.format(Locale.US, "%02d:%02d", hours, mins);

                        if (!timerStr.equals(lastTimerText)) {
                            setSafeText(sessionTimer, timerStr);
                            lastTimerText = timerStr;
                        }
                    }

                    // During active scrolling/flinging, defer heavy string formatting and balance updates
                    if (!isUserScrolling) {
                        UserRepository.UserProfile user = UserRepository.getInstance().getCurrentUser();
                        if (user != null) {
                            long elapsedMs = Math.min(SESSION_MS, Math.max(0, SESSION_MS - remaining));
                            double baseRate = EarningFormula.sessionBaseRate(UserRepository.getInstance().getCurrentConfig());
                            int maxSquad = user.isAmbassador ? 50 : 10;
                            int activeSquad = Math.max(0, Math.min(maxSquad, user.activeReferrals));
                            double squadBoost = activeSquad * EarningFormula.SQUAD_BOOST_PER_MEMBER;
                            double trustBoost = UserRepository.getInstance().getTrustCircleBoost();
                            long tickServerNow = AntiCheatValidator.getInstance(requireContext()).getServerTime();
                            boolean ad2xActive = EarningFormula.isAd2xActive(user.boostExpiresAt, tickServerNow);
                            double milestoneMult = DailyBoostMilestoneManager.getInstance(requireContext())
                                    .getMultiplier(requireContext(), tickServerNow);
                            double effectiveRatePerHour = EarningFormula.calculateEffectiveRate(
                                    baseRate, user.isOgLegend, trustBoost, squadBoost, ad2xActive) * milestoneMult;

                            // The "+X.XXX LYX" figure must match exactly what claimSessionRewards() will
                            // actually pay for THIS session - the rate frozen at session start
                            // (sessionEffectiveRate), not today's live boost state. Showing the
                            // live-recomputed rate here used to make the ticking number drift from (and
                            // sometimes exceed, sometimes undershoot) the eventual credited amount
                            // whenever a boost activated/expired mid-session - exactly the "sometimes
                            // 1000, sometimes 800" symptom. effectiveRatePerHour above (today's live rate)
                            // is still shown separately in the rate label, which legitimately reflects
                            // "your rate right now" rather than "this session's locked-in payout."
                            double sessionAccrued = UserRepository.getInstance().getLiveSessionAccrued(requireContext());

                            if (homeMilestoneRate != null) {
                                double sessionRate = UserRepository.getInstance().getCurrentSessionRate(requireContext());
                                String rateStr = String.format(Locale.US, "%.2f/h",
                                        sessionRate > 0 ? sessionRate : effectiveRatePerHour);
                                if (!rateStr.equals(lastHomeMilestoneRateText)) {
                                    homeMilestoneRate.setText(rateStr);
                                    lastHomeMilestoneRateText = rateStr;
                                }
                            }

                            if (timerTick % 5 == 0) {
                                if (homeBalanceLifetime != null && getContext() != null) {
                                    String lifeStr = String.format(Locale.US, "%,.2f LYX", UserRepository.getInstance().getLiveLifetimeBalance(getContext()));
                                    if (!lifeStr.equals(lastLifetimeBalanceText)) {
                                        setSafeText(homeBalanceLifetime, lifeStr);
                                        lastLifetimeBalanceText = lifeStr;
                                    }
                                }
                                if (homeBalanceSeason != null && getContext() != null) {
                                    String seaStr = String.format(Locale.US, "%,.2f LYX", UserRepository.getInstance().getLiveSeasonCoins(getContext()));
                                    if (!seaStr.equals(lastSeasonBalanceText)) {
                                        setSafeText(homeBalanceSeason, seaStr);
                                        lastSeasonBalanceText = seaStr;
                                    }
                                }
                                updateBadgeProgress();
                            }
                            String subStr = UserRepository.getInstance().isSessionMaxReached(getContext())
                                    ? String.format(Locale.US, "Resets in %02d:%02d:%02d • +%.0f LYX (session max reached)", hours, mins, secs, sessionAccrued)
                                    : String.format(Locale.US, "Resets in %02d:%02d:%02d • +%.3f LYX", hours, mins, secs, sessionAccrued);
                            if (!subStr.equals(lastTimerSubText)) {
                                setSafeText(sessionTimerSubtitle, subStr);
                                lastTimerSubText = subStr;
                            }
                        } else {
                            String resetStr = "Session resets in " + (days > 0 ? (days + "d " + hours + "h") : (hours + "h " + mins + "m"));
                            if (!resetStr.equals(lastTimerSubText)) {
                                setSafeText(sessionTimerSubtitle, resetStr);
                                lastTimerSubText = resetStr;
                            }
                        }
                    }
                } else {
                    if (!"00:00".equals(lastTimerText)) {
                        setSafeText(sessionTimer, "00:00");
                        lastTimerText = "00:00";
                    }
                    String doneStr = "Session complete — start a new 24h session";
                    if (!doneStr.equals(lastTimerSubText)) {
                        setSafeText(sessionTimerSubtitle, doneStr);
                        lastTimerSubText = doneStr;
                    }
                    // Auto-credit the finished session (no-op unless ended & unsettled).
                    claimSessionRewards(0L);
                    // Keep the balance hero live after the session ends too (it used to only
                    // refresh inside the active branch, freezing at the last pre-end value).
                    if (!isUserScrolling && timerTick % 5 == 0 && getContext() != null) {
                        String lifeStr = String.format(Locale.US, "%,.2f LYX", UserRepository.getInstance().getLiveLifetimeBalance(getContext()));
                        if (homeBalanceLifetime != null && !lifeStr.equals(lastLifetimeBalanceText)) {
                            setSafeText(homeBalanceLifetime, lifeStr);
                            lastLifetimeBalanceText = lifeStr;
                        }
                        String seaStr = String.format(Locale.US, "%,.2f LYX", UserRepository.getInstance().getLiveSeasonCoins(getContext()));
                        if (homeBalanceSeason != null && !seaStr.equals(lastSeasonBalanceText)) {
                            setSafeText(homeBalanceSeason, seaStr);
                            lastSeasonBalanceText = seaStr;
                        }
                    }
                }

                // The active->ended transition must flip the card even if the user happens to
                // be scrolling at that second; otherwise only skip the per-tick repaint.
                boolean stateFlipped = (lastSessionUiState != 0) != isActive;
                if (!isUserScrolling || stateFlipped) {
                    updateSessionStateUI(isActive, remaining);
                }
                if (timerHandler != null) {
                    timerHandler.postDelayed(this, 1000);
                }
            }
        };
        if (timerHandler != null) {
            timerHandler.post(timerRunnable);
        }
    }

    private void stopSessionTimer() {
        if (timerRunnable != null) {
            if (timerHandler != null) timerHandler.removeCallbacks(timerRunnable);
            timerRunnable = null;
        }
    }

    /** Refreshes the Daily Spin card's "X/5 Left" pill from DailySpinManager's server state. */
    private void updateSpinRemainingPill() {
        if (!isAdded() || getContext() == null || spinRemainingPill == null) return;
        DailySpinManager.getInstance().getSpinState(requireContext(), state -> {
            if (!isAdded() || getActivity() == null) return;
            requireActivity().runOnUiThread(() -> {
                if (!isAdded() || spinRemainingPill == null) return;
                spinRemainingPill.setText(state.spinsRemaining() + "/" + DailySpinManager.TOTAL_SPINS_PER_DAY + " Left");
            });
        });
    }

    /**
     * Claim session rewards: calculate earned LYX via the shared earning formula,
     * atomically increment both totalcoins and seasonCoins, clear/reset session
     * state, and refresh UI immediately.
     *
     * EffectiveRate = BaseRate * (1 + OG_Boost + CoreCircle_Boost + ActiveSquad_Boost) * Ad2xMultiplier
     */
    private void claimSessionRewards(long ignoredExpectedStartAt) {
        if (getContext() == null) return;
        // Delegates to the single authoritative, exactly-once settlement path. It's a cheap
        // no-op unless the stored session has ended and hasn't been credited yet, and it also
        // runs without this screen (user snapshot listener / MiningSyncManager expiry), so the
        // credit no longer depends on Home being open or on starting a new session.
        UserRepository.getInstance().settleExpiredSessionIfDue(requireContext(), (sessionStart, creditedLyx) -> {
            if (!isAdded() || getContext() == null) return;
            if (activationController != null) activationController.onFirstSessionClaimed(creditedLyx);
            com.google.firebase.auth.FirebaseUser cu = com.google.firebase.auth.FirebaseAuth.getInstance().getCurrentUser();
            if (cu != null) {
                WeeklyChallengeManager.getInstance(requireContext()).syncFromFirebase(cu.getUid(), (status, justRewarded) -> {
                    if (isAdded() && getActivity() != null) {
                        getActivity().runOnUiThread(() -> updateWeeklyChallengeUI(status));
                    }
                });
            }
            ToastUtils.showSuccess(getContext(), "+" + String.format(java.util.Locale.US, "%.2f", creditedLyx) + " LYX auto-credited");
            InAppReviewHelper.requestReviewIfEligible(getActivity(), "session_claim");
            populateBalanceUI();
            updateBoostButtonUI();
            if (getView() != null) {
                com.google.android.material.snackbar.Snackbar.make(getView(),
                                "Session complete — share your rate card?", com.google.android.material.snackbar.Snackbar.LENGTH_LONG)
                        .setAction("Share", v -> {
                            if (getActivity() == null || getContext() == null) return;
                            ShareCardGenerator.share(getContext(), ShareCardGenerator.buildRateCardData(getContext()));
                        })
                        .show();
            }
        });
    }

    private void switchTab(int itemId) {
        if (getActivity() instanceof MainActivity) {
            ((MainActivity) getActivity()).switchTab(itemId);
        }
    }

    // ====================================================================
    // Active Season Pill (from SeasonTimeHelper)
    // ====================================================================

    // ====================================================================
    // Network Milestone Halving Config
    // ====================================================================

    private void loadNetworkConfig() {
        seasonTimeHelper = new SeasonTimeHelper(requireContext());
        seasonTimeHelper.startLiveUpdates((currentSeason, seasonStartAt, seasonEndAt, nextSeasonStartsAt, remainingMs) -> {
            if (!isAdded()) return;
            SimpleDateFormat sdf = new SimpleDateFormat("MMM d", Locale.US);
            if (homeSeasonPill != null) {
                homeSeasonPill.setVisibility(View.VISIBLE);
                String range = sdf.format(new Date(seasonStartAt)) + " – " + sdf.format(new Date(seasonEndAt));
                homeSeasonPill.setText("Season " + currentSeason + " • " + range + " • " + SeasonTimeHelper.formatRemaining(remainingMs));
            }
            if (txtBalanceSubtitle != null) {
                String seasonName = currentSeason == 1 ? "Origins" : (currentSeason == 2 ? "Genesis" : "Expansion");
                double earned = UserRepository.getInstance().getLiveSeasonCoins(requireContext());
                txtBalanceSubtitle.setText("Season " + currentSeason + " " + seasonName
                        + " • " + String.format(Locale.US, "%,.2f", earned) + " LYX earned");
            }
        }, 1000L);
    }

    // ====================================================================
    // Balance Hero: Lifetime + Active Season
    // ====================================================================

    private void updateBadgeProgress() {
        if (!isAdded() || homeBadgeTitle == null) return;
        double t = UserRepository.getInstance().getLiveLifetimeBalance();
        String[] titles = BadgeTiers.TITLES;
        double[] th = BadgeTiers.THRESHOLDS;
        int[] icons = BadgeTiers.ICONS;

        int cur = 0;
        for (int i = 0; i < th.length; i++) if (t >= th[i]) cur = i;
        int next = cur + 1;
        int pct;
        String label;
        if (next < th.length) {
            double span = th[next] - th[cur];
            pct = span <= 0 ? 100 : (int) Math.max(0, Math.min(100,
                    ((t - th[cur]) / span) * 100));
            label = "Next Badge: " + titles[next] + " • " + (long) t + " / "
                    + (long) th[next] + " LYX (" + pct + "%)";
        } else {
            pct = 100;
            label = "Top Tier: Legend • " + (long) t + " LYX";
        }

        long key = cur * 100000L + pct;

        // Rate multiplier summary + streak day (momentum for active users).
        // Updated every tick (cheap single TextView) so boost/streak changes reflect.
        if (homeRateSummary != null) {
            UserRepository.UserProfile u = UserRepository.getInstance().getCurrentUser();
            double mult;
            int streakDay = 0;
            long serverNowForRateSummary = AntiCheatValidator.getInstance(requireContext()).getServerTime();
            boolean ad2xActive = EarningFormula.isAd2xActive(boostExpiresAt, serverNowForRateSummary);
            if (u != null) {
                int maxSquad = u.isAmbassador ? 50 : 10;
                int activeSquad = Math.max(0, Math.min(maxSquad, u.activeReferrals));
                double squadBoost = activeSquad * EarningFormula.SQUAD_BOOST_PER_MEMBER;
                double trustBoost = UserRepository.getInstance().getTrustCircleBoost();
                mult = EarningFormula.calculateEffectiveRate(1.0, u.isOgLegend, trustBoost, squadBoost, ad2xActive);
                streakDay = u.streakCount;
            } else {
                mult = ad2xActive ? 2.0 : 1.0;
            }
            mult *= DailyBoostMilestoneManager.getInstance().getMultiplier(requireContext(), serverNowForRateSummary);
            homeRateSummary.setText("Rate " + String.format(Locale.US, "%.2f", mult)
                    + "x • Day " + streakDay + " streak");
        }

        if (key == lastBadgeUiKey) return;
        lastBadgeUiKey = key;

        homeBadgeTitle.setText(titles[cur]);
        if (homeBadgeIcon != null) {
            homeBadgeIcon.setImageResource(icons[cur]);
            homeBadgeIcon.setImageTintList(androidx.core.content.ContextCompat.getColorStateList(
                    requireContext(), R.color.colorPrimary));
        }
        if (homeMilestoneLabel != null) homeMilestoneLabel.setText(label);
        if (homeMilestoneBar != null) homeMilestoneBar.setProgress(pct);
    }

    // ── Announcements banner + unread badge ──────────────────────────────────────────────

    private void openAnnouncements() {
        if (!isAdded() || getActivity() == null) return;
        startActivity(new android.content.Intent(requireContext(), AnnouncementsActivity.class));
    }

    private void attachAnnouncementBanner() {
        if (cardAnnouncementBanner == null || announcementBannerListener != null) return;
        announcementBannerRef = com.google.firebase.database.FirebaseDatabase.getInstance()
                .getReference("announcements").child("banner");
        announcementBannerListener = new com.google.firebase.database.ValueEventListener() {
            @Override
            public void onDataChange(@NonNull com.google.firebase.database.DataSnapshot snap) {
                if (!isAdded() || getView() == null || cardAnnouncementBanner == null) return;
                boolean enabled = Boolean.TRUE.equals(snap.child("enabled").getValue(Boolean.class));
                boolean livePublished = AnnouncementStore.isLivePublishedSnapshot(snap, BuildConfig.DEBUG);
                Object title = snap.child("title").getValue();
                if (!enabled || !livePublished || title == null) {
                    if (BuildConfig.DEBUG) {
                        showDebugTestBanner();
                    } else {
                        cardAnnouncementBanner.setVisibility(View.GONE);
                    }
                    return;
                }
                Object tag = snap.child("tag").getValue();
                Object sub = snap.child("subtitle").getValue();
                long updatedAt = AnnouncementStore.toLong(snap.child("updatedAt").getValue());
                announcementBannerUpdatedAt = updatedAt;
                TextView tTag = cardAnnouncementBanner.findViewById(R.id.announcementBannerTag);
                TextView tTitle = cardAnnouncementBanner.findViewById(R.id.announcementBannerTitle);
                TextView tSub = cardAnnouncementBanner.findViewById(R.id.announcementBannerSubtitle);
                View dot = cardAnnouncementBanner.findViewById(R.id.announcementBannerDot);
                tTag.setText(tag != null ? tag.toString() : "Season 2");
                tTitle.setText(title.toString());
                tSub.setText(sub != null ? sub.toString() : "Tap to read community updates");
                tSub.setVisibility(View.VISIBLE);
                dot.setVisibility(updatedAt > AnnouncementStore.getLastSeen(requireContext()) ? View.VISIBLE : View.GONE);
                cardAnnouncementBanner.setVisibility(View.VISIBLE);
                refreshUnreadBadge();
        refreshSquadWinnersBadge();
            }

            @Override
            public void onCancelled(@NonNull com.google.firebase.database.DatabaseError error) {
                Log.w(TAG, "Announcement banner unavailable: " + error.getMessage());
                if (cardAnnouncementBanner != null) cardAnnouncementBanner.setVisibility(View.GONE);
            }
        };
        announcementBannerRef.addValueEventListener(announcementBannerListener);
    }

    private void showDebugTestBanner() {
        if (!isAdded() || cardAnnouncementBanner == null) return;
        TextView tTag = cardAnnouncementBanner.findViewById(R.id.announcementBannerTag);
        TextView tTitle = cardAnnouncementBanner.findViewById(R.id.announcementBannerTitle);
        TextView tSub = cardAnnouncementBanner.findViewById(R.id.announcementBannerSubtitle);
        View dot = cardAnnouncementBanner.findViewById(R.id.announcementBannerDot);
        if (tTag != null) tTag.setText("Season 2");
        if (tTitle != null) tTitle.setText("Season 2 Community Events & Winners");
        if (tSub != null) {
            tSub.setText("Tap to view official updates on X & Telegram");
            tSub.setVisibility(View.VISIBLE);
        }
        if (dot != null) dot.setVisibility(View.VISIBLE);
        cardAnnouncementBanner.setVisibility(View.VISIBLE);
    }

    private void detachAnnouncementBanner() {
        if (announcementBannerRef != null && announcementBannerListener != null) {
            announcementBannerRef.removeEventListener(announcementBannerListener);
        }
        announcementBannerRef = null;
        announcementBannerListener = null;
    }

    /** Unread notifications + new announcements -> Home bell count and bottom-nav Home badge. */
    void refreshUnreadBadge() {
        if (!isAdded() || getContext() == null) return;
        // The banner dot uses the same "last seen" value, which the Announcements page updates.
        if (cardAnnouncementBanner != null) {
            View dot = cardAnnouncementBanner.findViewById(R.id.announcementBannerDot);
            if (dot != null) {
                dot.setVisibility(announcementBannerUpdatedAt > AnnouncementStore.getLastSeen(requireContext())
                        ? View.VISIBLE : View.GONE);
            }
        }
        AnnouncementStore.countUnread(requireContext(), unread -> {
            if (!isAdded() || getView() == null) return;
            if (homeNotificationBadge != null) {
                homeNotificationBadge.setText(unread > 9 ? "9+" : String.valueOf(unread));
                homeNotificationBadge.setVisibility(unread > 0 ? View.VISIBLE : View.GONE);
            }
            if (homeNewsNewBadge != null) {
                homeNewsNewBadge.setVisibility(unread > 0 ? View.VISIBLE : View.GONE);
            }
            if (cardAnnouncementBanner != null) {
                View dot = cardAnnouncementBanner.findViewById(R.id.announcementBannerDot);
                if (dot != null) {
                    boolean showNew = unread > 0 || announcementBannerUpdatedAt > AnnouncementStore.getLastSeen(requireContext());
                    dot.setVisibility(showNew ? View.VISIBLE : View.GONE);
                }
            }
            if (getActivity() instanceof MainActivity) {
                ((MainActivity) getActivity()).setHomeBadgeCount(unread);
            }
        });
    }

    private void attachSquadWinnersNewBadge() {
        if (txtSquadWinnersLivePill == null || getContext() == null) return;
        SharedPreferences prefs = requireContext().getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
        long checkedAt = prefs.getLong("squad_meta_checked_at", 0L);
        if (checkedAt > 0L && (System.currentTimeMillis() - checkedAt) < 10 * 60 * 1000L) {
            latestSquadPublishedAt = Math.max(latestSquadPublishedAt, prefs.getLong("squad_meta_latest_ts", 0L));
            refreshSquadWinnersBadge();
            return;
        }
        detachSquadWinnersNewBadge();
        squadWeeklyMetaQuery = com.google.firebase.database.FirebaseDatabase.getInstance()
                .getReference("leaderboard").child("weekly")
                .orderByChild("publishedAt").limitToLast(1);
        squadWeeklyMetaListener = createSquadPublishedListener();
        squadWeeklyMetaQuery.get()
                .addOnSuccessListener(squadWeeklyMetaListener::onDataChange)
                .addOnFailureListener(e -> {});

        squadMonthlyMetaQuery = com.google.firebase.database.FirebaseDatabase.getInstance()
                .getReference("leaderboard").child("monthly")
                .orderByChild("publishedAt").limitToLast(1);
        squadMonthlyMetaListener = createSquadPublishedListener();
        squadMonthlyMetaQuery.get()
                .addOnSuccessListener(squadMonthlyMetaListener::onDataChange)
                .addOnFailureListener(e -> {});
    }

    private com.google.firebase.database.ValueEventListener createSquadPublishedListener() {
        return new com.google.firebase.database.ValueEventListener() {
            @Override
            public void onDataChange(@NonNull com.google.firebase.database.DataSnapshot snap) {
                if (!isAdded() || getView() == null || getContext() == null) return;
                for (com.google.firebase.database.DataSnapshot p : snap.getChildren()) {
                    if (!AnnouncementStore.isLivePublishedSnapshot(p, BuildConfig.DEBUG)) continue;
                    long ts = AnnouncementStore.toLong(p.child("publishedAt").getValue());
                    if (ts > latestSquadPublishedAt) {
                        latestSquadPublishedAt = ts;
                    }
                }
                requireContext().getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).edit()
                        .putLong("squad_meta_checked_at", System.currentTimeMillis())
                        .putLong("squad_meta_latest_ts", latestSquadPublishedAt)
                        .apply();
                refreshSquadWinnersBadge();
            }

            @Override
            public void onCancelled(@NonNull com.google.firebase.database.DatabaseError error) {}
        };
    }

    private void refreshSquadWinnersBadge() {
        if (!isAdded() || getContext() == null || txtSquadWinnersLivePill == null) return;
        boolean hasNew = latestSquadPublishedAt > AnnouncementStore.getSquadLastSeen(requireContext());
        txtSquadWinnersLivePill.setText(hasNew ? "NEW" : "LIVE");
    }

    private void detachSquadWinnersNewBadge() {
        if (squadWeeklyMetaQuery != null && squadWeeklyMetaListener != null) {
            squadWeeklyMetaQuery.removeEventListener(squadWeeklyMetaListener);
        }
        if (squadMonthlyMetaQuery != null && squadMonthlyMetaListener != null) {
            squadMonthlyMetaQuery.removeEventListener(squadMonthlyMetaListener);
        }
        squadWeeklyMetaQuery = null;
        squadWeeklyMetaListener = null;
        squadMonthlyMetaQuery = null;
        squadMonthlyMetaListener = null;
    }

    // ── First-run spotlight tour ──────────────────────────────────────────────────────────

    private void scheduleTutorial(long delayMs) {
        View root = getView();
        if (root == null) return;
        root.postDelayed(this::maybeStartTutorial, delayMs);
    }

    private void maybeStartTutorial() {
        if (!isAdded() || getView() == null || getActivity() == null || spotlightTour != null) return;
        if (isHidden() || isStateSaved()) return;
        SharedPreferences prefs = requireContext().getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
        if (prefs.getBoolean(PREF_TUTORIAL_DONE, false)) return;
        // Wait (bounded) for the loading skeleton to go away so targets have real positions.
        if (homeSkeletonOverlay != null && homeSkeletonOverlay.getVisibility() == View.VISIBLE
                && tutorialAttempts++ < 10) {
            scheduleTutorial(800L);
            return;
        }

        final android.app.Activity act = requireActivity();
        java.util.List<SpotlightTourView.Step> steps = new java.util.ArrayList<>();
        steps.add(new SpotlightTourView.Step(
                () -> act.findViewById(R.id.navMining),
                "Start your 24h session",
                "Tap the Mining tab to start your 24h session & earn LYX all day.",
                null));
        steps.add(new SpotlightTourView.Step(
                () -> getView() != null ? getView().findViewById(R.id.cardDailyStreak) : null,
                "Daily streak",
                "Claim your daily streak while your session is active.",
                () -> scrollHomeTo(R.id.cardDailyStreak)));
        steps.add(new SpotlightTourView.Step(
                () -> act.findViewById(R.id.navSquad),
                "Build your squad",
                "Invite active friends to boost your LYX rate.",
                null));
        steps.add(new SpotlightTourView.Step(
                () -> {
                    if (getView() == null) return null;
                    View banner = getView().findViewById(R.id.cardAnnouncementBanner);
                    return banner != null && banner.getVisibility() == View.VISIBLE
                            ? banner : getView().findViewById(R.id.homeNotificationButton);
                },
                "Announcements",
                "Check Season 2 events & community updates here.",
                () -> { if (homeScrollView != null) homeScrollView.smoothScrollTo(0, 0); }));

        spotlightTour = SpotlightTourView.show(act, steps, skipped -> {
            spotlightTour = null;
            if (getContext() != null) {
                getContext().getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                        .edit().putBoolean(PREF_TUTORIAL_DONE, true).apply();
            }
            if (isAdded() && homeScrollView != null) homeScrollView.smoothScrollTo(0, 0);
        });
    }

    private void scrollHomeTo(int viewId) {
        if (homeScrollView == null || getView() == null) return;
        View target = getView().findViewById(viewId);
        if (target == null) return;
        // Offset relative to the scroll content, centring the target on screen.
        int y = 0;
        View v = target;
        while (v != null && v != homeScrollView) {
            y += v.getTop();
            v = v.getParent() instanceof View ? (View) v.getParent() : null;
        }
        int centred = Math.max(0, y - (homeScrollView.getHeight() - target.getHeight()) / 2);
        homeScrollView.smoothScrollTo(0, centred);
    }

    private void openLeaderboard(int tab) {
        if (!isAdded() || getActivity() == null) return;
        startActivity(new android.content.Intent(requireContext(), LeaderBoardActivity.class)
                .putExtra(LeaderBoardActivity.EXTRA_TAB, tab));
    }

    /** Home leaderboard card: top 3 all-time miners with a 10-minute local TTL cache. */
    private void loadHomeLeaderboard(View root) {
        final android.widget.LinearLayout rows = root.findViewById(R.id.homeLeaderboardRows);
        final TextView loading = root.findViewById(R.id.homeLeaderboardLoading);
        if (rows == null || getContext() == null) return;

        SharedPreferences prefs = requireContext().getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
        long cachedAt = prefs.getLong("home_lb_cache_at", 0L);
        String cachedJson = prefs.getString("home_lb_cache_json", null);
        if (cachedJson != null && (System.currentTimeMillis() - cachedAt) < 10 * 60 * 1000L) {
            try {
                org.json.JSONArray arr = new org.json.JSONArray(cachedJson);
                rows.removeAllViews();
                for (int i = 0; i < arr.length(); i++) {
                    org.json.JSONObject o = arr.getJSONObject(i);
                    rows.addView(buildHomeLeaderboardRow(i + 1, o.getString("n"), o.getDouble("c")));
                }
                if (loading != null) loading.setVisibility(arr.length() == 0 ? View.VISIBLE : View.GONE);
                return;
            } catch (Exception ignored) {}
        }

        detachHomeLeaderboardListener();
        final int generation = ++homeLeaderboardGeneration;
        PublicProfilesSource.top("totalcoins", 20, new PublicProfilesSource.Callback() {
                    @Override
                    public void onRows(@NonNull java.util.List<PublicProfilesSource.Row> profileRows, @NonNull String source) {
                        if (generation != homeLeaderboardGeneration) return;
                        if (!isAdded() || getContext() == null || getView() == null) return;
                        java.util.List<Object[]> list = new java.util.ArrayList<>();
                        java.util.Set<String> seenUids = new java.util.HashSet<>();
                        for (PublicProfilesSource.Row u : profileRows) {
                            String uid = u.uid;
                            if (!seenUids.add(uid)) continue;
                            double total = u.num("totalcoins");
                            double legacy = u.num("legacyCoinsSnapshot");
                            double season = u.num("seasonCoins");
                            if (season <= 0) season = u.num("seasonLyx");
                            double c = Math.max(total, legacy + season);
                            if (c <= 0) continue;
                            String name = u.str("username");
                            if (name == null || name.isEmpty()) name = "Lynx Member";
                            list.add(new Object[]{name, c});
                        }
                        java.util.Collections.sort(list, (a, b) -> Double.compare((double) b[1], (double) a[1]));
                        rows.removeAllViews();
                        org.json.JSONArray cacheArr = new org.json.JSONArray();
                        int n = Math.min(3, list.size());
                        for (int i = 0; i < n; i++) {
                            String nm = (String) list.get(i)[0];
                            double val = (double) list.get(i)[1];
                            rows.addView(buildHomeLeaderboardRow(i + 1, nm, val));
                            try {
                                cacheArr.put(new org.json.JSONObject().put("n", nm).put("c", val));
                            } catch (Exception ignored) {}
                        }
                        requireContext().getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).edit()
                                .putLong("home_lb_cache_at", System.currentTimeMillis())
                                .putString("home_lb_cache_json", cacheArr.toString())
                                .apply();
                        if (loading != null) {
                            if (n == 0) loading.setText("No miners yet. Start mining to take #1.");
                            loading.setVisibility(n == 0 ? View.VISIBLE : View.GONE);
                        }
                    }

                    @Override
                    public void onError(@NonNull String message) {
                        if (generation != homeLeaderboardGeneration) return;
                        if (loading != null && isAdded()) loading.setText("Leaderboard unavailable. Tap View all.");
                    }
                });
    }

    private void detachHomeLeaderboardListener() {
        homeLeaderboardGeneration++;
        if (homeLeaderboardQuery != null && homeLeaderboardListener != null) {
            homeLeaderboardQuery.removeEventListener(homeLeaderboardListener);
        }
        homeLeaderboardQuery = null;
        homeLeaderboardListener = null;
    }

    private View buildHomeLeaderboardRow(int rank, String name, double coins) {
        android.content.Context ctx = requireContext();
        float d = getResources().getDisplayMetrics().density;
        android.widget.LinearLayout row = new android.widget.LinearLayout(ctx);
        row.setOrientation(android.widget.LinearLayout.HORIZONTAL);
        row.setGravity(android.view.Gravity.CENTER_VERTICAL);
        row.setPadding(0, (int) (8 * d), 0, (int) (8 * d));

        TextView rankTv = new TextView(ctx);
        rankTv.setText("#" + rank);
        rankTv.setTextColor(androidx.core.content.ContextCompat.getColor(ctx, rank == 1 ? R.color.colorPrimary : R.color.textSecondary));
        rankTv.setTextSize(13);
        rankTv.setLayoutParams(new android.widget.LinearLayout.LayoutParams((int) (32 * d), ViewGroup.LayoutParams.WRAP_CONTENT));
        row.addView(rankTv);

        ImageView badge = new ImageView(ctx);
        int tier = BadgeTiers.tierFor(coins);
        badge.setImageResource(BadgeTiers.ICONS[tier]);
        badge.setImageTintList(androidx.core.content.ContextCompat.getColorStateList(ctx, R.color.colorPrimary));
        badge.setContentDescription(BadgeTiers.TITLES[tier] + " badge");
        android.widget.LinearLayout.LayoutParams bLp = new android.widget.LinearLayout.LayoutParams((int) (18 * d), (int) (18 * d));
        bLp.setMarginEnd((int) (8 * d));
        badge.setLayoutParams(bLp);
        row.addView(badge);

        TextView nameTv = new TextView(ctx);
        nameTv.setText("@" + name);
        nameTv.setTextColor(androidx.core.content.ContextCompat.getColor(ctx, R.color.textPrimary));
        nameTv.setTextSize(14);
        nameTv.setSingleLine(true);
        nameTv.setEllipsize(android.text.TextUtils.TruncateAt.END);
        android.widget.LinearLayout.LayoutParams nameLp = new android.widget.LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        nameLp.setMarginEnd((int) (6 * d));
        nameTv.setLayoutParams(nameLp);
        row.addView(nameTv);

        TextView tierTv = new TextView(ctx);
        tierTv.setText(BadgeTiers.TITLES[tier]);
        tierTv.setTextColor(androidx.core.content.ContextCompat.getColor(ctx, R.color.textSecondary));
        tierTv.setTextSize(11);
        android.widget.LinearLayout.LayoutParams tierLp = new android.widget.LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        tierLp.setMarginEnd((int) (8 * d));
        tierTv.setLayoutParams(tierLp);
        row.addView(tierTv);

        TextView coinsTv = new TextView(ctx);
        coinsTv.setText(LeaderBoardAdapter.formatNumber(coins) + " LYX");
        coinsTv.setTextColor(androidx.core.content.ContextCompat.getColor(ctx, R.color.textPrimary));
        coinsTv.setTextSize(13);
        row.addView(coinsTv);
        return row;
    }

    private void showHomeActionMenu(View anchor) {
        try {
            android.widget.PopupMenu popup = new android.widget.PopupMenu(requireContext(), anchor);
            popup.getMenu().add(0, 9, 1, "Announcements");
            popup.getMenu().add(0, 10, 1, "Squad Leaderboard & Winners");
            popup.getMenu().add(0, 3, 2, "LYX Wallet");
            popup.getMenu().add(0, 7, 3, "My Ledger");
            popup.getMenu().add(0, 6, 4, "Seasons");
            popup.getMenu().add(0, 8, 5, "Whitepaper & Roadmap");
            popup.getMenu().add(0, 4, 6, "Refresh");
            popup.getMenu().add(0, 5, 7, "How It Works & Features");
            popup.setOnMenuItemClickListener(item -> {
                if (!isAdded() || isDetached() || isStateSaved()
                        || getActivity() == null || getActivity().isFinishing() || getActivity().isDestroyed()) {
                    return false;
                }
                switch (item.getItemId()) {
                    case 9:
                        openAnnouncements();
                        return true;
                    case 10:
                        startActivity(new android.content.Intent(requireContext(), SquadLeaderboardActivity.class));
                        return true;
                    case 3:
                        startActivity(new android.content.Intent(requireContext(), WalletActivity.class));
                        return true;
                    case 7:
                        startActivity(new android.content.Intent(requireContext(), LedgerActivity.class));
                        return true;
                    case 8:
                        ExternalLinkHelper.showComingSoonDialog(
                                getActivity(),
                                "Whitepaper & Roadmap",
                                "Coming soon. Our official Whitepaper, Litepaper, and Roadmap will be published here shortly.");
                        return true;
                    case 6:
                        startActivity(new android.content.Intent(requireContext(), SeasonHubActivity.class));
                        return true;
                    case 5:
                        startActivity(new android.content.Intent(requireContext(), EconomyGuideActivity.class));
                        return true;
                    case 4:
                        populateProfileHeader();
                        if (homeBalanceLifetime != null) {
                            homeBalanceLifetime.setText(String.format(Locale.US, "%,.2f LYX",
                                    UserRepository.getInstance().getLiveLifetimeBalance()));
                        }
                        if (homeBalanceSeason != null) {
                            homeBalanceSeason.setText(String.format(Locale.US, "%,.2f LYX",
                                    UserRepository.getInstance().getLiveSeasonCoins()));
                        }
                        android.widget.Toast.makeText(requireContext(), "Refreshed", android.widget.Toast.LENGTH_SHORT).show();
                        return true;
                    default:
                        return false;
                }
            });
            popup.show();
        } catch (Exception e) {
            android.util.Log.w("HomeFragment", "Action menu error", e);
        }
    }

    private void populateProfileHeader() {
        if (!isAdded() || homeProfileName == null) return;
        UserRepository.UserProfile user = UserRepository.getInstance().getCurrentUser();
        String username = user != null ? user.username : null;
        com.google.firebase.auth.FirebaseUser fuser = com.google.firebase.auth.FirebaseAuth.getInstance().getCurrentUser();
        if (username == null || username.trim().isEmpty()) {
            if (fuser != null) {
                username = UserRepository.generateFallbackUsername(fuser.getEmail(), fuser.getUid());
            } else {
                username = "lynx_user";
            }
        }
        final String displayName = username.trim();
        // Full name from the sign-in account (e.g. "Vikram Somai") when it differs from the
        // username; the @handle line below always shows the username.
        String fullName = fuser != null ? fuser.getDisplayName() : null;
        boolean useFull = fullName != null && !fullName.trim().isEmpty()
                && !fullName.trim().equalsIgnoreCase(displayName);
        homeProfileName.setText(useFull ? capitalizeWords(fullName.trim()) : displayName);
        String cleanHandle = displayName.toLowerCase(Locale.US).replaceAll("\\s+", "_");
        homeProfileHandle.setText("@" + cleanHandle);
        String initial = displayName.isEmpty() ? "L" : displayName.substring(0, 1).toUpperCase(Locale.US);
        homeAvatarInitial.setText(initial);
    }

    private static String capitalizeWords(String s) {
        StringBuilder sb = new StringBuilder();
        for (String w : s.split("\\s+")) {
            if (w.isEmpty()) continue;
            if (sb.length() > 0) sb.append(' ');
            sb.append(Character.toUpperCase(w.charAt(0))).append(w.substring(1));
        }
        return sb.toString();
    }

    private void populateBalanceUI() {
        UserRepository.UserProfile user = UserRepository.getInstance().getCurrentUser();
        double liveLifetime = UserRepository.getInstance().getLiveLifetimeBalance();
        double liveSeason = UserRepository.getInstance().getLiveSeasonCoins();
        if (homeBalanceLifetime != null) {
            homeBalanceLifetime.setText(String.format(Locale.US, "%,.2f LYX", liveLifetime));
        }
        if (homeBalanceSeason != null) {
            homeBalanceSeason.setText(String.format(Locale.US, "%,.2f LYX", liveSeason));
        }
        // Keep the timer's redundant-setText caches in sync with what's now on screen.
        lastLifetimeBalanceText = String.format(Locale.US, "%,.2f LYX", liveLifetime);
        lastSeasonBalanceText = String.format(Locale.US, "%,.2f LYX", liveSeason);
        boolean verified = user != null && user.emailVerified;
        com.google.firebase.auth.FirebaseUser fbUser = com.google.firebase.auth.FirebaseAuth.getInstance().getCurrentUser();
        if (fbUser != null && fbUser.isEmailVerified()) {
            verified = true;
            if (user != null) user.emailVerified = true;
        }
        if (homeEmailVerifyBanner != null) {
            homeEmailVerifyBanner.setVisibility(verified ? View.GONE : View.VISIBLE);
        }
        if (txtStatusVerified != null) {
            txtStatusVerified.setText(verified ? "Verified" : "Unverified");
            txtStatusVerified.setTextColor(androidx.core.content.ContextCompat.getColor(txtStatusVerified.getContext(),
                    verified ? R.color.textPrimary : R.color.textTertiary));
            // Quiet hairline tag for both states; coral stays reserved for the key figure.
            txtStatusVerified.setBackgroundResource(R.drawable.chip_swiss_inactive);
        }
        updateSquadBoostIndicator(user);
        updateSessionStateUI(isSessionCurrentlyActive(), getSessionRemainingMs());
        // Option C: Auto-credit completed session rewards immediately (no-op if not due)
        if (getSessionRemainingMs() <= 0) claimSessionRewards(0L);
    }

    /**
     * Phase 1: crisp Swiss-minimalist first-session payoff. Shows a Flame Orange
     * banner and counts the balance up to its new value using tabular numerals.
     */
    private void playFirstSessionCelebration(double fromBalance, double earned) {
        if (firstSessionCelebrationView == null || getContext() == null) return;
        getContext().getSharedPreferences(PREFS_HOME, Context.MODE_PRIVATE)
                .edit().putBoolean(KEY_FIRST_SESSION_DONE, true).apply();

        firstSessionCelebrationView.setVisibility(View.VISIBLE);
        firstSessionCelebrationView.setAlpha(0f);
        firstSessionCelebrationView.animate().alpha(1f).setDuration(250).start();

        if (celebrationAmountView != null) {
            celebrationAmountView.setText("You earned +"
                    + String.format(Locale.US, "%.2f", earned) + " LYX");
        }

        final double target = fromBalance + earned;
        if (homeBalanceLifetime != null) {
            android.animation.ValueAnimator anim = android.animation.ValueAnimator
                    .ofFloat((float) fromBalance, (float) target);
            anim.setDuration(900);
            anim.addUpdateListener(a -> {
                if (homeBalanceLifetime != null) {
                    float v = (float) a.getAnimatedValue();
                    homeBalanceLifetime.setText(String.format(Locale.US, "%,.2f LYX", v));
                }
            });
            anim.start();
        }

        firstSessionCelebrationView.postDelayed(() -> {
            if (firstSessionCelebrationView != null && isAdded()) {
                firstSessionCelebrationView.animate().alpha(0f).setDuration(300)
                        .withEndAction(() -> {
                            if (firstSessionCelebrationView != null) {
                                firstSessionCelebrationView.setVisibility(View.GONE);
                            }
                        }).start();
            }
        }, 4000L);
    }

    private void setupBalanceListener() {
        if (userDataListener != null) {
            UserRepository.getInstance().removeUserDataListener(userDataListener);
            userDataListener = null;
        }
        userDataListener = user -> {
            if (!isAdded()) return;
            // Defer heavy reactive re-render while the user is scrolling to keep scroll smooth
            if (isUserScrolling) {
                pendingUserDataRefresh = true;
                return;
            }
            populateProfileHeader();
            // Badge tier is derived from lifetime LYX: refresh it when the real account data
            // arrives (the timer only re-ran it on balance ticks, so a capped session kept the
            // tier computed from the half-loaded startup profile, e.g. "Bronze" instead of Gold).
            updateBadgeProgress();
            if (homeNodeIdText != null) {
                homeNodeIdText.setText(UserRepository.getInstance().getShortNodeHexId());
            }
            if (referralJoinHighlightView != null && getActivity() != null) {
                ReferralJoinHighlightBinder.bind(getActivity(), referralJoinHighlightView, user.recentReferralJoins);
            }
            long bestClaimAt;
            double bestReward;
            int bestStreak = Math.max(user.streakCount, currentStreakState.streakCount);
            if (user.lastStreakClaimAt > currentStreakState.lastStreakClaimAt) {
                bestClaimAt = user.lastStreakClaimAt;
                bestReward = user.lastStreakReward > 0 ? user.lastStreakReward : currentStreakState.lastStreakReward;
            } else if (currentStreakState.lastStreakClaimAt > user.lastStreakClaimAt) {
                bestClaimAt = currentStreakState.lastStreakClaimAt;
                bestReward = currentStreakState.lastStreakReward > 0 ? currentStreakState.lastStreakReward : user.lastStreakReward;
            } else {
                bestClaimAt = user.lastStreakClaimAt;
                bestReward = Math.max(user.lastStreakReward, currentStreakState.lastStreakReward);
            }
            if (streakCount != null && bestStreak > 0) {
                streakCount.setText(String.valueOf(bestStreak));
                streakCountValue = bestStreak;
            }
            currentStreakState = new DailyStreakManager.State(bestStreak, bestReward, bestClaimAt);
            updateDailyStreakUI();
            // Update balance hero reactively
            double liveLifetime = UserRepository.getInstance().getLiveLifetimeBalance();
            double liveSeason = UserRepository.getInstance().getLiveSeasonCoins();
            if (homeBalanceLifetime != null) {
                homeBalanceLifetime.setText(String.format(Locale.US, "%,.2f LYX", liveLifetime));
            }
            if (homeBalanceSeason != null) {
                homeBalanceSeason.setText(String.format(Locale.US, "%,.2f LYX", liveSeason));
            }
            lastLifetimeBalanceText = String.format(Locale.US, "%,.2f LYX", liveLifetime);
            lastSeasonBalanceText = String.format(Locale.US, "%,.2f LYX", liveSeason);
            if (homeEmailVerifyBanner != null) {
                boolean verified = user.emailVerified;
                com.google.firebase.auth.FirebaseUser fbUser = com.google.firebase.auth.FirebaseAuth.getInstance().getCurrentUser();
                if (fbUser != null && fbUser.isEmailVerified()) {
                    verified = true;
                    user.emailVerified = true;
                }
                homeEmailVerifyBanner.setVisibility(verified ? View.GONE : View.VISIBLE);
            }
            if (txtStatusVerified != null) {
                boolean verified = user != null && user.emailVerified;
                com.google.firebase.auth.FirebaseUser fbUser = com.google.firebase.auth.FirebaseAuth.getInstance().getCurrentUser();
                if (fbUser != null && fbUser.isEmailVerified()) {
                    verified = true;
                }
                txtStatusVerified.setText(verified ? "Verified" : "Unverified");
                txtStatusVerified.setTextColor(androidx.core.content.ContextCompat.getColor(txtStatusVerified.getContext(),
                        verified ? R.color.textPrimary : R.color.textTertiary));
                // Quiet hairline tag for both states; coral stays reserved for the key figure.
                txtStatusVerified.setBackgroundResource(R.drawable.chip_swiss_inactive);
            }
            // Update squad boost indicator reactively from verified active referrals
            updateSquadBoostIndicator(user);
            // Update session active state reactively
            updateSessionStateUI(isSessionCurrentlyActive(), getSessionRemainingMs());
            // Option C: Auto-credit completed session rewards immediately on data sync (no-op if not due)
            if (getSessionRemainingMs() <= 0) claimSessionRewards(0L);
            // Update boost state from live Firebase data
            dailyBoostCount = user.dailyBoostCount;
            boostExpiresAt = user.boostExpiresAt;
            updateBoostButtonUI();
            reconcileChecklistWithRepository();
            updateChecklistUI();
            if (homeSkeletonOverlay != null) SkeletonLoader.hide(homeSkeletonOverlay);
        };
        UserRepository.getInstance().addUserDataListener(userDataListener);
    }

    // ====================================================================
    // Daily Doubling Streak (5 -> 10 -> 20 -> 40 -> 80 -> ... LYX, no upper cap)
    // ====================================================================

    /** Pulls the last-known server state for the card's initial paint; the claim itself is
     *  always re-verified server-side regardless of what this local snapshot shows. */
    private void loadStreakData() {
        if (getContext() == null) return;
        DailyStreakManager.getInstance().getState(requireContext(), state -> {
            if (!isAdded() || getActivity() == null) return;
            requireActivity().runOnUiThread(() -> {
                if (!isAdded()) return;
                currentStreakState = state;
                streakCountValue = state.streakCount;
                updateDailyStreakUI();

                long serverNow = AntiCheatValidator.getInstance(requireContext()).getServerTime();
                if (!state.wouldResetIfClaimedNow(serverNow) && state.cooldownRemainingMs(serverNow) <= 0) {
                    // Cooldown already elapsed but streak hasn't reset yet - remind before the
                    // 48h window closes, not the 20h cooldown (that one's already over).
                    long deadline = state.lastStreakClaimAt + DailyStreakManager.RESET_MS;
                    SmartReminderScheduler.scheduleStreakExpiryWarning(requireContext(), state.streakCount,
                            state.previewClaimAmount(serverNow), deadline);
                }
            });
        });
    }

    /** Lights up the single Daily Streak Card: claimable amount, tomorrow's preview, and either
     *  a live "Claim" button or a countdown to the next eligible claim. */
    private void updateDailyStreakUI() {
        if (!isAdded() || getContext() == null) return;

        long serverNow = AntiCheatValidator.getInstance(requireContext()).getServerTime();
        long cooldownRemaining = currentStreakState.cooldownRemainingMs(serverNow);
        boolean onCooldown = cooldownRemaining > 0;
        double claimableNow = currentStreakState.previewClaimAmount(serverNow);
        double tomorrowPreview = DailyStreakManager.nextReward(claimableNow);
        double claimedToday = currentStreakState.lastStreakReward > 0
                ? currentStreakState.lastStreakReward
                : DailyStreakManager.START_LYX;

        if (streakCount != null) {
            streakCount.setText(String.valueOf(currentStreakState.streakCount));
        }
        if (txtStreakClaimedStatus != null) {
            if (onCooldown) {
                txtStreakClaimedStatus.setText("Claimed today: +" + formatStreakLyx(claimedToday) + " LYX");
                txtStreakClaimedStatus.setVisibility(View.VISIBLE);
            } else {
                txtStreakClaimedStatus.setVisibility(View.GONE);
            }
        }
        if (txtStreakClaimAmount != null) {
            txtStreakClaimAmount.setText("+" + formatStreakLyx(claimableNow) + " LYX");
        }
        if (txtStreakPreview != null) {
            txtStreakPreview.setText((onCooldown ? "Next claim: +" + formatStreakLyx(claimableNow)
                    + " LYX, then +" : "Tomorrow: +") + formatStreakLyx(tomorrowPreview) + " LYX");
        }

        if (btnClaimStreak != null) {
            if (streakClaimInFlight) {
                btnClaimStreak.setText("Claiming...");
                btnClaimStreak.setEnabled(false);
                btnClaimStreak.setAlpha(0.6f);
            } else if (onCooldown) {
                btnClaimStreak.setText("Next Claim in " + formatHms(cooldownRemaining));
                btnClaimStreak.setEnabled(false);
                btnClaimStreak.setAlpha(0.6f);
            } else {
                // The server pays the streak only while today's session runs; say so up front.
                // Still tappable: the tap explains and offers to open Mining.
                boolean sessionOn = UserRepository.getInstance().getSessionRemainingMs(getContext()) > 0;
                btnClaimStreak.setText(sessionOn
                        ? "Claim +" + formatStreakLyx(claimableNow) + " LYX"
                        : "Start mining to unlock +" + formatStreakLyx(claimableNow) + " LYX");
                btnClaimStreak.setEnabled(true);
                btnClaimStreak.setAlpha(1.0f);
            }
        }

        if (btnStreakWatchAd2x != null) {
            btnStreakWatchAd2x.setVisibility(onCooldown && !streakClaimInFlight ? View.VISIBLE : View.GONE);
        }

        startStreakCooldownTickerIfNeeded(onCooldown);
        updateLossAversionIndicator(serverNow);
        updateStreakMilestoneProgress();
    }

    private void startStreakCooldownTickerIfNeeded(boolean onCooldown) {
        stopStreakCooldownTicker();
        if (!onCooldown) return;
        streakCooldownTicker = new Runnable() {
            @Override
            public void run() {
                if (!isAdded()) return;
                // updateDailyStreakUI() already re-arms a fresh ticker while still on cooldown;
                // reposting `this` as well left an orphaned runnable that stopStreakCooldownTicker()
                // could no longer remove (ticks doubled every second and survived onPause/hide).
                updateDailyStreakUI();
            }
        };
        streakCooldownHandler.postDelayed(streakCooldownTicker, 1000);
    }

    private void stopStreakCooldownTicker() {
        if (streakCooldownTicker != null) {
            streakCooldownHandler.removeCallbacks(streakCooldownTicker);
            streakCooldownTicker = null;
        }
    }

    private String formatHms(long millis) {
        long totalSec = Math.max(0L, millis / 1000L);
        long hours = totalSec / 3600L;
        long mins = (totalSec % 3600L) / 60L;
        long secs = totalSec % 60L;
        return String.format(Locale.US, "%02d:%02d:%02d", hours, mins, secs);
    }

    /** Amber loss-aversion warning once the cooldown has cleared but the 48h reset window is
     *  closing in - the 20h cooldown itself already shows its own countdown on the Claim button. */
    private void updateLossAversionIndicator(long serverNow) {
        if (streakLossAversionText == null) return;
        boolean claimReady = currentStreakState.cooldownRemainingMs(serverNow) <= 0
                && currentStreakState.lastStreakClaimAt > 0;
        long msUntilReset = currentStreakState.lastStreakClaimAt + DailyStreakManager.RESET_MS - serverNow;
        boolean resetSoon = claimReady && msUntilReset > 0 && msUntilReset <= 6L * 60L * 60L * 1000L;

        if (resetSoon) {
            streakLossAversionText.setText("Keep your " + currentStreakState.streakCount
                    + "-day streak alive - claim within " + formatHms(msUntilReset));
            streakLossAversionText.setVisibility(View.VISIBLE);
        } else {
            streakLossAversionText.setVisibility(View.GONE);
        }
    }

    private void updateWeeklyChallengeUI(WeeklyChallengeManager.ChallengeStatus status) {
        if (!isAdded() || getContext() == null || status == null) return;
        if (txtWeeklyProgressCount != null) {
            if (status.isClaimed) {
                txtWeeklyProgressCount.setText("5/5 Completed • +15 LYX Claimed");
            } else {
                txtWeeklyProgressCount.setText(status.sessionCount + "/5 Sessions");
            }
        }
        if (txtWeeklyResetTime != null) {
            txtWeeklyResetTime.setText(status.timeRemainingText);
        }
        View[] segments = {weeklySegment1, weeklySegment2, weeklySegment3, weeklySegment4, weeklySegment5};
        for (int i = 0; i < segments.length; i++) {
            if (segments[i] != null) {
                boolean active = (i < status.sessionCount);
                segments[i].setBackgroundResource(active ?
                        R.drawable.bg_segmented_progress_active :
                        R.drawable.bg_segmented_progress_inactive);
            }
        }
    }

    private void updateStreakMilestoneProgress() {
        if (!isAdded()) return;
        MiningStreakManager streakMgr = MiningStreakManager.getInstance(requireContext());
        MiningStreakManager.StreakStatus status = streakMgr.getStreakStatus();
        if (status == null) {
            if (streakMilestoneProgressRow != null) streakMilestoneProgressRow.setVisibility(View.GONE);
            return;
        }
        if (streakMilestoneProgressRow != null) streakMilestoneProgressRow.setVisibility(View.VISIBLE);

        if (status.nextMilestone != null) {
            if (streakMilestoneProgressText != null) {
                streakMilestoneProgressText.setText(status.daysToNextMilestone + " days to " + status.nextMilestone.title);
            }
        } else {
            if (streakMilestoneProgressText != null) {
                streakMilestoneProgressText.setText("All milestones reached");
            }
        }

        if (streakMilestoneProgressBar != null) {
            streakMilestoneProgressBar.setMax(100);
            streakMilestoneProgressBar.setProgress((int) (status.getProgressToNextMilestone() * 100f));
        }
    }

    // ====================================================================
    // Maintenance Notice Strip (Remote Config - always recomputed, no dismiss persistence)
    // ====================================================================

    private void updateMaintenanceNotice() {
        if (!isAdded() || getContext() == null || cardMaintenanceNotice == null) return;
        RemoteConfigManager rc = RemoteConfigManager.getInstance(requireContext());
        boolean active = rc.isMaintenanceNoticeActive();
        String text = rc.getMaintenanceNoticeText();
        if (active && !text.isEmpty()) {
            if (txtMaintenanceNotice != null) txtMaintenanceNotice.setText(text);
            cardMaintenanceNotice.setVisibility(View.VISIBLE);
        } else {
            cardMaintenanceNotice.setVisibility(View.GONE);
        }
    }

    // ====================================================================
    // One-Time "Rewards → Network" Notice Modal
    // ====================================================================

    private void checkRewardsToNetworkNotice() {
        if (!isAdded() || isDetached() || getContext() == null) return;
        if (rewardsNoticeDialog != null && rewardsNoticeDialog.isShowing()) return;
        SharedPreferences prefs = requireContext().getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
        boolean seen = prefs.getBoolean(PREFS_REWARDS_TO_NETWORK, false);
        if (!seen) {
            showRewardsToNetworkNotice();
        }
    }

    private void showRewardsToNetworkNotice() {
        android.app.Activity a = getActivity();
        if (!isAdded() || isDetached() || a == null || a.isFinishing() || a.isDestroyed() || isStateSaved()) {
            return;
        }
        if (rewardsNoticeDialog != null && rewardsNoticeDialog.isShowing()) return;

        View sheet = LayoutInflater.from(a)
                .inflate(R.layout.layout_dialog_rewards_network_notice, null, false);

        AlertDialog dialog = new AlertDialog.Builder(a)
                .setView(sheet)
                .setCancelable(false)
                .create();

        rewardsNoticeDialog = dialog;
        dialog.setOnDismissListener(d -> {
            if (rewardsNoticeDialog == d) {
                rewardsNoticeDialog = null;
            }
        });

        View btnGotIt = sheet.findViewById(R.id.btnDialogGotIt);
        if (btnGotIt != null) {
            btnGotIt.setOnClickListener(v -> {
                Context ctx = getContext();
                if (ctx != null) {
                    SharedPreferences prefs = ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
                    prefs.edit().putBoolean(PREFS_REWARDS_TO_NETWORK, true).apply();
                }
                DialogUtils.dismissSafe(dialog);
            });
        }

        showDialogSafely(dialog);
    }

    // ====================================================================
    // Pioneer Milestones Bottom Sheet
    // ====================================================================

    private void showMilestonesBottomSheet() {
        if (!isAdded() || isDetached() || getContext() == null) return;
        View sheet = LayoutInflater.from(requireContext())
                .inflate(R.layout.layout_bottom_sheet_pioneer_milestones, null, false);

        AlertDialog dialog = new AlertDialog.Builder(requireContext())
                .setView(sheet)
                .setCancelable(true)
                .create();

        // Close button
        View btnClose = sheet.findViewById(R.id.btnMilestonesClose);
        if (btnClose != null) {
            btnClose.setOnClickListener(v -> dialog.dismiss());
        }

        LinearLayout milestonesList = sheet.findViewById(R.id.milestonesList);
        if (milestonesList == null) {
            showDialogSafely(dialog);
            return;
        }

        com.google.firebase.auth.FirebaseUser fuser = com.google.firebase.auth.FirebaseAuth.getInstance().getCurrentUser();
        if (fuser == null) {
            showDialogSafely(dialog);
            return;
        }

        String uid = fuser.getUid();
        com.google.firebase.database.DatabaseReference userRef = com.google.firebase.database.FirebaseDatabase.getInstance()
                .getReference("users").child(uid);

        int currentStreak = MiningStreakManager.getInstance(requireContext()).getCurrentStreak();

        for (MiningStreakManager.StreakMilestone milestone : MiningStreakManager.MILESTONES) {
            View row = LayoutInflater.from(requireContext())
                    .inflate(android.R.layout.simple_list_item_2, milestonesList, false);

            TextView title = row.findViewById(android.R.id.text1);
            TextView subtitle = row.findViewById(android.R.id.text2);

            title.setText(milestone.title + " (" + milestone.daysRequired + " days)");
            subtitle.setText(milestone.bonusTokens > 0 ? "+" + milestone.bonusTokens + " LYX" : "Multiplier " + milestone.multiplier + "x");
            title.setTextColor(currentStreak >= milestone.daysRequired ? android.graphics.Color.parseColor("#FAFAFA") : android.graphics.Color.parseColor("#9CA3AF"));
            subtitle.setTextColor(android.graphics.Color.parseColor("#9CA3AF"));

            // Claim button for unclaimed milestones the user has reached
            com.google.android.material.button.MaterialButton btnClaim = new com.google.android.material.button.MaterialButton(requireContext());
            btnClaim.setText("Claim");
            btnClaim.setTextSize(12);
            btnClaim.setPadding(24, 8, 24, 8);
            btnClaim.setEnabled(currentStreak >= milestone.daysRequired);
            btnClaim.setAlpha(currentStreak >= milestone.daysRequired ? 1.0f : 0.5f);

            // Check if already claimed (idempotent)
            userRef.addListenerForSingleValueEvent(new com.google.firebase.database.ValueEventListener() {
                        @Override
                        public void onDataChange(@NonNull com.google.firebase.database.DataSnapshot snapshot) {
                            String key = String.valueOf(milestone.daysRequired);
                            boolean alreadyClaimed = snapshot.child("claimedStreakMilestones").child(key).exists()
                                    || snapshot.child("claimed_milestones").child(key).exists();
                            btnClaim.setEnabled(!alreadyClaimed && currentStreak >= milestone.daysRequired);
                            btnClaim.setText(alreadyClaimed ? "Claimed" : "Claim");
                            btnClaim.setAlpha(alreadyClaimed ? 0.5f : 1.0f);
                        }

                        @Override
                        public void onCancelled(@NonNull com.google.firebase.database.DatabaseError error) {}
                    });

            btnClaim.setOnClickListener(v -> {
                if (currentStreak < milestone.daysRequired) return;
                claimMilestone(milestone, uid, userRef, btnClaim);
            });

            // Row container
            LinearLayout rowContainer = new LinearLayout(requireContext());
            rowContainer.setOrientation(LinearLayout.HORIZONTAL);
            rowContainer.setGravity(android.view.Gravity.CENTER_VERTICAL);
            rowContainer.setPadding(0, 8, 0, 8);

            LinearLayout textContainer = new LinearLayout(requireContext());
            textContainer.setOrientation(LinearLayout.VERTICAL);
            textContainer.setLayoutParams(new LinearLayout.LayoutParams(
                    0, LinearLayout.LayoutParams.WRAP_CONTENT, 1.0f));
            // title/subtitle are children of the inflated two-line `row`; adding them directly
            // threw IllegalStateException ("child already has a parent") and crashed the sheet.
            textContainer.addView(row);

            rowContainer.addView(textContainer);
            rowContainer.addView(btnClaim);
            milestonesList.addView(rowContainer);
        }

        showDialogSafely(dialog);
    }

    /** Streak milestones are paid by the server (claimStreakMilestones), once each. */
    private void claimMilestone(MiningStreakManager.StreakMilestone milestone, String uid,
                                 com.google.firebase.database.DatabaseReference userRef,
                                 com.google.android.material.button.MaterialButton btnClaim) {
        btnClaim.setEnabled(false);
        EconomyApi.call("claimStreakMilestones", new EconomyApi.Callback() {
            @Override
            public void onSuccess(@NonNull java.util.Map<String, Object> r) {
                btnClaim.setText("Claimed");
                btnClaim.setAlpha(0.5f);
                double credited = EconomyApi.d(r, "credited");
                if (isAdded() && getContext() != null) {
                    if (credited > 0) {
                        ToastUtils.showSuccess(getContext(), "+" + (long) credited + " LYX claimed");
                        try { WalletManager.getInstance(getContext()).refreshBalance(); } catch (Exception ignored) {}
                    } else {
                        ToastUtils.showInfo(getContext(), "Milestone already claimed");
                    }
                }
            }

            @Override
            public void onError(@NonNull String message) {
                btnClaim.setEnabled(true);
                if (isAdded() && getContext() != null) ToastUtils.showInfo(getContext(), message);
            }
        });
    }

    private void loadStarterChecklist() {
        if (starterChecklistCard == null) return;

        SharedPreferences prefs = requireContext().getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
        boolean hidden = prefs.getBoolean(PREFS_STARTER_HIDDEN, false);
        if (hidden) {
            starterChecklistCard.setVisibility(android.view.View.GONE);
            return;
        }

        boolean step1 = prefs.getBoolean(PREFS_STARTER_STEP1, false);
        boolean step2 = prefs.getBoolean(PREFS_STARTER_STEP2, false);
        boolean step3 = prefs.getBoolean(PREFS_STARTER_STEP3, false);
        boolean step4 = prefs.getBoolean(PREFS_STARTER_STEP4, false);

        // Auto-check Step 1: username set
        if (!step1) {
            String username = UserRepository.getInstance().getCurrentUser().username;
            if (username != null && !username.isEmpty()) {
                markStarterStep(1);
                step1 = true;
            }
        }

        // Auto-check Step 2: sessionStartAt exists
        if (!step2) {
            long startTime = UserRepository.getInstance().getCurrentUser().sessionStartAt;
            if (startTime > 0) {
                markStarterStep(2);
                step2 = true;
            }
        }

        // Auto-check Step 4: verifiedReferrals >= 3
        if (!step4) {
            // Check referral count from Firebase
            com.google.firebase.auth.FirebaseUser fuser = com.google.firebase.auth.FirebaseAuth.getInstance().getCurrentUser();
            if (fuser != null) {
                com.google.firebase.database.FirebaseDatabase.getInstance()
                        .getReference("users").child(fuser.getUid()).child("referrals")
                        .addListenerForSingleValueEvent(new com.google.firebase.database.ValueEventListener() {
                            @Override
                            public void onDataChange(@NonNull com.google.firebase.database.DataSnapshot snapshot) {
                                if (!isAdded() || getView() == null) return;
                                int count = 0;
                                if (snapshot.exists()) {
                                    for (com.google.firebase.database.DataSnapshot child : snapshot.getChildren()) {
                                        Boolean verified = child.child("verified").getValue(Boolean.class);
                                        if (verified != null && verified) count++;
                                    }
                                }
                                if (count >= 3) {
                                    markStarterStep(4);
                                }
                                updateStarterChecklistUI();
                            }

                            @Override
                            public void onCancelled(@NonNull com.google.firebase.database.DatabaseError error) {
                                updateStarterChecklistUI();
                            }
                        });
            }
        }

        updateStarterChecklistUI();
    }

    private void markStarterStep(int step) {
        // Reached from an async one-shot Firebase callback (loadStarterChecklist's referrals
        // read) that can fire after the user has already navigated away - requireContext()
        // throws IllegalStateException("Fragment ... not attached to a context") in that case.
        if (!isAdded()) return;
        SharedPreferences prefs = requireContext().getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
        String key;
        switch (step) {
            case 1: key = PREFS_STARTER_STEP1; break;
            case 2: key = PREFS_STARTER_STEP2; break;
            case 3: key = PREFS_STARTER_STEP3; break;
            case 4: key = PREFS_STARTER_STEP4; break;
            default: return;
        }
        prefs.edit().putBoolean(key, true).apply();

        // Check if all 4 done -> hide card
        boolean allDone = prefs.getBoolean(PREFS_STARTER_STEP1, false)
                && prefs.getBoolean(PREFS_STARTER_STEP2, false)
                && prefs.getBoolean(PREFS_STARTER_STEP3, false)
                && prefs.getBoolean(PREFS_STARTER_STEP4, false);
        if (allDone) {
            prefs.edit().putBoolean(PREFS_STARTER_HIDDEN, true).apply();
            if (starterChecklistCard != null) {
                starterChecklistCard.setVisibility(android.view.View.GONE);
            }
        }

        updateStarterChecklistUI();
    }

    private void updateStarterChecklistUI() {
        if (!isAdded()) return;

        SharedPreferences prefs = requireContext().getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
        boolean step1 = prefs.getBoolean(PREFS_STARTER_STEP1, false);
        boolean step2 = prefs.getBoolean(PREFS_STARTER_STEP2, false);
        boolean step3 = prefs.getBoolean(PREFS_STARTER_STEP3, false);
        boolean step4 = prefs.getBoolean(PREFS_STARTER_STEP4, false);

        int done = (step1 ? 1 : 0) + (step2 ? 1 : 0) + (step3 ? 1 : 0) + (step4 ? 1 : 0);
        if (starterChecklistProgress != null) {
            starterChecklistProgress.setText(done + "/4");
        }

        int emerald = COLOR_DONE;
        int pending = COLOR_PENDING;

        if (starterStep1Icon != null) starterStep1Icon.setColorFilter(step1 ? emerald : pending);
        if (starterStep2Icon != null) starterStep2Icon.setColorFilter(step2 ? emerald : pending);
        if (starterStep3Icon != null) starterStep3Icon.setColorFilter(step3 ? emerald : pending);
        if (starterStep4Icon != null) starterStep4Icon.setColorFilter(step4 ? emerald : pending);

        if (starterStep1Subtitle != null) starterStep1Subtitle.setText(step1 ? "Username set" : "Personalize your profile");
        if (starterStep2Subtitle != null) starterStep2Subtitle.setText(step2 ? "Session started" : "Begin cloud session");
        if (starterStep3Subtitle != null) starterStep3Subtitle.setText(step3 ? "Community joined" : "Telegram & X updates");
        if (starterStep4Subtitle != null) starterStep4Subtitle.setText(step4 ? "3 friends invited" : "Build your squad");
    }

    private void openCommunityLinks() {
        // Show a simple chooser for Telegram / X
        if (!isAdded() || getActivity() == null) return;
        String[] options = {"Join Telegram", "Follow on X"};
        android.app.Dialog dialog = new android.app.AlertDialog.Builder(requireContext())
                .setTitle("Join Our Community")
                .setItems(options, (d, which) -> {
                    if (which == 0) {
                        // Telegram
                        openUrlSafely("https://t.me/lynxnetwork");
                    } else {
                        // X
                        openUrlSafely("https://x.com/lynxnetwork");
                    }
                    markStarterStep(3);
                })
                .create();
        showDialogSafely(dialog);
    }

    /** Opens a URL without crashing when no browser/app can handle it. */
    private void openUrlSafely(String url) {
        if (!isAdded() || getContext() == null) return;
        try {
            Intent intent = new Intent(Intent.ACTION_VIEW, Uri.parse(url));
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            startActivity(intent);
        } catch (android.content.ActivityNotFoundException e) {
            ToastUtils.showInfo(requireContext(), "No browser found to open " + url);
        }
    }



    @Override
    public void onDestroyView() {
        super.onDestroyView();
        detachAnnouncementBanner();
        detachSquadWinnersNewBadge();
        detachHomeLeaderboardListener();
        detachHomeNewsListener();
        homeNewsLoaded = false;
        if (spotlightTour != null) { spotlightTour.dismissSilently(); spotlightTour = null; }
        if (liveFeed != null) { liveFeed.stop(); liveFeed = null; }
        stopSessionTimer();
        stopBoostTimer();
        stopStreakCooldownTicker();
        if (scrollIdleHandler != null) {
            scrollIdleHandler.removeCallbacksAndMessages(null);
        }
        timerHandler = null;
        boostTimerHandler = null;
        if (seasonTimeHelper != null) {
            seasonTimeHelper.stopLiveUpdates();
        }
        if (userDataListener != null) {
            UserRepository.getInstance().removeUserDataListener(userDataListener);
            userDataListener = null;
        }
        if (nodeIdCopyResetRunnable != null) {
            nodeIdCopyResetHandler.removeCallbacks(nodeIdCopyResetRunnable);
            nodeIdCopyResetRunnable = null;
        }
        DialogUtils.dismissSafe(rewardsNoticeDialog);
        rewardsNoticeDialog = null;
        nativeAdHomeLoaded = false;
        nativeAdHomeContainer = null;
        nativeAdHomeMedia = null;
        nativeAdSecondaryLoaded = false;
        nativeAdSecondaryContainer = null;
    }
}
