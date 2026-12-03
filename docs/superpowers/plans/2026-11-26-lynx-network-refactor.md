# Lynx Network 2.0 — Zero-Payout Cloud Network & Halving Refactor

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Refactor Lynx Network 2.0 from a rewards/gift-card app into a clean zero-payout Cloud-Simulated Network App (Pi/Lio model) with 4-tab navigation, single global state, AdMob compliance, and Swiss-minimalist UI.

**Architecture:**
- Single source of truth: `UserRepository` / `AppState` wrapping `FirebaseCacheManager` (no duplicate Firebase listeners)
- One earning formula utility shared by all screens: `EffectiveRate = BaseRate * (1 + OG_Boost + CoreCircle_Boost + ActiveSquad_Boost) * Ad2xMultiplier`
- AdMob consolidated into ONE singleton `AdManager` with state machine `IDLE | LOADING | READY | SHOWING | COOLDOWN`; banners and forced interstitials deleted
- 4-tab layout preserved: Home, Network, Squad, Profile

**Tech Stack:** Android Java, Firebase RTDB, Play Services Ads 25.5.0, Play In-App Update 2.1.0, Material Components, ViewBinding

**Spec:** User-provided specification (5 sections: remove payout UI, Firebase SSOT + earning formula, 4-tab architecture, transition notice + force update, AdMob state machine)

**Do NOT touch:** Firebase Auth code, `scripts/migrate_v2_points.js`

## Global Constraints

- UI colors: #F2542D Lynx Flame (primary), #FAFAFA light bg / #0D0F12 dark bg, flat 1px borders, 16px radius, tabular numbers (`tnum`)
- Zero payout language: NO "mine", "mainnet", "crypto wallet address", "withdrawal", "cashout", "gift card"
- LYX = cloud-simulated in-app balance only
- One Native Advanced Video Ad per tab (Home + Network), loaded ONCE per session via NativeAdManager singleton
- 24px empty vertical spacing above/below ad cards; NO floating buttons/arrows near ads
- Force update via `in_app_update` + `package_info_plus` Android equivalents (Play In-App Update 2.1.0 already in deps)
- SharedPreferences flag `seen_rewards_to_network_notice` for one-time pivot modal

## Review Focus

1. **Firebase listener duplication** — any tab creating its own RTDB listener instead of using UserRepository/AppState → must use single global listener
2. **Ad load in build/tab switch** — any `load()` call inside fragment `onCreateView`/`onResume` or tab switch → must use preloaded singleton ad
3. **Payout language** — any remaining "mine", "mainnet", "wallet", "withdraw", "gift card", "cashout" strings → must be removed or replaced
4. **Ad compliance** — missing "Ad" badge, AdChoices icon, or 24px spacing around native ad → must be added
5. **Orphaned screens** — any activity/fragment not reachable from the 4 bottom tabs → must be deleted or disconnected

---

### Task 1: Remove Gift Card / Prize Pool / Cashout UI

