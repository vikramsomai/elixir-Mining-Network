package network.lynx.app;

import android.content.Context;
import android.content.SharedPreferences;

import androidx.annotation.NonNull;

import java.util.Map;

/**
 * Last getEngagement summary, kept per device so the Home "Rewards" card paints instantly and
 * only re-asks the server every couple of minutes.
 */
public final class EngagementCache {

    private static final String PREFS = "engagement_cache";
    private static final long MAX_AGE_MS = 2 * 60 * 1000L;

    private EngagementCache() {}

    public static void save(@NonNull Context ctx, @NonNull Map<String, Object> r) {
        Map<String, Object> m = RewardsHubActivity.map(r, "missions");
        Map<String, Object> l = RewardsHubActivity.map(r, "league");
        Map<String, Object> lv = RewardsHubActivity.map(r, "level");
        int done = (EconomyApi.b(m, "session") ? 1 : 0) + (EconomyApi.b(m, "spin") ? 1 : 0)
                + (EconomyApi.b(m, "flip") ? 1 : 0);
        String uid = UserRepository.getInstance().getCurrentUser().uid;
        prefs(ctx).edit()
                .putString("uid", uid)
                .putLong("at", System.currentTimeMillis())
                .putInt("missionsDone", done)
                .putBoolean("missionsClaimed", EconomyApi.b(m, "claimed"))
                .putBoolean("box", EconomyApi.b(r, "mysteryBox"))
                .putString("tier", EconomyApi.s(l, "tierName"))
                .putLong("rank", EconomyApi.l(l, "rank"))
                .putLong("level", EconomyApi.l(lv, "level"))
                .putString("levelTitle", EconomyApi.s(lv, "title"))
                .apply();
    }

    public static boolean isFresh(@NonNull Context ctx) {
        SharedPreferences p = prefs(ctx);
        return isMine(ctx) && System.currentTimeMillis() - p.getLong("at", 0L) < MAX_AGE_MS;
    }

    public static boolean isMine(@NonNull Context ctx) {
        String uid = UserRepository.getInstance().getCurrentUser().uid;
        return uid != null && uid.equals(prefs(ctx).getString("uid", null));
    }

    /** "Missions 2/3 · Mystery box ready · Gold #4", or null when nothing cached yet. */
    public static String summary(@NonNull Context ctx) {
        if (!isMine(ctx)) return null;
        SharedPreferences p = prefs(ctx);
        java.util.List<String> parts = new java.util.ArrayList<>();
        if (p.getBoolean("missionsClaimed", false)) parts.add("Missions done");
        else if (p.getInt("missionsDone", 0) == 3) parts.add("Missions ready to claim");
        else parts.add("Missions " + p.getInt("missionsDone", 0) + "/3");
        if (p.getBoolean("box", false)) parts.add("Mystery box ready");
        String tier = p.getString("tier", null);
        if (tier != null && p.getLong("rank", 0) > 0) parts.add(tier + " #" + p.getLong("rank", 0));
        // Wrap only between items, never inside one, and keep each "·" at the end of a line
        // (a wrapped line used to start with "· Bronze #28").
        StringBuilder sb = new StringBuilder();
        for (String part : parts) {
            if (sb.length() > 0) sb.append("\u00A0· ");
            sb.append(part.replace(' ', '\u00A0'));
        }
        return sb.toString();
    }

    public static boolean hasSomethingToClaim(@NonNull Context ctx) {
        if (!isMine(ctx)) return false;
        SharedPreferences p = prefs(ctx);
        return p.getBoolean("box", false)
                || (!p.getBoolean("missionsClaimed", false) && p.getInt("missionsDone", 0) == 3);
    }

    public static String levelLabel(@NonNull Context ctx) {
        if (!isMine(ctx)) return null;
        SharedPreferences p = prefs(ctx);
        long lvl = p.getLong("level", 0);
        return lvl > 0 ? "Lv " + lvl + " · " + p.getString("levelTitle", "") : null;
    }

    private static SharedPreferences prefs(Context ctx) {
        return ctx.getApplicationContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }
}
