package network.lynx.app;

import android.app.Activity;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.widget.Toast;
import android.text.TextUtils;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.google.firebase.auth.FirebaseAuth;
import com.google.firebase.auth.FirebaseUser;
import com.google.firebase.database.DataSnapshot;
import com.google.firebase.database.DatabaseError;
import com.google.firebase.database.DatabaseReference;
import com.google.firebase.database.FirebaseDatabase;
import com.google.firebase.database.ValueEventListener;

import java.text.NumberFormat;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * UserRepository — Single Source of Truth for Lynx Network 2.0.
 * Eliminates duplicate Firebase listeners across screens:
 * Listens to /users/{uid} ONCE and /config/network ONCE.
 */
public class UserRepository {
    private static final String TAG = "UserRepository";
    private static volatile UserRepository instance;

    // Listeners
    public interface UserDataListener {
        void onUserDataChanged(@NonNull UserProfile user);
    }

    public interface NetworkConfigListener {
        void onNetworkConfigChanged(@NonNull NetworkConfig config);
    }

    // Models
    public static class UserProfile {
        public String uid = "";
        public String username = "";
        public String email = "";
        public String referralCode = "";
        public double balance = 0.0;
        public double seasonCoins = 0.0;
        public double legacyTotalCoins = 0.0;
        public boolean isOgLegend = false;
        public boolean isAmbassador = false;
        public int streakCount = 0;
        public double lastStreakReward = 0.0;
        public long lastStreakClaimAt = 0L;
        public String lastClaimDate = "";
        public int seasonTickets = 0;
        public int v2ActiveDays = 0;
        public int dailyBoostCount = 0;
        public long boostExpiresAt = 0L;
        public long sessionStartAt = 0L;
        public long sessionEndAt = 0L;
        public boolean isSessionActive = false;
        // Effective LYX/hr rate captured when THIS session started, so settling it later
        // (whichever path triggers settlement) uses the rate that was actually active during
        // it, not a possibly-since-changed current rate.
        public double sessionEffectiveRate = 0.0;
        // Guards against double-crediting the same session's accrued LYX - set to that
        // session's sessionStartAt once settled. See SessionEarningsCalculator.needsSettlement().
        public long lastSettledSessionStartTime = 0L;
        public long lastActive = 0L;
        public long lastInactivityNotifAt = 0L;
        public Map<String, Boolean> notificationPrefs = new HashMap<>();
        public boolean season1SnapshotTaken = false;
        public int verifiedReferrals = 0;
        public double referralEarnings = 0.0;
        public boolean emailVerified = false;
        public boolean isBanned = false;
        public boolean multiAccountFlag = false;
        // Trust Circle: up to 5 verified teammates, +4% rate each (max +20%).
        public int trustCircleCount = 0;
        // Written server-side only (onReferralCreated Cloud Function, cloud-functions/index.js)
        // to avoid a spoofable client write. `seen` is the one client-writable field, flipped
        // by markReferralJoinSeen() when the highlight banner is dismissed.
        public List<ReferralJoin> recentReferralJoins = new ArrayList<>();
    }

    /** One entry in UserProfile.recentReferralJoins — see that field's comment. */
    public static class ReferralJoin {
        public String pushId = "";
        public String inviteeUid = "";
        public String inviteeUsername = "";
        public long joinedAt = 0L;
        public boolean seen = false;
    }

    public static class NetworkConfig {
        // 0.0 is a sentinel meaning "no admin override fetched yet" — EarningFormula.resolveBaseRate
        // falls back to the halving-tier lookup (currentUsersCount defaults to 1 -> tier 1 -> 25.0).
        public double baseRate = 0.0;
        public long currentUsersCount = 1;
        public long nextHalvingAt = 1_000_000L;
        public int ambassadorSquadCap = 0;
        public int standardSquadCap = 0;
    }

    private final UserProfile currentUser = new UserProfile();
    private final NetworkConfig currentConfig = new NetworkConfig();

    private final List<UserDataListener> userDataListeners = new ArrayList<>();
    private final List<NetworkConfigListener> configListeners = new ArrayList<>();

    private ValueEventListener userValueListener;
    private ValueEventListener configValueListener;
    private DatabaseReference userRef;
    private DatabaseReference configRef;
    private String activeUid = null;
    private Context appContext = null;
    private final Handler mainHandler = new Handler(Looper.getMainLooper());

    private UserRepository() {}

    public static UserRepository getInstance() {
        if (instance == null) {
            synchronized (UserRepository.class) {
                if (instance == null) {
                    instance = new UserRepository();
                }
            }
        }
        return instance;
    }

