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

    private SwipeRefreshLayout swipeRefresh;
    private RecyclerView recyclerView;
    private ProgressBar progressBar;
    private TextView emptyState;
    private TextView txtMyRankNumber, txtMyUsername, txtMySeasonCoins;

    private SeasonLeaderboardAdapter adapter;
    private final List<SeasonLeaderboardAdapter.PioneerItem> items = new ArrayList<>();
    private Query currentQuery;
    private ValueEventListener currentListener;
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

        DatabaseReference usersRef = FirebaseDatabase.getInstance().getReference("users");
        // Primary query: seasonLyx
        currentQuery = usersRef.orderByChild("seasonLyx").limitToLast(50);
        currentListener = new ValueEventListener() {
            @Override
            public void onDataChange(@NonNull DataSnapshot snapshot) {
                if (isFinishing() || isDestroyed()) return;

                if (!snapshot.exists() || snapshot.getChildrenCount() == 0) {
                    // Fallback query to seasonCoins if seasonLyx was not yet migrated/populated
                    loadFallbackSeasonCoins();
                    return;
                }

                processSnapshot(snapshot);
            }

            @Override
            public void onCancelled(@NonNull DatabaseError error) {
                Log.w(TAG, "Failed to load seasonLyx leaderboard: " + error.getMessage());
                // Attempt fallback
                loadFallbackSeasonCoins();
            }
        };
        currentQuery.addListenerForSingleValueEvent(currentListener);
    }

    private void loadFallbackSeasonCoins() {
        detachQueryListener();
        DatabaseReference usersRef = FirebaseDatabase.getInstance().getReference("users");
        currentQuery = usersRef.orderByChild("seasonCoins").limitToLast(50);
        currentListener = new ValueEventListener() {
            @Override
            public void onDataChange(@NonNull DataSnapshot snapshot) {
                if (isFinishing() || isDestroyed()) return;
                processSnapshot(snapshot);
            }

            @Override
            public void onCancelled(@NonNull DatabaseError error) {
                Log.e(TAG, "Failed to load fallback season leaderboard: " + error.getMessage());
                runOnUiThread(() -> {
                    progressBar.setVisibility(View.GONE);
                    swipeRefresh.setRefreshing(false);
                    if (items.isEmpty() && emptyState != null) {
                        emptyState.setVisibility(View.VISIBLE);
                    }
                });
            }
        };
        currentQuery.addListenerForSingleValueEvent(currentListener);
    }

    private void processSnapshot(@NonNull DataSnapshot snapshot) {
        List<DataSnapshot> rawList = new ArrayList<>();
        for (DataSnapshot child : snapshot.getChildren()) {
            rawList.add(child);
        }
        // Reverse so highest is #1
        Collections.reverse(rawList);

        List<SeasonLeaderboardAdapter.PioneerItem> newItems = new ArrayList<>();
        Set<String> seenUids = new HashSet<>();
        int rank = 1;
        int myRank = -1;
        double mySeasonLyx = 0.0;

        for (DataSnapshot u : rawList) {
            String uid = u.getKey();
            if (uid == null || seenUids.contains(uid)) continue;
            seenUids.add(uid);

            String username = u.child("username").getValue(String.class);
            if (username == null || username.trim().isEmpty()) {
                username = u.child("displayName").getValue(String.class);
            }
            if (username == null || username.trim().isEmpty()) {
                username = "pioneer";
            }

            Boolean verified = u.child("emailVerified").getValue(Boolean.class);
            double coins = 0.0;
            Object raw = u.child("seasonLyx").getValue();
            if (raw == null) raw = u.child("seasonCoins").getValue();
            if (raw instanceof Number) coins = ((Number) raw).doubleValue();

            if (currentUid != null && currentUid.equals(uid)) {
                myRank = rank;
                mySeasonLyx = coins;
            }

            newItems.add(new SeasonLeaderboardAdapter.PioneerItem(
                    uid,
                    rank,
                    username,
                    coins,
                    Boolean.TRUE.equals(verified)
            ));
            rank++;
        }

        final int finalMyRank = myRank;
        final double finalMyCoins = mySeasonLyx;

        runOnUiThread(() -> {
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
                    txtMyRankNumber.setText("You: #50+");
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
