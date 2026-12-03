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
import com.google.firebase.database.Transaction;
import com.google.firebase.database.ValueEventListener;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

public class AchievementManager {
    private static final String TAG = "AchievementManager";
    private static AchievementManager instance;

    private Context context;
    private SharedPreferences prefs;
    private DatabaseReference userRef;
    private String userId;
    private List<Achievement> unlockedAchievements = new ArrayList<>();
    private List<AchievementListener> listeners = new ArrayList<>();

    public enum AchievementType {
        FIRST_SESSION("first_session", "First Steps", "Complete your first session", "★", 0.0f, 10),
        SESSION_NOVICE("session_novice", "Session Novice", "Earn 100 LYX tokens", "★", 0.02f, 50),
        SESSION_APPRENTICE("session_apprentice", "Session Apprentice", "Earn 500 LYX tokens", "★", 0.05f, 100),
        SESSION_EXPERT("session_expert", "Session Expert", "Earn 2,000 LYX tokens", "★", 0.08f, 250),
        SESSION_MASTER("session_master", "Session Master", "Earn 10,000 LYX tokens", "◆", 0.12f, 500),
        STREAK_STARTER("streak_starter", "Streak Starter", "Maintain a 3-day streak", "★", 0.01f, 20),
        STREAK_KEEPER("streak_keeper", "Streak Keeper", "Maintain a 7-day streak", "★★", 0.03f, 50),
        STREAK_CHAMPION("streak_champion", "Streak Champion", "Maintain a 30-day streak", "★", 0.10f, 250),
        FIRST_REFERRAL("first_referral", "Social Butterfly", "Invite your first friend", "★", 0.02f, 30),
        REFERRAL_STAR("referral_star", "Referral Star", "Invite 5 friends", "★", 0.05f, 100),
        LUCKY_SPINNER("lucky_spinner", "Lucky Spinner", "Complete 10 spins", "★", 0.01f, 25),
        EARLY_BIRD("early_bird", "Early Bird", "Claim reward before 8 AM", "★", 0.02f, 30),
        LOYAL_USER("loyal_user", "Loyal User", "Use the app for 30 days", "★", 0.08f, 200);

        private final String id;
        private final String title;
        private final String description;
        private final String icon;
        private final float boostBonus;
        private final int tokenReward;

        AchievementType(String id, String title, String description, String icon, float boostBonus, int tokenReward) {
            this.id = id;
            this.title = title;
            this.description = description;
            this.icon = icon;
            this.boostBonus = boostBonus;
            this.tokenReward = tokenReward;
        }

        public String getId() { return id; }
        public String getTitle() { return title; }
        public String getDescription() { return description; }
        public String getIcon() { return icon; }
        public float getBoostBonus() { return boostBonus; }
        public int getTokenReward() { return tokenReward; }
    }

    public static class Achievement {
        private AchievementType type;
        private boolean unlocked;
        private long unlockedAt;

        public Achievement(AchievementType type, boolean unlocked, long unlockedAt) {
            this.type = type;
            this.unlocked = unlocked;
            this.unlockedAt = unlockedAt;
        }

        public AchievementType getType() { return type; }
        public boolean isUnlocked() { return unlocked; }
        public long getUnlockedAt() { return unlockedAt; }
    }

    public interface AchievementListener {
        void onAchievementUnlocked(Achievement achievement);
        void onAchievementsLoaded(List<Achievement> achievements);
    }

    private AchievementManager(Context context) {
        this.context = context.getApplicationContext();
        initialize();
    }

    public static synchronized AchievementManager getInstance(Context context) {
        if (instance == null) {
            instance = new AchievementManager(context);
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
            prefs = context.getSharedPreferences("Achievements_" + userId, Context.MODE_PRIVATE);
            userRef = FirebaseDatabase.getInstance().getReference("users").child(userId);
            loadAchievements();
        } catch (Exception e) {
            Log.e(TAG, "Error initializing AchievementManager", e);
        }
    }

