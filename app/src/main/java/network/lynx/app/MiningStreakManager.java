package network.lynx.app;

import android.content.Context;
import android.content.SharedPreferences;
import android.util.Log;

import com.google.firebase.auth.FirebaseAuth;
import com.google.firebase.database.DataSnapshot;
import com.google.firebase.database.DatabaseError;
import com.google.firebase.database.DatabaseReference;
import com.google.firebase.database.FirebaseDatabase;
import com.google.firebase.database.MutableData;
import com.google.firebase.database.ServerValue;
import com.google.firebase.database.Transaction;
import com.google.firebase.database.ValueEventListener;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Mirrors DailyStreakManager's authoritative streak count (via setStreak(), the only live write
 * path into this class now) to drive the long-term multiplier/milestone display and payouts.
 * recordMiningSession()/checkAndUpdateStreak()'s own independent day-tracking has no live
 * callers - the claimDailyStreak Cloud Function is the sole authority on streak breaks/resets.
 */
public class MiningStreakManager {
    private static final String TAG = "MiningStreakManager";
    private static MiningStreakManager instance;

    private Context context;
    private SharedPreferences prefs;
    private DatabaseReference userRef;
    private String userId;
    private List<StreakListener> listeners = new ArrayList<>();

    // Streak milestones and their multipliers
    public static class StreakMilestone {
        public int daysRequired;
        public float multiplier;
        public int badge;
        public String title;
        public int bonusTokens;

        public StreakMilestone(int daysRequired, float multiplier, int badge, String title, int bonusTokens) {
            this.daysRequired = daysRequired;
            this.multiplier = multiplier;
            this.badge = badge;
            this.title = title;
            this.bonusTokens = bonusTokens;
        }
    }

    // Daily base rewards for days 1-7 in a repeating streak cycle matching UI strip: 2, 3, 4, 5, 6, 8, 15
    public static final int[] DAILY_STREAK_REWARDS = {2, 3, 4, 5, 6, 8, 15};

    public static int getDailyBonusForStreakDay(int streakDay) {
        if (streakDay <= 0) return DAILY_STREAK_REWARDS[0];
        int dayIndex = ((streakDay - 1) % 7);
        return DAILY_STREAK_REWARDS[dayIndex];
    }

    // Define streak milestones
    public static final StreakMilestone[] MILESTONES = {
            new StreakMilestone(1, 1.0f, R.drawable.ic_streak_seedling, "Seedling", 1),
            new StreakMilestone(3, 1.1f, R.drawable.ic_streak_sprout, "Sprout", 3),
            new StreakMilestone(7, 1.25f, R.drawable.ic_streak_sapling, "Sapling", 20),
            new StreakMilestone(14, 1.4f, R.drawable.ic_streak_tree, "Tree", 35),
            new StreakMilestone(21, 1.5f, R.drawable.ic_streak_mountain, "Mountain", 50),
            new StreakMilestone(30, 1.75f, R.drawable.ic_streak_star, "Star Miner", 100),
            new StreakMilestone(45, 1.9f, R.drawable.ic_streak_super_star, "Super Star", 150),
            new StreakMilestone(60, 2.0f, R.drawable.ic_streak_mining_legend, "Mining Legend", 250),
            new StreakMilestone(90, 2.25f, R.drawable.ic_streak_champion, "Champion", 500),
            new StreakMilestone(180, 2.5f, R.drawable.ic_streak_mining_king, "Mining King", 1000),
            new StreakMilestone(365, 3.0f, R.drawable.ic_streak_diamond_miner, "Diamond Miner", 2500)
    };

    public static class StreakStatus {
        public int currentStreak;
        public int longestStreak;
        public float currentMultiplier;
        public StreakMilestone currentMilestone;
        public StreakMilestone nextMilestone;
        public int daysToNextMilestone;
        public boolean minedToday;
        public String lastMiningDate;

        public StreakStatus(int currentStreak, int longestStreak, float currentMultiplier,
                           StreakMilestone currentMilestone, StreakMilestone nextMilestone,
                           int daysToNextMilestone, boolean minedToday, String lastMiningDate) {
            this.currentStreak = currentStreak;
            this.longestStreak = longestStreak;
            this.currentMultiplier = currentMultiplier;
            this.currentMilestone = currentMilestone;
            this.nextMilestone = nextMilestone;
            this.daysToNextMilestone = daysToNextMilestone;
            this.minedToday = minedToday;
            this.lastMiningDate = lastMiningDate;
        }

