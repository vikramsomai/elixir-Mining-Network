package network.lynx.app;

/**
 * Pure 2x rate-boost expiry math — no Firebase/Context dependency, shared by
 * UserRepository.activateAd2xBoost() and its unit tests. Single source of truth for the
 * boost window duration, replacing HomeFragment's private BOOST_DURATION_MS + device-clock
 * computation (the old activateBoost() used System.currentTimeMillis(), while
 * EarningFormula.isAd2xActive() is always checked against server time elsewhere - this
 * mismatch could make the 2x window's real active/expiry moment drift from what any
 * countdown badge displays).
 */
public final class BoostActivator {

    public static final long BOOST_DURATION_MS = 2L * 60L * 60L * 1000L;

    private BoostActivator() {}

    /** New boostExpiresAt timestamp for an ad reward earned right now (server time). */
    public static long computeNewExpiry(long serverNow) {
        return serverNow + BOOST_DURATION_MS;
    }
}
