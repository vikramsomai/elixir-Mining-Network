package network.lynx.app;

import android.content.Context;
import android.util.Log;

import androidx.annotation.NonNull;

import com.google.firebase.auth.FirebaseAuth;
import com.google.firebase.database.DataSnapshot;
import com.google.firebase.database.DatabaseError;
import com.google.firebase.database.DatabaseReference;
import com.google.firebase.database.FirebaseDatabase;
import com.google.firebase.database.ValueEventListener;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Calendar;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * 7-day login calendar. Claims are decided and paid by the server
 * (cloud-functions/economy.js claimLoginCalendar); this class only reads state for display.
 */
public class EngagementFeaturesManager {
    private static final String TAG = "EngagementFeatures";
    private static EngagementFeaturesManager instance;

    private static final String DATE_FORMAT = "yyyy-MM-dd";

    // Daily rewards escalate each day (display only - the server holds the real table)
    private static final double[] DAILY_REWARDS = {1, 5, 10, 15, 25, 40, 100};
    private static final double WEEKLY_COMPLETION_BONUS = 50;

    private final Context context;
    private DatabaseReference userRef;

    public static class LoginCalendarDay {
        public int dayNumber; // 1-7
        public double reward;
        public boolean claimed;
        public boolean isToday;
        public boolean isLocked; // Future days

        public LoginCalendarDay(int dayNumber, double reward, boolean claimed, boolean isToday, boolean isLocked) {
            this.dayNumber = dayNumber;
            this.reward = reward;
            this.claimed = claimed;
            this.isToday = isToday;
            this.isLocked = isLocked;
        }
    }

    public static class LoginCalendarStatus {
        public List<LoginCalendarDay> days;
        public int currentDay; // 1-7
        public int weekNumber;
        public double weeklyBonusAmount;
        public boolean weeklyBonusClaimed;
        public int totalWeeksCompleted;

        public LoginCalendarStatus() {
            this.days = new ArrayList<>();
            this.currentDay = 1;
            this.weekNumber = 1;
            this.weeklyBonusAmount = 50;
            this.weeklyBonusClaimed = false;
            this.totalWeeksCompleted = 0;
        }
    }

    public interface RewardCallback {
        void onSuccess(double reward, String message);
        void onError(String error);
    }

    public interface LoginCalendarCallback {
        void onSuccess(LoginCalendarStatus status);
        void onError(String error);
    }

    private EngagementFeaturesManager(Context context) {
        this.context = context.getApplicationContext();
        if (FirebaseAuth.getInstance().getCurrentUser() != null) {
            userRef = FirebaseDatabase.getInstance().getReference("users")
                    .child(FirebaseAuth.getInstance().getCurrentUser().getUid());
        }
    }

    public static synchronized EngagementFeaturesManager getInstance(Context context) {
        if (instance == null) {
            instance = new EngagementFeaturesManager(context);
        }
        return instance;
    }

    public static synchronized void resetInstance() {
        instance = null;
    }

    public void getLoginCalendarStatus(LoginCalendarCallback callback) {
        if (userRef == null) {
            callback.onError("Not logged in");
            return;
        }

        String today = utcDateString();
        String weekKey = getWeekKey();

        userRef.child("loginCalendar").child(weekKey).addListenerForSingleValueEvent(new ValueEventListener() {
            @Override
            public void onDataChange(@NonNull DataSnapshot snapshot) {
                LoginCalendarStatus status = new LoginCalendarStatus();
                // One claim per calendar day: without this every next day became "today" right
                // after a claim, so all 7 days (+ weekly bonus) could be claimed in one sitting.
                boolean claimedToday = today.equals(snapshot.child("lastClaimDate").getValue(String.class));

                int claimedDays = 0;
                for (int i = 1; i <= 7; i++) {
                    boolean claimed = false;
                    if (snapshot.hasChild("day" + i)) {
                        claimed = Boolean.TRUE.equals(snapshot.child("day" + i).getValue(Boolean.class));
                        if (claimed) claimedDays++;
                    }

                    double reward = DAILY_REWARDS[i - 1];
                    boolean isToday = (i == claimedDays + 1) && !claimed && !claimedToday;
                    boolean isLocked = i > claimedDays + 1;

                    status.days.add(new LoginCalendarDay(i, reward, claimed, isToday, isLocked));
                }

                status.currentDay = Math.min(claimedDays + 1, 7);
                status.weeklyBonusClaimed = Boolean.TRUE.equals(
                    snapshot.child("weeklyBonusClaimed").getValue(Boolean.class));

                // totalWeeksCompleted lives at loginCalendar/totalWeeksCompleted (that's where
                // claimWeeklyBonus increments it), not inside the week node - reading it from the
                // week node always yielded 0.
                userRef.child("loginCalendar").child("totalWeeksCompleted")
                        .addListenerForSingleValueEvent(new ValueEventListener() {
                            @Override
                            public void onDataChange(@NonNull DataSnapshot weeksSnap) {
                                status.totalWeeksCompleted = (int) UserDataSanitizer.coerceLong(weeksSnap.getValue(), 0L);
                                status.weeklyBonusAmount = computeWeeklyBonus(status.totalWeeksCompleted);
                                callback.onSuccess(status);
                            }

                            @Override
                            public void onCancelled(@NonNull DatabaseError error) {
                                status.totalWeeksCompleted = 0;
                                status.weeklyBonusAmount = computeWeeklyBonus(0);
                                callback.onSuccess(status);
                            }
                        });
            }

            @Override
            public void onCancelled(@NonNull DatabaseError error) {
                callback.onError(error.getMessage());
            }
        });
    }

