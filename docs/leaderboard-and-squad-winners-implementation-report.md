# Leaderboard & Squad Leaderboard Implementation Report

**Project:** Lynx Network 2.0 (Pure Java + XML)  
**Date:** 2026-12-05  

This report documents how the **Badge / Global Leaderboard**, **Season 2 Pioneers Leaderboard**, and **Squad Leaderboard & Winners** screens are configured, bound to Firebase Realtime Database (RTDB), optimized for low Firebase reads and crash safety, and styled for Google Play compliance.

---

## 1. Main Leaderboard (`LeaderBoardActivity`) — Top 20 Badge Holders & All-Time Miners

### 1.1 Architecture & Files
- **Activity:** [LeaderBoardActivity.java](file:///c:/Users/vikram%20somai/AndroidStudioProjects/Patra/app/src/main/java/network/lynx/app/LeaderBoardActivity.java)
- **Adapter & Model:** [LeaderBoardAdapter.java](file:///c:/Users/vikram%20somai/AndroidStudioProjects/Patra/app/src/main/java/network/lynx/app/LeaderBoardAdapter.java), [LeaderBoardModel.java](file:///c:/Users/vikram%20somai/AndroidStudioProjects/Patra/app/src/main/java/network/lynx/app/LeaderBoardModel.java)
- **Badge Tiers:** [BadgeTiers.java](file:///c:/Users/vikram%20somai/AndroidStudioProjects/Patra/app/src/main/java/network/lynx/app/BadgeTiers.java)
- **Layouts:** [activity_leader_board.xml](file:///c:/Users/vikram%20somai/AndroidStudioProjects/Patra/app/src/main/res/layout/activity_leader_board.xml), [leaderboard_item.xml](file:///c:/Users/vikram%20somai/AndroidStudioProjects/Patra/app/src/main/res/layout/leaderboard_item.xml)

### 1.2 Two-Tab Configuration & Switching
- **`TAB_BADGES` (Top 20 Badge Holders):**
  - Queries `/publicProfiles` with `.orderByChild("totalcoins").limitToLast(20)`.
  - Assigns each user's lifetime badge tier via `BadgeTiers.tierFor(coins)` (`Seedling`, `Bronze`, `Silver`, `Gold`, `Platinum`, `Diamond`, `Legend` at thresholds `{0, 100, 500, 1000, 5000, 10000, 25000}`).
  - Sorts descending by balance and trims to Top 20 (`newItems.subList(20, newItems.size()).clear()`).
- **`TAB_GLOBAL` (Top 20 All-Time Miners):**
  - Queries `/publicProfiles` with `.orderByChild("totalcoins").limitToLast(20)` and ranks the Top 20 miners by balance.
- **Tab-Switch Fix:**
  - `switchTab(int tab, boolean forceRefresh)` clears the adapter immediately (`adapter.updateItems(new ArrayList<>())`) before loading the selected tab's cache, updates the subtitle/heading (`"Top 20 Badge Holders"` vs `"Top 20 Miners"`), and only hits Firebase if that tab's 3-minute local cache is missing or expired (`forceRefresh || !hasCached`).

### 1.3 Balance & Amount Accuracy
- `parseAllTimeRow()` reads `totalcoins` / `totalCoins` and falls back to `seasonLyx` / `seasonCoins` if missing or `<= 0`.
- Legacy V1 conversion (`Math.min(5000.0, Math.floor(coins / 100.0))`) applies **only** to unmigrated accounts (`v2Migrated == null || !v2Migrated`); migrated V2 accounts display their full balance without a `5,000` cap so **Diamond** (`10,000+`) and **Legend** (`25,000+`) tiers display accurately.
- `LeaderBoardAdapter.formatNumber()` formats balances with exact comma-separated two-decimal precision (`%,.2f`, e.g., `1,635.00`) and `%.2fM` for `>= 1,000,000`.

### 1.4 Firebase Read Optimization & Crash Safety
- **Bounded Queries:** `PAGE_SIZE = 20`, `MAX_LIMIT = 20` (and pagination disabled) across `LeaderBoardActivity`, [SeasonLeaderboardActivity.java](file:///c:/Users/vikram%20somai/AndroidStudioProjects/Patra/app/src/main/java/network/lynx/app/SeasonLeaderboardActivity.java), and [NetworkFragment.java](file:///c:/Users/vikram%20somai/AndroidStudioProjects/Patra/app/src/main/java/network/lynx/app/NetworkFragment.java).
- **3-Minute Tab Cache:** Uses `SharedPreferences` (`leaderboard_cache`, keys `leaderboard_data_global_v3` and `leaderboard_data_badges_v2`) so switching tabs does not trigger redundant Firebase reads. Removed unused background `keepSynced(true)` on `/leaderboards/current/top100`.
- **Background Parsing & Null Safety:** Snapshot parsing and sorting run on `leaderboardExecutor`, UI updates check `isFinishing() || isDestroyed()` and `currentTab`, `detachCurrentListener()` cleans up in `onDestroy()`, and `LeaderBoardAdapter.DiffUtil.Callback` uses `Objects.equals(...)` for UID comparison.

---

## 2. Squad Leaderboard & Winners (`SquadLeaderboardActivity`)

### 2.1 Architecture & Files
- **Activity & Adapter:** [SquadLeaderboardActivity.java](file:///c:/Users/vikram%20somai/AndroidStudioProjects/Patra/app/src/main/java/network/lynx/app/SquadLeaderboardActivity.java), [SquadWinnersAdapter.java](file:///c:/Users/vikram%20somai/AndroidStudioProjects/Patra/app/src/main/java/network/lynx/app/SquadWinnersAdapter.java)
- **Layouts:** [activity_squad_leaderboard.xml](file:///c:/Users/vikram%20somai/AndroidStudioProjects/Patra/app/src/main/res/layout/activity_squad_leaderboard.xml), [item_squad_winner.xml](file:///c:/Users/vikram%20somai/AndroidStudioProjects/Patra/app/src/main/res/layout/item_squad_winner.xml), [item_squad_period_header.xml](file:///c:/Users/vikram%20somai/AndroidStudioProjects/Patra/app/src/main/res/layout/item_squad_period_header.xml)
- **Entry Points:**
  - **Home Screen:** `cardSquadWinners` in [fragment_home.xml](file:///c:/Users/vikram%20somai/AndroidStudioProjects/Patra/app/src/main/res/layout/fragment_home.xml) placed immediately after `cardDailyStreak` (and above `nativeAdHomeSecondary` + `cardLiveFeed`), wired in [HomeFragment.java](file:///c:/Users/vikram%20somai/AndroidStudioProjects/Patra/app/src/main/java/network/lynx/app/HomeFragment.java).
  - **Squad & Announcements Screens:** [ReferralFragment.java](file:///c:/Users/vikram%20somai/AndroidStudioProjects/Patra/app/src/main/java/network/lynx/app/ReferralFragment.java) / [fragment_referral_new.xml](file:///c:/Users/vikram%20somai/AndroidStudioProjects/Patra/app/src/main/res/layout/fragment_referral_new.xml) and [AnnouncementsActivity.java](file:///c:/Users/vikram%20somai/AndroidStudioProjects/Patra/app/src/main/java/network/lynx/app/AnnouncementsActivity.java) / [activity_announcements.xml](file:///c:/Users/vikram%20somai/AndroidStudioProjects/Patra/app/src/main/res/layout/activity_announcements.xml).
  - **Manifest:** Registered `.SquadLeaderboardActivity` in [AndroidManifest.xml](file:///c:/Users/vikram%20somai/AndroidStudioProjects/Patra/app/src/main/AndroidManifest.xml).

### 2.2 Two-Tab Layout & Firebase RTDB Integration
- **Tabs (`TabLayout`):**
  1. `Weekly Board` (`TAB_WEEKLY`) → reads `/leaderboard/weekly` (`orderByChild("publishedAt").limitToLast(1)`), capped at Top 20 entries.
  2. `Monthly Hall of Fame` (`TAB_MONTHLY`) → reads `/leaderboard/monthly` (`orderByChild("publishedAt").limitToLast(12)`), showing period headers and top winners.
- **Live Fallback (`loadLivePublicFallback`):**
  - When `/leaderboard/weekly` or `/leaderboard/monthly` has no posted entries yet (or on read error), `SquadLeaderboardActivity` automatically falls back to `/publicProfiles` ordered by `verifiedReferrals` (`limitToLast(20)`), filtering `verifiedReferrals > 0` and sorting by `verifiedReferrals` descending (with `seasonCoins` / `seasonLyx` tie-breaker).
  - Displays `"Weekly Squad Standings • Top 20"` / `"Monthly Hall of Fame • Top 20"` so real users are visible immediately.

### 2.3 Tier Progression & Play Store Compliance
- **`Higher Referrals = Higher Tier Rewards` (`bindTiers()`):**
  - Displays the 4 progression milestones (`3+ Active Invites`, `10+ Active Invites`, `Top 5 Weekly`, `#1 Champion`) and highlights tiers unlocked by the user's `verifiedReferrals` count.
- **External Announcement CTA (`btnSquadLbAnnouncement`):**
  - Opens `announcementUrl` from the active RTDB period (falling back to `AnnouncementStore.X_URL`) via `Intent.ACTION_VIEW` (`AnnouncementStore.openExternal`).
  - No cash amounts, `$`, or dollar/USDT conversion claims appear in the APK UI.

### 2.4 UI & Layout Polish
- **Home Entry Card (`cardSquadWinners`):** Uses the Swiss-minimalist `MaterialCardView` (`0dp` corner radius, `1dp` `borderColor` stroke, `36dp` `bg_notif_icon_swiss` icon box, packed `ConstraintLayout` title + `LIVE` pill so the badge never clips).
- **Home Header Pencil Icon (`homeEditProfileIcon`):** Replaced `layout_weight="1"` on `homeProfileName` with a packed `ConstraintLayout` so the edit pencil sits directly next to the user's name.
- **Squad Rank Badge (`squadWinnerRank`):** Sized with `wrap_content`, `minWidth="46dp"`, `paddingEnd="8dp"`, and `singleLine="true"` so `#1 🏆` and `#10`–`#20` render cleanly.
