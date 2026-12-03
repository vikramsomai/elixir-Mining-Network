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
 * DailyMiningActivationManager — Requires daily manual activation (Pi Network style).
 */
public class DailyMiningActivationManager {
    private static final String TAG = "DailyMiningActivation";
    private static volatile DailyMiningActivationManager instance;

    private static final String PREFS_NAME = "daily_activation";
    public static final long SESSION_DURATION_MS = 24 * 60 * 60 * 1000L; // 24 hours

    private final Context context;
    private final SharedPreferences prefs;

    // Cached state
    private long lastActivation = 0;
    private long sessionExpiresAt = 0;
    private int consecutiveDays = 0;
    private boolean activatedToday = false;
    private ActivationListener listener;

    public interface ActivationListener {
        void onActivationSuccess(int consecutiveDays, long sessionExpiresAt);
        void onActivationFailed(String reason);
        void onSessionExpired();
        void onStateLoaded(boolean isActive, long expiresAt, int streak);
    }

    private DailyMiningActivationManager(Context context) {
        this.context = context.getApplicationContext();
        this.prefs = this.context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
        loadCachedState();
    }

    public static DailyMiningActivationManager getInstance(Context context) {
        if (instance == null) {
            synchronized (DailyMiningActivationManager.class) {
                if (instance == null) {
                    instance = new DailyMiningActivationManager(context);
                }
            }
        }
        return instance;
    }

    public void setListener(ActivationListener listener) {
        this.listener = listener;
    }

    public void activateDailyMining() {
        String userId = getCurrentUserId();
        if (userId == null) {
            notifyFailed("Not logged in");
            return;
        }

        if (activatedToday && sessionExpiresAt > getServerTime()) {
            notifyFailed("Already activated today! Session is in progress.");
            return;
        }

        DatabaseReference activationRef = FirebaseDatabase.getInstance()
                .getReference("users").child(userId).child("dailyActivation");

        activationRef.runTransaction(new Transaction.Handler() {
            @NonNull
            @Override
            public Transaction.Result doTransaction(@NonNull MutableData mutableData) {
                String lastDate = mutableData.child("activationDate").getValue(String.class);
                Integer streak = mutableData.child("consecutiveDays").getValue(Integer.class);
                // Use the Firebase-offset-corrected clock, not the raw device clock, so a
                // device clock rollback can't re-trigger "today" and bypass the 24h session.
                long now = getServerTime();
                String today = getUtcDateString(now);

                if (today.equals(lastDate)) {
                    Long expiresAt = mutableData.child("sessionExpiresAt").getValue(Long.class);
                    if (expiresAt != null && expiresAt > now) {
                        return Transaction.abort();
                    }
                }

                int currentStreak = streak != null ? streak : 0;
                if (lastDate != null) {
                    try {
                        SimpleDateFormat sdf = new SimpleDateFormat("yyyyMMdd", Locale.US);
                        Date lastDateObj = sdf.parse(lastDate);
                        Date todayObj = sdf.parse(today);
                        if (lastDateObj != null && todayObj != null) {
                            long daysDiff = (todayObj.getTime() - lastDateObj.getTime()) / (24 * 60 * 60 * 1000);
                            if (daysDiff == 1) {
                                currentStreak++;
                            } else if (daysDiff > 1) {
                                currentStreak = 1;
                            }
                        }
                    } catch (Exception e) {
                        currentStreak = 1;
                    }
                } else {
                    currentStreak = 1;
                }

                Integer totalActivations = mutableData.child("totalActivations").getValue(Integer.class);
                int total = (totalActivations != null ? totalActivations : 0) + 1;

                Map<String, Object> data = new HashMap<>();
                data.put("lastActivation", ServerValue.TIMESTAMP);
                data.put("activationDate", today);
                data.put("consecutiveDays", currentStreak);
                data.put("totalActivations", total);
                data.put("sessionExpiresAt", now + SESSION_DURATION_MS);

                mutableData.setValue(data);
                return Transaction.success(mutableData);
            }

            @Override
            public void onComplete(DatabaseError error, boolean committed, DataSnapshot snapshot) {
                if (error != null) {
                    notifyFailed("Activation failed. Try again.");
                    return;
                }
                if (!committed) {
                    notifyFailed("Session already active!");
                    return;
                }

                Integer streak = snapshot.child("consecutiveDays").getValue(Integer.class);
                Long expiresAt = snapshot.child("sessionExpiresAt").getValue(Long.class);

                consecutiveDays = streak != null ? streak : 1;
                sessionExpiresAt = expiresAt != null ? expiresAt : System.currentTimeMillis() + SESSION_DURATION_MS;
                activatedToday = true;

                saveCachedState(getUtcDateString(getServerTime()));

                if (listener != null) {
                    listener.onActivationSuccess(consecutiveDays, sessionExpiresAt);
                }
            }
        });
    }

