package network.lynx.app;

import com.google.firebase.Timestamp;
import java.util.Date;

/**
 * ServerMiningEngine — The logic for calculating earnings based on server-defined intervals.
 * 
 * This class is designed to mirror the server-side logic exactly.
 * It uses Firebase Timestamps to ensure consistency with Firestore data.
 */
public class ServerMiningEngine {
    
    public static class MiningResult {
        public double earnedAmount;
        public boolean isSessionExpired;
        public long remainingMs;
        public double currentRatePerHour;

        public MiningResult(double earnedAmount, boolean isSessionExpired, long remainingMs, double currentRatePerHour) {
            this.earnedAmount = earnedAmount;
            this.isSessionExpired = isSessionExpired;
            this.remainingMs = remainingMs;
            this.currentRatePerHour = currentRatePerHour;
        }
    }

    /**
     * Calculate earnings for the current session.
     * 
     * Formula: earned = (Duration in Seconds) * (BaseRate * Multiplier)
     * 
     * @param startTime The server-side start time of the session.
     * @param endTime The server-side end time of the session (usually startTime + 24h).
     * @param baseRate The rate per second frozen at session start.
     * @param multiplier The total multiplier frozen at session start.
     * @param currentServerTime The current time (either from a server response or AntiCheatValidator).
     * @return A MiningResult containing the calculated earnings and session state.
     */
    public static MiningResult calculateCurrentEarnings(
            Timestamp startTime, 
            Timestamp endTime, 
            double baseRate, 
            double multiplier,
            Timestamp currentServerTime) {

        if (startTime == null || endTime == null || currentServerTime == null) {
            return new MiningResult(0, false, 0, 0);
        }

        long start = startTime.toDate().getTime();
        long end = endTime.toDate().getTime();
        long now = currentServerTime.toDate().getTime();

        // 1. Determine if session is expired
        boolean isExpired = now >= end;

        // 2. Cap the "now" time to "end" time so we don't over-earn
        long effectiveNow = Math.min(now, end);
        
        // 3. Calculate elapsed duration in seconds
        long durationSeconds = (effectiveNow - start) / 1000;
        if (durationSeconds < 0) durationSeconds = 0;

        // 4. Calculate earned amount
        double ratePerSecond = baseRate * multiplier;
        double earned = durationSeconds * ratePerSecond;
        
        // 5. Calculate remaining time
        long remaining = Math.max(0, end - now);

        return new MiningResult(earned, isExpired, remaining, ratePerSecond * 3600);
    }
}
