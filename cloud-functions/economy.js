/**
 * ═══════════════════════════════════════════════════════════════
 * LYNX NETWORK — SERVER-AUTHORITATIVE ECONOMY
 * ═══════════════════════════════════════════════════════════════
 *
 * Every LYX balance change happens here, with the admin SDK. database.rules.json makes all
 * economy fields under /users/{uid} server-only, so the app can no longer write totalcoins,
 * seasonCoins, session/boost/streak/reward state or referral state itself: it calls these
 * callables and only displays what the server wrote.
 *
 * Rates, reward rolls, daily limits, cooldowns and "already claimed" checks are all decided
 * here from server data and server time - never from values sent by the phone.
 */

const functions = require("firebase-functions");
const admin = require("firebase-admin");
const fcm = require("./fcm"); // high-priority sends (see fcm.js)
const history = require("./historyTrim");
const adVerify = require("./adVerify").helpers;
const supabaseStats = require("./supabaseStats"); // network_stats() from the Supabase mirror
const AD_NOT_VERIFIED = "Ad reward not verified yet - please try again in a moment.";
const adRejectStatus = () => ({status: "REJECTED", message: AD_NOT_VERIFIED});
const adRejectError = () => {
  throw new functions.https.HttpsError("failed-precondition", AD_NOT_VERIFIED);
};
const statusOk = (r) => !!r && r.status === "OK";

const db = admin.database();

// ─── Constants (mirrored from the app's display code) ─────────────────────────

const HOUR = 60 * 60 * 1000;
const DAY = 24 * HOUR;

const SESSION_MS = 24 * HOUR;
const MAX_SESSION_EARNING = 500;            // legacy cap: sessions started before base/bonus split
// Season 2 session model: a 500 LYX base over 24h, plus bonus LYX on top from active
// referrals, boosts and perks, capped per session. Both halve at each network milestone
// (HALVING_AT users); a session keeps the base and caps it started with.
const BASE_SESSION_LYX = 500;
const SESSION_BONUS_CAP = 250;
const HALVING_AT = [10000, 50000, 250000];
const DEFAULT_BASE_RATE = 25;
const OG_BOOST = 0.15;
const SQUAD_BOOST_PER_MEMBER = 0.05;
const TRUST_BOOST_PER_MEMBER = 0.04;
const TRUST_MAX_MEMBERS = 5;
const COMMISSION_RATE = 0.10;

const AD_BOOST_MS = 2 * HOUR;
const MAX_DAILY_AD_BOOSTS = 10;
const MILESTONE_TARGET = 5;
const MILESTONE_REWARD = 250;
const MILESTONE_MULT = 1.15;
const MILESTONE_BOOST_MS = 24 * HOUR;

const FLIP_AMOUNTS = [20, 45, 100, 0];
const FLIP_WEIGHTS = [50, 25, 15, 10];
const FLIP_JACKPOT = 3;
const FLIP_JACKPOT_MS = 30 * 60 * 1000;
const FLIPS_PER_DAY = 4;

const SPIN_AMOUNTS = [15, 25, 40, 60, 100, 150, 250, 0];
const SPIN_WEIGHTS = [25, 25, 20, 12, 8, 5, 3, 2];
const SPIN_JACKPOT = 7;
const SPIN_JACKPOT_MS = 2 * HOUR;
const SPINS_PER_DAY = 5;
const AD_SPIN_COOLDOWN_MS = 15 * 60 * 1000;

const CALENDAR_REWARDS = [1, 5, 10, 15, 25, 40, 100];
const CALENDAR_WEEKLY_BONUS = 50;

const WEEKLY_CHALLENGE_TARGET = 5;
const WEEKLY_CHALLENGE_REWARD = 15;

const WELCOME_GRANT = 10;
const INVITE_BONUS = 10;

// days -> bonus LYX (MiningStreakManager.MILESTONES)
const STREAK_MILESTONES = {1: 1, 3: 3, 7: 20, 14: 35, 21: 50, 30: 100, 45: 150, 60: 250, 90: 500, 180: 1000};

// id -> [condition field, threshold, reward] (AchievementManager.AchievementType)
const ACHIEVEMENTS = {
  first_session: ["coins", 1, 10],
  session_novice: ["coins", 100, 50],
  session_apprentice: ["coins", 500, 100],
  session_expert: ["coins", 2000, 250],
  session_master: ["coins", 10000, 500],
  streak_starter: ["streak", 3, 20],
  streak_keeper: ["streak", 7, 50],
  streak_champion: ["streak", 30, 250],
  first_referral: ["referrals", 1, 30],
  referral_star: ["referrals", 5, 100],
  lucky_spinner: ["spins", 10, 25],
};

// id -> [cost, durationMs, cosmeticPath] (EconomySinkManager.ItemType)
const SHOP_ITEMS = {
  rate_boost_24h: [50, 1 * DAY, null],
  rate_boost_7d: [250, 7 * DAY, null],
  rate_boost_14d: [400, 14 * DAY, null],
  rate_boost_30d: [750, 30 * DAY, null],
  rate_boost_90d: [1800, 90 * DAY, null],
  avatar_frame_flame: [120, 0, "cosmetics/avatarFrameFlame"],
  title_badge_pioneer: [200, 0, "cosmetics/titleBadgePioneer"],
  squad_war_entry: [100, 0, null],
  streak_freeze: [150, 0, null],
};

// ─── Engagement features ──────────────────────────────────────────────────────
const MISSION_KEYS = ["session", "spin", "flip"];
const MIN_AD_GAP_MS = 15 * 1000;
const COMEBACK_AFTER_MS = 7 * DAY;   // away this long -> next session mines at 2x
const COMEBACK_EVERY_MS = 30 * DAY;  // at most one comeback boost per 30 days // shortest realistic gap between two rewarded-ad claims
const MISSION_REWARD = 30;
const BOX_AMOUNTS = [5, 10, 20, 40, 0];
const BOX_WEIGHTS = [40, 30, 18, 7, 5]; // last slot = 1h 2x boost
const BOX_BOOST_MS = HOUR;
const LEVEL_THRESHOLDS = [0, 1, 3, 7, 14, 30, 60, 100, 180, 365]; // completed sessions
const LEVEL_TITLES = ["Newcomer", "Spark", "Prospector", "Digger", "Miner", "Driller",
  "Excavator", "Forgemaster", "Core Keeper", "Lynx Legend"];
const MAX_STREAK_FREEZES = 2;
const SQUAD_GOAL_TARGET = 3;
const SQUAD_GOAL_BONUS = 0.05;
const LEAGUE_TIERS = ["Bronze", "Silver", "Gold", "Platinum", "Diamond"];
const LEAGUE_GROUP_SIZE = 30;
const LEAGUE_MOVE = 5;
const LEAGUE_PRIZES = [100, 50, 25];
const CONTEST_PRIZES = [500, 250, 100];

const LEGACY_MAX_STARTER = 5000;
const LEGACY_TIER_GOLD = 100000;
const LEGACY_TIER_DIAMOND = 1000000;

const SEASON_DEFAULT_ANCHOR_NUMBER = 2;
const SEASON_DEFAULT_ANCHOR_START = 1795651200000;
const SEASON_DEFAULT_DURATION_DAYS = 90;

// ─── Small helpers ────────────────────────────────────────────────────────────

const num = (v, d = 0) => {
  const n = typeof v === "number" ? v : parseFloat(v);
  return Number.isFinite(n) ? n : d;
};
const round6 = (n) => Math.round(n * 1e6) / 1e6;

function requireAuth(context) {
  if (!context.auth) {
    throw new functions.https.HttpsError("unauthenticated", "Sign in required.");
  }
  return context.auth.uid;
}

function utcDay(ms) {
  return new Date(ms).toISOString().slice(0, 10);
}

/** ISO-8601 week key in UTC, e.g. "2026_W49" (EngagementFeaturesManager uses the same). */
function isoWeekKey(ms) {
  const d = new Date(ms);
  const date = new Date(Date.UTC(d.getUTCFullYear(), d.getUTCMonth(), d.getUTCDate()));
  const dayNum = date.getUTCDay() || 7;
  date.setUTCDate(date.getUTCDate() + 4 - dayNum);
  const yearStart = new Date(Date.UTC(date.getUTCFullYear(), 0, 1));
  const week = Math.ceil(((date - yearStart) / DAY + 1) / 7);
  return `${date.getUTCFullYear()}_W${week}`;
}

function rollWeighted(weights) {
  const total = weights.reduce((a, b) => a + b, 0);
  let r = Math.floor(Math.random() * total);
  for (let i = 0; i < weights.length; i++) {
    if (r < weights[i]) return i;
    r -= weights[i];
  }
  return weights.length - 1;
}

/** Adds LYX to both the lifetime and the season balance of a user object inside a transaction. */
function addCoins(user, amount) {
  if (!(amount > 0)) return;
  user.totalcoins = round6(num(user.totalcoins) + amount);
  user.seasonCoins = round6(num(user.seasonCoins) + amount);
  const week = isoWeekKey(Date.now());
  const we = user.weekEarn || {};
  user.weekEarn = {week, amount: round6((we.week === week ? num(we.amount) : 0) + amount)};
}

function weekEarned(user, week) {
  const we = (user && user.weekEarn) || {};
  return we.week === week ? num(we.amount) : 0;
}

function utcMonth(ms) {
  return new Date(ms).toISOString().slice(0, 7);
}

/** Today's mission state, reset at UTC midnight. */
function missionsFor(user, now) {
  const day = utcDay(now);
  const m = user.missions || {};
  return m.day === day ? Object.assign({}, m) : {day};
}

function markMission(user, key, now) {
  const m = missionsFor(user, now);
  m[key] = true;
  user.missions = m;
}

function levelFor(sessions) {
  let lvl = 0;
  for (let i = 0; i < LEVEL_THRESHOLDS.length; i++) if (sessions >= LEVEL_THRESHOLDS[i]) lvl = i;
  return {
    level: lvl + 1,
    title: LEVEL_TITLES[lvl],
    sessions,
    nextAt: lvl + 1 < LEVEL_THRESHOLDS.length ? LEVEL_THRESHOLDS[lvl + 1] : null,
  };
}

function displayName(u) {
  return (u && (u.username || u.displayName)) || "Lynx Node";
}

/**
 * Runs a transaction on /users/{uid}. `mutate(user)` changes `user` in place and returns a
 * result object, or returns {abort: true, ...} to leave the node untouched. The result of the
 * attempt that committed (or aborted) is returned.
 */
