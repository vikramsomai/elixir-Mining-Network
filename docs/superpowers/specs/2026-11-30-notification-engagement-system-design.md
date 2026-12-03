# Notification Engagement System — Design

## Intent & Why

Lynx Network 2.0 wants push notifications to actually drive retention the way
Duolingo/Candy Crush/mining-app competitors do: remind an engaged user before
their streak or session value is lost, and pull a lapsed user back with
specific, escalating FOMO ("you're missing X") rather than generic "come
back" spam. The request was to design this "like big companies" — which
means getting the *restraint* right as much as the triggers: the system has
to know when to shut up.

Before proposing anything new, I audited every notification-related file in
the Android client and both Cloud Functions projects. The finding changes the
shape of this doc: **most of the sophisticated engine the request is asking
for already exists**, split across six overlapping classes on the client and
a genuinely well-built scheduled-function engine on the server that may not
even be the one deployed. This design is mostly a *consolidation and
verification* project, not a greenfield build.

## Goals

- One mandatory gate every notification passes through — local or
  server-pushed — so the retention triggers can never collectively spam a
  user even though each trigger individually looks reasonable.
- A named, closed trigger catalog (not ad-hoc calls from fragments) for:
  streak-loss FOMO, Cloud-Session lifecycle (ready / ending soon / unclaimed),
  and a staged offline win-back ladder (Day 1 / 3 / 7+).
- Resolve which Cloud Functions project is actually live in production, since
  the FOMO ladder is useless if the function that triggers it was never
  deployed.
- Delete the dead/duplicate schedulers so the next engineer isn't debugging
  the wrong one.

## Non-Goals

- Not rebuilding `NotificationHelper`'s rendering layer (channels, builders,
  deep links) — it's correct and complete. This is about *gating* and
  *triggering*, not rendering.
- Not redesigning the in-app reward/FOMO mechanics (progressive jackpot,
  treasure chest) in `EngagementFeaturesManager` — that's economy design, a
  different system.
- Not standing up A/B testing or ML-based send-time optimization. That's a
  real "big company" technique, but it needs an experimentation platform
  this app doesn't have; flagged as a future idea, not in scope.

## Anti-Goals (would make this a failure even if it technically works)

- A user getting 3+ pushes in a day and uninstalling. The frequency cap is
  the feature, not a constraint on the feature.
- Any copy that drifts into the banned wording this app has already fixed
  elsewhere this session ("mine/mining" as a cash-value verb, "wallet",
  "cashout", "withdraw"). Every new string stays in "Cloud Session" / "LYX
  Balance" / loyalty-points language.
- Notifications that fire based on stale state (this session already fixed
  one real bug of exactly this shape — a legacy `mining/startTime` field
  that was never updated by the current session flow, firing "session over"
  while a real session was still running). The design must not reintroduce
  that class of bug by reading from a second source of truth.

## Constraints

- Android client: Java, min/target SDK already set; WorkManager is the
  established scheduling primitive for anything relative-delay (session
  countdowns); AlarmManager is legacy and used by the one class being
  deleted.
- Firebase RTDB is the data store; Cloud Functions (Node, `firebase-admin`)
  is the only server-side compute available — no separate backend.
- Existing user-facing controls (`NotificationPreferenceManager`'s 4
  toggles: session / squad / streak / news) must keep working and must keep
  being the honored opt-out for every new trigger category.
- POST_NOTIFICATIONS (Android 13+) is requested contextually (after first
  session start), never on cold launch — keep that behavior.
- Everything stays within the zero-payout/Play-policy wording rules already
  enforced elsewhere in this codebase.

## Current State (recon findings)

**Client — six overlapping classes doing variations of the same job:**

| Class | What it actually does today | Status |
|---|---|---|
| `NotificationHelper` | The one true renderer. ~20 `show*()` methods, each with its own per-type cooldown (`canSend(type, minIntervalMs)`) and a vestigial `MAX_DAILY_NOTIFICATIONS = 50` cap that's too loose to matter. Already has `showInactivityFomoNudge(hoursInactive)` with real 24h/48h/72h tiered copy and string resources, and `showSessionReadyNudge()`. | **Keep.** This is the correct rendering layer. |
| `NotificationOrchestrator` | A real global 2-per-24h cap + dedupe, added as a "Phase 2" fix for spam. Pure logic is unit-tested. | **Keep as the gate**, but it's currently only wired into the FCM path (`LynxFirebaseMessagingService`) — local/device-triggered notifications never pass through it. |
| `SmartReminderScheduler` | The actual live streak-expiry system: WorkManager-based, quiet hours (22:00–08:00 → defers to 08:30), its own 2/24h cap, auto-backoff after 3 ignored cycles → switches to a single Day-7 win-back reminder. Wired throughout `HomeFragment`/`MiningFragment`. | **Keep the logic, fold its gate into the shared one.** This is genuinely good design — it's the template for everything else, not a class to throw away. |
| `SmartNotificationScheduler` | AlarmManager-based, its own 1/day cap. Its only live trigger path is streak-expiry, gated by a stored `streak_expiry_at` value — but `storeStreakExpiry()` is **never called anywhere in the codebase**. It still runs on every boot/foreground (wired into `BootReceiver`, `MainActivity`, `LynxApplication`) and does nothing. | **Delete.** Confirmed dead weight. |
| `SessionNotificationScheduler` | `scheduleSessionEnd()`/`cancelSessionEnd()` are live and correct (fixed this session to fire off the real `sessionEndAt`). But it also has `scheduleStreakRescue()`/`storeStreakExpiry()` — **never called from anywhere.** A third, unused streak-rescue implementation. | **Keep session-end methods, delete the streak-rescue dead code.** |
| `SmartNotificationService`/`Worker`/`Receiver` | Receiver/worker plumbing behind `SmartNotificationScheduler`'s AlarmManager path. | **Delete along with it.** |

