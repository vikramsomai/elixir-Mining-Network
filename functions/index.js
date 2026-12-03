/**
 * Lynx Network 2.0 — server-cached leaderboards (Phase 5).
 *
 * Every 5 minutes, compute the Top 100 seasonal standings from /users and write
 * a compact snapshot to /leaderboards/{season}/top100 plus coarse percentile
 * buckets. Clients then read a single lightweight node instead of downloading
 * up to 5,000 /users records.
 *
 * LYX is a closed-loop in-app loyalty points balance (no cash value).
 */
const functions = require("firebase-functions");
const admin = require("firebase-admin");

admin.initializeApp();
const db = admin.database();

const TOP_N = 100;
const SEASON_KEY = "seasonCoins"; // seasonal standings field

exports.cacheSeasonLeaderboard = functions
  .runWith({ timeoutSeconds: 120, memory: "256MB" })
  .pubsub.schedule("every 5 minutes")
  .onRun(async () => {
    const snapshot = await db.ref("/users").orderByChild(SEASON_KEY).limitToLast(5000).once("value");
    const users = snapshot.val() || {};

    const rows = Object.keys(users).map((uid) => ({
      uid,
      username: users[uid].username || "Miner",
      coins: Number(users[uid][SEASON_KEY]) || 0,
    }));

    // Highest first.
    rows.sort((a, b) => b.coins - a.coins);

    const top100 = rows.slice(0, TOP_N).map((r, i) => ({
      rank: i + 1,
      uid: r.uid,
      username: r.username,
      coins: r.coins,
    }));

    // Coarse percentile buckets (0-100) keyed by rounded rank position.
    const total = rows.length;
    const buckets = {};
    for (let i = 0; i < top100.length; i++) {
      const pct = total > 1 ? Math.round((1 - i / total) * 100) : 100;
      buckets[String(top100[i].uid)] = pct;
    }

    const season = "current";
    const payload = {
      season,
      updatedAt: admin.database.ServerValue.TIMESTAMP,
      total,
      top100,
      buckets,
    };

    await db.ref(`/leaderboards/${season}`).update(payload);
    functions.logger.info(`Cached ${top100.length} rows (total=${total})`);
    return null;
  });