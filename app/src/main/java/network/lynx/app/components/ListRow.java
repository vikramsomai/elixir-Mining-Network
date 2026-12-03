package network.lynx.app.components;

import android.content.Context;
import android.content.res.TypedArray;
import android.graphics.drawable.Drawable;
import android.util.AttributeSet;
import android.view.LayoutInflater;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.TextView;

import androidx.annotation.DrawableRes;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import network.lynx.app.R;

/**
 * Shared list row: leading icon, title, optional subtitle, trailing arrow.
 * Swiss design: sharp corners, flat card, flush left typography.
 */
public class ListRow extends FrameLayout {
    private ImageView icon;
    private TextView title;
    private TextView subtitle;
    private ImageView arrow;

    public ListRow(@NonNull Context context) {
        super(context);
        init(context, null);
    }

    public ListRow(@NonNull Context context, @Nullable AttributeSet attrs) {
        super(context, attrs);
        init(context, attrs);
    }

    private void init(@NonNull Context context, @Nullable AttributeSet attrs) {
        setForeground(context.getResources().getDrawable(android.R.drawable.list_selector_background, null));
        setClickable(true);
        LayoutInflater.from(context).inflate(R.layout.component_list_row, this, true);
        icon = findViewById(R.id.component_row_icon);
        title = findViewById(R.id.component_row_title);
        subtitle = findViewById(R.id.component_row_subtitle);
        arrow = findViewById(R.id.component_row_arrow);
    }

    public void setIcon(@DrawableRes int resId) {
        if (icon != null) icon.setImageResource(resId);
    }

    public void setTitle(CharSequence text) {
        if (title != null) title.setText(text);
    }

    public void setSubtitle(CharSequence text) {
        if (subtitle != null) {
            subtitle.setText(text);
            subtitle.setVisibility(text == null || text.length() == 0 ? GONE : VISIBLE);
        }
    }

    public void setArrowVisible(boolean visible) {
        if (arrow != null) arrow.setVisibility(visible ? VISIBLE : GONE);
    }

    @Override
    public void setOnClickListener(@Nullable OnClickListener l) {
        super.setOnClickListener(l);
    }
}
