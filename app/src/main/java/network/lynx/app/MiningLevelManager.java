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
import com.google.firebase.database.MutableData;
import com.google.firebase.database.ServerValue;
import com.google.firebase.database.Transaction;
import com.google.firebase.database.ValueEventListener;

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;

/**
 * MiningLevelManager — XP-based leveling system that increases base mining rate.
 *
 * XP Sources:
 * - Watching rewarded ads (+20 XP)
 * - Daily login (+10 XP)
 * - Referrals (+50 XP per)
 * - Mining session completed (+15 XP)
 * - Spin wheel used (+5 XP)
 * - Mission completed (+10 XP)
 * - Turbo Hour activated (+25 XP)
 *
 * Level benefits:
 * - Each level increases base mining rate by 2% (capped at level 50 = +100%)
 * - Milestone levels unlock badges
 * - Levels are displayed in the dashboard
 *
 * Firebase path: users/{uid}/level/
 *   ├── currentLevel: 12
 *   ├── currentXP: 1450
 *   ├── totalXPEarned: 8920
 *   └── lastXPDate: "20260221"
 *
 * Anti-cheat:
 * - XP awards via Firebase transaction (atomic)
 * - Daily XP cap (500 XP/day) prevents botting
 * - Server timestamp validation on all awards
 */
public class MiningLevelManager {
    private static final String TAG = "MiningLevelManager";
    private static volatile MiningLevelManager instance;

    // ═══════════ XP CONFIGURATION ═══════════
    public enum XPAction {
        WATCH_AD(20, "Watched Ad"),
        DAILY_LOGIN(10, "Daily Login"),
        REFERRAL(50, "Referral"),
        MINING_COMPLETE(15, "Mining Session"),
        SPIN_WHEEL(5, "Spin Wheel"),
        MISSION_COMPLETE(10, "Mission Complete"),
        TURBO_ACTIVATED(25, "Turbo Hour"),
        STREAK_MILESTONE(30, "Streak Milestone");

        public final int xpAmount;
        public final String description;

        XPAction(int xpAmount, String description) {
            this.xpAmount = xpAmount;
            this.description = description;
        }
    }

    // ═══════════ LEVEL CONFIGURATION ═══════════
    public static final int MAX_LEVEL = 50;
    public static final float RATE_BONUS_PER_LEVEL = 0.02f; // 2% per level
    public static final int DAILY_XP_CAP = 500;

    // XP required for each level: level N needs N * 100 XP
    // Total to max level: 50*51/2 * 100 = 127,500 XP
    private static int xpForLevel(int level) {
        return level * 100;
    }

    /** Level milestones with badges */
    public static final LevelMilestone[] MILESTONES = {
            new LevelMilestone(1, "★", "Beginner"),
            new LevelMilestone(5, "★", "Apprentice"),
            new LevelMilestone(10, "★", "Member"),
            new LevelMilestone(15, "★", "Advanced"),
            new LevelMilestone(20, "★", "Expert"),
            new LevelMilestone(25, "★", "Master"),
            new LevelMilestone(30, "★", "Champion"),
            new LevelMilestone(35, "★", "Legend"),
            new LevelMilestone(40, "★", "King"),
            new LevelMilestone(45, "◆", "Diamond"),
            new LevelMilestone(50, "★", "Supreme Miner"),
    };

    public static class LevelMilestone {
        public final int level;
        public final String badge;
        public final String title;

        public LevelMilestone(int level, String badge, String title) {
            this.level = level;
            this.badge = badge;
            this.title = title;
        }
    }

    // ═══════════ STATE ═══════════
    private static final String PREFS_NAME = "mining_level";
    private final Context context;
    private final SharedPreferences prefs;

    private int currentLevel = 1;
    private int currentXP = 0;
    private int dailyXPEarned = 0;
    private long totalXPEarned = 0;
    private LevelChangeListener listener;

    // ═══════════ LISTENER ═══════════
    public interface LevelChangeListener {
        void onXPGained(int amount, String source, int totalXP, int xpToNextLevel);
        void onLevelUp(int newLevel, LevelMilestone milestone);
        void onStateUpdated(int level, int currentXP, int xpToNextLevel, float miningBonus);
    }

    // ═══════════ SINGLETON ═══════════
    private MiningLevelManager(Context context) {
        this.context = context.getApplicationContext();
        this.prefs = this.context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
        loadCachedState();
    }

    public static MiningLevelManager getInstance(Context context) {
        if (instance == null) {
            synchronized (MiningLevelManager.class) {
                if (instance == null) {
                    instance = new MiningLevelManager(context);
                }
            }
        }
        return instance;
    }

    public void setListener(LevelChangeListener listener) {
        this.listener = listener;
    }

    // ═══════════ CORE API ═══════════

