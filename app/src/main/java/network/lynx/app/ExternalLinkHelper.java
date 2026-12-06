package network.lynx.app;

import android.app.Activity;
import android.content.ActivityNotFoundException;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.text.SpannableString;
import android.text.Spanned;
import android.text.TextPaint;
import android.text.method.LinkMovementMethod;
import android.text.style.ClickableSpan;
import android.view.View;
import android.widget.TextView;
import android.text.TextUtils;
import android.util.Log;

import androidx.annotation.Nullable;
import androidx.browser.customtabs.CustomTabColorSchemeParams;
import androidx.browser.customtabs.CustomTabsIntent;
import androidx.core.content.ContextCompat;

/**
 * Safely opens external HTTPS URLs (such as the configurable Whitepaper / Litepaper & Roadmap)
 * using Chrome Custom Tabs, with automatic fallback to a standard browser ACTION_VIEW intent and
 * graceful handling when no browser app is installed.
 */
public final class ExternalLinkHelper {

    private static final String TAG = "ExternalLinkHelper";

    private ExternalLinkHelper() {}

    public static void showComingSoonDialog(@Nullable Activity activity,
                                            @androidx.annotation.NonNull String title,
                                            @androidx.annotation.NonNull String message) {
        if (activity == null || activity.isFinishing() || activity.isDestroyed()) {
            return;
        }
        try {
            SwissDialogs.confirm(activity, title, message, "Got It", null, true,
                    DialogUtils::dismissSafe);
        } catch (Exception e) {
            Log.w(TAG, "Failed to show coming soon dialog", e);
            ToastUtils.showInfo(activity, title + " — Coming soon");
        }
    }

    /** Makes the words "Terms" and "Privacy Policy" in {@code tv} open the in-app legal screens. */
    public static void linkLegalText(@Nullable TextView tv) {
        if (tv == null) return;
        String full = tv.getText().toString();
        SpannableString span = new SpannableString(full);
        addLink(tv, span, full, "Terms", TermsConditionActivity.class);
        addLink(tv, span, full, "Privacy Policy", PrivacyPolicyActivity.class);
        tv.setText(span);
        tv.setMovementMethod(LinkMovementMethod.getInstance());
    }

    private static void addLink(TextView tv, SpannableString span, String full, String word, Class<?> screen) {
        int at = full.indexOf(word);
        if (at < 0) return;
        span.setSpan(new ClickableSpan() {
            @Override
            public void onClick(@androidx.annotation.NonNull View w) {
                w.getContext().startActivity(new Intent(w.getContext(), screen));
            }

            @Override
            public void updateDrawState(@androidx.annotation.NonNull TextPaint ds) {
                ds.setColor(ContextCompat.getColor(tv.getContext(), R.color.colorPrimary));
                ds.setUnderlineText(true);
            }
        }, at, at + word.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
    }

    public static boolean openUrlSafely(@Nullable Context context, @Nullable String rawUrl) {
        if (context == null || TextUtils.isEmpty(rawUrl)) return false;

        if (context instanceof Activity) {
            Activity activity = (Activity) context;
            if (activity.isFinishing() || activity.isDestroyed()) {
                return false;
            }
        }

        Uri uri;
        try {
            uri = Uri.parse(rawUrl.trim());
        } catch (Exception e) {
            Log.w(TAG, "Invalid URL: " + rawUrl, e);
            return false;
        }

        String scheme = uri.getScheme();
        if (scheme == null || (!"https".equalsIgnoreCase(scheme) && !"http".equalsIgnoreCase(scheme))) {
            Log.w(TAG, "Unsupported URL scheme: " + rawUrl);
            return false;
        }

        try {
            CustomTabColorSchemeParams colorParams = new CustomTabColorSchemeParams.Builder()
                    .setToolbarColor(ContextCompat.getColor(context, R.color.backgroundColor))
                    .build();
            CustomTabsIntent customTabsIntent = new CustomTabsIntent.Builder()
                    .setDefaultColorSchemeParams(colorParams)
                    .setShowTitle(true)
                    .build();
            if (!(context instanceof Activity)) {
                customTabsIntent.intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            }
            customTabsIntent.launchUrl(context, uri);
            return true;
        } catch (ActivityNotFoundException notFound) {
            // Fall through to plain ACTION_VIEW
        } catch (Exception e) {
            Log.w(TAG, "CustomTabsIntent failed, falling back to browser intent", e);
        }

        try {
            Intent browserIntent = new Intent(Intent.ACTION_VIEW, uri);
            if (!(context instanceof Activity)) {
                browserIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            }
            context.startActivity(browserIntent);
            return true;
        } catch (ActivityNotFoundException e) {
            ToastUtils.showInfo(context, "No browser app found to open this link.");
            return false;
        } catch (Exception e) {
            Log.w(TAG, "Failed to open external URL: " + rawUrl, e);
            ToastUtils.showInfo(context, "Unable to open link right now.");
            return false;
        }
    }
}
