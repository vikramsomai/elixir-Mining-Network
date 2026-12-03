package network.lynx.app;

import android.app.Application;
import android.content.SharedPreferences;
import android.util.Log;

import androidx.annotation.NonNull;
import androidx.lifecycle.AndroidViewModel;
import androidx.lifecycle.LiveData;
import androidx.lifecycle.MutableLiveData;

import com.google.firebase.auth.FirebaseAuth;

/**
 * ViewModel for Mining Fragment — MVVM compliant.
 *
 * Architecture:
 * - MiningEngine: single source of truth for rates
 * - MiningRepository: all Firebase operations (with transactions)
 * - BoostManager: boost state only (no rate calculations)
 *
 * This ViewModel does NOT:
 * - Access Firebase directly
 * - Calculate mining rates
 * - Contain business logic
 */
public class MiningViewModel extends AndroidViewModel {
    private static final String TAG = "MiningViewModel";

    // LiveData exposed to UI
    private final MutableLiveData<Double> totalCoins = new MutableLiveData<>(0.0);
    private final MutableLiveData<Float> miningRate = new MutableLiveData<>(0.0f);
    private final MutableLiveData<String> boostInfo = new MutableLiveData<>("");
    private final MutableLiveData<Boolean> isLoading = new MutableLiveData<>(false);
    private final MutableLiveData<String> error = new MutableLiveData<>();
    private final MutableLiveData<Float> totalMultiplier = new MutableLiveData<>(1.0f);

    // Dependencies
    private MiningEngine miningEngine;
    private MiningRepository miningRepository;
    private BoostManager boostManager;
    private MiningEngine.RateChangeListener rateChangeListener;
    private BoostManager.BoostChangeListener boostChangeListener;
    private MiningRepository.BalanceObserver balanceObserver;

    private SharedPreferences prefs;
    private static final String PREFS_NAME = "mining_prefs";

    public MiningViewModel(@NonNull Application application) {
        super(application);
        initializeData();
    }

    private void initializeData() {
        try {
            prefs = getApplication().getSharedPreferences(PREFS_NAME, android.content.Context.MODE_PRIVATE);

            // Check if user is authenticated
            if (FirebaseAuth.getInstance().getCurrentUser() == null) {
                Log.e(TAG, "User not authenticated during ViewModel initialization");
                error.setValue("User not authenticated");
                return;
            }

            // Initialize dependencies
            miningEngine = MiningEngine.getInstance(getApplication());
            miningRepository = MiningRepository.getInstance(getApplication());
            boostManager = BoostManager.getInstance(getApplication());

            // Setup observers
            setupBalanceObserver();
            setupRateListener();
            setupBoostListener();

        } catch (Exception e) {
            Log.e(TAG, "Error initializing ViewModel", e);
            error.setValue("Failed to initialize: " + e.getMessage());
        }
    }

    /**
     * Observe balance changes from MiningRepository (single shared Firebase listener)
     */
    private void setupBalanceObserver() {
        if (miningRepository == null) return;

        isLoading.setValue(true);

        balanceObserver = balance -> {
            totalCoins.postValue(balance);

            // Cache locally
            if (prefs != null) {
                prefs.edit()
                        .putLong("last_balance", Double.doubleToLongBits(balance))
                        .putLong("last_update", System.currentTimeMillis())
                        .apply();
            }

            isLoading.postValue(false);
        };

        miningRepository.observeBalance(balanceObserver);
    }

    /**
     * Listen for rate changes from MiningEngine
     */
    private void setupRateListener() {
        if (miningEngine == null) return;

        rateChangeListener = (newRatePerHour, multiplier, rateBreakdown) -> {
            miningRate.postValue(newRatePerHour);
            totalMultiplier.postValue(multiplier);
            boostInfo.postValue(rateBreakdown);
        };

        miningEngine.addRateChangeListener(rateChangeListener);

        // Set initial values
        miningRate.setValue(miningEngine.getCurrentRatePerHour());
        totalMultiplier.setValue(miningEngine.getTotalMultiplier());
        boostInfo.setValue(miningEngine.getBoostInfo());
    }