async function txUser(uid, mutate, opts) {
  let out = null;
  const res = await db.ref(`users/${uid}`).transaction((user) => {
    if (user === null) {
      // Not cached yet: let the server re-run with real data (or confirm it's missing).
      out = {abort: true, reason: "no_user"};
      return null;
    }
    // Convert a legacy balance before any other change, so LYX is never credited to an
    // unconverted account (it would be divided by 100 later, or a new account holding 50+
    // LYX would be mistaken for a legacy one). migrateLegacy itself opts out.
    if (!(opts && opts.raw) && user.v2Migrated !== true) migrateInto(user);
    out = mutate(user) || {};
    if (out.abort) return undefined;
    return user;
  });
  if (!res.committed || (out && out.abort)) {
    return Object.assign({ok: false}, out || {abort: true});
  }
  return Object.assign({ok: true}, out, {snapshot: res.snapshot});
}

/**
 * Reads only the named fields of users/{uid} (one small read each) instead of the whole
 * record, which is what dominated the RTDB download bill. Returns null if all are missing.
 * Use it for checks and read-only replies, never to decide a balance change: those still go
 * through txUser, which reads the full record inside the transaction.
 */
async function readUserFields(uid, fields) {
  const snaps = await Promise.all(fields.map((f) => db.ref(`users/${uid}/${f}`).once("value")));
  const out = {};
  let any = false;
  fields.forEach((f, i) => {
    const v = snaps[i].val();
    if (v !== null) {
      out[f] = v;
      any = true;
    }
  });
  return any ? out : null;
}

/**
 * Trims one history list after a write (see historyTrim.js). Best effort: runs after the
 * balance change has committed and never fails the caller.
 */
async function trimQuietly(path, opts) {
  try {
    await history.trimHistory(db.ref(path), Object.assign({slackMs: history.DAY}, opts));
  } catch (e) {
    console.error("trimHistory", path, e);
  }
}

/**
 * Where a user's ledger lives. It used to be users/{uid}/ledger; outside the user record it is
 * no longer downloaded by every transaction and full read of /users/{uid}.
 */
const ledgerPath = (uid) => `userLedger/${uid}`;

/** Ledger: last 15 days, never fewer than the newest 50 (what the app shows). */
async function trimLedger(uid) {
  // Most ledgers hold fewer than keepMin entries but some older than the cutoff, so every
  // trim downloaded the newest 50 only to delete nothing. Trimming on ~1 write in 10 keeps
  // the list bounded (a few extra entries at most) for a tenth of the reads.
  if (Math.random() >= 0.1) return;
  const p = history.POLICY.ledger;
  await trimQuietly(ledgerPath(uid), {cutoffMs: Date.now() - p.days * history.DAY, keepMin: p.keepMin});
}

async function ledger(uid, type, amount, note) {
  if (!(amount > 0)) return;
  await db.ref(ledgerPath(uid)).push({
    type, amount: round6(amount), ts: admin.database.ServerValue.TIMESTAMP, note: note || null,
  });
  await trimLedger(uid);
}

/** The publicProfiles/{uid} record for a user (one shape for every writer). */
function publicProfileOf(u) {
  return {
    username: u.username || u.displayName || "Lynx Node",
    displayName: u.displayName || null,
    profilePicUrl: u.profilePicUrl || null,
    totalcoins: num(u.totalcoins),
    seasonCoins: num(u.seasonCoins),
    seasonLyx: num(u.seasonLyx),
    isOgFounder: u.isOgFounder === true,
    isOgLegend: u.isOgLegend === true,
    v2Migrated: u.v2Migrated === true,
    legacyCoinsSnapshot: num(u.legacyCoinsSnapshot) || num(u.legacyTotalCoins),
    emailVerified: u.emailVerified === true,
    verifiedReferrals: num(u.verifiedReferrals),
    lastActive: Math.max(num(u.lastActiveAt), num(u.lastActive), num(u.sessionStartAt), num(u.lastStreakClaimAt)),
  };
}

/** Public, read-only mirror used by leaderboards (users/* is readable only by its owner). */
async function syncPublicProfile(uid, user) {
  const u = user || (await db.ref(`users/${uid}`).once("value")).val();
  if (!u) {
    await db.ref(`publicProfiles/${uid}`).remove();
    return;
  }
  await db.ref(`publicProfiles/${uid}`).set(publicProfileOf(u));
  const lg = u.league;
  const week = isoWeekKey(Date.now());
  if (lg && lg.week === week) {
    await db.ref(`leagueGroups/${week}/${num(lg.tier)}/${num(lg.group)}/${uid}`)
      .update({name: displayName(u), earned: weekEarned(u, week)});
  }
}

async function readConfig() {
  const snap = await db.ref("config/network").once("value");
  return snap.val() || {};
}

/** Halvings reached: 0 below 10k users, 1 from 10k, 2 from 50k, 3 from 250k. */
function halvingStep(config) {
  const users = num((config || {}).currentUsersCount, 1);
  return HALVING_AT.filter((t) => users >= t).length;
}

/** Base LYX, base LYX/hr and bonus cap for a session starting now. */
function sessionTerms(config) {
  const f = Math.pow(2, halvingStep(config));
  const baseLyx = BASE_SESSION_LYX / f;
  return {baseLyx, baseRate: baseLyx / 24, bonusCap: SESSION_BONUS_CAP / f};
}

function baseRateFrom(config) {
  const explicit = num(config.baseRate);
  if (explicit > 0) return explicit;
  const users = num(config.currentUsersCount, 1);
  if (users >= 250000) return 3.125;
  if (users >= 50000) return 6.25;
  if (users >= 10000) return 12.5;
  return DEFAULT_BASE_RATE;
}

/** A referred user counts toward the inviter's squad boost once verified and not flagged. */
function isVerifiedReferral(u) {
  if (!u) return false;
  if (u.multiAccountFlag === true || u.isBanned === true) return false;
  if (typeof u.referredBy === "string" && u.referredBy.startsWith("REJECTED_")) return false;
  return u.referralVerified === true
    || u.referralStatus === "verified"
    || num(u.v2ActiveDays) >= 3;
}

async function countVerifiedReferrals(uid) {
  const snap = await db.ref("users").orderByChild("referredBy").equalTo(uid).limitToFirst(500).once("value");
  let total = 0;
  let verified = 0;
  let activeToday = 0;
  let activeVerified = 0; // verified AND mining right now: the only ones that boost the rate
  const now = Date.now();
  const since = now - DAY;
  snap.forEach((c) => {
    if (c.key === uid) return;
    total++;
    const u = c.val();
    const isVerified = isVerifiedReferral(u);
    if (isVerified) verified++;
    if (isVerified && u.isSessionActive === true && num(u.sessionEndAt) > now) activeVerified++;
    if (u && num(u.sessionStartAt) > since && u.multiAccountFlag !== true) activeToday++;
  });
  return {total, verified, activeToday, activeVerified};
}

function trustCircleCount(user) {
  let n = 0;
  const circle = user.trustCircle || {};
  for (const k of Object.keys(circle)) {
    if (circle[k] && circle[k].verified === true) n++;
  }
  return Math.min(TRUST_MAX_MEMBERS, n);
}

/**
 * Effective LYX/hour for a session starting now, from server data only: the fixed Season 2
 * base rate times every multiplier. Settlement pays the base part (<= 500) and the part above
 * the base as bonus (<= SESSION_BONUS_CAP). activeReferrals = verified referrals mining now.
 */
function effectiveRate(user, config, activeReferrals, now, squadActiveToday) {
  const base = sessionTerms(config).baseRate;
  const maxSquad = user.isAmbassador === true ? 50 : 10;
  const squad = Math.max(0, Math.min(maxSquad, activeReferrals)) * SQUAD_BOOST_PER_MEMBER;
  const trust = trustCircleCount(user) * TRUST_BOOST_PER_MEMBER;
  const og = user.isOgLegend === true ? OG_BOOST : 0;
  const ad2x = num(user.boostExpiresAt) > now ? 2 : 1;
  const ms = user.dailyBoostMilestone || {};
  const milestone = num(ms.boostUntil) > now ? MILESTONE_MULT : 1;
  const squadGoal = num(squadActiveToday) >= SQUAD_GOAL_TARGET ? SQUAD_GOAL_BONUS : 0;
  return base * (1 + og + trust + squad + squadGoal) * ad2x * milestone;
}

/**
 * Rate used to settle a session that has no stored sessionEffectiveRate (started by an
 * older app version, or written before the rate field existed). Without this such sessions
 * settled at 0 LYX and the live counter in the app never moved. No ad/milestone multipliers:
 * those can't be proven for a session the server didn't start.
 */
function fallbackSessionRate(user, config) {
  const base = baseRateFrom(config || {});
  const maxSquad = user.isAmbassador === true ? 50 : 10;
  const squad = Math.max(0, Math.min(maxSquad, num(user.verifiedReferrals))) * SQUAD_BOOST_PER_MEMBER;
  const trust = trustCircleCount(user) * TRUST_BOOST_PER_MEMBER;
  const og = user.isOgLegend === true ? OG_BOOST : 0;
  return base * (1 + og + trust + squad);
}

function sessionEnd(user) {
  const start = num(user.sessionStartAt);
  const end = num(user.sessionEndAt);
  return end > 0 ? end : start + SESSION_MS;
}

function boostSegments(user) {
  const raw = user.sessionBoostSegments;
  if (!raw) return [];
  return (Array.isArray(raw) ? raw : Object.values(raw)).filter((g) => g && num(g.to) > num(g.from));
}

/**
 * A 2x boost granted while a session is running (ad, flip/spin jackpot, shop) used to do
 * nothing until the NEXT session, because the rate is locked at session start. This records
 * the newly boosted window [from, to] (clipped to the session) as an extra-rate segment that
 * settlement pays on top. Sessions that already started at 2x get nothing extra (they earn
 * 2x for all 24h), and sessions started before this field existed (sessionAd2x unset) are
 * left alone so they can never become 4x.
 */
function addBoostSegment(user, from, to, now) {
  const start = num(user.sessionStartAt);
  if (!(start > num(user.lastSettledSessionStartTime)) || user.isSessionActive !== true) return;
  if (user.sessionAd2x !== false) return;
  const rate = num(user.sessionEffectiveRate);
  if (!(rate > 0)) return;
  const a = Math.max(from, start, now);
  const b = Math.min(to, sessionEnd(user));
  if (b <= a) return;
  const segs = boostSegments(user);
  segs.push({from: a, to: b, extra: round6(rate)});
  user.sessionBoostSegments = segs;
}

/** Applies a boost window ending at `until` and records the part that is new as a segment. */
function grantBoost(user, until, now) {
  const prev = num(user.boostExpiresAt);
  if (until > prev) addBoostSegment(user, Math.max(now, prev), until, now);
  user.boostExpiresAt = Math.max(prev, until);
}

/**
 * Settles the stored session into `user` (inside a transaction). Returns the LYX credited
 * (0 if nothing was due). `force` settles an unfinished session up to `now` (used when a new
 * session replaces it).
 */
