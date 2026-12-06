package network.lynx.app;

import android.content.Context;
import android.content.SharedPreferences;
import android.util.Log;
import com.google.firebase.auth.FirebaseAuth;
import com.google.firebase.database.DataSnapshot;
import com.google.firebase.database.DatabaseError;
import com.google.firebase.database.DatabaseReference;
import com.google.firebase.database.FirebaseDatabase;
import com.google.firebase.database.ValueEventListener;
import java.util.ArrayList;
import java.util.List;

/**
 * BoostManager — Manages boost activation/deactivation STATE only.
 *
 * Rate calculations are delegated to MiningEngine (single source of truth).
 * This class is responsible for:
 * - Tracking which boosts are active
 * - Loading/saving boost state from Firebase and SharedPreferences
 * - Notifying listeners when boost state changes
 * - Scheduling boost expiration
 *
 * It is NOT responsible for:
 * - Computing mining rates (use MiningEngine)
 * - Firebase balance operations (use MiningRepository)
 *
 * All expiration/activity checks use AntiCheatValidator.getServerTime(), not the raw device
 * clock - this file used to run entirely on System.currentTimeMillis(), which let a rolled-back
 * device clock keep an active boost (e.g. the Day-7 streak finale, MiningEngine.getCurrentRatePerSecond()
 * reads isTemporaryBoostActive() directly into the live earning rate) from ever expiring.
 */
public class BoostManager {
    private static final String TAG = "BoostManager";
    private static BoostManager instance;
    private Context context;
    private SharedPreferences prefs;
    private DatabaseReference userRef;
    private String userId;

    // Rate constants are now in MiningEngine — these are kept for backward compatibility
    // in methods that return multiplier info, but calculations go through MiningEngine.
    private static final float AD_BOOST_MULTIPLIER = MiningEngine.AD_BOOST_MULTIPLIER;
    private static final float TEMPORARY_BOOST_MULTIPLIER = MiningEngine.TEMPORARY_BOOST_MULTIPLIER;
    private static final float TWITTER_BOOST_MULTIPLIER = MiningEngine.TWITTER_BOOST_MULTIPLIER;
    private static final float DAILY_CHECKIN_MULTIPLIER = MiningEngine.DAILY_CHECKIN_MULTIPLIER;
    public static final float TELEGRAM_BOOST_MULTIPLIER = 1.15f;
    public static final float DISCORD_BOOST_MULTIPLIER = 1.15f;
    public static final float YOUTUBE_BOOST_MULTIPLIER = 1.15f;
    public static final float SHARE_BOOST_MULTIPLIER = 1.10f;
    public static final float APP_RATING_MULTIPLIER = 1.20f;

    // Current boost states
    private boolean isAdWatched = false;
    private boolean isTemporaryBoostActive = false;
    private long temporaryBoostExpirationTime = 0;
    // Multiplier for the currently active temporary boost. Defaults to the classic 1.5x
    // temp boost; the ad-watch Boost tiers (Release 26) set this to 2x/3x/5x/10x.
    private float temporaryBoostMultiplier = TEMPORARY_BOOST_MULTIPLIER;
    private float permanentBoostMultiplier = 1.0f;
    private boolean hasPermanentBoost = false;

    // Daily & engagement boost states
    private boolean isTwitterBoostActive = false;
    private long twitterBoostExpirationTime = 0;
    private boolean isDailyCheckinBoostActive = false;
    private long dailyCheckinBoostExpirationTime = 0;
    private boolean isTelegramBoostActive = false;
    private long telegramBoostExpirationTime = 0;
    private boolean isDiscordBoostActive = false;
    private long discordBoostExpirationTime = 0;
    private boolean isYouTubeBoostActive = false;
    private long youtubeBoostExpirationTime = 0;
    private boolean isShareBoostActive = false;
    private long shareBoostExpirationTime = 0;
    private boolean hasRatedApp = false;

    // Listeners for boost changes
    private List<BoostChangeListener> listeners = new ArrayList<>();

    public interface BoostChangeListener {
        void onBoostStateChanged(float currentMiningRate, String boostInfo);
        void onPermanentBoostChanged(boolean hasPermanentBoost, float multiplier);
    }

    private BoostManager(Context context) {
        this.context = context.getApplicationContext();
        initializeBoostManager();
    }

    public static synchronized BoostManager getInstance(Context context) {
        if (instance == null) {
            instance = new BoostManager(context);
        }
        return instance;
    }

    public static BoostManager getInstance() {
        if (instance == null) {
            throw new IllegalStateException("BoostManager not initialized. Call getInstance(Context) first.");
        }
        return instance;
    }

