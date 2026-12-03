package network.lynx.app;

import android.app.Activity;
import android.app.Dialog;
import android.graphics.Color;
import android.graphics.drawable.ColorDrawable;
import android.view.LayoutInflater;
import android.view.View;
import android.view.Window;
import android.view.WindowManager;
import android.widget.TextView;

import androidx.annotation.NonNull;

import com.google.android.material.button.MaterialButton;

import java.util.Locale;

/**
 * OgWelcomeDialog — One-time celebratory modal welcoming back legacy v1 users
 * as verified OG Founders in Lynx Network 2.0.
 */
public class OgWelcomeDialog {

    public static void show(@NonNull Activity activity, double legacyCoins, double starterLyx, String ogTier) {
        if (activity.isFinishing() || activity.isDestroyed()) return;

        Dialog dialog = new Dialog(activity);
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE);
        View view = LayoutInflater.from(activity).inflate(R.layout.dialog_og_welcome, null);
        dialog.setContentView(view);

        if (dialog.getWindow() != null) {
            dialog.getWindow().setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
            dialog.getWindow().setLayout(
                    WindowManager.LayoutParams.MATCH_PARENT,
                    WindowManager.LayoutParams.WRAP_CONTENT
            );
        }

        TextView txtTierBadge = view.findViewById(R.id.txtOgDialogTierBadge);
        TextView txtLegacyCoins = view.findViewById(R.id.txtOgDialogLegacyCoins);
        TextView txtStarterLyx = view.findViewById(R.id.txtOgDialogStarterLyx);
        TextView txtTicketPerk = view.findViewById(R.id.txtOgDialogTicketPerk);
        MaterialButton btnClaim = view.findViewById(R.id.btnOgDialogClaim);

        // Format Tier Badge and Perk details
        if (LegacyMigrationManager.TIER_DIAMOND.equals(ogTier)) {
            txtTierBadge.setText("DIAMOND OG FOUNDER");
            txtTierBadge.setTextColor(Color.parseColor("#38BDF8"));
            txtTierBadge.setBackgroundResource(R.drawable.bg_pill_cyan_soft);
            if (txtTicketPerk != null) txtTicketPerk.setText("+10 VIP Squad Boost Credited");
        } else if (LegacyMigrationManager.TIER_GOLD.equals(ogTier)) {
            txtTierBadge.setText("GOLD OG FOUNDER");
            txtTierBadge.setTextColor(Color.parseColor("#FFB800"));
            txtTierBadge.setBackgroundResource(R.drawable.bg_pill_gold_soft);
            if (txtTicketPerk != null) txtTicketPerk.setText("+5 VIP Squad Boost Credited");
        } else {
            txtTierBadge.setText("OG FOUNDER");
            txtTierBadge.setTextColor(Color.parseColor("#F59E0B"));
            txtTierBadge.setBackgroundResource(R.drawable.bg_pill_amber_soft);
            if (txtTicketPerk != null) txtTicketPerk.setText("+5 VIP Squad Boost Credited");
        }

        if (txtLegacyCoins != null) {
            txtLegacyCoins.setText(String.format(Locale.US, "%,.0f LYX", legacyCoins));
        }

        if (txtStarterLyx != null) {
            txtStarterLyx.setText(String.format(Locale.US, "+%,.0f LYX", starterLyx));
        }

        if (btnClaim != null) {
            btnClaim.setOnClickListener(v -> dialog.dismiss());
        }

        dialog.setCancelable(false);
        dialog.show();
    }
}
