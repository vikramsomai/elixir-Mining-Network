package network.lynx.app;

import android.os.Bundle;
import android.util.Log;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.activity.EdgeToEdge;
import androidx.annotation.NonNull;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.content.ContextCompat;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowInsetsCompat;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import com.google.android.material.tabs.TabLayout;
import com.google.firebase.auth.FirebaseAuth;
import com.google.firebase.database.DataSnapshot;
import com.google.firebase.database.DatabaseError;
import com.google.firebase.database.FirebaseDatabase;
import com.google.firebase.database.Query;
import com.google.firebase.database.ValueEventListener;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Weekly & Monthly squad (referral) leaderboard / winners.
 *
 * Reads admin-written /leaderboard/{weekly|monthly}/{periodId}:
 *   { periodLabel, publishedAt, announcementUrl,
 *     entries: { key: { rank, username, activeReferrals, seasonPoints, uid? } } }
 *
 * Play-policy: no cash amounts in the UI. Rewards are official community events announced
 * externally on X / Telegram, reached through the announcement CTA.
 */
public class SquadLeaderboardActivity extends AppCompatActivity {

    private static final String TAG = "SquadLeaderboard";
    public static final String EXTRA_TAB = "extra_tab";
    public static final int TAB_WEEKLY = 0;
    public static final int TAB_MONTHLY = 1;

    private int currentTab = TAB_WEEKLY;
    private SquadWinnersAdapter adapter;
    private View progress, empty;
    private RecyclerView list;
    private TextView periodLabel, emptyTitle;
    private View announcementBtn;
    private String announcementUrl;
    private Query activeQuery;
    private ValueEventListener activeListener;
    /** Bumped on each public-profiles fallback load and on detach; late replies are dropped. */
    private int publicFallbackGeneration;
    private String myUid;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        try { EdgeToEdge.enable(this); } catch (Throwable ignored) {}
        setContentView(R.layout.activity_squad_leaderboard);

        ViewCompat.setOnApplyWindowInsetsListener(findViewById(R.id.squadLbRoot), (v, insets) -> {
            androidx.core.graphics.Insets sb = insets.getInsets(WindowInsetsCompat.Type.systemBars());
            v.setPadding(sb.left, sb.top, sb.right, sb.bottom);
            return insets;
        });

        myUid = FirebaseAuth.getInstance().getCurrentUser() != null
                ? FirebaseAuth.getInstance().getCurrentUser().getUid() : null;

        progress = findViewById(R.id.squadLbProgress);
        empty = findViewById(R.id.squadLbEmpty);
        emptyTitle = findViewById(R.id.squadLbEmptyTitle);
        list = findViewById(R.id.squadLbList);
        periodLabel = findViewById(R.id.squadLbPeriod);
        announcementBtn = findViewById(R.id.btnSquadLbAnnouncement);

        adapter = new SquadWinnersAdapter();
        list.setLayoutManager(new LinearLayoutManager(this));
        list.setAdapter(adapter);

        findViewById(R.id.btnSquadLbBack).setOnClickListener(v -> finish());
        AnnouncementStore.markSquadSeen(this);
        // Falls back to the official X account when the period has no specific post yet.
        announcementBtn.setOnClickListener(v -> AnnouncementStore.openExternal(this,
                announcementUrl != null ? announcementUrl : AnnouncementStore.X_URL));
        findViewById(R.id.btnSquadLbInvite).setOnClickListener(v -> ReferralUtils.shareReferral(this));

        bindTiers();