    /**
     * Detaches the main /users/{uid} listener on sign-out. Previously there was no public path
     * to do this - detachUserListener() only ran from initialize() when switching to a
     * DIFFERENT uid, so a plain sign-out with no immediate re-login left the listener attached
     * to the old uid's path indefinitely (a dangling-listener resource leak; writes after
     * sign-out just get a handled, logged permission-denied onCancelled, not a crash). Also
     * clears activeUid so logging back in as the SAME uid re-attaches instead of being skipped.
     */
    public synchronized void clearOnSignOut() {
        detachUserListener();
        activeUid = null;
        currentUser.uid = "";
        currentUser.streakCount = 0;
        currentUser.lastStreakReward = 0.0;
        currentUser.lastStreakClaimAt = 0L;
    }

    /**
     * Initializes listeners for authenticated user and network configuration.
     */
    public synchronized void initialize(@Nullable Context context) {
        if (context != null) {
            this.appContext = context.getApplicationContext();
        }
        FirebaseUser fUser = FirebaseAuth.getInstance().getCurrentUser();
        String uid = fUser != null ? fUser.getUid() : null;

        if (uid != null && !uid.equals(activeUid)) {
            detachUserListener();
            activeUid = uid;
            currentUser.uid = uid;
            if (fUser.getEmail() != null) currentUser.email = fUser.getEmail();
            if (fUser.getDisplayName() != null && !fUser.getDisplayName().isEmpty()) {
                currentUser.username = fUser.getDisplayName();
            }

            // Restore from SharedPreferences first for instant 0ms cold-start rendering
            if (context != null) {
                SharedPreferences prefs = ReferralUtils.getPrefs(context, uid);
                if (prefs != null) {
                    currentUser.referralCode = prefs.getString("referralCode", "");
                    currentUser.username = prefs.getString("userName", currentUser.username);
                }
            }

            attachUserListener(uid);
        }

        if (configValueListener == null) {
            attachConfigListener();
        }
    }

