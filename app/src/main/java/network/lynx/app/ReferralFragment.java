package network.lynx.app;

import android.app.Activity;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.text.TextUtils;
import android.util.Base64;
import android.util.Log;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageView;
import android.widget.ProgressBar;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.fragment.app.Fragment;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import com.google.android.material.button.MaterialButton;
import com.google.firebase.auth.FirebaseAuth;
import com.google.firebase.auth.FirebaseUser;
import com.google.firebase.database.DataSnapshot;
import com.google.firebase.database.DatabaseError;
import com.google.firebase.database.DatabaseReference;
import com.google.firebase.database.FirebaseDatabase;
import com.google.firebase.database.ServerValue;
import com.google.firebase.database.ValueEventListener;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.Map;

public class ReferralFragment extends Fragment {
    private static final String TAG = "ReferralFragment";

    // Boost summary
    private TextView squadBoostPercent, squadBoostSubtitle, squadActiveCount;
    private TextView trustCirclePercent, trustCircleSubtitle, trustCircleCount;
    private TextView weeklySprintPercent, weeklySprintSubtitle;
    private ProgressBar weeklySprintBar;
    // Referral share card
    private TextView referralCode;
    private ImageView copyButton;
    private MaterialButton inviteButton;
    private MaterialButton shareRateCardButton;
    // Grouped lists
    private TextView activeCountBadge, inactiveCountBadge, pendingCountBadge, pendingSubtitle;
    private RecyclerView recyclerActive, recyclerInactive, recyclerPending;
    // Ambassador
    private View creatorStatsCard;
    private TextView ambassadorBadge;
    private TextView creatorTotalInstalls, creatorVerifiedReferrals, creatorActiveToday;
    // Ambassador Sprint banner (Remote Config: ambassador_sprint_active/title/subtitle/youtube_url)
    // - distinct from the "ambassadorBadge"/"creatorStatsCard" creator-status fields above and
    // the "weeklySprint" local progress widget below; this is a separate, ops-controlled banner.
    private View cardRemoteAmbassadorSprint;
    private TextView txtRemoteAmbassadorSprintTitle, txtRemoteAmbassadorSprintSubtitle;
    private TextView btnRemoteAmbassadorSprintWatch;

    private String userId;
    private String currentReferralCode;
    private SharedPreferences sharedPreferences;
    private boolean isAmbassador = false;

    private final List<ReferralInfo> activeList = new ArrayList<>();
    private final List<ReferralInfo> inactiveList = new ArrayList<>();
    private final List<ReferralInfo> pendingList = new ArrayList<>();

    // Monthly Squad Standings
    private View monthlySquadStandingsCard;
    private TextView standingsOwnInvites, standingsOwnLyx, standingsEmptyText, standingsCommunityNote;
    private RecyclerView standingsRecycler;
    private StandingsAdapter standingsAdapter;
    private final List<StandingsEntry> standingsList = new ArrayList<>();

    @Nullable
    @Override
    public View onCreateView(@NonNull LayoutInflater inflater, @Nullable ViewGroup container,
                             @Nullable Bundle savedInstanceState) {
        View view = inflater.inflate(R.layout.fragment_referral_new, container, false);
        // Status bar top inset is applied once, at the shared fragment container in
        // MainActivity.setupViews() - applying it again here double-stacked the gap.
        try {
            initializeViews(view);
            setupClickListeners();
            loadReferralData();
            joinHighlightListener = user -> {
                if (!isAdded() || referralJoinHighlightView == null || getActivity() == null) return;
                ReferralJoinHighlightBinder.bind(getActivity(), referralJoinHighlightView, user.recentReferralJoins);
            };
            UserRepository.getInstance().addUserDataListener(joinHighlightListener);
        } catch (Exception e) {
            Log.e(TAG, "Error in onCreateView", e);
        }
        return view;
    }

    private View referralSkeletonOverlay;
    private View referralJoinHighlightView;
    private UserRepository.UserDataListener joinHighlightListener;

