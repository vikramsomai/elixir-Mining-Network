/**
 * Win-back for people who stopped using Lynx (7+ days since their last activity).
 *
 * Every evening (India time), two independent channels, each with its own cooldown:
 *  - Push: one personal FCM message (name, real balance, whether the 2x comeback boost is
 *    ready). At most one per user every 14 days, 4 in total.
 *  - Email (Mailgun, see reengagementEmail.js): "7d_inactive" for 7-29 days away,
 *    "30d_winback" for 30+. Skips emailOptOut users and anyone emailed in the last 14 days
 *    (lastReengagementEmailAt), 4 emails in total. Only verified addresses (Firebase Auth).
 *    Bulk sending is skipped while MAILGUN_DOMAIN is a sandbox domain, which only delivers
 *    to authorized test recipients.
 * Most recently lapsed users go first; daily caps spread the first wave over several days.
 *
 * Admin tools (the rules give clients no access to /adminTasks or /adminReports):
 *  - Dry run: /adminTasks/winbackPreview = {"at":1} -> /adminReports/winbackPreview. Sends nothing.
 *  - Test email: /adminTasks/testEmail = {"to":"you@x.com","type":"7d_inactive"}
 *    -> /adminReports/testEmail; or the admin-only callable sendTestReengagementEmail.
 */
const functions = require("firebase-functions");
const admin = require("firebase-admin");
const fcm = require("./fcm"); // high-priority sends (see fcm.js)
const crypto = require("crypto");
const mail = require("./reengagementEmail");

const db = admin.database();
const HOUR = 60 * 60 * 1000;
const DAY = 24 * HOUR;
const AWAY_MS = 7 * DAY;
const GAP_MS = 14 * DAY;
const MAX_TOTAL = 4;
const PUSH_CAP = 1500;
const EMAIL_CAP = 280;
const COMEBACK_EVERY_MS = 30 * DAY;
const UNSUB_BASE = "https://us-central1-elixir-mining-app.cloudfunctions.net/emailUnsubscribe";
const EMAIL_TYPES = ["7d_inactive", "30d_winback"];

const num = (v) => (typeof v === "number" && isFinite(v) ? v : Number(v) || 0);

function firstName(u) {
  const raw = String(u.username || u.displayName || "").trim().split(/[\s._]+/)[0] || "";
  // Letters only ("Johanna25" -> "Johanna"); skip handles that aren't name-like ("Yw37825").
  const clean = raw.replace(/[^A-Za-z]/g, "").slice(0, 14);
  return clean.length >= 3 ? clean.charAt(0).toUpperCase() + clean.slice(1).toLowerCase() : "";
}

function lastSeen(u) {
  return Math.max(num(u.sessionEndAt), num(u.lastSessionAt), num(u.lastActive), num(u.lastActiveAt),
    num(u.lastStreakClaimAt), num(u.createdAt), num(u.joinedAt));
}

/** The personal push for one user, from their real data. */
function compose(u, now) {
  const m = composeRaw(u, now);
  m.title = m.title.charAt(0).toUpperCase() + m.title.slice(1);
  return m;
}

/** Same rule startSession uses: last session ended 7+ days ago, no comeback in 30 days. */
function comebackReady(u, now) {
  const end = num(u.sessionEndAt);
  return end > 0 && now - end >= AWAY_MS && now - num(u.comebackBoostAt) >= COMEBACK_EVERY_MS;
}

function composeRaw(u, now) {
  const name = firstName(u);
  const hi = name ? `${name}, ` : "";
  const bal = Math.floor(num(u.totalcoins));
  const comeback = comebackReady(u, now);
  if (num(u.sessionEndAt) <= 0) {
    return {
      title: `${hi}your first mining session is one tap away`,
      body: "It runs for 24 hours in the background and the LYX is added to your balance automatically.",
    };
  }
  if (bal >= 1) {
    return {
      title: `${hi}your ${bal.toLocaleString("en-US")} LYX is waiting`,
      body: comeback
        ? "Come back today: your next session mines at 2x speed for the full 24 hours."
        : "Start a session today and keep growing your balance.",
    };
  }
  return {
    title: `${hi}we saved your spot on Lynx`,
    body: comeback
      ? "Start a session today and it mines at 2x speed for 24 hours."
      : "Start a session today. It only takes one tap.",
  };
}

function unsubToken(uid) {
  return crypto.createHmac("sha256", process.env.UNSUB_KEY || "").update(uid).digest("hex").slice(0, 32);
}

function unsubscribeUrl(uid) {
  return `${UNSUB_BASE}?u=${encodeURIComponent(uid)}&t=${unsubToken(uid)}`;
}

