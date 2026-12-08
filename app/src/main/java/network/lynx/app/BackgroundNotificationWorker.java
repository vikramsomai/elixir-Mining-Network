package network.lynx.app;

import android.content.Context;
import android.util.Log;

import androidx.annotation.NonNull;
import androidx.work.Constraints;
import androidx.work.ExistingPeriodicWorkPolicy;
import androidx.work.NetworkType;
import androidx.work.PeriodicWorkRequest;
import androidx.work.WorkManager;
import androidx.work.Worker;
import androidx.work.WorkerParameters;

import com.google.firebase.auth.FirebaseAuth;
import com.google.firebase.database.DataSnapshot;
import com.google.firebase.database.DatabaseError;
import com.google.firebase.database.DatabaseReference;
import com.google.firebase.database.FirebaseDatabase;
import com.google.firebase.database.ValueEventListener;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

/**
 * BackgroundNotificationWorker — Periodic background check for notification triggers.
 *
 * This worker runs every 1 hour (minimum WorkManager interval is 15 min) and checks:
 * 1. Mining session completion
 * 2. Boost expiring in next 5 minutes
 * 3. Inactivity status (48h lock warning)
 * 4. App update availability
 * 5. Turbo hour schedule
 *
 * This complements FCM push notifications by providing a fallback check
 * even if push delivery fails (unreliable on some OEMs like Xiaomi, Huawei).
 *
 * Strategy for background reliability:
 * - PRIMARY: FCM data messages (Cloud Function triggered)
 * - SECONDARY: WorkManager periodic checks (this worker)
 * - TERTIARY: AlarmManager exact alarms for mining completion
 */
public class BackgroundNotificationWorker extends Worker {
    private static final String TAG = "BgNotifWorker";
    private static final String UNIQUE_WORK_NAME = "lynx_bg_notification_check";

    public BackgroundNotificationWorker(@NonNull Context context, @NonNull WorkerParameters params) {
        super(context, params);
    }

    @NonNull
    @Override
    public Result doWork() {
        try {
            String userId = getCurrentUserId();
            if (userId == null) {
                Log.d(TAG, "No user logged in, skipping checks");
                return Result.success();
            }

            Log.d(TAG, "Running background notification checks...");

            // These 4 checks used to run sequentially, each independently blocking this
            // worker's thread for up to 10s while it awaited its own Firebase listener -
            // worst case ~40s of synchronous blocking per run. Fire all 4 listeners up front
            // and wait once on a single shared latch instead, so the worst case is ~10s
            // (bounded by the slowest single check) rather than the sum of all four.
            CountDownLatch sharedLatch = new CountDownLatch(4);
            checkMiningCompletion(userId, sharedLatch);
            checkBoostExpiring(userId, sharedLatch);
            checkInactivityLock(userId, sharedLatch);
            checkAppUpdate(sharedLatch);
            sharedLatch.await(10, TimeUnit.SECONDS);

            return Result.success();
        } catch (Exception e) {
            Log.e(TAG, "Background check failed", e);
            return Result.retry();
        }
    }