**Files:**
- Delete: `app/src/main/java/network/lynx/app/MonthlyPoolManager.java`
- Delete: `app/src/main/java/network/lynx/app/RecentPayoutsManager.java`
- Delete: `app/src/main/java/network/lynx/app/RedemptionModel.java`
- Delete: `app/src/main/java/network/lynx/app/RedemptionAdapter.java`
- Delete: `app/src/main/java/network/lynx/app/WithdrawalModel.java`
- Delete: `app/src/main/java/network/lynx/app/WithdrawalAdapter.java`
- Delete: `app/src/main/java/network/lynx/app/EconomyManager.java`
- Delete: `app/src/main/java/network/lynx/app/KYCManager.java`
- Delete: `app/src/main/java/network/lynx/app/KycActivity.java`
- Delete: `app/src/main/java/network/lynx/app/VerificationLevelsActivity.java`
- Delete: `app/src/main/java/network/lynx/app/TrustDashboardActivity.java`
- Delete: `app/src/main/java/network/lynx/app/RewardsHubActivity.java`
- Delete: `app/src/main/java/network/lynx/app/RewardsFragment.java`
- Delete: `app/src/main/java/network/lynx/app/RewardsHubActivity.java`
- Delete: `app/src/main/java/network/lynx/app/SpinWheelView.java`
- Delete: `app/src/main/java/network/lynx/app/spinActivity.java`
- Delete: `app/src/main/java/network/lynx/app/WatchAndEarnActivity.java`
- Delete: `app/src/main/java/network/lynx/app/WatchAndEarnManager.java`
- Delete: `app/src/main/java/network/lynx/app/DailyGamesActivity.java`
- Delete: `app/src/main/java/network/lynx/app/DailyQuestManager.java`
- Delete: `app/src/main/java/network/lynx/app/DailyMissionsManager.java`
- Delete: `app/src/main/java/network/lynx/app/DailyEventsManager.java`
- Delete: `app/src/main/java/network/lynx/app/CountdownEventManager.java`
- Delete: `app/src/main/java/network/lynx/app/ScratchCardManager.java`
- Delete: `app/src/main/java/network/lynx/app/LuckySpinRewardManager.java`
- Delete: `app/src/main/java/network/lynx/app/TapjoyManager.java`
- Delete: `app/src/main/java/network/lynx/app/OfferwallActivity.java`
- Delete: `app/src/main/java/network/lynx/app/OfferwallManager.java`
- Delete layout: `app/src/main/res/layout/activity_rewards_hub.xml`
- Delete layout: `app/src/main/res/layout/activity_spin.xml`
- Delete layout: `app/src/main/res/layout/activity_watch_and_earn.xml`
- Delete layout: `app/src/main/res/layout/activity_daily_games.xml`
- Delete layout: `app/src/main/res/layout/activity_kyc.xml`
- Delete layout: `app/src/main/res/layout/activity_trust_dashboard.xml`
- Delete layout: `app/src/main/res/layout/activity_verification_levels.xml`
- Delete layout: `app/src/main/res/layout/fragment_rewards.xml`
- Delete layout: `app/src/main/res/layout/item_redemption.xml`
- Delete layout: `app/src/main/res/layout/item_recent_payout_ticker.xml`
- Delete layout: `app/src/main/res/layout/item_withdrawal.xml`
- Delete layout: `app/src/main/res/layout/activity_tapjoy_offerwall.xml`
- Delete: `app/src/main/res/values/colors.xml` → remove gift-card/prize-pool color references (keep core palette)

**Interfaces:**
- Consumes: None (cleanup task)
- Produces: Clean codebase with no gift card/prize pool/cashout references

- [ ] **Step 1: Delete all gift card/prize pool/cashout Java files**
  - Run: `rm` each file listed above
  - Expected: Files removed, no compile errors from missing references yet (references will be fixed in Task 2)

- [ ] **Step 2: Delete all gift card/prize pool/cashout layout files**
  - Run: `rm` each layout file listed above
  - Expected: Layouts removed

- [ ] **Step 3: Remove Manifest entries for deleted activities**
  - Modify: `app/src/main/AndroidManifest.xml`
  - Remove: `KycActivity`, `VerificationLevelsActivity`, `TrustDashboardActivity`, `RewardsHubActivity`, `spinActivity`, `WatchAndEarnActivity`, `DailyGamesActivity`, `OfferwallActivity`, `TapjoyManager`-related entries
  - Expected: Manifest compiles without deleted activity references

- [ ] **Step 4: Remove bottom nav reward references**
  - Modify: `app/src/main/res/menu/bottom_nav_menu.xml`
  - Ensure: 4 tabs only — Home, Network, Squad, Profile (no "Rewards" tab)
  - Expected: Bottom nav has exactly 4 items

- [ ] **Step 5: Build to verify deletion doesn't break compilation**
  - Run: `./gradlew assembleDebug --offline`
  - Expected: BUILD SUCCESSFUL (fix any remaining references to deleted classes in next tasks)

---

### Task 2: Create UserRepository + AppState + EarningFormula

**Files:**
- Create: `app/src/main/java/network/lynx/app/repository/UserRepository.java`
- Create: `app/src/main/java/network/lynx/app/repository/AppState.java`
- Create: `app/src/main/java/network/lynx/app/repository/EarningFormula.java`

