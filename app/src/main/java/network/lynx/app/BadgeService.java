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
import com.google.firebase.database.ValueEventListener;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * BadgeService — Automated user badge evaluation and unlocking.
 *
 * Stores unlocked badges under /users/{uid}/badges as booleans
 * (e.g. og_pioneer: true, streak_7: true).
 *
 * Evaluates and unlocks eligible badges on login, session start, and squad updates.
 * Idempotent — only writes to Firebase when a NEW badge is unlocked.
 *
 * Badges:
 *   og_pioneer       — isOgLegend == true or legacyTotalCoins > 0
 *   early_adopter    — activeSeason <= 2
 *   streak_7         — currentStreak >= 7
 *   core_circle_5    — coreCircleCount >= 5
 *   squad_10         — verifiedReferrals >= 10
 *   ambassador       — isAmbassador == true
 *
 * On each new unlock, notifies listeners with "Badge Unlocked: [Badge Name]".
 */
public class BadgeService {
    private static final String TAG = "BadgeService";

    public enum BadgeType {
        OG_PIONEER("og_pioneer", "OG Pioneer", "Season 1 founder or legacy balance holder", R.drawable.ic_badge_og_pioneer),
        EARLY_ADOPTER("early_adopter", "Early Adopter", "Joined in Season 1 or 2", R.drawable.ic_badge_early_adopter),
        STREAK_7("streak_7", "Streak Master", "Maintained a 7-day streak", R.drawable.ic_badge_streak_7),
        CORE_CIRCLE_5("core_circle_5", "Core Builder", "5+ teammates in your core circle", R.drawable.ic_badge_core_circle_5),
        SQUAD_10("squad_10", "Squad Leader", "10+ verified referrals", R.drawable.ic_badge_squad_10),
        AMBASSADOR("ambassador", "Network Ambassador", "Official Lynx Network ambassador", R.drawable.ic_badge_ambassador),
        VERIFIED_EMAIL("verified_email", "Verified Account", "Email verified", R.drawable.ic_badge_verified_email),
        TIER_BRONZE("token_tier_bronze", "Bronze Earner", "Earned 100+ LYX tokens", R.drawable.ic_badge_tier_bronze),
        TIER_SILVER("token_tier_silver", "Silver Earner", "Earned 500+ LYX tokens", R.drawable.ic_badge_tier_silver),
        TIER_GOLD("token_tier_gold", "Gold Earner", "Earned 1,000+ LYX tokens", R.drawable.ic_badge_tier_gold),
        TIER_PLATINUM("token_tier_platinum", "Platinum Earner", "Earned 5,000+ LYX tokens", R.drawable.ic_badge_tier_platinum),
        TIER_DIAMOND("token_tier_diamond", "Diamond Earner", "Earned 10,000+ LYX tokens", R.drawable.ic_badge_tier_diamond),
        TIER_LEGEND("token_tier_legend", "Flame Legend", "Earned 25,000+ LYX tokens", R.drawable.ic_badge_tier_legend),
        WEEKLY_MINER("weekly_miner", "Weekly Champion", "Completed 5 sessions in a single week", R.drawable.ic_shield_check);

        private final String id;
        private final String title;
        private final String description;
        private final int iconResId;

        BadgeType(String id, String title, String description, int iconResId) {
            this.id = id;
            this.title = title;
            this.description = description;
            this.iconResId = iconResId;
        }

        public String getId() { return id; }
        public String getTitle() { return title; }
        public String getDescription() { return description; }
        public int getIconResId() { return iconResId; }
    }

    public static class Badge {
        private final BadgeType type;
        private final boolean unlocked;
        private final long unlockedAt;

        public Badge(BadgeType type, boolean unlocked, long unlockedAt) {
            this.type = type;
            this.unlocked = unlocked;
            this.unlockedAt = unlockedAt;
        }

        public BadgeType getType() { return type; }
        public boolean isUnlocked() { return unlocked; }
        public long getUnlockedAt() { return unlockedAt; }
    }

    public interface BadgeListener {
        void onBadgeUnlocked(Badge badge);
        void onBadgesLoaded(List<Badge> badges);
    }

    private static final String PREFS_NAME = "BadgeService";
    private static volatile BadgeService instance;

