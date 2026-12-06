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
import com.google.firebase.database.ValueEventListener;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * WALLET MANAGER - Token Balance & Transaction History
 *
 * Play Store compliant - shows LYX tokens only (in-app currency)
 *
 * NEW: Balance change listeners for real-time UI sync across fragments
 */
public class WalletManager {
    private static final String TAG = "WalletManager";
    private static final String PREFS_NAME = "wallet_manager";
    private static final String PREF_FIRST_SPIN_FREE = "first_spin_free";

    private static WalletManager instance;
    private final Context context;
    private final SharedPreferences prefs;
    private final DatabaseReference dbRef = FirebaseDatabase.getInstance().getReference();
    private String currentUserId;

    // NEW: Balance change listeners for real-time sync
    private final List<BalanceChangeListener> balanceListeners = new CopyOnWriteArrayList<>();

    /**
     * Listener interface for balance changes
     * Used by MiningFragment and other UI components to update immediately
     */
    public interface BalanceChangeListener {
        void onBalanceChanged(double newBalance);
    }

    // Wallet data
    private double totalBalance = 0;
    private double pendingBalance = 0;
    private double todayEarnings = 0;
    private double weeklyEarnings = 0;
    private double monthlyEarnings = 0;
    private double totalMined = 0;
    private double totalReferralEarnings = 0;
    private double totalBonusEarnings = 0;

    private WalletUpdateListener listener;
    private ValueEventListener walletListener;

    private final FirebaseAuth.AuthStateListener authStateListener = firebaseAuth -> {
        if (firebaseAuth.getCurrentUser() != null) {
            String uid = firebaseAuth.getCurrentUser().getUid();
            if (currentUserId == null || !currentUserId.equals(uid)) {
                detachWalletListener();
                currentUserId = uid;
                Log.d(TAG, "Auth state changed - user signed in: " + uid);
                loadWallet();
            }
        } else {
            // user signed out
            Log.d(TAG, "Auth state changed - user signed out");
            detachWalletListener();
            currentUserId = null;
            // reset balances
            totalBalance = 0;
            pendingBalance = 0;
            totalMined = 0;
            todayEarnings = 0;
            notifyListener();
        }
    };

    public static class WalletInfo {
        public double totalBalance;
        public double availableBalance;
        public double pendingBalance;
        public double todayEarnings;
        public double weeklyEarnings;
        public double monthlyEarnings;
        public double totalMined;
        public double referralEarnings;
        public double bonusEarnings;
        public int transactionCount;
        public String formattedBalance;
        public String lastUpdated;
    }

    public static class WalletTransaction {
        public String id;
        public String type;
        public double amount;
        public long timestamp;
        public String description;
        public String status;

        public WalletTransaction() {}

        public WalletTransaction(String type, double amount, String description) {
            this.type = type;
            this.amount = amount;
            this.description = description;
            this.timestamp = System.currentTimeMillis();
            this.status = "completed";
        }
    }

    public interface WalletUpdateListener {
        void onWalletUpdated(WalletInfo info);
        void onTransactionAdded(WalletTransaction transaction);
    }

    private WalletManager(Context context) {
        this.context = context.getApplicationContext();
        this.prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);

        FirebaseAuth.getInstance().addAuthStateListener(authStateListener);

