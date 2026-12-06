/**
 * ═══════════════════════════════════════════════════════════════
 * LYNX NETWORK — Firebase Cloud Functions
 * ═══════════════════════════════════════════════════════════════
 *
 * Production-ready Cloud Functions for:
 *  1. Mining Complete Notification (scheduled trigger)
 *  2. Boost Expiring Notification (5 min before expiry)
 *  3. Daily Reminder Notification (24h inactivity)
 *  4. App Update Notification (Firestore config trigger)
 *  5. Turbo Hour Notification (scheduled broadcast)
 *  6. Offerwall Callback Validation
 *  7. Offerwall Reward Processing
 *  8. Inactivity Lock Enforcement (48h)
 *  9. Referral Inactive Notification
 * 10. FCM Token Cleanup
 *
 * Scaling: Designed for 1M+ users
 * Anti-cheat: Server timestamps, transaction-based, signature validation
 * ═══════════════════════════════════════════════════════════════
 */

const functions = require("firebase-functions");
const admin = require("firebase-admin");
const crypto = require("crypto");

admin.initializeApp();

const db = admin.database();
const firestore = admin.firestore();
const messaging = admin.messaging();

// ═══════════════════════════════════════════════════════════════
// CONFIGURATION
// ═══════════════════════════════════════════════════════════════

const CONFIG = {
  MINING_DURATION_MS: 24 * 60 * 60 * 1000,       // 24 hours
  BOOST_WARNING_MS: 5 * 60 * 1000,                // 5 minutes before expiry
  INACTIVITY_THRESHOLD_MS: 48 * 60 * 60 * 1000,   // 48 hours
  INACTIVITY_WARNING_MS: 36 * 60 * 60 * 1000,     // 36 hours
  DAILY_REMINDER_MS: 24 * 60 * 60 * 1000,         // 24 hours
  MAX_NOTIFICATION_BATCH: 500,                      // FCM batch limit
  // No placeholder fallback here on purpose: a guessable default secret would let
  // anyone forge a valid HMAC for the public offerwall callback endpoints below.
  // Each callback checks for a configured secret and fails closed if one is missing.
  // functions.config() is shut down - secrets now come from process.env, populated
  // either by a local cloud-functions/.env file (dev) or `firebase functions:secrets:set`
  // + a `secrets: [...]` declaration on the relevant function (production).
  OFFERWALL_SECRET_OFFERTORO: process.env.OFFERTORO_SECRET || null,
  OFFERWALL_SECRET_ADGEM: process.env.ADGEM_SECRET || null,
  MAX_OFFERWALL_REWARD: 1000,
};


// ═══════════════════════════════════════════════════════════════
// 1. MINING COMPLETE NOTIFICATION
// Runs every 5 minutes, checks for completed mining sessions
// ═══════════════════════════════════════════════════════════════

exports.checkMiningComplete = functions.pubsub
  .schedule("every 5 minutes")
  .onRun(async (context) => {
    const now = Date.now();

    try {
      // Current schema: a session is "done but not yet claimed" when sessionEndAt has
      // passed AND isSessionActive is still true (the client's own claimSessionRewards()
      // transaction is what eventually flips isSessionActive=false and zeroes
      // sessionStartAt - this function is read-only w.r.t. session state and must never
      // touch either field, or it would rob the user of the claim it's reminding them
      // to go make).
      //
      // Querying by sessionEndAt directly (orderByChild("sessionEndAt").endAt(now)) would
      // look right but is wrong at scale: sessionEndAt is set to serverNow at CLAIM time
      // too, so every account that has ever claimed a session has a sessionEndAt
      // permanently in the past from then on - the query would match (and limitToFirst
      // would get clogged by) the entire historical user base forever, not just users
      // with a currently-pending unclaimed session. Querying by isSessionActive==true
      // instead keeps the candidate set bounded to only accounts with a session that
      // hasn't been claimed/reset yet, which shrinks back down as each gets claimed -
      // then sessionEndAt is just an in-memory filter on that already-small set.
      // .indexOn("isSessionActive") keeps this query cheap as the user base grows past
      // 10k - without the index, RTDB falls back to an unindexed full-table scan.
      const snapshot = await db.ref("users")
        .orderByChild("isSessionActive")
        .equalTo(true)
        .limitToFirst(CONFIG.MAX_NOTIFICATION_BATCH)
        .once("value");

      if (!snapshot.exists()) {
        console.log("No completed sessions found");
        return null;
      }

      const notifications = [];
      const updates = {};

      snapshot.forEach((userSnap) => {
        const userId = userSnap.key;
        const isSessionActive = userSnap.child("isSessionActive").val();
        const sessionStartAt = userSnap.child("sessionStartAt").val();
        const sessionEndAt = userSnap.child("sessionEndAt").val();
        // isSessionActive==true alone just means "has an unclaimed session, done or not" -
        // still need this check to exclude sessions that are genuinely still running.
        if (!isSessionActive || !sessionStartAt || !sessionEndAt || sessionEndAt > now) return;

        const fcmToken = userSnap.child("fcmToken").val();
        if (!fcmToken) return;

        // Check if notification already sent for this exact session
        const lastNotifSession = userSnap.child("lastMiningNotifSession").val();
        if (lastNotifSession === sessionStartAt) return;

        // sessionEffectiveRate is frozen at session start - a full 24h session's earned
        // amount is deterministic from it alone, so this can report an accurate estimate
        // without re-deriving the claim formula server-side (the actual credit still only
        // happens in the client's own transaction, same as every other claim in this app).
        // Same math as economy.js settleInto: stored rate (base rate if missing) for the
        // session plus any mid-session boost segments, capped at 500.
        const sessionEffectiveRate = Number(userSnap.child("sessionEffectiveRate").val()) || 25;
        let estimate = sessionEffectiveRate * 24;
        userSnap.child("sessionBoostSegments").forEach((g) => {
          const from = Math.max(Number(g.child("from").val()) || 0, sessionStartAt);
          const to = Math.min(Number(g.child("to").val()) || 0, sessionEndAt);
          if (to > from) estimate += ((to - from) / 3600000) * (Number(g.child("extra").val()) || 0);
        });
        const estimatedEarned = Math.max(0, Math.min(estimate, 500));

        notifications.push({
          token: fcmToken,
          data: {
            type: "mining_complete",
            notificationId: `mining_${userId}_${sessionStartAt}`,
            earnedAmount: String(estimatedEarned.toFixed(2)),
            deepLink: "mining_claim",
          },
        });

        // Mark this session's reminder as sent - never touch isSessionActive/sessionStartAt.
        updates[`users/${userId}/lastMiningNotifSession`] = sessionStartAt;
      });

      // Batch update Firebase
      if (Object.keys(updates).length > 0) {
        await db.ref().update(updates);
      }

      // Send notifications in batches of 500
      for (let i = 0; i < notifications.length; i += CONFIG.MAX_NOTIFICATION_BATCH) {
        const batch = notifications.slice(i, i + CONFIG.MAX_NOTIFICATION_BATCH);
        const messages = batch.map((n) => ({ token: n.token, data: n.data }));

        try {
          const response = await messaging.sendEach(messages);
          console.log(`Mining complete batch sent: ${response.successCount}/${messages.length}`);

          // Clean up invalid tokens
          const cleanupPromises = [];
          response.responses.forEach((resp, idx) => {
            if (resp.error && (
              resp.error.code === "messaging/invalid-registration-token" ||
              resp.error.code === "messaging/registration-token-not-registered"
            )) {
              const failedToken = batch[idx].token;
              cleanupPromises.push(cleanupInvalidToken(failedToken));
            }
          });
          if (cleanupPromises.length > 0) {
            await Promise.all(cleanupPromises);
          }
        } catch (err) {
          console.error("FCM batch send error:", err);
        }
      }

      console.log(`Processed ${notifications.length} mining complete notifications`);
      return null;
    } catch (error) {
      console.error("checkMiningComplete error:", error);
      return null;
    }
  });


