# 7-Day Repeating Streak Reward Ladder & Smart State-Aware Notification System Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Implement a 7-day repeating streak reward cycle (`cycleDay` 1..7) with permanent `completedWeeks` and a WorkManager-based smart, state-aware local notification scheduler with quiet hours, auto-backoff, and safe permission requests in Lynx Network 2.0.

**Architecture:** 
- `StreakManager.java`: Centralizes the 7-day repeating ladder (+2, +3, +4, +5, +6, +8, +15 LYX + 24h 1.25x rate boost), shield protection integration, and Firebase RTDB persistence (`cycleDay`, `completedWeeks`, `streakCount`).
- `SmartReminderScheduler.java`: Manages WorkManager jobs for session complete alerts and streak expiry warnings, applies quiet hours (22:00–08:00 -> 08:30), enforces a 2/day frequency cap, implements 3-cycle auto-backoff to a single Day-7 win-back reminder, and creates notification channels (`session_alerts`, `streak_reminders`, `squad_updates`).
- `HomeFragment.java` & `fragment_home.xml`: Updates the 7-step segmented pill strip with Swiss-minimalist styling (`#0D0F12`, `#F2542D`, `1dp` border, `tnum`), highlights today's claimable step, and integrates permission requests on session start.

**Tech Stack:** Native Android, Java 8, AndroidX WorkManager, Firebase RTDB, Material Components, JUnit 4.

**Spec:** User request specifying 7-day ladder values (+2, +3, +4, +5, +6, +8, +15 LYX + 24h 1.25x boost), WorkManager scheduler with quiet hours (22:00–08:00 local time), auto-backoff, and zero emojis.

## Global Constraints
- Swiss-minimalist tokens: `#0D0F12` dark / clean light surfaces, `#F2542D` Flame Orange accent, `1dp` hairline borders, `cardElevation="0dp"`.
- Tabular numbers (`tnum`) for all balances/days.
- Vector icons only, strictly zero emojis in any copy or drawables.
- Strictly in-app LYX loyalty points with zero cash claims.
- `POST_NOTIFICATIONS` permission checked safely on Android 13+ only after first session start, never on cold launch.

## Review Focus
1. **Timezone & Quiet Hours:** Calculations must correctly handle overnight intervals (22:00 to 08:00) across midnight without infinite loops or negative delays.
2. **Streak Shield Integration:** When missing a day, if `streakShieldCount >= 1` and missed window is < 24h, consume shield and preserve `cycleDay`; otherwise reset `cycleDay` to 1 while keeping `completedWeeks`.
3. **Double Claim Prevention:** Same calendar day UTC cannot claim twice; transaction or lock guards against concurrent clicks.
4. **Day 7 Rollover:** Claiming Day 7 credits +15 LYX, applies 24h 1.25x boost, increments `completedWeeks` by 1, and rolls `cycleDay` back to 1.
5. **Notification Cleanup:** When user starts a session or claims a streak, old pending notifications for that event must be canceled immediately via WorkManager.

---

### Inspected Files
- `app/src/main/java/network/lynx/app/MiningStreakManager.java`
- `app/src/main/java/network/lynx/app/StreakMultiplierManager.java`
- `app/src/main/java/network/lynx/app/StreakShieldManager.java`
- `app/src/main/java/network/lynx/app/BoostManager.java`
- `app/src/main/java/network/lynx/app/MiningEngine.java`
- `app/src/main/java/network/lynx/app/HomeFragment.java`
- `app/src/main/res/layout/fragment_home.xml`
- `app/src/main/java/network/lynx/app/NotificationHelper.java`
- `app/src/main/java/network/lynx/app/SmartNotificationScheduler.java`
- `app/src/main/java/network/lynx/app/SessionNotificationScheduler.java`
- `database.rules.json`

---

### Task 1: StreakManager Core Logic & Unit Tests
**Files:**
- Create: `app/src/main/java/network/lynx/app/StreakManager.java`
- Create: `app/src/test/java/network/lynx/app/StreakManagerTest.java`
- Modify: `database.rules.json`