        public String getStreakDisplay() {
            return currentStreak + " days";
        }

        public float getProgressToNextMilestone() {
            if (nextMilestone == null || currentMilestone == null) return 1.0f;
            int progressDays = currentStreak - currentMilestone.daysRequired;
            int totalDays = nextMilestone.daysRequired - currentMilestone.daysRequired;
            return Math.min(1.0f, (float) progressDays / totalDays);
        }
    }

    public interface StreakListener {
        void onStreakUpdated(StreakStatus status);
        void onMilestoneReached(StreakMilestone milestone, int bonusTokens);
        void onStreakBroken(int previousStreak);
    }

    private MiningStreakManager(Context context) {
        this.context = context.getApplicationContext();
        initialize();
    }

    public static synchronized MiningStreakManager getInstance(Context context) {
        if (instance == null) {
            instance = new MiningStreakManager(context);
        }
        return instance;
    }

    private void initialize() {
        try {
            FirebaseAuth auth = FirebaseAuth.getInstance();
            if (auth.getCurrentUser() == null) {
                Log.e(TAG, "No user logged in");
                return;
            }
            userId = auth.getCurrentUser().getUid();
            prefs = context.getSharedPreferences("MiningStreak_" + userId, Context.MODE_PRIVATE);
            userRef = FirebaseDatabase.getInstance().getReference("users").child(userId);
        } catch (Exception e) {
            Log.e(TAG, "Error initializing MiningStreakManager", e);
        }
    }

    private String getTodayDate() {
        return new SimpleDateFormat("yyyyMMdd", Locale.getDefault()).format(new Date());
    }

    private String getYesterdayDate() {
        java.util.Calendar cal = java.util.Calendar.getInstance();
        cal.add(java.util.Calendar.DAY_OF_YEAR, -1);
        return new SimpleDateFormat("yyyyMMdd", Locale.getDefault()).format(cal.getTime());
    }

    /**
     * Pure reader of whatever this manager's local mirror currently holds. This used to also
     * independently decide "was a day missed" right here, on every call (this method runs on
     * every Home screen refresh) - a SEPARATE decision from the streak-break logic the server
     * now owns. The claimDailyStreak Cloud Function is the sole authority on streak breaks/
     * resets now; this manager only mirrors the result via setStreak(), so it must not make
     * that call a second time.
     */
    public StreakStatus getStreakStatus() {
        int currentStreak = prefs.getInt("currentStreak", 0);
        int longestStreak = prefs.getInt("longestStreak", 0);
        String lastMiningDate = prefs.getString("lastMiningDate", "");
        boolean minedToday = getTodayDate().equals(lastMiningDate);

        float currentMultiplier = getMultiplierForStreak(currentStreak);
        StreakMilestone currentMilestone = getMilestoneForStreak(currentStreak);
        StreakMilestone nextMilestone = getNextMilestone(currentStreak);
        int daysToNext = nextMilestone != null ? nextMilestone.daysRequired - currentStreak : 0;

        return new StreakStatus(currentStreak, longestStreak, currentMultiplier,
                currentMilestone, nextMilestone, daysToNext, minedToday, lastMiningDate);
    }

    // NOTE: checkAndUpdateStreak() used to run at construction time, independently re-deriving
    // "was a day missed" from its own lastMiningDate - the same double-decision risk as
    // getStreakStatus() used to have, just triggered on init instead of on every UI refresh.
    // Removed for the same reason: the claimDailyStreak Cloud Function is the sole authority
    // on streak breaks/resets now.