/** Inactive (7+ days), non-banned users, most recently lapsed first. */
async function inactiveUsers(now) {
  const out = [];
  let cursor = null;
  for (;;) {
    let q = db.ref("users").orderByChild("sessionEndAt");
    q = cursor ? q.startAt(cursor.v, cursor.k) : q;
    const snap = await q.endAt(now - AWAY_MS).limitToFirst(1001).once("value");
    let n = 0;
    let last = null;
    snap.forEach((c) => {
      n++;
      last = {v: c.child("sessionEndAt").val(), k: c.key};
      if (cursor && c.key === cursor.k) return;
      const u = c.val() || {};
      if (u.isBanned === true) return;
      const seen = lastSeen(u);
      if (seen <= 0 || now - seen < AWAY_MS) return;
      out.push({uid: c.key, u, seen});
    });
    if (n < 1001 || !last) break;
    cursor = last;
  }
  out.sort((a, b) => b.seen - a.seen);
  return out;
}

/** Fill in tokens from Firestore fcmTokens/{uid} where the database copy was cleared. */
async function fillTokens(list) {
  const missing = list.filter((c) => !c.u.fcmToken);
  const fs = admin.firestore();
  for (let i = 0; i < missing.length; i += 300) {
    const part = missing.slice(i, i + 300);
    const docs = await fs.getAll(...part.map((c) => fs.collection("fcmTokens").doc(c.uid)));
    docs.forEach((d, j) => {
      const t = d.exists ? d.get("token") : null;
      if (typeof t === "string" && t.length > 20) part[j].u.fcmToken = t;
    });
  }
}

/** Auth emails (verified, or Google sign-in) for a list of uids, 100 per lookup. */
async function verifiedEmails(uids) {
  const map = {};
  for (let i = 0; i < uids.length; i += 100) {
    const res = await admin.auth().getUsers(uids.slice(i, i + 100).map((uid) => ({uid})));
    for (const a of res.users) {
      const google = (a.providerData || []).some((p) => p.providerId === "google.com");
      if (a.email && (a.emailVerified || google) && !a.disabled) map[a.uid] = a.email;
    }
  }
  return map;
}

const pushDue = (c, now) => c.u.fcmToken && num(c.u.winbackCount) < MAX_TOTAL
  && now - num(c.u.lastWinbackAt) >= GAP_MS;
const emailDue = (c, now) => c.u.emailOptOut !== true && num(c.u.reengagementEmailCount) < MAX_TOTAL
  && now - num(c.u.lastReengagementEmailAt) >= GAP_MS;
const emailType = (c, now) => (now - c.seen >= 30 * DAY ? "30d_winback" : "7d_inactive");

async function runCampaign(dryRun) {
  const now = Date.now();
  const list = await inactiveUsers(now);
  await fillTokens(list);
  const push = list.filter((c) => pushDue(c, now)).slice(0, PUSH_CAP);

  const pool = list.filter((c) => emailDue(c, now)).slice(0, EMAIL_CAP * 2);
  const emails = await verifiedEmails(pool.map((c) => c.uid));
  const emailList = pool.filter((c) => emails[c.uid]).slice(0, EMAIL_CAP);
  const bulkEmail = mail.isConfigured() && !mail.isSandbox();

  if (dryRun) {
    const byType = {"7d_inactive": 0, "30d_winback": 0};
    emailList.forEach((c) => byType[emailType(c, now)]++);
    await db.ref("adminReports/winbackPreview").set({
      at: now, eligible: list.length, wouldPush: push.length,
      emailConfigured: mail.isConfigured(), emailSandbox: mail.isSandbox(),
      wouldEmail: bulkEmail ? emailList.length : 0, emailableToday: emailList.length, byType,
      samples: list.slice(0, 5).map((c) => compose(c.u, now)),
    });
    return;
  }

  const updates = {};
  const msgs = push.map((c) => {
    const m = compose(c.u, now);
    updates[`users/${c.uid}/lastWinbackAt`] = now;
    updates[`users/${c.uid}/winbackCount`] = num(c.u.winbackCount) + 1;
    return {token: c.u.fcmToken, data: {
      type: "custom", deepLink: "mining", title: m.title, body: m.body,
      notificationId: `winback_${c.uid}_${Math.floor(now / DAY)}`,
    }};
  });
  let pushed = 0;
  for (let i = 0; i < msgs.length; i += 500) {
    const res = await fcm.sendEach(msgs.slice(i, i + 500));
    pushed += res.successCount;
  }

  let mailed = 0;
  let mailFailed = 0;
  if (bulkEmail) {
    for (const c of emailList) {
      const type = emailType(c, now);
      const r = await mail.sendReengagementEmail({
        to: emails[c.uid], name: firstName(c.u), type,
        unsubscribeUrl: unsubscribeUrl(c.uid), balance: num(c.u.totalcoins),
        comeback: comebackReady(c.u, now),
      });
      if (r.ok) {
        mailed++;
        updates[`users/${c.uid}/lastReengagementEmailAt`] = now;
        updates[`users/${c.uid}/reengagementEmailCount`] = num(c.u.reengagementEmailCount) + 1;
      } else {
        mailFailed++;
        if (r.status === 401 || r.status === 403) break; // bad key / domain: stop, don't hammer
      }
    }
  } else if (mail.isConfigured()) {
    console.log(`Win-back email skipped: ${process.env.MAILGUN_DOMAIN} is a Mailgun sandbox domain`);
  }

  if (Object.keys(updates).length) await db.ref().update(updates);
  const report = {at: now, eligible: list.length, pushed, pushTried: msgs.length, mailed, mailFailed,
    emailSkippedSandbox: mail.isConfigured() && mail.isSandbox()};
  await db.ref("adminReports/winbackLastRun").set(report);
  console.log("Win-back run", JSON.stringify(report));
}

