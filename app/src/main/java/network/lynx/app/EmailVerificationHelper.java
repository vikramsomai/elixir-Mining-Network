package network.lynx.app;

import android.app.Activity;
import android.content.Context;
import android.graphics.Color;
import android.graphics.drawable.ColorDrawable;
import android.os.CountDownTimer;
import android.text.TextUtils;
import android.util.Log;
import android.view.LayoutInflater;
import android.view.View;
import android.widget.Button;
import android.widget.ImageView;
import android.widget.ProgressBar;
import android.widget.TextView;

import androidx.appcompat.app.AlertDialog;
import androidx.core.content.ContextCompat;

import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.google.firebase.auth.FirebaseAuth;
import com.google.firebase.auth.FirebaseUser;
import com.google.firebase.database.DatabaseReference;
import com.google.firebase.database.FirebaseDatabase;
import com.google.firebase.database.ServerValue;

import java.util.HashMap;
import java.util.Map;

/**
 * Real Email Verification System for Lynx Network.
 * Prevents bot farming and fake email accounts by requiring real inbox confirmation.
 */
public class EmailVerificationHelper {
    private static final String TAG = "EmailVerification";
    private static long lastEmailSentTimestamp = 0;
    private static final long COOLDOWN_MS = 60_000; // 60 seconds

    public interface VerificationCallback {
        void onResult(boolean isVerified);
    }

    /**
     * Checks if the current Firebase user has verified their email address.
     * Reloads the Firebase user object from server to get fresh status.
     */
    public static void checkVerificationStatus(VerificationCallback callback) {
        checkVerificationStatus(null, callback);
    }

    public static void checkVerificationStatus(Context context, VerificationCallback callback) {
        FirebaseUser user = FirebaseAuth.getInstance().getCurrentUser();
        if (user == null) {
            if (callback != null) callback.onResult(false);
            return;
        }

        user.reload().addOnCompleteListener(task -> {
            boolean verified = user.isEmailVerified();
            if (verified) {
                syncVerifiedToDatabase(context, user.getUid());
            }
            if (callback != null) {
                callback.onResult(verified);
            }
        });
    }

    /**
     * Syncs verification status to Realtime Database and unlocks the VERIFIED_EMAIL badge.
     */
    public static void syncVerifiedToDatabase(Context context, String uid) {
        if (TextUtils.isEmpty(uid)) return;
        try {
            DatabaseReference userRef = FirebaseDatabase.getInstance().getReference("users").child(uid);
            Map<String, Object> updates = new HashMap<>();
            updates.put("emailVerified", true);
            updates.put("verificationLevel", 2);
            updates.put("emailVerifiedAt", ServerValue.TIMESTAMP);
            userRef.updateChildren(updates).addOnSuccessListener(aVoid -> {
                Log.d(TAG, "Email verification synced to RTDB for " + uid);
            }).addOnFailureListener(e -> {
                Log.w(TAG, "Could not sync email verification to RTDB: " + e.getMessage());
            });

            if (context != null) {
                try {
                    BadgeService.getInstance(context).evaluateBadges(
                            false, 0, 1, 0, 0, 0, false, true, 0
                    );
                } catch (Exception ignored) {}
            }
            try {
                if (UserRepository.getInstance().getCurrentUser() != null) {
                    UserRepository.getInstance().getCurrentUser().emailVerified = true;
                    UserRepository.getInstance().notifyUserDataChanged();
                }
            } catch (Exception ignored) {}
        } catch (Exception e) {
            Log.e(TAG, "Error syncing email verification to DB", e);
        }
    }

