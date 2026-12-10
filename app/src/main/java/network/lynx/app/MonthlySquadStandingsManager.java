package network.lynx.app;

import android.content.Context;
import android.util.Log;

import androidx.annotation.NonNull;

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
import java.util.TimeZone;

/**
 * MonthlySquadStandingsManager — Client-side reader for monthly squad standings.
 *
 * Reads ranked entries from /monthly_squad_standings/{seasonId} (written server-side
 * by the updateMonthlySquadStandings Cloud Function). Client never writes here.
 *
 * Season ID is a UTC month string (e.g. "2026-11").
 */
public class MonthlySquadStandingsManager {
    private static final String TAG = "SquadStandings";
    private static final int MAX_ENTRIES = 50;

    public interface StandingsCallback {
        void onLoaded(List<StandingsEntry> entries, StandingsEntry ownEntry);
    }

    private static String currentSeasonId() {
        SimpleDateFormat sdf = new SimpleDateFormat("yyyy-MM", Locale.US);
        sdf.setTimeZone(TimeZone.getTimeZone("UTC"));
        return sdf.format(new Date());
    }

    public static String getCurrentSeasonId() {
        return currentSeasonId();
    }

    /**
     * Loads all standings entries for the current season, sorted by rank asc.
     * Also resolves the current user's own entry.
     */
    public static void loadStandings(@NonNull Context context, @NonNull StandingsCallback callback) {
        String uid = FirebaseAuth.getInstance() != null && FirebaseAuth.getInstance().getCurrentUser() != null
                ? FirebaseAuth.getInstance().getCurrentUser().getUid() : null;
        String seasonId = currentSeasonId();

        DatabaseReference ref = FirebaseDatabase.getInstance().getReference("monthly_squad_standings")
                .child(seasonId);

        // get() asks the server first; a single-value listener would return the offline cache
        // (persistence is on), which showed stale rows after the server rebuilt the month.
        ValueEventListener listener = new ValueEventListener() {
            @Override
            public void onDataChange(@NonNull DataSnapshot snapshot) {
                List<StandingsEntry> entries = new ArrayList<>();
                StandingsEntry ownEntry = null;

                if (snapshot.exists() && snapshot.hasChildren()) {
                    for (DataSnapshot child : snapshot.getChildren()) {
                        String entryUid = child.getKey();
                        String username = child.child("username").getValue(String.class);
                        if (username == null || username.isEmpty()) {
                            username = "Lynx Node";
                        }
                        Integer verifiedInvites = child.child("verifiedInvites").getValue(Integer.class);
                        if (verifiedInvites == null) verifiedInvites = 0;
                        Double lyxContribution = child.child("lyxContribution").getValue(Double.class);
                        if (lyxContribution == null) lyxContribution = 0.0;
                        if (AnnouncementStore.isExcludedFromRewardWinners(entryUid, username, child)) continue;
                        // Rows from the old job carried no data (0 invites, 0 LYX): skip them.
                        if (verifiedInvites == 0 || lyxContribution <= 0.0) continue;
                        Integer rank = child.child("rank").getValue(Integer.class);
                        if (rank == null) rank = entries.size() + 1;

                        boolean isOwn = uid != null && uid.equals(entryUid);

                        StandingsEntry entry = new StandingsEntry(
                                entryUid, username, verifiedInvites, lyxContribution, rank, isOwn, seasonId
                        );
                        entries.add(entry);

                        if (isOwn) {
                            ownEntry = entry;
                        }
                    }

                    // Sort by rank asc, then number the shown rows 1..n: rows skipped above
                    // (accounts excluded from rewards) left gaps, e.g. 1, 2, 3, 4, 6.
                    Collections.sort(entries, (a, b) -> Integer.compare(a.getRank(), b.getRank()));
                    for (int i = 0; i < entries.size(); i++) entries.get(i).setRank(i + 1);
                }

                // If the user has no entry yet, synthesize a zero entry so their card still shows
                if (uid != null && ownEntry == null) {
                    ownEntry = new StandingsEntry(uid, "You", 0, 0.0, 0, true, seasonId);
                }

                callback.onLoaded(entries, ownEntry);
            }

            @Override
            public void onCancelled(@NonNull DatabaseError error) {
                Log.e(TAG, "Standings load cancelled: " + error.getMessage());
                String uid = FirebaseAuth.getInstance() != null && FirebaseAuth.getInstance().getCurrentUser() != null
                        ? FirebaseAuth.getInstance().getCurrentUser().getUid() : null;
                StandingsEntry ownEntry = uid != null
                        ? new StandingsEntry(uid, "You", 0, 0.0, 0, true, currentSeasonId())
                        : null;
                callback.onLoaded(new ArrayList<>(), ownEntry);
            }
        };
        ref.get()
                .addOnSuccessListener(listener::onDataChange)
                .addOnFailureListener(e -> listener.onCancelled(DatabaseError.fromException(e)));
    }
}
