package network.lynx.app;

import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageView;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.recyclerview.widget.RecyclerView;

import java.util.ArrayList;
import java.util.List;

public class NewsAdapter extends RecyclerView.Adapter<NewsAdapter.NewsViewHolder> {

    public interface OnNewsClickListener {
        void onNewsClick(NewsItem item);
    }

    private List<NewsItem> newsItems;
    private final OnNewsClickListener listener;

    public NewsAdapter(List<NewsItem> newsItems, OnNewsClickListener listener) {
        this.newsItems = newsItems != null ? newsItems : new ArrayList<>();
        this.listener = listener;
    }

    // Backward-compatible constructor
    public NewsAdapter(List<NewsItem> newsItems) {
        this(newsItems, null);
    }

    public void updateData(List<NewsItem> newItems) {
        this.newsItems = newItems != null ? newItems : new ArrayList<>();
        notifyDataSetChanged();
    }

    @NonNull
    @Override
    public NewsViewHolder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
        View view = LayoutInflater.from(parent.getContext())
                .inflate(R.layout.news_layout, parent, false);
        return new NewsViewHolder(view);
    }

    @Override
    public void onBindViewHolder(@NonNull NewsViewHolder holder, int position) {
        NewsItem item = newsItems.get(position);
        holder.bind(item, listener);
    }

    @Override
    public int getItemCount() {
        return newsItems.size();
    }

    static class NewsViewHolder extends RecyclerView.ViewHolder {
        private final View newsCard;
        private final ImageView newsImage;
        private final TextView newsCategory;
        private final TextView newsReadTime;
        private final TextView newsTitle;
        private final TextView newsDescription;
        private final TextView newsDate;
        private final TextView readMoreButton;

        public NewsViewHolder(@NonNull View itemView) {
            super(itemView);
            newsCard = itemView.findViewById(R.id.newsCard);
            newsImage = itemView.findViewById(R.id.newsImage);
            newsCategory = itemView.findViewById(R.id.newsCategory);
            newsReadTime = itemView.findViewById(R.id.newsReadTime);
            newsTitle = itemView.findViewById(R.id.newsTitle);
            newsDescription = itemView.findViewById(R.id.newsDescription);
            newsDate = itemView.findViewById(R.id.newsDate);
            readMoreButton = itemView.findViewById(R.id.readMoreButton);
        }

        public void bind(NewsItem item, OnNewsClickListener listener) {
            if (item.getImageRes() != 0) {
                newsImage.setImageResource(item.getImageRes());
                newsImage.setVisibility(View.VISIBLE);
            } else {
                newsImage.setImageResource(R.drawable.img_news_placeholder);
                newsImage.setVisibility(View.VISIBLE);
            }

            newsCategory.setText(sentenceCase(item.getCategory()));
            applyCategoryStyle(newsCategory, item.getCategory());

            if (newsReadTime != null) {
                newsReadTime.setText(item.getReadTime());
            }

            newsTitle.setText(item.getTitle());
            newsDescription.setText(item.getDescription());
            newsDate.setText(item.getDate());

            View.OnClickListener clickListener = v -> {
                if (listener != null) {
                    listener.onNewsClick(item);
                }
            };

            if (newsCard != null) {
                newsCard.setOnClickListener(clickListener);
            }
            if (readMoreButton != null) {
                readMoreButton.setOnClickListener(clickListener);
            }
        }

        private void applyCategoryStyle(TextView badge, String category) {
            int color;
            switch (category.toUpperCase(java.util.Locale.ROOT)) {
                case "ANNOUNCEMENT":
                    color = Color.parseColor("#FF5B22"); // Coral
                    break;
                case "UPDATE":
                    color = Color.parseColor("#8B5CF6"); // Violet
                    break;
                case "GUIDE":
                case "TIPS":
                    color = Color.parseColor("#06B6D4"); // Cyan
                    break;
                case "ECOSYSTEM":
                    color = Color.parseColor("#F59E0B"); // Gold
                    break;
                case "SECURITY":
                    color = Color.parseColor("#10B981"); // Emerald
                    break;
                default:
                    color = Color.parseColor("#64748B"); // Slate
                    break;
            }

            GradientDrawable gd = new GradientDrawable();
            gd.setCornerRadius(16f);
            gd.setColor(color);
            badge.setBackground(gd);
            badge.setTextColor(Color.WHITE);
        }
    }

    /** "MAJOR UPDATE" / "major update" -> "Major update" (no shouting category badges). */
    static String sentenceCase(String s) {
        if (s == null || s.trim().isEmpty()) return "";
        String t = s.trim().toLowerCase(java.util.Locale.US);
        return Character.toUpperCase(t.charAt(0)) + t.substring(1);
    }
}
