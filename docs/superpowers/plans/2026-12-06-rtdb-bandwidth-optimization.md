# Implementation Plan: Firebase RTDB Bandwidth & Read/Write Optimization

## Root Causes Found (39.1 GB / 7 Days)
1. **Unthrottled `lastActiveAt` Writes Triggering Full `/users/{uid}` Re-Downloads**:
   - `HomeFragment.onResume()` and `EconomyApi.call()` call `UserRepository.setLastActiveAt(...)` on every resume and API call, writing `/users/{uid}/lastActiveAt` and `/publicProfiles/{uid}/lastActive`.
   - Each write to `/users/{uid}/lastActiveAt` causes every continuous `ValueEventListener` on `/users/{uid}` to re-download the entire `/users/{uid}` tree (including `ledger`, `commissions`, `notifications`, `referrals`).
2. **Duplicate Full `/users/{uid}` `ValueEventListener` in `WalletManager.java`**:
   - `WalletManager` attaches a second continuous `ValueEventListener` on `/users/{uid}` alongside `UserRepository`, doubling every user-tree download.
3. **Unbounded Queries & Uncached Home / Leaderboard / News Reads**:
   - `NotificationActivity` reads all of `/users/{uid}/notifications` without `.limitToLast(...)`.
   - `HomeFragment` attaches two continuous `addValueEventListener`s for `squadWeeklyMetaQuery` / `squadMonthlyMetaQuery` and re-fetches `/publicProfiles` (Top 20) + `/config/news` + `AnnouncementStore.countUnread(...)` with no TTL cache.
   - `NetworkFragment.loadTopPioneers` re-fetches `/publicProfiles` (Top 20) with no TTL cache; `LeaderBoardActivity` uses only a 3-minute cache; `NewsFeedActivity` holds a live `addValueEventListener` on `/config/news`.

## Optimization Steps
- **Step 1: Throttle `setLastActiveAt` & Eliminate Duplicate `WalletManager` Listener**
  - `UserRepository.java`: Throttle `setLastActiveAt` RTDB writes to once per 10 minutes (with `force` override on explicit session start / streak claim).
  - `WalletManager.java`: Subscribe to `UserRepository.addUserDataListener(...)` instead of a second `/users/{uid}` `ValueEventListener`, keeping `refreshBalance()` targeting `/users/{uid}/totalcoins` cleanly.
- **Step 2: Bound Queries, Convert Unnecessary Live Listeners to Single-Value Reads & Add TTL Caches**
  - `NotificationActivity.java`: Add `.limitToLast(50)` on `notificationsRef`.
  - `NewsFeedActivity.java`: Switch `/config/news` to `.limitToLast(30)` + `addListenerForSingleValueEvent`.
  - `AnnouncementStore.java`: Add a 2-minute TTL cache on `countUnread` (invalidated by `markAllSeen`).
  - `HomeFragment.java`: Convert `attachSquadWinnersNewBadge()` from 2 live `ValueEventListener`s to cached single-value reads (10-min TTL), add 10-min TTL cache to `loadHomeLeaderboard`, and 30-min TTL cache to `loadHomeNetworkNews`.
  - `NetworkFragment.java`: Add 10-min TTL cache to `loadTopPioneers()`.
  - `LeaderBoardActivity.java`: Extend `CACHE_VALIDITY_MS` from 3 minutes to 10 minutes.
- **Step 3: Verification**
  - Run `.\gradlew assembleDebug` and verify `BUILD SUCCESSFUL` with zero errors.
