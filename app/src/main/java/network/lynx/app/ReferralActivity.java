package network.lynx.app;

import android.annotation.SuppressLint;
import android.content.Intent;
import android.content.SharedPreferences;
import android.os.Bundle;
import android.text.TextUtils;
import android.util.Log;
import android.view.View;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.TextView;

import androidx.activity.EdgeToEdge;
import androidx.annotation.NonNull;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.content.ContextCompat;

import com.google.android.material.button.MaterialButton;
import com.google.firebase.database.DataSnapshot;
import com.google.firebase.database.DatabaseError;
import com.google.firebase.database.DatabaseReference;
import com.google.firebase.database.FirebaseDatabase;
import com.google.firebase.database.ValueEventListener;

import java.util.Locale;

public class ReferralActivity extends AppCompatActivity {

    private static final String TAG = "ReferralActivity";

    EditText referralEdit;
    MaterialButton continueBtn;
    TextView skipBtn;
    TextView referralError;
    View referralContainer;
    ImageView referralIcon;

    SharedPreferences sharedPreferences;
    String userId, name, profilePicUrl;

    @SuppressLint("MissingInflatedId")
    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        try {
            EdgeToEdge.enable(this);
        } catch (Throwable ignored) {}
        setContentView(R.layout.activity_referral);
        View mainView = findViewById(R.id.main);
        if (mainView != null) {
            androidx.core.view.ViewCompat.setOnApplyWindowInsetsListener(mainView, (v, insets) -> {
                androidx.core.graphics.Insets sb = insets.getInsets(androidx.core.view.WindowInsetsCompat.Type.systemBars());
                v.setPadding(sb.left, sb.top, sb.right, sb.bottom);
                return insets;
            });
        }

        sharedPreferences = getSharedPreferences("userData", MODE_PRIVATE);
        userId = sharedPreferences.getString("userid", null);
        name = sharedPreferences.getString("username", null);
        profilePicUrl = sharedPreferences.getString("profilePicUrl", null);

        if (userId == null) {
            Intent i = new Intent(ReferralActivity.this, LoginActivity.class);
            i.addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_NEW_TASK);
            startActivity(i);
            finish();
            return;
        }

        continueBtn = findViewById(R.id.continueBtn);
        referralEdit = findViewById(R.id.referralEdit);
        skipBtn = findViewById(R.id.skip);
        referralError = findViewById(R.id.referralError);
        referralContainer = findViewById(R.id.referralContainer);
        referralIcon = findViewById(R.id.referralIcon);

        // Check for pending referral code from deep link or invite (preserve original case)
        SharedPreferences refPrefs = getSharedPreferences("referral_data", MODE_PRIVATE);
        String pendingCode = refPrefs.getString("pending_referral_code", null);
        if (pendingCode != null && !pendingCode.trim().isEmpty()) {
            referralEdit.setText(pendingCode.trim());
        }

        // Setup input focus highlighting (mirrors LoginActivity pattern)
        setupInputFocus(referralContainer, referralEdit, referralIcon);

        // Continue button
        continueBtn.setOnClickListener(v -> {
            String enteredReferral = referralEdit.getText().toString().trim();
            if (TextUtils.isEmpty(enteredReferral)) {
                showError(getString(R.string.referral_error_empty));
                referralEdit.requestFocus();
                return;
            }
            bindReferralCode(enteredReferral);
        });

        // Skip button
        skipBtn.setOnClickListener(v -> {
            Intent intent = new Intent(ReferralActivity.this, MainActivity.class);
            intent.addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_NEW_TASK);
            startActivity(intent);
            overridePendingTransition(android.R.anim.fade_in, android.R.anim.fade_out);
            finish();
        });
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

    private void showError(String message) {
        if (referralError != null) {
            referralError.setText(message);
            referralError.setVisibility(View.VISIBLE);
        }
    }

    private void hideError() {
        if (referralError != null) {
            referralError.setVisibility(View.GONE);
        }
    }

    private void setLoading(boolean loading) {
        continueBtn.setEnabled(!loading);
        continueBtn.setText(loading ? getString(R.string.referral_loading) : getString(R.string.referral_apply));
    }

    private void bindReferralCode(String enteredCode) {
        hideError();
        setLoading(true);

        // Use ReferralVerificationManager for production anti-farming validation
        ReferralVerificationManager.bindReferralCode(this, enteredCode,
                new ReferralVerificationManager.ReferralBindingCallback() {
                    @Override
                    public void onSuccess(String message) {
                        runOnUiThread(() -> {
                            setLoading(false);
                            ToastUtils.showSuccess(ReferralActivity.this, getString(R.string.referral_success));
                            // Clear pending referral code
                            getSharedPreferences("referral_data", MODE_PRIVATE)
                                    .edit().remove("pending_referral_code").apply();
                            // Proceed to MainActivity
                            Intent intent = new Intent(ReferralActivity.this, MainActivity.class);
                            intent.addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_NEW_TASK);
                            startActivity(intent);
                            overridePendingTransition(android.R.anim.fade_in, android.R.anim.fade_out);
                            finish();
                        });
                    }

                    @Override
                    public void onError(String error) {
                        runOnUiThread(() -> {
                            setLoading(false);
                            showError(error);
                        });
                    }
                });
    }
}