    // Call this when user starts mining for the day
    public void recordMiningSession() {
        String today = getTodayDate();
        String lastMiningDate = prefs.getString("lastMiningDate", "");

        // Already mined today
        if (today.equals(lastMiningDate)) {
            Log.d(TAG, "Already recorded mining for today");
            return;
        }

        int currentStreak = prefs.getInt("currentStreak", 0);
        int longestStreak = prefs.getInt("longestStreak", 0);
        String yesterday = getYesterdayDate();

        // Check if continuing streak or starting fresh
        if (lastMiningDate.isEmpty() || lastMiningDate.equals(yesterday)) {
            // Continue streak
            currentStreak++;
        } else {
            // Streak broken, start fresh
            currentStreak = 1;
        }

        // Update longest streak
        if (currentStreak > longestStreak) {
            longestStreak = currentStreak;
        }

        // Check for milestone
        StreakMilestone previousMilestone = getMilestoneForStreak(currentStreak - 1);
        StreakMilestone newMilestone = getMilestoneForStreak(currentStreak);

        // Save to preferences
        prefs.edit()
                .putInt("currentStreak", currentStreak)
                .putInt("longestStreak", longestStreak)
                .putString("lastMiningDate", today)
                .apply();

        // Save to Firebase
        saveToFirebase(currentStreak, longestStreak, today);

        // Check if hit new milestone
        if (newMilestone != null && (previousMilestone == null ||
            newMilestone.daysRequired > previousMilestone.daysRequired)) {
            if (currentStreak == newMilestone.daysRequired) {
                awardMilestoneBonus(newMilestone);
                notifyMilestoneReached(newMilestone);
            }
        }

        // Notify listeners
        notifyStreakUpdated(getStreakStatus());
        Log.d(TAG, "Mining streak: " + currentStreak + " days | Multiplier: " + getMultiplierForStreak(currentStreak) + "x");
    }

    private void saveToFirebase(int currentStreak, int longestStreak, String lastMiningDate) {
        if (userRef == null) return;

        Map<String, Object> streakData = new HashMap<>();
        streakData.put("currentStreak", currentStreak);
        streakData.put("longestStreak", longestStreak);
        streakData.put("lastMiningDate", lastMiningDate);
        streakData.put("multiplier", getMultiplierForStreak(currentStreak));

        StreakMilestone milestone = getMilestoneForStreak(currentStreak);
        if (milestone != null) {
            streakData.put("currentMilestone", milestone.title);
            streakData.put("currentBadge", milestone.badge);
        }

        userRef.child("miningStreak").setValue(streakData);
        userRef.child("streakCount").setValue(currentStreak);
    }

    private void awardMilestoneBonus(StreakMilestone milestone) {
        if (userRef == null || milestone.bonusTokens <= 0) return;

        // currentStreak/lastMiningDate live only in local SharedPreferences, so clearing app
        // data (or reinstalling) resets them to zero and would re-trigger this same milestone
        // on the next mining session. Gate the actual payout on a server-side "already claimed"
        // record so a local-state reset can't re-pay a milestone already credited server-side.
        final DatabaseReference milestoneRef = userRef.child("claimedStreakMilestones")
                .child(String.valueOf(milestone.daysRequired));

        milestoneRef.runTransaction(new Transaction.Handler() {
            @NonNull
            @Override
            public Transaction.Result doTransaction(@NonNull MutableData currentData) {
                if (currentData.getValue() != null) {
                    return Transaction.abort(); // already claimed - don't overwrite, don't pay again
                }
                currentData.setValue(ServerValue.TIMESTAMP);
                return Transaction.success(currentData);
            }

            @Override
            public void onComplete(@Nullable DatabaseError error, boolean committed, @Nullable DataSnapshot snapshot) {
                if (error != null || !committed) {
                    Log.d(TAG, "Milestone " + milestone.daysRequired + " already claimed server-side, skipping bonus.");
                    return;
                }

                // Credit totalcoins, seasonCoins, and bonusEarnings atomically via WalletManager
                try {
                    WalletManager.getInstance(context).addTokens(milestone.bonusTokens, "bonus", milestone.title + " Milestone");
                    Log.d(TAG, "Awarded " + milestone.bonusTokens + " LYX for reaching " + milestone.title + " milestone!");
                } catch (Exception e) {
                    Log.e(TAG, "Error awarding milestone bonus via WalletManager", e);
                }
            }
        });
    }

    public static float getMultiplierForStreak(int streak) {
        float multiplier = 1.0f;
        for (int i = MILESTONES.length - 1; i >= 0; i--) {
            if (streak >= MILESTONES[i].daysRequired) {
                multiplier = MILESTONES[i].multiplier;
                break;
            }
        }
        return multiplier;
    }