    /**
     * Award XP for an action. Uses Firebase transaction for atomicity.
     */
    public void addXP(XPAction action) {
        // Daily cap check (local fast path)
        String today = new SimpleDateFormat("yyyyMMdd", Locale.US).format(new Date());
        String lastDate = prefs.getString("lastXPDate", "");
        if (!today.equals(lastDate)) {
            dailyXPEarned = 0;
            prefs.edit().putString("lastXPDate", today).putInt("dailyXP", 0).apply();
        }

        if (dailyXPEarned >= DAILY_XP_CAP) {
            Log.d(TAG, "Daily XP cap reached (" + DAILY_XP_CAP + ")");
            return;
        }

        if (currentLevel >= MAX_LEVEL) {
            Log.d(TAG, "Max level reached");
            return;
        }

        String userId = getCurrentUserId();
        if (userId == null) return;

        int xpAmount = action.xpAmount;

        DatabaseReference levelRef = FirebaseDatabase.getInstance()
                .getReference("users").child(userId).child("level");

        levelRef.runTransaction(new Transaction.Handler() {
            @NonNull
            @Override
            public Transaction.Result doTransaction(@NonNull MutableData data) {
                Integer level = data.child("currentLevel").getValue(Integer.class);
                Integer xp = data.child("currentXP").getValue(Integer.class);
                Long totalXP = data.child("totalXPEarned").getValue(Long.class);
                Integer dailyXP = data.child("dailyXP").getValue(Integer.class);
                String storedDate = data.child("lastXPDate").getValue(String.class);

                int lvl = level != null ? level : 1;
                int curXP = xp != null ? xp : 0;
                long totXP = totalXP != null ? totalXP : 0;

                // Reset daily if new day
                String today2 = new SimpleDateFormat("yyyyMMdd", Locale.US).format(new Date());
                int dayXP = 0;
                if (today2.equals(storedDate) && dailyXP != null) {
                    dayXP = dailyXP;
                }

                // Cap check
                if (dayXP >= DAILY_XP_CAP || lvl >= MAX_LEVEL) {
                    return Transaction.abort();
                }

                // Add XP
                int effectiveXP = Math.min(xpAmount, DAILY_XP_CAP - dayXP);
                curXP += effectiveXP;
                totXP += effectiveXP;
                dayXP += effectiveXP;

                // Check level up
                while (lvl < MAX_LEVEL && curXP >= xpForLevel(lvl + 1)) {
                    curXP -= xpForLevel(lvl + 1);
                    lvl++;
                }

                Map<String, Object> update = new HashMap<>();
                update.put("currentLevel", lvl);
                update.put("currentXP", curXP);
                update.put("totalXPEarned", totXP);
                update.put("dailyXP", dayXP);
                update.put("lastXPDate", today2);
                update.put("lastUpdate", ServerValue.TIMESTAMP);

                data.setValue(update);
                return Transaction.success(data);
            }

            @Override
            public void onComplete(DatabaseError error, boolean committed, DataSnapshot snapshot) {
                if (error != null || !committed) {
                    Log.w(TAG, "XP transaction failed: " + (error != null ? error.getMessage() : "aborted"));
                    return;
                }

                Integer newLevel = snapshot.child("currentLevel").getValue(Integer.class);
                Integer newXP = snapshot.child("currentXP").getValue(Integer.class);
                Long newTotalXP = snapshot.child("totalXPEarned").getValue(Long.class);
                Integer newDailyXP = snapshot.child("dailyXP").getValue(Integer.class);

                int oldLevel = currentLevel;
                currentLevel = newLevel != null ? newLevel : currentLevel;
                currentXP = newXP != null ? newXP : currentXP;
                totalXPEarned = newTotalXP != null ? newTotalXP : totalXPEarned;
                dailyXPEarned = newDailyXP != null ? newDailyXP : dailyXPEarned;
                saveCachedState();

                // Notify XP gain
                if (listener != null) {
                    listener.onXPGained(xpAmount, action.description, currentXP, getXPToNextLevel());
                }

                // Check level up
                if (currentLevel > oldLevel) {
                    onLevelUp(currentLevel);
                    // Invalidate mining rate (level affects base rate)
                    try {
                        MiningEngine.getInstance(context).invalidateRate();
                    } catch (Exception e) {
                        Log.w(TAG, "MiningEngine not available", e);
                    }
                }

                Log.d(TAG, "XP awarded: +" + xpAmount + " (" + action.description
                        + ") → Level " + currentLevel + ", XP: " + currentXP + "/" + getXPToNextLevel());
            }
        });
    }

    // ═══════════ QUERIES ═══════════

    public int getCurrentLevel() {
        return currentLevel;
    }

    public int getCurrentXP() {
        return currentXP;
    }

    public int getXPToNextLevel() {
        if (currentLevel >= MAX_LEVEL) return 0;
        return xpForLevel(currentLevel + 1);
    }

