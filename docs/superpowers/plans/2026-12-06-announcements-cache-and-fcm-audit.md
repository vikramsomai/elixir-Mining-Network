# Announcements Cache, Duplicate Cleanup & FCM Audit Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Eliminate stale offline RTDB cache reads in `AnnouncementsActivity`, `SquadLeaderboardActivity`, `AnnouncementStore`, and `HomeFragment` so live Campaign 13 data always appears immediately, and clean up duplicate visibility/eligibility checks.

**Architecture:** `LynxApplication` enables RTDB disk persistence (`setPersistenceEnabled(true)`), which causes `addListenerForSingleValueEvent(...)` to return stale cached snapshots (`null` / old data) when offline cache exists. Switching those bounded one-shot queries to Firebase `.get()` (the same pattern already used in `MonthlySquadStandingsManager`) fetches fresh server data first with automatic offline fallback.

**Tech Stack:** Android (Java, Firebase RTDB SDK `.get()`, FCM), Gradle (`./gradlew assembleDebug`).

## Global Constraints

- Keep `NewsFeedActivity` and `AnnouncementsActivity` cleanly separated without duplicate screens or duplicate listeners.
- Ensure Campaign 13 highlights `@thai` cleanly and keeps News & Announcements populated.
- Verify with `./gradlew assembleDebug`.

---

### Task 1: Server-First `.get()` for Announcements, Squad Leaderboard & Badges

- [ ] **Step 1:** Update `AnnouncementsActivity.java` (`feedQuery`, `weeklyQuery`, `monthlyQuery`) to use `.get()` with `isFinishing() || isDestroyed()` guards, and remove the duplicate `list.setVisibility(...)` line in `showState()`.
- [ ] **Step 2:** Update `SquadLeaderboardActivity.java` (`load`, `loadMonthlyStandingsFallback`, `loadLivePublicFallback`) to use `.get()` with `isFinishing() || isDestroyed() || currentTab != tab` guards.
- [ ] **Step 3:** Update `AnnouncementStore.countUnread(...)` (`/announcements/feed` query) and `HomeFragment.attachSquadWinnersNewBadge()` to use `.get()` so `NEW` badges reflect newly published items immediately.
- [ ] **Step 4:** Update `MonthlySquadStandingsManager.java` to filter excluded accounts (`AnnouncementStore.isExcludedFromRewardWinners`) and zero-contribution entries (`lyxContribution <= 0`).

### Task 2: Build Verification

- [ ] **Step 1:** Run `./gradlew assembleDebug` and confirm `BUILD SUCCESSFUL`.