**Interfaces:**
- Consumes: `FirebaseCacheManager` (existing singleton)
- Produces:
  - `UserRepository.getInstance(Context): UserRepository`
  - `UserRepository.getBalance(): double`
  - `UserRepository.getUsername(): String`
  - `UserRepository.getReferralCode(): String`
  - `UserRepository.getIsOgLegend(): boolean`
  - `UserRepository.getIsAmbassador(): boolean`
  - `UserRepository.getNetworkConfig(): NetworkConfig` (baseRate, currentUsersCount, nextHalvingAt, ambassadorSquadCap, minVersionCode)
  - `UserRepository.getMiningStartTime(): long`
  - `UserRepository.getVerifiedReferralCount(): int`
  - `UserRepository.getCoreCircleCount(): int`
  - `UserRepository.getAd2xMultiplier(): double`
  - `UserRepository.addBalanceUpdateListener(listener): void`
  - `UserRepository.removeBalanceUpdateListener(listener): void`
  - `AppState.getInstance(Context): AppState`
  - `AppState.isPivotModalSeen(): boolean`
  - `AppState.setPivotModalSeen(boolean): void`
  - `EarningFormula.calculateEffectiveRate(baseRate, isOgLegend, coreCircleCount, activeSquadCount, isAmbassador, ad2xMultiplier, ambassadorSquadCap): double`

- [ ] **Step 1: Create UserRepository.java**
  - Write singleton wrapping FirebaseCacheManager with all getter methods
  - Single Firebase listener on `/users/{uid}` and `/config/network`
  - Expected: File compiles

- [ ] **Step 2: Create AppState.java**
  - SharedPreferences wrapper for `seen_rewards_to_network_notice` and other app-wide flags
  - Expected: File compiles

- [ ] **Step 3: Create EarningFormula.java**
  - Pure static utility: `EffectiveRate = BaseRate * (1 + OG_Boost + CoreCircle_Boost + ActiveSquad_Boost) * Ad2xMultiplier`
  - OG_Boost: +0.15 if isOgLegend
  - CoreCircle_Boost: +0.03 per active Core Circle friend (max 5 = +15%)
  - ActiveSquad_Boost: +0.05 per active verified referral (cap 10, or ambassadorSquadCap if isAmbassador)
  - Ad2xMultiplier: 2.0 while ad2xBoostExpiresAt > serverNow, else 1.0
  - Expected: File compiles

- [ ] **Step 4: Build to verify new files compile**
  - Run: `./gradlew assembleDebug --offline`
  - Expected: BUILD SUCCESSFUL

---

### Task 3: Refactor Home Tab

**Files:**
- Modify: `app/src/main/java/network/lynx/app/HomeFragment.java`
- Modify: `app/src/main/res/layout/fragment_home.xml`

**Interfaces:**
- Consumes: `UserRepository`, `EarningFormula`, `NativeAdManager`
- Produces: Home tab with live LYX balance, 24h Cloud Session, halving pill, starter checklist, 2x boost button, 7-day streak, native ad

- [ ] **Step 1: Rewrite fragment_home.xml**
  - Swiss card layout: balance display, session button, halving pill, starter checklist (4 steps), 7-day streak, native ad card
  - No "mine", "mainnet", "wallet" wording
  - Expected: Layout compiles, matches Swiss-minimalist design

- [ ] **Step 2: Rewrite HomeFragment.java**
  - Use UserRepository for all data reads (no duplicate Firebase listeners)
  - Starter checklist with #10B981 checkmarks, auto-hides when complete
  - Native ad loaded ONCE via NativeAdManager singleton
  - 2x boost button calls RewardedAdManager (not inline load)
  - Expected: Fragment compiles, no crashes on launch

- [ ] **Step 3: Build and install**
  - Run: `./gradlew assembleDebug --offline && adb install -r app/build/outputs/apk/debug/app-debug.apk`
  - Expected: App installs, Home tab renders without crashes

---

### Task 4: Refactor Network Tab

**Files:**
- Modify: `app/src/main/java/network/lynx/app/NetworkFragment.java`
- Modify: `app/src/main/res/layout/fragment_network.xml`

**Interfaces:**
- Consumes: `UserRepository`, `EarningFormula`, `NativeAdManager`
- Produces: Network tab with stats, roadmap, leaderboard, news card, Telegram/X social cards, native ad

- [ ] **Step 1: Rewrite fragment_network.xml**
  - Network Stats (4 StatCards), 4-Phase Roadmap, Top 50 Leaderboard
  - News card + Telegram/X community cards
  - Native ad card with 24px spacing
  - Expected: Layout compiles

