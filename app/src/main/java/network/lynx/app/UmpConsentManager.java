package network.lynx.app;

import android.app.Activity;
import android.content.Context;
import android.util.Log;

import androidx.annotation.NonNull;

import com.google.android.ump.ConsentInformation;
import com.google.android.ump.ConsentRequestParameters;
import com.google.android.ump.UserMessagingPlatform;

import java.util.concurrent.atomic.AtomicBoolean;

/**
 * UmpConsentManager — Manages Google User Messaging Platform (UMP) consent flow
 * for GDPR/EEA/UK compliance before loading AdMob ads.
 */
public class UmpConsentManager {
    private static final String TAG = "UmpConsentManager";

    public interface ConsentCallback {
        void onConsentFinished();
    }

    public interface PrivacyFormCallback {
        void onFormDismissed();
    }

    public static void requestConsentAndInitializeAds(@NonNull Activity activity, @NonNull ConsentCallback callback) {
        // Guards against requestConsentInfoUpdate's failure listener and loadAndShowConsentFormIfRequired's
        // completion listener both firing (e.g. a late failure callback after the form already resolved),
        // which previously caused MobileAds.initialize() to run twice.
        AtomicBoolean callbackFired = new AtomicBoolean(false);
        Runnable finishOnce = () -> {
            if (callbackFired.compareAndSet(false, true)) {
                callback.onConsentFinished();
            }
        };

        ConsentRequestParameters params = new ConsentRequestParameters.Builder()
                .setTagForUnderAgeOfConsent(false)
                .build();

        ConsentInformation consentInformation = UserMessagingPlatform.getConsentInformation(activity);
        consentInformation.requestConsentInfoUpdate(
                activity,
                params,
                () -> UserMessagingPlatform.loadAndShowConsentFormIfRequired(
                        activity,
                        formError -> {
                            if (formError != null) {
                                Log.w(TAG, "UMP consent form error: " + formError.getMessage());
                            }
                            if (consentInformation.canRequestAds()) {
                                Log.d(TAG, "UMP Consent obtained, ads can be requested.");
                            }
                            finishOnce.run();
                        }
                ),
                requestConsentError -> {
                    Log.w(TAG, "UMP Consent info update failed: " + requestConsentError.getMessage());
                    finishOnce.run();
                }
        );
    }

    public static boolean canRequestAds(@NonNull Context context) {
        try {
            return UserMessagingPlatform.getConsentInformation(context).canRequestAds();
        } catch (Exception e) {
            return true;
        }
    }

    /**
     * True when the user is in a region (EEA/UK/CH) where a "Privacy Settings" entry
     * must be shown so they can revisit/change their ad consent choice at any time.
     */
    public static boolean isPrivacyOptionsRequired(@NonNull Context context) {
        try {
            return UserMessagingPlatform.getConsentInformation(context).getPrivacyOptionsRequirementStatus()
                    == ConsentInformation.PrivacyOptionsRequirementStatus.REQUIRED;
        } catch (Exception e) {
            return false;
        }
    }

    public static void showPrivacyOptionsForm(@NonNull Activity activity, @NonNull PrivacyFormCallback callback) {
        UserMessagingPlatform.showPrivacyOptionsForm(activity, formError -> {
            if (formError != null) {
                Log.w(TAG, "Privacy options form error: " + formError.getMessage());
            }
            callback.onFormDismissed();
        });
    }
}
