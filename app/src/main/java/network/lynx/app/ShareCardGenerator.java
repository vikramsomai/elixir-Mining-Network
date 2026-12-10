package network.lynx.app;

import android.content.Context;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Typeface;
import android.net.Uri;

import androidx.core.content.FileProvider;

import java.io.File;
import java.io.FileOutputStream;
import java.util.Locale;

/**
 * Generates a shareable Swiss-minimalist milestone card as a Bitmap and
 * dispatches it via Intent.ACTION_SEND through a FileProvider URI.
 *
 * Design system: flat, square, neutral palette (#0D0F12 / #F2542D), LX monogram,
 * zero emojis.
 */
public final class ShareCardGenerator {

    private static final int W = 1080;
    private static final int H = 1350; // portrait 4:5
    private static final int BG = 0xFF0D0F12;
    private static final int ACCENT = 0xFFF2542D;
    private static final int FG = 0xFFF5F5F7;
    private static final int MUTED = 0xFF8A8F98;
    private static final int HAIRLINE = 0xFF23262B;

    private ShareCardGenerator() {}

    public static final class CardData {
        public String kicker = "LYNX NETWORK 2.0";
        public String headline = "MILESTONE";
        public String metric = "";
        public String caption = "";
        public String footer = "lynx network 2.0";
        /** Rendered large below the metric/caption when non-empty, e.g. "JOIN CODE: XXXXX". */
        public String joinCode = "";
    }

    /** Builds the card bitmap (ARGB_8888, 1080x1350). */
    public static Bitmap build(CardData data) {
        Bitmap bmp = Bitmap.createBitmap(W, H, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(bmp);
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);

        // Background
        p.setColor(BG);
        c.drawRect(0, 0, W, H, p);

        int margin = 90;

        // Top accent bar
        p.setColor(ACCENT);
        c.drawRect(margin, margin, margin + 120, margin + 14, p);

        // Kicker
        p.setColor(MUTED);
        p.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        p.setTextSize(34);
        c.drawText(data.kicker.toUpperCase(Locale.US), margin, margin + 110, p);

        // LX monogram top-right
        p.setColor(FG);
        p.setTypeface(Typeface.create("sans-serif-black", Typeface.NORMAL));
        p.setTextSize(96);
        String lx = "LX";
        float lxW = p.measureText(lx);
        c.drawText(lx, W - margin - lxW, margin + 120, p);
        // recolor X portion accent for brand
        p.setColor(ACCENT);
        float lW = p.measureText("L");
        c.drawText("X", W - margin - p.measureText("X"), margin + 120, p);

        // Headline
        p.setColor(FG);
        p.setTypeface(Typeface.create("sans-serif-black", Typeface.NORMAL));
        p.setTextSize(72);
        c.drawText(data.headline.toUpperCase(Locale.US), margin, H / 2 - 120, p);

        // Metric (huge)
        if (data.metric != null && !data.metric.isEmpty()) {
            p.setColor(ACCENT);
            p.setTextSize(220);
            float mW = p.measureText(data.metric);
            if (mW > W - 2 * margin) {
                p.setTextSize(220 * (W - 2 * margin) / mW);
                mW = p.measureText(data.metric);
            }
            c.drawText(data.metric, margin, H / 2 + 130, p);
        }

        // Caption
        if (data.caption != null && !data.caption.isEmpty()) {
            p.setColor(MUTED);
            p.setTypeface(Typeface.create("sans-serif", Typeface.NORMAL));
            p.setTextSize(40);
            c.drawText(data.caption, margin, H / 2 + 230, p);
        }

        // Join code — bordered box, large monospace-weight text
        if (data.joinCode != null && !data.joinCode.isEmpty()) {
            int boxTop = H / 2 + 280;
            int boxHeight = 110;
            p.setColor(HAIRLINE);
            p.setStyle(Paint.Style.STROKE);
            p.setStrokeWidth(2f);
            c.drawRect(margin, boxTop, W - margin, boxTop + boxHeight, p);
            p.setStyle(Paint.Style.FILL);

            p.setColor(MUTED);
            p.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
            p.setTextSize(26);
            c.drawText("JOIN CODE", margin + 30, boxTop + 42, p);

            p.setColor(ACCENT);
            p.setTypeface(Typeface.create("sans-serif-black", Typeface.NORMAL));
            p.setTextSize(52);
            c.drawText(data.joinCode.toUpperCase(Locale.US), margin + 30, boxTop + 90, p);
        }

        // Footer hairline
        p.setColor(HAIRLINE);
        c.drawRect(margin, H - margin - 90, W - margin, H - margin - 88, p);

        // Footer text
        p.setColor(MUTED);
        p.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        p.setTextSize(32);
        c.drawText(data.footer.toLowerCase(Locale.US), margin, H - margin - 30, p);

        String tag = "@lynxnetwork";
        float tagW = p.measureText(tag);
        c.drawText(tag, W - margin - tagW, H - margin - 30, p);

        return bmp;
    }