    /**
     * Listen for boost state changes (updates rate via MiningEngine)
     */
    private void setupBoostListener() {
        if (boostManager == null) return;

        boostChangeListener = new BoostManager.BoostChangeListener() {
            @Override
            public void onBoostStateChanged(float currentMiningRate, String boostInfoStr) {
                // Rate comes from MiningEngine (via BoostManager delegation)
                miningRate.postValue(currentMiningRate);
                boostInfo.postValue(boostInfoStr);
            }

            @Override
            public void onPermanentBoostChanged(boolean hasPermanentBoost, float multiplier) {
                // MiningEngine already invalidated by BoostManager
                if (miningEngine != null) {
                    miningRate.postValue(miningEngine.getCurrentRatePerHour());
                    totalMultiplier.postValue(miningEngine.getTotalMultiplier());
                }
            }
        };

        boostManager.addBoostChangeListener(boostChangeListener);
    }

    // ==================== PUBLIC API ====================

    public LiveData<Double> getTotalCoins() {
        return totalCoins;
    }

    public LiveData<Float> getMiningRate() {
        return miningRate;
    }

    public LiveData<String> getBoostInfo() {
        return boostInfo;
    }

    public LiveData<Boolean> getIsLoading() {
        return isLoading;
    }

    public LiveData<String> getError() {
        return error;
    }

    public LiveData<Float> getTotalMultiplier() {
        return totalMultiplier;
    }

    /**
     * Refresh balance from Firebase
     */
    public void refreshData() {
        // MiningRepository's listener will auto-update; force rate recalculation
        if (miningEngine != null) {
            miningEngine.invalidateRate();
        }
    }

    /**
     * Atomically claim mining reward using Firebase Transaction.
     * This is the SAFE way to add tokens — prevents race conditions.
     *
     * @param amount Tokens to add
     * @param source Description (e.g., "MINING_SESSION")
     */
    public void claimReward(double amount, String source) {
        if (miningRepository == null) {
            error.setValue("Repository not initialized");
            return;
        }

        miningRepository.claimReward(amount, source, new MiningRepository.TransactionCallback() {
            @Override
            public void onSuccess(double newBalance) {
                totalCoins.postValue(newBalance);
                Log.d(TAG, "Reward claimed successfully: +" + amount + " = " + newBalance);
            }

            @Override
            public void onFailure(Exception e) {
                Log.e(TAG, "Failed to claim reward", e);
                error.postValue("Failed to claim reward: " + e.getMessage());
            }
        });
    }

    /**
     * Complete a mining session atomically
     * (sets mining inactive AND adds tokens in one operation)
     */
    public void completeMiningSession(double earnedTokens) {
        if (miningRepository == null) {
            error.setValue("Repository not initialized");
            return;
        }

        miningRepository.completeMiningSession(earnedTokens, "MINING_SESSION",
                new MiningRepository.TransactionCallback() {
                    @Override
                    public void onSuccess(double newBalance) {
                        totalCoins.postValue(newBalance);
                        Log.d(TAG, "Mining session completed: +" + earnedTokens + " = " + newBalance);
                    }

                    @Override
                    public void onFailure(Exception e) {
                        Log.e(TAG, "Failed to complete mining session", e);
                        error.postValue("Failed to save mining results: " + e.getMessage());
                    }
                });
    }

    /**
     * Update coins directly (backward compatibility for existing code).
     * Prefer claimReward() for new code.
     *
     * @deprecated Use claimReward(amount, source) instead for atomic updates
     */
    @Deprecated
    public void updateCoins(double newBalance) {
        totalCoins.setValue(newBalance);

        if (miningRepository != null) {
            miningRepository.setBalance(newBalance, new MiningRepository.OperationCallback() {
                @Override
                public void onSuccess() {
                    Log.d(TAG, "Balance set to " + newBalance);
                }

                @Override
                public void onFailure(Exception e) {
                    Log.e(TAG, "Failed to set balance", e);
                }
            });
        }
    }

    @Override
    protected void onCleared() {
        super.onCleared();

        // Cleanup MiningRepository observer
        if (miningRepository != null && balanceObserver != null) {
            miningRepository.removeBalanceObserver(balanceObserver);
        }

        // Cleanup MiningEngine listener
        if (miningEngine != null && rateChangeListener != null) {
            miningEngine.removeRateChangeListener(rateChangeListener);
        }

        // Cleanup BoostManager listener
        if (boostManager != null && boostChangeListener != null) {
            boostManager.removeBoostChangeListener(boostChangeListener);
        }
    }
}