package network.lynx.app;

import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageView;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.google.android.material.button.MaterialButton;
import com.google.android.material.bottomsheet.BottomSheetDialogFragment;

import java.util.Locale;

/**
 * DailySpinBottomSheet — the first BottomSheetDialogFragment in this codebase. Supersedes the
 * previous full-screen SpinActivity: same SpinWheelView wheel, same AdManager-gated rewarded-ad
 * flow, now backed by DailySpinManager's 5-spin (1 free + 4 ad) schema instead of the old 3-spin
 * one. Modal entry point only — all eligibility/reward logic lives in DailySpinManager.
 */
public class DailySpinBottomSheet extends BottomSheetDialogFragment {

    public static final String TAG = "DailySpinBottomSheet";

    private SpinWheelView wheel;
    private TextView remainingPill;
    private TextView statusPill;
    private TextView resultView;
    private MaterialButton btnAction;

    private DailySpinManager.State currentState = new DailySpinManager.State(0, 0);
    private boolean spinning = false;
    // True from tap until the free-spin/ad-gated claim settles (onSpinResult/onRejected/onError).
    // Kept separate from `spinning` so the button shows "Loading Ad..." — not "Spinning..." —
    // while the rewarded ad is still loading/showing and no reward has landed yet.
    private boolean claimInFlight = false;
    private final Handler cooldownHandler = new Handler(Looper.getMainLooper());
    private Runnable cooldownTicker;

    public static void show(@NonNull androidx.fragment.app.FragmentManager fragmentManager) {
        // show() after onSaveInstanceState throws IllegalStateException (e.g. a queued tap
        // dispatched while the host is stopping); drop the request instead.
        if (fragmentManager.isStateSaved() || fragmentManager.findFragmentByTag(TAG) != null) return;
        new DailySpinBottomSheet().show(fragmentManager, TAG);
    }

    @Nullable
    @Override
    public View onCreateView(@NonNull LayoutInflater inflater, @Nullable ViewGroup container,
                              @Nullable Bundle savedInstanceState) {
        return inflater.inflate(R.layout.bottom_sheet_daily_spin, container, false);
    }

    @Override
    public void onViewCreated(@NonNull View view, @Nullable Bundle savedInstanceState) {
        super.onViewCreated(view, savedInstanceState);

        wheel = view.findViewById(R.id.spinSheetWheel);
        remainingPill = view.findViewById(R.id.spinSheetRemainingPill);
        statusPill = view.findViewById(R.id.spinSheetStatusPill);
        resultView = view.findViewById(R.id.spinSheetResult);
        btnAction = view.findViewById(R.id.btnSpinSheetAction);

        wheel.setLabels(buildLabels());

        ImageView closeBtn = view.findViewById(R.id.btnSpinSheetClose);
        if (closeBtn != null) {
            closeBtn.setOnClickListener(v -> dismissAllowingStateLoss());
        }

        btnAction.setOnClickListener(v -> onActionClicked());

        refreshState();
    }

    private String[] buildLabels() {
        double[] amounts = DailySpinManager.REWARD_AMOUNTS;
        String[] labels = new String[amounts.length];
        for (int i = 0; i < amounts.length; i++) {
            if (i == DailySpinManager.BOOST_JACKPOT_INDEX) {
                labels[i] = "2x";
            } else {
                double r = amounts[i];
                labels[i] = "+" + (r == Math.floor(r) ? String.valueOf((long) r) : String.valueOf(r));
            }
        }
        return labels;
    }

    private void refreshState() {
        if (getContext() == null) return;
        DailySpinManager.getInstance().getSpinState(requireContext(), state -> {
            if (!isAdded()) return;
            requireActivity().runOnUiThread(() -> {
                if (!isAdded()) return;
                currentState = state;
                updateUI();
                startCooldownTickerIfNeeded();
            });
        });
    }

    private void startCooldownTickerIfNeeded() {
        stopCooldownTicker();
        if (currentState.spinsRemaining() <= 0 || currentState.nextSpinIsFree()) return;
        cooldownTicker = new Runnable() {
            @Override
            public void run() {
                if (!isAdded()) return;
                updateUI();
                if (currentState.cooldownRemainingMs(AntiCheatValidator.getInstance(requireContext()).getServerTime()) > 0) {
                    cooldownHandler.postDelayed(this, 1000);
                }
            }
        };
        cooldownHandler.postDelayed(cooldownTicker, 1000);
    }

    private void stopCooldownTicker() {
        if (cooldownTicker != null) {
            cooldownHandler.removeCallbacks(cooldownTicker);
            cooldownTicker = null;
        }
    }

