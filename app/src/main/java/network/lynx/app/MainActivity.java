package network.lynx.app;

import android.content.Intent;
import android.content.res.Configuration;
import android.os.Bundle;
import android.util.Log;
import android.view.View;
import android.widget.FrameLayout;

import androidx.activity.EdgeToEdge;
import androidx.activity.OnBackPressedCallback;
import androidx.annotation.NonNull;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.graphics.Insets;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowInsetsCompat;
import androidx.core.view.WindowInsetsControllerCompat;
import androidx.fragment.app.Fragment;
import androidx.fragment.app.FragmentManager;
import androidx.fragment.app.FragmentTransaction;

import com.google.android.material.bottomnavigation.BottomNavigationView;
import com.google.firebase.auth.FirebaseAuth;
import com.google.firebase.auth.FirebaseUser;
import com.google.firebase.database.DataSnapshot;
import com.google.firebase.database.DatabaseError;
import com.google.firebase.database.DatabaseReference;
import com.google.firebase.database.FirebaseDatabase;
import com.google.firebase.database.ValueEventListener;

import network.lynx.app.SeasonRolloverService;

import org.json.JSONException;
import org.json.JSONObject;
import java.util.concurrent.Executors;


public class MainActivity extends AppCompatActivity {
    private static final String TAG = "MainActivity";
    private static final int NOTIFICATION_PERMISSION_REQUEST_CODE = 1001;

    FrameLayout frameLayout;
    BottomNavigationView bottomNavigationView;
    private AdManager adManager;

    // Fragment instances for persistent state across tabs
    private Fragment homeFragment;
    private Fragment miningFragment;
    private Fragment squadFragment;
    private Fragment networkFragment;
    private Fragment profileFragment;
    private Fragment activeFragment;

    // FIX: Track current user to detect user changes
    private String currentUserId = null;
    private FirebaseAuth.AuthStateListener authStateListener;
    private com.google.firebase.database.ChildEventListener realTimeNotifListener;
    private DatabaseReference notifsRef;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        try {
            getWindow().setFormat(android.graphics.PixelFormat.RGBA_8888);
            getWindow().setFlags(
                    android.view.WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED,
                    android.view.WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED
            );
        } catch (Throwable ignored) {}
        try {
            EdgeToEdge.enable(this);
        } catch (Throwable ignored) {}
        setContentView(R.layout.activity_main);

        FirebaseUser currentUser = FirebaseAuth.getInstance().getCurrentUser();
        if (currentUser == null) {
            SessionManager.getInstance(this).performLogout(this);
            return;
        }

        currentUserId = currentUser.getUid();

        // 1. FAST FIRST-FRAME RENDERING: Setup views, navigation & initial fragment immediately
        setupViews();
        setupNavigation();

        // Load default fragment right away so initial frame draws in <16ms
        if (savedInstanceState == null) {
            handleTestNotificationIntent(getIntent());
            int targetTab = getIntent().getIntExtra("target_tab", -1);
            if (targetTab != -1 && bottomNavigationView != null) {
                bottomNavigationView.setSelectedItemId(targetTab);
            } else {
                String targetTabStr = getIntent().getStringExtra("target_tab");
                if (targetTabStr != null && bottomNavigationView != null) {
                    switch (targetTabStr) {
                        case "home":
                            bottomNavigationView.setSelectedItemId(R.id.navHome);
                            break;
                        case "mining":
                            bottomNavigationView.setSelectedItemId(R.id.navMining);
                            break;
                        case "network":
                            bottomNavigationView.setSelectedItemId(R.id.navSquad);
                            break;
                        case "squad":
                            bottomNavigationView.setSelectedItemId(R.id.navNetwork);
                            break;
                        case "profile":
                            bottomNavigationView.setSelectedItemId(R.id.navProfile);
                            break;
                        default:
                            loadFragment(new HomeFragment());
                            DeepLinkHandler.handleIntent(this, getIntent());
                    }
                } else {
                    loadFragment(new HomeFragment());
                    DeepLinkHandler.handleIntent(this, getIntent());
                }
            }
        }

