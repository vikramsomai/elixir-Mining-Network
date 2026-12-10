package network.lynx.app;

import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Color;
import android.os.Bundle;
import android.util.Log;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageView;
import android.widget.ProgressBar;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.activity.EdgeToEdge;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.content.ContextCompat;
import androidx.core.graphics.Insets;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowInsetsCompat;
import androidx.core.widget.NestedScrollView;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;
import androidx.swiperefreshlayout.widget.SwipeRefreshLayout;

import com.bumptech.glide.Glide;
import com.bumptech.glide.load.DecodeFormat;
import com.bumptech.glide.load.engine.DiskCacheStrategy;
import com.bumptech.glide.request.RequestOptions;
import com.google.firebase.auth.FirebaseAuth;
import com.google.firebase.auth.FirebaseUser;
import com.google.firebase.database.DataSnapshot;
import com.google.firebase.database.DatabaseError;
import com.google.firebase.database.DatabaseReference;
import com.google.firebase.database.FirebaseDatabase;
import com.google.firebase.database.Query;
import com.google.firebase.database.ValueEventListener;
import com.lelloman.identicon.view.ClassicIdenticonView;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public class LeaderBoardActivity extends AppCompatActivity {

    private static final String TAG = "LeaderBoardActivity";
    private static final String CACHE_PREFS = "leaderboard_cache";
    private static final String CACHE_KEY_PREFIX = "leaderboard_data_tab_";
    private static final String CACHE_KEY_VERSION = "_v9";
    private static final String CACHE_TIME_KEY = "cache_time";
    private static final long CACHE_VALIDITY_MS = 10 * 60 * 1000L; // 10 minutes cache
    static final long SEVEN_DAYS_MS = 7L * 24 * 60 * 60 * 1000L;
    private static final int ACTIVE_FETCH_BUFFER = 60;
    private static final String SUBTITLE_ACTIVE_7D = "Active miners (last 7 days) \u2022 Top 20";

    public static final String EXTRA_TAB = "extra_tab";
    public static final int TAB_BADGES = 0;
    public static final int TAB_GLOBAL = 1;
    public static final int TAB_SEASON_1 = 2;
    public static final int TAB_SEASON_2 = 3;
    private int currentTab = TAB_GLOBAL;

    private RecyclerView recyclerView1;
    private LeaderBoardAdapter adapter;
    private List<LeaderBoardModel> items;
    private View back, layoutEmptyState;
    private ProgressBar progressBar;
    private TextView rankText, coinsText;
    private TextView tabMonthlySeason, tabAllTimeGlobal, tabSeason1, tabSeason2, txtLeaderboardSubtitle;
    private TextView txtListHeading, txtListSubheading, txtEmptyTitle, txtEmptyMessage;
    private SwipeRefreshLayout swipeRefreshLayout;
    private TextView txtNextRankTarget;
    private ViewGroup layoutNeighborhoodContainer;
    private ValueEventListener currentListener;
    private Query currentQuery;
    // Firebase's ValueEventListener.onDataChange fires on the main thread. Parsing/coercing up
    // to currentLimit (5000) rows plus Collections.sort was previously done synchronously right
    // there - a classic "ANR: Input dispatching timed out" source on a large/slow-loading
    // leaderboard. Moved onto this background executor; only the final UI update hops back via
    // runOnUiThread.
    private final ExecutorService leaderboardExecutor = Executors.newSingleThreadExecutor();
    private String currentUid;

    private static final int PAGE_SIZE = 20;
    private static final int MAX_LIMIT = 20; // show top 20 on both tabs
    private int currentLimit = PAGE_SIZE; // bounded first page; grows on outer-scroll pagination
    private long lastLoadMoreAt = 0L;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        try {
            EdgeToEdge.enable(this);
        } catch (Throwable ignored) {}
        setContentView(R.layout.activity_leader_board);

        setupWindowInsets();

        FirebaseUser user = FirebaseAuth.getInstance().getCurrentUser();
        if (user == null) {
            Log.e(TAG, "User not logged in");
            finish();
            return;
        }
        currentUid = user.getUid();

        initializeViews();
        setupRecyclerView();
        setupListeners();

        // Default to All-Time; callers may open Badges, Season 1, or Season 2 directly.
        int requested = getIntent().getIntExtra(EXTRA_TAB, TAB_GLOBAL);
        if (requested != TAB_BADGES && requested != TAB_GLOBAL && requested != TAB_SEASON_1 && requested != TAB_SEASON_2) {
            requested = TAB_GLOBAL;
        }
        switchTab(requested, false);
    }

    private void setupWindowInsets() {
        View appBar = findViewById(R.id.appBarLayout);
        if (appBar != null) {
            ViewCompat.setOnApplyWindowInsetsListener(appBar, (v, insets) -> {
                Insets statusBarInsets = insets.getInsets(WindowInsetsCompat.Type.statusBars());
                v.setPadding(0, statusBarInsets.top, 0, 0);
                return insets;
            });
        }

        View rankCard = findViewById(R.id.current_user_rank);
        if (rankCard != null) {
            ViewCompat.setOnApplyWindowInsetsListener(rankCard, (v, insets) -> {
                Insets navInsets = insets.getInsets(WindowInsetsCompat.Type.navigationBars());
                ViewGroup.MarginLayoutParams params = (ViewGroup.MarginLayoutParams) v.getLayoutParams();
                int baseMargin = (int) (16 * getResources().getDisplayMetrics().density);
                params.bottomMargin = baseMargin + navInsets.bottom;
                v.setLayoutParams(params);
                return insets;
            });
        }
    }

    private void initializeViews() {
        recyclerView1 = findViewById(R.id.recyclerView1);
        back = findViewById(R.id.backNav);
        progressBar = findViewById(R.id.progressBar);
        rankText = findViewById(R.id.rank_text);
        coinsText = findViewById(R.id.coins_text);
        txtNextRankTarget = findViewById(R.id.txtNextRankTarget);
        layoutNeighborhoodContainer = findViewById(R.id.layoutNeighborhoodContainer);
        swipeRefreshLayout = findViewById(R.id.swipeRefreshLayout);

        tabMonthlySeason = findViewById(R.id.tabMonthlySeason);
        tabAllTimeGlobal = findViewById(R.id.tabAllTimeGlobal);
        tabSeason1 = findViewById(R.id.tabSeason1);
        tabSeason2 = findViewById(R.id.tabSeason2);
        txtLeaderboardSubtitle = findViewById(R.id.txtLeaderboardSubtitle);

        txtListHeading = findViewById(R.id.txtListHeading);
        txtListSubheading = findViewById(R.id.txtListSubheading);
        layoutEmptyState = findViewById(R.id.layoutEmptyState);
        txtEmptyTitle = findViewById(R.id.txtEmptyTitle);
        txtEmptyMessage = findViewById(R.id.txtEmptyMessage);

        items = new ArrayList<>();
    }

    private void setupRecyclerView() {
        LinearLayoutManager layoutManager = new LinearLayoutManager(this);
        recyclerView1.setLayoutManager(layoutManager);
        recyclerView1.setItemViewCacheSize(20);

        adapter = new LeaderBoardAdapter(this, items, currentUid);
        recyclerView1.setAdapter(adapter);
        recyclerView1.setItemViewCacheSize(20);

        recyclerView1.addOnScrollListener(new RecyclerView.OnScrollListener() {
            @Override
            public void onScrolled(RecyclerView rv, int dx, int dy) {
                if (dy <= 0) return;
                maybeLoadMore();
            }
        });

        // The list lives inside a NestedScrollView (RV has nestedScrollingEnabled=false),
        // so pagination must be driven by the OUTER scroll, not the RV.
        View nested = findViewById(R.id.nestedScrollLeaderboard);
        if (nested instanceof androidx.core.widget.NestedScrollView) {
            ((androidx.core.widget.NestedScrollView) nested)
                    .setOnScrollChangeListener((NestedScrollView.OnScrollChangeListener) (v, scrollX, scrollY, oldScrollX, oldScrollY) -> {
                        if (v.getChildCount() == 0) return;
                        View child = v.getChildAt(0);
                        if (scrollY + v.getHeight() >= child.getHeight() - 400) {
                            maybeLoadMore();
                        }
                    });
        }
    }

    private void maybeLoadMore() {
        // Top 20 only on both tabs
    }

    private int computeCurrentUserRank() {
        com.google.firebase.auth.FirebaseUser u = com.google.firebase.auth.FirebaseAuth.getInstance().getCurrentUser();
        if (u == null || items == null) return 0;
        for (int i = 0; i < items.size(); i++) {
            if (u.getUid().equals(items.get(i).getUid())) return i + 1;
        }
        return 0;
    }

    private void setupListeners() {
        if (back != null) {
            back.setOnClickListener(view -> finish());
        }
        View backIcon = findViewById(R.id.backIcon);
        if (backIcon != null) {
            backIcon.setOnClickListener(view -> finish());
        }

        swipeRefreshLayout.setOnRefreshListener(() -> loadTabData(currentTab, true));

        View emptyCta = findViewById(R.id.btnEmptyStateCta);
        if (emptyCta != null) {
            emptyCta.setOnClickListener(v -> {
                AnalyticsManager.getInstance(this).logEmptyStateCtaClicked("leaderboard");
                startActivity(new android.content.Intent(this, MainActivity.class));
            });
        }

        View shareRank = findViewById(R.id.btnShareRank);
        if (shareRank != null) {
            shareRank.setOnClickListener(v -> {
                int rank = computeCurrentUserRank();
                ShareCardGenerator.CardData d = new ShareCardGenerator.CardData();
                d.kicker = "LYNX NETWORK 2.0";
                d.headline = rank > 0 ? "Rank #" + rank : "Lynx Network";
                d.metric = "Join my squad";
                try {
                    ShareCardGenerator.share(this, d);
                } catch (Exception e) {
                    com.google.firebase.crashlytics.FirebaseCrashlytics.getInstance().recordException(e);
                }
                AnalyticsManager.getInstance(this).logRankCardShared(rank);
            });
        }

        swipeRefreshLayout.setColorSchemeResources(R.color.colorPrimary, R.color.gold);

        if (tabMonthlySeason != null) {
            tabMonthlySeason.setOnClickListener(v -> switchTab(TAB_BADGES, false));
        }
        if (tabAllTimeGlobal != null) {
            tabAllTimeGlobal.setOnClickListener(v -> switchTab(TAB_GLOBAL, false));
        }
        if (tabSeason1 != null) {
            tabSeason1.setOnClickListener(v -> switchTab(TAB_SEASON_1, false));
        }
        if (tabSeason2 != null) {
            tabSeason2.setOnClickListener(v -> switchTab(TAB_SEASON_2, false));
        }

        enableLeaderboardCache();
    }

    /**
     * Phase 5: keep the server-cached, read-only Top-100 node synced for offline
     * resilience. This is a lightweight reference node — never a balance node.
     */
    private void enableLeaderboardCache() {
        // Local 3-minute SharedPreferences cache handles tab switching without background keepSynced reads.
    }

    private void styleTab(TextView tv, boolean active) {
        if (tv == null) return;
        if (active) {
            tv.setBackgroundResource(R.drawable.bg_tab_segment_active);
            tv.setTextColor(ContextCompat.getColor(this, R.color.colorPrimary));
        } else {
            tv.setBackgroundColor(Color.TRANSPARENT);
            tv.setTextColor(ContextCompat.getColor(this, R.color.textSecondary));
        }
    }

    private void switchTab(int tab, boolean forceRefresh) {
        currentTab = tab;
        currentLimit = PAGE_SIZE;
        detachCurrentListener();
        adapter.updateItems(new ArrayList<>());

        styleTab(tabAllTimeGlobal, tab == TAB_GLOBAL);
        styleTab(tabSeason1, tab == TAB_SEASON_1);
        styleTab(tabSeason2, tab == TAB_SEASON_2);
        styleTab(tabMonthlySeason, tab == TAB_BADGES);

        if (tab == TAB_BADGES) {
            if (txtLeaderboardSubtitle != null) txtLeaderboardSubtitle.setText(SUBTITLE_ACTIVE_7D);
            if (txtListHeading != null) txtListHeading.setText("Top 20 Badge Holders");
            if (txtListSubheading != null) txtListSubheading.setText(SUBTITLE_ACTIVE_7D);
        } else if (tab == TAB_SEASON_1) {
            if (txtLeaderboardSubtitle != null) txtLeaderboardSubtitle.setText("Top 20 Season 1 • Legacy Balances");
            if (txtListHeading != null) txtListHeading.setText("Top 20 Season 1");
            if (txtListSubheading != null) txtListSubheading.setText("Completed Season 1 Balances");
        } else if (tab == TAB_SEASON_2) {
            if (txtLeaderboardSubtitle != null) txtLeaderboardSubtitle.setText(SUBTITLE_ACTIVE_7D);
            if (txtListHeading != null) txtListHeading.setText("Top 20 Season 2");
            if (txtListSubheading != null) txtListSubheading.setText(SUBTITLE_ACTIVE_7D);
        } else {
            if (txtLeaderboardSubtitle != null) txtLeaderboardSubtitle.setText("Top 20 All-Time Miners");
            if (txtListHeading != null) txtListHeading.setText("Top 20 All-Time");
            if (txtListSubheading != null) txtListSubheading.setText("Ranked by Total Balance");
        }

        boolean hasCached = loadCachedData(tab);
        loadTabData(tab, forceRefresh || !hasCached);
    }

    private void loadTabData(int tab, boolean forceRefresh) {
        if (tab == TAB_BADGES) {
            loadBadgeLeaderboard(forceRefresh);
        } else if (tab == TAB_SEASON_1) {
            loadSeason1Leaderboard(forceRefresh);
        } else if (tab == TAB_SEASON_2) {
            loadSeason2Leaderboard(forceRefresh);
        } else {
            loadGlobalLeaderboard(forceRefresh);
        }
    }

    private void detachCurrentListener() {
        if (currentListener != null && currentQuery != null) {
            currentQuery.removeEventListener(currentListener);
            currentListener = null;
            currentQuery = null;
        }
    }

    /**
     * TAB 1: Badges - every user (old/OG and new) with the lifetime badge tier they hold,
     * highest tier first. Loads the whole network in one read (bounded by MAX_LIMIT).
     */
    private void loadBadgeLeaderboard(boolean forceRefresh) {
        if (!forceRefresh && isCacheValid(TAB_BADGES) && !items.isEmpty()) {
            swipeRefreshLayout.setRefreshing(false);
            progressBar.setVisibility(View.GONE);
            recyclerView1.setVisibility(View.VISIBLE);
            return;
        }

        if (!swipeRefreshLayout.isRefreshing() && items.isEmpty()) {
            progressBar.setVisibility(View.VISIBLE);
        }

        // Query top 60 candidates by totalcoins so after filtering out users inactive > 7 days, Top 20 badge holders still render.
        PublicProfilesSource.top("totalcoins", ACTIVE_FETCH_BUFFER, new PublicProfilesSource.Callback() {
            @Override
            public void onRows(@NonNull List<PublicProfilesSource.Row> rows, @NonNull String source) {
                if (isFinishing() || isDestroyed()) return;

                leaderboardExecutor.execute(() -> {
                try {
                    long nowMs = System.currentTimeMillis();
                    boolean enforce7DayFilter = hasAnyLastActive(rows);
                    List<LeaderBoardModel> newItems = new ArrayList<>();
                    Set<String> seenUids = new HashSet<>();

                    for (PublicProfilesSource.Row snapshot : rows) {
                        String uid = snapshot.uid;
                        if (uid == null || seenUids.contains(uid)) continue;
                        seenUids.add(uid);
                        if (enforce7DayFilter && !isActiveLast7Days(snapshot, currentUid, nowMs)) continue;

                        LeaderBoardModel m = parseAllTimeRow(uid, snapshot);
                        if (m.getUsername() == null || m.getUsername().isEmpty()) m.setUsername("Lynx Member");
                        int tier = BadgeTiers.tierFor(m.getCoins());
                        m.setBadgeTitle(BadgeTiers.TITLES[tier]);
                        newItems.add(m);
                    }

                    Collections.sort(newItems, (a, b) -> Double.compare(b.getCoins(), a.getCoins()));
                    if (newItems.size() > 20) {
                        newItems.subList(20, newItems.size()).clear();
                    }

                    final String subheading = SUBTITLE_ACTIVE_7D;

                    Log.d(TAG, "BADGES loaded=" + newItems.size());

                    runOnUiThread(() -> {
                        if (isFinishing() || isDestroyed()) return;
                        if (currentTab != TAB_BADGES) return; // user switched tabs meanwhile
                        adapter.updateItems(newItems);
                        updatePodium(items, false);

                        if (txtListHeading != null) txtListHeading.setText("Top 20 Badge Holders");
                        if (txtListSubheading != null) txtListSubheading.setText(subheading);

                        if (items.isEmpty()) {
                            if (layoutEmptyState != null) layoutEmptyState.setVisibility(View.VISIBLE);
                            if (recyclerView1 != null) recyclerView1.setVisibility(View.GONE);
                        } else {
                            if (layoutEmptyState != null) layoutEmptyState.setVisibility(View.GONE);
                            if (recyclerView1 != null) recyclerView1.setVisibility(View.VISIBLE);
                        }

                        updateCurrentUserRankAndNeighborhood();
                        saveCacheData(TAB_BADGES);

                        progressBar.setVisibility(View.GONE);
                        swipeRefreshLayout.setRefreshing(false);
                    });
                } catch (Exception e) {
                    Log.e(TAG, "Error loading badge leaderboard", e);
                    onLoadError();
                }
                });
            }

            @Override
            public void onError(@NonNull String message) {
                Log.e(TAG, "Badge leaderboard cancelled: " + message);
                onLoadError();
            }
        });
    }

    /**
     * Parses one /publicProfiles row for All-Time and Badges tabs. Applies the strict V2 whale
     * suppression so unmigrated legacy (old) balances never leak, while still counting them.
     */
    private double readNum(Object raw) {
        if (raw instanceof Number) return ((Number) raw).doubleValue();
        if (raw != null) {
            try { return Double.parseDouble(raw.toString()); } catch (Exception ignored) {}
        }
        return 0.0;
    }

    private static long readLongSafe(DataSnapshot snapshot, String key) {
        if (snapshot == null) return 0L;
        Object raw = snapshot.child(key).getValue();
        if (raw instanceof Number) return ((Number) raw).longValue();
        if (raw != null) {
            try { return Long.parseLong(raw.toString()); } catch (Exception ignored) {}
        }
        return 0L;
    }

    static boolean hasAnyLastActive(DataSnapshot dataSnapshot) {
        if (dataSnapshot == null) return false;
        for (DataSnapshot child : dataSnapshot.getChildren()) {
            if (readLongSafe(child, "lastActive") > 0L || readLongSafe(child, "lastActiveAt") > 0L) {
                return true;
            }
        }
        return false;
    }

    /**
     * Null-safe 7-day activity filter for publicProfiles snapshots.
     * Excludes users whose lastActive timestamp is missing or older than 7 days,
     * with a safe migration allowance if the current user's session is actively running.
     */
    static boolean isActiveLast7Days(DataSnapshot snapshot, String currentUid, long nowMs) {
        if (snapshot == null) return false;
        long lastActive = readLongSafe(snapshot, "lastActive");
        if (lastActive <= 0L) lastActive = readLongSafe(snapshot, "lastActiveAt");

        if (lastActive <= 0L) {
            // Safe fallback if a currently active session hasn't migrated lastActive yet.
            long sessionEndAt = readLongSafe(snapshot, "sessionEndAt");
            if (sessionEndAt > nowMs) return true;

            String uid = snapshot.getKey();
            if (uid != null && uid.equals(currentUid)) {
                try {
                    UserRepository repo = UserRepository.getInstance();
                    UserRepository.UserProfile me = repo.getCurrentUser();
                    if (me != null && (me.isSessionActive || me.sessionEndAt > nowMs)) {
                        repo.setLastActiveAt(nowMs);
                        return true;
                    }
                } catch (Exception ignored) {}
            }
            return false;
        }
        return (nowMs - lastActive) <= SEVEN_DAYS_MS;
    }

    static boolean hasAnyLastActive(List<PublicProfilesSource.Row> rows) {
        if (rows == null) return false;
        for (PublicProfilesSource.Row r : rows) {
            if (r.lng("lastActive") > 0L || r.lng("lastActiveAt") > 0L) return true;
        }
        return false;
    }

    /** Same 7-day rule as {@link #isActiveLast7Days(DataSnapshot, String, long)}, for source-neutral rows. */
    static boolean isActiveLast7Days(PublicProfilesSource.Row row, String currentUid, long nowMs) {
        if (row == null) return false;
        long lastActive = row.lng("lastActive");
        if (lastActive <= 0L) lastActive = row.lng("lastActiveAt");
        if (lastActive <= 0L) {
            if (row.lng("sessionEndAt") > nowMs) return true;
            if (row.uid.equals(currentUid)) {
                try {
                    UserRepository repo = UserRepository.getInstance();
                    UserRepository.UserProfile me = repo.getCurrentUser();
                    if (me != null && (me.isSessionActive || me.sessionEndAt > nowMs)) {
                        repo.setLastActiveAt(nowMs);
                        return true;
                    }
                } catch (Exception ignored) {}
            }
            return false;
        }
        return (nowMs - lastActive) <= SEVEN_DAYS_MS;
    }

    /** Parses one /publicProfiles row with full uncapped balance (no 100:1 division, no 5k cap). */
    private LeaderBoardModel parseAllTimeRow(String uid, PublicProfilesSource.Row snapshot) {
        String username = snapshot.str("username");
        String profilePic = snapshot.str("profilePicUrl");

        double season = snapshot.num("seasonCoins");
        if (season <= 0) season = snapshot.num("seasonLyx");

        double total = snapshot.num("totalcoins");
        if (total <= 0) total = snapshot.num("totalCoins");

        Boolean isOgFounder = snapshot.bool("isOgFounder");
        Boolean isOgLegend = snapshot.bool("isOgLegend");
        double legacySnapshot = snapshot.num("legacyCoinsSnapshot");
        boolean isOg = Boolean.TRUE.equals(isOgFounder) || Boolean.TRUE.equals(isOgLegend) || legacySnapshot > 0;

        double coins = Math.max(total, legacySnapshot + season);

        if (uid.equals(currentUid)) {
            try {
                MiningSyncManager sm = MiningSyncManager.getInstance(LeaderBoardActivity.this);
                if (sm != null) {
                    double cached = sm.getCachedTotalCoins();
                    if (cached > coins) coins = cached;
                }
            } catch (Exception ignored) {}
        }

        if (username == null || username.isEmpty()) username = "";
        double finalCoins = Math.round(coins * 100.0) / 100.0;
        return new LeaderBoardModel(uid, username, profilePic, finalCoins, isOg, 0, false, legacySnapshot);
    }

    private LeaderBoardModel parseSeason1Row(String uid, PublicProfilesSource.Row snapshot) {
        String username = snapshot.str("username");
        String profilePic = snapshot.str("profilePicUrl");
        double season = snapshot.num("seasonCoins");
        if (season <= 0) season = snapshot.num("seasonLyx");
        double total = snapshot.num("totalcoins");
        if (total <= 0) total = snapshot.num("totalCoins");
        double legacy = snapshot.num("legacyCoinsSnapshot");

        double s1 = legacy > 0 ? legacy : (total > 50000.0 ? Math.max(0.0, total - season) : 0.0);
        Boolean isOgFounder = snapshot.bool("isOgFounder");
        Boolean isOgLegend = snapshot.bool("isOgLegend");
        boolean isOg = Boolean.TRUE.equals(isOgFounder) || Boolean.TRUE.equals(isOgLegend) || s1 > 0;
        if (username == null || username.isEmpty()) username = "";
        double finalCoins = Math.round(s1 * 100.0) / 100.0;
        return new LeaderBoardModel(uid, username, profilePic, finalCoins, isOg, 0, false, finalCoins);
    }

    private LeaderBoardModel parseSeasonRow(String uid, PublicProfilesSource.Row snapshot) {
        String username = snapshot.str("username");
        String profilePic = snapshot.str("profilePicUrl");
        double season = snapshot.num("seasonCoins");
        if (season <= 0) season = snapshot.num("seasonLyx");
        Boolean isOgFounder = snapshot.bool("isOgFounder");
        Boolean isOgLegend = snapshot.bool("isOgLegend");
        double legacySnapshot = snapshot.num("legacyCoinsSnapshot");
        boolean isOg = Boolean.TRUE.equals(isOgFounder) || Boolean.TRUE.equals(isOgLegend) || legacySnapshot > 0;
        if (username == null || username.isEmpty()) username = "";
        double finalCoins = Math.round(season * 100.0) / 100.0;
        return new LeaderBoardModel(uid, username, profilePic, finalCoins, isOg, 0, true, legacySnapshot);
    }

    private void loadSeason1Leaderboard(boolean forceRefresh) {
        if (!forceRefresh && isCacheValid(TAB_SEASON_1) && !items.isEmpty()) {
            swipeRefreshLayout.setRefreshing(false);
            progressBar.setVisibility(View.GONE);
            recyclerView1.setVisibility(View.VISIBLE);
            return;
        }
        if (!swipeRefreshLayout.isRefreshing() && items.isEmpty()) {
            progressBar.setVisibility(View.VISIBLE);
        }
        PublicProfilesSource.top("totalcoins", 50, new PublicProfilesSource.Callback() {
            @Override
            public void onRows(@NonNull List<PublicProfilesSource.Row> rows, @NonNull String source) {
                if (isFinishing() || isDestroyed()) return;
                leaderboardExecutor.execute(() -> {
                    try {
                        List<LeaderBoardModel> newItems = new ArrayList<>();
                        Set<String> seenUids = new HashSet<>();
                        for (PublicProfilesSource.Row snapshot : rows) {
                            String uid = snapshot.uid;
                            if (uid == null || seenUids.contains(uid)) continue;
                            seenUids.add(uid);
                            LeaderBoardModel m = parseSeason1Row(uid, snapshot);
                            if (m.getCoins() <= 0) continue;
                            m.setBadgeTitle("Season 1");
                            newItems.add(m);
                        }
                        Collections.sort(newItems, (a, b) -> Double.compare(b.getCoins(), a.getCoins()));
                        if (newItems.size() > 20) newItems.subList(20, newItems.size()).clear();

                        runOnUiThread(() -> {
                            if (isFinishing() || isDestroyed() || currentTab != TAB_SEASON_1) return;
                            adapter.updateItems(newItems);
                            updatePodium(items, false);
                            updateCurrentUserRankAndNeighborhood();
                            if (txtListHeading != null) txtListHeading.setText("Top 20 Season 1");
                            if (txtListSubheading != null) txtListSubheading.setText("Completed Season 1 Balances");
                            if (layoutEmptyState != null) layoutEmptyState.setVisibility(items.isEmpty() ? View.VISIBLE : View.GONE);
                            if (recyclerView1 != null) recyclerView1.setVisibility(items.isEmpty() ? View.GONE : View.VISIBLE);
                            saveCacheData(TAB_SEASON_1);
                            progressBar.setVisibility(View.GONE);
                            swipeRefreshLayout.setRefreshing(false);
                        });
                    } catch (Exception e) {
                        Log.e(TAG, "Error loading Season 1 leaderboard", e);
                        onLoadError();
                    }
                });
            }

            @Override
            public void onError(@NonNull String message) {
                onLoadError();
            }
        });
    }

    private void loadSeason2Leaderboard(boolean forceRefresh) {
        if (!forceRefresh && isCacheValid(TAB_SEASON_2) && !items.isEmpty()) {
            swipeRefreshLayout.setRefreshing(false);
            progressBar.setVisibility(View.GONE);
            recyclerView1.setVisibility(View.VISIBLE);
            return;
        }
        if (!swipeRefreshLayout.isRefreshing() && items.isEmpty()) {
            progressBar.setVisibility(View.VISIBLE);
        }
        PublicProfilesSource.top("seasonCoins", ACTIVE_FETCH_BUFFER, new PublicProfilesSource.Callback() {
            @Override
            public void onRows(@NonNull List<PublicProfilesSource.Row> rows, @NonNull String source) {
                if (isFinishing() || isDestroyed()) return;
                leaderboardExecutor.execute(() -> {
                    try {
                        long nowMs = System.currentTimeMillis();
                        boolean enforce7DayFilter = hasAnyLastActive(rows);
                        List<LeaderBoardModel> newItems = new ArrayList<>();
                        Set<String> seenUids = new HashSet<>();
                        for (PublicProfilesSource.Row snapshot : rows) {
                            String uid = snapshot.uid;
                            if (uid == null || seenUids.contains(uid)) continue;
                            seenUids.add(uid);
                            if (enforce7DayFilter && !isActiveLast7Days(snapshot, currentUid, nowMs)) continue;
                            LeaderBoardModel m = parseSeasonRow(uid, snapshot);
                            if (m.getCoins() <= 0) continue;
                            m.setBadgeTitle("Season 2");
                            newItems.add(m);
                        }
                        Collections.sort(newItems, (a, b) -> Double.compare(b.getCoins(), a.getCoins()));
                        if (newItems.size() > 20) newItems.subList(20, newItems.size()).clear();

                        runOnUiThread(() -> {
                            if (isFinishing() || isDestroyed() || currentTab != TAB_SEASON_2) return;
                            adapter.updateItems(newItems);
                            updatePodium(items, false);
                            updateCurrentUserRankAndNeighborhood();
                            if (txtListHeading != null) txtListHeading.setText("Top 20 Season 2");
                            if (txtListSubheading != null) txtListSubheading.setText(SUBTITLE_ACTIVE_7D);
                            if (layoutEmptyState != null) layoutEmptyState.setVisibility(items.isEmpty() ? View.VISIBLE : View.GONE);
                            if (recyclerView1 != null) recyclerView1.setVisibility(items.isEmpty() ? View.GONE : View.VISIBLE);
                            saveCacheData(TAB_SEASON_2);
                            progressBar.setVisibility(View.GONE);
                            swipeRefreshLayout.setRefreshing(false);
                        });
                    } catch (Exception e) {
                        Log.e(TAG, "Error loading Season 2 leaderboard", e);
                        onLoadError();
                    }
                });
            }

            @Override
            public void onError(@NonNull String message) {
                onLoadError();
            }
        });
    }

    /**
     * TAB 2: Global All-Time Leaderboard (/users ordered by totalcoins, limitToLast(50))
     * Strictly applies Whale Suppression and OG Flagging to never show 632k unmigrated balance.
     */
    private void loadGlobalLeaderboard(boolean forceRefresh) {
        if (!forceRefresh && isCacheValid(TAB_GLOBAL) && !items.isEmpty()) {
            swipeRefreshLayout.setRefreshing(false);
            progressBar.setVisibility(View.GONE);
            recyclerView1.setVisibility(View.VISIBLE);
            return;
        }

        if (!swipeRefreshLayout.isRefreshing() && items.isEmpty()) {
            progressBar.setVisibility(View.VISIBLE);
        }

        // Query top 50 by totalcoins so OG legends like TheBoss appear in All-Time,
        // ranked by converted V2 starter (<= 5,000) + real seasonCoins (no 5k ties), then trimmed to Top 20.
        PublicProfilesSource.top("totalcoins", 50, new PublicProfilesSource.Callback() {
            @Override
            public void onRows(@NonNull List<PublicProfilesSource.Row> rows, @NonNull String source) {
                if (isFinishing() || isDestroyed()) return;

                leaderboardExecutor.execute(() -> {
                try {
                    List<LeaderBoardModel> newItems = new ArrayList<>();
                    Set<String> seenUids = new HashSet<>();

                    for (PublicProfilesSource.Row snapshot : rows) {
                        String uid = snapshot.uid;
                        if (uid == null || seenUids.contains(uid)) continue;
                        seenUids.add(uid);

                        newItems.add(parseAllTimeRow(uid, snapshot));
                    }

                    // Sort by coins descending (highest coins at top)
                    Collections.sort(newItems, (a, b) -> Double.compare(b.getCoins(), a.getCoins()));
                    if (newItems.size() > 20) {
                        newItems.subList(20, newItems.size()).clear();
                    }

                    Log.d(TAG, "GLOBAL loaded=" + newItems.size() + " top="
                            + (newItems.isEmpty() ? "none" : newItems.get(0).getUsername() + "=" + newItems.get(0).getCoins()));

                    runOnUiThread(() -> {
                        if (isFinishing() || isDestroyed()) return;
                        if (currentTab != TAB_GLOBAL) return; // user switched tabs meanwhile
                        // adapter shares the `items` list and replaces its contents itself;
                        // mutating it here first made the DiffUtil see no change, so the
                        // RecyclerView was never notified (stale rows / IndexOutOfBounds).
                        adapter.updateItems(newItems);
                        updatePodium(items, false);
                        updateCurrentUserRankAndNeighborhood();

                        if (txtListHeading != null) txtListHeading.setText("Top 20 All-Time");
                        if (txtListSubheading != null) txtListSubheading.setText("Ranked by Total Balance");

                        if (items.isEmpty()) {
                            if (layoutEmptyState != null) layoutEmptyState.setVisibility(View.VISIBLE);
                            if (recyclerView1 != null) recyclerView1.setVisibility(View.GONE);
                        } else {
                            if (layoutEmptyState != null) layoutEmptyState.setVisibility(View.GONE);
                            if (recyclerView1 != null) recyclerView1.setVisibility(View.VISIBLE);
                        }

                        saveCacheData(TAB_GLOBAL);

                        progressBar.setVisibility(View.GONE);
                        swipeRefreshLayout.setRefreshing(false);
                    });

                } catch (Exception e) {
                    Log.e(TAG, "Error processing global leaderboard", e);
                    onLoadError();
                }
                });
            }

            @Override
            public void onError(@NonNull String message) {
                Log.e(TAG, "Global leaderboard error: " + message);
                onLoadError();
            }
        });
    }

    private void onLoadError() {
        runOnUiThread(() -> {
            if (isFinishing() || isDestroyed()) return;
            progressBar.setVisibility(View.GONE);
            swipeRefreshLayout.setRefreshing(false);
            if (items.isEmpty()) {
                if (layoutEmptyState != null) layoutEmptyState.setVisibility(View.VISIBLE);
                if (recyclerView1 != null) recyclerView1.setVisibility(View.GONE);
                View podiumCard = findViewById(R.id.podiumCard);
                if (podiumCard != null) podiumCard.setVisibility(View.GONE);
            }
            Log.w(TAG, "Leaderboard loaded with fallback/cached data.");
        });
    }

    private boolean isCacheValid(int tab) {
        SharedPreferences prefs = getSharedPreferences(CACHE_PREFS, Context.MODE_PRIVATE);
        long cacheTime = prefs.getLong(CACHE_TIME_KEY + "_" + tab, 0);
        return (System.currentTimeMillis() - cacheTime) < CACHE_VALIDITY_MS;
    }

    private boolean loadCachedData(int tab) {
        try {
            SharedPreferences prefs = getSharedPreferences(CACHE_PREFS, Context.MODE_PRIVATE);
            String cacheKey = CACHE_KEY_PREFIX + tab + CACHE_KEY_VERSION;
            String cachedData = prefs.getString(cacheKey, null);

            if (cachedData != null && !cachedData.isEmpty()) {
                JSONArray jsonArray = new JSONArray(cachedData);
                List<LeaderBoardModel> cached = new ArrayList<>();

                for (int i = 0; i < jsonArray.length() && i < 20; i++) {
                    JSONObject obj = jsonArray.getJSONObject(i);
                    double c = obj.getDouble("coins");
                    LeaderBoardModel cm = new LeaderBoardModel(
                            obj.getString("uid"),
                            obj.getString("username"),
                            obj.optString("profilePic", null),
                            c,
                            obj.optBoolean("isOg", false),
                            obj.optInt("seasonTickets", 0),
                            tab == TAB_SEASON_2,
                            obj.optDouble("legacyCoinsSnapshot", 0.0)
                    );
                    if (tab == TAB_BADGES) cm.setBadgeTitle(BadgeTiers.titleFor(c));
                    else if (tab == TAB_SEASON_1) cm.setBadgeTitle("Season 1");
                    else if (tab == TAB_SEASON_2) cm.setBadgeTitle("Season 2");
                    cached.add(cm);
                }

                if (!cached.isEmpty()) {
                    adapter.updateItems(cached);
                    updatePodium(items, false);
                    // Cached tabs skipped this, leaving "Your rank" at the layout's "--".
                    updateCurrentUserRankAndNeighborhood();
                    recyclerView1.setVisibility(View.VISIBLE);
                    return true;
                }
            }
        } catch (Exception e) {
            Log.e(TAG, "Error loading cached data", e);
        }
        return false;
    }

    private void saveCacheData(int tab) {
        try {
            JSONArray jsonArray = new JSONArray();
            for (LeaderBoardModel item : items) {
                JSONObject obj = new JSONObject();
                obj.put("uid", item.getUid());
                obj.put("username", item.getUsername());
                obj.put("profilePic", item.getImage());
                obj.put("coins", item.getCoins());
                obj.put("isOg", item.isOg());
                obj.put("seasonTickets", item.getSeasonTickets());
                obj.put("legacyCoinsSnapshot", item.getLegacyCoinsSnapshot());
                jsonArray.put(obj);
            }

            SharedPreferences prefs = getSharedPreferences(CACHE_PREFS, Context.MODE_PRIVATE);
            String cacheKey = CACHE_KEY_PREFIX + tab + CACHE_KEY_VERSION;
            prefs.edit()
                    .putString(cacheKey, jsonArray.toString())
                    .putLong(CACHE_TIME_KEY + "_" + tab, System.currentTimeMillis())
                    .apply();
        } catch (Exception e) {
            Log.e(TAG, "Error saving cache", e);
        }
    }

    private void updatePodium(List<LeaderBoardModel> list, boolean isSeason) {
        View podiumCard = findViewById(R.id.podiumCard);
        if (list == null || list.size() < 3) {
            if (podiumCard != null) podiumCard.setVisibility(View.GONE);
            return;
        }
        if (podiumCard != null) podiumCard.setVisibility(View.VISIBLE);

        bindPodiumSlot(list.get(0), R.id.podiumRank1Username, R.id.podiumRank1Coins, R.id.podiumRank1Pic, R.id.podiumRank1Identicon, isSeason);
        bindPodiumSlot(list.get(1), R.id.podiumRank2Username, R.id.podiumRank2Coins, R.id.podiumRank2Pic, R.id.podiumRank2Identicon, isSeason);
        bindPodiumSlot(list.get(2), R.id.podiumRank3Username, R.id.podiumRank3Coins, R.id.podiumRank3Pic, R.id.podiumRank3Identicon, isSeason);
    }

    private void bindPodiumSlot(LeaderBoardModel model, int userRes, int coinsRes, int picRes, int identiconRes, boolean isSeason) {
        TextView uTv = findViewById(userRes);
        TextView cTv = findViewById(coinsRes);
        ImageView pic = findViewById(picRes);
        ClassicIdenticonView identicon = findViewById(identiconRes);

        if (uTv != null) {
            String uname = model.getUsername();
            uTv.setText(model.isOg() ? uname + "  [OG]" : uname);
        }
        if (cTv != null) {
            String suffix = isSeason ? " LYX (Season)" : " LYX";
            cTv.setText(LeaderBoardAdapter.formatNumber(model.getCoins()) + suffix);
        }
        if (pic != null && identicon != null) {
            if (model.getImage() != null && !model.getImage().isEmpty() && !isDestroyed() && !isFinishing()) {
                RequestOptions options = new RequestOptions()
                        .diskCacheStrategy(DiskCacheStrategy.ALL)
                        .override(160, 160)
                        .circleCrop()
                        .format(DecodeFormat.PREFER_RGB_565);
                Glide.with(this).load(model.getImage()).apply(options).into(pic);
                pic.setVisibility(View.VISIBLE);
                identicon.setVisibility(View.GONE);
            } else {
                identicon.setHash(model.getUsername() != null ? model.getUsername().hashCode() : 0);
                identicon.setVisibility(View.VISIBLE);
                pic.setVisibility(View.GONE);
            }
        }
    }

    private void updateCurrentUserSeasonRank(String seasonId) {
        int currentUserPosition = -1;
        for (int i = 0; i < items.size(); i++) {
            if (items.get(i).getUid().equals(currentUid)) {
                currentUserPosition = i;
                break;
            }
        }

        View rankCard = findViewById(R.id.current_user_rank);
        if (rankCard == null) return;
        rankCard.setVisibility(View.VISIBLE);

        if (currentUserPosition != -1) {
            LeaderBoardModel currentUser = items.get(currentUserPosition);
            if (rankText != null) rankText.setText(String.valueOf(currentUserPosition + 1));
            if (coinsText != null) coinsText.setText(LeaderBoardAdapter.formatNumber(currentUser.getCoins()));
        } else {
            if (rankText != null) rankText.setText("20+");
            // Fetch user's actual season points from active season
            DatabaseReference userEntry = FirebaseDatabase.getInstance()
                    .getReference("seasons").child(seasonId).child("entries").child(currentUid);
            userEntry.addListenerForSingleValueEvent(new ValueEventListener() {
                @Override
                public void onDataChange(DataSnapshot snapshot) {
                    if (isFinishing() || isDestroyed()) return;
                    double pts = 0.0;
                    if (snapshot.exists()) {
                        Object raw = snapshot.child("seasonPoints").getValue();
                        if (raw instanceof Number) pts = ((Number) raw).doubleValue();
                    }
                    if (coinsText != null) coinsText.setText(LeaderBoardAdapter.formatNumber(pts));
                }

                @Override
                public void onCancelled(DatabaseError error) {}
            });
        }
    }

    private void updateCurrentUserRankAndNeighborhood() {
        int currentUserPosition = -1;
        for (int i = 0; i < items.size(); i++) {
            if (items.get(i).getUid().equals(currentUid)) {
                currentUserPosition = i;
                break;
            }
        }

        View rankCard = findViewById(R.id.current_user_rank);
        if (rankCard == null) return;
        rankCard.setVisibility(View.VISIBLE);

        double userCoins = 0.0;
        if (currentUserPosition != -1) {
            LeaderBoardModel currentUser = items.get(currentUserPosition);
            userCoins = currentUser.getCoins();
            if (rankText != null) rankText.setText(String.valueOf(currentUserPosition + 1));
            if (coinsText != null) coinsText.setText(LeaderBoardAdapter.formatNumber(userCoins));
        } else {
            if (rankText != null) rankText.setText("20+");
            try {
                UserRepository.UserProfile me = UserRepository.getInstance().getCurrentUser();
                double myCoins = 0.0;
                if (me != null) {
                    if (currentTab == TAB_SEASON_1) {
                        myCoins = me.legacyTotalCoins;
                    } else if (currentTab == TAB_SEASON_2) {
                        myCoins = UserRepository.getInstance().getLiveSeasonCoins(this);
                    } else {
                        myCoins = UserRepository.getInstance().getLiveLifetimeBalance(this);
                    }
                }
                if (myCoins <= 0 && currentTab != TAB_SEASON_1 && currentTab != TAB_SEASON_2) {
                    try {
                        MiningSyncManager sm = MiningSyncManager.getInstance(this);
                        if (sm != null) myCoins = sm.getCachedTotalCoins();
                    } catch (Exception ignored) {}
                }
                userCoins = myCoins;
                if (coinsText != null) coinsText.setText(LeaderBoardAdapter.formatNumber(userCoins));
            } catch (Exception e) {
                if (coinsText != null) coinsText.setText("0.0");
            }
        }

        // 1. Next Attainable Target Callout
        if (txtNextRankTarget != null) {
            if (currentUserPosition == 0) {
                txtNextRankTarget.setText("Rank #1 Leader • Defending the top spot");
            } else if (currentUserPosition > 0) {
                LeaderBoardModel target = items.get(currentUserPosition - 1);
                double gap = Math.max(0.1, target.getCoins() - userCoins);
                String targetName = target.getUsername() != null && !target.getUsername().isEmpty() ? "@" + target.getUsername() : "Miner";
                txtNextRankTarget.setText(String.format(java.util.Locale.US, "Next Target (#%d %s): +%,.2f LYX to rank up",
                        currentUserPosition, targetName, gap));
            } else if (!items.isEmpty()) {
                LeaderBoardModel gateway = items.get(items.size() - 1);
                double gap = Math.max(0.1, gateway.getCoins() - userCoins);
                String gatewayName = gateway.getUsername() != null && !gateway.getUsername().isEmpty() ? "@" + gateway.getUsername() : "Miner";
                txtNextRankTarget.setText(String.format(java.util.Locale.US, "Top 20 Gateway (#%d %s): +%,.2f LYX to enter leaderboard",
                        items.size(), gatewayName, gap));
            } else {
                txtNextRankTarget.setText("Mine daily sessions to climb the rankings");
            }
        }

        // 2. Contextual Nearby-Rank Neighborhood Window (2 ranks above, YOU, 2 ranks below)
        if (layoutNeighborhoodContainer != null) {
            layoutNeighborhoodContainer.removeAllViews();
            android.view.LayoutInflater inflater = android.view.LayoutInflater.from(this);

            if (currentUserPosition != -1) {
                int start = Math.max(0, currentUserPosition - 2);
                int end = Math.min(items.size() - 1, currentUserPosition + 2);

                for (int i = start; i <= end; i++) {
                    LeaderBoardModel m = items.get(i);
                    View pill = inflater.inflate(R.layout.item_leaderboard_neighborhood_pill, layoutNeighborhoodContainer, false);
                    com.google.android.material.card.MaterialCardView card = pill.findViewById(R.id.cardNeighborhoodPill);
                    TextView pRank = pill.findViewById(R.id.txtPillRank);
                    TextView pUser = pill.findViewById(R.id.txtPillUsername);
                    TextView pCoins = pill.findViewById(R.id.txtPillCoins);
                    TextView pDelta = pill.findViewById(R.id.txtPillDelta);

                    int rankNum = i + 1;
                    if (pRank != null) pRank.setText("#" + rankNum);
                    if (pUser != null) {
                        String name = m.getUsername() != null && !m.getUsername().isEmpty() ? "@" + m.getUsername() : "@miner";
                        pUser.setText(name);
                    }
                    if (pCoins != null) pCoins.setText(LeaderBoardAdapter.formatNumber(m.getCoins()) + " LYX");

                    if (i == currentUserPosition) {
                        if (card != null) {
                            card.setStrokeColor(androidx.core.content.ContextCompat.getColor(this, R.color.colorPrimary));
                            card.setCardBackgroundColor(androidx.core.content.ContextCompat.getColor(this, R.color.surfaceVariant));
                        }
                        if (pDelta != null) {
                            pDelta.setText("(YOU)");
                            pDelta.setTextColor(androidx.core.content.ContextCompat.getColor(this, R.color.colorPrimary));
                        }
                    } else if (i < currentUserPosition) {
                        double delta = m.getCoins() - userCoins;
                        if (pDelta != null) {
                            pDelta.setText(String.format(java.util.Locale.US, "+%,.1f", delta));
                            pDelta.setTextColor(androidx.core.content.ContextCompat.getColor(this, R.color.colorPrimary));
                        }
                    } else {
                        double delta = userCoins - m.getCoins();
                        if (pDelta != null) {
                            pDelta.setText(String.format(java.util.Locale.US, "-%.1f", delta));
                            pDelta.setTextColor(androidx.core.content.ContextCompat.getColor(this, R.color.textSecondary));
                        }
                    }
                    layoutNeighborhoodContainer.addView(pill);
                }
            } else if (!items.isEmpty()) {
                // User is #50+: Show gateway neighborhood (e.g. ranks 48, 49, 50, and YOU #50+)
                int start = Math.max(0, items.size() - 2);
                for (int i = start; i < items.size(); i++) {
                    LeaderBoardModel m = items.get(i);
                    View pill = inflater.inflate(R.layout.item_leaderboard_neighborhood_pill, layoutNeighborhoodContainer, false);
                    TextView pRank = pill.findViewById(R.id.txtPillRank);
                    TextView pUser = pill.findViewById(R.id.txtPillUsername);
                    TextView pCoins = pill.findViewById(R.id.txtPillCoins);
                    TextView pDelta = pill.findViewById(R.id.txtPillDelta);

                    int rankNum = i + 1;
                    if (pRank != null) pRank.setText("#" + rankNum);
                    if (pUser != null) {
                        String name = m.getUsername() != null && !m.getUsername().isEmpty() ? "@" + m.getUsername() : "@miner";
                        pUser.setText(name);
                    }
                    if (pCoins != null) pCoins.setText(LeaderBoardAdapter.formatNumber(m.getCoins()) + " LYX");
                    if (pDelta != null) {
                        double delta = m.getCoins() - userCoins;
                        pDelta.setText(String.format(java.util.Locale.US, "+%,.1f", delta));
                        pDelta.setTextColor(androidx.core.content.ContextCompat.getColor(this, R.color.colorPrimary));
                    }
                    layoutNeighborhoodContainer.addView(pill);
                }

                View myPill = inflater.inflate(R.layout.item_leaderboard_neighborhood_pill, layoutNeighborhoodContainer, false);
                com.google.android.material.card.MaterialCardView card = myPill.findViewById(R.id.cardNeighborhoodPill);
                TextView pRank = myPill.findViewById(R.id.txtPillRank);
                TextView pUser = myPill.findViewById(R.id.txtPillUsername);
                TextView pCoins = myPill.findViewById(R.id.txtPillCoins);
                TextView pDelta = myPill.findViewById(R.id.txtPillDelta);

                if (card != null) {
                    card.setStrokeColor(androidx.core.content.ContextCompat.getColor(this, R.color.colorPrimary));
                    card.setCardBackgroundColor(androidx.core.content.ContextCompat.getColor(this, R.color.surfaceVariant));
                }
                if (pRank != null) pRank.setText("#50+");
                if (pUser != null) pUser.setText("@you");
                if (pCoins != null) pCoins.setText(LeaderBoardAdapter.formatNumber(userCoins) + " LYX");
                if (pDelta != null) {
                    pDelta.setText("(YOU)");
                    pDelta.setTextColor(androidx.core.content.ContextCompat.getColor(this, R.color.colorPrimary));
                }
                layoutNeighborhoodContainer.addView(myPill);
            }
        }
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        detachCurrentListener();
        leaderboardExecutor.shutdownNow();
    }
}