// ═══════════════════════════════════════════════════════════════
// 2. BOOST EXPIRING NOTIFICATION
// Runs every 2 minutes, checks boosts expiring in next 5 min
// ═══════════════════════════════════════════════════════════════

exports.checkBoostExpiring = functions.pubsub
  .schedule("every 2 minutes")
  .onRun(async (context) => {
    const now = Date.now();
    const warningWindow = now + CONFIG.BOOST_WARNING_MS;

    try {
      // Check turbo hour expiring
      const turboSnapshot = await db.ref("users")
        .orderByChild("turboHour/expiresAt")
        .startAt(now)
        .endAt(warningWindow)
        .limitToFirst(CONFIG.MAX_NOTIFICATION_BATCH)
        .once("value");

      const notifications = [];

      if (turboSnapshot.exists()) {
        turboSnapshot.forEach((userSnap) => {
          const userId = userSnap.key;
          const turbo = userSnap.child("turboHour").val();
          const fcmToken = userSnap.child("fcmToken").val();

          if (!fcmToken || !turbo || !turbo.expiresAt) return;

          const minutesLeft = Math.ceil((turbo.expiresAt - now) / 60000);
          const lastNotif = userSnap.child("lastBoostExpiryNotif").val();

          // Prevent duplicate notifications
          if (lastNotif && now - lastNotif < 10 * 60 * 1000) return;

          notifications.push({
            token: fcmToken,
            userId: userId,
            data: {
              type: "boost_expiring",
              notificationId: `boost_${userId}_${turbo.expiresAt}`,
              boostName: "Turbo Hour",
              minutesRemaining: String(minutesLeft),
              deepLink: "boost_extend",
            },
          });
        });
      }

      // Send notifications
      if (notifications.length > 0) {
        const updates = {};
        notifications.forEach((n) => {
          updates[`users/${n.userId}/lastBoostExpiryNotif`] = now;
        });
        await db.ref().update(updates);

        const messages = notifications.map((n) => ({ token: n.token, data: n.data }));
        const response = await messaging.sendEach(messages);
        console.log(`Boost expiry notifications sent: ${response.successCount}/${messages.length}`);
      }

      return null;
    } catch (error) {
      console.error("checkBoostExpiring error:", error);
      return null;
    }
  });


// ═══════════════════════════════════════════════════════════════
// 3. DAILY REMINDER NOTIFICATION
// Runs every hour, checks for users inactive > 24h
// ═══════════════════════════════════════════════════════════════

exports.sendDailyReminders = functions.pubsub
  .schedule("every 1 hours")
  .onRun(async (context) => {
    const now = Date.now();
    const inactiveCutoff = now - CONFIG.DAILY_REMINDER_MS;

    try {
      const snapshot = await db.ref("users")
        .orderByChild("activityLock/lastActivityTime")
        .endAt(inactiveCutoff)
        .limitToFirst(CONFIG.MAX_NOTIFICATION_BATCH)
        .once("value");

      if (!snapshot.exists()) return null;

      const notifications = [];
      const updates = {};

      snapshot.forEach((userSnap) => {
        const userId = userSnap.key;
        const fcmToken = userSnap.child("fcmToken").val();
        const isLocked = userSnap.child("activityLock/isLocked").val();

        if (!fcmToken || isLocked) return;

        // Check last reminder sent
        const lastReminder = userSnap.child("lastDailyReminder").val();
        if (lastReminder && now - lastReminder < 12 * 60 * 60 * 1000) return; // Max 1 per 12h

        const streak = userSnap.child("dailyActivation/consecutiveDays").val() || 0;

        notifications.push({
          token: fcmToken,
          userId: userId,
          data: {
            type: "daily_reminder",
            notificationId: `daily_${userId}_${Math.floor(now / 86400000)}`,
            currentStreak: String(streak),
            deepLink: "home",
          },
        });

        updates[`users/${userId}/lastDailyReminder`] = now;
      });

      if (Object.keys(updates).length > 0) {
        await db.ref().update(updates);
      }

      if (notifications.length > 0) {
        const messages = notifications.map((n) => ({ token: n.token, data: n.data }));
        const response = await messaging.sendEach(messages);
        console.log(`Daily reminders sent: ${response.successCount}/${messages.length}`);
      }

      return null;
    } catch (error) {
      console.error("sendDailyReminders error:", error);
      return null;
    }
  });


// ═══════════════════════════════════════════════════════════════
// 4. APP UPDATE NOTIFICATION (Firestore trigger)
// Triggered when appConfig/latestVersion is updated
// ═══════════════════════════════════════════════════════════════

exports.onAppVersionUpdate = functions.database
  .ref("appConfig/latestVersion")
  .onUpdate(async (change, context) => {
    const newVersion = change.after.child("versionName").val();
    const changelog = change.after.child("changelog").val();
    const oldVersion = change.before.child("versionName").val();

    if (!newVersion || newVersion === oldVersion) return null;

    console.log(`App update detected: ${oldVersion} → ${newVersion}`);

    try {
      // Send to topic instead of individual users (much more efficient)
      const message = {
        topic: "app_updates",
        data: {
          type: "app_update",
          notificationId: `update_${newVersion}`,
          newVersion: newVersion,
          changelog: changelog || "New features and improvements!",
          deepLink: "play_store",
        },
      };

      const response = await messaging.send(message);
      console.log(`App update notification sent to topic: ${response}`);
      return null;
    } catch (error) {
      console.error("onAppVersionUpdate error:", error);
      return null;
    }
  });


// ═══════════════════════════════════════════════════════════════
// 5. TURBO HOUR NOTIFICATION (Scheduled broadcast)
// Sends to all subscribed users when turbo hour starts
// ═══════════════════════════════════════════════════════════════

exports.triggerTurboHour = functions.pubsub
  .schedule("0 20 * * *")  // Every day at 8 PM UTC (adjust for your users)
  .timeZone("Asia/Kolkata")
  .onRun(async (context) => {
    try {
      // Check if turbo hour is enabled in config
      const configSnap = await db.ref("appConfig/turboHour").once("value");
      const isEnabled = configSnap.child("enabled").val();

      if (!isEnabled) {
        console.log("Turbo hour is disabled");
        return null;
      }

      const message = {
        topic: "turbo_hour",
        data: {
          type: "turbo_hour",
          notificationId: `turbo_${Date.now()}`,
          deepLink: "mining_turbo",
        },
      };

      const response = await messaging.send(message);
      console.log(`Turbo hour notification sent: ${response}`);

      // Log the event
      await db.ref("turboHourHistory").push({
        triggeredAt: admin.database.ServerValue.TIMESTAMP,
        messageId: response,
      });

      return null;
    } catch (error) {
      console.error("triggerTurboHour error:", error);
      return null;
    }
  });


// ═══════════════════════════════════════════════════════════════
// Timing-safe signature comparison — avoids both a hash-length crash
// and a timing side-channel on the byte-by-byte compare.
// ═══════════════════════════════════════════════════════════════
function safeSignatureEquals(provided, expected) {
  const a = Buffer.from(String(provided || ""), "utf8");
  const b = Buffer.from(String(expected || ""), "utf8");
  if (a.length !== b.length) return false;
  return crypto.timingSafeEqual(a, b);
}

// ═══════════════════════════════════════════════════════════════
// 6. OFFERWALL CALLBACK — OfferToro
// HTTP endpoint for OfferToro server-to-server callback
// ═══════════════════════════════════════════════════════════════