        TabLayout tabs = findViewById(R.id.squadLbTabs);
        tabs.addTab(tabs.newTab().setText("Weekly Board"));
        tabs.addTab(tabs.newTab().setText("Monthly Hall of Fame"));
        tabs.addOnTabSelectedListener(new TabLayout.OnTabSelectedListener() {
            @Override public void onTabSelected(TabLayout.Tab tab) { load(tab.getPosition()); }
            @Override public void onTabUnselected(TabLayout.Tab tab) {}
            @Override public void onTabReselected(TabLayout.Tab tab) {}
        });
        int start = getIntent().getIntExtra(EXTRA_TAB, TAB_WEEKLY) == TAB_MONTHLY ? TAB_MONTHLY : TAB_WEEKLY;
        TabLayout.Tab t = tabs.getTabAt(start);
        if (start != TAB_WEEKLY && t != null) t.select(); else load(TAB_WEEKLY);
    }

    /** Tier ladder; the user's own verified referral count highlights reached tiers. */
    private void bindTiers() {
        UserRepository.UserProfile me = UserRepository.getInstance().getCurrentUser();
        int invites = me != null ? Math.max(0, me.verifiedReferrals) : 0;
        TextView mine = findViewById(R.id.squadLbMyInvites);
        mine.setText("You have " + invites + " verified active invite" + (invites == 1 ? "" : "s"));

        String[][] tiers = {
                {"3+ Active Invites", "Season 2 Squad tier"},
                {"10+ Active Invites", "Season 2 Captain tier"},
                {"Top 5 Weekly", "Featured in the weekly winners post"},
                {"#1 Champion", "Crowned Champion in the official announcement"}};
        boolean[] reached = {invites >= 3, invites >= 10, false, false};

        LinearLayout box = findViewById(R.id.squadLbTiers);
        box.removeAllViews();
        float d = getResources().getDisplayMetrics().density;
        for (int i = 0; i < tiers.length; i++) {
            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setPadding(0, (int) (6 * d), 0, (int) (6 * d));

            TextView step = new TextView(this);
            step.setText(reached[i] ? "✓" : String.valueOf(i + 1));
            step.setTextColor(ContextCompat.getColor(this, reached[i] ? R.color.colorPrimary : R.color.textSecondary));
            step.setTextSize(14);
            step.setLayoutParams(new LinearLayout.LayoutParams((int) (28 * d), LinearLayout.LayoutParams.WRAP_CONTENT));
            row.addView(step);

            LinearLayout texts = new LinearLayout(this);
            texts.setOrientation(LinearLayout.VERTICAL);
            TextView title = new TextView(this);
            title.setText(tiers[i][0]);
            title.setTextSize(14);
            title.setTextColor(ContextCompat.getColor(this, reached[i] ? R.color.colorPrimary : R.color.textPrimary));
            TextView sub = new TextView(this);
            sub.setText(tiers[i][1]);
            sub.setTextSize(12);
            sub.setTextColor(ContextCompat.getColor(this, R.color.textSecondary));
            texts.addView(title);
            texts.addView(sub);
            row.addView(texts);
            box.addView(row);
        }
    }

    private void load(int tab) {
        currentTab = tab;
        detach();
        adapter.setRows(new ArrayList<>());
        progress.setVisibility(View.VISIBLE);
        empty.setVisibility(View.GONE);
        periodLabel.setVisibility(View.GONE);
        announcementUrl = null;

        final boolean weekly = tab == TAB_WEEKLY;
        activeQuery = FirebaseDatabase.getInstance().getReference("leaderboard")
                .child(weekly ? "weekly" : "monthly")
                .orderByChild("publishedAt").limitToLast(weekly ? 1 : 12);
        activeListener = new ValueEventListener() {
            @Override
            public void onDataChange(@NonNull DataSnapshot snap) {
                if (isFinishing() || isDestroyed() || currentTab != tab) return;
                List<DataSnapshot> periods = new ArrayList<>();
                for (DataSnapshot p : snap.getChildren()) periods.add(p);
                Collections.reverse(periods); // newest first

                List<SquadWinnersAdapter.Row> rows = new ArrayList<>();
                String firstLabel = null;
                for (DataSnapshot p : periods) {
                    if (!AnnouncementStore.isLivePublishedSnapshot(p, BuildConfig.DEBUG)) continue;
                    String label = str(p, "periodLabel");
                    if (label == null) label = p.getKey();
                    List<SquadWinnersAdapter.Row> entries = parseEntries(p.child("entries"), weekly ? 20 : 5);
                    if (entries.isEmpty()) continue;
                    if (firstLabel == null) {
                        firstLabel = label;
                        announcementUrl = str(p, "announcementUrl");
                    }
                    if (!weekly) rows.add(SquadWinnersAdapter.Row.header(label));
                    rows.addAll(entries);
                }
                if (rows.isEmpty()) {
                    if (!weekly) {
                        loadMonthlyStandingsFallback(tab);
                    } else {
                        loadLivePublicFallback(true, tab);
                    }
                } else {
                    progress.setVisibility(View.GONE);
                    adapter.setRows(rows);
                    if (weekly) {
                        periodLabel.setText(firstLabel);
                        periodLabel.setVisibility(View.VISIBLE);
                    }
                }
            }

            @Override
            public void onCancelled(@NonNull DatabaseError error) {
                Log.w(TAG, "Squad board load failed: " + error.getMessage());
                if (isFinishing() || isDestroyed() || currentTab != tab) return;
                if (!weekly) {
                    loadMonthlyStandingsFallback(tab);
                } else {
                    loadLivePublicFallback(true, tab);
                }
            }
        };
        activeQuery.get()
                .addOnSuccessListener(activeListener::onDataChange)
                .addOnFailureListener(e -> activeListener.onCancelled(DatabaseError.fromException(e)));
    }

    /** Fallback to /monthly_squad_standings/{YYYY-MM} before /publicProfiles. */
    private void loadMonthlyStandingsFallback(int tab) {
        detach();
        java.text.SimpleDateFormat fmt = new java.text.SimpleDateFormat("yyyy-MM", java.util.Locale.US);
        fmt.setTimeZone(java.util.TimeZone.getTimeZone("UTC"));
        String seasonId = fmt.format(new java.util.Date());
        activeQuery = FirebaseDatabase.getInstance().getReference("monthly_squad_standings")
                .child(seasonId).orderByChild("rank").limitToFirst(20);
        activeListener = new ValueEventListener() {
            @Override
            public void onDataChange(@NonNull DataSnapshot snap) {
                if (isFinishing() || isDestroyed() || currentTab != tab) return;
                List<Object[]> raw = new ArrayList<>();
                java.util.Set<String> seen = new java.util.HashSet<>();
                for (DataSnapshot u : snap.getChildren()) {
                    long refs = AnnouncementStore.toLong(u.child("verifiedInvites").getValue());
                    if (refs <= 0) continue;
                    String uname = str(u, "username");
                    if (AnnouncementStore.isExcludedFromRewardWinners(u.getKey(), uname, u)) continue;
                    String dedupeKey = u.getKey() != null ? u.getKey() : (uname != null ? uname.trim().toLowerCase(java.util.Locale.US) : "");
                    if (!dedupeKey.isEmpty() && !seen.add(dedupeKey)) continue;
                    long rank = AnnouncementStore.toLong(u.child("rank").getValue());
                    long pts = AnnouncementStore.toLong(u.child("lyxContribution").getValue());
                    if (pts <= 0) continue;
                    boolean isMe = myUid != null && myUid.equals(u.getKey());
                    raw.add(new Object[]{rank, refs, pts, uname, isMe});
                }
                if (raw.isEmpty()) {
                    loadLivePublicFallback(false, tab);
                    return;
                }
                Collections.sort(raw, (a, b) -> {
                    int cmp = Long.compare((long) b[1], (long) a[1]);
                    return cmp != 0 ? cmp : Long.compare((long) b[2], (long) a[2]);
                });
                List<SquadWinnersAdapter.Row> rows = new ArrayList<>();
                rows.add(SquadWinnersAdapter.Row.header("Monthly Hall of Fame (" + seasonId + ")"));
                for (int i = 0; i < raw.size() && i < 20; i++) {
                    Object[] r = raw.get(i);
                    rows.add(SquadWinnersAdapter.Row.entry(i + 1, (String) r[3], (long) r[1], (long) r[2], (boolean) r[4]));
                }
                progress.setVisibility(View.GONE);
                adapter.setRows(rows);
                periodLabel.setText("Monthly Hall of Fame • " + seasonId);
                periodLabel.setVisibility(View.VISIBLE);
            }

            @Override
            public void onCancelled(@NonNull DatabaseError error) {
                if (isFinishing() || isDestroyed() || currentTab != tab) return;
                loadLivePublicFallback(false, tab);
            }
        };
        activeQuery.get()
                .addOnSuccessListener(activeListener::onDataChange)
                .addOnFailureListener(e -> activeListener.onCancelled(DatabaseError.fromException(e)));
    }

    /** Fallback to live /publicProfiles referral leaders when /leaderboard/{weekly|monthly} is empty. */
    private void loadLivePublicFallback(boolean weekly, int tab) {
        detach();
        final int generation = ++publicFallbackGeneration;
        PublicProfilesSource.top("verifiedReferrals", 20, new PublicProfilesSource.Callback() {
            @Override
            public void onRows(@NonNull List<PublicProfilesSource.Row> snap, @NonNull String source) {
                if (generation != publicFallbackGeneration) return;
                if (isFinishing() || isDestroyed() || currentTab != tab) return;
                List<Object[]> raw = new ArrayList<>();
                for (PublicProfilesSource.Row u : snap) {
                    long refs = AnnouncementStore.toLong(u.get("verifiedReferrals"));
                    if (refs <= 0) continue;
                    long pts = AnnouncementStore.toLong(u.get("seasonCoins"));
                    if (pts <= 0) pts = AnnouncementStore.toLong(u.get("seasonLyx"));
                    String uname = u.str("username");
                    if (uname == null || uname.isEmpty()) uname = u.str("displayName");
                    // publicProfiles holds none of the per-user exclusion flags; uid/handle checks still apply.
                    if (AnnouncementStore.isExcludedFromRewardWinners(u.uid, uname, null)) continue;
                    boolean isMe = myUid != null && myUid.equals(u.uid);
                    raw.add(new Object[]{refs, pts, uname, isMe});
                }
                Collections.sort(raw, (a, b) -> {
                    int cmp = Long.compare((long) b[0], (long) a[0]);
                    return cmp != 0 ? cmp : Long.compare((long) b[1], (long) a[1]);
                });
                List<SquadWinnersAdapter.Row> rows = new ArrayList<>();
                if (!weekly && !raw.isEmpty()) {
                    rows.add(SquadWinnersAdapter.Row.header("Monthly Hall of Fame (Top 20)"));
                }
                int max = 20;
                for (int i = 0; i < raw.size() && i < max; i++) {
                    Object[] r = raw.get(i);
                    rows.add(SquadWinnersAdapter.Row.entry(i + 1, (String) r[2], (long) r[0], (long) r[1], (boolean) r[3]));
                }
                progress.setVisibility(View.GONE);
                adapter.setRows(rows);
                if (rows.isEmpty()) {
                    emptyTitle.setText(weekly ? "This week's board isn't posted yet" : "No monthly winners yet");
                    empty.setVisibility(View.VISIBLE);
                } else {
                    periodLabel.setText(weekly ? "Weekly Squad Standings • Top 20" : "Monthly Hall of Fame • Top 20");
                    periodLabel.setVisibility(View.VISIBLE);
                }
            }

            @Override
            public void onError(@NonNull String message) {
                if (generation != publicFallbackGeneration) return;
                if (isFinishing() || isDestroyed() || currentTab != tab) return;
                progress.setVisibility(View.GONE);
                empty.setVisibility(View.VISIBLE);
            }
        });
    }

    private List<SquadWinnersAdapter.Row> parseEntries(DataSnapshot entries, int max) {
        List<Object[]> raw = new ArrayList<>();
        java.util.Set<String> seen = new java.util.HashSet<>();
        for (DataSnapshot e : entries.getChildren()) {
            long rank = AnnouncementStore.toLong(e.child("rank").getValue());
            long refs = AnnouncementStore.toLong(e.child("activeReferrals").getValue());
            long pts = AnnouncementStore.toLong(e.child("seasonPoints").getValue());
            String uname = str(e, "username");
            String uid = str(e, "uid");
            String resolvedUid = uid != null ? uid : e.getKey();
            if (AnnouncementStore.isExcludedFromRewardWinners(resolvedUid, uname, e)) {
                continue;
            }
            String dedupeKey = resolvedUid != null ? resolvedUid : (uname != null ? uname.trim().toLowerCase(java.util.Locale.US) : "");
            if (!dedupeKey.isEmpty() && !seen.add(dedupeKey)) continue;
            boolean isMe = myUid != null && (myUid.equals(uid) || myUid.equals(e.getKey()));
            raw.add(new Object[]{rank, refs, pts, uname, isMe});
        }
        // By explicit rank when given, otherwise by active referrals.
        Collections.sort(raw, (a, b) -> {
            long ra = (long) a[0], rb = (long) b[0];
            if (ra > 0 && rb > 0) return Long.compare(ra, rb);
            if (ra > 0) return -1;
            if (rb > 0) return 1;
            return Long.compare((long) b[1], (long) a[1]);
        });
        List<SquadWinnersAdapter.Row> rows = new ArrayList<>();
        for (int i = 0; i < raw.size() && i < max; i++) {
            Object[] r = raw.get(i);
            rows.add(SquadWinnersAdapter.Row.entry(i + 1, (String) r[3], (long) r[1], (long) r[2], (boolean) r[4]));
        }
        return rows;
    }

    private static String str(DataSnapshot s, String key) {
        Object v = s.child(key).getValue();
        return v != null ? v.toString() : null;
    }

    private void detach() {
        publicFallbackGeneration++;
        if (activeQuery != null && activeListener != null) activeQuery.removeEventListener(activeListener);
        activeQuery = null;
        activeListener = null;
    }

    @Override
    protected void onDestroy() {
        detach();
        super.onDestroy();
    }
}