    private void attachUserListener(@NonNull String uid) {
        userRef = FirebaseDatabase.getInstance().getReference("users").child(uid);
        userValueListener = new ValueEventListener() {
            @Override
            public void onDataChange(@NonNull DataSnapshot snapshot) {
                if (!snapshot.exists()) return;

                currentUser.uid = uid;
                String mail = snapshot.child("email").getValue(String.class);
                if (mail != null) currentUser.email = mail;

                String name = snapshot.child("username").getValue(String.class);
                if (name != null && !name.trim().isEmpty()) {
                    currentUser.username = name.trim();
                } else {
                    String fallback = generateFallbackUsername(mail, uid);
                    currentUser.username = fallback;
                    if (userRef != null) {
                        userRef.child("username").setValue(fallback);
                    }
                }

                String ref = snapshot.child("referralCode").getValue(String.class);
                if (ref != null && !ref.isEmpty() && !"XXXXXX".equals(ref)) currentUser.referralCode = ref;

                // Points / Balance. getDoubleSafe coerces Long/Integer/Double/numeric-String
                // alike, so a legacy v1.0 node that stored this field as a different numeric
                // type than expected still parses instead of silently falling through to 0.
                double coinsValue = UserDataSanitizer.getDoubleSafe(snapshot, "totalcoins", Double.NaN);
                if (Double.isNaN(coinsValue)) {
                    coinsValue = UserDataSanitizer.getDoubleSafe(snapshot, "totalCoins", Double.NaN);
                }
                if (!Double.isNaN(coinsValue)) {
                    currentUser.balance = coinsValue;
                }

                // Season 1 Legacy Vault Balance (display-only; never written back to totalcoins)
                double legacyValue = UserDataSanitizer.getDoubleSafe(snapshot, "legacyCoinsSnapshot", Double.NaN);
                if (Double.isNaN(legacyValue)) {
                    legacyValue = UserDataSanitizer.getDoubleSafe(snapshot, "legacyCoins", Double.NaN);
                }
                if (Double.isNaN(legacyValue)) {
                    legacyValue = UserDataSanitizer.getDoubleSafe(snapshot, "legacyTotalCoins", Double.NaN);
                }
                if (!Double.isNaN(legacyValue)) {
                    currentUser.legacyTotalCoins = legacyValue;
                }

                // Season 1 snapshot taken flag (idempotency guard)
                Boolean snapshotTaken = snapshot.child("season1SnapshotTaken").getValue(Boolean.class);
                currentUser.season1SnapshotTaken = (snapshotTaken != null && snapshotTaken);

                // Active Season Coins
                double seasonValue = UserDataSanitizer.getDoubleSafe(snapshot, "seasonCoins", Double.NaN);
                if (Double.isNaN(seasonValue)) {
                    seasonValue = UserDataSanitizer.getDoubleSafe(snapshot, "season_coins", Double.NaN);
                }
                if (!Double.isNaN(seasonValue)) {
                    currentUser.seasonCoins = seasonValue;
                }

                // NOTE: there used to be a "self-heal" here that overwrote totalcoins with
                // (legacyTotalCoins + seasonCoins) whenever balance was less than that sum.
                // LegacyMigrationManager deliberately resets totalcoins to a small starter
                // grant (capped at MAX_STARTER_LYX) while vaulting the full legacy balance
                // separately in legacyCoinsSnapshot/legacyCoins specifically so a migrated
                // OG user's live spendable balance does NOT just become their old v1 total -
                // that would break v2 season reward economics. The old condition here was
                // true for essentially every migrated user forever (legacyCoins is usually
                // far larger than the starter grant), so it fired a plain setValue() on every
                // single snapshot, racing every real credit (session claim, CPX postback,
                // referral bonus) and trying to blow the balance back up to the pre-migration
                // amount - only RTDB's totalcoins delta-cap rule accidentally prevented most
                // of these writes from landing. Removed; legacyTotalCoins/seasonCoins remain
                // available on currentUser for display (e.g. "OG Vault" UI) without touching
                // the live balance.

                // Badges
                Boolean og = snapshot.child("isOgLegend").getValue(Boolean.class);
                if (og == null) og = snapshot.child("isOgFounder").getValue(Boolean.class);
                currentUser.isOgLegend = (og != null && og);

                Boolean amb = snapshot.child("isAmbassador").getValue(Boolean.class);
                currentUser.isAmbassador = (amb != null && amb);

                // Streak & tickets - safe coercion (see session-timing comment below for why
                // raw getValue(Integer/Long.class) is unsafe on a field that might be stored
                // as a mismatched numeric type).
                currentUser.streakCount = (int) UserDataSanitizer.getLongSafe(snapshot, "streakCount", currentUser.streakCount);
                currentUser.lastStreakReward = UserDataSanitizer.getDoubleSafe(snapshot, "lastStreakReward", currentUser.lastStreakReward);
                currentUser.lastStreakClaimAt = UserDataSanitizer.getLongSafe(snapshot, "lastStreakClaimAt", currentUser.lastStreakClaimAt);

                String lastDate = snapshot.child("lastDate").getValue(String.class);
                if (lastDate != null) currentUser.lastClaimDate = lastDate;

                currentUser.seasonTickets = (int) UserDataSanitizer.getLongSafe(snapshot, "seasonTickets", currentUser.seasonTickets);

                // Referral earnings (0 when the user has invited no one)
                Object rawReferral = snapshot.child("referralEarnings").getValue();
                if (rawReferral instanceof Number) {
                    currentUser.referralEarnings = ((Number) rawReferral).doubleValue();
                } else {
                    Object rawVerified = snapshot.child("verifiedReferrals").getValue();
                    int verified = (rawVerified instanceof Number) ? ((Number) rawVerified).intValue() : 0;
                    if (verified <= 0) currentUser.referralEarnings = 0.0;
                }

                currentUser.v2ActiveDays = (int) UserDataSanitizer.getLongSafe(snapshot, "v2ActiveDays", currentUser.v2ActiveDays);

                // Boost state
                currentUser.dailyBoostCount = (int) UserDataSanitizer.getLongSafe(snapshot, "dailyBoostCount", currentUser.dailyBoostCount);
                currentUser.boostExpiresAt = UserDataSanitizer.getLongSafe(snapshot, "boostExpiresAt", currentUser.boostExpiresAt);

                // Session timing - safe Long/Double coercion (a stored Double here, however it
                // got there, would otherwise silently fail getValue(Long.class) and strand the
                // field at its last value instead of the real one).
                currentUser.sessionStartAt = UserDataSanitizer.getLongSafe(snapshot, "sessionStartAt", currentUser.sessionStartAt);
                currentUser.sessionEndAt = UserDataSanitizer.getLongSafe(snapshot, "sessionEndAt", currentUser.sessionEndAt);
                Boolean sessActive = snapshot.child("isSessionActive").getValue(Boolean.class);
                if (sessActive != null) currentUser.isSessionActive = sessActive;
                currentUser.sessionEffectiveRate = UserDataSanitizer.getDoubleSafe(snapshot, "sessionEffectiveRate", currentUser.sessionEffectiveRate);
                currentUser.lastSettledSessionStartTime = UserDataSanitizer.getLongSafe(snapshot, "lastSettledSessionStartTime", currentUser.lastSettledSessionStartTime);

                // Last active timestamp + inactivity nudge tracking
                currentUser.lastActive = UserDataSanitizer.getLongSafe(snapshot, "lastActiveAt", currentUser.lastActive);
                currentUser.lastInactivityNotifAt = UserDataSanitizer.getLongSafe(snapshot, "lastInactivityNotifAt", currentUser.lastInactivityNotifAt);

                Object rawVerifiedRefs = snapshot.child("verifiedReferrals").getValue();
                if (rawVerifiedRefs == null) {
                    rawVerifiedRefs = snapshot.child("verified_referrals").getValue();
                }
                if (rawVerifiedRefs == null) {
                    rawVerifiedRefs = snapshot.child("referralCount").getValue();
                }
                if (rawVerifiedRefs != null) {
                    currentUser.verifiedReferrals = (int) UserDataSanitizer.coerceLong(rawVerifiedRefs, currentUser.verifiedReferrals);
                }

                // Trust Circle: count verified members (max 5).
                int trustCount = 0;
                DataSnapshot trustSnap = snapshot.child("trustCircle");
                if (trustSnap.exists()) {
                    for (DataSnapshot member : trustSnap.getChildren()) {
                        Boolean mVerified = member.child("verified").getValue(Boolean.class);
                        if (mVerified != null && mVerified) trustCount++;
                    }
                }
                currentUser.trustCircleCount = Math.min(5, trustCount);

                // Instant Referral-Join Highlight banner data (newest first).
                List<ReferralJoin> joins = new ArrayList<>();
                DataSnapshot joinsSnap = snapshot.child("recentReferralJoins");
                if (joinsSnap.exists()) {
                    for (DataSnapshot joinSnap : joinsSnap.getChildren()) {
                        ReferralJoin join = new ReferralJoin();
                        join.pushId = joinSnap.getKey();
                        String iu = joinSnap.child("inviteeUid").getValue(String.class);
                        if (iu != null) join.inviteeUid = iu;
                        String iun = joinSnap.child("inviteeUsername").getValue(String.class);
                        if (iun != null) join.inviteeUsername = iun;
                        Long jt = joinSnap.child("joinedAt").getValue(Long.class);
                        if (jt != null) join.joinedAt = jt;
                        Boolean sn = joinSnap.child("seen").getValue(Boolean.class);
                        join.seen = sn != null && sn;
                        joins.add(join);
                    }
                    java.util.Collections.sort(joins, (a, b) -> Long.compare(b.joinedAt, a.joinedAt));
                }
                currentUser.recentReferralJoins = joins;

                Boolean emailVerified = snapshot.child("emailVerified").getValue(Boolean.class);
                boolean isVerified = (emailVerified != null && emailVerified);
                com.google.firebase.auth.FirebaseUser fbUser = com.google.firebase.auth.FirebaseAuth.getInstance().getCurrentUser();
                if (fbUser != null && fbUser.isEmailVerified()) {
                    isVerified = true;
                    if (!Boolean.TRUE.equals(emailVerified) && !TextUtils.isEmpty(currentUser.uid)) {
                        EmailVerificationHelper.syncVerifiedToDatabase(null, currentUser.uid);
                    }
                }
                currentUser.emailVerified = isVerified;

                Boolean isBanned = snapshot.child("isBanned").getValue(Boolean.class);
                currentUser.isBanned = (isBanned != null && isBanned);

                Boolean multiAccount = snapshot.child("multiAccountFlag").getValue(Boolean.class);
                currentUser.multiAccountFlag = (multiAccount != null && multiAccount);

                // Notification preferences (server source of truth)
                DataSnapshot prefsSnap = snapshot.child("notificationPrefs");
                if (prefsSnap.exists()) {
                    currentUser.notificationPrefs.clear();
                    for (DataSnapshot prefSnap : prefsSnap.getChildren()) {
                        String key = prefSnap.getKey();
                        Boolean val = prefSnap.getValue(Boolean.class);
                        if (key != null && val != null) {
                            currentUser.notificationPrefs.put(key, val);
                        }
                    }
                }

                notifyUserDataChanged();
            }

            @Override
            public void onCancelled(@NonNull DatabaseError error) {
                Log.e("LynxFirebase", "User listener cancelled: " + error.getMessage());
            }
        };
        userRef.addValueEventListener(userValueListener);
    }

