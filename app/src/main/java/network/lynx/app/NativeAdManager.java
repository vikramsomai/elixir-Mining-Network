package network.lynx.app;

import android.content.Context;
import android.content.SharedPreferences;
import android.util.Log;
import android.view.LayoutInflater;
import android.view.View;
import android.widget.Button;
import android.widget.ImageView;
import android.widget.RatingBar;
import android.widget.TextView;

import androidx.annotation.NonNull;

import com.google.android.gms.ads.AdListener;
import com.google.android.gms.ads.AdLoader;
import com.google.android.gms.ads.AdRequest;
import com.google.android.gms.ads.LoadAdError;
import com.google.android.gms.ads.nativead.MediaView;
import com.google.android.gms.ads.nativead.NativeAd;
import com.google.android.gms.ads.nativead.NativeAdOptions;
import com.google.android.gms.ads.nativead.NativeAdView;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * NATIVE AD MANAGER
 *
 * Native ads have significantly higher CPM (2-5x) compared to banner ads because:
 * - Better user experience (blends with content)
 * - Higher engagement rates
 * - Lower ad blindness
 * - Premium advertiser demand
 *
 * Best practices implemented:
 * - Pre-loading for instant display
 * - Caching with expiration
 * - Multiple ad unit support
 * - Proper lifecycle management
 * - Load-once-per-session for home native ad
 */
public class NativeAdManager {
    private static final String TAG = "NativeAdManager";
    private static NativeAdManager instance;

    // Native Ad Units - Higher CPM than banners
    public static final String NATIVE_AD_HOME = "ca-app-pub-1396109779371789/5253590311";
    public static final String NATIVE_AD_FEED = "ca-app-pub-1396109779371789/5253590311";
    public static final String NATIVE_AD_REWARDS = "ca-app-pub-1396109779371789/5253590311";

    // Cache key for the second Home feed placement. Requests the same ad unit above
    // (concurrent requests to one ad unit are fine) but keeps its own NativeAd instance —
    // a single NativeAd must never back two live NativeAdViews at once.
    public static final String NATIVE_AD_HOME_SECONDARY_KEY = "home_feed_secondary";
    public static final String NATIVE_AD_NETWORK_KEY = "network_feed";

    // Cache for native ads
    private final Map<String, NativeAd> nativeAdCache = new ConcurrentHashMap<>();
    private final Map<String, Long> adLoadTimes = new ConcurrentHashMap<>();
    private final Map<String, Boolean> loadingStates = new ConcurrentHashMap<>();
    /** Callers that asked while a load for the same key was already running. */
    private final Map<String, java.util.List<NativeAdCallback>> pendingCallbacks = new ConcurrentHashMap<>();

    // Session-load-once guard for home native ad
    private final Map<String, Boolean> sessionLoadedFlags = new ConcurrentHashMap<>();

    // Ad expiry time (30 minutes for native ads)
    private static final long AD_EXPIRY_TIME = 30 * 60 * 1000;

    // Metrics tracking
    private int totalImpressions = 0;
    private int totalClicks = 0;

    private NativeAdManager() {}

    public static synchronized NativeAdManager getInstance() {
        if (instance == null) {
            instance = new NativeAdManager();
        }
        return instance;
    }

    /**
     * Load a native ad with caching support and load-once-per-session guard for home native ad.
     * Cache key defaults to the ad unit id (existing single-placement-per-unit callers).
     */
    public void loadNativeAd(Context context, String adUnitId, NativeAdCallback callback) {
        loadNativeAd(context, adUnitId, adUnitId, callback);
    }

