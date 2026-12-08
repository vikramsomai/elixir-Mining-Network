# Campaign 13 Rollout & FCM Push Setup Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Complete the Campaign 13 announcement rollout (`#1 thai`, runner-up `jagadeesh586`, and upcoming 3+/10+ squad milestones) in RTDB without policy-restricted payout wording, verify `AnnouncementStore` `NEW` unread badges and `lynx_announcements` FCM routing, and provide the exact FCM push JSON payload.

**Architecture:** Use `scripts/campaign_config.json` and `scripts/publish_campaign_round.js` to publish policy-safe Campaign 13 entries to `/announcements/banner`, `/announcements/feed/campaign_13`, and `/leaderboard/weekly/campaign_13`. Ensure `NotificationHelper.showAnnouncementNotification` uses `TaskStackBuilder` so cold-start notification taps (`target = announcements`) route directly to `AnnouncementsActivity` with a clean back stack to `MainActivity`.

**Tech Stack:** Android (Java, Firebase RTDB, Firebase Cloud Messaging), Node.js (`firebase-admin`), Gradle (`./gradlew assembleDebug`).

## Global Constraints

- Do not include external USDT/cash payout wording in in-app APK strings/UI or RTDB announcement bodies (keep payout instructions on X/Telegram only).
- Do not modify user balances, referral counts, or `verifiedActive` / `flaggedExcluded` records in RTDB.
- Ensure no duplicate RTDB listeners are introduced and all listeners detach cleanly in `onDestroyView()` / `onDestroy()`.
- Verify final build with `./gradlew assembleDebug`.

---

### Task 1: Enhance Cold-Start FCM Back Stack for `lynx_announcements`

- [ ] **Step 1:** Update `NotificationHelper.showAnnouncementNotification(...)` in `app/src/main/java/network/lynx/app/NotificationHelper.java` to build the `PendingIntent` via `TaskStackBuilder` (`MainActivity` -> `AnnouncementsActivity` or `SquadLeaderboardActivity`), preserving `target = "announcements"` routing on cold start while keeping back navigation intact.

### Task 2: Update & Publish Campaign 13 RTDB Config

- [ ] **Step 1:** Update `scripts/campaign_config.json` with:
  - `#1` Active Inviter: `thai` (2 verified active invites)
  - Runner-Up: `jagadeesh586` (1 verified active invite)
  - Milestone note: higher squad milestones (3+ active invites and 10+ active invites in Top 5) are open for upcoming rounds.
  - Zero USDT/cash payout wording.
- [ ] **Step 2:** Run `node scripts/publish_campaign_round.js --dry-run` and `node scripts/publish_campaign_round.js` to publish `/announcements/banner`, `/announcements/feed/campaign_13`, and `/leaderboard/weekly/campaign_13`.

### Task 3: Verify Guardrails, FCM Payload & Build

- [ ] **Step 1:** Confirm RTDB listener cleanup in `HomeFragment.java`, `AnnouncementsActivity.java`, and `SquadLeaderboardActivity.java`.
- [ ] **Step 2:** Run `./gradlew assembleDebug` and confirm `BUILD SUCCESSFUL`.
- [ ] **Step 3:** Output exact RTDB and FCM (`lynx_announcements`) JSON payloads.
