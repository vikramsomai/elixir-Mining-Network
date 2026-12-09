package network.lynx.app;

import android.os.Bundle;
import android.util.Log;
import android.view.View;
import android.widget.ProgressBar;
import android.widget.TextView;

import androidx.activity.EdgeToEdge;
import androidx.annotation.NonNull;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.graphics.Insets;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowInsetsCompat;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;
import androidx.recyclerview.widget.SimpleItemAnimator;
import androidx.swiperefreshlayout.widget.SwipeRefreshLayout;

import com.google.firebase.auth.FirebaseAuth;
import com.google.firebase.auth.FirebaseUser;
import com.google.firebase.database.DataSnapshot;
import com.google.firebase.database.DatabaseError;
import com.google.firebase.database.DatabaseReference;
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
 * SeasonLeaderboardActivity — Dedicated full-screen Season 2 Pioneer Leaderboard.
 *
 * Requirements:
 * 1. Flat, fast-scrolling top-level RecyclerView with zero nested-scroll lag.
 * 2. Top bar with back navigation and title "Season 2 Pioneers".
 * 3. Pinned "Your Rank" summary bar (#rank, @username, Season LYX).
 * 4. Queries Firebase RTDB via .orderByChild("seasonLyx").limitToLast(50) (with seasonCoins fallback)
 *    and reverses list in Java for descending rank order.
 * 5. Clean listener detachment in onDestroy().
 */
public class SeasonLeaderboardActivity extends AppCompatActivity {
    private static final String TAG = "SeasonLeaderboard";
    private static final int ACTIVE_FETCH_BUFFER = 60;
    private static final int MAX_VISIBLE = 20;

    private SwipeRefreshLayout swipeRefresh;
    private RecyclerView recyclerView;
    private ProgressBar progressBar;
    private TextView emptyState;
    private TextView txtMyRankNumber, txtMyUsername, txtMySeasonCoins;

    private SeasonLeaderboardAdapter adapter;
    private final List<SeasonLeaderboardAdapter.PioneerItem> items = new ArrayList<>();
    private Query currentQuery;
    private ValueEventListener currentListener;
    /** Bumped on every load/detach so a late reply from an earlier load is ignored. */
    private int loadGeneration;
    private String currentUid;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        try {
            EdgeToEdge.enable(this);
        } catch (Throwable ignored) {}
        setContentView(R.layout.activity_season_leaderboard);

        setupWindowInsets();

        FirebaseUser user = FirebaseAuth.getInstance().getCurrentUser();
        currentUid = user != null ? user.getUid() : null;

        initViews();
        setupRecyclerView();
        setupListeners();

        loadSeasonLeaderboard(false);
    }

    private void setupWindowInsets() {
        View root = findViewById(R.id.seasonLeaderboardRoot);
        if (root != null) {
            ViewCompat.setOnApplyWindowInsetsListener(root, (v, insets) -> {
                Insets sb = insets.getInsets(WindowInsetsCompat.Type.statusBars());
                Insets nb = insets.getInsets(WindowInsetsCompat.Type.navigationBars());
                v.setPadding(0, sb.top, 0, nb.bottom);
                return insets;
            });
        }
    }

    private void initViews() {
        swipeRefresh = findViewById(R.id.seasonSwipeRefresh);
        recyclerView = findViewById(R.id.recyclerSeasonPioneers);
        progressBar = findViewById(R.id.seasonLoading);
        emptyState = findViewById(R.id.seasonEmptyState);

        txtMyRankNumber = findViewById(R.id.txtMyRankNumber);
        txtMyUsername = findViewById(R.id.txtMyUsername);
        txtMySeasonCoins = findViewById(R.id.txtMySeasonCoins);

        // Prepopulate current user info
        UserRepository.UserProfile me = UserRepository.getInstance().getCurrentUser();
        if (me != null) {
            if (txtMyUsername != null) txtMyUsername.setText("@" + (me.username != null ? me.username : "you"));
            if (txtMySeasonCoins != null) txtMySeasonCoins.setText(String.format(Locale.US, "%.2f LYX", me.seasonCoins));
        }
    }

    private void setupRecyclerView() {
        LinearLayoutManager layoutManager = new LinearLayoutManager(this);
        recyclerView.setLayoutManager(layoutManager);
        recyclerView.setHasFixedSize(true);
        recyclerView.setItemViewCacheSize(25);

        // Disable change animations to ensure maximum scroll smoothness
        RecyclerView.ItemAnimator animator = recyclerView.getItemAnimator();
        if (animator instanceof SimpleItemAnimator) {
            ((SimpleItemAnimator) animator).setSupportsChangeAnimations(false);
        }

        adapter = new SeasonLeaderboardAdapter(this, items, currentUid);
        recyclerView.setAdapter(adapter);
    }

    private void setupListeners() {
        View back = findViewById(R.id.btnSeasonBack);
        if (back != null) {
            back.setOnClickListener(v -> finish());
        }

        swipeRefresh.setOnRefreshListener(() -> loadSeasonLeaderboard(true));
        swipeRefresh.setColorSchemeResources(R.color.colorPrimary);
    }

    private void detachQueryListener() {
        loadGeneration++;
        if (currentQuery != null && currentListener != null) {
            currentQuery.removeEventListener(currentListener);
            currentQuery = null;
            currentListener = null;
        }
    }

    /**
     * Query Firebase RTDB using .orderByChild("seasonLyx").limitToLast(50)
     * Reversing snapshot in Java so #1 (highest seasonLyx) appears first.
     */
    private void loadSeasonLeaderboard(boolean isPullToRefresh) {
        if (!isPullToRefresh && items.isEmpty()) {
            progressBar.setVisibility(View.VISIBLE);
        }
        detachQueryListener();

        // Leaderboards read the public mirror (name, avatar, scores only) - never /users.
        // Query a 60-user buffer by seasonLyx so after 7-day active filtering, a full Top 20 renders.
        final int generation = ++loadGeneration;
        PublicProfilesSource.top("seasonLyx", ACTIVE_FETCH_BUFFER, new PublicProfilesSource.Callback() {
            @Override
            public void onRows(@NonNull List<PublicProfilesSource.Row> snapshot, @NonNull String source) {
                if (generation != loadGeneration || isFinishing() || isDestroyed()) return;

                // orderByChild() still returns users that LACK the child (sorted first, by key),
                // so limitToLast(50) is non-empty whenever /users has any rows even if nobody has
                // seasonLyx - which made the fallback unreachable and listed 50 arbitrary users.
                // seasonLyx is present but 0 for everyone until the LYX season starts, so only
                // a positive value counts; otherwise rank by seasonCoins.
                boolean anySeasonLyx = false;
                for (PublicProfilesSource.Row c : snapshot) {
                    Object v = c.get("seasonLyx");
                    if (v instanceof Number && ((Number) v).doubleValue() > 0) { anySeasonLyx = true; break; }
                }
                if (!anySeasonLyx) {
                    // Fallback query to seasonCoins if seasonLyx was not yet migrated/populated
                    loadFallbackSeasonCoins();
                    return;
                }

                processSnapshot(snapshot, "seasonLyx");
            }

            @Override
            public void onError(@NonNull String message) {
                if (generation != loadGeneration) return;
                Log.w(TAG, "Failed to load seasonLyx leaderboard: " + message);
                // Attempt fallback
                loadFallbackSeasonCoins();
            }
        });
    }

    private void loadFallbackSeasonCoins() {
        detachQueryListener();
        // Leaderboards read the public mirror (name, avatar, scores only) - never /users.
        final int generation = ++loadGeneration;
        PublicProfilesSource.top("seasonCoins", ACTIVE_FETCH_BUFFER, new PublicProfilesSource.Callback() {
            @Override
            public void onRows(@NonNull List<PublicProfilesSource.Row> snapshot, @NonNull String source) {
                if (generation != loadGeneration || isFinishing() || isDestroyed()) return;
                processSnapshot(snapshot, "seasonCoins");
            }

            @Override
            public void onError(@NonNull String message) {
                Log.e(TAG, "Failed to load fallback season leaderboard: " + message);
                if (generation != loadGeneration || isFinishing() || isDestroyed()) return;
                runOnUiThread(() -> {
                    if (isFinishing() || isDestroyed()) return;
                    progressBar.setVisibility(View.GONE);
                    swipeRefresh.setRefreshing(false);
                    if (items.isEmpty() && emptyState != null) {
                        emptyState.setVisibility(View.VISIBLE);
                    }
                });
            }
        });
    }

    /** scoreField: the field the rows were queried by, so every row is scored in the same unit. */
    private void processSnapshot(@NonNull List<PublicProfilesSource.Row> snapshot, @NonNull String scoreField) {
        long nowMs = System.currentTimeMillis();
        boolean enforce7DayFilter = LeaderBoardActivity.hasAnyLastActive(snapshot);
        List<SeasonLeaderboardAdapter.PioneerItem> candidates = new ArrayList<>();
        Set<String> seenUids = new HashSet<>();

        for (PublicProfilesSource.Row u : snapshot) {
            String uid = u.uid;
            if (seenUids.contains(uid)) continue;
            seenUids.add(uid);
            if (enforce7DayFilter && !LeaderBoardActivity.isActiveLast7Days(u, currentUid, nowMs)) continue;

            String username = u.str("username");
            if (username == null || username.trim().isEmpty()) {
                username = u.str("displayName");
            }
            if (username == null || username.trim().isEmpty()) {
                username = "pioneer";
            }

            Boolean verified = u.bool("emailVerified");
            double coins = 0.0;
            Object raw = u.get(scoreField);
            if (raw instanceof Number) {
                coins = ((Number) raw).doubleValue();
            } else if (raw != null) {
                try { coins = Double.parseDouble(raw.toString()); } catch (Exception ignored) {}
            }
            if (coins <= 0) continue;

            candidates.add(new SeasonLeaderboardAdapter.PioneerItem(
                    uid,
                    0,
                    username,
                    coins,
                    Boolean.TRUE.equals(verified)
            ));
        }

        Collections.sort(candidates, (a, b) -> Double.compare(b.seasonLyx, a.seasonLyx));
        int limit = Math.min(MAX_VISIBLE, candidates.size());

        List<SeasonLeaderboardAdapter.PioneerItem> newItems = new ArrayList<>(limit);
        int myRank = -1;
        double mySeasonLyx = 0.0;
        for (int i = 0; i < limit; i++) {
            SeasonLeaderboardAdapter.PioneerItem c = candidates.get(i);
            int rank = i + 1;
            if (currentUid != null && currentUid.equals(c.uid)) {
                myRank = rank;
                mySeasonLyx = c.seasonLyx;
            }
            newItems.add(new SeasonLeaderboardAdapter.PioneerItem(
                    c.uid, rank, c.username, c.seasonLyx, c.isVerified));
        }

        final int finalMyRank = myRank;
        final double finalMyCoins = mySeasonLyx;

        runOnUiThread(() -> {
            if (isFinishing() || isDestroyed()) return;
            progressBar.setVisibility(View.GONE);
            swipeRefresh.setRefreshing(false);

            items.clear();
            items.addAll(newItems);
            adapter.notifyDataSetChanged();

            if (items.isEmpty()) {
                if (emptyState != null) emptyState.setVisibility(View.VISIBLE);
            } else {
                if (emptyState != null) emptyState.setVisibility(View.GONE);
            }

            // Update Pinned Summary Bar
            if (txtMyRankNumber != null) {
                if (finalMyRank > 0) {
                    txtMyRankNumber.setText("You: #" + finalMyRank);
                } else {
                    txtMyRankNumber.setText("You: #20+");
                }
            }
            if (txtMySeasonCoins != null && finalMyCoins > 0) {
                txtMySeasonCoins.setText(String.format(Locale.US, "%.2f LYX", finalMyCoins));
            }
        });
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        detachQueryListener();
    }
}
