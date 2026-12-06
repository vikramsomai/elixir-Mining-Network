package network.lynx.app;

import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.util.Log;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageView;
import android.widget.ProgressBar;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.fragment.app.Fragment;

import com.google.android.gms.ads.nativead.NativeAd;
import com.google.android.gms.ads.nativead.NativeAdView;
import com.google.firebase.database.DataSnapshot;
import com.google.firebase.database.DatabaseError;
import com.google.firebase.database.FirebaseDatabase;
import com.google.firebase.database.ValueEventListener;
import com.google.firebase.auth.FirebaseAuth;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;

import network.lynx.app.components.ListRow;
import network.lynx.app.components.StatCard;
import network.lynx.app.SeasonTimeHelper;

public class NetworkFragment extends Fragment {
    private static final String TAG = "NetworkFragment";

    // Network Stats (StatCard components)
    private StatCard statTotalPioneers;
    private StatCard statBaseRate;
    private StatCard statNextHalving;
    private StatCard statActiveSquad;
    private StatCard statSeasonTime;

    // Halving Scarcity Bar
    private TextView halvingScarcityLabel;
    private ProgressBar halvingScarcityBar;
    private TextView halvingScarcitySubtitle;

    // Roadmap (ListRow components)
    private ListRow roadmapPhase1;
    private ListRow roadmapPhase2;
    private ListRow roadmapPhase3;
    private ListRow roadmapPhase4;

    // Native Ad
    private View nativeAdNetworkContainer;
    private boolean nativeAdNetworkLoaded = false;

    // News & Socials
    private View newsCard;
    private TextView newsTitle, newsSummary;
    private View telegramCard, xCard;

    private boolean newsLoaded = false;
    private SeasonTimeHelper seasonTimeHelper;
    private UserRepository.NetworkConfigListener configListener;
    private UserRepository.UserDataListener userDataListener;

    // Season 2 Top Pioneers leaderboard preview
    private android.widget.LinearLayout leaderboardTop3Container;
    private TextView leaderboardLoading;
    private int lastSeasonLabel = -1;
    private String lastSeasonValue = null;
    private TextView myRankRow;
    private View btnViewFullLeaderboard;

    @Nullable
    @Override
    public View onCreateView(@NonNull LayoutInflater inflater, @Nullable ViewGroup container,
                             @Nullable Bundle savedInstanceState) {
        View view = inflater.inflate(R.layout.fragment_network, container, false);
        // Status bar top inset is applied once, at the shared fragment container in
        // MainActivity.setupViews() - applying it again here double-stacked the gap.
        initViews(view);
        setupRoadmap();
        return view;
    }

    @Override
    public void onResume() {
        super.onResume();
        loadNetworkStats();
        loadNativeAdNetwork();
        loadNewsAndSocials();
        // Season 2 leaderboard preview removed from this tab (leaderboard now lives on Home).
    }

    @Override
    public void onPause() {
        super.onPause();
        if (seasonTimeHelper != null) {
            seasonTimeHelper.stopLiveUpdates();
        }
        if (configListener != null) {
            UserRepository.getInstance().removeConfigListener(configListener);
            configListener = null;
        }
        if (userDataListener != null) {
            UserRepository.getInstance().removeUserDataListener(userDataListener);
            userDataListener = null;
        }
    }

    @Override
    public void onHiddenChanged(boolean hidden) {
        super.onHiddenChanged(hidden);
        // Tabs use hide/show (not onDestroyView).
        // Detach (not destroy) so the video surface can't float over the next tab while the
        // loaded ad stays cached and is reused on show - no new request per tab switch.
        if (hidden) {
            NativeAdManager.getInstance().detachAdView(nativeAdNetworkContainer);
            nativeAdNetworkLoaded = false;
        } else {
            NativeAdManager.getInstance().reattachAdView(nativeAdNetworkContainer);
            loadNativeAdNetwork();
        }
    }

    @Override
    public void onDestroyView() {
        super.onDestroyView();
        if (seasonTimeHelper != null) {
            seasonTimeHelper.stopLiveUpdates();
        }
    }

    private View networkSkeletonOverlay;