function settleInto(user, now, force, config) {
  const start = num(user.sessionStartAt);
  const settled = num(user.lastSettledSessionStartTime);
  if (!(start > 0) || start <= settled) return {amount: 0, start: 0};
  const end = sessionEnd(user);
  if (!force && now < end) return {amount: 0, start: 0};

  const stored = num(user.sessionEffectiveRate);
  const rate = stored > 0 ? stored : fallbackSessionRate(user, config);
  const upto = Math.min(now, end);
  const elapsed = Math.min(Math.max(0, upto - start), SESSION_MS);
  let raw = (elapsed / HOUR) * rate;
  for (const g of boostSegments(user)) {
    const ms = Math.min(num(g.to), upto) - Math.max(num(g.from), start);
    if (ms > 0) raw += (ms / HOUR) * Math.max(0, num(g.extra));
  }
  let amount;
  let baseAmt = 0;
  let bonusAmt = 0;
  const baseRate = num(user.sessionBaseRate);
  if (baseRate > 0) {
    // Base/bonus session: base accrues at the base rate up to the session's base cap;
    // everything the multipliers and boost windows add on top is bonus, capped per session.
    // Caps stored at session start (halving-aware); sessions started before they were
    // stored use the pre-halving 500 / 250.
    const baseCap = num(user.sessionBaseCap) > 0 ? num(user.sessionBaseCap) : BASE_SESSION_LYX;
    const bonusCap = num(user.sessionBonusCap) > 0 ? num(user.sessionBonusCap) : SESSION_BONUS_CAP;
    const baseRaw = (elapsed / HOUR) * baseRate;
    baseAmt = Math.min(baseCap, baseRaw);
    bonusAmt = Math.min(bonusCap, Math.max(0, raw - baseRaw));
    amount = baseAmt + bonusAmt;
  } else {
    amount = Math.min(MAX_SESSION_EARNING, raw); // session started before the split
  }

  // Legacy marker: older app versions credited sessions themselves.
  const legacy = num(user.lastClaimedSessionStart);
  if (legacy >= start && legacy <= end) amount = 0;
  amount = round6(Math.max(0, amount));

  user.lastSettledSessionStartTime = start;
  user.isSessionActive = false;
  user.session = Object.assign({}, user.session || {}, {isSessionActive: false});
  if (amount > 0) {
    addCoins(user, amount);
    user.sessionEarnings = round6(num(user.sessionEarnings) + amount);
    user.lastSessionBase = round6(baseAmt);
    user.lastSessionBonus = round6(bonusAmt);
    user.sessionsCompleted = num(user.sessionsCompleted, num(user.v2ActiveDays)) + 1;
    user.mysteryBox = {available: true, sessionStart: start};
  }
  const mining = user.mining || {};
  const mStart = num(mining.startTime);
  if (mStart >= start && mStart <= end) {
    user.lastClaimedSessionStart = mStart;
    user.mining = Object.assign({}, mining, {lastCompletedSession: mStart, isMiningActive: false, startTime: 0});
  }

  // Weekly 5-session challenge (WeeklyChallengeManager).
  let weeklyReward = 0;
  if (amount > 0) {
    const week = isoWeekKey(now);
    const wc = user.weeklyChallenge || {};
    let count = wc.weekKey === week ? num(wc.sessionCount) : 0;
    let claimed = wc.weekKey === week ? wc.rewardClaimed === true : false;
    count = Math.min(WEEKLY_CHALLENGE_TARGET, count + 1);
    if (count >= WEEKLY_CHALLENGE_TARGET && !claimed) {
      claimed = true;
      weeklyReward = WEEKLY_CHALLENGE_REWARD;
      addCoins(user, weeklyReward);
      user.badges = Object.assign({}, user.badges || {}, {weekly_miner: true});
    }
    user.weeklyChallenge = Object.assign({}, wc, {
      weekKey: week, sessionCount: count, rewardClaimed: claimed, lastSessionAt: now,
    });
  }

  // One-time welcome grant and invite bonus on the first paid session (LedgerManager).
  let welcome = 0;
  let invite = 0;
  if (amount > 0 && user.welcomeGrantClaimed !== true) {
    user.welcomeGrantClaimed = true;
    welcome = WELCOME_GRANT;
    addCoins(user, welcome);
  }
  const ref = typeof user.referredBy === "string" ? user.referredBy : "";
  if (amount > 0 && user.inviteBonusClaimed !== true && ref && !ref.startsWith("REJECTED_")
      && user.multiAccountFlag !== true) {
    user.inviteBonusClaimed = true;
    invite = INVITE_BONUS;
    addCoins(user, invite);
  }

  return {amount, start, weeklyReward, welcome, invite, referrer: ref};
}

/** Side effects after a committed settlement: history, referrer commission/bonus. */
async function afterSettle(uid, s, user) {
  if (!s || !(s.amount > 0)) return;
  await ledger(uid, "SESSION_CLAIM", s.amount, "Mining session claim");
  if (s.weeklyReward > 0) await ledger(uid, "WEEKLY_CHALLENGE", s.weeklyReward, "Completed Weekly 5-Session Challenge");
  if (s.welcome > 0) await ledger(uid, "WELCOME_GRANT", s.welcome, "Verified pioneer welcome grant");
  if (s.invite > 0) await ledger(uid, "INVITE_BONUS", s.invite, "Invite bonus (recruited a verified friend)");

  const referrer = s.referrer;
  if (!referrer || referrer === uid || referrer.startsWith("REJECTED_")) return;
  if (user && (user.multiAccountFlag === true || user.isBanned === true)) return;

  const commission = round6(s.amount * COMMISSION_RATE);
  const inviteForReferrer = s.invite > 0;
  const r = await txUser(referrer, (ru) => {
    let paid = 0;
    const given = ru.commissionFor || {};
    if (commission > 0 && num(given[uid]) < s.start) {
      ru.commissionFor = Object.assign({}, given, {[uid]: s.start});
      addCoins(ru, commission);
      paid += commission;
    }
    let bonus = 0;
    const bonusFor = ru.inviteBonusGivenFor || {};
    if (inviteForReferrer && !bonusFor[uid]) {
      ru.inviteBonusGivenFor = Object.assign({}, bonusFor, {[uid]: true});
      addCoins(ru, INVITE_BONUS);
      bonus = INVITE_BONUS;
    }
    if (!paid && !bonus) return {abort: true};
    return {paid, bonus};
  });
  if (r.ok) {
    if (r.paid > 0) {
      await db.ref(`users/${referrer}/commissions`).push({
        amount: r.paid, fromUser: uid, timestamp: admin.database.ServerValue.TIMESTAMP, type: "mining_commission",
      });
      // Squad standings only sum the current month: keep this month and last.
      await trimQuietly(`users/${referrer}/commissions`, {cutoffMs: history.commissionsCutoff(Date.now())});
      await ledger(referrer, "COMMISSION", r.paid, "Squad mining commission");
    }
    if (r.bonus > 0) await ledger(referrer, "INVITE_BONUS", r.bonus, "Invite bonus (friend joined & mined)");
    // Reuse the transaction's result instead of downloading the referrer's full record again.
    await syncPublicProfile(referrer, r.snapshot.val());
  }
}

// ─── Sessions ─────────────────────────────────────────────────────────────────

exports.startSession = functions.https.onCall(async (data, context) => {
  const uid = requireAuth(context);
  const now = Date.now();
  const [config, refs] = await Promise.all([readConfig(), countVerifiedReferrals(uid)]);

  const r = await txUser(uid, (user) => {
    if (user.isBanned === true) return {abort: true, reason: "banned"};
    if (num(user.sessionStartAt) > 0 && user.isSessionActive === true && now < sessionEnd(user)
        && num(user.sessionStartAt) > num(user.lastSettledSessionStartTime)) {
      return {abort: true, reason: "already_active"};
    }
    const lastEnd = num(user.sessionEndAt);
    const settled = settleInto(user, now, true, config);
    // Win-back: a returning miner whose last session ended 7+ days ago mines this session
    // at 2x (at most once per 30 days). Granted before the rate is locked so it applies.
    let comeback = false;
    if (lastEnd > 0 && now - lastEnd >= COMEBACK_AFTER_MS
        && now - num(user.comebackBoostAt) >= COMEBACK_EVERY_MS) {
      grantBoost(user, now + SESSION_MS, now);
      user.comebackBoostAt = now;
      comeback = true;
    }
    const rate = effectiveRate(user, config, refs.activeVerified, now, refs.activeToday);
    const end = now + SESSION_MS;
    user.squadActiveToday = refs.activeToday;
    markMission(user, "session", now);
    user.sessionAd2x = num(user.boostExpiresAt) > now;
    user.sessionBoostSegments = null;
    user.sessionStartAt = now;
    user.sessionEndAt = end;
    user.isSessionActive = true;
    user.sessionEffectiveRate = round6(rate);
    const terms = sessionTerms(config);
    user.sessionBaseRate = round6(terms.baseRate);
    user.sessionBaseCap = terms.baseLyx;
    user.sessionBonusCap = terms.bonusCap;
    user.activeReferrals = refs.activeVerified;
    user.verifiedReferrals = refs.verified;
    user.referralCount = refs.total;
    user.lastActive = now;
    user.session = Object.assign({}, user.session || {}, {sessionStartAt: now, sessionEndAt: end, isSessionActive: true});
    user.mining = Object.assign({}, user.mining || {}, {isMiningActive: true, startTime: now, lastUpdate: now});
    return {settled, rate, start: now, end, comeback, activeRefs: refs.activeVerified};
  });
  if (!r.ok) {
    if (r.reason === "already_active") throw new functions.https.HttpsError("failed-precondition", "Session already active.");
    if (r.reason === "banned") throw new functions.https.HttpsError("permission-denied", "Account restricted.");
    throw new functions.https.HttpsError("not-found", "Profile not found.");
  }
  const user = r.snapshot.val();
  await db.ref(`activeSessions/${uid}`).set(r.end);
  await ensureLeague(uid, user).catch((e) => console.error("ensureLeague", uid, e));
  await afterSettle(uid, r.settled, user);
  await syncPublicProfile(uid, user);
  return {
    sessionStartAt: r.start, sessionEndAt: r.end, rate: r.rate,
    settledLyx: r.settled ? r.settled.amount : 0,
    comebackBoost: r.comeback === true,
    baseRate: num(user.sessionBaseRate), baseCap: num(user.sessionBaseCap), bonusCap: num(user.sessionBonusCap),
    activeReferrals: r.activeRefs,
  };
});

