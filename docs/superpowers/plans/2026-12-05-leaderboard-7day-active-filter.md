# Implementation Plan: 7-Day Active Filter for Leaderboards & `/publicProfiles/{uid}/lastActive` Sync

## Goal
Exclude users inactive for more than 7 days (`7 * 24 * 60 * 60 * 1000L`) from active Season 2 and Badges rankings while keeping All-Time and Season 1 historical standings intact and maintaining a full Top 20 list.

## Step 1: Sync `lastActive` Timestamp on `/publicProfiles/{uid}`
- **`database.rules.json`**:
  - Under `"publicProfiles"`, add `"$uid": { "lastActive": { ".write": "auth != null && auth.uid == $uid", ".validate": "newData.isNumber()" } }` so users can stamp only their own `lastActive` epoch timestamp safely while keeping balances/referrals read-only.
- **`cloud-functions/economy.js`**:
  - In `syncPublicProfile(uid, user)`, include `lastActive: Math.max(num(u.lastActiveAt), num(u.lastActive), num(u.sessionStartAt), num(u.lastStreakClaimAt))` so every Cloud Function action updates `/publicProfiles/{uid}/lastActive` server-side as well.
- **`UserRepository.java`, `DailyStreakManager.java`, `EconomyApi.java`**:
  - Update `UserRepository.setLastActiveAt(long timestampMs)` to mirror `timestampMs` to both `/users/{uid}/lastActiveAt` and `/publicProfiles/{uid}/lastActive` (ignoring write failures gracefully if legacy rules exist).
  - Stamp `setLastActiveAt(now)` on `startNewCloudSession` success, `DailyStreakManager.claim` (`CLAIMED`), and `EconomyApi.call` successes (flips, spins, boosts, etc.).

## Step 2: 7-Day Active Filtering + Top 60 Buffer in Leaderboards
- **`LeaderBoardActivity.java`**:
  - Define `SEVEN_DAYS_MS = 7L * 24 * 60 * 60 * 1000L` and null-safe `isActiveLast7Days(DataSnapshot, String currentUid, long nowMs)` (handling missing `lastActive` without `NullPointerException`, and allowing an active local session for `currentUid` during migration while triggering `setLastActiveAt`).
  - Update `TAB_BADGES` (`orderByChild("totalcoins").limitToLast(60)`) and `TAB_SEASON_2` (`orderByChild("seasonCoins").limitToLast(60)`) to filter out users whose `lastActive` is missing or older than 7 days, sort descending, and trim to Top 20.
  - Set tab subtitle to `"Active miners (last 7 days) • Top 20"` for `TAB_BADGES` and `TAB_SEASON_2`.
  - Keep `TAB_GLOBAL` (All-Time) and `TAB_SEASON_1` historical rankings unchanged.
  - Bump cache version key (`_v8`) and verify `onDestroy()` detaches `currentListener`.
- **`SeasonLeaderboardActivity.java` & `activity_season_leaderboard.xml`**:
  - Increase primary (`seasonLyx`) and fallback (`seasonCoins`) queries to `.limitToLast(60)`.
  - Filter via `LeaderBoardActivity.isActiveLast7Days(...)`, sort descending, and trim to Top 20.
  - Update subtitle in `activity_season_leaderboard.xml` to `"Active miners (last 7 days) • Top 20"` and badge pill to `"Top 20"`.
  - Keep lifecycle checks (`isFinishing() || isDestroyed()`) and `detachQueryListener()` in `onDestroy()`.

## Step 3: Verification
- Run `.\gradlew assembleDebug` and verify `BUILD SUCCESSFUL` with zero errors.
