package network.lynx.app;

import android.app.Dialog;
import android.content.Context;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.core.content.ContextCompat;
import androidx.fragment.app.Fragment;

import com.google.android.gms.ads.nativead.NativeAd;
import com.google.android.gms.ads.nativead.NativeAdView;
import com.google.android.material.button.MaterialButton;
import com.google.firebase.auth.FirebaseAuth;
import com.google.firebase.auth.FirebaseUser;
import com.google.firebase.database.DatabaseReference;
import com.google.firebase.database.FirebaseDatabase;

import java.util.Locale;

/**
 * MiningFragment — Dedicated Mining Session screen inspired by Pi Network & Lynx Swiss aesthetic.
 * Displays live balance, live rate, network pulse graph, interactive centerpiece blob orb,
 * session progress, mining streak, and handles 24h cloud session activation.
 */
public class MiningFragment extends Fragment {

    private static final long SESSION_MS = 24L * 60L * 60L * 1000L;
    private static final int REQ_NOTIF_PERMISSION = 3003;

    // Views
    private View btnMiningHeaderAction;
    private View dotMiningStatus;
    private TextView txtMiningStatus;
    private TextView txtMiningBalance;
    private TextView txtMiningRatePerHour;
    private TextView txtMiningAccrued;
    private TextView txtMiningTimeLeft;
    private MiningBlobView miningBlobView;
    private TextView txtHashrateValue;
    private TextView txtHashrateSub;
    private TextView txtMiningStreakValue;
    private TextView txtMiningStreakBonus;
    private MaterialButton btnMiningAction;
    private View miningSkeletonOverlay;

    // Native ad (independent cache key — see NativeAdManager.loadNativeAd overload)
    private View nativeAdMiningContainer;
    private boolean nativeAdMiningLoaded = false;
    private static final String NATIVE_AD_MINING_KEY = "mining_feed";

    // Daily Boost (watch-ads-for-a-rate-multiplier) — backed by DailyBoostMilestoneManager
    private TextView txtMiningBoostProgress;
    private View[] miningBoostSegments;
    private MaterialButton btnMiningBoost;

    // Timer & Sync
    private final Handler timerHandler = new Handler(Looper.getMainLooper());
    private Runnable timerRunnable;
    private UserRepository.UserDataListener userDataListener;

    private boolean isMiningSessionActive = false;
    private double currentEffectiveRatePerHour = EarningFormula.DEFAULT_BASE_RATE;

    @Nullable
    @Override
    public View onCreateView(@NonNull LayoutInflater inflater, @Nullable ViewGroup container, @Nullable Bundle savedInstanceState) {
        return inflater.inflate(R.layout.fragment_mining, container, false);
    }

    @Override
    public void onViewCreated(@NonNull View view, @Nullable Bundle savedInstanceState) {
        super.onViewCreated(view, savedInstanceState);

        bindViews(view);
        setupListeners();
        setupUserDataListener();

        // Initial sync
        refreshMiningUI();
        startMiningTimer();
    }

    private void bindViews(View view) {
        btnMiningHeaderAction = view.findViewById(R.id.btnMiningHeaderAction);
        dotMiningStatus = view.findViewById(R.id.dotMiningStatus);
        txtMiningStatus = view.findViewById(R.id.txtMiningStatus);
        txtMiningBalance = view.findViewById(R.id.txtMiningBalance);
        txtMiningRatePerHour = view.findViewById(R.id.txtMiningRatePerHour);
        txtMiningAccrued = view.findViewById(R.id.txtMiningAccrued);
        txtMiningTimeLeft = view.findViewById(R.id.txtMiningTimeLeft);
        miningBlobView = view.findViewById(R.id.miningBlobView);
        txtHashrateValue = view.findViewById(R.id.txtHashrateValue);
        txtHashrateSub = view.findViewById(R.id.txtHashrateSub);
        txtMiningStreakValue = view.findViewById(R.id.txtMiningStreakValue);
        txtMiningStreakBonus = view.findViewById(R.id.txtMiningStreakBonus);
        btnMiningAction = view.findViewById(R.id.btnMiningAction);
        miningSkeletonOverlay = view.findViewById(R.id.miningSkeletonOverlay);
        if (miningSkeletonOverlay != null) SkeletonLoader.show(miningSkeletonOverlay);

        nativeAdMiningContainer = view.findViewById(R.id.nativeAdMining);
        txtMiningBoostProgress = view.findViewById(R.id.txtMiningBoostProgress);
        btnMiningBoost = view.findViewById(R.id.btnMiningBoost);
        miningBoostSegments = new View[]{
                view.findViewById(R.id.miningBoostSeg1),
                view.findViewById(R.id.miningBoostSeg2),
                view.findViewById(R.id.miningBoostSeg3),
                view.findViewById(R.id.miningBoostSeg4),
                view.findViewById(R.id.miningBoostSeg5)
        };
    }

