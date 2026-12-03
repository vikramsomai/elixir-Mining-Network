# Notification Engagement System Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Make every locally-triggered engagement notification (streak rescue, session lifecycle, inactivity) share the same global frequency cap the FCM/server path already enforces, delete the confirmed-dead duplicate schedulers, add the one genuinely missing trigger (session-ending-soon), and fix the server cron's missing quiet-hours awareness.

**Architecture:** `NotificationHelper` stays the sole rendering layer (channels, builders, deep links) — untouched. `NotificationOrchestrator.tryNotify(dedupeId)` becomes the mandatory last-pass gate every *locally-triggered* send passes through, wrapping the call site, not `NotificationHelper` itself (keeps the 13 FCM-dispatched types, already uniformly gated in `LynxFirebaseMessagingService`, and the ~15 purely transactional local confirmations untouched and low-risk). One new pure class, `SessionLifecycleTrigger`, computes session state so the one net-new trigger (ending-soon) is unit-testable without a device.

**Tech Stack:** Java (Android client), WorkManager, Firebase RTDB/FCM, Node.js Cloud Functions (`firebase-admin`/`firebase-functions`).

**Spec:** `docs/superpowers/specs/2026-11-30-notification-engagement-system-design.md`

## Global Constraints

- Every new/changed user-facing string stays in "Cloud Session" / "LYX Balance" / loyalty-points language — never "mine" as a cash verb, "wallet", "cashout", "withdraw" (spec Anti-Goals).
- No trigger may read from the legacy `mining/startTime` node as a session-state source — canonical state is `sessionStartAt`/`sessionEndAt`/`isSessionActive` on `/users/{uid}` (spec Anti-Goals; this is the exact bug class fixed earlier this session in `BackgroundNotificationWorker`).
- Any new server-time-sensitive comparison uses `AntiCheatValidator.getInstance(context).getServerTime()`, never raw `System.currentTimeMillis()` (spec Constraints).
- `NotificationPreferenceManager`'s 4 toggles (`notif_session`/`notif_squad`/`notif_streak`/`notif_news`) keep being the honored opt-out; no new trigger bypasses them.
- `NotificationOrchestrator.withinCap(List<Long>, long)` and `isDuplicate(Set<String>, String)` signatures are pinned by `NotificationOrchestratorTest` — do not change them. Only the private persistence plumbing around them changes in Task 1.
- Project ID (for Task 9's `.firebaserc`): `elixir-mining-app` (from `app/google-services.json`).

## Review Focus

- **A dedupeId reused daily (e.g. a recurring streak-rescue or session-ready nudge) gets permanently blocked after its first-ever send**, because `NotificationOrchestrator`'s id storage never expired entries — this is the exact bug Task 1 exists to fix, and it would silently break every trigger wired in Tasks 2–4 if not fixed first. Task 1's test pins the fix.
- **A user who dismisses/ignores notifications for days still only gets 2 pushes per rolling 24h, system-wide**, not per trigger type — Task 2/3's tests must prove a second trigger within the same window is suppressed, not just that the first one fires.
- **A session that ends while the phone is off for days** must not fire "ending soon" after it already fired "complete" (state moved past ending-soon) — `SessionLifecycleTrigger`'s test in Task 6 covers this ordering explicitly.
- **The Cloud Function's new quiet-hours check must not drop a notification, only defer it** — a user flagged as "in quiet hours" this hour must still be eligible next hour (not marked as already-notified). Task 8's test/manual-check covers this.
- **Deleting `SessionNotificationScheduler.rescheduleAfterBoot()` must not leave `BootReceiver` calling a removed method** — Task 5 explicitly checks every call site compiles after deletion, not just that the deleted files are gone.

---

## File Structure

| File | Responsibility |
|---|---|
| `app/src/main/java/network/lynx/app/NotificationOrchestrator.java` | Modify — fix dedupe-id expiry (Task 1) |
| `app/src/main/java/network/lynx/app/InactivityFomoWorker.java` | Modify — gate existing sends + fire new ending-soon trigger (Tasks 2, 7) |
| `app/src/main/java/network/lynx/app/SmartReminderScheduler.java` | Modify — replace private cap with shared gate (Task 2) |
| `app/src/main/java/network/lynx/app/BackgroundNotificationWorker.java` | Modify — gate its 4 local sends (Task 3) |
| `app/src/main/java/network/lynx/app/InactivityLockManager.java` | Modify — server-time + shared gate (Task 4) |
| `app/src/main/java/network/lynx/app/SmartNotificationScheduler.java`, `SmartNotificationService.java`, `SmartNotificationWorker.java`, `SmartNotificationReceiver.java` | Delete (Task 5) |
| `app/src/main/java/network/lynx/app/SessionNotificationScheduler.java` | Modify — delete dead streak-rescue methods (Task 5) |
| `app/src/main/java/network/lynx/app/BootReceiver.java`, `MainActivity.java`, `LynxApplication.java` | Modify — remove dead call sites (Task 5) |
| `app/src/main/java/network/lynx/app/SessionLifecycleTrigger.java` | Create — pure trigger class (Task 6) |
| `app/src/test/java/network/lynx/app/SessionLifecycleTriggerTest.java` | Create (Task 6) |
| `app/src/main/java/network/lynx/app/NotificationHelper.java` | Modify — add `showSessionEndingSoon()` (Task 7) |
| `app/src/main/java/network/lynx/app/UserRepository.java` | Modify — write UTC offset alongside `lastActiveAt` (Task 8) |
| `cloud-functions/index.js` | Modify — quiet-hours check in `sendInactivityFomoNudge` (Task 8); merge leaderboard function (Task 9) |
| `firebase.json`, `.firebaserc` | Create (Task 9) |

---

### Task 1: Fix `NotificationOrchestrator` dedupe-id expiry

**Files:**
- Modify: `app/src/main/java/network/lynx/app/NotificationOrchestrator.java:63-146`
- Test: `app/src/test/java/network/lynx/app/NotificationOrchestratorTest.java`

**Interfaces:**
- Consumes: nothing new.
- Produces: a new pure static method `pruneExpiredIds(Map<String, Long> idTimestamps, long now): Map<String, Long>` — keeps only entries whose timestamp is within the last 24h of `now`. `tryNotify(String dedupeId)` keeps its existing public signature and behavior contract, but now calls this before checking `isDuplicate`, so a `dedupeId` used once no longer blocks that same id forever. `withinCap(List<Long>, long)`/`isDuplicate(Set<String>, String)` pure signatures are unchanged (pinned by existing tests). Every later task (2, 3, 4, 7) calls `NotificationOrchestrator.getInstance(context).tryNotify(dedupeId)` and depends on this fix.

This project has no Robolectric (`app/build.gradle.kts` only declares `testImplementation(libs.junit)`), so — matching this codebase's established pattern for every other Firebase/Context-coupled class this session (`SessionEarningsCalculator`, `UserDataSanitizer`) — the fix is to extract the one piece of logic that's actually buggy into a pure, `Context`-free static method, test *that*, and leave the stateful `SharedPreferences` plumbing (`readTimes`/`recordShown`, untestable in a plain JUnit module) as a thin wrapper around it.

- [ ] **Step 1: Write the failing test** in `NotificationOrchestratorTest.java`:

```java
@Test
public void pruneExpiredIds_dropsEntriesOlderThan24h_keepsRecentOnes() {
    long now = 1_000_000_000L;
    Map<String, Long> input = new HashMap<>();
    input.put("recent", now - 1000L);
    input.put("stale", now - DAY - 1000L);
    Map<String, Long> kept = NotificationOrchestrator.pruneExpiredIds(input, now);
    assertTrue(kept.containsKey("recent"));
    assertFalse(kept.containsKey("stale"));
}

@Test
public void pruneExpiredIds_emptyMapStaysEmpty() {
    assertTrue(NotificationOrchestrator.pruneExpiredIds(new HashMap<>(), 1_000_000L).isEmpty());
}
```

- [ ] **Step 2: Run test to verify it fails.** `./gradlew testDebugUnitTest --tests "*NotificationOrchestratorTest*"` — expect FAIL with "method not found".

- [ ] **Step 3: Implement.**
  - Add `public static Map<String, Long> pruneExpiredIds(Map<String, Long> idTimestamps, long now)` to `NotificationOrchestrator.java` — filters to entries where `value > now - DAY_MS`.
  - Change the stateful storage from the two parallel stores (`KEY_TIMES: List<Long>`, `KEY_IDS: Set<String>`, where ids never expire) to one store of `id -> timestamp` pairs serialized as `"id1:ts1,id2:ts2,..."` under a new key `KEY_ID_TIMESTAMPS`. `tryNotify`: read the map, call `pruneExpiredIds(map, now)` to get the live set for `isDuplicate(prunedMap.keySet(), dedupeId)`; `withinCap` still reads the separate `KEY_TIMES` list exactly as before (unchanged — that part was never buggy). `recordShown`: add the new `(dedupeId, now)` pair to the map, write back only the pruned result (so the stored map never grows past 24h of entries). Drop the old `KEY_IDS` key/logic outright — this is local device cache with no durability requirement, no migration needed.

- [ ] **Step 4: Run tests to verify they pass.** `./gradlew testDebugUnitTest --tests "*NotificationOrchestratorTest*"` — expect PASS, plus confirm `withinCap`/`isDuplicate` tests (unchanged signatures) still pass.

- [ ] **Step 5: Commit.**

```bash
git add app/src/main/java/network/lynx/app/NotificationOrchestrator.java app/src/test/java/network/lynx/app/NotificationOrchestratorTest.java
git commit -m "fix: NotificationOrchestrator dedupe ids now expire after 24h instead of forever"
```

---

### Task 2: Gate `InactivityFomoWorker` and `SmartReminderScheduler.ReminderWorker` through the shared orchestrator

**Files:**
- Modify: `app/src/main/java/network/lynx/app/InactivityFomoWorker.java:80,94`
- Modify: `app/src/main/java/network/lynx/app/SmartReminderScheduler.java:274-282` (and remove now-dead `KEY_NOTIF_TS_1`/`KEY_NOTIF_TS_2`/`checkFrequencyCap` once nothing calls them — grep first)

**Interfaces:**
- Consumes: `NotificationOrchestrator.getInstance(context).tryNotify(String dedupeId): boolean` (Task 1).
- Produces: nothing new for later tasks; this is a leaf wiring change.

- [ ] **Step 1: Write the failing test(s).** These two workers' `doWork()` isn't easily unit-testable (WorkManager `Worker` + live Firebase singletons) — this codebase's established pattern is to NOT unit-test these worker classes directly (none of `BackgroundNotificationWorker`, `InactivityFomoWorker`, `SmartReminderScheduler.ReminderWorker` have existing tests). Skip Steps 1–2 for this task; verification is the manual device check in Step 4.

- [ ] **Step 3: Implement.**
  - In `InactivityFomoWorker.doWork()`: before `helper.showSessionReadyNudge()` (line 80), add `if (!NotificationOrchestrator.getInstance(appCtx).tryNotify("session_ready_" + user.uid)) return Result.success();` — same pattern before `helper.showStreakRescue(user.streakCount)` (line 94) with dedupeId `"streak_rescue_" + user.uid`. Keep the existing `NUDGE_COOLDOWN_MS` per-type-24h bookkeeping as-is (first-pass filter, cheap); the orchestrator call is the new last-pass cross-type ceiling.
  - In `SmartReminderScheduler.ReminderWorker.doWork()`: replace the `checkFrequencyCap(ts1, ts2, now)` check (lines 278-282) with `if (!NotificationOrchestrator.getInstance(context).tryNotify(isStreakReminder ? "streak_reminder" : "streak_winback")) { return Result.success(); }` — note this check needs `isStreakReminder`/`notifId` already read from `getInputData()`, so move it after those reads (around line 298) rather than before. Delete `KEY_NOTIF_TS_1`, `KEY_NOTIF_TS_2`, `checkFrequencyCap(...)` once confirmed unused (grep for `checkFrequencyCap` — it's only called here and tested nowhere, per Global Constraints the pure test file for this doesn't exist yet so there's nothing to update).

- [ ] **Step 4: Manual verification.** On a test device/account: force each of `InactivityFomoWorker`'s two conditions and `SmartReminderScheduler`'s streak-expiry-warning path to fire once; confirm each posts a notification. Then force a third trigger (any of the above, or an FCM test push) within the same 24h and confirm it's suppressed (check Logcat for `"Notification suppressed"` from `NotificationOrchestrator`).

- [ ] **Step 5: Commit.**

```bash
git add app/src/main/java/network/lynx/app/InactivityFomoWorker.java app/src/main/java/network/lynx/app/SmartReminderScheduler.java
git commit -m "fix: route InactivityFomoWorker and streak-reminder sends through the shared notification cap"
```

---

### Task 3: Gate `BackgroundNotificationWorker`'s 4 local sends

**Files:**
- Modify: `app/src/main/java/network/lynx/app/BackgroundNotificationWorker.java:111,154,167-168,222-223,265-266`

**Interfaces:**
- Consumes: `NotificationOrchestrator.getInstance(context).tryNotify(String): boolean` (Task 1).
- Produces: nothing new.

- [ ] **Step 1–2: Skip** (same reasoning as Task 2 — no existing test harness for this `Worker`; manual verification in Step 4).

- [ ] **Step 3: Implement.** Wrap each of the 4 `NotificationHelper.getInstance(...).show*(...)` calls inside `checkMiningCompletion`/`checkBoostExpiring`/`checkInactivityLock` with a `tryNotify(...)` guard, using a dedupeId that identifies the *user+event*, not just the type (since this worker runs for one user per invocation already, a type-level id is fine): `"mining_complete"`, `"boost_expiring_temp"` / `"boost_expiring_turbo"` (two distinct call sites — give them distinct ids so one doesn't suppress the other), `"inactivity_lock_warning"`. `checkAppUpdate` stays ungated (app-update isn't a retention/FOMO trigger — it's a one-off admin broadcast, consistent with the spec's transactional-vs-retention split).

- [ ] **Step 4: Manual verification.** Force the mining-completion check (per this session's earlier fix, via canonical `sessionEndAt`) and the inactivity-lock check to both fire within the same 24h window on a test account; confirm the second is suppressed.

- [ ] **Step 5: Commit.**

```bash
git add app/src/main/java/network/lynx/app/BackgroundNotificationWorker.java
git commit -m "fix: route BackgroundNotificationWorker's local sends through the shared notification cap"
```

---

### Task 4: Fix `InactivityLockManager`'s clock source and gate its send

**Files:**
- Modify: `app/src/main/java/network/lynx/app/InactivityLockManager.java:152-168`

**Interfaces:**
- Consumes: `AntiCheatValidator.getInstance(context).getServerTime(): long` (already used elsewhere in this codebase); `NotificationOrchestrator.tryNotify(String): boolean`.
- Produces: nothing new.

- [ ] **Step 1–2: Skip** (`checkLockStatus()` is a Firebase-listener-driven instance method with no existing test harness; same pattern as Tasks 2–3).

- [ ] **Step 3: Implement.** In `checkLockStatus()`'s `onDataChange`, replace `long now = System.currentTimeMillis();` (line 152) with `long now = AntiCheatValidator.getInstance(context).getServerTime();`. Wrap the `NotificationHelper.getInstance(context).showInactivityLockWarning(...)` call (lines 166-167) with `if (NotificationOrchestrator.getInstance(context).tryNotify("inactivity_lock_warning")) { ... }` — same dedupeId as Task 3's `BackgroundNotificationWorker` use, since they warn about the exact same condition from two different trigger paths (app-open vs. hourly background check) and should count against each other, not stack.

- [ ] **Step 4: Manual verification.** On a test account with `activityLock/lastActivityTime` set to trigger the warning threshold, open the app (foreground trigger) and separately force the background worker (Task 3) within 24h; confirm only the first notification lands.

- [ ] **Step 5: Commit.**

```bash
git add app/src/main/java/network/lynx/app/InactivityLockManager.java
git commit -m "fix: InactivityLockManager uses server time and shares the inactivity-warning cap with the background worker"
```

---

### Task 5: Delete dead notification classes and their call sites

**Files:**
- Delete: `app/src/main/java/network/lynx/app/SmartNotificationScheduler.java`, `SmartNotificationService.java`, `SmartNotificationWorker.java`, `SmartNotificationReceiver.java`
- Modify: `app/src/main/java/network/lynx/app/SessionNotificationScheduler.java` — delete `scheduleStreakRescue()`, `storeStreakExpiry()`, `getStreakExpiry()`, `rescheduleAfterBoot()` (all confirmed zero live callers for their actual effect; `rescheduleAfterBoot` is called but is a no-op since `getStreakExpiry` always returns 0)
- Modify: `app/src/main/java/network/lynx/app/BootReceiver.java` — remove the `SmartNotificationScheduler.scheduleSmartNotifications(context)` and `SessionNotificationScheduler.rescheduleAfterBoot(context)` call sites
- Modify: `app/src/main/java/network/lynx/app/MainActivity.java:144` — remove the `SmartNotificationScheduler.scheduleSmartNotifications(...)` call site
- Modify: `app/src/main/java/network/lynx/app/LynxApplication.java:436` — remove the `SmartNotificationScheduler.scheduleSmartNotifications(...)` call site

**Interfaces:**
- Consumes: nothing.
- Produces: nothing — pure deletion. Confirms the codebase compiles with these six classes' worth of surface area gone.

- [ ] **Step 1: Grep before deleting.** Run `grep -rn "SmartNotificationScheduler\|SmartNotificationService\|SmartNotificationWorker\|SmartNotificationReceiver" app/src/main/java` and `grep -rn "scheduleStreakRescue\|storeStreakExpiry\|getStreakExpiry\|rescheduleAfterBoot" app/src/main/java` — confirm every hit is one of the call sites listed above (no surprise caller this plan missed). Confirmed already: `AndroidManifest.xml` does **not** register any of these four classes as a `<receiver>`/`<service>` — no manifest edit needed.

- [ ] **Step 2: N/A** (deletion task, no test-first step).

- [ ] **Step 3: Delete the four files and the dead methods**; remove the three call sites.

- [ ] **Step 4: Verify.** `./gradlew compileDebugJavaWithJavac` — must succeed with zero references to the deleted symbols. Re-run the Step 1 greps — must return nothing.

- [ ] **Step 5: Commit.**

```bash
git add -A app/src/main/java/network/lynx/app/SmartNotification* app/src/main/java/network/lynx/app/SessionNotificationScheduler.java app/src/main/java/network/lynx/app/BootReceiver.java app/src/main/java/network/lynx/app/MainActivity.java app/src/main/java/network/lynx/app/LynxApplication.java
git commit -m "chore: delete dead SmartNotificationScheduler/Service/Worker/Receiver and unused SessionNotificationScheduler streak-rescue methods"
```

---

### Task 6: `SessionLifecycleTrigger` pure class

**Files:**
- Create: `app/src/main/java/network/lynx/app/SessionLifecycleTrigger.java`
- Test: `app/src/test/java/network/lynx/app/SessionLifecycleTriggerTest.java`

**Interfaces:**
- Consumes: nothing (pure — `long sessionStartAt, long sessionEndAt, boolean isSessionActive, long serverNow` as plain parameters, no Firebase/Context).
- Produces: `enum State { NONE, READY, ENDING_SOON, COMPLETE_UNCLAIMED }` and `static State compute(long sessionStartAt, long sessionEndAt, boolean isSessionActive, long serverNow)`. Task 7 calls this directly.

Semantics (pin these exact values — matches `InactivityFomoWorker`'s existing READY condition and `BackgroundNotificationWorker`'s already-fixed completion check, so this is a non-behavior-changing extraction plus the one new state):
- `COMPLETE_UNCLAIMED`: `isSessionActive && sessionEndAt > 0 && sessionEndAt <= serverNow`
- `ENDING_SOON`: `isSessionActive && sessionEndAt > serverNow && (sessionEndAt - serverNow) <= 60L*60L*1000L` (1 hour window, per spec)
- `READY`: `!isSessionActive && sessionEndAt > 0 && serverNow >= sessionEndAt` (mirrors `InactivityFomoWorker.java:78`'s existing condition exactly)
- `NONE`: none of the above (covers "no session has ever started", `sessionEndAt == 0`)

- [ ] **Step 1: Write the failing tests:**

```java
@Test public void compute_activeSessionEndingWithinHour_returnsEndingSoon() {
    long now = 1_000_000_000L;
    assertEquals(SessionLifecycleTrigger.State.ENDING_SOON,
        SessionLifecycleTrigger.compute(now - 23*3600_000L, now + 30*60_000L, true, now));
}
@Test public void compute_activeSessionEndedButStillFlaggedActive_returnsCompleteUnclaimed() {
    long now = 1_000_000_000L;
    assertEquals(SessionLifecycleTrigger.State.COMPLETE_UNCLAIMED,
        SessionLifecycleTrigger.compute(now - 25*3600_000L, now - 3600_000L, true, now));
}
@Test public void compute_noActiveSessionPastEnd_returnsReady() {
    long now = 1_000_000_000L;
    assertEquals(SessionLifecycleTrigger.State.READY,
        SessionLifecycleTrigger.compute(now - 25*3600_000L, now - 3600_000L, false, now));
}
@Test public void compute_activeSessionFarFromEnding_returnsNone() {
    long now = 1_000_000_000L;
    assertEquals(SessionLifecycleTrigger.State.NONE,
        SessionLifecycleTrigger.compute(now - 1*3600_000L, now + 23*3600_000L, true, now));
}
@Test public void compute_neverStartedASession_returnsNone() {
    assertEquals(SessionLifecycleTrigger.State.NONE,
        SessionLifecycleTrigger.compute(0L, 0L, false, 1_000_000_000L));
}
@Test public void compute_completedLongAgoAndAlreadySettled_returnsNone_notReady() {
    // isSessionActive=false AND sessionEndAt in the past is READY by the rule above -
    // this test exists to pin that READY is NOT time-limited (InactivityFomoWorker's
    // own 24h-cooldown bookkeeping is what prevents re-nudging forever, not this
    // pure function) - so a session ended 10 days ago with no new session started
    // is still READY, matching existing InactivityFomoWorker behavior exactly.
    long now = 1_000_000_000L;
    assertEquals(SessionLifecycleTrigger.State.READY,
        SessionLifecycleTrigger.compute(now - 11*24*3600_000L, now - 10*24*3600_000L, false, now));
}
```

- [ ] **Step 2: Run tests to verify they fail.** `./gradlew testDebugUnitTest --tests "*SessionLifecycleTriggerTest*"` — expect FAIL with "class not found".

- [ ] **Step 3: Implement `SessionLifecycleTrigger.compute(...)`** in `app/src/main/java/network/lynx/app/SessionLifecycleTrigger.java`, following the exact semantics pinned above. Check `COMPLETE_UNCLAIMED` before `ENDING_SOON` before `READY` (order matters: an active session past its end is unclaimed, not "ending soon").

- [ ] **Step 4: Run tests to verify they pass.** Same command — expect PASS.

- [ ] **Step 5: Commit.**

```bash
git add app/src/main/java/network/lynx/app/SessionLifecycleTrigger.java app/src/test/java/network/lynx/app/SessionLifecycleTriggerTest.java
git commit -m "feat: add pure SessionLifecycleTrigger for session-state-based notification decisions"
```

---

### Task 7: Wire `ENDING_SOON` into a real notification

**Files:**
- Modify: `app/src/main/java/network/lynx/app/NotificationHelper.java` (add new method, after `showSessionReadyNudge()`, ~line 1069)
- Modify: `app/src/main/java/network/lynx/app/InactivityFomoWorker.java` (add new check in `doWork()`)

**Interfaces:**
- Consumes: `SessionLifecycleTrigger.compute(...)` (Task 6); `NotificationOrchestrator.tryNotify(String)` (Task 1).
- Produces: `NotificationHelper.showSessionEndingSoon(long minutesRemaining)` — callable by anything that later wants this notification.

- [ ] **Step 1–2: Skip** (`NotificationHelper`'s existing `show*` methods have no unit tests in this codebase — they're thin Android-API wrappers; verification is manual, Step 4).

- [ ] **Step 3: Implement.**
  - `NotificationHelper.showSessionEndingSoon(long minutesRemaining)`: new notif id constant `NOTIF_SESSION_ENDING_SOON = 2024` (next unused value — existing constants top out at 2023, with `NOTIF_BONUS_MILESTONE` separately reusing 2022, a pre-existing collision out of scope here); channel `CHANNEL_SESSION`; title `"Your session is wrapping up"`; body `"Your Cloud Session ends in " + minutesRemaining + " min — come back soon to claim your LYX."`; same `canSend("session_ending_soon", ...)` + deep-link-to-home pattern as `showSessionReadyNudge()`.
  - `InactivityFomoWorker.doWork()`: after the existing two checks (around line 97), add a third:
    ```java
    SessionLifecycleTrigger.State state = SessionLifecycleTrigger.compute(
            user.sessionStartAt, user.sessionEndAt, user.isSessionActive, now);
    if (state == SessionLifecycleTrigger.State.ENDING_SOON) {
        long minutesLeft = (user.sessionEndAt - now) / 60000L;
        if (NotificationOrchestrator.getInstance(appCtx).tryNotify("session_ending_soon_" + user.uid)) {
            helper.showSessionEndingSoon(minutesLeft);
        }
    }
    ```
    (No separate per-type cooldown pref needed here — `tryNotify`'s own 24h id-expiry from Task 1 is sufficient, since a session only has one "ending soon" window per 24h session anyway.)

- [ ] **Step 4: Manual verification.** On a test account with an active session whose `sessionEndAt` is set to ~30 minutes from now (directly edit the RTDB field for the test), force-run `InactivityFomoWorker` (`adb shell cmd jobscheduler run -f <package> <job-id>` or trigger via WorkManager's test utilities) and confirm the ending-soon notification fires exactly once.

- [ ] **Step 5: Commit.**

```bash
git add app/src/main/java/network/lynx/app/NotificationHelper.java app/src/main/java/network/lynx/app/InactivityFomoWorker.java
git commit -m "feat: add session-ending-soon notification driven by SessionLifecycleTrigger"
```

---

### Task 8: Cloud Function quiet-hours fix + client UTC-offset write

**Files:**
- Modify: `app/src/main/java/network/lynx/app/UserRepository.java:531-536`
- Modify: `cloud-functions/index.js:37-50` (CONFIG), `:889-911` (the `snapshot.forEach` loop in `sendInactivityFomoNudge`)

**Interfaces:**
- Consumes: nothing new on the client. The Cloud Function reads the new `lastActiveUtcOffsetMinutes` field this task adds.
- Produces: `/users/{uid}/lastActiveUtcOffsetMinutes` (int, minutes — e.g. `-300` for UTC-5), written every time `lastActiveAt` is written.

- [ ] **Step 1–2: Skip** (Cloud Functions in this repo have no existing test harness — `cloud-functions/` has no test directory or framework configured. Verification is the manual check in Step 4, per this task's "what's left to the builder" note in the spec.)

- [ ] **Step 3: Implement.**
  - `UserRepository.setLastActiveAt(long timestampMs)`: add one line after the existing `userRef.child("lastActiveAt").setValue(timestampMs);` —
    ```java
    userRef.child("lastActiveUtcOffsetMinutes").setValue(
            java.util.TimeZone.getDefault().getOffset(timestampMs) / 60000);
    ```
  - `cloud-functions/index.js` CONFIG object: add `QUIET_HOURS_START_HOUR: 8, QUIET_HOURS_END_HOUR: 22,`.
  - Inside `sendInactivityFomoNudge`'s `snapshot.forEach((userSnap) => { ... })`, right after reading `lastActiveAt`/`lastNotifAt` (around line 892-893), read `const utcOffsetMinutes = userSnap.child("lastActiveUtcOffsetMinutes").val() || 0;`, compute `const localHour = new Date(now + utcOffsetMinutes * 60000).getUTCHours();`, and if `localHour < CONFIG.QUIET_HOURS_START_HOUR || localHour >= CONFIG.QUIET_HOURS_END_HOUR`, `return;` **before** the `updates[...lastInactivityNotifAt] = now` assignment — this is the deferral the spec's Review Focus item requires (must not mark as notified).

- [ ] **Step 4: Manual verification.** Deploy to a staging/test Firebase project (or a feature branch if the live project supports function-level previews) with a test user whose `lastActiveUtcOffsetMinutes` places them at 3am local and `lastActiveAt` > 24h old; run the function manually (`firebase functions:shell` → `sendInactivityFomoNudge()`) and confirm no push is sent and `lastInactivityNotifAt` is NOT updated; then simulate 8am local and confirm it fires.

- [ ] **Step 5: Commit.**

```bash
git add app/src/main/java/network/lynx/app/UserRepository.java cloud-functions/index.js
git commit -m "fix: sendInactivityFomoNudge now defers pushes during a user's local quiet hours instead of firing at 3am"
```

---

### Task 9: Pin `cloud-functions` as the canonical deploy source

**Files:**
- Create: `firebase.json`
- Create: `.firebaserc`
- Modify: `cloud-functions/index.js` — append the `cacheSeasonLeaderboard` export from `functions/index.js`
- Delete (or archive): `functions/` directory, once its one export is confirmed merged

**Interfaces:**
- Consumes: nothing.
- Produces: a single, unambiguous Cloud Functions deploy target.

- [ ] **Step 1: N/A** (infra/config task, no test-first step).

- [ ] **Step 2: N/A**

- [ ] **Step 3: Implement.**
  - `.firebaserc`:
    ```json
    { "projects": { "default": "elixir-mining-app" } }
    ```
  - `firebase.json`:
    ```json
    { "functions": [ { "source": "cloud-functions", "codebase": "default" } ] }
    ```
  - Append `functions/index.js`'s full `exports.cacheSeasonLeaderboard = ...` block (including its `TOP_N`/`SEASON_KEY` constants, renamed if they collide with anything already in `cloud-functions/index.js` — grep first) to the end of `cloud-functions/index.js`. Confirm `cloud-functions/package.json`'s dependencies cover whatever `functions/index.js` needed (both already declare `firebase-admin`/`firebase-functions` per Global Constraints recon — compare versions, bump `cloud-functions/package.json` to the higher of the two if they differ).
  - Delete the `functions/` directory once the merged export is confirmed present in `cloud-functions/index.js`.

- [ ] **Step 4: Verify.** `cd cloud-functions && npm install && node -e "require('./index.js')"` — must load without throwing (catches syntax errors from the merge). Then `firebase deploy --only functions` (from repo root, now that `firebase.json` points at `cloud-functions`) — confirm the deploy output lists both the existing notification functions AND `cacheSeasonLeaderboard`, and confirm no previously-existing function silently disappears from the Firebase console's Functions list after this deploy (compare before/after).

- [ ] **Step 5: Commit.**

```bash
git add firebase.json .firebaserc cloud-functions/index.js cloud-functions/package.json
git rm -r functions/
git commit -m "chore: pin cloud-functions as the single deployed functions source; merge leaderboard caching into it"
```

---

## Final Verification (whole plan)

- `./gradlew testDebugUnitTest` — all tests pass, including the new `NotificationOrchestratorTest` and `SessionLifecycleTriggerTest` cases.
- `./gradlew lintDebug` and `./gradlew assembleDebug` — clean, per this project's established verification habit.
- Device walkthrough: trigger streak-rescue, session-ready, session-ending-soon, mining-complete, and inactivity-lock-warning in sequence on one test account within a 24h window; confirm exactly 2 land and the rest are logged as suppressed by `NotificationOrchestrator`.
- `firebase deploy --only functions` succeeds against the now-unambiguous `cloud-functions` source; Firebase console Functions list matches expectations (all prior functions present, `cacheSeasonLeaderboard` added).
