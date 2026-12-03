package network.lynx.app;

import android.content.Context;
import android.content.res.ColorStateList;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.core.content.ContextCompat;
import androidx.recyclerview.widget.RecyclerView;

import com.google.android.material.button.MaterialButton;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

public class NotificationAdapter extends RecyclerView.Adapter<NotificationAdapter.NotificationViewHolder> {

    public interface NotificationClickListener {
        void onItemClick(NotificationInfo notification);
        void onActionClick(NotificationInfo notification);
        void onDeleteClick(NotificationInfo notification, int position);
    }

    private final List<NotificationInfo> fullList = new ArrayList<>();
    private final List<NotificationInfo> displayedList = new ArrayList<>();
    private String currentFilter = "all";
    private NotificationClickListener listener;

    public NotificationAdapter(NotificationClickListener listener) {
        this.listener = listener;
    }

    public void setNotifications(List<NotificationInfo> notifications) {
        fullList.clear();
        if (notifications != null) {
            fullList.addAll(notifications);
        }
        applyFilter(currentFilter);
    }

    public void applyFilter(String filter) {
        this.currentFilter = filter != null ? filter.toLowerCase(Locale.ROOT) : "all";
        displayedList.clear();

        for (NotificationInfo item : fullList) {
            if ("all".equals(currentFilter) || item.getCategory().equalsIgnoreCase(currentFilter)) {
                displayedList.add(item);
            }
        }
        notifyDataSetChanged();
    }

    public int getUnreadCount() {
        int count = 0;
        for (NotificationInfo item : fullList) {
            if (!item.isRead()) count++;
        }
        return count;
    }

    public void markAllAsRead() {
        for (NotificationInfo item : fullList) {
            item.setRead(true);
        }
        notifyDataSetChanged();
    }

    public void removeItem(int position) {
        if (position >= 0 && position < displayedList.size()) {
            NotificationInfo removed = displayedList.remove(position);
            fullList.remove(removed);
            notifyItemRemoved(position);
        }
    }

    @NonNull
    @Override
    public NotificationViewHolder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
        View view = LayoutInflater.from(parent.getContext()).inflate(R.layout.notification_item, parent, false);
        return new NotificationViewHolder(view);
    }

    @Override
    public void onBindViewHolder(@NonNull NotificationViewHolder holder, int position) {
        NotificationInfo notification = displayedList.get(position);
        Context context = holder.itemView.getContext();

        holder.notificationTitle.setText(notification.getTitle() != null ? notification.getTitle() : "Notification");
        holder.notificationMessage.setText(notification.getMessage() != null ? notification.getMessage() : "");
        holder.timestampText.setText(notification.getFormattedTime());

        // Unread Indicator
        boolean isUnread = !notification.isRead();
        holder.unreadIndicator.setVisibility(isUnread ? View.VISIBLE : View.GONE);
        holder.itemView.setAlpha(isUnread ? 1.0f : 0.75f);

        // Category Styling
        String category = notification.getCategory();
        switch (category) {
            case "squad":
                holder.categoryBadge.setText("SQUAD PING");
                holder.categoryBadge.setTextColor(ContextCompat.getColor(context, R.color.colorPrimary));
                holder.categoryBadge.setBackgroundResource(R.drawable.bg_tag_swiss);
                holder.categoryIconBg.setBackgroundResource(R.drawable.bg_notif_icon_swiss);
                holder.categoryIcon.setImageResource(R.drawable.ic_zap);
                holder.categoryIcon.setImageTintList(ColorStateList.valueOf(ContextCompat.getColor(context, R.color.colorPrimary)));
                break;

            case "mining":
                holder.categoryBadge.setText("MINING");
                holder.categoryBadge.setTextColor(ContextCompat.getColor(context, R.color.textPrimary));
                holder.categoryBadge.setBackgroundResource(R.drawable.bg_tag_swiss);
                holder.categoryIconBg.setBackgroundResource(R.drawable.bg_notif_icon_swiss);
                holder.categoryIcon.setImageResource(R.drawable.ic_quick_mine);
                holder.categoryIcon.setImageTintList(ColorStateList.valueOf(ContextCompat.getColor(context, R.color.textPrimary)));
                break;

            case "reward":
                holder.categoryBadge.setText("REWARD & BONUS");
                holder.categoryBadge.setTextColor(ContextCompat.getColor(context, R.color.colorPrimary));
                holder.categoryBadge.setBackgroundResource(R.drawable.bg_tag_swiss);
                holder.categoryIconBg.setBackgroundResource(R.drawable.bg_notif_icon_swiss);
                holder.categoryIcon.setImageResource(R.drawable.ic_gift);
                holder.categoryIcon.setImageTintList(ColorStateList.valueOf(ContextCompat.getColor(context, R.color.colorPrimary)));
                break;

            default:
                holder.categoryBadge.setText("ANNOUNCEMENT");
                holder.categoryBadge.setTextColor(ContextCompat.getColor(context, R.color.textSecondary));
                holder.categoryBadge.setBackgroundResource(R.drawable.bg_tag_swiss);
                holder.categoryIconBg.setBackgroundResource(R.drawable.bg_notif_icon_swiss);
                holder.categoryIcon.setImageResource(R.drawable.ic_notification);
                holder.categoryIcon.setImageTintList(ColorStateList.valueOf(ContextCompat.getColor(context, R.color.textSecondary)));
                break;
        }

        // Action Button
        String actionType = notification.getActionType();
        String actionLabel = notification.getActionLabel();
        if (actionType != null && !actionType.isEmpty()) {
            holder.btnAction.setVisibility(View.VISIBLE);
            holder.btnAction.setText(actionLabel != null && !actionLabel.isEmpty() ? actionLabel : "Open Now");
            holder.btnAction.setOnClickListener(v -> {
                if (listener != null) listener.onActionClick(notification);
            });
        } else {
            holder.btnAction.setVisibility(View.GONE);
        }

        // Click and Delete Listeners
        holder.itemView.setOnClickListener(v -> {
            if (!notification.isRead()) {
                notification.setRead(true);
                notifyItemChanged(holder.getBindingAdapterPosition());
            }
            if (listener != null) listener.onItemClick(notification);
        });

        holder.btnDelete.setOnClickListener(v -> {
            int currentPos = holder.getBindingAdapterPosition();
            if (currentPos != RecyclerView.NO_POSITION && listener != null) {
                listener.onDeleteClick(notification, currentPos);
            }
        });
    }

    @Override
    public int getItemCount() {
        return displayedList.size();
    }

    static class NotificationViewHolder extends RecyclerView.ViewHolder {
        FrameLayout categoryIconBg;
        ImageView categoryIcon, btnDelete;
        TextView categoryBadge, timestampText, notificationTitle, notificationMessage;
        View unreadIndicator;
        MaterialButton btnAction;

        public NotificationViewHolder(@NonNull View itemView) {
            super(itemView);
            categoryIconBg = itemView.findViewById(R.id.categoryIconBg);
            categoryIcon = itemView.findViewById(R.id.categoryIcon);
            btnDelete = itemView.findViewById(R.id.btnDelete);
            categoryBadge = itemView.findViewById(R.id.categoryBadge);
            timestampText = itemView.findViewById(R.id.timestampText);
            notificationTitle = itemView.findViewById(R.id.notificationTitle);
            notificationMessage = itemView.findViewById(R.id.notificationMessage);
            unreadIndicator = itemView.findViewById(R.id.unreadIndicator);
            btnAction = itemView.findViewById(R.id.btnAction);
        }
    }
}
