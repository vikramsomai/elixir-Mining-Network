# Implementation Plan: New-User Guide, News & Announcements Filters, NEW Badges & FCM Topic Support

## Goal
Implement four cohesive updates in Lynx Network 2.0 (pure Java + XML, Stellorin Studio) while preserving Google Play compliance (no in-app cash/USDT payout promises; external X `@lynxnetwork_` / Telegram links for off-app reward event details) and keeping all RTDB listeners lifecycle-safe:
1. **FCM Topic Subscription, Notification Channel & Deep-Link Handling**
2. **New-User Feature & How-to-Run Guide**
3. **News & Announcements Filters (`All News`, `Announcements`, `Weekly / Monthly Rewards`) + `NEW` Indicators**
4. **Build Verification (`./gradlew assembleDebug`)**

---

## Step 1: FCM Topic `lynx_announcements`, Notification Channel & Deep-Link Routing
- **`FCMTokenManager.java`**:
  - Add `public static final String TOPIC_ANNOUNCEMENTS = "lynx_announcements";`.
  - Subscribe to `TOPIC_ANNOUNCEMENTS` inside `subscribeToTopics()` and add a lightweight helper `subscribeToAnnouncementsTopic()` called safely on app startup (`MainActivity`) so devices subscribe promptly.
  - Unsubscribe from `TOPIC_ANNOUNCEMENTS` inside `unsubscribeAll()`.
- **`NotificationHelper.java`**:
  - Add `public static final String CHANNEL_ANNOUNCEMENTS = "lynx_announcements_channel";` with `NotificationManager.IMPORTANCE_HIGH` in `createAllChannels()`.
  - Add `showAnnouncementNotification(String title, String body, String target, int notificationId)` building a `PendingIntent` directly to `AnnouncementsActivity` (when `"announcements".equals(target)`), `SquadLeaderboardActivity` (when `"squad_leaderboard".equals(target)`), or `MainActivity` with `putExtra("target", target)`.
  - Ensure `NotificationManagerCompat` / `POST_NOTIFICATIONS` check on API 33+ returns cleanly without crashing or blocking if permission was declined (`MainActivity.checkAndRequestNotificationPermission()` already prompts non-blockingly on API 33+).
- **`LynxFirebaseMessagingService.java`**:
  - Handle incoming FCM data payloads carrying `target` (`announcements` / `squad_leaderboard`) or `type` (`announcement`, `announcements`, `squad_leaderboard`, `network_news`, `custom`), routing announcement/reward notifications through `NotificationHelper.showAnnouncementNotification(...)` onto `lynx_announcements_channel`.
- **`DeepLinkHandler.java` & `MainActivity.java`**:
  - Handle `intent.getStringExtra("target")` (`"announcements"` -> `AnnouncementsActivity`, `"squad_leaderboard"` -> `SquadLeaderboardActivity`) in both `MainActivity.onCreate()` and `MainActivity.onNewIntent()`, as well as `DeepLinkHandler.handleIntent()`. This covers both data notifications and system-tray FCM notifications tapped while the app is backgrounded.

## Step 2: New-User Feature & How-to-Run Guide
- **`activity_economy_guide.xml` & `EconomyGuideActivity.java`**:
  - Upgrade `"How LYX works"` into a comprehensive, clear **How It Works & Features Guide** (Swiss-minimalist cards) explaining:
    1. **Start & Run 24h Sessions** (`HomeFragment` tap-to-start, base LYX rate, boosts, background countdown).
    2. **Daily Streaks & Bonus Flips** (streak tiers, Spin/Flip & Bonus Streak Chests).
    3. **Squad Invites & Verified Tiers** (verified referrals vs active/pending, external off-app community events).
    4. **Badges & Leaderboards** (All-Time, Season 1 Balance, Season 2, Badges, and Live Squad Standings).
    5. **Announcements & Reward News** (Home banner, News & Announcements feed, Weekly/Monthly Winners).
  - Add quick action links/buttons at the bottom to jump directly to **News & Announcements** or **Squad Winners**, while keeping edge-to-edge padding and back navigation clean.
- **Entry Points (`HomeFragment` / `fragment_home.xml`, `SessionStartGuide`, `ProfileFragment`)**:
  - Wire a clean `"How It Works / Features"` button/pill on the Home & Profile screens (reusing `EconomyGuideActivity`) and include `"View Full Guide"` option in the first-time `SessionStartGuide` so new users can open it anytime.

## Step 3: News & Announcements Filters, Weekly/Monthly Reward News & `NEW` Badges
- **`AnnouncementStore.java`**:
  - Add `getSquadLastSeen(Context)` / `markSquadSeen(Context)` alongside `getLastSeen` / `markAllSeen` so new Weekly/Monthly leaderboard cycles also surface a clear `NEW` badge on `cardSquadWinners` and clear when `SquadLeaderboardActivity` or `AnnouncementsActivity` is viewed.
- **`activity_announcements.xml` & `AnnouncementsActivity.java` & `AnnouncementsAdapter.java`**:
  - Rename header to **News & Announcements** and add 3 filter pills: **All News**, **Announcements**, **Weekly / Monthly Rewards**.
  - Attach lifecycle-safe listeners (`isFinishing() || isDestroyed()`, detached in `onDestroy()`) to:
    - `/announcements/feed` (classified by `tag` / category; reward-tagged items appear in both **All News** and **Weekly / Monthly Rewards**, general items in **All News** and **Announcements**).
    - `/leaderboard/weekly` and `/leaderboard/monthly` metadata (`periodLabel`, `publishedAt`, `announcementUrl`, `winnerUsername`/`standingsCount` if present) synthesized into read-only reward news cards with Play-compliant copy (`"Weekly Squad Winners"`, `"Monthly Squad Standings"`) and external X (`@lynxnetwork_`) / Telegram links via `AnnouncementStore.openExternal(...)`.
  - Mark both `markAllSeen` and `markSquadSeen` when viewed so `NEW` badges clear cleanly.
- **`HomeFragment.java` & `fragment_home.xml` & `SquadLeaderboardActivity.java`**:
  - Keep `announcementBannerNewBadge` (`NEW`) visible on `HomeFragment` banner whenever unread announcements exist, plus add/update a `NEW` indicator on `cardSquadWinners` (`txtSquadWinnersLivePill` or dedicated `txtSquadWinnersNewBadge`) driven by live `/leaderboard/weekly` + `/leaderboard/monthly` `publishedAt` > `squad_last_seen` (detaching the listener cleanly in `onDestroyView()`).
  - Call `AnnouncementStore.markSquadSeen(this)` in `SquadLeaderboardActivity` when loaded so the badge clears after viewing.

## Step 4: Verification
- Run `./gradlew assembleDebug` and confirm `BUILD SUCCESSFUL` with zero errors.
- Report all created/modified Java and XML files cleanly.
