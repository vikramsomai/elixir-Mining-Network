package network.lynx.app;

import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.recyclerview.widget.RecyclerView;

import com.google.android.material.button.MaterialButton;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;

public class AnnouncementsAdapter extends RecyclerView.Adapter<AnnouncementsAdapter.Holder> {

    private final List<AnnouncementItem> items = new ArrayList<>();
    private final SimpleDateFormat dateFmt = new SimpleDateFormat("MMM d, yyyy", Locale.US);
    private long lastSeen;

    public void setItems(List<AnnouncementItem> newItems, long lastSeen) {
        this.lastSeen = lastSeen;
        items.clear();
        items.addAll(newItems);
        notifyDataSetChanged();
    }

    @NonNull
    @Override
    public Holder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
        return new Holder(LayoutInflater.from(parent.getContext())
                .inflate(R.layout.item_announcement, parent, false));
    }

    @Override
    public void onBindViewHolder(@NonNull Holder h, int position) {
        AnnouncementItem it = items.get(position);
        String tag = it.tag != null && !it.tag.trim().isEmpty() ? it.tag.trim() : "Update";
        h.tag.setText(tag);
        h.pinned.setVisibility(it.pinned ? View.VISIBLE : View.GONE);
        h.unread.setVisibility(it.publishedAt > lastSeen ? View.VISIBLE : View.GONE);
        h.date.setText(it.publishedAt > 0 ? dateFmt.format(new Date(it.publishedAt)) : "");
        h.title.setText(it.title);
        h.body.setText(it.body != null ? it.body : "");
        h.body.setVisibility(it.body != null && !it.body.isEmpty() ? View.VISIBLE : View.GONE);

        boolean hasCta = it.ctaUrl != null && it.ctaUrl.trim().toLowerCase(Locale.US).startsWith("http");
        h.cta.setVisibility(hasCta ? View.VISIBLE : View.GONE);
        if (hasCta) {
            h.cta.setText(it.ctaLabel != null && !it.ctaLabel.isEmpty() ? it.ctaLabel : "Open");
            h.cta.setOnClickListener(v -> {
                if (!AnnouncementStore.openExternal(v.getContext(), it.ctaUrl)) {
                    ToastUtils.showInfo(v.getContext(), "Couldn't open this link");
                }
            });
        } else {
            h.cta.setOnClickListener(null);
        }
    }

    @Override
    public int getItemCount() {
        return items.size();
    }

    static class Holder extends RecyclerView.ViewHolder {
        final TextView tag, pinned, date, title, body;
        final View unread;
        final MaterialButton cta;

        Holder(View v) {
            super(v);
            tag = v.findViewById(R.id.annTag);
            pinned = v.findViewById(R.id.annPinned);
            unread = v.findViewById(R.id.annUnreadDot);
            date = v.findViewById(R.id.annDate);
            title = v.findViewById(R.id.annTitle);
            body = v.findViewById(R.id.annBody);
            cta = v.findViewById(R.id.annCta);
        }
    }
}