    private void initializeBoostManager() {
        try {
            FirebaseAuth auth = FirebaseAuth.getInstance();
            if (auth.getCurrentUser() == null) {
                Log.e(TAG, "No user logged in, cannot initialize BoostManager");
                return;
            }
            userId = auth.getCurrentUser().getUid();
            prefs = context.getSharedPreferences("BoostManager_" + userId, Context.MODE_PRIVATE);
            userRef = FirebaseDatabase.getInstance().getReference("users").child(userId);

            loadCachedBoostStates();
            loadBoostStatesFromFirebase();
        } catch (Exception e) {
            Log.e(TAG, "Error initializing BoostManager", e);
        }
    }

    private void loadCachedBoostStates() {
        isAdWatched = prefs.getBoolean("isAdWatched", false);
        isTemporaryBoostActive = prefs.getBoolean("isTemporaryBoostActive", false);
        temporaryBoostExpirationTime = prefs.getLong("temporaryBoostExpirationTime", 0);
        temporaryBoostMultiplier = prefs.getFloat("temporaryBoostMultiplier", TEMPORARY_BOOST_MULTIPLIER);
        permanentBoostMultiplier = prefs.getFloat("permanentBoostMultiplier", 1.0f);
        hasPermanentBoost = prefs.getBoolean("hasPermanentBoost", false);

        // Load daily boost states
        isTwitterBoostActive = prefs.getBoolean("isTwitterBoostActive", false);
        twitterBoostExpirationTime = prefs.getLong("twitterBoostExpirationTime", 0);
        isDailyCheckinBoostActive = prefs.getBoolean("isDailyCheckinBoostActive", false);
        dailyCheckinBoostExpirationTime = prefs.getLong("dailyCheckinBoostExpirationTime", 0);
        isTelegramBoostActive = prefs.getBoolean("isTelegramBoostActive", false);
        telegramBoostExpirationTime = prefs.getLong("telegramBoostExpirationTime", 0);
        isDiscordBoostActive = prefs.getBoolean("isDiscordBoostActive", false);
        discordBoostExpirationTime = prefs.getLong("discordBoostExpirationTime", 0);
        isYouTubeBoostActive = prefs.getBoolean("isYouTubeBoostActive", false);
        youtubeBoostExpirationTime = prefs.getLong("youtubeBoostExpirationTime", 0);
        isShareBoostActive = prefs.getBoolean("isShareBoostActive", false);
        shareBoostExpirationTime = prefs.getLong("shareBoostExpirationTime", 0);
        hasRatedApp = prefs.getBoolean("hasRatedApp", false);

        // Check if boosts have expired
        checkAndDeactivateExpiredBoosts();
    }

    private void checkAndDeactivateExpiredBoosts() {
        long currentTime = AntiCheatValidator.getInstance(context).getServerTime();

        if (isTemporaryBoostActive && currentTime >= temporaryBoostExpirationTime) {
            deactivateTemporaryBoost();
        }

        if (isTwitterBoostActive && currentTime >= twitterBoostExpirationTime) {
            deactivateTwitterBoost();
        }

        if (isDailyCheckinBoostActive && currentTime >= dailyCheckinBoostExpirationTime) {
            deactivateDailyCheckinBoost();
        }

        if (isTelegramBoostActive && currentTime >= telegramBoostExpirationTime) {
            deactivateTelegramBoost();
        }

        if (isDiscordBoostActive && currentTime >= discordBoostExpirationTime) {
            deactivateDiscordBoost();
        }

        if (isYouTubeBoostActive && currentTime >= youtubeBoostExpirationTime) {
            deactivateYouTubeBoost();
        }

        if (isShareBoostActive && currentTime >= shareBoostExpirationTime) {
            deactivateShareBoost();
        }
    }

