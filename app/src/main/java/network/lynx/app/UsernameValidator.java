package network.lynx.app;

import java.util.Arrays;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;

/**
 * Centralized username validation: format rules + reserved-word protection.
 * Returns a human-readable error message, or {@code null} when the name is valid.
 */
public final class UsernameValidator {

    public static final int MIN_LENGTH = 3;
    public static final int MAX_LENGTH = 20;

    /** Words that cannot be used as a username (impersonation / system accounts). */
    private static final Set<String> RESERVED = new HashSet<>(Arrays.asList(
            "admin", "administrator", "root", "system", "support", "official",
            "team", "staff", "mod", "moderator", "owner", "founder",
            "lynx", "lynxnetwork", "lynxteam", "lynxadmin", "lynxnode",
            "null", "undefined", "anonymous", "guest", "default", "user",
            "login", "signup", "register", "settings", "profile", "home",
            "api", "www", "mail", "email", "help", "info", "contact",
            "security", "billing", "wallet", "withdraw", "withdrawals",
            "mining", "miner", "reward", "rewards", "squad", "network",
            "leaderboard", "notification", "notifications", "verify",
            "verification", "terms", "privacy", "about", "news", "blog"));

    private UsernameValidator() {}

    /**
     * @return error message if invalid/reserved, otherwise {@code null}.
     */
    public static String validate(String rawInput) {
        if (rawInput == null) return "Enter a username.";
        String name = rawInput.trim();

        if (name.isEmpty()) return "Username cannot be empty.";
        if (name.length() < MIN_LENGTH) return "Username must be at least " + MIN_LENGTH + " characters.";
        if (name.length() > MAX_LENGTH) return "Username must be " + MAX_LENGTH + " characters or fewer.";
        if (!name.matches("[A-Za-z0-9_]+")) return "Use only letters, numbers, and underscores.";

        String lower = name.toLowerCase(Locale.US);
        if (RESERVED.contains(lower)) return "That username is reserved. Please choose another.";

        return null;
    }

    public static boolean isReserved(String rawInput) {
        return rawInput != null && RESERVED.contains(rawInput.trim().toLowerCase(Locale.US));
    }
}