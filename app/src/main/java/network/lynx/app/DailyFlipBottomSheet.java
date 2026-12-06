package network.lynx.app;

import android.animation.Animator;
import android.animation.AnimatorListenerAdapter;
import android.animation.AnimatorSet;
import android.animation.ObjectAnimator;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.view.animation.AccelerateInterpolator;
import android.view.animation.DecelerateInterpolator;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.google.android.material.bottomsheet.BottomSheetDialogFragment;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.TimeUnit;

/**
 * DailyFlipBottomSheet — 3 face-down cards, up to 4 ad-gated flips/day (DailyFlipManager).
 * Mirrors DailySpinBottomSheet's modal shape: all eligibility/reward logic lives in the
 * manager, this is display-only. Unlike the spin wheel (one shared control), each of the 3
 * cards is independently tappable — tapping any card attempts the next flip; the other two
 * cards get a brief, purely cosmetic reveal (never credited) so the deck feels alive, then the
 * whole deck resets face-down for the next flip if any remain.
 */
public class DailyFlipBottomSheet extends BottomSheetDialogFragment {

    public static final String TAG = "DailyFlipBottomSheet";
    private static final int CARD_COUNT = 3;
    private static final long REDECK_DELAY_MS = 2200L;
    private static final long FLIP_HALF_OUT_MS = 180L;
    private static final long FLIP_HALF_IN_MS = 220L;
    private static final long COSMETIC_STAGGER_MS = 140L;
    private static final float COSMETIC_ALPHA = 0.45f;
    private static final float DISABLED_ALPHA = 0.4f;

    private TextView resultView;
    private TextView hintView;
    private TextView remainingPill;
    private TextView statusPill;
    private final View[] cardContainers = new View[CARD_COUNT];
    private final View[] cardFronts = new View[CARD_COUNT];
    private final View[] cardBacks = new View[CARD_COUNT];
    private final TextView[] cardPrizeTexts = new TextView[CARD_COUNT];
    private final TextView[] cardPrizeUnits = new TextView[CARD_COUNT];
    private final TextView[] cardPrizeLabels = new TextView[CARD_COUNT];

    private DailyFlipManager.State currentState = new DailyFlipManager.State(0);
    /** True from the tap until the manager resolves (ad + claim). */
    private boolean flipInFlight = false;
    /** True while the reveal is on screen, until the deck is reset - blocks a second flip
     *  starting on top of a still-animating / still-displayed reveal. */
    private boolean revealing = false;
    private int pendingCardIndex = -1;

    private final Handler handler = new Handler(Looper.getMainLooper());
    private Runnable redeckRunnable;
    private Runnable countdownRunnable;
    private final List<Animator> runningAnimators = new ArrayList<>();

    public static void show(@NonNull androidx.fragment.app.FragmentManager fragmentManager) {
        // show() after onSaveInstanceState throws IllegalStateException (e.g. a queued tap
        // dispatched while the host is stopping); drop the request instead.
        if (fragmentManager.isStateSaved() || fragmentManager.findFragmentByTag(TAG) != null) return;
        new DailyFlipBottomSheet().show(fragmentManager, TAG);
    }

    @Nullable
    @Override
    public View onCreateView(@NonNull LayoutInflater inflater, @Nullable ViewGroup container,
                             @Nullable Bundle savedInstanceState) {
        return inflater.inflate(R.layout.bottom_sheet_daily_flip, container, false);
    }

    @Override
    public void onViewCreated(@NonNull View view, @Nullable Bundle savedInstanceState) {
        super.onViewCreated(view, savedInstanceState);

        resultView = view.findViewById(R.id.txtFlipResult);
        hintView = view.findViewById(R.id.txtFlipHint);
        remainingPill = view.findViewById(R.id.txtFlipRemainingPill);
        statusPill = view.findViewById(R.id.txtFlipStatusPill);

        int[] containerIds = {R.id.flipCard0, R.id.flipCard1, R.id.flipCard2};
        // Pushes the virtual camera back so a 90deg rotationY doesn't fisheye-warp the card;
        // scaled by density so the perspective looks the same on every screen.
        float cameraDistance = 8000 * getResources().getDisplayMetrics().density;

        for (int i = 0; i < CARD_COUNT; i++) {
            View card = view.findViewById(containerIds[i]);
            cardContainers[i] = card;
            cardFronts[i] = card.findViewById(R.id.flipCardFront);
            cardBacks[i] = card.findViewById(R.id.flipCardBack);
            cardPrizeTexts[i] = card.findViewById(R.id.txtFlipPrize);
            cardPrizeUnits[i] = card.findViewById(R.id.txtFlipPrizeUnit);
            cardPrizeLabels[i] = card.findViewById(R.id.txtFlipPrizeLabel);
            cardFronts[i].setCameraDistance(cameraDistance);
            cardBacks[i].setCameraDistance(cameraDistance);

            final int cardIndex = i;
            card.setOnClickListener(v -> onCardTapped(cardIndex));
        }

        View closeBtn = view.findViewById(R.id.btnFlipSheetClose);
        if (closeBtn != null) {
            closeBtn.setOnClickListener(v -> dismissAllowingStateLoss());
        }

        resetDeckToFaceDown();
        updateUI();
        refreshState();
    }

