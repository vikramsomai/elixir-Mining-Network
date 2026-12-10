package network.lynx.app;

import static android.content.ContentValues.TAG;

import android.annotation.SuppressLint;
import androidx.appcompat.app.AlertDialog;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.res.Configuration;
import android.graphics.Color;
import android.graphics.drawable.ColorDrawable;
import android.os.Bundle;
import android.text.TextUtils;
import android.text.method.HideReturnsTransformationMethod;
import android.text.method.PasswordTransformationMethod;
import android.util.Log;
import android.util.Patterns;
import android.view.LayoutInflater;
import android.view.View;
import android.widget.Button;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.ProgressBar;
import android.widget.TextView;
import android.widget.Toast;

import androidx.activity.EdgeToEdge;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.graphics.Insets;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowInsetsCompat;
import androidx.core.view.WindowInsetsControllerCompat;
import androidx.core.content.ContextCompat;

import com.google.android.gms.auth.api.signin.GoogleSignIn;
import com.google.android.gms.auth.api.signin.GoogleSignInAccount;
import com.google.android.gms.auth.api.signin.GoogleSignInClient;
import com.google.android.gms.auth.api.signin.GoogleSignInOptions;
import com.google.android.gms.common.api.ApiException;
import com.google.android.gms.tasks.Task;
import com.google.android.material.card.MaterialCardView;
import com.google.firebase.auth.AuthCredential;
import com.google.firebase.auth.AuthResult;
import com.google.firebase.auth.FirebaseAuth;
import com.google.firebase.auth.FirebaseUser;
import com.google.firebase.auth.GoogleAuthProvider;
import com.google.firebase.auth.UserInfo;
import com.google.firebase.database.*;

import java.util.HashMap;
import java.util.Map;

public class LoginActivity extends AppCompatActivity {

    TextView login;
    EditText emailBox, password;
    FirebaseAuth mAuth;
    View loginBtn, googleSignInBtn; // Changed from MaterialCardView to View for flexibility
    GoogleSignInClient googleSignInClient;
    DatabaseReference databaseReference;
    FirebaseDatabase database;

    private static final int RC_SIGN_IN = 9001;

