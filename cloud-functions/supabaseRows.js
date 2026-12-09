/**
 * RTDB -> Supabase row mapping, shared by the sync triggers (supabaseSync.js) and the
 * backfill script (scripts/migrate_rtdb_to_supabase.js) so both always write the same shape.
 * No Firebase imports here: the script loads this before firebase-admin is initialised.
 */

// Team/test accounts kept out of rewards and public standings.
const EXCLUDED_UIDS = new Set([
  "wMVhHZsnrpbYBDeZxqploAe7lM52",
  "SuxtiDUhYOhKXgNh4a7a2z08xE22",
  "qC73luDvxBOeRMrdBk0W3KamLZD3",
  "Mj3LhzIFd0coszO9Zf8E8NQhGXu1",
  "QRg3InURHJYhOFqcwmchtauidXS2",
  "zqFC6LUQaFNfnn62zH1ky59zQcG2",
  "dhu9DxCTTYOm9drkgS0uKRXCkI93",
  "kG1MjTlP59eue0KW74RuIUHiJzw1",
  "FkrSST6X01MYf6h7jwPULR1a7ex2",
  "KYFKOnewVXPCLy5AIdbW20tVV4Q2",
  "o30ThzaDDyXNq7Pm1qylU84YFbh1",
]);

function toNum(v, fallback = 0) {
  const n = Number(v);
  return Number.isFinite(n) ? n : fallback;
}
const toCount = (v) => Math.max(0, Math.trunc(toNum(v, 0)));

function toIsoOrNull(ms) {
  const n = Number(ms);
  if (!Number.isFinite(n) || n <= 0) return null;
  try { return new Date(n).toISOString(); } catch (_) { return null; }
}

function sessionEndMs(v) {
  const n = typeof v === "number" ? v : parseFloat(v);
  return Number.isFinite(n) && n > 0 ? Math.trunc(n) : null;
}

/**
 * created_at is left out when RTDB has no createdAt, so an upsert never overwrites it:
 * new rows get the column default (NOW()), existing rows keep what they have.
 */
function userRow(uid, u) {
  if (!u || typeof u !== "object") return null;
  const row = {
    firebase_uid: uid,
    username: u.username || null,
    display_name: u.displayName || u.name || null,
    email_verified: u.emailVerified === true,
    total_coins: toNum(u.totalcoins, 0),
    season_coins: toNum(u.seasonCoins ?? u.seasonLyx, 0),
    verified_referrals: toCount(u.verifiedReferrals),
    v2_active_days: toCount(u.v2ActiveDays),
    sessions_completed: toCount(u.sessionsCompleted),
    referred_by: typeof u.referredBy === "string" ? u.referredBy : null,
    referred_by_code: u.referredByCode || null,
    referral_code: u.referralCode || null,
    is_banned: u.isBanned === true,
    multi_account_flag: u.multiAccountFlag === true,
    exclude_from_rewards: EXCLUDED_UIDS.has(uid) || u.excludeFromRewards === true,
    last_active_at: toIsoOrNull(u.lastActive || u.lastActiveAt),
    // For network_stats(): same reading as economy.js num() / validCountry().
    session_end_at: sessionEndMs(u.sessionEndAt),
    country: typeof u.country === "string" && /^[a-z]{2}$/.test(u.country) ? u.country : null,
  };
  const created = toIsoOrNull(u.createdAt);
  if (created) row.created_at = created;
  return row;
}

function referralRow(inviterUid, key, r) {
  if (!r || typeof r !== "object") return null;
  const row = {
    inviter_uid: inviterUid,
    invitee_uid: typeof r.userId === "string" && r.userId ? r.userId : key,
    invitee_username: r.username || null,
    status: r.status || "pending",
    is_active: r.isActive === true,
    total_commission: toNum(r.totalCommission, 0),
    verified_at: toIsoOrNull(r.verifiedAt),
  };
  const joined = toIsoOrNull(r.joinDate);  // same rule as users.created_at: omit when unknown
  if (joined) row.created_at = joined;
  return row;
}

