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
     * Purchase on the server (economy.js purchaseItem): it re-checks the balance, ownership and
     * war status, debits, and grants the perk (boost time is extended, never shortened) in one
     * transaction. squadWarActive is ignored - the server reads it from /config/monthlyPool.
     */
    public void purchase(@NonNull final ItemType item, final boolean squadWarActive,
                         @NonNull final PurchaseCallback callback) {
        if (FirebaseAuth.getInstance().getCurrentUser() == null) {
            callback.onResult(false, "signed_out", item.cost);
            return;
        }
        Map<String, Object> req = new HashMap<>();
        req.put("itemId", item.id);
        EconomyApi.call("purchaseItem", req, new EconomyApi.Callback() {
            @Override
            public void onSuccess(@NonNull Map<String, Object> r) {
                if (!EconomyApi.b(r, "ok")) {
                    String reason = EconomyApi.s(r, "reason");
                    callback.onResult(false, reason != null ? reason : "sync_failed", item.cost);
                    return;
                }
                long boost = EconomyApi.l(r, "boostExpiresAt");
                if (boost > 0) UserRepository.getInstance().applyServerBoostExpiry(boost);
                try { WalletManager.getInstance(context).refreshBalance(); } catch (Exception ignored) {}
                AnalyticsManager.getInstance(context).logLyxSinkPurchased(item.id, item.cost);
                callback.onResult(true, null, item.cost);
            }

            @Override
            public void onError(@NonNull String message) {
                callback.onResult(false, "sync_failed", item.cost);
            }
        });
    }
}