Net: of four independent "how many notifications can we send" implementations
(`NotificationOrchestrator`, `NotificationHelper.canSend`,
`SmartNotificationScheduler`, `SmartReminderScheduler`), only two are live,
and they don't talk to each other.

**Server — two Cloud Functions projects, no visible deploy wiring:**

- `cloud-functions/index.js` is a genuinely comprehensive engagement engine
  already written: hourly inactivity-FOMO nudges at the exact 24h/48h/72h
  tiers the client already has copy for, 48h inactivity-lock enforcement
  with a 36h warning, daily referral-inactive nudges, weekly-challenge and
  streak-milestone reminders, a turbo-hour broadcast — all with per-user
  dedupe keys and daily caps baked in.
- `functions/index.js` is unrelated (season leaderboard caching every 5 min)
  — no conflict, just a different concern living at the repo root instead
  of under `cloud-functions/`.
- There is **no `firebase.json` and no `.firebaserc`** anywhere in the repo,
  and no CI workflow that deploys either functions directory. I cannot tell
  from the repo which of these — if either — is actually running in the
  live Firebase project right now.

**Confirmed:** `cloud-functions/index.js` is the live, deployed engine in
production. That removes the biggest risk in this doc — the FOMO ladder,
inactivity lock, and streak/referral reminders are genuinely running today.
Scope narrows to: (a) add `firebase.json`/`.firebaserc` so this is never
ambiguous again, (b) the timezone/quiet-hours gap below (a real live bug,
not a hypothetical), and (c) the client-side consolidation.

**Second server-side gap found on closer read of `sendInactivityFomoNudge`:**
it's a plain hourly UTC cron with no per-user timezone awareness at all — a
user inactive exactly 24h gets pushed whenever that falls, including their
3am. There's no quiet-hours deferral server-side (only the device-side
`SmartReminderScheduler` path has that). Folded into "What's Left to the
Builder" below as a concrete fix rather than a question, since the fix is
unambiguous: capture the device's UTC offset (or last-known local hour) on
`lastActiveAt` writes, and have the cron skip/defer a user whose local time
falls outside 08:00–22:00, picking them up on the next hourly run instead.

## Approaches Considered

1. **Full rewrite** of all client notification classes into one new engine.
   Rejected — throws away `SmartReminderScheduler`'s already-correct quiet
   hours/backoff logic and `NotificationOrchestrator`'s already-tested cap
   math for no benefit, and risks regressing the working session-complete
   and referral paths fixed earlier this session.
2. **Pure additive** — bolt a new FOMO class on top, touch nothing else.
   Rejected — leaves the real gap (local notifications bypassing the global
   cap) unfixed, and adds a *fifth* overlapping scheduler on top of four.
3. **Selective consolidation** (chosen) — keep `NotificationHelper` as the
   renderer, make `NotificationOrchestrator` the mandatory gate for every
   send path, fold `SmartReminderScheduler`'s proven quiet-hours/backoff
   logic into that gate, delete the two confirmed-dead schedulers, and
   resolve the Cloud Functions deploy ambiguity before writing a single line
   of new trigger logic — because a new trigger is worthless if the function
   calling it isn't live.

## The Design

### 1. One gate: `NotificationOrchestrator` becomes mandatory

Every call into `NotificationHelper.show*()` — not just the FCM path — asks
the orchestrator first. Concretely: `NotificationHelper.safeSend()` (the one
existing choke point all 20 builders already funnel through) gains a call to
`NotificationOrchestrator.getInstance(context).tryNotify(dedupeId)` before
`notifManager.notify(...)`. This is a single, low-risk edit point — every
existing `show*()` method keeps its own per-type cooldown as a *first-pass*
filter (cheap, avoids waking the orchestrator for things like the 30-second
mining-started debounce), and the orchestrator becomes the *last-pass*,
cross-type ceiling.

Fold in `SmartReminderScheduler`'s quiet-hours math
(`adjustForQuietHours`) and auto-backoff
(`shouldTriggerWinBackOnly`/ignored-cycle counter) as pure static methods the
orchestrator exposes — they're already pure and already proven; this just
stops them being private to the streak use case so the session-lifecycle and
win-back triggers can reuse the exact same restraint logic instead of
reinventing it.