        // 2. DEFERRED INITIALIZATION: Execute non-visual and network checks after first frame draw
        View rootContent = findViewById(android.R.id.content);
        if (rootContent != null) {
            rootContent.post(() -> {
                if (isFinishing() || isDestroyed()) return;

                // Offline gate check
                OfflineGate.attach(MainActivity.this);

                // Central user repository & background synchronization
                UserRepository.getInstance().initialize(MainActivity.this);

                // Auth state listener
                setupAuthStateListener();

                // Notification checks & listeners
                SmartNotificationService.recordAppOpen(MainActivity.this);
                // SmartNotificationScheduler is already scheduled off-thread in LynxApplication.

                // Android 13+: ask for POST_NOTIFICATIONS once on first launch. Previously this
                // was only requested when the user started a session from HomeFragment, so users
                // who never hit that path never granted it and every notification was dropped.
                checkAndRequestNotificationPermission();

                // Re-arm the session-complete notification from the live server session in case
                // the one-shot work scheduled at session start was lost.
                SessionNotificationScheduler.syncWithServer(MainActivity.this);
                if (currentUserId != null) {
                    checkForNotifications();
                    attachRealtimeNotificationListener(currentUserId);
                    // Move notifications out of /users/{uid} (no-op once moved), then drop
                    // ones older than 30 days (usually a no-op query).
                    NotificationStore.start(currentUserId);
                    HistoryTrimmer.trimOldNotifications(currentUserId);
                }

                // Inactivity lock check
                try {
                    InactivityLockManager.getInstance(MainActivity.this).recordActivity();
                    InactivityLockManager.getInstance(MainActivity.this).checkLockStatus();
                } catch (Exception e) {
                    Log.e(TAG, "InactivityLockManager init error", e);
                }

                // Check banned account state
                if (currentUserId != null) {
                    FirebaseDatabase.getInstance().getReference("users").child(currentUserId).child("isBanned")
                            .addListenerForSingleValueEvent(new ValueEventListener() {
                                @Override
                                public void onDataChange(@NonNull DataSnapshot snapshot) {
                                    Boolean banned = snapshot.getValue(Boolean.class);
                                    if (banned != null && banned) {
                                        DialogUtils.showSafe(new androidx.appcompat.app.AlertDialog.Builder(MainActivity.this)
                                                .setTitle("Account Suspended")
                                                .setMessage("Your account has been suspended for violating Lynx Network terms.")
                                                .setCancelable(false)
                                                .setPositiveButton("Exit", (dialog, which) -> {
                                                    SessionManager.getInstance(MainActivity.this).performLogout(MainActivity.this);
                                                }), MainActivity.this);
                                    }
                                }

                                @Override
                                public void onCancelled(@NonNull DatabaseError error) {}
                            });
                }

                // Preload ads if UMP consent is active
                if (UmpConsentManager.canRequestAds(MainActivity.this)) {
                    initializeAdManager();
                }

                // Remote In-App Update check
                try {
                    AppUpdateHelper.getInstance().checkForUpdate(MainActivity.this, false);
                } catch (Exception e) {
                    Log.e(TAG, "Failed to initialize update check", e);
                }

                // Background worker threads for security, FCM & ads config
                final String uid = currentUserId;
                Executors.newSingleThreadExecutor().execute(() -> {
                    try {
                        FCMTokenManager.getInstance(MainActivity.this).initializeToken();
                        FCMTokenManager.getInstance(MainActivity.this).subscribeToAnnouncementsTopic();
                        LegacyMigrationManager.checkAndMigrateUser(MainActivity.this);
                        RewardedAdManager.getInstance().syncDailyCapFromServer();
                        // Referral rewards (+500 each side) are paid by the server's hourly
                        // verifyReferralsServerSide job; nothing to do on the device.
                        SeasonRolloverService.getInstance(MainActivity.this).checkAndRollover((activeSeason, seasonCoins, rolledOver) ->
                                Log.d(TAG, "Season rollover check complete - activeSeason: " + activeSeason + ", seasonCoins: " + seasonCoins + ", rolledOver: " + rolledOver));

                        if (uid != null) {
                            DeviceSecurityManager.getInstance(MainActivity.this).verifyDeviceAndRegister(uid, isFlagged -> {
                                if (isFlagged) {
                                    Log.w(TAG, "Device registered: Account flagged for multi-account activity");
                                }
                            });
                            ActiveDaysTracker.recordActiveDay();
                        }
                    } catch (Exception e) {
                        Log.e(TAG, "Deferred background init error", e);
                    }
                });
            });
        }
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        handleTestNotificationIntent(intent);
        int targetTab = intent != null ? intent.getIntExtra("target_tab", -1) : -1;
        if (targetTab != -1 && bottomNavigationView != null) {
            bottomNavigationView.setSelectedItemId(targetTab);
        } else {
            // Handle string-based target_tab (home, network, squad, profile)
            String targetTabStr = intent != null ? intent.getStringExtra("target_tab") : null;
            if (targetTabStr != null && bottomNavigationView != null) {
                switch (targetTabStr) {
                    case "home":
                        bottomNavigationView.setSelectedItemId(R.id.navHome);
                        break;
                    case "mining":
                        bottomNavigationView.setSelectedItemId(R.id.navMining);
                        break;
                    case "network":
                        bottomNavigationView.setSelectedItemId(R.id.navSquad);
                        break;
                    case "squad":
                        bottomNavigationView.setSelectedItemId(R.id.navNetwork);
                        break;
                    case "profile":
                        bottomNavigationView.setSelectedItemId(R.id.navProfile);
                        break;
                    default:
                        DeepLinkHandler.handleIntent(this, intent);
                }
            } else {
                // Handle deep link from notification when app is already running
                DeepLinkHandler.handleIntent(this, intent);
            }
        }
        // Record activity
        try {
            InactivityLockManager.getInstance(this).recordActivity();
        } catch (Exception e) {
            Log.e(TAG, "Activity record error", e);
        }
    }

    private void handleTestNotificationIntent(Intent intent) {
        if (intent == null || !intent.hasExtra("test_notif")) return;
        String test = intent.getStringExtra("test_notif");
        if ("reward".equals(test)) {
            NotificationHelper.getInstance(this).showRewardEarned("Streak Reward Claimed", 5.0, "Day 1 Streak");
        } else if ("mining_start".equals(test)) {
            NotificationHelper.getInstance(this).showMiningStarted(4.5);
        } else if ("mining_complete".equals(test)) {
            NotificationHelper.getInstance(this).showMiningComplete(108.0);
        } else if ("squad_ping".equals(test)) {
            NotificationHelper.getInstance(this).showSquadPingReceived("A teammate is reminding you to activate your daily LYX pioneer");
        } else if ("app_update".equals(test)) {
            AppUpdateHelper.getInstance().showUpdateDialog(
                    this,
                    "4.1.0",
                    "• Lynx 2.0 loyalty rewards & season leaderboards\n• 100:1 redenomination active\n• Live mining sync & performance improvements",
                    false,
                    null
            );
        }
    }

    private void initializeAdManager() {
        adManager = AdManager.getInstance();

        // Smart preload both rewarded units immediately on MainActivity init for zero-latency UX
        // Only preloads if user is eligible under caps and cooldowns
        adManager.smartPreloadRewardedAd(this, AdManager.RewardedPlacementType.MINING_BOOST);
        adManager.smartPreloadRewardedAd(this, AdManager.RewardedPlacementType.DAILY_STREAK_2X);
        // Interstitials removed: ads are 100% opt-in rewarded only
    }

    /**
     * FIX: Setup auth state listener to detect user changes and refresh data
     */
    private void setupAuthStateListener() {
        authStateListener = firebaseAuth -> {
            if (firebaseAuth.getCurrentUser() != null) {
                String newUserId = firebaseAuth.getCurrentUser().getUid();

                // If user changed, reload the current fragment to refresh data
                if (currentUserId != null && !currentUserId.equals(newUserId)) {
                    Log.d(TAG, "User changed from " + currentUserId + " to " + newUserId);
                    currentUserId = newUserId;

                    // Reload the home fragment to refresh with new user data
                    homeFragment = null;
                    networkFragment = null;
                    profileFragment = null;
                    activeFragment = null;
                    switchTab(R.id.navHome);
                    bottomNavigationView.setSelectedItemId(R.id.navHome);
                } else if (currentUserId == null) {
                    currentUserId = newUserId;
                }
            } else if (currentUserId != null) {
                // User signed out from an active session
                currentUserId = null;
                if (!SessionManager.isLoggingOut() && !isFinishing() && !isDestroyed()) {
                    SessionManager.getInstance(this).performLogout(this);
                } else if (!isFinishing()) {
                    finish();
                }
            }
        };
    }

    @Override
    protected void onStart() {
        super.onStart();
        if (authStateListener != null) {
            FirebaseAuth.getInstance().addAuthStateListener(authStateListener);
        }
    }

    @Override
    protected void onStop() {
        super.onStop();
        if (authStateListener != null) {
            FirebaseAuth.getInstance().removeAuthStateListener(authStateListener);
        }
    }

    private void setupViews() {
        frameLayout = findViewById(R.id.framelayout);
        bottomNavigationView = findViewById(R.id.bottomview);

        // Status bar insets: dispatch to fragment roots so scrolling content never
        // overlaps the system status bar (clock / signal / battery).
        if (frameLayout != null) {
            ViewCompat.setOnApplyWindowInsetsListener(frameLayout, (v, insets) -> {
                Insets status = insets.getInsets(WindowInsetsCompat.Type.statusBars());
                v.setPadding(v.getPaddingLeft(), status.top, v.getPaddingRight(), v.getPaddingBottom());
                return insets;
            });
        }

        View bottomContainer = findViewById(R.id.bottom_container);
        if (bottomContainer != null) {
            ViewCompat.setOnApplyWindowInsetsListener(bottomContainer, (v, insets) -> {
                Insets navInsets = insets.getInsets(WindowInsetsCompat.Type.navigationBars());
                v.setPadding(0, 0, 0, navInsets.bottom);
                return insets;
            });
        }
    }

    private int homeBadgeCount = 0;

    /**
     * Unread notifications + new announcements, shown as a badge on the Home tab. Hidden while
     * Home is open: the bell on Home already shows the same count.
     */
    public void setHomeBadgeCount(int count) {
        homeBadgeCount = count;
        if (isFinishing() || isDestroyed() || bottomNavigationView == null) return;
        try {
            if (count > 0 && bottomNavigationView.getSelectedItemId() != R.id.navHome) {
                com.google.android.material.badge.BadgeDrawable b = bottomNavigationView.getOrCreateBadge(R.id.navHome);
                b.setBackgroundColor(androidx.core.content.ContextCompat.getColor(this, R.color.colorPrimary));
                b.setBadgeTextColor(androidx.core.content.ContextCompat.getColor(this, R.color.white));
                b.setMaxCharacterCount(2); // 9+
                b.setNumber(count);
                b.setVisible(true);
            } else {
                bottomNavigationView.removeBadge(R.id.navHome);
            }
        } catch (Exception e) {
            Log.w(TAG, "setHomeBadgeCount failed: " + e.getMessage());
        }
    }

    private void setupNavigation() {
        if (bottomNavigationView == null) return;
        bottomNavigationView.setOnItemSelectedListener(item -> {
            int itemId = item.getItemId();
            try {
                switchTab(itemId);
                // The selection changes after this listener returns, so re-apply the badge then.
                bottomNavigationView.post(() -> setHomeBadgeCount(homeBadgeCount));
            } catch (Exception e) {
                Log.e(TAG, "Error switching tab: " + e.getMessage());
            }
            return true;
        });

        // Setup back press handling using modern API
        getOnBackPressedDispatcher().addCallback(this, new OnBackPressedCallback(true) {
            @Override
            public void handleOnBackPressed() {
                if (bottomNavigationView != null && bottomNavigationView.getSelectedItemId() != R.id.navHome) {
                    // If not on home, go to home first
                    bottomNavigationView.setSelectedItemId(R.id.navHome);
                } else {
                    // Exit the app
                    finish();
                }
            }
        });
    }

    public void switchTab(int itemId) {
        if (isFinishing() || isDestroyed()) return;

        FragmentManager fragmentManager = getSupportFragmentManager();
        Fragment targetFragment = null;
        String tag = "";

        if (itemId == R.id.navHome) {
            if (homeFragment == null) homeFragment = fragmentManager.findFragmentByTag("tag_home");
            if (homeFragment == null) homeFragment = new HomeFragment();
            targetFragment = homeFragment;
            tag = "tag_home";
        } else if (itemId == R.id.navMining) {
            if (miningFragment == null) miningFragment = fragmentManager.findFragmentByTag("tag_mining");
            if (miningFragment == null) miningFragment = new MiningFragment();
            targetFragment = miningFragment;
            tag = "tag_mining";
        } else if (itemId == R.id.navSquad) {
            if (squadFragment == null) squadFragment = fragmentManager.findFragmentByTag("tag_squad");
            if (squadFragment == null) squadFragment = new ReferralFragment();
            targetFragment = squadFragment;
            tag = "tag_squad";
        } else if (itemId == R.id.navNetwork) {
            if (networkFragment == null) networkFragment = fragmentManager.findFragmentByTag("tag_network");
            if (networkFragment == null) networkFragment = new NetworkFragment();
            targetFragment = networkFragment;
            tag = "tag_network";
        } else if (itemId == R.id.navProfile) {
            if (profileFragment == null) profileFragment = fragmentManager.findFragmentByTag("tag_profile");
            if (profileFragment == null) profileFragment = new ProfileFragment();
            targetFragment = profileFragment;
            tag = "tag_profile";
        }

        if (targetFragment == null || targetFragment == activeFragment) {
            return;
        }

        FragmentTransaction transaction = fragmentManager.beginTransaction();
        transaction.setReorderingAllowed(true);
        // Hide every other visible tab, not just activeFragment: after the system recreates the
        // activity (or on account switch) activeFragment is null while restored tabs are still
        // attached and visible, so the new tab was drawn on top of an old one.
        for (Fragment f : fragmentManager.getFragments()) {
            if (f != targetFragment && f.getId() == R.id.framelayout && f.isAdded() && !f.isHidden()) {
                transaction.hide(f);
            }
        }

        if (!targetFragment.isAdded()) {
            transaction.add(R.id.framelayout, targetFragment, tag);
        } else {
            transaction.show(targetFragment);
        }

        try {
            transaction.commitAllowingStateLoss();
            activeFragment = targetFragment;
        } catch (Exception e) {
            Log.e(TAG, "Error switching tab to " + tag, e);
        }
    }

    public void loadFragment(Fragment fragment) {
        try {
            if (isFinishing() || isDestroyed() || fragment == null) {
                Log.w(TAG, "Activity is finishing or null fragment");
                return;
            }

            if (fragment instanceof HomeFragment) {
                if (bottomNavigationView != null) bottomNavigationView.setSelectedItemId(R.id.navHome);
                else switchTab(R.id.navHome);
                return;
            } else if (fragment instanceof MiningFragment) {
                if (bottomNavigationView != null) bottomNavigationView.setSelectedItemId(R.id.navMining);
                else switchTab(R.id.navMining);
                return;
            } else if (fragment instanceof NetworkFragment) {
                if (bottomNavigationView != null) bottomNavigationView.setSelectedItemId(R.id.navNetwork);
                else switchTab(R.id.navNetwork);
                return;
            } else if (fragment instanceof ReferralFragment) {
                if (bottomNavigationView != null) bottomNavigationView.setSelectedItemId(R.id.navSquad);
                else switchTab(R.id.navSquad);
                return;
            } else if (fragment instanceof ProfileFragment) {
                if (bottomNavigationView != null) bottomNavigationView.setSelectedItemId(R.id.navProfile);
                else switchTab(R.id.navProfile);
                return;
            }

            FragmentManager fragmentManager = getSupportFragmentManager();
            FragmentTransaction fragmentTransaction = fragmentManager.beginTransaction();
            if (activeFragment != null) {
                fragmentTransaction.hide(activeFragment);
            }
            fragmentTransaction.add(R.id.framelayout, fragment);
            fragmentTransaction.addToBackStack(null);
            fragmentTransaction.commitAllowingStateLoss();
        } catch (Exception e) {
            Log.e(TAG, "Error in loadFragment: " + e.getMessage());
        }
    }

    private void checkAndRequestNotificationPermission() {
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.TIRAMISU) {
            android.content.SharedPreferences permPrefs =
                    getSharedPreferences("notif_permission_prefs", MODE_PRIVATE);
            if (!permPrefs.getBoolean("asked_on_first_launch", false)
                    && checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) != android.content.pm.PackageManager.PERMISSION_GRANTED) {
                permPrefs.edit().putBoolean("asked_on_first_launch", true).apply();
                Log.d(TAG, "Requesting POST_NOTIFICATIONS permission");
                requestPermissions(new String[]{android.Manifest.permission.POST_NOTIFICATIONS}, NOTIFICATION_PERMISSION_REQUEST_CODE);
                return; // battery prompt follows the permission result, never on top of it
            }
        }
        maybePromptBatteryOptimization();
    }

    /**
     * Phones from these makers kill background work (WorkManager jobs, alarms) unless the app
     * is exempt from battery optimisation, which is the usual reason reminders never arrive.
     * Ask once, and only open the system settings screen (no restricted permission needed).
     */
    private void maybePromptBatteryOptimization() {
        try {
            if (android.os.Build.VERSION.SDK_INT < android.os.Build.VERSION_CODES.M) return;
            String maker = android.os.Build.MANUFACTURER == null ? ""
                    : android.os.Build.MANUFACTURER.toLowerCase(java.util.Locale.US);
            String[] aggressive = {"xiaomi", "redmi", "poco", "huawei", "honor", "oppo", "vivo",
                    "realme", "oneplus", "meizu", "asus", "tecno", "infinix", "itel", "samsung"};
            boolean isAggressive = false;
            for (String m : aggressive) {
                if (maker.contains(m)) { isAggressive = true; break; }
            }
            if (!isAggressive) return;

            android.content.SharedPreferences prefs =
                    getSharedPreferences("notif_permission_prefs", MODE_PRIVATE);

            // Xiaomi/Oppo/Vivo/Huawei: the "Autostart" switch (off by default) is what stops
            // pushes from reaching a closed app; battery optimisation alone does not fix it.
            if (AutoStartHelper.hasAutoStartSwitch() && !prefs.getBoolean("autostart_prompt_shown", false)
                    && androidx.core.app.NotificationManagerCompat.from(this).areNotificationsEnabled()
                    && !isFinishing() && !isDestroyed()) {
                prefs.edit().putBoolean("autostart_prompt_shown", true)
                        .putBoolean("battery_prompt_shown", true).apply();
                new androidx.appcompat.app.AlertDialog.Builder(this)
                        .setTitle("Turn on Autostart for reminders")
                        .setMessage("Your phone blocks notifications while Lynx is closed. "
                                + "On the next screen, turn on Autostart for Lynx so you get "
                                + "\"session finished\" and streak reminders on time.")
                        .setPositiveButton("Turn on", (d, w) -> AutoStartHelper.open(this))
                        .setNegativeButton("Not now", null)
                        .show();
                return;
            }

            if (prefs.getBoolean("battery_prompt_shown", false)) return;

            android.os.PowerManager pm = (android.os.PowerManager) getSystemService(POWER_SERVICE);
            if (pm == null || pm.isIgnoringBatteryOptimizations(getPackageName())) return;
            if (!androidx.core.app.NotificationManagerCompat.from(this).areNotificationsEnabled()) return;
            if (isFinishing() || isDestroyed()) return;

            prefs.edit().putBoolean("battery_prompt_shown", true).apply();
            new androidx.appcompat.app.AlertDialog.Builder(this)
                    .setTitle("Get session & streak reminders")
                    .setMessage("Your phone's battery saver can block reminders when the app is closed. "
                            + "Set Lynx to \"Unrestricted\" / \"Don't optimise\" so you never miss a "
                            + "finished session or a streak.")
                    .setPositiveButton("Open settings", (d, w) -> {
                        try {
                            startActivity(new android.content.Intent(
                                    android.provider.Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS));
                        } catch (Exception e) {
                            Log.w(TAG, "Battery optimisation settings unavailable", e);
                        }
                    })
                    .setNegativeButton("Not now", null)
                    .show();
        } catch (Exception e) {
            Log.w(TAG, "Battery optimisation prompt failed", e);
        }
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, @NonNull String[] permissions, @NonNull int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode == NOTIFICATION_PERMISSION_REQUEST_CODE) {
            if (grantResults.length > 0 && grantResults[0] == android.content.pm.PackageManager.PERMISSION_GRANTED) {
                Log.d(TAG, "POST_NOTIFICATIONS permission granted by user");
                NotificationHelper.getInstance(this); // Pre-warm channels
                maybePromptBatteryOptimization();
            } else {
                Log.w(TAG, "POST_NOTIFICATIONS permission denied by user");
            }
        }
    }

    private void attachRealtimeNotificationListener(String userId) {
        if (userId == null) return;
        try {
            notifsRef = NotificationStore.ref(userId);
            final long sessionStartTime = System.currentTimeMillis() - 5000L; // 5s window

            realTimeNotifListener = new com.google.firebase.database.ChildEventListener() {
                @Override
                public void onChildAdded(@NonNull DataSnapshot snapshot, String previousChildName) {
                    try {
                        Long timestamp = snapshot.child("timestamp").getValue(Long.class);
                        if (timestamp != null && timestamp >= sessionStartTime) {
                            Boolean read = snapshot.child("read").getValue(Boolean.class);
                            if (read != null && !read) {
                                String type = snapshot.child("type").getValue(String.class);
                                String message = snapshot.child("message").getValue(String.class);

                                if ("referral_ping".equals(type) && message != null) {
                                    NotificationHelper.getInstance(MainActivity.this).showSquadPingReceived(message);
                                }
                                // New unread notification: refresh the Home bell + nav badge.
                                if (homeFragment instanceof HomeFragment && homeFragment.isAdded()) {
                                    ((HomeFragment) homeFragment).refreshUnreadBadge();
                                } else {
                                    AnnouncementStore.countUnread(MainActivity.this, MainActivity.this::setHomeBadgeCount);
                                }
                            }
                        }
                    } catch (Exception e) {
                        Log.e(TAG, "Error in realtime notification listener", e);
                    }
                }

                @Override public void onChildChanged(@NonNull DataSnapshot snapshot, String previousChildName) {}
                @Override public void onChildRemoved(@NonNull DataSnapshot snapshot) {}
                @Override public void onChildMoved(@NonNull DataSnapshot snapshot, String previousChildName) {}
                @Override public void onCancelled(@NonNull DatabaseError error) {}
            };

            notifsRef.orderByChild("timestamp").startAt(sessionStartTime).addChildEventListener(realTimeNotifListener);
        } catch (Exception e) {
            Log.e(TAG, "Failed to attach realtime notification listener", e);
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        enforceStatusBarIconPolarity();
        RewardedAdManager.getInstance().registerActiveActivity(this);
        AppUpdateHelper.getInstance().onResume(this);

        // Auto-sync email verification if user verified in external browser/email app
        FirebaseUser currentUser = FirebaseAuth.getInstance().getCurrentUser();
        if (currentUser != null && !currentUser.isEmailVerified()) {
            currentUser.reload().addOnCompleteListener(task -> {
                if (currentUser.isEmailVerified()) {
                    EmailVerificationHelper.syncVerifiedToDatabase(this, currentUser.getUid());
                }
            });
        }
    }

    /**
     * Enforce light/dark status bar icons based on current night mode so icons
     * always contrast against the (transparent) status bar background.
     */
    private void enforceStatusBarIconPolarity() {
        if (android.os.Build.VERSION.SDK_INT < android.os.Build.VERSION_CODES.R) {
            return;
        }
        WindowInsetsControllerCompat controller =
                ViewCompat.getWindowInsetsController(getWindow().getDecorView());
        if (controller == null) {
            return;
        }
        boolean isNightMode =
                (getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK)
                        == Configuration.UI_MODE_NIGHT_YES;
        // Light icons on dark background (night mode) => false
        // Dark icons on light background (light mode) => true
        controller.setAppearanceLightStatusBars(!isNightMode);
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == AppUpdateHelper.REQUEST_CODE_APP_UPDATE) {
            if (resultCode != RESULT_OK) {
                Log.d(TAG, "Update flow failed or cancelled by user. Result code: " + resultCode);
            }
            AppUpdateHelper.getInstance().onUpdateFlowResult(this, resultCode);
        }
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        AppUpdateHelper.getInstance().onDestroy();
        if (adManager != null) {
            adManager.clearCache();
        }
        if (notifsRef != null && realTimeNotifListener != null) {
            try {
                notifsRef.removeEventListener(realTimeNotifListener);
            } catch (Exception ignored) {}
        }
    }

    private void checkForNotifications() {
        try {
            if (FirebaseAuth.getInstance().getCurrentUser() == null) {
                Log.w(TAG, "No user logged in, skipping notification check");
                return;
            }

            String userId = FirebaseAuth.getInstance().getCurrentUser().getUid();
            DatabaseReference userRef = FirebaseDatabase.getInstance().getReference("users").child(userId);

            NotificationStore.ref(userId).orderByChild("read").equalTo(false).limitToLast(30)
                    .addListenerForSingleValueEvent(new ValueEventListener() {
                        @Override
                        public void onDataChange(@NonNull DataSnapshot snapshot) {
                            if (snapshot.exists()) {
                                int unreadCount = (int) snapshot.getChildrenCount();
                                android.content.SharedPreferences notifCountPrefs =
                                        getSharedPreferences("lynx_notif_meta", MODE_PRIVATE);
                                if (notifCountPrefs.getInt("last_unread_" + userId, -1) != unreadCount) {
                                    notifCountPrefs.edit().putInt("last_unread_" + userId, unreadCount).apply();
                                    userRef.child("unreadNotifications").setValue(unreadCount);
                                }

                                for (DataSnapshot notificationSnapshot : snapshot.getChildren()) {
                                    String type = notificationSnapshot.child("type").getValue(String.class);
                                    String message = notificationSnapshot.child("message").getValue(String.class);
                                    if ("referral_ping".equals(type) && message != null) {
                                        if (!isFinishing() && !isDestroyed()) {
                                            ToastUtils.showInfo(MainActivity.this, message);
                                        }
                                        NotificationHelper.getInstance(MainActivity.this).showSquadPingReceived(message);
                                    }
                                }
                            }
                        }

                        @Override
                        public void onCancelled(@NonNull DatabaseError error) {
                            Log.e(TAG, "Failed to check notifications", error.toException());
                        }
                    });
        } catch (Exception e) {
            Log.e(TAG, "Error checking notifications", e);
        }
    }
}
