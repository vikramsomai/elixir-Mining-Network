package network.lynx.app;

/**
 * Squad Tier badge shown on the shareable rate card — distinct from BadgeService's
 * token-earned tiers (Bronze/Silver/.../Legend) and OG/Ambassador badges. Based purely
 * on verified referral count.
 */
public final class SquadTier {

    private SquadTier() {}

    public static final String PIONEER = "Pioneer";
    public static final String CONNECTOR = "Connector";
    public static final String SQUAD_CAPTAIN = "Squad Captain";

    /** 0-4 verified referrals: Pioneer. 5-19: Connector. 20+: Squad Captain. */
    public static String forVerifiedReferrals(int verifiedReferrals) {
        if (verifiedReferrals >= 20) return SQUAD_CAPTAIN;
        if (verifiedReferrals >= 5) return CONNECTOR;
        return PIONEER;
    }
}
