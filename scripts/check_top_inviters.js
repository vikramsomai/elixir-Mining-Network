/**
 * Read-Only Top Verified Active Inviter Check
 *
 * Strictly read-only: performs ZERO writes to Firebase RTDB and redacts
 * sensitive user fields (no emails, tokens, or device IDs printed).
 */
const fs = require('fs');
const path = require('path');
const { initializeApp, cert } = require('firebase-admin/app');
const { getDatabase } = require('firebase-admin/database');

const serviceAccountPath = path.join(__dirname, 'firebase-service.json');
if (!fs.existsSync(serviceAccountPath)) {
  console.error('Missing scripts/firebase-service.json');
  process.exit(1);
}

initializeApp({
  credential: cert(require(serviceAccountPath)),
  databaseURL: 'https://elixir-mining-app-default-rtdb.firebaseio.com',
});

const db = getDatabase();
const DAY_MS = 24 * 60 * 60 * 1000;

function num(v) {
  return typeof v === 'number' && Number.isFinite(v) ? v : 0;
}

function isVerifiedReferral(u) {
  if (!u) return false;
  if (u.multiAccountFlag === true || u.isBanned === true) return false;
  if (typeof u.referredBy === 'string' && u.referredBy.startsWith('REJECTED_')) return false;
  return u.referralVerified === true || u.referralStatus === 'verified' || num(u.v2ActiveDays) >= 3;
}

async function main() {
  const now = Date.now();
  const weekAgo = now - 7 * DAY_MS;

  const usersSnap = await db.ref('users').once('value');
  const users = usersSnap.val() || {};

  // Track deviceId -> count to flag duplicate-device clusters
  const deviceCounts = new Map();
  for (const uid of Object.keys(users)) {
    const dev = users[uid] && users[uid].deviceId;
    if (typeof dev === 'string' && dev.trim()) {
      const k = dev.trim();
      deviceCounts.set(k, (deviceCounts.get(k) || 0) + 1);
    }
  }

  const stats = new Map();
  for (const inviteeUid of Object.keys(users)) {
    const u = users[inviteeUid];
    if (!u) continue;
    const inviterUid = u.referredBy;
    if (typeof inviterUid !== 'string' || !inviterUid || inviterUid.startsWith('REJECTED_')) continue;
    if (inviterUid === inviteeUid) continue; // self-referral guard

    if (!stats.has(inviterUid)) {
      stats.set(inviterUid, {
        verifiedActive: 0,
        verifiedTotal: 0,
        activeThisWeek: 0,
        flaggedOrRejected: 0,
        totalLinked: 0,
      });
    }
    const row = stats.get(inviterUid);
    row.totalLinked++;

    const dev = typeof u.deviceId === 'string' ? u.deviceId.trim() : '';
    const sharedDevice = dev && (deviceCounts.get(dev) || 0) > 1;
    const flagged = u.multiAccountFlag === true || u.isBanned === true || sharedDevice;
    if (flagged) {
      row.flaggedOrRejected++;
      continue;
    }

    const verified = isVerifiedReferral(u);
    const hasSessionActivity = num(u.v2ActiveDays) > 0 || num(u.sessionStartAt) > 0;
    const lastSeen = Math.max(num(u.lastActiveAt), num(u.lastActive), num(u.sessionStartAt));
    const activeWeek = lastSeen >= weekAgo;

    if (verified) row.verifiedTotal++;
    if (verified && hasSessionActivity) row.verifiedActive++;
    if (verified && activeWeek) row.activeThisWeek++;
  }

  const ranked = [];
  for (const [inviterUid, s] of stats.entries()) {
    const inviter = users[inviterUid];
    if (!inviter) continue;
    if (inviter.multiAccountFlag === true || inviter.isBanned === true) continue;
    const lastActiveMs = Math.max(num(inviter.lastActiveAt), num(inviter.lastActive), num(inviter.sessionStartAt));
    ranked.push({
      uid: inviterUid,
      username: inviter.username || inviter.displayName || 'Lynx Pioneer',
      emailVerified: inviter.emailVerified === true,
      storedVerifiedReferrals: num(inviter.verifiedReferrals),
      verifiedActive: s.verifiedActive,
      activeThisWeek: s.activeThisWeek,
      totalLinked: s.totalLinked,
      flaggedExcluded: s.flaggedOrRejected,
      lastActive: lastActiveMs > 0 ? new Date(lastActiveMs).toISOString() : 'unknown',
    });
  }

  ranked.sort((a, b) =>
    (b.verifiedActive - a.verifiedActive)
    || (b.activeThisWeek - a.activeThisWeek)
    || (b.storedVerifiedReferrals - a.storedVerifiedReferrals)
  );

  console.log('Top 15 Verified Active Inviters (Read-Only Audit):');
  console.table(ranked.slice(0, 15));
  process.exit(0);
}

main().catch((err) => {
  console.error('Read-only audit failed:', err.message);
  process.exit(1);
});