    private final Context context;
    private final SharedPreferences prefs;
    private DatabaseReference userRef;
    private String userId;
    private final List<Badge> badges = new ArrayList<>();
    private final List<BadgeListener> listeners = new ArrayList<>();

    private BadgeService(Context context) {
        this.context = context != null ? context.getApplicationContext() : null;
        String uid = getCurrentUserId();
        this.userId = uid;
        this.prefs = context != null ? context.getSharedPreferences(PREFS_NAME + "_" + (uid != null ? uid : "unknown"), Context.MODE_PRIVATE) : null;
        if (uid != null && context != null) {
            this.userRef = FirebaseDatabase.getInstance().getReference("users").child(uid);
            loadBadges();
        }
    }

    /**
     * This used to unconditionally "return new BadgeService(context)" on every call despite
     * the class doc claiming singleton/idempotent behavior - any evaluateBadges() invoked
     * right after getInstance() raced the brand-new instance's in-flight async
     * loadBadges() read, so the in-memory badges list was reliably empty at call time and the
     * only real idempotency guard was the per-user SharedPreferences flag. Harmless today only
     * because no BadgeType carries its own LYX reward - this becomes a double-credit vector
     * the moment one does, same shape as the AchievementManager bug fixed earlier.
     */
    public static BadgeService getInstance(Context context) {
        if (instance == null) {
            synchronized (BadgeService.class) {
                if (instance == null) {
                    instance = new BadgeService(context);
                }
            }
        }
        return instance;
    }

    private String getCurrentUserId() {
        try {
            return FirebaseAuth.getInstance().getCurrentUser() != null
                    ? FirebaseAuth.getInstance().getCurrentUser().getUid()
                    : null;
        } catch (Exception e) {
            return null;
        }
    }

    private void loadBadges() {
        if (userRef == null) return;

        userRef.child("badges").addListenerForSingleValueEvent(new ValueEventListener() {
            @Override
            public void onDataChange(@NonNull DataSnapshot snapshot) {
                badges.clear();
                for (BadgeType type : BadgeType.values()) {
                    boolean unlocked = false;
                    long unlockedAt = 0;
                    if (snapshot.child(type.getId()).exists()) {
                        unlocked = true;
                        Long time = snapshot.child(type.getId()).child("unlockedAt").getValue(Long.class);
                        unlockedAt = time != null ? time : 0;
                    }
                    badges.add(new Badge(type, unlocked, unlockedAt));
                }
                notifyBadgesLoaded();
            }

            @Override
            public void onCancelled(@NonNull DatabaseError error) {
                Log.e(TAG, "Error loading badges", error.toException());
            }
        });
    }

    /**
     * Evaluate all badge conditions and unlock any newly-eligible badges.
     * Call on login, session start, and after squad data updates.
     */
    public void evaluateBadges(boolean isOgLegend, double legacyTotalCoins,
                               int activeSeason, int currentStreak,
                               int coreCircleCount, int verifiedReferrals,
                               boolean isAmbassador, boolean emailVerified,
                               double totalCoinsEarned) {
        checkAndUnlock(BadgeType.OG_PIONEER, isOgLegend || legacyTotalCoins > 0);
        checkAndUnlock(BadgeType.EARLY_ADOPTER, activeSeason <= 2 && activeSeason > 0);
        checkAndUnlock(BadgeType.STREAK_7, currentStreak >= 7);
        checkAndUnlock(BadgeType.CORE_CIRCLE_5, coreCircleCount >= 5);
        checkAndUnlock(BadgeType.SQUAD_10, verifiedReferrals >= 10);
        checkAndUnlock(BadgeType.AMBASSADOR, isAmbassador);
        checkAndUnlock(BadgeType.VERIFIED_EMAIL, emailVerified);

        // Token earned milestone badges
        checkAndUnlock(BadgeType.TIER_BRONZE, totalCoinsEarned >= 100.0);
        checkAndUnlock(BadgeType.TIER_SILVER, totalCoinsEarned >= 500.0);
        checkAndUnlock(BadgeType.TIER_GOLD, totalCoinsEarned >= 1000.0);
        checkAndUnlock(BadgeType.TIER_PLATINUM, totalCoinsEarned >= 5000.0);
        checkAndUnlock(BadgeType.TIER_DIAMOND, totalCoinsEarned >= 10000.0);
        checkAndUnlock(BadgeType.TIER_LEGEND, totalCoinsEarned >= 25000.0);
    }