    private void loadBoostStatesFromFirebase() {
        if (userRef == null) {
            Log.e(TAG, "userRef is null, cannot load boost states");
            return;
        }

        // OPTIMIZATION: Use single value event listener instead of continuous listener
        // Load permanent boosts
        userRef.child("permanentBoosts").addListenerForSingleValueEvent(new ValueEventListener() {
            @Override
            public void onDataChange(DataSnapshot snapshot) {
                try {
                    boolean oldHasPermanentBoost = hasPermanentBoost;
                    float oldPermanentMultiplier = permanentBoostMultiplier;

                    permanentBoostMultiplier = 1.0f;
                    hasPermanentBoost = false;

                    if (snapshot.child("invite3Friends").exists()) {
                        Boolean isActive = snapshot.child("invite3Friends").getValue(Boolean.class);
                        if (isActive != null && isActive) {
                            Double multiplier = snapshot.child("invite3FriendsMultiplier").getValue(Double.class);
                            if (multiplier != null) {
                                permanentBoostMultiplier *= multiplier.floatValue();
                                hasPermanentBoost = true;
                            }
                        }
                    }

                    if (snapshot.child("appRating").exists()) {
                        Boolean isRated = snapshot.child("appRating").getValue(Boolean.class);
                        if (isRated != null && isRated) {
                            Double multiplier = snapshot.child("appRatingMultiplier").getValue(Double.class);
                            float rateMul = multiplier != null ? multiplier.floatValue() : APP_RATING_MULTIPLIER;
                            permanentBoostMultiplier *= rateMul;
                            hasPermanentBoost = true;
                            hasRatedApp = true;
                        }
                    }

                    // Cache the values
                    if (prefs != null) {
                        prefs.edit()
                                .putFloat("permanentBoostMultiplier", permanentBoostMultiplier)
                                .putBoolean("hasPermanentBoost", hasPermanentBoost)
                                .putBoolean("hasRatedApp", hasRatedApp)
                                .apply();
                    }

                    // Notify listeners if changed
                    if (oldHasPermanentBoost != hasPermanentBoost || oldPermanentMultiplier != permanentBoostMultiplier) {
                        notifyPermanentBoostChanged();
                    }
                    notifyBoostStateChanged();
                } catch (Exception e) {
                    Log.e(TAG, "Error processing permanent boosts", e);
                }
            }

            @Override
            public void onCancelled(DatabaseError error) {
                Log.e(TAG, "Error loading permanent boosts", error.toException());
            }
        });

        // Load active boosts from Firebase - also use single value listener
        userRef.child("activeBoosts").addListenerForSingleValueEvent(new ValueEventListener() {
            @Override
            public void onDataChange(DataSnapshot snapshot) {
                try {
                    long currentTime = AntiCheatValidator.getInstance(context).getServerTime();

                    // Check temporary boost
                    if (snapshot.child("temporaryBoost").exists()) {
                        Long expirationTime = snapshot.child("temporaryBoost").child("expirationTime").getValue(Long.class);
                        if (expirationTime != null && expirationTime > currentTime) {
                            activateTemporaryBoost(expirationTime);
                        } else if (isTemporaryBoostActive) {
                            deactivateTemporaryBoost();
                        }
                    }

                    // Check Twitter boost
                    if (snapshot.child("twitterFollow").exists()) {
                        Long expirationTime = snapshot.child("twitterFollow").child("expirationTime").getValue(Long.class);
                        if (expirationTime != null && expirationTime > currentTime) {
                            activateTwitterBoost(expirationTime);
                        } else if (isTwitterBoostActive) {
                            deactivateTwitterBoost();
                        }
                    }

                    // Check daily checkin boost
                    if (snapshot.child("dailyCheckin").exists()) {
                        Long expirationTime = snapshot.child("dailyCheckin").child("expirationTime").getValue(Long.class);
                        if (expirationTime != null && expirationTime > currentTime) {
                            activateDailyCheckinBoost(expirationTime);
                        } else if (isDailyCheckinBoostActive) {
                            deactivateDailyCheckinBoost();
                        }
                    }

                    // Check Telegram boost
                    if (snapshot.child("telegramJoin").exists()) {
                        Long expirationTime = snapshot.child("telegramJoin").child("expirationTime").getValue(Long.class);
                        if (expirationTime != null && expirationTime > currentTime) {
                            activateTelegramBoost(expirationTime);
                        } else if (isTelegramBoostActive) {
                            deactivateTelegramBoost();
                        }
                    }

                    // Check Discord boost
                    if (snapshot.child("discordJoin").exists()) {
                        Long expirationTime = snapshot.child("discordJoin").child("expirationTime").getValue(Long.class);
                        if (expirationTime != null && expirationTime > currentTime) {
                            activateDiscordBoost(expirationTime);
                        } else if (isDiscordBoostActive) {
                            deactivateDiscordBoost();
                        }
                    }

                    // Check YouTube boost
                    if (snapshot.child("youtubeSubscribe").exists()) {
                        Long expirationTime = snapshot.child("youtubeSubscribe").child("expirationTime").getValue(Long.class);
                        if (expirationTime != null && expirationTime > currentTime) {
                            activateYouTubeBoost(expirationTime);
                        } else if (isYouTubeBoostActive) {
                            deactivateYouTubeBoost();
                        }
                    }

                    // Check App Share boost
                    if (snapshot.child("appShare").exists()) {
                        Long expirationTime = snapshot.child("appShare").child("expirationTime").getValue(Long.class);
                        if (expirationTime != null && expirationTime > currentTime) {
                            activateShareBoost(expirationTime);
                        } else if (isShareBoostActive) {
                            deactivateShareBoost();
                        }
                    }
                } catch (Exception e) {
                    Log.e(TAG, "Error processing active boosts", e);
                }
            }

            @Override
            public void onCancelled(DatabaseError error) {
                Log.e(TAG, "Error loading active boosts", error.toException());
            }
        });
    }