exports.settleSession = functions.https.onCall(async (data, context) => {
  const uid = requireAuth(context);
  const now = Date.now();
  // Called on every app open; usually nothing is due. Same test as settleInto (non-forced):
  // skip the full-record transaction unless an ended, unsettled session exists.
  const pre = (await readUserFields(uid, ["sessionStartAt", "lastSettledSessionStartTime", "sessionEndAt"])) || {};
  const preStart = num(pre.sessionStartAt);
  if (!(preStart > 0) || preStart <= num(pre.lastSettledSessionStartTime) || now < sessionEnd(pre)) {
    return {credited: 0, sessionStartAt: 0};
  }
  const config = await readConfig();
  const r = await txUser(uid, (user) => {
    const s = settleInto(user, now, false, config);
    if (!s.start) return {abort: true};
    return {settled: s};
  });
  if (!r.ok) return {credited: 0, sessionStartAt: 0};
  const user = r.snapshot.val();
  await afterSettle(uid, r.settled, user);
  await syncPublicProfile(uid, user);
  return {credited: r.settled.amount, sessionStartAt: r.settled.start};
});

/**
 * Credits every session that ended in the last 6 hours, even if the user never opens the
 * app again. Without this a finished session was only paid the next time the app (or a
 * new session start) called settleSession. settleInto is exactly-once, so overlapping runs
 * and the app's own settleSession calls can never pay a session twice.
 */
exports.settleEndedSessions = functions
  .runWith({timeoutSeconds: 300, memory: "512MB"})
  .pubsub.schedule("every 15 minutes")
  .onRun(async () => {
    // Covers only the time since the last successful run (plus 5 min overlap), so each
    // ended session is downloaded about twice instead of ~24 times (the old fixed 6h window
    // re-read every recently ended user on every run). If a run fails, the cursor stays put
    // and the next run covers the gap; capped at 2 days (older: "settleBackfill" admin task).
    const now = Date.now();
    const cursorRef = db.ref("jobState/settleEndedSessionsAt");
    const last = num((await cursorRef.once("value")).val());
    const from = last > 0 ? Math.max(last - 5 * 60 * 1000, now - 2 * DAY) : now - 6 * HOUR;
    const failed = await settleDueSessions(from, now);
    // Hold the cursor back if any user failed, so the next run retries them.
    if (!failed) await cursorRef.set(now);
    return null;
  });

/**
 * Settles every ended, unsettled session whose end lies in [from, upTo]. The schedule passes
 * the time since its last successful run; the "settleBackfill" admin task passes 1 to catch sessions that ended before
 * the job existed (or during an outage) for users who haven't opened the app since.
 */
async function settleDueSessions(from, upTo) {
    const now = upTo || Date.now();
    const due = [];
    // Candidates from the Supabase mirror (session_end_at), then 2 small fields each from RTDB:
    // the RTDB range query downloaded every candidate's whole record just to compare them.
    const LIMIT = 5000;
    const uids = await supabaseStats.sessionsEndedBetween(from, now, LIMIT);
    if (uids && uids.length < LIMIT) {
      for (const uid of uids) {
        const u = await readUserFields(uid, ["sessionStartAt", "lastSettledSessionStartTime"]);
        if (u && num(u.sessionStartAt) > num(u.lastSettledSessionStartTime)) due.push(uid);
      }
    } else {
      // Mirror unavailable (or a full page that may be cut off): the RTDB query as before.
      const snap = await db.ref("users").orderByChild("sessionEndAt")
        .startAt(from).endAt(now).once("value");
      snap.forEach((c) => {
        const u = c.val() || {};
        if (num(u.sessionStartAt) > num(u.lastSettledSessionStartTime)) due.push(c.key);
      });
    }
    if (!due.length) return 0;
    let failed = 0;
    const config = await readConfig();
    for (const uid of due) {
      try {
        const r = await txUser(uid, (user) => {
          const s = settleInto(user, Date.now(), false, config);
          if (!s.start) return {abort: true};
          return {settled: s};
        });
        if (!r.ok) continue;
        const user = r.snapshot.val();
        await afterSettle(uid, r.settled, user);
        await syncPublicProfile(uid, user);
      } catch (e) {
        console.error("settleEndedSessions failed for", uid, e);
        failed++;
      }
    }
    console.log(`settleDueSessions: ${due.length} due since ${new Date(from).toISOString()}, ${failed} failed`);
    return failed;
}

/**
 * Real network numbers for the app (replaces the client's made-up "miners active now"):
 *  - stats/network/activeMiners: sessions still running (activeSessions index, pruned here)
 *  - stats/network/totalMined: LYX held across all public profiles
 *  - stats/network/totalUsers and config/network/currentUsersCount: Firebase Auth accounts
 *    (drives the halving tier unless config/network/baseRate is set explicitly)
 */
/** Number of /users records, via a shallow REST read (keys only, not whole profiles). */
async function countUserNodes() {
  const dbUrl = (JSON.parse(process.env.FIREBASE_CONFIG || "{}").databaseURL || "").replace(/\/$/, "");
  const cred = admin.app().options.credential || admin.credential.applicationDefault();
  const token = await cred.getAccessToken();
  const res = await fetch(`${dbUrl}/users.json?shallow=true`, {
    headers: {Authorization: `Bearer ${token.access_token}`},
  });
  if (!res.ok) throw new Error(`user count failed: ${res.status}`);
  return Object.keys((await res.json()) || {}).length;
}

async function updateNetworkStatsNow() {
  const now = Date.now();
  const active = (await db.ref("activeSessions").once("value")).val() || {};
  if (!Object.keys(active).length) {
    // First run: backfill from users whose session is still running.
    const snap = await db.ref("users").orderByChild("sessionEndAt").startAt(now).once("value");
    const add = {};
    snap.forEach((c) => {
      if (c.val() && c.val().isSessionActive === true) add[c.key] = num(c.val().sessionEndAt);
    });
    if (Object.keys(add).length) await db.ref("activeSessions").update(add);
    Object.assign(active, add);
  }
  const expired = {};
  let activeMiners = 0;
  for (const [uid, end] of Object.entries(active)) {
    if (num(end) > now) activeMiners++;
    else expired[uid] = null;
  }
  if (Object.keys(expired).length) await db.ref("activeSessions").update(expired);

  const prev = (await db.ref("stats/network").once("value")).val() || {};

  // totalMined and totalUsers (shallow read of every /users key) only refresh hourly;
  // activeMiners above still updates every run.
  let totalMined = num(prev.totalMined);
  let totalUsers = num(prev.totalUsers);
  let totalsAt = num(prev.totalsAt);
  const needTotals = now - totalsAt >= HOUR || !totalUsers;
  const needWeekly = now - num(prev.weeklyAt) >= 6 * HOUR;
  // Both heavy figures come from the Supabase mirror (one small query) instead of downloading
  // all of /publicProfiles and every week-miner's full record; RTDB is the fallback.
  const sb = (needTotals || needWeekly) ? await supabaseStats.networkStats(now - 6 * DAY) : null;
  if (needTotals) {
    if (sb) {
      totalMined = sb.totalMined;
    } else {
      totalMined = 0;
      const profiles = (await db.ref("publicProfiles").once("value")).val() || {};
      for (const p of Object.values(profiles)) totalMined += Math.max(0, num(p && p.totalcoins));
    }
    totalUsers = await countUserNodes();
    totalsAt = now;
  }

  // Weekly figures (miners this week, countries, paging Auth for sign-ups) refresh every 6 hours.
  let activeWeek = num(prev.activeWeek);
  let joinedWeek = num(prev.joinedWeek);
  let weeklyAt = num(prev.weeklyAt);
  if (needWeekly) {
    // Mined in the last 7 days = a session that ended (or ends) after now - 6 days.
    let top;
    if (sb) {
      activeWeek = sb.activeWeek;
      top = sb.countries;
    } else {
      const wk = await db.ref("users").orderByChild("sessionEndAt").startAt(now - 6 * DAY).once("value");
      activeWeek = wk.numChildren();
      // Miners this week per country (top 10), for the app's country board.
      const byCountry = {};
      wk.forEach((c) => {
        const cc = validCountry(c.child("country").val());
        if (cc) byCountry[cc] = (byCountry[cc] || 0) + 1;
      });
      top = Object.entries(byCountry).sort((a, b) => b[1] - a[1]).slice(0, 10);
    }
    await db.ref("stats/countries").set(top.length ? Object.fromEntries(top) : null);
    // Sign-ups in the last 7 days, from Firebase Auth (users/{uid}/createdAt isn't set by
    // every sign-up path, e.g. Google sign-in on the Login screen).
    joinedWeek = 0;
    let pageToken;
    do {
      const page = await admin.auth().listUsers(1000, pageToken);
      for (const u of page.users) {
        if (Date.parse(u.metadata.creationTime) >= now - 7 * DAY) joinedWeek++;
      }
      pageToken = page.pageToken;
    } while (pageToken);
    weeklyAt = now;
  }

  await db.ref("stats/network").set({
    activeMiners, totalMined: Math.round(totalMined), totalUsers, totalsAt,
    activeWeek, joinedWeek, weeklyAt,
    updatedAt: admin.database.ServerValue.TIMESTAMP,
  });
  // Every app keeps a live listener on config/network: write only when recounted (hourly).
  if (totalsAt === now) await db.ref("config/network/currentUsersCount").set(totalUsers);

  // Hourly history for the app's 24h "miners active" chart (last 25 hours kept).
  const hourKey = String(Math.floor(now / HOUR) * HOUR);
  await db.ref(`stats/minersHistory/${hourKey}`).set(activeMiners);
  const old = await db.ref("stats/minersHistory").orderByKey().endAt(String(now - 25 * HOUR)).once("value");
  const drop = {};
  old.forEach((c) => {
    drop[c.key] = null;
  });
  if (Object.keys(drop).length) await db.ref("stats/minersHistory").update(drop);
  return {activeMiners, totalMined: Math.round(totalMined), totalUsers};
}

/**
 * Retention pushes, hourly (type "custom", which every app version displays):
 *  - Streak saver: ~3h before a 2+ day daily streak would reset (48h after the last claim).
 *  - Win-back: 7 days after the last session ended, tell them their next session is 2x
 *    (startSession grants it).
 */
