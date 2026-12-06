# Implementation Plan: Account & Security Username Edit Limit & Home Node Deduplication

## Goal
1. Route username editing from `HomeFragment` and `ProfileFragment` to `AccountSecurityActivity` (Account & Security), enforcing a one-time manual username change limit (+1 additional change if `autoAssignedUsername` is `true`, clearing `autoAssignedUsername` to `false` once used) tracked via `usernameEditCount` and `autoAssignedUsername` on RTDB.
2. Audit and fix duplicate Firebase listeners, missing teardown cleanup, re-appearing dismissed referral-join highlights, and overlapping/duplicate Home node entries across `HomeFragment`, `LiveFeedController`, `ReferralJoinHighlightBinder`, `ReferralJoinFilter`, and `UserRepository`.

---

## Step 1: Username Edit via Account & Security + One-Time Limit (+1 After Auto-Set)
- **`UserRepository.java`**:
  - Add `public int usernameEditCount = 0;` and `public boolean autoAssignedUsername = false;` to `UserProfile`, plus helpers `canEditUsername()` and `getRemainingUsernameEdits()`.
  - Parse `usernameEditCount` and `autoAssignedUsername` safely inside `attachUserListener(uid)`.
  - When falling back to `generateFallbackUsername(...)` for missing names, persist `autoAssignedUsername = true`.
- **`LoginActivity.java` & `SignupActivity.java`**:
  - Stamp `usernameEditCount = 0` and `autoAssignedUsername = true` when the system assigns a handle automatically (`LoginActivity` social sign-in / fallback; `SignupActivity` empty username fallback).
- **`AccountSecurityActivity.java`, `ProfileEditActivity.java`, `activity_profile_edit.xml`, `AndroidManifest.xml`**:
  - Promote `AccountSecurityActivity` to own the Account & Security screen (`activity_profile_edit.xml`) and register it in `AndroidManifest.xml` (keeping `ProfileEditActivity extends AccountSecurityActivity` for backwards compatibility).
  - Track `usernameEditCount` and `autoAssignedUsername` from `/users/{uid}`, show clear edit-status UI (`@id/usernameEditStatusText`), lock further edits cleanly once `usernameEditCount >= 1 && !autoAssignedUsername` ("One-time username change used"), and consume `autoAssignedUsername = false` first if system-assigned before consuming the 1 regular edit (`usernameEditCount`).
  - Handle optional `EXTRA_EDIT_USERNAME` when opened directly from edit-username icons.
- **`HomeFragment.java` & `ProfileFragment.java`**:
  - Route `homeEditProfileIcon` / `starterStep1` (username edit) and `profileName`, `profileUsername`, `profileEditIcon`, `profileAccountSecurityCard` to `AccountSecurityActivity`.

## Step 2: Prevent Duplicate / Re-Appearing Nodes on Home
- **`UserRepository.java`, `ReferralJoinFilter.java`, `ReferralJoinHighlightBinder.java`**:
  - Deduplicate `recentReferralJoins` by unique `inviteeUid`/`pushId`.
  - Cache dismissed `pushId`/`inviteeUid` locally in SharedPreferences when `markReferralJoinSeen` is called so dismissed referral highlights cannot re-appear before RTDB catch-up or across restarts.
- **`LiveFeedController.java`**:
  - Deduplicate `/feed` entries by unique snapshot key (`c.getKey()`) and signature (`type|name|at`), skip redundant UI re-builds when rendered payload hasn't changed, and null `query = null` cleanly inside `stop()`.
- **`HomeFragment.java`**:
  - Store `homeLeaderboardQuery`/`homeLeaderboardListener` and `homeNewsRef`/`homeNewsListener`, guard `isAdded() && getView() != null`, deduplicate `loadHomeLeaderboard` rows by UID (`Set<String> seenUids`), reset `homeNewsLoaded = false`, and detach all listeners cleanly in `onDestroyView()`.

## Step 3: Verification
- Run `.\gradlew assembleDebug` and verify zero compilation/resource errors.