    private void initializeViews(View view) {
        referralJoinHighlightView = view.findViewById(R.id.includeReferralJoinHighlight);
        referralSkeletonOverlay = view.findViewById(R.id.referralSkeletonOverlay);
        if (referralSkeletonOverlay != null) SkeletonLoader.show(referralSkeletonOverlay);
        squadBoostPercent = view.findViewById(R.id.squadBoostPercent);
        squadBoostSubtitle = view.findViewById(R.id.squadBoostSubtitle);
        squadActiveCount = view.findViewById(R.id.squadActiveCount);
        trustCirclePercent = view.findViewById(R.id.trustCirclePercent);
        trustCircleSubtitle = view.findViewById(R.id.trustCircleSubtitle);
        trustCircleCount = view.findViewById(R.id.trustCircleCount);
        weeklySprintPercent = view.findViewById(R.id.weeklySprintPercent);
        weeklySprintSubtitle = view.findViewById(R.id.weeklySprintSubtitle);
        weeklySprintBar = view.findViewById(R.id.weeklySprintBar);

        referralCode = view.findViewById(R.id.referralCode);
        copyButton = view.findViewById(R.id.copyButton);
        inviteButton = view.findViewById(R.id.inviteButton);
        shareRateCardButton = view.findViewById(R.id.shareRateCardButton);

        activeCountBadge = view.findViewById(R.id.activeCountBadge);
        inactiveCountBadge = view.findViewById(R.id.inactiveCountBadge);
        pendingCountBadge = view.findViewById(R.id.pendingCountBadge);
        pendingSubtitle = view.findViewById(R.id.pendingSubtitle);

        recyclerActive = view.findViewById(R.id.recyclerActive);
        recyclerInactive = view.findViewById(R.id.recyclerInactive);
        recyclerPending = view.findViewById(R.id.recyclerPending);

        creatorStatsCard = view.findViewById(R.id.creatorStatsCard);
        ambassadorBadge = view.findViewById(R.id.ambassadorBadge);
        creatorTotalInstalls = view.findViewById(R.id.creatorTotalInstalls);
        creatorVerifiedReferrals = view.findViewById(R.id.creatorVerifiedReferrals);
        creatorActiveToday = view.findViewById(R.id.creatorActiveToday);

        cardRemoteAmbassadorSprint = view.findViewById(R.id.cardRemoteAmbassadorSprint);
        txtRemoteAmbassadorSprintTitle = view.findViewById(R.id.txtRemoteAmbassadorSprintTitle);
        txtRemoteAmbassadorSprintSubtitle = view.findViewById(R.id.txtRemoteAmbassadorSprintSubtitle);
        btnRemoteAmbassadorSprintWatch = view.findViewById(R.id.btnRemoteAmbassadorSprintWatch);

        sharedPreferences = requireContext().getSharedPreferences("userData", Context.MODE_PRIVATE);

        // Monthly Squad Standings views
        monthlySquadStandingsCard = view.findViewById(R.id.monthlySquadStandings);
        standingsOwnInvites = view.findViewById(R.id.standingsOwnInvites);
        standingsOwnLyx = view.findViewById(R.id.standingsOwnLyx);
        standingsEmptyText = view.findViewById(R.id.standingsEmptyText);
        standingsCommunityNote = view.findViewById(R.id.standingsCommunityNote);
        standingsRecycler = view.findViewById(R.id.standingsRecycler);

        View squadEmptyCta = view.findViewById(R.id.btnSquadEmptyCta);
        if (squadEmptyCta != null) {
            squadEmptyCta.setOnClickListener(v -> {
                AnalyticsManager.getInstance(requireContext()).logEmptyStateCtaClicked("squad");
                shareReferralSheet();
            });
        }

        if (standingsRecycler != null) {
            standingsRecycler.setLayoutManager(new LinearLayoutManager(getContext()));
            standingsRecycler.setNestedScrollingEnabled(false);
            standingsAdapter = new StandingsAdapter(standingsList);
            standingsRecycler.setAdapter(standingsAdapter);
        }

        // Resolve userId for squad/ping paths — prefer currently authenticated UID
        FirebaseUser fUser = FirebaseAuth.getInstance().getCurrentUser();
        if (fUser != null) {
            userId = fUser.getUid();
        } else {
            userId = sharedPreferences.getString("userid", null);
        }
        if ((userId == null || userId.isEmpty()) && UserRepository.getInstance().getCurrentUser() != null) {
            userId = UserRepository.getInstance().getCurrentUser().uid;
        }
        if (userId != null && !userId.isEmpty()) {
            sharedPreferences.edit().putString("userid", userId).apply();
        }

        // Adapters are created after userId resolves above - inactive rows need it to key
        // each member's own 24h ping cooldown (pingCooldowns/{memberUid}) and the ping write.
        RecyclerView.RecycledViewPool sharedPool = new RecyclerView.RecycledViewPool();
        sharedPool.setMaxRecycledViews(0, 25);

        if (recyclerActive != null) {
            recyclerActive.setHasFixedSize(true);
            recyclerActive.setItemViewCacheSize(20);
            recyclerActive.setRecycledViewPool(sharedPool);
            recyclerActive.setLayoutManager(new LinearLayoutManager(getContext()));
            recyclerActive.setNestedScrollingEnabled(false);
            recyclerActive.setAdapter(new SquadAdapter(activeList, false, userId));
        }
        if (recyclerInactive != null) {
            recyclerInactive.setHasFixedSize(true);
            recyclerInactive.setItemViewCacheSize(20);
            recyclerInactive.setRecycledViewPool(sharedPool);
            recyclerInactive.setLayoutManager(new LinearLayoutManager(getContext()));
            recyclerInactive.setNestedScrollingEnabled(false);
            recyclerInactive.setAdapter(new SquadAdapter(inactiveList, true, userId));
        }
        if (recyclerPending != null) {
            recyclerPending.setHasFixedSize(true);
            recyclerPending.setItemViewCacheSize(20);
            recyclerPending.setRecycledViewPool(sharedPool);
            recyclerPending.setLayoutManager(new LinearLayoutManager(getContext()));
            recyclerPending.setNestedScrollingEnabled(false);
            recyclerPending.setAdapter(new SquadAdapter(pendingList, false, userId));
        }
    }

