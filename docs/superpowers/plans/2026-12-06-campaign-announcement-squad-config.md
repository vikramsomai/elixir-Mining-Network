# Campaign Announcement & Squad Display Configuration Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Make Lynx Network 2.0 announcements and squad standings cleanly configurable per campaign round while excluding family/admin/test accounts from public winner slots and keeping live vs. debug content strictly separated.

**Architecture:** Centralize reward-winner exclusion and live-vs-debug filtering in `AnnouncementStore` and `AnnouncementItem`, apply those filters in `AnnouncementsActivity` and `SquadLeaderboardActivity` (both admin-published `/leaderboard/*` entries and `/publicProfiles` fallback) with clear #1 winner and runner-up presentation, and add a reusable `scripts/campaign_config.json` + `scripts/publish_campaign_round.js` script to publish Campaign 13 (`/announcements/banner`, `/announcements/feed`, `/leaderboard/weekly`) without touching user balances or referral records.

**Tech Stack:** Android (Java, Firebase Realtime Database SDK), Node.js (`firebase-admin`), Gradle (`./gradlew assembleDebug`).

## Global Constraints

- Do not modify user balances, referral counts, or `verifiedActive` / `flaggedExcluded` records in RTDB.
- Keep external reward/payout wording out of in-app APK UI.
- Exclude family/admin/test accounts (`vikramsomai`, `vishal somai`, `mamta`, and related test/family UIDs or flagged accounts) from live public reward winner slots.
- Separate live published RTDB items from debug/local test mode (`BuildConfig.DEBUG` only).
- Verify final Android build with `./gradlew assembleDebug`.

## File Structure

- `app/src/main/java/network/lynx/app/AnnouncementStore.java`: Centralize `isExcludedFromRewardWinners(uid, username, snap)` and `isLivePublishedSnapshot(snap, isDebugBuild)` helpers.
- `app/src/main/java/network/lynx/app/AnnouncementItem.java`: Filter out disabled (`enabled == false`) or debug-only/draft (`debugOnly == true` or `status == "draft"`/`"test"`) items in non-debug builds.
- `app/src/main/java/network/lynx/app/AnnouncementsActivity.java`: Filter disabled/debug `/leaderboard/{weekly|monthly}` periods, exclude family/admin/test accounts when extracting `#1` leader and `#2` runner-up names, and present both clearly in reward summary cards.
- `app/src/main/java/network/lynx/app/SquadLeaderboardActivity.java`: Filter disabled/debug periods and excluded accounts in both `parseEntries(...)` and `loadLivePublicFallback(...)`, re-ranking clean candidates consecutively (`1, 2, 3...`).
- `scripts/campaign_config.json`: Editable per-round configuration for Campaign 13 (`banner`, `feed`, `weekly` standings with `#1 thai` and `#2 jagadeesh586`).
- `scripts/publish_campaign_round.js`: Safe publisher script with `--dry-run`, exclusion validation, payout-wording check, and targeted writes ONLY to `/announcements/banner`, `/announcements/feed`, and `/leaderboard/weekly`.

---

### Task 1: Centralize Exclusion & Live/Debug Filtering Helpers

- [ ] **Step 1:** Add `isExcludedFromRewardWinners(String uid, String username, DataSnapshot snap)` and `isLivePublishedSnapshot(DataSnapshot snap, boolean isDebugBuild)` to `app/src/main/java/network/lynx/app/AnnouncementStore.java`.
  - Excluded UIDs: `wMVhHZsnrpbYBDeZxqploAe7lM52`, `SuxtiDUhYOhKXgNh4a7a2z08xE22`, `qC73luDvxBOeRMrdBk0W3KamLZD3`, `Mj3LhzIFd0coszO9Zf8E8NQhGXu1`, `QRg3InURHJYhOFqcwmchtauidXS2`, `zqFC6LUQaFNfnn62zH1ky59zQcG2`, `dhu9DxCTTYOm9drkgS0uKRXCkI93`, `kG1MjTlP59eue0KW74RuIUHiJzw1`, `FkrSST6X01MYf6h7jwPULR1a7ex2`, `KYFKOnewVXPCLy5AIdbW20tVV4Q2`, `o30ThzaDDyXNq7Pm1qylU84YFbh1`.
  - Excluded normalized handles (lowercase, spaces/underscores removed): `vikramsomai`, `vishalsomai`, `mamta`, `gurungsomai`, `suzenagurung`.
  - Also exclude snapshots with `excludeFromRewards == true`, `isTestAccount == true`, `flaggedExcluded == true`, `multiAccountFlag == true`, or `isBanned == true`.