    private void attachConfigListener() {
        configRef = FirebaseDatabase.getInstance().getReference("config").child("network");
        configValueListener = new ValueEventListener() {
            @Override
            public void onDataChange(@NonNull DataSnapshot snapshot) {
                if (snapshot.exists()) {
                    // getValue(Double.class) returns null (not a coerced value) if this field
                    // was ever written as a Long/Integer, which would otherwise silently leave
                    // baseRate at its previous/default value and compute 0.00 LYX sessions.
                    double rate = UserDataSanitizer.getDoubleSafe(snapshot, "baseRate", Double.NaN);
                    if (!Double.isNaN(rate) && rate > 0) currentConfig.baseRate = rate;

                    currentConfig.currentUsersCount = UserDataSanitizer.getLongSafe(snapshot, "currentUsersCount", currentConfig.currentUsersCount);
                    currentConfig.nextHalvingAt = UserDataSanitizer.getLongSafe(snapshot, "nextHalvingAt", currentConfig.nextHalvingAt);
                    currentConfig.ambassadorSquadCap = (int) UserDataSanitizer.getLongSafe(snapshot, "ambassadorSquadCap", currentConfig.ambassadorSquadCap);
                    currentConfig.standardSquadCap = (int) UserDataSanitizer.getLongSafe(snapshot, "standardSquadCap", currentConfig.standardSquadCap);
                }
                notifyConfigChanged();
            }

            @Override
            public void onCancelled(@NonNull DatabaseError error) {
                Log.e("LynxFirebase", "Config listener cancelled: " + error.getMessage());
            }
        };
        configRef.addValueEventListener(configValueListener);
    }

