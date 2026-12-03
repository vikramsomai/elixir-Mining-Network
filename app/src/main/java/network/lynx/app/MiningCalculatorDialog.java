package network.lynx.app;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.view.LayoutInflater;
import android.view.View;
import android.widget.ImageView;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.core.content.ContextCompat;

import com.google.android.material.bottomsheet.BottomSheetDialog;
import com.google.android.material.button.MaterialButton;

import java.util.Locale;

/**
 * MiningCalculatorDialog — Interactive earnings simulator. Every number here is derived from
 * EarningFormula (the same single source of truth MiningFragment/HomeFragment/UserRepository
 * use for the real effective rate) so the simulator can never drift out of sync with what the
 * app actually pays out.
 */
public class MiningCalculatorDialog {

    public interface OnMineNowClickListener {
        void onMineNow();
    }

    // Streak tiers mirror the real formula used everywhere else: bonus = min(30%, days * 2%).
    private static final float[] STREAK_BONUS_VALUES = {0.02f, 0.14f, 0.30f}; // Day 1, Day 7, Day 15+

    public static void show(@NonNull Context context, int initialSquadCount, OnMineNowClickListener listener) {
        BottomSheetDialog dialog = new BottomSheetDialog(context, com.google.android.material.R.style.Theme_Design_BottomSheetDialog);
        View view = LayoutInflater.from(context).inflate(R.layout.dialog_mining_calculator, null);
        dialog.setContentView(view);

        // Views
        ImageView btnClose = view.findViewById(R.id.calcBtnClose);
        MaterialButton btnSquadMinus = view.findViewById(R.id.btnSquadMinus);
        MaterialButton btnSquadPlus = view.findViewById(R.id.btnSquadPlus);
        TextView calcSquadCountText = view.findViewById(R.id.calcSquadCountText);
        TextView calcSquadBoostBonus = view.findViewById(R.id.calcSquadBoostBonus);

        TextView chipStreak1 = view.findViewById(R.id.chipStreak1);
        TextView chipStreak7 = view.findViewById(R.id.chipStreak7);
        TextView chipStreak30 = view.findViewById(R.id.chipStreak30);

        TextView chipBoost1 = view.findViewById(R.id.chipBoost1);
        TextView chipBoost2 = view.findViewById(R.id.chipBoost2);

        TextView calcResultRate = view.findViewById(R.id.calcResultRate);
        TextView calcResultDaily = view.findViewById(R.id.calcResultDaily);
        TextView calcResultMonthly = view.findViewById(R.id.calcResultMonthly);

        MaterialButton btnCalcMineNow = view.findViewById(R.id.btnCalcMineNow);

        // Real current state: base rate from the live halving tier, OG boost and core-circle
        // boost reflect the signed-in user's actual standing. Squad count and streak/boost
        // tiers below are the user-adjustable "what if" inputs.
        UserRepository.UserProfile currentUser = UserRepository.getInstance().getCurrentUser();
        float baseRate = (float) EarningFormula.resolveBaseRate(UserRepository.getInstance().getCurrentConfig());
        boolean ogLegend = currentUser != null && currentUser.isOgLegend;
        boolean isAmbassador = currentUser != null && currentUser.isAmbassador;
        double coreCircleBoost = UserRepository.getInstance().getTrustCircleBoost();
        int squadCap = isAmbassador ? 50 : 10;

        final int[] squadMiners = {Math.max(0, Math.min(squadCap, initialSquadCount))};
        final float[] streakBonus = {STREAK_BONUS_VALUES[0]};
        final boolean[] boostActive = {false};

        Runnable recalculate = () -> {
            double squadBoost = squadMiners[0] * EarningFormula.SQUAD_BOOST_PER_MEMBER;
            double totalRate = EarningFormula.calculateEffectiveRate(
                    baseRate, ogLegend, coreCircleBoost + streakBonus[0], squadBoost, boostActive[0]);

            double dailyYield = totalRate * 24.0;
            double monthlyYield = dailyYield * 30.0;

            calcSquadCountText.setText(squadMiners[0] + (squadMiners[0] == 1 ? " Member" : " Members"));
            calcSquadBoostBonus.setText(String.format(Locale.US, "(+%.0f%%)", squadBoost * 100));

            calcResultRate.setText(String.format(Locale.US, "%.2f LYX/h", totalRate));
            calcResultDaily.setText(String.format(Locale.US, "%.1f LYX", dailyYield));
            calcResultMonthly.setText(String.format(Locale.US, "%,.0f LYX", monthlyYield));
        };

        // Squad buttons
        btnSquadMinus.setOnClickListener(v -> {
            HapticUtil.vibrateKeyClick(v);
            if (squadMiners[0] > 0) {
                squadMiners[0]--;
                recalculate.run();
            }
        });

        btnSquadPlus.setOnClickListener(v -> {
            HapticUtil.vibrateKeyClick(v);
            if (squadMiners[0] < squadCap) {
                squadMiners[0]++;
                recalculate.run();
            }
        });

        // Streak chips
        TextView[] streakChips = {chipStreak1, chipStreak7, chipStreak30};

        for (int i = 0; i < streakChips.length; i++) {
            final int idx = i;
            streakChips[i].setOnClickListener(v -> {
                HapticUtil.vibrateKeyClick(v);
                streakBonus[0] = STREAK_BONUS_VALUES[idx];
                for (int j = 0; j < streakChips.length; j++) {
                    if (j == idx) {
                        streakChips[j].setBackgroundResource(R.drawable.chip_swiss_active);
                        streakChips[j].setTextColor(ContextCompat.getColor(context, R.color.white));
                    } else {
                        streakChips[j].setBackgroundResource(R.drawable.chip_swiss_inactive);
                        streakChips[j].setTextColor(ContextCompat.getColor(context, R.color.textSecondary));
                    }
                }
                recalculate.run();
            });
        }

        // 2x Session Boost toggle (binary — matches the real ad2x multiplier everywhere else)
        TextView[] boostChips = {chipBoost1, chipBoost2};
        boolean[] boostValues = {false, true};

        for (int i = 0; i < boostChips.length; i++) {
            final int idx = i;
            boostChips[i].setOnClickListener(v -> {
                HapticUtil.vibrateKeyClick(v);
                boostActive[0] = boostValues[idx];
                for (int j = 0; j < boostChips.length; j++) {
                    if (j == idx) {
                        boostChips[j].setBackgroundResource(R.drawable.chip_swiss_active);
                        boostChips[j].setTextColor(ContextCompat.getColor(context, R.color.white));
                    } else {
                        boostChips[j].setBackgroundResource(R.drawable.chip_swiss_inactive);
                        boostChips[j].setTextColor(ContextCompat.getColor(context, R.color.textSecondary));
                    }
                }
                recalculate.run();
            });
        }

        btnClose.setOnClickListener(v -> {
            HapticUtil.vibrateKeyClick(v);
            dialog.dismiss();
        });

        btnCalcMineNow.setOnClickListener(v -> {
            HapticUtil.vibrateSuccess(context, v);
            dialog.dismiss();
            if (listener != null) {
                listener.onMineNow();
            } else if (context instanceof Activity) {
                Intent intent = new Intent(context, MainActivity.class);
                intent.putExtra("target_tab", R.id.navProfile);
                context.startActivity(intent);
            }
        });

        recalculate.run();
        dialog.show();
    }
}
