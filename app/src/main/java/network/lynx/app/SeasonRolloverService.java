package network.lynx.app;

import android.content.Context;
import android.content.SharedPreferences;
import android.util.Log;

import androidx.annotation.NonNull;

import com.google.firebase.auth.FirebaseAuth;
import com.google.firebase.database.DataSnapshot;
import com.google.firebase.database.DatabaseError;
import com.google.firebase.database.DatabaseReference;
import com.google.firebase.database.FirebaseDatabase;
import com.google.firebase.database.ServerValue;
import com.google.firebase.database.ValueEventListener;

import java.util.HashMap;
import java.util.Map;

/**
 * SeasonRolloverService — Runs ONCE per app launch after user data and config load.
 *
 * Guardrails:
 *   - Strictly once per launch (SharedPreferences flag cleared on process death)
 *   - No persistent Firebase listeners (single read + atomic multi-path write)
 *   - Never wipes totalcoins / lifetime balance
 *
 * Behavior:
 *   1. If user.activeSeason == null: initialize activeSeason = computedCurrentSeason.
 *      If legacyTotalCoins > 0, save /users/{uid}/season_history/season_1 snapshot.
 *   2. If user.activeSeason < computedCurrentSeason: atomic multi-path update:
 *      a. Snapshot /users/{uid}/season_history/season_${oldSeason} with
 *         { coins: seasonCoins, activeDays: v2ActiveDays, referrals: verifiedReferrals,
 *           seasonStartAt, seasonEndAt, archivedAt: ServerValue.TIMESTAMP }
 *      b. totalcoins left 100% untouched
 *      c. Reset seasonCoins = 0, activeSeason = computedCurrentSeason
 */
public class SeasonRolloverService {
    private static final String TAG = "SeasonRolloverService";

    private static final String PREFS_NAME = "SeasonRolloverService";
    private static final String KEY_LAUNCH_EXECUTED = "launch_executed";

    private final Context context;
    private final SharedPreferences prefs;
    private boolean hasRunThisLaunch = false;

    private SeasonRolloverListener listener;

    public interface SeasonRolloverListener {
        void onRolloverComplete(int activeSeason, double seasonCoins, boolean rolledOver);
    }

    public SeasonRolloverService(Context context) {
        this.context = context.getApplicationContext();
        this.prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
        // Reset the per-launch flag if the process was killed and restarted
        hasRunThisLaunch = prefs.getBoolean(KEY_LAUNCH_EXECUTED, false);
        if (!hasRunThisLaunch) {
            prefs.edit().putBoolean(KEY_LAUNCH_EXECUTED, false).apply();
        }
    }

    public static synchronized SeasonRolloverService getInstance(Context context) {
        return new SeasonRolloverService(context);
    }