    /**
     * Check if mining session has completed.
     */
    private void checkMiningCompletion(String userId, CountDownLatch sharedLatch) {
        try {
            // Gates purely on the canonical root-level fields the current Cloud Session flow
            // actually writes (UserRepository.startNewCloudSession() / HomeFragment's own
            // claimSessionRewards() transaction) - the legacy mining/isMiningActive +
            // mining/startTime pair this used to gate on is never written by that flow, which
            // made this check permanently dead (it could never fire for any session started
            // through the current app). A session is "done but not yet claimed" exactly when
            // isSessionActive is still true and sessionEndAt has already passed - the client's
            // own claim transaction is what eventually clears both, so this check (like
            // checkMiningComplete's server-side twin) is read-only and never mutates them.
            // Server-first get() instead of addListenerForSingleValueEvent: with disk
            // persistence enabled the latter answers from the stale local cache in a cold
            // background process, so session state could be hours out of date.
            // Only the 5 fields used: this runs hourly on every device, and reading
            // users/{uid} itself downloaded the user's whole record (ledger and history too).
            UserFields.fetch(userId, "isSessionActive", "sessionStartAt", "sessionEndAt",
                    "lastMiningNotifSession", "sessionEffectiveRate").addOnCompleteListener(task -> {
                    if (!task.isSuccessful() || task.getResult() == null) {
                        sharedLatch.countDown();
                        return;
                    }
                    UserFields snapshot = task.getResult();
                    try {
                        boolean isSessionActive = snapshot.getBoolean("isSessionActive", false);
                        long sessionStartAt = snapshot.getLong("sessionStartAt", 0L);
                        long sessionEndAt = snapshot.getLong("sessionEndAt", 0L);
                        // Same marker checkMiningComplete (Cloud Function) writes/checks - without
                        // this, an unclaimed session would re-notify every hour this worker runs.
                        long lastNotifSession = snapshot.getLong("lastMiningNotifSession", 0L);

                        if (isSessionActive && sessionStartAt > 0 && lastNotifSession != sessionStartAt) {
                            // sessionEndAt is a server timestamp — compare against server time,
                            // not the device's raw clock, or device clock drift makes this
                            // fallback fire early/late independently of the primary scheduler.
                            long serverNow = AntiCheatValidator.getInstance(getApplicationContext()).getServerTime();

                            if (sessionEndAt <= serverNow) {
                                // sessionEffectiveRate is frozen at session start - a full 24h
                                // session's earned amount is deterministic from it alone, same
                                // estimate the server-side checkMiningComplete function reports.
                                double sessionEffectiveRate = snapshot.getDouble("sessionEffectiveRate", 0.0);
                                double estimatedEarned = Math.max(0.0, Math.min(sessionEffectiveRate * 24.0, 500.0));

                                NotificationHelper.getInstance(getApplicationContext())
                                        .showMiningComplete(estimatedEarned);
                                FirebaseDatabase.getInstance().getReference("users").child(userId)
                                        .child("lastMiningNotifSession").setValue(sessionStartAt);

                                Log.d(TAG, "Mining complete notification triggered (background)");
                            }
                        }
                    } catch (Exception e) {
                        Log.e(TAG, "Error checking mining", e);
                    }
                    sharedLatch.countDown();
            });
        } catch (Exception e) {
            Log.e(TAG, "Mining check failed", e);
            sharedLatch.countDown();
        }
    }

    /**
     * Check if any boost is expiring within 5 minutes.
     */
    private void checkBoostExpiring(String userId, CountDownLatch sharedLatch) {
        try {
            DatabaseReference boostRef = FirebaseDatabase.getInstance()
                    .getReference("users").child(userId).child("activeBoosts");

            boostRef.addListenerForSingleValueEvent(new ValueEventListener() {
                @Override
                public void onDataChange(@NonNull DataSnapshot snapshot) {
                    try {
                        long now = System.currentTimeMillis();
                        long fiveMinutes = 5 * 60 * 1000L;

                        // Check temporary boost
                        Long tempExpiry = snapshot.child("temporaryBoost").child("expirationTime")
                                .getValue(Long.class);
                        if (tempExpiry != null && tempExpiry > now && tempExpiry - now <= fiveMinutes) {
                            long minutesLeft = (tempExpiry - now) / (60 * 1000);
                            NotificationHelper.getInstance(getApplicationContext())
                                    .showBoostExpiring("Speed Boost", minutesLeft);
                        }

                        // Check turbo hour
                        DatabaseReference turboRef = FirebaseDatabase.getInstance()
                                .getReference("users").child(userId).child("turboHour");
                        turboRef.addListenerForSingleValueEvent(new ValueEventListener() {
                            @Override
                            public void onDataChange(@NonNull DataSnapshot turboSnap) {
                                Long turboExpiry = turboSnap.child("expiresAt").getValue(Long.class);
                                if (turboExpiry != null && turboExpiry > now && turboExpiry - now <= fiveMinutes) {
                                    long minutesLeft = (turboExpiry - now) / (60 * 1000);
                                    NotificationHelper.getInstance(getApplicationContext())
                                            .showBoostExpiring("Turbo Hour", minutesLeft);
                                }
                                sharedLatch.countDown();
                            }
                            @Override
                            public void onCancelled(@NonNull DatabaseError error) {
                                sharedLatch.countDown();
                            }
                        });
                    } catch (Exception e) {
                        Log.e(TAG, "Error checking boosts", e);
                        sharedLatch.countDown();
                    }
                }

                @Override
                public void onCancelled(@NonNull DatabaseError error) {
                    sharedLatch.countDown();
                }
            });
        } catch (Exception e) {
            Log.e(TAG, "Boost check failed", e);
            sharedLatch.countDown();
        }
    }

