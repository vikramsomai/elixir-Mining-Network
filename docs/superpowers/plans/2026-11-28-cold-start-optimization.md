# Cold Start & Launch Time Optimization Plan (Lynx Network 2.0)

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

---

## 1. Goal & Requirements
Optimize cold start and initial activity launch time in Lynx Network 2.0 (Native Android — Java + XML + Firebase RTDB + AdMob) so 99th-percentile startup stays well below 5,000 ms and first frames render smoothly on mid/low-RAM devices.

### Inspected & Target Files:
1. `app/src/main/java/network/lynx/app/SplashActivity.java` (Fast splash handoff, reduce artificial delay, one-shot navigation guard)
2. `app/src/main/res/layout/activity_splash.xml` (Ensure shallow hierarchy, hardware-accelerated vectors)
3. `app/src/main/java/network/lynx/app/MainActivity.java` (Immediate view setup & first-frame loading; defer non-critical initialization via `decorView.post` / background executor)
4. `app/src/main/java/network/lynx/app/HomeFragment.java` (Split `onResume` heavy tasks so core balance and session card render first, deferring non-essential config/dialog checks)
5. `app/src/test/java/network/lynx/app/LynxSystemAuditTest.java` (Verification tests)

---

## 2. Proposed Architecture & Task Breakdown

### Task 1: Fast Splash Handoff & Double-Launch Hardening (`SplashActivity.java`)
- **Problem:** `SplashActivity` currently imposes a hardcoded `SPLASH_TIMEOUT_MS = 2500` ms (2.5 seconds) artificial wait before fallback routing.
- **Solution:**
  - Reduce `SPLASH_TIMEOUT_MS` to `750` ms for fast handoff.
  - Check if returning user already has consent or valid auth session: if consent is already resolved, route immediately without unnecessary delay.
  - Maintain atomic navigation guard (`AtomicBoolean navigated`) and check `!isFinishing() && !isDestroyed()` before launching `MainActivity` or `LoginActivity`.
  - Ensure `overridePendingTransition(0, 0)` or clean fade so there is zero transition freeze.

### Task 2: First-Frame Prioritization in `MainActivity.java`
- **Problem:** `MainActivity.onCreate()` executes multiple subsystem managers (`InactivityLockManager`, `SmartNotificationService`, `checkForNotifications`, `attachRealtimeNotificationListener`) before calling `setupViews()`, `setupNavigation()`, and loading `HomeFragment`.
- **Solution:**
  - Move `setupViews()`, `setupNavigation()`, and default `HomeFragment` loading immediately after `setContentView()`.
  - Defer background registrations, device integrity checks, and notification listeners to run after the first layout pass using `getWindow().getDecorView().post(...)` or background executor.
  - Verify all `SharedPreferences` writes use `.apply()` (never synchronous `.commit()`).

### Task 3: Split Heavy `HomeFragment` Setup
- **Problem:** `HomeFragment.onResume()` calls 18 methods sequentially on the main thread (including multiple SharedPreferences reads, checklist reconciliation, dialog checks, and banner configurations).
- **Solution:**
  - Priority Tier 1 (Immediate): `populateBalanceUI()`, `populateProfileHeader()`, `startSessionTimer()`, `updateBoostButtonUI()`.
  - Priority Tier 2 (Deferred post-draw via `view.post()`): `loadNetworkConfig()`, `checkRewardsToNetworkNotice()`, `loadStarterChecklist()`, `checkEmailVerificationOnResume()`, `showDay1OnboardingIfNeeded()`.
  - Eliminates main-thread contention during the initial fragment transaction.

### Task 4: Verification & Build
- Run `./gradlew assembleDebug`, `./gradlew testDebugUnitTest`, and `./gradlew bundleRelease`.
- Verify zero compilation or test regressions.

---

## 3. Step-by-Step Execution Plan

- [ ] **Task 1: Optimize `SplashActivity.java` for fast handoff**
  - [ ] Reduce `SPLASH_TIMEOUT_MS` from 2500ms to 750ms.
  - [ ] Ensure instant routing when user is already authenticated and consent is active.
  - [ ] Add strict lifecycle and double-launch protection (`isFinishing()`, `isDestroyed()`, `navigated` flag).

- [ ] **Task 2: Optimize `MainActivity.java` initialization sequence**
  - [ ] Place `setupViews()`, `setupNavigation()`, and initial `HomeFragment` load immediately after `setContentView`.
  - [ ] Wrap non-critical managers (`InactivityLockManager`, `SmartNotificationService`, FCM token checks, and realtime notification listeners) inside `getWindow().getDecorView().post(...)`.

- [ ] **Task 3: Staged rendering in `HomeFragment.java`**
  - [ ] Keep primary balance and session timer rendering immediate.
  - [ ] Defer secondary checks (network configs, onboarding dialogs, checklist reconciliation) using `view.post(...)`.

- [ ] **Task 4: Build & Test Verification**
  - [ ] Run `./gradlew testDebugUnitTest`.
  - [ ] Run `./gradlew assembleDebug`.
  - [ ] Run `./gradlew bundleRelease`.