    public void evaluateBadges(boolean isOgLegend, double legacyTotalCoins,
                               int activeSeason, int currentStreak,
                               int coreCircleCount, int verifiedReferrals,
                               boolean isAmbassador, boolean emailVerified) {
        evaluateBadges(isOgLegend, legacyTotalCoins, activeSeason, currentStreak,
                coreCircleCount, verifiedReferrals, isAmbassador, emailVerified, legacyTotalCoins);
    }

    public static BadgeType getHighestTokenTier(double totalCoins) {
        if (totalCoins >= 25000.0) return BadgeType.TIER_LEGEND;
        if (totalCoins >= 10000.0) return BadgeType.TIER_DIAMOND;
        if (totalCoins >= 5000.0) return BadgeType.TIER_PLATINUM;
        if (totalCoins >= 1000.0) return BadgeType.TIER_GOLD;
        if (totalCoins >= 500.0) return BadgeType.TIER_SILVER;
        if (totalCoins >= 100.0) return BadgeType.TIER_BRONZE;
        return null;
    }

    private void checkAndUnlock(BadgeType type, boolean condition) {
        if (!condition) return;
        if (isBadgeUnlocked(type)) return;
        unlockBadge(type);
    }

    private boolean isBadgeUnlocked(BadgeType type) {
        for (Badge b : badges) {
            if (b.getType() == type && b.isUnlocked()) return true;
        }
        return prefs != null && prefs.getBoolean(type.getId() + "_unlocked", false);
    }

    public void unlockBadge(BadgeType type) {
        long now = System.currentTimeMillis();

        if (prefs != null) {
            prefs.edit()
                    .putBoolean(type.getId() + "_unlocked", true)
                    .putLong(type.getId() + "_time", now)
                    .apply();
        }

        if (userRef != null) {
            Map<String, Object> badgeData = new HashMap<>();
            badgeData.put("unlockedAt", now);
            userRef.child("badges").child(type.getId()).setValue(badgeData);
        }

        Badge badge = new Badge(type, true, now);
        boolean found = false;
        for (int i = 0; i < badges.size(); i++) {
            if (badges.get(i).getType() == type) {
                badges.set(i, badge);
                found = true;
                break;
            }
        }
        if (!found) {
            badges.add(badge);
        }

        notifyBadgeUnlocked(badge);
        try {
            Log.d(TAG, "Badge unlocked: " + type.getTitle() + " (" + type.getId() + ")");
        } catch (Exception ignored) {}
    }

    public List<Badge> getAllBadges() {
        return new ArrayList<>(badges);
    }

    public boolean isBadgeUnlockedById(String badgeId) {
        for (BadgeType type : BadgeType.values()) {
            if (type.getId().equals(badgeId)) {
                return isBadgeUnlocked(type);
            }
        }
        return false;
    }

    public int getUnlockedCount() {
        int count = 0;
        for (Badge b : badges) {
            if (b.isUnlocked()) count++;
        }
        return count;
    }

    public int getTotalCount() {
        return BadgeType.values().length;
    }

    public void addListener(BadgeListener listener) {
        if (!listeners.contains(listener)) {
            listeners.add(listener);
        }
    }

    public void removeListener(BadgeListener listener) {
        listeners.remove(listener);
    }

    private void notifyBadgeUnlocked(Badge badge) {
        for (BadgeListener l : listeners) {
            try {
                l.onBadgeUnlocked(badge);
            } catch (Exception e) {
                Log.e(TAG, "Error notifying badge listener", e);
            }
        }
    }

    private void notifyBadgesLoaded() {
        for (BadgeListener l : listeners) {
            try {
                l.onBadgesLoaded(new ArrayList<>(badges));
            } catch (Exception e) {
                Log.e(TAG, "Error notifying badges loaded listener", e);
            }
        }
    }

    public void refresh() {
        loadBadges();
    }

    public static synchronized void resetInstance() {
        if (instance != null) {
            instance.listeners.clear();
            instance.badges.clear();
            instance = null;
        }
    }
}