    private void initViews(View view) {
        networkSkeletonOverlay = view.findViewById(R.id.networkSkeletonOverlay);
        if (networkSkeletonOverlay != null) SkeletonLoader.show(networkSkeletonOverlay);
        statTotalPioneers = view.findViewById(R.id.statTotalPioneers);
        statBaseRate = view.findViewById(R.id.statBaseRate);
        statNextHalving = view.findViewById(R.id.statNextHalving);
        statActiveSquad = view.findViewById(R.id.statActiveSquad);
        statSeasonTime = view.findViewById(R.id.statSeasonTime);
        halvingScarcityLabel = view.findViewById(R.id.halvingScarcityLabel);
        halvingScarcityBar = view.findViewById(R.id.halvingScarcityBar);
        halvingScarcitySubtitle = view.findViewById(R.id.halvingScarcitySubtitle);
        roadmapPhase1 = view.findViewById(R.id.roadmapPhase1);
        roadmapPhase2 = view.findViewById(R.id.roadmapPhase2);
        roadmapPhase3 = view.findViewById(R.id.roadmapPhase3);
        roadmapPhase4 = view.findViewById(R.id.roadmapPhase4);

        leaderboardTop3Container = view.findViewById(R.id.leaderboardTop3Container);
        leaderboardLoading = view.findViewById(R.id.leaderboardLoading);
        myRankRow = view.findViewById(R.id.myRankRow);
        btnViewFullLeaderboard = view.findViewById(R.id.btnViewFullLeaderboard);
        if (btnViewFullLeaderboard != null) {
            btnViewFullLeaderboard.setOnClickListener(v -> {
                startActivity(new android.content.Intent(requireContext(), SeasonLeaderboardActivity.class));
            });
        }

        // News & Socials
        newsCard = view.findViewById(R.id.newsCard);
        newsTitle = view.findViewById(R.id.newsTitle);
        newsSummary = view.findViewById(R.id.newsSummary);
        telegramCard = view.findViewById(R.id.telegramCard);
        xCard = view.findViewById(R.id.xCard);

        // In-App LYX Lock-Up Boost
        com.google.android.material.button.MaterialButton lockup14 = view.findViewById(R.id.lockup14);
        com.google.android.material.button.MaterialButton lockup30 = view.findViewById(R.id.lockup30);
        com.google.android.material.button.MaterialButton lockup90 = view.findViewById(R.id.lockup90);
        if (lockup14 != null) lockup14.setOnClickListener(v -> applyLockup(14));
        if (lockup30 != null) lockup30.setOnClickListener(v -> applyLockup(30));
        if (lockup90 != null) lockup90.setOnClickListener(v -> applyLockup(90));
    }

    /**
     * "Lock LYX to activate a 2x session rate boost" - this used to grant the boost directly
     * via a plain client write with zero LYX cost and no server validation (any user could tap
     * this repeatedly for a free, uncosted boost extension). Routed through
     * EconomySinkManager.purchase() instead, which runs an atomic, server-validated RTDB
     * transaction that actually debits the LYX balance before granting anything.
     */
    private void applyLockup(int days) {
        if (getContext() == null) return;
        EconomySinkManager.ItemType item;
        switch (days) {
            case 14: item = EconomySinkManager.ItemType.RATE_BOOST_14D; break;
            case 30: item = EconomySinkManager.ItemType.RATE_BOOST_30D; break;
            case 90: item = EconomySinkManager.ItemType.RATE_BOOST_90D; break;
            default: return;
        }
        EconomySinkManager.getInstance(requireContext()).purchase(item, false, (success, reason, cost) -> {
            if (!isAdded() || getActivity() == null) return;
            requireActivity().runOnUiThread(() -> {
                if (!isAdded() || getContext() == null) return;
                if (success) {
                    ToastUtils.showSuccess(getContext(), "-" + formatLyx(cost) + " LYX locked for "
                            + days + " days • 2x boost active");
                } else {
                    String message = "insufficient_balance".equals(reason)
                            ? "Need " + formatLyx(cost) + " LYX to lock up for " + days + " days"
                            : "Could not activate boost - please try again";
                    ToastUtils.showInfo(getContext(), message);
                }
            });
        });
    }

    private String formatLyx(double amount) {
        return amount == Math.floor(amount) ? String.valueOf((long) amount) : String.valueOf(amount);
    }

