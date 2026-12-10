package network.lynx.app;

import android.content.Context;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.Path;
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

    // Same shapes as res/drawable/ic_lynx_mark.xml (52x52 viewport after its translate).
    private static final String MARK_BODY = "M 41.2,34.4 L 60.0,49.8 L 78.8,34.4 L 83.9,60.0 L 60.0,83.9 L 36.1,60.0 Z "
            + "M 46.3,43.8 L 43.8,58.3 L 60.0,74.4 L 76.2,58.3 L 73.7,43.8 L 60.0,55.8 Z";
    private static final String MARK_CORE = "M 60.0,59.6 L 65.6,65.1 L 60.0,70.7 L 54.4,65.1 Z";

    /** Draws the Lynx mark (light body, orange core) in a size x size box at (left, top). */
    static void drawMark(Canvas c, float left, float top, float size) {
        Matrix m = new Matrix();
        m.setTranslate(-34f, -33.15f);
        m.postScale(size / 52f, size / 52f);
        m.postTranslate(left, top);
        Path body = androidx.core.graphics.PathParser.createPathFromPathData(MARK_BODY);
        body.setFillType(Path.FillType.EVEN_ODD);
        body.transform(m);
        Path core = androidx.core.graphics.PathParser.createPathFromPathData(MARK_CORE);
        core.transform(m);
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        p.setColor(FG);
        c.drawPath(body, p);
        p.setColor(ACCENT);
        c.drawPath(core, p);
    }

    /**
     * Invite banner sent with the invite link (1200x630, the usual link-preview shape), so
     * chats show the Lynx brand and the code instead of the store page's preview.
     * Claims must match the server: 500 LYX after 3 active days (index.js REFERRAL_BONUS_LYX).
     */
    public static Bitmap buildInviteBanner(String code) {
        final int bw = 1200, bh = 630, m = 72;
        Bitmap bmp = Bitmap.createBitmap(bw, bh, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(bmp);
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        p.setColor(BG);
        c.drawRect(0, 0, bw, bh, p);

        // Brand row
        drawMark(c, m, m - 6, 64);
        p.setColor(FG);
        p.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        p.setTextSize(36);
        c.drawText("Lynx Network", m + 84, m + 40, p);

        // Headline + line
        p.setTypeface(Typeface.create("sans-serif-black", Typeface.NORMAL));
        p.setTextSize(84);
        c.drawText("Join my squad", m, 268, p);
        p.setColor(MUTED);
        p.setTypeface(Typeface.create("sans-serif", Typeface.NORMAL));
        p.setTextSize(36);
        c.drawText("Mine LYX every day from your phone.", m, 326, p);

        // Code box
        int boxTop = 380, boxH = 128;
        p.setColor(HAIRLINE);
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeWidth(3f);
        c.drawRect(m, boxTop, bw - m, boxTop + boxH, p);
        p.setStyle(Paint.Style.FILL);
        p.setColor(MUTED);
        p.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        p.setTextSize(26);
        c.drawText("INVITE CODE", m + 36, boxTop + 46, p);
        p.setColor(ACCENT);
        p.setTypeface(Typeface.create("sans-serif-black", Typeface.NORMAL));
        p.setTextSize(58);
        c.drawText(code == null ? "" : code, m + 36, boxTop + 106, p);
        p.setColor(FG);
        p.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        p.setTextSize(30);
        String bonus = "+500 LYX after 3 active days";
        c.drawText(bonus, bw - m - 36 - p.measureText(bonus), boxTop + 96, p);

        // Footer
        p.setColor(MUTED);
        p.setTextSize(28);
        c.drawText("Get it on Google Play", m, bh - 44, p);
        return bmp;
    }

    /** Shares the invite text with the invite banner attached (text-only if the image fails). */
    public static void shareInvite(Context ctx, String code, String subject, String text) {
        if (ctx == null) return;
        final Context appCtx = ctx.getApplicationContext();
        final android.os.Handler main = new android.os.Handler(android.os.Looper.getMainLooper());
        new Thread(() -> {
            Intent send = new Intent(Intent.ACTION_SEND);
            send.putExtra(Intent.EXTRA_SUBJECT, subject);
            send.putExtra(Intent.EXTRA_TEXT, text);
            send.setType("text/plain");
            try {
                Bitmap bmp = buildInviteBanner(code);
                File dir = new File(appCtx.getCacheDir(), "shared_cards");
                if (!dir.exists()) dir.mkdirs();
                File out = new File(dir, "lynx_invite.png");
                try (FileOutputStream fos = new FileOutputStream(out)) {
                    bmp.compress(Bitmap.CompressFormat.PNG, 100, fos);
                }
                bmp.recycle();
                Uri uri = FileProvider.getUriForFile(appCtx, appCtx.getPackageName() + ".fileprovider", out);
                send.setType("image/png");
                send.putExtra(Intent.EXTRA_STREAM, uri);
                send.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            } catch (Throwable ignored) {
                // Image is a nice-to-have: fall back to sharing the text alone.
            }
            Intent chooser = Intent.createChooser(send, "Share invite via");
            chooser.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            main.post(() -> {
                try {
                    appCtx.startActivity(chooser);
                } catch (Exception ignored) {}
            });
        }, "InviteShare").start();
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

        // Lynx mark top-right
        drawMark(c, W - margin - 110, margin + 10, 110);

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

        double baseRate = EarningFormula.sessionBaseRate(config);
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