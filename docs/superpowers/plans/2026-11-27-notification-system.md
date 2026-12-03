# Lynx Network 2.0 Notification System Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Build a solid, self-running notification system for Lynx Network 2.0 (Native Android — Java + XML + Firebase RTDB + Cloud Functions) that re-engages inactive users at controlled intervals, alerts on bonus/streak availability, and builds healthy FOMO without spamming or violating Play Store policies.

**Architecture:** Layered defense: (1) Android local WorkManager + AlarmManager for session/streak reminders (works even if FCM fails), (2) FCM data messages from Cloud Functions for server-driven inactivity FOMO and bonus alerts, (3) per-user notification preference switches stored in RTDB and honored on both client and server, (4) anti-spam guards (max 1 inactivity push/day per user, per-type cooldowns, POST_NOTIFICATIONS permission on API 33+).

**Tech Stack:** Java, Android WorkManager 2.8.1, Firebase RTDB, Firebase Cloud Functions, FCM, XML layouts/strings, compileSdk 36 / minSdk 24.

**Spec:** User-provided requirements message (no external URL). All copy must avoid banned words: mining, cash, money, $, USD, raffle, gift card, payout, mainnet.

## Global Constraints

- compileSdk = 36, minSdk = 24, targetSdk = 36
- No banned words in any notification title/body: mining, cash, money, $, USD, raffle, gift card, payout, mainnet
- 4 notification channels must exist: channel_session, channel_streak, channel_squad, channel_news
- Deep-link every notification tap into MainActivity with `target_tab` (home, squad, network, profile) + `PendingIntent.FLAG_IMMUTABLE`
- Max 1 inactivity push per user per 24 hours
- Honor 4 user switches: Session Alerts, Squad Pings, Streak Reminders, Network News
- POST_NOTIFICATIONS permission on API 33+ without blocking core app usage if denied
- WorkManager unique work (REPLACE policy) so duplicate notifications never stack
- Cloud Functions: interval inactivity FOMO (every hour), bonus/milestone alert, FCM token cleanup on registration-token-not-registered

## Review Focus

- FCM token cleanup never called → stale tokens accumulate and FCM sends fail silently. Test: send to invalid token, verify cleanup function invoked.
- Inactivity FOMO nudge fires more than once per 24h for same user → spam. Test: `lastInactivityNotifAt` within 24h, verify skip.
- Banned word slips into copy → Play Store rejection. Test: grep all notification strings for banned words.
- User turns off "Streak Reminders" switch but still gets streak rescue → policy violation. Test: switch off, verify no streak notification sent.
- WorkManager unique work not REPLACE → duplicate session-end/stacked streak-rescue workers. Test: schedule twice, verify only one pending.
- `lastInactivityNotifAt` not updated after sending → nudge fires every hour forever. Test: verify field updated in RTDB after send.
- `lastActiveAt` not updated on app open/session start → inactivity timer never resets. Test: verify field updated in RTDB on session start/claim/app open.
- BootReceiver doesn't reschedule InactivityFomoWorker → notifications lost after reboot. Test: boot intent, verify worker re-scheduled.

---

### Task 1: Add `lastInactivityNotifAt` field + notificationPrefs sync to UserRepository

**Files:**
- Modify: `app/src/main/java/network/lynx/app/UserRepository.java` — add `lastInactivityNotifAt` field to UserProfile, parse from RTDB, add `notificationPrefs` map field, add setter methods

**Interfaces:**
- Consumes: none
- Produces: `UserProfile.lastInactivityNotifAt` (long), `UserProfile.notificationPrefs` (Map<String,Boolean>), `setLastInactivityNotifAt(long)`, `setNotificationPrefs(Map<String,Boolean>)`

- [ ] **Step 1: Add `lastInactivityNotifAt` and `notificationPrefs` fields to UserProfile**
- [ ] **Step 2: Parse `lastInactivityNotifAt` and `notificationPrefs` from RTDB snapshot in `onDataChange`**
- [ ] **Step 3: Add public setter methods for both fields**
- [ ] **Step 4: Verify build compiles** (`./gradlew compileDebugJavaWithJavac`)

---

### Task 2: Create `NotificationPreferenceManager.java` — centralized switch manager with RTDB sync

**Files:**
- Create: `app/src/main/java/network/lynx/app/NotificationPreferenceManager.java`