    private synchronized void detachUserListener() {
        if (userRef != null && userValueListener != null) {
            userRef.removeEventListener(userValueListener);
            userValueListener = null;
        }
    }

    public synchronized void addUserDataListener(@NonNull UserDataListener listener) {
        if (!userDataListeners.contains(listener)) {
            userDataListeners.add(listener);
            listener.onUserDataChanged(currentUser);
        }
    }

    public synchronized void removeUserDataListener(@NonNull UserDataListener listener) {
        userDataListeners.remove(listener);
    }

    public synchronized void addConfigListener(@NonNull NetworkConfigListener listener) {
        if (!configListeners.contains(listener)) {
            configListeners.add(listener);
            listener.onNetworkConfigChanged(currentConfig);
        }
    }

    public synchronized void removeConfigListener(@NonNull NetworkConfigListener listener) {
        configListeners.remove(listener);
    }

    public void notifyUserDataChanged() {        mainHandler.post(() -> {
            synchronized (UserRepository.this) {
                for (UserDataListener listener : userDataListeners) {
                    listener.onUserDataChanged(currentUser);
                }
            }
        });
    }

    private void notifyConfigChanged() {
        mainHandler.post(() -> {
            synchronized (UserRepository.this) {
                for (NetworkConfigListener listener : configListeners) {
                    listener.onNetworkConfigChanged(currentConfig);
                }
            }
        });
    }

    @NonNull
    public UserProfile getCurrentUser() {
        return currentUser;
    }

    /**
     * Update lastInactivityNotifAt locally and persist to RTDB.
     */
    public void setLastInactivityNotifAt(long timestampMs) {
        currentUser.lastInactivityNotifAt = timestampMs;
        if (userRef != null) {
            userRef.child("lastInactivityNotifAt").setValue(timestampMs);
        }
    }

    /**
     * Update notificationPrefs locally and persist to RTDB.
     */
    public void setNotificationPrefs(Map<String, Boolean> prefs) {
        currentUser.notificationPrefs.clear();
        currentUser.notificationPrefs.putAll(prefs);
        if (userRef != null) {
            userRef.child("notificationPrefs").setValue(prefs);
        }
    }

    /**
     * Update a single notification preference locally and persist to RTDB.
     */
    public void setNotificationPref(String key, boolean value) {
        currentUser.notificationPrefs.put(key, value);
        if (userRef != null) {
            userRef.child("notificationPrefs").child(key).setValue(value);
        }
    }

    /**
     * Activates the 2x rate boost: the single write path for boostExpiresAt, called from
     * BOTH HomeFragment's and MiningFragment's rewarded-ad onRewardEarned callbacks so the
     * value is always server-time-correct and both screens' existing UserDataListener
     * subscribers react immediately (no per-fragment duplicate activation logic, which is
     * exactly how MiningFragment's boost button used to silently never set this field at all).
     */
    public void activateAd2xBoost(@NonNull Context context) {
        long serverNow = AntiCheatValidator.getInstance(context).getServerTime();
        long newExpiry = BoostActivator.computeNewExpiry(serverNow);
        currentUser.boostExpiresAt = newExpiry;
        if (userRef != null) {
            userRef.child("boostExpiresAt").setValue(newExpiry);
        }
        notifyUserDataChanged();
    }

    /**
     * Update lastActiveAt locally and persist to RTDB.
     */
    public void setLastActiveAt(long timestampMs) {
        currentUser.lastActive = timestampMs;
        if (userRef != null) {
            userRef.child("lastActiveAt").setValue(timestampMs);
        }
    }

    @NonNull
    public NetworkConfig getCurrentConfig() {
        return currentConfig;
    }

    /** Full "0x"+40-hex deterministic Node ID derived from the current user's uid. */
    public String getNodeHexId() {
        return NodeIdUtils.generateHexNodeId(currentUser.uid);
    }

    /** Short display form ("0x3F8A...B712") of {@link #getNodeHexId()}. */
    public String getShortNodeHexId() {
        return NodeIdUtils.formatShortHexId(getNodeHexId());
    }

    public interface SessionStartCallback {
        /** settledLyx is 0.0 when there was no previous uncredited session to settle. */
        void onStarted(long newSessionStartAt, long newSessionEndAt, double settledLyx);
        void onError(Exception e);
    }

