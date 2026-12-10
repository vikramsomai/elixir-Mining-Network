package network.lynx.app;

import android.app.Activity;
import android.content.Context;
import android.content.SharedPreferences;
import android.os.Build;
import android.text.InputType;
import android.util.Log;
import android.widget.EditText;
import android.widget.TextView;

import androidx.annotation.Nullable;

import com.google.android.gms.auth.api.signin.GoogleSignIn;
import com.google.android.gms.auth.api.signin.GoogleSignInAccount;
import com.google.firebase.auth.AuthCredential;
import com.google.firebase.auth.EmailAuthProvider;
import com.google.firebase.auth.FacebookAuthProvider;
import com.google.firebase.auth.FirebaseAuth;
import com.google.firebase.auth.FirebaseUser;
import com.google.firebase.auth.GoogleAuthProvider;
import com.google.firebase.auth.UserProfileChangeRequest;
import com.google.firebase.database.FirebaseDatabase;

import java.util.HashMap;
import java.util.Map;

/**
 * Account actions shown on the Profile tab: username change (one manual change, plus one
 * extra if the username was auto-assigned), password reset, log out and account deletion.
 * Moved from the old Account &amp; security screen, which only duplicated the Profile tab.
 */
public final class AccountActions {

    private static final String TAG = "AccountActions";

    private final Activity activity;
    private final SharedPreferences prefs;
    private final FirebaseAuth auth = FirebaseAuth.getInstance();

    public AccountActions(Activity activity) {
        this.activity = activity;
        this.prefs = activity.getSharedPreferences("userData", Context.MODE_PRIVATE);
    }

    @Nullable
    private FirebaseUser user() { return auth.getCurrentUser(); }

    private String uid() {
        String id = prefs.getString("userid", null);
        if ((id == null || id.isEmpty()) && user() != null) id = user().getUid();
        return id;
    }

    // ── Username ────────────────────────────────────────────────────────────

    private static int editCount() {
        UserRepository.UserProfile u = UserRepository.getInstance().getCurrentUser();
        return u != null ? u.usernameEditCount : 0;
    }

    private static boolean autoAssigned() {
        UserRepository.UserProfile u = UserRepository.getInstance().getCurrentUser();
        return u != null && u.autoAssignedUsername;
    }

    public static boolean canEditUsername() { return editCount() < 1 || autoAssigned(); }

    /** An auto-assigned name's replacement is free: it does not use the one manual change. */
    public static int getRemainingEdits() {
        return Math.max(0, 1 - editCount()) + (autoAssigned() ? 1 : 0);
    }

    /** Opens the username dialog; {@code onChanged} runs with the new name after saving. */
    public void editUsername(String currentName, @Nullable java.util.function.Consumer<String> onChanged) {
        if (!canEditUsername()) {
            SwissDialogs.confirm(activity, "Username Locked",
                    "Your one-time username change has already been used.",
                    "OK", null, true, DialogUtils::dismissSafe);
            return;
        }
        final String current = currentName != null ? currentName.trim() : "";
        boolean wasAuto = autoAssigned();
        String hintNote = wasAuto
                ? "Replace your auto-assigned username (leaves 1 manual change afterwards)."
                : "One-time manual change. Letters, numbers and underscores only (no spaces).";

        SwissDialogs.input(activity, "Edit Username", hintNote, "Username", current,
                InputType.TYPE_CLASS_TEXT, UsernameValidator::validate,
                dialog -> {
                    EditText input = dialog.findViewById(R.id.swissInput);
                    String newName = input != null ? input.getText().toString().trim() : "";
                    if (newName.isEmpty()) return;
                    if (newName.equals(current)) {
                        DialogUtils.dismissSafe(dialog);
                        return;
                    }
                    boolean auto = autoAssigned();
                    int nextEditCount = auto ? editCount() : (editCount() + 1);

                    prefs.edit().putString("userName", newName).putString("username", newName).apply();

                    String id = uid();
                    if (user() != null && id != null && !id.isEmpty()) {
                        Map<String, Object> updates = new HashMap<>();
                        updates.put("username", newName);
                        updates.put("userName", newName);
                        updates.put("displayName", newName);
                        updates.put("usernameEditCount", nextEditCount);
                        updates.put("autoAssignedUsername", false);
                        FirebaseDatabase.getInstance().getReference("users").child(id).updateChildren(updates);
                        user().updateProfile(new UserProfileChangeRequest.Builder()
                                .setDisplayName(newName).build());
                    }

                    UserRepository.UserProfile repoUser = UserRepository.getInstance().getCurrentUser();
                    if (repoUser != null) {
                        repoUser.username = newName;
                        repoUser.usernameEditCount = nextEditCount;
                        repoUser.autoAssignedUsername = false;
                    }

                    ToastUtils.showSuccess(activity, !canEditUsername()
                            ? "Username updated (one-time change used)"
                            : "Username updated (" + getRemainingEdits() + " change left)");
                    DialogUtils.dismissSafe(dialog);
                    if (onChanged != null) onChanged.accept(newName);
                });
    }