**Interfaces:**
- Consumes: Context, UserRepository.UserProfile
- Produces: `isEnabled(Context, String key)`, `setEnabled(Context, String key, boolean)`, `syncToFirebase(Map<String,Boolean>)`, `getAllPrefs(Context)`

- [ ] **Step 1: Write class with 4 keys (notif_session, notif_squad, notif_streak, notif_news), default true, local SharedPreferences backing + RTDB sync**
- [ ] **Step 2: Verify build compiles**

---

### Task 3: Honor notification switches in NotificationHelper + add FOMO nudge builders

**Files:**
- Modify: `app/src/main/java/network/lynx/app/NotificationHelper.java` — add per-type switch checks to `safeSend`/callers, add `showSessionReadyNudge()`, `showStreakRescueNudge()`, `showSquadPingNudge()`, `showNetworkNewsNudge()`, `showInactivityFomoNudge(int hours)`, `showBonusMilestoneAlert()` methods using existing 4 channels

**Interfaces:**
- Consumes: Context, SharedPreferences (notif_prefs)
- Produces: new builder methods returning void, each respecting the corresponding switch key

- [ ] **Step 1: Add switch-check helper `isTypeEnabled(Context, String channelKey)`**
- [ ] **Step 2: Add `showSessionReadyNudge()` using CHANNEL_SESSION + NOTIF_SESSION_START (copy-safe)**
- [ ] **Step 3: Add `showInactivityFomoNudge(int hoursInactive)` using CHANNEL_SESSION + new ID (copy-safe, tiered copy for 24h/48h/72h)**
- [ ] **Step 4: Add `showBonusMilestoneAlert()` using CHANNEL_NEWS + new ID (copy-safe)**
- [ ] **Step 5: Wire switch checks into existing builder entry points (showStreakRescue, showSquadPingReceived, showNetworkNews)**
- [ ] **Step 6: Verify build compiles**

---

### Task 4: Wire `lastActiveAt` updates in HomeFragment + ProfileFragment

**Files:**
- Modify: `app/src/main/java/network/lynx/app/HomeFragment.java` — update `lastActiveAt` in SharedPreferences + RTDB on app open/resume
- Modify: `app/src/main/java/network/lynx/app/ProfileFragment.java` — sync 4 notification switches to RTDB `notificationPrefs` when toggled

**Interfaces:**
- Consumes: UserRepository, FirebaseDatabase
- Produces: `lastActiveAt` written to RTDB on resume, `notificationPrefs` written to RTDB on toggle

- [ ] **Step 1: In HomeFragment.onResume, write `lastActiveAt` = now to user's RTDB node**
- [ ] **Step 2: In ProfileFragment toggle listeners, write each switch to RTDB `notificationPrefs/{key}`**
- [ ] **Step 3: Verify build compiles**

---

### Task 5: Create `InactivityFomoWorker.java` — WorkManager local fallback for session/streak reminders

**Files:**
- Create: `app/src/main/java/network/lynx/app/InactivityFomoWorker.java`

**Interfaces:**
- Consumes: Context, WorkerParameters, UserRepository
- Produces: `schedule(Context)`, `cancel(Context)`, does local checks (session end, streak expiry) and calls NotificationHelper

- [ ] **Step 1: Write Worker with doWork() checking session end / streak status via UserRepository**
- [ ] **Step 2: Add static `schedule(Context)` with unique periodic work (1h, REPLACE policy)**
- [ ] **Step 3: Add static `cancel(Context)`**
- [ ] **Step 4: Register in BootReceiver.rescheduleAfterBoot path**
- [ ] **Step 5: Verify build compiles**

---

### Task 6: Add Cloud Functions — inactivity FOMO nudge + bonus/milestone alert + token cleanup

**Files:**
- Modify: `cloud-functions/index.js` — add `sendInactivityFomoNudge` (every hour), `sendBonusMilestoneAlert` (daily), enhance existing FCM send blocks to cleanup tokens on `registration-token-not-registered`, honor `notificationPrefs` in RTDB

**Interfaces:**
- Consumes: RTDB `/users/{uid}` (lastActiveAt, lastInactivityNotifAt, notificationPrefs, fcmToken)
- Produces: FCM data messages with types `inactivity_fomo_24h`, `inactivity_fomo_48h`, `inactivity_fomo_72h`, `bonus_milestone`

