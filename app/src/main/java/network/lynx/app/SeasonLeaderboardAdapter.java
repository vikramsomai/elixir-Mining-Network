package network.lynx.app;

import android.content.Context;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.core.content.ContextCompat;
import androidx.recyclerview.widget.RecyclerView;

import com.google.android.material.card.MaterialCardView;

import java.util.List;
import java.util.Locale;

public class SeasonLeaderboardAdapter extends RecyclerView.Adapter<SeasonLeaderboardAdapter.PioneerViewHolder> {

    public static class PioneerItem {
        public final String uid;
        public final int rank;
        public final String username;
        public final double seasonLyx;
        public final boolean isVerified;

        public PioneerItem(String uid, int rank, String username, double seasonLyx, boolean isVerified) {
            this.uid = uid;
            this.rank = rank;
            this.username = username;
            this.seasonLyx = seasonLyx;
            this.isVerified = isVerified;
        }
    }

    private final Context context;
    private final List<PioneerItem> items;
    private final String currentUid;

    public SeasonLeaderboardAdapter(Context context, List<PioneerItem> items, String currentUid) {
        this.context = context;
        this.items = items;
        this.currentUid = currentUid;
        setHasStableIds(true);
    }

    @Override
    public long getItemId(int position) {
        return items.get(position).uid.hashCode();
    }

    @NonNull
    @Override
    public PioneerViewHolder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
        View view = LayoutInflater.from(context).inflate(R.layout.item_season_pioneer_row, parent, false);
        return new PioneerViewHolder(view);
    }

    @Override
    public void onBindViewHolder(@NonNull PioneerViewHolder holder, int position) {
        PioneerItem item = items.get(position);
        if (item == null) return;

        holder.txtRank.setText("#" + item.rank);
        if (item.rank <= 3) {
            holder.txtRank.setTextColor(ContextCompat.getColor(context, R.color.colorPrimary));
        } else {
            holder.txtRank.setTextColor(ContextCompat.getColor(context, R.color.textSecondary));
        }

        String displayName = item.username != null && !item.username.trim().isEmpty() ? item.username.trim() : "pioneer";
        holder.txtUsername.setText("@" + displayName);

        // Letter monogram
        String initial = displayName.substring(0, 1).toUpperCase(Locale.US);
        holder.txtInitial.setText(initial);

        // Verified badge (compound drawable so it stays visible when the name ellipsizes)
        holder.txtUsername.setCompoundDrawablesRelative(null, null,
                item.isVerified ? verifiedIcon() : null, null);

        // Season LYX tabular display
        holder.txtCoins.setText(String.format(Locale.US, "%.2f", item.seasonLyx));

        // Highlight current user
        boolean isMe = currentUid != null && currentUid.equals(item.uid);
        if (isMe) {
            holder.card.setStrokeColor(ContextCompat.getColor(context, R.color.colorPrimary));
            holder.card.setCardBackgroundColor(ContextCompat.getColor(context, R.color.surfaceVariant));
        } else {
            holder.card.setStrokeColor(ContextCompat.getColor(context, R.color.borderColor));
            holder.card.setCardBackgroundColor(ContextCompat.getColor(context, R.color.cardBackground));
        }
    }

    private android.graphics.drawable.Drawable verifiedIcon;

    private android.graphics.drawable.Drawable verifiedIcon() {
        if (verifiedIcon == null) {
            android.graphics.drawable.Drawable d = ContextCompat.getDrawable(context, R.drawable.ic_verified);
            if (d != null) {
                d = androidx.core.graphics.drawable.DrawableCompat.wrap(d.mutate());
                androidx.core.graphics.drawable.DrawableCompat.setTint(d,
                        ContextCompat.getColor(context, R.color.textSecondary));
                int size = (int) (16 * context.getResources().getDisplayMetrics().density);
                d.setBounds(0, 0, size, size);
            }
            verifiedIcon = d;
        }
        return verifiedIcon;
    }

    @Override
    public int getItemCount() {
        return items != null ? items.size() : 0;
    }

    static class PioneerViewHolder extends RecyclerView.ViewHolder {
        final MaterialCardView card;
        final TextView txtRank;
        final TextView txtInitial;
        final TextView txtUsername;
        final TextView txtCoins;

        PioneerViewHolder(@NonNull View itemView) {
            super(itemView);
            card = itemView.findViewById(R.id.cardPioneerRow);
            txtRank = itemView.findViewById(R.id.txtPioneerRank);
            txtInitial = itemView.findViewById(R.id.txtPioneerInitial);
            txtUsername = itemView.findViewById(R.id.txtPioneerUsername);
            txtCoins = itemView.findViewById(R.id.txtPioneerCoins);
        }
    }
}
