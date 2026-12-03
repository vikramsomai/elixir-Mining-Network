package network.lynx.app;

import android.content.Context;
import android.util.Log;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.google.firebase.auth.FirebaseAuth;
import com.google.firebase.auth.FirebaseUser;
import com.google.firebase.database.DatabaseReference;
import com.google.firebase.database.FirebaseDatabase;
import com.google.firebase.database.ServerValue;

import java.util.HashMap;
import java.util.Map;

/**
 * Server-authoritative LYX utility sinks (Phase 2). LYX is a closed-loop in-app
 * loyalty / progression points balance used for in-app perks & cosmetics only —
 * never a financial instrument or cashout.
 *
 * All deductions run through an atomic RTDB transaction on the user's balance so
 * a client can never mint or double-spend LYX. {@link #validate(ItemType, double, boolean, boolean)}
 * is pure and unit-tested.
 */
public final class EconomySinkManager {

    private static final String TAG = "EconomySinkManager";

    public enum ItemType {
        RATE_BOOST_24H("rate_boost_24h", 50.0, 24L * 60L * 60L * 1000L, false),
        RATE_BOOST_7D("rate_boost_7d", 250.0, 7L * 24L * 60L * 60L * 1000L, false),
        // "Lock LYX to activate a 2x session rate boost" tiers (NetworkFragment) - same
        // diminishing per-day cost curve as the two tiers above (50/day -> ~35.7/day),
        // continuing down to ~20/day at the largest tier.
        RATE_BOOST_14D("rate_boost_14d", 400.0, 14L * 24L * 60L * 60L * 1000L, false),
        RATE_BOOST_30D("rate_boost_30d", 750.0, 30L * 24L * 60L * 60L * 1000L, false),
        RATE_BOOST_90D("rate_boost_90d", 1800.0, 90L * 24L * 60L * 60L * 1000L, false),
        AVATAR_FRAME_FLAME("avatar_frame_flame", 120.0, 0L, true),
        TITLE_BADGE_PIONEER("title_badge_pioneer", 200.0, 0L, true),
        SQUAD_WAR_ENTRY("squad_war_entry", 100.0, 0L, false);

        public final String id;
        public final double cost;
        public final long durationMs;
        public final boolean cosmetic;

        ItemType(String id, double cost, long durationMs, boolean cosmetic) {
            this.id = id;
            this.cost = cost;
            this.durationMs = durationMs;
            this.cosmetic = cosmetic;
        }
    }

    public static final class SinkResult {
        public final boolean ok;
        public final String reason;
        public final double cost;

        public SinkResult(boolean ok, String reason, double cost) {
            this.ok = ok;
            this.reason = reason;
            this.cost = cost;
        }
    }

    public interface PurchaseCallback {
        void onResult(boolean success, @Nullable String reason, double cost);
    }

    private static volatile EconomySinkManager instance;
    private final Context context;

    private EconomySinkManager(Context context) {
        this.context = context.getApplicationContext();
    }

    public static EconomySinkManager getInstance(Context context) {
        if (instance == null) {
            synchronized (EconomySinkManager.class) {
                if (instance == null) instance = new EconomySinkManager(context);
            }
        }
        return instance;
    }

    /**
     * Pure validation. No side effects — unit-tested in EconomySinkManagerTest.
     *
     * @param balance      current server-known balance
     * @param alreadyOwned cosmetic already unlocked
     * @param squadWarActive an active monthly squad war pool exists
     */
    public static SinkResult validate(ItemType item, double balance, boolean alreadyOwned, boolean squadWarActive) {
        if (item == null) return new SinkResult(false, "unknown_item", 0.0);
        if (item.cosmetic && alreadyOwned) return new SinkResult(false, "already_owned", item.cost);
        if (item == ItemType.SQUAD_WAR_ENTRY && !squadWarActive) return new SinkResult(false, "no_active_war", item.cost);
        if (balance < item.cost) return new SinkResult(false, "insufficient_balance", item.cost);
        return new SinkResult(true, null, item.cost);
    }