    private void setupRoadmap() {
        roadmapPhase1.setIcon(R.drawable.ic_rocket);
        roadmapPhase1.setTitle("Phase 1: Growth");
        roadmapPhase1.setSubtitle("Invite friends, build your squad");
        roadmapPhase1.setArrowVisible(false);

        roadmapPhase2.setIcon(R.drawable.ic_timer);
        roadmapPhase2.setTitle("Phase 2: Halving & Verification");
        roadmapPhase2.setSubtitle("Base rate halves, accounts verified");
        roadmapPhase2.setArrowVisible(false);

        roadmapPhase3.setIcon(R.drawable.ic_shield_check);
        roadmapPhase3.setTitle("Phase 3: Ecosystem");
        roadmapPhase3.setSubtitle("LYX utility & network apps");
        roadmapPhase3.setArrowVisible(false);

        roadmapPhase4.setIcon(R.drawable.ic_globe);
        roadmapPhase4.setTitle("Phase 4: Global Expansion");
        roadmapPhase4.setSubtitle("Open network, external exchange");
        roadmapPhase4.setArrowVisible(false);
    }

    private void loadNetworkStats() {
        if (!isAdded()) return;

        seasonTimeHelper = new SeasonTimeHelper(requireContext());

        configListener = config -> {
            if (!isAdded()) return;

            // Base Rate — from /config/network/baseRate, default 1.25 if unset
            if (statBaseRate != null) {
                double milestoneMult = DailyBoostMilestoneManager.getInstance(requireContext())
                        .getMultiplier(requireContext(), AntiCheatValidator.getInstance(requireContext()).getServerTime());
                double effectiveRate = EarningFormula.resolveBaseRate(config) * milestoneMult;
                statBaseRate.setLabel("Base Rate");
                statBaseRate.setValue(String.format(Locale.US, "%.2f LYX/hr", effectiveRate));
                statBaseRate.setSubtitle(milestoneMult > 1.0
                        ? "Includes +15% Daily Pro boost"
                        : "Current session rate per hour");
            }

            // Total Pioneers — from /config/network/currentUsersCount, default 1 if unset
            if (statTotalPioneers != null) {
                statTotalPioneers.setLabel("Total Pioneers");
                statTotalPioneers.setValue(String.format(Locale.US, "%,d", config.currentUsersCount));
                statTotalPioneers.setSubtitle("Users on the network");
            }

            // Next Halving — target milestone users + remaining until halving
            if (statNextHalving != null) {
                statNextHalving.setLabel("Next Halving");
                long remainingToHalving = Math.max(0L, config.nextHalvingAt - config.currentUsersCount);
                statNextHalving.setValue(String.format(Locale.US, "%,d users", config.nextHalvingAt));
                statNextHalving.setSubtitle(String.format(Locale.US, "%,d left to halving", remainingToHalving));
            }

            // Halving Scarcity Bar — live progress toward the next rate halving.
            if (halvingScarcityBar != null) {
                int pct = HalvingProgress.computePercent(config.currentUsersCount, config.nextHalvingAt);
                halvingScarcityBar.setProgress(pct);
                if (halvingScarcityLabel != null) {
                    halvingScarcityLabel.setText(String.format(Locale.US, "Pioneer Tier: %,d / %,d",
                            config.currentUsersCount, config.nextHalvingAt));
                }
                if (halvingScarcitySubtitle != null) {
                    halvingScarcitySubtitle.setText(String.format(Locale.US,
                            "Base rate halves from %.2f to %.2f LYX/hr at %,d users",
                            EarningFormula.resolveBaseRate(config), EarningFormula.resolveBaseRate(config) / 2.0,
                            config.nextHalvingAt));
                }
            }

            // Season time — live-ticking countdown via SeasonTimeHelper
            if (statSeasonTime != null) {
                seasonTimeHelper.startLiveUpdates((currentSeason, seasonStartAt, seasonEndAt, nextSeasonStartsAt, remainingMs) -> {
                    if (!isAdded() || statSeasonTime == null) return;
                    if (currentSeason != lastSeasonLabel) {
                        lastSeasonLabel = currentSeason;
                        statSeasonTime.setLabel("Season " + currentSeason);
                        statSeasonTime.setSubtitle("Time until next season");
                    }
                    // Minute-granular on this page to avoid a per-second layout pass while scrolling.
                    long coarse = remainingMs - (remainingMs % 60000L);
                    String v = SeasonTimeHelper.formatRemaining(coarse);
                    if (!v.equals(lastSeasonValue)) {
                        lastSeasonValue = v;
                        statSeasonTime.setValue(v);
                    }
                }, 1000L);
            }
        };
        UserRepository.getInstance().addConfigListener(configListener);

        // Active Squad — user's live verified active squad count from RTDB
        userDataListener = user -> {
            if (!isAdded() || statActiveSquad == null) return;
            statActiveSquad.setLabel("Active Squad");
            statActiveSquad.setValue(String.valueOf(user.verifiedReferrals));
            statActiveSquad.setSubtitle("Your active referrals");
            if (networkSkeletonOverlay != null) SkeletonLoader.hide(networkSkeletonOverlay);
        };
        UserRepository.getInstance().addUserDataListener(userDataListener);
    }