    private void loadAchievements() {
        if (userRef == null) return;

        userRef.child("achievements").addListenerForSingleValueEvent(new ValueEventListener() {
            @Override
            public void onDataChange(DataSnapshot snapshot) {
                unlockedAchievements.clear();
                for (AchievementType type : AchievementType.values()) {
                    boolean unlocked = false;
                    long unlockedAt = 0;

                    if (snapshot.child(type.getId()).exists()) {
                        unlocked = true;
                        Long time = snapshot.child(type.getId()).child("unlockedAt").getValue(Long.class);
                        unlockedAt = time != null ? time : 0;
                    }

                    unlockedAchievements.add(new Achievement(type, unlocked, unlockedAt));
                }
                notifyAchievementsLoaded();
            }

            @Override
            public void onCancelled(DatabaseError error) {
                Log.e(TAG, "Error loading achievements", error.toException());
            }
        });
    }

    public void checkAchievements(double totalCoins, int referrals, int streak, int spins) {
        checkAndUnlock(AchievementType.FIRST_SESSION, totalCoins >= 1);
        checkAndUnlock(AchievementType.SESSION_NOVICE, totalCoins >= 100);
        checkAndUnlock(AchievementType.SESSION_APPRENTICE, totalCoins >= 500);
        checkAndUnlock(AchievementType.SESSION_EXPERT, totalCoins >= 2000);
        checkAndUnlock(AchievementType.SESSION_MASTER, totalCoins >= 10000);
        checkAndUnlock(AchievementType.STREAK_STARTER, streak >= 3);
        checkAndUnlock(AchievementType.STREAK_KEEPER, streak >= 7);
        checkAndUnlock(AchievementType.STREAK_CHAMPION, streak >= 30);
        checkAndUnlock(AchievementType.FIRST_REFERRAL, referrals >= 1);
        checkAndUnlock(AchievementType.REFERRAL_STAR, referrals >= 5);
        checkAndUnlock(AchievementType.LUCKY_SPINNER, spins >= 10);
    }

    private void checkAndUnlock(AchievementType type, boolean condition) {
        if (!condition) return;
        if (isAchievementUnlocked(type)) return;
        unlockAchievement(type);
    }

    private boolean isAchievementUnlocked(AchievementType type) {
        for (Achievement a : unlockedAchievements) {
            if (a.getType() == type && a.isUnlocked()) {
                return true;
            }
        }
        return prefs.getBoolean(type.getId() + "_unlocked", false);
    }

