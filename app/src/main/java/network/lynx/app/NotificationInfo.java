package network.lynx.app;

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

public class NotificationInfo {
    private String id;
    private String type;
    private String title;
    private String message;
    private String senderId;
    private String senderName;
    private long timestamp;
    private boolean read;
    private String actionType;
    private String actionLabel;

    // Default constructor for Firebase
    public NotificationInfo() {
    }

    public NotificationInfo(String id, String type, String title, String message,
                            String senderId, String senderName, long timestamp, boolean read) {
        this.id = id;
        this.type = type;
        this.title = title;
        this.message = message;
        this.senderId = senderId;
        this.senderName = senderName;
        this.timestamp = timestamp;
        this.read = read;
    }

    public NotificationInfo(String id, String type, String title, String message,
                            String senderId, String senderName, long timestamp, boolean read,
                            String actionType, String actionLabel) {
        this(id, type, title, message, senderId, senderName, timestamp, read);
        this.actionType = actionType;
        this.actionLabel = actionLabel;
    }

    // Getters and setters
    public String getId() {
        return id;
    }

    public void setId(String id) {
        this.id = id;
    }

    public String getType() {
        return type;
    }

    public void setType(String type) {
        this.type = type;
    }

    public String getTitle() {
        return title;
    }

    public void setTitle(String title) {
        this.title = title;
    }

    public String getMessage() {
        return message;
    }

    public void setMessage(String message) {
        this.message = message;
    }

    public String getSenderId() {
        return senderId;
    }

    public void setSenderId(String senderId) {
        this.senderId = senderId;
    }

    public String getSenderName() {
        return senderName;
    }

    public void setSenderName(String senderName) {
        this.senderName = senderName;
    }

    public long getTimestamp() {
        return timestamp;
    }

    public void setTimestamp(long timestamp) {
        this.timestamp = timestamp;
    }

    public boolean isRead() {
        return read;
    }

    public void setRead(boolean read) {
        this.read = read;
    }

    public String getActionType() {
        return actionType;
    }

    public void setActionType(String actionType) {
        this.actionType = actionType;
    }

    public String getActionLabel() {
        return actionLabel;
    }

    public void setActionLabel(String actionLabel) {
        this.actionLabel = actionLabel;
    }

    /**
     * Determines category: "squad", "mining", "reward", or "system"
     */
    public String getCategory() {
        if (type == null) return "system";
        String lower = type.toLowerCase(Locale.ROOT);
        if (lower.contains("ping") || lower.contains("squad") || lower.contains("referral")) {
            return "squad";
        } else if (lower.contains("mining") || lower.contains("boost") || lower.contains("turbo") || lower.contains("session")) {
            return "mining";
        } else if (lower.contains("reward") || lower.contains("bonus") || lower.contains("streak") || lower.contains("checkin") || lower.contains("spin")) {
            return "reward";
        } else {
            return "system";
        }
    }

    /**
     * Format timestamp into user-friendly relative string
     */
    public String getFormattedTime() {
        if (timestamp <= 0) return "Recently";
        long diff = System.currentTimeMillis() - timestamp;
        if (diff < 0) return "Just now";
        long minutes = diff / (60 * 1000);
        if (minutes < 1) return "Just now";
        if (minutes < 60) return minutes + "m ago";
        long hours = minutes / 60;
        if (hours < 24) return hours + "h ago";
        long days = hours / 24;
        if (days == 1) return "Yesterday";
        if (days < 7) return days + "d ago";

        SimpleDateFormat sdf = new SimpleDateFormat("MMM dd", Locale.getDefault());
        return sdf.format(new Date(timestamp));
    }
}