    private void setupListeners() {
        // Calculator / Stats Sheet
        if (btnMiningHeaderAction != null) {
            btnMiningHeaderAction.setOnClickListener(v -> {
                HapticUtil.lightClick(v);
                UserRepository.UserProfile user = UserRepository.getInstance().getCurrentUser();
                int squadCount = user != null ? user.verifiedReferrals : 0;
                MiningCalculatorDialog.show(requireContext(), squadCount, this::onMiningActionTapped);
            });
        }

        // Primary action button
        if (btnMiningAction != null) {
            btnMiningAction.setOnClickListener(v -> {
                HapticUtil.lightClick(v);
                onMiningActionTapped();
            });
        }

        if (btnMiningBoost != null) {
            btnMiningBoost.setOnClickListener(v -> {
                HapticUtil.lightClick(v);
                onMiningBoostTapped();
            });
        }
    }

    private void onMiningBoostTapped() {
        if (getActivity() == null || getContext() == null) return;

        DailyBoostMilestoneManager mgr = DailyBoostMilestoneManager.getInstance(requireContext());
        if (mgr.isClaimedToday(requireContext())) {
            ToastUtils.showInfo(requireContext(), "Today's boost milestone is already unlocked");
            return;
        }

        btnMiningBoost.setText("Loading Ad...");
        btnMiningBoost.setEnabled(false);
        final boolean[] rewardEarned = {false};
        AdManager.getInstance().showRewardedAd(
                getActivity(),
                AdManager.RewardedPlacementType.MINING_BOOST,
                new AdManager.RewardedAdCallback() {
                    @Override public void onAdShowed() {}
                    @Override public void onRewardEarned(AdManager.RewardedPlacementType placement, double rewardAmount) {
                        rewardEarned[0] = true;
                        // The server (recordBoostAd) writes boostExpiresAt and the milestone.
                        double rateBeforeBoost = currentEffectiveRatePerHour;
                        // The reward can land after the user left this screen: requireContext()
                        // would then throw, so fall back to the application context.
                        android.content.Context ctx = getContext() != null
                                ? getContext() : LynxApplication.getAppContext();
                        if (ctx == null) return;
                        mgr.onBoostCompleted(ctx, () -> {
                            if (!isAdded()) return;
                            refreshMiningUI();
                            RateChangeAnimator.pulse(txtMiningRatePerHour, rateBeforeBoost, currentEffectiveRatePerHour, "%.2f/h");
                        });
                        if (!isAdded()) return;
                        ToastUtils.showSuccess(requireContext(), "2x Speed Active for 2 Hours");
                    }
                    @Override public void onAdDismissed() {
                        if (!isAdded()) return;
                        refreshMiningUI();
                        if (!rewardEarned[0]) {
                            ToastUtils.showInfo(requireContext(), "Watch full ad to activate 2x boost");
                        }
                    }
                    @Override public void onAdNotAvailable(String reason) {
                        if (isAdded()) {
                            refreshMiningUI();
                            ToastUtils.showInfo(requireContext(), reason);
                        }
                    }
                    @Override public void onAdLoading() {}
                });
    }

