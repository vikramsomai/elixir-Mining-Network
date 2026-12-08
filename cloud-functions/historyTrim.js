/**
 * Keeps the per-user history lists (users/{uid}/ledger, commissions, recentReferralJoins,
 * notifications) from growing forever. Every read of users/{uid} downloads these lists, so
 * their size multiplies the cost of every such read.
 *
 * Entries are keyed by RTDB push IDs, whose first 8 characters encode the creation time.
 * That lets a query select "everything older than T" by key, without reading what is kept.
 *
 * Used by economy.js / index.js (on each write) and scripts/trim_user_history.js (one-time).
 */
const PUSH_CHARS = "-0123456789ABCDEFGHIJKLMNOPQRSTUVWXYZ_abcdefghijklmnopqrstuvwxyz";
const PUSH_KEY = /^[-0-9A-Za-z_]{20}$/;
const DAY = 24 * 60 * 60 * 1000;

/**
 * What each list keeps. Chosen from what the app and functions actually read:
 *  - ledger: Ledger screen shows the newest 50; getEngagement sums the last 14 days.
 *  - commissions: squad standings sum the current month (previous kept for the boundary).
 *  - recentReferralJoins: Home/Squad highlight banner and the Wallet "recent" rows.
 *  - notifications: Notifications screen shows the newest 50.
 */
const POLICY = {
  ledger: {days: 15, keepMin: 50},
  recentReferralJoins: {days: 30, keepMin: 10},
  notifications: {days: 30, keepMax: 50},
};

/** The 8-character push-ID prefix for a time: keys below it were created before `ms`. */
function pushKeyPrefix(ms) {
  let t = Math.max(0, Math.floor(ms));
  let s = "";
  for (let i = 0; i < 8; i++) {
    s = PUSH_CHARS.charAt(t % 64) + s;
    t = Math.floor(t / 64);
  }
  return s;
}

/** Start of the previous UTC month (commissions are kept from here on). */
function commissionsCutoff(now) {
  const d = new Date(now);
  return Date.UTC(d.getUTCFullYear(), d.getUTCMonth() - 1, 1);
}

function firstKey(snap) {
  let k = null;
  snap.forEach((c) => {
    if (k === null) k = c.key;
  });
  return k;
}

/**
 * Deletes entries of `ref` (a push-keyed list) created before `cutoffMs`.
 *  - keepMin: never leave fewer than the newest N entries (older ones are kept if needed).
 *  - keepMax: also delete everything beyond the newest N entries.
 *  - slackMs: skip unless something is older than cutoff - slack, so a busy list is trimmed
 *    about once per `slack` instead of on every write.
 *  - dryRun / onDrop(snapshot): report what would go (onDrop sees each dropped entry).
 * Only push-ID keys are ever deleted. Returns the number of entries deleted (or found).
 */
async function trimHistory(ref, {cutoffMs, keepMin = 0, keepMax = 0, slackMs = 0, dryRun = false, onDrop} = {}) {
  let boundary = pushKeyPrefix(cutoffMs);

  if (!keepMax) {
    // Cheap probe (at most one entry): nothing old enough means nothing to do.
    const probe = await ref.orderByKey().endBefore(pushKeyPrefix(cutoffMs - slackMs)).limitToFirst(1).once("value");
    if (!probe.exists()) return 0;
  }
  const keep = keepMin || keepMax;
  if (keep > 0) {
    const newest = await ref.orderByKey().limitToLast(keep).once("value");
    const oldestKept = firstKey(newest);
    if (keepMin) {
      if (newest.numChildren() < keepMin) return 0; // fewer than keepMin in total: keep all
      if (oldestKept < boundary) boundary = oldestKept;
    } else if (newest.numChildren() >= keepMax && oldestKept > boundary) {
      boundary = oldestKept;
    }
  }

  let dropped = 0;
  for (;;) {
    let q = ref.orderByKey().endBefore(boundary);
    if (!dryRun) q = q.limitToFirst(500);
    const page = await q.once("value");
    const updates = {};
    page.forEach((c) => {
      if (!PUSH_KEY.test(c.key)) return;
      if (onDrop) onDrop(c);
      updates[c.key] = null;
    });
    const n = Object.keys(updates).length;
    dropped += n;
    if (dryRun) return dropped; // dry run: counted everything in one unpaged read
    if (n) await ref.update(updates);
    if (page.numChildren() < 500 || n === 0) return dropped;
  }
}

module.exports = {POLICY, DAY, pushKeyPrefix, commissionsCutoff, trimHistory};