exports.offerwallCallbackOfferToro = functions.https.onRequest(async (req, res) => {
  try {
    if (!CONFIG.OFFERWALL_SECRET_OFFERTORO) {
      console.error("OfferToro secret not configured — rejecting callback");
      return res.status(500).send("0");
    }

    const { user_id, amount, oid, sig } = req.query;

    // Validate required params
    if (!user_id || !amount || !oid || !sig) {
      console.error("Missing params:", req.query);
      return res.status(400).send("0");
    }

    // Parse userId from subId format: {userId}_{hash}
    const userId = user_id.split("_")[0];
    if (!userId) {
      return res.status(400).send("0");
    }

    // Validate signature (HMAC-SHA256)
    const expectedSig = crypto
      .createHmac("sha256", CONFIG.OFFERWALL_SECRET_OFFERTORO)
      .update(`${user_id}${amount}${oid}`)
      .digest("hex");

    if (!safeSignatureEquals(sig, expectedSig)) {
      console.error("Invalid signature for OfferToro callback");
      return res.status(403).send("0");
    }

    // Check for duplicate transaction
    const transactionId = `offertoro_${oid}`;
    const existing = await db.ref(`offerwallTransactions/${transactionId}`).once("value");
    if (existing.exists()) {
      console.log("Duplicate transaction:", transactionId);
      return res.status(200).send("1"); // Return success to prevent retry
    }

    const rewardAmount = parseFloat(amount);
    if (isNaN(rewardAmount) || rewardAmount <= 0 || rewardAmount > CONFIG.MAX_OFFERWALL_REWARD) {
      return res.status(400).send("0");
    }

    // Process reward via transaction
    await processOfferwallReward(userId, transactionId, "offertoro", oid, rewardAmount);

    return res.status(200).send("1");
  } catch (error) {
    console.error("OfferToro callback error:", error);
    return res.status(500).send("0");
  }
});


// ═══════════════════════════════════════════════════════════════
// 7. OFFERWALL CALLBACK — AdGem
// HTTP endpoint for AdGem server-to-server callback
// ═══════════════════════════════════════════════════════════════

exports.offerwallCallbackAdGem = functions.https.onRequest(async (req, res) => {
  try {
    if (!CONFIG.OFFERWALL_SECRET_ADGEM) {
      console.error("AdGem secret not configured — rejecting callback");
      return res.status(500).send("0");
    }

    const { player_id, amount, transaction_id, signature } = req.query;

    if (!player_id || !amount || !transaction_id || !signature) {
      return res.status(400).send("0");
    }

    const userId = player_id.split("_")[0];
    if (!userId) {
      return res.status(400).send("0");
    }

    // Validate AdGem signature
    const expectedSig = crypto
      .createHmac("sha256", CONFIG.OFFERWALL_SECRET_ADGEM)
      .update(`${player_id}${amount}${transaction_id}`)
      .digest("hex");

    if (!safeSignatureEquals(signature, expectedSig)) {
      console.error("Invalid AdGem signature");
      return res.status(403).send("0");
    }

    const transactionId = `adgem_${transaction_id}`;
    const existing = await db.ref(`offerwallTransactions/${transactionId}`).once("value");
    if (existing.exists()) {
      return res.status(200).send("1");
    }

    const rewardAmount = parseFloat(amount);
    if (isNaN(rewardAmount) || rewardAmount <= 0 || rewardAmount > CONFIG.MAX_OFFERWALL_REWARD) {
      return res.status(400).send("0");
    }

    await processOfferwallReward(userId, transactionId, "adgem", transaction_id, rewardAmount);

    return res.status(200).send("1");
  } catch (error) {
    console.error("AdGem callback error:", error);
    return res.status(500).send("0");
  }
});


// ═══════════════════════════════════════════════════════════════
// 8. PROCESS OFFERWALL REWARD (shared function)
// Transaction-based reward credit with anti-cheat
// ═══════════════════════════════════════════════════════════════

async function processOfferwallReward(userId, transactionId, provider, offerId, amount) {
  const now = Date.now();

  // 1. Claim the transaction id atomically (prevents replay AND two concurrent
  // callbacks for the same oid both passing the earlier existence check and
  // crediting twice). Abort the transaction if it's already claimed.
  const claim = await db.ref(`offerwallTransactions/${transactionId}`).transaction((current) => {
    if (current !== null) return; // already claimed — abort, don't overwrite
    return {
      userId: userId,
      processed: true,
      processedAt: admin.database.ServerValue.TIMESTAMP,
      provider: provider,
      amount: amount,
    };
  });

  if (!claim.committed) {
    console.log("Duplicate transaction, skipping credit:", transactionId);
    return;
  }

  // 2. Credit user balance via atomic transaction
  const balanceRef = db.ref(`users/${userId}/totalcoins`);
  await balanceRef.transaction((currentBalance) => {
    return (currentBalance || 0) + amount;
  });

  // 3. Store reward record
  await db.ref(`offerwallRewards/${userId}/${transactionId}`).set({
    transactionId: transactionId,
    provider: provider,
    offerId: offerId,
    amount: amount,
    status: "credited",
    completedAt: admin.database.ServerValue.TIMESTAMP,
    creditedAt: admin.database.ServerValue.TIMESTAMP,
  });

  // 4. Update summary
  const summaryRef = db.ref(`offerwallRewards/${userId}/summary`);
  await summaryRef.transaction((summary) => {
    if (!summary) {
      return { totalEarned: amount, totalTasks: 1, lastRewardAt: now };
    }
    summary.totalEarned = (summary.totalEarned || 0) + amount;
    summary.totalTasks = (summary.totalTasks || 0) + 1;
    summary.lastRewardAt = now;
    return summary;
  });

  // 5. Send push notification to user
  const userSnap = await db.ref(`users/${userId}/fcmToken`).once("value");
  const fcmToken = userSnap.val();

  if (fcmToken) {
    try {
      await messaging.send({
        token: fcmToken,
        data: {
          type: "offerwall_task",
          notificationId: transactionId,
          taskTitle: `${provider} reward credited!`,
          rewardAmount: String(amount),
          deepLink: "offerwall",
        },
      });
    } catch (err) {
      console.error("Failed to notify user:", err.message);
    }
  }

  console.log(`Offerwall reward processed: user=${userId}, provider=${provider}, amount=${amount}`);
}


// ═══════════════════════════════════════════════════════════════
// 9. INACTIVITY LOCK ENFORCEMENT
// Runs every hour, locks users inactive > 48h
// ═══════════════════════════════════════════════════════════════

exports.enforceInactivityLock = functions.pubsub
  .schedule("every 1 hours")
  .onRun(async (context) => {
    const now = Date.now();
    const lockCutoff = now - CONFIG.INACTIVITY_THRESHOLD_MS;
    const warningCutoff = now - CONFIG.INACTIVITY_WARNING_MS;

    try {
      // Find users to lock
      const lockSnapshot = await db.ref("users")
        .orderByChild("activityLock/lastActivityTime")
        .startAt(1) // Only users with activity data
        .endAt(lockCutoff)
        .limitToFirst(CONFIG.MAX_NOTIFICATION_BATCH)
        .once("value");

      if (lockSnapshot.exists()) {
        const updates = {};
        const lockNotifications = [];

        lockSnapshot.forEach((userSnap) => {
          const userId = userSnap.key;
          const isAlreadyLocked = userSnap.child("activityLock/isLocked").val();

          if (isAlreadyLocked) return;

          // Lock the user
          updates[`users/${userId}/activityLock/isLocked`] = true;
          updates[`users/${userId}/activityLock/lockReason`] = "48h_inactivity";
          updates[`users/${userId}/activityLock/lockedAt`] = admin.database.ServerValue.TIMESTAMP;
          updates[`users/${userId}/mining/isMiningActive`] = false;

          const fcmToken = userSnap.child("fcmToken").val();
          if (fcmToken) {
            lockNotifications.push({
              token: fcmToken,
              data: {
                type: "inactivity_lock",
                notificationId: `lock_${userId}_${now}`,
                hoursUntilLock: "0",
                deepLink: "mining_claim",
              },
            });
          }
        });

        if (Object.keys(updates).length > 0) {
          await db.ref().update(updates);
          console.log(`Locked ${Object.keys(updates).length / 4} inactive users`);
        }

        if (lockNotifications.length > 0) {
          const messages = lockNotifications.map((n) => ({ token: n.token, data: n.data }));
          await messaging.sendEach(messages);
        }
      }

      // Find users to warn (36-48h inactive)
      const warnSnapshot = await db.ref("users")
        .orderByChild("activityLock/lastActivityTime")
        .startAt(lockCutoff + 1)
        .endAt(warningCutoff)
        .limitToFirst(CONFIG.MAX_NOTIFICATION_BATCH)
        .once("value");

      if (warnSnapshot.exists()) {
        const warnNotifications = [];

        warnSnapshot.forEach((userSnap) => {
          const userId = userSnap.key;
          const fcmToken = userSnap.child("fcmToken").val();
          const lastActivity = userSnap.child("activityLock/lastActivityTime").val();
          const lastWarning = userSnap.child("lastInactivityWarning").val();

          if (!fcmToken || (lastWarning && now - lastWarning < 12 * 60 * 60 * 1000)) return;

          const hoursLeft = Math.ceil((CONFIG.INACTIVITY_THRESHOLD_MS - (now - lastActivity)) / 3600000);

          warnNotifications.push({
            token: fcmToken,
            userId: userId,
            data: {
              type: "inactivity_lock",
              notificationId: `warn_${userId}_${now}`,
              hoursUntilLock: String(Math.max(1, hoursLeft)),
              deepLink: "mining_claim",
            },
          });
        });

        if (warnNotifications.length > 0) {
          const updates = {};
          warnNotifications.forEach((n) => {
            updates[`users/${n.userId}/lastInactivityWarning`] = now;
          });
          await db.ref().update(updates);

          const messages = warnNotifications.map((n) => ({ token: n.token, data: n.data }));
          await messaging.sendEach(messages);
          console.log(`Sent ${messages.length} inactivity warnings`);
        }
      }

      return null;
    } catch (error) {
      console.error("enforceInactivityLock error:", error);
      return null;
    }
  });


