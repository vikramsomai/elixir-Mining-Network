# Network Statistics Cleanup Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Clean up Lynx Network 2.0 network statistics cards across Mining, Network, and Home tabs to remove the low concurrent counter, fix halving math formatting, remove the duplicate Pioneer Tier card, and maintain Play Store compliance.

**Architecture:** Pure Java + XML updates across `MiningFragment`/`fragment_mining.xml`, `NetworkFragment`, and `HomeFragment`/`fragment_home.xml`. No backend or schema changes required.

**Tech Stack:** Android (Java), XML layouts, Gradle (`./gradlew assembleDebug`).

## Global Constraints
- Pure Java + XML only.
- Safe non-crypto-mining terminology ("Active Explorers" / "Sessions") in the Live Network card.
- Keep `Live on Lynx` recent streak feed (`LiveFeedController` / `cardLiveFeed`) intact.
- Keep `Daily spin` / `Flip` strictly rewarding non-cash in-app LYX points / 2x rate boosts.

## Review Focus
- `totalUsers >= 10000`: `Math.max(0L, config.nextHalvingAt - config.currentUsersCount)` clamps at `0` (`0 left to halving`) without going negative.
- `totalMined < 1_000_000`: `txtMinersSub` formats as `%,d LYX Distributed` rather than `0.XM`.
- `config.currentUsersCount == 0` or `pioneers == 0`: `Total Pioneers` and `Registered Pioneers` handle zero/empty gracefully.
- Removing `cardHalvingScarcity` from `fragment_home.xml` must also remove its `HomeFragment.java` view bindings and `halvingConfigListener` registration/cleanup so no null/unused listener remains.
- `loadTopCountries` prefix `"Active Explorers this week: "` replaces `"Most miners this week: "` while preserving country filtering (`total >= 25`) and `View.GONE` when empty.

---

### Task 1: Update Live Network Card in Mining Tab

**Files:**
- Modify: `app/src/main/res/layout/fragment_mining.xml:288-348`
- Modify: `app/src/main/java/network/lynx/app/MiningFragment.java:465-484,741-772`

- [ ] **Step 1: Update labels in `fragment_mining.xml`**
  - Change `"Pioneers on the network"` to `"Registered Pioneers"`.
  - Change `"Mined this week"` to `"Active This Week"`.
  - Change default `"LYX mined in total"` to `"LYX Distributed"`.
- [ ] **Step 2: Remove concurrent counter & update terminology in `MiningFragment.java`**
  - In `setupNetworkStatsListener()`, set `sub.setText(mined + " LYX Distributed");` and remove the `activeMiners > 0 ? "%,d mining right now · ..." : ...` branch.
  - In `loadTopCountries()`, change `"Most miners this week: "` to `"Active Explorers this week: "`.

### Task 2: Fix Network Stats Math & Remove Duplicate Pioneer Tier Card

**Files:**
- Modify: `app/src/main/java/network/lynx/app/NetworkFragment.java:261-275`
- Modify: `app/src/main/res/layout/fragment_home.xml:843-896`
- Modify: `app/src/main/java/network/lynx/app/HomeFragment.java:235-238,650-652,942-957,3166-3169`

- [ ] **Step 1: Format exact counts in `NetworkFragment.java`**
  - In `loadNetworkStats()`, set `statTotalPioneers.setValue(String.format(Locale.US, "%,d", config.currentUsersCount));` (e.g. `8,365` instead of `8k`).
  - Compute `long remainingToHalving = Math.max(0L, config.nextHalvingAt - config.currentUsersCount);` (or `10000L` target from config) and format `statNextHalving.setValue(String.format(Locale.US, "%,d users", config.nextHalvingAt))` and `statNextHalving.setSubtitle(String.format(Locale.US, "%,d left to halving", remainingToHalving))` (e.g. `1,635 left to halving`).
- [ ] **Step 2: Remove duplicate Pioneer Tier card from Home**
  - Remove `cardHalvingScarcity` block from `fragment_home.xml` (keeping `cardLiveFeed` and `cardSpinEarn` intact).
  - Remove `homeHalvingLabel`, `homeHalvingBar`, `homeHalvingSubtitle`, and `halvingConfigListener` from `HomeFragment.java`.

### Task 3: Verify Compliance & Build

- [ ] **Step 1: Confirm `LiveFeedController`, `DailySpinManager`, and `DailyFlipManager` remain intact and strictly non-cash**
- [ ] **Step 2: Run `./gradlew assembleDebug` and verify `BUILD SUCCESSFUL`**
