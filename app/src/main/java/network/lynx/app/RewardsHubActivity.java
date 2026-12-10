package network.lynx.app;

import android.content.Intent;
import android.graphics.Typeface;
import android.os.Bundle;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;

import androidx.activity.EdgeToEdge;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.content.ContextCompat;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowInsetsCompat;
import androidx.swiperefreshlayout.widget.SwipeRefreshLayout;

import com.google.android.material.button.MaterialButton;

import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Rewards hub: miner level + weekly stats, daily missions, session mystery box, squad goal,
 * streak freeze, weekly league and the monthly referral contest. Everything comes from one
 * server call (economy.js getEngagement); every reward is decided and credited server-side.
 */
public class RewardsHubActivity extends AppCompatActivity {

    private LinearLayout content;
    private SwipeRefreshLayout refresh;
    @Nullable private Map<String, Object> data;
    private boolean busy = false;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        EdgeToEdge.enable(this);
        setContentView(R.layout.activity_rewards_hub);
        ViewCompat.setOnApplyWindowInsetsListener(findViewById(android.R.id.content), (v, insets) -> {
            androidx.core.graphics.Insets sb = insets.getInsets(WindowInsetsCompat.Type.systemBars());
            v.setPadding(v.getPaddingLeft(), sb.top, v.getPaddingRight(), sb.bottom);
            return insets;
        });
        content = findViewById(R.id.hubContent);
        refresh = findViewById(R.id.hubRefresh);
        refresh.setOnRefreshListener(this::load);
        findViewById(R.id.btnHubBack).setOnClickListener(v -> finish());
        refresh.setRefreshing(true);
        load();
    }

    private void load() {
        EconomyApi.call("getEngagement", new EconomyApi.Callback() {
            @Override
            public void onSuccess(@NonNull Map<String, Object> result) {
                if (isFinishing()) return;
                refresh.setRefreshing(false);
                data = result;
                EngagementCache.save(RewardsHubActivity.this, result);
                render();
            }

            @Override
            public void onError(@NonNull String message) {
                if (isFinishing()) return;
                refresh.setRefreshing(false);
                content.removeAllViews();
                LinearLayout card = card();
                card.addView(body("Couldn't load rewards. " + message));
                card.addView(button("Try again", true, v -> {
                    refresh.setRefreshing(true);
                    load();
                }));
                content.addView(card);
            }
        });
    }

    private void render() {
        content.removeAllViews();
        if (data == null) return;
        renderLevelAndStats(map(data, "level"), map(data, "stats"));
        renderMissions(map(data, "missions"));
        renderMysteryBox(EconomyApi.b(data, "mysteryBox"));
        renderSquadGoal(map(data, "squad"));
        renderStreakFreeze((int) EconomyApi.l(data, "streakFreezes"), (int) EconomyApi.l(data, "maxStreakFreezes"));
        renderLeague(map(data, "league"));
        renderContest(map(data, "contest"));
    }

    // ── Sections ────────────────────────────────────────────────────────────────

    private void renderLevelAndStats(Map<String, Object> level, Map<String, Object> stats) {
        LinearLayout c = card();
        int lvl = (int) EconomyApi.l(level, "level");
        long sessions = EconomyApi.l(level, "sessions");
        Object nextAtRaw = level.get("nextAt");
        c.addView(caption("Miner level"));
        c.addView(title("Lv " + lvl + " · " + str(level, "title")));
        if (nextAtRaw instanceof Number) {
            long nextAt = ((Number) nextAtRaw).longValue();
            ProgressBar bar = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
            bar.setMax((int) Math.max(1, nextAt));
            bar.setProgress((int) Math.min(sessions, nextAt));
            bar.setProgressTintList(android.content.res.ColorStateList.valueOf(color(R.color.colorPrimary)));
            c.addView(bar, matchWrap(8));
            c.addView(body(sessions + " / " + nextAt + " sessions to Lv " + (lvl + 1)));
        } else {
            c.addView(body(sessions + " sessions · max level reached"));
        }

        double thisWeek = EconomyApi.d(stats, "thisWeek");
        double lastWeek = EconomyApi.d(stats, "lastWeek");
        String change;
        if (lastWeek > 0) {
            double pct = (thisWeek - lastWeek) * 100.0 / lastWeek;
            change = String.format(Locale.US, "%s%.0f%% vs last week", pct >= 0 ? "+" : "", pct);
        } else {
            change = "First week of stats";
        }
        c.addView(divider());
        c.addView(caption("Your last 7 days"));
        c.addView(title(String.format(Locale.US, "%.2f LYX", thisWeek)));
        c.addView(body(change + " · " + EconomyApi.l(stats, "streak") + " day streak"));
        final String shareText = String.format(Locale.US,
                "I'm a Lv %d %s on Lynx Network and earned %.0f LYX this week (%s). Join me:",
                lvl, str(level, "title"), thisWeek, change);
        c.addView(button("Share my stats", false, v -> shareText(shareText)));
        content.addView(c);
    }

    private void renderMissions(Map<String, Object> m) {
        LinearLayout c = card();
        boolean session = EconomyApi.b(m, "session");
        boolean spin = EconomyApi.b(m, "spin");
        boolean flip = EconomyApi.b(m, "flip");
        boolean claimed = EconomyApi.b(m, "claimed");
        int done = (session ? 1 : 0) + (spin ? 1 : 0) + (flip ? 1 : 0);
        long reward = EconomyApi.l(m, "reward");
        c.addView(caption("Daily missions · " + done + "/3"));
        c.addView(title("Finish all 3 for +" + reward + " LYX"));
        c.addView(check("Start a mining session", session));
        c.addView(check("Use your daily spin", spin));
        c.addView(check("Flip a daily card", flip));
        if (claimed) {
            c.addView(body("Claimed today. New missions at 00:00 UTC."));
        } else if (done == 3) {
            c.addView(button("Claim +" + reward + " LYX", true, v -> act("claimDailyMissions", null,
                    r -> "+" + EconomyApi.l(r, "reward") + " LYX added")));
        } else {
            c.addView(button(!session ? "Start mining" : !spin ? "Spin now" : "Flip now", false, v -> openForMission(session, spin)));
        }
        content.addView(c);
    }

    private void renderMysteryBox(boolean available) {
        LinearLayout c = card();
        c.addView(caption("Mystery box"));
        if (available) {
            c.addView(title("A mystery box is waiting"));
            c.addView(body("Earned by finishing a mining session. Up to 40 LYX or a 1h 2x boost."));
            c.addView(button("Open box", true, v -> act("openMysteryBox", null, r -> EconomyApi.b(r, "boost")
                    ? "2x boost for " + EconomyApi.l(r, "boostMinutes") + " min!"
                    : "+" + EconomyApi.l(r, "amount") + " LYX from the box")));
        } else {
            c.addView(title("No box right now"));
            c.addView(body("Finish a 24h mining session to earn your next mystery box."));
        }
        content.addView(c);
    }

    private void renderSquadGoal(Map<String, Object> s) {
        LinearLayout c = card();
        long active = EconomyApi.l(s, "activeToday");
        long target = EconomyApi.l(s, "target");
        long bonus = EconomyApi.l(s, "bonusPct");
        boolean met = active >= target;
        c.addView(caption("Squad goal"));
        c.addView(title(Math.min(active, target) + " / " + target + " squad members mined today"));
        c.addView(body(met
                ? "Goal reached: your next session gets +" + bonus + "% rate."
                : "When " + target + " friends you invited mine within 24h, your next session gets +" + bonus + "%."));
        c.addView(button(met ? "Invite more friends" : "Nudge your squad", false, v -> {
            Intent i = new Intent(this, MainActivity.class);
            i.putExtra("target_tab", R.id.navSquad);
            i.addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP);
            startActivity(i);
        }));
        content.addView(c);
    }

    private void renderStreakFreeze(int owned, int max) {
        LinearLayout c = card();
        c.addView(caption("Streak freeze"));
        c.addView(title(owned + " / " + max + " owned"));
        c.addView(body("Each freeze saves your daily streak for one missed day. Used automatically."));
        if (owned < max) {
            Map<String, Object> args = new HashMap<>();
            args.put("itemId", "streak_freeze");
            c.addView(button("Buy for 150 LYX", false, v -> act("purchaseItem", args, r -> {
                if (!EconomyApi.b(r, "ok")) {
                    String reason = EconomyApi.s(r, "reason");
                    throw new IllegalStateException("insufficient_balance".equals(reason)
                            ? "Not enough LYX" : "Couldn't buy: " + reason);
                }
                return "Streak freeze added";
            })));
        }
        content.addView(c);
    }

    private void renderLeague(Map<String, Object> l) {
        LinearLayout c = card();
        long rank = EconomyApi.l(l, "rank");
        long size = EconomyApi.l(l, "size");
        long move = EconomyApi.l(l, "move");
        c.addView(caption("Weekly league"));
        c.addView(title(str(l, "tierName") + " league · #" + rank + " of " + size));
        c.addView(body("Top " + move + " move up, bottom " + move + " move down every Monday. Top 3 win "
                + joinPrizes(l.get("prizes")) + " LYX. Every LYX you earn this week counts."));
        Map<String, Object> last = map(l, "lastResult");
        if (!last.isEmpty()) {
            String[] tiers = {"Bronze", "Silver", "Gold", "Platinum", "Diamond"};
            int nt = (int) EconomyApi.l(last, "newTier");
            long prize = EconomyApi.l(last, "prize");
            c.addView(body("Last week: #" + EconomyApi.l(last, "rank") + " → " + tiers[Math.max(0, Math.min(4, nt))]
                    + (prize > 0 ? " · won " + prize + " LYX" : "")));
        }
        List<Object> rows = list(l.get("standings"));
        int i = 0;
        for (Object o : rows) {
            if (!(o instanceof Map)) continue;
            @SuppressWarnings("unchecked") Map<String, Object> r = (Map<String, Object>) o;
            i++;
            c.addView(rankRow(i, str(r, "name"), String.format(Locale.US, "%,.1f", EconomyApi.d(r, "earned")),
                    EconomyApi.b(r, "me"), i <= move));
            if (i >= 15 && rank <= 15) break;
        }
        content.addView(c);
    }

    private void renderContest(Map<String, Object> ct) {
        LinearLayout c = card();
        c.addView(caption("Referral contest · " + str(ct, "month")));
        c.addView(title("You: " + EconomyApi.l(ct, "myCount") + " verified invites"));
        c.addView(body("Top 3 inviters this month win " + joinPrizes(ct.get("prizes"))
                + " LYX. An invite counts once your friend is verified."));
        int i = 0;
        for (Object o : list(ct.get("top"))) {
            if (!(o instanceof Map)) continue;
            @SuppressWarnings("unchecked") Map<String, Object> r = (Map<String, Object>) o;
            i++;
            c.addView(rankRow(i, str(r, "name"), String.valueOf(EconomyApi.l(r, "count")), EconomyApi.b(r, "me"), i <= 3));
            if (i >= 10) break;
        }
        if (i == 0) c.addView(body("No verified invites yet this month. Be the first!"));
        c.addView(button("Invite friends", true, v -> ReferralUtils.shareReferral(this)));
        content.addView(c);
    }

    // ── Actions ─────────────────────────────────────────────────────────────────

    private interface ResultMessage {
        String from(Map<String, Object> r);
    }

    private void act(String fn, @Nullable Map<String, Object> args, ResultMessage msg) {
        if (busy) return;
        busy = true;
        refresh.setRefreshing(true);
        EconomyApi.call(fn, args, new EconomyApi.Callback() {
            @Override
            public void onSuccess(@NonNull Map<String, Object> r) {
                busy = false;
                if (isFinishing()) return;
                if ("REJECTED".equals(EconomyApi.s(r, "status"))) {
                    refresh.setRefreshing(false);
                    ToastUtils.showInfo(RewardsHubActivity.this, EconomyApi.s(r, "message"));
                    return;
                }
                try {
                    ToastUtils.showSuccess(RewardsHubActivity.this, msg.from(r));
                    long boost = EconomyApi.l(r, "boostExpiresAt");
                    if (boost > 0) UserRepository.getInstance().applyServerBoostExpiry(boost);
                } catch (IllegalStateException e) {
                    ToastUtils.showInfo(RewardsHubActivity.this, e.getMessage());
                }
                load();
            }

            @Override
            public void onError(@NonNull String message) {
                busy = false;
                if (isFinishing()) return;
                refresh.setRefreshing(false);
                ToastUtils.showError(RewardsHubActivity.this, message);
            }
        });
    }

    private void openForMission(boolean sessionDone, boolean spinDone) {
        if (!sessionDone) {
            Intent i = new Intent(this, MainActivity.class);
            i.putExtra("target_tab", R.id.navMining);
            i.addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP);
            startActivity(i);
        } else if (!spinDone) {
            DailySpinBottomSheet.show(getSupportFragmentManager());
        } else {
            DailyFlipBottomSheet.show(getSupportFragmentManager());
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (data != null) load();
    }

    private void shareText(String text) {
        String code = UserRepository.getInstance().getCurrentUser().referralCode;
        Intent send = new Intent(Intent.ACTION_SEND);
        send.setType("text/plain");
        send.putExtra(Intent.EXTRA_TEXT, text + " https://play.google.com/store/apps/details?id=network.lynx.app"
                + (code != null && !code.isEmpty() ? " (code " + code + ")" : ""));
        startActivity(Intent.createChooser(send, "Share"));
    }

    // ── View helpers ────────────────────────────────────────────────────────────

    private LinearLayout card() {
        LinearLayout c = new LinearLayout(this);
        c.setOrientation(LinearLayout.VERTICAL);
        c.setBackgroundResource(R.drawable.bg_swiss_card);
        int p = dp(16);
        c.setPadding(p, p, p, p);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        lp.bottomMargin = dp(12);
        c.setLayoutParams(lp);
        return c;
    }

    private TextView text(String s, float sp, int colorRes, boolean medium) {
        TextView t = new TextView(this);
        t.setText(s);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
        t.setTextColor(color(colorRes));
        if (medium) t.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        return t;
    }

    private TextView caption(String s) {
        return text(s, 12, R.color.textTertiary, false);
    }

    private TextView title(String s) {
        TextView t = text(s, 18, R.color.textPrimary, true);
        t.setPadding(0, dp(4), 0, dp(4));
        return t;
    }

    private TextView body(String s) {
        TextView t = text(s, 13, R.color.textSecondary, false);
        t.setPadding(0, dp(2), 0, dp(2));
        return t;
    }

    private TextView check(String label, boolean done) {
        TextView t = text((done ? "✓  " : "○  ") + label, 14, done ? R.color.textPrimary : R.color.textSecondary, done);
        t.setPadding(0, dp(6), 0, dp(6));
        return t;
    }

    private View divider() {
        View v = new View(this);
        v.setBackgroundColor(color(R.color.borderColor));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, dp(1));
        lp.topMargin = dp(12);
        lp.bottomMargin = dp(12);
        v.setLayoutParams(lp);
        return v;
    }

    private View rankRow(int rank, String name, String value, boolean me, boolean highlight) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(dp(8), dp(8), dp(8), dp(8));
        if (me) row.setBackgroundResource(R.drawable.chip_swiss_inactive);
        TextView r = text("#" + rank, 13, highlight ? R.color.colorPrimary : R.color.textTertiary, true);
        r.setMinWidth(dp(40));
        TextView n = text(me ? name + " (you)" : name, 14, R.color.textPrimary, me);
        n.setSingleLine(true);
        n.setEllipsize(android.text.TextUtils.TruncateAt.END);
        TextView v = text(value, 14, R.color.textPrimary, true);
        row.addView(r);
        row.addView(n, new LinearLayout.LayoutParams(0, -2, 1f));
        row.addView(v);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        lp.topMargin = dp(2);
        row.setLayoutParams(lp);
        return row;
    }

    private MaterialButton button(String label, boolean primary, View.OnClickListener l) {
        MaterialButton b = new MaterialButton(this);
        b.setText(label);
        b.setAllCaps(false);
        b.setLetterSpacing(0f);
        b.setCornerRadius(dp(8));
        if (primary) {
            b.setBackgroundTintList(android.content.res.ColorStateList.valueOf(color(R.color.colorPrimary)));
            b.setTextColor(color(R.color.white));
        } else {
            b.setBackgroundTintList(android.content.res.ColorStateList.valueOf(color(R.color.cardBackground)));
            b.setTextColor(color(R.color.textPrimary));
            b.setStrokeColor(android.content.res.ColorStateList.valueOf(color(R.color.borderColor)));
            b.setStrokeWidth(dp(1));
        }
        b.setOnClickListener(v -> {
            HapticUtil.lightClick(v);
            l.onClick(v);
        });
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, dp(48));
        lp.topMargin = dp(12);
        b.setLayoutParams(lp);
        return b;
    }

    private LinearLayout.LayoutParams matchWrap(int topDp) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        lp.topMargin = dp(topDp);
        return lp;
    }

    private int dp(int v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }

    private int color(int res) {
        return ContextCompat.getColor(this, res);
    }

    // ── Map helpers ─────────────────────────────────────────────────────────────

    @SuppressWarnings("unchecked")
    static Map<String, Object> map(@Nullable Map<String, Object> m, String key) {
        Object v = m != null ? m.get(key) : null;
        return v instanceof Map ? (Map<String, Object>) v : Collections.emptyMap();
    }

    @SuppressWarnings("unchecked")
    private static List<Object> list(Object v) {
        return v instanceof List ? (List<Object>) v : Collections.emptyList();
    }

    private static String str(Map<String, Object> m, String key) {
        String s = EconomyApi.s(m, key);
        return s != null ? s : "";
    }

    private static String joinPrizes(Object v) {
        StringBuilder sb = new StringBuilder();
        for (Object o : list(v)) {
            if (sb.length() > 0) sb.append(" / ");
            sb.append(o instanceof Number ? String.valueOf(((Number) o).longValue()) : String.valueOf(o));
        }
        return sb.toString();
    }
}