// ═══════════════════════════════════════════════════════════════
// 10. REFERRAL INACTIVE NOTIFICATION
// Runs daily, notifies users about inactive referrals
// ═══════════════════════════════════════════════════════════════

exports.notifyInactiveReferrals = functions.pubsub
  .schedule("every 24 hours")
  .onRun(async (context) => {
    const now = Date.now();
    const inactiveCutoff = now - 24 * 60 * 60 * 1000; // 24h

    try {
      // Process in batches to handle 1M+ users
      let lastKey = null;
      let totalNotified = 0;

      while (true) {
        let query = db.ref("users")
          .orderByKey()
          .limitToFirst(200);

        if (lastKey) {
          query = query.startAfter(lastKey);
        }

        const snapshot = await query.once("value");
        if (!snapshot.exists()) break;

        const notifications = [];

        snapshot.forEach((userSnap) => {
          lastKey = userSnap.key;
          const userId = userSnap.key;
          const fcmToken = userSnap.child("fcmToken").val();
          const referrals = userSnap.child("referrals").val();

          if (!fcmToken || !referrals) return;

          let inactiveCount = 0;
          let firstInactiveName = "";

          Object.entries(referrals).forEach(([refId, refData]) => {
            if (refData && refData.lastMiningTime && refData.lastMiningTime < inactiveCutoff) {
              inactiveCount++;
              if (!firstInactiveName) {
                firstInactiveName = refData.username || "A referral";
              }
            }
          });

          if (inactiveCount > 0) {
            notifications.push({
              token: fcmToken,
              data: {
                type: "referral_inactive",
                notificationId: `ref_inactive_${userId}_${Math.floor(now / 86400000)}`,
                referralName: firstInactiveName,
                inactiveCount: String(inactiveCount),
                deepLink: "referral",
              },
            });
          }
        });

        if (notifications.length > 0) {
          const messages = notifications.map((n) => ({ token: n.token, data: n.data }));
          try {
            const response = await messaging.sendEach(messages);
            totalNotified += response.successCount;
          } catch (err) {
            console.error("Referral notification batch error:", err);
          }
        }

        if (snapshot.numChildren() < 200) break; // Last batch
      }

      console.log(`Referral inactive notifications sent: ${totalNotified}`);
      return null;
    } catch (error) {
      console.error("notifyInactiveReferrals error:", error);
      return null;
    }
  });


// ═══════════════════════════════════════════════════════════════
// 11. FCM TOKEN CLEANUP
// Runs weekly, removes stale tokens
// ═══════════════════════════════════════════════════════════════

exports.cleanupStaleTokens = functions.pubsub
  .schedule("every 168 hours") // Weekly
  .onRun(async (context) => {
    const staleCutoff = Date.now() - 30 * 24 * 60 * 60 * 1000; // 30 days

    try {
      const staleTokens = await firestore.collection("fcmTokens")
        .where("updatedAt", "<", new Date(staleCutoff))
        .limit(500)
        .get();

      const batch = firestore.batch();
      staleTokens.forEach((doc) => {
        batch.delete(doc.ref);
      });
      await batch.commit();

      console.log(`Cleaned up ${staleTokens.size} stale FCM tokens`);
      return null;
    } catch (error) {
      console.error("cleanupStaleTokens error:", error);
      return null;
    }
  });


// ═══════════════════════════════════════════════════════════════
// 12. NEW USER WELCOME NOTIFICATION
// Triggered when a new user registers
// ═══════════════════════════════════════════════════════════════

exports.welcomeNewUser = functions.database
  .ref("users/{userId}/createdAt")
  .onCreate(async (snapshot, context) => {
    const userId = context.params.userId;
    // Live feed: "X joined". Wait briefly so the username/country written with the profile exist.
    await new Promise((resolve) => setTimeout(resolve, 5000));
    const joined = (await db.ref(`users/${userId}`).once("value")).val() || {};
    await require("./economy").helpers.pushFeed("joined", joined, 0);

    // Wait for the FCM token to be registered
    const tokenSnap = await db.ref(`users/${userId}/fcmToken`).once("value");
    const fcmToken = tokenSnap.val();

    if (!fcmToken) return null;

    try {
      await messaging.send({
        token: fcmToken,
        data: {
          type: "custom",
          notificationId: `welcome_${userId}`,
          title: "Welcome to Lynx Network",
          body: "Start your first Cloud Session now and earn LYX!",
          deepLink: "mining_claim",
        },
      });
      console.log(`Welcome notification sent to: ${userId}`);
    } catch (err) {
      console.error("Welcome notification failed:", err.message);
    }

    return null;
  });


// ═══════════════════════════════════════════════════════════════
// 13. INTERVAL INACTIVITY & FOMO NUDGE
// Runs every hour. Targets users inactive >= 24h / 48h / 72h who have
// lastInactivityNotifAt older than 24 hours (max 1 inactivity push/day per user)
// and haven't disabled notifications. Tiered copy per inactivity bucket.

