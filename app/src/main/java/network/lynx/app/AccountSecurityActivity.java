package network.lynx.app;

import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Color;
import android.os.Build;
import android.os.Bundle;
import android.text.InputType;
import android.util.Log;
import android.view.View;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.activity.EdgeToEdge;
import androidx.annotation.NonNull;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowInsetsCompat;

import com.google.android.gms.auth.api.signin.GoogleSignIn;
import com.google.android.gms.auth.api.signin.GoogleSignInAccount;
import com.google.firebase.auth.AuthCredential;
import com.google.firebase.auth.EmailAuthProvider;
import com.google.firebase.auth.FacebookAuthProvider;
import com.google.firebase.auth.FirebaseAuth;
import com.google.firebase.auth.FirebaseUser;
import com.google.firebase.auth.GoogleAuthProvider;
import com.google.firebase.auth.UserProfileChangeRequest;
import com.google.firebase.database.DataSnapshot;
import com.google.firebase.database.DatabaseError;
import com.google.firebase.database.DatabaseReference;
import com.google.firebase.database.FirebaseDatabase;
import com.google.firebase.database.ValueEventListener;

import java.util.HashMap;
import java.util.Map;

/**
 * Account & Security screen: hosts username editing (enforcing a 1-time change limit,
 * with +1 additional change if the system auto-assigned the username), email verification,
 * node ID copy, password reset, logout, and account deletion.
 */
public class AccountSecurityActivity extends AppCompatActivity {

    private static final String TAG = "AccountSecurity";
    public static final String EXTRA_EDIT_USERNAME = "extra_edit_username";

    private TextView emailView, referralCodeView, userNameView, profileInitial, nodeUidView, deviceSessionText;
    private TextView editProfileVerifiedText, usernameEditStatusText;
    private ImageView editProfileVerifiedIcon;
    private LinearLayout editProfileVerifiedPill;
    private ImageView backButton, editUsernameBtn;
    private View backNavContainer, copyUidBtn, shareReferralBtn, passwordSettingRow;
    private View copyReferralButton, deleteAccountButton, logoutButton;

    private DatabaseReference databaseReference;
    private ValueEventListener profileListener;
    private FirebaseAuth auth;
    private FirebaseUser currentUser;
    private SharedPreferences sharedPreferences;

    private String rawUserId = "";
    private int usernameEditCount = 0;
    private boolean autoAssignedUsername = false;
    private boolean pendingAutoOpenEdit = false;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        try { EdgeToEdge.enable(this); } catch (Throwable ignored) {}
        setContentView(R.layout.activity_profile_edit);

        ViewCompat.setOnApplyWindowInsetsListener(findViewById(android.R.id.content), (v, insets) -> {
            androidx.core.graphics.Insets sb = insets.getInsets(WindowInsetsCompat.Type.systemBars());
            v.setPadding(sb.left, sb.top, sb.right, sb.bottom);
            return insets;
        });

        auth = FirebaseAuth.getInstance();
        currentUser = auth.getCurrentUser();
        sharedPreferences = getSharedPreferences("userData", MODE_PRIVATE);

        rawUserId = sharedPreferences.getString("userid", null);
        if ((rawUserId == null || rawUserId.isEmpty()) && currentUser != null) {
            rawUserId = currentUser.getUid();
        }

        if (currentUser != null && rawUserId != null && !rawUserId.isEmpty()) {
            databaseReference = FirebaseDatabase.getInstance().getReference("users").child(rawUserId);
        }

        UserRepository.UserProfile repoUser = UserRepository.getInstance().getCurrentUser();
        if (repoUser != null) {
            usernameEditCount = repoUser.usernameEditCount;
            autoAssignedUsername = repoUser.autoAssignedUsername;
        }
        pendingAutoOpenEdit = getIntent() != null && getIntent().getBooleanExtra(EXTRA_EDIT_USERNAME, false);