    /**
     * Shows the Swiss-styled Real Email Verification dialog.
     */
    public static void showVerificationDialog(Context context, Runnable onVerifiedSuccess) {
        if (context == null) return;
        FirebaseUser user = FirebaseAuth.getInstance().getCurrentUser();
        if (user == null) {
            ToastUtils.showError(context, "Please sign in to verify your account.");
            return;
        }

        MaterialAlertDialogBuilder builder = new MaterialAlertDialogBuilder(context);
        View dialogView = LayoutInflater.from(context).inflate(R.layout.dialog_email_verification, null);
        builder.setView(dialogView);

        AlertDialog dialog = builder.create();
        if (dialog.getWindow() != null) {
            dialog.getWindow().setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
        }

        TextView tvEmail = dialogView.findViewById(R.id.tvVerifyEmailAddress);
        TextView tvStatusPill = dialogView.findViewById(R.id.tvVerifyStatusPill);
        TextView tvStatusMessage = dialogView.findViewById(R.id.tvVerifyStatusMessage);
        Button btnSendLink = dialogView.findViewById(R.id.btnSendVerificationLink);
        Button btnCheckVerification = dialogView.findViewById(R.id.btnCheckVerification);
        ImageView btnClose = dialogView.findViewById(R.id.btnCloseVerifyDialog);
        ProgressBar progressBar = dialogView.findViewById(R.id.progressBarVerify);

        String userEmail = user.getEmail() != null ? user.getEmail() : "No email registered";
        if (tvEmail != null) tvEmail.setText(userEmail);

        if (btnClose != null) {
            btnClose.setOnClickListener(v -> DialogUtils.dismissSafe(dialog));
        }

        // Live refresh user state on open
        if (progressBar != null) progressBar.setVisibility(View.VISIBLE);
        user.reload().addOnCompleteListener(reloadTask -> {
            if (progressBar != null) progressBar.setVisibility(View.GONE);
            boolean verified = user.isEmailVerified();
            if (verified) {
                syncVerifiedToDatabase(context, user.getUid());
                if (onVerifiedSuccess != null) onVerifiedSuccess.run();
            }
            updateUIState(context, dialog, verified, tvStatusPill, tvStatusMessage, btnSendLink, btnCheckVerification, onVerifiedSuccess);
        });

        // Send Link Button Action
        if (btnSendLink != null) {
            btnSendLink.setOnClickListener(v -> {
                if (user.isEmailVerified()) {
                    ToastUtils.showSuccess(context, "Your email is already verified!");
                    syncVerifiedToDatabase(context, user.getUid());
                    updateUIState(context, dialog, true, tvStatusPill, tvStatusMessage, btnSendLink, btnCheckVerification, onVerifiedSuccess);
                    return;
                }
                if (TextUtils.isEmpty(user.getEmail())) {
                    ToastUtils.showError(context, "No email address found for this account.");
                    return;
                }

                long now = System.currentTimeMillis();
                if (now - lastEmailSentTimestamp < COOLDOWN_MS) {
                    long remainingSec = (COOLDOWN_MS - (now - lastEmailSentTimestamp)) / 1000;
                    ToastUtils.showInfo(context, "Please wait " + remainingSec + "s before requesting another link.");
                    return;
                }

                if (progressBar != null) progressBar.setVisibility(View.VISIBLE);
                btnSendLink.setEnabled(false);

                user.sendEmailVerification()
                        .addOnSuccessListener(aVoid -> {
                            lastEmailSentTimestamp = System.currentTimeMillis();
                            if (progressBar != null) progressBar.setVisibility(View.GONE);
                            ToastUtils.showSuccess(context, "Verification email sent to " + userEmail + "!");
                            if (tvStatusMessage != null) {
                                tvStatusMessage.setText("Verification link dispatched! Open your mail app, tap the link, then return here and tap 'I Verified'.");
                            }
                            startCooldownTimer(btnSendLink);
                        })
                        .addOnFailureListener(e -> {
                            if (progressBar != null) progressBar.setVisibility(View.GONE);
                            btnSendLink.setEnabled(true);
                            Log.e(TAG, "Failed to send email verification", e);
                            ToastUtils.showError(context, "Error sending email: " + e.getMessage());
                        });
            });
        }

        // Check Verification Button Action
        if (btnCheckVerification != null) {
            btnCheckVerification.setOnClickListener(v -> {
                if (progressBar != null) progressBar.setVisibility(View.VISIBLE);
                btnCheckVerification.setEnabled(false);

                user.reload().addOnCompleteListener(task -> {
                    if (progressBar != null) progressBar.setVisibility(View.GONE);
                    btnCheckVerification.setEnabled(true);

                    if (user.isEmailVerified()) {
                        syncVerifiedToDatabase(context, user.getUid());
                        updateUIState(context, dialog, true, tvStatusPill, tvStatusMessage, btnSendLink, btnCheckVerification, onVerifiedSuccess);
                        ToastUtils.showSuccess(context, "Success! Real email verified. Verified Node badge awarded.");
                        if (onVerifiedSuccess != null) onVerifiedSuccess.run();
                    } else {
                        ToastUtils.showInfo(context, "Not yet verified. Please tap the link sent to " + userEmail);
                        if (tvStatusMessage != null) {
                            tvStatusMessage.setText("Link not clicked yet. Check Spam or Junk folder for email from Lynx Network.");
                        }
                    }
                });
            });
        }

        DialogUtils.showSafe(dialog);
    }

    private static void updateUIState(Context context, AlertDialog dialog, boolean isVerified,
                                      TextView pill, TextView message,
                                      Button sendBtn, Button checkBtn,
                                      Runnable onVerifiedSuccess) {
        if (pill == null || context == null) return;

        if (isVerified) {
            pill.setText("VERIFIED NODE");
            pill.setTextColor(Color.parseColor("#10B981"));
            pill.setBackground(ContextCompat.getDrawable(context, R.drawable.bg_badge_pill_verified));
            if (message != null) {
                message.setText("Your email is confirmed! Real node status active. Verified Account badge unlocked.");
            }
            if (sendBtn != null) {
                sendBtn.setVisibility(View.GONE);
            }
            if (checkBtn != null) {
                checkBtn.setText("Done");
                checkBtn.setEnabled(true);
                checkBtn.setOnClickListener(v -> {
                    if (onVerifiedSuccess != null) onVerifiedSuccess.run();
                    DialogUtils.dismissSafe(dialog);
                });
            }
        } else {
            pill.setText("UNVERIFIED");
            pill.setTextColor(Color.parseColor("#EF4444"));
            pill.setBackground(ContextCompat.getDrawable(context, R.drawable.bg_badge_pill_unverified));
            if (message != null) {
                message.setText("Click 'Send Link' to receive an official verification email in your inbox.");
            }
            if (sendBtn != null) sendBtn.setVisibility(View.VISIBLE);
            if (checkBtn != null) {
                checkBtn.setText("I Verified");
            }
        }
    }

    private static void startCooldownTimer(Button button) {
        if (button == null) return;
        new CountDownTimer(COOLDOWN_MS, 1000) {
            @Override
            public void onTick(long millisUntilFinished) {
                button.setText("Resend (" + (millisUntilFinished / 1000) + "s)");
                button.setEnabled(false);
            }

            @Override
            public void onFinish() {
                button.setText("Resend Link");
                button.setEnabled(true);
            }
        }.start();
    }
}