    // ====================================================================
    // Native Advanced Video Ad (Network tab) - Load ONCE per session
    // ====================================================================

    private void loadNativeAdNetwork() {
        if (nativeAdNetworkContainer == null || nativeAdNetworkLoaded || isHidden() || getContext() == null) return;

        // INVISIBLE (not GONE): the MediaView's video SurfaceView must go through a real
        // measure/layout pass at its final position while hidden. If it's GONE during load,
        // it gets laid out for the first time at the moment we flip it to VISIBLE below, and
        // the surface's window-relative bounds can lag a frame behind — rendering the video
        // outside the NativeAdView (the "floating/detached video" glitch AdMob's native ad
        // validator flags as "advertiser assets outside native ad view").
        nativeAdNetworkContainer.setVisibility(android.view.View.INVISIBLE);

        NativeAdView adView = nativeAdNetworkContainer.findViewById(R.id.native_ad_view);
        if (adView == null) return;

        // Distinct cache key (not the bare ad-unit-id default) so this doesn't share a slot
        // with Home's primary native ad - the same ad unit id loaded under the default key
        // on two screens meant whichever loaded second called destroy() on the NativeAd the
        // other screen's still-visible NativeAdView was actively rendering, orphaning its
        // MediaView surface (the floating/detached video glitch).
        NativeAdManager.getInstance().loadNativeAd(requireContext(),
                NativeAdManager.NATIVE_AD_FEED,
                NativeAdManager.NATIVE_AD_NETWORK_KEY,
                new NativeAdManager.NativeAdCallback() {
                    @Override
                    public void onAdLoaded(NativeAd nativeAd) {
                        nativeAdNetworkLoaded = true;
                        showNativeAdNetwork(adView, nativeAd);
                    }

                    @Override
                    public void onAdLoadFailed(String error) {
                        if (nativeAdNetworkContainer != null) {
                            nativeAdNetworkContainer.setVisibility(android.view.View.GONE);
                        }
                    }
                });
    }

    private void showNativeAdNetwork(NativeAdView adView, NativeAd nativeAd) {
        if (!isAdded() || nativeAdNetworkContainer == null) return;

        NativeAdManager.getInstance().populateNativeAdView(nativeAd, adView);

        android.view.ViewGroup.MarginLayoutParams params = (android.view.ViewGroup.MarginLayoutParams) nativeAdNetworkContainer.getLayoutParams();
        if (params != null) {
            params.topMargin = getResources().getDimensionPixelSize(R.dimen.spacing_xl);
            params.bottomMargin = getResources().getDimensionPixelSize(R.dimen.spacing_xl);
            nativeAdNetworkContainer.setLayoutParams(params);
        }

        // Force a fresh measure/layout pass to lock in the MediaView's SurfaceView bounds
        // at its real final position before it's ever shown.
        nativeAdNetworkContainer.requestLayout();
        nativeAdNetworkContainer.setVisibility(android.view.View.VISIBLE);
    }

    // ====================================================================
    // Network News & Socials
    // ====================================================================