    /**
     * checkAndUnlock()'s isAchievementUnlocked() check (in-memory list + local prefs) and this
     * method used to be a plain check-then-act: two near-simultaneous calls to
     * checkAchievements() (e.g. a UI callback racing a Firebase listener) could both observe
     * "not unlocked" before either write landed, and each would independently run its own
     * totalcoins transaction - the arithmetic itself was atomic, but the ELIGIBILITY decision
     * wasn't, so the reward got added twice. Gating on a transaction over the achievement
     * record itself (instead of a plain setValue()) makes the unlock-or-not decision atomic:
     * only the call that actually wins the transaction (finds the record still absent) goes on
     * to credit the reward; a losing concurrent call sees committed=false and stops.
     */
    private void unlockAchievement(AchievementType type) {
        if (userRef == null) return;
        final long now = System.currentTimeMillis();

        DatabaseReference achievementRef = userRef.child("achievements").child(type.getId());
        achievementRef.runTransaction(new Transaction.Handler() {
            @NonNull
            @Override
            public Transaction.Result doTransaction(@NonNull MutableData currentData) {
                if (currentData.getValue() != null) {
                    return Transaction.abort(); // already unlocked server-side
                }
                Map<String, Object> achievementData = new HashMap<>();
                achievementData.put("unlockedAt", now);
                achievementData.put("tokenReward", type.getTokenReward());
                achievementData.put("boostBonus", type.getBoostBonus());
                currentData.setValue(achievementData);
                return Transaction.success(currentData);
            }

            @Override
            public void onComplete(@Nullable DatabaseError error, boolean committed, @Nullable DataSnapshot snapshot) {
                if (error != null) {
                    Log.e(TAG, "Achievement unlock transaction failed", error.toException());
                    try {
                        com.google.firebase.crashlytics.FirebaseCrashlytics.getInstance()
                                .setCustomKey("operation", "achievement_unlock");
                        com.google.firebase.crashlytics.FirebaseCrashlytics.getInstance().recordException(error.toException());
                    } catch (Exception ignored) {}
                    return;
                }
                if (!committed) {
                    Log.d(TAG, "Achievement " + type.getId() + " already unlocked server-side, skipping duplicate credit.");
                    return;
                }

                prefs.edit()
                        .putBoolean(type.getId() + "_unlocked", true)
                        .putLong(type.getId() + "_time", now)
                        .apply();

                userRef.child("totalcoins").runTransaction(new Transaction.Handler() {
                    @NonNull
                    @Override
                    public Transaction.Result doTransaction(@NonNull MutableData currentData) {
                        double currentCoins = UserDataSanitizer.coerceDouble(currentData.getValue(), 0.0);
                        currentData.setValue(currentCoins + type.getTokenReward());
                        return Transaction.success(currentData);
                    }

                    @Override
                    public void onComplete(@Nullable DatabaseError coinError, boolean coinCommitted, @Nullable DataSnapshot coinSnapshot) {
                        if (coinCommitted) {
                            try {
                                WalletManager.getInstance(context).refreshBalance();
                            } catch (Exception ignored) {}
                        }
                    }
                });

                Achievement achievement = new Achievement(type, true, now);
                for (int i = 0; i < unlockedAchievements.size(); i++) {
                    if (unlockedAchievements.get(i).getType() == type) {
                        unlockedAchievements.set(i, achievement);
                        break;
                    }
                }

                notifyAchievementUnlocked(achievement);
                Log.d(TAG, "Achievement unlocked: " + type.getTitle() + " | Reward: " + type.getTokenReward() + " LYX");
            }
        });
    }

    public float getTotalAchievementBoost() {
        float totalBoost = 0f;
        for (Achievement a : unlockedAchievements) {
            if (a.isUnlocked()) {
                totalBoost += a.getType().getBoostBonus();
            }
        }
        return totalBoost;
    }

    public List<Achievement> getAllAchievements() {
        return new ArrayList<>(unlockedAchievements);
    }

    public int getUnlockedCount() {
        int count = 0;
        for (Achievement a : unlockedAchievements) {
            if (a.isUnlocked()) count++;
        }
        return count;
    }

    public int getTotalCount() {
        return AchievementType.values().length;
    }

    public void addListener(AchievementListener listener) {
        if (!listeners.contains(listener)) {
            listeners.add(listener);
        }
    }

    public void removeListener(AchievementListener listener) {
        listeners.remove(listener);
    }

    private void notifyAchievementUnlocked(Achievement achievement) {
        for (AchievementListener listener : listeners) {
            try {
                listener.onAchievementUnlocked(achievement);
            } catch (Exception e) {
                Log.e(TAG, "Error notifying listener", e);
            }
        }
    }

    private void notifyAchievementsLoaded() {
        for (AchievementListener listener : listeners) {
            try {
                listener.onAchievementsLoaded(unlockedAchievements);
            } catch (Exception e) {
                Log.e(TAG, "Error notifying listener", e);
            }
        }
    }

    public void refresh() {
        loadAchievements();
    }

    /**
     * Reset the singleton instance - call this on logout
     */
    public static synchronized void resetInstance() {
        if (instance != null) {
            instance.listeners.clear();
            instance.unlockedAchievements.clear();
            instance = null;
        }
    }
}

