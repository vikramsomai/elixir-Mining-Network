/**
 * Adds the custom claim role: "authenticated" to every Firebase Auth user, which Supabase
 * third-party auth requires. Existing claims are kept (merged); users that already have it
 * are skipped, so it is safe to re-run. New accounts get it from setSupabaseRoleClaim.
 *
 * Usage:
 *   node scripts/set_supabase_role_claim.js --dry-run
 *   node scripts/set_supabase_role_claim.js
 */
const path = require('path');
const admin = require(path.join(__dirname, '..', 'cloud-functions', 'node_modules', 'firebase-admin'));
admin.initializeApp({ credential: admin.credential.cert(require(path.join(__dirname, 'firebase-service.json'))) });

const dryRun = process.argv.includes('--dry-run');
const sleep = (ms) => new Promise((r) => setTimeout(r, ms));

(async () => {
  let total = 0, already = 0, updated = 0, failed = 0, pageToken;
  do {
    const page = await admin.auth().listUsers(1000, pageToken);
    for (const u of page.users) {
      total++;
      const claims = u.customClaims || {};
      if (claims.role === 'authenticated') { already++; continue; }
      if (dryRun) { updated++; continue; }
      try {
        await admin.auth().setCustomUserClaims(u.uid, { ...claims, role: 'authenticated' });
        updated++;
      } catch (e) {
        failed++;
        console.error('failed', u.uid, e.message);
        await sleep(1000); // back off on quota errors
      }
      if (updated % 500 === 0) console.log(`... ${updated} updated`);
    }
    pageToken = page.pageToken;
  } while (pageToken);
  console.log(JSON.stringify({ mode: dryRun ? 'dry-run' : 'apply', total, already, [dryRun ? 'wouldUpdate' : 'updated']: updated, failed }));
  setTimeout(() => process.exit(failed ? 1 : 0), 100);
})().catch((e) => { console.error(e.message); process.exit(1); });
