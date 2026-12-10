package network.lynx.app;

import android.content.Intent;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.TextUtils;
import android.util.Log;
import android.view.Gravity;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.activity.EdgeToEdge;
import androidx.annotation.NonNull;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.content.ContextCompat;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowInsetsCompat;

import com.google.firebase.auth.FirebaseAuth;
import com.google.firebase.auth.FirebaseUser;
import com.google.firebase.database.DataSnapshot;
import com.google.firebase.database.DatabaseError;
import com.google.firebase.database.DatabaseReference;
import com.google.firebase.database.FirebaseDatabase;
import com.google.firebase.database.ValueEventListener;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * LYX Wallet screen: displays live balance & breakdown from /users/{uid} using a
 * lifecycle-detached ValueEventListener, plus a recent activity / reward history list
 * sorted and formatted on a background ExecutorService so the UI thread never stalls.
 */
public class WalletActivity extends AppCompatActivity {

    private static final String TAG = "WalletActivity";
    private static final int MAX_HISTORY_ROWS = 25;

    private TextView walletNodeIdSubtitle;
    private TextView walletTotalBalance;
    private TextView walletSeasonSubtitle;
    private TextView walletSeasonCoinsValue;
    private TextView walletSeason1BalanceValue;
    private TextView walletStreakCountValue;
    private TextView walletLastStreakRewardValue;
    private TextView walletReferralsValue;
    private LinearLayout walletHistoryRows;
    private View walletHistoryEmpty;

    private DatabaseReference userRef;
    private ValueEventListener userValueListener;

    private final ExecutorService historyExecutor = Executors.newSingleThreadExecutor();
    private final Handler mainHandler = new Handler(Looper.getMainLooper());

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        EdgeToEdge.enable(this);
        setContentView(R.layout.activity_wallet);

        ViewCompat.setOnApplyWindowInsetsListener(findViewById(android.R.id.content), (v, insets) -> {
            androidx.core.graphics.Insets sb = insets.getInsets(WindowInsetsCompat.Type.statusBars());
            androidx.core.graphics.Insets nb = insets.getInsets(WindowInsetsCompat.Type.navigationBars());
            v.setPadding(v.getPaddingLeft(), sb.top, v.getPaddingRight(), nb.bottom);
            return insets;
        });

