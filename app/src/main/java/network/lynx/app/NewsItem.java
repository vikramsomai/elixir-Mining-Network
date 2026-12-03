package network.lynx.app;

public class NewsItem {
    private String id;
    private String category;
    private String title;
    private String description;
    private String fullContent;
    private String date;
    private String readTime;
    private int imageRes;
    private String imageUrl;
    private String author;

    public NewsItem() {
        // Default constructor for Firebase serialization
    }

    public NewsItem(String category, String title, String description, String fullContent, String date, String readTime, int imageRes, String author) {
        this.category = category;
        this.title = title;
        this.description = description;
        this.fullContent = fullContent;
        this.date = date;
        this.readTime = readTime;
        this.imageRes = imageRes;
        this.author = author;
    }

    // Backward-compatible constructor
    public NewsItem(String category, String title, String description, String date, int imageRes) {
        this(category, title, description, description, date, "2 min read", imageRes, "Lynx Core Team");
    }

    // Getters and Setters
    public String getId() { return id; }
    public void setId(String id) { this.id = id; }

    public String getCategory() { return category != null ? category : "ANNOUNCEMENT"; }
    public void setCategory(String category) { this.category = category; }

    public String getTitle() { return title != null ? title : ""; }
    public void setTitle(String title) { this.title = title; }

    public String getDescription() { return description != null ? description : ""; }
    public void setDescription(String description) { this.description = description; }

    public String getFullContent() {
        return (fullContent != null && !fullContent.isEmpty()) ? fullContent : description;
    }
    public void setFullContent(String fullContent) { this.fullContent = fullContent; }

    public String getDate() { return date != null ? date : "Recent"; }
    public void setDate(String date) { this.date = date; }

    public String getReadTime() { return readTime != null ? readTime : "3 min read"; }
    public void setReadTime(String readTime) { this.readTime = readTime; }

    public int getImageRes() { return imageRes; }
    public void setImageRes(int imageRes) { this.imageRes = imageRes; }

    public String getImageUrl() { return imageUrl; }
    public void setImageUrl(String imageUrl) { this.imageUrl = imageUrl; }

    public String getAuthor() { return author != null ? author : "Lynx Core Team"; }
    public void setAuthor(String author) { this.author = author; }
}
