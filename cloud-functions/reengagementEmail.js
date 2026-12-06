/**
 * Re-engagement emails through Mailgun's HTTP API (POST /v3/<domain>/messages, Basic auth
 * "api:<key>"). Credentials come only from the environment (cloud-functions/.env, gitignored):
 *   MAILGUN_API_KEY, MAILGUN_DOMAIN, MAILGUN_BASE_URL, MAILGUN_FROM
 * Nothing here is ever shipped in the Android app.
 */
const PLAY_URL = "https://play.google.com/store/apps/details?id=network.lynx.app";

function config() {
  const key = process.env.MAILGUN_API_KEY;
  const domain = process.env.MAILGUN_DOMAIN;
  const from = process.env.MAILGUN_FROM;
  const base = (process.env.MAILGUN_BASE_URL || "https://api.mailgun.net").replace(/\/+$/, "");
  return key && domain && from ? {key, domain, from, base} : null;
}

/** True when Mailgun settings are present. */
function isConfigured() {
  return config() !== null;
}

/** Mailgun sandbox domains only deliver to the (max 5) authorized recipients. */
function isSandbox() {
  const c = config();
  return !!c && /^sandbox[0-9a-f]+\.mailgun\.org$/i.test(c.domain);
}

const esc = (s) => String(s).replace(/[&<>"]/g,
  (ch) => ({"&": "&amp;", "<": "&lt;", ">": "&gt;", "\"": "&quot;"}[ch]));

function template(type, name, balance, comeback) {
  const hi = name ? `Hi ${name},` : "Hi,";
  const bal = balance >= 1 ? Math.floor(balance).toLocaleString("en-US") : null;
  if (type === "30d_winback") {
    return {
      subject: name ? `${name}, we saved your spot on Lynx` : "We saved your spot on Lynx",
      heading: "It's been a while. Here's what's new.",
      lines: [
        hi,
        bal ? `Your ${bal} LYX balance is still in your account.` : "Your Lynx account is still here.",
        "Lynx has been rebuilt since you left: mining is credited to your balance automatically, "
          + "and there are new daily missions, a mystery box and weekly leagues.",
        comeback
          ? "Come back and start a session today: it mines at 2x speed for the full 24 hours."
          : "Come back and start a session today. It only takes one tap.",
      ],
      cta: "Open Lynx",
    };
  }
  return {
    subject: name ? `${name}, your mining session is waiting` : "Your mining session is waiting",
    heading: "Your next session is one tap away.",
    lines: [
      hi,
      bal ? `You have ${bal} LYX on Lynx. Start a session today to keep it growing.`
        : "Start a session today. It runs for 24 hours in the background.",
      "Your LYX is added to your balance automatically when the session ends, "
        + "and claiming your daily streak pays more each day in a row.",
    ],
    cta: "Start mining",
  };
}

function render(t, unsubscribeUrl) {
  const text = `${t.lines.join("\n\n")}\n\n${t.cta}: ${PLAY_URL}\n\n`
    + `Unsubscribe: ${unsubscribeUrl}\n`;
  const html = `<!doctype html><html><body style="margin:0;background:#f6f6f6;font-family:Arial,Helvetica,sans-serif">
<table width="100%" cellpadding="0" cellspacing="0"><tr><td align="center" style="padding:24px 12px">
<table width="100%" style="max-width:520px;background:#ffffff;border:1px solid #e6e6e6" cellpadding="0" cellspacing="0">
<tr><td style="padding:28px 28px 4px;font-size:12px;letter-spacing:1px;color:#F2542D;font-weight:bold">LYNX NETWORK</td></tr>
<tr><td style="padding:8px 28px 4px;font-size:22px;line-height:1.3;color:#111">${esc(t.heading)}</td></tr>
${t.lines.map((l) => `<tr><td style="padding:8px 28px 0;font-size:15px;line-height:1.55;color:#444">${esc(l)}</td></tr>`).join("\n")}
<tr><td style="padding:22px 28px 28px"><a href="${PLAY_URL}" style="display:inline-block;background:#F2542D;color:#ffffff;text-decoration:none;padding:12px 22px;font-size:15px">${esc(t.cta)}</a></td></tr>
</table>
<p style="font-size:12px;color:#888;max-width:520px">You're receiving this because you have a Lynx Network account.
<a href="${esc(unsubscribeUrl)}" style="color:#888">Unsubscribe from emails</a>.</p>
</td></tr></table></body></html>`;
  return {text, html};
}

/**
 * Sends one re-engagement email. type: "7d_inactive" | "30d_winback".
 * Resolves {ok, id?, status?, error?}; never throws.
 */
async function sendReengagementEmail({to, name, type, unsubscribeUrl, balance = 0, comeback = false}) {
  const c = config();
  if (!c) return {ok: false, error: "mailgun_not_configured"};
  if (!to || !unsubscribeUrl) return {ok: false, error: "missing_to_or_unsubscribe"};
  const t = template(type === "30d_winback" ? "30d_winback" : "7d_inactive", name, balance, comeback === true);
  const body = render(t, unsubscribeUrl);
  const form = new URLSearchParams({
    "from": c.from,
    "to": to,
    "subject": t.subject,
    "text": body.text,
    "html": body.html,
    "o:tag": `reengage_${type}`,
    "h:List-Unsubscribe": `<${unsubscribeUrl}>`,
    "h:List-Unsubscribe-Post": "List-Unsubscribe=One-Click",
    // Deliverability: no link rewriting through Mailgun's shared tracking domain and no
    // tracking pixel; both are common spam-filter signals.
    "o:tracking": "no",
    "o:tracking-clicks": "no",
    "o:tracking-opens": "no",
  });
  if (process.env.MAILGUN_REPLY_TO) form.set("h:Reply-To", process.env.MAILGUN_REPLY_TO);
  try {
    const res = await fetch(`${c.base}/v3/${encodeURIComponent(c.domain)}/messages`, {
      method: "POST",
      headers: {"Authorization": "Basic " + Buffer.from(`api:${c.key}`).toString("base64")},
      body: form,
    });
    const raw = await res.text();
    let json = null;
    try {
      json = JSON.parse(raw);
    } catch (e) {
      json = null;
    }
    if (!res.ok) {
      const error = (json && json.message) || raw.slice(0, 200);
      console.error(`Mailgun ${res.status} for ${type}: ${error}`);
      return {ok: false, status: res.status, error};
    }
    return {ok: true, status: res.status, id: json && json.id};
  } catch (e) {
    console.error(`Mailgun request failed for ${type}: ${e.message}`);
    return {ok: false, error: e.message};
  }
}

module.exports = {sendReengagementEmail, isConfigured, isSandbox, PLAY_URL};