exports.sendRetentionNudges = functions
  .runWith({timeoutSeconds: 300, memory: "512MB"})
  .pubsub.schedule("every 1 hours")
  .onRun(async () => {
    const now = Date.now();
    const STREAK_RESET = 48 * HOUR;
    const msgs = [];
    const updates = {};

    const streakSnap = await db.ref("users").orderByChild("lastStreakClaimAt")
      .startAt(now - STREAK_RESET + 2 * HOUR).endAt(now - STREAK_RESET + 3 * HOUR).once("value");
    streakSnap.forEach((c) => {
      const u = c.val() || {};
      const claimAt = num(u.lastStreakClaimAt);
      const streak = num(u.streakCount);
      if (!u.fcmToken || streak < 2 || num(u.streakWarnFor) === claimAt) return;
      updates[`users/${c.key}/streakWarnFor`] = claimAt;
      msgs.push({token: u.fcmToken, data: {
        type: "custom", deepLink: "home",
        notificationId: `streak_${c.key}_${claimAt}`,
        title: `Your ${streak}-day streak ends in under 3 hours`,
        body: "Start today's mining session and claim your streak reward to keep it going.",
      }});
    });

    const awaySnap = await db.ref("users").orderByChild("sessionEndAt")
      .startAt(now - 7 * DAY - HOUR).endAt(now - 7 * DAY).once("value");
    awaySnap.forEach((c) => {
      const u = c.val() || {};
      const end = num(u.sessionEndAt);
      if (!u.fcmToken || u.isBanned === true || num(u.comebackNotifiedFor) === end) return;
      if (now - num(u.comebackBoostAt) < COMEBACK_EVERY_MS) return;
      // This counts as a win-back message, so the evening campaign (winback.js) won't push
      // the same user again today.
      if (now - num(u.lastWinbackAt) < 14 * DAY || num(u.winbackCount) >= 4) return;
      updates[`users/${c.key}/comebackNotifiedFor`] = end;
      updates[`users/${c.key}/lastWinbackAt`] = now;
      updates[`users/${c.key}/winbackCount`] = num(u.winbackCount) + 1;
      msgs.push({token: u.fcmToken, data: {
        type: "custom", deepLink: "mining",
        notificationId: `comeback_${c.key}_${end}`,
        title: "We saved you a 2x boost",
        body: "Start a session today and it mines at double speed for the full 24 hours.",
      }});
    });

    if (Object.keys(updates).length) await db.ref().update(updates);
    for (let i = 0; i < msgs.length; i += 500) {
      const res = await fcm.sendEach(msgs.slice(i, i + 500));
      console.log(`Retention nudges sent: ${res.successCount}/${Math.min(500, msgs.length - i)}`);
    }
    return null;
  });

exports.updateNetworkStats = functions
  .runWith({timeoutSeconds: 300, memory: "512MB"})
  .pubsub.schedule("every 15 minutes")
  .onRun(async () => {
    await updateNetworkStatsNow();
    return null;
  });

// ─── Boost ads & daily milestone ──────────────────────────────────────────────

/**
 * Called after a rewarded "2x boost" ad. Extends (never shortens) the 2x window, counts the
 * day's boosts (max 10) and grants the 5-boost milestone (+250 LYX, +15% rate for 24h) once
 * per UTC day.
 */
exports.recordBoostAd = functions.https.onCall(adVerify.adGated({ok: () => true, reject: adRejectError}, async (data, context) => {
  const uid = requireAuth(context);
  const now = Date.now();
  const today = utcDay(now);
  const r = await txUser(uid, (user) => {
    const ms = user.dailyBoostMilestone || {};
    let watched = ms.day === today ? num(ms.watched) : 0;
    let claimed = ms.day === today ? ms.claimed === true : false;
    if (watched >= MAX_DAILY_AD_BOOSTS) return {abort: true, reason: "daily_limit"};
    // Ad views aren't server-verified (no AdMob SSV yet), so at least require the time a
    // real rewarded ad takes between claims: blocks scripts claiming 5 "ads" in a second.
    if (ms.day === today && now - num(ms.lastAt) < MIN_AD_GAP_MS) return {abort: true, reason: "too_fast"};
    watched += 1;
    let granted = false;
    let boostUntil = num(ms.boostUntil);
    if (watched >= MILESTONE_TARGET && !claimed) {
      claimed = true;
      granted = true;
      boostUntil = now + MILESTONE_BOOST_MS;
      addCoins(user, MILESTONE_REWARD);
    }
    user.dailyBoostMilestone = {day: today, watched, claimed, boostUntil, lastAt: now};
    user.dailyBoostCount = watched;
    grantBoost(user, now + AD_BOOST_MS, now);
    return {watched, granted, boostExpiresAt: user.boostExpiresAt, boostUntil};
  });
  if (!r.ok) {
    if (r.reason === "daily_limit") throw new functions.https.HttpsError("resource-exhausted", "Daily boost limit reached.");
    if (r.reason === "too_fast") throw new functions.https.HttpsError("resource-exhausted", "Please wait a few seconds before the next ad.");
    throw new functions.https.HttpsError("not-found", "Profile not found.");
  }
  if (r.granted) {
    await ledger(uid, "DAILY_MILESTONE", MILESTONE_REWARD, "Daily Boost Milestone (5/5)");
    await syncPublicProfile(uid, r.snapshot.val());
  }
  return {watched: r.watched, milestoneGranted: r.granted, boostExpiresAt: r.boostExpiresAt, milestoneBoostUntil: r.boostUntil};
}));

// ─── Daily flip & spin ───────────────────────────────────────────────────────

exports.claimFlip = functions.https.onCall(adVerify.adGated({ok: statusOk, reject: adRejectStatus}, async (data, context) => {
  const uid = requireAuth(context);
  const now = Date.now();
  const today = utcDay(now);
  const index = rollWeighted(FLIP_WEIGHTS);
  const amount = FLIP_AMOUNTS[index];
  const jackpot = index === FLIP_JACKPOT;

  const r = await txUser(uid, (user) => {
    const used = user.lastFlipDayUtc === today ? num(user.flipsUsedToday) : 0;
    if (used >= FLIPS_PER_DAY) return {abort: true, reason: "no_flips"};
    user.lastFlipDayUtc = today;
    user.flipsUsedToday = used + 1;
    markMission(user, "flip", now);
    if (jackpot) {
      grantBoost(user, now + FLIP_JACKPOT_MS, now);
    } else {
      addCoins(user, amount);
    }
    return {remaining: FLIPS_PER_DAY - used - 1};
  });
  if (!r.ok) {
    if (r.reason === "no_flips") return {status: "REJECTED", message: "No flips remaining today."};
    throw new functions.https.HttpsError("not-found", "Profile not found.");
  }
  if (amount > 0 && !jackpot) {
    await ledger(uid, "FLIP", amount, "Daily Flip Reward");
    await syncPublicProfile(uid, r.snapshot.val());
  }
  return {status: "OK", index, amount: jackpot ? 0 : amount, boost: jackpot, remaining: r.remaining};
}));

exports.claimSpin = functions.https.onCall(adVerify.adGated({ok: statusOk, reject: adRejectStatus,
  skip: (data) => !!(data && data.free)}, async (data, context) => {
  const uid = requireAuth(context);
  const free = !!(data && data.free);
  const now = Date.now();
  const today = utcDay(now);
  const index = rollWeighted(SPIN_WEIGHTS);
  const amount = SPIN_AMOUNTS[index];
  const jackpot = index === SPIN_JACKPOT;

  const r = await txUser(uid, (user) => {
    const st = user.spinState || {};
    const sameDay = st.dayKey === today;
    const used = sameDay ? num(st.spinsUsedToday) : 0;
    const last = sameDay ? num(st.lastSpinTimestamp) : 0;
    if (used >= SPINS_PER_DAY) return {abort: true, reason: "No spins left today - come back tomorrow."};
    const isFreeSlot = used === 0;
    if (free !== isFreeSlot) return {abort: true, reason: "Spin state changed - please try again."};
    if (!isFreeSlot && now - last < AD_SPIN_COOLDOWN_MS) return {abort: true, reason: "Next spin is still on cooldown."};
    user.spinState = {dayKey: today, spinsUsedToday: used + 1, lastSpinTimestamp: now};
    user.totalSpins = num(user.totalSpins) + 1;
    markMission(user, "spin", now);
    if (jackpot) {
      grantBoost(user, now + SPIN_JACKPOT_MS, now);
    } else {
      addCoins(user, amount);
    }
    return {};
  });
  if (!r.ok) {
    if (r.reason && r.reason !== "no_user") return {status: "REJECTED", message: r.reason};
    throw new functions.https.HttpsError("not-found", "Profile not found.");
  }
  if (amount > 0 && !jackpot) {
    await ledger(uid, "SPIN", amount, "Daily Spin Reward");
    await syncPublicProfile(uid, r.snapshot.val());
  }
  return {status: "OK", index, amount: jackpot ? 0 : amount, boost: jackpot};
}));

// ─── Streak milestones ───────────────────────────────────────────────────────

/** Grants every reached, unclaimed mining-streak milestone (claimedStreakMilestones). */
exports.claimStreakMilestones = functions.https.onCall(async (data, context) => {
  const uid = requireAuth(context);
  const r = await txUser(uid, (user) => {
    const streak = num(user.streakCount);
    const claimed = Object.assign({}, user.claimedStreakMilestones || {});
    const legacyClaimed = user.claimed_milestones || {};
    let total = 0;
    const granted = [];
    for (const days of Object.keys(STREAK_MILESTONES)) {
      if (streak < Number(days) || claimed[days] || legacyClaimed[days]) continue;
      claimed[days] = Date.now();
      total += STREAK_MILESTONES[days];
      granted.push(Number(days));
    }
    if (!granted.length) return {abort: true, reason: "none"};
    user.claimedStreakMilestones = claimed;
    addCoins(user, total);
    return {total, granted};
  });
  if (!r.ok) return {credited: 0, milestones: []};
  await ledger(uid, "STREAK_MILESTONE", r.total, "Streak milestone bonus");
  await syncPublicProfile(uid, r.snapshot.val());
  return {credited: r.total, milestones: r.granted};
});

// ─── Login calendar ──────────────────────────────────────────────────────────

exports.claimLoginCalendar = functions.https.onCall(adVerify.adGated({ok: statusOk, reject: adRejectStatus}, async (data, context) => {
  const uid = requireAuth(context);
  const now = Date.now();
  const week = isoWeekKey(now);
  const today = utcDay(now);
  const r = await txUser(uid, (user) => {
    const cal = user.loginCalendar || {};
    const w = Object.assign({}, cal[week] || {});
    if (w.lastClaimDate === today) return {abort: true, reason: "Already claimed today"};
    let day = 1;
    while (day <= 7 && w["day" + day] === true) day++;
    if (day > 7) return {abort: true, reason: "Week already complete"};
    const reward = CALENDAR_REWARDS[day - 1];
    let bonus = 0;
    w["day" + day] = true;
    w.lastClaimDate = today;
    if (day === 7 && w.weeklyBonusClaimed !== true) {
      const weeks = num(cal.totalWeeksCompleted);
      bonus = round6(CALENDAR_WEEKLY_BONUS * (1 + weeks * 0.1));
      w.weeklyBonusClaimed = true;
      cal.totalWeeksCompleted = weeks + 1;
    }
    cal[week] = w;
    user.loginCalendar = cal;
    addCoins(user, reward + bonus);
    return {day, reward, bonus};
  });
  if (!r.ok) {
    if (r.reason && r.reason !== "no_user") return {status: "REJECTED", message: r.reason};
    throw new functions.https.HttpsError("not-found", "Profile not found.");
  }
  await ledger(uid, "LOGIN_CALENDAR", r.reward + r.bonus, `Login calendar day ${r.day}`);
  await syncPublicProfile(uid, r.snapshot.val());
  return {status: "OK", day: r.day, reward: r.reward, weeklyBonus: r.bonus, weekKey: week};
}));

