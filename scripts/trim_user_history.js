/**
 * One-time cleanup: trims the history lists inside every /users/{uid} record to the same
 * limits the app and Cloud Functions now keep (cloud-functions/historyTrim.js POLICY):
 *   - transactions (legacy): moved into ledger, then removed
 *   - ledger: last 15 days, never fewer than the newest 50
 *   - commissions: this month and last month
 *   - recentReferralJoins: last 30 days, at least 10
 *   - notifications: last 30 days, at most 50
 *
 * Every read of users/{uid} downloads these lists, so this shrinks the cost of every one.
 *
 * Usage (from the repo root):
 *   node scripts/trim_user_history.js                 dry run: counts only, changes nothing
 *   node scripts/trim_user_history.js --uid <uid>     dry run for one user
 *   node scripts/trim_user_history.js --apply         trim everyone
 *   node scripts/trim_user_history.js --apply --uid <uid>
 * Before deleting anything, --apply appends each removed entry to
 * scripts/backups/trim_history_<time>.jsonl ({uid, list, key, value} per line), so it can be
 * restored. Uses scripts/firebase-service.json, like the other admin scripts.
 * Testing: set FIREBASE_DATABASE_EMULATOR_HOST=127.0.0.1:9000 to run against the emulator.
 */
const fs = require("fs");
const path = require("path");

const FUNCTIONS_DIR = path.join(__dirname, "..", "cloud-functions");
const admin = require(path.join(FUNCTIONS_DIR, "node_modules", "firebase-admin"));
const history = require(path.join(FUNCTIONS_DIR, "historyTrim.js"));

const DB_URL = "https://elixir-mining-app-default-rtdb.firebaseio.com";
const EMULATOR = process.env.FIREBASE_DATABASE_EMULATOR_HOST;
const args = process.argv.slice(2);
const APPLY = args.includes("--apply");
const ONE_UID = args.includes("--uid") ? args[args.indexOf("--uid") + 1] : null;
const CONCURRENCY = 10;

if (EMULATOR) {
  admin.initializeApp({projectId: "demo-test", databaseURL: `http://${EMULATOR}?ns=demo-test`});
} else {
  admin.initializeApp({
    credential: admin.credential.cert(require(path.join(__dirname, "firebase-service.json"))),
    databaseURL: DB_URL,
  });
}
const db = admin.database();

let backupFd = null;
if (APPLY) {
  const dir = path.join(__dirname, "backups");
  fs.mkdirSync(dir, {recursive: true});
  const file = path.join(dir, `trim_history_${new Date().toISOString().replace(/[:.]/g, "-")}.jsonl`);
  backupFd = fs.openSync(file, "a");
  console.log("Backup of removed entries:", file);
}
function backup(uid, list, key, value) {
  if (backupFd !== null) fs.writeSync(backupFd, JSON.stringify({uid, list, key, value}) + "\n");
}

const totals = {users: 0, changed: 0, transactions: 0, ledger: 0, commissions: 0, recentReferralJoins: 0, notifications: 0, bytes: 0};

/** All /users keys, without downloading any user data (REST shallow read). */
async function allUids() {
  if (ONE_UID) return [ONE_UID];
  let url;
  const headers = {};
  if (EMULATOR) {
    url = `http://${EMULATOR}/users.json?shallow=true&ns=demo-test`;
    headers.Authorization = "Bearer owner";
  } else {
    const token = await admin.app().options.credential.getAccessToken();
    url = `${DB_URL}/users.json?shallow=true`;
    headers.Authorization = `Bearer ${token.access_token}`;
  }
  const res = await fetch(url, {headers});
  if (!res.ok) throw new Error(`shallow read failed: ${res.status}`);
  return Object.keys((await res.json()) || {});
}

/** Moves users/{uid}/transactions into the ledger (same keys, ledger field names). */
async function migrateTransactions(uid) {
  const ref = db.ref(`users/${uid}/transactions`);
  const snap = await ref.once("value");
  if (!snap.exists()) return 0;
  const updates = {};
  let n = 0;
  snap.forEach((c) => {
    const t = c.val() || {};
    n++;
    totals.bytes += JSON.stringify(t).length;
    backup(uid, "transactions", c.key, t);
    const amount = Number(t.amount) || 0;
    if (!t.type || !(amount > 0)) return; // the Wallet skips these anyway
    updates[`ledger/${c.key}`] = {
      type: String(t.type), amount, ts: Number(t.timestamp) || null, note: t.description || null,
    };
  });
  updates.transactions = null;
  if (APPLY) await db.ref(`users/${uid}`).update(updates);
  return n;
}

async function trim(uid, list, opts) {
  return history.trimHistory(db.ref(`users/${uid}/${list}`), Object.assign({
    dryRun: !APPLY,
    onDrop: (c) => {
      totals.bytes += JSON.stringify(c.val()).length;
      backup(uid, list, c.key, c.val());
    },
  }, opts));
}

async function processUser(uid) {
  const now = Date.now();
  const P = history.POLICY;
  const counts = {
    transactions: await migrateTransactions(uid),
    ledger: await trim(uid, "ledger", {cutoffMs: now - P.ledger.days * history.DAY, keepMin: P.ledger.keepMin}),
    commissions: await trim(uid, "commissions", {cutoffMs: history.commissionsCutoff(now)}),
    recentReferralJoins: await trim(uid, "recentReferralJoins",
      {cutoffMs: now - P.recentReferralJoins.days * history.DAY, keepMin: P.recentReferralJoins.keepMin}),
    notifications: await trim(uid, "notifications",
      {cutoffMs: now - P.notifications.days * history.DAY, keepMax: P.notifications.keepMax}),
  };
  totals.users++;
  let any = false;
  for (const [k, v] of Object.entries(counts)) {
    totals[k] += v;
    if (v) any = true;
  }
  if (any) totals.changed++;
}

(async () => {
  console.log(APPLY ? "APPLY: trimming user history" : "DRY RUN: nothing will be changed (add --apply)");
  const uids = await allUids();
  console.log(`${uids.length} users`);
  for (let i = 0; i < uids.length; i += CONCURRENCY) {
    await Promise.all(uids.slice(i, i + CONCURRENCY).map((uid) => processUser(uid).catch((e) => {
      console.error("failed for", uid, e.message);
    })));
    if ((i / CONCURRENCY) % 50 === 0) console.log(`  ${Math.min(i + CONCURRENCY, uids.length)}/${uids.length}`);
  }
  console.log("\n" + (APPLY ? "Removed" : "Would remove") + " (entries):");
  for (const k of ["transactions", "ledger", "commissions", "recentReferralJoins", "notifications"]) {
    console.log(`  ${k.padEnd(20)} ${totals[k]}`);
  }
  console.log(`  users affected       ${totals.changed} of ${totals.users}`);
  console.log(`  approx. data         ${(totals.bytes / 1024 / 1024).toFixed(2)} MB`);
  if (backupFd !== null) fs.closeSync(backupFd);
  process.exit(0);
})().catch((e) => {
  console.error(e);
  process.exit(1);
});