    private void setupClickListeners() {
        if (copyButton != null) {
            copyButton.setOnClickListener(v -> copyReferralCode());
        }
        if (inviteButton != null) {
            inviteButton.setOnClickListener(v -> shareReferralSheet());
        }
        if (shareRateCardButton != null) {
            shareRateCardButton.setOnClickListener(v -> {
                if (getActivity() == null || getContext() == null) return;
                ShareCardGenerator.share(getContext(), ShareCardGenerator.buildRateCardData(getContext()));
            });
        }
    }

    private void loadReferralData() {
        // Use UserRepository (single source of truth) for referral code and ambassador status
        UserRepository.UserProfile currentUser = UserRepository.getInstance().getCurrentUser();
        String fetched = currentUser.referralCode;
        if (fetched != null && !fetched.isEmpty() && !fetched.equals("XXXXXX")) {
            currentReferralCode = fetched;
            if (referralCode != null) referralCode.setText(fetched);
        } else if (currentReferralCode == null || currentReferralCode.isEmpty()) {
            currentReferralCode = generateReferralCode(userId);
            if (referralCode != null) referralCode.setText(currentReferralCode);
        }

        // Ambassador status from UserRepository
        isAmbassador = currentUser.isAmbassador;
        if (ambassadorBadge != null) {
            ambassadorBadge.setVisibility(isAmbassador ? View.VISIBLE : View.GONE);
        }
        if (creatorStatsCard != null) {
            creatorStatsCard.setVisibility(isAmbassador ? View.VISIBLE : View.GONE);
        }

        loadSquadMembers();
        loadStandings();
        if (referralSkeletonOverlay != null) SkeletonLoader.hide(referralSkeletonOverlay);
    }