    /**
     * Load a native ad keyed by a caller-supplied cache key, independent of the ad unit id.
     * Use this when placing a second instance of the same ad unit on one screen — two
     * concurrent requests to one ad unit are fine, but a single NativeAd object must never
     * back two live NativeAdViews at once, so each placement needs its own cache entry.
     */
    public void loadNativeAd(Context context, String adUnitId, String cacheKey, NativeAdCallback callback) {
        if (context == null) {
            Log.e(TAG, "Context is null");
            if (callback != null) callback.onAdLoadFailed("Context is null");
            return;
        }

        // UMP: never request ads before consent allows it (fragments call this from onStart,
        // which runs before the first-launch consent form has been resolved).
        if (!UmpConsentManager.canRequestAds(context)) {
            Log.d(TAG, "UMP consent not ready, skipping native ad request for " + cacheKey);
            if (callback != null) callback.onAdLoadFailed("Consent not ready");
            return;
        }

        // Load-once-per-session guard for home native ad (never reload on tab switches)
        if (NATIVE_AD_HOME.equals(cacheKey) && Boolean.TRUE.equals(sessionLoadedFlags.get(cacheKey))) {
            Log.d(TAG, "Home native ad already loaded this session, skipping reload for " + cacheKey);
            NativeAd cached = nativeAdCache.get(cacheKey);
            if (cached != null && isAdReady(cacheKey)) {
                if (callback != null) callback.onAdLoaded(cached);
                return;
            }
            // Cached ad expired: fall through and load a fresh one. (Returning here without a
            // callback left the caller's INVISIBLE ad slot as a permanent blank gap.)
        }

        // Check if we have a valid cached ad
        if (isAdReady(cacheKey)) {
            Log.d(TAG, "Native ad already cached for " + cacheKey);
            if (callback != null) callback.onAdLoaded(nativeAdCache.get(cacheKey));
            return;
        }

        // Check if already loading
        if (loadingStates.getOrDefault(cacheKey, false)) {
            // e.g. preloadAllAds() at startup is loading this key and Home asks for it: queue
            // Home's callback instead of dropping it (dropping it left a blank gap on Home).
            Log.d(TAG, "Already loading native ad for " + cacheKey + ", queueing caller");
            if (callback != null) {
                pendingCallbacks.computeIfAbsent(cacheKey, k -> new java.util.concurrent.CopyOnWriteArrayList<>())
                        .add(callback);
            }
            return;
        }

        loadingStates.put(cacheKey, true);

        AdLoader adLoader = new AdLoader.Builder(context.getApplicationContext(),
                AdManager.getEffectiveAdUnitId(adUnitId)) // test ad in debug builds (AdMob policy)
                .forNativeAd(nativeAd -> {
                    // Cache the ad
                    NativeAd oldAd = nativeAdCache.put(cacheKey, nativeAd);
                    if (oldAd != null) {
                        oldAd.destroy();
                    }
                    adLoadTimes.put(cacheKey, System.currentTimeMillis());
                    loadingStates.put(cacheKey, false);

                    // Mark home native ad as loaded for this session
                    if (NATIVE_AD_HOME.equals(cacheKey)) {
                        sessionLoadedFlags.put(cacheKey, true);
                    }

                    Log.d(TAG, "Native ad loaded successfully for " + cacheKey);
                    if (callback != null) callback.onAdLoaded(nativeAd);
                    java.util.List<NativeAdCallback> waiting = pendingCallbacks.remove(cacheKey);
                    if (waiting != null) for (NativeAdCallback c : waiting) c.onAdLoaded(nativeAd);
                })
                .withAdListener(new AdListener() {
                    @Override
                    public void onAdFailedToLoad(@NonNull LoadAdError loadAdError) {
                        loadingStates.put(cacheKey, false);
                        Log.e(TAG, "Native ad failed to load: " + loadAdError.getMessage());
                        if (callback != null) callback.onAdLoadFailed(loadAdError.getMessage());
                        java.util.List<NativeAdCallback> waiting = pendingCallbacks.remove(cacheKey);
                        if (waiting != null) for (NativeAdCallback c : waiting) c.onAdLoadFailed(loadAdError.getMessage());
                    }

                    @Override
                    public void onAdImpression() {
                        totalImpressions++;
                        Log.d(TAG, "Native ad impression recorded. Total: " + totalImpressions);
                    }

                    @Override
                    public void onAdClicked() {
                        totalClicks++;
                        Log.d(TAG, "Native ad clicked. Total clicks: " + totalClicks);
                    }
                })
                .withNativeAdOptions(new NativeAdOptions.Builder()
                        .setAdChoicesPlacement(NativeAdOptions.ADCHOICES_TOP_RIGHT)
                        // component_native_ad.xml's MediaView is a fixed 120dp x 120dp square.
                        // Requesting LANDSCAPE here told the SDK to size a wide video surface
                        // for a square container — the surface then renders past the
                        // NativeAdView's bounds on video creatives, which is exactly what the
                        // AdMob native ad validator flags as "advertiser assets outside native
                        // ad view". SQUARE matches the actual container shape.
                        .setMediaAspectRatio(NativeAdOptions.NATIVE_MEDIA_ASPECT_RATIO_SQUARE)
                        .build())
                .build();

        adLoader.loadAd(new AdRequest.Builder().build());
    }

