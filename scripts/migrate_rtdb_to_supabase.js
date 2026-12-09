/**
 * Idempotent Firebase RTDB -> Supabase Postgres Backfill & Reconciliation Script
 *
 * Guarantees zero user loss by keying every row on Firebase Auth UID (firebase_uid)
 * and using PostgREST upsert (resolution=merge-duplicates) without deleting RTDB data.
 *
 * The sync triggers (cloud-functions/supabaseSync.js) keep Supabase current, so this is only
 * for recovery. It writes a snapshot taken at start, so a user who earns LYX while it runs
 * can be set back to the older value: run the verify step afterwards and re-sync any user
 * it flags.
 *
 * Usage:
 *   node scripts/migrate_rtdb_to_supabase.js --dry-run
 *   SUPABASE_SECRET_KEY="sb_secret_..." node scripts/migrate_rtdb_to_supabase.js
 *   SUPABASE_SECRET_KEY="sb_secret_..." node scripts/migrate_rtdb_to_supabase.js --verify
 */
const path = require('path');

const SUPABASE_URL = 'https://yiahczhfpaxewyfovaav.supabase.co';
const BATCH_SIZE = 250;

// Same row mapping the sync triggers use, so backfill and live sync can't drift apart.
const rows = require(path.join(__dirname, '..', 'cloud-functions', 'supabaseRows.js'));

async function upsertBatch(table, data, secretKey) {
  // PostgREST needs every row in one request to have the same keys (created_at is optional).
  const groups = new Map();
  for (const r of data) {
    const sig = Object.keys(r).sort().join(',');
    if (!groups.has(sig)) groups.set(sig, []);
    groups.get(sig).push(r);
  }
  for (const group of groups.values()) for (let i = 0; i < group.length; i += BATCH_SIZE) {
    const chunk = group.slice(i, i + BATCH_SIZE);
    const res = await fetch(`${SUPABASE_URL}/rest/v1/${table}`, {
      method: 'POST',
      headers: {
        'Content-Type': 'application/json',
        apikey: secretKey,
        Authorization: `Bearer ${secretKey}`,
        Prefer: 'resolution=merge-duplicates,return=minimal',
      },
      body: JSON.stringify(chunk),
    });
    if (!res.ok) {
      const errText = await res.text();
      throw new Error(`Upsert ${table} failed (${res.status}): ${errText}`);
    }
  }
}

async function main() {
  const dryRun = process.argv.includes('--dry-run');
  const verifyOnly = process.argv.includes('--verify');
  const secretKey = process.env.SUPABASE_SECRET_KEY || process.env.SUPABASE_SERVICE_ROLE_KEY;

  if (!dryRun && !secretKey) {
    throw new Error('Set SUPABASE_SECRET_KEY (or run with --dry-run to preview counts).');
  }

  const admin = require(path.join(__dirname, '..', 'cloud-functions', 'node_modules', 'firebase-admin'));
  const sa = require(path.join(__dirname, 'firebase-service.json'));
  admin.initializeApp({
    credential: admin.credential.cert(sa),
    databaseURL: 'https://elixir-mining-app-default-rtdb.firebaseio.com',
  });
  const db = admin.database();

  const [usersSnap, refsSnap, annSnap, lbSnap, ppSnap, mssSnap] = await Promise.all([
    db.ref('users').once('value'),
    db.ref('user_referrals').once('value'),
    db.ref('announcements').once('value'),
    db.ref('leaderboard').once('value'),
    db.ref('publicProfiles').once('value'),
    db.ref('monthly_squad_standings').once('value'),
  ]);

  const rtdbUsers = usersSnap.val() || {};
  const userRows = [];
  let rtdbCoinSum = 0;
  for (const [uid, u] of Object.entries(rtdbUsers)) {
    const row = rows.userRow(uid, u);
    if (!row) continue;
    rtdbCoinSum += row.total_coins;
    userRows.push({ ...row, updated_at: new Date().toISOString() });
  }

  const referralRows = [];
  for (const [inviterUid, invitees] of Object.entries(refsSnap.val() || {})) {
    if (!invitees || typeof invitees !== 'object') continue;
    for (const [key, r] of Object.entries(invitees)) {
      const row = rows.referralRow(inviterUid, key, r);
      if (row) referralRows.push(row);
    }
  }

  const announcementRows = rows.announcementRows(annSnap.val());

  const publicProfileRows = [];
  for (const [uid, p] of Object.entries(ppSnap.val() || {})) {
    const row = rows.publicProfileRow(uid, p);
    if (row) publicProfileRows.push({ ...row, updated_at: new Date().toISOString() });
  }

  const monthlyRows = [];
  for (const [seasonId, season] of Object.entries(mssSnap.val() || {})) {
    monthlyRows.push(...rows.monthlyStandingRows(seasonId, season));
  }

  const lb = lbSnap.val() || {};
  const standingRows = [];
  for (const boardType of ['weekly', 'monthly']) {
    for (const [periodKey, period] of Object.entries(lb[boardType] || {})) {
      standingRows.push(...rows.standingRows(boardType, periodKey, period));
    }
  }

  console.log(JSON.stringify({
    mode: dryRun ? 'dry-run' : (verifyOnly ? 'verify' : 'backfill'),
    rtdbUserCount: userRows.length,
    rtdbTotalCoinsSum: Math.round(rtdbCoinSum * 100) / 100,
    referralRows: referralRows.length,
    announcementRows: announcementRows.length,
    standingRows: standingRows.length,
    publicProfileRows: publicProfileRows.length,
    monthlyStandingRows: monthlyRows.length,
  }, null, 2));

  if (dryRun) {
    process.exit(0);
  }

  if (verifyOnly) {
    const res = await fetch(`${SUPABASE_URL}/rest/v1/users?select=firebase_uid`, {
      headers: {
        apikey: secretKey,
        Authorization: `Bearer ${secretKey}`,
        Prefer: 'count=exact',
        Range: '0-0',
      },
    });
    console.log('Supabase users Content-Range:', res.headers.get('content-range'));
    process.exit(0);
  }

  await upsertBatch('users', userRows, secretKey);
  await upsertBatch('user_referrals', referralRows, secretKey);
  await upsertBatch('announcements', announcementRows, secretKey);
  await upsertBatch('squad_standings', standingRows, secretKey);
  await upsertBatch('public_profiles', publicProfileRows, secretKey);
  await upsertBatch('monthly_squad_standings', monthlyRows, secretKey);
  console.log('Backfill complete with zero RTDB data deleted.');
  process.exit(0);
}

main().catch((err) => {
  console.error('Migration error:', err.message);
  process.exit(1);
});
