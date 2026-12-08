/**
 * Every push the server sends goes through here so it is marked high priority.
 *
 * All our messages are data-only (the app builds the notification in
 * LynxFirebaseMessagingService). FCM sends data-only messages at normal priority by
 * default, and Android (Doze, and Xiaomi/Oppo/Vivo battery savers in particular) holds
 * normal-priority messages until the app is next opened, so notifications only showed
 * up when the user opened the app. High priority wakes the app to show them right away.
 * Every message here ends in a visible notification, which FCM requires to keep high
 * priority from being downgraded.
 */
const admin = require("firebase-admin");

const TTL_MS = 24 * 60 * 60 * 1000; // stale reminders are pointless after a day

function highPriority(msg) {
  if (!msg || typeof msg !== "object") return msg;
  const android = Object.assign({priority: "high", ttl: TTL_MS}, msg.android || {});
  return Object.assign({}, msg, {android});
}

function send(msg) {
  return admin.messaging().send(highPriority(msg));
}

function sendEach(msgs) {
  return admin.messaging().sendEach((msgs || []).map(highPriority));
}

module.exports = {send, sendEach, highPriority};
