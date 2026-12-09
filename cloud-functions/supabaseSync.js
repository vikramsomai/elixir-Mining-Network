/**
 * ═══════════════════════════════════════════════════════════════
 * RTDB -> SUPABASE READ MIRROR
 * ═══════════════════════════════════════════════════════════════
 *
 * RTDB stays the only place data is written (economy.js owns every balance). These triggers
 * copy each change into Supabase so the app can read from Postgres. They never write to RTDB.
 *
 * Needs SUPABASE_SECRET_KEY in cloud-functions/.env (gitignored). Without it every trigger
 * logs once and does nothing, so deploying before the key is set is harmless.
 *
 * Failed calls are retried (failurePolicy). A retried event re-reads the current RTDB value
 * instead of replaying its old snapshot, so a late retry can't overwrite newer data. Events
 * older than MAX_EVENT_AGE_MS are dropped; scripts/migrate_rtdb_to_supabase.js re-syncs
 * everything if a long outage ever leaves gaps.
 */

const functions = require("firebase-functions");
const admin = require("firebase-admin");
const rows = require("./supabaseRows");

const SUPABASE_URL = process.env.SUPABASE_URL || "https://yiahczhfpaxewyfovaav.supabase.co";
const HOUR = 60 * 60 * 1000;
// A late event re-reads current RTDB data (see currentValue), so it can never write stale
// values: keep retrying through a day-long Supabase outage instead of losing the update.
const MAX_EVENT_AGE_MS = 24 * HOUR;
const RETRY_AFTER_MS = 30 * 1000;  // an event this old is a retry: re-read fresh data
// last_active_at alone changes on every app open; only push it when it enters a new hour.
const LAST_ACTIVE_STEP_MS = HOUR;

const db = () => admin.database();
let warnedNoKey = false;

function secretKey() {
  const key = process.env.SUPABASE_SECRET_KEY;
  if (!key && !warnedNoKey) {
    warnedNoKey = true;
    functions.logger.warn("SUPABASE_SECRET_KEY is not set: Supabase sync is off.");
  }
  return key || null;
}

async function rest(method, pathAndQuery, body, prefer) {
  const key = secretKey();
  if (!key) return null;
  const headers = {apikey: key, Authorization: `Bearer ${key}`};
  if (body !== undefined) headers["Content-Type"] = "application/json";
  if (prefer) headers.Prefer = prefer;
  const res = await fetch(`${SUPABASE_URL}/rest/v1/${pathAndQuery}`, {
    method,
    headers,
    body: body === undefined ? undefined : JSON.stringify(body),
  });
  if (!res.ok) {
    throw new Error(`Supabase ${method} ${pathAndQuery.split("?")[0]} -> ${res.status}: ${await res.text()}`);
  }
  return method === "GET" ? res.json() : null;
}

const enc = encodeURIComponent;
/** PostgREST in.(...) list: each value double-quoted (ids may hold commas), then URL-encoded. */
const inList = (values) => enc(values.map((v) => `"${String(v).replace(/["\\]/g, "")}"`).join(","));
const upsert = (table, data) => rest("POST", table, data, "resolution=merge-duplicates,return=minimal");
const remove = (table, filter) => rest("DELETE", `${table}?${filter}`, undefined, "return=minimal");

function eventAge(context) {
  const t = Date.parse(context.timestamp);
  return Number.isFinite(t) ? Date.now() - t : 0;
}

/** Common wrapper: skip stale events, decide whether to trust the event snapshot. */
function mirror(path, handler) {
  return functions
    .runWith({failurePolicy: true, timeoutSeconds: 60})
    .database.ref(path)
    .onWrite(async (change, context) => {
      if (!secretKey()) return null;
      const age = eventAge(context);
      if (age > MAX_EVENT_AGE_MS) {
        functions.logger.warn("Dropping stale Supabase sync event", {path, params: context.params, age});
        return null;
      }
      await handler(change, context, age > RETRY_AFTER_MS);
      return null;
    });
}

/** Fresh value when retrying, else the event's own snapshot (no extra RTDB read). */
async function currentValue(change, isRetry) {
  if (!isRetry) return change.after.val();
  return (await change.after.ref.once("value")).val();
}

function sameUserRow(a, b) {
  if (!a || !b) return false;
  const {last_active_at: la, ...restA} = a;
  const {last_active_at: lb, ...restB} = b;
  if (JSON.stringify(restA) !== JSON.stringify(restB)) return false;
  // Same hour bucket = skip. Comparing raw distance instead let a user active every few
  // minutes never cross the threshold, so Supabase fell up to a day behind; with buckets
  // Supabase is at most one hour behind.
  const ta = la ? Math.floor(Date.parse(la) / LAST_ACTIVE_STEP_MS) : -1;
  const tb = lb ? Math.floor(Date.parse(lb) / LAST_ACTIVE_STEP_MS) : -1;
  return ta === tb;
}