### 2. One trigger catalog, pure and testable

Define a small, named set of triggers, each a pure function of state
(uid, serverNow, user fields) — no Firebase/Context dependency, matching the
`SessionEarningsCalculator` pattern already established in this codebase —
so each is unit-testable without a device:

- `StreakLossTrigger` — thin wrapper around what `SmartReminderScheduler`
  already does correctly. No behavior change, just routed through the
  shared gate.
- `SessionLifecycleTrigger` — three states computed from the same
  `sessionStartAt`/`sessionEndAt`/`isSessionActive` fields this session's
  earlier fixes made canonical: *ready* (no active session, idle > N hours),
  *ending soon* (active, `sessionEndAt` within 1h), *complete-unclaimed*
  (reuses the exact guard this session already added to
  `BackgroundNotificationWorker` — cross-checked against canonical session
  state, not the legacy `mining/` node — so it can't repeat that bug).
- `OfflineWinbackTrigger` — Day 1 (soft nudge), Day 3 (FOMO: specific LYX/
  squad activity missed), Day 7+ (reduced frequency, bigger-picture: network
  growth, halving progress as social proof). Renders through the *already
  existing* `showInactivityFomoNudge(hoursInactive)` tiers — no new copy to
  write, just confirm the trigger that calls it is actually running.

### 3. Resolve the server-side ambiguity first

Before any new client code: confirm with Firebase console / deploy history
which Cloud Functions source is live. If it's `cloud-functions/index.js`,
promote it to the canonical one (add `firebase.json` pointing at it, delete
or archive `functions/`'s overlapping concerns — note its leaderboard
function is unrelated and should be merged in, not lost). If neither is
live, deploy `cloud-functions/index.js` as-is first — it already implements
the 24h/48h/72h FOMO ladder, the 48h lock with 36h warning, and weekly
reminders matching every tier the client already renders.

### 4. Delete the dead weight

`SmartNotificationScheduler`, `SmartNotificationService`,
`SmartNotificationWorker`, `SmartNotificationReceiver`, and
`SessionNotificationScheduler.scheduleStreakRescue()`/`storeStreakExpiry()`
— all confirmed to have zero live callers for their actual trigger logic.
Remove their `BootReceiver`/`MainActivity`/`LynxApplication` call sites too.

## What's Left to the Builder

1. `cloud-functions/index.js` is confirmed live — add `firebase.json`
   pointing at it (`"source": "cloud-functions"`) plus `.firebaserc`, so a
   future `firebase deploy` can never accidentally target `functions/`
   (leaderboard-only) instead or deploy nothing. Fold `functions/index.js`'s
   `cacheSeasonLeaderboard` into the same deployed source so there's one
   functions project going forward, not two.
2. Add the `tryNotify()` call into `NotificationHelper.safeSend()`; extend
   `NotificationOrchestratorTest` for the new call site.
3. Move `adjustForQuietHours`/backoff logic from `SmartReminderScheduler`
   into `NotificationOrchestrator` as shared static methods; update
   `SmartReminderScheduler` to call the shared versions (no behavior change,
   just de-duplication) — or keep them in place and have the orchestrator
   call into `SmartReminderScheduler`'s statics, whichever reads cleaner;
   builder's call.
4. Write the three trigger classes + unit tests (pure, Firebase-free,
   following `SessionEarningsCalculatorTest`'s shape).
5. Wire `SessionLifecycleTrigger`'s three states into WorkManager one-shots
   scheduled off the real `sessionEndAt` (reuse the relative-delay pattern
   `SessionNotificationScheduler.scheduleSessionEnd` already uses correctly).
6. Delete the five dead/duplicate classes and their call sites; run a full
   grep for each class name first to confirm zero remaining references.
7. Add timezone awareness to `sendInactivityFomoNudge`: write the device's
   UTC offset alongside `lastActiveAt` (client-side, one field), and have
   the cron compute the user's local hour and defer (not skip — just don't
   mark `lastInactivityNotifAt` yet) anyone outside 08:00–22:00 local, so
   they're picked up on a later hourly run instead of getting pushed at 3am.
8. Manual device verification: trigger each of the three lifecycle states
   and the Day-1 win-back path on a test account; confirm quiet hours defers
   correctly; confirm the global cap actually suppresses a forced second
   notification within the same 24h window.

## Verification

- `./gradlew testDebugUnitTest` — new trigger-class tests +
  `NotificationOrchestratorTest` extension, all passing.
- `./gradlew lintDebug` / `./gradlew assembleDebug` — clean, per this
  session's established pattern.
- Device check: force each trigger, confirm exactly one notification lands,
  confirm a second forced trigger within the cap window is suppressed and
  logged as such.
- Cloud Functions: `firebase deploy --only functions` against the confirmed
  canonical source, then watch logs for `sendInactivityFomoNudge` actually
  firing on a test account aged past 24h inactivity.