    /**
     * Manually refresh boost states from Firebase
     * Call this when needed (e.g., when boost is activated)
     */
    public void refreshBoostStates() {
        loadBoostStatesFromFirebase();
    }

    // ==================== RATE CALCULATION (Delegated to MiningEngine) ====================
    //
    // All rate calculations now go through MiningEngine for centralization.
    // These methods are kept for backward compatibility but delegate internally.

    /**
     * @deprecated Use MiningEngine.getInstance(context).getCurrentRatePerSecond() instead
     */
    @Deprecated
    public float getCurrentMiningRatePerSecond() {
        try {
            return MiningEngine.getInstance(context).getCurrentRatePerSecond();
        } catch (Exception e) {
            // Fallback if MiningEngine not yet initialized
            return MiningEngine.BASE_RATE_PER_SECOND;
        }
    }

    /**
     * @deprecated Use MiningEngine.getInstance(context).getCurrentRatePerHour() instead
     */
    @Deprecated
    public float getCurrentMiningRatePerHour() {
        try {
            return MiningEngine.getInstance(context).getCurrentRatePerHour();
        } catch (Exception e) {
            return MiningEngine.BASE_RATE_PER_SECOND * 3600f;
        }
    }

    /**
     * @deprecated Use MiningEngine.getInstance(context).calculateMiningAmount(durationMs) instead
     */
    @Deprecated
    public float calculateMiningAmount(long durationMillis) {
        try {
            return (float) MiningEngine.getInstance(context).calculateMiningAmount(durationMillis);
        } catch (Exception e) {
            return MiningEngine.BASE_RATE_PER_SECOND * (durationMillis / 1000f);
        }
    }

    /**
     * @deprecated Use MiningEngine.getInstance(context).getTotalMultiplier() instead
     */
    @Deprecated
    public float getTotalMultiplier() {
        try {
            return MiningEngine.getInstance(context).getTotalMultiplier();
        } catch (Exception e) {
            return 1.0f;
        }
    }

    // BOOST ACTIVATION METHODS
    public void setAdWatched(boolean watched) {
        this.isAdWatched = watched;
        prefs.edit().putBoolean("isAdWatched", watched).apply();
        notifyMiningEngineRateChanged();
        notifyBoostStateChanged();
        Log.d(TAG, "Ad watched state changed: " + watched + ", New rate: " + getCurrentMiningRatePerHour() + " LYX/hour");
    }

    public void activateTemporaryBoost(long expirationTime) {
        activateTemporaryBoost(expirationTime, TEMPORARY_BOOST_MULTIPLIER);
    }

    /**
     * Activates a temporary mining-rate boost with a specific multiplier.
     * Used by the ad-watch Boost tiers (2x/3x/5x/10x), each unlocked by a different rewarded ad.
     */
    public void activateTemporaryBoost(long expirationTime, float multiplier) {
        this.isTemporaryBoostActive = true;
        this.temporaryBoostExpirationTime = expirationTime;
        this.temporaryBoostMultiplier = multiplier;
        prefs.edit()
                .putBoolean("isTemporaryBoostActive", true)
                .putLong("temporaryBoostExpirationTime", expirationTime)
                .putFloat("temporaryBoostMultiplier", multiplier)
                .apply();
        notifyMiningEngineRateChanged();
        logBoostActivation("TEMPORARY", multiplier, expirationTime);
        notifyBoostStateChanged();

        Log.d(TAG, "Temporary boost activated until: " + expirationTime + " at x" + multiplier + ", New rate: " + getCurrentMiningRatePerHour() + " LYX/hour");

        // Schedule deactivation
        scheduleBoostDeactivation(expirationTime - AntiCheatValidator.getInstance(context).getServerTime(), this::checkAndDeactivateTemporaryBoost);
    }

    public float getTemporaryBoostMultiplier() {
        return temporaryBoostMultiplier;
    }

