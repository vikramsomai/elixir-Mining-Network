package network.lynx.app;

import java.util.Objects;

public class LeaderBoardModel {
    private String uid;
    private String username;
    private String image;
    private Double coins;
    private boolean isOg;
    private int seasonTickets;
    private boolean isSeasonMode;
    private double legacyCoinsSnapshot;
    private String badgeTitle; // non-null only on the Badges tab

    public String getBadgeTitle() { return badgeTitle; }
    public void setBadgeTitle(String badgeTitle) { this.badgeTitle = badgeTitle; }

    public LeaderBoardModel(String uid, String username, String image, double coins) {
        this(uid, username, image, coins, false, 0, false, 0.0);
    }

    public LeaderBoardModel(String uid, String username, String image, double coins, boolean isOg) {
        this(uid, username, image, coins, isOg, 0, false, 0.0);
    }

    public LeaderBoardModel(String uid, String username, String image, double coins, boolean isOg, int seasonTickets, boolean isSeasonMode, double legacyCoinsSnapshot) {
        this.uid = uid;
        this.username = username;
        this.image = image;
        this.coins = coins;
        this.isOg = isOg;
        this.seasonTickets = seasonTickets;
        this.isSeasonMode = isSeasonMode;
        this.legacyCoinsSnapshot = legacyCoinsSnapshot;
    }

    public String getUid() {
        return uid;
    }

    public void setUid(String uid) {
        this.uid = uid;
    }

    public String getUsername() {
        return username;
    }

    public void setUsername(String username) {
        this.username = username;
    }

    public String getImage() {
        return image;
    }

    public void setImage(String image) {
        this.image = image;
    }

    public Double getCoins() {
        return coins;
    }

    public void setCoins(Double coins) {
        this.coins = coins;
    }

    public boolean isOg() {
        return isOg;
    }

    public void setOg(boolean og) {
        this.isOg = og;
    }

    public int getSeasonTickets() {
        return seasonTickets;
    }

    public void setSeasonTickets(int seasonTickets) {
        this.seasonTickets = seasonTickets;
    }

    public boolean isSeasonMode() {
        return isSeasonMode;
    }

    public void setSeasonMode(boolean seasonMode) {
        isSeasonMode = seasonMode;
    }

    public double getLegacyCoinsSnapshot() {
        return legacyCoinsSnapshot;
    }

    public void setLegacyCoinsSnapshot(double legacyCoinsSnapshot) {
        this.legacyCoinsSnapshot = legacyCoinsSnapshot;
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) return true;
        if (o == null || getClass() != o.getClass()) return false;
        LeaderBoardModel that = (LeaderBoardModel) o;
        return isOg == that.isOg &&
                seasonTickets == that.seasonTickets &&
                isSeasonMode == that.isSeasonMode &&
                Double.compare(that.legacyCoinsSnapshot, legacyCoinsSnapshot) == 0 &&
                Objects.equals(uid, that.uid) &&
                Objects.equals(username, that.username) &&
                Objects.equals(image, that.image) &&
                Objects.equals(coins, that.coins) &&
                Objects.equals(badgeTitle, that.badgeTitle);
    }

    @Override
    public int hashCode() {
        return Objects.hash(uid, username, image, coins, isOg, seasonTickets, isSeasonMode, legacyCoinsSnapshot, badgeTitle);
    }
}