    /** True while this sheet still has a live view hierarchy to touch. */
    private boolean isUiAlive() {
        return isAdded() && getView() != null && getActivity() != null;
    }

    /** Async callbacks (Firebase / AdManager) may arrive on any thread and after dismiss. */
    private void runOnUiIfAlive(@NonNull Runnable action) {
        handler.post(() -> {
            if (isUiAlive()) action.run();
        });
    }

    private void refreshState() {
        if (getContext() == null) return;
        DailyFlipManager.getInstance().getFlipState(requireContext(), state -> runOnUiIfAlive(() -> {
            currentState = state;
            if (!revealing && !flipInFlight) resetDeckToFaceDown();
            updateUI();
        }));
    }

    private void onCardTapped(int cardIndex) {
        // Double-tap guard: flipInFlight is set synchronously below, before any async ad call,
        // so a second tap on any card during an in-flight flip is already blocked here. We do
        // NOT read AdManager's live state here (it can be stale - see updateUI());
        // showRewardedAd() itself handles LOADING/COOLDOWN/consent/debounce internally.
        if (flipInFlight || revealing || !isUiAlive()) return;
        if (currentState.flipsRemaining() <= 0) {
            ToastUtils.showInfo(requireContext(), "All " + DailyFlipManager.TOTAL_FLIPS_PER_DAY
                    + " flips used today. Come back tomorrow");
            return;
        }

        flipInFlight = true;
        pendingCardIndex = cardIndex;
        resultView.setText("");
        updateUI();

        DailyFlipManager.getInstance().requestFlip(requireActivity(), cardIndex, new DailyFlipManager.FlipCallback() {
            @Override
            public void onFlipResult(int flippedCardIndex, int rewardIndex, double rewardAmount, boolean isBoostJackpot) {
                runOnUiIfAlive(() -> revealCards(flippedCardIndex, rewardIndex, rewardAmount, isBoostJackpot));
            }

            @Override
            public void onRejected(int rejectedCardIndex, String reason) {
                runOnUiIfAlive(() -> onFlipFailed(reason));
            }

            @Override
            public void onError(int erroredCardIndex, String reason) {
                runOnUiIfAlive(() -> onFlipFailed(reason));
            }
        });
    }

    private void onFlipFailed(String reason) {
        flipInFlight = false;
        pendingCardIndex = -1;
        ToastUtils.showInfo(requireContext(), reason);
        updateUI();
    }

    /** Flips the tapped card for real (its reward is already credited); the other two cards get
     *  a purely cosmetic, never-credited reveal at reduced opacity so the deck feels alive. */
    private void revealCards(int flippedCardIndex, int rewardIndex, double rewardAmount, boolean isBoostJackpot) {
        if (flippedCardIndex < 0 || flippedCardIndex >= CARD_COUNT) flippedCardIndex = 0;

        stopRedeckTimer();
        cancelAnimators();
        resetDeckToFaceDown();

        bindFace(flippedCardIndex, rewardAmount, isBoostJackpot, true);
        Animator main = buildFlip(flippedCardIndex, 1f);
        final int winnerIndex = flippedCardIndex;
        main.addListener(new AnimatorListenerAdapter() {
            private boolean cancelled;

            @Override
            public void onAnimationCancel(Animator animation) {
                cancelled = true;
            }

            @Override
            public void onAnimationEnd(Animator animation) {
                if (!cancelled && isUiAlive()) popCard(cardBacks[winnerIndex]);
            }
        });
        startTracked(main);

        DailyFlipManager mgr = DailyFlipManager.getInstance();
        long delay = FLIP_HALF_OUT_MS + FLIP_HALF_IN_MS + 120L;
        for (int i = 0; i < CARD_COUNT; i++) {
            if (i == flippedCardIndex) continue;
            // Cosmetic-only roll for display - never claimed, never credited, distinct from the
            // one real roll DailyFlipManager already made and credited server-side above.
            int cosmeticIndex = mgr.rollWeightedIndex();
            bindFace(i, DailyFlipManager.REWARD_AMOUNTS[cosmeticIndex],
                    cosmeticIndex == DailyFlipManager.BOOST_JACKPOT_INDEX, false);
            Animator cosmetic = buildFlip(i, COSMETIC_ALPHA);
            cosmetic.setStartDelay(delay);
            startTracked(cosmetic);
            delay += COSMETIC_STAGGER_MS;
        }

        String message = isBoostJackpot
                ? "+30m 2x Rate Boost activated"
                : "+" + formatLyx(rewardAmount) + " LYX added";
        resultView.setText(message);
        ToastUtils.showSuccess(requireContext(), message);

        currentState = new DailyFlipManager.State(currentState.flipsUsedToday + 1);
        flipInFlight = false;
        pendingCardIndex = -1;
        revealing = true;
        updateUI();

        // Re-deck after the reveal has been visible for a moment (also when no flips remain,
        // so the sheet settles into its clear "come back tomorrow" state instead of freezing
        // on a half-dimmed reveal).
        redeckRunnable = this::redeckForNextFlip;
        handler.postDelayed(redeckRunnable, REDECK_DELAY_MS);
    }