// ─── Achievements ────────────────────────────────────────────────────────────

exports.checkAchievements = functions.https.onCall(async (data, context) => {
  const uid = requireAuth(context);
  const refs = await countVerifiedReferrals(uid);
  const r = await txUser(uid, (user) => {
    const have = Object.assign({}, user.achievements || {});
    const stats = {
      coins: num(user.totalcoins),
      streak: num(user.streakCount),
      referrals: refs.verified,
      spins: num(user.totalSpins),
    };
    let total = 0;
    const unlocked = [];
    for (const id of Object.keys(ACHIEVEMENTS)) {
      const [field, threshold, reward] = ACHIEVEMENTS[id];
      if (have[id] || stats[field] < threshold) continue;
      have[id] = {unlockedAt: Date.now(), tokenReward: reward};
      total += reward;
      unlocked.push(id);
    }
    if (!unlocked.length) return {abort: true};
    user.achievements = have;
    addCoins(user, total);
    return {total, unlocked};
  });
  if (!r.ok) return {credited: 0, unlocked: []};
  await ledger(uid, "ACHIEVEMENT", r.total, "Achievement rewards");
  await syncPublicProfile(uid, r.snapshot.val());
  return {credited: r.total, unlocked: r.unlocked};
});

// ─── Shop (LYX sink) ─────────────────────────────────────────────────────────

exports.purchaseItem = functions.https.onCall(async (data, context) => {
  const uid = requireAuth(context);
  const id = data && typeof data.itemId === "string" ? data.itemId : "";
  const item = SHOP_ITEMS[id];
  if (!item) return {ok: false, reason: "unknown_item"};
  const [cost, durationMs, cosmeticPath] = item;
  const now = Date.now();

  let squadWarActive = true;
  if (id === "squad_war_entry") {
    const pool = (await db.ref("config/monthlyPool").once("value")).val() || {};
    squadWarActive = pool.active === true || num(pool.endsAt) > now;
  }

  const r = await txUser(uid, (user) => {
    if (cosmeticPath) {
      const [root, key] = cosmeticPath.split("/");
      if (user[root] && user[root][key] === true) return {abort: true, reason: "already_owned"};
    }
    if (id === "squad_war_entry" && !squadWarActive) return {abort: true, reason: "no_active_war"};
    if (id === "streak_freeze" && num(user.streakFreezes) >= MAX_STREAK_FREEZES) {
      return {abort: true, reason: "max_owned"};
    }
    if (num(user.totalcoins) < cost) return {abort: true, reason: "insufficient_balance"};
    user.totalcoins = round6(num(user.totalcoins) - cost);
    if (durationMs > 0) {
      grantBoost(user, Math.max(now, num(user.boostExpiresAt)) + durationMs, now);
    } else if (cosmeticPath) {
      const [root, key] = cosmeticPath.split("/");
      user[root] = Object.assign({}, user[root] || {}, {[key]: true});
    } else if (id === "squad_war_entry") {
      user.squadWarEnteredAt = now;
    } else if (id === "streak_freeze") {
      user.streakFreezes = num(user.streakFreezes) + 1;
    }
    return {balance: user.totalcoins, boostExpiresAt: num(user.boostExpiresAt)};
  });
  if (!r.ok) return {ok: false, reason: r.reason === "no_user" ? "sync_failed" : r.reason};
  await db.ref(ledgerPath(uid)).push({
    type: "PURCHASE", amount: -cost, ts: admin.database.ServerValue.TIMESTAMP, note: id,
  });
  await trimLedger(uid);
  await syncPublicProfile(uid, r.snapshot.val());
  return {ok: true, cost, balance: r.balance, boostExpiresAt: r.boostExpiresAt};
});

// ─── Referral binding & squad list ───────────────────────────────────────────

exports.bindReferral = functions.https.onCall(async (data, context) => {
  const uid = requireAuth(context);
  const code = String((data && data.code) || "").trim();
  const deviceId = String((data && data.deviceId) || "").trim();
  if (!code || code.length > 32) return {ok: false, message: "Enter a valid referral code"};

  const userSnap = await db.ref(`users/${uid}`).once("value");
  const user = userSnap.val() || {};
  if (user.referredBy) return {ok: false, message: "Referral code already bound to this account"};
  const own = String(user.referralCode || "");
  if (own && own.toUpperCase() === code.toUpperCase()) return {ok: false, message: "You cannot use your own referral code"};

  // Account age comes from Firebase Auth, which the client can't change. users/{uid}/createdAt
  // and joinedAt are client-writable (joinedAt freely, createdAt once if missing), so an old
  // account could set them to "now" and bind a referral code, farming referrer bonuses.
  let createdAt = 0;
  try {
    const authUser = await admin.auth().getUser(uid);
    createdAt = Date.parse(authUser.metadata.creationTime) || 0;
  } catch (e) {
    console.error("bindReferral: auth lookup failed", uid, e);
  }
  if (!createdAt) return {ok: false, message: "Unable to verify your account age. Please try again later."};
  if (Date.now() - createdAt > DAY) return {ok: false, message: "Referral code must be entered within 24 hours of account creation"};

  // Device must not belong to another account.
  if (deviceId) {
    const bound = (await db.ref(`devices/${deviceId}`).once("value")).val();
    if (bound && bound !== uid) {
      await db.ref(`users/${uid}`).update({multiAccountFlag: true, referredBy: "REJECTED_MULTI_DEVICE"});
      return {ok: false, message: "Device already registered to another account. Referral bonuses restricted."};
    }
  }

  let inviterUid = null;
  for (const variant of [code, code.toUpperCase(), code.toLowerCase()]) {
    const q = await db.ref("users").orderByChild("referralCode").equalTo(variant).limitToFirst(1).once("value");
    q.forEach((c) => {
      inviterUid = c.key;
    });
    if (inviterUid) break;
  }
  if (!inviterUid) return {ok: false, message: "Invalid referral code"};
  if (inviterUid === uid) return {ok: false, message: "You cannot use your own referral code"};

  const res = await db.ref(`users/${uid}/referredBy`).transaction((cur) => (cur ? undefined : inviterUid));
  if (!res.committed) return {ok: false, message: "Referral code already bound to this account"};
  await db.ref(`users/${uid}`).update({
    referredByCode: code, referralStatus: "pending", deviceId: deviceId || user.deviceId || null,
  });
  await db.ref(`user_referrals/${inviterUid}/${uid}`).set({
    userId: uid,
    username: user.username || "Lynx Node",
    joinDate: admin.database.ServerValue.TIMESTAMP,
    joinMethod: "Referral Code",
    status: "pending",
    isActive: false,
    totalCommission: 0,
  });
  return {ok: true, message: "Referral linked. Complete 3 active days to unlock your 500 LYX bonus."};
});

/** The caller's own referred users, with only the fields the squad screen shows. */
exports.getMyReferrals = functions.https.onCall(async (data, context) => {
  const uid = requireAuth(context);
  const now = Date.now();
  const snap = await db.ref("users").orderByChild("referredBy").equalTo(uid).limitToFirst(200).once("value");
  const list = [];
  let verified = 0;
  let activeToday = 0;
  snap.forEach((c) => {
    if (c.key === uid) return;
    const u = c.val() || {};
    const isVerified = isVerifiedReferral(u);
    if (isVerified) verified++;
    if (num(u.sessionStartAt) > now - DAY && u.multiAccountFlag !== true) activeToday++;
    const lastActiveAt = num(u.lastActiveAt) || num(u.lastActive);
    list.push({
      userId: c.key,
      username: u.username || u.displayName || "Lynx Pioneer",
      joinDate: num(u.createdAt) || num(u.joinedAt),
      v2ActiveDays: num(u.v2ActiveDays),
      status: isVerified ? "verified" : "pending",
      isActive: u.isSessionActive === true || (lastActiveAt > 0 && now - lastActiveAt < DAY),
      // The squad boost counts only verified members mining right now (same rule as
      // countVerifiedReferrals' activeVerified), so the app can show the boost it will get.
      miningNow: isVerified && u.isSessionActive === true && num(u.sessionEndAt) > now,
    });
  });
  await db.ref(`users/${uid}`).update({verifiedReferrals: verified, referralCount: list.length, squadActiveToday: activeToday});
  return {referrals: list, verified, total: list.length};
});

// ─── Account bookkeeping ─────────────────────────────────────────────────────

/** Counts one active day per UTC day (gates referral verification). */
exports.recordActiveDay = functions.https.onCall(async (data, context) => {
  const uid = requireAuth(context);
  const today = utcDay(Date.now());
  // Already recorded today (the usual case on every app open after the first): same result
  // as the transaction's abort, without downloading the whole record.
  const seen = await db.ref(`users/${uid}/daily_active_days/${today}`).once("value");
  if (seen.exists()) return {recorded: false, v2ActiveDays: null};
  const r = await txUser(uid, (user) => {
    const days = user.daily_active_days || {};
    if (days[today]) return {abort: true};
    user.daily_active_days = Object.assign({}, days, {[today]: Date.now()});
    user.v2ActiveDays = num(user.v2ActiveDays) + 1;
    user.lastActiveAt = Date.now();
    return {days: user.v2ActiveDays};
  });
  return {recorded: r.ok, v2ActiveDays: r.ok ? r.days : null};
});

/** Copies the Firebase Auth emailVerified flag (the referral fraud gate) into the profile. */
exports.syncEmailVerified = functions.https.onCall(async (data, context) => {
  const uid = requireAuth(context);
  const authUser = await admin.auth().getUser(uid);
  if (authUser.emailVerified) {
    await db.ref(`users/${uid}`).update({emailVerified: true, emailVerifiedAt: admin.database.ServerValue.TIMESTAMP});
  }
  return {emailVerified: authUser.emailVerified === true};
});

