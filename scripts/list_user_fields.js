/**
 * Lists which top-level fields exist under /users/{uid}, and in how many users, without
 * downloading any user data: each user is read with REST ?shallow=true (field names only).
 *
 * Purpose: database.rules.json lets the app write any field not named in the rules
 * ("$other"). Replacing that with an explicit allow-list is only safe once we know every
 * field real app versions write; this report is that list. Fields the rules already name
 * are marked.
 *
 * Usage (from the repo root):
 *   node scripts/list_user_fields.js              all users
 *   node scripts/list_user_fields.js --sample 2000
 * Writes scripts/backups/user_fields_<time>.json (counts only, no user data).
 */
const fs = require("fs");
const path = require("path");
const admin = require(path.join(__dirname, "..", "cloud-functions", "node_modules", "firebase-admin"));

const DB_URL = "https://elixir-mining-app-default-rtdb.firebaseio.com";
const args = process.argv.slice(2);
const SAMPLE = args.includes("--sample") ? Number(args[args.indexOf("--sample") + 1]) : 0;
const CONCURRENCY = 20;

admin.initializeApp({
  credential: admin.credential.cert(require(path.join(__dirname, "firebase-service.json"))),
  databaseURL: DB_URL,
});

async function shallow(p, token) {
  const res = await fetch(`${DB_URL}/${p}.json?shallow=true`, {headers: {Authorization: `Bearer ${token}`}});
  if (!res.ok) throw new Error(`${p}: ${res.status}`);
  return (await res.json()) || {};
}

(async () => {
  const token = (await admin.app().options.credential.getAccessToken()).access_token;
  let uids = Object.keys(await shallow("users", token));
  if (SAMPLE > 0 && uids.length > SAMPLE) uids = uids.sort(() => Math.random() - 0.5).slice(0, SAMPLE);
  console.log(`Reading field names of ${uids.length} users...`);

  const counts = {};
  for (let i = 0; i < uids.length; i += CONCURRENCY) {
    const part = await Promise.all(uids.slice(i, i + CONCURRENCY).map((u) => shallow(`users/${u}`, token).catch(() => ({}))));
    for (const fields of part) for (const k of Object.keys(fields)) counts[k] = (counts[k] || 0) + 1;
    if ((i / CONCURRENCY) % 50 === 0) console.log(`  ${Math.min(i + CONCURRENCY, uids.length)}/${uids.length}`);
  }

  const rules = JSON.parse(fs.readFileSync(path.join(__dirname, "..", "database.rules.json"), "utf8"));
  const named = new Set(Object.keys(rules.rules.users.$uid));
  const rows = Object.entries(counts).sort((a, b) => b[1] - a[1])
    .map(([field, users]) => ({field, users, inRules: named.has(field)}));

  console.log("\nusers  in-rules  field");
  for (const r of rows) console.log(`${String(r.users).padStart(6)}  ${r.inRules ? "yes" : "   "}       ${r.field}`);
  const out = path.join(__dirname, "backups", `user_fields_${new Date().toISOString().replace(/[:.]/g, "-")}.json`);
  fs.mkdirSync(path.dirname(out), {recursive: true});
  fs.writeFileSync(out, JSON.stringify({scanned: uids.length, at: new Date().toISOString(), rows}, null, 2));
  console.log("\nSaved", out);
  process.exit(0);
})().catch((e) => {
  console.error(e);
  process.exit(1);
});