- [ ] **Step 2: Rewrite NetworkFragment.java**
  - Load stats from UserRepository (single listener via FirebaseCacheManager)
  - Read news from `/config/news` (single read, no persistent listener)
  - Leaderboard via indexed query `orderByChild("totalcoins").limitToLast(50)`
  - Native ad loaded ONCE per session
  - Expected: Fragment compiles, no crashes

- [ ] **Step 3: Build and verify**
  - Run: `./gradlew assembleDebug --offline`
  - Expected: BUILD SUCCESSFUL

---

### Task 5: Refactor Squad Tab (ReferralFragment)

**Files:**
- Modify: `app/src/main/java/network/lynx/app/ReferralFragment.java`
- Modify: `app/src/main/res/layout/fragment_referral_new.xml`

**Interfaces:**
- Consumes: `UserRepository`, `EarningFormula`
- Produces: Squad tab with referral code, copy/share, squad boost bar, Core Circle, referral lists, ambassador stats

- [ ] **Step 1: Rewrite fragment_referral_new.xml**
  - Referral code display + copy button + share sheet
  - Squad boost progress bar
  - Core Circle section (up to 5 friends)
  - Pending/Active/Inactive referral lists
  - Ambassador Creator Stats card (conditional)
  - Expected: Layout compiles

- [ ] **Step 2: Rewrite ReferralFragment.java**
  - Use UserRepository for referral data
  - Active-only squad boost: +0.05 per active verified referral (cap 10 or ambassadorSquadCap)
  - Core Circle: up to 5 trusted friends (+0.03 each, max +15%)
  - Verification: v2ActiveDays >= 3 + unique /devices/{deviceId}
  - Expected: Fragment compiles, no crashes

- [ ] **Step 3: Build and verify**
  - Run: `./gradlew assembleDebug --offline`
  - Expected: BUILD SUCCESSFUL

---

### Task 6: Refactor Profile Tab

**Files:**
- Modify: `app/src/main/java/network/lynx/app/ProfileFragment.java`
- Modify: `app/src/main/res/layout/fragment_profile.xml`

**Interfaces:**
- Consumes: `UserRepository`, `AppState`
- Produces: Profile tab with username, OG badge, verification badge, legacy vault, FAQ row, disclaimer, Privacy/Terms/Delete

- [ ] **Step 1: Rewrite fragment_profile.xml**
  - Username, OG Veteran badge (+15%), Verification badge
  - Read-only Legacy Vault (legacyTotalCoins)
  - FAQ row: "Why did the Rewards tab change?"
  - Non-financial cloud-simulation disclaimer
  - Privacy Policy, Terms, Delete Account
  - Expected: Layout compiles

- [ ] **Step 2: Rewrite ProfileFragment.java**
  - All data from UserRepository
  - FAQ row opens explanation modal
  - No payout email fields or cashout UI
  - Expected: Fragment compiles, no crashes

- [ ] **Step 3: Build and verify**
  - Run: `./gradlew assembleDebug --offline`
  - Expected: BUILD SUCCESSFUL

---

### Task 7: Add Transition Notice + Force Update

**Files:**
- Create: `app/src/main/java/network/lynx/app/PivotModalHelper.java`
- Modify: `app/src/main/java/network/lynx/app/MainActivity.java`
- Create: `app/src/main/res/layout/layout_dialog_pivot_notice.xml`

**Interfaces:**
- Consumes: `AppState`, `UserRepository` (for minVersionCode)
- Produces: One-time pivot modal on first launch, force update check on startup

- [ ] **Step 1: Create pivot modal layout**
  - Title: "Welcome to the New Lynx Network"
  - Body: explains Cloud Network & Halving upgrade, balances safe, Pioneer status
  - Button: "Got It, Explore Network" → sets seen_rewards_to_network_notice = true
  - Expected: Layout compiles

- [ ] **Step 2: Create PivotModalHelper.java**
  - Check SharedPreferences `seen_rewards_to_network_notice`
  - Show modal if false, set true on dismiss
  - Expected: File compiles

- [ ] **Step 3: Add force update check in MainActivity**
  - Compare installed versionCode vs `/config/network/minVersionCode`
  - If outdated: trigger Play In-App Update immediate update + Play Store URL fallback
  - Expected: MainActivity compiles, no crashes

