/**
 * One-off: takes in-app notifications out of /users/{uid} for every user.
 *   - copies the newest 50 of users/{uid}/notifications to userNotifications/{uid} (where the
 *     app reads them since versionCode 41), then deletes the old list;
 *   - deletes users/{uid}/notificationInbox (written on every push, never read by anything);
 *   - moves users/{uid}/ledger (all entries) to userLedger/{uid}, where the functions write
 *     and the app reads it since versionCode 41.
 * Each user is one atomic multi-path update, so a notification is never lost or doubled.
 * The database rules block app writes to both old paths, so they stay gone.
 *
 * Why: these lists were about half of an active user's record, and every server transaction
 * or full read of /users/{uid} downloaded them again (the main RTDB download cost).
 *
 *   node scripts/move_history_out_of_users.js --dry-run
 *   node scripts/move_history_out_of_users.js
 */
const path = require("path");
const admin = require(path.join(__dirname, "..", "cloud-functions", "node_modules", "firebase-admin"));

const DB_URL = "https://elixir-mining-app-default-rtdb.firebaseio.com";
const KEEP = 50;
const BATCH = 40;
const dryRun = process.argv.includes("--dry-run");

const cred = admin.credential.cert(require(path.join(__dirname, "firebase-service.json")));
admin.initializeApp({credential: cred, databaseURL: DB_URL});
const db = admin.database();

async function allUids() {
  // Shallow read: keys only, not the records.
  const {access_token: token} = await cred.getAccessToken();
  const res = await fetch(`${DB_URL}/users.json?shallow=true`, {headers: {Authorization: `Bearer ${token}`}});
  if (!res.ok) throw new Error(`shallow users: ${res.status}`);
  return Object.keys((await res.json()) || {});
}

(async () => {
  const uids = await allUids();
  let ledgerUsers = 0; let ledgerMoved = 0;
  let users = 0; let moved = 0; let inboxUsers = 0; let bytes = 0; let failed = 0;
  for (let i = 0; i < uids.length; i += BATCH) {
    await Promise.all(uids.slice(i, i + BATCH).map(async (uid) => {
      try {
        const [notifs, inbox, led] = await Promise.all([
          db.ref(`users/${uid}/notifications`).orderByKey().limitToLast(KEEP).once("value"),
          // shallow existence check would need REST; the inbox is small (max ~13 entries)
          db.ref(`users/${uid}/notificationInbox`).limitToFirst(1).once("value"),
          db.ref(`users/${uid}/ledger`).once("value"),
        ]);
        if (!notifs.exists() && !inbox.exists() && !led.exists()) return;
        const update = {};
        if (notifs.exists()) {
          users++;
          notifs.forEach((c) => {
            if (c.val() !== null) {
              update[`userNotifications/${uid}/${c.key}`] = c.val();
              moved++;
              bytes += Buffer.byteLength(JSON.stringify(c.val()));
            }
          });
          update[`users/${uid}/notifications`] = null;
        }
        if (led.exists()) {
          ledgerUsers++;
          led.forEach((c) => {
            if (c.val() !== null) {
              update[`userLedger/${uid}/${c.key}`] = c.val();
              ledgerMoved++;
              bytes += Buffer.byteLength(JSON.stringify(c.val()));
            }
          });
          update[`users/${uid}/ledger`] = null;
        }
        if (inbox.exists()) {
          inboxUsers++;
          update[`users/${uid}/notificationInbox`] = null;
        }
        if (!dryRun) await db.ref().update(update);
      } catch (e) {
        failed++;
        console.error(uid, e.message);
      }
    }));
    if ((i / BATCH) % 25 === 0) console.log(`  ${Math.min(i + BATCH, uids.length)}/${uids.length}`);
  }
  console.log(JSON.stringify({dryRun, usersScanned: uids.length, usersWithNotifications: users,
    notificationsMoved: moved, movedKB: Math.round(bytes / 1024), usersWithInbox: inboxUsers, usersWithLedger: ledgerUsers, ledgerEntriesMoved: ledgerMoved, failed}));
  setTimeout(() => process.exit(failed ? 1 : 0), 200);
})().catch((e) => { console.error(e); process.exit(1); });
