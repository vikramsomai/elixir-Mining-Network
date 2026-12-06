package network.lynx.app;

import android.content.Context;
import android.graphics.Color;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;

import androidx.annotation.NonNull;
import androidx.core.content.ContextCompat;
import androidx.recyclerview.widget.DiffUtil;
import androidx.recyclerview.widget.RecyclerView;

import com.bumptech.glide.Glide;
import com.bumptech.glide.load.DecodeFormat;
import com.bumptech.glide.load.engine.DiskCacheStrategy;
import com.bumptech.glide.request.RequestOptions;
import android.app.Activity;

import java.text.DecimalFormat;
import java.util.List;

public class LeaderBoardAdapter extends RecyclerView.Adapter<LeaderBoardViewHolder> {

    private Context context;
    private List<LeaderBoardModel> items;
    private String currentUid;

    public LeaderBoardAdapter(Context context, List<LeaderBoardModel> items, String currentUid) {
        this.context = context;
        this.items = items;
        this.currentUid = currentUid;
    }

    @NonNull
    @Override
    public LeaderBoardViewHolder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
        View view = LayoutInflater.from(context).inflate(R.layout.leaderboard_item, parent, false);
        return new LeaderBoardViewHolder(view);
    }

    @Override
    public void onBindViewHolder(@NonNull LeaderBoardViewHolder holder, int position) {
        LeaderBoardModel model = items.get(position);
        if (model == null) return;

        // Rank Display
        if (holder.rank != null) {
            if (position == 0) {
                holder.rank.setText("1");
                holder.rank.setTextSize(16);
                holder.rank.setTextColor(ContextCompat.getColor(context, R.color.textPrimary));
            } else if (position == 1) {
                holder.rank.setText("2");
                holder.rank.setTextSize(16);
                holder.rank.setTextColor(ContextCompat.getColor(context, R.color.textPrimary));
            } else if (position == 2) {
                holder.rank.setText("3");
                holder.rank.setTextSize(16);
                holder.rank.setTextColor(ContextCompat.getColor(context, R.color.textPrimary));
            } else {
                holder.rank.setText("#" + (position + 1));
                holder.rank.setTextSize(12);
                holder.rank.setTextColor(ContextCompat.getColor(context, R.color.textSecondary));
            }
        }

        // Username & OG Badge
        if (holder.username != null) {
            String uname = model.getUsername();
            if (uname == null || uname.isEmpty()) uname = "";
            if (model.isOg()) {
                holder.username.setText(uname + "  [OG]");
            } else {
                holder.username.setText(uname);
            }
        }

        // Subtitle (Season 1 / Season 2 / Badge Tier / Active status)
        if (holder.subtitle != null) {
            if ("Season 1".equals(model.getBadgeTitle())) {
                holder.subtitle.setText("Season 1 • Completed");
            } else if ("Season 2".equals(model.getBadgeTitle())) {
                holder.subtitle.setText("Season 2 • Active");
            } else if (model.getBadgeTitle() != null) {
                holder.subtitle.setText(model.getBadgeTitle() + " Badge"
                        + (model.isOg() ? " • OG Founder" : " • Miner"));
            } else if (model.isSeasonMode()) {
                if (model.getSeasonTickets() > 0) {
                    holder.subtitle.setText(model.getSeasonTickets() + " Tickets • Season Entry");
                } else {
                    holder.subtitle.setText("Season Miner");
                }
            } else {
                if (model.isOg()) {
                    holder.subtitle.setText("OG Founder • Verified Node");
                } else {
                    holder.subtitle.setText("Active Miner");
                }
            }
        }

        // Coins / Points
        if (holder.coins != null) {
            holder.coins.setText(formatNumber(model.getCoins()));
        }

        // Avatar loading with bitmap memory optimization (downsampling & 16-bit color)
        if (model.getImage() != null && !model.getImage().isEmpty()) {
            if (!(context instanceof Activity && (((Activity) context).isDestroyed() || ((Activity) context).isFinishing()))) {
                RequestOptions options = new RequestOptions()
                        .diskCacheStrategy(DiskCacheStrategy.ALL)
                        .override(120, 120)
                        .circleCrop()
                        .format(DecodeFormat.PREFER_RGB_565);

                Glide.with(context)
                        .load(model.getImage())
                        .apply(options)
                        .into(holder.profilePic);
                holder.profilePic.setVisibility(View.VISIBLE);
                holder.imageView.setVisibility(View.GONE);
            }
        } else {
            String uname = model.getUsername();
            holder.imageView.setHash(uname != null ? uname.hashCode() : 0);
            holder.imageView.setVisibility(View.VISIBLE);
            holder.profilePic.setVisibility(View.GONE);
        }

        // Medals badge overlay
        if (holder.medalImage != null) {
            if (position == 0) {
                holder.medalImage.setImageResource(R.drawable.medalgold);
                holder.medalImage.setVisibility(View.VISIBLE);
            } else if (position == 1) {
                holder.medalImage.setImageResource(R.drawable.silver_medal);
                holder.medalImage.setVisibility(View.VISIBLE);
            } else if (position == 2) {
                holder.medalImage.setImageResource(R.drawable.bronze_medal);
                holder.medalImage.setVisibility(View.VISIBLE);
            } else {
                holder.medalImage.setVisibility(View.GONE);
            }
        }

        // Highlight Current User
        boolean isCurrentUser = model.getUid() != null && model.getUid().equals(currentUid);
        if (holder.itemCard != null) {
            if (isCurrentUser) {
                holder.itemCard.setCardBackgroundColor(ContextCompat.getColor(context, R.color.surfaceVariant));
                holder.itemCard.setStrokeColor(ContextCompat.getColor(context, R.color.colorPrimary));
                holder.itemCard.setStrokeWidth((int) (1.5f * context.getResources().getDisplayMetrics().density));
                holder.itemCard.setCardElevation(0f);
            } else {
                holder.itemCard.setCardBackgroundColor(ContextCompat.getColor(context, R.color.cardBackground));
                holder.itemCard.setStrokeColor(ContextCompat.getColor(context, R.color.borderColor));
                holder.itemCard.setStrokeWidth((int) (1f * context.getResources().getDisplayMetrics().density));
                holder.itemCard.setCardElevation(0f);
            }
        }
    }

    @Override
    public int getItemCount() {
        return items != null ? items.size() : 0;
    }

    public void updateItems(List<LeaderBoardModel> newItems) {
        DiffUtil.DiffResult diffResult = DiffUtil.calculateDiff(new DiffUtil.Callback() {
            @Override
            public int getOldListSize() {
                return items.size();
            }

            @Override
            public int getNewListSize() {
                return newItems.size();
            }

            @Override
            public boolean areItemsTheSame(int oldItemPosition, int newItemPosition) {
                return java.util.Objects.equals(
                        items.get(oldItemPosition).getUid(),
                        newItems.get(newItemPosition).getUid());
            }

            @Override
            public boolean areContentsTheSame(int oldItemPosition, int newItemPosition) {
                return items.get(oldItemPosition).equals(newItems.get(newItemPosition));
            }
        });
        items.clear();
        items.addAll(newItems);
        diffResult.dispatchUpdatesTo(this);
    }

    public static String formatNumber(Double number) {
        if (number == null) return "0.00";
        if (number >= 1_000_000) {
            return String.format(java.util.Locale.US, "%.2fM", number / 1_000_000.0);
        }
        return String.format(java.util.Locale.US, "%,.2f", number);
    }
}