    public void activateTwitterBoost(long expirationTime) {
        this.isTwitterBoostActive = true;
        this.twitterBoostExpirationTime = expirationTime;
        prefs.edit()
                .putBoolean("isTwitterBoostActive", true)
                .putLong("twitterBoostExpirationTime", expirationTime)
                .apply();
        notifyMiningEngineRateChanged();
        logBoostActivation("TWITTER", TWITTER_BOOST_MULTIPLIER, expirationTime);
        notifyBoostStateChanged();

        Log.d(TAG, "Twitter boost activated until: " + expirationTime + ", New rate: " + getCurrentMiningRatePerHour() + " LYX/hour");

        // Schedule deactivation
        scheduleBoostDeactivation(expirationTime - AntiCheatValidator.getInstance(context).getServerTime(), this::checkAndDeactivateTwitterBoost);
    }

    public void activateDailyCheckinBoost(long expirationTime) {
        this.isDailyCheckinBoostActive = true;
        this.dailyCheckinBoostExpirationTime = expirationTime;
        prefs.edit()
                .putBoolean("isDailyCheckinBoostActive", true)
                .putLong("dailyCheckinBoostExpirationTime", expirationTime)
                .apply();
        notifyMiningEngineRateChanged();
        logBoostActivation("DAILY_CHECKIN", DAILY_CHECKIN_MULTIPLIER, expirationTime);
        notifyBoostStateChanged();

        Log.d(TAG, "Daily checkin boost activated until: " + expirationTime + ", New rate: " + getCurrentMiningRatePerHour() + " LYX/hour");

        // Schedule deactivation
        scheduleBoostDeactivation(expirationTime - AntiCheatValidator.getInstance(context).getServerTime(), this::checkAndDeactivateDailyCheckinBoost);
    }

    public void activateTelegramBoost(long expirationTime) {
        this.isTelegramBoostActive = true;
        this.telegramBoostExpirationTime = expirationTime;
        prefs.edit()
                .putBoolean("isTelegramBoostActive", true)
                .putLong("telegramBoostExpirationTime", expirationTime)
                .apply();
        notifyMiningEngineRateChanged();
        logBoostActivation("TELEGRAM", TELEGRAM_BOOST_MULTIPLIER, expirationTime);
        notifyBoostStateChanged();
        Log.d(TAG, "Telegram boost activated until: " + expirationTime);
        scheduleBoostDeactivation(expirationTime - AntiCheatValidator.getInstance(context).getServerTime(), this::checkAndDeactivateTelegramBoost);
    }

    public void activateDiscordBoost(long expirationTime) {
        this.isDiscordBoostActive = true;
        this.discordBoostExpirationTime = expirationTime;
        prefs.edit()
                .putBoolean("isDiscordBoostActive", true)
                .putLong("discordBoostExpirationTime", expirationTime)
                .apply();
        notifyMiningEngineRateChanged();
        logBoostActivation("DISCORD", DISCORD_BOOST_MULTIPLIER, expirationTime);
        notifyBoostStateChanged();
        Log.d(TAG, "Discord boost activated until: " + expirationTime);
        scheduleBoostDeactivation(expirationTime - AntiCheatValidator.getInstance(context).getServerTime(), this::checkAndDeactivateDiscordBoost);
    }

    public void activateYouTubeBoost(long expirationTime) {
        this.isYouTubeBoostActive = true;
        this.youtubeBoostExpirationTime = expirationTime;
        prefs.edit()
                .putBoolean("isYouTubeBoostActive", true)
                .putLong("youtubeBoostExpirationTime", expirationTime)
                .apply();
        notifyMiningEngineRateChanged();
        logBoostActivation("YOUTUBE", YOUTUBE_BOOST_MULTIPLIER, expirationTime);
        notifyBoostStateChanged();
        Log.d(TAG, "YouTube boost activated until: " + expirationTime);
        scheduleBoostDeactivation(expirationTime - AntiCheatValidator.getInstance(context).getServerTime(), this::checkAndDeactivateYouTubeBoost);
    }

    public void activateShareBoost(long expirationTime) {
        this.isShareBoostActive = true;
        this.shareBoostExpirationTime = expirationTime;
        prefs.edit()
                .putBoolean("isShareBoostActive", true)
                .putLong("shareBoostExpirationTime", expirationTime)
                .apply();
        notifyMiningEngineRateChanged();
        logBoostActivation("SHARE", SHARE_BOOST_MULTIPLIER, expirationTime);
        notifyBoostStateChanged();
        Log.d(TAG, "Share boost activated until: " + expirationTime);
        scheduleBoostDeactivation(expirationTime - AntiCheatValidator.getInstance(context).getServerTime(), this::checkAndDeactivateShareBoost);
    }