/** One-time Lynx 2.0 migration (LegacyMigrationManager): legacy balance -> starter LYX + OG tier. */
exports.migrateLegacy = functions.https.onCall(async (data, context) => {
  const uid = requireAuth(context);
  // Already migrated and reported (every user after their first open): answer from 4 small
  // fields, exactly what the transaction's abort branch returns.
  const pre = await readUserFields(uid, ["v2Migrated", "v2MigrationNotified", "isOgFounder", "legacyCoinsSnapshot"]);
  if (pre && pre.v2Migrated === true && pre.v2MigrationNotified !== false) {
    return {migrated: true, isNewMigration: false, isOgFounder: pre.isOgFounder === true,
      legacySnapshot: num(pre.legacyCoinsSnapshot), starterLyx: 0};
  }
  const r = await txUser(uid, (user) => {
    if (user.v2Migrated === true) {
      // Converted inside another call (txUser) and not yet reported: report it once, so the
      // app still shows the OG welcome.
      const pending = user.v2MigrationNotified === false;
      if (!pending) return {abort: true, fresh: false, og: user.isOgFounder === true, legacySnap: num(user.legacyCoinsSnapshot), starter: 0};
      user.v2MigrationNotified = true;
      const snap = num(user.legacyCoinsSnapshot);
      return {fresh: true, og: user.isOgFounder === true, legacySnap: snap,
        starter: snap > 50 ? Math.min(LEGACY_MAX_STARTER, Math.floor(snap / 100)) : 0};
    }
    const res = migrateInto(user);
    user.v2MigrationNotified = true;
    return res;
  }, {raw: true});
  if (r.abort && r.reason !== "no_user") {
    return {migrated: true, isNewMigration: false, isOgFounder: r.og, legacySnapshot: r.legacySnap, starterLyx: 0};
  }
  if (!r.ok) return {migrated: false};
  if (r.fresh) await syncPublicProfile(uid, r.snapshot.val());
  return {migrated: true, isNewMigration: r.fresh, isOgFounder: r.og, legacySnapshot: r.legacySnap, starterLyx: r.starter};
});

/** One-time legacy conversion, in place on a user object inside a transaction. */
function migrateInto(user) {
    user.v2MigrationNotified = false; // migrateLegacy reports it to the app once
    const old = num(user.totalcoins, num(user.totalCoins));
    if (old > 50) {
      const starter = Math.min(LEGACY_MAX_STARTER, Math.floor(old / 100));
      user.legacyCoins = old;
      user.legacyCoinsSnapshot = old;
      user.legacySnapshotAt = Date.now();
      user.totalcoins = starter;
      user.isOgFounder = true;
      user.ogTier = old >= LEGACY_TIER_DIAMOND ? "DIAMOND" : (old >= LEGACY_TIER_GOLD ? "GOLD" : "FOUNDER");
      user.v2Migrated = true;
      user.v2ActiveDays = Math.max(1, num(user.v2ActiveDays));
      return {fresh: true, og: true, legacySnap: old, starter};
    }
    user.legacyCoins = 0;
    user.legacyCoinsSnapshot = 0;
    user.isOgFounder = false;
    user.ogTier = "NONE";
    user.v2Migrated = true;
    return {fresh: true, og: false, legacySnap: 0, starter: 0};
}

/** Season rollover (SeasonRolloverService): archives and resets seasonCoins once per season. */
exports.rolloverSeason = functions.https.onCall(async (data, context) => {
  const uid = requireAuth(context);
  const config = await readConfig();
  const anchorNum = num(config.seasonAnchorNumber) > 0 ? num(config.seasonAnchorNumber) : SEASON_DEFAULT_ANCHOR_NUMBER;
  const anchorStart = num(config.seasonAnchorStartAt) > 0 ? num(config.seasonAnchorStartAt) : SEASON_DEFAULT_ANCHOR_START;
  const durDays = num(config.seasonDurationDays) > 0 ? num(config.seasonDurationDays) : SEASON_DEFAULT_DURATION_DAYS;
  const durMs = durDays * DAY;
  const now = Date.now();
  const elapsed = Math.max(0, Math.floor((now - anchorStart) / durMs));
  const current = anchorNum + elapsed;
  const seasonStart = anchorStart + elapsed * durMs;

  // Nothing to do (every open within a season): the transaction would only rewrite the same
  // values. Requires v2Migrated so txUser's legacy conversion still happens through here.
  const pre = await readUserFields(uid, ["v2Migrated", "season1SnapshotTaken", "legacyTotalCoins", "activeSeason", "seasonCoins"]);
  if (pre && pre.v2Migrated === true &&
      (pre.season1SnapshotTaken === true || num(pre.legacyTotalCoins) > 0) &&
      typeof pre.activeSeason === "number" && pre.activeSeason >= current) {
    return {activeSeason: current, seasonStartAt: seasonStart, seasonCoins: num(pre.seasonCoins), rolledOver: false};
  }

  const r = await txUser(uid, (user) => {
    let rolled = false;
    const history = Object.assign({}, user.season_history || {});
    if (user.season1SnapshotTaken !== true && num(user.legacyTotalCoins) <= 0) {
      const amt = num(user.totalcoins) > 0 ? num(user.totalcoins) : num(user.seasonCoins);
      user.legacyTotalCoins = amt;
      user.season1SnapshotTaken = true;
      history.season_1 = {season: 1, label: "Season 1", status: "archived", coins: amt, snapshottedAt: now};
    }
    const stored = user.activeSeason;
    if (typeof stored !== "number") {
      user.activeSeason = current;
    } else if (stored < current) {
      const oldStart = anchorStart + Math.max(0, stored - anchorNum) * durMs;
      history["season_" + stored] = {
        coins: num(user.seasonCoins),
        activeDays: num(user.v2ActiveDays),
        referrals: num(user.verifiedReferrals),
        seasonStartAt: oldStart,
        seasonEndAt: oldStart + durMs,
        archivedAt: now,
      };
      user.seasonCoins = 0;
      user.activeSeason = current;
      rolled = true;
    }
    user.season_history = history;
    return {rolled, seasonCoins: num(user.seasonCoins)};
  });
  if (!r.ok) return {activeSeason: current, seasonCoins: 0, rolledOver: false};
  if (r.rolled) await syncPublicProfile(uid, r.snapshot.val());
  return {activeSeason: current, seasonStartAt: seasonStart, seasonCoins: r.seasonCoins, rolledOver: r.rolled};
});

// ─── Engagement: leagues, missions, mystery box, contest, stats ────────────────

/** Puts the user in a 30-person group of their tier for the current ISO week (once). */
async function ensureLeague(uid, user) {
  const now = Date.now();
  const week = isoWeekKey(now);
  if (user.league && user.league.week === week) return user.league;
  const tier = Math.max(0, Math.min(LEAGUE_TIERS.length - 1, num(user.leagueTier)));
  let group = 0;
  await db.ref(`leagueMeta/${week}/${tier}`).transaction((m) => {
    const cur = m || {group: 0, count: 0};
    if (num(cur.count) >= LEAGUE_GROUP_SIZE) {
      cur.group = num(cur.group) + 1;
      cur.count = 0;
    }
    cur.count = num(cur.count) + 1;
    group = num(cur.group);
    return cur;
  });
  const league = {week, tier, group};
  await db.ref(`users/${uid}/league`).set(league);
  await db.ref(`leagueGroups/${week}/${tier}/${group}/${uid}`)
    .set({name: displayName(user), earned: weekEarned(user, week)});
  return league;
}

/** Called by verifyReferralsServerSide when a referral becomes verified. */
async function recordContestReferral(inviterUid) {
  if (!inviterUid || inviterUid.startsWith("REJECTED_")) return;
  const month = utcMonth(Date.now());
  const prof = (await db.ref(`publicProfiles/${inviterUid}`).once("value")).val() || {};
  await db.ref(`referralContest/${month}/${inviterUid}`).transaction((c) => ({
    name: displayName(prof),
    count: num(c && c.count) + 1,
  }));
}

function sumLedger(ledger, from, to) {
  let total = 0;
  for (const e of Object.values(ledger || {})) {
    const ts = num(e && e.ts);
    const amt = num(e && e.amount);
    if (ts >= from && ts < to && amt > 0) total += amt;
  }
  return round6(total);
}

/** Everything the Rewards hub shows, in one call. Read-only except league placement. */
const ENGAGEMENT_FIELDS = ["missions", "mysteryBox", "squadActiveToday", "sessionsCompleted", "v2ActiveDays",
  "streakFreezes", "lastLeagueResult", "streakCount", "league", "leagueTier", "weekEarn", "username",
  "displayName", "totalcoins"];
exports.getEngagement = functions.https.onCall(async (data, context) => {
  const uid = requireAuth(context);
  const now = Date.now();
  // Only the fields used below (and by missionsFor / ensureLeague / displayName / weekEarned),
  // not the whole record: this runs on every Home screen load.
  const user = await readUserFields(uid, ENGAGEMENT_FIELDS);
  if (!user) throw new functions.https.HttpsError("not-found", "Profile not found.");

  const m = missionsFor(user, now);
  const missions = {
    session: m.session === true, spin: m.spin === true, flip: m.flip === true,
    claimed: m.claimed === true, reward: MISSION_REWARD,
  };

  const league = await ensureLeague(uid, user);
  const groupSnap = await db.ref(`leagueGroups/${league.week}/${league.tier}/${league.group}`).once("value");
  const rows = [];
  groupSnap.forEach((c) => {
    const v = c.val() || {};
    rows.push({name: v.name || "Lynx Node", earned: round6(num(v.earned)), me: c.key === uid});
  });
  rows.sort((a, b) => b.earned - a.earned);
  const myRank = rows.findIndex((r) => r.me) + 1;

  const month = utcMonth(now);
  const contestSnap = await db.ref(`referralContest/${month}`).orderByChild("count").limitToLast(20).once("value");
  const top = [];
  contestSnap.forEach((c) => {
    const v = c.val() || {};
    top.push({name: v.name || "Lynx Node", count: num(v.count), me: c.key === uid});
  });
  top.sort((a, b) => b.count - a.count);
  const mine = (await db.ref(`referralContest/${month}/${uid}`).once("value")).val();

  const ledger = (await db.ref(ledgerPath(uid)).orderByChild("ts").startAt(now - 14 * DAY).once("value")).val();
  const sessions = num(user.sessionsCompleted, num(user.v2ActiveDays));

  return {
    missions,
    mysteryBox: !!(user.mysteryBox && user.mysteryBox.available === true),
    squad: {activeToday: num(user.squadActiveToday), target: SQUAD_GOAL_TARGET, bonusPct: SQUAD_GOAL_BONUS * 100},
    level: levelFor(sessions),
    streakFreezes: num(user.streakFreezes),
    maxStreakFreezes: MAX_STREAK_FREEZES,
    league: {
      tier: league.tier, tierName: LEAGUE_TIERS[league.tier], rank: myRank, size: rows.length,
      move: LEAGUE_MOVE, prizes: LEAGUE_PRIZES, standings: rows.slice(0, LEAGUE_GROUP_SIZE),
      lastResult: user.lastLeagueResult || null,
    },
    contest: {month, myCount: num(mine && mine.count), prizes: CONTEST_PRIZES, top},
    stats: {
      thisWeek: sumLedger(ledger, now - 7 * DAY, now + 1),
      lastWeek: sumLedger(ledger, now - 14 * DAY, now - 7 * DAY),
      streak: num(user.streakCount),
      sessions,
    },
  };
});