- [ ] **Step 4: Build and verify**
  - Run: `./gradlew assembleDebug --offline`
  - Expected: BUILD SUCCESSFUL

---

### Task 8: Consolidate AdMob into Singleton State Machine

**Files:**
- Modify: `app/src/main/java/network/lynx/app/AdManager.java`
- Modify: `app/src/main/java/network/lynx/app/NativeAdManager.java`
- Delete: `app/src/main/java/network/lynx/app/Banner.java`, `BannerAdapter.java`
- Delete: `app/src/main/java/network/lynx/app/InterstitialAdManager.java`
- Modify: All fragments/activities calling ad managers

**Interfaces:**
- Consumes: `AdManager` singleton
- Produces: `AdManager` with states `IDLE | LOADING | READY | SHOWING | COOLDOWN`
  - `AdManager.getInstance(Context): AdManager`
  - `AdManager.loadNativeAd(adUnitId, callback): void` (load ONCE, cache)
  - `AdManager.showRewardedAd(activity, placement, callback): void` (30s cooldown, max 3/day)
  - `AdManager.showAppOpenAd(activity): void` (max 1/4h)
  - `AdManager.getState(): AdState`
  - No `load()` inside `build()`, tab switches, or infinite retry loops (max 2 retries, 10s/30s backoff)

- [ ] **Step 1: Rewrite AdManager.java state machine**
  - States: IDLE, LOADING, READY, SHOWING, COOLDOWN
  - Max 2 retries with 10s/30s exponential backoff
  - No load() in build/tab switches
  - Expected: File compiles

- [ ] **Step 2: Consolidate NativeAdManager into AdManager**
  - Native ad loads ONCE per session per ad unit
  - Ad badge + AdChoices icon visible
  - 24px spacing above/below ad card
  - No floating buttons/arrows near ad
  - Expected: File compiles

- [ ] **Step 3: Delete Banner and Interstitial managers**
  - Remove Banner.java, BannerAdapter.java, InterstitialAdManager.java
  - Remove all references from other files
  - Expected: No remaining banner/interstitial code

- [ ] **Step 4: Update all ad call sites**
  - HomeFragment, ReferralFragment, NetworkFragment use AdManager singleton only
  - Expected: All call sites compile

- [ ] **Step 5: Build and verify**
  - Run: `./gradlew assembleDebug --offline`
  - Expected: BUILD SUCCESSFUL

---

### Task 9: Final Build, Install, and Device Verification

**Files:** None (verification task)

- [ ] **Step 1: Full debug build**
  - Run: `./gradlew assembleDebug --offline`
  - Expected: BUILD SUCCESSFUL

- [ ] **Step 2: Install on device**
  - Run: `adb install -r app/build/outputs/apk/debug/app-debug.apk`
  - Expected: Success

- [ ] **Step 3: Launch all 4 tabs, verify no crashes**
  - Run: `adb shell am start -n network.lynx.app/.MainActivity`, tap each tab
  - Check logcat for FATAL/AndroidRuntime
  - Expected: No crashes, all tabs render

- [ ] **Step 4: Verify AdMob compliance**
  - Check native ad has "Ad" badge, AdChoices icon, 24px spacing
  - Check no banners or forced interstitials
  - Expected: Ad compliant

- [ ] **Step 5: Verify zero payout language**
  - Grep for "mine", "mainnet", "wallet", "withdraw", "gift card", "cashout"
  - Expected: Zero matches (except in deleted files)

---

**Plan complete.** Please review the plan. Which execution approach would you prefer?

- **Subagent-driven** - A fresh subagent implements each task and a fresh reviewer checks it before the next one starts, then a whole-branch review at the end. Most thorough; costs a fresh context per task and per review.
- **Native** - I implement every task myself in this session, then one fresh reviewer on the most capable model checks the whole branch. Cheapest and fastest; no independent review until the end.

For this plan I recommend **Native**, because the tasks are tightly coupled (each fragment refactor depends on UserRepository/EarningFormula interfaces defined in Task 2), and a shipped mistake (e.g., breaking Firebase listener) would cost significant debugging time. Running natively lets me keep full context across all changes.

Does the plan capture what you want, and which approach should we use?