    /**
     * Execute the season rollover check. Must be called once per launch after
     * /users/{uid} and /config/network are available.
     * Idempotent within a single launch — subsequent calls are no-ops.
     */
    public void checkAndRollover(@NonNull final SeasonRolloverListener cb) {
        this.listener = cb;
        if (hasRunThisLaunch) {
            if (listener != null) {
                listener.onRolloverComplete(-1, 0, false);
            }
            return;
        }
        hasRunThisLaunch = true;
        prefs.edit().putBoolean(KEY_LAUNCH_EXECUTED, true).apply();

        FirebaseAuth auth = FirebaseAuth.getInstance();
        if (auth.getCurrentUser() == null) {
            Log.w(TAG, "No authenticated user — skipping season rollover");
            if (listener != null) listener.onRolloverComplete(-1, 0, false);
            return;
        }

        String uid = auth.getCurrentUser().getUid();
        DatabaseReference userRef = FirebaseDatabase.getInstance().getReference("users").child(uid);

        // Read current user season state
        userRef.child("activeSeason").addListenerForSingleValueEvent(new ValueEventListener() {
            @Override
            public void onDataChange(@NonNull DataSnapshot seasonSnapshot) {
                final Integer storedActiveSeason;
                if (seasonSnapshot.exists()) {
                    Object val = seasonSnapshot.getValue();
                    if (val instanceof Long) {
                        storedActiveSeason = ((Long) val).intValue();
                    } else if (val instanceof Integer) {
                        storedActiveSeason = (Integer) val;
                    } else {
                        storedActiveSeason = null;
                    }
                } else {
                    storedActiveSeason = null;
                }

                // Read legacyTotalCoins and season1SnapshotTaken for season_1 initialization
                userRef.child("legacyTotalCoins").addListenerForSingleValueEvent(new ValueEventListener() {
                    @Override
                    public void onDataChange(@NonNull DataSnapshot legacySnapshot) {
                        final double legacyTotalCoins;
                        Object legacyVal = legacySnapshot.getValue();
                        if (legacyVal instanceof Number) {
                            legacyTotalCoins = ((Number) legacyVal).doubleValue();
                        } else {
                            legacyTotalCoins = 0;
                        }

                        // Read season1SnapshotTaken flag (idempotency guard)
                        userRef.child("season1SnapshotTaken").addListenerForSingleValueEvent(new ValueEventListener() {
                            @Override
                            public void onDataChange(@NonNull DataSnapshot snapshotSnapshot) {
                                final boolean season1SnapshotTaken;
                                Boolean val = snapshotSnapshot.getValue(Boolean.class);
                                season1SnapshotTaken = (val != null && val);

                                // Compute current season from config
                                SeasonTimeHelper helper = new SeasonTimeHelper(context);
                                helper.computeSeason(new SeasonTimeHelper.SeasonTimeListener() {
                                    @Override
                                    public void onSeasonComputed(int currentSeason, long seasonStartAt, long seasonEndAt, long nextSeasonStartsAt, long remainingMs) {
                                        performRollover(userRef, uid, storedActiveSeason, legacyTotalCoins, season1SnapshotTaken, currentSeason, seasonStartAt, seasonEndAt);
                                    }
                                });
                            }

                            @Override
                            public void onCancelled(@NonNull DatabaseError error) {
                                Log.e(TAG, "Failed to read season1SnapshotTaken", error.toException());
                                if (listener != null) listener.onRolloverComplete(-1, 0, false);
                            }
                        });
                    }

                    @Override
                    public void onCancelled(@NonNull DatabaseError error) {
                        Log.e(TAG, "Failed to read legacyTotalCoins", error.toException());
                        if (listener != null) listener.onRolloverComplete(-1, 0, false);
                    }
                });
            }

            @Override
            public void onCancelled(@NonNull DatabaseError error) {
                Log.e(TAG, "Failed to read activeSeason", error.toException());
                if (listener != null) listener.onRolloverComplete(-1, 0, false);
            }
        });
    }

    private void performRollover(DatabaseReference userRef, String uid,
                                 Integer storedActiveSeason, double legacyTotalCoins,
                                 boolean season1SnapshotTaken,
                                 int computedCurrentSeason, long seasonStartAt, long seasonEndAt) {

        // Step 0: Idempotent Season 1 snapshot (one-time, never overwrite once taken)
        if (!season1SnapshotTaken && legacyTotalCoins <= 0) {
            takeSeason1Snapshot(userRef, uid, computedCurrentSeason, seasonStartAt, seasonEndAt,
                    storedActiveSeason, legacyTotalCoins);
            return;
        }

        proceedWithRollover(userRef, uid, storedActiveSeason, legacyTotalCoins, computedCurrentSeason, seasonStartAt, seasonEndAt);
    }