exports.claimDailyMissions = functions.https.onCall(async (data, context) => {
  const uid = requireAuth(context);
  const now = Date.now();
  const r = await txUser(uid, (user) => {
    const m = missionsFor(user, now);
    if (m.claimed === true) return {abort: true, reason: "Already claimed today."};
    if (!MISSION_KEYS.every((k) => m[k] === true)) return {abort: true, reason: "Finish all 3 missions first."};
    m.claimed = true;
    user.missions = m;
    addCoins(user, MISSION_REWARD);
    return {};
  });
  if (!r.ok) return {status: "REJECTED", message: r.reason === "no_user" ? "Profile not found." : r.reason};
  await ledger(uid, "DAILY_MISSIONS", MISSION_REWARD, "Daily missions complete");
  await syncPublicProfile(uid, r.snapshot.val());
  return {status: "OK", reward: MISSION_REWARD};
});

exports.openMysteryBox = functions.https.onCall(async (data, context) => {
  const uid = requireAuth(context);
  const now = Date.now();
  const index = rollWeighted(BOX_WEIGHTS);
  const amount = BOX_AMOUNTS[index];
  const boost = amount === 0;
  const r = await txUser(uid, (user) => {
    if (!user.mysteryBox || user.mysteryBox.available !== true) return {abort: true, reason: "No mystery box to open."};
    user.mysteryBox = {available: false, openedAt: now};
    if (boost) grantBoost(user, now + BOX_BOOST_MS, now);
    else addCoins(user, amount);
    return {boostExpiresAt: num(user.boostExpiresAt)};
  });
  if (!r.ok) return {status: "REJECTED", message: r.reason === "no_user" ? "Profile not found." : r.reason};
  if (!boost) {
    await ledger(uid, "MYSTERY_BOX", amount, "Session mystery box");
    await syncPublicProfile(uid, r.snapshot.val());
  }
  return {status: "OK", amount, boost, boostMinutes: boost ? BOX_BOOST_MS / 60000 : 0, boostExpiresAt: r.boostExpiresAt};
});

/** Monday 00:15 UTC: rank last week's groups, move tiers, pay the top 3 of each group. */
exports.rolloverLeagues = functions
  .runWith({timeoutSeconds: 540, memory: "512MB"})
  .pubsub.schedule("15 0 * * 1").timeZone("UTC")
  .onRun(async () => {
    const week = isoWeekKey(Date.now() - 2 * DAY);
    const done = await db.ref(`leagueResults/${week}/done`).transaction((d) => (d ? undefined : true));
    if (!done.committed) return null;
    const tiers = (await db.ref(`leagueGroups/${week}`).once("value")).val() || {};
    for (const [tierKey, groups] of Object.entries(tiers)) {
      const tier = num(tierKey);
      for (const members of Object.values(groups || {})) {
        const rows = Object.entries(members || {})
          .map(([uid, v]) => ({uid, earned: num(v && v.earned)}))
          .sort((a, b) => b.earned - a.earned);
        const n = rows.length;
        for (let i = 0; i < n; i++) {
          const {uid, earned} = rows[i];
          let newTier = tier;
          if (i < LEAGUE_MOVE && earned > 0) newTier = Math.min(LEAGUE_TIERS.length - 1, tier + 1);
          else if (n >= 2 * LEAGUE_MOVE && i >= n - LEAGUE_MOVE) newTier = Math.max(0, tier - 1);
          const prize = i < LEAGUE_PRIZES.length && earned > 0 ? LEAGUE_PRIZES[i] : 0;
          try {
            const r = await txUser(uid, (user) => {
              user.leagueTier = newTier;
              user.lastLeagueResult = {week, rank: i + 1, size: n, tier, newTier, prize};
              if (prize > 0) addCoins(user, prize);
              return {};
            });
            if (r.ok && prize > 0) {
              await ledger(uid, "LEAGUE_PRIZE", prize, `${LEAGUE_TIERS[tier]} league #${i + 1}`);
              await syncPublicProfile(uid, r.snapshot.val());
            }
          } catch (e) {
            console.error("rolloverLeagues", uid, e);
          }
        }
      }
    }
    return null;
  });

/** 1st of the month 00:30 UTC: pay last month's top 3 inviters. */
exports.payReferralContest = functions
  .runWith({timeoutSeconds: 300})
  .pubsub.schedule("30 0 1 * *").timeZone("UTC")
  .onRun(async () => {
    const month = utcMonth(Date.now() - 2 * DAY);
    const done = await db.ref(`referralContestResults/${month}/done`).transaction((d) => (d ? undefined : true));
    if (!done.committed) return null;
    const snap = await db.ref(`referralContest/${month}`).orderByChild("count").limitToLast(CONTEST_PRIZES.length).once("value");
    const rows = [];
    snap.forEach((c) => rows.push({uid: c.key, count: num(c.val() && c.val().count)}));
    rows.sort((a, b) => b.count - a.count);
    for (let i = 0; i < rows.length; i++) {
      const prize = CONTEST_PRIZES[i];
      if (!(rows[i].count > 0)) continue;
      const r = await txUser(rows[i].uid, (user) => {
        addCoins(user, prize);
        return {};
      });
      if (r.ok) {
        await ledger(rows[i].uid, "REFERRAL_CONTEST", prize, `Referral contest ${month} #${i + 1}`);
        await syncPublicProfile(rows[i].uid, r.snapshot.val());
      }
      await db.ref(`referralContestResults/${month}/winners/${i}`).set({uid: rows[i].uid, count: rows[i].count, prize});
    }
    return null;
  });

/** Keeps the public mirror's name/avatar in step when the user edits their profile. */
const profileFieldTrigger = (field) => functions.database
  .ref(`/users/{uid}/${field}`)
  .onWrite(async (change, context) => {
    if (change.before.val() === change.after.val()) return null;
    await syncPublicProfile(context.params.uid);
    return null;
  });
exports.onUsernameChange = profileFieldTrigger("username");
exports.onDisplayNameChange = profileFieldTrigger("displayName");
exports.onProfilePicChange = profileFieldTrigger("profilePicUrl");

/** Rebuilds the public mirror for the top users (also backfills existing accounts). */
async function refreshAllPublicProfiles() {
  for (const field of ["seasonCoins", "totalcoins"]) {
    const snap = await db.ref("users").orderByChild(field).limitToLast(5000).once("value");
    const updates = {};
    snap.forEach((c) => {
      // Same shape as syncPublicProfile. The old copy here left out verifiedReferrals and
      // lastActive, so each refresh wiped them (the Squad leaderboard sorts by
      // verifiedReferrals).
      updates[c.key] = publicProfileOf(c.val() || {});
    });
    if (Object.keys(updates).length) await db.ref("publicProfiles").update(updates);
  }
}

// Weekly safety net (was daily: 10,000 full user records a day). syncPublicProfile already
// updates a profile on every balance or name change.
exports.refreshPublicProfiles = functions
  .runWith({timeoutSeconds: 300, memory: "512MB"})
  .pubsub.schedule("every 168 hours")
  .onRun(async () => {
    await refreshAllPublicProfiles();
    return null;
  });

/**
 * Admin-only maintenance hook: an admin (Firebase console / CLI - the rules give clients no
 * access to /adminTasks) writes /adminTasks/<name>, the task runs here, and the entry is
 * removed. Supported: "refreshPublicProfiles".
 */
exports.onAdminTask = functions
  .runWith({timeoutSeconds: 300, memory: "512MB"})
  .database.ref("/adminTasks/{task}")
  .onCreate(async (snap, context) => {
    if (context.params.task === "refreshPublicProfiles") await refreshAllPublicProfiles();
    if (context.params.task === "updateNetworkStats") await updateNetworkStatsNow();
    if (context.params.task === "settleBackfill") await settleDueSessions(1);
    await snap.ref.remove();
    return null;
  });

// Account deletion: the app deletes the Auth account (after re-authenticating) and the
// server removes the user's data, which the client can't (economy fields are server-only).
exports.onUserDeleted = functions.auth.user().onDelete(async (authUser) => {
  const uid = authUser.uid;
  await db.ref().update({
    [`users/${uid}`]: null,
    [`publicProfiles/${uid}`]: null,
    [`activeSessions/${uid}`]: null,
  });
  console.log(`Deleted data for removed account ${uid}`);
  return null;
});

// ─── Activity feed ───────────────────────────────────────────────────────────
// Real events only (sign-ups, streak milestones, squad growth), first name + country,
// newest 60 kept at /feed. The app shows the latest few on Home.
function feedName(u) {
  const raw = String((u && (u.username || u.displayName)) || "").trim().split(/[\s._]+/)[0] || "";
  const clean = raw.replace(/[^A-Za-z]/g, "").slice(0, 12);
  return clean.length >= 3 ? clean.charAt(0).toUpperCase() + clean.slice(1).toLowerCase() : "A pioneer";
}
function validCountry(c) {
  return typeof c === "string" && /^[a-z]{2}$/.test(c) ? c : null;
}
async function pushFeed(type, u, value) {
  try {
    await db.ref("feed").push({
      type, name: feedName(u), country: validCountry(u && u.country),
      value: num(value), at: admin.database.ServerValue.TIMESTAMP,
    });
    const snap = await db.ref("feed").orderByKey().once("value");
    const n = snap.numChildren();
    if (n > 80) {
      const del = {};
      let i = 0;
      snap.forEach((c) => {
        if (i++ < n - 60) del[c.key] = null;
      });
      await db.ref("feed").update(del);
    }
  } catch (e) {
    console.error("pushFeed", type, e);
  }
}

/**
 * Adds LYX to totalcoins only (like the old direct balance transactions), converting a
 * legacy account first so the credit is never divided by 100 later. Returns false if the
 * user does not exist.
 */
async function creditBalance(uid, amount) {
  const r = await txUser(uid, (user) => {
    user.totalcoins = round6(num(user.totalcoins) + amount);
    return {};
  });
  return r.ok;
}

/** For whole-user transactions outside txUser: convert a legacy account in place first. */
function ensureMigrated(user) {
  if (user && user.v2Migrated !== true) migrateInto(user);
}

module.exports.helpers = {syncPublicProfile, isVerifiedReferral, isoWeekKey, recordContestReferral, pushFeed, ledger, trimQuietly,
  creditBalance, ensureMigrated};