    /**
     * Get cached native ad
     */
    public NativeAd getCachedAd(String adUnitId) {
        if (isAdReady(adUnitId)) {
            return nativeAdCache.get(adUnitId);
        }
        return null;
    }

    /**
     * Check if ad is ready
     */
    public boolean isAdReady(String adUnitId) {
        NativeAd ad = nativeAdCache.get(adUnitId);
        Long loadTime = adLoadTimes.get(adUnitId);

        if (ad == null || loadTime == null) return false;

        // Check expiry
        if (System.currentTimeMillis() - loadTime > AD_EXPIRY_TIME) {
            // Remove expired ad
            nativeAdCache.remove(adUnitId);
            adLoadTimes.remove(adUnitId);
            ad.destroy();
            return false;
        }

        return true;
    }

    /**
     * Tab hidden (hide()/show() never calls onDestroyView): detach the NativeAdView from the
     * window instead of destroying the ad. Detaching tears down the MediaView's video
     * SurfaceView, so it can't keep rendering / intercepting touches over the next tab (the
     * "floating ad" glitch), while the loaded NativeAd stays cached for the next show.
     *
     * Previously each hide called destroyAd() and each show requested a brand-new ad, so a
     * quick tab switch threw away loaded-but-not-yet-shown ads - dragging the AdMob show
     * rate down to ~23% and diluting blended eCPM.
     */
    public void detachAdView(View container) {
        if (container == null) return;
        View adView = container.findViewById(R.id.native_ad_view);
        if (adView != null && adView.getParent() instanceof android.view.ViewGroup) {
            android.view.ViewGroup parent = (android.view.ViewGroup) adView.getParent();
            container.setTag(R.id.native_ad_view,
                    new DetachedAdView(parent, parent.indexOfChild(adView), adView));
            parent.removeView(adView);
        }
        container.setVisibility(View.GONE);
    }

    /** Tab shown again: put back the NativeAdView removed by {@link #detachAdView}. */
    public void reattachAdView(View container) {
        if (container == null) return;
        Object tag = container.getTag(R.id.native_ad_view);
        container.setTag(R.id.native_ad_view, null);
        if (tag instanceof DetachedAdView) {
            DetachedAdView d = (DetachedAdView) tag;
            if (d.view.getParent() == null) {
                d.parent.addView(d.view, Math.min(d.index, d.parent.getChildCount()));
            }
        }
    }

    private static final class DetachedAdView {
        final android.view.ViewGroup parent;
        final int index;
        final View view;

        DetachedAdView(android.view.ViewGroup parent, int index, View view) {
            this.parent = parent;
            this.index = index;
            this.view = view;
        }
    }

    /**
     * Destroy and evict the cached ad for one placement, tearing down its underlying
     * MediaView video surface. Call when the hosting view is destroyed (onDestroyView);
     * for a tab hide use {@link #detachAdView} so the loaded ad isn't thrown away.
     */
    public void destroyAd(String cacheKey) {
        NativeAd ad = nativeAdCache.remove(cacheKey);
        adLoadTimes.remove(cacheKey);
        loadingStates.remove(cacheKey);
        sessionLoadedFlags.remove(cacheKey);
        if (ad != null) {
            ad.destroy();
        }
    }