    /**
     * Single atomic entry point for starting a new 24h Cloud Session, shared by HomeFragment
     * and MiningFragment so the settle-before-overwrite fix lives in exactly one place. Inside
     * one runTransaction on /users/{uid}: if a previous session exists and hasn't already been
     * settled (needsSettlement), its accrued LYX (computed from the RATE STORED when THAT
     * session started, not the caller's current rate) is credited to totalcoins/seasonCoins
     * before the new session fields are written - closing the bug where starting a new
     * session silently discarded the previous session's earned balance.
     */
    public void startNewCloudSession(@NonNull Context context, double currentEffectiveRatePerHour,
                                      @NonNull SessionStartCallback callback) {
        FirebaseUser fuser = FirebaseAuth.getInstance().getCurrentUser();
        if (fuser == null) {
            callback.onError(new IllegalStateException("Not signed in"));
            return;
        }
        String uid = fuser.getUid();
        DatabaseReference uRef = FirebaseDatabase.getInstance().getReference("users").child(uid);

        AntiCheatValidator.getInstance(context).syncServerOffset(() ->
                uRef.addListenerForSingleValueEvent(new ValueEventListener() {
                    @Override
                    public void onDataChange(@NonNull DataSnapshot snapshot) {
                        long serverNow = AntiCheatValidator.getInstance(context).getServerTime();
                        long newSessionEndAt = serverNow + SessionEarningsCalculator.SESSION_DURATION_MS;

                        long prevStart = UserDataSanitizer.getLongSafe(snapshot, "sessionStartAt", 0L);
                        long lastSettled = UserDataSanitizer.getLongSafe(snapshot, "lastSettledSessionStartTime", 0L);
                        double storedRate = UserDataSanitizer.getDoubleSafe(snapshot, "sessionEffectiveRate", 0.0);

                        double settledLyx = 0.0;
                        boolean settled = false;
                        if (SessionEarningsCalculator.needsSettlement(prevStart, lastSettled)) {
                            double rateForOldSession = storedRate > 0 ? storedRate : currentEffectiveRatePerHour;
                            settledLyx = SessionEarningsCalculator.computeAccruedFromStoredRate(
                                    prevStart, serverNow, SessionEarningsCalculator.SESSION_DURATION_MS,
                                    rateForOldSession, SessionEarningsCalculator.MAX_SESSION_EARNING);
                            settled = true;
                        }

                        Map<String, Object> updates = new HashMap<>();
                        if (settled) {
                            updates.put("lastSettledSessionStartTime", prevStart);
                        }
                        updates.put("sessionStartAt", serverNow);
                        updates.put("sessionEndAt", newSessionEndAt);
                        updates.put("isSessionActive", true);
                        updates.put("sessionEffectiveRate", currentEffectiveRatePerHour);
                        updates.put("lastActive", serverNow);
                        // Legacy session/* mirror - kept in sync for any code still reading it.
                        updates.put("session/sessionStartAt", serverNow);
                        updates.put("session/sessionEndAt", newSessionEndAt);
                        updates.put("session/isSessionActive", true);

                        final double finalSettledLyx = settledLyx;
                        final boolean finalSettled = settled;
                        final long finalPrevStart = prevStart;
                        uRef.updateChildren(updates, (error, ref) -> {
                            if (error != null) {
                                callback.onError(error.toException());
                                return;
                            }
                            if (finalSettledLyx > 0) {
                                try {
                                    WalletManager.getInstance(context).addTokens(
                                            finalSettledLyx, "session", "Completed 24h Session");
                                } catch (Exception ignored) {}
                                currentUser.balance += finalSettledLyx;
                                currentUser.seasonCoins += finalSettledLyx;
                            }
                            currentUser.sessionStartAt = serverNow;
                            currentUser.sessionEndAt = newSessionEndAt;
                            currentUser.isSessionActive = true;
                            currentUser.sessionEffectiveRate = currentEffectiveRatePerHour;
                            if (finalSettled) {
                                currentUser.lastSettledSessionStartTime = finalPrevStart;
                            }
                            notifyUserDataChanged();
                            callback.onStarted(serverNow, newSessionEndAt, finalSettledLyx);
                        });
                    }

                    @Override
                    public void onCancelled(@NonNull DatabaseError error) {
                        callback.onError(error.toException());
                    }
                }));
    }

    /** Dismisses one referral-join highlight banner entry (flips its seen flag server-side). */
    public void markReferralJoinSeen(@NonNull String pushId) {
        if (TextUtils.isEmpty(currentUser.uid)) return;
        FirebaseDatabase.getInstance().getReference("users").child(currentUser.uid)
                .child("recentReferralJoins").child(pushId).child("seen").setValue(true);
        for (ReferralJoin join : currentUser.recentReferralJoins) {
            if (pushId.equals(join.pushId)) {
                join.seen = true;
                break;
            }
        }
    }

    // ============================================
    // Centralized Sharing & Formatting Helpers
    // ============================================

    public static String formatPoints(double points) {
        NumberFormat nf = NumberFormat.getNumberInstance(Locale.US);
        nf.setMinimumFractionDigits(2);
        nf.setMaximumFractionDigits(2);
        return nf.format(points);
    }

