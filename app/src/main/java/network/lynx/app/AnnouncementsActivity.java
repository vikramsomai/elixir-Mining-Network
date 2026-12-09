package network.lynx.app;

import android.os.Bundle;
import android.util.Log;
import android.view.View;
import android.widget.TextView;

import androidx.activity.EdgeToEdge;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.content.ContextCompat;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowInsetsCompat;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;
import androidx.swiperefreshlayout.widget.SwipeRefreshLayout;

import com.google.firebase.database.DataSnapshot;
import com.google.firebase.database.DatabaseError;
import com.google.firebase.database.FirebaseDatabase;
import com.google.firebase.database.Query;
import com.google.firebase.database.ValueEventListener;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;

/**
 * News & Announcements feed reading /announcements/feed and /leaderboard/{weekly|monthly}.
 * Supports All News, Announcements, and Weekly / Monthly Rewards filters.
 * Reward-related entries direct users externally to X (@lynxnetwork_) and Telegram; no in-app payout claims exist.
 */
public class AnnouncementsActivity extends AppCompatActivity {

    private static final String TAG = "AnnouncementsActivity";

    public static final String EXTRA_FILTER = "filter";
    private static final int FILTER_ALL = 0;
    private static final int FILTER_ANNOUNCEMENTS = 1;
    private static final int FILTER_REWARDS = 2;

    private AnnouncementsAdapter adapter;
    private SwipeRefreshLayout refresh;
    private View progress, empty;
    private TextView emptyTitle;
    private TextView tabAll, tabAnnouncements, tabRewards, squadNewPill;
    private RecyclerView list;

    private Query feedQuery, weeklyQuery, monthlyQuery;
    private ValueEventListener feedListener, weeklyListener, monthlyListener;

    private final List<AnnouncementItem> feedItems = new ArrayList<>();
    private final List<AnnouncementItem> rewardBoardItems = new ArrayList<>();
    private boolean feedLoaded, weeklyLoaded, monthlyLoaded;
    /** Bumped on every load so a slow Supabase reply from an earlier refresh is ignored. */
    private int feedGeneration;

    private long lastSeenAtOpen;
    private long lastSquadSeenAtOpen;
    private int currentFilter = FILTER_ALL;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        try { EdgeToEdge.enable(this); } catch (Throwable ignored) {}
        setContentView(R.layout.activity_announcements);

        ViewCompat.setOnApplyWindowInsetsListener(findViewById(R.id.announcementsRoot), (v, insets) -> {
            androidx.core.graphics.Insets sb = insets.getInsets(WindowInsetsCompat.Type.systemBars());
            v.setPadding(sb.left, sb.top, sb.right, sb.bottom);
            return insets;
        });

        // Compute NEW badges against previous visit, then clear unread state now that the user opened News.
        lastSeenAtOpen = Math.max(AnnouncementStore.getLastSeen(this), AnnouncementStore.getSquadLastSeen(this));
        lastSquadSeenAtOpen = AnnouncementStore.getSquadLastSeen(this);
        AnnouncementStore.markAllSeen(this);
        AnnouncementStore.markSquadSeen(this);

        refresh = findViewById(R.id.announcementsRefresh);
        progress = findViewById(R.id.announcementsProgress);
        empty = findViewById(R.id.announcementsEmpty);
        emptyTitle = findViewById(R.id.announcementsEmptyTitle);
        list = findViewById(R.id.announcementsList);
        tabAll = findViewById(R.id.tabNewsAll);
        tabAnnouncements = findViewById(R.id.tabNewsAnnouncements);
        tabRewards = findViewById(R.id.tabNewsRewards);
        squadNewPill = findViewById(R.id.txtAnnouncementsSquadNewPill);

        adapter = new AnnouncementsAdapter();
        list.setLayoutManager(new LinearLayoutManager(this));
        list.setAdapter(adapter);

        findViewById(R.id.btnAnnouncementsBack).setOnClickListener(v -> finish());
        findViewById(R.id.btnAnnouncementsSquadWinners).setOnClickListener(v ->
                startActivity(new android.content.Intent(this, SquadLeaderboardActivity.class)));
        findViewById(R.id.btnAnnouncementsX).setOnClickListener(v ->
                AnnouncementStore.openExternal(this, AnnouncementStore.X_URL));
        findViewById(R.id.btnAnnouncementsTelegram).setOnClickListener(v ->
                AnnouncementStore.openExternal(this, AnnouncementStore.TELEGRAM_URL));

        tabAll.setOnClickListener(v -> selectFilter(FILTER_ALL));
        tabAnnouncements.setOnClickListener(v -> selectFilter(FILTER_ANNOUNCEMENTS));
        tabRewards.setOnClickListener(v -> selectFilter(FILTER_REWARDS));