- [ ] **Step 1: Add `sendInactivityFomoNudge` scheduled every hour — query users inactive >=24h/48h/72h, skip if lastInactivityNotifAt within 24h, skip if corresponding switch off, update lastInactivityNotifAt**
- [ ] **Step 2: Add `sendBonusMilestoneAlert` scheduled daily — notify users with unclaimed streak milestones or bonus windows, deep-link to home**
- [ ] **Step 3: Add reusable `cleanupInvalidToken(token)` helper called from every `messaging.sendEach` response handler**
- [ ] **Step 4: Honor `notificationPrefs` switches in all Cloud Function notification paths**
- [ ] **Step 5: Verify no syntax errors** (`cd cloud-functions && npm install && npx eslint index.js` or `node -c index.js`)

---

### Task 7: Add notification copy strings (copy-safe, no banned words)

**Files:**
- Modify: `app/src/main/res/values/strings.xml` — add copy for new notification types (session ready, streak rescue, squad ping, network news, inactivity FOMO 24h/48h/72h, bonus milestone)
- Modify: `app/src/main/res/values-night/strings.xml` if exists (same keys)

**Interfaces:**
- Consumes: none
- Produces: string resources referenced by NotificationHelper

- [ ] **Step 1: Add all new string resources, verifying none contain banned words**
- [ ] **Step 2: Verify build compiles (R.java regeneration)**

---

### Task 8: Update AndroidManifest + LynxApplication wiring

**Files:**
- Modify: `app/src/main/AndroidManifest.xml` — ensure InactivityFomoWorker not needed as separate receiver (WorkManager handles), verify BootReceiver already present
- Modify: `app/src/main/java/network/lynx/app/LynxApplication.java` — schedule InactivityFomoWorker in scheduleBackgroundWorkers, initialize NotificationPreferenceManager

**Interfaces:**
- Consumes: none
- Produces: worker scheduled on app start

- [ ] **Step 1: Add InactivityFomoWorker.schedule() call in LynxApplication.scheduleBackgroundWorkers()**
- [ ] **Step 2: Verify BootReceiver already reschedules (it does — confirm no change needed)**
- [ ] **Step 3: Verify build compiles**

---

### Task 9: Full build + test verification

**Files:**
- Test: `./gradlew assembleDebug`
- Test: `./gradlew testDebugUnitTest`
- Test: `node -c cloud-functions/index.js`

**Interfaces:**
- Consumes: all modified/created files
- Produces: BUILD SUCCESSFUL for both Android and Cloud Functions

- [ ] **Step 1: Run `./gradlew assembleDebug` — expect BUILD SUCCESSFUL**
- [ ] **Step 2: Run `./gradlew testDebugUnitTest` — expect all tests pass**
- [ ] **Step 3: Run `node -c cloud-functions/index.js` — expect no syntax errors**
- [ ] **Step 4: Grep all Java/XML for banned words — expect zero matches**

---

## Self-Review

| Spec requirement | Task(s) covering it |
|---|---|
| 4 channels: channel_session, channel_streak, channel_squad, channel_news | Already exist in NotificationHelper (Task 3 confirms) |
| 24h Session Ready scheduled on session start, cancelled on logout/reset, re-hydrated on BOOT_COMPLETED | Task 5 (SessionNotificationScheduler already exists) |
| 21h Streak Rescue scheduled on daily check-in | Task 5 (StreakRescueWorker already exists) |
| Deep-link every notification tap to MainActivity with target_tab + FLAG_IMMUTABLE | Already exists; Task 3 adds new methods following same pattern |
| lastActiveAt + lastInactivityNotifAt under /users/{uid} | Task 1 |
| Interval Inactivity & FOMO Nudge (every hour): 24h/48h/72h tiers, max 1/day per user | Task 6 |
| Bonus / Milestone Alert | Task 6 |
| FCM token cleanup on registration-token-not-registered | Task 6 |
| Honor 4 user switches | Tasks 2, 3, 6 |
| POST_NOTIFICATIONS on API 33+, non-blocking if denied | Already in manifest; NotificationHelper.safeSend checks permission |
| No banned words in copy | Task 7 |
| ./gradlew assembleDebug + testDebugUnitTest pass | Task 9 |

Plan is complete. Recommend **Native** execution — all tasks are in this session, dependencies are linear, and the plan carries all interface decisions. A fresh reviewer should check the whole branch at the end.

Does the plan capture what you want, and should we proceed with Native execution?