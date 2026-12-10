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
        /** Base part of the session rate (0 = session started before the base/bonus split). */
        public double sessionBaseRate = 0.0;
        public double sessionBonusCap = 0.0;
        /** Base LYX cap stored at session start (halving-aware); 0 = pre-halving 500. */
        public double sessionBaseCap = 0.0;
        /** Verified referrals mining right now (counted at session start). */
        public int activeReferrals = 0;
        /** Mid-session 2x windows the server added (economy.js addBoostSegment): {from, to, extraRate}. */
        public final List<double[]> sessionBoostSegments = new ArrayList<>();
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
        public int usernameEditCount = 0;
        public boolean autoAssignedUsername = false;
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
        public long nextHalvingAt = 10_000L;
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
    // True once the /users/{uid} listener has delivered at least one snapshot for activeUid,
    // i.e. currentUser's session fields are real server data rather than zero defaults.
    private volatile boolean userDataLoaded = false;
    private long lastActiveSyncSentAt = 0L;
    private static final long LAST_ACTIVE_THROTTLE_MS = 10 * 60 * 1000L;
    // Session start times whose settlement transaction is currently in flight (per process),
    // so a per-second UI timer can't stack duplicate reads/transactions for the same session.
    private final java.util.Set<Long> settlementsInFlight =
            java.util.Collections.synchronizedSet(new java.util.HashSet<>());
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
        userDataLoaded = false;
        lastActiveSyncSentAt = 0L;
        currentUser.uid = "";
        currentUser.streakCount = 0;
        currentUser.lastStreakReward = 0.0;
        currentUser.lastStreakClaimAt = 0L;
        // Previous account's money/session state must not show for the next account.
        currentUser.balance = 0.0;
        currentUser.seasonCoins = 0.0;
        currentUser.sessionStartAt = 0L;
        currentUser.sessionEndAt = 0L;
        currentUser.isSessionActive = false;
        currentUser.sessionEffectiveRate = 0.0;
        currentUser.sessionBaseRate = 0.0;
        currentUser.sessionBonusCap = 0.0;
        currentUser.sessionBaseCap = 0.0;
        currentUser.activeReferrals = 0;
        currentUser.lastSettledSessionStartTime = 0L;
        currentUser.boostExpiresAt = 0L;
        currentUser.usernameEditCount = 0;
        currentUser.autoAssignedUsername = false;
        currentUser.recentReferralJoins.clear();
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
            userDataLoaded = false;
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

                currentUser.usernameEditCount = (int) UserDataSanitizer.getLongSafe(snapshot, "usernameEditCount", 0L);
                currentUser.autoAssignedUsername = Boolean.TRUE.equals(
                        snapshot.child("autoAssignedUsername").getValue(Boolean.class));

                String name = snapshot.child("username").getValue(String.class);
                if (name != null && !name.trim().isEmpty()) {
                    currentUser.username = name.trim();
                } else {
                    String fallback = generateFallbackUsername(mail, uid);
                    currentUser.username = fallback;
                    currentUser.autoAssignedUsername = true;
                    if (userRef != null) {
                        userRef.child("username").setValue(fallback);
                        userRef.child("autoAssignedUsername").setValue(true);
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
                if (!Double.isNaN(legacyValue) && legacyValue > 0) {
                    currentUser.legacyTotalCoins = legacyValue;
                } else if (!Double.isNaN(coinsValue) && coinsValue > 50000.0) {
                    double sVal = UserDataSanitizer.getDoubleSafe(snapshot, "seasonCoins", 0.0);
                    currentUser.legacyTotalCoins = Math.max(0.0, coinsValue - sVal);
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
                currentUser.sessionBaseRate = UserDataSanitizer.getDoubleSafe(snapshot, "sessionBaseRate", 0.0);
                currentUser.sessionBonusCap = UserDataSanitizer.getDoubleSafe(snapshot, "sessionBonusCap", 0.0);
                currentUser.sessionBaseCap = UserDataSanitizer.getDoubleSafe(snapshot, "sessionBaseCap", 0.0);
                currentUser.activeReferrals = (int) UserDataSanitizer.getLongSafe(snapshot, "activeReferrals", 0L);
                currentUser.lastSettledSessionStartTime = UserDataSanitizer.getLongSafe(snapshot, "lastSettledSessionStartTime", currentUser.lastSettledSessionStartTime);
                currentUser.sessionBoostSegments.clear();
                for (DataSnapshot seg : snapshot.child("sessionBoostSegments").getChildren()) {
                    double from = UserDataSanitizer.getDoubleSafe(seg, "from", 0.0);
                    double to = UserDataSanitizer.getDoubleSafe(seg, "to", 0.0);
                    double extra = UserDataSanitizer.getDoubleSafe(seg, "extra", 0.0);
                    if (to > from && extra > 0) currentUser.sessionBoostSegments.add(new double[]{from, to, extra});
                }
                userDataLoaded = true;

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

                // Instant Referral-Join Highlight banner data (newest first, deduplicated & local dismiss guard).
                List<ReferralJoin> joins = new ArrayList<>();
                DataSnapshot joinsSnap = snapshot.child("recentReferralJoins");
                if (joinsSnap.exists()) {
                    java.util.Set<String> seenKeys = new java.util.HashSet<>();
                    java.util.Set<String> dismissed = getDismissedReferralJoinIds(uid);
                    java.util.List<DataSnapshot> rawJoins = new ArrayList<>();
                    for (DataSnapshot joinSnap : joinsSnap.getChildren()) rawJoins.add(joinSnap);
                    // Process newest entries first when deduplicating by inviteeUid
                    java.util.Collections.sort(rawJoins, (a, b) -> {
                        long ta = UserDataSanitizer.getLongSafe(a, "joinedAt", 0L);
                        long tb = UserDataSanitizer.getLongSafe(b, "joinedAt", 0L);
                        return Long.compare(tb, ta);
                    });
                    for (DataSnapshot joinSnap : rawJoins) {
                        ReferralJoin join = new ReferralJoin();
                        join.pushId = joinSnap.getKey() != null ? joinSnap.getKey() : "";
                        String iu = joinSnap.child("inviteeUid").getValue(String.class);
                        if (iu != null) join.inviteeUid = iu;
                        String dedupKey = !join.inviteeUid.isEmpty() ? ("u:" + join.inviteeUid) : ("p:" + join.pushId);
                        if (seenKeys.contains(dedupKey)) continue;
                        seenKeys.add(dedupKey);
                        String iun = joinSnap.child("inviteeUsername").getValue(String.class);
                        if (iun != null) join.inviteeUsername = iun;
                        Long jt = joinSnap.child("joinedAt").getValue(Long.class);
                        if (jt != null) join.joinedAt = jt;
                        Boolean sn = joinSnap.child("seen").getValue(Boolean.class);
                        join.seen = (sn != null && sn)
                                || dismissed.contains(join.pushId)
                                || (!join.inviteeUid.isEmpty() && dismissed.contains(join.inviteeUid));
                        joins.add(join);
                    }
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

                // Auto-credit a 24h session that ended while the app was closed / in the
                // background (or on another device). Cheap no-op when nothing is due.
                if (appContext != null) {
                    settleExpiredSessionIfDue(appContext, null);
                }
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
                    // An admin-set nextHalvingAt wins; otherwise derive it from the real user count
                    // (the old 1,000,000 default didn't match the 10k/50k/250k halving tiers).
                    long explicitHalving = UserDataSanitizer.getLongSafe(snapshot, "nextHalvingAt", 0L);
                    currentConfig.nextHalvingAt = explicitHalving > currentConfig.currentUsersCount
                            ? explicitHalving : EarningFormula.nextHalvingThreshold(currentConfig.currentUsersCount);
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

    public void notifyUserDataChanged() {
        if (appContext != null && userDataLoaded) {
            try {
                LynxWidgetProvider.saveState(appContext, getLiveLifetimeBalance(appContext),
                        resolveSessionEnd(currentUser.sessionStartAt, currentUser.sessionEndAt),
                        getSessionRemainingMs(appContext) > 0);
            } catch (Exception ignored) {}
        }
        mainHandler.post(() -> {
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
     * Mirrors a boost expiry the server just granted (recordBoostAd / flip / spin / shop) so
     * every screen reacts before the realtime listener delivers the same value.
     */
    public void applyServerBoostExpiry(long boostExpiresAt) {
        if (boostExpiresAt > currentUser.boostExpiresAt) {
            currentUser.boostExpiresAt = boostExpiresAt;
            notifyUserDataChanged();
        }
    }

    /**
     * Update lastActiveAt locally and persist to RTDB (throttled to once per 10 minutes
     * to prevent full /users/{uid} listener re-downloads on every resume/API call).
     */
    public void setLastActiveAt(long timestampMs) {
        setLastActiveAt(timestampMs, false);
    }

    public void setLastActiveAt(long timestampMs, boolean force) {
        long safeTs = timestampMs > 0 ? timestampMs : System.currentTimeMillis();
        currentUser.lastActive = safeTs;
        if (!force && lastActiveSyncSentAt > 0L && (safeTs - lastActiveSyncSentAt) < LAST_ACTIVE_THROTTLE_MS) {
            return;
        }
        lastActiveSyncSentAt = safeTs;
        if (userRef != null) {
            userRef.child("lastActiveAt").setValue(safeTs);
        }
        String uid = currentUser.uid;
        if (uid == null || uid.isEmpty()) {
            FirebaseUser fuser = FirebaseAuth.getInstance().getCurrentUser();
            if (fuser != null) uid = fuser.getUid();
        }
        if (uid != null && !uid.isEmpty()) {
            FirebaseDatabase.getInstance().getReference("publicProfiles")
                    .child(uid)
                    .child("lastActive")
                    .setValue(safeTs)
                    .addOnFailureListener(e -> Log.w(TAG, "publicProfiles.lastActive sync deferred: " + e.getMessage()));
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
     * Starts a new 24h Cloud Session on the server (economy.js startSession). The server
     * settles any unpaid previous session, computes the session rate from server data and
     * writes the session fields; the realtime user listener then reflects them here.
     * The rate argument is display-only and ignored by the server.
     */
    public void startNewCloudSession(@NonNull Context context, double ignoredDisplayRate,
                                      @NonNull SessionStartCallback callback) {
        if (FirebaseAuth.getInstance().getCurrentUser() == null) {
            callback.onError(new IllegalStateException("Not signed in"));
            return;
        }
        Context appCtx = context.getApplicationContext();
        EconomyApi.call("startSession", new EconomyApi.Callback() {
            @Override
            public void onSuccess(@NonNull Map<String, Object> r) {
                long start = EconomyApi.l(r, "sessionStartAt");
                long end = EconomyApi.l(r, "sessionEndAt");
                double settled = EconomyApi.d(r, "settledLyx");
                currentUser.sessionStartAt = start;
                currentUser.sessionEndAt = end;
                currentUser.isSessionActive = true;
                currentUser.sessionEffectiveRate = EconomyApi.d(r, "rate");
                SessionStartGuide.pendingComeback = EconomyApi.b(r, "comebackBoost");
                setLastActiveAt(Math.max(start, System.currentTimeMillis()), true);
                if (settled > 0) {
                    try { WalletManager.getInstance(appCtx).refreshBalance(); } catch (Exception ignored) {}
                    try { AnalyticsManager.getInstance(appCtx).logSessionClaim(settled); } catch (Exception ignored) {}
                }
                notifyUserDataChanged();
                callback.onStarted(start, end, settled);
            }

            @Override
            public void onError(@NonNull String message) {
                callback.onError(new Exception(message));
            }
        });
    }

    /** Callback for {@link #settleExpiredSessionIfDue}; always delivered on the main thread. */
    public interface SessionSettlementCallback {
        /** creditedLyx > 0 only when THIS call credited the session (exactly-once). */
        void onSettled(long sessionStartAt, double creditedLyx);
    }

    /**
     * Server-time remaining ms of the current 24h session. Once the /users/{uid} snapshot has
     * loaded, the stored sessionEndAt is the ONLY source of truth; the local caches are only
     * a cold-start fallback.
     */
    public long getSessionRemainingMs(@Nullable Context context) {
        Context ctx = context != null ? context : appContext;
        long serverNow = ctx != null
                ? AntiCheatValidator.getInstance(ctx).getServerTime() : System.currentTimeMillis();
        if (userDataLoaded) {
            if (!currentUser.isSessionActive || currentUser.sessionStartAt <= 0) return 0L;
            long end = resolveSessionEnd(currentUser.sessionStartAt, currentUser.sessionEndAt);
            return Math.max(0L, Math.min(end - serverNow, SessionEarningsCalculator.SESSION_DURATION_MS));
        }
        if (ctx == null) return 0L;
        try {
            long dailyRemaining = DailyMiningActivationManager.getInstance(ctx).getSessionRemainingMs();
            long syncRemaining = MiningSyncManager.getInstance(ctx).getRemainingTime();
            return Math.min(SessionEarningsCalculator.SESSION_DURATION_MS, Math.max(syncRemaining, dailyRemaining));
        } catch (Exception e) {
            return 0L;
        }
    }

    public boolean isSessionCurrentlyActive(@Nullable Context context) {
        return getSessionRemainingMs(context) > 0;
    }

    private static long resolveSessionEnd(long start, long end) {
        return end > 0 ? end : start + SessionEarningsCalculator.SESSION_DURATION_MS;
    }

    /** True when the stored session has ended (server time) and has not been credited yet. */
    private static boolean isSessionDueForSettlement(long start, long end, long lastSettled, long serverNow) {
        return start > 0 && start > lastSettled
                && SessionEarningsCalculator.needsSettlement(start, lastSettled)
                && serverNow >= resolveSessionEnd(start, end);
    }

    private volatile long lastUncachedSettleCheckMs = 0L;

    /**
     * Asks the server to credit a finished 24h session (economy.js settleSession). Safe to call
     * as often as you like (UI timer, user snapshot, workers): it no-ops locally unless the
     * cached session has ended unsettled, and the server credits each session exactly once.
     */
    public void settleExpiredSessionIfDue(@NonNull Context context,
                                          @Nullable SessionSettlementCallback callback) {
        FirebaseUser fuser = FirebaseAuth.getInstance().getCurrentUser();
        if (fuser == null) return;
        String uid = fuser.getUid();
        Context appCtx = context.getApplicationContext();

        long key;
        if (userDataLoaded && uid.equals(currentUser.uid)) {
            long serverNow = AntiCheatValidator.getInstance(appCtx).getServerTime();
            if (!isSessionDueForSettlement(currentUser.sessionStartAt, currentUser.sessionEndAt,
                    currentUser.lastSettledSessionStartTime, serverNow)) {
                return;
            }
            key = currentUser.sessionStartAt;
        } else {
            // No cached user data (e.g. offline at startup): check at most every 30s.
            long nowMs = android.os.SystemClock.elapsedRealtime();
            if (nowMs - lastUncachedSettleCheckMs < 30_000L) return;
            lastUncachedSettleCheckMs = nowMs;
            key = -1L;
        }
        if (!settlementsInFlight.add(key)) return;

        EconomyApi.call("settleSession", new EconomyApi.Callback() {
            @Override
            public void onSuccess(@NonNull Map<String, Object> r) {
                settlementsInFlight.remove(key);
                double credited = EconomyApi.d(r, "credited");
                long start = EconomyApi.l(r, "sessionStartAt");
                if (start > 0 && uid.equals(currentUser.uid)) {
                    currentUser.lastSettledSessionStartTime = start;
                    currentUser.isSessionActive = false;
                }
                if (credited > 0) {
                    try { WalletManager.getInstance(appCtx).refreshBalance(); } catch (Exception ignored) {}
                    try { AnalyticsManager.getInstance(appCtx).logSessionClaim(credited); } catch (Exception ignored) {}
                    notifySessionCompleteOnce(appCtx, start,
                            resolveSessionEnd(start, currentUser.sessionEndAt), credited);
                    try { SmartNotificationScheduler.onSessionFinished(appCtx); } catch (Exception ignored) {}
                    if (callback != null) callback.onSettled(start, credited);
                }
                notifyUserDataChanged();
            }

            @Override
            public void onError(@NonNull String message) {
                settlementsInFlight.remove(key);
                Log.w(TAG, "Session settlement failed: " + message);
            }
        });
    }

    /**
     * Posts the "session complete" notification when the app itself detected the end (the
     * SessionEndWorker suppresses itself once isSessionActive=false). Guarded per session
     * start so it's never repeated, and skipped for sessions that ended long ago.
     */
    private void notifySessionCompleteOnce(@NonNull Context appCtx, long start, long end, double amount) {
        try {
            SharedPreferences p = appCtx.getSharedPreferences("session_settlement", Context.MODE_PRIVATE);
            if (p.getLong("lastCompleteNotifiedStart", 0L) == start) return;
            p.edit().putLong("lastCompleteNotifiedStart", start).apply();
            long serverNow = AntiCheatValidator.getInstance(appCtx).getServerTime();
            if (serverNow - end > 30L * 60L * 1000L) return;
            SessionNotificationScheduler.cancelSessionEnd(appCtx);
            NotificationHelper.getInstance(appCtx).showSessionComplete(amount);
        } catch (Exception e) {
            Log.w(TAG, "Session complete notification failed", e);
        }
    }

    /** Dismisses one referral-join highlight banner entry (flips its seen flag locally + server-side). */
    public void markReferralJoinSeen(@NonNull String pushId) {
        if (TextUtils.isEmpty(currentUser.uid)) return;
        java.util.Set<String> toPersist = new java.util.HashSet<>();
        toPersist.add(pushId);
        FirebaseDatabase.getInstance().getReference("users").child(currentUser.uid)
                .child("recentReferralJoins").child(pushId).child("seen").setValue(true);
        for (ReferralJoin join : currentUser.recentReferralJoins) {
            if (pushId.equals(join.pushId)) {
                join.seen = true;
                if (!TextUtils.isEmpty(join.inviteeUid)) {
                    toPersist.add(join.inviteeUid);
                }
            } else if (!TextUtils.isEmpty(join.inviteeUid) && toPersist.contains(join.inviteeUid)) {
                join.seen = true;
            }
        }
        persistDismissedReferralJoinIds(currentUser.uid, toPersist);
        notifyUserDataChanged();
    }

    private java.util.Set<String> getDismissedReferralJoinIds(@NonNull String uid) {
        if (appContext == null) return java.util.Collections.emptySet();
        SharedPreferences prefs = appContext.getSharedPreferences("dismissed_referral_joins", Context.MODE_PRIVATE);
        return new java.util.HashSet<>(prefs.getStringSet("seen_" + uid, java.util.Collections.emptySet()));
    }

    private void persistDismissedReferralJoinIds(@NonNull String uid, @NonNull java.util.Set<String> ids) {
        if (appContext == null || ids.isEmpty()) return;
        SharedPreferences prefs = appContext.getSharedPreferences("dismissed_referral_joins", Context.MODE_PRIVATE);
        java.util.Set<String> merged = new java.util.HashSet<>(
                prefs.getStringSet("seen_" + uid, java.util.Collections.emptySet()));
        merged.addAll(ids);
        prefs.edit().putStringSet("seen_" + uid, merged).apply();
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
        // One invite everywhere: banner image + truthful text (ReferralUtils.shareReferralCode).
        ReferralUtils.shareReferralCode(activity, referralCode);
    }

    /**
     * Shareable proof card: Share My Streak.
     */
    public static void shareStreak(@NonNull Activity activity, int streakDays, @NonNull String referralCode) {
        String msg = "I'm on a " + streakDays + "-day streak on Lynx Network\n\n"
                + "Join with my code " + referralCode + " and get 500 LYX after 3 active days:\n"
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
        String msg = "I am currently ranked #" + rank + " on the Lynx Network Season Leaderboard\n\n"
                + "Use my code " + referralCode + " and get 500 LYX after 3 active days:\n"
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
        double[] s = getLiveSessionSplit(context);
        return s[0] + s[1];
    }

    /** True once this session can't earn more (bonus cap and base both reached). */
    public boolean isSessionMaxReached(@Nullable Context context) {
        double[] s = getLiveSessionSplit(context);
        if (currentUser.sessionBaseRate <= 0) return s[0] >= SessionEarningsCalculator.MAX_SESSION_EARNING - 1e-6;
        double cap = currentUser.sessionBonusCap > 0 ? currentUser.sessionBonusCap : SessionEarningsCalculator.SESSION_BONUS_CAP;
        return s[0] >= getSessionBaseCap() - 1e-6 && s[1] >= cap - 1e-6;
    }

    /** True when this session's bonus is capped (only base accrues from here on). */
    public boolean isSessionBonusCapped(@Nullable Context context) {
        if (currentUser.sessionBaseRate <= 0) return false;
        double cap = currentUser.sessionBonusCap > 0 ? currentUser.sessionBonusCap : SessionEarningsCalculator.SESSION_BONUS_CAP;
        return getLiveSessionSplit(context)[1] >= cap - 1e-6;
    }

    public double getSessionBaseRate() { return currentUser.sessionBaseRate; }

    /** This session's base LYX cap: stored at start (halving-aware), else the pre-halving 500. */
    public double getSessionBaseCap() {
        return currentUser.sessionBaseCap > 0 ? currentUser.sessionBaseCap : SessionEarningsCalculator.BASE_SESSION_LYX;
    }

    /** {base, bonus} earned so far this session (same split the server pays at settlement). */
    public double[] getLiveSessionSplit(@Nullable Context context) {
        Context accCtx = context != null ? context : appContext;
        long serverNow = accCtx != null
                ? AntiCheatValidator.getInstance(accCtx).getServerTime() : System.currentTimeMillis();
        long sessionMs = SessionEarningsCalculator.SESSION_DURATION_MS;
        long remaining = getSessionRemainingMs(accCtx);
        long elapsedMs;
        if (remaining > 0) {
            elapsedMs = Math.min(sessionMs, Math.max(0, sessionMs - remaining));
        } else if (userDataLoaded && isSessionDueForSettlement(currentUser.sessionStartAt,
                currentUser.sessionEndAt, currentUser.lastSettledSessionStartTime, serverNow)) {
            // Session has ended but its credit hasn't landed in totalcoins yet: keep showing the
            // full earned amount so the balance never visibly drops at the end of a session.
            // Once settled (lastSettledSessionStartTime == sessionStartAt) this returns 0 and
            // the amount is part of the balance itself - never counted twice.
            long end = resolveSessionEnd(currentUser.sessionStartAt, currentUser.sessionEndAt);
            elapsedMs = Math.min(sessionMs, Math.max(0, end - currentUser.sessionStartAt));
        } else {
            return new double[]{0, 0};
        }
        if (elapsedMs <= 0) return new double[]{0, 0};

        // Must match exactly what settlement will actually pay for this session - the rate
        // frozen at session start (sessionEffectiveRate), not a live recompute of today's boosts.
        // The server always stores the session rate when it starts a session.
        // Sessions without a stored rate (started by an older app version) are settled by the
        // server at its fallback rate (economy.js fallbackSessionRate); mirror it here so the
        // live counter still moves instead of sitting at +0.
        double rate = currentUser.sessionEffectiveRate > 0
                ? currentUser.sessionEffectiveRate : fallbackSessionRate();
        double earned = rate * (elapsedMs / 3_600_000.0);
        // Mid-session boosts, paid on top exactly as economy.js settleInto does.
        long upto = currentUser.sessionStartAt + elapsedMs;
        for (double[] g : currentUser.sessionBoostSegments) {
            double ms = Math.min(g[1], upto) - Math.max(g[0], currentUser.sessionStartAt);
            if (ms > 0) earned += (ms / 3_600_000.0) * g[2];
        }
        return SessionEarningsCalculator.splitBaseBonus(earned, elapsedMs / 3_600_000.0,
                currentUser.sessionBaseRate, currentUser.sessionBaseCap, currentUser.sessionBonusCap);
    }

    /**
     * LYX/hour the running session is earning right now: its locked rate plus any mid-session
     * boost segment covering this moment. 0 when no session is running.
     */
    public double getCurrentSessionRate(@Nullable Context context) {
        if (getSessionRemainingMs(context) <= 0) return 0.0;
        Context ctx = context != null ? context : appContext;
        long now = ctx != null ? AntiCheatValidator.getInstance(ctx).getServerTime() : System.currentTimeMillis();
        double rate = currentUser.sessionEffectiveRate > 0 ? currentUser.sessionEffectiveRate : fallbackSessionRate();
        for (double[] g : currentUser.sessionBoostSegments) {
            if (now >= g[0] && now < g[1]) rate += g[2];
        }
        return rate;
    }

    /** Same as economy.js fallbackSessionRate: base * (1 + OG + trust + squad), no ad 2x. */
    private double fallbackSessionRate() {
        double base = EarningFormula.resolveBaseRate(currentConfig);
        int maxSquad = currentUser.isAmbassador ? 50 : 10;
        double squad = Math.max(0, Math.min(maxSquad, currentUser.verifiedReferrals))
                * EarningFormula.SQUAD_BOOST_PER_MEMBER;
        return EarningFormula.calculateEffectiveRate(base, currentUser.isOgLegend,
                getTrustCircleBoost(), squad, false);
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