    private void updateMiningBoostUI() {
        if (!isAdded() || getContext() == null || txtMiningBoostProgress == null) return;
        DailyBoostMilestoneManager mgr = DailyBoostMilestoneManager.getInstance(requireContext());
        int watched = mgr.getWatchedToday(requireContext());
        int filled = DailyBoostMilestoneLogic.filledSegments(watched);
        boolean complete = DailyBoostMilestoneLogic.isComplete(watched);

        txtMiningBoostProgress.setText(filled + "/" + DailyBoostMilestoneLogic.TARGET);

        int activeColor = ContextCompat.getColor(requireContext(), R.color.colorPrimary);
        int inactiveColor = ContextCompat.getColor(requireContext(), R.color.surfaceVariant);
        if (miningBoostSegments != null) {
            for (int i = 0; i < miningBoostSegments.length; i++) {
                if (miningBoostSegments[i] != null) {
                    miningBoostSegments[i].setBackgroundColor(i < filled ? activeColor : inactiveColor);
                }
            }
        }

        if (btnMiningBoost != null) {
            if (complete) {
                btnMiningBoost.setText("Boost unlocked");
                btnMiningBoost.setEnabled(false);
                btnMiningBoost.setAlpha(0.6f);
            } else {
                btnMiningBoost.setText("Watch Ad • Boost");
                btnMiningBoost.setEnabled(true);
                btnMiningBoost.setAlpha(1.0f);
            }
        }
    }

    private void setAdSlotHeight(int height) {
        if (nativeAdMiningContainer == null) return;
        ViewGroup.LayoutParams lp = nativeAdMiningContainer.getLayoutParams();
        if (lp == null) return;
        lp.height = height;
        nativeAdMiningContainer.setLayoutParams(lp);
    }

    private void loadNativeAdMining() {
        if (nativeAdMiningContainer == null || nativeAdMiningLoaded || getContext() == null || isHidden()) return;
        // INVISIBLE (not GONE): avoids the MediaView SurfaceView position-lag bug that
        // renders a video creative outside the ad view when first revealed (see
        // HomeFragment.loadNativeAdHome() for the full explanation).
        nativeAdMiningContainer.setVisibility(View.INVISIBLE);
        // ...but 1px tall while loading: INVISIBLE alone kept the whole ad's height as a
        // blank gap between the start button and the orb until (and unless) an ad arrived.
        setAdSlotHeight(1);
        NativeAdView adView = nativeAdMiningContainer.findViewById(R.id.native_ad_view);
        if (adView == null) return;
        NativeAdManager.getInstance().loadNativeAd(requireContext(),
                NativeAdManager.NATIVE_AD_FEED,
                NATIVE_AD_MINING_KEY,
                new NativeAdManager.NativeAdCallback() {
                    @Override
                    public void onAdLoaded(NativeAd nativeAd) {
                        if (!isAdded() || nativeAdMiningContainer == null) return;
                        nativeAdMiningLoaded = true;
                        NativeAdManager.getInstance().populateNativeAdView(nativeAd, adView);
                        setAdSlotHeight(ViewGroup.LayoutParams.WRAP_CONTENT);
                        nativeAdMiningContainer.setVisibility(View.VISIBLE);
                    }
                    @Override
                    public void onAdLoadFailed(String error) {
                        if (nativeAdMiningContainer != null) {
                            nativeAdMiningContainer.setVisibility(View.GONE);
                        }
                    }
                });
    }

    private void onMiningActionTapped() {
        if (!isAdded() || getContext() == null) return;

        if (isSessionActive()) {
            // Show exact user screenshot feedback: "Mining already started"
            ToastUtils.showInfo(requireContext(), "Mining already started");
        } else {
            startSessionGatedByAd();
        }
    }