    /**
     * Check inactivity status.
     */
    private void checkInactivityLock(String userId, CountDownLatch sharedLatch) {
        try {
            DatabaseReference lockRef = FirebaseDatabase.getInstance()
                    .getReference("users").child(userId).child("activityLock");

            lockRef.addListenerForSingleValueEvent(new ValueEventListener() {
                @Override
                public void onDataChange(@NonNull DataSnapshot snapshot) {
                    try {
                        Boolean isLocked = snapshot.child("isLocked").getValue(Boolean.class);
                        if (isLocked != null && isLocked) {
                            // Already locked, no need to warn
                            sharedLatch.countDown();
                            return;
                        }

                        Long lastActivity = snapshot.child("lastActivityTime").getValue(Long.class);
                        if (lastActivity != null && lastActivity > 0) {
                            long timeSince = System.currentTimeMillis() - lastActivity;
                            long warningThreshold = InactivityLockManager.WARNING_THRESHOLD_MS;

                            if (timeSince >= warningThreshold) {
                                long lockThreshold = InactivityLockManager.INACTIVITY_THRESHOLD_MS;
                                int hoursLeft = (int) ((lockThreshold - timeSince) / (60 * 60 * 1000));
                                if (hoursLeft > 0) {
                                    NotificationHelper.getInstance(getApplicationContext())
                                            .showInactivityLockWarning(hoursLeft);
                                }
                            }
                        }
                    } catch (Exception e) {
                        Log.e(TAG, "Error checking inactivity", e);
                    }
                    sharedLatch.countDown();
                }

                @Override
                public void onCancelled(@NonNull DatabaseError error) {
                    sharedLatch.countDown();
                }
            });
        } catch (Exception e) {
            Log.e(TAG, "Inactivity check failed", e);
            sharedLatch.countDown();
        }
    }

    /**
     * Check for app update from Firestore config.
     */
    private void checkAppUpdate(CountDownLatch sharedLatch) {
        try {
            DatabaseReference configRef = FirebaseDatabase.getInstance()
                    .getReference("appConfig").child("latestVersion");

            configRef.addListenerForSingleValueEvent(new ValueEventListener() {
                @Override
                public void onDataChange(@NonNull DataSnapshot snapshot) {
                    try {
                        String latestVersion = snapshot.child("versionName").getValue(String.class);
                        String changelog = snapshot.child("changelog").getValue(String.class);
                        Boolean forceUpdate = snapshot.child("forceUpdate").getValue(Boolean.class);

                        if (latestVersion != null) {
                            String currentVersion = getApplicationContext().getPackageManager()
                                    .getPackageInfo(getApplicationContext().getPackageName(), 0).versionName;

                            if (!latestVersion.equals(currentVersion)) {
                                NotificationHelper.getInstance(getApplicationContext())
                                        .showAppUpdate(latestVersion, changelog);
                            }
                        }
                    } catch (Exception e) {
                        Log.e(TAG, "Error checking app update", e);
                    }
                    sharedLatch.countDown();
                }

                @Override
                public void onCancelled(@NonNull DatabaseError error) {
                    sharedLatch.countDown();
                }
            });
        } catch (Exception e) {
            Log.e(TAG, "App update check failed", e);
            sharedLatch.countDown();
        }
    }

    private String getCurrentUserId() {
        return FirebaseAuth.getInstance().getCurrentUser() != null
                ? FirebaseAuth.getInstance().getCurrentUser().getUid()
                : null;
    }

    // ═══════════ SCHEDULING ═══════════

    /**
     * Schedule the periodic background notification check.
     * Call from LynxApplication.
     */
    public static void schedule(Context context) {
        Constraints constraints = new Constraints.Builder()
                .setRequiredNetworkType(NetworkType.CONNECTED)
                .build();

        PeriodicWorkRequest workRequest = new PeriodicWorkRequest.Builder(
                BackgroundNotificationWorker.class, 1, TimeUnit.HOURS)
                .setConstraints(constraints)
                .setInitialDelay(15, TimeUnit.MINUTES)
                .build();

        WorkManager.getInstance(context).enqueueUniquePeriodicWork(
                UNIQUE_WORK_NAME,
                ExistingPeriodicWorkPolicy.UPDATE, // UPDATE so changed specs from app updates take effect
                workRequest);

        Log.d(TAG, "Background notification worker scheduled (1h interval)");
    }

    /**
     * Cancel the periodic check.
     */
    public static void cancel(Context context) {
        WorkManager.getInstance(context).cancelUniqueWork(UNIQUE_WORK_NAME);
        Log.d(TAG, "Background notification worker cancelled");
    }
}

