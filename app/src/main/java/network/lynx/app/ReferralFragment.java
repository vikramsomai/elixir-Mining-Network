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
    private ChristmasSprintCard christmasSprint;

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
    private View btnSquadWinners;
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
            if (getActivity() != null) {
                christmasSprint = new ChristmasSprintCard(getActivity(), view.findViewById(R.id.christmasSprintCard));
            }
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
        btnSquadWinners = view.findViewById(R.id.btnSquadLeaderboardWinners);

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
            recyclerActive.setItemViewCacheSize(20);
            recyclerActive.setRecycledViewPool(sharedPool);
            recyclerActive.setLayoutManager(new LinearLayoutManager(getContext()));
            recyclerActive.setNestedScrollingEnabled(false);
            recyclerActive.setAdapter(new SquadAdapter(activeList, false, userId));
        }
        if (recyclerInactive != null) {
            recyclerInactive.setItemViewCacheSize(20);
            recyclerInactive.setRecycledViewPool(sharedPool);
            recyclerInactive.setLayoutManager(new LinearLayoutManager(getContext()));
            recyclerInactive.setNestedScrollingEnabled(false);
            recyclerInactive.setAdapter(new SquadAdapter(inactiveList, true, userId));
        }
        if (recyclerPending != null) {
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
        if (btnSquadWinners != null) {
            btnSquadWinners.setOnClickListener(v -> {
                if (!isAdded()) return;
                startActivity(new android.content.Intent(requireContext(), SquadLeaderboardActivity.class));
            });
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

        // The server returns only this user's own referrals with display-safe fields
        // (economy.js getMyReferrals) - the app can no longer read other users' records.
        EconomyApi.call("getMyReferrals", new EconomyApi.Callback() {
            @Override
            public void onSuccess(@NonNull Map<String, Object> r) {
                activeList.clear();
                inactiveList.clear();
                pendingList.clear();
                Object raw = r.get("referrals");
                if (raw instanceof List) {
                    for (Object o : (List<?>) raw) {
                        if (!(o instanceof Map)) continue;
                        @SuppressWarnings("unchecked")
                        Map<String, Object> m = (Map<String, Object>) o;
                        ReferralInfo info = new ReferralInfo();
                        info.setUserId(EconomyApi.s(m, "userId"));
                        String uname = EconomyApi.s(m, "username");
                        info.setUsername(uname != null ? uname : "Lynx Pioneer");
                        long join = EconomyApi.l(m, "joinDate");
                        if (join > 0) info.setJoinDate(join);
                        info.setV2ActiveDays((int) EconomyApi.l(m, "v2ActiveDays"));
                        info.setStatus("verified".equals(EconomyApi.s(m, "status")) ? "verified" : "pending");
                        info.setActive(EconomyApi.b(m, "isActive"));
                        info.setMiningNow(EconomyApi.b(m, "miningNow"));
                        if ("verified".equals(info.getStatus())) {
                            if (info.isActive()) activeList.add(info); else inactiveList.add(info);
                        } else {
                            pendingList.add(info);
                        }
                    }
                }
                UserRepository.UserProfile currentUser = UserRepository.getInstance().getCurrentUser();
                if (currentUser != null) currentUser.verifiedReferrals = (int) EconomyApi.l(r, "verified");
                runOnUiThreadSafe(ReferralFragment.this::refreshUI);
            }

            @Override
            public void onError(@NonNull String message) {
                Log.w(TAG, "getMyReferrals failed: " + message);
                runOnUiThreadSafe(ReferralFragment.this::refreshUI);
            }
        });
    }

    private void refreshUI() {
        if (!isAdded()) return;

        // Boost as the server pays it: +5% per verified teammate mining right now, capped.
        int active = activeList.size();
        int idle = inactiveList.size();
        int total = activeList.size() + inactiveList.size() + pendingList.size();
        int miningNow = 0;
        for (ReferralInfo r : activeList) if (r.isMiningNow()) miningNow++;
        int verified = active + idle;
        UserRepository.UserProfile me = UserRepository.getInstance().getCurrentUser();
        boolean ambassador = me != null && me.isAmbassador;
        double boostPercent = SquadBoostMath.computeBoostPct(miningNow, ambassador);
        double idleLossPercent = SquadBoostMath.computeIdleLossPct(miningNow, verified - miningNow, ambassador);

        if (squadBoostPercent != null) {
            squadBoostPercent.setText("+" + (int) boostPercent + "%");
        }
        if (squadBoostSubtitle != null) {
            // The big number above already shows the boost: say where it comes from.
            String text = miningNow + " of " + verified + " verified teammates mining now";
            if (idleLossPercent > 0) {
                text += " · +" + (int) idleLossPercent + "% more if the rest mine";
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
                    + (sprintPct >= 100 ? " • Goal reached" : ""));
        }

        if (activeCountBadge != null) activeCountBadge.setText(String.valueOf(active));
        if (inactiveCountBadge != null) inactiveCountBadge.setText(String.valueOf(inactiveList.size()));
        if (pendingCountBadge != null) pendingCountBadge.setText(String.valueOf(pendingList.size()));
        if (pendingSubtitle != null) {
                        pendingSubtitle.setText("Friends are verified after 3 active days on their own device. Duplicate accounts don't count.");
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
                        // The text sits inside the standingsEmpty container (gone by default):
                        // toggling only the text left the empty state invisible.
                        android.view.View emptyBox = getView() != null ? getView().findViewById(R.id.standingsEmpty) : null;
                        boolean empty = standingsList.isEmpty();
                        standingsRecycler.setVisibility(empty ? android.view.View.GONE : android.view.View.VISIBLE);
                        if (emptyBox != null) emptyBox.setVisibility(empty ? android.view.View.VISIBLE : android.view.View.GONE);
                        if (standingsEmptyText != null) standingsEmptyText.setVisibility(empty ? android.view.View.VISIBLE : android.view.View.GONE);

                        if (standingsAdapter != null) standingsAdapter.notifyDataSetChanged();
                    }
                });
    }

    @Override
    public void onDestroyView() {
        super.onDestroyView();
        if (christmasSprint != null) christmasSprint.stop();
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
        if (christmasSprint != null) christmasSprint.show();
    }

    @Override
    public void onPause() {
        super.onPause();
        if (christmasSprint != null) christmasSprint.stop();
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
        // Single locale-safe implementation (a default-locale toUpperCase() turned "i" into
        // a dotted "İ" on Turkish phones, giving codes nobody could type).
        return ReferralUtils.generateReferralCode(uid);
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
            // Tag the (recyclable) button with the member this bind is for; the async lookup
            // below must not paint its result onto a row that now shows a different member.
            btn.setTag(targetUid);
            FirebaseDatabase.getInstance().getReference("users").child(inviterUid)
                    .child("pingCooldowns").child(targetUid)
                    .addListenerForSingleValueEvent(new ValueEventListener() {
                        @Override
                        public void onDataChange(@NonNull DataSnapshot snapshot) {
                            if (!targetUid.equals(btn.getTag())) return; // row recycled
                            long lastPingAt = UserDataSanitizer.coerceLong(snapshot.getValue(), 0L);
                            long now = System.currentTimeMillis();
                            long remaining = PingCooldown.remainingMs(lastPingAt, now);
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
                            if (!targetUid.equals(btn.getTag())) return; // row recycled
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
                        if (!targetUid.equals(btn.getTag())) return; // row recycled
                        btn.setText(formatRemaining(PingCooldown.COOLDOWN_MS));
                    })
                    .addOnFailureListener(e -> {
                        if (!targetUid.equals(btn.getTag())) return; // row recycled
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