    // ── Device / sign-in info ──────────────────────────────────────────────

    public static String deviceName() {
        String manufacturer = Build.MANUFACTURER;
        String model = Build.MODEL;
        String name = model.toLowerCase(java.util.Locale.ROOT).startsWith(manufacturer.toLowerCase(java.util.Locale.ROOT))
                ? capitalize(model) : capitalize(manufacturer) + " " + model;
        return name + " · Android " + Build.VERSION.RELEASE;
    }

    private static String capitalize(String s) {
        if (s == null || s.isEmpty()) return "";
        return Character.toUpperCase(s.charAt(0)) + s.substring(1);
    }

    public boolean hasProvider(String id) {
        FirebaseUser u = user();
        if (u == null) return false;
        for (com.google.firebase.auth.UserInfo info : u.getProviderData()) {
            if (id.equals(info.getProviderId())) return true;
        }
        return false;
    }

    /** Only email/password accounts have a password to reset. */
    public boolean hasPassword() { return hasProvider("password"); }

    // ── Password ────────────────────────────────────────────────────────────

    public void resetPassword() {
        String email = user() != null ? user().getEmail() : null;
        if (email == null || !email.contains("@")) {
            ToastUtils.showInfo(activity, "No valid email found for password reset");
            return;
        }
        SwissDialogs.confirm(activity, "Password Management",
                "Send a password reset link to:\n" + email + "?",
                "Send Reset Link", "Cancel", true,
                dialog -> {
                    DialogUtils.dismissSafe(dialog);
                    auth.sendPasswordResetEmail(email).addOnCompleteListener(task -> {
                        if (task.isSuccessful()) {
                            ToastUtils.showInfo(activity, "Password reset email sent");
                        } else {
                            String err = task.getException() != null ? task.getException().getMessage() : "Failed to send email";
                            ToastUtils.showInfo(activity, err);
                        }
                    });
                });
    }

    // ── Log out ─────────────────────────────────────────────────────────────

    public void confirmLogout() {
        SwissDialogs.confirm(activity, "Log Out of Node",
                "Are you sure you want to log out? Your mining node will remain securely linked to your account.",
                "Log Out", "Cancel", true,
                dialog -> {
                    DialogUtils.dismissSafe(dialog);
                    logout();
                });
    }

    private void logout() {
        String userId = prefs.getString("userid", "unknown_user");
        try {
            BoostManager.resetInstance();
            MiningSyncManager.resetInstance();
            MiningStreakManager.resetInstance();
            AchievementManager.resetInstance();
        } catch (Exception e) {
            Log.e(TAG, "Error resetting managers", e);
        }
        try {
            String[] perUser = {"user_checkin_", "MiningSync_", "TokenPrefs_", "BoostManager_", "Achievements_",
                    "HourlyBonus_", "LuckyNumber_", "ScratchCard_", "MiningStreak_", "TaskManager_", "spinPrefs_"};
            for (String p : perUser) activity.getSharedPreferences(p + userId, Context.MODE_PRIVATE).edit().clear().apply();
            activity.getSharedPreferences("spinPrefs", Context.MODE_PRIVATE).edit().clear().apply();
            activity.getSharedPreferences("mining_prefs", Context.MODE_PRIVATE).edit().clear().apply();
            prefs.edit().clear().apply();
            try { ReferralUtils.clearUserPrefs(activity, userId); } catch (Exception ignored) {}
        } catch (Exception e) {
            Log.e(TAG, "Error clearing preferences", e);
        }
        SessionManager.getInstance(activity).performLogout(activity);
    }

