package network.lynx.app;

import android.os.Bundle;
import android.view.Gravity;
import android.view.View;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.activity.EdgeToEdge;
import androidx.annotation.NonNull;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.content.ContextCompat;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowInsetsCompat;

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/**
 * Dedicated Season 2 snapshot, account eligibility, and badges hub.
 * Moved out of ProfileFragment to keep the profile compact.
 */
public class SeasonHubActivity extends AppCompatActivity {

    private TextView seasonLabel, seasonRange, seasonCountdown, seasonCoins, totalCoins;
    private TextView eligibilityStatus, eligibilityBalance;
    private LinearLayout eligibilityRequirements, badgesGrid;
    private LinearLayout hubSeasonTimeline;
    private int lastTimelineSeason = -1;
    private TextView recentActivity;
    private SeasonTimeHelper seasonTimeHelper;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        EdgeToEdge.enable(this);
        setContentView(R.layout.activity_season_hub);

        ViewCompat.setOnApplyWindowInsetsListener(findViewById(android.R.id.content), (v, insets) -> {
            androidx.core.graphics.Insets sb = insets.getInsets(WindowInsetsCompat.Type.systemBars());
            v.setPadding(sb.left, sb.top, sb.right, sb.bottom);
            return insets;
        });

        seasonLabel = findViewById(R.id.hubSeasonLabel);
        seasonRange = findViewById(R.id.hubSeasonRange);
        seasonCountdown = findViewById(R.id.hubSeasonCountdown);
        seasonCoins = findViewById(R.id.hubSeasonCoins);
        totalCoins = findViewById(R.id.hubTotalCoins);
        eligibilityStatus = findViewById(R.id.hubEligibilityStatus);
        eligibilityBalance = findViewById(R.id.hubEligibilityBalance);
        eligibilityRequirements = findViewById(R.id.hubEligibilityRequirements);
        badgesGrid = findViewById(R.id.hubBadgesGrid);
        hubSeasonTimeline = findViewById(R.id.hubSeasonTimeline);
        recentActivity = findViewById(R.id.hubRecentActivity);

        findViewById(R.id.btnSeasonHubBack).setOnClickListener(v -> finish());

        findViewById(R.id.btnSeasonHubShare).setOnClickListener(v -> shareMilestoneCard());

        findViewById(R.id.btnSeasonHubLedger).setOnClickListener(
                v -> startActivity(new android.content.Intent(this, LedgerActivity.class)));

