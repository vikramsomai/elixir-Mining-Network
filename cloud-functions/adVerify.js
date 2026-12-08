/**
 * AdMob rewarded-ad server-side verification (SSV).
 *
 * Without it the server takes the app's word that a rewarded ad was watched, so a script
 * could claim ad rewards (boosts, flips, spins, streak 2x, login calendar) without ads.
 *
 * Flow:
 *  1. Before showing a rewarded ad, the app sets SSV options: user_id = uid, custom_data =
 *     a fresh nonce (AdRewardVerifier.java), and sends the same nonce as `adNonce` with the
 *     reward claim.
 *  2. When the reward is earned, Google calls admobSsv (below) with a signed query string.
 *     The signature is checked against Google's published keys and the reward is stored at
 *     /adRewards/{nonce} = {uid, at} (server-only path; cleanupAdRewards drops old ones).
 *  3. The claim callable is wrapped in adGated(): the record is reserved during the claim,
 *     used up if the claim succeeds, and freed again if it fails (so a retry still works).
 *
 * Modes (config/ads/requireSsv, admin-set):
 *  - false / missing (default, "observe"): claims are never blocked. Counters at
 *    /stats/ssv/{yyyy-mm-dd} show callbacks received vs claims made, so you can confirm
 *    every ad source (including mediation) sends callbacks before enforcing.
 *  - true ("enforce"): a claim without a verified reward is rejected. Turn on only after the
 *    counters match and every active user is on an app version that sends adNonce.
 *
 * Setup (AdMob console): Apps > (app) > Ad units > each rewarded unit > Server-side
 * verification > callback URL:
 *   https://us-central1-<project-id>.cloudfunctions.net/admobSsv
 */
const functions = require("firebase-functions");
const admin = require("firebase-admin");
const crypto = require("crypto");

const KEYS_URL = "https://www.gstatic.com/admob/reward/verifier-keys.json";
const NONCE = /^[A-Za-z0-9_-]{8,64}$/;
const UID = /^[A-Za-z0-9_-]{1,128}$/;
const db = () => admin.database();

let keyCache = null;
let keyCacheAt = 0;

/** Google's SSV public keys by key id (cached for a day; refetched for an unknown id). */
async function verifierKeys(forceRefresh) {
  if (!keyCache || forceRefresh || Date.now() - keyCacheAt > 24 * 60 * 60 * 1000) {
    const res = await fetch(KEYS_URL);
    if (!res.ok) throw new Error(`SSV keys fetch failed: ${res.status}`);
    const json = await res.json();
    const keys = {};
    for (const k of json.keys || []) keys[String(k.keyId)] = k.pem;
    keyCache = keys;
    keyCacheAt = Date.now();
  }
  return keyCache;
}

/**
 * Checks a callback's raw query string. Google signs everything before "&signature=";
 * signature and key_id are always the last two parameters.
 */
function verifySignature(rawQuery, keys) {
  const cut = rawQuery.indexOf("&signature=");
  if (cut < 0) return false;
  const params = new URLSearchParams(rawQuery);
  const pem = keys[String(params.get("key_id"))];
  const signature = params.get("signature");
  if (!pem || !signature) return false;
  const verifier = crypto.createVerify("SHA256");
  verifier.update(rawQuery.slice(0, cut));
  return verifier.verify(pem, Buffer.from(signature, "base64url"));
}

function dayKey(ms) {
  return new Date(ms).toISOString().slice(0, 10);
}

function bump(counter) {
  return db().ref(`stats/ssv/${dayKey(Date.now())}/${counter}`)
    .transaction((n) => (n || 0) + 1).catch(() => null);
}

/** The callback AdMob calls for every rewarded impression with SSV configured. */
exports.admobSsv = functions.https.onRequest(async (req, res) => {
  try {
    const q = req.originalUrl.indexOf("?");
    const rawQuery = q >= 0 ? req.originalUrl.slice(q + 1) : "";
    let keys = await verifierKeys(false);
    const keyId = new URLSearchParams(rawQuery).get("key_id");
    if (keyId && !keys[String(keyId)]) keys = await verifierKeys(true); // rotated keys
    if (!verifySignature(rawQuery, keys)) {
      res.status(403).send("bad signature");
      return;
    }
    const p = new URLSearchParams(rawQuery);
    const uid = p.get("user_id") || "";
    const nonce = p.get("custom_data") || "";
    // The AdMob console's "verify URL" test has no user: a valid signature is enough there.
    if (UID.test(uid) && NONCE.test(nonce)) {
      await db().ref(`adRewards/${nonce}`).set({
        uid,
        at: admin.database.ServerValue.TIMESTAMP,
        adUnit: p.get("ad_unit") || null,
        tx: p.get("transaction_id") || null,
      });
      await bump("callbacks");
    }
    res.status(200).send("ok");
  } catch (e) {
    console.error("admobSsv", e);
    res.status(500).send("error"); // AdMob retries failed callbacks
  }
});

