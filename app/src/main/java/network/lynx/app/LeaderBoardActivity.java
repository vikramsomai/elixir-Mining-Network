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
    private static final String CACHE_KEY_GLOBAL = "leaderboard_data_global_v2";
    private static final String CACHE_KEY_SEASON = "leaderboard_data_season_v2";
    private static final String CACHE_TIME_KEY = "cache_time";
    private static final long CACHE_VALIDITY_MS = 3 * 60 * 1000; // 3 minutes cache

    public static final int TAB_SEASON = 0;
    public static final int TAB_GLOBAL = 1;
    private int currentTab = TAB_SEASON;

    private RecyclerView recyclerView1;
    private LeaderBoardAdapter adapter;
    private List<LeaderBoardModel> items;
    private View back, layoutEmptyState;
    private ProgressBar progressBar;
    private TextView rankText, coinsText;
    private TextView tabMonthlySeason, tabAllTimeGlobal, txtLeaderboardSubtitle;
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

    private static final int PAGE_SIZE = 50;
    private static final int MAX_LIMIT = 5000; // load all users (~5k) in a single read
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

        // Default to All-Time Global Leaderboard so active miners and champions show immediately
        switchTab(TAB_GLOBAL, false);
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
        recyclerView1.setHasFixedSize(true);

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
        if (currentLimit >= MAX_LIMIT) return;
        if (System.currentTimeMillis() - lastLoadMoreAt <= 1500) return;
        lastLoadMoreAt = System.currentTimeMillis();
        currentLimit = Math.min(MAX_LIMIT, currentLimit + PAGE_SIZE);
        if (progressBar != null) progressBar.setVisibility(View.VISIBLE);
        if (currentTab == TAB_SEASON) {
            loadSeasonLeaderboard(true);
        } else {
            loadGlobalLeaderboard(true);
        }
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

        swipeRefreshLayout.setOnRefreshListener(() -> {
            if (currentTab == TAB_SEASON) {
                loadSeasonLeaderboard(true);
            } else {
                loadGlobalLeaderboard(true);
            }
        });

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
            tabMonthlySeason.setOnClickListener(v -> switchTab(TAB_SEASON, false));
        }
        if (tabAllTimeGlobal != null) {
            tabAllTimeGlobal.setOnClickListener(v -> switchTab(TAB_GLOBAL, false));
        }

        enableLeaderboardCache();
    }

    /**
     * Phase 5: keep the server-cached, read-only Top-100 node synced for offline
     * resilience. This is a lightweight reference node — never a balance node.
     */
    private void enableLeaderboardCache() {
        try {
            if (!RemoteConfigManager.getInstance(this).isLeaderboardCacheEnabled()) return;
            com.google.firebase.database.DatabaseReference ref = com.google.firebase.database.FirebaseDatabase
                    .getInstance().getReference("leaderboards").child("current").child("top100");
            ref.keepSynced(true);
        } catch (Exception e) {
            android.util.Log.w(TAG, "keepSynced failed: " + e.getMessage());
        }
    }

    private void switchTab(int tab, boolean forceRefresh) {
        currentTab = tab;
        currentLimit = PAGE_SIZE;
        detachCurrentListener();

        if (tab == TAB_SEASON) {
            if (tabMonthlySeason != null) {
                tabMonthlySeason.setBackgroundResource(R.drawable.bg_tab_segment_active);
                tabMonthlySeason.setTextColor(ContextCompat.getColor(this, R.color.colorPrimary));
            }
            if (tabAllTimeGlobal != null) {
                tabAllTimeGlobal.setBackgroundColor(Color.TRANSPARENT);
                tabAllTimeGlobal.setTextColor(ContextCompat.getColor(this, R.color.textSecondary));
            }
            if (txtLeaderboardSubtitle != null) {
                txtLeaderboardSubtitle.setText("Active Season Leaderboard • Top Miners");
            }
            loadCachedData(TAB_SEASON);
            loadSeasonLeaderboard(forceRefresh);
        } else {
            if (tabAllTimeGlobal != null) {
                tabAllTimeGlobal.setBackgroundResource(R.drawable.bg_tab_segment_active);
                tabAllTimeGlobal.setTextColor(ContextCompat.getColor(this, R.color.colorPrimary));
            }
            if (tabMonthlySeason != null) {
                tabMonthlySeason.setBackgroundColor(Color.TRANSPARENT);
                tabMonthlySeason.setTextColor(ContextCompat.getColor(this, R.color.textSecondary));
            }
            if (txtLeaderboardSubtitle != null) {
                txtLeaderboardSubtitle.setText("All-Time Verified Miners • OG Founders");
            }
            loadCachedData(TAB_GLOBAL);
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
     * TAB 1: Season Leaderboard (Uses MonthlyPoolManager to fetch Top 20 from active season)
     */
    private void loadSeasonLeaderboard(boolean forceRefresh) {
        if (!forceRefresh && isCacheValid(TAB_SEASON) && !items.isEmpty()) {
            swipeRefreshLayout.setRefreshing(false);
            progressBar.setVisibility(View.GONE);
            recyclerView1.setVisibility(View.VISIBLE);
            return;
        }

        if (!swipeRefreshLayout.isRefreshing() && items.isEmpty()) {
            progressBar.setVisibility(View.VISIBLE);
        }

        DatabaseReference usersRef = FirebaseDatabase.getInstance().getReference("users");
        currentQuery = usersRef.orderByChild("seasonCoins").limitToLast(currentLimit);
        currentListener = new ValueEventListener() {
            @Override
            public void onDataChange(DataSnapshot dataSnapshot) {
                if (isFinishing() || isDestroyed()) return;

                leaderboardExecutor.execute(() -> {
                try {
                    List<LeaderBoardModel> newItems = new ArrayList<>();
                    Set<String> seenUids = new HashSet<>();

                    for (DataSnapshot snapshot : dataSnapshot.getChildren()) {
                        String uid = snapshot.getKey();
                        if (uid == null || seenUids.contains(uid)) continue;
                        seenUids.add(uid);

                        String username = snapshot.child("username").getValue(String.class);
                        String profilePic = snapshot.child("profilePicUrl").getValue(String.class);

                        Double coins = null;
                        Object rawCoins = snapshot.child("seasonCoins").getValue();
                        if (rawCoins == null) rawCoins = snapshot.child("totalcoins").getValue();
                        if (rawCoins instanceof Number) {
                            coins = ((Number) rawCoins).doubleValue();
                        } else if (rawCoins != null) {
                            try { coins = Double.parseDouble(rawCoins.toString()); } catch (Exception ignored) {}
                        }

                        if (coins == null || coins <= 0) continue;

                        boolean isOg = Boolean.TRUE.equals(snapshot.child("isOgLegend").getValue(Boolean.class));
                        newItems.add(new LeaderBoardModel(
                                uid,
                                username != null ? username : "Lynx Member",
                                profilePic,
                                coins,
                                isOg,
                                0,
                                false,
                                0.0
                        ));
                    }

                    Collections.sort(newItems, (a, b) -> Double.compare(b.getCoins(), a.getCoins()));

                    Log.d(TAG, "SEASON loaded=" + newItems.size() + " top="
                            + (newItems.isEmpty() ? "none" : newItems.get(0).getUsername() + "=" + newItems.get(0).getCoins()));

                    runOnUiThread(() -> {
                        if (isFinishing() || isDestroyed()) return;
                        items.clear();
                        items.addAll(newItems);
                        adapter.updateItems(newItems);
                        updatePodium(items, true);

                        if (txtListHeading != null) txtListHeading.setText("Network Contenders");
                        if (txtListSubheading != null) txtListSubheading.setText("Ranked by Mined Tokens");

                        if (items.isEmpty()) {
                            if (layoutEmptyState != null) layoutEmptyState.setVisibility(View.VISIBLE);
                            if (recyclerView1 != null) recyclerView1.setVisibility(View.GONE);
                        } else {
                            if (layoutEmptyState != null) layoutEmptyState.setVisibility(View.GONE);
                            if (recyclerView1 != null) recyclerView1.setVisibility(View.VISIBLE);
                        }

                        // Update bottom user rank and contextual neighborhood
                        updateCurrentUserRankAndNeighborhood();

                        saveCacheData(TAB_SEASON);

                        progressBar.setVisibility(View.GONE);
                        swipeRefreshLayout.setRefreshing(false);
                    });
                } catch (Exception e) {
                    Log.e(TAG, "Error loading season leaderboard", e);
                    runOnUiThread(() -> {
                        if (isFinishing() || isDestroyed()) return;
                        progressBar.setVisibility(View.GONE);
                        swipeRefreshLayout.setRefreshing(false);
                    });
                }
                });
            }

            @Override
            public void onCancelled(DatabaseError databaseError) {
                Log.e(TAG, "Season leaderboard cancelled: " + databaseError.getMessage());
                runOnUiThread(() -> {
                    progressBar.setVisibility(View.GONE);
                    swipeRefreshLayout.setRefreshing(false);
                });
            }
        };
        currentQuery.addListenerForSingleValueEvent(currentListener);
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

        DatabaseReference usersRef = FirebaseDatabase.getInstance().getReference("users");
        currentQuery = usersRef.orderByChild("totalcoins").limitToLast(currentLimit);
        currentListener = new ValueEventListener() {
            @Override
            public void onDataChange(DataSnapshot dataSnapshot) {
                if (isFinishing() || isDestroyed()) return;

                leaderboardExecutor.execute(() -> {
                try {
                    List<LeaderBoardModel> newItems = new ArrayList<>();
                    Set<String> seenUids = new HashSet<>();

                    for (DataSnapshot snapshot : dataSnapshot.getChildren()) {
                        String uid = snapshot.getKey();
                        if (uid == null || seenUids.contains(uid)) continue;
                        seenUids.add(uid);

                        String username = snapshot.child("username").getValue(String.class);
                        String profilePic = snapshot.child("profilePicUrl").getValue(String.class);

                        Double coins = null;
                        Object rawCoins = snapshot.child("totalcoins").getValue();
                        if (rawCoins == null) rawCoins = snapshot.child("totalCoins").getValue();
                        if (rawCoins instanceof Number) {
                            coins = ((Number) rawCoins).doubleValue();
                        } else if (rawCoins != null) {
                            try { coins = Double.parseDouble(rawCoins.toString()); } catch (Exception ignored) {}
                        }
                        if (coins == null) coins = 0.0;

                        Boolean v2Migrated = snapshot.child("v2Migrated").getValue(Boolean.class);
                        Boolean isOgFounder = snapshot.child("isOgFounder").getValue(Boolean.class);
                        Object snapObj = snapshot.child("legacyCoinsSnapshot").getValue();
                        double legacySnapshot = snapObj instanceof Number ? ((Number) snapObj).doubleValue() : 0.0;
                        boolean isOg = (isOgFounder != null && isOgFounder) || (legacySnapshot > 0);

                        // STRICT V2 WHALE SUPPRESSION RULES:
                        // Rule 1: If user is not yet migrated and totalcoins > 5000, display converted preview Math.min(5000, Math.floor(coins / 100))
                        if (v2Migrated == null || !v2Migrated) {
                            if (coins > 5000.0) {
                                legacySnapshot = coins;
                                coins = Math.min(5000.0, Math.floor(coins / 100.0));
                                isOg = true;
                            }
                        } else {
                            // Rule 2: Even if v2Migrated == true, cap any raw balance > 5000 to prevent raw 632k leaks
                            if (coins > 5000.0) {
                                if (legacySnapshot <= 0) legacySnapshot = coins;
                                coins = 5000.0;
                                isOg = true;
                            }
                        }

                        // For current logged in user: ensure local unmigrated cache doesn't leak > 5000
                        if (uid.equals(currentUid)) {
                            try {
                                MiningSyncManager sm = MiningSyncManager.getInstance(LeaderBoardActivity.this);
                                if (sm != null) {
                                    double cached = sm.getCachedTotalCoins();
                                    if (cached > 0) {
                                        if (v2Migrated == null || !v2Migrated) {
                                            if (cached > 5000.0) cached = Math.min(5000.0, Math.floor(cached / 100.0));
                                        } else if (cached > 5000.0) {
                                            cached = 5000.0;
                                        }
                                        if (cached > coins) coins = cached;
                                    }
                                }
                            } catch (Exception ignored) {}
                        }

                        if (username == null || username.isEmpty()) username = "";
                        double finalCoins = Math.round(coins * 100.0) / 100.0;
                        newItems.add(new LeaderBoardModel(uid, username, profilePic, finalCoins, isOg, 0, false, legacySnapshot));
                    }

                    // Sort by coins descending (highest coins at top)
                    Collections.sort(newItems, (a, b) -> Double.compare(b.getCoins(), a.getCoins()));

                    Log.d(TAG, "GLOBAL loaded=" + newItems.size() + " top="
                            + (newItems.isEmpty() ? "none" : newItems.get(0).getUsername() + "=" + newItems.get(0).getCoins()));

                    runOnUiThread(() -> {
                        if (isFinishing() || isDestroyed()) return;
                        items.clear();
                        items.addAll(newItems);
                        adapter.updateItems(newItems);
                        updatePodium(items, false);
                        updateCurrentUserRankAndNeighborhood();

                        if (txtListHeading != null) txtListHeading.setText("All Miners");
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
            public void onCancelled(DatabaseError databaseError) {
                Log.e(TAG, "Global leaderboard error: " + databaseError.getMessage());
                onLoadError();
            }
        };

        currentQuery.addListenerForSingleValueEvent(currentListener);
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

    private void loadCachedData(int tab) {
        try {
            SharedPreferences prefs = getSharedPreferences(CACHE_PREFS, Context.MODE_PRIVATE);
            String cacheKey = (tab == TAB_SEASON) ? CACHE_KEY_SEASON : CACHE_KEY_GLOBAL;
            String cachedData = prefs.getString(cacheKey, null);

            if (cachedData != null && !cachedData.isEmpty()) {
                JSONArray jsonArray = new JSONArray(cachedData);
                items.clear();

                for (int i = 0; i < jsonArray.length(); i++) {
                    JSONObject obj = jsonArray.getJSONObject(i);
                    double c = obj.getDouble("coins");
                    // Guard against old cached 632k
                    if (tab == TAB_GLOBAL && c > 5000.0) {
                        c = Math.min(5000.0, Math.floor(c / 100.0));
                    }
                    items.add(new LeaderBoardModel(
                            obj.getString("uid"),
                            obj.getString("username"),
                            obj.optString("profilePic", null),
                            c,
                            obj.optBoolean("isOg", false),
                            obj.optInt("seasonTickets", 0),
                            tab == TAB_SEASON,
                            obj.optDouble("legacyCoinsSnapshot", 0.0)
                    ));
                }

                adapter.updateItems(items);
                updatePodium(items, tab == TAB_SEASON);
                recyclerView1.setVisibility(View.VISIBLE);
            }
        } catch (Exception e) {
            Log.e(TAG, "Error loading cached data", e);
        }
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
            String cacheKey = (tab == TAB_SEASON) ? CACHE_KEY_SEASON : CACHE_KEY_GLOBAL;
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
            if (rankText != null) rankText.setText("50+");
            try {
                double myCoins = 0.0;
                try {
                    MiningSyncManager sm = MiningSyncManager.getInstance(this);
                    if (sm != null) myCoins = sm.getCachedTotalCoins();
                } catch (Exception ignored) {}

                if (myCoins <= 0) {
                    SharedPreferences userPrefs = getSharedPreferences("userData", Context.MODE_PRIVATE);
                    if (userPrefs != null) {
                        myCoins = userPrefs.getFloat("baseTotalCoins", userPrefs.getFloat("totalCoins", 0f));
                    }
                }

                // Strict whale suppression on current user
                SharedPreferences userPrefs = getSharedPreferences("userData", Context.MODE_PRIVATE);
                boolean isMigrated = userPrefs != null && userPrefs.getBoolean(LegacyMigrationManager.PREF_V2_MIGRATED, false);
                if (!isMigrated && myCoins > 5000.0) {
                    myCoins = Math.min(5000.0, Math.floor(myCoins / 100.0));
                } else if (isMigrated && myCoins > 5000.0) {
                    myCoins = 5000.0;
                }

                userCoins = MiningEngine.getEffectiveUserBalance(this, myCoins);
                if (coinsText != null) coinsText.setText(LeaderBoardAdapter.formatNumber(userCoins));
            } catch (Exception e) {
                if (coinsText != null) coinsText.setText("0.0");
            }
        }

        // 1. Next Attainable Target Callout
        if (txtNextRankTarget != null) {
            if (currentUserPosition == 0) {
                txtNextRankTarget.setText("Rank #1 Leader • Defending the top spot!");
            } else if (currentUserPosition > 0) {
                LeaderBoardModel target = items.get(currentUserPosition - 1);
                double gap = Math.max(0.1, target.getCoins() - userCoins);
                String targetName = target.getUsername() != null && !target.getUsername().isEmpty() ? "@" + target.getUsername() : "Miner";
                txtNextRankTarget.setText(String.format(java.util.Locale.US, "Next Target (#%d %s): +%.2f LYX to rank up",
                        currentUserPosition, targetName, gap));
            } else if (!items.isEmpty()) {
                LeaderBoardModel gateway = items.get(items.size() - 1);
                double gap = Math.max(0.1, gateway.getCoins() - userCoins);
                String gatewayName = gateway.getUsername() != null && !gateway.getUsername().isEmpty() ? "@" + gateway.getUsername() : "Miner";
                txtNextRankTarget.setText(String.format(java.util.Locale.US, "Top 50 Gateway (#%d %s): +%.2f LYX to enter leaderboard",
                        items.size(), gatewayName, gap));
            } else {
                txtNextRankTarget.setText("Mine daily sessions to climb the Season rankings");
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
                            pDelta.setText(String.format(java.util.Locale.US, "+%.1f", delta));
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
                        pDelta.setText(String.format(java.util.Locale.US, "+%.1f", delta));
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