    private void loadSquadMembers() {
        FirebaseUser fUser = FirebaseAuth.getInstance().getCurrentUser();
        if (fUser != null) {
            userId = fUser.getUid();
        } else if (UserRepository.getInstance().getCurrentUser() != null && !TextUtils.isEmpty(UserRepository.getInstance().getCurrentUser().uid)) {
            userId = UserRepository.getInstance().getCurrentUser().uid;
        }

        if (userId == null || userId.isEmpty()) {
            refreshUI();
            return;
        }

        final Map<String, ReferralInfo> squadMap = new LinkedHashMap<>();
        final DatabaseReference rootRef = FirebaseDatabase.getInstance().getReference();
        final AtomicInteger pendingQueries = new AtomicInteger(3);

        Runnable onAllQueriesDone = () -> {
            if (pendingQueries.decrementAndGet() <= 0) {
                activeList.clear();
                inactiveList.clear();
                pendingList.clear();

                for (ReferralInfo info : squadMap.values()) {
                    String status = info.getStatus();
                    int v2ActiveDays = info.getV2ActiveDays();

                    if ("verified".equalsIgnoreCase(status) || v2ActiveDays >= 3) {
                        info.setStatus("verified");
                        if (info.isActive()) {
                            activeList.add(info);
                        } else {
                            inactiveList.add(info);
                        }
                    } else {
                        pendingList.add(info);
                    }
                }

                // Update UserRepository so Mining & Home reflect verified referrals immediately
                UserRepository.UserProfile currentUser = UserRepository.getInstance().getCurrentUser();
                int verifiedCount = activeList.size() + inactiveList.size();
                int totalCount = squadMap.size();
                if (currentUser != null && currentUser.verifiedReferrals != verifiedCount) {
                    currentUser.verifiedReferrals = verifiedCount;
                    rootRef.child("users").child(userId).child("verifiedReferrals").setValue(verifiedCount);
                    rootRef.child("users").child(userId).child("referralCount").setValue(totalCount);
                }

                runOnUiThreadSafe(ReferralFragment.this::refreshUI);
            }
        };

        // Source 1: Query users where referredBy == userId (guaranteed read permission via users node)
        rootRef.child("users").orderByChild("referredBy").equalTo(userId).limitToFirst(100)
                .addListenerForSingleValueEvent(new ValueEventListener() {
                    @Override
                    public void onDataChange(@NonNull DataSnapshot snap) {
                        if (snap.exists() && snap.hasChildren()) {
                            for (DataSnapshot child : snap.getChildren()) {
                                String inviteeUid = child.getKey();
                                if (inviteeUid == null || inviteeUid.equals(userId)) continue;

                                ReferralInfo info = new ReferralInfo();
                                info.setUserId(inviteeUid);

                                String uname = child.child("username").getValue(String.class);
                                if (uname == null || uname.trim().isEmpty()) {
                                    uname = child.child("displayName").getValue(String.class);
                                }
                                if (uname == null || uname.trim().isEmpty()) {
                                    uname = "Lynx Pioneer";
                                }
                                info.setUsername(uname);

                                Long joinTs = child.child("createdAt").getValue(Long.class);
                                if (joinTs == null) joinTs = child.child("joinedAt").getValue(Long.class);
                                if (joinTs != null) info.setJoinDate(joinTs);

                                Integer activeDays = child.child("v2ActiveDays").getValue(Integer.class);
                                if (activeDays != null) info.setV2ActiveDays(activeDays);

                                String refStatus = child.child("referralStatus").getValue(String.class);
                                Boolean refVerified = child.child("referralVerified").getValue(Boolean.class);
                                if (Boolean.TRUE.equals(refVerified) || "verified".equalsIgnoreCase(refStatus) || (activeDays != null && activeDays >= 3)) {
                                    info.setStatus("verified");
                                } else {
                                    info.setStatus("pending");
                                }

                                Boolean isSessionActive = child.child("isSessionActive").getValue(Boolean.class);
                                Long lastActiveAt = child.child("lastActiveAt").getValue(Long.class);
                                boolean active = Boolean.TRUE.equals(isSessionActive) ||
                                        (lastActiveAt != null && (System.currentTimeMillis() - lastActiveAt < 24 * 3600 * 1000L));
                                info.setActive(active);

                                squadMap.put(inviteeUid, info);
                            }
                        }
                        onAllQueriesDone.run();
                    }

                    @Override
                    public void onCancelled(@NonNull DatabaseError error) {
                        Log.w(TAG, "users.referredBy query note: " + error.getMessage());
                        onAllQueriesDone.run();
                    }
                });

        // Source 2: Legacy users/{userId}/referrals
        rootRef.child("users").child(userId).child("referrals").limitToFirst(100)
                .addListenerForSingleValueEvent(new ValueEventListener() {
                    @Override
                    public void onDataChange(@NonNull DataSnapshot snap) {
                        if (snap.exists() && snap.hasChildren()) {
                            for (DataSnapshot child : snap.getChildren()) {
                                String key = child.getKey();
                                if (key == null || squadMap.containsKey(key)) continue;
                                ReferralInfo info = child.getValue(ReferralInfo.class);
                                if (info != null) {
                                    if (info.getUserId() == null || info.getUserId().isEmpty()) {
                                        info.setUserId(key);
                                    }
                                    squadMap.put(key, info);
                                }
                            }
                        }
                        onAllQueriesDone.run();
                    }

                    @Override
                    public void onCancelled(@NonNull DatabaseError error) {
                        onAllQueriesDone.run();
                    }
                });

        // Source 3: user_referrals/{userId} (handled gracefully if cloud rules disallow it)
        rootRef.child("user_referrals").child(userId).limitToFirst(100)
                .addListenerForSingleValueEvent(new ValueEventListener() {
                    @Override
                    public void onDataChange(@NonNull DataSnapshot snap) {
                        if (snap.exists() && snap.hasChildren()) {
                            for (DataSnapshot child : snap.getChildren()) {
                                String key = child.getKey();
                                if (key == null || squadMap.containsKey(key)) continue;
                                ReferralInfo info = child.getValue(ReferralInfo.class);
                                if (info != null) {
                                    if (info.getUserId() == null || info.getUserId().isEmpty()) {
                                        info.setUserId(key);
                                    }
                                    squadMap.put(key, info);
                                }
                            }
                        }
                        onAllQueriesDone.run();
                    }

                    @Override
                    public void onCancelled(@NonNull DatabaseError error) {
                        Log.d(TAG, "user_referrals fallback handled: " + error.getMessage());
                        onAllQueriesDone.run();
                    }
                });
    }

