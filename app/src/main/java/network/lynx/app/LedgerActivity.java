package network.lynx.app;

import android.os.Bundle;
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

/**
 * Itemized LYX Activity Ledger. Reads /userLedger/{uid} (bounded to last 50)
 * and renders a flat, Swiss-minimalist list.
 */
public class LedgerActivity extends AppCompatActivity {

    private LinearLayout rowsContainer;
    private View emptyState;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        EdgeToEdge.enable(this);
        setContentView(R.layout.activity_ledger);

        ViewCompat.setOnApplyWindowInsetsListener(findViewById(android.R.id.content), (v, insets) -> {
            androidx.core.graphics.Insets sb = insets.getInsets(WindowInsetsCompat.Type.systemBars());
            v.setPadding(sb.left, sb.top, sb.right, sb.bottom);
            return insets;
        });

        rowsContainer = findViewById(R.id.ledgerRows);
        emptyState = findViewById(R.id.ledgerEmpty);

        findViewById(R.id.btnLedgerBack).setOnClickListener(v -> finish());

        View emptyCta = findViewById(R.id.btnLedgerEmptyCta);
        if (emptyCta != null) {
            emptyCta.setOnClickListener(v -> {
                AnalyticsManager.getInstance(this).logEmptyStateCtaClicked("ledger");
                startActivity(new android.content.Intent(this, MainActivity.class));
            });
        }

        loadLedger();
    }

    private void loadLedger() {
        String uid = FirebaseAuth.getInstance().getCurrentUser() != null
                ? FirebaseAuth.getInstance().getCurrentUser().getUid() : null;
        if (uid == null) {
            showEmpty();
            return;
        }
        ledgerQuery = LedgerStore.ref(uid).limitToLast(LedgerStore.SHOW_MAX);
        ledgerListener = new ValueEventListener() {
            @Override
            public void onDataChange(@NonNull DataSnapshot snapshot) {
                List<Entry> entries = new ArrayList<>();
                for (DataSnapshot child : snapshot.getChildren()) {
                    String type = child.child("type").getValue(String.class);
                    Double amount = child.child("amount").getValue(Double.class);
                    Long ts = child.child("ts").getValue(Long.class);
                    String note = child.child("note").getValue(String.class);
                    if (type == null) continue;
                    entries.add(new Entry(type, amount != null ? amount : 0.0,
                            ts != null ? ts : 0L, note));
                }
                Collections.sort(entries, (a, b) -> Long.compare(b.ts, a.ts));
                // Collapse accidental duplicate writes (same type/amount/note within 5s)
                // left over from before the single-shot claim guard was added.
                List<Entry> deduped = new ArrayList<>();
                for (Entry e : entries) {
                    boolean dup = false;
                    for (Entry k : deduped) {
                        if (k.type.equals(e.type) && k.amount == e.amount
                                && java.util.Objects.equals(k.note, e.note)
                                && Math.abs(k.ts - e.ts) < 5000L) {
                            dup = true;
                            break;
                        }
                    }
                    if (!dup) deduped.add(e);
                }
                render(deduped);
            }

            @Override
            public void onCancelled(@NonNull DatabaseError error) {
                showEmpty();
            }
        };
        ledgerQuery.addValueEventListener(ledgerListener);
    }

    private com.google.firebase.database.Query ledgerQuery;
    private ValueEventListener ledgerListener;

    @Override
    protected void onDestroy() {
        if (ledgerQuery != null && ledgerListener != null) ledgerQuery.removeEventListener(ledgerListener);
        super.onDestroy();
    }

    private void render(List<Entry> entries) {
        if (entries.isEmpty()) {
            showEmpty();
            return;
        }
        if (emptyState != null) emptyState.setVisibility(View.GONE);
        rowsContainer.removeAllViews();
        SimpleDateFormat sdf = new SimpleDateFormat("MMM d, HH:mm", Locale.US);
        int pad = dp(14);
        for (Entry e : entries) {
            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setPadding(pad, pad, pad, pad);

            LinearLayout col = new LinearLayout(this);
            col.setOrientation(LinearLayout.VERTICAL);
            col.setLayoutParams(new LinearLayout.LayoutParams(0,
                    LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

            TextView title = new TextView(this);
            title.setText(e.type.replace('_', ' '));
            title.setTextSize(14);
            title.setTypeface(null, android.graphics.Typeface.BOLD);
            title.setTextColor(ContextCompat.getColor(this, R.color.textPrimary));

            TextView sub = new TextView(this);
            String when = e.ts > 0 ? sdf.format(new Date(e.ts)) : "";
            sub.setText(e.note != null ? e.note + " • " + when : when);
            sub.setTextSize(12);
            sub.setTextColor(ContextCompat.getColor(this, R.color.textTertiary));

            col.addView(title);
            col.addView(sub);
            row.addView(col);

            TextView amt = new TextView(this);
            amt.setText(String.format(Locale.US, "%+.2f LYX", e.amount));
            amt.setTextSize(14);
            amt.setTypeface(null, android.graphics.Typeface.BOLD);
            amt.setTextColor(ContextCompat.getColor(this,
                    e.amount >= 0 ? R.color.textPrimary : R.color.textTertiary));
            row.addView(amt);

            rowsContainer.addView(row);
            View divider = new View(this);
            LinearLayout.LayoutParams dLp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, Math.max(1, dp(1)));
            divider.setLayoutParams(dLp);
            divider.setBackgroundColor(ContextCompat.getColor(this, R.color.divider));
            rowsContainer.addView(divider);
        }
    }

    private void showEmpty() {
        if (emptyState != null) emptyState.setVisibility(View.VISIBLE);
        rowsContainer.removeAllViews();
    }

    private int dp(int v) {
        return (int) (v * getResources().getDisplayMetrics().density);
    }

    private static final class Entry {
        final String type;
        final double amount;
        final long ts;
        final String note;
        Entry(String type, double amount, long ts, String note) {
            this.type = type;
            this.amount = amount;
            this.ts = ts;
            this.note = note;
        }
    }
}