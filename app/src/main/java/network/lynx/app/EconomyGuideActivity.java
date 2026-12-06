package network.lynx.app;

import android.content.Context;
import android.content.Intent;
import android.os.Bundle;
import android.view.View;

import androidx.activity.EdgeToEdge;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.graphics.Insets;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowInsetsCompat;

/**
 * How It Works & Features guide: explains 24h cloud sessions, daily streaks & boosts,
 * verified squad invites, badges/leaderboards, and announcements / weekly & monthly updates.
 */
public class EconomyGuideActivity extends AppCompatActivity {

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        try { EdgeToEdge.enable(this); } catch (Throwable ignored) {}
        setContentView(R.layout.activity_economy_guide);

        View root = findViewById(R.id.economyGuideRoot);
        ViewCompat.setOnApplyWindowInsetsListener(root != null ? root : findViewById(android.R.id.content), (v, insets) -> {
            Insets sb = insets.getInsets(WindowInsetsCompat.Type.systemBars());
            v.setPadding(sb.left, sb.top, sb.right, sb.bottom);
            return insets;
        });

        View btnBack = findViewById(R.id.btnBack);
        if (btnBack != null) {
            btnBack.setOnClickListener(v -> finish());
        }

        View btnAnnouncements = findViewById(R.id.btnGuideOpenAnnouncements);
        if (btnAnnouncements != null) {
            btnAnnouncements.setOnClickListener(v -> {
                startActivity(new Intent(this, AnnouncementsActivity.class));
                finish();
            });
        }

        View btnSquadWinners = findViewById(R.id.btnGuideOpenSquadWinners);
        if (btnSquadWinners != null) {
            btnSquadWinners.setOnClickListener(v -> {
                startActivity(new Intent(this, SquadLeaderboardActivity.class));
                finish();
            });
        }

        View btnReplayTour = findViewById(R.id.btnGuideReplayTour);
        if (btnReplayTour != null) {
            btnReplayTour.setOnClickListener(v -> {
                getSharedPreferences("home_prefs", Context.MODE_PRIVATE)
                        .edit()
                        .putBoolean("tutorial_v2_completed", false)
                        .apply();
                Intent homeIntent = new Intent(this, MainActivity.class);
                homeIntent.addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP);
                homeIntent.putExtra("target_tab", R.id.navHome);
                startActivity(homeIntent);
                finish();
            });
        }
    }
}