exports.sendInactivityFomoNudge = functions.pubsub
  .schedule("every 1 hours")
  .onRun(async (context) => {
    const now = Date.now();
    const dayMs = 24 * 60 * 60 * 1000;
    const cutoff24h = now - dayMs;
    const cutoff48h = now - 2 * dayMs;
    const cutoff72h = now - 3 * dayMs;
    const notifCutoff = now - dayMs; // max 1 inactivity push per 24h

    try {
      const snapshot = await db.ref("users")
        .orderByChild("lastActiveAt")
        .startAt(1)
        .endAt(cutoff24h)
        .limitToFirst(CONFIG.MAX_NOTIFICATION_BATCH)
        .once("value");

      if (!snapshot.exists()) {
        console.log("No inactive users found for FOMO nudge");
        return null;
      }

      const notifications = [];
      const updates = {};

      snapshot.forEach((userSnap) => {
        const userId = userSnap.key;
        const fcmToken = userSnap.child("fcmToken").val();
        const lastActiveAt = userSnap.child("lastActiveAt").val();
        const lastNotifAt = userSnap.child("lastInactivityNotifAt").val();
        const notificationPrefs = userSnap.child("notificationPrefs").val() || {};
        const sessionSwitch = notificationPrefs.notif_session !== false;

        if (!fcmToken || !sessionSwitch) return;
        if (!lastActiveAt) return;

        if (lastNotifAt && now - lastNotifAt < notifCutoff) return;

        const inactiveHours = Math.floor((now - lastActiveAt) / (60 * 60 * 1000));
        let tier;
        if (inactiveHours >= 72) tier = 72;
        else if (inactiveHours >= 48) tier = 48;
        else tier = 24;

        const updatesForUser = {
          [`users/${userId}/lastInactivityNotifAt`]: now,
        };
        Object.assign(updates, updatesForUser);

        let title, body, deepLink;
        switch (tier) {
          case 24:
            title = "Your session is ready";
            body = "Start a new session to keep your daily bonuses and 10 daily speed boosts going.";
            deepLink = "home";
            break;
          case 48:
            title = "Keep your streak alive";
            body = "Your teammates are earning. Check in now to protect your streak before it resets.";
            deepLink = "home";
            break;
          case 72:
            title = "New season is counting down";
            body = "The current season is ending soon. Claim your unclaimed milestones before the rollover.";
            deepLink = "home";
            break;
        }

        notifications.push({
          token: fcmToken,
          userId: userId,
          data: {
            type: `inactivity_fomo_${tier}h`,
            notificationId: `fomo_${tier}_${userId}_${Math.floor(now / dayMs)}`,
            title: title,
            body: body,
            deepLink: deepLink,
            hoursInactive: String(inactiveHours),
          },
        });
      });

      if (Object.keys(updates).length > 0) {
        await db.ref().update(updates);
      }

      if (notifications.length > 0) {
        const messages = notifications.map((n) => ({ token: n.token, data: n.data }));
        const response = await messaging.sendEach(messages);
        console.log(`Inactivity FOMO nudges sent: ${response.successCount}/${messages.length}`);

        const cleanupPromises = [];
        response.responses.forEach((resp, idx) => {
          if (resp.error && (
            resp.error.code === "messaging/registration-token-not-registered" ||
            resp.error.code === "messaging/invalid-registration-token"
          )) {
            cleanupPromises.push(cleanupInvalidToken(notifications[idx].token));
            cleanupPromises.push(db.ref(`users/${notifications[idx].userId}/fcmToken`).set(null));
          }
        });
        if (cleanupPromises.length > 0) {
          await Promise.all(cleanupPromises);
        }
      }

      console.log(`Processed ${notifications.length} inactivity FOMO nudges`);
      return null;
    } catch (error) {
      console.error("sendInactivityFomoNudge error:", error);
      return null;
    }
  });

// 14. BONUS / MILESTONE ALERT
// Runs daily. Notifies users with unclaimed streak milestones or bonus
// windows ready to claim. Deep-links to home.

exports.sendBonusMilestoneAlert = functions.pubsub
  .schedule("every 24 hours")
  .onRun(async (context) => {
    const now = Date.now();
    const dayMs = 24 * 60 * 60 * 1000;

    try {
      const snapshot = await db.ref("users")
        .limitToFirst(CONFIG.MAX_NOTIFICATION_BATCH)
        .once("value");

      if (!snapshot.exists()) return null;

      const notifications = [];
      const updates = {};

      snapshot.forEach((userSnap) => {
        const userId = userSnap.key;
        const fcmToken = userSnap.child("fcmToken").val();
        const notificationPrefs = userSnap.child("notificationPrefs").val() || {};
        const newsSwitch = notificationPrefs.notif_news !== false;
        const streakCount = userSnap.child("streakCount").val() || 0;
        const streakMilestones = userSnap.child("claimedStreakMilestones").val() || {};

        if (!fcmToken || !newsSwitch) return;

        const milestoneConfig = [
          { days: 7, bonus: 15 }, { days: 14, bonus: 30 }, { days: 21, bonus: 50 },
          { days: 30, bonus: 100 }, { days: 45, bonus: 150 }, { days: 60, bonus: 250 },
          { days: 90, bonus: 500 }, { days: 180, bonus: 1000 }, { days: 365, bonus: 2500 }
        ];

        let unclaimedMilestone = null;
        for (const m of milestoneConfig) {
          if (streakCount >= m.days && !streakMilestones[String(m.days)]) {
            unclaimedMilestone = m;
            break;
          }
        }

        if (unclaimedMilestone) {
          const updatesForUser = {
            [`users/${userId}/lastBonusMilestoneNotif`]: now,
          };
          Object.assign(updates, updatesForUser);

          notifications.push({
            token: fcmToken,
            userId: userId,
            data: {
              type: "bonus_milestone",
              notificationId: `milestone_${unclaimedMilestone.days}_${userId}_${Math.floor(now / dayMs)}`,
              title: "Milestone reward ready",
              body: `You reached a ${unclaimedMilestone.days}-day milestone. Claim your bonus now.`,
              deepLink: "home",
              milestoneDays: String(unclaimedMilestone.days),
              bonusLyx: String(unclaimedMilestone.bonus),
            },
          });
        }
      });

      if (Object.keys(updates).length > 0) {
        await db.ref().update(updates);
      }

      if (notifications.length > 0) {
        const messages = notifications.map((n) => ({ token: n.token, data: n.data }));
        const response = await messaging.sendEach(messages);
        console.log(`Bonus milestone alerts sent: ${response.successCount}/${messages.length}`);

        const cleanupPromises = [];
        response.responses.forEach((resp, idx) => {
          if (resp.error && (
            resp.error.code === "messaging/registration-token-not-registered" ||
            resp.error.code === "messaging/invalid-registration-token"
          )) {
            cleanupPromises.push(cleanupInvalidToken(notifications[idx].token));
            cleanupPromises.push(db.ref(`users/${notifications[idx].userId}/fcmToken`).set(null));
          }
        });
        if (cleanupPromises.length > 0) {
          await Promise.all(cleanupPromises);
        }
      }

      console.log(`Processed ${notifications.length} bonus milestone alerts`);
      return null;
    } catch (error) {
      console.error("sendBonusMilestoneAlert error:", error);
      return null;
    }
  });


// ════════════════════════════════════════════════════════════════
// 15. SERVER-SIDE REFERRAL VERIFICATION (4-Layer Anti-Fake)
// Runs every hour. Enforces:
//   - 3-Day Active Proof (v2ActiveDays >= 3)
//   - 1 Device = 1 Referral Credit (/devices/{deviceId} binding)
//   - Block self-referral (inviterUid == inviteeUid)
//   - Block multiAccountFlag / REJECTED_* accounts
// Only the Cloud Function (admin SDK) may flip status to "verified"
// and credit the invite bonus LYX. Client writes are blocked by RTDB rules.
// ════════════════════════════════════════════════════════════════

const REFERRAL_BONUS_LYX = 500;