    /**
     * The server (economy.js claimLoginCalendar) decides which day is next, enforces one
     * claim per UTC day and pays the day reward plus the weekly bonus on day 7.
     */
    public void claimDailyLoginReward(int dayNumber, RewardCallback callback) {
        if (userRef == null) {
            callback.onError("Not logged in");
            return;
        }
        EconomyApi.call("claimLoginCalendar", new EconomyApi.Callback() {
            @Override
            public void onSuccess(@NonNull Map<String, Object> r) {
                if (!"OK".equals(EconomyApi.s(r, "status"))) {
                    String msg = EconomyApi.s(r, "message");
                    callback.onError(msg != null ? msg : "Already claimed today");
                    return;
                }
                int day = (int) EconomyApi.l(r, "day");
                double reward = EconomyApi.d(r, "reward");
                double weeklyBonus = EconomyApi.d(r, "weeklyBonus");
                try {
                    WalletManager.getInstance(context).refreshBalance();
                } catch (Exception e) {
                    Log.w(TAG, "Failed to notify WalletManager", e);
                }
                if (weeklyBonus > 0) {
                    callback.onSuccess(reward + weeklyBonus, String.format(Locale.US,
                            "WEEK COMPLETE. Day 7: +%.0f LYX + Weekly Bonus: +%.0f LYX = %.0f LYX",
                            reward, weeklyBonus, reward + weeklyBonus));
                } else {
                    callback.onSuccess(reward, String.format(Locale.US,
                            "Day %d claimed · +%.0f LYX", day, reward));
                }
            }

            @Override
            public void onError(@NonNull String message) {
                callback.onError(message);
            }
        });
    }

    /** Escalating weekly bonus: +10% per previously completed week. Shown and paid from here. */
    private static double computeWeeklyBonus(int totalWeeksCompleted) {
        return WEEKLY_COMPLETION_BONUS * (1 + Math.max(0, totalWeeksCompleted) * 0.1);
    }

    /** UTC yyyy-MM-dd, identical to economy.js utcDay(). */
    private String utcDateString() {
        SimpleDateFormat f = new SimpleDateFormat(DATE_FORMAT, Locale.US);
        f.setTimeZone(java.util.TimeZone.getTimeZone("UTC"));
        return f.format(serverNowDate());
    }

    /** Server-corrected "now", so changing the device clock can't skip calendar days. */
    private Date serverNowDate() {
        try {
            if (context != null) {
                return new Date(AntiCheatValidator.getInstance(context).getServerTime());
            }
        } catch (Exception ignored) {}
        return new Date();
    }

    /** ISO-8601 week in UTC ("2026_W49"), identical to economy.js isoWeekKey(). */
    private String getWeekKey() {
        Calendar cal = Calendar.getInstance(java.util.TimeZone.getTimeZone("UTC"), Locale.US);
        cal.setFirstDayOfWeek(Calendar.MONDAY);
        cal.setMinimalDaysInFirstWeek(4);
        cal.setTime(serverNowDate());
        return cal.getWeekYear() + "_W" + cal.get(Calendar.WEEK_OF_YEAR);
    }
}