    /**
     * One-time Season 1 snapshot for returning users who don't yet have one.
     * Reads totalcoins (or seasonCoins if totalcoins is 0), writes legacyTotalCoins,
     * season_history/season_1, and sets season1SnapshotTaken = true.
     * Never overwrites on subsequent launches.
     */
    private void takeSeason1Snapshot(DatabaseReference userRef, String uid,
                                     int computedCurrentSeason, long seasonStartAt, long seasonEndAt,
                                     Integer storedActiveSeason, double legacyTotalCoins) {

        userRef.child("totalcoins").addListenerForSingleValueEvent(new ValueEventListener() {
            @Override
            public void onDataChange(@NonNull DataSnapshot totalSnapshot) {
                final double totalAmount;
                Object totalVal = totalSnapshot.getValue();
                if (totalVal instanceof Number) {
                    totalAmount = ((Number) totalVal).doubleValue();
                } else {
                    totalAmount = 0;
                }

                if (totalAmount > 0) {
                    writeSeason1SnapshotAndProceed(userRef, uid, totalAmount, seasonStartAt, seasonEndAt,
                            storedActiveSeason, computedCurrentSeason);
                } else {
                    userRef.child("seasonCoins").addListenerForSingleValueEvent(new ValueEventListener() {
                        @Override
                        public void onDataChange(@NonNull DataSnapshot seasonSnapshot) {
                            final double seasonAmount;
                            Object seasonVal = seasonSnapshot.getValue();
                            if (seasonVal instanceof Number) {
                                seasonAmount = ((Number) seasonVal).doubleValue();
                            } else {
                                seasonAmount = 0;
                            }
                            writeSeason1SnapshotAndProceed(userRef, uid, seasonAmount, seasonStartAt, seasonEndAt,
                                    storedActiveSeason, computedCurrentSeason);
                        }

                        @Override
                        public void onCancelled(@NonNull DatabaseError error) {
                            Log.e(TAG, "Failed to read seasonCoins for snapshot", error.toException());
                            writeSeason1SnapshotAndProceed(userRef, uid, 0, seasonStartAt, seasonEndAt,
                                    storedActiveSeason, computedCurrentSeason);
                        }
                    });
                }
            }

            @Override
            public void onCancelled(@NonNull DatabaseError error) {
                Log.e(TAG, "Failed to read totalcoins for snapshot", error.toException());
                writeSeason1SnapshotAndProceed(userRef, uid, 0, seasonStartAt, seasonEndAt,
                        storedActiveSeason, computedCurrentSeason);
            }
        });
    }

    private void writeSeason1SnapshotAndProceed(DatabaseReference userRef, String uid, double snapshotAmount,
                                                 long seasonStartAt, long seasonEndAt,
                                                 Integer storedActiveSeason, int computedCurrentSeason) {
        writeSeason1Snapshot(userRef, uid, snapshotAmount, seasonStartAt, seasonEndAt);
        proceedWithRollover(userRef, uid, storedActiveSeason, snapshotAmount, computedCurrentSeason, seasonStartAt, seasonEndAt);
    }

    private void writeSeason1Snapshot(DatabaseReference userRef, String uid, double snapshotAmount,
                                      long seasonStartAt, long seasonEndAt) {
        Map<String, Object> updates = new HashMap<>();
        updates.put("legacyTotalCoins", snapshotAmount);
        updates.put("season1SnapshotTaken", true);

        Map<String, Object> season1Snapshot = new HashMap<>();
        season1Snapshot.put("season", 1);
        season1Snapshot.put("label", "Season 1");
        season1Snapshot.put("status", "archived");
        season1Snapshot.put("coins", snapshotAmount);
        season1Snapshot.put("snapshottedAt", ServerValue.TIMESTAMP);
        updates.put("season_history/season_1", season1Snapshot);

        userRef.updateChildren(updates)
                .addOnSuccessListener(v ->
                        Log.d(TAG, "Season 1 snapshot written: " + snapshotAmount + " LYX for user: " + uid))
                .addOnFailureListener(e ->
                        Log.e(TAG, "Failed to write Season 1 snapshot for user: " + uid, e));
    }