let modeCache = {at: 0, enforce: false};
async function enforcing() {
  if (Date.now() - modeCache.at > 5 * 60 * 1000) {
    const v = (await db().ref("config/ads/requireSsv").once("value")).val();
    modeCache = {at: Date.now(), enforce: v === true};
  }
  return modeCache.enforce;
}

/**
 * Reserves the verified reward for this nonce (one claim at a time). Returns null if there is
 * none, or {commit, release}: commit uses it up after the claim succeeded; release frees it
 * again when the claim failed, so a retry can still use the ad the user watched.
 */
async function reserve(uid, nonce) {
  const ref = db().ref(`adRewards/${nonce}`);
  const snap = await ref.once("value");
  if (!snap.exists() || snap.child("uid").val() !== uid || snap.child("used").val() === true) return null;
  const tx = await ref.child("used").transaction((u) => (u === true ? undefined : true));
  if (!tx.committed) return null;
  return {
    commit: () => ref.remove().catch(() => null),
    release: () => ref.child("used").remove().catch(() => null),
  };
}

const NOOP = () => Promise.resolve();

/**
 * Call at the start of an ad-gated claim, before changing anything. Returns {ok, verified};
 * ok is false only in enforce mode when no verified reward arrived for the claim's adNonce.
 * The SSV callback can trail the app's claim by a few seconds, so enforce mode waits up to
 * ~6s for it; observe mode never waits.
 */
async function checkAdReward(uid, data) {
  const nonce = data && typeof data.adNonce === "string" && NONCE.test(data.adNonce) ? data.adNonce : null;
  const enforce = await enforcing();
  if (!nonce) {
    await bump("claimsWithoutNonce");
    return {ok: !enforce, verified: false, commit: NOOP, release: NOOP};
  }
  let hold = await reserve(uid, nonce);
  for (let i = 0; enforce && !hold && i < 6; i++) {
    await new Promise((r) => setTimeout(r, 1000));
    hold = await reserve(uid, nonce);
  }
  await bump(hold ? "claimsVerified" : "claimsUnverified");
  return {ok: !!hold || !enforce, verified: !!hold,
    commit: hold ? hold.commit : NOOP, release: hold ? hold.release : NOOP};
}

/**
 * Wraps an ad-gated onCall handler. opts.ok(result) says whether the claim succeeded,
 * opts.reject() what to do when enforce mode finds no verified ad, opts.skip(data) which
 * calls need no ad (free spin). The verified ad is used up only when the claim succeeds;
 * a rejected or failed claim frees it again, so the user never loses a watched ad.
 */
function adGated(opts, handler) {
  return async (data, context) => {
    const uid = context && context.auth && context.auth.uid;
    if (!uid || (opts.skip && opts.skip(data))) return handler(data, context);
    const g = await checkAdReward(uid, data);
    if (!g.ok) return opts.reject();
    let out;
    try {
      out = await handler(data, context);
    } catch (e) {
      await g.release();
      throw e;
    }
    await (opts.ok(out) ? g.commit() : g.release());
    return out;
  };
}

/** Drops verified rewards nobody claimed within an hour (e.g. callbacks that arrived late). */
exports.cleanupAdRewards = functions.pubsub.schedule("every 6 hours").onRun(async () => {
  for (;;) {
    const old = await db().ref("adRewards").orderByChild("at")
      .endAt(Date.now() - 60 * 60 * 1000).limitToFirst(2000).once("value");
    if (!old.exists()) return null;
    const drop = {};
    old.forEach((c) => {
      drop[c.key] = null;
    });
    await db().ref("adRewards").update(drop);
    if (old.numChildren() < 2000) return null;
  }
});

module.exports.helpers = {checkAdReward, adGated, verifySignature};
