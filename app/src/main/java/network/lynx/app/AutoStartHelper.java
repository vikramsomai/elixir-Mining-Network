package network.lynx.app;

import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Build;
import android.provider.Settings;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import java.util.Locale;

/**
 * Xiaomi (MIUI/HyperOS), Oppo/Realme/OnePlus (ColorOS), Vivo and Huawei/Honor have an
 * "Autostart" switch, off by default for most apps. While it is off, the system will not
 * start a closed app for an incoming push, so notifications only arrive once the user opens
 * the app. Battery-optimisation settings do not cover it. There is no API to read the switch,
 * so we can only open the maker's own Autostart screen and ask the user to turn it on.
 */
final class AutoStartHelper {

    private AutoStartHelper() {}

    private static final String[][] SCREENS = {
            // Xiaomi / Redmi / POCO
            {"com.miui.securitycenter", "com.miui.permcenter.autostart.AutoStartManagementActivity"},
            // Oppo / Realme / OnePlus (ColorOS)
            {"com.coloros.safecenter", "com.coloros.safecenter.permission.startup.StartupAppListActivity"},
            {"com.coloros.safecenter", "com.coloros.safecenter.startupapp.StartupAppListActivity"},
            {"com.oppo.safe", "com.oppo.safe.permission.startup.StartupAppListActivity"},
            // Vivo
            {"com.vivo.permissionmanager", "com.vivo.permissionmanager.activity.BgStartUpManagerActivity"},
            {"com.iqoo.secure", "com.iqoo.secure.ui.phoneoptimize.BgStartUpManager"},
            // Huawei / Honor
            {"com.huawei.systemmanager", "com.huawei.systemmanager.startupmgr.ui.StartupNormalAppListActivity"},
            {"com.hihonor.systemmanager", "com.hihonor.systemmanager.startupmgr.ui.StartupNormalAppListActivity"},
    };

    /** True on makers known to have an Autostart switch. */
    static boolean hasAutoStartSwitch() {
        String m = Build.MANUFACTURER == null ? "" : Build.MANUFACTURER.toLowerCase(Locale.US);
        return m.contains("xiaomi") || m.contains("redmi") || m.contains("poco")
                || m.contains("oppo") || m.contains("realme") || m.contains("oneplus")
                || m.contains("vivo") || m.contains("iqoo")
                || m.contains("huawei") || m.contains("honor");
    }

    /** The maker's Autostart screen if it exists on this phone, else null. */
    @Nullable
    static Intent autoStartIntent(@NonNull Context ctx) {
        PackageManager pm = ctx.getPackageManager();
        for (String[] s : SCREENS) {
            Intent i = new Intent().setComponent(new ComponentName(s[0], s[1]))
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            try {
                if (i.resolveActivity(pm) != null) return i;
            } catch (Exception ignored) {
            }
        }
        return null;
    }

    /** Opens the Autostart screen, or this app's info page (where most makers also show it). */
    static void open(@NonNull Context ctx) {
        Intent i = autoStartIntent(ctx);
        try {
            if (i != null) {
                ctx.startActivity(i);
                return;
            }
        } catch (Exception ignored) {
            // Some builds export the activity but refuse to open it: fall back below.
        }
        try {
            ctx.startActivity(new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                    Uri.parse("package:" + ctx.getPackageName())).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        } catch (Exception ignored) {
        }
    }
}