exports.syncUserToSupabase = mirror("/users/{uid}", async (change, context, isRetry) => {
  const uid = context.params.uid;
  const after = await currentValue(change, isRetry);
  if (after === null) {
    await remove("users", `firebase_uid=eq.${enc(uid)}`);
    return;
  }
  const row = rows.userRow(uid, after);
  if (!row) return;
  // Most user writes touch fields Supabase doesn't hold (history, boosts, sessions...).
  if (!isRetry && sameUserRow(rows.userRow(uid, change.before.val()), row)) return;
  await upsert("users", {...row, updated_at: new Date().toISOString()});
});

exports.syncReferralToSupabase = mirror("/user_referrals/{inviterUid}/{key}", async (change, context, isRetry) => {
  const {inviterUid, key} = context.params;
  const after = await currentValue(change, isRetry);
  const beforeRow = rows.referralRow(inviterUid, key, change.before.val());
  const afterRow = rows.referralRow(inviterUid, key, after);
  // Removed, or re-keyed to another invitee: drop the old pair.
  if (beforeRow && (!afterRow || beforeRow.invitee_uid !== afterRow.invitee_uid)) {
    await remove("user_referrals",
      `inviter_uid=eq.${enc(inviterUid)}&invitee_uid=eq.${enc(beforeRow.invitee_uid)}`);
  }
  if (afterRow) await upsert("user_referrals", afterRow);
});

/** /announcements is small: mirror the whole node and drop rows that no longer exist. */
exports.syncAnnouncementsToSupabase = mirror("/announcements", async (change, context, isRetry) => {
  const wanted = rows.announcementRows(await currentValue(change, isRetry));
  if (wanted.length) await upsert("announcements", wanted.map((r) => ({...r, updated_at: new Date().toISOString()})));
  const keep = new Set(wanted.map((r) => r.id));
  const existing = (await rest("GET", "announcements?select=id")) || [];
  const gone = existing.map((r) => r.id).filter((id) => !keep.has(id));
  if (gone.length) await remove("announcements", `id=in.(${inList(gone)})`);
});

exports.syncStandingsToSupabase = mirror("/leaderboard/{boardType}/{periodKey}", async (change, context, isRetry) => {
  const {boardType, periodKey} = context.params;
  if (boardType !== "weekly" && boardType !== "monthly") return;  // table CHECK constraint
  const wanted = rows.standingRows(boardType, periodKey, await currentValue(change, isRetry));
  if (wanted.length) await upsert("squad_standings", wanted);
  const period = `board_type=eq.${enc(boardType)}&period_key=eq.${enc(periodKey)}`;
  const keep = new Set(wanted.map((r) => r.firebase_uid));
  const existing = (await rest("GET", `squad_standings?select=firebase_uid&${period}`)) || [];
  const gone = existing.map((r) => r.firebase_uid).filter((uid) => !keep.has(uid));
  if (gone.length) {
    await remove("squad_standings", `${period}&firebase_uid=in.(${inList(gone)})`);
  }
});

/** /publicProfiles is rewritten on every balance change; skip writes that change nothing we hold. */
exports.syncPublicProfileToSupabase = mirror("/publicProfiles/{uid}", async (change, context, isRetry) => {
  const uid = context.params.uid;
  const after = await currentValue(change, isRetry);
  if (after === null) {
    await remove("public_profiles", `firebase_uid=eq.${enc(uid)}`);
    return;
  }
  const row = rows.publicProfileRow(uid, after);
  if (!row) return;
  if (!isRetry && sameUserRow(rows.publicProfileRow(uid, change.before.val()), row)) return;
  await upsert("public_profiles", {...row, updated_at: new Date().toISOString()});
});

exports.syncMonthlyStandingsToSupabase = mirror("/monthly_squad_standings/{seasonId}", async (change, context, isRetry) => {
  const {seasonId} = context.params;
  const wanted = rows.monthlyStandingRows(seasonId, await currentValue(change, isRetry));
  if (wanted.length) await upsert("monthly_squad_standings", wanted);
  const season = `season_id=eq.${enc(seasonId)}`;
  const keep = new Set(wanted.map((r) => r.firebase_uid));
  const existing = (await rest("GET", `monthly_squad_standings?select=firebase_uid&${season}`)) || [];
  const gone = existing.map((r) => r.firebase_uid).filter((uid) => !keep.has(uid));
  if (gone.length) {
    await remove("monthly_squad_standings", `${season}&firebase_uid=in.(${inList(gone)})`);
  }
});

/**
 * Supabase accepts a Firebase ID token only if it carries role: "authenticated". New accounts get
 * the claim here; existing ones via scripts/set_supabase_role_claim.js. The claim reaches the
 * phone on its next token refresh (SupabaseClient forces one when the claim is missing).
 */
exports.setSupabaseRoleClaim = functions.auth.user().onCreate(async (user) => {
  const claims = user.customClaims || {};
  if (claims.role === "authenticated") return null;
  await admin.auth().setCustomUserClaims(user.uid, {...claims, role: "authenticated"});
  return null;
});