        emailView = findViewById(R.id.email_view);
        userNameView = findViewById(R.id.userNameView);
        usernameEditStatusText = findViewById(R.id.usernameEditStatusText);
        profileInitial = findViewById(R.id.profileInitial);
        nodeUidView = findViewById(R.id.nodeUidView);
        deviceSessionText = findViewById(R.id.deviceSessionText);
        editProfileVerifiedPill = findViewById(R.id.editProfileVerifiedPill);
        editProfileVerifiedIcon = findViewById(R.id.editProfileVerifiedIcon);
        editProfileVerifiedText = findViewById(R.id.editProfileVerifiedText);

        backButton = findViewById(R.id.backNav);
        backNavContainer = findViewById(R.id.backNavContainer);
        editUsernameBtn = findViewById(R.id.editUsernameBtn);
        copyUidBtn = findViewById(R.id.copyUidBtn);
        passwordSettingRow = findViewById(R.id.passwordSettingRow);

        deleteAccountButton = findViewById(R.id.deleteBtn);
        logoutButton = findViewById(R.id.logoutBtn);

        setupDeviceInfo();
        updateUsernameLockUI();
        loadUserProfile();

        View.OnClickListener backClick = v -> finish();
        if (backButton != null) backButton.setOnClickListener(backClick);
        if (backNavContainer != null) backNavContainer.setOnClickListener(backClick);

        View.OnClickListener editClick = v -> handleEditUsernameTap();
        if (editUsernameBtn != null) editUsernameBtn.setOnClickListener(editClick);
        if (userNameView != null) userNameView.setOnClickListener(editClick);