    private void loadNewsAndSocials() {
        if (newsLoaded) return;

        // Read news from /config/news (single read, no persistent listener)
        FirebaseDatabase.getInstance().getReference("config").child("news")
                .addListenerForSingleValueEvent(new ValueEventListener() {
                    @Override
                    public void onDataChange(@NonNull DataSnapshot snapshot) {
                        if (!isAdded() || newsCard == null) return;

                        newsCard.setVisibility(View.VISIBLE);
                        if (!snapshot.exists()) {
                            newsLoaded = true;
                            return;
                        }

                        String title = "Lynx Ecosystem News";
                        String summary = "Official protocol updates, halving milestones & guides";

                        DataSnapshot latest = null;
                            long latestTime = 0;
                            for (DataSnapshot child : snapshot.getChildren()) {
                                Object ts = child.child("timestamp").getValue();
                                long t = ts instanceof Number ? ((Number) ts).longValue() : 0;
                                if (t > latestTime) {
                                    latestTime = t;
                                    latest = child;
                                }
                            }
                            if (latest != null) {
                                Object t = latest.child("title").getValue();
                                if (t != null) title = t.toString();
                                Object s = latest.child("summary").getValue();
                                if (s != null) summary = s.toString();
                            }

                        if (newsTitle != null) newsTitle.setText(title);
                        if (newsSummary != null) newsSummary.setText(summary);
                        newsLoaded = true;
                    }

                    @Override
                    public void onCancelled(@NonNull DatabaseError error) {
                        Log.e(TAG, "News load cancelled: " + error.getMessage());
                    }
                });

        // Click listeners
        if (newsCard != null) {
            newsCard.setOnClickListener(v -> {
                try {
                    Intent intent = new Intent(requireContext(), NewsFeedActivity.class);
                    startActivity(intent);
                } catch (Exception e) {
                    showNewsBottomSheet();
                }
            });
        }
        if (telegramCard != null) {
            telegramCard.setOnClickListener(v -> openUrl("https://t.me/lynxnetwork"));
        }
        if (xCard != null) {
            xCard.setOnClickListener(v -> openUrl("https://x.com/lynxnetwork"));
        }
    }

    private void showNewsBottomSheet() {
        String title = newsTitle != null ? newsTitle.getText().toString() : "Network Update";
        String body = newsSummary != null ? newsSummary.getText().toString() : "Stay informed about Lynx Network milestones.";

        new androidx.appcompat.app.AlertDialog.Builder(requireContext())
                .setTitle(title)
                .setMessage(body)
                .setCancelable(true)
                .setPositiveButton("Got It", null)
                .create()
                .show();
    }

    private void openUrl(String urlString) {
        Uri uri = Uri.parse(urlString);
        Intent intent = new Intent(Intent.ACTION_VIEW, uri);
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        startActivity(intent);
    }

    // ── Season 2 Top Pioneers leaderboard preview (Top 3 on tab, 10-min TTL cache) ──
    private long lastTopPioneersLoadedAt = 0L;

    private void loadTopPioneers() {
        if (leaderboardTop3Container == null) return;
        if (lastTopPioneersLoadedAt > 0L
                && (System.currentTimeMillis() - lastTopPioneersLoadedAt) < 10 * 60 * 1000L
                && leaderboardTop3Container.getChildCount() > 0) {
            return;
        }
        leaderboardTop3Container.removeAllViews();
        if (leaderboardLoading != null) leaderboardLoading.setVisibility(View.VISIBLE);
        if (myRankRow != null) myRankRow.setVisibility(View.GONE);

        final String myUid = FirebaseAuth.getInstance().getCurrentUser() != null
                ? FirebaseAuth.getInstance().getCurrentUser().getUid() : null;
        UserRepository.UserProfile me = UserRepository.getInstance().getCurrentUser();
        final double myCoins = me != null ? me.seasonCoins : 0.0;

        FirebaseDatabase.getInstance().getReference("publicProfiles")
                .orderByChild("seasonCoins")
                .limitToLast(20)
                .addListenerForSingleValueEvent(new ValueEventListener() {
                    @Override
                    public void onDataChange(@NonNull DataSnapshot snapshot) {
                        if (!isAdded() || leaderboardTop3Container == null) return;
                        lastTopPioneersLoadedAt = System.currentTimeMillis();
                        if (leaderboardLoading != null) leaderboardLoading.setVisibility(View.GONE);

                        List<DataSnapshot> rows = new ArrayList<>();
                        for (DataSnapshot child : snapshot.getChildren()) rows.add(child);
                        Collections.reverse(rows); // highest seasonCoins first

                        int myRank = -1;
                        int rank = 1;
                        for (DataSnapshot u : rows) {
                            if (myUid != null && myUid.equals(u.getKey())) myRank = rank;
                            if (rank <= 3) {
                                addLeaderboardPreviewRow(rank, u);
                            }
                            rank++;
                        }

                        if (leaderboardTop3Container != null) {
                            leaderboardTop3Container.setVisibility(View.VISIBLE);
                        }

                        if (myRankRow != null) {
                            if (myRank > 0) {
                                myRankRow.setText("You: #" + myRank + "  •  "
                                        + String.format(Locale.US, "%.2f LYX", myCoins));
                            } else if (myCoins > 0) {
                                myRankRow.setText("You: #20+  •  "
                                        + String.format(Locale.US, "%.2f LYX", myCoins));
                            } else {
                                myRankRow.setText("You: —  •  Start mining to appear");
                            }
                            myRankRow.setVisibility(View.VISIBLE);
                        }

                        if (rows.isEmpty() && leaderboardLoading != null) {
                            leaderboardLoading.setText("No pioneers yet this season.");
                            leaderboardLoading.setVisibility(View.VISIBLE);
                        }
                    }

                    @Override
                    public void onCancelled(@NonNull DatabaseError error) {
                        if (leaderboardLoading != null) leaderboardLoading.setVisibility(View.GONE);
                    }
                });
    }

