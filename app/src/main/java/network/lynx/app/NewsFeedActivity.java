package network.lynx.app;

import android.content.Intent;
import android.graphics.Color;
import android.os.Bundle;
import android.view.View;
import android.widget.ImageView;
import android.widget.TextView;

import androidx.activity.EdgeToEdge;
import androidx.annotation.NonNull;
import androidx.appcompat.app.AlertDialog;
import androidx.appcompat.app.AppCompatActivity;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import com.google.android.material.bottomsheet.BottomSheetDialog;
import com.google.firebase.database.DataSnapshot;
import com.google.firebase.database.DatabaseError;
import com.google.firebase.database.DatabaseReference;
import com.google.firebase.database.FirebaseDatabase;
import com.google.firebase.database.ValueEventListener;

import java.util.ArrayList;
import java.util.List;

/**
 * Lynx Blog & NewsFeed Activity.
 * Displays official ecosystem updates, announcements, mining guides,
 * and tokenomics with interactive category filtering, live Firebase sync,
 * and an immersive in-app reader with social sharing.
 */
public class NewsFeedActivity extends AppCompatActivity {

    private RecyclerView recyclerView;
    private NewsAdapter adapter;
    private View emptyStateLayout;

    private TextView chipAll, chipAnnouncements, chipGuides, chipUpdates, chipEcosystem;
    private TextView[] chips;

    private List<NewsItem> allArticles = new ArrayList<>();
    private String selectedCategory = "ALL";

    private DatabaseReference newsRef;
    private ValueEventListener newsListener;
    private com.google.firebase.database.Query announcementsQuery;
    private ValueEventListener announcementsListener;
    private final List<NewsItem> liveNewsArticles = new ArrayList<>();
    private final List<NewsItem> liveAnnouncementArticles = new ArrayList<>();

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        try {
            EdgeToEdge.enable(this);
        } catch (Throwable ignored) {}
        setContentView(R.layout.activity_news_feed);
        androidx.core.view.ViewCompat.setOnApplyWindowInsetsListener(findViewById(android.R.id.content), (v, insets) -> {
            androidx.core.graphics.Insets sb = insets.getInsets(androidx.core.view.WindowInsetsCompat.Type.systemBars());
            v.setPadding(sb.left, sb.top, sb.right, sb.bottom);
            return insets;
        });