        if (FirebaseAuth.getInstance().getCurrentUser() != null) {
            this.currentUserId = FirebaseAuth.getInstance().getCurrentUser().getUid();
            loadWallet();
        }
    }

    public static synchronized WalletManager getInstance(Context context) {
        if (instance == null) {
            instance = new WalletManager(context);
        }
        return instance;
    }

    public static synchronized void resetInstance() {
        if (instance != null) {
            try {
                com.google.firebase.auth.FirebaseAuth.getInstance().removeAuthStateListener(instance.authStateListener);
            } catch (Exception e) {
                com.google.firebase.crashlytics.FirebaseCrashlytics.getInstance().recordException(e);
            }
        }
        instance = null;
    }

    public void setListener(WalletUpdateListener listener) {
        this.listener = listener;
    }

    /**
     * Force refresh balance from Firebase and notify all listeners
     * Call this after updating tokens from other parts of the app
     */
    private long lastBalanceRefreshAt = 0L;
    private UserRepository.UserDataListener repoUserListener;

    public void refreshBalance() {
        if (currentUserId == null) {
            Log.w(TAG, "Cannot refresh balance - user not logged in");
            return;
        }
        long now = System.currentTimeMillis();
        if (now - lastBalanceRefreshAt < 15_000L) {
            return;
        }
        lastBalanceRefreshAt = now;

        dbRef.child("users").child(currentUserId).child("totalcoins")
            .addListenerForSingleValueEvent(new ValueEventListener() {
                @Override
                public void onDataChange(@NonNull DataSnapshot snapshot) {
                    if (snapshot.exists() && snapshot.getValue() != null) {
                        double newBalance = toDouble(snapshot.getValue());
                        if (newBalance != totalBalance) {
                            Log.d(TAG, "Balance refreshed from Firebase: " + totalBalance + " -> " + newBalance);
                            totalBalance = newBalance;
                            cacheBalance();
                            notifyListener();
                        }
                    }
                }

                @Override
                public void onCancelled(@NonNull DatabaseError error) {
                    Log.e(TAG, "Failed to refresh balance", error.toException());
                }
            });
    }

    private void loadWallet() {
        if (currentUserId == null) return;
        detachWalletListener();

        // Reuse UserRepository's single /users/{uid} listener instead of attaching a duplicate
        // full-node ValueEventListener on /users/{uid}.
        repoUserListener = user -> {
            if (user == null || currentUserId == null || !currentUserId.equals(user.uid)) return;
            totalBalance = user.balance;
            totalMined = user.balance;
            totalReferralEarnings = user.referralEarnings;
            cacheBalance();
            notifyListener();
        };
        UserRepository.getInstance().addUserDataListener(repoUserListener);
    }

    private void detachWalletListener() {
        if (walletListener != null && currentUserId != null) {
            dbRef.child("users").child(currentUserId).removeEventListener(walletListener);
            walletListener = null;
        }
        if (repoUserListener != null) {
            UserRepository.getInstance().removeUserDataListener(repoUserListener);
            repoUserListener = null;
        }
    }

    private void cacheBalance() {
        prefs.edit()
                .putFloat("totalBalance", (float) totalBalance)
                .putFloat("pendingBalance", (float) pendingBalance)
                .putFloat("totalMined", (float) totalMined)
                .putLong("lastUpdate", System.currentTimeMillis())
                .apply();
    }

    private void loadCachedBalance() {
        totalBalance = prefs.getFloat("totalBalance", 0f);
        pendingBalance = prefs.getFloat("pendingBalance", 0f);
        totalMined = prefs.getFloat("totalMined", 0f);
        notifyListener();
    }

    private void notifyListener() {
        if (listener != null) {
            listener.onWalletUpdated(getWalletInfo());
        }
        // NEW: Notify all balance change listeners
        notifyBalanceChanged();
    }

    /**
     * NEW: Notify all balance change listeners
     * Called whenever totalBalance changes
     */
    private void notifyBalanceChanged() {
        for (BalanceChangeListener l : balanceListeners) {
            try {
                l.onBalanceChanged(totalBalance);
            } catch (Exception e) {
                Log.e(TAG, "Error notifying balance listener", e);
            }
        }
    }

    private double toDouble(Object value) {
        // A genuinely-missing field (value == null) legitimately defaults to 0 - that's not
        // an error. A present-but-unparseable value defaulting to 0 silently destroys real
        // balance inside the caller's transaction, so that case gets reported instead of
        // just a Log.w nobody will see on a live user's device.
        double result = UserDataSanitizer.coerceDouble(value, 0.0);
        if (value != null && result == 0.0 && !(value instanceof Number)
                && !"0".equals(String.valueOf(value)) && !"0.0".equals(String.valueOf(value))) {
            Log.w(TAG, "Unable to parse numeric value, defaulting to 0: " + value);
            try {
                com.google.firebase.crashlytics.FirebaseCrashlytics.getInstance()
                        .recordException(new NumberFormatException("Unparseable balance field value: " + value));
            } catch (Exception ignored) {}
        }
        return result;
    }

    public WalletInfo getWalletInfo() {
        WalletInfo info = new WalletInfo();
        info.totalBalance = totalBalance;
        info.availableBalance = totalBalance - pendingBalance;
        info.pendingBalance = pendingBalance;
        info.todayEarnings = todayEarnings;
        info.weeklyEarnings = weeklyEarnings;
        info.monthlyEarnings = monthlyEarnings;
        info.totalMined = totalMined;
        info.referralEarnings = totalReferralEarnings;
        info.bonusEarnings = totalBonusEarnings;
        info.formattedBalance = formatBalance(totalBalance);
        return info;
    }

    public String formatBalance(double balance) {
        if (balance >= 1000000) {
            return String.format(java.util.Locale.US, "%.2fM", balance / 1000000);
        } else if (balance >= 1000) {
            return String.format(java.util.Locale.US, "%.2fK", balance / 1000);
        } else {
            return String.format(java.util.Locale.US, "%.2f", balance);
        }
    }

    // Optional: force reload wallet (useful after testing or manual refresh)
    public void refresh() {
        if (currentUserId != null) {
            loadWallet();
        }
    }

    public void cleanup() {
        detachWalletListener();
        balanceListeners.clear();
        listener = null;
    }
}