    /**
     * Execute a server-authoritative purchase via an atomic RTDB transaction on
     * {@code /users/{uid}/totalcoins}. The transaction re-checks the balance so a
     * stale client balance can never overdraw.
     */
    public void purchase(@NonNull final ItemType item, final boolean squadWarActive,
                         @NonNull final PurchaseCallback callback) {
        FirebaseUser user = FirebaseAuth.getInstance().getCurrentUser();
        if (user == null) {
            callback.onResult(false, "signed_out", item.cost);
            return;
        }
        final String uid = user.getUid();
        DatabaseReference balanceRef = FirebaseDatabase.getInstance()
                .getReference("users").child(uid).child("totalcoins");

        // Transaction.abort() can't carry data back out alongside the abort - capture the
        // real rejection reason here (mirrors the closure-captured-result pattern used by
        // claimDailyStreak) so onComplete can report it instead of a generic "sync_failed"
        // for every rejection (insufficient balance, already owned, no active war, etc).
        final String[] abortReason = {null};

        balanceRef.runTransaction(new com.google.firebase.database.Transaction.Handler() {
            @NonNull
            @Override
            public com.google.firebase.database.Transaction.Result doTransaction(@NonNull com.google.firebase.database.MutableData current) {
                Double bal = current.getValue(Double.class);
                if (bal == null) bal = 0.0;
                SinkResult vr = validate(item, bal, false, squadWarActive);
                if (!vr.ok) {
                    abortReason[0] = vr.reason;
                    return com.google.firebase.database.Transaction.abort();
                }
                current.setValue(bal - item.cost);
                return com.google.firebase.database.Transaction.success(current);
            }

            @Override
            public void onComplete(@Nullable com.google.firebase.database.DatabaseError error,
                                   boolean committed,
                                   @Nullable com.google.firebase.database.DataSnapshot snapshot) {
                if (error != null) {
                    com.google.firebase.crashlytics.FirebaseCrashlytics.getInstance()
                            .setCustomKey("operation", "lyx_sink_purchase");
                    com.google.firebase.crashlytics.FirebaseCrashlytics.getInstance().recordException(error.toException());
                    callback.onResult(false, "sync_failed", item.cost);
                    return;
                }
                if (!committed) {
                    callback.onResult(false, abortReason[0] != null ? abortReason[0] : "sync_failed", item.cost);
                    return;
                }
                applyGrant(uid, item);
                AnalyticsManager.getInstance(context).logLyxSinkPurchased(item.id, item.cost);
                callback.onResult(true, null, item.cost);
            }
        });
    }

    /** Write the granted perk/boost after a successful debit. */
    private void applyGrant(String uid, ItemType item) {
        try {
            DatabaseReference uRef = FirebaseDatabase.getInstance().getReference("users").child(uid);
            Map<String, Object> updates = new HashMap<>();
            switch (item) {
                case RATE_BOOST_24H:
                case RATE_BOOST_7D:
                case RATE_BOOST_14D:
                case RATE_BOOST_30D:
                case RATE_BOOST_90D:
                    // Extends from whichever is later (now, or an already-active boost's current
                    // expiry) instead of overwriting outright - a plain "serverNow + durationMs"
                    // write would SHORTEN an already-longer active boost (e.g. buying a 24h top-up
                    // while a 90-day boost still has 80 days left would cut it down to 1 day).
                    // Mirrors the same max(serverNow, currentExpiry) + duration pattern
                    // DailyFlipManager/DailySpinManager already use for their boost-jackpot slices.
                    applyRateBoostExtension(uRef, item.durationMs);
                    break;
                case AVATAR_FRAME_FLAME:
                    updates.put("cosmetics/avatarFrameFlame", true);
                    break;
                case TITLE_BADGE_PIONEER:
                    updates.put("cosmetics/titleBadgePioneer", true);
                    break;
                case SQUAD_WAR_ENTRY:
                    updates.put("squadWarEnteredAt", ServerValue.TIMESTAMP);
                    break;
                default:
                    break;
            }
            uRef.updateChildren(updates);
        } catch (Exception e) {
            com.google.firebase.crashlytics.FirebaseCrashlytics.getInstance().recordException(e);
        }
    }

    private void applyRateBoostExtension(DatabaseReference uRef, long durationMs) {
        long serverNow = AntiCheatValidator.getInstance(context).getServerTime();
        uRef.child("boostExpiresAt").runTransaction(new com.google.firebase.database.Transaction.Handler() {
            @NonNull
            @Override
            public com.google.firebase.database.Transaction.Result doTransaction(@NonNull com.google.firebase.database.MutableData current) {
                long currentExpiry = UserDataSanitizer.coerceLong(current.getValue(), 0L);
                current.setValue(Math.max(serverNow, currentExpiry) + durationMs);
                return com.google.firebase.database.Transaction.success(current);
            }

            @Override
            public void onComplete(@Nullable com.google.firebase.database.DatabaseError error, boolean committed,
                                    @Nullable com.google.firebase.database.DataSnapshot snapshot) {
                if (error != null) {
                    com.google.firebase.crashlytics.FirebaseCrashlytics.getInstance()
                            .setCustomKey("operation", "lyx_sink_rate_boost_grant");
                    com.google.firebase.crashlytics.FirebaseCrashlytics.getInstance().recordException(error.toException());
                }
            }
        });
    }
}