    private void refreshUI() {
        if (!isAdded()) return;

        // Boost: first 10 active at +5% each, beyond 10 at +2% each — NO cap
        int active = activeList.size();
        int idle = inactiveList.size();
        int total = activeList.size() + inactiveList.size() + pendingList.size();
        double boostPercent = SquadBoostMath.computeBoostPct(active);
        double idleLossPercent = SquadBoostMath.computeIdleLossPct(active, idle);

        if (squadBoostPercent != null) {
            squadBoostPercent.setText("+" + (int) boostPercent + "%");
        }
        if (squadBoostSubtitle != null) {
            int squadSize = active + idle;
            String text = "Active Squad Boost: +" + (int) boostPercent + "% (" + active + "/" + squadSize + " Online)";
            if (idleLossPercent > 0) {
                text += " · +" + (int) idleLossPercent + "% Paused (" + idle + " Idle)";
            }
            squadBoostSubtitle.setText(text);
        }
        if (squadActiveCount != null) {
            squadActiveCount.setText(active + " Active");
        }

        // Trust Circle: +4% per verified member (max 5 / +20%), unlocks at 3 active days.
        UserRepository.UserProfile u = UserRepository.getInstance().getCurrentUser();
        int trustMembers = u != null ? Math.max(0, Math.min(5, u.trustCircleCount)) : 0;
        boolean unlocked = UserRepository.getInstance().isTrustCircleUnlocked();
        if (trustCirclePercent != null) {
            trustCirclePercent.setText("+" + (int) (trustMembers * 4) + "%");
        }
        if (trustCircleSubtitle != null) {
            trustCircleSubtitle.setText(unlocked
                    ? trustMembers + " / 5 verified • +4% each"
                    : "Unlocks at 3 active days • " + trustMembers + " / 5 verified");
        }
        if (trustCircleCount != null) {
            trustCircleCount.setText(trustMembers + " Active");
        }

        // Weekly Squad Sprint: shared goal of 5 active teammates this week.
        int sprintGoal = 5;
        int sprintActive = Math.min(active, sprintGoal);
        int sprintPct = (int) (sprintActive * 100 / sprintGoal);
        if (weeklySprintPercent != null) {
            weeklySprintPercent.setText(sprintPct + "%");
        }
        if (weeklySprintBar != null) {
            weeklySprintBar.setProgress(sprintPct);
        }
        if (weeklySprintSubtitle != null) {
            weeklySprintSubtitle.setText(sprintActive + " / " + sprintGoal
                    + " active teammates this week"
                    + (sprintPct >= 100 ? " • Goal reached!" : ""));
        }

        if (activeCountBadge != null) activeCountBadge.setText(String.valueOf(active));
        if (inactiveCountBadge != null) inactiveCountBadge.setText(String.valueOf(inactiveList.size()));
        if (pendingCountBadge != null) pendingCountBadge.setText(String.valueOf(pendingList.size()));
        if (pendingSubtitle != null) {
                        pendingSubtitle.setText("Teammates must complete 3 active days (v2ActiveDays >= 3) on a unique device to verify. Self-referral farming is blocked.");
        }

        // Creator Stats (ambassador only)
        if (isAmbassador) {
            if (creatorTotalInstalls != null) {
                creatorTotalInstalls.setText(String.valueOf(total));
            }
            if (creatorVerifiedReferrals != null) {
                creatorVerifiedReferrals.setText(String.valueOf(active));
            }
            if (creatorActiveToday != null) {
                creatorActiveToday.setText(String.valueOf(active));
            }
        }

        RecyclerView.Adapter a1 = recyclerActive != null ? recyclerActive.getAdapter() : null;
        RecyclerView.Adapter a2 = recyclerInactive != null ? recyclerInactive.getAdapter() : null;
        RecyclerView.Adapter a3 = recyclerPending != null ? recyclerPending.getAdapter() : null;
        if (a1 != null) a1.notifyDataSetChanged();
        if (a2 != null) a2.notifyDataSetChanged();
        if (a3 != null) a3.notifyDataSetChanged();
    }