    public static StreakMilestone getMilestoneForStreak(int streak) {
        StreakMilestone result = null;
        for (int i = MILESTONES.length - 1; i >= 0; i--) {
            if (streak >= MILESTONES[i].daysRequired) {
                result = MILESTONES[i];
                break;
            }
        }
        return result;
    }

    public static StreakMilestone getNextMilestone(int streak) {
        for (StreakMilestone milestone : MILESTONES) {
            if (streak < milestone.daysRequired) {
                return milestone;
            }
        }
        return null; // Max milestone reached
    }

    public float getCurrentMultiplier() {
        return getStreakStatus().currentMultiplier;
    }

    public int getCurrentStreak() {
        int local = getStreakStatus().currentStreak;
        try {
            UserRepository.UserProfile user = UserRepository.getInstance().getCurrentUser();
            if (user != null && user.streakCount > local) {
                return user.streakCount;
            }
        } catch (Exception ignored) {}
        return local;
    }

    /**
     * Explicitly sets and synchronizes current streak count. This is the only LIVE write path
     * into this manager's streak counter today (recordMiningSession()/checkAndUpdateStreak()'s
     * own independent day-tracking have no callers - the claimDailyStreak Cloud Function is
     * what actually advances the streak now, via this setter). Milestone-bonus awarding used to live
     * exclusively in recordMiningSession(), so with that unreachable, HomeFragment's "N days to
     * <milestone title>" progress UI was promising bonuses (up to 2500 LYX) that could never
     * actually be paid. Checking for crossed milestones here restores that payout on the path
     * that's actually live; awardMilestoneBonus() is independently idempotent (transaction-
     * guarded per milestone), so calling it for a milestone already claimed is a no-op.
     */
    public void setStreak(int streak) {
        int previousStreak = prefs.getInt("currentStreak", 0);
        int longestStreak = Math.max(streak, prefs.getInt("longestStreak", 0));
        String today = getTodayDate();
        prefs.edit()
                .putInt("currentStreak", streak)
                .putInt("longestStreak", longestStreak)
                .putString("lastMiningDate", today)
                .apply();
        saveToFirebase(streak, longestStreak, today);

        if (streak > previousStreak) {
            for (StreakMilestone milestone : MILESTONES) {
                if (milestone.daysRequired > previousStreak && milestone.daysRequired <= streak) {
                    awardMilestoneBonus(milestone);
                    notifyMilestoneReached(milestone);
                }
            }
        }

        notifyStreakUpdated(getStreakStatus());
    }

    // Listeners
    public void addListener(StreakListener listener) {
        if (!listeners.contains(listener)) {
            listeners.add(listener);
        }
    }

    public void removeListener(StreakListener listener) {
        listeners.remove(listener);
    }

    private void notifyStreakUpdated(StreakStatus status) {
        for (StreakListener listener : listeners) {
            try {
                listener.onStreakUpdated(status);
            } catch (Exception e) {
                Log.e(TAG, "Error notifying listener", e);
            }
        }
    }

    private void notifyMilestoneReached(StreakMilestone milestone) {
        for (StreakListener listener : listeners) {
            try {
                listener.onMilestoneReached(milestone, milestone.bonusTokens);
            } catch (Exception e) {
                Log.e(TAG, "Error notifying listener", e);
            }
        }
    }

    private void notifyStreakBroken(int previousStreak) {
        for (StreakListener listener : listeners) {
            try {
                listener.onStreakBroken(previousStreak);
            } catch (Exception e) {
                Log.e(TAG, "Error notifying listener", e);
            }
        }
    }

    // Get streak info for display
    public String getStreakInfoDisplay() {
        StreakStatus status = getStreakStatus();
        StringBuilder info = new StringBuilder();

        info.append(status.getStreakDisplay());
        info.append(" • ").append(String.format(Locale.getDefault(), "%.1fx", status.currentMultiplier));

        if (status.nextMilestone != null) {
            info.append(" • ").append(status.daysToNextMilestone).append(" days to ").append(status.nextMilestone.title);
        }

        return info.toString();
    }

    /**
     * Reset the singleton instance - call this on logout
     */
    public static synchronized void resetInstance() {
        if (instance != null) {
            instance.listeners.clear();
            instance = null;
        }
    }
}