- [ ] **Step 1:** Write `StreakManagerTest.java` testing the 7-day reward ladder (+2, +3, +4, +5, +6, +8, +15), Day 7 week completion & rollover, streak break logic, and shield preservation.
- [ ] **Step 2:** Implement `StreakManager.java` with methods `getRewardForDay(int day)`, `claimToday()`, `checkAndResolveStreakStatus()`, `getCycleDay()`, `getCompletedWeeks()`, and RTDB sync.
- [ ] **Step 3:** Update `database.rules.json` to allow `cycleDay` and `completedWeeks` under `/users/{uid}`.
- [ ] **Step 4:** Run tests: `.\gradlew.bat testDebugUnitTest --tests network.lynx.app.StreakManagerTest`.

---

### Task 2: SmartReminderScheduler with WorkManager & Quiet Hours
**Files:**
- Create: `app/src/main/java/network/lynx/app/SmartReminderScheduler.java`
- Create: `app/src/test/java/network/lynx/app/SmartReminderSchedulerTest.java`

- [ ] **Step 1:** Write `SmartReminderSchedulerTest.java` testing quiet hours deferral (22:00–08:00 -> 08:30 next morning or same morning), frequency capping (max 2/day), and 3-cycle auto-backoff.
- [ ] **Step 2:** Implement `SmartReminderScheduler.java`:
  - Channels: `session_alerts`, `streak_reminders`, `squad_updates`.
  - Static Worker: `ReminderWorker` posting notification using `NotificationCompat.Builder`.
  - Methods: `scheduleSessionComplete(Context, long sessionEndTime)`, `scheduleStreakExpiryWarning(Context, int cycleDay, double rewardAmount, long deadlineMillis)`, `cancelSessionReminders(Context)`, `cancelStreakReminders(Context)`, `recordUserActive(Context)`.
  - Quiet hours helper: `adjustForQuietHours(long targetEpochMillis)`.
  - Notification permission helper: `requestPermissionAfterFirstSession(Activity)`.
- [ ] **Step 3:** Run tests: `.\gradlew.bat testDebugUnitTest --tests network.lynx.app.SmartReminderSchedulerTest`.

---

### Task 3: Swiss-Minimalist HomeFragment Streak Strip & Integration
**Files:**
- Modify: `app/src/main/res/layout/fragment_home.xml`
- Modify: `app/src/main/java/network/lynx/app/HomeFragment.java`
- Create: `app/src/main/res/drawable/ic_chest_swiss.xml`

- [ ] **Step 1:** Create `ic_chest_swiss.xml` (clean vector icon for Day 7 finale reward, replacing any emojis).
- [ ] **Step 2:** Update `fragment_home.xml` streak strip labels and reward texts (+2, +3, +4, +5, +6, +8, +15) with `tnum` and hairline Swiss borders.
- [ ] **Step 3:** Update `HomeFragment.java`:
  - Connect to `StreakManager.getInstance(context)`.
  - Render today's claimable step highlighted in `#F2542D` Flame Orange.
  - On claim: call `StreakManager.claimToday()`, trigger `SmartReminderScheduler.cancelStreakReminders(context)`, activate 24h 1.25x boost if Day 7, and update balance.
  - On mining session start: schedule `SmartReminderScheduler.scheduleSessionComplete(...)`, cancel old session alert, and prompt `POST_NOTIFICATIONS` permission if first session.
  - In `loadStreakData()` / `onResume()`: resolve streak status and schedule streak expiry warning if unclaimed.

---

### Task 4: End-to-End Build & Lint Verification
- [ ] **Step 1:** Run `.\gradlew.bat testDebugUnitTest` to ensure all existing and new unit tests pass.
- [ ] **Step 2:** Run `.\gradlew.bat lintDebug assembleDebug` to verify zero lint and compilation issues.
- [ ] **Step 3:** Verify APK generated cleanly and check git diff.
