package network.lynx.app;

import android.content.Context;
import android.content.SharedPreferences;
import android.text.format.DateUtils;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.core.content.ContextCompat;

import com.google.firebase.auth.FirebaseAuth;
import com.google.firebase.auth.FirebaseUser;
import com.google.firebase.database.DataSnapshot;
import com.google.firebase.database.DatabaseError;
import com.google.firebase.database.FirebaseDatabase;
import com.google.firebase.database.Query;
import com.google.firebase.database.ValueEventListener;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * "Live on Lynx" card on Home: the latest real events from /feed (written only by the server:
 * sign-ups, streak milestones, verified invites), as first name + country. Hidden when empty.
 */
public final class LiveFeedController {

    private static final int SHOW = 4;

    private final View card;
    private final LinearLayout list;
    private Query query;
    private ValueEventListener listener;
    private String lastSignature = "";

    public LiveFeedController(@NonNull View root) {
        card = root.findViewById(R.id.cardLiveFeed);
        list = root.findViewById(R.id.liveFeedList);
    }

    public void start() {
        if (card == null || list == null || listener != null) return;
        query = FirebaseDatabase.getInstance().getReference("feed").orderByChild("at").limitToLast(SHOW);
        listener = new ValueEventListener() {
            @Override public void onDataChange(@NonNull DataSnapshot s) {
                if (listener == null) return;
                render(s);
            }
            @Override public void onCancelled(@NonNull DatabaseError e) {
                if (listener == null) return;
                card.setVisibility(View.GONE);
            }
        };
        query.addValueEventListener(listener);
    }

    public void stop() {
        if (query != null && listener != null) query.removeEventListener(listener);
        query = null;
        listener = null;
        lastSignature = "";
    }

    private void render(DataSnapshot s) {
        if (listener == null || card == null || list == null) return;
        List<String> lines = new ArrayList<>();
        List<Long> times = new ArrayList<>();
        Set<String> seenKeys = new HashSet<>();
        Set<String> seenContent = new HashSet<>();
        Set<String> highlightedNames = activeReferralHighlightNames();
        StringBuilder sig = new StringBuilder();

        for (DataSnapshot c : s.getChildren()) {
            String key = c.getKey();
            if (key != null && !seenKeys.add(key)) continue;
            String text = describe(c);
            Long at = c.child("at").getValue(Long.class);
            if (text == null || at == null) continue;
            String type = c.child("type").getValue(String.class);
            String name = c.child("name").getValue(String.class);
            // Skip duplicate feed rows that overlap an active top Referral Join Highlight slot.
            if ("invite".equals(type) && name != null && highlightedNames.contains(name.toLowerCase(Locale.US))) {
                continue;
            }
            String contentKey = (type != null ? type : "") + "|" + text + "|" + at;
            if (!seenContent.add(contentKey)) continue;
            lines.add(text);
            times.add(at);
        }
        Collections.reverse(lines);
        Collections.reverse(times);
        for (int i = 0; i < lines.size(); i++) {
            sig.append(lines.get(i)).append('@').append(times.get(i)).append(';');
        }
        String signature = sig.toString();
        if (signature.equals(lastSignature) && list.getChildCount() == lines.size()) {
            card.setVisibility(lines.isEmpty() ? View.GONE : View.VISIBLE);
            return;
        }
        lastSignature = signature;
        list.removeAllViews();
        Context ctx = list.getContext();
        long now = System.currentTimeMillis();
        for (int i = 0; i < lines.size(); i++) {
            LinearLayout row = new LinearLayout(ctx);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setPadding(0, i == 0 ? 0 : dp(ctx, 10), 0, 0);
            TextView t = new TextView(ctx);
            t.setText(lines.get(i));
            t.setTextSize(14);
            t.setTextColor(ContextCompat.getColor(ctx, R.color.textPrimary));
            row.addView(t, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
            TextView ago = new TextView(ctx);
            ago.setText(DateUtils.getRelativeTimeSpanString(Math.min(times.get(i), now), now,
                    DateUtils.MINUTE_IN_MILLIS, DateUtils.FORMAT_ABBREV_RELATIVE));
            ago.setTextSize(12);
            ago.setTextColor(ContextCompat.getColor(ctx, R.color.textTertiary));
            ago.setPadding(dp(ctx, 8), 0, 0, 0);
            row.addView(ago);
            list.addView(row);
        }
        card.setVisibility(lines.isEmpty() ? View.GONE : View.VISIBLE);
    }

    private static Set<String> activeReferralHighlightNames() {
        Set<String> names = new HashSet<>();
        try {
            UserRepository.ReferralJoin active = ReferralJoinFilter.firstUnseen(
                    UserRepository.getInstance().getCurrentUser().recentReferralJoins);
            if (active != null && active.inviteeUsername != null && !active.inviteeUsername.trim().isEmpty()) {
                names.add(active.inviteeUsername.trim().toLowerCase(Locale.US));
            }
        } catch (Exception ignored) {}
        return names;
    }

    @Nullable
    private static String describe(DataSnapshot c) {
        String type = c.child("type").getValue(String.class);
        String name = c.child("name").getValue(String.class);
        if (type == null || name == null) return null;
        String country = countryName(c.child("country").getValue(String.class));
        String from = country != null ? " from " + country : "";
        Long v = c.child("value").getValue(Long.class);
        switch (type) {
            case "joined": return name + from + " joined Lynx";
            case "streak": return v != null && v > 0 ? name + " reached a " + v + "-day streak" : null;
            case "invite": return name + "'s squad grew by one";
            default: return null;
        }
    }

    @Nullable
    static String countryName(@Nullable String code) {
        if (code == null || code.length() != 2) return null;
        String n = new Locale("", code.toUpperCase(Locale.US)).getDisplayCountry(Locale.US);
        return n == null || n.isEmpty() || n.equalsIgnoreCase(code) ? null : n;
    }

    /** Saves the device's country (ISO code) on the user's profile once per change. */
    public static void reportCountry(@NonNull Context context) {
        FirebaseUser fu = FirebaseAuth.getInstance().getCurrentUser();
        if (fu == null) return;
        String cc;
        try {
            cc = GeoRewardOptimizer.getInstance(context.getApplicationContext()).getDetectedCountry();
        } catch (Exception e) {
            return;
        }
        if (cc == null || !cc.matches("[a-z]{2}")) return;
        SharedPreferences p = context.getSharedPreferences("live_feed", Context.MODE_PRIVATE);
        String key = "country_" + fu.getUid();
        if (cc.equals(p.getString(key, null))) return;
        FirebaseDatabase.getInstance().getReference("users").child(fu.getUid()).child("country")
                .setValue(cc).addOnSuccessListener(v -> p.edit().putString(key, cc).apply());
    }

    private static int dp(Context c, int v) {
        return Math.round(v * c.getResources().getDisplayMetrics().density);
    }
}