    // ====================================================================
    // Monthly Squad Standings
    // ====================================================================

    private void loadStandings() {
        if (!isAdded() || monthlySquadStandingsCard == null) return;

        MonthlySquadStandingsManager.loadStandings(requireContext(),
                new MonthlySquadStandingsManager.StandingsCallback() {
                    @Override
                    public void onLoaded(List<StandingsEntry> entries, StandingsEntry ownEntry) {
                        if (!isAdded()) return;

                        standingsList.clear();
                        standingsList.addAll(entries);

                        // Own standing row
                        if (ownEntry != null && standingsOwnInvites != null && standingsOwnLyx != null) {
                            standingsOwnInvites.setText(
                                    String.format(Locale.US, getString(R.string.monthly_squad_standings_own_invites),
                                            ownEntry.getVerifiedInvites()));
                            standingsOwnLyx.setText(
                                    String.format(Locale.US, getString(R.string.monthly_squad_standings_own_lyx),
                                            ownEntry.getLyxContribution()));
                        }

                        // Empty state vs list
                        if (standingsList.isEmpty()) {
                            standingsRecycler.setVisibility(android.view.View.GONE);
                            if (standingsEmptyText != null) standingsEmptyText.setVisibility(android.view.View.VISIBLE);
                        } else {
                            standingsRecycler.setVisibility(android.view.View.VISIBLE);
                            if (standingsEmptyText != null) standingsEmptyText.setVisibility(android.view.View.GONE);
                        }

                        if (standingsAdapter != null) standingsAdapter.notifyDataSetChanged();
                    }
                });
    }

    @Override
    public void onDestroyView() {
        super.onDestroyView();
        if (joinHighlightListener != null) {
            UserRepository.getInstance().removeUserDataListener(joinHighlightListener);
            joinHighlightListener = null;
        }
    }

    private void runOnUiThreadSafe(Runnable action) {
        if (!isAdded()) return;
        Activity act = getActivity();
        if (act != null && !act.isFinishing() && !act.isDestroyed()) {
            act.runOnUiThread(action);
        }
    }

    private void copyReferralCode() {
        if (currentReferralCode == null || getContext() == null) return;
        try {
            ClipboardManager clipboard = (ClipboardManager) getContext()
                    .getSystemService(Context.CLIPBOARD_SERVICE);
            if (clipboard != null) {
                ClipData clip = ClipData.newPlainText("Referral Code", currentReferralCode);
                clipboard.setPrimaryClip(clip);
                ToastUtils.showInfo(getContext(), "Referral code copied: " + currentReferralCode);
                if (copyButton != null) HapticUtil.lightClick(copyButton);
            }
        } catch (Exception e) {
            Log.e(TAG, "Error copying referral code", e);
            ToastUtils.showError(getContext(), "Failed to copy referral code");
        }
    }

    /**
     * Native Android Share Sheet with WhatsApp/Telegram-friendly message
     * and Google Play link pre-filled.
     */
    private void shareReferralSheet() {
        if (currentReferralCode == null || !isAdded()) return;
        AnalyticsManager.getInstance(requireContext()).logInviteSent();
        UserRepository.shareReferral(requireActivity(), currentReferralCode);
    }

    @Override
    public void onResume() {
        super.onResume();
        loadReferralData();
        updateAmbassadorSprintBanner();
    }

