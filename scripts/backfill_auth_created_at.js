/**
 * Sets Supabase users.created_at to the Firebase Auth sign-up time for users whose RTDB record
 * has no createdAt (the backfill stamped those rows with the backfill time instead).
 *
 * Only rows whose created_at is more than an hour after the Auth creation time are changed, so
 * users that already carry a real RTDB createdAt keep it. Users missing from Supabase are skipped
 * (no stub rows). Reads Firebase Auth only; writes only Supabase.
 *
 * Usage (key in scripts/.supabase-secret):
 *   node scripts/backfill_auth_created_at.js --dry-run
 *   node scripts/backfill_auth_created_at.js
 */
const fs = require('fs');
const path = require('path');

const SUPABASE_URL = 'https://yiahczhfpaxewyfovaav.supabase.co/rest/v1';
const TOLERANCE_MS = 60 * 60 * 1000;
const dryRun = process.argv.includes('--dry-run');

const KEY = fs.readFileSync(path.join(__dirname, '.supabase-secret'), 'utf8').trim();
const headers = { apikey: KEY, Authorization: `Bearer ${KEY}` };
const admin = require(path.join(__dirname, '..', 'cloud-functions', 'node_modules', 'firebase-admin'));
admin.initializeApp({ credential: admin.credential.cert(require(path.join(__dirname, 'firebase-service.json'))) });

async function supabaseCreatedAt() {
  const map = new Map();
  for (let from = 0; ; from += 1000) {
    const res = await fetch(`${SUPABASE_URL}/users?select=firebase_uid,created_at&order=firebase_uid`, {
      headers: { ...headers, Range: `${from}-${from + 999}` },
    });
    if (!res.ok) throw new Error(`read users: ${res.status} ${await res.text()}`);
    const page = await res.json();
    for (const r of page) map.set(r.firebase_uid, Date.parse(r.created_at));
    if (page.length < 1000) return map;
  }
}

(async () => {
  const sb = await supabaseCreatedAt();
  const fixes = [];
  let authUsers = 0, pageToken;
  do {
    const page = await admin.auth().listUsers(1000, pageToken);
    for (const u of page.users) {
      authUsers++;
      const current = sb.get(u.uid);
      const signedUp = Date.parse(u.metadata.creationTime);
      if (current === undefined || !Number.isFinite(signedUp)) continue;
      if (current - signedUp > TOLERANCE_MS) {
        fixes.push({ firebase_uid: u.uid, created_at: new Date(signedUp).toISOString() });
      }
    }
    pageToken = page.pageToken;
  } while (pageToken);

  console.log(JSON.stringify({ authUsers, supabaseUsers: sb.size, toFix: fixes.length, sample: fixes.slice(0, 3) }, null, 2));
  if (dryRun) return setTimeout(() => process.exit(0), 100);

  for (let i = 0; i < fixes.length; i += 500) {
    const res = await fetch(`${SUPABASE_URL}/users`, {
      method: 'POST',
      headers: { ...headers, 'Content-Type': 'application/json', Prefer: 'resolution=merge-duplicates,return=minimal' },
      body: JSON.stringify(fixes.slice(i, i + 500)),
    });
    if (!res.ok) throw new Error(`upsert: ${res.status} ${await res.text()}`);
  }
  console.log(`Updated created_at for ${fixes.length} users.`);
  setTimeout(() => process.exit(0), 100);
})().catch((e) => { console.error(e.message); process.exit(1); });
