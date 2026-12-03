package network.lynx.app;

import android.app.Activity;
import android.app.Dialog;
import android.content.Context;
import android.graphics.Color;
import android.graphics.drawable.ColorDrawable;
import android.text.InputType;
import android.view.LayoutInflater;
import android.view.View;
import android.view.Window;
import android.view.ViewGroup;
import android.widget.EditText;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.google.android.material.button.MaterialButton;

/**
 * Swiss-minimalist dialog factory (flat surface, 1dp hairline, #F2542D CTA,
 * 0dp corners, no emojis). Replaces default AlertDialog styling across the app.
 */
public final class SwissDialogs {

    /** Returns an error string when invalid, or null when valid. */
    public interface Validator {
        @Nullable String validate(@NonNull String value);
    }

    public interface OnConfirm {
        void onConfirm(@NonNull Dialog dialog);
    }

    private SwissDialogs() {}

    private static Dialog base(Activity activity, boolean cancelable) {
        Dialog dialog = new Dialog(activity);
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE);
        View view = LayoutInflater.from(activity).inflate(R.layout.dialog_swiss, null);
        dialog.setContentView(view);
        if (dialog.getWindow() != null) {
            dialog.getWindow().setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
            dialog.getWindow().setLayout(
                    (int) (activity.getResources().getDisplayMetrics().widthPixels * 0.90),
                    ViewGroup.LayoutParams.WRAP_CONTENT);
        }
        dialog.setCancelable(cancelable);
        dialog.setCanceledOnTouchOutside(cancelable);
        return dialog;
    }

    /**
     * Confirmation dialog with a primary CTA and an optional secondary button.
     */
    public static Dialog confirm(@NonNull Activity activity, @Nullable String title,
                                 @Nullable String message, @NonNull String positiveText,
                                 @Nullable String negativeText, boolean cancelable,
                                 @NonNull OnConfirm onConfirm) {
        Dialog dialog = base(activity, cancelable);
        TextView tvTitle = dialog.findViewById(R.id.swissTitle);
        TextView tvMessage = dialog.findViewById(R.id.swissMessage);
        EditText input = dialog.findViewById(R.id.swissInput);
        MaterialButton btnPos = dialog.findViewById(R.id.swissPositive);
        MaterialButton btnNeg = dialog.findViewById(R.id.swissNegative);

        if (input != null) input.setVisibility(View.GONE);
        if (tvTitle != null) tvTitle.setText(title != null ? title : "Confirm");
        if (tvMessage != null) {
            tvMessage.setText(message != null ? message : "");
            tvMessage.setVisibility(message != null && !message.isEmpty() ? View.VISIBLE : View.GONE);
        }
        if (btnPos != null) {
            btnPos.setText(positiveText);
            btnPos.setOnClickListener(v -> onConfirm.onConfirm(dialog));
        }
        if (btnNeg != null) {
            if (negativeText == null) {
                btnNeg.setVisibility(View.GONE);
            } else {
                btnNeg.setText(negativeText);
                btnNeg.setOnClickListener(v -> DialogUtils.dismissSafe(dialog));
            }
        }
        DialogUtils.showSafe(dialog);
        return dialog;
    }

    /**
     * Single-line input dialog. Keeps the dialog open and shows an inline error
     * when {@link Validator} returns a non-null message.
     */
    public static Dialog input(@NonNull Activity activity, @Nullable String title,
                               @Nullable String message, @NonNull String hint,
                               @Nullable String initial, int inputType,
                               @NonNull Validator validator, @NonNull OnConfirm onConfirm) {
        Dialog dialog = base(activity, true);
        TextView tvTitle = dialog.findViewById(R.id.swissTitle);
        TextView tvMessage = dialog.findViewById(R.id.swissMessage);
        final EditText input = dialog.findViewById(R.id.swissInput);
        MaterialButton btnPos = dialog.findViewById(R.id.swissPositive);
        MaterialButton btnNeg = dialog.findViewById(R.id.swissNegative);

        if (tvTitle != null) tvTitle.setText(title != null ? title : "Edit");
        if (tvMessage != null) {
            tvMessage.setText(message != null ? message : "");
            tvMessage.setVisibility(message != null && !message.isEmpty() ? View.VISIBLE : View.GONE);
        }
        if (input != null) {
            input.setVisibility(View.VISIBLE);
            input.setInputType(inputType);
            input.setHint(hint);
            if (initial != null) {
                input.setText(initial);
                input.setSelection(initial.length());
            }
        }
        if (btnPos != null) {
            btnPos.setText("Save");
            btnPos.setOnClickListener(v -> {
                String value = input != null ? input.getText().toString() : "";
                String error = validator.validate(value);
                if (error != null) {
                    if (input != null) input.setError(error);
                    return;
                }
                onConfirm.onConfirm(dialog);
            });
        }
        if (btnNeg != null) {
            btnNeg.setText("Cancel");
            btnNeg.setOnClickListener(v -> DialogUtils.dismissSafe(dialog));
        }
        DialogUtils.showSafe(dialog);
        return dialog;
    }

    /** Password-style input dialog (masked). */
    public static Dialog password(@NonNull Activity activity, @Nullable String title,
                                  @Nullable String message, @NonNull String hint,
                                  @NonNull Validator validator, @NonNull OnConfirm onConfirm) {
        return input(activity, title, message, hint, null,
                InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD,
                validator, onConfirm);
    }
}