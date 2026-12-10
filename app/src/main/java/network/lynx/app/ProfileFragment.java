package network.lynx.app;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.net.Uri;
import android.os.Bundle;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.appcompat.app.AlertDialog;
import androidx.core.content.ContextCompat;
import androidx.fragment.app.Fragment;

import com.google.android.material.bottomsheet.BottomSheetDialog;
import com.google.android.material.button.MaterialButton;
import com.google.android.material.switchmaterial.SwitchMaterial;
import com.google.firebase.auth.FirebaseAuth;
import com.google.firebase.auth.FirebaseUser;
import com.google.firebase.database.DataSnapshot;
import com.google.firebase.database.DatabaseError;
import com.google.firebase.database.DatabaseReference;
import com.google.firebase.database.FirebaseDatabase;
import com.google.firebase.database.ValueEventListener;

import network.lynx.app.components.StatCard;
import network.lynx.app.ToastUtils;

public class ProfileFragment extends Fragment {

    // User Info
    private TextView profileName, profileUsername;
    private View profileEditIcon;
    private TextView profileAvatarInitial;
    // Account & Security
    private TextView accountEmailText, accountDeviceText;
    private View accountPasswordRow, accountLogoutRow, accountDeleteRow;
    private AccountActions accountActions;
    // Node ID (single source of truth: UserRepository.getNodeHexId()/getShortNodeHexId())
    private View profileNodeIdPill;
    private TextView profileNodeIdText;
    private ImageView profileNodeIdCopyIcon;
    private UserRepository.UserDataListener nodeIdUserDataListener;
    // OG Legend
    private View profileOgBadgeRow;
    // Ambassador
    private ImageView profileAmbassadorBadge;
    // Badges
    private StatCard badgeOgPioneer, badgeEarlyAdopter, badgeStreak7;
    private StatCard badgeCoreCircle5, badgeSquad10, badgeAmbassadorCard;
    // Token Milestone Badges
    private StatCard badgeTierBronze, badgeTierSilver, badgeTierGold;
    private StatCard badgeTierPlatinum, badgeTierDiamond, badgeTierLegend;
    // Email Verification Status UI
    private ImageView profileVerifyEmailIcon;
    private TextView profileVerifyEmailTitle, profileVerifyEmailSubtitle, profileVerifyEmailStatusPill;
    // Verified badge
    private ImageView profileVerifiedBadge;
    // Season History & Vault
    private View profileSeasonVaultCard;
    private LinearLayout profileActiveSeasonRow;
    private TextView profileActiveSeasonLabel, profileActiveSeasonRange, profileActiveSeasonCoins, profileActiveSeasonCountdown;
    private LinearLayout profileLegacySeasonRow;
    private TextView profileLegacySeasonLabel, profileLegacySeasonPill, profileLegacySeasonCoins, profileLegacySeasonSubtitle;
    private LinearLayout profileArchivedSeasonsSection, profileArchivedSeasonsList;
    private View profileBadgesSection;
    private LinearLayout profileBadgesGrid;
    // Compliance & Info
    private View profileWalletCard, profileWhitepaperCard;
    private View profileTermsCard, profilePrivacyCard, profileImportantNoteCard, profilePrivacyOptionsCard;
    // Log Out
    private View profileLogoutCard;
    // Delete Account
    private View profileDeleteCard;
    // Notifications
    private View profileNotificationsCard;
    private View profileVerifyEmailCard;
    // Eligibility
    private View profileEligibilityCard;
    private TextView profileEligibilityStatus;
    private LinearLayout profileEligibilityRequirements;
    private TextView profileEligibilityBalance;
    // Season & Badges nav card
    private View profileSeasonHubCard;
    private View profileAnnouncementsCard;
    private View profileHowItWorksCard;
    private TextView profileSeasonHubSubtitle;
    // Pioneer verification checklist
    private LinearLayout profileVerificationRows;

    private SharedPreferences notifPrefs;
    private SeasonTimeHelper seasonTimeHelper;
    private String lastProfileSeasonLabel = "";
    private String lastProfileSeasonCountdown = "";
    private String lastProfileSeasonCoins = "";
    private boolean profileSeasonRangeSet = false;
    private static final String PREFS_NOTIF = "notif_prefs";
    private static final String KEY_NOTIF_SESSION = "notif_session";
    private static final String KEY_NOTIF_SQUAD = "notif_squad";
    private static final String KEY_NOTIF_STREAK = "notif_streak";
    private static final String KEY_NOTIF_NEWS = "notif_news";