    private void addLeaderboardPreviewRow(int rank, DataSnapshot u) {
        if (leaderboardTop3Container == null || getContext() == null) return;
        String username = u.child("username").getValue(String.class);
        if (username == null || username.isEmpty()) username = u.child("displayName").getValue(String.class);
        if (username == null || username.isEmpty()) username = "pioneer";
        Boolean verified = u.child("emailVerified").getValue(Boolean.class);
        double coins = 0.0;
        // Show the same field the query is ordered by (seasonCoins), else rows can look mis-ranked.
        Object sc = u.child("seasonCoins").getValue();
        if (sc == null) sc = u.child("seasonLyx").getValue();
        if (sc instanceof Number) coins = ((Number) sc).doubleValue();

        android.widget.LinearLayout row = new android.widget.LinearLayout(getContext());
        row.setOrientation(android.widget.LinearLayout.HORIZONTAL);
        row.setGravity(android.view.Gravity.CENTER_VERTICAL);
        int pad = (int) (8 * getResources().getDisplayMetrics().density);
        row.setPadding(0, pad, 0, pad);

        TextView rankView = new TextView(getContext());
        rankView.setText("#" + rank);
        rankView.setTextColor(androidx.core.content.ContextCompat.getColor(getContext(),
                rank <= 3 ? R.color.colorPrimary : R.color.textSecondary));
        rankView.setTextSize(13);
        rankView.setTypeface(null, android.graphics.Typeface.BOLD);
        rankView.setFontFeatureSettings("tnum");
        rankView.setWidth((int) (44 * getResources().getDisplayMetrics().density));
        row.addView(rankView);

        TextView nameView = new TextView(getContext());
        nameView.setText("@" + username);
        nameView.setTextColor(androidx.core.content.ContextCompat.getColor(getContext(), R.color.textPrimary));
        nameView.setTextSize(13);
        nameView.setTypeface(null, android.graphics.Typeface.BOLD);
        nameView.setSingleLine(true);
        nameView.setEllipsize(android.text.TextUtils.TruncateAt.END);
        android.widget.LinearLayout.LayoutParams nameLp = new android.widget.LinearLayout.LayoutParams(
                0, android.widget.LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        nameView.setLayoutParams(nameLp);
        row.addView(nameView);

        if (Boolean.TRUE.equals(verified)) {
            ImageView badge = new ImageView(getContext());
            badge.setImageResource(R.drawable.ic_verified);
            androidx.core.widget.ImageViewCompat.setImageTintList(badge,
                    android.content.res.ColorStateList.valueOf(androidx.core.content.ContextCompat.getColor(
                            getContext(), R.color.colorPrimary)));
            int bs = (int) (14 * getResources().getDisplayMetrics().density);
            android.widget.LinearLayout.LayoutParams bLp = new android.widget.LinearLayout.LayoutParams(bs, bs);
            bLp.setMarginStart((int) (4 * getResources().getDisplayMetrics().density));
            badge.setLayoutParams(bLp);
            row.addView(badge);
        }

        TextView coinsView = new TextView(getContext());
        coinsView.setText(String.format(Locale.US, "%.2f LYX", coins));
        coinsView.setTextColor(androidx.core.content.ContextCompat.getColor(getContext(), R.color.textPrimary));
        coinsView.setTextSize(13);
        coinsView.setTypeface(null, android.graphics.Typeface.BOLD);
        coinsView.setFontFeatureSettings("tnum");
        row.addView(coinsView);

        leaderboardTop3Container.addView(row);
    }
}