- [ ] **Step 2:** Update `AnnouncementItem.from(DataSnapshot s)` in `app/src/main/java/network/lynx/app/AnnouncementItem.java` to return `null` when `!AnnouncementStore.isLivePublishedSnapshot(s, BuildConfig.DEBUG)`.

### Task 2: Update `AnnouncementsActivity` & `SquadLeaderboardActivity`

- [ ] **Step 1:** In `AnnouncementsActivity.java`:
  - Skip any `/leaderboard/{weekly|monthly}` period where `!AnnouncementStore.isLivePublishedSnapshot(p, BuildConfig.DEBUG)`.
  - In `addRewardPeriods`, filter entries via `AnnouncementStore.isExcludedFromRewardWinners(...)` to determine eligible entry count, `#1` winner, and `#2` runner-up, displaying `"Top verified squad leader: <winner> • Runner-up: <runnerUp> (<count> ranked entries). Official off-app event details and winner notices are posted on X (@lynxnetwork_) and Telegram."` when both are present.
- [ ] **Step 2:** In `SquadLeaderboardActivity.java`:
  - Skip any `/leaderboard/{weekly|monthly}` period where `!AnnouncementStore.isLivePublishedSnapshot(p, BuildConfig.DEBUG)`.
  - In `parseEntries(...)`, skip entries matching `AnnouncementStore.isExcludedFromRewardWinners(uidOrKey, uname, e)` and re-rank remaining entries sequentially (`1, 2, ...`).
  - In `loadLivePublicFallback(...)`, skip profiles matching `AnnouncementStore.isExcludedFromRewardWinners(u.getKey(), uname, u)`.
  - Ensure `HomeFragment.java` banner listener (`attachAnnouncementBanner`) also skips `debugOnly == true` banner payloads in release builds (`!BuildConfig.DEBUG`).

### Task 3: Add Campaign Config + Publisher Script & Publish Campaign 13

- [ ] **Step 1:** Create `scripts/campaign_config.json` with Campaign 13 metadata:
  - `/announcements/banner`: `enabled: true`, `tag: "Campaign 13"`, `title: "Campaign 13 Squad Standings Live"`, `subtitle: "#1 @thai (2 verified) • Runner-up @jagadeesh586 (1 verified)"`, `debugOnly: false`.
  - `/announcements/feed/campaign_13`: `tag: "Campaign 13"`, `title: "Campaign 13 Verified Squad Results"`, `body: "Verified active referral standings are now live. #1 @thai (2 verified active referrals) leads Campaign 13, followed by runner-up @jagadeesh586 (1 verified active referral). Official community updates are posted on X (@lynxnetwork_) and Telegram."`, `pinned: true`, `ctaLabel: "Open Official X"`, `ctaUrl: "https://x.com/lynxnetwork_"`.
  - `/leaderboard/weekly/campaign_13`: `periodLabel: "Campaign 13 • Verified Standings"`, `entries` containing `#1 thai` (`FDlAKhTZ9zcEylnw2ngTKVN0Z0H2`, `activeReferrals: 2`, `seasonPoints: 153`) and `#2 jagadeesh586` (`QG6PqxW0FTTbLqN7ZiC1fqs7wUE2`, `activeReferrals: 1`, `seasonPoints: 109`).
- [ ] **Step 2:** Create `scripts/publish_campaign_round.js` supporting `--dry-run`, validating against excluded accounts and prohibited payout/cash keywords, and updating only `/announcements/banner`, `/announcements/feed/{campaignId}`, and `/leaderboard/weekly/{campaignId}`.
- [ ] **Step 3:** Run `node scripts/publish_campaign_round.js --dry-run` then `node scripts/publish_campaign_round.js` to publish Campaign 13 cleanly.

### Task 4: Verification

- [ ] **Step 1:** Run `./gradlew assembleDebug` and confirm `BUILD SUCCESSFUL`.
- [ ] **Step 2:** Perform a read-only check of `/announcements/banner`, `/announcements/feed/campaign_13`, and `/leaderboard/weekly/campaign_13` in RTDB to confirm the published state.
