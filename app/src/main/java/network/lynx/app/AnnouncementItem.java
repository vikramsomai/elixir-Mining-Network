package network.lynx.app;

import com.google.firebase.database.DataSnapshot;

/** One entry of /announcements/feed (admin-written, read-only for users). */
public class AnnouncementItem {
    public final String id;
    public final String tag;
    public final String title;
    public final String body;
    public final long publishedAt;
    public final boolean pinned;
    public final String ctaLabel;
    public final String ctaUrl;

    public AnnouncementItem(String id, String tag, String title, String body, long publishedAt,
                            boolean pinned, String ctaLabel, String ctaUrl) {
        this.id = id;
        this.tag = tag;
        this.title = title;
        this.body = body;
        this.publishedAt = publishedAt;
        this.pinned = pinned;
        this.ctaLabel = ctaLabel;
        this.ctaUrl = ctaUrl;
    }

    /** Returns null for rows without a title (malformed / half-written entries) or unpublished debug/draft rows. */
    public static AnnouncementItem from(DataSnapshot s) {
        if (!AnnouncementStore.isLivePublishedSnapshot(s, BuildConfig.DEBUG)) return null;
        String title = str(s, "title");
        if (title == null || title.trim().isEmpty()) return null;
        return new AnnouncementItem(
                s.getKey(),
                str(s, "tag"),
                title,
                str(s, "body"),
                AnnouncementStore.toLong(s.child("publishedAt").getValue()),
                Boolean.TRUE.equals(s.child("pinned").getValue(Boolean.class)),
                str(s, "ctaLabel"),
                str(s, "ctaUrl"));
    }

    private static String str(DataSnapshot s, String key) {
        Object v = s.child(key).getValue();
        return v != null ? v.toString() : null;
    }
}