exports.verifyReferralsServerSide = functions.pubsub
  .schedule("every 1 hours")
  .onRun(async (context) => {
    const now = Date.now();

    try {
      // Find all users who have referredBy set but not yet reward-paid
      const snapshot = await db.ref("users")
        .orderByChild("referredBy")
        .startAt("")
        .endAt("\uffff")
        .limitToFirst(CONFIG.MAX_NOTIFICATION_BATCH)
        .once("value");

      if (!snapshot.exists()) {
        console.log("No users with referredBy found");
        return null;
      }

      let verifiedCount = 0;

      const userSnaps = [];
      snapshot.forEach((userSnap) => {
        userSnaps.push(userSnap);
      });

      for (const userSnap of userSnaps) {
        const inviteeUid = userSnap.key || "";
        const inviteeData = userSnap;
        if (!inviteeData) continue;

        const referredBy = inviteeData.child("referredBy").val();
        if (!referredBy || referredBy.startsWith("REJECTED_")) continue;

        const alreadyPaid = inviteeData.child("referralVerifiedRewardPaid").val() === true;
        if (alreadyPaid) continue;

        const multiFlag = inviteeData.child("multiAccountFlag").val() === true;
        if (multiFlag) continue;

        // Fraud gate (was enforced only in the app): require a real verified email.
        // emailVerified is server-written (economy.js syncEmailVerified).
        if (inviteeData.child("emailVerified").val() !== true) continue;

        const v2ActiveDays = inviteeData.child("v2ActiveDays").val();
        const activeDays = typeof v2ActiveDays === "number" ? v2ActiveDays : 0;
        if (activeDays < 3) continue;

        // Block self-referral
        if (referredBy === inviteeUid) continue;

        const deviceId = inviteeData.child("deviceId").val();

        // 4-layer device check: device must be bound to this inviteeUid (or free)
        let deviceOk = true;
        if (deviceId) {
          const deviceSnap = await db.ref("devices").child(deviceId).once("value");
          const boundUid = deviceSnap.val();
          if (boundUid && boundUid !== inviteeUid) {
            deviceOk = false;
            // Flag the invitee for multi-account
            await db.ref("users").child(inviteeUid).child("multiAccountFlag").set(true);
            await db.ref("users").child(inviteeUid).child("referredBy").set("REJECTED_MULTI_DEVICE");
          }
        }
        if (!deviceOk) continue;

        // Atomically claim referralVerifiedRewardPaid (prevents double credit)
        const claimRef = db.ref("users").child(inviteeUid).child("referralVerifiedRewardPaid");
        const claimResult = await claimRef.transaction((current) => {
          if (current === true) return; // already claimed
          return true;
        });

        if (!claimResult.committed) continue;

        // Flip status to verified on /user_referrals/{inviterUid}/{inviteeUid}
        const referralRef = db.ref("user_referrals").child(referredBy).child(inviteeUid);
        await referralRef.update({
          status: "verified",
          verifiedAt: admin.database.ServerValue.TIMESTAMP,
          v2ActiveDays: activeDays,
          inviteBonusClaimed: false
        });
        try {
          await require("./economy").helpers.recordContestReferral(referredBy);
        } catch (contestErr) {
          console.error("referral contest record failed:", referredBy, contestErr);
        }

        // Credit 500 LYX to invitee
        await db.ref("users").child(inviteeUid).child("totalcoins").transaction((current) => {
          return (current || 0) + REFERRAL_BONUS_LYX;
        });

        await db.ref("users").child(inviteeUid).child("transactions").push({
          type: "referral_verified",
          amount: REFERRAL_BONUS_LYX,
          timestamp: admin.database.ServerValue.TIMESTAMP,
          description: "Referral milestone completed (3 active days)"
        });

        verifiedCount++;
        try {
          const inv = (await db.ref(`users/${referredBy}`).once("value")).val() || {};
          await require("./economy").helpers.pushFeed("invite", inv, 0);
        } catch (feedErr) {
          console.error("feed invite", feedErr);
        }

        // Inviter reward: claim + credit 500 LYX to inviter.
        // Must claim through the SAME key the app uses
        // (AntiFarmingReferralManager.claimInviterRewardOnce:
        // users/{inviter}/claimedInviterRewards/{invitee}); a separate key here let the
        // server and the app each pay the same inviter +500 for the same invitee.
        const inviterClaimRef = db.ref("users").child(referredBy)
          .child("claimedInviterRewards").child(inviteeUid);
        const inviterClaimResult = await inviterClaimRef.transaction((current) => {
          if (current === true) return;
          return true;
        });
        await referralRef.child("inviterRewardClaimed").set(true);

        if (inviterClaimResult.committed) {
          await db.ref("users").child(referredBy).child("totalcoins").transaction((current) => {
            return (current || 0) + REFERRAL_BONUS_LYX;
          });
          await db.ref("users").child(referredBy).child("referralCount").transaction((current) => {
            return (current || 0) + 1;
          });
          const verifiedTx = await db.ref("users").child(referredBy).child("verifiedReferrals").transaction((current) => {
            return (current || 0) + 1;
          });
          if (verifiedTx.committed) {
            await db.ref("publicProfiles").child(referredBy).child("verifiedReferrals").set(verifiedTx.snapshot.val() || 1);
          }
          await db.ref("users").child(referredBy).child("transactions").push({
            type: "referral_verified",
            amount: REFERRAL_BONUS_LYX,
            timestamp: admin.database.ServerValue.TIMESTAMP,
            description: "Referred friend completed 3 active days!"
          });

          // Notify the inviter that this referral is now verified and the squad
          // boost is locked in, best-effort (missing/invalid token never blocks payout above).
          try {
            const inviterSnap = await db.ref("users").child(referredBy).once("value");
            const inviterToken = inviterSnap.child("fcmToken").val();
            if (inviterToken) {
              const inviteeUsername = inviteeData.child("username").val() || "Your friend";
              await messaging.send({
                token: inviterToken,
                data: {
                  type: "referral_verified",
                  notificationId: `referral_verified_${referredBy}_${inviteeUid}`,
                  inviteeUsername: String(inviteeUsername),
                  deepLink: "referral",
                },
                notification: {
                  title: "Squad Boost Locked In",
                  body: `@${inviteeUsername} is now Verified — your +5% Squad Boost is locked in!`,
                },
              });
            }
          } catch (notifyErr) {
            console.error("referral_verified notify error:", referredBy, notifyErr);
          }
        }
      }

      console.log(`Server-side verification complete: ${verifiedCount} referrals verified`);
      return null;
    } catch (error) {
      console.error("verifyReferralsServerSide error:", error);
      return null;
    }
  });


// ═══════════════════════════════════════════════════════════════
// 16. INSTANT REFERRAL-JOIN HIGHLIGHT & PUSH
// Triggered the moment a new referral record is created at
// /user_referrals/{inviterUid}/{inviteeUid} (ReferralVerificationManager.java's
// write path). Appends a `seen:false` entry to the inviter's
// /users/{inviterUid}/recentReferralJoins for the in-app highlight banner, and
// sends one immediate FCM push. LYX is a closed-loop in-app points balance.
// ═══════════════════════════════════════════════════════════════

exports.onReferralCreated = functions.database
  .ref("/user_referrals/{inviterUid}/{inviteeUid}")
  .onCreate(async (snapshot, context) => {
    const { inviterUid, inviteeUid } = context.params;

    try {
      const inviteeSnap = await db.ref("users").child(inviteeUid).once("value");
      const inviteeUsername = inviteeSnap.child("username").val()
        || inviteeSnap.child("displayName").val()
        || "A new pioneer";

      await db.ref("users").child(inviterUid).child("recentReferralJoins").push({
        inviteeUid,
        inviteeUsername: String(inviteeUsername),
        joinedAt: admin.database.ServerValue.TIMESTAMP,
        seen: false,
      });

      const inviterSnap = await db.ref("users").child(inviterUid).once("value");
      const inviterToken = inviterSnap.child("fcmToken").val();
      if (inviterToken) {
        await messaging.send({
          token: inviterToken,
          data: {
            type: "referral_joined",
            notificationId: `referral_joined_${inviterUid}_${inviteeUid}`,
            inviteeUsername: String(inviteeUsername),
            deepLink: "referral",
          },
          notification: {
            title: "New Squad Member Joined",
            body: `${inviteeUsername} joined your Lynx Squad! Invite more friends before the next rate halving.`,
          },
        });
      }
      return null;
    } catch (error) {
      console.error("onReferralCreated error:", inviterUid, inviteeUid, error);
      return null;
    }
  });


// ════════════════════════════════════════════════════════════════
// 16. MONTHLY SQUAD STANDINGS UPDATER
// Runs daily. Computes current season ID, aggregates verified invites +
// LYX contribution per user, writes ranked entries to
// /monthly_squad_standings/{seasonId}/{uid}. Client reads only.
// ════════════════════════════════════════════════════════════════

function getCurrentSeasonId() {
  const now = new Date();
  return now.getUTCFullYear() + "-" + String(now.getUTCMonth() + 1).padStart(2, "0");
}

exports.updateMonthlySquadStandings = functions
  .runWith({ timeoutSeconds: 300, memory: "512MB" })
  .pubsub.schedule("every 6 hours")
  .onRun(() => runMonthlySquadStandings());