        populate();
    }

    private void shareMilestoneCard() {
        UserRepository.UserProfile user = UserRepository.getInstance().getCurrentUser();
        ShareCardGenerator.CardData data = new ShareCardGenerator.CardData();
        data.headline = "STREAK MASTER";
        data.metric = user.streakCount + "d";
        data.caption = "Verified daily on Lynx Network 2.0";
        ShareCardGenerator.share(this, data);
    }

    private void populate() {
        UserRepository.UserProfile user = UserRepository.getInstance().getCurrentUser();

        // Season snapshot (live)
        if (totalCoins != null) {
            totalCoins.setText(String.format(Locale.US, "%,.2f LYX",
                    UserRepository.getInstance().getLiveLifetimeBalance()));
        }
        seasonTimeHelper = new SeasonTimeHelper(this);
        seasonTimeHelper.startLiveUpdates((currentSeason, seasonStartAt, seasonEndAt, nextSeasonStartsAt, remainingMs) -> {
            // The "Active" chip sits next to this label, so don't repeat it here.
            if (seasonLabel != null) seasonLabel.setText("Season " + currentSeason + seasonName(currentSeason));
            if (seasonCoins != null) {
                seasonCoins.setText(String.format(Locale.US, "%,.2f LYX",
                        UserRepository.getInstance().getLiveSeasonCoins(SeasonHubActivity.this)));
            }
            SimpleDateFormat sdf = new SimpleDateFormat("MMM d", Locale.US);
            if (seasonRange != null) {
                seasonRange.setText(sdf.format(new Date(seasonStartAt)) + " – " + sdf.format(new Date(seasonEndAt)));
            }
            if (seasonCountdown != null) {
                seasonCountdown.setText(SeasonTimeHelper.formatRemaining(remainingMs)
                        + " until Season " + (currentSeason + 1));
            }
            if (hubSeasonTimeline != null && currentSeason != lastTimelineSeason) {
                lastTimelineSeason = currentSeason;
                populateTimeline(currentSeason);
            }
        }, 1000L);

        if (user != null) {
            populateEligibility(user);
            populateBadges(user);
            populateRecentActivity(user);
        }
    }

    private void populateTimeline(int currentSeason) {
        if (hubSeasonTimeline == null) return;
        hubSeasonTimeline.removeAllViews();
        int anchor = SeasonTimeHelper.DEFAULT_ANCHOR_NUMBER;
        long anchorStart = SeasonTimeHelper.DEFAULT_ANCHOR_START_AT;
        long dur = SeasonTimeHelper.DEFAULT_DURATION_DAYS * SeasonTimeHelper.MS_PER_DAY;
        SimpleDateFormat sdf = new SimpleDateFormat("MMM d, yyyy", Locale.US);
        int padV = (int) (8 * getResources().getDisplayMetrics().density);
        int textPrimary = androidx.core.content.ContextCompat.getColor(this, R.color.textPrimary);
        int textSecondary = androidx.core.content.ContextCompat.getColor(this, R.color.textSecondary);
        int accent = androidx.core.content.ContextCompat.getColor(this, R.color.colorPrimary);
        int done = androidx.core.content.ContextCompat.getColor(this, R.color.success);
        for (int i = 1; i <= currentSeason + 1; i++) {
            long start = anchorStart + (long) (i - anchor) * dur;
            long end = start + dur;
            String status = i < currentSeason ? "Completed" : (i == currentSeason ? "Active" : "Upcoming");
            int statusColor = i == currentSeason ? accent : (i < currentSeason ? done : textSecondary);

            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(android.view.Gravity.CENTER_VERTICAL);
            row.setPadding(0, padV, 0, padV);

            LinearLayout col = new LinearLayout(this);
            col.setOrientation(LinearLayout.VERTICAL);
            col.setLayoutParams(weightedWithEndGap());

            TextView title = new TextView(this);
            title.setText("Season " + i + seasonName(i));
            title.setTextSize(14);
            title.setTypeface(null, android.graphics.Typeface.BOLD);
            title.setTextColor(textPrimary);

            TextView sub = new TextView(this);
            sub.setText(sdf.format(new Date(start)) + " – " + sdf.format(new Date(end)));
            sub.setTextSize(12);
            sub.setTextColor(textSecondary);

            col.addView(title);
            col.addView(sub);
            row.addView(col);

            TextView st = new TextView(this);
            st.setText(status);
            st.setTextSize(12);
            st.setTypeface(null, android.graphics.Typeface.BOLD);
            st.setTextColor(statusColor);
            row.addView(st);

            hubSeasonTimeline.addView(row);
        }
    }

    private String seasonName(int i) {
        if (i == 1) return " • Origins";
        if (i == 2) return " • Genesis";
        return " • Expansion";
    }

    private void populateRecentActivity(UserRepository.UserProfile user) {
        if (recentActivity == null) return;
        StringBuilder sb = new StringBuilder();
        sb.append("Streak: Day ").append(user.streakCount)
                .append(user.streakCount >= 7 ? " (Streak Master)\n" : " — check in daily to build it\n");

        boolean boostActive = user.boostExpiresAt > AntiCheatValidator.getInstance(this).getServerTime();
        sb.append("2x Boost: ").append(boostActive ? "Active\n" : "Not active\n");

        int dailyBoosts = 0;
        try {
            dailyBoosts = getSharedPreferences("user_data", MODE_PRIVATE).getInt("dailyBoostCount", 0);
        } catch (Exception ignored) {}
        sb.append("Daily boosts used: ").append(dailyBoosts).append("/10\n");

        boolean pro = DailyBoostMilestoneManager.getInstance().getMultiplier(this, AntiCheatValidator.getInstance(this).getServerTime()) > 1.0;
        sb.append("Daily Pro (+15%): ").append(pro ? "Active\n" : "Locked (5 boosts)");

        recentActivity.setText(sb.toString().trim());
    }

    private void populateEligibility(UserRepository.UserProfile user) {
        TokenEligibilityHelper.TokenEligibilityResult result = TokenEligibilityHelper.evaluateEligibility(user);
        if (eligibilityStatus != null) {
            eligibilityStatus.setText(result.isEligible
                    ? "Eligible for future token distribution"
                    : "Not yet eligible — complete the requirements below");
            eligibilityStatus.setTextColor(ContextCompat.getColor(this,
                    result.isEligible ? R.color.success : R.color.textTertiary));
        }
        if (eligibilityRequirements != null) {
            eligibilityRequirements.removeAllViews();
            for (TokenEligibilityHelper.TokenEligibilityRequirement req : result.requirements) {
                LinearLayout row = new LinearLayout(this);
                row.setOrientation(LinearLayout.HORIZONTAL);
                row.setGravity(Gravity.CENTER_VERTICAL);
                int pad = (int) (4 * getResources().getDisplayMetrics().density);
                row.setPadding(0, pad, 0, pad);

                TextView label = new TextView(this);
                label.setText(req.label);
                label.setTextColor(ContextCompat.getColor(this, R.color.textPrimary));
                label.setTextSize(13);
                label.setLayoutParams(weightedWithEndGap());

                TextView status = new TextView(this);
                status.setText(req.isMet ? "Met" : "In Progress");
                status.setTextColor(ContextCompat.getColor(this,
                        req.isMet ? R.color.success : R.color.textTertiary));
                status.setTextSize(12);
                status.setTypeface(null, android.graphics.Typeface.BOLD);

                row.addView(label);
                row.addView(status);
                eligibilityRequirements.addView(row);
            }
        }
        if (eligibilityBalance != null) {
            eligibilityBalance.setText(TokenEligibilityHelper.formatBalance(result.referralBalanceLyx));
        }
    }

    private void populateBadges(UserRepository.UserProfile user) {
        if (badgesGrid == null) return;
        badgesGrid.removeAllViews();
        double tokens = UserRepository.getInstance().getLiveLifetimeBalance();

        addBadge(R.drawable.ic_badge_tier_bronze, "Bronze Earner", "100+ LYX", tokens >= 100.0);
        addBadge(R.drawable.ic_badge_tier_silver, "Silver Earner", "500+ LYX", tokens >= 500.0);
        addBadge(R.drawable.ic_badge_tier_gold, "Gold Earner", "1K+ LYX", tokens >= 1000.0);
        addBadge(R.drawable.ic_badge_tier_platinum, "Platinum Earner", "5K+ LYX", tokens >= 5000.0);
        addBadge(R.drawable.ic_badge_tier_diamond, "Diamond Earner", "10K+ LYX", tokens >= 10000.0);
        addBadge(R.drawable.ic_badge_tier_legend, "Flame Legend", "25K+ LYX", tokens >= 25000.0);
        addBadge(R.drawable.ic_badge_streak_7, "Streak Master", "7+ day streak", user.streakCount >= 7);
        addBadge(R.drawable.ic_badge_squad_10, "Squad Leader", "10+ verified invites", user.verifiedReferrals >= 10);
        addBadge(R.drawable.ic_badge_ambassador, "Ambassador", "Network ambassador", user.isAmbassador);
        addBadge(R.drawable.ic_badge_og_pioneer, "OG Pioneer", "Season 1 founder", user.isOgLegend);
    }

    private void addBadge(int iconRes, String title, String criteria, boolean unlocked) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        int pad = (int) (6 * getResources().getDisplayMetrics().density);
        row.setPadding(0, pad, 0, pad);

        ImageView icon = new ImageView(this);
        icon.setImageResource(iconRes);
        int is = (int) (28 * getResources().getDisplayMetrics().density);
        LinearLayout.LayoutParams iLp = new LinearLayout.LayoutParams(is, is);
        iLp.setMarginEnd((int) (12 * getResources().getDisplayMetrics().density));
        icon.setLayoutParams(iLp);
        // Badge icons are multi-colour vectors: a solid tint flattened the shield, ring and
        // emblem into one blob. Keep real colours when unlocked; grey out + fade when locked.
        if (!unlocked) {
            android.graphics.ColorMatrix gray = new android.graphics.ColorMatrix();
            gray.setSaturation(0f);
            icon.setColorFilter(new android.graphics.ColorMatrixColorFilter(gray));
            icon.setImageAlpha(110);
        }
        row.addView(icon);

        LinearLayout textCol = new LinearLayout(this);
        textCol.setOrientation(LinearLayout.VERTICAL);
        textCol.setLayoutParams(weightedWithEndGap());

        TextView titleView = new TextView(this);
        titleView.setText(title);
        titleView.setTextSize(13);
        titleView.setTypeface(null, android.graphics.Typeface.BOLD);
        titleView.setTextColor(ContextCompat.getColor(this, unlocked ? R.color.textPrimary : R.color.textTertiary));

        TextView criteriaView = new TextView(this);
        criteriaView.setText(criteria);
        criteriaView.setTextSize(11);
        criteriaView.setTextColor(ContextCompat.getColor(this, R.color.textTertiary));

        textCol.addView(titleView);
        textCol.addView(criteriaView);
        row.addView(textCol);

        TextView state = new TextView(this);
        state.setText(unlocked ? "Unlocked" : "Locked");
        state.setTextSize(12);
        state.setTypeface(null, android.graphics.Typeface.BOLD);
        state.setTextColor(ContextCompat.getColor(this, unlocked ? R.color.success : R.color.textTertiary));
        row.addView(state);

        badgesGrid.addView(row);
    }

    /** Weight-1 column with an 8dp end gap so long text never touches the trailing status label. */
    private LinearLayout.LayoutParams weightedWithEndGap() {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0,
                LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        lp.setMarginEnd((int) (8 * getResources().getDisplayMetrics().density));
        return lp;
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        if (seasonTimeHelper != null) seasonTimeHelper.stopLiveUpdates();
    }
}