/**
 * Test send. With uid, the email is built from that account's real name and balance, whether
 * the account is active or not; the user's cooldowns and opt-out are never touched, and the
 * unsubscribe link is the inert "test" one so a click can't opt the real account out.
 */
async function sendTest(to, type, uid) {
  if (typeof to !== "string" || !/^[^\s@]+@[^\s@]+\.[^\s@]+$/.test(to)) {
    return {ok: false, error: "invalid_to"};
  }
  const t = EMAIL_TYPES.includes(type) ? type : "7d_inactive";
  let name = "Pioneer";
  let balance = 1234;
  if (typeof uid === "string" && uid) {
    const u = (await db.ref(`users/${uid}`).once("value")).val();
    if (!u) return {ok: false, error: "uid_not_found"};
    name = firstName(u);
    balance = num(u.totalcoins);
  }
  const r = await mail.sendReengagementEmail({
    to, name, type: t, unsubscribeUrl: unsubscribeUrl("test"), balance,
  });
  console.log(`Test re-engagement email (${t}) to ${to.replace(/(.).*@/, "$1***@")}:`, JSON.stringify(r));
  return Object.assign({type: t}, r);
}

exports.sendWinbackCampaign = functions
  .runWith({timeoutSeconds: 540, memory: "2GB"})
  .pubsub.schedule("0 19 * * *").timeZone("Asia/Kolkata")
  .onRun(async () => {
    await runCampaign(false);
    return null;
  });

exports.onWinbackPreview = functions
  .runWith({timeoutSeconds: 540, memory: "2GB"})
  .database.ref("/adminTasks/winbackPreview")
  .onCreate(async (snap) => {
    await runCampaign(true);
    await snap.ref.remove();
    return null;
  });

/** Admin-only: send one sample email (test the Mailgun setup / sandbox recipient). */
exports.sendTestReengagementEmail = functions.https.onCall(async (data, context) => {
  if (!context.auth || context.auth.token.admin !== true) {
    throw new functions.https.HttpsError("permission-denied", "Admins only.");
  }
  return sendTest(data && data.to, data && data.type, data && data.uid);
});

exports.onTestEmailTask = functions.database.ref("/adminTasks/testEmail")
  .onCreate(async (snap) => {
    const v = snap.val() || {};
    const r = await sendTest(v.to, v.type, v.uid);
    await db.ref("adminReports/testEmail").set(Object.assign({at: Date.now()}, r));
    await snap.ref.remove();
    return null;
  });

exports.emailUnsubscribe = functions.https.onRequest(async (req, res) => {
  const uid = String(req.query.u || "");
  const t = String(req.query.t || "");
  const ok = uid && uid !== "test" && process.env.UNSUB_KEY && t.length === 32
    && crypto.timingSafeEqual(Buffer.from(t), Buffer.from(unsubToken(uid)));
  const page = (body) => res.set("Content-Type", "text/html; charset=utf-8")
    .send(`<div style="font-family:Arial;padding:24px;max-width:480px">${body}</div>`);
  if (!ok) return page("This unsubscribe link isn't valid.");
  // Mail security scanners open (GET) every link in an email; only a POST unsubscribes:
  // the button below, or the one-click List-Unsubscribe-Post that Gmail/Yahoo send.
  if (req.method !== "POST") {
    return page(`<p>Stop receiving Lynx Network emails?</p><form method="post">
<button type="submit" style="background:#F2542D;color:#fff;border:0;padding:12px 22px;font-size:15px">Unsubscribe</button></form>`);
  }
  await db.ref(`users/${uid}/emailOptOut`).set(true);
  return page("You're unsubscribed. Lynx won't email you again.");
});
