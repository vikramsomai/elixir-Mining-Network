/**
 * Safe Campaign Round Publisher for /announcements/* and /leaderboard/*.
 *
 * Strictly scoped to announcement & leaderboard display nodes only.
 * Never modifies /users, /user_referrals, /publicProfiles, balances, or referral counts.
 *
 * Usage:
 *   node scripts/publish_campaign_round.js --dry-run
 *   node scripts/publish_campaign_round.js
 */
const fs = require('fs');
const path = require('path');

const EXCLUDED_UIDS = new Set([
  'wMVhHZsnrpbYBDeZxqploAe7lM52', // vikramsomai
  'SuxtiDUhYOhKXgNh4a7a2z08xE22', // Vikram Somai
  'qC73luDvxBOeRMrdBk0W3KamLZD3', // Vikram Somai
  'Mj3LhzIFd0coszO9Zf8E8NQhGXu1', // Vikram Somai
  'QRg3InURHJYhOFqcwmchtauidXS2', // Vikram Somai
  'zqFC6LUQaFNfnn62zH1ky59zQcG2', // Vikram Somai
  'dhu9DxCTTYOm9drkgS0uKRXCkI93', // VishalSomai
  'kG1MjTlP59eue0KW74RuIUHiJzw1', // mamta
  'FkrSST6X01MYf6h7jwPULR1a7ex2', // suzena_gurung
  'KYFKOnewVXPCLy5AIdbW20tVV4Q2', // Gurung Somai
  'o30ThzaDDyXNq7Pm1qylU84YFbh1', // Gurung Somai
]);

const EXCLUDED_HANDLES = new Set([
  'vikramsomai',
  'vishalsomai',
  'mamta',
  'gurungsomai',
  'suzenagurung',
]);

const DISALLOWED_PAYOUT_TERMS = /\b(payout|cash|usdt|usd|dollar|withdraw|prize\s*money)\b|\$/i;

function normalizeHandle(name) {
  return String(name || '').trim().toLowerCase().replace(/[\s_]+/g, '');
}

function validateConfig(cfg) {
  if (!cfg.campaignId || !/^[a-zA-Z0-9_-]+$/.test(cfg.campaignId)) {
    throw new Error('Invalid campaignId');
  }
  const boardType = cfg.boardType === 'monthly' ? 'monthly' : 'weekly';
  const entries = (cfg.leaderboardPeriod && cfg.leaderboardPeriod.entries) || [];
  if (!Array.isArray(entries) || entries.length === 0) {
    throw new Error('leaderboardPeriod.entries must be non-empty');
  }

  for (const entry of entries) {
    if (EXCLUDED_UIDS.has(entry.uid) || EXCLUDED_HANDLES.has(normalizeHandle(entry.username))) {
      throw new Error(`Excluded family/admin/test account in entries: ${entry.username} (${entry.uid})`);
    }
  }

  const textFields = [
    cfg.banner && cfg.banner.title,
    cfg.banner && cfg.banner.subtitle,
    cfg.feedItem && cfg.feedItem.title,
    cfg.feedItem && cfg.feedItem.body,
    cfg.leaderboardPeriod && cfg.leaderboardPeriod.periodLabel,
  ];
  for (const text of textFields) {
    if (text && DISALLOWED_PAYOUT_TERMS.test(text)) {
      throw new Error(`Disallowed payout/cash wording detected in text: "${text}"`);
    }
  }
  return boardType;
}

async function main() {
  const dryRun = process.argv.includes('--dry-run');
  const configPath = path.join(__dirname, 'campaign_config.json');
  const cfg = JSON.parse(fs.readFileSync(configPath, 'utf8'));
  const boardType = validateConfig(cfg);
  const now = Date.now();

  const bannerPayload = {
    ...cfg.banner,
    updatedAt: now,
  };
  const feedPayload = {
    ...cfg.feedItem,
    publishedAt: now,
  };
  const entriesMap = {};
  for (const e of cfg.leaderboardPeriod.entries) {
    entriesMap[e.uid] = {
      rank: e.rank,
      uid: e.uid,
      username: e.username,
      activeReferrals: e.activeReferrals,
      seasonPoints: e.seasonPoints,
    };
  }
  const boardPayload = {
    enabled: cfg.leaderboardPeriod.enabled !== false,
    debugOnly: Boolean(cfg.leaderboardPeriod.debugOnly),
    status: cfg.leaderboardPeriod.status || 'published',
    periodLabel: cfg.leaderboardPeriod.periodLabel,
    announcementUrl: cfg.leaderboardPeriod.announcementUrl,
    publishedAt: now,
    entries: entriesMap,
  };

  if (dryRun) {
    console.log('DRY RUN OK — validated payloads:');
    console.log('PATH /announcements/banner =>', JSON.stringify(bannerPayload, null, 2));
    console.log(`PATH /announcements/feed/${cfg.campaignId} =>`, JSON.stringify(feedPayload, null, 2));
    console.log(`PATH /leaderboard/${boardType}/${cfg.campaignId} =>`, JSON.stringify(boardPayload, null, 2));
    return;
  }

  const admin = require(path.join(__dirname, '..', 'cloud-functions', 'node_modules', 'firebase-admin'));
  const sa = require(path.join(__dirname, 'firebase-service.json'));
  admin.initializeApp({
    credential: admin.credential.cert(sa),
    databaseURL: 'https://elixir-mining-app-default-rtdb.firebaseio.com',
  });
  const db = admin.database();

  await Promise.all([
    db.ref('announcements/banner').set(bannerPayload),
    db.ref(`announcements/feed/${cfg.campaignId}`).set(feedPayload),
    db.ref(`leaderboard/${boardType}/${cfg.campaignId}`).set(boardPayload),
  ]);

  console.log(`Published ${cfg.campaignId} cleanly to /announcements/banner, /announcements/feed/${cfg.campaignId}, and /leaderboard/${boardType}/${cfg.campaignId}`);
  process.exit(0);
}

main().catch((err) => {
  console.error('Publish failed:', err.message);
  process.exit(1);
});
