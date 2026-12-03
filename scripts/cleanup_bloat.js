/**
 * Lynx 2.0 RTDB Cleanup & Bandwidth Optimization Script
 *
 * 1. Backs up database before mutation.
 * 2. Migrates user referrals to /user_referrals/{uid}.
 * 3. Removes bloated history nodes (hourlyBonusClaims, luckyNumberHistory, scratchCardHistory) from /users/{uid}.
 * 4. Extracts lightweight single fields: lastHourlyClaimAt, lastLuckyNumberDate, lastScratchDate, dailyScratchCount.
 * 5. Removes duplicate totalCoins (capital C) and standardizes on totalcoins (lowercase).
 * 6. Normalizes Arabic/Persian digits in lastDate to ASCII YYYY-MM-DD.
 * 7. Ensures safe defaults (totalcoins: 0, streakCount: 0, v2Migrated: false).
 */

const fs = require('fs');
const path = require('path');
const { initializeApp, cert } = require('firebase-admin/app');
const { getDatabase } = require('firebase-admin/database');

const serviceAccountPath = path.join(__dirname, 'firebase-service.json');
if (!fs.existsSync(serviceAccountPath)) {
    console.error('ERROR: Service account key not found at:', serviceAccountPath);
    process.exit(1);
}

const serviceAccount = require(serviceAccountPath);

initializeApp({
    credential: cert(serviceAccount),
    databaseURL: 'https://elixir-mining-app-default-rtdb.firebaseio.com'
});

const db = getDatabase();

function normalizeArabicDigits(str) {
    if (!str || typeof str !== 'string') return null;
    const arabicDigits = ['٠','١','٢','٣','٤','٥','٦','٧','٨','٩'];
    const persianDigits = ['۰','۱','۲','۳','۴','۵','۶','۷','۸','۹'];
    let normalized = str;
    for (let i = 0; i < 10; i++) {
        normalized = normalized.split(arabicDigits[i]).join(i.toString());
        normalized = normalized.split(persianDigits[i]).join(i.toString());
    }
    // Verify standard YYYY-MM-DD pattern
    if (/^\d{4}-\d{2}-\d{2}$/.test(normalized)) {
        return normalized;
    }
    return null;
}

async function processUser(uid, user) {
    if (!user || typeof user !== 'object') return { updated: false, referralsMigrated: false };

    const updates = {};
    let needsUpdate = false;
    let referralsMigrated = false;

    // A. Move referrals to /user_referrals/{uid}
    if (user.referrals) {
        await db.ref(`user_referrals/${uid}`).set(user.referrals);
        updates['referrals'] = null; // delete from /users/{uid}
        needsUpdate = true;
        referralsMigrated = true;
    }

    // B. Archive & Flatten Hourly Claims
    if (user.hourlyBonusClaims) {
        let latestClaim = 0;
        if (typeof user.hourlyBonusClaims === 'object') {
            for (const claim of Object.values(user.hourlyBonusClaims)) {
                const t = typeof claim === 'number' ? claim : (claim && claim.timestamp ? claim.timestamp : 0);
                if (t > latestClaim) latestClaim = t;
            }
        }
        if (latestClaim > 0 && !user.lastHourlyClaimAt) {
            updates['lastHourlyClaimAt'] = latestClaim;
        }
        updates['hourlyBonusClaims'] = null;
        needsUpdate = true;
    }

    // C. Archive & Flatten Lucky Number History
    if (user.luckyNumberHistory) {
        let latestLuckyDate = null;
        if (typeof user.luckyNumberHistory === 'object') {
            for (const item of Object.values(user.luckyNumberHistory)) {
                if (item && item.date) {
                    const d = normalizeArabicDigits(item.date);
                    if (d && (!latestLuckyDate || d > latestLuckyDate)) {
                        latestLuckyDate = d;
                    }
                }
            }
        }
        if (latestLuckyDate && !user.lastLuckyNumberDate) {
            updates['lastLuckyNumberDate'] = latestLuckyDate;
        }
        updates['luckyNumberHistory'] = null;
        needsUpdate = true;
    }

    // D. Archive & Flatten Scratch Card History
    if (user.scratchCardHistory) {
        let latestScratchDate = null;
        let scratchCount = 0;
        const todayUtc = new Date().toISOString().slice(0, 10);
        if (typeof user.scratchCardHistory === 'object') {
            for (const item of Object.values(user.scratchCardHistory)) {
                if (item && item.date) {
                    const d = normalizeArabicDigits(item.date);
                    if (d && (!latestScratchDate || d > latestScratchDate)) {
                        latestScratchDate = d;
                    }
                    if (d === todayUtc) {
                        scratchCount++;
                    }
                }
            }
        }
        if (latestScratchDate && !user.lastScratchDate) {
            updates['lastScratchDate'] = latestScratchDate;
        }
        if (!user.dailyScratchCount) {
            updates['dailyScratchCount'] = Math.min(scratchCount, 3);
        }
        updates['scratchCardHistory'] = null;
        needsUpdate = true;
    }

    // E. Remove duplicate totalCoins (capital C)
    if (user.totalCoins !== undefined) {
        if (user.totalcoins === undefined || user.totalcoins === null) {
            updates['totalcoins'] = Number(user.totalCoins) || 0;
        }
        updates['totalCoins'] = null;
        needsUpdate = true;
    }

    // F. Normalize Arabic/Persian digits in lastDate
    if (user.lastDate) {
        const normalizedDate = normalizeArabicDigits(user.lastDate);
        if (normalizedDate !== user.lastDate) {
            updates['lastDate'] = normalizedDate;
            needsUpdate = true;
        }
    }

    // G. Ensure safe defaults
    if (user.totalcoins === undefined || user.totalcoins === null) {
        updates['totalcoins'] = 0;
        needsUpdate = true;
    }
    if (user.streakCount === undefined || user.streakCount === null) {
        updates['streakCount'] = 0;
        needsUpdate = true;
    }
    if (user.v2Migrated === undefined || user.v2Migrated === null) {
        updates['v2Migrated'] = false;
        needsUpdate = true;
    }

    // Commit updates for this user
    if (needsUpdate) {
        await db.ref(`users/${uid}`).update(updates);
        return { updated: true, referralsMigrated };
    }
    return { updated: false, referralsMigrated: false };
}

