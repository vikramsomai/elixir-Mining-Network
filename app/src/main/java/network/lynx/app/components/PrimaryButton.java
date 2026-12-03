package network.lynx.app.components;

import android.content.Context;
import android.util.AttributeSet;
import android.view.LayoutInflater;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import network.lynx.app.R;

/**
 * Shared primary button used across all 4 tabs.
 * Swiss design: sharp corners, flat button, flush left typography.
 */
public class PrimaryButton extends FrameLayout {
    private TextView label;
    private ImageView icon;
    private View root;

    public PrimaryButton(@NonNull Context context) {
        super(context);
        init(context, null);
    }

    public PrimaryButton(@NonNull Context context, @Nullable AttributeSet attrs) {
        super(context, attrs);
        init(context, attrs);
    }

    private void init(@NonNull Context context, @Nullable AttributeSet attrs) {
        root = LayoutInflater.from(context).inflate(R.layout.component_primary_button, this, true);
        label = root.findViewById(R.id.component_button_label);
        icon = root.findViewById(R.id.component_button_icon);
    }

    public void setText(CharSequence text) {
        if (label != null) label.setText(text);
    }

    public void setIcon(int resId) {
        if (icon != null) {
            icon.setImageResource(resId);
            icon.setVisibility(resId != 0 ? View.VISIBLE : View.GONE);
        }
    }

    @Override
    public void setOnClickListener(@Nullable OnClickListener l) {
        super.setOnClickListener(l);
        if (root != null) root.setOnClickListener(l);
    }
}