    public void activateAppRatingBoost() {
        this.hasRatedApp = true;
        this.hasPermanentBoost = true;
        this.permanentBoostMultiplier *= APP_RATING_MULTIPLIER;
        prefs.edit()
                .putBoolean("hasRatedApp", true)
                .putBoolean("hasPermanentBoost", true)
                .putFloat("permanentBoostMultiplier", permanentBoostMultiplier)
                .apply();
        notifyMiningEngineRateChanged();
        notifyPermanentBoostChanged();
        notifyBoostStateChanged();
        Log.d(TAG, "App rating permanent boost activated");
    }

    private void scheduleBoostDeactivation(long delay, Runnable deactivationTask) {
        if (delay > 0) {
            android.os.Handler handler = new android.os.Handler(android.os.Looper.getMainLooper());
            handler.postDelayed(deactivationTask, delay);
        }
    }

    // BOOST DEACTIVATION METHODS
    public void deactivateTemporaryBoost() {
        this.isTemporaryBoostActive = false;
        this.temporaryBoostExpirationTime = 0;
        this.temporaryBoostMultiplier = TEMPORARY_BOOST_MULTIPLIER;
        prefs.edit()
                .putBoolean("isTemporaryBoostActive", false)
                .putLong("temporaryBoostExpirationTime", 0)
                .putFloat("temporaryBoostMultiplier", TEMPORARY_BOOST_MULTIPLIER)
                .apply();
        notifyMiningEngineRateChanged();
        logBoostDeactivation("TEMPORARY", "MANUAL");
        notifyBoostStateChanged();
        Log.d(TAG, "Temporary boost deactivated, New rate: " + getCurrentMiningRatePerHour() + " LYX/hour");
    }

    private void deactivateTwitterBoost() {
        this.isTwitterBoostActive = false;
        this.twitterBoostExpirationTime = 0;
        prefs.edit()
                .putBoolean("isTwitterBoostActive", false)
                .putLong("twitterBoostExpirationTime", 0)
                .apply();
        notifyMiningEngineRateChanged();
        logBoostDeactivation("TWITTER", "EXPIRED");
        notifyBoostStateChanged();
        Log.d(TAG, "Twitter boost deactivated, New rate: " + getCurrentMiningRatePerHour() + " LYX/hour");
    }

    private void deactivateDailyCheckinBoost() {
        this.isDailyCheckinBoostActive = false;
        this.dailyCheckinBoostExpirationTime = 0;
        prefs.edit()
                .putBoolean("isDailyCheckinBoostActive", false)
                .putLong("dailyCheckinBoostExpirationTime", 0)
                .apply();
        notifyMiningEngineRateChanged();
        logBoostDeactivation("DAILY_CHECKIN", "EXPIRED");
        notifyBoostStateChanged();
        Log.d(TAG, "Daily checkin boost deactivated, New rate: " + getCurrentMiningRatePerHour() + " LYX/hour");
    }

    public void deactivateTelegramBoost() {
        this.isTelegramBoostActive = false;
        this.telegramBoostExpirationTime = 0;
        prefs.edit()
                .putBoolean("isTelegramBoostActive", false)
                .putLong("telegramBoostExpirationTime", 0)
                .apply();
        notifyMiningEngineRateChanged();
        logBoostDeactivation("TELEGRAM", "EXPIRED");
        notifyBoostStateChanged();
    }

    public void deactivateDiscordBoost() {
        this.isDiscordBoostActive = false;
        this.discordBoostExpirationTime = 0;
        prefs.edit()
                .putBoolean("isDiscordBoostActive", false)
                .putLong("discordBoostExpirationTime", 0)
                .apply();
        notifyMiningEngineRateChanged();
        logBoostDeactivation("DISCORD", "EXPIRED");
        notifyBoostStateChanged();
    }

    public void deactivateYouTubeBoost() {
        this.isYouTubeBoostActive = false;
        this.youtubeBoostExpirationTime = 0;
        prefs.edit()
                .putBoolean("isYouTubeBoostActive", false)
                .putLong("youtubeBoostExpirationTime", 0)
                .apply();
        notifyMiningEngineRateChanged();
        logBoostDeactivation("YOUTUBE", "EXPIRED");
        notifyBoostStateChanged();
    }

    public void deactivateShareBoost() {
        this.isShareBoostActive = false;
        this.shareBoostExpirationTime = 0;
        prefs.edit()
                .putBoolean("isShareBoostActive", false)
                .putLong("shareBoostExpirationTime", 0)
                .apply();
        notifyMiningEngineRateChanged();
        logBoostDeactivation("SHARE", "EXPIRED");
        notifyBoostStateChanged();
    }