        String initialFilter = getIntent() != null ? getIntent().getStringExtra(EXTRA_FILTER) : null;
        if ("rewards".equalsIgnoreCase(initialFilter)) {
            currentFilter = FILTER_REWARDS;
        } else if ("announcements".equalsIgnoreCase(initialFilter)) {
            currentFilter = FILTER_ANNOUNCEMENTS;
        } else {
            currentFilter = FILTER_ALL;
        }
        updateTabStyles();

        refresh.setColorSchemeResources(R.color.colorPrimary);
        refresh.setOnRefreshListener(this::load);
        load();
    }

    private void selectFilter(int filter) {
        if (currentFilter == filter) return;
        currentFilter = filter;
        updateTabStyles();
        renderFiltered();
    }

    private void updateTabStyles() {
        styleTab(tabAll, currentFilter == FILTER_ALL);
        styleTab(tabAnnouncements, currentFilter == FILTER_ANNOUNCEMENTS);
        styleTab(tabRewards, currentFilter == FILTER_REWARDS);
    }

    private void styleTab(TextView tv, boolean active) {
        if (tv == null) return;
        tv.setBackgroundResource(active ? R.drawable.chip_swiss_active : R.drawable.chip_swiss_inactive);
        tv.setTextColor(ContextCompat.getColor(this, active ? R.color.white : R.color.textSecondary));
    }

    private void load() {
        detach();
        feedLoaded = false;
        weeklyLoaded = false;
        monthlyLoaded = false;
        feedItems.clear();
        rewardBoardItems.clear();

        if (adapter.getItemCount() == 0) {
            progress.setVisibility(View.VISIBLE);
        }

        // 1. General & event announcements: Supabase first, Firebase /announcements/feed on any failure.
        loadFeed(++feedGeneration);

        // 2. Weekly squad reward cycle metadata (/leaderboard/weekly)
        weeklyQuery = FirebaseDatabase.getInstance().getReference("leaderboard").child("weekly")
                .orderByChild("publishedAt").limitToLast(5);
        weeklyListener = new ValueEventListener() {
            @Override
            public void onDataChange(@NonNull DataSnapshot snap) {
                if (isFinishing() || isDestroyed()) return;
                addRewardPeriods(snap, true);
                weeklyLoaded = true;
                maybeFinishLoad();
            }

            @Override
            public void onCancelled(@NonNull DatabaseError error) {
                Log.w(TAG, "Weekly board news load failed: " + error.getMessage());
                if (isFinishing() || isDestroyed()) return;
                weeklyLoaded = true;
                maybeFinishLoad();
            }
        };
        weeklyQuery.get()
                .addOnSuccessListener(weeklyListener::onDataChange)
                .addOnFailureListener(e -> weeklyListener.onCancelled(DatabaseError.fromException(e)));

        // 3. Monthly squad reward cycle metadata (/leaderboard/monthly)
        monthlyQuery = FirebaseDatabase.getInstance().getReference("leaderboard").child("monthly")
                .orderByChild("publishedAt").limitToLast(5);
        monthlyListener = new ValueEventListener() {
            @Override
            public void onDataChange(@NonNull DataSnapshot snap) {
                if (isFinishing() || isDestroyed()) return;
                addRewardPeriods(snap, false);
                monthlyLoaded = true;
                maybeFinishLoad();
            }

            @Override
            public void onCancelled(@NonNull DatabaseError error) {
                Log.w(TAG, "Monthly board news load failed: " + error.getMessage());
                if (isFinishing() || isDestroyed()) return;
                monthlyLoaded = true;
                maybeFinishLoad();
            }
        };
        monthlyQuery.get()
                .addOnSuccessListener(monthlyListener::onDataChange)
                .addOnFailureListener(e -> monthlyListener.onCancelled(DatabaseError.fromException(e)));
    }

    private void loadFeed(int generation) {
        SupabaseClient.queryTable(
                "announcements?select=id,tag,title,body,pinned,cta_label,cta_url,published_at"
                        + "&kind=eq.feed&order=published_at.desc&limit=50",
                new SupabaseClient.JsonArrayCallback() {
                    @Override
                    public void onSuccess(@NonNull JSONArray rows) {
                        if (generation != feedGeneration || isFinishing() || isDestroyed()) return;
                        feedItems.clear();
                        for (int i = 0; i < rows.length(); i++) {
                            JSONObject r = rows.optJSONObject(i);
                            AnnouncementItem it = r != null ? AnnouncementItem.fromSupabase(r) : null;
                            if (it != null) feedItems.add(it);
                        }
                        Log.i(TAG, "Announcements feed served by Supabase (" + feedItems.size() + " items)");
                        feedLoaded = true;
                        maybeFinishLoad();
                    }

                    @Override
                    public void onFallback(@Nullable String reason) {
                        if (generation != feedGeneration || isFinishing() || isDestroyed()) return;
                        Log.i(TAG, "Announcements feed served by Firebase (Supabase: " + reason + ")");
                        loadFeedFromFirebase();
                    }
                });
    }

    private void loadFeedFromFirebase() {
        feedQuery = FirebaseDatabase.getInstance().getReference("announcements").child("feed")
                .orderByChild("publishedAt").limitToLast(50);
        feedListener = new ValueEventListener() {
            @Override
            public void onDataChange(@NonNull DataSnapshot snap) {
                if (isFinishing() || isDestroyed()) return;
                feedItems.clear();
                for (DataSnapshot c : snap.getChildren()) {
                    AnnouncementItem it = AnnouncementItem.from(c);
                    if (it != null) feedItems.add(it);
                }
                feedLoaded = true;
                maybeFinishLoad();
            }

            @Override
            public void onCancelled(@NonNull DatabaseError error) {
                Log.w(TAG, "Announcements load failed: " + error.getMessage());
                if (isFinishing() || isDestroyed()) return;
                feedLoaded = true;
                maybeFinishLoad();
            }
        };
        feedQuery.get()
                .addOnSuccessListener(feedListener::onDataChange)
                .addOnFailureListener(e -> feedListener.onCancelled(DatabaseError.fromException(e)));
    }

    private void addRewardPeriods(DataSnapshot snap, boolean weekly) {
        long newestSquadTs = 0L;
        for (DataSnapshot p : snap.getChildren()) {
            if (!AnnouncementStore.isLivePublishedSnapshot(p, BuildConfig.DEBUG)) continue;
            String label = str(p, "periodLabel");
            if (label == null || label.trim().isEmpty()) label = p.getKey();
            long publishedAt = AnnouncementStore.toLong(p.child("publishedAt").getValue());
            if (publishedAt > newestSquadTs) newestSquadTs = publishedAt;

            DataSnapshot entries = p.child("entries");
            List<String> topNames = extractTopEligibleNames(entries);
            long eligibleCount = countEligibleEntries(entries);
            String leader = topNames.size() >= 1 ? topNames.get(0) : null;
            String runnerUp = topNames.size() >= 2 ? topNames.get(1) : null;
            String announcementUrl = str(p, "announcementUrl");
            String safeUrl = (announcementUrl != null && announcementUrl.trim().toLowerCase(Locale.US).startsWith("http"))
                    ? announcementUrl.trim() : AnnouncementStore.X_URL;

            String tag = weekly ? "Weekly Rewards" : "Monthly Rewards";
            String title = (weekly ? "Weekly Squad Standings · " : "Monthly Squad Standings · ") + label;
            String body;
            if (leader != null && runnerUp != null) {
                body = "#1 verified squad leader: " + leader + " • Runner-up: " + runnerUp
                        + " (" + eligibleCount + " ranked entries). Official off-app event details and winner notices are posted on X (@lynxnetwork_) and Telegram.";
            } else if (leader != null) {
                body = "Top verified squad builder: " + leader + " (" + eligibleCount
                        + " ranked entries). Official off-app event details and winner notices are posted on X (@lynxnetwork_) and Telegram.";
            } else {
                body = "Current squad standings cycle (" + eligibleCount
                        + " entries). Official off-app event details and winner notices are posted on X (@lynxnetwork_) and Telegram.";
            }

            rewardBoardItems.add(new AnnouncementItem(
                    (weekly ? "weekly_" : "monthly_") + p.getKey(),
                    tag,
                    title,
                    body,
                    publishedAt,
                    false,
                    "Official Announcement",
                    safeUrl
            ));
        }

        if (squadNewPill != null && newestSquadTs > lastSquadSeenAtOpen) {
            squadNewPill.setVisibility(View.VISIBLE);
        }
    }

    private long countEligibleEntries(DataSnapshot entries) {
        long count = 0;
        for (DataSnapshot e : entries.getChildren()) {
            String uid = str(e, "uid");
            String username = str(e, "username");
            if (AnnouncementStore.isExcludedFromRewardWinners(uid != null ? uid : e.getKey(), username, e)) {
                continue;
            }
            if (username != null && !username.trim().isEmpty()) {
                count++;
            }
        }
        return count;
    }

    private List<String> extractTopEligibleNames(DataSnapshot entries) {
        List<Object[]> candidates = new ArrayList<>();
        for (DataSnapshot e : entries.getChildren()) {
            String uid = str(e, "uid");
            String username = str(e, "username");
            if (username == null || username.trim().isEmpty()) continue;
            if (AnnouncementStore.isExcludedFromRewardWinners(uid != null ? uid : e.getKey(), username, e)) {
                continue;
            }
            long rank = AnnouncementStore.toLong(e.child("rank").getValue());
            long refs = AnnouncementStore.toLong(e.child("activeReferrals").getValue());
            candidates.add(new Object[]{rank, refs, username.trim()});
        }
        Collections.sort(candidates, (a, b) -> {
            long ra = (long) a[0], rb = (long) b[0];
            if (ra > 0 && rb > 0) return Long.compare(ra, rb);
            if (ra > 0) return -1;
            if (rb > 0) return 1;
            return Long.compare((long) b[1], (long) a[1]);
        });
        List<String> top = new ArrayList<>();
        for (int i = 0; i < candidates.size() && i < 2; i++) {
            top.add((String) candidates.get(i)[2]);
        }
        return top;
    }

    private void maybeFinishLoad() {
        if (!feedLoaded || !weeklyLoaded || !monthlyLoaded) return;
        renderFiltered();
    }

    private void renderFiltered() {
        java.util.Set<String> feedIds = new java.util.HashSet<>();
        for (AnnouncementItem it : feedItems) {
            if (it.id != null) feedIds.add(it.id.toLowerCase(Locale.US));
        }

        List<AnnouncementItem> combined = new ArrayList<>();
        if (currentFilter == FILTER_ALL) {
            combined.addAll(feedItems);
            for (AnnouncementItem rb : rewardBoardItems) {
                if (!isDuplicateOfFeed(rb, feedIds)) combined.add(rb);
            }
        } else if (currentFilter == FILTER_ANNOUNCEMENTS) {
            combined.addAll(feedItems);
        } else {
            for (AnnouncementItem it : feedItems) {
                if (isRewardItem(it)) combined.add(it);
            }
            for (AnnouncementItem rb : rewardBoardItems) {
                if (!isDuplicateOfFeed(rb, feedIds)) combined.add(rb);
            }
        }

        Collections.sort(combined, (a, b) -> {
            if (a.pinned != b.pinned) return a.pinned ? -1 : 1;
            return Long.compare(b.publishedAt, a.publishedAt);
        });

        adapter.setItems(combined, lastSeenAtOpen);
        showState(combined.isEmpty());
    }

    private boolean isDuplicateOfFeed(AnnouncementItem rb, java.util.Set<String> feedIds) {
        if (rb.id == null) return false;
        String key = rb.id.toLowerCase(Locale.US);
        if (key.startsWith("weekly_")) key = key.substring("weekly_".length());
        else if (key.startsWith("monthly_")) key = key.substring("monthly_".length());
        return feedIds.contains(key);
    }

    private boolean isRewardItem(AnnouncementItem it) {
        String hay = ((it.tag != null ? it.tag : "") + " " + (it.title != null ? it.title : ""))
                .toLowerCase(Locale.US);
        return hay.contains("reward")
                || hay.contains("weekly")
                || hay.contains("monthly")
                || hay.contains("winner")
                || hay.contains("squad");
    }

    private static String str(DataSnapshot s, String key) {
        Object v = s.child(key).getValue();
        return v != null ? v.toString() : null;
    }

    private void showState(boolean isEmpty) {
        progress.setVisibility(View.GONE);
        refresh.setRefreshing(false);
        if (isEmpty && emptyTitle != null) {
            emptyTitle.setText(currentFilter == FILTER_REWARDS
                    ? "No weekly or monthly reward updates yet"
                    : "No announcements yet");
        }
        empty.setVisibility(isEmpty ? View.VISIBLE : View.GONE);
        if (list != null) {
            list.setVisibility(isEmpty ? View.GONE : View.VISIBLE);
        }
    }

    private void detach() {
        if (feedQuery != null && feedListener != null) feedQuery.removeEventListener(feedListener);
        if (weeklyQuery != null && weeklyListener != null) weeklyQuery.removeEventListener(weeklyListener);
        if (monthlyQuery != null && monthlyListener != null) monthlyQuery.removeEventListener(monthlyListener);
        feedQuery = null;
        feedListener = null;
        weeklyQuery = null;
        weeklyListener = null;
        monthlyQuery = null;
        monthlyListener = null;
    }

    @Override
    protected void onDestroy() {
        detach();
        super.onDestroy();
    }
}
