package network.lynx.app;

import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.DialogInterface;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Color;
import android.os.Build;
import android.os.Bundle;
import android.util.Log;
import android.view.View;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.appcompat.app.AlertDialog;
import androidx.appcompat.app.AppCompatActivity;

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

public class ProfileEditActivity extends AppCompatActivity {

    private static final String TAG = "ProfileEditActivity";

    private TextView emailView, referralCodeView, userNameView, profileInitial, nodeUidView, deviceSessionText;
    private TextView editProfileVerifiedText;
    private ImageView editProfileVerifiedIcon;
    private LinearLayout editProfileVerifiedPill;
    private ImageView backButton, editUsernameBtn;
    private View backNavContainer, copyUidBtn, shareReferralBtn, passwordSettingRow;
    private View copyReferralButton, deleteAccountButton, logoutButton;

    private DatabaseReference databaseReference;
    private FirebaseAuth auth;
    private FirebaseUser currentUser;
    private SharedPreferences sharedPreferences;

    private String rawUserId = "";

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_profile_edit);

        // Initialize Firebase
        auth = FirebaseAuth.getInstance();
        currentUser = auth.getCurrentUser();
        sharedPreferences = getSharedPreferences("userData", MODE_PRIVATE);

        // Get user ID from shared preferences or FirebaseUser
        rawUserId = sharedPreferences.getString("userid", null);
        if ((rawUserId == null || rawUserId.isEmpty()) && currentUser != null) {
            rawUserId = currentUser.getUid();
        }

        if (currentUser != null && rawUserId != null && !rawUserId.isEmpty()) {
            databaseReference = FirebaseDatabase.getInstance().getReference("users").child(rawUserId);
        }

        // Initialize UI components
        emailView = findViewById(R.id.email_view);
        userNameView = findViewById(R.id.userNameView);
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

        // Populate device information
        setupDeviceInfo();

        // Load user data
        loadUserProfile();

        // Set up click listeners
        View.OnClickListener backClick = v -> finish();
        if (backButton != null) backButton.setOnClickListener(backClick);
        if (backNavContainer != null) backNavContainer.setOnClickListener(backClick);

        if (editUsernameBtn != null) {
            editUsernameBtn.setOnClickListener(v -> showEditUsernameDialog());
        }
        if (userNameView != null) {
            userNameView.setOnClickListener(v -> showEditUsernameDialog());
        }

        if (copyUidBtn != null) {
            copyUidBtn.setOnClickListener(v -> copyNodeUid());
        }
        if (nodeUidView != null) {
            nodeUidView.setOnClickListener(v -> copyNodeUid());
        }

        if (copyReferralButton != null) {
            copyReferralButton.setOnClickListener(v -> copyReferralCode());
        }

        if (shareReferralBtn != null) {
            shareReferralBtn.setOnClickListener(v -> shareReferralCode());
        }

        if (passwordSettingRow != null) {
            passwordSettingRow.setOnClickListener(v -> handlePasswordManagement());
        }

        if (deleteAccountButton != null) {
            deleteAccountButton.setOnClickListener(v -> confirmDeleteAccount());
        }

        if (logoutButton != null) {
            logoutButton.setOnClickListener(v -> confirmLogout());
        }
    }

    private void setupDeviceInfo() {
        if (deviceSessionText != null) {
            String manufacturer = Build.MANUFACTURER;
            String model = Build.MODEL;
            String deviceName;
            if (model.toLowerCase().startsWith(manufacturer.toLowerCase())) {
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

    // Fetch user profile data from Firebase & SharedPreferences
    private void loadUserProfile() {
        // Fast local load from SharedPreferences
        String cachedName = sharedPreferences.getString("userName", null);
        String cachedEmail = sharedPreferences.getString("userEmail", null);
        if (cachedEmail == null || cachedEmail.isEmpty()) {
            cachedEmail = sharedPreferences.getString("email", null);
        }
        if (cachedEmail == null && currentUser != null) {
            cachedEmail = currentUser.getEmail();
        }

        if (cachedName == null && currentUser != null && currentUser.getDisplayName() != null) {
            cachedName = currentUser.getDisplayName();
        }
        if (cachedName == null || cachedName.isEmpty()) {
            cachedName = "Lynx Miner";
        }

        updateNameAndAvatar(cachedName);

        if (emailView != null && cachedEmail != null && !cachedEmail.isEmpty()) {
            emailView.setText(cachedEmail);
        }

        // Node ID: single source of truth is UserRepository.getShortNodeHexId() (NodeIdUtils
        // SHA-256 hash of the uid) - same value shown on Home & Profile, never the raw uid.
        if (nodeUidView != null) {
            nodeUidView.setText(UserRepository.getInstance().getShortNodeHexId());
        }

        if (rawUserId != null && !rawUserId.isEmpty()) {
            // Cached referral code
            String cachedCode = ReferralUtils.getCachedReferralCode(this, rawUserId);
            if (referralCodeView != null && cachedCode != null && !cachedCode.isEmpty() && !cachedCode.equals("XXXXXX")) {
                referralCodeView.setText(cachedCode);
            }
        }

        // Firebase Realtime DB fetch
        updateVerificationBadge();
        if (databaseReference != null) {
            databaseReference.addListenerForSingleValueEvent(new ValueEventListener() {
                @Override
                public void onDataChange(@NonNull DataSnapshot snapshot) {
                    if (snapshot.exists()) {
                        String email = snapshot.child("email").getValue(String.class);
                        String userName = snapshot.child("userName").getValue(String.class);
                        if (userName == null || userName.isEmpty()) {
                            userName = snapshot.child("displayName").getValue(String.class);
                        }
                        String referralCode = snapshot.child("referralCode").getValue(String.class);

                        if (userName != null && !userName.isEmpty()) {
                            sharedPreferences.edit().putString("userName", userName).apply();
                            updateNameAndAvatar(userName);
                        }

                        if (email != null && emailView != null) {
                            emailView.setText(email);
                            sharedPreferences.edit().putString("email", email).apply();
                        }

                        // If referral code is null or placeholder, generate a new one
                        if (referralCode == null || referralCode.isEmpty() || referralCode.equals("XXXXXX")) {
                            if (rawUserId != null && !rawUserId.isEmpty()) {
                                referralCode = generateReferralCode(rawUserId);
                                databaseReference.child("referralCode").setValue(referralCode);
                            }
                        }

                        if (referralCode != null && referralCodeView != null) {
                            referralCodeView.setText(referralCode);
                            ReferralUtils.saveProfileToPrefs(ProfileEditActivity.this, rawUserId, null, email, referralCode);
                        }
                    }
                }

                @Override
                public void onCancelled(@NonNull DatabaseError error) {
                    Log.w(TAG, "Failed to load profile: " + error.getMessage());
                }
            });
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        updateVerificationBadge();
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
                editProfileVerifiedPill.setOnClickListener(v -> ToastUtils.showSuccess(this, "Account verified! Verified Node active."));
            } else {
                editProfileVerifiedPill.setVisibility(View.VISIBLE);
                editProfileVerifiedText.setText("Unverified (Tap to verify)");
                editProfileVerifiedText.setTextColor(Color.parseColor("#F59E0B"));
                if (editProfileVerifiedIcon != null) {
                    editProfileVerifiedIcon.setColorFilter(Color.parseColor("#F59E0B"));
                }
                editProfileVerifiedPill.setBackgroundResource(R.drawable.bg_pill_amber_soft);
                editProfileVerifiedPill.setOnClickListener(v -> {
                    EmailVerificationHelper.showVerificationDialog(this, this::updateVerificationBadge);
                });
            }
        });
    }

    private void updateNameAndAvatar(String name) {
        if (userNameView != null && name != null) {
            userNameView.setText(name);
        }
        if (profileInitial != null && name != null && !name.isEmpty()) {
            profileInitial.setText(String.valueOf(name.charAt(0)).toUpperCase());
        }
    }

    private void showEditUsernameDialog() {
        String currentName = (userNameView != null) ? userNameView.getText().toString() : "";
        SwissDialogs.input(this,
                "Edit Display Name",
                "Letters, numbers and underscores only (no spaces).",
                "Username",
                currentName,
                android.text.InputType.TYPE_CLASS_TEXT,
                UsernameValidator::validate,
                dialog -> {
                    String newName = ((android.widget.EditText) dialog.findViewById(R.id.swissInput))
                            .getText().toString().trim();

                    sharedPreferences.edit().putString("userName", newName).apply();
                    sharedPreferences.edit().putString("username", newName).apply();
                    updateNameAndAvatar(newName);

                    if (databaseReference != null) {
                        databaseReference.child("userName").setValue(newName);
                        databaseReference.child("displayName").setValue(newName);
                        databaseReference.child("username").setValue(newName);
                    }

                    if (currentUser != null) {
                        UserProfileChangeRequest profileUpdates = new UserProfileChangeRequest.Builder()
                                .setDisplayName(newName)
                                .build();
                        currentUser.updateProfile(profileUpdates);
                    }

                    UserRepository.UserProfile repoUser = UserRepository.getInstance().getCurrentUser();
                    if (repoUser != null) repoUser.username = newName;

                    ToastUtils.showInfo(this, "Username updated");
                    DialogUtils.dismissSafe(dialog);
                });
    }

    private void copyNodeUid() {
        // Copies the exact same full "0x"+40-hex Node ID shown on Home & Profile -
        // never the raw Firebase uid.
        String fullHexId = UserRepository.getInstance().getNodeHexId();
        ClipboardManager clipboard = (ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
        if (clipboard == null) return;
        ClipData clip = ClipData.newPlainText("Lynx Node ID", fullHexId);
        clipboard.setPrimaryClip(clip);
        ToastUtils.showInfo(this, "Node ID copied");
    }

    private String generateReferralCode(String uid) {
        if (uid == null || uid.isEmpty()) {
            return "LYNX" + System.currentTimeMillis() % 10000;
        }
        try {
            String encoded = android.util.Base64.encodeToString(uid.getBytes(), android.util.Base64.NO_WRAP);
            String code = encoded.replaceAll("[^A-Za-z0-9]", "").toUpperCase();
            if (code.length() >= 6) {
                return code.substring(0, 6);
            } else {
                return code + uid.hashCode() % 1000;
            }
        } catch (Exception e) {
            return "LYX" + Math.abs(uid.hashCode() % 100000);
        }
    }

    private void copyReferralCode() {
        String referralCode = referralCodeView.getText().toString();
        if (!referralCode.isEmpty() && !referralCode.equals("XXXXXX")) {
            ClipboardManager clipboard = (ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
            ClipData clip = ClipData.newPlainText("Referral Code", referralCode);
            clipboard.setPrimaryClip(clip);
            ToastUtils.showInfo(this, "Referral code copied!");
        }
    }

    private void shareReferralCode() {
        String referralCode = referralCodeView.getText().toString();
        if (referralCode.isEmpty() || referralCode.equals("XXXXXX")) {
            referralCode = rawUserId != null ? rawUserId.substring(0, Math.min(6, rawUserId.length())) : "LYNX";
        }

        String shareMessage = "Join my Lynx Squad!\n"
                + "Use my invite code: " + referralCode + " to activate your account and earn +10% boost!\n\n"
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
                                    ToastUtils.showInfo(ProfileEditActivity.this, "Password reset email sent!");
                                } else {
                                    String err = task.getException() != null ? task.getException().getMessage() : "Failed to send email";
                                    ToastUtils.showInfo(ProfileEditActivity.this, err);
                                }
                            });
                });
    }

    // Confirm account deletion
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

    // Confirm logout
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

        // Reset all singleton manager instances to prevent data leaks
        try {
            BoostManager.resetInstance();
            MiningSyncManager.resetInstance();
            MiningStreakManager.resetInstance();
            AchievementManager.resetInstance();
            HourlyBonusManager.resetInstance();
            FirebaseManager.resetInstance();
            Log.d(TAG, "All singleton managers reset");
        } catch (Exception e) {
            Log.e(TAG, "Error resetting managers", e);
        }

        // Clear ALL user-related SharedPreferences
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
                ReferralUtils.clearUserPrefs(ProfileEditActivity.this, userId);
            } catch (Exception ignored) {
            }

            Log.d(TAG, "All user preferences cleared for logout");
        } catch (Exception e) {
            Log.e(TAG, "Error clearing preferences", e);
        }

        // Sign out from Firebase and end SessionManager session with unified single navigation
        SessionManager.getInstance(ProfileEditActivity.this).performLogout(ProfileEditActivity.this);
    }

    // Show an input dialog to get the user's password
    private void askForPasswordAndDelete() {
        if (currentUser == null) {
            ToastUtils.showInfo(this, "Error: No user logged in");
            return;
        }

        // If user signed in with Google or Facebook, no password is required
        if (currentUser.getProviderData().size() > 1) {
            String providerId = currentUser.getProviderData().get(1).getProviderId();
            if (providerId.equals("google.com") || providerId.equals("facebook.com")) {
                deleteAccount(null); // Skip password entry
                return;
            }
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
                        ToastUtils.showInfo(ProfileEditActivity.this, "Password required");
                    }
                });
    }

    // Delete user account with proper re-authentication
    private void deleteAccount(String password) {
        if (currentUser == null || databaseReference == null) {
            ToastUtils.showInfo(this, "Error: No user logged in");
            return;
        }

        AuthCredential credential = null;
        if (password != null) {
            credential = EmailAuthProvider.getCredential(currentUser.getEmail(), password);
        } else if (currentUser.getProviderData().size() > 1 && currentUser.getProviderData().get(1).getProviderId().equals("google.com")) {
            GoogleSignInAccount account = GoogleSignIn.getLastSignedInAccount(this);
            if (account != null) {
                credential = GoogleAuthProvider.getCredential(account.getIdToken(), null);
            }
        } else if (currentUser.getProviderData().size() > 1 && currentUser.getProviderData().get(1).getProviderId().equals("facebook.com")) {
            credential = FacebookAuthProvider.getCredential(currentUser.getUid());
        }

        // Account deletion must NEVER proceed without a successfully reauthenticated
        // credential. Previously, a null credential was only blocked when `password != null`,
        // so a social-login user with no cached GoogleSignInAccount/mismatched provider index
        // fell straight through to performAccountDeletion() with zero reauthentication.
        if (credential == null) {
            ToastUtils.showInfo(this, "Failed to authenticate. Please log in again and retry.");
            return;
        }

        currentUser.reauthenticate(credential).addOnCompleteListener(authTask -> {
            if (authTask.isSuccessful()) {
                performAccountDeletion();
            } else {
                ToastUtils.showInfo(ProfileEditActivity.this, "Re-authentication failed. Please check your password.");
            }
        });
    }

    private void performAccountDeletion() {
        databaseReference.removeValue().addOnCompleteListener(task -> {
            if (task.isSuccessful()) {
                currentUser.delete().addOnCompleteListener(task1 -> {
                    if (task1.isSuccessful()) {
                        clearAppData();
                    } else {
                        String errMsg = task1.getException() != null ? task1.getException().getMessage() : "Unknown error";
                        ToastUtils.showInfo(ProfileEditActivity.this, "Failed to delete account: " + errMsg);
                    }
                });
            } else {
                ToastUtils.showInfo(ProfileEditActivity.this, "Failed to delete user data");
            }
        });
    }

    // Clear shared preferences and redirect to login
    private void clearAppData() {
        SharedPreferences.Editor editor = sharedPreferences.edit();
        editor.clear();
        editor.apply();

        try {
            String uid = sharedPreferences.getString("userid", null);
            if (uid != null) {
                ReferralUtils.clearUserPrefs(ProfileEditActivity.this, uid);
            } else {
                ReferralUtils.clearCurrentUserPrefs(ProfileEditActivity.this);
            }
        } catch (Exception ignored) {
        }

        ToastUtils.showInfo(ProfileEditActivity.this, "Account deleted successfully");
        SessionManager.getInstance(ProfileEditActivity.this).performLogout(ProfileEditActivity.this);
    }
}