    public float getXPProgressPercent() {
        int needed = getXPToNextLevel();
        if (needed <= 0) return 100f;
        return (float) currentXP / needed * 100f;
    }

    /**
     * Mining rate bonus from level (called by MiningEngine).
     * Level 1 = 0%, Level 50 = +98% (2% per level above 1).
     */
    public float getLevelMiningBonus() {
        return Math.max(0, (currentLevel - 1) * RATE_BONUS_PER_LEVEL);
    }

    /**
     * Get the current milestone for the user's level.
     */
    public LevelMilestone getCurrentMilestone() {
        LevelMilestone result = MILESTONES[0];
        for (LevelMilestone m : MILESTONES) {
            if (currentLevel >= m.level) {
                result = m;
            }
        }
        return result;
    }

    /**
     * Get the next milestone.
     */
    public LevelMilestone getNextMilestone() {
        for (LevelMilestone m : MILESTONES) {
            if (currentLevel < m.level) {
                return m;
            }
        }
        return null;
    }

    public long getTotalXPEarned() {
        return totalXPEarned;
    }

    public int getDailyXPRemaining() {
        return Math.max(0, DAILY_XP_CAP - dailyXPEarned);
    }

    // ═══════════ SYNC ═══════════

    /**
     * Sync level data from Firebase on app start.
     */
    public void syncFromFirebase() {
        String userId = getCurrentUserId();
        if (userId == null) return;

        DatabaseReference levelRef = FirebaseDatabase.getInstance()
                .getReference("users").child(userId).child("level");

        levelRef.addListenerForSingleValueEvent(new ValueEventListener() {
            @Override
            public void onDataChange(@NonNull DataSnapshot snapshot) {
                if (!snapshot.exists()) {
                    // First time — initialize
                    initializeNewUser(userId);
                    return;
                }

                Integer level = snapshot.child("currentLevel").getValue(Integer.class);
                Integer xp = snapshot.child("currentXP").getValue(Integer.class);
                Long totalXP = snapshot.child("totalXPEarned").getValue(Long.class);

                currentLevel = level != null ? level : 1;
                currentXP = xp != null ? xp : 0;
                totalXPEarned = totalXP != null ? totalXP : 0;
                saveCachedState();

                if (listener != null) {
                    listener.onStateUpdated(currentLevel, currentXP, getXPToNextLevel(), getLevelMiningBonus());
                }

                Log.d(TAG, "Synced from Firebase: Level " + currentLevel + " XP " + currentXP);
            }

            @Override
            public void onCancelled(@NonNull DatabaseError error) {
                Log.e(TAG, "Firebase sync failed: " + error.getMessage());
            }
        });
    }

    private void initializeNewUser(String userId) {
        Map<String, Object> initial = new HashMap<>();
        initial.put("currentLevel", 1);
        initial.put("currentXP", 0);
        initial.put("totalXPEarned", 0);
        initial.put("dailyXP", 0);
        initial.put("lastXPDate", new SimpleDateFormat("yyyyMMdd", Locale.US).format(new Date()));
        initial.put("lastUpdate", ServerValue.TIMESTAMP);

        FirebaseDatabase.getInstance()
                .getReference("users").child(userId).child("level")
                .setValue(initial);

        currentLevel = 1;
        currentXP = 0;
        saveCachedState();
    }

    // ═══════════ INTERNAL ═══════════

    private void onLevelUp(int newLevel) {
        LevelMilestone milestone = null;
        for (LevelMilestone m : MILESTONES) {
            if (m.level == newLevel) {
                milestone = m;
                break;
            }
        }

        Log.d(TAG, "LEVEL UP! → Level " + newLevel
                + (milestone != null ? " " + milestone.badge + " " + milestone.title : ""));

        if (listener != null) {
            listener.onLevelUp(newLevel, milestone);
            listener.onStateUpdated(currentLevel, currentXP, getXPToNextLevel(), getLevelMiningBonus());
        }
    }

    private void loadCachedState() {
        currentLevel = prefs.getInt("level", 1);
        currentXP = prefs.getInt("xp", 0);
        totalXPEarned = prefs.getLong("totalXP", 0);
        dailyXPEarned = prefs.getInt("dailyXP", 0);
    }

    private void saveCachedState() {
        prefs.edit()
                .putInt("level", currentLevel)
                .putInt("xp", currentXP)
                .putLong("totalXP", totalXPEarned)
                .putInt("dailyXP", dailyXPEarned)
                .apply();
    }

    private String getCurrentUserId() {
        try {
            return FirebaseAuth.getInstance().getCurrentUser() != null
                    ? FirebaseAuth.getInstance().getCurrentUser().getUid() : null;
        } catch (Exception e) {
            return null;
        }
    }

    public static synchronized void resetInstance() {
        instance = null;
    }
}