    private void bindFace(int index, double amount, boolean isBoost, boolean isWinner) {
        if (isBoost) {
            cardPrizeTexts[index].setText("2x");
            cardPrizeUnits[index].setText("BOOST · 30M");
        } else {
            cardPrizeTexts[index].setText("+" + formatLyx(amount));
            cardPrizeUnits[index].setText("LYX");
        }
        cardPrizeTexts[index].setTextColor(androidx.core.content.ContextCompat.getColor(requireContext(),
                isWinner ? R.color.colorPrimary : R.color.textPrimary));
        cardPrizeLabels[index].setVisibility(isWinner ? View.VISIBLE : View.INVISIBLE);
        cardBacks[index].setBackgroundResource(isWinner ? R.drawable.bg_flip_card_face_won : R.drawable.bg_swiss_card);
        String prize = isBoost ? "2x rate boost for 30 minutes" : formatLyx(amount) + " LYX";
        cardContainers[index].setContentDescription(isWinner
                ? "Card " + (index + 1) + ", you won " + prize
                : "Card " + (index + 1) + ", not picked, would have been " + prize);
    }

    /** 3D card flip: rotate the face-down side out to 90deg (edge-on), swap faces exactly at
     *  90deg so the swap is invisible, then rotate the face-up side in from -90deg to 0. */
    private Animator buildFlip(int cardIndex, float endAlpha) {
        View front = cardFronts[cardIndex];
        View back = cardBacks[cardIndex];

        ObjectAnimator out = ObjectAnimator.ofFloat(front, View.ROTATION_Y, 0f, 90f);
        out.setDuration(FLIP_HALF_OUT_MS);
        out.setInterpolator(new AccelerateInterpolator());
        out.addListener(new AnimatorListenerAdapter() {
            @Override
            public void onAnimationEnd(Animator animation) {
                front.setVisibility(View.INVISIBLE);
                back.setRotationY(-90f);
                back.setAlpha(endAlpha);
                back.setVisibility(View.VISIBLE);
            }
        });

        ObjectAnimator in = ObjectAnimator.ofFloat(back, View.ROTATION_Y, -90f, 0f);
        in.setDuration(FLIP_HALF_IN_MS);
        in.setInterpolator(new DecelerateInterpolator());

        AnimatorSet set = new AnimatorSet();
        set.playSequentially(out, in);
        return set;
    }

    private void popCard(View v) {
        ObjectAnimator sx = ObjectAnimator.ofFloat(v, View.SCALE_X, 1f, 1.06f, 1f);
        ObjectAnimator sy = ObjectAnimator.ofFloat(v, View.SCALE_Y, 1f, 1.06f, 1f);
        AnimatorSet pop = new AnimatorSet();
        pop.playTogether(sx, sy);
        pop.setDuration(260L);
        pop.setInterpolator(new android.view.animation.DecelerateInterpolator());
        startTracked(pop);
    }

    private void startTracked(Animator animator) {
        runningAnimators.add(animator);
        animator.addListener(new AnimatorListenerAdapter() {
            @Override
            public void onAnimationEnd(Animator animation) {
                runningAnimators.remove(animation);
            }
        });
        animator.start();
    }

    private void cancelAnimators() {
        // Copy: cancel() fires onAnimationEnd, which removes from the list.
        for (Animator a : new ArrayList<>(runningAnimators)) a.cancel();
        runningAnimators.clear();
    }

    private void redeckForNextFlip() {
        redeckRunnable = null;
        if (!isUiAlive()) return;
        cancelAnimators();
        resetDeckToFaceDown();
        revealing = false;
        // Fade the fresh deck in so the reset doesn't read as a glitch.
        for (View front : cardFronts) {
            front.setAlpha(0f);
            ObjectAnimator fade = ObjectAnimator.ofFloat(front, View.ALPHA, 0f, 1f);
            fade.setDuration(200L);
            startTracked(fade);
        }
        resultView.setText("");
        updateUI();
    }