async function runCleanup() {
    console.log('--- Starting Lynx 2.0 RTDB Bloat Cleanup (Concurrent) ---');

    // 1. Export Backup
    const backupDir = path.join(__dirname, 'backups');
    if (!fs.existsSync(backupDir)) {
        fs.mkdirSync(backupDir, { recursive: true });
    }

    const timestamp = new Date().toISOString().replace(/[:.]/g, '-');
    const backupFile = path.join(backupDir, `rtdb_backup_${timestamp}.json`);

    console.log('Fetching users for backup and optimization...');
    const usersSnapshot = await db.ref('users').once('value');
    const usersData = usersSnapshot.val() || {};
    const entries = Object.entries(usersData);
    const totalUsers = entries.length;

    console.log(`Found ${totalUsers} users. Writing backup to ${backupFile}...`);
    fs.writeFileSync(backupFile, JSON.stringify(usersData, null, 2));
    console.log('Backup saved successfully.');

    let totalUpdated = 0;
    let totalReferralsMigrated = 0;
    const CHUNK_SIZE = 50;

    console.log(`Processing ${totalUsers} users in chunks of ${CHUNK_SIZE}...`);

    for (let i = 0; i < totalUsers; i += CHUNK_SIZE) {
        const chunk = entries.slice(i, i + CHUNK_SIZE);
        const results = await Promise.all(
            chunk.map(([uid, user]) => processUser(uid, user))
        );

        for (const res of results) {
            if (res.updated) totalUpdated++;
            if (res.referralsMigrated) totalReferralsMigrated++;
        }

        const processed = Math.min(i + CHUNK_SIZE, totalUsers);
        if (processed % 500 === 0 || processed === totalUsers) {
            console.log(`[Progress] Processed ${processed}/${totalUsers} users (${Math.round((processed / totalUsers) * 100)}%) - Cleaned: ${totalUpdated}, Referrals Migrated: ${totalReferralsMigrated}`);
        }
    }

    console.log(`\nCleanup Complete!`);
    console.log(`- Total Users Processed: ${totalUsers}`);
    console.log(`- Users Cleaned & Optimized: ${totalUpdated}`);
    console.log(`- Referrals Migrated to /user_referrals: ${totalReferralsMigrated}`);
    process.exit(0);
}

runCleanup().catch(err => {
    console.error('Cleanup failed with error:', err);
    process.exit(1);
});