    /**
     * Mining sessions only start after a watched rewarded ad — there is no free-start
     * path. If the ad can't be shown (no fill, no consent, cooldown, etc.) the session
     * simply does not start; the user stays on the idle state and can try again.
     */
    private void startSessionGatedByAd() {
        if (getActivity() == null || getContext() == null) return;

        if (btnMiningAction != null) {
            btnMiningAction.setText("Loading Ad...");
            btnMiningAction.setEnabled(false);
        }

        final boolean[] rewardEarned = {false};
        AdManager.getInstance().showRewardedAd(
                getActivity(),
                AdManager.RewardedPlacementType.SESSION_START,
                new AdManager.RewardedAdCallback() {
                    @Override public void onAdShowed() {}

                    @Override
                    public void onRewardEarned(AdManager.RewardedPlacementType placement, double rewardAmount) {
                        rewardEarned[0] = true;
                        if (!isAdded()) return;
                        start24hSession();
                    }

                    @Override
                    public void onAdDismissed() {
                        if (!isAdded()) return;
                        if (!isSessionActive()) {
                            refreshMiningUI();
                            if (!rewardEarned[0]) {
                                ToastUtils.showInfo(requireContext(), "Watch the full ad to start mining");
                            }
                        }
                    }

                    @Override
                    public void onAdNotAvailable(String reason) {
                        if (!isAdded()) return;
                        refreshMiningUI();
                        String msg = (reason != null && !reason.trim().isEmpty())
                                ? reason
                                : "Ad is not ready right now. Please try again shortly.";
                        ToastUtils.showInfo(requireContext(), msg);
                    }

                    @Override public void onAdLoading() {}
                });
    }

    // Same single source of truth as HomeFragment (stored server sessionEndAt vs server time).
    // The old max() over DailyMiningActivationManager / MiningSyncManager / user timers could
    // keep showing "1h 2m left" after the real session had already ended.
    private boolean isSessionActive() {
        if (getContext() == null) return false;
        return UserRepository.getInstance().isSessionCurrentlyActive(requireContext());
    }

    private long getSessionRemainingMs() {
        if (getContext() == null) return 0;
        return UserRepository.getInstance().getSessionRemainingMs(requireContext());
    }

    /** "23h 59m left" / "42m left" — hides seconds once under a minute is meaningless noise. */
    private String formatTimeLeft(long remainingMs) {
        long totalMinutes = Math.max(0, remainingMs) / 60000L;
        long hours = totalMinutes / 60;
        long minutes = totalMinutes % 60;
        if (hours > 0) {
            return hours + "h " + minutes + "m left";
        }
        return minutes + "m left";
    }