    private void checkAndDeactivateTemporaryBoost() {
        if (isTemporaryBoostActive && AntiCheatValidator.getInstance(context).getServerTime() >= temporaryBoostExpirationTime) {
            deactivateTemporaryBoost();
        }
    }

    private void checkAndDeactivateTwitterBoost() {
        if (isTwitterBoostActive && AntiCheatValidator.getInstance(context).getServerTime() >= twitterBoostExpirationTime) {
            deactivateTwitterBoost();
        }
    }

    private void checkAndDeactivateDailyCheckinBoost() {
        if (isDailyCheckinBoostActive && AntiCheatValidator.getInstance(context).getServerTime() >= dailyCheckinBoostExpirationTime) {
            deactivateDailyCheckinBoost();
        }
    }

    private void checkAndDeactivateTelegramBoost() {
        if (isTelegramBoostActive && AntiCheatValidator.getInstance(context).getServerTime() >= telegramBoostExpirationTime) {
            deactivateTelegramBoost();
        }
    }

    private void checkAndDeactivateDiscordBoost() {
        if (isDiscordBoostActive && AntiCheatValidator.getInstance(context).getServerTime() >= discordBoostExpirationTime) {
            deactivateDiscordBoost();
        }
    }

    private void checkAndDeactivateYouTubeBoost() {
        if (isYouTubeBoostActive && AntiCheatValidator.getInstance(context).getServerTime() >= youtubeBoostExpirationTime) {
            deactivateYouTubeBoost();
        }
    }

    private void checkAndDeactivateShareBoost() {
        if (isShareBoostActive && AntiCheatValidator.getInstance(context).getServerTime() >= shareBoostExpirationTime) {
            deactivateShareBoost();
        }
    }

    // GETTERS
    public boolean isAdWatched() { return isAdWatched; }
    public boolean isTemporaryBoostActive() {
        return isTemporaryBoostActive && AntiCheatValidator.getInstance(context).getServerTime() <= temporaryBoostExpirationTime;
    }
    public boolean hasPermanentBoost() { return hasPermanentBoost; }
    public float getPermanentBoostMultiplier() { return permanentBoostMultiplier; }
    public long getTemporaryBoostTimeRemaining() {
        if (!isTemporaryBoostActive) return 0;
        return Math.max(0, temporaryBoostExpirationTime - AntiCheatValidator.getInstance(context).getServerTime());
    }

    // New getters for daily & social boosts
    public boolean isTwitterBoostActive() {
        return isTwitterBoostActive && AntiCheatValidator.getInstance(context).getServerTime() <= twitterBoostExpirationTime;
    }

    public boolean isDailyCheckinBoostActive() {
        return isDailyCheckinBoostActive && AntiCheatValidator.getInstance(context).getServerTime() <= dailyCheckinBoostExpirationTime;
    }

    public boolean isTelegramBoostActive() {
        return isTelegramBoostActive && AntiCheatValidator.getInstance(context).getServerTime() <= telegramBoostExpirationTime;
    }

    public boolean isDiscordBoostActive() {
        return isDiscordBoostActive && AntiCheatValidator.getInstance(context).getServerTime() <= discordBoostExpirationTime;
    }

    public boolean isYouTubeBoostActive() {
        return isYouTubeBoostActive && AntiCheatValidator.getInstance(context).getServerTime() <= youtubeBoostExpirationTime;
    }

    public boolean isShareBoostActive() {
        return isShareBoostActive && AntiCheatValidator.getInstance(context).getServerTime() <= shareBoostExpirationTime;
    }

    public boolean hasRatedApp() {
        return hasRatedApp;
    }

    public long getTwitterBoostTimeRemaining() {
        if (!isTwitterBoostActive) return 0;
        return Math.max(0, twitterBoostExpirationTime - AntiCheatValidator.getInstance(context).getServerTime());
    }

    public long getDailyCheckinBoostTimeRemaining() {
        if (!isDailyCheckinBoostActive) return 0;
        return Math.max(0, dailyCheckinBoostExpirationTime - AntiCheatValidator.getInstance(context).getServerTime());
    }

    public long getTelegramBoostTimeRemaining() {
        if (!isTelegramBoostActive) return 0;
        return Math.max(0, telegramBoostExpirationTime - AntiCheatValidator.getInstance(context).getServerTime());
    }

    public long getDiscordBoostTimeRemaining() {
        if (!isDiscordBoostActive) return 0;
        return Math.max(0, discordBoostExpirationTime - AntiCheatValidator.getInstance(context).getServerTime());
    }

