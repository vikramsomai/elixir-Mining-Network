package network.lynx.app;

public class StandingsEntry {
    private String uid;
    private String username;
    private int verifiedInvites;
    private double lyxContribution;
    private int rank;
    private boolean isOwn;
    private String seasonId;

    public StandingsEntry() {
    }

    public StandingsEntry(String uid, String username, int verifiedInvites, double lyxContribution, int rank, boolean isOwn, String seasonId) {
        this.uid = uid;
        this.username = username;
        this.verifiedInvites = verifiedInvites;
        this.lyxContribution = lyxContribution;
        this.rank = rank;
        this.isOwn = isOwn;
        this.seasonId = seasonId;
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

    public int getVerifiedInvites() {
        return verifiedInvites;
    }

    public void setVerifiedInvites(int verifiedInvites) {
        this.verifiedInvites = verifiedInvites;
    }

    public double getLyxContribution() {
        return lyxContribution;
    }

    public void setLyxContribution(double lyxContribution) {
        this.lyxContribution = lyxContribution;
    }

    public int getRank() {
        return rank;
    }

    public void setRank(int rank) {
        this.rank = rank;
    }

    public boolean isOwn() {
        return isOwn;
    }

    public void setOwn(boolean own) {
        isOwn = own;
    }

    public String getSeasonId() {
        return seasonId;
    }

    public void setSeasonId(String seasonId) {
        this.seasonId = seasonId;
    }
}
