/**
 * Server-side reads from the Supabase mirror, used to avoid large RTDB downloads in scheduled
 * jobs. Every call returns null on any problem, and callers then use RTDB as before.
 */

const functions = require("firebase-functions");

const SUPABASE_URL = process.env.SUPABASE_URL || "https://yiahczhfpaxewyfovaav.supabase.co";
const TIMEOUT_MS = 15 * 1000;

/**
 * network_stats() (supabase/migrations/20261209000003_network_stats.sql):
 * {profiles, total_mined, active_week, countries: [[cc, n], ...]} or null.
 */
async function networkStats(weekStart) {
  const key = process.env.SUPABASE_SECRET_KEY;
  if (!key) return null;
  try {
    const res = await fetch(`${SUPABASE_URL}/rest/v1/rpc/network_stats`, {
      method: "POST",
      headers: {apikey: key, Authorization: `Bearer ${key}`, "Content-Type": "application/json"},
      body: JSON.stringify({week_start: Math.trunc(weekStart)}),
      signal: AbortSignal.timeout(TIMEOUT_MS),
    });
    if (!res.ok) throw new Error(`${res.status}: ${await res.text()}`);
    const s = await res.json();
    const totalMined = Number(s && s.total_mined);
    const activeWeek = Number(s && s.active_week);
    // An empty or broken mirror must never publish zeros: fall back to RTDB instead.
    if (!(Number(s.profiles) > 0) || !Number.isFinite(totalMined) || !Number.isFinite(activeWeek) ||
        !Array.isArray(s.countries)) {
      throw new Error(`unexpected result ${JSON.stringify(s).slice(0, 200)}`);
    }
    return {totalMined, activeWeek, countries: s.countries};
  } catch (e) {
    functions.logger.warn("Supabase network_stats failed, using RTDB", {error: String(e && e.message || e)});
    return null;
  }
}

/**
 * Firebase uids whose mirrored session_end_at is in [from, to] (at most `limit`), or null on
 * any problem. Used only to pick candidates; callers re-check every value in RTDB.
 */
async function sessionsEndedBetween(from, to, limit) {
  const key = process.env.SUPABASE_SECRET_KEY;
  if (!key) return null;
  try {
    const q = `select=firebase_uid&session_end_at=gte.${Math.trunc(from)}&session_end_at=lte.${Math.trunc(to)}` +
      `&order=session_end_at.asc&limit=${Math.trunc(limit)}`;
    const res = await fetch(`${SUPABASE_URL}/rest/v1/users?${q}`, {
      headers: {apikey: key, Authorization: `Bearer ${key}`},
      signal: AbortSignal.timeout(TIMEOUT_MS),
    });
    if (!res.ok) throw new Error(`${res.status}: ${await res.text()}`);
    const rows = await res.json();
    if (!Array.isArray(rows)) throw new Error("not an array");
    return rows.map((r) => r.firebase_uid).filter((u) => typeof u === "string" && u);
  } catch (e) {
    functions.logger.warn("Supabase sessionsEndedBetween failed, using RTDB", {error: String(e && e.message || e)});
    return null;
  }
}

module.exports = {networkStats, sessionsEndedBetween};