    private static String getUtcDateString(long timeMillis) {
        SimpleDateFormat sdf = new SimpleDateFormat("yyyyMMdd", Locale.US);
        sdf.setTimeZone(java.util.TimeZone.getTimeZone("UTC"));
        return sdf.format(new Date(timeMillis));
    }

    public boolean isSessionActive() {
        return sessionExpiresAt > getServerTime();
    }

    public long getSessionRemainingMs() {
        return Math.max(0, sessionExpiresAt - getServerTime());
    }

    public int getConsecutiveDays() {
        return consecutiveDays;
    }

    public void loadStateFromFirebase() {
        String userId = getCurrentUserId();
        if (userId == null) return;

        FirebaseDatabase.getInstance().getReference("users").child(userId).child("dailyActivation")
                .addListenerForSingleValueEvent(new ValueEventListener() {
            @Override
            public void onDataChange(@NonNull DataSnapshot snapshot) {
                if (snapshot.exists()) {
                    Long expires = snapshot.child("sessionExpiresAt").getValue(Long.class);
                    Integer streak = snapshot.child("consecutiveDays").getValue(Integer.class);
                    String date = snapshot.child("activationDate").getValue(String.class);

                    sessionExpiresAt = expires != null ? expires : 0;
                    consecutiveDays = streak != null ? streak : 0;
                    String today = getUtcDateString(getServerTime());
                    activatedToday = today.equals(date);

                    saveCachedState(date != null ? date : "");

                    if (listener != null) {
                        listener.onStateLoaded(sessionExpiresAt > System.currentTimeMillis(), sessionExpiresAt, consecutiveDays);
                    }
                }
            }

            @Override
            public void onCancelled(@NonNull DatabaseError error) {}
        });
    }

    private void loadCachedState() {
        sessionExpiresAt = prefs.getLong("sessionExpiresAt", 0);
        consecutiveDays = prefs.getInt("consecutiveDays", 0);
        String today = getUtcDateString(getServerTime());
        activatedToday = today.equals(prefs.getString("activationDate", ""));
    }

    private void saveCachedState(String activationDate) {
        prefs.edit()
                .putLong("sessionExpiresAt", sessionExpiresAt)
                .putInt("consecutiveDays", consecutiveDays)
                .putString("activationDate", activationDate != null ? activationDate : "")
                .apply();
    }

    private void notifyFailed(String reason) {
        if (listener != null) listener.onActivationFailed(reason);
    }

    private String getCurrentUserId() {
        return FirebaseAuth.getInstance().getCurrentUser() != null ? FirebaseAuth.getInstance().getCurrentUser().getUid() : null;
    }

    private long getServerTime() {
        try {
            return AntiCheatValidator.getInstance(context).getServerTime();
        } catch (Exception e) {
            return System.currentTimeMillis();
        }
    }

    public static void resetInstance() {
        instance = null;
    }
}