        if (copyUidBtn != null) copyUidBtn.setOnClickListener(v -> copyNodeUid());
        if (nodeUidView != null) nodeUidView.setOnClickListener(v -> copyNodeUid());
        if (copyReferralButton != null) copyReferralButton.setOnClickListener(v -> copyReferralCode());
        if (shareReferralBtn != null) shareReferralBtn.setOnClickListener(v -> shareReferralCode());
        if (passwordSettingRow != null) passwordSettingRow.setOnClickListener(v -> handlePasswordManagement());
        if (deleteAccountButton != null) deleteAccountButton.setOnClickListener(v -> confirmDeleteAccount());
        if (logoutButton != null) logoutButton.setOnClickListener(v -> confirmLogout());
    }

    private boolean canEditUsername() {
        return usernameEditCount < 1 || autoAssignedUsername;
    }

    private int getRemainingEdits() {
        return Math.max(0, 1 - usernameEditCount) + (autoAssignedUsername ? 1 : 0);
    }

    private void updateUsernameLockUI() {
        boolean editable = canEditUsername();
        int remaining = getRemainingEdits();
        if (usernameEditStatusText != null) {
            if (!editable) {
                usernameEditStatusText.setText("One-time username change used");
            } else if (autoAssignedUsername) {
                usernameEditStatusText.setText("Auto-assigned handle • " + remaining + " changes available");
            } else {
                usernameEditStatusText.setText("1 one-time username change available");
            }
        }
        if (editUsernameBtn != null) {
            editUsernameBtn.setAlpha(editable ? 1.0f : 0.35f);
        }
    }

    private void handleEditUsernameTap() {
        if (!canEditUsername()) {
            SwissDialogs.confirm(this,
                    "Username Locked",
                    "Your one-time username change has already been used.",
                    "OK",
                    null,
                    true,
                    DialogUtils::dismissSafe);
            return;
        }
        showEditUsernameDialog();
    }

    private void setupDeviceInfo() {
        if (deviceSessionText != null) {
            String manufacturer = Build.MANUFACTURER;
            String model = Build.MODEL;
            String deviceName;
            if (model.toLowerCase(java.util.Locale.ROOT).startsWith(manufacturer.toLowerCase(java.util.Locale.ROOT))) {
                deviceName = capitalize(model);
            } else {
                deviceName = capitalize(manufacturer) + " " + model;
            }
            deviceSessionText.setText(deviceName + " • Android " + Build.VERSION.RELEASE);
        }
    }

    private String capitalize(String str) {
        if (str == null || str.isEmpty()) return "";
        return Character.toUpperCase(str.charAt(0)) + str.substring(1);
    }

    private void loadUserProfile() {
        String cachedName = sharedPreferences.getString("userName", null);
        if (cachedName == null || cachedName.isEmpty()) {
            UserRepository.UserProfile ru = UserRepository.getInstance().getCurrentUser();
            if (ru != null && ru.username != null && !ru.username.isEmpty()) {
                cachedName = ru.username;
            }
        }
        String cachedEmail = sharedPreferences.getString("userEmail", null);
        if (cachedEmail == null || cachedEmail.isEmpty()) {
            cachedEmail = sharedPreferences.getString("email", null);
        }
        if (cachedEmail == null && currentUser != null) {
            cachedEmail = currentUser.getEmail();
        }
        if ((cachedName == null || cachedName.isEmpty()) && currentUser != null && currentUser.getDisplayName() != null) {
            cachedName = currentUser.getDisplayName();
        }
        if (cachedName == null || cachedName.isEmpty()) {
            cachedName = "Lynx Miner";
        }

        updateNameAndAvatar(cachedName);

        if (emailView != null && cachedEmail != null && !cachedEmail.isEmpty()) {
            emailView.setText(cachedEmail);
        }

        if (nodeUidView != null) {
            nodeUidView.setText(UserRepository.getInstance().getShortNodeHexId());
        }

        if (rawUserId != null && !rawUserId.isEmpty()) {
            String cachedCode = ReferralUtils.getCachedReferralCode(this, rawUserId);
            if (referralCodeView != null && cachedCode != null && !cachedCode.isEmpty() && !cachedCode.equals("XXXXXX")) {
                referralCodeView.setText(cachedCode);
            }
        }

        updateVerificationBadge();
        if (databaseReference != null) {
            detachProfileListener();
            profileListener = new ValueEventListener() {
                @Override
                public void onDataChange(@NonNull DataSnapshot snapshot) {
                    if (isFinishing() || isDestroyed()) return;
                    if (snapshot.exists()) {
                        String email = snapshot.child("email").getValue(String.class);
                        String userName = snapshot.child("username").getValue(String.class);
                        if (userName == null || userName.isEmpty()) {
                            userName = snapshot.child("userName").getValue(String.class);
                        }
                        if (userName == null || userName.isEmpty()) {
                            userName = snapshot.child("displayName").getValue(String.class);
                        }
                        String referralCode = snapshot.child("referralCode").getValue(String.class);

                        usernameEditCount = (int) UserDataSanitizer.getLongSafe(snapshot, "usernameEditCount", 0L);
                        autoAssignedUsername = Boolean.TRUE.equals(snapshot.child("autoAssignedUsername").getValue(Boolean.class));
                        updateUsernameLockUI();

                        UserRepository.UserProfile ru = UserRepository.getInstance().getCurrentUser();
                        if (ru != null) {
                            ru.usernameEditCount = usernameEditCount;
                            ru.autoAssignedUsername = autoAssignedUsername;
                        }

                        if (userName != null && !userName.isEmpty()) {
                            sharedPreferences.edit().putString("userName", userName).apply();
                            updateNameAndAvatar(userName);
                        }

                        if (email != null && emailView != null) {
                            emailView.setText(email);
                            sharedPreferences.edit().putString("email", email).apply();
                        }

                        if (referralCode == null || referralCode.isEmpty() || referralCode.equals("XXXXXX")) {
                            if (rawUserId != null && !rawUserId.isEmpty()) {
                                referralCode = generateReferralCode(rawUserId);
                                databaseReference.child("referralCode").setValue(referralCode);
                            }
                        }

                        if (referralCode != null && referralCodeView != null) {
                            referralCodeView.setText(referralCode);
                            ReferralUtils.saveProfileToPrefs(AccountSecurityActivity.this, rawUserId, null, email, referralCode);
                        }

                        if (pendingAutoOpenEdit) {
                            pendingAutoOpenEdit = false;
                            handleEditUsernameTap();
                        }
                    }
                }

                @Override
                public void onCancelled(@NonNull DatabaseError error) {
                    Log.w(TAG, "Failed to load profile: " + error.getMessage());
                }
            };
            databaseReference.addListenerForSingleValueEvent(profileListener);
        }
    }

    private void detachProfileListener() {
        if (databaseReference != null && profileListener != null) {
            databaseReference.removeEventListener(profileListener);
            profileListener = null;
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        updateVerificationBadge();
    }

    @Override
    protected void onDestroy() {
        detachProfileListener();
        super.onDestroy();
    }

    private void updateVerificationBadge() {
        if (editProfileVerifiedPill == null || editProfileVerifiedText == null) return;
        FirebaseUser user = FirebaseAuth.getInstance().getCurrentUser();
        if (user == null) {
            editProfileVerifiedPill.setVisibility(View.GONE);
            return;
        }

        EmailVerificationHelper.checkVerificationStatus(this, isVerified -> {
            if (isFinishing() || isDestroyed()) return;
            if (isVerified) {
                editProfileVerifiedPill.setVisibility(View.VISIBLE);
                editProfileVerifiedText.setText("Verified Node");
                editProfileVerifiedText.setTextColor(Color.parseColor("#00D4AA"));
                if (editProfileVerifiedIcon != null) {
                    editProfileVerifiedIcon.setColorFilter(Color.parseColor("#00D4AA"));
                }
                editProfileVerifiedPill.setBackgroundResource(R.drawable.bg_pill_emerald_soft);
                editProfileVerifiedPill.setOnClickListener(v -> ToastUtils.showSuccess(this, "Account verified. Verified Node active."));
            } else {
                editProfileVerifiedPill.setVisibility(View.VISIBLE);
                editProfileVerifiedText.setText("Unverified (Tap to verify)");
                editProfileVerifiedText.setTextColor(Color.parseColor("#F59E0B"));
                if (editProfileVerifiedIcon != null) {
                    editProfileVerifiedIcon.setColorFilter(Color.parseColor("#F59E0B"));
                }
                editProfileVerifiedPill.setBackgroundResource(R.drawable.bg_pill_amber_soft);
                editProfileVerifiedPill.setOnClickListener(v ->
                        EmailVerificationHelper.showVerificationDialog(this, this::updateVerificationBadge));
            }
        });
    }

    private void updateNameAndAvatar(String name) {
        if (userNameView != null && name != null) {
            userNameView.setText(name);
        }
        if (profileInitial != null && name != null && !name.isEmpty()) {
            profileInitial.setText(String.valueOf(name.charAt(0)).toUpperCase(java.util.Locale.getDefault()));
        }
    }

    private void showEditUsernameDialog() {
        if (!canEditUsername()) {
            handleEditUsernameTap();
            return;
        }
        String currentName = (userNameView != null) ? userNameView.getText().toString().trim() : "";
        String hintNote = autoAssignedUsername
                ? "Replace your auto-assigned username (leaves 1 manual change afterwards)."
                : "One-time manual change. Letters, numbers and underscores only (no spaces).";

        SwissDialogs.input(this,
                "Edit Username",
                hintNote,
                "Username",
                currentName,
                InputType.TYPE_CLASS_TEXT,
                UsernameValidator::validate,
                dialog -> {
                    EditText input = dialog.findViewById(R.id.swissInput);
                    String newName = input != null ? input.getText().toString().trim() : "";
                    if (newName.isEmpty()) return;
                    if (newName.equals(currentName)) {
                        DialogUtils.dismissSafe(dialog);
                        return;
                    }
                    if (!canEditUsername()) {
                        DialogUtils.dismissSafe(dialog);
                        handleEditUsernameTap();
                        return;
                    }

                    boolean wasAutoAssigned = autoAssignedUsername;
                    int nextEditCount = wasAutoAssigned ? usernameEditCount : (usernameEditCount + 1);

                    usernameEditCount = nextEditCount;
                    autoAssignedUsername = false;

                    sharedPreferences.edit()
                            .putString("userName", newName)
                            .putString("username", newName)
                            .apply();
                    updateNameAndAvatar(newName);
                    updateUsernameLockUI();

                    if (databaseReference != null) {
                        Map<String, Object> updates = new HashMap<>();
                        updates.put("username", newName);
                        updates.put("userName", newName);
                        updates.put("displayName", newName);
                        updates.put("usernameEditCount", nextEditCount);
                        updates.put("autoAssignedUsername", false);
                        databaseReference.updateChildren(updates);
                    }

                    if (currentUser != null) {
                        UserProfileChangeRequest profileUpdates = new UserProfileChangeRequest.Builder()
                                .setDisplayName(newName)
                                .build();
                        currentUser.updateProfile(profileUpdates);
                    }

                    UserRepository.UserProfile repoUser = UserRepository.getInstance().getCurrentUser();
                    if (repoUser != null) {
                        repoUser.username = newName;
                        repoUser.usernameEditCount = nextEditCount;
                        repoUser.autoAssignedUsername = false;
                    }

                    ToastUtils.showSuccess(this, !canEditUsername()
                            ? "Username updated (one-time change used)"
                            : "Username updated (" + getRemainingEdits() + " change left)");
                    DialogUtils.dismissSafe(dialog);
                });
    }

    private void copyNodeUid() {
        String fullHexId = UserRepository.getInstance().getNodeHexId();
        ClipboardManager clipboard = (ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
        if (clipboard == null) return;
        ClipData clip = ClipData.newPlainText("Lynx Node ID", fullHexId);
        clipboard.setPrimaryClip(clip);
        ToastUtils.showInfo(this, "Node ID copied");
    }

    private String generateReferralCode(String uid) {
        return ReferralUtils.generateReferralCode(uid);
    }

    private void copyReferralCode() {
        if (referralCodeView == null) return;
        String referralCode = referralCodeView.getText().toString();
        if (!referralCode.isEmpty() && !referralCode.equals("XXXXXX")) {
            ClipboardManager clipboard = (ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
            if (clipboard == null) return;
            try {
                clipboard.setPrimaryClip(ClipData.newPlainText("Referral Code", referralCode));
            } catch (Exception e) {
                return;
            }
            ToastUtils.showInfo(this, "Referral code copied");
        }
    }

    private void shareReferralCode() {
        String referralCode = referralCodeView != null ? referralCodeView.getText().toString() : "";
        if (referralCode.isEmpty() || referralCode.equals("XXXXXX")) {
            referralCode = rawUserId != null ? rawUserId.substring(0, Math.min(6, rawUserId.length())) : "LYNX";
        }

        String shareMessage = "Join my Lynx Squad\n"
                + "Use my invite code: " + referralCode + " to activate your account and earn +10% boost\n\n"
                + "Download the app: https://lynx.network/join?ref=" + referralCode;

        Intent shareIntent = new Intent(Intent.ACTION_SEND);
        shareIntent.setType("text/plain");
        shareIntent.putExtra(Intent.EXTRA_SUBJECT, "Lynx Mining Invitation");
        shareIntent.putExtra(Intent.EXTRA_TEXT, shareMessage);
        startActivity(Intent.createChooser(shareIntent, "Share Referral Code via"));
    }

    private void handlePasswordManagement() {
        String email = (emailView != null) ? emailView.getText().toString().trim() : "";
        if (email.isEmpty() && currentUser != null) {
            email = currentUser.getEmail();
        }

        if (email == null || email.isEmpty() || !email.contains("@")) {
            ToastUtils.showInfo(this, "No valid email found for password reset");
            return;
        }

        final String targetEmail = email;
        SwissDialogs.confirm(this,
                "Password Management",
                "Send a password reset link to:\n" + targetEmail + "?",
                "Send Reset Link",
                "Cancel",
                true,
                dialog -> {
                    DialogUtils.dismissSafe(dialog);
                    auth.sendPasswordResetEmail(targetEmail)
                            .addOnCompleteListener(task -> {
                                if (task.isSuccessful()) {
                                    ToastUtils.showInfo(AccountSecurityActivity.this, "Password reset email sent");
                                } else {
                                    String err = task.getException() != null ? task.getException().getMessage() : "Failed to send email";
                                    ToastUtils.showInfo(AccountSecurityActivity.this, err);
                                }
                            });
                });
    }

    private void confirmDeleteAccount() {
        SwissDialogs.confirm(this,
                "Delete Account",
                "Are you sure you want to delete your account? All mined tokens and node credentials will be permanently erased. This action cannot be undone.",
                "Delete",
                "Cancel",
                true,
                dialog -> {
                    DialogUtils.dismissSafe(dialog);
                    askForPasswordAndDelete();
                });
    }

    private void confirmLogout() {
        SwissDialogs.confirm(this,
                "Log Out of Node",
                "Are you sure you want to log out? Your mining node will remain securely linked to your account.",
                "Log Out",
                "Cancel",
                true,
                dialog -> {
                    DialogUtils.dismissSafe(dialog);
                    logoutUser();
                });
    }

    private void logoutUser() {
        String userId = sharedPreferences.getString("userid", "unknown_user");

        try {
            BoostManager.resetInstance();
            MiningSyncManager.resetInstance();
            MiningStreakManager.resetInstance();
            AchievementManager.resetInstance();
            Log.d(TAG, "All singleton managers reset");
        } catch (Exception e) {
            Log.e(TAG, "Error resetting managers", e);
        }

        try {
            getSharedPreferences("user_checkin_" + userId, MODE_PRIVATE).edit().clear().apply();
            getSharedPreferences("MiningSync_" + userId, MODE_PRIVATE).edit().clear().apply();
            getSharedPreferences("TokenPrefs_" + userId, MODE_PRIVATE).edit().clear().apply();
            getSharedPreferences("BoostManager_" + userId, MODE_PRIVATE).edit().clear().apply();
            getSharedPreferences("Achievements_" + userId, MODE_PRIVATE).edit().clear().apply();
            getSharedPreferences("HourlyBonus_" + userId, MODE_PRIVATE).edit().clear().apply();
            getSharedPreferences("LuckyNumber_" + userId, MODE_PRIVATE).edit().clear().apply();
            getSharedPreferences("ScratchCard_" + userId, MODE_PRIVATE).edit().clear().apply();
            getSharedPreferences("MiningStreak_" + userId, MODE_PRIVATE).edit().clear().apply();
            getSharedPreferences("TaskManager_" + userId, MODE_PRIVATE).edit().clear().apply();
            getSharedPreferences("spinPrefs_" + userId, MODE_PRIVATE).edit().clear().apply();
            getSharedPreferences("spinPrefs", MODE_PRIVATE).edit().clear().apply();
            getSharedPreferences("mining_prefs", MODE_PRIVATE).edit().clear().apply();

            sharedPreferences.edit().clear().apply();

            try {
                ReferralUtils.clearUserPrefs(AccountSecurityActivity.this, userId);
            } catch (Exception ignored) {
            }

            Log.d(TAG, "All user preferences cleared for logout");
        } catch (Exception e) {
            Log.e(TAG, "Error clearing preferences", e);
        }

        SessionManager.getInstance(AccountSecurityActivity.this).performLogout(AccountSecurityActivity.this);
    }

    private void askForPasswordAndDelete() {
        if (currentUser == null) {
            ToastUtils.showInfo(this, "Error: No user logged in");
            return;
        }

        if (!hasProvider("password") && (hasProvider("google.com") || hasProvider("facebook.com"))) {
            deleteAccount(null);
            return;
        }

        SwissDialogs.password(this,
                "Confirm Password",
                "Enter your password to confirm account deletion.",
                "Password",
                value -> (value == null || value.trim().isEmpty()) ? "Password required" : null,
                dialog -> {
                    String password = ((TextView) dialog.findViewById(R.id.swissInput))
                            .getText().toString().trim();
                    DialogUtils.dismissSafe(dialog);
                    if (!password.isEmpty()) {
                        deleteAccount(password);
                    } else {
                        ToastUtils.showInfo(AccountSecurityActivity.this, "Password required");
                    }
                });
    }

    private void deleteAccount(String password) {
        if (currentUser == null || databaseReference == null) {
            ToastUtils.showInfo(this, "Error: No user logged in");
            return;
        }

        if (password == null && hasProvider("google.com")) {
            com.google.android.gms.auth.api.signin.GoogleSignInOptions gso =
                    new com.google.android.gms.auth.api.signin.GoogleSignInOptions.Builder(
                            com.google.android.gms.auth.api.signin.GoogleSignInOptions.DEFAULT_SIGN_IN)
                            .requestIdToken(getString(R.string.default_web_client_id))
                            .requestEmail()
                            .build();
            GoogleSignIn.getClient(this, gso).silentSignIn().addOnCompleteListener(this, t -> {
                GoogleSignInAccount acc = t.isSuccessful() ? t.getResult() : null;
                if (acc == null || acc.getIdToken() == null) {
                    ToastUtils.showInfo(this, "Please log out, sign in with Google again, then retry.");
                    return;
                }
                reauthenticateAndDelete(GoogleAuthProvider.getCredential(acc.getIdToken(), null));
            });
            return;
        }

        AuthCredential credential = null;
        if (password != null) {
            credential = EmailAuthProvider.getCredential(currentUser.getEmail(), password);
        } else if (hasProvider("facebook.com")) {
            credential = FacebookAuthProvider.getCredential(currentUser.getUid());
        }

        if (credential == null) {
            ToastUtils.showInfo(this, "Failed to authenticate. Please log in again and retry.");
            return;
        }

        reauthenticateAndDelete(credential);
    }

    private void reauthenticateAndDelete(AuthCredential credential) {
        currentUser.reauthenticate(credential).addOnCompleteListener(authTask -> {
            if (authTask.isSuccessful()) {
                performAccountDeletion();
            } else {
                ToastUtils.showInfo(AccountSecurityActivity.this, password_or_google(authTask.getException()));
            }
        });
    }

    private String password_or_google(Exception e) {
        if (e instanceof com.google.firebase.FirebaseNetworkException) return "No connection. Try again.";
        return hasProvider("password") ? "Wrong password. Please try again."
                : "Couldn't confirm your account. Log out, sign in again, then retry.";
    }

    private boolean hasProvider(String id) {
        if (currentUser == null) return false;
        for (com.google.firebase.auth.UserInfo info : currentUser.getProviderData()) {
            if (id.equals(info.getProviderId())) return true;
        }
        return false;
    }

    private void performAccountDeletion() {
        currentUser.delete().addOnCompleteListener(task1 -> {
            if (task1.isSuccessful()) {
                clearAppData();
            } else {
                String errMsg = task1.getException() != null ? task1.getException().getMessage() : "Unknown error";
                ToastUtils.showInfo(AccountSecurityActivity.this, "Failed to delete account: " + errMsg);
            }
        });
    }

    private void clearAppData() {
        String uid = sharedPreferences.getString("userid", null);
        SharedPreferences.Editor editor = sharedPreferences.edit();
        editor.clear();
        editor.apply();

        try {
            if (uid != null) {
                ReferralUtils.clearUserPrefs(AccountSecurityActivity.this, uid);
            } else {
                ReferralUtils.clearCurrentUserPrefs(AccountSecurityActivity.this);
            }
        } catch (Exception ignored) {
        }

        ToastUtils.showInfo(AccountSecurityActivity.this, "Account deleted successfully");
        SessionManager.getInstance(AccountSecurityActivity.this).performLogout(AccountSecurityActivity.this);
    }
}