    @SuppressLint("MissingInflatedId")
    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_login);
        OfflineGate.attach(this);
        try {
            EdgeToEdge.enable(this);
        } catch (Throwable ignored) {}

        // Pad content below the status bar so headers/inputs never collide with it.
        View mainView = findViewById(R.id.main);
        if (mainView != null) {
            ViewCompat.setOnApplyWindowInsetsListener(mainView, (v, insets) -> {
                Insets status = insets.getInsets(WindowInsetsCompat.Type.statusBars());
                // Bottom: clear the navigation bar, or the keyboard while it is open, so the
                // (scrollable) form can always be scrolled into view.
                Insets nav = insets.getInsets(WindowInsetsCompat.Type.navigationBars());
                Insets ime = insets.getInsets(WindowInsetsCompat.Type.ime());
                v.setPadding(v.getPaddingLeft(), status.top, v.getPaddingRight(), Math.max(nav.bottom, ime.bottom));
                return insets;
            });
        }

        mAuth = FirebaseAuth.getInstance();
        database = FirebaseDatabase.getInstance();

        SharedPreferences prefs = getSharedPreferences("userData", MODE_PRIVATE);
        String userId = prefs.getString("userid", null);

        // Check both local preference AND Firebase authentication state to prevent stale session redirect loop
        boolean forceShowLogin = getIntent().getBooleanExtra("force_show_login", false);
        if (!forceShowLogin && userId != null && mAuth.getCurrentUser() != null) {
            // Accounts created via SignupActivity never got a SessionManager session, so Splash
            // routed them here on every cold start. Create it once so Splash goes straight to Main.
            SessionManager sessionManager = SessionManager.getInstance(this);
            if (sessionManager.getUserId() == null) {
                FirebaseUser fu = mAuth.getCurrentUser();
                sessionManager.createSession(fu.getUid(), fu.getEmail(), fu.getDisplayName(),
                        generateReferralCode(fu.getUid()));
            }
            startActivity(new Intent(LoginActivity.this, MainActivity.class));
            finish();
            return;
        } else if (mAuth.getCurrentUser() == null) {
            // Firebase user is null - ensure stale local sessions are completely cleared
            prefs.edit().clear().apply();
        }

        // Init views
        emailBox = findViewById(R.id.email);
        password = findViewById(R.id.password);
        loginBtn = findViewById(R.id.loginbtn);
        googleSignInBtn = findViewById(R.id.googleSignUpBtn);
        ExternalLinkHelper.linkLegalText(findViewById(R.id.googleLegalNote));
        login = findViewById(R.id.loginid);

        // Password visibility toggle
        ImageView passwordToggle = findViewById(R.id.passwordToggle);
        if (passwordToggle != null && password != null) {
            passwordToggle.setOnClickListener(v -> {
                if (password.getTransformationMethod() instanceof PasswordTransformationMethod) {
                    password.setTransformationMethod(HideReturnsTransformationMethod.getInstance());
                    passwordToggle.setImageResource(R.drawable.ic_visibility);
                } else {
                    password.setTransformationMethod(PasswordTransformationMethod.getInstance());
                    passwordToggle.setImageResource(R.drawable.ic_visibility_off);
                }
                password.setSelection(password.getText().length());
            });
        }

        // Dynamic container & icon focus highlighting
        setupInputFocus(findViewById(R.id.emailContainer), emailBox, findViewById(R.id.emailIcon));
        setupInputFocus(findViewById(R.id.passwordContainer), password, findViewById(R.id.passwordIcon));

        // Forgot Password
        TextView forgotPassword = findViewById(R.id.forgotPassword);
        if (forgotPassword != null) {
            forgotPassword.setOnClickListener(v -> showForgotPasswordDialog());
        }

        // Setup Google Sign-In
        GoogleSignInOptions gso = new GoogleSignInOptions.Builder(GoogleSignInOptions.DEFAULT_SIGN_IN)
                .requestIdToken(getString(R.string.default_web_client_id))
                .requestEmail()
                .build();

        googleSignInClient = GoogleSignIn.getClient(this, gso);

        googleSignInBtn.setOnClickListener(view -> signInWithGoogle());

        loginBtn.setOnClickListener(view -> {
            String email = emailBox.getText().toString().trim();
            String pass = password.getText().toString().trim();

            if (TextUtils.isEmpty(email)) {
                emailBox.setError("Please enter your email");
                return;
            }
            if (!Patterns.EMAIL_ADDRESS.matcher(email).matches()) {
                emailBox.setError("Enter a valid email address");
                return;
            }
            if (TextUtils.isEmpty(pass)) {
                password.setError("Please enter your password");
                return;
            }

            loginBtn.setEnabled(false);

            mAuth.signInWithEmailAndPassword(email, pass)
                    .addOnCompleteListener(task -> {
                        loginBtn.setEnabled(true);
                        if (task.isSuccessful()) {
                            FirebaseUser user = mAuth.getCurrentUser();
                            if (user != null) {
                                saveUserData(user);
                                startActivity(new Intent(LoginActivity.this, MainActivity.class));
                                finish();
                            }
                        } else {
                            ToastUtils.showError(this, AuthErrors.forLogin(task.getException()));
                        }
                    });
        });

        login.setOnClickListener(view -> {
            startActivity(new Intent(LoginActivity.this, SignupActivity.class));
        });
    }

    @Override
    protected void onResume() {
        super.onResume();
        enforceStatusBarIconPolarity();
    }

    /**
     * Enforce light/dark status bar icons based on current night mode so icons
     * always contrast against the (transparent) status bar background.
     */
    private void enforceStatusBarIconPolarity() {
        if (android.os.Build.VERSION.SDK_INT < android.os.Build.VERSION_CODES.R) {
            return;
        }
        WindowInsetsControllerCompat controller =
                ViewCompat.getWindowInsetsController(getWindow().getDecorView());
        if (controller == null) {
            return;
        }
        boolean isNightMode =
                (getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK)
                        == Configuration.UI_MODE_NIGHT_YES;
        controller.setAppearanceLightStatusBars(!isNightMode);
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
    }

    private void setupInputFocus(View container, EditText editText, ImageView icon) {
        if (container == null || editText == null) return;
        editText.setOnFocusChangeListener((v, hasFocus) -> {
            container.setSelected(hasFocus);
            container.setActivated(hasFocus);
            if (icon != null) {
                icon.setImageTintList(ContextCompat.getColorStateList(this,
                        hasFocus ? R.color.colorPrimary : R.color.textTertiary));
            }
        });
    }

    private void showForgotPasswordDialog() {
        MaterialAlertDialogBuilder builder = new MaterialAlertDialogBuilder(this);
        View dialogView = LayoutInflater.from(this).inflate(R.layout.dialog_forgot_password, null);
        builder.setView(dialogView);

        AlertDialog dialog = builder.create();
        if (dialog.getWindow() != null) {
            dialog.getWindow().setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
        }

        EditText etEmail = dialogView.findViewById(R.id.etResetEmail);
        View container = dialogView.findViewById(R.id.resetEmailContainer);
        ImageView emailIcon = dialogView.findViewById(R.id.resetEmailIcon);
        TextView tvStatus = dialogView.findViewById(R.id.tvResetStatus);
        Button btnCancel = dialogView.findViewById(R.id.btnCancelReset);
        Button btnSend = dialogView.findViewById(R.id.btnSendReset);
        ImageView btnClose = dialogView.findViewById(R.id.btnCloseDialog);
        ProgressBar progressBar = dialogView.findViewById(R.id.progressBarReset);

        // Pre-fill with login email if user already entered something
        String currentEmail = emailBox != null ? emailBox.getText().toString().trim() : "";
        if (!TextUtils.isEmpty(currentEmail)) {
            etEmail.setText(currentEmail);
            etEmail.setSelection(currentEmail.length());
        }

        setupInputFocus(container, etEmail, emailIcon);

        if (btnClose != null) btnClose.setOnClickListener(v -> DialogUtils.dismissSafe(dialog));
        if (btnCancel != null) btnCancel.setOnClickListener(v -> DialogUtils.dismissSafe(dialog));

        if (btnSend != null) {
            btnSend.setOnClickListener(v -> {
                String email = etEmail.getText().toString().trim();

                if (TextUtils.isEmpty(email)) {
                    if (tvStatus != null) {
                        tvStatus.setText("Please enter your registered email address.");
                        tvStatus.setVisibility(View.VISIBLE);
                    }
                    etEmail.requestFocus();
                    return;
                }

                if (!Patterns.EMAIL_ADDRESS.matcher(email).matches()) {
                    if (tvStatus != null) {
                        tvStatus.setText("Please enter a valid email address.");
                        tvStatus.setVisibility(View.VISIBLE);
                    }
                    etEmail.requestFocus();
                    return;
                }

                if (tvStatus != null) tvStatus.setVisibility(View.GONE);
                btnSend.setEnabled(false);
                if (btnCancel != null) btnCancel.setEnabled(false);
                if (progressBar != null) progressBar.setVisibility(View.VISIBLE);

                mAuth.sendPasswordResetEmail(email)
                        .addOnCompleteListener(task -> {
                            if (progressBar != null) progressBar.setVisibility(View.GONE);
                            btnSend.setEnabled(true);
                            if (btnCancel != null) btnCancel.setEnabled(true);

                            if (task.isSuccessful()) {
                                ToastUtils.showSuccess(LoginActivity.this, "Password reset link sent to " + email);
                                DialogUtils.dismissSafe(dialog);
                            } else {
                                String errorMsg = "Failed to send reset email. Please try again.";
                                if (task.getException() != null && task.getException().getMessage() != null) {
                                    String ex = task.getException().getMessage();
                                    if (ex.contains("no user record") || ex.contains("user-not-found")) {
                                        errorMsg = "No account found with this email.";
                                    } else if (ex.contains("badly formatted")) {
                                        errorMsg = "Invalid email format.";
                                    } else if (ex.contains("network")) {
                                        errorMsg = "Network error. Please check your connection.";
                                    } else {
                                        errorMsg = ex;
                                    }
                                }
                                if (tvStatus != null) {
                                    tvStatus.setText(errorMsg);
                                    tvStatus.setVisibility(View.VISIBLE);
                                }
                                ToastUtils.showError(LoginActivity.this, errorMsg);
                            }
                        });
            });
        }

        DialogUtils.showSafe(dialog);
    }

    private void signInWithGoogle() {
        // Clear any remembered account first so the account picker always shows (otherwise
        // the last Google account is reused silently and you can't switch accounts).
        googleSignInBtn.setEnabled(false);
        googleSignInClient.signOut().addOnCompleteListener(this, t -> {
            googleSignInBtn.setEnabled(true);
            startActivityForResult(googleSignInClient.getSignInIntent(), RC_SIGN_IN);
        });
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, @Nullable Intent data) {
        super.onActivityResult(requestCode, resultCode, data);

        if (requestCode == RC_SIGN_IN) {
            // BUG FIX: Add null check for data
            if (data == null) {
                // The account picker was dismissed: nothing to report.
                Log.w(TAG, "Google Sign-in returned null data");
                return;
            }
            Task<GoogleSignInAccount> task = GoogleSignIn.getSignedInAccountFromIntent(data);
            handleSignInResult(task);
        }
    }

    private void handleSignInResult(Task<GoogleSignInAccount> completedTask) {
        try {
            GoogleSignInAccount account = completedTask.getResult(ApiException.class);
            if (account != null) {
                firebaseAuthWithGoogle(account);
            }
        } catch (ApiException e) {
            Log.w(TAG, "Google sign in failed", e);
            // 12501 = the user closed the account picker: not an error worth a toast.
            if (e.getStatusCode() == 12501) return;
            ToastUtils.showInfo(this, e.getStatusCode() == 7
                    ? "No connection. Check your internet and try again."
                    : "Google sign-in failed (code " + e.getStatusCode() + "). Please try again.");
        }
    }

    private void firebaseAuthWithGoogle(GoogleSignInAccount account) {
        if (account == null || account.getIdToken() == null) {
            Log.e(TAG, "Google Account or ID Token is null");
            ToastUtils.showError(this, "Google Sign-in failed: Invalid account token");
            return;
        }

        AuthCredential credential = GoogleAuthProvider.getCredential(account.getIdToken(), null);

        mAuth.signInWithCredential(credential).addOnCompleteListener(this, task -> {
            if (task.isSuccessful()) {
                FirebaseUser user = mAuth.getCurrentUser();
                updateUI(user);
            } else {
                Log.e("FirebaseAuth", "Firebase sign-in failed", task.getException());
                ToastUtils.showError(this, AuthErrors.forLogin(task.getException()));
            }
        });
    }

    private void updateUI(FirebaseUser user) {
        if (user == null) {
//            Toast.makeText(this, "User is null!", Toast.LENGTH_SHORT).show();
            return;
        }

        String id = user.getUid();
        String email = user.getEmail();
        String displayName = getDisplayName(user);
        String profilePicUrl = (user.getPhotoUrl() != null) ? user.getPhotoUrl().toString() : "";
        String referralCode = generateReferralCode(id);

        databaseReference = database.getReference("users").child(id);

        databaseReference.addListenerForSingleValueEvent(new ValueEventListener() {
            @Override
            public void onDataChange(@NonNull DataSnapshot snapshot) {
                saveUserData(user);

                if (snapshot.exists()) {
                    // Existing user
                    startActivity(new Intent(LoginActivity.this, MainActivity.class));
                    // Without finish() Login stayed under MainActivity; Back returned to it.
                    finish();
                } else {
                    // New user, store info and go to ReferralActivity
                    Map<String, Object> updates = new HashMap<>();
                    String effectiveUsername = displayName;
                    if (TextUtils.isEmpty(effectiveUsername)) {
                        effectiveUsername = UserRepository.generateFallbackUsername(email, id);
                    }
                    final String finalUsername = effectiveUsername;
                    updates.put("username", finalUsername);
                    updates.put("usernameEditCount", 0);
                    updates.put("autoAssignedUsername", true);
                    updates.put("email", email);
                    updates.put("profilePicUrl",profilePicUrl);
                    updates.put("referralCode", referralCode);

                    databaseReference.updateChildren(updates).addOnCompleteListener(task -> {
                        if (task.isSuccessful()) {
                            Intent intent = new Intent(LoginActivity.this, ReferralActivity.class);
                            intent.putExtra("email", email);
                            intent.putExtra("username", finalUsername);
                            intent.putExtra("profilePicUrl", profilePicUrl);
                            intent.putExtra("userid", id);
                            startActivity(intent);
                            finish();
                        } else {
                            ToastUtils.showInfo(LoginActivity.this, "Failed to save new user info.");
                        }
                    });
                }
            }

            @Override
            public void onCancelled(@NonNull DatabaseError error) {
                // Previously silent: the user was signed in but left on the login screen with
                // no feedback. Sign out so the next attempt starts clean, and tell them.
                Log.e(TAG, "Profile lookup failed: " + error.getMessage());
                mAuth.signOut();
                if (isFinishing() || isDestroyed()) return;
                ToastUtils.showError(LoginActivity.this, "Sign-in failed. Please try again.");
            }
        });
    }

    private void saveUserData(FirebaseUser user) {
        SharedPreferences prefs = getSharedPreferences("userData", MODE_PRIVATE);

        // FIX: Check if this is a different user - clear old cached data
        String oldUserId = prefs.getString("userid", null);
        String newUserId = user.getUid();

        if (oldUserId != null && !oldUserId.equals(newUserId)) {
            // Different user logging in - clear ALL old user data
            Log.d(TAG, "Different user detected. Clearing old user data. Old: " + oldUserId + ", New: " + newUserId);

            // Clear old user's specific preferences
            getSharedPreferences("user_checkin_" + oldUserId, MODE_PRIVATE).edit().clear().apply();
            getSharedPreferences("spinPrefs_" + oldUserId, MODE_PRIVATE).edit().clear().apply();
            getSharedPreferences("MiningSync_" + oldUserId, MODE_PRIVATE).edit().clear().apply();
            getSharedPreferences("TokenPrefs_" + oldUserId, MODE_PRIVATE).edit().clear().apply();
            getSharedPreferences("BoostManager_" + oldUserId, MODE_PRIVATE).edit().clear().apply();
            getSharedPreferences("Achievements_" + oldUserId, MODE_PRIVATE).edit().clear().apply();
            getSharedPreferences("HourlyBonus_" + oldUserId, MODE_PRIVATE).edit().clear().apply();
            getSharedPreferences("LuckyNumber_" + oldUserId, MODE_PRIVATE).edit().clear().apply();
            getSharedPreferences("ScratchCard_" + oldUserId, MODE_PRIVATE).edit().clear().apply();
            getSharedPreferences("MiningStreak_" + oldUserId, MODE_PRIVATE).edit().clear().apply();
            getSharedPreferences("TaskManager_" + oldUserId, MODE_PRIVATE).edit().clear().apply();

            // Clear old user's ReferralUtils prefs
            ReferralUtils.clearUserPrefs(this, oldUserId);

            // Reset singleton managers to ensure fresh state
            try {
                BoostManager.resetInstance();
                MiningSyncManager.resetInstance();
                MiningStreakManager.resetInstance();
                AchievementManager.resetInstance();
            } catch (Exception e) {
                Log.e(TAG, "Error resetting managers during user switch", e);
            }
        }

        // Clear old userData prefs and save new user data
        SharedPreferences.Editor editor = prefs.edit();
        editor.clear(); // Clear all old data
        editor.putString("userid", newUserId);
        editor.putString("email", user.getEmail());
        editor.putString("username", user.getDisplayName());
        editor.putString("profilePicUrl", user.getPhotoUrl() != null ? user.getPhotoUrl().toString() : null);
        editor.apply();

        // Generate referral code for immediate local caching
        String referralCode = generateReferralCode(newUserId);

        // Save to ReferralUtils for centralized access (email, name, referral code)
        ReferralUtils.saveProfileToPrefs(this, newUserId, user.getDisplayName(), user.getEmail(), referralCode);

        // SENIOR DEV: Use SessionManager for centralized session management
        SessionManager sessionManager = SessionManager.getInstance(this);
        sessionManager.createSession(newUserId, user.getEmail(), user.getDisplayName(), referralCode);

        Log.d(TAG, "Saved user profile to local prefs: " + newUserId + ", email: " + user.getEmail() + ", referralCode: " + referralCode);

        // Ensure user has a referral code in Firebase (for existing users who don't have one)
        ensureReferralCodeExists(user.getUid());
    }

    private void ensureReferralCodeExists(String userId) {
        DatabaseReference userRef = database.getReference("users").child(userId);
        userRef.child("referralCode").addListenerForSingleValueEvent(new ValueEventListener() {
            @Override
            public void onDataChange(@NonNull DataSnapshot snapshot) {
                String existingCode = snapshot.getValue(String.class);
                if (existingCode == null || existingCode.isEmpty() || existingCode.equals("XXXXXX")) {
                    // Generate and save a new referral code
                    String newCode = generateReferralCode(userId);
                    userRef.child("referralCode").setValue(newCode);
                    // Also save to local prefs
                    ReferralUtils.saveProfileToPrefs(LoginActivity.this, userId, null, null, newCode);
                    Log.d(TAG, "Generated new referral code for user: " + newCode);
                } else {
                    // Save existing code to local prefs for quick access
                    ReferralUtils.saveProfileToPrefs(LoginActivity.this, userId, null, null, existingCode);
                    Log.d(TAG, "Cached existing referral code: " + existingCode);
                }
            }

            @Override
            public void onCancelled(@NonNull DatabaseError error) {
                Log.e(TAG, "Error checking referral code", error.toException());
            }
        });
    }

    public static String getDisplayName(FirebaseUser user) {
        if (!TextUtils.isEmpty(user.getDisplayName())) return user.getDisplayName();

        for (UserInfo userInfo : user.getProviderData()) {
            if (!TextUtils.isEmpty(userInfo.getDisplayName())) {
                return userInfo.getDisplayName();
            }
        }
        return "";
    }

    public static String generateReferralCode(String userId) {
        // Single locale-safe implementation (a default-locale toUpperCase() turned "i" into
        // a dotted "İ" on Turkish phones, giving codes nobody could type).
        return ReferralUtils.generateReferralCode(userId);
    }
}
                    