    // ── Delete account ──────────────────────────────────────────────────────

    public void confirmDeleteAccount() {
        SwissDialogs.confirm(activity, "Delete Account",
                "Are you sure you want to delete your account? All mined tokens and node credentials will be permanently erased. This action cannot be undone.",
                "Delete", "Cancel", true,
                dialog -> {
                    DialogUtils.dismissSafe(dialog);
                    askForPasswordAndDelete();
                });
    }

    private void askForPasswordAndDelete() {
        if (user() == null) {
            ToastUtils.showInfo(activity, "Error: No user logged in");
            return;
        }
        if (!hasProvider("password") && (hasProvider("google.com") || hasProvider("facebook.com"))) {
            deleteAccount(null);
            return;
        }
        SwissDialogs.password(activity, "Confirm Password",
                "Enter your password to confirm account deletion.", "Password",
                value -> (value == null || value.trim().isEmpty()) ? "Password required" : null,
                dialog -> {
                    String password = ((TextView) dialog.findViewById(R.id.swissInput)).getText().toString().trim();
                    DialogUtils.dismissSafe(dialog);
                    if (!password.isEmpty()) deleteAccount(password);
                    else ToastUtils.showInfo(activity, "Password required");
                });
    }

    private void deleteAccount(@Nullable String password) {
        FirebaseUser u = user();
        if (u == null) {
            ToastUtils.showInfo(activity, "Error: No user logged in");
            return;
        }
        if (password == null && hasProvider("google.com")) {
            com.google.android.gms.auth.api.signin.GoogleSignInOptions gso =
                    new com.google.android.gms.auth.api.signin.GoogleSignInOptions.Builder(
                            com.google.android.gms.auth.api.signin.GoogleSignInOptions.DEFAULT_SIGN_IN)
                            .requestIdToken(activity.getString(R.string.default_web_client_id))
                            .requestEmail()
                            .build();
            GoogleSignIn.getClient(activity, gso).silentSignIn().addOnCompleteListener(activity, t -> {
                GoogleSignInAccount acc = t.isSuccessful() ? t.getResult() : null;
                if (acc == null || acc.getIdToken() == null) {
                    ToastUtils.showInfo(activity, "Please log out, sign in with Google again, then retry.");
                    return;
                }
                reauthenticateAndDelete(GoogleAuthProvider.getCredential(acc.getIdToken(), null));
            });
            return;
        }
        AuthCredential credential = null;
        if (password != null && u.getEmail() != null) {
            credential = EmailAuthProvider.getCredential(u.getEmail(), password);
        } else if (hasProvider("facebook.com")) {
            credential = FacebookAuthProvider.getCredential(u.getUid());
        }
        if (credential == null) {
            ToastUtils.showInfo(activity, "Failed to authenticate. Please log in again and retry.");
            return;
        }
        reauthenticateAndDelete(credential);
    }

    private void reauthenticateAndDelete(AuthCredential credential) {
        FirebaseUser u = user();
        if (u == null) return;
        u.reauthenticate(credential).addOnCompleteListener(authTask -> {
            if (!authTask.isSuccessful()) {
                Exception e = authTask.getException();
                ToastUtils.showInfo(activity, e instanceof com.google.firebase.FirebaseNetworkException
                        ? "No connection. Try again."
                        : hasProvider("password") ? "Wrong password. Please try again."
                        : "Couldn't confirm your account. Log out, sign in again, then retry.");
                return;
            }
            u.delete().addOnCompleteListener(task -> {
                if (task.isSuccessful()) {
                    clearAfterDelete();
                } else {
                    String err = task.getException() != null ? task.getException().getMessage() : "Unknown error";
                    ToastUtils.showInfo(activity, "Failed to delete account: " + err);
                }
            });
        });
    }

    private void clearAfterDelete() {
        String id = prefs.getString("userid", null);
        prefs.edit().clear().apply();
        try {
            if (id != null) ReferralUtils.clearUserPrefs(activity, id);
            else ReferralUtils.clearCurrentUserPrefs(activity);
        } catch (Exception ignored) {}
        ToastUtils.showInfo(activity, "Account deleted successfully");
        SessionManager.getInstance(activity).performLogout(activity);
    }
}
