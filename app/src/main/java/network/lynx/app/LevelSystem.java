package network.lynx.app;

import java.util.List;

public class LevelSystem {
    public static class Level {
        int level;
        int minedCoinsRequired;
        int referralsRequired;
        int miningBonus;

        public Level(int level, int minedCoinsRequired, int referralsRequired, int miningBonus) {
            this.level = level;
            this.minedCoinsRequired = minedCoinsRequired;
            this.referralsRequired = referralsRequired;
            this.miningBonus = miningBonus;
        }
    }

    public static List<Level> levels = List.of(
            new Level(1, 0, 0, 0),
            new Level(2, 100, 1, 5),
            new Level(3, 500, 3, 10),
            new Level(4, 2000, 7, 15),
            new Level(5, 5000, 15, 20),
            new Level(6, 10000, 30, 25),
            new Level(7, 25000, 50, 30),
            new Level(8, 50000, 75, 35),
            new Level(9, 100000, 100, 40),
            new Level(10, 250000, 150, 50)
    );

    public static int getNewLevel(double totalCoins, int referrals) {
        // Level determined by whichever requirement (coins OR referrals) is met first.
        if (totalCoins >= 250000 || referrals >= 150) return 10;
        if (totalCoins >= 100000 || referrals >= 100) return 9;
        if (totalCoins >= 50000 || referrals >= 75) return 8;
        if (totalCoins >= 25000 || referrals >= 50) return 7;
        if (totalCoins >= 10000 || referrals >= 30) return 6;
        if (totalCoins >= 5000 || referrals >= 15) return 5;
        if (totalCoins >= 2000 || referrals >= 7) return 4;
        if (totalCoins >= 500 || referrals >= 3) return 3;
        if (totalCoins >= 100 || referrals >= 1) return 2;
        return 1;
    }

    public static String getLevelBenefits(int level) {
        switch (level) {
            case 1: return "• Keep going to unlock rewards!";
            case 2: return "• Boost Speed x1.2\n• Daily Bonus +10%";
            case 3: return "• Boost Speed x1.5\n• Daily Bonus +20%";
            case 4: return "• Boost Speed x2\n• Ad-free Experience";
            case 5: return "• VIP Badge\n• Access to Premium Features";
            case 6: return "• Boost Speed x2.5\n• Priority Support";
            case 7: return "• Boost Speed x3\n• Exclusive Badges";
            case 8: return "• Boost Speed x3.5\n• Early Feature Access";
            case 9: return "• Boost Speed x4\n• Dedicated Account Manager";
            case 10: return "• Boost Speed x5\n• Lifetime VIP Status";
            default: return "• Keep going to unlock rewards!";
        }
    }

}