    /**
     * Populate a native ad view with ad data
     * This method binds the native ad to your custom layout
     */
    public void populateNativeAdView(NativeAd nativeAd, NativeAdView adView) {
        // Set the media view
        MediaView mediaView = adView.findViewById(R.id.ad_media);
        if (mediaView != null) {
            adView.setMediaView(mediaView);
        }

        // Set other ad assets
        adView.setHeadlineView(adView.findViewById(R.id.ad_headline));
        adView.setBodyView(adView.findViewById(R.id.ad_body));
        adView.setCallToActionView(adView.findViewById(R.id.ad_call_to_action));
        adView.setIconView(adView.findViewById(R.id.ad_app_icon));
        adView.setAdvertiserView(adView.findViewById(R.id.ad_advertiser));

        // Populate the views
        if (adView.getHeadlineView() != null) {
            ((TextView) adView.getHeadlineView()).setText(nativeAd.getHeadline());
        }

        if (adView.getBodyView() != null) {
            if (nativeAd.getBody() != null) {
                ((TextView) adView.getBodyView()).setText(nativeAd.getBody());
                adView.getBodyView().setVisibility(View.VISIBLE);
            } else {
                adView.getBodyView().setVisibility(View.INVISIBLE);
            }
        }

        if (adView.getCallToActionView() != null) {
            if (nativeAd.getCallToAction() != null) {
                View ctaView = adView.getCallToActionView();
                if (ctaView instanceof TextView) {
                    ((TextView) ctaView).setText(nativeAd.getCallToAction());
                }
                ctaView.setVisibility(View.VISIBLE);
            } else {
                adView.getCallToActionView().setVisibility(View.INVISIBLE);
            }
        }

        if (adView.getIconView() != null) {
            if (nativeAd.getIcon() != null) {
                ((ImageView) adView.getIconView()).setImageDrawable(nativeAd.getIcon().getDrawable());
                adView.getIconView().setVisibility(View.VISIBLE);
            } else {
                adView.getIconView().setVisibility(View.GONE);
            }
        }

        if (adView.getPriceView() != null) {
            if (nativeAd.getPrice() != null) {
                ((TextView) adView.getPriceView()).setText(nativeAd.getPrice());
                adView.getPriceView().setVisibility(View.VISIBLE);
            } else {
                adView.getPriceView().setVisibility(View.INVISIBLE);
            }
        }

        if (adView.getStoreView() != null) {
            if (nativeAd.getStore() != null) {
                ((TextView) adView.getStoreView()).setText(nativeAd.getStore());
                adView.getStoreView().setVisibility(View.VISIBLE);
            } else {
                adView.getStoreView().setVisibility(View.INVISIBLE);
            }
        }

        if (adView.getStarRatingView() != null) {
            if (nativeAd.getStarRating() != null) {
                ((RatingBar) adView.getStarRatingView()).setRating(nativeAd.getStarRating().floatValue());
                adView.getStarRatingView().setVisibility(View.VISIBLE);
            } else {
                adView.getStarRatingView().setVisibility(View.INVISIBLE);
            }
        }

        if (adView.getAdvertiserView() != null) {
            if (nativeAd.getAdvertiser() != null) {
                ((TextView) adView.getAdvertiserView()).setText(nativeAd.getAdvertiser());
                adView.getAdvertiserView().setVisibility(View.VISIBLE);
            } else {
                adView.getAdvertiserView().setVisibility(View.INVISIBLE);
            }
        }

        // Register the native ad view
        adView.setNativeAd(nativeAd);
    }

    /**
     * Preload all native ads
     */
    public void preloadAllAds(Context context) {
        String[] adUnits = {NATIVE_AD_HOME, NATIVE_AD_FEED, NATIVE_AD_REWARDS};
        for (String adUnitId : adUnits) {
            if (!isAdReady(adUnitId) && !loadingStates.getOrDefault(adUnitId, false)) {
                loadNativeAd(context, adUnitId, null);
            }
        }
    }

    /**
     * Get CTR (Click Through Rate) for analytics
     */
    public float getCTR() {
        if (totalImpressions == 0) return 0f;
        return (float) totalClicks / totalImpressions * 100;
    }

    /**
     * Clean up all cached ads
     */
    public void cleanup() {
        for (NativeAd ad : nativeAdCache.values()) {
            ad.destroy();
        }
        nativeAdCache.clear();
        adLoadTimes.clear();
        loadingStates.clear();
        sessionLoadedFlags.clear();
    }

    /**
     * Reset session-loaded flags (call on new session/app restart)
     */
    public void resetSessionLoadedFlags() {
        sessionLoadedFlags.clear();
    }

    // Callback interface
    public interface NativeAdCallback {
        void onAdLoaded(NativeAd nativeAd);
        void onAdLoadFailed(String error);
    }
}

