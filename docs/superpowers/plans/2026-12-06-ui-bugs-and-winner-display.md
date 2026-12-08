# News & Announcements and Squad Leaderboard UI Fixes Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Fix button text overlap/clipping and 3rd tab clipping in `activity_announcements.xml`, fix right-side count crowding in `item_squad_winner.xml`, and ensure only `@thai` is presented/badged as the Campaign 13 winner while excluding zero-active/ineligible entries like `@merwly79`.

**Architecture:** Update XML layout constraints in `activity_announcements.xml` and `item_squad_winner.xml` (`minHeight`, `insetTop/Bottom="0dp"`, `autoSize`, `ellipsize`, concise tab label, and row end-margin), and filter zero-contribution/ineligible entries in `SquadLeaderboardActivity.loadMonthlyStandingsFallback(...)`.

**Tech Stack:** Android (Java + XML, Material Components), Gradle (`./gradlew assembleDebug`).

## Global Constraints

- Do not modify user balances, referral counts, or `verifiedActive` / `flaggedExcluded` records in RTDB.
- Keep external reward/payout wording out of in-app APK UI.
- Verify final build with `./gradlew assembleDebug`.

---

### Task 1: Fix `activity_announcements.xml` Button Overlap & Tab Clipping

- [ ] **Step 1:** Update `tabNewsRewards` text to `"Weekly / Monthly"` and ensure `HorizontalScrollView` + inner `LinearLayout` have `paddingEnd="16dp"` and `clipToPadding="false"` with comfortable chip padding (`paddingHorizontal="12dp"`, `layout_marginEnd="6dp"`).
- [ ] **Step 2:** Update `btnAnnouncementsX` and `btnAnnouncementsTelegram` to `layout_height="wrap_content"`, `minHeight="48dp"`, `insetTop="0dp"`, `insetBottom="0dp"`, `paddingHorizontal="10dp"`, `paddingVertical="8dp"`, `maxLines="1"`, `ellipsize="end"`, and `autoSizeTextType="uniform"` (`11sp`–`13sp`) so `X @lynxnetwork_` never wraps or clips.

### Task 2: Fix Leaderboard Row Padding & Exclude Zero-Contribution Entries

- [ ] **Step 1:** In `item_squad_winner.xml`, add `android:layout_marginEnd="12dp"` on the middle text container and `android:minWidth="28dp"`, `android:gravity="end"` on `squadWinnerCount` so right-side counts never crowd `Season 2 pts`.
- [ ] **Step 2:** In `SquadLeaderboardActivity.loadMonthlyStandingsFallback(...)`, skip entries with `lyxContribution <= 0` (excluding `@merwly79` and similar zero-activity rows) so only verified active standings remain.

### Task 3: Verification

- [ ] **Step 1:** Run `./gradlew assembleDebug` and confirm `BUILD SUCCESSFUL`.
