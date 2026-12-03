# Lynx Network — Background Notification & Engagement System
## Complete Integration Guide

---

## Table of Contents
1. [Architecture Overview](#1-architecture-overview)
2. [File Inventory](#2-file-inventory)
3. [Firestore & RTDB Schema](#3-firestore--rtdb-schema)
4. [Step-by-Step Setup](#4-step-by-step-setup)
5. [Background Reliability Strategy](#5-background-reliability-strategy)
6. [Notification Flow Details](#6-notification-flow-details)
7. [Engagement Features](#7-engagement-features)
8. [Offerwall Integration](#8-offerwall-integration)
9. [Anti-Cheat Summary](#9-anti-cheat-summary)
10. [Cloud Functions Deployment](#10-cloud-functions-deployment)

---

## 1. Architecture Overview

```
┌─────────────────────────────────────────────────────────────┐
│                     CLOUD LAYER                             │
│  ┌──────────────┐  ┌──────────────┐  ┌──────────────────┐  │
│  │  Cloud Funcs  │  │   Firestore  │  │  Realtime DB     │  │
│  │  (Scheduler)  │  │  (FCM Tokens)│  │  (Mining/Users)  │  │
│  └──────┬───────┘  └──────────────┘  └──────────────────┘  │
│         │                                                    │
│  ┌──────▼───────┐                                           │
│  │     FCM      │◄── Data-only payloads (background safe)   │
│  └──────┬───────┘                                           │
└─────────┼───────────────────────────────────────────────────┘
          │
┌─────────▼───────────────────────────────────────────────────┐
│                     CLIENT LAYER                            │
│                                                              │
│  ┌────────────────────────┐  ┌────────────────────────┐     │
│  │ LynxFirebaseMessaging  │  │ BackgroundNotification  │     │
│  │ Service (FCM handler)  │  │ Worker (hourly fallback)│     │
│  └────────┬───────────────┘  └────────┬───────────────┘     │
│           │                           │                      │
│  ┌────────▼───────────────────────────▼───────────────┐     │
│  │            NotificationHelper                       │     │
│  │  (Channels, Anti-spam, Dedup, Deep link)           │     │
│  └────────────────────┬───────────────────────────────┘     │
│                       │                                      │
│  ┌────────────────────▼───────────────────────────────┐     │
│  │            DeepLinkHandler                          │     │
│  │  (Routes to correct screen/fragment)               │     │
│  └────────────────────────────────────────────────────┘     │
│                                                              │
│  ┌─────────────────┐ ┌──────────────────┐ ┌────────────┐   │
│  │ DailyMining     │ │ InactivityLock   │ │ Offerwall  │   │
│  │ Activation Mgr  │ │ Manager          │ │ Manager    │   │
│  └─────────────────┘ └──────────────────┘ └────────────┘   │
└─────────────────────────────────────────────────────────────┘
```

---

## 2. File Inventory

### New Files Created

| File | Purpose |
|------|---------|
| `NotificationHelper.java` | Centralized notification builder with 8 channels, anti-spam, dedup |
| `FCMTokenManager.java` | FCM token lifecycle: retrieve, store, refresh, topics |
| `LynxFirebaseMessagingService.java` | FCM message handler (foreground + background) |
| `DeepLinkHandler.java` | Routes notification taps to correct screen |
| `DailyMiningActivationManager.java` | Pi Network-style daily activation requirement |
| `InactivityLockManager.java` | 48h inactivity lock enforcement |
| `OfferwallManager.java` | Offerwall integration (OfferToro, AdGem, etc.) |
| `OfferwallActivity.java` | WebView-based offerwall display |
| `BackgroundNotificationWorker.java` | WorkManager hourly fallback checks |
| `BootReceiver.java` | Reschedules workers after reboot/update |
| `cloud-functions/index.js` | 12 Cloud Functions for server-side triggers |
| `firebase_database_rules_updated.json` | Updated security rules |

### Modified Files

| File | Changes |
|------|---------|
| `app/build.gradle.kts` | Added firebase-messaging + firestore deps |
| `AndroidManifest.xml` | FCM service, OfferwallActivity, BootReceiver, permissions, deep links |
| `LynxApplication.java` | Init new managers + schedule background worker |
| `MainActivity.java` | Deep link handling, FCM init, inactivity tracking |

### Existing Files (Already Present — Enhanced)

| File | Enhancement |
|------|-------------|
| `SecurityCircleManager.java` | Already implements Pi Network-style security circle (3-5 members) |
| `TeamMiningManager.java` | Already implements Bee Network-style team mining |
| `TurboHourManager.java` | Already implements turbo hour with anti-cheat |
| `BoostManager.java` | Boost state management (integrated with new notifications) |
| `MiningEngine.java` | Single source of truth for rate calculations |
| `AntiCheatValidator.java` | Server time validation |

---

## 3. Firestore & RTDB Schema

### Realtime Database Structure

```
root/
├── users/{uid}/
│   ├── mining/
│   │   ├── isMiningActive: boolean
│   │   ├── startTime: number (server timestamp)
│   │   └── totalcoins: number
│   ├── totalcoins: number
│   ├── fcmToken: string
│   ├── fcmTokenUpdatedAt: number
│   ├── dailyActivation/
│   │   ├── lastActivation: number (server timestamp)
│   │   ├── activationDate: "20260221"
│   │   ├── consecutiveDays: number
│   │   ├── totalActivations: number
│   │   └── sessionExpiresAt: number
│   ├── activityLock/
│   │   ├── lastActivityTime: number (server timestamp)
│   │   ├── isLocked: boolean
│   │   ├── lockReason: string
│   │   ├── lockedAt: number
│   │   └── unlockCount: number
│   ├── turboHour/
│   │   ├── activatedAt: number
│   │   ├── expiresAt: number
│   │   ├── cooldownUntil: number
│   │   ├── activationsToday: number
│   │   ├── lastActivationDate: string
│   │   └── multiplier: number
│   ├── activeBoosts/
│   │   └── temporaryBoost/
│   │       └── expirationTime: number
│   ├── securityCircle/ → see SecurityCircleManager
│   ├── notificationInbox/
│   │   └── {pushId}/
│   │       ├── type: string
│   │       ├── title: string
│   │       ├── body: string
│   │       ├── receivedAt: number
│   │       ├── read: boolean
│   │       └── deepLink: string
│   ├── lastMiningNotifSession: number
│   ├── lastBoostExpiryNotif: number
│   ├── lastDailyReminder: number
│   └── lastInactivityWarning: number
│
├── securityCircle/{uid}/
│   └── members/{memberId}/
│       ├── odamUserId: string
│       ├── username: string
│       ├── lastActiveTime: number
│       ├── isActive: boolean
│       └── addedTime: number
│
├── teams/{teamId}/ → see TeamMiningManager
│
├── offerwallRewards/{uid}/
│   ├── {transactionId}/
│   │   ├── transactionId: string
│   │   ├── provider: string
│   │   ├── offerId: string
│   │   ├── amount: number
│   │   ├── status: "credited" | "pending" | "rejected"
│   │   ├── completedAt: number
│   │   ├── creditedAt: number
│   │   └── clientAcknowledged: boolean
│   └── summary/
│       ├── totalEarned: number
│       ├── totalTasks: number
│       └── lastRewardAt: number
│
├── offerwallTransactions/{transactionId}/
│   ├── userId: string
│   ├── processed: boolean
│   ├── processedAt: number
│   ├── provider: string
│   └── amount: number
│
├── pendingOfferwallRewards/{transactionId}/
│   ├── transactionId: string
│   ├── userId: string
│   ├── provider: string
│   ├── offerId: string
│   ├── amount: number
│   ├── status: "pending"
│   └── requestedAt: number
│
├── offerwallSessions/{uid}/{sessionToken}/
│   ├── createdAt: number
│   ├── userId: string
│   └── status: "active"
│
├── appConfig/
│   ├── latestVersion/
│   │   ├── versionName: "4.1"
│   │   ├── versionCode: 23
│   │   ├── changelog: "..."
│   │   └── forceUpdate: boolean
│   └── turboHour/
│       ├── enabled: boolean
│       └── scheduleHour: 20
│
├── notificationAnalytics/{uid}/{pushId}/
│   ├── type: string
│   ├── engagedAt: number
│   └── action: "opened"
│
└── turboHourHistory/{pushId}/
    ├── triggeredAt: number
    └── messageId: string
```

### Firestore Structure

```
fcmTokens/{userId}
├── token: string
├── platform: "android"
├── updatedAt: Timestamp
├── appVersion: "4.0"
└── userId: string

users/{userId}/settings/notifications
├── fcmToken: string
├── notificationsEnabled: boolean
└── lastTokenUpdate: Timestamp
```

---

## 4. Step-by-Step Setup

### Step 1: Enable Firebase Cloud Messaging
1. Go to Firebase Console → Project Settings → Cloud Messaging
2. Ensure FCM API (V1) is enabled
3. Download updated `google-services.json` and place in `app/`

### Step 2: Deploy Cloud Functions
```bash
cd cloud-functions
npm install
firebase deploy --only functions
```

Configure secrets:
```bash
firebase functions:config:set offerwall.offertoro_secret="YOUR_SECRET"
firebase functions:config:set offerwall.adgem_secret="YOUR_SECRET"
```

### Step 3: Set Up App Config in Firebase
In Realtime Database, create:
```json
{
  "appConfig": {
    "latestVersion": {
      "versionName": "4.0",
      "versionCode": 22,
      "changelog": "Initial release",
      "forceUpdate": false
    },
    "turboHour": {
      "enabled": true,
      "scheduleHour": 20
    }
  }
}
```

### Step 4: Update Firebase Database Rules
`database.rules.json` is the file actually deployed to this project today — treat it as
the source of truth, not `firebase_database_rules_updated.json` or
`firebase_database_rules.json` (both stale/draft copies left over from earlier work,
with rules for some paths, like referral commissions, that are looser than what's
deployed). Before your next deploy, reconcile any path either draft file covers that
`database.rules.json` doesn't (e.g. `dailyActivation`, `activityLock`) into
`database.rules.json` itself, then deploy that one file and delete the other two so
this instruction can't point at the wrong rules again.

### Step 5: Set Up Offerwall Providers
1. **OfferToro**: Sign up at offertoro.com, get publisher ID & secret key
2. **AdGem**: Sign up at adgem.com, get app ID
3. Configure callback URLs in each provider's dashboard:
   - OfferToro: `https://us-central1-YOUR_PROJECT.cloudfunctions.net/offerwallCallbackOfferToro`
   - AdGem: `https://us-central1-YOUR_PROJECT.cloudfunctions.net/offerwallCallbackAdGem`

### Step 6: Test Notifications
Use Firebase Console → Cloud Messaging → Send test message
Or use the FCM REST API with data payload:
```json
{
  "message": {
    "token": "USER_FCM_TOKEN",
    "data": {
      "type": "mining_complete",
      "notificationId": "test_123",
      "earnedAmount": "42.50",
      "deepLink": "mining_claim"
    }
  }
}
```

---

## 5. Background Reliability Strategy

### Three-Layer Notification Delivery

| Layer | Mechanism | Reliability | Latency |
|-------|-----------|-------------|---------|
| PRIMARY | FCM data messages (Cloud Functions) | 95%+ | 0-3 sec |
| SECONDARY | WorkManager periodic (BackgroundNotificationWorker) | 99%+ | Up to 1 hour |
| TERTIARY | Boot-safe rescheduling (BootReceiver) | 99.9%+ | On boot |

### Why Data-Only Payloads?

Firebase notification payloads (`notification: { title, body }`) do NOT trigger
`onMessageReceived()` when the app is killed. Data-only payloads (`data: { ... }`)
ALWAYS trigger `onMessageReceived()` regardless of app state.

### OEM Battery Optimization

For aggressive OEMs (Xiaomi, Huawei, Samsung):
- WorkManager handles deferred execution
- BootReceiver reschedules after reboot
- FCM high-priority messages bypass Doze mode

---

## 6. Notification Flow Details

### Mining Complete
```
Cloud Function (every 5 min)
  → Query users with mining.startTime > 24h ago
  → Send FCM data message: { type: "mining_complete", earnedAmount: "X" }
  → LynxFirebaseMessagingService.onMessageReceived()
  → NotificationHelper.showMiningComplete()
  → User taps → DeepLinkHandler → MiningFragment (claim screen)
```

### Boost Expiring
```
Cloud Function (every 2 min)
  → Query users with turboHour.expiresAt within 5 min
  → Send FCM: { type: "boost_expiring", boostName: "Turbo Hour" }
  → NotificationHelper.showBoostExpiring()
  → User taps → DeepLinkHandler → MiningFragment (extend boost)
```

### Daily Reminder
```
Cloud Function (every 1 hour)
  → Query users with lastActivityTime > 24h ago
  → Send FCM: { type: "daily_reminder", currentStreak: "15" }
  → NotificationHelper.showDailyReminder()
  → User taps → DeepLinkHandler → HomeFragment
```

### App Update
```
Admin updates appConfig/latestVersion in Firebase Console
  → Cloud Function triggered (onUpdate)
  → Send to FCM topic "app_updates"
  → All subscribed users receive notification
  → User taps → Opens Play Store
```

### Turbo Hour
```
Cloud Function (scheduled daily at 8 PM)
  → Send to FCM topic "turbo_hour"
  → NotificationHelper.showTurboHourStarted()
  → User taps → MiningFragment with turbo activation
```

---

## 7. Engagement Features

### Daily Mining Button (DailyMiningActivationManager)
- User must tap "Start Mining" every 24h
- Creates habit loop (Pi Network style)
- Consecutive day streak tracked
- Server-side transaction prevents double activation

### Security Circle (SecurityCircleManager — existing)
- Add 3-5 trusted members
- +10% boost per active member (up to 50%)
- Members must mine within 24h to count as active
- Creates social obligation

### Team Mining (TeamMiningManager — existing)
- Join/create teams (max 50 members)
- Collective points + weekly leaderboard
- +5% base + 0.5% per active member

### Inactivity Lock (InactivityLockManager)
- 36h: Warning notification
- 48h: Mining locked
- Must open app + tap "Unlock" to resume
- Optional: Watch rewarded ad to unlock

---

## 8. Offerwall Integration

### Architecture
```
User completes task in WebView
  → Offerwall provider server sends callback to Cloud Function
  → Cloud Function validates:
      ✓ Signature (HMAC-SHA256)
      ✓ Transaction ID not duplicate
      ✓ Amount within limits
      ✓ User exists
  → Atomic balance credit via Firebase transaction
  → Store reward record
  → Send FCM notification to user
  → Client acknowledges and updates UI
```

### Supported Providers
1. **OfferToro** — HTTP callback with signature validation
2. **AdGem** — HTTP callback with signature validation
3. **Tapjoy** — SDK integration (add Tapjoy SDK)
4. **IronSource** — SDK integration (add IronSource SDK)

### Anti-Exploit Measures
- All rewards go through server-side validation
- Transaction IDs stored globally to prevent replay
- Rate limiting: max 50 rewards/day per user
- Amount cap: max 1000 LYX per reward
- Minimum 10s interval between rewards

---

## 9. Anti-Cheat Summary

| Threat | Mitigation |
|--------|------------|
| Local time manipulation | AntiCheatValidator uses Firebase server time offset |
| Duplicate mining claims | Transaction-based writes with session tracking |
| Replay attacks | Global transaction ID index in offerwallTransactions |
| Multiple reward claims | Firebase runTransaction() for atomic operations |
| Token spoofing | HMAC-SHA256 signature verification on callbacks |
| Bot/emulator abuse | Rollback detection + forward jump detection |
| Boost stacking | Single source of truth in MiningEngine |
| Session inflation | Duration validation in AntiCheatValidator |

---

## 10. Cloud Functions Deployment

### Prerequisites
```bash
npm install -g firebase-tools
firebase login
firebase init functions
```

### Deploy
```bash
cd cloud-functions
npm install
firebase deploy --only functions
```

### Set Offerwall Secrets
```bash
firebase functions:config:set offerwall.offertoro_secret="YOUR_SECRET_HERE"
firebase functions:config:set offerwall.adgem_secret="YOUR_SECRET_HERE"
firebase deploy --only functions
```

### Monitor
```bash
firebase functions:log
```

### Scaling Notes for 1M+ Users
- Cloud Functions auto-scale by default
- Use `limitToFirst(500)` in batch queries
- FCM `sendEach()` handles up to 500 messages per call
- Paginated processing for daily jobs (referral inactive)
- Stale token cleanup runs weekly to reduce wasted FCM sends
- Use FCM topics for broadcast notifications (update, turbo hour)

---

## Notification Channels Summary

| Channel ID | Name | Priority | Use Case |
|------------|------|----------|----------|
| `mining_complete` | Mining Complete | HIGH | Mining session finished |
| `boost_expiring` | Boost Expiring | HIGH | Boost ending in 5 min |
| `daily_reminder` | Daily Reminders | DEFAULT | 24h inactivity |
| `app_update` | App Updates | LOW | New version |
| `turbo_hour_notif` | Turbo Hour | HIGH | Special boost event |
| `offerwall_notif` | Earning Opportunities | DEFAULT | New tasks |
| `engagement_general` | General Updates | DEFAULT | Custom messages |
| `referral_notif` | Referral Updates | DEFAULT | Referral activity |

---

*Generated for Lynx Network v4.0 — February 2026*

