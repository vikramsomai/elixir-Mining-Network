package network.lynx.app;

import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.core.content.ContextCompat;
import androidx.recyclerview.widget.RecyclerView;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/** Rows for the squad board: period headers (monthly hall of fame) and ranked inviters. */
public class SquadWinnersAdapter extends RecyclerView.Adapter<RecyclerView.ViewHolder> {

    public static final class Row {
        final String header;          // non-null => header row
        final int rank;
        final String username;
        final long activeReferrals;
        final long seasonPoints;      // <= 0 hides it
        final boolean isMe;

        private Row(String header, int rank, String username, long activeReferrals, long seasonPoints, boolean isMe) {
            this.header = header;
            this.rank = rank;
            this.username = username;
            this.activeReferrals = activeReferrals;
            this.seasonPoints = seasonPoints;
            this.isMe = isMe;
        }

        public static Row header(String label) { return new Row(label, 0, null, 0, 0, false); }

        public static Row entry(int rank, String username, long activeReferrals, long seasonPoints, boolean isMe) {
            return new Row(null, rank, username, activeReferrals, seasonPoints, isMe);
        }
    }

    private static final int TYPE_HEADER = 0;
    private static final int TYPE_ENTRY = 1;
    private final List<Row> rows = new ArrayList<>();

    public void setRows(List<Row> newRows) {
        rows.clear();
        rows.addAll(newRows);
        notifyDataSetChanged();
    }

    @Override
    public int getItemViewType(int position) {
        return rows.get(position).header != null ? TYPE_HEADER : TYPE_ENTRY;
    }

    @NonNull
    @Override
    public RecyclerView.ViewHolder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
        LayoutInflater inf = LayoutInflater.from(parent.getContext());
        if (viewType == TYPE_HEADER) {
            return new RecyclerView.ViewHolder(inf.inflate(R.layout.item_squad_period_header, parent, false)) {};
        }
        return new RecyclerView.ViewHolder(inf.inflate(R.layout.item_squad_winner, parent, false)) {};
    }

    @Override
    public void onBindViewHolder(@NonNull RecyclerView.ViewHolder holder, int position) {
        Row r = rows.get(position);
        View v = holder.itemView;
        if (r.header != null) {
            ((TextView) v).setText(r.header);
            return;
        }
        TextView rank = v.findViewById(R.id.squadWinnerRank);
        TextView name = v.findViewById(R.id.squadWinnerName);
        TextView meta = v.findViewById(R.id.squadWinnerMeta);
        TextView count = v.findViewById(R.id.squadWinnerCount);

        rank.setText(r.rank == 1 ? "#1 🏆" : "#" + r.rank);
        rank.setTextColor(ContextCompat.getColor(v.getContext(),
                r.rank <= 3 ? R.color.colorPrimary : R.color.textSecondary));
        String uname = r.username != null && !r.username.isEmpty() ? "@" + r.username : "@miner";
        name.setText(r.isMe ? uname + "  (You)" : uname);

        String m = r.activeReferrals + " verified active referral" + (r.activeReferrals == 1 ? "" : "s");
        if (r.seasonPoints > 0) m += String.format(Locale.US, " • %,d Season 2 pts", r.seasonPoints);
        meta.setText(m);
        count.setText(String.valueOf(r.activeReferrals));
        v.setBackgroundResource(r.isMe ? R.drawable.bg_spotlight_tooltip : R.drawable.bg_card_rounded_12);
    }

    @Override
    public int getItemCount() {
        return rows.size();
    }
}
