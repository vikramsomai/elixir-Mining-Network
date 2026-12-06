package network.lynx.app;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.google.firebase.FirebaseNetworkException;
import com.google.firebase.FirebaseTooManyRequestsException;
import com.google.firebase.auth.FirebaseAuthException;
import com.google.firebase.auth.FirebaseAuthInvalidCredentialsException;
import com.google.firebase.auth.FirebaseAuthInvalidUserException;
import com.google.firebase.auth.FirebaseAuthUserCollisionException;
import com.google.firebase.auth.FirebaseAuthWeakPasswordException;

import java.util.regex.Pattern;

/**
 * Turns Firebase Auth failures into messages a user can act on. Matching on exception types and
 * error codes, not message text: the project has email-enumeration protection on, so a wrong
 * password and an unknown email both come back as INVALID_LOGIN_CREDENTIALS, and the old
 * "no user record" / "password is invalid" text checks never matched.
 */
public final class AuthErrors {

    /** 3-20 characters: letters, digits, underscore or dot. No spaces. */
    private static final Pattern USERNAME = Pattern.compile("^[A-Za-z0-9_.]{3,20}$");

    private AuthErrors() {}

    @NonNull
    public static String forLogin(@Nullable Exception e) {
        if (e instanceof FirebaseNetworkException) return "No connection. Check your internet and try again.";
        if (e instanceof FirebaseTooManyRequestsException) return "Too many attempts. Wait a few minutes or reset your password.";
        if (e instanceof FirebaseAuthInvalidUserException) {
            String code = ((FirebaseAuthException) e).getErrorCode();
            if ("ERROR_USER_DISABLED".equals(code)) return "This account has been disabled. Contact support.";
            return "No account found with this email. Sign up instead.";
        }
        if (e instanceof FirebaseAuthInvalidCredentialsException) {
            String code = ((FirebaseAuthException) e).getErrorCode();
            if ("ERROR_INVALID_EMAIL".equals(code)) return "Enter a valid email address.";
            return "Email or password is incorrect. Tap \"Forgot password\" if you can't remember it.";
        }
        return "Login failed. Please try again.";
    }

    @NonNull
    public static String forSignup(@Nullable Exception e) {
        if (e instanceof FirebaseNetworkException) return "No connection. Check your internet and try again.";
        if (e instanceof FirebaseTooManyRequestsException) return "Too many attempts. Please wait a few minutes.";
        if (e instanceof FirebaseAuthUserCollisionException) return "This email is already registered. Log in instead.";
        if (e instanceof FirebaseAuthWeakPasswordException) return "Password must be at least 6 characters.";
        if (e instanceof FirebaseAuthInvalidCredentialsException) return "Enter a valid email address.";
        return "Sign up failed. Please try again.";
    }

    /** Null when valid, otherwise the message to show on the field. */
    @Nullable
    public static String usernameProblem(@NonNull String name) {
        if (name.length() < 3) return "At least 3 characters";
        if (name.length() > 20) return "At most 20 characters";
        if (!USERNAME.matcher(name).matches()) return "Use letters, numbers, _ or . only (no spaces)";
        return null;
    }
}