    private void resetDeckToFaceDown() {
        for (int i = 0; i < CARD_COUNT; i++) {
            cardFronts[i].setRotationY(0f);
            cardFronts[i].setAlpha(1f);
            cardFronts[i].setVisibility(View.VISIBLE);
            cardBacks[i].setVisibility(View.INVISIBLE);
            cardBacks[i].setAlpha(1f);
            cardBacks[i].setScaleX(1f);
            cardBacks[i].setScaleY(1f);
            cardBacks[i].setRotationY(180f);
            cardContainers[i].setContentDescription("Card " + (i + 1)
                    + ", face down. Double tap to watch an ad and flip it.");
        }
    }

    private void stopRedeckTimer() {
        if (redeckRunnable != null) {
            handler.removeCallbacks(redeckRunnable);
            redeckRunnable = null;
        }
    }

    private String formatLyx(double amount) {
        return amount == Math.floor(amount) ? String.valueOf((long) amount) : String.valueOf(amount);
    }

    /** Milliseconds until the next UTC midnight on the server clock - the same day boundary
     *  DailyFlipManager uses for its day key. */
    private long msUntilReset() {
        long now = AntiCheatValidator.getInstance(requireContext()).getServerTime();
        long day = TimeUnit.DAYS.toMillis(1);
        return day - (now % day);
    }

    private static String formatCountdown(long ms) {
        long s = Math.max(0, ms / 1000);
        return String.format(Locale.US, "%02d:%02d:%02d", s / 3600, (s % 3600) / 60, s % 60);
    }

    private void updateUI() {
        if (!isUiAlive()) return;
        int remaining = currentState.flipsRemaining();
        remainingPill.setText(String.format(Locale.US, "Flips Left: %d/%d",
                remaining, DailyFlipManager.TOTAL_FLIPS_PER_DAY));

        // Gating on our own flipInFlight/revealing flags only - NOT a live AdManager.getAdState()
        // read. onUserEarnedReward fires while the ad is still AdState.SHOWING, before
        // onAdDismissedFullScreenContent flips it to COOLDOWN - and nothing re-invokes updateUI()
        // after that transition, so a live read here could freeze the cards disabled forever.
        boolean canFlip = !flipInFlight && !revealing && remaining > 0;
        for (int i = 0; i < CARD_COUNT; i++) {
            View container = cardContainers[i];
            container.setEnabled(canFlip);
            float alpha;
            if (revealing) {
                alpha = 1f; // per-face alpha already distinguishes winner vs cosmetic
            } else if (flipInFlight) {
                alpha = (i == pendingCardIndex) ? 1f : DISABLED_ALPHA;
            } else {
                alpha = canFlip ? 1f : DISABLED_ALPHA;
            }
            container.setAlpha(alpha);
        }

        if (remaining <= 0 && !revealing) {
            hintView.setText("All flips used today. New flips unlock when the timer ends.");
            startCountdown();
        } else {
            stopCountdown();
            if (flipInFlight) {
                statusPill.setText("Next Flip: Loading Ad…");
                hintView.setText("Loading ad… finish it to reveal your card");
            } else if (revealing) {
                statusPill.setText(remaining > 0 ? "Next Flip: Shuffling…" : "Next Flip: Tomorrow");
                hintView.setText(remaining > 0 ? "Shuffling the deck for your next flip…"
                        : "That was your last flip for today");
            } else {
                statusPill.setText("Next Flip: Ready");
                hintView.setText("Tap a card to watch an ad and reveal your prize");
            }
        }
    }

    private void startCountdown() {
        if (countdownRunnable != null) {
            renderCountdown();
            return;
        }
        countdownRunnable = new Runnable() {
            @Override
            public void run() {
                if (!isUiAlive()) {
                    countdownRunnable = null;
                    return;
                }
                long left = renderCountdown();
                if (left <= 1000L) {
                    // Day rolled over - re-read state from the manager (new flips available).
                    countdownRunnable = null;
                    handler.postDelayed(DailyFlipBottomSheet.this::refreshState, 1500L);
                    return;
                }
                handler.postDelayed(this, 1000L);
            }
        };
        handler.post(countdownRunnable);
    }

    private long renderCountdown() {
        long left = msUntilReset();
        statusPill.setText("Next Flip: " + formatCountdown(left));
        return left;
    }

    private void stopCountdown() {
        if (countdownRunnable != null) {
            handler.removeCallbacks(countdownRunnable);
            countdownRunnable = null;
        }
    }

    @Override
    public void onDestroyView() {
        stopRedeckTimer();
        stopCountdown();
        cancelAnimators();
        handler.removeCallbacksAndMessages(null);
        super.onDestroyView();
    }
}