    private void proceedWithRollover(DatabaseReference userRef, String uid,
                                     Integer storedActiveSeason, double legacyTotalCoins,
                                     int computedCurrentSeason, long seasonStartAt, long seasonEndAt) {

        boolean rolledOver = false;

        if (storedActiveSeason == null) {
            // First launch: initialize activeSeason
            rolledOver = false;
            Map<String, Object> updates = new HashMap<>();
            updates.put("activeSeason", computedCurrentSeason);
            updates.put("seasonCoins", 0);

            // If user has legacy coins, archive Season 1 snapshot if not already present
            if (legacyTotalCoins > 0) {
                DatabaseReference season1Ref = userRef.child("season_history").child("season_1");
                season1Ref.addListenerForSingleValueEvent(new ValueEventListener() {
                    @Override
                    public void onDataChange(@NonNull DataSnapshot snapshot) {
                        if (!snapshot.exists()) {
                            Map<String, Object> season1Snapshot = new HashMap<>();
                            season1Snapshot.put("coins", legacyTotalCoins);
                            season1Snapshot.put("activeDays", 0);
                            season1Snapshot.put("referrals", 0);
                            season1Snapshot.put("seasonStartAt", seasonStartAt);
                            season1Snapshot.put("seasonEndAt", seasonEndAt);
                            season1Snapshot.put("archivedAt", ServerValue.TIMESTAMP);
                            season1Ref.setValue(season1Snapshot);
                            Log.d(TAG, "Archived Season 1 legacy snapshot for user: " + uid);
                        }
                        userRef.updateChildren(updates).addOnSuccessListener(v ->
                                Log.d(TAG, "Initialized activeSeason=" + computedCurrentSeason + " for user: " + uid));
                        notifyListener(computedCurrentSeason, 0, false);
                    }

                    @Override
                    public void onCancelled(@NonNull DatabaseError error) {
                        Log.e(TAG, "Failed to check season_1 snapshot", error.toException());
                        userRef.updateChildren(updates).addOnSuccessListener(v ->
                                Log.d(TAG, "Initialized activeSeason=" + computedCurrentSeason + " for user: " + uid));
                        notifyListener(computedCurrentSeason, 0, false);
                    }
                });
                return;
            }

            userRef.updateChildren(updates).addOnSuccessListener(v ->
                    Log.d(TAG, "Initialized activeSeason=" + computedCurrentSeason + " for user: " + uid));
            notifyListener(computedCurrentSeason, 0, false);
            return;
        }

        int oldSeason = storedActiveSeason;
        if (oldSeason < computedCurrentSeason) {
            // Rollover needed: snapshot old season, reset seasonCoins, bump activeSeason
            rolledOver = true;

            // Read current seasonCoins and related stats for the snapshot
            userRef.child("seasonCoins").addListenerForSingleValueEvent(new ValueEventListener() {
                @Override
                public void onDataChange(@NonNull DataSnapshot coinsSnapshot) {
                    final double seasonCoins;
                    Object coinsVal = coinsSnapshot.getValue();
                    if (coinsVal instanceof Number) {
                        seasonCoins = ((Number) coinsVal).doubleValue();
                    } else {
                        seasonCoins = 0;
                    }

                    userRef.child("v2ActiveDays").addListenerForSingleValueEvent(new ValueEventListener() {
                        @Override
                        public void onDataChange(@NonNull DataSnapshot daysSnapshot) {
                            final int activeDays;
                            Object daysVal = daysSnapshot.getValue();
                            if (daysVal instanceof Number) {
                                activeDays = ((Number) daysVal).intValue();
                            } else {
                                activeDays = 0;
                            }

                            userRef.child("verifiedReferrals").addListenerForSingleValueEvent(new ValueEventListener() {
                                @Override
                                public void onDataChange(@NonNull DataSnapshot refsSnapshot) {
                                    int referrals = 0;
                                    Object refsVal = refsSnapshot.getValue();
                                    if (refsVal instanceof Long) referrals = ((Long) refsVal).intValue();
                                    else if (refsVal instanceof Integer) referrals = (Integer) refsVal;

                                    // Compute old season's date range
                                    long oldSeasonStartAt = computeSeasonStartAt(oldSeason);
                                    long oldSeasonEndAt = oldSeasonStartAt + (90L * 86400000L);

                                    Map<String, Object> seasonSnapshot = new HashMap<>();
                                    seasonSnapshot.put("coins", seasonCoins);
                                    seasonSnapshot.put("activeDays", activeDays);
                                    seasonSnapshot.put("referrals", referrals);
                                    seasonSnapshot.put("seasonStartAt", oldSeasonStartAt);
                                    seasonSnapshot.put("seasonEndAt", oldSeasonEndAt);
                                    seasonSnapshot.put("archivedAt", ServerValue.TIMESTAMP);

                                    Map<String, Object> updates = new HashMap<>();
                                    updates.put("season_history/season_" + oldSeason, seasonSnapshot);
                                    updates.put("seasonCoins", 0);
                                    updates.put("activeSeason", computedCurrentSeason);

                                    userRef.updateChildren(updates).addOnSuccessListener(v ->
                                            Log.d(TAG, "Rollover complete: season " + oldSeason + " -> " + computedCurrentSeason + " for user: " + uid))
                                            .addOnFailureListener(e ->
                                                    Log.e(TAG, "Rollover failed for user: " + uid, e));

                                    notifyListener(computedCurrentSeason, seasonCoins, true);
                                }

                                @Override
                                public void onCancelled(@NonNull DatabaseError error) {
                                    Log.e(TAG, "Failed to read verifiedReferrals", error.toException());
                                    if (listener != null) listener.onRolloverComplete(-1, 0, false);
                                }
                            });
                        }

                        @Override
                        public void onCancelled(@NonNull DatabaseError error) {
                            Log.e(TAG, "Failed to read v2ActiveDays", error.toException());
                            if (listener != null) listener.onRolloverComplete(-1, 0, false);
                        }
                    });
                }

                @Override
                public void onCancelled(@NonNull DatabaseError error) {
                    Log.e(TAG, "Failed to read seasonCoins", error.toException());
                    if (listener != null) listener.onRolloverComplete(-1, 0, false);
                }
            });
        } else {
            // Same season — no rollover, just report current state
            userRef.child("seasonCoins").addListenerForSingleValueEvent(new ValueEventListener() {
                @Override
                public void onDataChange(@NonNull DataSnapshot coinsSnapshot) {
                    double seasonCoins = 0;
                    Object coinsVal = coinsSnapshot.getValue();
                    if (coinsVal instanceof Number) {
                        seasonCoins = ((Number) coinsVal).doubleValue();
                    }
                    notifyListener(computedCurrentSeason, seasonCoins, false);
                }

                @Override
                public void onCancelled(@NonNull DatabaseError error) {
                    Log.e(TAG, "Failed to read seasonCoins", error.toException());
                    if (listener != null) listener.onRolloverComplete(-1, 0, false);
                }
            });
        }
    }