/** All rows for /announcements (a banner plus a feed). */
function announcementRows(ann) {
  const rows = [];
  if (!ann || typeof ann !== "object") return rows;
  if (ann.banner && ann.banner.title) {
    rows.push({
      id: "banner",
      kind: "banner",
      tag: ann.banner.tag || null,
      title: ann.banner.title,
      subtitle: ann.banner.subtitle || null,
      body: null,
      pinned: false,
      enabled: ann.banner.enabled !== false,
      debug_only: ann.banner.debugOnly === true,
      status: ann.banner.status || "published",
      cta_label: null,
      cta_url: null,
      published_at: Math.trunc(toNum(ann.banner.updatedAt, 0)),
    });
  }
  if (ann.feed && typeof ann.feed === "object") {
    for (const [id, item] of Object.entries(ann.feed)) {
      if (!item || !item.title) continue;
      rows.push({
        id,
        kind: "feed",
        tag: item.tag || null,
        title: item.title,
        subtitle: null,
        body: item.body || null,
        pinned: item.pinned === true,
        enabled: item.enabled !== false,
        debug_only: item.debugOnly === true,
        status: item.status || "published",
        cta_label: item.ctaLabel || null,
        cta_url: item.ctaUrl || null,
        published_at: Math.trunc(toNum(item.publishedAt, 0)),
      });
    }
  }
  return rows;
}

/** Rows for one /leaderboard/{boardType}/{periodKey} node. */
function standingRows(boardType, periodKey, period) {
  const rows = [];
  if (!period || !period.entries || typeof period.entries !== "object") return rows;
  for (const [entryKey, e] of Object.entries(period.entries)) {
    if (!e || !e.username) continue;
    rows.push({
      board_type: boardType,
      period_key: periodKey,
      firebase_uid: e.uid || entryKey,
      username: e.username,
      rank: Math.max(1, Math.trunc(toNum(e.rank, 1))),
      active_referrals: toCount(e.activeReferrals),
      season_points: toNum(e.seasonPoints, 0),
      period_label: period.periodLabel || periodKey,
      announcement_url: period.announcementUrl || null,
      enabled: period.enabled !== false,
      debug_only: period.debugOnly === true,
      status: period.status || "published",
      published_at: Math.trunc(toNum(period.publishedAt, 0)),
    });
  }
  return rows;
}

/** Row for /publicProfiles/{uid} (shape written by economy.js publicProfileOf). */
function publicProfileRow(uid, p) {
  if (!p || typeof p !== "object") return null;
  return {
    firebase_uid: uid,
    username: p.username || p.displayName || "Lynx Node",
    display_name: p.displayName || null,
    profile_pic_url: p.profilePicUrl || null,
    total_coins: toNum(p.totalcoins, 0),
    season_coins: toNum(p.seasonCoins, 0),
    season_lyx: toNum(p.seasonLyx, 0),
    is_og_founder: p.isOgFounder === true,
    is_og_legend: p.isOgLegend === true,
    v2_migrated: p.v2Migrated === true,
    legacy_coins_snapshot: toNum(p.legacyCoinsSnapshot, 0),
    email_verified: p.emailVerified === true,
    verified_referrals: toCount(p.verifiedReferrals),
    last_active_at: toIsoOrNull(p.lastActive),
  };
}

/** Rows for one /monthly_squad_standings/{seasonId} node. */
function monthlyStandingRows(seasonId, season) {
  const rows = [];
  if (!season || typeof season !== "object") return rows;
  for (const [uid, e] of Object.entries(season)) {
    if (!e || typeof e !== "object") continue;
    rows.push({
      season_id: seasonId,
      firebase_uid: uid,
      username: e.username || null,
      rank: toCount(e.rank),
      verified_invites: toCount(e.verifiedInvites),
      lyx_contribution: toNum(e.lyxContribution, 0),
      updated_at: Math.trunc(toNum(e.updatedAt, 0)),
    });
  }
  return rows;
}

module.exports = {
  EXCLUDED_UIDS, toNum, userRow, referralRow, announcementRows, standingRows,
  publicProfileRow, monthlyStandingRows,
};