        bindViews();
        attachUserWalletListener();
    }

    private void bindViews() {
        walletNodeIdSubtitle = findViewById(R.id.walletNodeIdSubtitle);
        walletTotalBalance = findViewById(R.id.walletTotalBalance);
        walletSeasonSubtitle = findViewById(R.id.walletSeasonSubtitle);
        walletSeasonCoinsValue = findViewById(R.id.walletSeasonCoinsValue);
        walletSeason1BalanceValue = findViewById(R.id.walletSeason1BalanceValue);
        walletStreakCountValue = findViewById(R.id.walletStreakCountValue);
        walletLastStreakRewardValue = findViewById(R.id.walletLastStreakRewardValue);
        walletReferralsValue = findViewById(R.id.walletReferralsValue);
        walletHistoryRows = findViewById(R.id.walletHistoryRows);
        walletHistoryEmpty = findViewById(R.id.walletHistoryEmpty);

        View btnBack = findViewById(R.id.btnWalletBack);
        if (btnBack != null) {
            btnBack.setOnClickListener(v -> finish());
        }

        View btnFullLedger = findViewById(R.id.btnWalletOpenLedger);
        if (btnFullLedger != null) {
            btnFullLedger.setOnClickListener(v -> {
                if (isFinishing() || isDestroyed()) return;
                startActivity(new Intent(this, LedgerActivity.class));
            });
        }

        View syncPill = findViewById(R.id.walletSyncPill);
        if (syncPill != null) {
            syncPill.setOnClickListener(v -> ExternalLinkHelper.showComingSoonDialog(
                    this,
                    "LYX Wallet",
                    "Coming soon. On-chain wallet features, transfers, and claims will unlock in an upcoming release."));
        }

        View comingSoonCard = findViewById(R.id.walletComingSoonCard);
        if (comingSoonCard != null) {
            comingSoonCard.setOnClickListener(v -> ExternalLinkHelper.showComingSoonDialog(
                    this,
                    "LYX Wallet",
                    "Coming soon. On-chain wallet features, transfers, and claims will unlock in an upcoming release."));
        }

        View whitepaperCard = findViewById(R.id.walletWhitepaperCard);
        if (whitepaperCard != null) {
            whitepaperCard.setOnClickListener(v -> ExternalLinkHelper.showComingSoonDialog(
                    this,
                    "Whitepaper & Roadmap",
                    "Coming soon. Our official Whitepaper, Litepaper, and Roadmap will be published here shortly."));
        }

        if (walletNodeIdSubtitle != null) {
            String shortId = UserRepository.getInstance().getShortNodeHexId();
            if (!TextUtils.isEmpty(shortId)) {
                walletNodeIdSubtitle.setText("Node " + shortId);
            }
        }
    }

    private void attachUserWalletListener() {
        FirebaseUser fbUser = FirebaseAuth.getInstance().getCurrentUser();
        if (fbUser == null) {
            renderEmptyHistory();
            return;
        }

        detachUserWalletListener();
        userRef = FirebaseDatabase.getInstance().getReference("users").child(fbUser.getUid());
        userValueListener = new ValueEventListener() {
            @Override
            public void onDataChange(@NonNull DataSnapshot snapshot) {
                if (isFinishing() || isDestroyed()) return;
                if (!snapshot.exists()) {
                    renderEmptyHistory();
                    return;
                }

                // Extract breakdown metrics safely
                double totalCoins = UserDataSanitizer.getDoubleSafe(snapshot, "totalcoins", 0.0);
                double seasonCoins = UserDataSanitizer.getDoubleSafe(snapshot, "seasonCoins", 0.0);
                double season1Coins = UserDataSanitizer.getDoubleSafe(snapshot, "legacyCoinsSnapshot", Double.NaN);
                if (Double.isNaN(season1Coins)) {
                    season1Coins = UserDataSanitizer.getDoubleSafe(snapshot, "legacyCoins", Double.NaN);
                }
                if (Double.isNaN(season1Coins)) {
                    season1Coins = UserDataSanitizer.getDoubleSafe(snapshot, "legacyTotalCoins", 0.0);
                }
                if (Double.isNaN(season1Coins) || season1Coins < 0.0) {
                    season1Coins = 0.0;
                }
                // Same as Profile: everything earned before this season, so Season 1 + season
                // = total (the archived snapshot missed grants credited before Season 2).
                if (season1Coins > 0.0) season1Coins = Math.max(season1Coins, totalCoins - seasonCoins);
                int streakCount = (int) UserDataSanitizer.getLongSafe(snapshot, "streakCount", 0L);
                double lastStreakReward = UserDataSanitizer.getDoubleSafe(snapshot, "lastStreakReward", 0.0);

                // Verified only: falling back to referralCount showed invited-but-unverified
                // friends as "verified" (Squad tab said 0 for the same account).
                long verifiedReferrals = UserDataSanitizer.getLongSafe(snapshot, "verifiedReferrals", 0L);
                int recentJoinCount = 0;
                DataSnapshot joinsSnap = snapshot.child("recentReferralJoins");
                if (joinsSnap.exists()) {
                    recentJoinCount = (int) joinsSnap.getChildrenCount();
                }

                bindSummaryUi(totalCoins, seasonCoins, season1Coins, streakCount, lastStreakReward,
                        verifiedReferrals, recentJoinCount);

                // History from the user record (transactions, squad joins); the ledger comes
                // from its own location and is merged in renderHistory().
                baseRecords = collectRawRecords(snapshot);
                renderHistory();
                attachLedgerListener(fbUser.getUid());
            }

            @Override
            public void onCancelled(@NonNull DatabaseError error) {
                Log.w(TAG, "Wallet listener cancelled: " + error.getMessage());
                if (!isFinishing() && !isDestroyed()) {
                    renderEmptyHistory();
                }
            }
        };
        userRef.addListenerForSingleValueEvent(userValueListener);
    }

    private List<RawActivityRecord> baseRecords;
    private List<RawActivityRecord> ledgerRecords = new ArrayList<>();
    private com.google.firebase.database.Query ledgerQuery;
    private ValueEventListener ledgerListener;

    /** Live listener on userLedger/{uid} (see LedgerStore: one-off reads can be stale). */
    private void attachLedgerListener(@NonNull String uid) {
        if (ledgerListener != null) return;
        ledgerQuery = LedgerStore.ref(uid).limitToLast(LedgerStore.SHOW_MAX);
        ledgerListener = new ValueEventListener() {
            @Override
            public void onDataChange(@NonNull DataSnapshot ledgerSnap) {
                if (isFinishing() || isDestroyed()) return;
                List<RawActivityRecord> list = new ArrayList<>();
                addLedgerRecords(list, ledgerSnap);
                ledgerRecords = list;
                renderHistory();
            }

            @Override
            public void onCancelled(@NonNull DatabaseError error) {
                Log.w(TAG, "Ledger listener cancelled: " + error.getMessage());
            }
        };
        ledgerQuery.addValueEventListener(ledgerListener);
    }

    /** Merges record-based history with the ledger, then sorts/dedups/formats off the UI thread. */
    private void renderHistory() {
        if (baseRecords == null || historyExecutor.isShutdown()) return;
        final List<RawActivityRecord> rawRecords = new ArrayList<>(baseRecords);
        rawRecords.addAll(ledgerRecords);
        historyExecutor.execute(() -> {
            List<FormattedActivityRow> formatted = formatRecordsInBackground(rawRecords);
            mainHandler.post(() -> {
                if (!isFinishing() && !isDestroyed()) {
                    renderHistoryRows(formatted);
                }
            });
        });
    }

    private void detachUserWalletListener() {
        if (ledgerQuery != null && ledgerListener != null) {
            try {
                ledgerQuery.removeEventListener(ledgerListener);
            } catch (Exception ignored) {}
            ledgerListener = null;
        }
        if (userRef != null && userValueListener != null) {
            try {
                userRef.removeEventListener(userValueListener);
            } catch (Exception ignored) {}
            userValueListener = null;
        }
    }

    private void bindSummaryUi(double totalCoins, double seasonCoins, double season1Coins, int streakCount,
                               double lastStreakReward, long verifiedReferrals, int recentJoinCount) {
        if (walletTotalBalance != null) {
            walletTotalBalance.setText(String.format(Locale.US, "%,.2f LYX", totalCoins));
        }
        if (walletSeasonSubtitle != null) {
            walletSeasonSubtitle.setText(String.format(Locale.US, "Active Season: %,.2f LYX", seasonCoins));
        }
        if (walletSeasonCoinsValue != null) {
            walletSeasonCoinsValue.setText(String.format(Locale.US, "%,.2f LYX", seasonCoins));
        }
        if (walletSeason1BalanceValue != null) {
            walletSeason1BalanceValue.setText(String.format(Locale.US, "%,.2f LYX", season1Coins));
        }
        if (walletStreakCountValue != null) {
            walletStreakCountValue.setText(streakCount + (streakCount == 1 ? " day" : " days"));
        }
        if (walletLastStreakRewardValue != null) {
            walletLastStreakRewardValue.setText("+" + formatCompactLyx(lastStreakReward) + " LYX");
        }
        if (walletReferralsValue != null) {
            String refText = verifiedReferrals + " verified";
            if (recentJoinCount > 0) {
                refText += " • " + recentJoinCount + " recent";
            }
            walletReferralsValue.setText(refText);
        }
    }

    private static void addLedgerRecords(@NonNull List<RawActivityRecord> records, @NonNull DataSnapshot ledgerSnap) {
        for (DataSnapshot child : ledgerSnap.getChildren()) {
            String type = child.child("type").getValue(String.class);
            if (TextUtils.isEmpty(type)) continue;
            double amount = UserDataSanitizer.getDoubleSafe(child, "amount", 0.0);
            long ts = UserDataSanitizer.getLongSafe(child, "ts", 0L);
            String note = child.child("note").getValue(String.class);
            records.add(new RawActivityRecord(type, amount, ts, note));
        }
    }

    private List<RawActivityRecord> collectRawRecords(@NonNull DataSnapshot snapshot) {
        List<RawActivityRecord> records = new ArrayList<>();

        // Entries still at the old path (account not yet moved); normally empty.
        addLedgerRecords(records, snapshot.child("ledger"));

        DataSnapshot txSnap = snapshot.child("transactions");
        if (txSnap.exists()) {
            for (DataSnapshot child : txSnap.getChildren()) {
                String type = child.child("type").getValue(String.class);
                if (TextUtils.isEmpty(type)) continue;
                double amount = UserDataSanitizer.getDoubleSafe(child, "amount", 0.0);
                long ts = UserDataSanitizer.getLongSafe(child, "timestamp", 0L);
                String note = child.child("description").getValue(String.class);
                records.add(new RawActivityRecord(type, amount, ts, note));
            }
        }

        DataSnapshot joinsSnap = snapshot.child("recentReferralJoins");
        if (joinsSnap.exists()) {
            for (DataSnapshot child : joinsSnap.getChildren()) {
                String name = child.child("inviteeUsername").getValue(String.class);
                long ts = UserDataSanitizer.getLongSafe(child, "joinedAt", 0L);
                String note = !TextUtils.isEmpty(name) ? (name + " joined your Squad") : "Squad member joined";
                records.add(new RawActivityRecord("referral_joined", 0.0, ts, note));
            }
        }

        return records;
    }

    private List<FormattedActivityRow> formatRecordsInBackground(List<RawActivityRecord> rawRecords) {
        if (rawRecords == null || rawRecords.isEmpty()) {
            return Collections.emptyList();
        }

        Collections.sort(rawRecords, (a, b) -> Long.compare(b.timestamp, a.timestamp));

        // Collapse duplicate records within 5 seconds
        List<RawActivityRecord> deduped = new ArrayList<>();
        for (RawActivityRecord item : rawRecords) {
            boolean duplicate = false;
            for (RawActivityRecord seen : deduped) {
                if (Objects.equals(seen.type, item.type)
                        && Math.abs(seen.amount - item.amount) < 0.0001
                        && Objects.equals(seen.note, item.note)
                        && Math.abs(seen.timestamp - item.timestamp) < 5000L) {
                    duplicate = true;
                    break;
                }
            }
            if (!duplicate) {
                deduped.add(item);
                if (deduped.size() >= MAX_HISTORY_ROWS) break;
            }
        }

        SimpleDateFormat sdf = new SimpleDateFormat("MMM d, HH:mm", Locale.US);
        List<FormattedActivityRow> out = new ArrayList<>(deduped.size());
        for (RawActivityRecord r : deduped) {
            String title = formatTypeTitle(r.type);
            String when = r.timestamp > 0 ? sdf.format(new Date(r.timestamp)) : "Recent";
            String subtitle = !TextUtils.isEmpty(r.note) ? (r.note + " • " + when) : when;
            String amountText = r.amount > 0
                    ? String.format(Locale.US, "+%s LYX", formatCompactLyx(r.amount))
                    : "Activity";
            out.add(new FormattedActivityRow(title, subtitle, amountText, r.amount > 0));
        }
        return out;
    }

    private static String formatTypeTitle(String rawType) {
        if (TextUtils.isEmpty(rawType)) return "Reward Activity";
        String spaced = rawType.replace('_', ' ').trim();
        if (spaced.isEmpty()) return "Reward Activity";
        return Character.toUpperCase(spaced.charAt(0)) + spaced.substring(1);
    }

    private static String formatCompactLyx(double amount) {
        if (amount == Math.floor(amount)) {
            return String.format(Locale.US, "%,d", (long) amount);
        }
        return String.format(Locale.US, "%,.2f", amount);
    }

    private void renderEmptyHistory() {
        if (walletHistoryRows != null) walletHistoryRows.removeAllViews();
        if (walletHistoryEmpty != null) walletHistoryEmpty.setVisibility(View.VISIBLE);
    }

    private void renderHistoryRows(List<FormattedActivityRow> rows) {
        if (walletHistoryRows == null) return;
        walletHistoryRows.removeAllViews();
        if (rows == null || rows.isEmpty()) {
            renderEmptyHistory();
            return;
        }
        if (walletHistoryEmpty != null) walletHistoryEmpty.setVisibility(View.GONE);

        int pad = dp(12);
        int dividerColor = ContextCompat.getColor(this, R.color.borderColor);
        int textPrimary = ContextCompat.getColor(this, R.color.textPrimary);
        int textTertiary = ContextCompat.getColor(this, R.color.textTertiary);
        int accent = ContextCompat.getColor(this, R.color.colorPrimary);

        for (int i = 0; i < rows.size(); i++) {
            FormattedActivityRow item = rows.get(i);

            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setPadding(pad, pad, pad, pad);

            LinearLayout col = new LinearLayout(this);
            col.setOrientation(LinearLayout.VERTICAL);
            col.setLayoutParams(new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

            TextView title = new TextView(this);
            title.setText(item.title);
            title.setTextSize(13f);
            title.setTypeface(null, android.graphics.Typeface.BOLD);
            title.setTextColor(textPrimary);

            TextView sub = new TextView(this);
            sub.setText(item.subtitle);
            sub.setTextSize(11f);
            sub.setTextColor(textTertiary);

            col.addView(title);
            col.addView(sub);

            TextView amt = new TextView(this);
            amt.setText(item.amountText);
            amt.setTextSize(13f);
            amt.setTypeface(null, android.graphics.Typeface.BOLD);
            amt.setTextColor(item.isPositive ? accent : textTertiary);

            row.addView(col);
            row.addView(amt);
            walletHistoryRows.addView(row);

            if (i < rows.size() - 1) {
                View divider = new View(this);
                divider.setLayoutParams(new LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT, 1));
                divider.setBackgroundColor(dividerColor);
                walletHistoryRows.addView(divider);
            }
        }
    }

    private int dp(int v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }

    @Override
    protected void onDestroy() {
        detachUserWalletListener();
        mainHandler.removeCallbacksAndMessages(null);
        historyExecutor.shutdownNow();
        super.onDestroy();
    }

    private static final class RawActivityRecord {
        final String type;
        final double amount;
        final long timestamp;
        final String note;

        RawActivityRecord(String type, double amount, long timestamp, String note) {
            this.type = type;
            this.amount = amount;
            this.timestamp = timestamp;
            this.note = note;
        }
    }

    private static final class FormattedActivityRow {
        final String title;
        final String subtitle;
        final String amountText;
        final boolean isPositive;

        FormattedActivityRow(String title, String subtitle, String amountText, boolean isPositive) {
            this.title = title;
            this.subtitle = subtitle;
            this.amountText = amountText;
            this.isPositive = isPositive;
        }
    }
}