    private void onActionClicked() {
        // Double-tap guard: spinning/claimInFlight are set synchronously below, before any
        // async ad call, so a second tap during an in-flight spin is already blocked here - no
        // need for a second guard reading AdManager's live, third-party-owned state. That extra
        // read used to be able to come back stale (e.g. SHOWING from a spin that already fully
        // resolved) and silently `return` with zero feedback - tapping the button would just do
        // nothing, which is exactly the "spin not working" symptom. showRewardedAd() itself
        // already handles LOADING/COOLDOWN/consent/debounce internally.
        if (spinning || claimInFlight || getActivity() == null) return;
        if (currentState.spinsRemaining() <= 0) return;

        boolean isFree = currentState.nextSpinIsFree();
        claimInFlight = true;
        // Free spins have no ad gap — safe to show "Spinning..." right away. Ad-gated spins
        // stay on "Loading Ad..." (see updateUI) until onRewardEarned actually lands; this is
        // what used to be a stuck/mislabeled "Spinning..." button on an early ad dismiss.
        if (isFree) spinning = true;
        updateUI();

        DailySpinManager.SpinCallback callback = new DailySpinManager.SpinCallback() {
            @Override
            public void onSpinResult(int rewardIndex, double rewardAmount, boolean isBoostJackpot) {
                if (!isAdded()) return;
                requireActivity().runOnUiThread(() -> {
                    if (!isAdded()) return;
                    spinning = true;
                    updateUI();
                    resultView.setText("");
                    wheel.spinTo(rewardIndex, 4200, () -> {
                        if (!isAdded()) return;
                        String message = isBoostJackpot
                                ? "2x Session Boost active for 2 hours"
                                : "+" + formatLyx(rewardAmount) + " LYX added";
                        resultView.setText(message);
                        ToastUtils.showSuccess(requireContext(), message);
                        spinning = false;
                        claimInFlight = false;
                        refreshState();
                    });
                });
            }

            @Override
            public void onRejected(String reason) {
                if (!isAdded()) return;
                requireActivity().runOnUiThread(() -> {
                    if (!isAdded()) return;
                    spinning = false;
                    claimInFlight = false;
                    ToastUtils.showInfo(requireContext(), reason);
                    refreshState();
                });
            }

            @Override
            public void onError(String reason) {
                if (!isAdded()) return;
                requireActivity().runOnUiThread(() -> {
                    if (!isAdded()) return;
                    spinning = false;
                    claimInFlight = false;
                    ToastUtils.showInfo(requireContext(), reason);
                    updateUI();
                });
            }
        };

        if (isFree) {
            DailySpinManager.getInstance().requestFreeSpin(requireContext(), callback);
        } else {
            DailySpinManager.getInstance().requestAdGatedSpin(requireActivity(), callback);
        }
    }

    private String formatLyx(double amount) {
        return amount == Math.floor(amount) ? String.valueOf((long) amount) : String.valueOf(amount);
    }

    private void updateUI() {
        if (getContext() == null) return;
        int remaining = currentState.spinsRemaining();
        remainingPill.setText(String.format(Locale.US, "Spins Remaining: %d/%d",
                remaining, DailySpinManager.TOTAL_SPINS_PER_DAY));

        long cooldownRemaining = currentState.cooldownRemainingMs(
                AntiCheatValidator.getInstance(requireContext()).getServerTime());
        if (remaining <= 0) {
            statusPill.setText("Come Back Tomorrow");
        } else if (cooldownRemaining > 0) {
            long totalSec = cooldownRemaining / 1000L;
            statusPill.setText(String.format(Locale.US, "Cooldown: %02d:%02d", totalSec / 60, totalSec % 60));
        } else {
            statusPill.setText("Next Spin: Ready");
        }

        // Gating on our own spinning/claimInFlight flags only - NOT a live AdManager.getAdState()
        // read. onUserEarnedReward (which resolves claimInFlight via onSpinResult/onRejected/
        // onError) fires while the ad is still AdState.SHOWING, before
        // onAdDismissedFullScreenContent flips it to COOLDOWN - and nothing re-invokes
        // updateUI() after that transition, so a live adBusy read here could compute "busy"
        // once and never get re-evaluated, freezing the button disabled on "Loading Ad..."
        // forever. spinning/claimInFlight are set by this fragment itself and are always
        // correct at the moment updateUI() runs.
        boolean canSpin = !spinning && !claimInFlight && remaining > 0 && cooldownRemaining <= 0;
        btnAction.setEnabled(canSpin);
        btnAction.setAlpha(canSpin ? 1.0f : 0.5f);

        if (spinning) {
            btnAction.setText("Spinning...");
        } else if (claimInFlight) {
            btnAction.setText("Loading Ad...");
        } else if (remaining <= 0) {
            btnAction.setText("Come Back Tomorrow");
        } else if (currentState.nextSpinIsFree()) {
            btnAction.setText("Spin Free (1/" + DailySpinManager.TOTAL_SPINS_PER_DAY + ")");
        } else {
            btnAction.setText("Watch Ad & Spin (" + (remaining) + "/" + DailySpinManager.TOTAL_SPINS_PER_DAY + ")");
        }
    }

    @Override
    public void onDestroyView() {
        super.onDestroyView();
        stopCooldownTicker();
    }
}
