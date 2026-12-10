package network.lynx.app;

import android.app.Activity;
import android.graphics.Typeface;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.core.content.ContextCompat;

import com.google.firebase.auth.FirebaseAuth;
import com.google.firebase.auth.FirebaseUser;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.Locale;

/**
 * Christmas squad sprint card on the Squad tab (announced on X, 2026-12-10). Standings come
 * from Supabase christmas_sprint() (supabase/migrations/20261210000003..4): live until
 * Dec 25 10:00 UTC, then the frozen final results. USDT prizes are paid by hand.
 */
public final class ChristmasSprintCard {

    public static final long END_MS = 1798192800000L;   // 2026-12-25T10:00:00Z
    /** Card stays up a week after the end to show the results. */
    private static final long HIDE_AFTER_MS = END_MS + 7L * 24 * 3600 * 1000;

    private static final String[] PRIZES = {"$15 USDT", "$7 USDT", "$3 USDT"};
    private static final int[] MINIMUMS = {30, 15, 5};

    private final Activity activity;
    private final View card;
    private final TextView countdown, myCount, myStatus;
    private final LinearLayout prizes, standings;
    private final Handler ticker = new Handler(Looper.getMainLooper());
    private final Runnable tick = new Runnable() {
        @Override public void run() {
            updateCountdown();
            ticker.postDelayed(this, 60_000L);
        }
    };

    public ChristmasSprintCard(@NonNull Activity activity, @Nullable View card) {
        this.activity = activity;
        this.card = card;
        countdown = card != null ? card.findViewById(R.id.sprintCountdown) : null;
        myCount = card != null ? card.findViewById(R.id.sprintMyCount) : null;
        myStatus = card != null ? card.findViewById(R.id.sprintMyStatus) : null;
        prizes = card != null ? card.findViewById(R.id.sprintPrizes) : null;
        standings = card != null ? card.findViewById(R.id.sprintStandings) : null;
        if (card != null) {
            View share = card.findViewById(R.id.sprintShareButton);
            if (share != null) share.setOnClickListener(v -> ReferralUtils.shareReferral(activity));
        }
    }

    private static long now() { return System.currentTimeMillis(); }

    /** Shows the card while the sprint runs (and a week after); loads standings. */
    public void show() {
        if (card == null) return;
        if (now() >= HIDE_AFTER_MS) {
            card.setVisibility(View.GONE);
            return;
        }
        card.setVisibility(View.VISIBLE);
        bindPrizes(null);
        ticker.removeCallbacks(tick);
        ticker.post(tick);
        load();
    }

    public void stop() { ticker.removeCallbacks(tick); }

    private void updateCountdown() {
        if (countdown == null) return;
        long left = END_MS - now();
        if (left <= 0) {
            countdown.setText("Ended Dec 25 · final results");
            return;
        }
        long d = left / 86_400_000L, h = (left / 3_600_000L) % 24, m = (left / 60_000L) % 60;
        countdown.setText(d > 0 ? String.format(Locale.US, "Ends Dec 25, 10:00 UTC · %dd %dh left", d, h)
                : String.format(Locale.US, "Ends today 10:00 UTC · %dh %dm left", h, m));
    }

    private void load() {
        FirebaseUser u = FirebaseAuth.getInstance().getCurrentUser();
        String uid = u != null ? u.getUid() : "";
        SupabaseClient.queryTable("rpc/christmas_sprint?my_uid=" + uid, new SupabaseClient.JsonArrayCallback() {
            @Override public void onSuccess(@NonNull JSONArray rows) {
                if (activity.isFinishing() || activity.isDestroyed()) return;
                bind(rows.optJSONObject(0));
            }
            @Override public void onFallback(@Nullable String reason) {
                if (activity.isFinishing() || activity.isDestroyed()) return;
                if (myStatus != null) myStatus.setText("Standings unavailable right now. Open the Squad tab again later.");
            }
        });
    }

    private void bind(@Nullable JSONObject r) {
        if (r == null) return;
        JSONArray top = r.optJSONArray("top");
        JSONObject me = r.optJSONObject("me");
        int pending = r.optInt("pending", 0);
        boolean fin = r.optBoolean("final", false);

        int mine = me != null ? me.optInt("invites", 0) : 0;
        int rank = me != null ? me.optInt("rank", 0) : 0;
        if (myCount != null) myCount.setText(String.valueOf(mine));
        if (myStatus != null) {
            StringBuilder sb = new StringBuilder();
            if (rank > 0) sb.append("Rank #").append(rank);
            else sb.append(fin ? "Not ranked" : "Not ranked yet");
            if (!fin && pending > 0) {
                sb.append(" · ").append(pending).append(pending == 1 ? " friend" : " friends")
                        .append(" on the way (need email + 7 sessions)");
            }
            if (!fin) {
                int next = nextMinimum(mine);
                if (next > 0) sb.append(" · ").append(next - mine).append(" more for the ").append(next).append("-invite tier");
            }
            myStatus.setText(sb.toString());
        }
        bindPrizes(top);
        bindStandings(top, fin);
    }

    /** Smallest prize minimum above {@code n} (5, 15, 30), or 0 if all reached. */
    private static int nextMinimum(int n) {
        for (int i = MINIMUMS.length - 1; i >= 0; i--) if (n < MINIMUMS[i]) return MINIMUMS[i];
        return 0;
    }

    private void bindPrizes(@Nullable JSONArray top) {
        if (prizes == null) return;
        prizes.removeAllViews();
        for (int i = 0; i < PRIZES.length; i++) {
            String status = "min. " + MINIMUMS[i] + " invites";
            JSONObject row = top != null ? top.optJSONObject(i) : null;
            if (row != null && row.optInt("invites") < MINIMUMS[i]) status += " · rolls over if not reached";
            prizes.addView(line("#" + (i + 1), PRIZES[i], status, i == 0));
        }
    }

    private void bindStandings(@Nullable JSONArray top, boolean fin) {
        if (standings == null) return;
        standings.removeAllViews();
        if (top == null || top.length() == 0) {
            TextView empty = text(fin ? "No squad qualified." : "No qualifying invites yet. Be the first.",
                    R.color.textTertiary, 13, false);
            standings.addView(empty);
            return;
        }
        for (int i = 0; i < Math.min(5, top.length()); i++) {
            JSONObject row = top.optJSONObject(i);
            if (row == null) continue;
            String name = row.optString("username", "");
            standings.addView(line("#" + row.optInt("rank", i + 1),
                    name.isEmpty() ? "Pioneer" : "@" + name,
                    row.optInt("invites") + " invites", false));
        }
    }

    private View line(String left, String middle, String right, boolean accent) {
        LinearLayout row = new LinearLayout(activity);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        int pad = (int) (5 * activity.getResources().getDisplayMetrics().density);
        row.setPadding(0, pad, 0, pad);
        TextView a = text(left, accent ? R.color.colorPrimary : R.color.textSecondary, 13, true);
        a.setMinWidth((int) (32 * activity.getResources().getDisplayMetrics().density));
        TextView b = text(middle, R.color.textPrimary, 14, true);
        b.setLayoutParams(new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        b.setSingleLine(true);
        b.setEllipsize(android.text.TextUtils.TruncateAt.END);
        TextView c = text(right, R.color.textTertiary, 12, false);
        row.addView(a);
        row.addView(b);
        row.addView(c);
        return row;
    }

    private TextView text(String s, int color, int sp, boolean medium) {
        TextView t = new TextView(activity);
        t.setText(s);
        t.setTextSize(sp);
        t.setTextColor(ContextCompat.getColor(activity, color));
        if (medium) t.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        return t;
    }
}