    public long getYouTubeBoostTimeRemaining() {
        if (!isYouTubeBoostActive) return 0;
        return Math.max(0, youtubeBoostExpirationTime - AntiCheatValidator.getInstance(context).getServerTime());
    }

    public long getShareBoostTimeRemaining() {
        if (!isShareBoostActive) return 0;
        return Math.max(0, shareBoostExpirationTime - AntiCheatValidator.getInstance(context).getServerTime());
    }

    /**
     * @deprecated Use MiningEngine.getInstance(context).getBoostInfo() instead
     */
    @Deprecated
    public String getBoostInfo() {
        try {
            return MiningEngine.getInstance(context).getBoostInfo();
        } catch (Exception e) {
            return "No boosts active";
        }
    }

    /**
     * @deprecated Use MiningEngine.getInstance(context).getBoostIndicators() instead
     */
    @Deprecated
    public String getBoostIndicators() {
        try {
            return MiningEngine.getInstance(context).getBoostIndicators();
        } catch (Exception e) {
            return "";
        }
    }

    /**
     * @deprecated Use MiningEngine.getInstance(context).getRateBreakdown() instead
     */
    @Deprecated
    public String getRateBreakdown() {
        try {
            return MiningEngine.getInstance(context).getRateBreakdown();
        } catch (Exception e) {
            return "Rate breakdown unavailable";
        }
    }

    /**
     * @deprecated Use MiningEngine.getInstance(context).getDailyMiningEstimate() instead
     */
    @Deprecated
    public float getDailyMiningEstimate() {
        try {
            return MiningEngine.getInstance(context).getDailyMiningEstimate();
        } catch (Exception e) {
            return MiningEngine.BASE_RATE_PER_SECOND * 3600f * 24f;
        }
    }

    // LISTENER MANAGEMENT
    public void addBoostChangeListener(BoostChangeListener listener) {
        if (!listeners.contains(listener)) {
            listeners.add(listener);
        }
    }

    public void removeBoostChangeListener(BoostChangeListener listener) {
        listeners.remove(listener);
    }

    private void notifyBoostStateChanged() {
        float currentRate;
        String boostInfo;
        try {
            MiningEngine engine = MiningEngine.getInstance(context);
            currentRate = engine.getCurrentRatePerHour();
            boostInfo = engine.getBoostInfo();
        } catch (Exception e) {
            currentRate = MiningEngine.BASE_RATE_PER_SECOND * 3600f;
            boostInfo = "No boosts active";
        }
        for (BoostChangeListener listener : listeners) {
            try {
                listener.onBoostStateChanged(currentRate, boostInfo);
            } catch (Exception e) {
                Log.e(TAG, "Error notifying boost change listener", e);
            }
        }
    }

    private void notifyPermanentBoostChanged() {
        notifyMiningEngineRateChanged();
        for (BoostChangeListener listener : listeners) {
            try {
                listener.onPermanentBoostChanged(hasPermanentBoost, permanentBoostMultiplier);
            } catch (Exception e) {
                Log.e(TAG, "Error notifying permanent boost change listener", e);
            }
        }
    }

    /**
     * Notify MiningEngine that boost state changed so it recalculates rate.
     */
    private void notifyMiningEngineRateChanged() {
        try {
            MiningEngine.getInstance(context).invalidateRate();
        } catch (Exception e) {
            Log.w(TAG, "MiningEngine not available for rate invalidation", e);
        }
    }

    /**
     * Log boost activation via MiningLogger
     */
    private void logBoostActivation(String boostType, float multiplier, long expirationTime) {
        try {
            MiningLogger.getInstance(context).logBoostActivated(boostType, multiplier, expirationTime);
        } catch (Exception e) {
            Log.w(TAG, "MiningLogger not available", e);
        }
    }

    /**
     * Log boost deactivation via MiningLogger
     */
    private void logBoostDeactivation(String boostType, String reason) {
        try {
            MiningLogger.getInstance(context).logBoostDeactivated(boostType, reason);
        } catch (Exception e) {
            Log.w(TAG, "MiningLogger not available", e);
        }
    }

    /**
     * Cleanup method to remove all listeners
     * Call this when the component using BoostManager is destroyed
     */
    public void cleanup() {
        listeners.clear();
        Log.d(TAG, "BoostManager listeners cleared");
    }

    /**
     * Reset the singleton instance - call this on logout
     * This ensures a fresh instance is created for the next user
     */
    public static synchronized void resetInstance() {
        if (instance != null) {
            instance.cleanup();
            instance = null;
            Log.d(TAG, "BoostManager instance reset");
        }
    }
}