    public static void copyToClipboard(@NonNull Context context, @NonNull String label, @NonNull String text) {
        ClipboardManager cm = (ClipboardManager) context.getSystemService(Context.CLIPBOARD_SERVICE);
        if (cm != null) {
            cm.setPrimaryClip(ClipData.newPlainText(label, text));
            Toast.makeText(context, label + " copied to clipboard", Toast.LENGTH_SHORT).show();
        }
    }

    /**
     * Dual-sided referral share with native Android Share Sheet.
     */
    public static void shareReferral(@NonNull Activity activity, @NonNull String referralCode) {
        String msg = "Join Lynx Network with my code " + referralCode + " to claim +1 Bonus Squad Boost on Day 1!\n\n"
                + "Earn daily loyalty points and compete in monthly season leaderboards:\n"
                + "https://play.google.com/store/apps/details?id=network.lynx.app";
        Intent intent = new Intent(Intent.ACTION_SEND);
        intent.setType("text/plain");
        intent.putExtra(Intent.EXTRA_SUBJECT, "Join Lynx Network");
        intent.putExtra(Intent.EXTRA_TEXT, msg);
        activity.startActivity(Intent.createChooser(intent, "Invite Friends via"));
    }

    /**
     * Shareable proof card: Share My Streak.
     */
    public static void shareStreak(@NonNull Activity activity, int streakDays, @NonNull String referralCode) {
        String msg = "I'm on a " + streakDays + "-day streak on Lynx Network!\n\n"
                + "Join with my code " + referralCode + " to claim your starter bonus and join the active Season:\n"
                + "https://play.google.com/store/apps/details?id=network.lynx.app";
        Intent intent = new Intent(Intent.ACTION_SEND);
        intent.setType("text/plain");
        intent.putExtra(Intent.EXTRA_SUBJECT, "My Lynx Streak");
        intent.putExtra(Intent.EXTRA_TEXT, msg);
        activity.startActivity(Intent.createChooser(intent, "Share My Streak"));
    }

    /**
     * Shareable proof card: Share My Rank.
     */
    public static void shareRank(@NonNull Activity activity, int rank, @NonNull String referralCode) {
        String msg = "I am currently ranked #" + rank + " on the Lynx Network Season Leaderboard!\n\n"
                + "Use my code " + referralCode + " for a +1 Bonus Squad Boost this Season:\n"
                + "https://play.google.com/store/apps/details?id=network.lynx.app";
        Intent intent = new Intent(Intent.ACTION_SEND);
        intent.setType("text/plain");
        intent.putExtra(Intent.EXTRA_SUBJECT, "My Lynx Season Rank");
        intent.putExtra(Intent.EXTRA_TEXT, msg);
        activity.startActivity(Intent.createChooser(intent, "Share My Rank"));
    }

    /**
     * Generates a deterministic fallback username when the stored username is blank.
     * Prefers the sanitized email prefix before '@'; otherwise uses 'lynx_' + first 6
     * alphanumeric chars of the uid. Result is lowercased and trimmed to 3-20 chars.
     */
    public static String generateFallbackUsername(@Nullable String email, @NonNull String uid) {
        String candidate = null;
        if (!TextUtils.isEmpty(email)) {
            int at = email.indexOf('@');
            String prefix = at > 0 ? email.substring(0, at) : email;
            candidate = sanitizeUsername(prefix);
        }
        if (TextUtils.isEmpty(candidate)) {
            String cleanUid = uid.replaceAll("[^A-Za-z0-9]", "");
            candidate = "lynx_" + (cleanUid.length() >= 6 ? cleanUid.substring(0, 6) : cleanUid);
        }
        candidate = candidate.toLowerCase(Locale.US);
        if (candidate.length() > 20) {
            candidate = candidate.substring(0, 20);
        }
        // Ensure minimum length of 3 by padding with uid tail.
        while (candidate.length() < 3 && !uid.isEmpty()) {
            candidate = candidate + uid.substring(uid.length() - 1);
            uid = uid.substring(0, Math.max(0, uid.length() - 1));
        }
        return candidate;
    }