// Admin-only manual run: write /adminTasks/squadStandings (clients have no access there).
exports.onSquadStandingsTask = functions
  .runWith({ timeoutSeconds: 300, memory: "512MB" })
  .database.ref("/adminTasks/squadStandings")
  .onCreate(() => runMonthlySquadStandings());

async function runMonthlySquadStandings() {
    const seasonId = getCurrentSeasonId();
    const now = Date.now();
    const d = new Date(now);
    const monthStart = Date.UTC(d.getUTCFullYear(), d.getUTCMonth(), 1);

    try {
      // Every inviter (user_referrals/{inviterUid}/{inviteeUid}) + verified active referrals from /users
      const [allRefsSnap, usersSnap] = await Promise.all([
        db.ref("user_referrals").once("value"),
        db.ref("users").orderByChild("referredBy").startAt("").endAt("\uffff").once("value"),
      ]);
      const allRefs = allRefsSnap.val() || {};
      const activeVerifiedByInviter = {};
      usersSnap.forEach((c) => {
        const u = c.val();
        if (!u || u.multiAccountFlag === true || u.isBanned === true) return;
        const inv = u.referredBy;
        if (typeof inv !== "string" || !inv || inv.startsWith("REJECTED_") || inv === c.key) return;
        const verified = u.referralVerified === true || u.referralStatus === "verified" || Number(u.v2ActiveDays) >= 3;
        const lastMs = Math.max(Number(u.lastActiveAt) || 0, Number(u.lastActive) || 0, Number(u.sessionStartAt) || 0);
        if (verified && lastMs >= monthStart) {
          activeVerifiedByInviter[inv] = (activeVerifiedByInviter[inv] || 0) + 1;
        }
      });

      const inviterUids = new Set([...Object.keys(allRefs), ...Object.keys(activeVerifiedByInviter)]);
      const standings = [];

      for (const uid of inviterUids) {
        const invitees = allRefs[uid] || {};
        let verifiedInvites = 0;
        for (const r of Object.values(invitees)) {
          // Invites verified this month (verifyReferralsServerSide stamps verifiedAt).
          if (r && r.status === "verified" && Number(r.verifiedAt) >= monthStart) verifiedInvites++;
        }
        if (verifiedInvites === 0 && activeVerifiedByInviter[uid]) {
          verifiedInvites = activeVerifiedByInviter[uid];
        }

        // LYX the squad brought in this month: mining commissions (economy.js afterSettle).
        let lyxContribution = 0;
        const comm = (await db.ref(`users/${uid}/commissions`)
          .orderByChild("timestamp").startAt(monthStart).once("value")).val() || {};
        for (const c of Object.values(comm)) lyxContribution += Number(c && c.amount) || 0;
        lyxContribution = Math.round(lyxContribution * 100) / 100;

        if (verifiedInvites === 0 && lyxContribution === 0) continue;
        standings.push({ uid, verifiedInvites, lyxContribution });
      }

      standings.sort((a, b) => (b.verifiedInvites - a.verifiedInvites) || (b.lyxContribution - a.lyxContribution));
      const top = standings.slice(0, 100);

      const profiles = await Promise.all(top.map((e) => db.ref(`publicProfiles/${e.uid}/username`).once("value")));
      const month = {};
      top.forEach((e, idx) => {
        month[e.uid] = {
          username: profiles[idx].val() || "Lynx Node",
          verifiedInvites: e.verifiedInvites,
          lyxContribution: e.lyxContribution,
          rank: idx + 1,
          updatedAt: now,
        };
      });

      // set() replaces the month, dropping stale rows from earlier runs.
      await db.ref(`monthly_squad_standings/${seasonId}`).set(month);
      console.log(`Monthly squad standings ${seasonId}: ${top.length} of ${standings.length} ranked`);
      return null;
    } catch (error) {
      console.error("updateMonthlySquadStandings error:", error);
      return null;
    }
}

// UTILITY: Clean up invalid FCM token
// ═══════════════════════════════════════════════════════════════

async function cleanupInvalidToken(token) {
  try {
    // Find and remove the token from Firestore
    const tokenDocs = await firestore.collection("fcmTokens")
      .where("token", "==", token)
      .get();

    const batch = firestore.batch();
    tokenDocs.forEach((doc) => {
      batch.update(doc.ref, { token: null, invalidatedAt: admin.firestore.FieldValue.serverTimestamp() });
    });
    await batch.commit();

    console.log("Cleaned up invalid FCM token");
  } catch (err) {
    console.error("Token cleanup error:", err);
  }
}


// ═══════════════════════════════════════════════════════════════
// 12. SQUAD PING — 1-tap nudge to one specific idle teammate
// Triggered when a user taps "Ping" next to a specific idle squad member
// (writes /ping_requests/{inviterUid}/{targetUid}). The client has already
// determined targetUid is idle (ReferralFragment's activeList/inactiveList)
// and already enforced its own 24h-per-target cooldown via the atomic write
// to /users/{inviterUid}/pingCooldowns/{targetUid} in the SAME update - that
// field's own .validate rule in database.rules.json is the real cooldown
// gate, so this function doesn't need to re-check it.
// ═══════════════════════════════════════════════════════════════

exports.onSquadPingRequest = functions.database
  .ref("/ping_requests/{inviterUid}/{targetUid}")
  .onCreate(async (snapshot, context) => {
    const { inviterUid, targetUid } = context.params;

    try {
      const inviterSnap = await db.ref("users").child(inviterUid).get();
      const inviterName = inviterSnap.child("username").val()
        || inviterSnap.child("displayName").val()
        || "Your Squad Leader";

      const targetSnap = await db.ref("users").child(targetUid).get();
      if (!targetSnap.exists()) {
        console.log(`Squad ping: target ${targetUid} not found`);
        return null;
      }
      const token = targetSnap.child("fcmToken").val();
      if (!token) {
        console.log(`Squad ping: no fcmToken for target ${targetUid}`);
        return null;
      }

      const message = `Your Squad Leader ${inviterName} pinged you — tap to start your 24h session so your team keeps its +5% boost!`;

      await messaging.send({
        token: token,
        data: {
          type: "squad_ping",
          notificationId: `squad_ping_${inviterUid}_${targetUid}_${Date.now()}`,
          message: message,
          inviterName: String(inviterName),
          deepLink: "referral",
        },
        notification: {
          title: `${inviterName} is nudging you`,
          body: message,
        },
      });
      console.log(`Squad ping sent: ${inviterUid} -> ${targetUid}`);
      return null;
    } catch (error) {
      console.error("onSquadPingRequest error:", inviterUid, targetUid, error);
      return null;
    }
  });

// ═══════════════════════════════════════════════════════════════
// 18. DAILY DOUBLING STREAK (Callable)
// Server-authoritative streak claim: 5 -> 10 -> 20 -> 40 -> 80 -> ... LYX, doubling every
// consecutive claim with no upper cap - an active user's reward keeps growing the longer the
// streak runs - resetting to 5 if > 48h pass without claiming.
// Device clock is never trusted - serverNow = Date.now() inside this function, and the
// cooldown/doubling/reset decision plus the totalcoins credit all happen in one atomic
// RTDB transaction on /users/{uid}.
// ═══════════════════════════════════════════════════════════════

const STREAK_COOLDOWN_MS = 20 * 60 * 60 * 1000; // 20 hours
const STREAK_RESET_MS = 48 * 60 * 60 * 1000;    // 48 hours
const STREAK_START_LYX = 5;
const STREAK_MAX_LYX = 320;                     // doubling ladder caps here
const nextStreakReward = (reward) => Math.min(reward * 2, STREAK_MAX_LYX);