    /** Remote-driven banner (Remote Config: ambassador_sprint_active/title/subtitle/youtube_url) -
     *  visibility and the video link can be changed live from the Firebase Console. */
    private void updateAmbassadorSprintBanner() {
        if (!isAdded() || getContext() == null || cardRemoteAmbassadorSprint == null) return;
        RemoteConfigManager rc = RemoteConfigManager.getInstance(requireContext());
        if (!rc.isAmbassadorSprintActive()) {
            cardRemoteAmbassadorSprint.setVisibility(View.GONE);
            return;
        }
        cardRemoteAmbassadorSprint.setVisibility(View.VISIBLE);
        if (txtRemoteAmbassadorSprintTitle != null) {
            txtRemoteAmbassadorSprintTitle.setText(rc.getAmbassadorSprintTitle());
        }
        if (txtRemoteAmbassadorSprintSubtitle != null) {
            txtRemoteAmbassadorSprintSubtitle.setText(rc.getAmbassadorSprintSubtitle());
        }
        String youtubeUrl = rc.getAmbassadorYoutubeUrl();
        if (btnRemoteAmbassadorSprintWatch != null) {
            if (youtubeUrl.isEmpty()) {
                btnRemoteAmbassadorSprintWatch.setVisibility(View.GONE);
            } else {
                btnRemoteAmbassadorSprintWatch.setVisibility(View.VISIBLE);
                btnRemoteAmbassadorSprintWatch.setOnClickListener(v -> {
                    try {
                        startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(youtubeUrl)));
                    } catch (Exception e) {
                        Log.w(TAG, "Failed to open ambassador sprint video: " + e.getMessage());
                    }
                });
            }
        }
    }

    private String generateReferralCode(String uid) {
        if (uid == null || uid.isEmpty()) {
            return "LYNX" + (System.currentTimeMillis() % 10000);
        }
        try {
            String encoded = Base64.encodeToString(uid.getBytes(), Base64.NO_WRAP);
            String code = encoded.replaceAll("[^A-Za-z0-9]", "").toUpperCase(Locale.US);
            if (code.length() >= 6) return code.substring(0, 6);
            StringBuilder padded = new StringBuilder(code);
            while (padded.length() < 6) {
                padded.append((char) ('0' + (padded.length() % 10)));
            }
            return padded.toString();
        } catch (Exception e) {
            return "LYNX" + (System.currentTimeMillis() % 10000);
        }
    }

    /**
     * Squad member row. Only inactive-list rows (showPing=true) get a Ping button, each with
     * its own server-enforced 24h cooldown at /users/{inviterUid}/pingCooldowns/{memberUid} -
     * replaces the old single bulk "Ping Inactive Squad" button, which was silently broken in
     * production (no RTDB rule ever granted write access to /ping_requests).
     */
    private static class SquadAdapter extends RecyclerView.Adapter<SquadAdapter.ViewHolder> {
        private final List<ReferralInfo> list;
        private final boolean showPing;
        private final String inviterUid;

        public SquadAdapter(List<ReferralInfo> list, boolean showPing, String inviterUid) {
            this.list = list;
            this.showPing = showPing;
            this.inviterUid = inviterUid;
        }

        @NonNull
        @Override
        public ViewHolder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
            View v = LayoutInflater.from(parent.getContext()).inflate(R.layout.item_squad_member, parent, false);
            return new ViewHolder(v);
        }

        @Override
        public void onBindViewHolder(@NonNull ViewHolder holder, int position) {
            ReferralInfo info = list.get(position);
            String targetUid = info.getUserId();
            holder.username.setText(info.getUsername() != null ? info.getUsername() : targetUid);
            holder.statusDot.setBackgroundResource(
                    showPing ? R.drawable.circle_glow_green : R.drawable.circle_glow_emerald);

            if (!showPing || inviterUid == null || targetUid == null) {
                holder.pingButton.setVisibility(View.GONE);
                return;
            }
            holder.pingButton.setVisibility(View.VISIBLE);
            bindPingButton(holder.pingButton, inviterUid, targetUid);
        }

        private void bindPingButton(MaterialButton btn, String inviterUid, String targetUid) {
            btn.setOnClickListener(null);
            FirebaseDatabase.getInstance().getReference("users").child(inviterUid)
                    .child("pingCooldowns").child(targetUid)
                    .addListenerForSingleValueEvent(new ValueEventListener() {
                        @Override
                        public void onDataChange(@NonNull DataSnapshot snapshot) {
                            Long lastPingAt = snapshot.getValue(Long.class);
                            long now = System.currentTimeMillis();
                            long remaining = PingCooldown.remainingMs(lastPingAt != null ? lastPingAt : 0L, now);
                            if (remaining > 0) {
                                btn.setEnabled(false);
                                btn.setText(formatRemaining(remaining));
                            } else {
                                btn.setEnabled(true);
                                btn.setText("Ping");
                                btn.setOnClickListener(v -> sendPing(btn, inviterUid, targetUid));
                            }
                        }

                        @Override
                        public void onCancelled(@NonNull DatabaseError error) {
                            btn.setEnabled(true);
                            btn.setText("Ping");
                            btn.setOnClickListener(v -> sendPing(btn, inviterUid, targetUid));
                        }
                    });
        }

        private void sendPing(MaterialButton btn, String inviterUid, String targetUid) {
            btn.setEnabled(false);
            btn.setText("Sending...");
            // Single atomic multi-path write spanning two top-level nodes: the per-target
            // cooldown timestamp (whose own .validate rule enforces the real 24h gate) and the
            // ping_requests trigger child the Cloud Function listens on. If the cooldown
            // .validate rejects (re-pinged too soon), the whole write aborts - the trigger
            // never fires for an out-of-cooldown ping.
            DatabaseReference rootRef = FirebaseDatabase.getInstance().getReference();
            Map<String, Object> updates = new HashMap<>();
            updates.put("users/" + inviterUid + "/pingCooldowns/" + targetUid, ServerValue.TIMESTAMP);
            updates.put("ping_requests/" + inviterUid + "/" + targetUid, ServerValue.TIMESTAMP);
            rootRef.updateChildren(updates)
                    .addOnSuccessListener(v -> {
                        btn.setText(formatRemaining(PingCooldown.COOLDOWN_MS));
                    })
                    .addOnFailureListener(e -> {
                        btn.setEnabled(true);
                        btn.setText("Ping");
                    });
        }

        private static String formatRemaining(long ms) {
            long h = ms / 3600000;
            long m = (ms % 3600000) / 60000;
            if (h > 0) return h + "h " + m + "m";
            return Math.max(m, 1) + "m";
        }

        @Override
        public int getItemCount() {
            return list != null ? list.size() : 0;
        }

        static class ViewHolder extends RecyclerView.ViewHolder {
            TextView username;
            View statusDot;
            MaterialButton pingButton;
            public ViewHolder(@NonNull View itemView) {
                super(itemView);
                username = itemView.findViewById(R.id.memberUsername);
                statusDot = itemView.findViewById(R.id.memberStatusDot);
                pingButton = itemView.findViewById(R.id.memberPingButton);
            }
        }
    }

    private static class StandingsAdapter extends RecyclerView.Adapter<StandingsAdapter.ViewHolder> {
        private final List<StandingsEntry> list;

        public StandingsAdapter(List<StandingsEntry> list) {
            this.list = list;
        }

        @NonNull
        @Override
        public ViewHolder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
            View v = LayoutInflater.from(parent.getContext()).inflate(R.layout.item_standings_entry, parent, false);
            return new ViewHolder(v);
        }

        @Override
        public void onBindViewHolder(@NonNull ViewHolder holder, int position) {
            StandingsEntry entry = list.get(position);
            Context context = holder.itemView.getContext();

            holder.rank.setText(String.valueOf(entry.getRank()));
            holder.username.setText(entry.getUsername() != null ? entry.getUsername() : "Lynx Node");
            holder.invites.setText(String.format(Locale.US, "%d", entry.getVerifiedInvites()));
            holder.lyx.setText(String.format(Locale.US, "%.2f", entry.getLyxContribution()));

            if (entry.isOwn()) {
                int accent = context.getResources().getColor(R.color.colorPrimary, null);
                holder.rank.setTextColor(accent);
                holder.username.setTextColor(accent);
                holder.invites.setTextColor(accent);
                holder.lyx.setTextColor(accent);
            } else {
                int primary = context.getResources().getColor(R.color.textPrimary, null);
                int secondary = context.getResources().getColor(R.color.textSecondary, null);
                holder.rank.setTextColor(secondary);
                holder.username.setTextColor(primary);
                holder.invites.setTextColor(secondary);
                holder.lyx.setTextColor(secondary);
            }
        }

        @Override
        public int getItemCount() {
            return list != null ? list.size() : 0;
        }

        static class ViewHolder extends RecyclerView.ViewHolder {
            TextView rank, username, invites, lyx;
            public ViewHolder(@NonNull View itemView) {
                super(itemView);
                rank = itemView.findViewById(R.id.entryRank);
                username = itemView.findViewById(R.id.entryUsername);
                invites = itemView.findViewById(R.id.entryInvites);
                lyx = itemView.findViewById(R.id.entryLyx);
            }
        }
    }
}