    /**
     * Builds a CardData for the live-rate "Share Invite Card" (Squad tab, referral-join
     * highlight banner, post-session confirmation) from UserRepository + EarningFormula -
     * the same single source of truth used everywhere else for the effective rate.
     */
    public static CardData buildRateCardData(Context ctx) {
        UserRepository repo = UserRepository.getInstance();
        UserRepository.UserProfile user = repo.getCurrentUser();
        UserRepository.NetworkConfig config = repo.getCurrentConfig();

        double baseRate = EarningFormula.SESSION_BASE_RATE;
        double coreCircleBoost = repo.getTrustCircleBoost();
        boolean ad2xActive = EarningFormula.isAd2xActive(user.boostExpiresAt,
                AntiCheatValidator.getInstance(ctx).getServerTime());
        // activeReferrals: verified teammates mining at this user's last session start (set by the server).
        double activeSquadBoost = SquadBoostMath.computeBoostPct(user.activeReferrals, user.isAmbassador) / 100.0;
        double effectiveRate = EarningFormula.calculateEffectiveRate(
                baseRate, user.isOgLegend, coreCircleBoost, activeSquadBoost, ad2xActive);

        CardData data = new CardData();
        data.kicker = "LYNX NETWORK 2.0";
        data.headline = SquadTier.forVerifiedReferrals(user.verifiedReferrals);
        data.metric = String.format(Locale.US, "%.1f LYX/hr", effectiveRate);
        long remainingToHalving = Math.max(0L, config.nextHalvingAt - config.currentUsersCount);
        data.caption = remainingToHalving > 0
                ? String.format(Locale.US, "%,d users to next halving", remainingToHalving)
                : "Halving imminent";
        data.joinCode = user.referralCode;
        return data;
    }

    /**
     * Builds the card, writes it to cache/shared_cards, and shares via ACTION_SEND.
     * The 1080x1350 render + PNG encode + disk write run on a background thread (they took
     * hundreds of ms on the main thread from click handlers on budget devices); the chooser is
     * launched back on the main thread. Always returns null (callers ignore the result).
     */
    public static Uri share(Context ctx, CardData data) {
        if (ctx == null || data == null) return null;
        final Context appCtx = ctx.getApplicationContext();
        final android.os.Handler main = new android.os.Handler(android.os.Looper.getMainLooper());
        new Thread(() -> {
            try {
                Bitmap bmp = build(data);
                File dir = new File(appCtx.getCacheDir(), "shared_cards");
                if (!dir.exists()) dir.mkdirs();
                File out = new File(dir, "lynx_milestone_" + System.currentTimeMillis() + ".png");
                try (FileOutputStream fos = new FileOutputStream(out)) {
                    bmp.compress(Bitmap.CompressFormat.PNG, 100, fos);
                }
                bmp.recycle();

                Uri uri = FileProvider.getUriForFile(appCtx, appCtx.getPackageName() + ".fileprovider", out);
                Intent send = new Intent(Intent.ACTION_SEND);
                send.setType("image/png");
                send.putExtra(Intent.EXTRA_STREAM, uri);
                send.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
                Intent chooser = Intent.createChooser(send, "Share milestone card");
                chooser.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                main.post(() -> {
                    try {
                        appCtx.startActivity(chooser);
                    } catch (Exception ignored) {}
                });
            } catch (Throwable ignored) {
                // OOM / IO failure: sharing is best-effort, never crash the caller.
            }
        }, "ShareCardGenerator").start();
        return null;
    }
}