exports.claimDailyStreak = functions.https.onCall(async (data, context) => {
  if (!context.auth) {
    throw new functions.https.HttpsError("unauthenticated", "Sign in required to claim the daily streak.");
  }
  const uid = context.auth.uid;
  const serverNow = Date.now();
  const result = { status: null, reward: 0, currentStreak: 0, newStreak: 0, nextReward: 0, nextClaimAt: 0, expiresAt: 0 };

  try {
    const userRef = db.ref(`users/${uid}`);
    const existingSnap = await userRef.once("value");
    if (!existingSnap.exists()) {
      result.status = "COOLDOWN";
      return result;
    }

    const txResult = await userRef.transaction((user) => {
      // RTDB invokes transaction() with null on the first optimistic pass when uncached;
      // returning {} lets the SDK fetch the real server node and re-run with actual data.
      if (user === null) {
        return {};
      }

      const lastClaimAt = user.lastStreakClaimAt || 0;
      const lastReward = user.lastStreakReward || STREAK_START_LYX;
      const currentStreak = user.streakCount || 0;
      const elapsedMs = serverNow - lastClaimAt;

      if (lastClaimAt > 0 && elapsedMs < STREAK_COOLDOWN_MS) {
        result.status = "COOLDOWN";
        result.currentStreak = currentStreak;
        result.nextReward = nextStreakReward(lastReward);
        result.nextClaimAt = lastClaimAt + STREAK_COOLDOWN_MS;
        return undefined; // abort - no write, nothing earned early
      }

      let newStreak;
      let reward;
      // Streak freeze (bought in the shop): each one covers one extra missed day.
      const freezes = Number(user.streakFreezes) || 0;
      const missedDays = lastClaimAt > 0 && elapsedMs > STREAK_RESET_MS
        ? Math.ceil((elapsedMs - STREAK_RESET_MS) / (24 * 60 * 60 * 1000)) : 0;
      const useFreeze = missedDays > 0 && currentStreak > 0 && missedDays <= freezes;
      if (useFreeze) {
        user.streakFreezes = freezes - missedDays;
        result.freezesUsed = missedDays;
      }
      if (lastClaimAt > 0 && (elapsedMs <= STREAK_RESET_MS || useFreeze)) {
        newStreak = currentStreak + 1;
        reward = nextStreakReward(lastReward);
      } else {
        newStreak = 1;
        reward = STREAK_START_LYX;
      }

      // The streak pays only while today's 24h mining session is running, so the streak is a
      // reward for mining, not a stand-alone button. Aborting also undoes any freeze use above.
      const sessionOn = user.isSessionActive === true && (user.sessionEndAt || 0) > serverNow
        && (user.sessionStartAt || 0) > (user.lastSettledSessionStartTime || 0);
      if (!sessionOn) {
        result.status = "NEED_SESSION";
        result.currentStreak = currentStreak;
        result.nextReward = reward;
        return undefined;
      }

      user.totalcoins = (user.totalcoins || 0) + reward;
      user.seasonCoins = (user.seasonCoins || 0) + reward;
      user.streakCount = newStreak;
      user.lastStreakReward = reward;
      user.lastStreakClaimAt = serverNow;
      // Re-arm the ad-bonus guard for the new claim (see claimDailyStreakAdBonus below).
      user.streakAdBonusClaimed = false;

      result.status = "CLAIMED";
      result.reward = reward;
      result.newStreak = newStreak;
      result.nextReward = nextStreakReward(reward);
      result.nextClaimAt = serverNow + STREAK_COOLDOWN_MS;
      result.expiresAt = serverNow + STREAK_RESET_MS;
      return user;
    });

    if (result.status === "CLAIMED" && [3, 7, 14, 30, 50, 100, 200, 365].includes(result.newStreak)) {
      const after = txResult.snapshot && txResult.snapshot.val();
      await require("./economy").helpers.pushFeed("streak", after || {}, result.newStreak);
    }

    if (!txResult.committed && result.status === null) {
      // Transaction aborted for a reason other than our own COOLDOWN return (e.g. a
      // concurrent retry on another device landed first) - re-read once to report accurate
      // state instead of a misleading generic error.
      const snap = await db.ref(`users/${uid}`).once("value");
      const u = snap.val() || {};
      result.status = "COOLDOWN";
      result.currentStreak = u.streakCount || 0;
      result.nextReward = nextStreakReward(u.lastStreakReward || STREAK_START_LYX);
      result.nextClaimAt = (u.lastStreakClaimAt || 0) + STREAK_COOLDOWN_MS;
    }

    return result;
  } catch (error) {
    console.error("claimDailyStreak error:", uid, error);
    throw new functions.https.HttpsError("internal", "Could not claim streak - please try again.");
  }
});

// ═══════════════════════════════════════════════════════════════
// 19. DAILY STREAK AD BONUS (Callable)
// Optional "Watch Ad to 2x Today's Claim" follow-up, called only from
// AdManager.RewardedPlacementType.DAILY_STREAK_2X's onRewardEarned - never on ad load,
// show, or early-dismiss. A separate call from claimDailyStreak because it happens after
// the primary claim already resolved; streakAdBonusClaimed (re-armed to false by every
// fresh claimDailyStreak success) guards it to once per claimed day.
// ═══════════════════════════════════════════════════════════════

exports.claimDailyStreakAdBonus = functions.https.onCall(async (data, context) => {
  if (!context.auth) {
    throw new functions.https.HttpsError("unauthenticated", "Sign in required.");
  }
  const uid = context.auth.uid;
  const result = { status: null, bonus: 0 };

  try {
    const userRef = db.ref(`users/${uid}`);
    const existingSnap = await userRef.once("value");
    if (!existingSnap.exists()) {
      return { status: "ALREADY_CLAIMED", bonus: 0 };
    }

    await userRef.transaction((user) => {
      if (user === null) return {};
      if (user.streakAdBonusClaimed === true || !user.lastStreakReward) {
        result.status = "ALREADY_CLAIMED";
        return undefined;
      }

      const bonus = user.lastStreakReward;
      user.totalcoins = (user.totalcoins || 0) + bonus;
      user.seasonCoins = (user.seasonCoins || 0) + bonus;
      user.streakAdBonusClaimed = true;

      result.status = "CLAIMED";
      result.bonus = bonus;
      return user;
    });

    if (result.status === null) {
      result.status = "ALREADY_CLAIMED";
    }
    return result;
  } catch (error) {
    console.error("claimDailyStreakAdBonus error:", uid, error);
    throw new functions.https.HttpsError("internal", "Could not claim ad bonus - please try again.");
  }
});

// ═══════════════════════════════════════════════════════════════
// 20. SEASON LEADERBOARD SNAPSHOT (Scheduled every 5 minutes)
// Populates /leaderboards/current used by LeaderBoardActivity
// ═══════════════════════════════════════════════════════════════

exports.cacheSeasonLeaderboard = functions
  .runWith({ timeoutSeconds: 120, memory: "256MB" })
  .pubsub.schedule("every 5 minutes")
  .onRun(async () => {
    const snapshot = await db.ref("/users").orderByChild("seasonCoins").limitToLast(5000).once("value");
    const users = snapshot.val() || {};

    const rows = Object.keys(users).map((uid) => ({
      uid,
      username: users[uid].username || "Lynx Node",
      coins: Number(users[uid].seasonCoins) || 0,
    }));

    rows.sort((a, b) => b.coins - a.coins);

    const top100 = rows.slice(0, 100).map((r, i) => ({
      rank: i + 1,
      uid: r.uid,
      username: r.username,
      coins: r.coins,
    }));

    const total = rows.length;
    const buckets = {};
    for (let i = 0; i < top100.length; i++) {
      const pct = total > 1 ? Math.round((1 - i / total) * 100) : 100;
      buckets[String(top100[i].uid)] = pct;
    }

    const season = "current";
    await db.ref(`/leaderboards/${season}`).update({
      season,
      updatedAt: admin.database.ServerValue.TIMESTAMP,
      total,
      top100,
      buckets,
    });
    return null;
  });



// ═══════════════════════════════════════════════════════════════
// SERVER-AUTHORITATIVE ECONOMY (economy.js): every LYX balance change.
// ═══════════════════════════════════════════════════════════════
const economy = require("./economy");
for (const [name, fn] of Object.entries(economy)) {
  if (name !== "helpers") exports[name] = fn;
}
Object.assign(exports, require("./winback"));