    @Override
    public void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        notifPrefs = requireContext().getSharedPreferences(PREFS_NOTIF, Context.MODE_PRIVATE);
    }

    @Override
    public View onCreateView(@NonNull LayoutInflater inflater, @Nullable ViewGroup container,
                             @Nullable Bundle savedInstanceState) {
        View view = inflater.inflate(R.layout.fragment_profile, container, false);
        // Status bar top inset is applied once, at the shared fragment container in
        // MainActivity.setupViews() - applying it again here double-stacked the gap.
        initViews(view);
        setupClickListeners();
        if (profileNodeIdText != null) {
            profileNodeIdText.setText(UserRepository.getInstance().getShortNodeHexId());
        }
        nodeIdUserDataListener = user -> {
            if (!isAdded() || profileNodeIdText == null) return;
            requireActivity().runOnUiThread(() ->
                    profileNodeIdText.setText(UserRepository.getInstance().getShortNodeHexId()));
        };
        UserRepository.getInstance().addUserDataListener(nodeIdUserDataListener);
        return view;
    }

    @Override
    public void onResume() {
        super.onResume();
        EmailVerificationHelper.checkVerificationStatus(requireContext(), isVerified -> {
            if (isAdded()) {
                populateUserInfo();
            }
        });
        populateUserInfo();
    }

    @Override
    public void onPause() {
        super.onPause();
        if (seasonTimeHelper != null) {
            seasonTimeHelper.stopLiveUpdates();
        }
    }

    @Override
    public void onDestroyView() {
        super.onDestroyView();
        if (seasonTimeHelper != null) {
            seasonTimeHelper.stopLiveUpdates();
        }
        if (nodeIdUserDataListener != null) {
            UserRepository.getInstance().removeUserDataListener(nodeIdUserDataListener);
            nodeIdUserDataListener = null;
        }
    }

    /** Copies the full "0x"+40-hex Node ID (same value shown on Home & Security) to the clipboard. */
    private void copyNodeIdToClipboard() {
        if (getContext() == null) return;
        try {
            String fullHexId = UserRepository.getInstance().getNodeHexId();
            android.content.ClipboardManager clipboard = (android.content.ClipboardManager)
                    requireContext().getSystemService(Context.CLIPBOARD_SERVICE);
            if (clipboard == null) return;
            android.content.ClipData clip = android.content.ClipData.newPlainText("Lynx Node ID", fullHexId);
            clipboard.setPrimaryClip(clip);
            ToastUtils.showInfo(requireContext(), "Node ID copied");
            HapticUtil.lightClick(profileNodeIdPill);
        } catch (Exception e) {
            if (getContext() != null) ToastUtils.showError(getContext(), "Failed to copy Node ID");
        }
    }

    private View profileSkeletonOverlay;

    private void initViews(View view) {
        profileSkeletonOverlay = view.findViewById(R.id.profileSkeletonOverlay);
        if (profileSkeletonOverlay != null) SkeletonLoader.show(profileSkeletonOverlay);
        profileName = view.findViewById(R.id.profileName);
        profileUsername = view.findViewById(R.id.profileUsername);
        profileEditIcon = view.findViewById(R.id.profileEditIcon);
        profileAvatarInitial = view.findViewById(R.id.profileAvatarInitial);
        accountEmailText = view.findViewById(R.id.accountEmailText);
        accountDeviceText = view.findViewById(R.id.accountDeviceText);
        accountPasswordRow = view.findViewById(R.id.accountPasswordRow);
        accountLogoutRow = view.findViewById(R.id.accountLogoutRow);
        accountDeleteRow = view.findViewById(R.id.accountDeleteRow);
        profileNodeIdPill = view.findViewById(R.id.profileNodeIdPill);
        profileNodeIdText = view.findViewById(R.id.profileNodeIdText);
        profileNodeIdCopyIcon = view.findViewById(R.id.profileNodeIdCopyIcon);
        profileOgBadgeRow = view.findViewById(R.id.profileOgBadgeRow);
        profileAmbassadorBadge = view.findViewById(R.id.profileAmbassadorBadge);

        profileVerifyEmailIcon = view.findViewById(R.id.profileVerifyEmailIcon);
        profileVerifyEmailTitle = view.findViewById(R.id.profileVerifyEmailTitle);
        profileVerifyEmailSubtitle = view.findViewById(R.id.profileVerifyEmailSubtitle);
        profileVerifyEmailStatusPill = view.findViewById(R.id.profileVerifyEmailStatusPill);
        profileWalletCard = view.findViewById(R.id.profileWalletCard);
        profileWhitepaperCard = view.findViewById(R.id.profileWhitepaperCard);
        profileTermsCard = view.findViewById(R.id.profileTermsCard);
        profilePrivacyCard = view.findViewById(R.id.profilePrivacyCard);
        profilePrivacyOptionsCard = view.findViewById(R.id.profilePrivacyOptionsCard);
        profileImportantNoteCard = view.findViewById(R.id.profileImportantNoteCard);
        profileNotificationsCard = view.findViewById(R.id.profileNotificationsCard);
        profileVerifiedBadge = view.findViewById(R.id.profileVerifiedBadge);
        profileVerifyEmailCard = view.findViewById(R.id.profileVerifyEmailCard);
        profileSeasonHubCard = view.findViewById(R.id.profileSeasonHubCard);
        profileAnnouncementsCard = view.findViewById(R.id.profileAnnouncementsCard);
        profileHowItWorksCard = view.findViewById(R.id.profileHowItWorksCard);
        profileSeasonHubSubtitle = view.findViewById(R.id.profileSeasonHubSubtitle);
        profileActiveSeasonRow = view.findViewById(R.id.profileActiveSeasonRow);
        profileActiveSeasonLabel = view.findViewById(R.id.profileActiveSeasonLabel);
        profileActiveSeasonRange = view.findViewById(R.id.profileActiveSeasonRange);
        profileActiveSeasonCoins = view.findViewById(R.id.profileActiveSeasonCoins);
        profileActiveSeasonCountdown = view.findViewById(R.id.profileActiveSeasonCountdown);
        profileLegacySeasonRow = view.findViewById(R.id.profileLegacySeasonRow);
        profileLegacySeasonLabel = view.findViewById(R.id.profileLegacySeasonLabel);
        profileLegacySeasonPill = view.findViewById(R.id.profileLegacySeasonPill);
        profileLegacySeasonCoins = view.findViewById(R.id.profileLegacySeasonCoins);

        TextView profileVersion = view.findViewById(R.id.profileVersion);
        if (profileVersion != null) {
            profileVersion.setText("Version " + BuildConfig.VERSION_NAME);
        }
        profileVerificationRows = view.findViewById(R.id.profileVerificationRows);
    }

    private void populateUserInfo() {
        if (!isAdded()) return;

        UserRepository.UserProfile user = UserRepository.getInstance().getCurrentUser();

        String username = user.username;
        FirebaseUser fuser = FirebaseAuth.getInstance().getCurrentUser();
        if (username == null || username.trim().isEmpty()) {
            if (fuser != null) {
                username = UserRepository.generateFallbackUsername(fuser.getEmail(), fuser.getUid());
            } else {
                username = "lynx_user";
            }
        }
        if (username != null && !username.trim().isEmpty()) {
            String trimmed = username.trim();
            profileName.setText(trimmed);
            String cleanHandle = trimmed.toLowerCase(Locale.US).replaceAll("\\s+", "_");
            profileUsername.setText("@" + cleanHandle);
            if (profileAvatarInitial != null) {
                profileAvatarInitial.setText(trimmed.substring(0, 1).toUpperCase(Locale.US));
            }
        } else {
            profileName.setText("");
            profileUsername.setText("");
        }

        if (profileNodeIdText != null) {
            profileNodeIdText.setText(UserRepository.getInstance().getShortNodeHexId());
        }

        // Season History & Vault (season coins from UserRepository)
        populateSeasonVaultUI(user);

        // Badges from UserRepository
        boolean hasAnyBadge = false;

        if (badgeOgPioneer != null) {
            boolean unlocked = user.isOgLegend;
            badgeOgPioneer.setVisibility(unlocked ? View.VISIBLE : View.GONE);
            if (unlocked) {
                badgeOgPioneer.setLabel("OG Pioneer");
                badgeOgPioneer.setValue("Season 1 Founder");
                badgeOgPioneer.setSubtitle("Founding member");
                hasAnyBadge = true;
            }
        }

        if (badgeEarlyAdopter != null) {
            badgeEarlyAdopter.setVisibility(View.GONE);
        }

        if (badgeStreak7 != null) {
            boolean unlocked = user.streakCount >= 7;
            badgeStreak7.setVisibility(unlocked ? View.VISIBLE : View.GONE);
            if (unlocked) {
                badgeStreak7.setLabel("Streak Master");
                badgeStreak7.setValue(user.streakCount + " Days");
                badgeStreak7.setSubtitle("7+ day streak");
                hasAnyBadge = true;
            }
        }

        if (badgeCoreCircle5 != null) {
            badgeCoreCircle5.setVisibility(View.GONE);
        }

        if (badgeSquad10 != null) {
            boolean unlocked = user.verifiedReferrals >= 10;
            badgeSquad10.setVisibility(unlocked ? View.VISIBLE : View.GONE);
            if (unlocked) {
                badgeSquad10.setLabel("Squad Leader");
                badgeSquad10.setValue(user.verifiedReferrals + " Pioneers");
                badgeSquad10.setSubtitle("10+ verified invites");
                hasAnyBadge = true;
            }
        }

        if (badgeAmbassadorCard != null) {
            boolean unlocked = user.isAmbassador;
            badgeAmbassadorCard.setVisibility(unlocked ? View.VISIBLE : View.GONE);
            if (unlocked) {
                badgeAmbassadorCard.setLabel("Ambassador");
                badgeAmbassadorCard.setValue("Official");
                badgeAmbassadorCard.setSubtitle("Network ambassador");
                hasAnyBadge = true;
            }
        }

        // Token Earned Milestone Badges
        double totalTokens = UserRepository.getInstance().getLiveLifetimeBalance();
        if (badgeTierBronze != null) {
            boolean unlocked = totalTokens >= 100.0;
            badgeTierBronze.setVisibility(unlocked ? View.VISIBLE : View.GONE);
            if (unlocked) {
                badgeTierBronze.setLabel("Bronze Earner");
                badgeTierBronze.setValue("100+ LYX");
                badgeTierBronze.setSubtitle("Tier 1 Milestone");
                hasAnyBadge = true;
            }
        }
        if (badgeTierSilver != null) {
            boolean unlocked = totalTokens >= 500.0;
            badgeTierSilver.setVisibility(unlocked ? View.VISIBLE : View.GONE);
            if (unlocked) {
                badgeTierSilver.setLabel("Silver Earner");
                badgeTierSilver.setValue("500+ LYX");
                badgeTierSilver.setSubtitle("Tier 2 Milestone");
                hasAnyBadge = true;
            }
        }
        if (badgeTierGold != null) {
            boolean unlocked = totalTokens >= 1000.0;
            badgeTierGold.setVisibility(unlocked ? View.VISIBLE : View.GONE);
            if (unlocked) {
                badgeTierGold.setLabel("Gold Earner");
                badgeTierGold.setValue("1K+ LYX");
                badgeTierGold.setSubtitle("Tier 3 Milestone");
                hasAnyBadge = true;
            }
        }
        if (badgeTierPlatinum != null) {
            boolean unlocked = totalTokens >= 5000.0;
            badgeTierPlatinum.setVisibility(unlocked ? View.VISIBLE : View.GONE);
            if (unlocked) {
                badgeTierPlatinum.setLabel("Platinum Earner");
                badgeTierPlatinum.setValue("5K+ LYX");
                badgeTierPlatinum.setSubtitle("Tier 4 Milestone");
                hasAnyBadge = true;
            }
        }
        if (badgeTierDiamond != null) {
            boolean unlocked = totalTokens >= 10000.0;
            badgeTierDiamond.setVisibility(unlocked ? View.VISIBLE : View.GONE);
            if (unlocked) {
                badgeTierDiamond.setLabel("Diamond Earner");
                badgeTierDiamond.setValue("10K+ LYX");
                badgeTierDiamond.setSubtitle("Tier 5 Milestone");
                hasAnyBadge = true;
            }
        }
        if (badgeTierLegend != null) {
            boolean unlocked = totalTokens >= 25000.0;
            badgeTierLegend.setVisibility(unlocked ? View.VISIBLE : View.GONE);
            if (unlocked) {
                badgeTierLegend.setLabel("Flame Legend");
                badgeTierLegend.setValue("25K+ LYX");
                badgeTierLegend.setSubtitle("Apex Tier");
                hasAnyBadge = true;
            }
        }

        if (profileBadgesSection != null) {
            profileBadgesSection.setVisibility(hasAnyBadge ? View.VISIBLE : View.GONE);
        }

        if (profileBadgesGrid != null) {
            for (int i = 0; i < profileBadgesGrid.getChildCount(); i++) {
                View row = profileBadgesGrid.getChildAt(i);
                if (row instanceof android.view.ViewGroup) {
                    android.view.ViewGroup vg = (android.view.ViewGroup) row;
                    boolean hasVisibleChild = false;
                    for (int j = 0; j < vg.getChildCount(); j++) {
                        if (vg.getChildAt(j).getVisibility() == View.VISIBLE) {
                            hasVisibleChild = true;
                            break;
                        }
                    }
                    row.setVisibility(hasVisibleChild ? View.VISIBLE : View.GONE);
                }
            }
        }

        // OG Legend badge
        if (profileOgBadgeRow != null) {
            profileOgBadgeRow.setVisibility(user.isOgLegend ? View.VISIBLE : View.GONE);
        }

        // Ambassador badge
        if (profileAmbassadorBadge != null) {
            profileAmbassadorBadge.setVisibility(user.isAmbassador ? View.VISIBLE : View.GONE);
        }

        // Verified badge & Email Verification Status Card
        boolean isEmailVerified = user.emailVerified;
        com.google.firebase.auth.FirebaseUser fbUser = com.google.firebase.auth.FirebaseAuth.getInstance().getCurrentUser();
        if (fbUser != null && fbUser.isEmailVerified()) {
            isEmailVerified = true;
            user.emailVerified = true;
        }

        if (profileVerifiedBadge != null) {
            profileVerifiedBadge.setVisibility(isEmailVerified ? View.VISIBLE : View.GONE);
        }

        if (profileVerifyEmailStatusPill != null) {
            if (isEmailVerified) {
                profileVerifyEmailStatusPill.setText("Verified node");
                profileVerifyEmailStatusPill.setTextColor(android.graphics.Color.parseColor("#10B981"));
                profileVerifyEmailStatusPill.setBackground(androidx.core.content.ContextCompat.getDrawable(requireContext(), R.drawable.bg_badge_pill_verified));
            } else {
                profileVerifyEmailStatusPill.setText("Unverified");
                profileVerifyEmailStatusPill.setTextColor(android.graphics.Color.parseColor("#EF4444"));
                profileVerifyEmailStatusPill.setBackground(androidx.core.content.ContextCompat.getDrawable(requireContext(), R.drawable.bg_badge_pill_unverified));
            }
        }
        if (profileVerifyEmailSubtitle != null) {
            profileVerifyEmailSubtitle.setText(isEmailVerified
                    ? "Secured with Proof of Human"
                    : "Tap to verify and prevent bot flags");
        }
        if (profileVerifyEmailIcon != null) {
            profileVerifyEmailIcon.setImageTintList(androidx.core.content.ContextCompat.getColorStateList(requireContext(),
                    isEmailVerified ? R.color.accentGreen : R.color.textSecondary));
        }

        try {
            BadgeService.getInstance(requireContext()).evaluateBadges(
                    user.isOgLegend, user.legacyTotalCoins, 2, user.streakCount,
                    0, user.verifiedReferrals, user.isAmbassador, isEmailVerified, user.balance
            );
        } catch (Exception ignored) {}

        // Eligibility Status card
        populateEligibilityUI(user);

        // Pioneer verification checklist (Email / Device Integrity / Season 2 Active)
        renderVerificationChecklist(user, isEmailVerified);

        // Season & Badges nav subtitle (active season + unlocked badge count)
        if (profileSeasonHubSubtitle != null) {
            double tokens = UserRepository.getInstance().getLiveLifetimeBalance();
            int badges = 0;
            if (tokens >= 100) badges++;
            if (tokens >= 500) badges++;
            if (tokens >= 1000) badges++;
            if (tokens >= 5000) badges++;
            if (tokens >= 10000) badges++;
            if (tokens >= 25000) badges++;
            if (user.streakCount >= 7) badges++;
            if (user.verifiedReferrals >= 10) badges++;
            if (user.isAmbassador) badges++;
            if (user.isOgLegend) badges++;
            profileSeasonHubSubtitle.setText("Season 2 • Active • " + badges + " badges");
        }
        if (profileSkeletonOverlay != null) SkeletonLoader.hide(profileSkeletonOverlay);
    }

    private void renderVerificationChecklist(UserRepository.UserProfile user, boolean isEmailVerified) {
        if (!isAdded() || profileVerificationRows == null) return;
        profileVerificationRows.removeAllViews();

        // Email is shown by the card above. "Device" is the one-account-per-device check
        // (multiAccountFlag): it was labelled "Device Integrity ... Pending", but nothing ever
        // re-checks it, so a flagged account showed "Pending" forever.
        boolean devicePassed = user != null && !user.multiAccountFlag;
        boolean seasonActive = user != null
                && (user.isSessionActive || user.v2ActiveDays > 0 || user.seasonCoins > 0);

        addVerificationRow("One account on this device", devicePassed, "Passed", "Shared device", R.color.error_color);
        addVerificationRow("Season 2", seasonActive, "Active", "Not started", R.color.textTertiary);
    }

    private void addVerificationRow(String label, boolean met, String metText, String unmetText, int unmetColor) {
        LinearLayout row = new LinearLayout(requireContext());
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(android.view.Gravity.CENTER_VERTICAL);
        int padV = (int) (6 * getResources().getDisplayMetrics().density);
        row.setPadding(0, padV, 0, padV);

        TextView tv = new TextView(requireContext());
        tv.setText(label);
        tv.setTextSize(14);
        tv.setTextColor(ContextCompat.getColor(requireContext(),
                met ? R.color.textPrimary : R.color.textSecondary));
        tv.setTypeface(null, android.graphics.Typeface.BOLD);
        tv.setLayoutParams(new LinearLayout.LayoutParams(0,
                LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        row.addView(tv);

        TextView status = new TextView(requireContext());
        status.setText(met ? metText : unmetText);
        status.setTextSize(13);
        status.setTypeface(null, android.graphics.Typeface.BOLD);
        status.setTextColor(ContextCompat.getColor(requireContext(),
                met ? R.color.success : unmetColor));
        row.addView(status);

        profileVerificationRows.addView(row);
    }

    private void populateEligibilityUI(UserRepository.UserProfile user) {
        if (!isAdded() || profileEligibilityCard == null) return;

        TokenEligibilityHelper.TokenEligibilityResult result =
                TokenEligibilityHelper.evaluateEligibility(user);

        profileEligibilityCard.setVisibility(View.VISIBLE);

        if (profileEligibilityStatus != null) {
            profileEligibilityStatus.setText(result.isEligible
                    ? "Eligible for future token distribution"
                    : "Not yet eligible — complete the requirements above");
            profileEligibilityStatus.setTextColor(
                    ContextCompat.getColor(requireContext(),
                            result.isEligible ? R.color.success : R.color.textTertiary));
        }

        if (profileEligibilityRequirements != null) {
            profileEligibilityRequirements.removeAllViews();
            for (TokenEligibilityHelper.TokenEligibilityRequirement req : result.requirements) {
                LinearLayout row = new LinearLayout(requireContext());
                row.setOrientation(LinearLayout.HORIZONTAL);
                row.setLayoutParams(new LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT));
                row.setPadding(0, (int) requireContext().getResources().getDimension(R.dimen.spacing_xs),
                        0, (int) requireContext().getResources().getDimension(R.dimen.spacing_xs));

                TextView label = new TextView(requireContext());
                label.setText(req.label);
                label.setTextColor(ContextCompat.getColor(requireContext(), R.color.textPrimary));
                label.setTextSize(13);
                label.setTypeface(null, android.graphics.Typeface.BOLD);
                label.setLayoutParams(new LinearLayout.LayoutParams(
                        0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

                TextView status = new TextView(requireContext());
                status.setText(req.isMet ? "Met" : "In Progress");
                status.setTextColor(ContextCompat.getColor(requireContext(),
                        req.isMet ? R.color.success : R.color.textTertiary));
                status.setTextSize(12);
                status.setTypeface(null, android.graphics.Typeface.BOLD);
                status.setLayoutParams(new LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT));

                row.addView(label);
                row.addView(status);
                profileEligibilityRequirements.addView(row);
            }
        }

        if (profileEligibilityBalance != null) {
            profileEligibilityBalance.setText(TokenEligibilityHelper.formatBalance(result.referralBalanceLyx));
        }
    }

    private void setupClickListeners() {
        // Account actions live on this tab (the separate Account & security screen is gone).
        accountActions = new AccountActions(requireActivity());
        View.OnClickListener editName = v -> {
            if (!isAdded()) return;
            String current = profileName != null ? profileName.getText().toString() : "";
            accountActions.editUsername(current, newName -> {
                if (!isAdded()) return;
                if (profileName != null) profileName.setText(newName);
                if (profileUsername != null) profileUsername.setText("@" + newName);
            });
        };
        if (profileName != null) profileName.setOnClickListener(editName);
        if (profileUsername != null) profileUsername.setOnClickListener(editName);
        if (profileEditIcon != null) profileEditIcon.setOnClickListener(editName);

        com.google.firebase.auth.FirebaseUser fbUser = com.google.firebase.auth.FirebaseAuth.getInstance().getCurrentUser();
        if (accountEmailText != null) {
            String email = fbUser != null ? fbUser.getEmail() : null;
            accountEmailText.setText(email != null && !email.isEmpty() ? email : "Not set");
        }
        if (accountDeviceText != null) accountDeviceText.setText(AccountActions.deviceName());
        if (accountPasswordRow != null) {
            // Google / Facebook sign-ins have no password to reset.
            accountPasswordRow.setVisibility(accountActions.hasPassword() ? View.VISIBLE : View.GONE);
            accountPasswordRow.setOnClickListener(v -> accountActions.resetPassword());
        }
        if (accountLogoutRow != null) accountLogoutRow.setOnClickListener(v -> accountActions.confirmLogout());
        if (accountDeleteRow != null) accountDeleteRow.setOnClickListener(v -> accountActions.confirmDeleteAccount());
        if (profileNodeIdPill != null) {
            profileNodeIdPill.setOnClickListener(v -> copyNodeIdToClipboard());
        }
        if (profileNodeIdCopyIcon != null) {
            profileNodeIdCopyIcon.setOnClickListener(v -> copyNodeIdToClipboard());
        }

        if (profileWalletCard != null) {
            profileWalletCard.setOnClickListener(v -> {
                Activity a = getActivity();
                if (!isAdded() || isDetached() || isStateSaved()
                        || a == null || a.isFinishing() || a.isDestroyed()) {
                    return;
                }
                startActivity(new Intent(a, WalletActivity.class));
            });
        }

        if (profileWhitepaperCard != null) {
            profileWhitepaperCard.setOnClickListener(v -> {
                Activity a = getActivity();
                if (!isAdded() || isDetached() || isStateSaved()
                        || a == null || a.isFinishing() || a.isDestroyed()) {
                    return;
                }
                ExternalLinkHelper.showComingSoonDialog(
                        a,
                        "Whitepaper & Roadmap",
                        "Coming soon. Our official Whitepaper, Litepaper, and Roadmap will be published here shortly.");
            });
        }

        if (profileTermsCard != null) {
            profileTermsCard.setOnClickListener(v ->
                    startActivity(new Intent(requireContext(), TermsConditionActivity.class)));
        }

        if (profilePrivacyCard != null) {
            profilePrivacyCard.setOnClickListener(v ->
                    startActivity(new Intent(requireContext(), PrivacyPolicyActivity.class)));
        }

        if (profilePrivacyOptionsCard != null) {
            profilePrivacyOptionsCard.setVisibility(
                    UmpConsentManager.isPrivacyOptionsRequired(requireContext()) ? View.VISIBLE : View.GONE);
            profilePrivacyOptionsCard.setOnClickListener(v -> {
                if (getActivity() == null) return;
                UmpConsentManager.showPrivacyOptionsForm(requireActivity(), () -> {
                    // Re-check in case the user revoked/changed consent in the form.
                    if (isAdded() && profilePrivacyOptionsCard != null) {
                        profilePrivacyOptionsCard.setVisibility(
                                UmpConsentManager.isPrivacyOptionsRequired(requireContext()) ? View.VISIBLE : View.GONE);
                    }
                });
            });
        }

        if (profileImportantNoteCard != null) {
            profileImportantNoteCard.setOnClickListener(v -> showImportantNoteBottomSheet());
        }

        if (profileSeasonVaultCard != null) {
            profileSeasonVaultCard.setOnClickListener(v -> showSeasonDetailsBottomSheet());
        }

        if (profileNotificationsCard != null) {
            profileNotificationsCard.setOnClickListener(v -> showNotificationSettingsBottomSheet());
        }

        if (profileVerifyEmailCard != null) {
            profileVerifyEmailCard.setOnClickListener(v ->
                    EmailVerificationHelper.showVerificationDialog(requireContext(), this::refreshUserInfo));
        }

        if (profileAnnouncementsCard != null) {
            profileAnnouncementsCard.setOnClickListener(v ->
                    startActivity(new Intent(requireContext(), AnnouncementsActivity.class)));
        }

        if (profileHowItWorksCard != null) {
            profileHowItWorksCard.setOnClickListener(v ->
                    startActivity(new Intent(requireContext(), EconomyGuideActivity.class)));
        }

        if (profileSeasonHubCard != null) {
            profileSeasonHubCard.setOnClickListener(v ->
                    startActivity(new Intent(requireContext(), SeasonHubActivity.class)));
        }
    }

    private void showImportantNoteBottomSheet() {
        View sheet = LayoutInflater.from(requireContext())
                .inflate(R.layout.layout_bottom_sheet_important_note, null, false);
        BottomSheetDialog dialog = new BottomSheetDialog(requireContext(),
                R.style.BottomSheetDialogTheme);
        dialog.setContentView(sheet);

        sheet.findViewById(R.id.btnCloseImportantNote).setOnClickListener(v -> dialog.dismiss());
        showDialogSafely(dialog);
    }

    /** Show a dialog only while the host Activity is alive; swallow BadTokenException. */
    private boolean isShowingDialog = false; // re-entrancy guard (see HomeFragment.showDialogSafely)

    private void showDialogSafely(android.app.Dialog dialog) {
        if (dialog == null || isShowingDialog) return;
        Activity a = getActivity();
        if (!isAdded() || a == null || a.isFinishing() || a.isDestroyed()) return;
        isShowingDialog = true;
        try {
            if (!dialog.isShowing()) {
                dialog.show();
            }
        } catch (Exception | StackOverflowError t) {
            // BadTokenException (host went away mid-build) or a StackOverflowError:
            // skip the dialog rather than crash the app.
            android.util.Log.w("ProfileFragment", "showDialogSafely failed", t);
        } finally {
            isShowingDialog = false;
        }
    }

    private void showLogoutConfirmDialog() {
        android.app.Dialog dialog = new AlertDialog.Builder(requireContext())
                .setTitle("Log Out")
                .setMessage("Are you sure you want to log out? Your session will be cleared.")
                .setPositiveButton("Log Out", (d, which) -> performLogout())
                .setNegativeButton("Cancel", null)
                .setCancelable(true)
                .create();
        showDialogSafely(dialog);
    }

    private void performLogout() {
        Activity activity = requireActivity();
        SessionManager.getInstance(requireContext()).performLogout(activity);
    }

    private void showDeleteAccountConfirmDialog() {
        android.app.Dialog dialog = new AlertDialog.Builder(requireContext())
                .setTitle("Delete Account")
                .setMessage("This will permanently delete your account and all data. This cannot be undone.")
                .setPositiveButton("Delete", (d, which) -> performDeleteAccount())
                .setNegativeButton("Cancel", null)
                .setCancelable(true)
                .create();
        showDialogSafely(dialog);
    }

    private void performDeleteAccount() {
        FirebaseUser user = FirebaseAuth.getInstance().getCurrentUser();
        if (user == null) return;

        String uid = user.getUid();
        DatabaseReference userRef = FirebaseDatabase.getInstance().getReference("users").child(uid);

        // Delete user data from Firebase RTDB
        userRef.removeValue().addOnCompleteListener(task -> {
            Context ctx = getContext();
            if (task.isSuccessful()) {
                // Delete Firebase Auth account
                user.delete().addOnCompleteListener(authTask -> {
                    Context innerCtx = getContext();
                    if (innerCtx == null) return;
                    if (authTask.isSuccessful()) {
                        // Clear local prefs
                        SharedPreferences prefs = innerCtx.getSharedPreferences("userData", Context.MODE_PRIVATE);
                        prefs.edit().clear().apply();

                        ToastUtils.showSuccess(innerCtx, "Account deleted successfully");

                        // Navigate to LoginActivity
                        Intent intent = new Intent(innerCtx, LoginActivity.class);
                        intent.addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_NEW_TASK);
                        startActivity(intent);
                        if (getActivity() != null) {
                            getActivity().finish();
                        }
                    } else {
                        String errMsg = authTask.getException() != null ? authTask.getException().getMessage() : "Unknown error";
                        ToastUtils.showError(innerCtx, "Failed to delete account: " + errMsg);
                    }
                });
            } else {
                if (ctx != null) {
                    String errMsg = task.getException() != null ? task.getException().getMessage() : "Unknown error";
                    ToastUtils.showError(ctx, "Failed to delete account data: " + errMsg);
                }
            }
        });
    }

    private void refreshUserInfo() {
        if (isAdded()) {
            populateUserInfo();
        }
    }

    // ====================================================================
    // Season History & Vault UI
    // ====================================================================

    private void populateSeasonVaultUI(UserRepository.UserProfile user) {
        if (!isAdded()) return;

        // Season 1 row = everything earned before this season (balance - season coins). The
        // archived snapshot (legacyTotalCoins) only counted Season 1 mining, so grants credited
        // before Season 2 were missing and the two rows didn't add up to the balance.
        double legacyTotalCoins = Math.max(user.legacyTotalCoins, user.balance - user.seasonCoins);
        if (user.legacyTotalCoins <= 0) legacyTotalCoins = 0; // new users: Season 1 not completed

        if (profileActiveSeasonCoins != null) {
            double initialLiveCoins = UserRepository.getInstance().getLiveSeasonCoins(getContext());
            profileActiveSeasonCoins.setText(String.format(Locale.US, "%,.2f LYX", initialLiveCoins));
        }

        // Reuse the helper: populateUserInfo() runs several times per onResume, and a fresh
        // helper each time orphaned the previous one's 1s ticker (onPause only stopped the last).
        if (seasonTimeHelper == null) {
            seasonTimeHelper = new SeasonTimeHelper(requireContext());
        }

        // Active season row — season label uses computed currentSeason (not hardcoded)
        // Uses UserRepository live season coins so it matches HomeFragment real-time session accrual
        seasonTimeHelper.startLiveUpdates((currentSeason, seasonStartAt, seasonEndAt, nextSeasonStartsAt, remainingMs) -> {
            if (!isAdded()) return;
            if (profileActiveSeasonLabel != null) {
                String label = "Season " + currentSeason + " • Active";
                if (!label.equals(lastProfileSeasonLabel)) {
                    lastProfileSeasonLabel = label;
                    profileActiveSeasonLabel.setText(label);
                }
            }
            if (profileActiveSeasonCoins != null) {
                double liveSeasonCoins = UserRepository.getInstance().getLiveSeasonCoins(getContext());
                String coins = String.format(Locale.US, "%,.2f LYX", liveSeasonCoins);
                if (!coins.equals(lastProfileSeasonCoins)) {
                    lastProfileSeasonCoins = coins;
                    profileActiveSeasonCoins.setText(coins);
                }
            }
            // Range only changes when the season changes — compute lazily.
            if (profileActiveSeasonRange != null && !profileSeasonRangeSet) {
                SimpleDateFormat sdf = new SimpleDateFormat("MMM d", Locale.US);
                profileActiveSeasonRange.setText(sdf.format(new Date(seasonStartAt)) + " – " + sdf.format(new Date(seasonEndAt)));
                profileSeasonRangeSet = true;
            }
            if (profileActiveSeasonCountdown != null) {
                long coarse = remainingMs - (remainingMs % 60000L);
                String cd = SeasonTimeHelper.formatRemaining(coarse) + " until Season " + (currentSeason + 1);
                if (!cd.equals(lastProfileSeasonCountdown)) {
                    lastProfileSeasonCountdown = cd;
                    profileActiveSeasonCountdown.setText(cd);
                }
            }
        }, 1000L);

        // Season 1 Balance — always visible in the list:
        // Completed + real balance for old users; Not Completed + 0.00 LYX for new users.
        if (profileLegacySeasonRow != null) {
            profileLegacySeasonRow.setVisibility(View.VISIBLE);
        }
        if (legacyTotalCoins > 0) {
            if (profileLegacySeasonPill != null) {
                profileLegacySeasonPill.setText("Completed");
                profileLegacySeasonPill.setTextColor(androidx.core.content.ContextCompat.getColor(requireContext(), R.color.success));
            }
            if (profileLegacySeasonCoins != null) {
                profileLegacySeasonCoins.setText(String.format(Locale.US, "%,.2f LYX", legacyTotalCoins));
            }
        } else {
            if (profileLegacySeasonPill != null) {
                profileLegacySeasonPill.setText("Not Completed");
                profileLegacySeasonPill.setTextColor(androidx.core.content.ContextCompat.getColor(requireContext(), R.color.textTertiary));
            }
            if (profileLegacySeasonCoins != null) {
                profileLegacySeasonCoins.setText("0.00 LYX");
            }
        }

        // Load archived seasons from /users/{uid}/season_history
        loadArchivedSeasons();
    }

    private void loadArchivedSeasons() {
        FirebaseUser user = FirebaseAuth.getInstance().getCurrentUser();
        if (user == null || profileArchivedSeasonsList == null) return;

        DatabaseReference historyRef = FirebaseDatabase.getInstance().getReference("users")
                .child(user.getUid())
                .child("season_history");

        historyRef.addListenerForSingleValueEvent(new ValueEventListener() {
            @Override
            public void onDataChange(@NonNull DataSnapshot snapshot) {
                if (!isAdded() || profileArchivedSeasonsList == null) return;
                profileArchivedSeasonsList.removeAllViews();

                if (!snapshot.exists()) {
                    if (profileArchivedSeasonsSection != null) {
                        profileArchivedSeasonsSection.setVisibility(View.GONE);
                    }
                    return;
                }

                if (profileArchivedSeasonsSection != null) {
                    profileArchivedSeasonsSection.setVisibility(View.VISIBLE);
                }

                // Collect season numbers and sort reverse chronological
                List<Integer> seasonNumbers = new ArrayList<>();
                for (DataSnapshot seasonSnap : snapshot.getChildren()) {
                    String key = seasonSnap.getKey();
                    if (key != null && key.startsWith("season_")) {
                        try {
                            seasonNumbers.add(Integer.parseInt(key.substring("season_".length())));
                        } catch (NumberFormatException ignored) {}
                    }
                }
                seasonNumbers.sort((a, b) -> b - a);

                SimpleDateFormat sdf = new SimpleDateFormat("MMM d, yyyy", Locale.US);
                for (int seasonNum : seasonNumbers) {
                    DataSnapshot seasonSnap = snapshot.child("season_" + seasonNum);
                    Double coins = seasonSnap.child("coins").getValue(Double.class);
                    Long startAt = seasonSnap.child("seasonStartAt").getValue(Long.class);
                    Long endAt = seasonSnap.child("seasonEndAt").getValue(Long.class);

                    // Build archived season row programmatically (360dp-safe, no overflow)
                    LinearLayout row = new LinearLayout(requireContext());
                    row.setOrientation(LinearLayout.HORIZONTAL);
                    row.setLayoutParams(new LinearLayout.LayoutParams(
                            LinearLayout.LayoutParams.MATCH_PARENT,
                            LinearLayout.LayoutParams.WRAP_CONTENT));
                    row.setPadding(0, (int) requireContext().getResources().getDimension(R.dimen.spacing_xs), 0, 0);

                    TextView seasonLabel = new TextView(requireContext());
                    seasonLabel.setText("Season " + seasonNum);
                    seasonLabel.setTextColor(androidx.core.content.ContextCompat.getColor(requireContext(), R.color.textPrimary));
                    seasonLabel.setTextSize(14);
                    seasonLabel.setTypeface(null, android.graphics.Typeface.BOLD);
                    seasonLabel.setLayoutParams(new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

                    TextView seasonRange = new TextView(requireContext());
                    String rangeStr = "";
                    if (startAt != null && endAt != null) {
                        rangeStr = sdf.format(new Date(startAt)) + " – " + sdf.format(new Date(endAt));
                    }
                    seasonRange.setText(rangeStr);
                    seasonRange.setTextColor(androidx.core.content.ContextCompat.getColor(requireContext(), R.color.textTertiary));
                    seasonRange.setTextSize(12);
                    seasonRange.setLayoutParams(new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

                    TextView seasonCoinsView = new TextView(requireContext());
                    seasonCoinsView.setText(String.format(Locale.US, "%,.2f LYX", coins != null ? coins : 0));
                    seasonCoinsView.setTextColor(androidx.core.content.ContextCompat.getColor(requireContext(), R.color.textPrimary));
                    seasonCoinsView.setTextSize(14);
                    seasonCoinsView.setTypeface(null, android.graphics.Typeface.BOLD);
                    seasonCoinsView.setLayoutParams(new LinearLayout.LayoutParams(
                            LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT));

                    row.addView(seasonLabel);
                    row.addView(seasonRange);
                    row.addView(seasonCoinsView);

                    profileArchivedSeasonsList.addView(row);
                }
            }

            @Override
            public void onCancelled(@NonNull DatabaseError error) {
                // Silently fail — archived seasons are optional
            }
        });
    }

    private void showSeasonDetailsBottomSheet() {
        View sheet = LayoutInflater.from(requireContext())
                .inflate(R.layout.layout_bottom_sheet_season_details, null, false);

        AlertDialog dialog = new AlertDialog.Builder(requireContext())
                .setView(sheet)
                .setCancelable(true)
                .create();

        sheet.findViewById(R.id.btnSeasonDetailsGotIt).setOnClickListener(v -> dialog.dismiss());
        showDialogSafely(dialog);
    }

    // ====================================================================
    // Notification Settings Bottom Sheet
    // ====================================================================

    private void showNotificationSettingsBottomSheet() {
        View sheet = LayoutInflater.from(requireContext())
                .inflate(R.layout.layout_bottom_sheet_notification_settings, null, false);

        BottomSheetDialog dialog = new BottomSheetDialog(requireContext(),
                R.style.BottomSheetDialogTheme);
        dialog.setContentView(sheet);

        SwitchMaterial switchSession = sheet.findViewById(R.id.switchNotifSession);
        SwitchMaterial switchSquad = sheet.findViewById(R.id.switchNotifSquad);
        SwitchMaterial switchStreak = sheet.findViewById(R.id.switchNotifStreak);
        SwitchMaterial switchNews = sheet.findViewById(R.id.switchNotifNews);
        MaterialButton btnClose = sheet.findViewById(R.id.btnNotifClose);

        // Restore saved states
        switchSession.setChecked(notifPrefs.getBoolean(KEY_NOTIF_SESSION, true));
        switchSquad.setChecked(notifPrefs.getBoolean(KEY_NOTIF_SQUAD, true));
        switchStreak.setChecked(notifPrefs.getBoolean(KEY_NOTIF_STREAK, true));
        switchNews.setChecked(notifPrefs.getBoolean(KEY_NOTIF_NEWS, true));

        // Save on toggle
        switchSession.setOnCheckedChangeListener((buttonView, isChecked) -> {
            notifPrefs.edit().putBoolean(KEY_NOTIF_SESSION, isChecked).apply();
            NotificationPreferenceManager.setEnabled(requireContext(), KEY_NOTIF_SESSION, isChecked);
            NotificationPreferenceManager.syncToFirebase(requireContext());
        });
        switchSquad.setOnCheckedChangeListener((buttonView, isChecked) -> {
            notifPrefs.edit().putBoolean(KEY_NOTIF_SQUAD, isChecked).apply();
            NotificationPreferenceManager.setEnabled(requireContext(), KEY_NOTIF_SQUAD, isChecked);
            NotificationPreferenceManager.syncToFirebase(requireContext());
        });
        switchStreak.setOnCheckedChangeListener((buttonView, isChecked) -> {
            notifPrefs.edit().putBoolean(KEY_NOTIF_STREAK, isChecked).apply();
            NotificationPreferenceManager.setEnabled(requireContext(), KEY_NOTIF_STREAK, isChecked);
            NotificationPreferenceManager.syncToFirebase(requireContext());
        });
        switchNews.setOnCheckedChangeListener((buttonView, isChecked) -> {
            notifPrefs.edit().putBoolean(KEY_NOTIF_NEWS, isChecked).apply();
            NotificationPreferenceManager.setEnabled(requireContext(), KEY_NOTIF_NEWS, isChecked);
            NotificationPreferenceManager.syncToFirebase(requireContext());
        });

        btnClose.setOnClickListener(v -> dialog.dismiss());

        showDialogSafely(dialog);
    }
}
