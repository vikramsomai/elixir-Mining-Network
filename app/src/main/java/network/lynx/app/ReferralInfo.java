package network.lynx.app;


public class ReferralInfo {
    private String userId;
    private String username;
    private long joinDate;
    private boolean isActive;
    private double totalCommission;
    private String joinMethod;
    private String userAvatar;
    private String status = "pending"; // "pending" | "verified"
    private int v2ActiveDays = 0;

    // Default constructor for Firebase
    public ReferralInfo() {
    }

    public ReferralInfo(String userId, String username, long joinDate) {
        this.userId = userId;
        this.username = username;
        this.joinDate = joinDate;
        this.isActive = false;
        this.totalCommission = 0.0;
        this.joinMethod = "Invite Link";
    }

    public ReferralInfo(String userId, String username, long joinDate, String joinMethod) {
        this.userId = userId;
        this.username = username;
        this.joinDate = joinDate;
        this.isActive = false;
        this.totalCommission = 0.0;
        this.joinMethod = joinMethod;
    }

    public String getStatus() {
        return status != null ? status : "pending";
    }

    public void setStatus(String status) {
        this.status = status;
    }

    public int getV2ActiveDays() {
        return v2ActiveDays;
    }

    public void setV2ActiveDays(int v2ActiveDays) {
        this.v2ActiveDays = v2ActiveDays;
    }

    // Getters and setters
    public String getUserId() {
        return userId;
    }

    public void setUserId(String userId) {
        this.userId = userId;
    }

    public String getUsername() {
        return username;
    }

    public void setUsername(String username) {
        this.username = username;
    }

    public long getJoinDate() {
        return joinDate;
    }

    public void setJoinDate(long joinDate) {
        this.joinDate = joinDate;
    }

    /** Verified and mining right now: the members the server's squad boost counts. */
    private boolean miningNow;

    public boolean isMiningNow() {
        return miningNow;
    }

    public void setMiningNow(boolean miningNow) {
        this.miningNow = miningNow;
    }

    public boolean isActive() {
        return isActive;
    }

    public void setActive(boolean active) {
        isActive = active;
    }

    public double getTotalCommission() {
        return totalCommission;
    }

    public void setTotalCommission(double totalCommission) {
        this.totalCommission = totalCommission;
    }

    public String getJoinMethod() {
        return joinMethod != null && !joinMethod.isEmpty() ? joinMethod : "Invite Link";
    }

    public void setJoinMethod(String joinMethod) {
        this.joinMethod = joinMethod;
    }

    public String getUserAvatar() {
        return userAvatar;
    }

    public void setUserAvatar(String userAvatar) {
        this.userAvatar = userAvatar;
    }

    // Legacy Firebase field mappings (backward compatibility)
    public void setRefer_UserId(String id) {
        if (this.userId == null || this.userId.isEmpty()) {
            this.userId = id;
        }
    }

    public String getRefer_UserId() {
        return userId;
    }

    public void setRefer_username(String name) {
        if (this.username == null || this.username.isEmpty()) {
            this.username = name;
        }
    }

    public String getRefer_username() {
        return username;
    }

    public void setCreatedAt(long time) {
        if (this.joinDate <= 0) {
            this.joinDate = time;
        }
    }
}