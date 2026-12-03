package network.lynx.app.components;

import android.content.Context;
import android.util.AttributeSet;
import android.view.LayoutInflater;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import network.lynx.app.R;

/**
 * Shared stat card: label + value + optional subtitle.
 * Swiss design: sharp corners, flat card, flush left typography.
 */
public class StatCard extends LinearLayout {
    private TextView label;
    private TextView value;
    private TextView subtitle;

    public StatCard(@NonNull Context context) {
        super(context);
        init(context, null);
    }

    public StatCard(@NonNull Context context, @Nullable AttributeSet attrs) {
        super(context, attrs);
        init(context, attrs);
    }

    private void init(@NonNull Context context, @Nullable AttributeSet attrs) {
        setOrientation(VERTICAL);
        LayoutInflater.from(context).inflate(R.layout.component_stat_card, this, true);
        label = findViewById(R.id.component_stat_label);
        value = findViewById(R.id.component_stat_value);
        subtitle = findViewById(R.id.component_stat_subtitle);
    }

    public void setLabel(CharSequence text) {
        if (label != null) label.setText(text);
    }

    public void setValue(CharSequence text) {
        if (value != null) value.setText(text);
    }

    public void setSubtitle(CharSequence text) {
        if (subtitle != null) {
            subtitle.setText(text);
            subtitle.setVisibility(text == null || text.length() == 0 ? GONE : VISIBLE);
        }
    }
}