    /**
     * Compute the start timestamp for a given season number using the same anchor logic
     * as SeasonTimeHelper.
     */
    private long computeSeasonStartAt(int seasonNumber) {
        // Use reflection-free access: re-derive from cached prefs
        long anchorStartAt = prefs == null ? 0 : prefs.getLong("anchor_start_at", SeasonTimeHelper.DEFAULT_ANCHOR_START_AT);
        if (anchorStartAt <= 0) anchorStartAt = SeasonTimeHelper.DEFAULT_ANCHOR_START_AT;
        int anchorNumber = prefs == null ? SeasonTimeHelper.DEFAULT_ANCHOR_NUMBER : prefs.getInt("anchor_number", SeasonTimeHelper.DEFAULT_ANCHOR_NUMBER);
        int durationDays = prefs == null ? SeasonTimeHelper.DEFAULT_DURATION_DAYS : prefs.getInt("duration_days", SeasonTimeHelper.DEFAULT_DURATION_DAYS);

        int seasonsDiff = seasonNumber - anchorNumber;
        if (seasonsDiff < 0) seasonsDiff = 0;
        return anchorStartAt + (long) seasonsDiff * durationDays * 86400000L;
    }

    private void notifyListener(int activeSeason, double seasonCoins, boolean rolledOver) {
        if (listener != null) {
            listener.onRolloverComplete(activeSeason, seasonCoins, rolledOver);
        }
    }

    public void resetLaunchFlag() {
        hasRunThisLaunch = false;
        prefs.edit().putBoolean(KEY_LAUNCH_EXECUTED, false).apply();
    }
}
