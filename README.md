# Lynx Network 2.0 — Android App

**Package:** `network.lynx.app`
**Version:** 4.5 (versionCode 26)
**Min SDK:** 24 | **Target SDK:** 36 (Android 16)
**Platform:** Java + XML | **Backend:** Firebase Realtime Database + Firestore + Cloud Functions

---

## Table of Contents

1. [Overview](#overview)
2. [Screens & User Flow](#screens--user-flow)
3. [Ad System (How Many Ads & Where)](#ad-system-how-many-ads--where)
4. [Mining System (How It Works)](#mining-system-how-it-works)
5. [Database Collections (RTDB & Firestore)](#database-collections-rtdb--firestore)
6. [Cloud Functions](#cloud-functions)
7. [Project Structure](#project-structure)
8. [Build & Deploy](#build--deploy)
9. [Testing](#testing)

---

## Overview

Lynx Network 2.0 is a Swiss-minimalist mobile mining app where users earn LYX tokens by running 24-hour mining sessions, watching rewarded ads for boosts, claiming daily streaks, inviting friends, and completing offerwall tasks.

**Key design principles:**
- Swiss-minimalist UI: sharp 0dp corners, black/white/gray palette, single coral accent (`#F2542D`), flat cards with 1px border, no gradients/glow/pills/shadows
- 100% self-running: Season 1 snapshot + auto-rollover via `SeasonTimeHelper` and `SeasonRolloverService`
- AdMob-native: Rewarded + Interstitial + App Open + Native ads with strict caps
- Firebase RTDB as the single source of truth for user data, mining state, and referrals
- GC/Play Store compliant (Android 16/API 36, UMP consent, AdMob policy guard)

---

## Screens & User Flow

| Screen | File | Purpose |
|--------|------|---------|
| Splash | `activity_splash.xml` / `SplashActivity` | App launch, UMP consent init |
| Login | `activity_login.xml` / `LoginActivity` | Email/password auth |
| Signup | `activity_signup.xml` / `SignupActivity` | New account creation |
| Main (Tabbed) | `activity_main.xml` / `MainActivity` | Bottom nav: Home, Squad, Network, Profile |
| Home | `fragment_home.xml` / `HomeFragment` | 24h session, checklist, streak tracker |
| Squad | `fragment_referrals_tab.xml` / `ReferralFragment` | Referral code, team invites |
| Network | `fragment_network.xml` / `NetworkFragment` | Network stats, team view |
| Profile | `fragment_profile.xml` / `ProfileFragment` | User stats, badges, settings, logout |
| Boost | `activity_boost.xml` / `BoostActivity` | Watch ad for 2x speed |
| News Feed | `activity_news_feed.xml` / `NewsFeedActivity` | App announcements |
| Notifications | `activity_notification.xml` / `NotificationActivity` | Push notification history |
| Leaderboard | `activity_leader_board.xml` / `LeaderBoardActivity` | Top miners |
| FAQs | `activity_faqs.xml` / `FaqsActivity` | Help center |
| Privacy Policy | `activity_privacy_policy.xml` / `PrivacyPolicyActivity` | Legal |
| Terms | `activity_terms_condition.xml` | Legal |

**Tab navigation (MainActivity):**
- `navHome` → HomeFragment
- `navSquad` → ReferralFragment (Squad)
- `navNetwork` → NetworkFragment (Network)
- `navProfile` → ProfileFragment

---

## Ad System (How Many Ads & Where)

All ads are managed by `AdManager` (singleton) and `NativeAdManager`. UMP consent is required before any ad loads.

### Rewarded Ads (user-initiated, voluntary)

| Placement | Ad Unit | Trigger | Purpose | Daily Cap |
|-----------|---------|---------|---------|-----------|
| Daily Streak 2x | `AD_UNIT_CHECK_IN` | HomeFragment → claimStreakDouble | Double streak bonus | — |
| Mining Session Boost | `AD_UNIT_MINING` | HomeFragment → onBoostClicked | 2x speed for 2h | 10/day |
| Lucky Spin | `AD_UNIT_SPIN` | — | Spin bonus | — |
| Quick LYX Boost | `AD_UNIT_BOOST` | BoostActivity | Speed boost | — |

**Boost limits:** Max 10 boosts per day (UTC midnight reset), 30s cooldown between boosts, 2h duration per boost.

### Interstitial Ads (natural transitions only)

| Placement | Ad Unit | Frequency | Guard |
|-----------|---------|-----------|-------|
| Natural transitions | `AD_UNIT_INTERSTITIAL` | Max 4/day | 3min cooldown, 5min guard after rewarded |

### App Open Ads

| Placement | Ad Unit | Purpose |
|-----------|---------|---------|
| App launch | `AD_UNIT_APP_OPEN` | Show on app open (suppressed after rewarded/interstitial) |

### Native Ads

| Placement | File | Size |
|-----------|------|------|
| Home feed native ad | `component_native_ad.xml` | MediaView match_parent × 180dp (min 120dp) |

**Ad mediation:** Unity Ads, InMobi (Tapjoy offerwall available). Facebook audience network commented out.

**Test mode:** Debug builds automatically use Google test ad unit IDs to prevent invalid traffic.

---

## Mining System (How It Works)

### Session Flow

1. User taps "Start 24h (1x Free)" on Home screen
2. `DailyMiningActivationManager.activateDailyMining()` is called
3. Session start/end timestamps written to Firebase RTDB under `/users/{uid}/session`
4. `MiningSyncManager.startMining(balance)` begins real-time tracking
5. Session-end notification scheduled via WorkManager
6. Local "session started" notification shown

### Earning Formula

```
EffectiveRate = BaseRate × (1 + OGBoost + CoreCircleBoost + ActiveSquadBoost) × Ad2xMultiplier
```

- **Base rate:** ~0.833 LYX/hour (= 20 LYX per 24h session), from `MiningEngine.BASE_RATE_PER_SECOND`
- **Max session earning:** 500 LYX (anti-cheat cap)
- **Session duration:** 24 hours (`MINING_DURATION_MS`)
- **2x boost:** Doubles rate if user watched rewarded ad and boost is active

### Streak System

- Consecutive daily mining increases streak
- Streak multiplier from `MiningStreakManager.MILESTONES`:
  - Day 1: 1.0x (Seedling)
  - Day 3: 1.1x (Sprout) + 5 LYX
  - Day 7: 1.25x (Sapling) + 15 LYX
  - Day 14: 1.4x (Tree) + 30 LYX
  - Day 30: 1.75x (Star Miner) + 100 LYX
  - Day 60: 2.0x (Mining Legend) + 250 LYX
  - Day 365: 3.0x (Diamond Miner) + 2500 LYX
- Missing a day breaks the streak

### Level System (`LevelSystem`)

Levels determined by total coins OR referrals (whichever threshold is met first):

| Level | Coins | Referrals | Bonus |
|-------|-------|-----------|-------|
| 1 | 0 | 0 | — |
| 2 | 100 | 1 | Boost x1.2, Daily +10% |
| 3 | 500 | 3 | Boost x1.5, Daily +20% |
| 4 | 2,000 | 7 | Boost x2, Ad-free |
| 5 | 5,000 | 15 | VIP Badge, Premium |
| 6 | 10,000 | 30 | Boost x2.5, Priority Support |
| 7 | 25,000 | 50 | Boost x3, Exclusive Badges |
| 8 | 50,000 | 75 | Boost x3.5, Early Access |
| 9 | 100,000 | 100 | Boost x4, Account Manager |
| 10 | 250,000 | 150 | Boost x5, Lifetime VIP |

### Referral Bonus

- 5% per active referral, capped at 50% (10 referrals max)
- Referral bonus: 150 LYX per verified referral (`EconomyConfigManager`)

---

## Database Collections (RTDB & Firestore)

### Realtime Database (`/`)

**`/users/{uid}`** — Primary user data
| Field | Type | Description |
|-------|------|-------------|
| `username` | string | Display name |
| `email` | string | Account email |
| `totalcoins` | number | LYX balance (validated: 0–50 per write, 500 max if v2Migrated) |
| `seasonCoins` | number | Season-specific balance |
| `legacyTotalCoins` | number | Legacy balance snapshot |
| `referralCode` | string | Unique invite code |
| `referredBy` | string | Who invited this user |
| `isOgLegend` | boolean | OG founder status |
| `isAmbassador` | boolean | Ambassador status |
| `streakCount` | number | Current streak days |
| `dailyBoostCount` | number | Boosts used today (max 10) |
| `boostExpiresAt` | timestamp | Boost expiry time |
| `session.isSessionActive` | boolean | Mining active flag |
| `session.sessionStartAt` | timestamp | Session start |
| `session.sessionEndAt` | timestamp | Session end |
| `lastActive` | timestamp | Last activity |
| `badges/{badgeId}` | map | Unlocked badges |
| `claimedStreakMilestones/{days}` | map | Claimed streak milestones |
| `fcmToken` | string | Push notification token |
| `rigLevel` | number | Mining rig level (1–3) |
| `multiAccountFlag` | boolean | Multi-account detection |
| `isBanned` | boolean | Ban status |

**`/user_referrals/{inviterUid}/{inviteeUid}`** — Referral relationships
| Field | Type | Description |
|-------|------|-------------|
| `status` | string | `pending` or `verified` |
| `verified` | boolean | Whether referral is verified |

**`/config/{network,economy,ads,offerwall}`** — Remote config (admin-write only)
| Child | Purpose |
|-------|---------|
| `network` | Season anchor, duration days |
| `economy` | Base rate per hour, referral bonus, min payout |
| `ads` | Ad configuration |
| `offerwall` | Offerwall settings |

**`/seasons/{seasonId}/entries/{uid}`** — Season leaderboard
| Field | Type | Description |
|-------|------|-------------|
| `seasonPoints` | number | Points in current season |
| `seasonTickets` | number | Season tickets |
| `isOgLegend` | boolean | OG status |

**`/redemptions/{uid}/{redemptionId}`** — Payout requests
| Field | Type | Description |
|-------|------|-------------|
| `status` | string | `Pending` only (can't revert) |
| `timestamp` | number | Request time |

**`/admin_redemptions/{redemptionId}`** — Admin payout queue
**`/pendingOfferwallRewards/{txId}`** — Pending offerwall rewards
**`/user_activity/{uid}`** — Activity tracking
**`/devices/{deviceId}`** — Device registration

### Firestore

- `fcmTokens` collection — FCM token storage for cloud functions
- Used by cloud functions for token cleanup

---

## Cloud Functions (`cloud-functions/index.js`)

10 scheduled/triggered functions:

| Function | Trigger | Purpose |
|----------|---------|---------|
| `checkMiningComplete` | Every 5 min | Notify users when 24h session completes |
| `checkBoostExpiring` | Every 2 min | Warn 5 min before boost expiry |
| `sendDailyReminders` | Every hour | Remind inactive users (24h+) |
| `onAppVersionUpdate` | RTDB `appConfig/latestVersion` change | Broadcast app update |
| `triggerTurboHour` | Daily 8 PM UTC | Turbo hour broadcast |
| `offerwallCallbackOfferToro` | HTTPS | OfferToro S2S callback (HMAC validated) |
| `offerwallCallbackAdGem` | HTTPS | AdGem S2S callback (HMAC validated) |
| `enforceInactivityLock` | Every hour | Lock accounts inactive 48h+ |
| `notifyInactiveReferrals` | Daily | Notify about inactive referrals |
| `cleanupStaleTokens` | Weekly | Remove stale FCM tokens |
| `welcomeNewUser` | RTDB `users/{uid}/createdAt` | Welcome new users |

**Offerwall security:** HMAC-SHA256 signature validation, timing-safe comparison, max reward 1000 LYX, duplicate transaction prevention.

---

## Project Structure

```
app/
├── src/main/java/network/lynx/app/
│   ├── AdManager.java          # Centralized ad singleton (Rewarded, Interstitial, App Open, Native)
│   ├── NativeAdManager.java    # Native ad population
│   ├── UserRepository.java     # Single source of truth for user data + Firebase listeners
│   ├── MiningEngine.java       # Authoritative mining rate calculation
│   ├── MiningStreakManager.java# Streak milestones & multipliers
│   ├── LevelSystem.java        # Level thresholds & benefits
│   ├── BadgeService.java       # Badge evaluation & unlocking (idempotent)
│   ├── SeasonTimeHelper.java   # Season computation from server time
│   ├── SeasonRolloverService.java # Auto season rollover
│   ├── EconomyConfigManager.java # Remote economy config with defaults
│   ├── DailyMiningActivationManager.java # Session activation
│   ├── MiningSyncManager.java  # Real-time mining tracking
│   ├── AntiCheatValidator.java # Server time + anti-cheat validation
│   ├── UmpConsentManager.java  # GDPR/EEA/UK consent (required before ads)
│   ├── AdMobPolicyGuardian.java # AdMob compliance
│   ├── MainActivity.java       # Tabbed main container
│   ├── HomeFragment.java       # Home screen (session, checklist, streak)
│   ├── NetworkFragment.java    # Network stats
│   ├── ReferralFragment.java   # Squad/referrals
│   ├── ProfileFragment.java    # Profile/settings
│   ├── BoostActivity.java      # Boost screen
│   ├── LoginActivity.java      # Login
│   ├── SignupActivity.java     # Registration
│   └── ... (80+ more files)
├── src/main/res/layout/
│   ├── activity_*.xml          # Activity layouts
│   ├── fragment_*.xml          # Fragment layouts
│   ├── component_*.xml         # Reusable components (native ad, stat card, button, etc.)
│   ├── dialog_*.xml            # Dialog layouts
│   └── layout_*.xml            # Bottom sheets & special layouts
└── src/test/java/network/lynx/app/
    ├── LevelSystemTest.java    # Level boundary tests
    ├── EconomyConfigManagerTest.java # Config fallback tests
    ├── BadgeServiceTest.java   # Badge condition tests (in progress)
    ├── LynxSystemAuditTest.java# Existing audit tests (SeasonTimeHelper, Streak, MiningEngine)
    └── ExampleUnitTest.java

cloud-functions/
├── index.js                    # 12 Firebase Cloud Functions
└── package.json                # Node 18, firebase-admin, firebase-functions

database.rules.json             # RTDB security rules
firestore.rules                 # Firestore security rules
INTEGRATION_GUIDE.md            # Background notification system guide
```

---

## Build & Deploy

### Prerequisites
- Android Studio / Gradle 8.11.1
- JDK 17+
- Android SDK 36 (compileSdk), minSdk 24

### Build Commands

```bash
# Debug build
./gradlew assembleDebug --no-daemon -Dorg.gradle.jvmargs="-Xmx1g -XX:MaxMetaspaceSize=256m"

# Release build (minified)
./gradlew assembleRelease --no-daemon

# Run lint
./gradlew lintDebug --no-daemon

# Run unit tests
./gradlew testDebugUnitTest --no-daemon

# Install on device
adb -s <device_serial> install -r app/build/outputs/apk/debug/app-debug.apk

# Launch app
adb -s <device_serial> shell am start -n network.lynx.app/network.lynx.app.LoginActivity
```

### Firebase Setup Required
1. Add `google-services.json` to `app/`
2. Configure AdMob app ID in `AndroidManifest.xml`
3. Configure UMP consent (required before ad requests)
4. Deploy cloud functions: `cd cloud-functions && firebase deploy --only functions`
5. Set offerwall secrets: `firebase functions:config:set offerwall.offertoro_secret="..." offerwall.adgem_secret="..."`

---

## Testing

### Unit Tests (JVM, no Android instrumentation)

| Test File | Coverage |
|-----------|----------|
| `LynxSystemAuditTest.java` | SeasonTimeHelper.formatRemaining, MiningStreakManager milestones/multipliers, MiningEngine constants |
| `LevelSystemTest.java` | Level boundary values (≥ not >), referrals parameter, level benefits |
| `EconomyConfigManagerTest.java` | Default fallbacks for zero/negative values, custom value pass-through |
| `BadgeServiceTest.java` | Badge condition evaluation (in progress) |

### Run Tests
```bash
./gradlew testDebugUnitTest --no-daemon
```

### Device Testing
- Test device: `6PMBUC69USZXKJXS`
- Install debug APK and launch `LoginActivity`
- Navigate all tabs: Home → Squad → Network → Profile

---

## Key Design Decisions

1. **UserRepository single listener pattern:** One Firebase listener per user, removed on `onPause()`/`onDestroyView()` to prevent duplicate registration and listener accumulation.

2. **Cached colors:** `Color.parseColor()` replaced with `static final int` fields to avoid repeated main-thread string parsing (fixes scroll lag).

3. **Season auto-rollover:** Idempotent Season 1 snapshot via `SeasonTimeHelper` + `SeasonRolloverService`.

4. **Ad caps:** 10 boosts/day, 4 interstitials/day, 3min cooldown, 5min guard after rewarded ads — prevents AdMob policy violations.

5. **Swiss-minimalist UI:** 0dp corners, `#F2542D` coral accent, 1px borders, no shadows/gradients/pills.

---