    private void start24hSession() {
        Context ctx = getContext();
        if (ctx == null) return;
        Context appCtx = ctx.getApplicationContext();

        double rateForNewSession = currentEffectiveRatePerHour;
        if (btnMiningAction != null) {
            btnMiningAction.setText("Starting Session...");
            btnMiningAction.setEnabled(false);
        }

        UserRepository.getInstance().startNewCloudSession(appCtx, rateForNewSession,
                new UserRepository.SessionStartCallback() {
                    @Override
                    public void onStarted(long newSessionStartAt, long newSessionEndAt, double settledLyx) {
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
                            if (settledLyx > 0) {
                                ToastUtils.showSuccess(requireContext(), "+"
                                        + String.format(java.util.Locale.US, "%,.2f", settledLyx)
                                        + " LYX added to your balance · New 24h session started");
                            } else {
                                ToastUtils.showSuccess(requireContext(), "24h mining session active — 1x rate");
                            }

                            refreshMiningUI();

                            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.TIRAMISU) {
                                if (requireContext().checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS)
                                        != PackageManager.PERMISSION_GRANTED) {
                                    try {
                                        requestPermissions(new String[]{android.Manifest.permission.POST_NOTIFICATIONS},
                                                REQ_NOTIF_PERMISSION);
                                    } catch (Exception ignored) {}
                                }
                            }
                        });
                    }

                    @Override
                    public void onError(Exception e) {
                        android.util.Log.e("MiningFragment", "Failed to start new Cloud Session", e);
                        if (isAdded()) {
                            requireActivity().runOnUiThread(() -> {
                                if (!isAdded()) return;
                                refreshMiningUI();
                                ToastUtils.showError(requireContext(), "Could not start session - please try again.");
                            });
                        }
                    }
                });
    }

    private void setupUserDataListener() {
        userDataListener = user -> {
            if (!isAdded()) return;
            requireActivity().runOnUiThread(this::refreshMiningUI);
        };
        UserRepository.getInstance().addUserDataListener(userDataListener);
    }

    private void refreshMiningUI() {
        if (!isAdded() || getContext() == null) return;

        UserRepository.UserProfile user = UserRepository.getInstance().getCurrentUser();
        long remaining = getSessionRemainingMs();
        isMiningSessionActive = isSessionActive() && remaining > 0;

        // 1. Live Lifetime Balance
        double balance = UserRepository.getInstance().getLiveLifetimeBalance(requireContext());
        if (txtMiningBalance != null) {
            txtMiningBalance.setText(String.format(Locale.US, "%,.2f", balance));
        }

        // 2. Effective Rate per Hour
        double baseRate = EarningFormula.sessionBaseRate(UserRepository.getInstance().getCurrentConfig());
        boolean ogLegend = user != null && user.isOgLegend;
        int maxSquad = (user != null && user.isAmbassador) ? 50 : 10;
        int activeSquad = Math.max(0, Math.min(maxSquad, user != null ? user.activeReferrals : 0));
        double squadBoost = activeSquad * EarningFormula.SQUAD_BOOST_PER_MEMBER;
        double trustBoost = UserRepository.getInstance().getTrustCircleBoost();
        long serverNowForRate = AntiCheatValidator.getInstance(requireContext()).getServerTime();
        boolean ad2xActive = user != null && EarningFormula.isAd2xActive(user.boostExpiresAt, serverNowForRate);
        double milestoneMult = DailyBoostMilestoneManager.getInstance(requireContext())
                .getMultiplier(requireContext(), serverNowForRate);

        currentEffectiveRatePerHour = EarningFormula.calculateEffectiveRate(
                baseRate, ogLegend, trustBoost, squadBoost, ad2xActive) * milestoneMult;

        if (txtMiningRatePerHour != null) {
            // While mining, show what THIS session earns (locked rate + mid-session boosts).
            double sessionRate = UserRepository.getInstance().getCurrentSessionRate(requireContext());
            txtMiningRatePerHour.setText(String.format(Locale.US, "%.2f/h",
                    sessionRate > 0 ? sessionRate : currentEffectiveRatePerHour));
        }

        // 3. Status Pill
        if (dotMiningStatus != null && txtMiningStatus != null) {
            if (isMiningSessionActive) {
                dotMiningStatus.setBackgroundTintList(android.content.res.ColorStateList.valueOf(Color.parseColor("#10B981")));
                txtMiningStatus.setText("Mining Active");
                txtMiningStatus.setTextColor(ContextCompat.getColor(requireContext(), R.color.textPrimary));
            } else {
                dotMiningStatus.setBackgroundTintList(android.content.res.ColorStateList.valueOf(Color.parseColor("#94A3B8")));
                txtMiningStatus.setText("Mining Idle");
                txtMiningStatus.setTextColor(ContextCompat.getColor(requireContext(), R.color.textTertiary));
            }
        }

        // 4. Centerpiece Orb
        if (miningBlobView != null) {
            miningBlobView.setMining(isMiningSessionActive);
            // What THIS session earns per second: base only once the bonus cap is reached,
            // 0 once nothing more can be earned.
            UserRepository repo = UserRepository.getInstance();
            boolean capped = repo.isSessionMaxReached(requireContext());
            double sessionRate = repo.isSessionBonusCapped(requireContext())
                    ? repo.getSessionBaseRate() : repo.getCurrentSessionRate(requireContext());
            miningBlobView.setEarningRate(isMiningSessionActive && !capped
                    ? (sessionRate > 0 ? sessionRate : currentEffectiveRatePerHour) / 3600.0 : 0.0);
            miningBlobView.setSessionEarnings(UserRepository.getInstance().getLiveSessionAccrued(requireContext()));
            miningBlobView.setSessionProgress(isMiningSessionActive
                    ? Math.min(1f, Math.max(0f, (SESSION_MS - remaining) / (float) SESSION_MS)) : 0f);
            if (user != null) {
                miningBlobView.setSecurityCircleCount(user.trustCircleCount);
            }
        }

        // 5. Node Hashrate Card
        if (txtHashrateValue != null && txtHashrateSub != null) {
            if (isMiningSessionActive) {
                long elapsed = Math.min(SESSION_MS, Math.max(0, SESSION_MS - remaining));
                float progressPercent = (elapsed * 100f) / SESSION_MS;
                txtHashrateValue.setText(String.format(Locale.US, "%.1f%%", progressPercent));
                txtHashrateSub.setText(formatElapsed(elapsed) + " / 24h");
            } else {
                txtHashrateValue.setText("0.0%");
                txtHashrateSub.setText("Not started");
            }
        }

        if (txtMiningTimeLeft != null) {
            txtMiningTimeLeft.setText(isMiningSessionActive ? formatTimeLeft(remaining) : "");
            txtMiningTimeLeft.setVisibility(isMiningSessionActive ? View.VISIBLE : View.GONE);
        }
        // Idle: the status pill and progress card already say no session is running.
        if (txtMiningAccrued != null) {
            txtMiningAccrued.setVisibility(isMiningSessionActive ? View.VISIBLE : View.GONE);
        }

        // 6. Mining Streak Card
        int streakCount = user != null ? user.streakCount : 0;
        if (txtMiningStreakValue != null) {
            txtMiningStreakValue.setText(streakCount + (streakCount == 1 ? " day" : " days"));
        }
        if (txtMiningStreakBonus != null) {
            // The streak pays a daily claim on Home (5 -> 10 -> 20 ... LYX); it is not a rate
            // bonus, so don't show a "+X%" the server never applies.
            txtMiningStreakBonus.setText(streakCount > 0 ? "Claim daily on Home" : "Start today on Home");
        }

        // 7. Bottom Button Text & State
        if (btnMiningAction != null) {
            if (isMiningSessionActive) {
                btnMiningAction.setText("Mining active");
                btnMiningAction.setEnabled(true); // Still clickable to show "Mining already started"
                btnMiningAction.setBackgroundTintList(android.content.res.ColorStateList.valueOf(
                        ContextCompat.getColor(requireContext(), R.color.cardBackground)));
                btnMiningAction.setStrokeColor(android.content.res.ColorStateList.valueOf(
                        ContextCompat.getColor(requireContext(), R.color.colorPrimary)));
                btnMiningAction.setStrokeWidth(2);
                btnMiningAction.setTextColor(ContextCompat.getColor(requireContext(), R.color.colorPrimary));
            } else {
                btnMiningAction.setText("Watch Ad to Start Mining");
                btnMiningAction.setEnabled(true);
                btnMiningAction.setBackgroundTintList(android.content.res.ColorStateList.valueOf(
                        ContextCompat.getColor(requireContext(), R.color.colorPrimary)));
                btnMiningAction.setStrokeWidth(0);
                btnMiningAction.setTextColor(ContextCompat.getColor(requireContext(), R.color.on_primary));
            }
        }

        // 8. Daily Boost controls
        updateMiningBoostUI();
        if (miningSkeletonOverlay != null) SkeletonLoader.hide(miningSkeletonOverlay);
    }

    private void startMiningTimer() {
        stopMiningTimer();
        timerRunnable = new Runnable() {
            @Override
            public void run() {
                if (!isAdded() || getView() == null) return;

                long remaining = getSessionRemainingMs();
                boolean active = isSessionActive() && remaining > 0;

                if (active) {
                    long elapsed = Math.min(SESSION_MS, Math.max(0, SESSION_MS - remaining));
                    // Must match exactly what HomeFragment.claimSessionRewards() will actually pay
                    // for this session - the rate frozen at session start (sessionEffectiveRate),
                    // not currentEffectiveRatePerHour's live-recomputed rate. Otherwise this ticking
                    // number drifts from (and can exceed or undershoot) the eventual credited
                    // amount whenever a boost activates/expires mid-session.
                    double sessionAccrued = UserRepository.getInstance().getLiveSessionAccrued(requireContext());
                    if (txtMiningAccrued != null) {
                        txtMiningAccrued.setText(UserRepository.getInstance().isSessionMaxReached(requireContext())
                                ? String.format(Locale.US, "+%.0f LYX · session max reached", sessionAccrued)
                                : String.format(Locale.US, "+%.4f LYX", sessionAccrued));
                    }
                    TextView breakdown = getView().findViewById(R.id.txtMiningBreakdown);
                    if (breakdown != null) {
                        double[] split = UserRepository.getInstance().getLiveSessionSplit(requireContext());
                        boolean newModel = UserRepository.getInstance().getSessionBaseRate() > 0;
                        breakdown.setVisibility(newModel ? View.VISIBLE : View.GONE);
                        if (newModel) {
                            breakdown.setText(String.format(Locale.US, "%.2f / %.0f base + %.2f bonus%s",
                                    split[0], UserRepository.getInstance().getSessionBaseCap(), split[1],
                                    UserRepository.getInstance().isSessionBonusCapped(requireContext())
                                            ? " (bonus max)" : ""));
                        }
                    }

                    // Update hashrate completion percentage
                    float progressPercent = (elapsed * 100f) / SESSION_MS;
                    if (txtHashrateValue != null) {
                        txtHashrateValue.setText(String.format(Locale.US, "%.1f%%", progressPercent));
                    }
                    if (txtHashrateSub != null) {
                        txtHashrateSub.setText(formatElapsed(elapsed) + " / 24h");
                    }
                    if (miningBlobView != null) {
                        miningBlobView.setSessionProgress(elapsed / (float) SESSION_MS);
                    }
                    if (txtMiningTimeLeft != null) {
                        txtMiningTimeLeft.setText(formatTimeLeft(remaining));
                    }
                } else {
                    if (txtMiningAccrued != null) txtMiningAccrued.setVisibility(View.GONE);
                    if (txtMiningTimeLeft != null) txtMiningTimeLeft.setVisibility(View.GONE);
                    // Auto-credit the finished session (cheap no-op unless ended & unsettled).
                    UserRepository.getInstance().settleExpiredSessionIfDue(requireContext(), (start, credited) -> {
                        if (!isAdded() || getContext() == null) return;
                        ToastUtils.showSuccess(requireContext(), "+"
                                + String.format(Locale.US, "%,.2f", credited) + " LYX auto-credited");
                        refreshMiningUI();
                    });
                    if (isMiningSessionActive) {
                        // Transitioned from active to expired
                        refreshMiningUI();
                    }
                }

                timerHandler.postDelayed(this, 1000);
            }
        };
        timerHandler.post(timerRunnable);
    }

    private static String formatElapsed(long ms) {
        long h = ms / 3_600_000L;
        long m = (ms % 3_600_000L) / 60_000L;
        return h + "h " + m + "m";
    }

    private void stopMiningTimer() {
        if (timerRunnable != null) {
            timerHandler.removeCallbacks(timerRunnable);
            timerRunnable = null;
        }
    }

    @Override
    public void onResume() {
        super.onResume();
        if (miningBlobView != null) {
            miningBlobView.resumeAnimation();
        }
        refreshMiningUI();
        loadNativeAdMining();
    }

    @Override
    public void onPause() {
        super.onPause();
        if (miningBlobView != null) {
            miningBlobView.pauseAnimation();
        }
    }

    @Override
    public void onHiddenChanged(boolean hidden) {
        super.onHiddenChanged(hidden);
        // Tabs use hide/show (not onDestroyView).
        // Detach (not destroy) so the video surface can't float over the next tab while the
        // loaded ad stays cached and is reused on show - no new request per tab switch.
        if (hidden) {
            NativeAdManager.getInstance().detachAdView(nativeAdMiningContainer);
            nativeAdMiningLoaded = false;
        } else {
            NativeAdManager.getInstance().reattachAdView(nativeAdMiningContainer);
            loadNativeAdMining();
        }
    }

    @Override
    public void onDestroyView() {
        super.onDestroyView();
        stopMiningTimer();
        if (userDataListener != null) {
            UserRepository.getInstance().removeUserDataListener(userDataListener);
            userDataListener = null;
        }
        nativeAdMiningLoaded = false;
        nativeAdMiningContainer = null;
    }
}