        initializeViews();
        setupRecyclerView();
        setupCategoryChips();
        loadArticles();
    }

    private void initializeViews() {
        findViewById(R.id.backButton).setOnClickListener(v -> finish());
        View btnAnnouncements = findViewById(R.id.btnNewsAnnouncements);
        if (btnAnnouncements != null) {
            btnAnnouncements.setOnClickListener(v -> startActivity(new Intent(this, AnnouncementsActivity.class)));
        }

        emptyStateLayout = findViewById(R.id.emptyStateLayout);
        recyclerView = findViewById(R.id.newsRecyclerView);

        chipAll = findViewById(R.id.chipAll);
        chipAnnouncements = findViewById(R.id.chipAnnouncements);
        chipGuides = findViewById(R.id.chipGuides);
        chipUpdates = findViewById(R.id.chipUpdates);
        chipEcosystem = findViewById(R.id.chipEcosystem);

        chips = new TextView[]{chipAll, chipAnnouncements, chipGuides, chipUpdates, chipEcosystem};

        ImageView filterBtn = findViewById(R.id.filterButton);
        if (filterBtn != null) {
            filterBtn.setOnClickListener(v -> showCategoryPickerDialog());
        }
    }

    private void setupRecyclerView() {
        recyclerView.setLayoutManager(new LinearLayoutManager(this));
        adapter = new NewsAdapter(new ArrayList<>(), this::openArticleReader);
        recyclerView.setAdapter(adapter);
    }

    private void setupCategoryChips() {
        chipAll.setOnClickListener(v -> selectCategory("ALL", chipAll));
        chipAnnouncements.setOnClickListener(v -> selectCategory("ANNOUNCEMENT", chipAnnouncements));
        chipGuides.setOnClickListener(v -> selectCategory("GUIDE", chipGuides));
        chipUpdates.setOnClickListener(v -> selectCategory("UPDATE", chipUpdates));
        chipEcosystem.setOnClickListener(v -> selectCategory("ECOSYSTEM", chipEcosystem));
    }

    private void selectCategory(String category, TextView activeChip) {
        selectedCategory = category;

        // Update chips UI
        for (TextView chip : chips) {
            if (chip == activeChip) {
                chip.setBackgroundResource(R.drawable.chip_selected);
                chip.setTextColor(Color.WHITE);
            } else {
                chip.setBackgroundResource(R.drawable.chip_background);
                chip.setTextColor(getResources().getColor(R.color.textSecondary));
            }
        }

        filterArticles();
    }

    private void filterArticles() {
        List<NewsItem> filtered = new ArrayList<>();
        if ("ALL".equalsIgnoreCase(selectedCategory)) {
            filtered.addAll(allArticles);
        } else {
            for (NewsItem item : allArticles) {
                if (item.getCategory().equalsIgnoreCase(selectedCategory)
                        || (selectedCategory.equalsIgnoreCase("ANNOUNCEMENT") && (item.getCategory().equalsIgnoreCase("VISION") || item.getCategory().equalsIgnoreCase("ANNOUNCEMENT")))
                        || (selectedCategory.equalsIgnoreCase("UPDATE") && (item.getCategory().equalsIgnoreCase("ROADMAP") || item.getCategory().equalsIgnoreCase("UPDATE")))
                        || (selectedCategory.equalsIgnoreCase("GUIDE") && item.getCategory().equalsIgnoreCase("TIPS"))) {
                    filtered.add(item);
                }
            }
        }

        adapter.updateData(filtered);

        if (filtered.isEmpty()) {
            emptyStateLayout.setVisibility(View.VISIBLE);
            recyclerView.setVisibility(View.GONE);
        } else {
            emptyStateLayout.setVisibility(View.GONE);
            recyclerView.setVisibility(View.VISIBLE);
        }
    }

    private void loadArticles() {
        allArticles = getCuratedArticles();
        filterArticles();

        // Check Firebase for live news (/news) and live announcements (/announcements/feed)
        try {
            newsRef = FirebaseDatabase.getInstance().getReference("news");
            newsListener = new ValueEventListener() {
                @Override
                public void onDataChange(@NonNull DataSnapshot snapshot) {
                    if (isFinishing() || isDestroyed()) return;
                    liveNewsArticles.clear();
                    if (snapshot.exists()) {
                        for (DataSnapshot ds : snapshot.getChildren()) {
                            NewsItem item;
                            try {
                                item = ds.getValue(NewsItem.class);
                            } catch (Exception e) {
                                continue;
                            }
                            if (item != null) {
                                if (item.getImageRes() == 0) {
                                    item.setImageRes(R.drawable.img_news_placeholder);
                                }
                                liveNewsArticles.add(item);
                            }
                        }
                    }
                    rebuildAllArticles();
                }

                @Override
                public void onCancelled(@NonNull DatabaseError error) {
                    // Fallback to curated articles silently
                }
            };
            newsRef.limitToLast(30).addListenerForSingleValueEvent(newsListener);

            announcementsQuery = FirebaseDatabase.getInstance().getReference("announcements").child("feed")
                    .orderByChild("publishedAt").limitToLast(20);
            announcementsListener = new ValueEventListener() {
                @Override
                public void onDataChange(@NonNull DataSnapshot snapshot) {
                    if (isFinishing() || isDestroyed()) return;
                    liveAnnouncementArticles.clear();
                    java.text.SimpleDateFormat fmt = new java.text.SimpleDateFormat("MMM d, yyyy", java.util.Locale.US);
                    for (DataSnapshot ds : snapshot.getChildren()) {
                        AnnouncementItem it = AnnouncementItem.from(ds);
                        if (it == null) continue;
                        String dateStr = it.publishedAt > 0 ? fmt.format(new java.util.Date(it.publishedAt)) : "Latest";
                        String body = it.body != null ? it.body : "";
                        String summary = body.length() > 140 ? body.substring(0, 140) + "…" : body;
                        NewsItem newsItem = new NewsItem(
                                "ANNOUNCEMENT",
                                it.title,
                                summary,
                                body,
                                dateStr,
                                "2 min read",
                                R.drawable.img_news_placeholder,
                                "Lynx Network"
                        );
                        newsItem.setId(it.id != null ? it.id : ds.getKey());
                        liveAnnouncementArticles.add(newsItem);
                    }
                    java.util.Collections.reverse(liveAnnouncementArticles);
                    rebuildAllArticles();
                }

                @Override
                public void onCancelled(@NonNull DatabaseError error) {}
            };
            announcementsQuery.addListenerForSingleValueEvent(announcementsListener);
        } catch (Exception ignored) {}
    }

    private void rebuildAllArticles() {
        List<NewsItem> merged = new ArrayList<>();
        merged.addAll(liveAnnouncementArticles);
        merged.addAll(liveNewsArticles);
        merged.addAll(getCuratedArticles());
        allArticles = merged;
        filterArticles();
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        // Removed in onDestroy (not onStop): the listener is only added in onCreate, so
        // removing it on onStop (e.g. opening the share sheet) killed live news for the
        // rest of the visit.
        // newsRef.addValueEventListener() used to have no matching removeEventListener anywhere
        // in this class - every visit to this screen stacked another live listener that
        // Firebase's SDK holds forever (implicitly retaining this Activity and its views via
        // the anonymous inner class), accumulating toward an eventual OutOfMemoryError across
        // repeated open/close cycles.
        if (newsRef != null && newsListener != null) {
            newsRef.removeEventListener(newsListener);
            newsListener = null;
        }
        if (announcementsQuery != null && announcementsListener != null) {
            announcementsQuery.removeEventListener(announcementsListener);
            announcementsListener = null;
        }
    }

    private List<NewsItem> getCuratedArticles() {
        List<NewsItem> items = new ArrayList<>();

        // 1. Goal & Vision (Official Manifesto)
        items.add(new NewsItem(
                "VISION",
                "Our Goal & Vision: The Decentralized Mobile Mining Movement",
                "Why Lynx Network was built: Democritizing crypto rewards for everyday smartphone users through 100% battery-safe cloud mining and real-world utility.",
                "### The Foundation of Lynx Network\n\n" +
                        "Traditional cryptocurrency networks have shifted far away from their original democratic ideals. Today, Bitcoin and proof-of-work blockchains are dominated by massive institutional ASIC warehouses, consuming gigawatts of power and centralizing mining power among billionaires.\n\n" +
                        "Lynx Network was founded on a simple, uncompromising principle:\n\n" +
                        "True financial decentralization belongs in the hands of everyday mobile users.\n\n" +
                        "---\n\n" +
                        "### Our 3 Core Pillars\n\n" +
                        "1. Battery-Safe Proof of Presence:\n" +
                        "Your smartphone never burns battery, never overheats, and never wears down CPU hardware. By checking in once every 24 hours, you prove your presence as a human node in the Lynx global verification graph.\n\n" +
                        "2. Real-World Utility First:\n" +
                        "LYX is engineered from the ground up for practical commerce—digital ecosystem rewards, micro-payments, peer-to-peer transfers, and decentralized developer dApps.\n\n" +
                        "3. Zero Pre-Mine, Zero VC Dumps:\n" +
                        "There were no secret VC seed rounds, no insider allocations, and no pre-mined founder bags. Every pioneer earns under the exact same programmatic halving curve.\n\n" +
                        "---\n\n" +
                        "### Our 5-Year Goal\n\n" +
                        "To onboard 25 million global pioneers into the Web3 economy, creating the world's most accessible, energy-neutral loyalty rewards reserve currency.",
                "Nov 27, 2026",
                "4 min read",
                R.drawable.img_news_vision,
                "Lynx Foundation"
        ));

        // 2. Upcoming Updates & Future Roadmap
        items.add(new NewsItem(
                "ROADMAP",
                "Ecosystem Roadmap: Public Testnet, Core Circles & Mainnet Launch",
                "A transparent look at upcoming releases: Halving milestones, verified KYC nodes, peer-to-peer transfers, and the path to Layer-1 mainnet.",
                "### The Official Protocol Roadmap (2026 – 2028)\n\n" +
                        "We are thrilled to present our verified multi-phase development timeline across four strategic horizons:\n\n" +
                        "---\n\n" +
                        "### Phase 1: Growth & Community Onboarding (Live Now)\n" +
                        "• 24-Hour Battery-Friendly Smart Sessions with Live Balance Ticker.\n" +
                        "• Progressive 7-Day Streaks (+1 to +20 LYX Daily Rewards with Ad Doubling).\n" +
                        "• Ambassador Tier Expansion (+250% Boost for verified community leaders).\n" +
                        "• Sybil-resistant hardware fingerprinting and email verification gates.\n\n" +
                        "### Phase 2: Verification & Testnet (Q2 2027)\n" +
                        "• Decentralized Pioneer Identity Verification (Zero-Knowledge KYC).\n" +
                        "• Public Testnet Launch: Community validator node software release.\n" +
                        "• First Halving Milestone: Base mining rate adjusts from 0.50 to 0.25 LYX/h at 100K active pioneers.\n" +
                        "• P2P Pioneer Transfers: Instant micro-transfers between verified mobile wallets.\n\n" +
                        "### Phase 3: Ecosystem Utility & Smart Contracts (Q4 2027)\n" +
                        "• Core Circle Security Rings: Mutual trust graph strengthening anti-bot protection.\n" +
                        "• Merchant Loyalty SDK: In-app partner perks and merchant loyalty integrations.\n" +
                        "• Decentralized Governance Portal: Pioneer voting on community reserve allocations.\n\n" +
                        "### Phase 4: Layer-1 Mainnet Genesis (2028)\n" +
                        "• High-throughput Layer-1 Mainnet Genesis Block launch.\n" +
                        "• Seamless token migration for all preserved season vault balances.\n" +
                        "• Tier-1 Decentralized (DEX) and Centralized (CEX) exchange listings.\n\n" +
                        "---\n\n" +
                        "Maintain your daily check-in streak—Season 2 pioneers hold verified Genesis status when Phase 2 unlocks",
                "Nov 27, 2026",
                "5 min read",
                R.drawable.img_news_roadmap,
                "Core Architecture Lab"
        ));

        items.add(new NewsItem(
                "ANNOUNCEMENT",
                "Lynx Blockchain: Roadmap, Public Testnet & Governance",
                "Development for Lynx Network's high-speed Layer-1 blockchain has officially entered Phase 2. Optimized for instant micro-rewards and decentralized mobile mining.",
                "We are thrilled to unveil the updated Lynx Blockchain Development Roadmap\n\n" +
                        "Key Highlights:\n" +
                        "• Ultra-fast sub-second block finality inspired by Solana & Aptos.\n" +
                        "• Proof-of-Engagement (PoE) consensus rewarding active mobile pioneers.\n" +
                        "• Zero gas fees for in-network peer-to-peer LYX transfers.\n\n" +
                        "Public Testnet Beta Launch:\n" +
                        "The testnet validator nodes are scheduled to go live in Mid-2026. All active pioneers on Lynx Network will receive early beta invitations with exclusive Genesis NFT badges and boosted airdrops.\n\n" +
                        "Stay active, keep your sessions synced daily, and invite your squad to increase your Genesis tier standing",
                "Nov 20, 2026",
                "4 min read",
                R.drawable.img_news_placeholder,
                "Lynx Core Team"
        ));

        items.add(new NewsItem(
                "GUIDE",
                "Mining V2.0: Maximizing Hashrate with Squads & Halving",
                "Learn how to double your hourly LYX generation rate through squad tier multipliers, active streaks, and bonus rush hours.",
                "Mining on Lynx Network is designed to be fair, battery-friendly, and highly rewarding.\n\n" +
                        "1. Daily Streak Protection:\n" +
                        "Mining every 24 hours maintains your streak multiplier, boosting your base reward up to +50%.\n\n" +
                        "2. Squad Boost Tiers:\n" +
                        "Every active referral in your squad grants a flat +10% hashrate boost. When 10 squad members mine simultaneously, you unlock VIP Squad Tier (+35% bonus).\n\n" +
                        "3. Halving Schedule:\n" +
                        "The network undergoes programmatic halving every 100,000 active nodes. Early participants earn at a higher base rate than later participants—so starting your session today is recommended.\n\n" +
                        "Pro Tip: Enable push notifications so your session never goes idle when the 24-hour timer expires.",
                "Nov 18, 2026",
                "5 min read",
                R.drawable.img_news_mining,
                "Lynx Research Lab"
        ));

        items.add(new NewsItem(
                "UPDATE",
                "Mobile App Release: Squad Boost System",
                "The new release brings deterministic reward mechanics and real-time balance synchronization.",
                "Version 2.4 is now available across all platforms\n\n" +
                        "What's New:\n" +
                        "• Redesigned Squad Boost: Earn bonuses based on verified squad activity.\n" +
                        "• Progressive Daily Bonus: Win up to 100+ LYX on any daily claim.\n" +
                        "• Offline Earning Mode: Continue earning tokens even when disconnected from the internet.\n" +
                        "• Instant Balance Sync: Real-time atomic transactions connected to your Lynx account.\n\n" +
                        "Update your app today and claim your daily bonus in the Rewards section",
                "Nov 15, 2026",
                "3 min read",
                R.drawable.img_news_placeholder,
                "Mobile Engineering"
        ));

        items.add(new NewsItem(
                "ECOSYSTEM",
                "Lynx Tokenomics: 50% Community Reserve & Deflationary Burns",
                "A transparent breakdown of LYX token distribution, deflationary burning mechanics, and long-term liquidity reserve.",
                "Sustainable tokenomics are the backbone of Lynx Network.\n\n" +
                        "Supply Breakdown:\n" +
                        "• 50% Community Reserve: Exclusively distributed to mobile pioneers over an 8-year halving curve.\n" +
                        "• 20% Ecosystem & Developer Grants: For dApps, bridges, and Web3 utilities.\n" +
                        "• 15% Liquidity & Exchange Listings: Locked in decentralized liquidity pools.\n" +
                        "• 15% Core Team & Future Operations: Vested linearly over 36 months.\n\n" +
                        "Deflationary Burns:\n" +
                        "A portion of network ad-revenue is automatically allocated to quarterly buyback-and-burn cycles, permanently reducing circulating supply.\n\n" +
                        "Our mission is to create a truly community-owned digital reserve currency.",
                "Nov 10, 2026",
                "6 min read",
                R.drawable.img_news_mining,
                "Ecosystem Foundation"
        ));

        return items;
    }

    private void openArticleReader(NewsItem item) {
        BottomSheetDialog dialog = new BottomSheetDialog(this, com.google.android.material.R.style.Theme_Design_BottomSheetDialog);
        View view = getLayoutInflater().inflate(R.layout.dialog_blog_reader, null);
        dialog.setContentView(view);

        // Bind reader views
        TextView categoryBadge = view.findViewById(R.id.readerCategoryBadge);
        TextView titleText = view.findViewById(R.id.readerTitle);
        TextView authorText = view.findViewById(R.id.readerAuthor);
        TextView dateText = view.findViewById(R.id.readerDate);
        TextView readTimeText = view.findViewById(R.id.readerReadTime);
        TextView contentText = view.findViewById(R.id.readerContent);
        ImageView coverImage = view.findViewById(R.id.readerImage);

        categoryBadge.setText(NewsAdapter.sentenceCase(item.getCategory()));
        titleText.setText(item.getTitle());
        authorText.setText(item.getAuthor());
        dateText.setText(item.getDate());
        readTimeText.setText(item.getReadTime());
        contentText.setText(item.getFullContent());

        if (item.getImageRes() != 0) {
            coverImage.setImageResource(item.getImageRes());
        } else {
            coverImage.setImageResource(R.drawable.img_news_placeholder);
        }

        // Close actions
        view.findViewById(R.id.readerCloseBtn).setOnClickListener(v -> DialogUtils.dismissSafe(dialog));

        // Share actions
        View.OnClickListener shareListener = v -> shareArticle(item);
        view.findViewById(R.id.readerShareBtn).setOnClickListener(shareListener);
        view.findViewById(R.id.readerBottomShareBtn).setOnClickListener(shareListener);

        DialogUtils.showSafe(dialog);
    }

    private void shareArticle(NewsItem item) {
        String shareText = item.getTitle() + "\n\n"
                + item.getDescription() + "\n\n"
                + "Read more and start mining LYX on Lynx Network:\n"
                + "https://lynx.network/blog";

        Intent sendIntent = new Intent();
        sendIntent.setAction(Intent.ACTION_SEND);
        sendIntent.putExtra(Intent.EXTRA_TEXT, shareText);
        sendIntent.setType("text/plain");

        Intent shareIntent = Intent.createChooser(sendIntent, "Share Article via");
        startActivity(shareIntent);
    }

    private void showCategoryPickerDialog() {
        String[] categories = {"All Articles", "Announcements", "Mining Guides", "App Updates", "Ecosystem"};
        DialogUtils.showSafe(new AlertDialog.Builder(this)
                .setTitle("Filter by Category")
                .setItems(categories, (dialog, which) -> {
                    switch (which) {
                        case 0: selectCategory("ALL", chipAll); break;
                        case 1: selectCategory("ANNOUNCEMENT", chipAnnouncements); break;
                        case 2: selectCategory("GUIDE", chipGuides); break;
                        case 3: selectCategory("UPDATE", chipUpdates); break;
                        case 4: selectCategory("ECOSYSTEM", chipEcosystem); break;
                    }
                }), this);
    }
}