    /**
     * Calculates the real-time pending session rewards accumulated so far
     * during an active 24-hour mining/rewards session.
     */
    public double getLiveSessionAccrued(@Nullable Context context) {
        Context ctx = context != null ? context : appContext;
        Context accCtx = ctx != null ? ctx : appContext;
        // sessionEndAt/sessionStartAt are server timestamps - comparing them against the
        // device's raw clock let clock drift disagree with every other boost/session check
        // (computeCurrentEffectiveRate, updateSessionStateUI, claimSessionRewards all use
        // server time for the identical fields).
        long serverNow = accCtx != null
                ? AntiCheatValidator.getInstance(accCtx).getServerTime() : System.currentTimeMillis();
        long remaining = 0;
        if (ctx != null) {
            try {
                long dailyRemaining = DailyMiningActivationManager.getInstance(ctx).getSessionRemainingMs();
                long syncRemaining = MiningSyncManager.getInstance(ctx).getRemainingTime();
                long userRemaining = (currentUser != null && currentUser.isSessionActive && currentUser.sessionEndAt > serverNow)
                        ? (currentUser.sessionEndAt - serverNow) : 0;
                remaining = Math.max(syncRemaining, Math.max(dailyRemaining, userRemaining));
            } catch (Exception ignored) {}
        }
        if (remaining <= 0 && currentUser != null && currentUser.isSessionActive && currentUser.sessionStartAt > 0) {
            long elapsed = serverNow - currentUser.sessionStartAt;
            if (elapsed > 0 && elapsed < 24 * 3600 * 1000L) {
                remaining = 24 * 3600 * 1000L - elapsed;
            }
        }
        if (remaining <= 0) return 0.0;

        long sessionMs = 24 * 3600 * 1000L;
        long elapsedMs = Math.min(sessionMs, Math.max(0, sessionMs - remaining));
        if (elapsedMs <= 0) return 0.0;

        // Must match exactly what claimSessionRewards() will actually pay for this session -
        // the rate frozen at session start (sessionEffectiveRate), not a live recompute of
        // today's boosts. Otherwise this live balance ticker drifts from (and can exceed or
        // undershoot) the eventual credited amount whenever a boost activates/expires
        // mid-session - the "sometimes 1000, sometimes 800" symptom.
        if (currentUser != null && currentUser.sessionEffectiveRate > 0) {
            double earned = (elapsedMs / 3_600_000.0) * currentUser.sessionEffectiveRate;
            return Math.max(0.0, Math.min(earned, SessionEarningsCalculator.MAX_SESSION_EARNING));
        }

        double baseRate = EarningFormula.resolveBaseRate(currentConfig);
        boolean ogLegend = currentUser != null && currentUser.isOgLegend;
        int maxSquad = (currentUser != null && currentUser.isAmbassador) ? 50 : 10;
        int activeSquad = Math.max(0, Math.min(maxSquad, currentUser != null ? currentUser.verifiedReferrals : 0));
        double squadBoost = activeSquad * EarningFormula.SQUAD_BOOST_PER_MEMBER;
        double trustCircleBoost = getTrustCircleBoost();
        boolean ad2xActive = currentUser != null && EarningFormula.isAd2xActive(currentUser.boostExpiresAt, serverNow);
        double milestoneMult = 1.0;
        if (accCtx != null) {
            milestoneMult = DailyBoostMilestoneManager.getInstance(accCtx).getMultiplier(accCtx, serverNow);
        }
        double effectiveRatePerHour = EarningFormula.calculateEffectiveRate(
                baseRate, ogLegend, trustCircleBoost, squadBoost, ad2xActive) * milestoneMult;
        double earned = effectiveRatePerHour * (elapsedMs / (3600.0 * 1000.0));
        return Math.max(0.0, Math.min(earned, SessionEarningsCalculator.MAX_SESSION_EARNING));
    }

    /** Trust Circle rate bonus: +4% per verified member, capped at +20% (5 members). */
    public double getTrustCircleBoost() {
        if (currentUser == null) return 0.0;
        int members = Math.max(0, Math.min(5, currentUser.trustCircleCount));
        return members * 0.04;
    }

    /** Whether the Trust Circle feature is unlocked (needs >= 3 active days). */
    public boolean isTrustCircleUnlocked() {
        return currentUser != null && currentUser.v2ActiveDays >= 3;
    }

    public double getLiveSessionAccrued() {
        return getLiveSessionAccrued(null);
    }

    /**
     * Returns current season coins including real-time active session accrual.
     */
    public double getLiveSeasonCoins(@Nullable Context context) {
        return (currentUser != null ? currentUser.seasonCoins : 0.0) + getLiveSessionAccrued(context);
    }

    public double getLiveSeasonCoins() {
        return getLiveSeasonCoins(null);
    }

    /**
     * Returns lifetime total balance including real-time active session accrual.
     * Guarantees Lifetime Balance >= (Season 1 Legacy Vault + Season 2 Active).
     */
    public double getLiveLifetimeBalance(@Nullable Context context) {
        double currentCoins = currentUser != null ? currentUser.balance : 0.0;
        double legacy = currentUser != null ? currentUser.legacyTotalCoins : 0.0;
        double season = currentUser != null ? currentUser.seasonCoins : 0.0;
        double lifetimeBase = Math.max(currentCoins, legacy + season);
        return lifetimeBase + getLiveSessionAccrued(context);
    }

    public double getLiveLifetimeBalance() {
        return getLiveLifetimeBalance(null);
    }

    private static String sanitizeUsername(String input) {
        if (TextUtils.isEmpty(input)) return "";
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < input.length(); i++) {
            char c = input.charAt(i);
            if (Character.isLetterOrDigit(c) || c == '_') {
                sb.append(c);
            }
        }
        return sb.toString();
    }
}
