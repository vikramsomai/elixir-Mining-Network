/**
 * Lynx 2.0 Point Redenomination Script (100:1 Conversion)
 *
 * Requirements:
 * - Connects to Firebase RTDB via firebase-admin with scripts/firebase-service.json.
 * - Exports a full JSON backup before writing changes.
 * - Skips any user with `v2Migrated === true`.
 * - Sets `legacyTotalCoins = totalcoins`.
 * - Sets `totalcoins = Math.round((totalcoins / 100) * 100) / 100`.
 * - Sets `v2Migrated = true`.
 * - Grants OG Legend badge (`isOgLegend = true`) if legacyTotalCoins >= 100,000.
 * - Saves economy settings to /config/economy.
 */

const fs = require('fs');
const path = require('path');
const { initializeApp, cert } = require('firebase-admin/app');
const { getDatabase, ServerValue } = require('firebase-admin/database');

// Service account path resolution
const serviceAccountPath = path.join(__dirname, 'firebase-service.json');
if (!fs.existsSync(serviceAccountPath)) {
    console.error('ERROR: Service account key not found at:', serviceAccountPath);
    process.exit(1);
}

const serviceAccount = require(serviceAccountPath);

const app = initializeApp({
    credential: cert(serviceAccount),
    databaseURL: 'https://elixir-mining-app-default-rtdb.firebaseio.com'
});

const db = getDatabase(app);

async function runMigration() {
    console.log('====================================================');
    console.log('🚀 LYNX 2.0 POINT REDENOMINATION (100:1 CONVERSION)');
    console.log('====================================================');

    const isDryRun = process.argv.includes('--dry-run');
    if (isDryRun) {
        console.log('🔍 DRY RUN MODE ENABLED - No changes will be written to RTDB.');
    }

    console.log('Fetching all users from /users...');
    const usersSnapshot = await db.ref('users').once('value');
    const usersData = usersSnapshot.val();

    if (!usersData) {
        console.log('No users found in database.');
        process.exit(0);
    }

    const userKeys = Object.keys(usersData);
    console.log(`Found ${userKeys.length} total user accounts.`);

    // 1. Create full JSON backup
    const backupDir = path.join(__dirname, 'backups');
    if (!fs.existsSync(backupDir)) {
        fs.mkdirSync(backupDir, { recursive: true });
    }
    const timestamp = new Date().toISOString().replace(/[:.]/g, '-');
    const backupFile = path.join(backupDir, `backup_users_${timestamp}.json`);
    console.log(`Writing pre-migration backup to: ${backupFile}`);
    fs.writeFileSync(backupFile, JSON.stringify(usersData, null, 2), 'utf8');
    console.log('✅ Backup successfully written.');

    // 2. Process users
    let totalUsers = userKeys.length;
    let skippedAlreadyMigrated = 0;
    let migratedCount = 0;
    let ogLegendCount = 0;
    let totalLegacyCoins = 0;
    let totalNewCoins = 0;

    const updates = {};

    for (const uid of userKeys) {
        const user = usersData[uid];
        if (!user || typeof user !== 'object') continue;

        // Skip if already migrated
        if (user.v2Migrated === true) {
            skippedAlreadyMigrated++;
            continue;
        }

        // Determine current total coins
        let rawCoins = user.totalcoins;
        if (rawCoins === undefined || rawCoins === null) {
            rawCoins = user.totalCoins !== undefined ? user.totalCoins : 0;
        }
        let originalCoins = typeof rawCoins === 'number' ? rawCoins : parseFloat(rawCoins) || 0;
        if (isNaN(originalCoins) || originalCoins < 0) originalCoins = 0;

        totalLegacyCoins += originalCoins;

        // 100:1 conversion rounded to 2 decimal places
        const newCoins = Math.round((originalCoins / 100.0) * 100) / 100;
        totalNewCoins += newCoins;

        const isOg = originalCoins >= 100000;
        if (isOg) {
            ogLegendCount++;
        }

        updates[`users/${uid}/legacyTotalCoins`] = originalCoins;
        updates[`users/${uid}/totalcoins`] = newCoins;
        updates[`users/${uid}/v2Migrated`] = true;
        if (isOg) {
            updates[`users/${uid}/isOgLegend`] = true;
        }

        migratedCount++;
    }

    // Economy configuration standard in /config/economy
    updates['config/economy'] = {
        pointsPerUsd: 10000,
        minRedeemFirstUsd: 5,
        minRedeemLaterUsd: 10,
        checkInDays: [5, 8, 10, 12, 15, 20, 25],
        rewardedAdPoints: 10,
        maxRewardedAdsPerDay: 3,
        dailySessionMinPoints: 15,
        dailySessionMaxPoints: 25,
        referralRewardPoints: 500,
        updatedAt: ServerValue.TIMESTAMP
    };

    console.log('\n--- MIGRATION SUMMARY PLAN ---');
    console.log(`Total Users in Database:  ${totalUsers}`);
    console.log(`Already Migrated:         ${skippedAlreadyMigrated}`);
    console.log(`Queued for 100:1 Migration: ${migratedCount}`);
    console.log(`OG Legends Granted (>=100k): ${ogLegendCount}`);
    console.log(`Total Legacy LYX Points:  ${totalLegacyCoins.toLocaleString()}`);
    console.log(`Total Lynx 2.0 LYX Points: ${totalNewCoins.toLocaleString()}`);
    console.log('------------------------------\n');

    if (!isDryRun && Object.keys(updates).length > 0) {
        console.log('Writing updates to Firebase RTDB in batches...');
        const BATCH_SIZE = 500;
        const updateKeys = Object.keys(updates);

        for (let i = 0; i < updateKeys.length; i += BATCH_SIZE) {
            const batch = {};
            const slice = updateKeys.slice(i, i + BATCH_SIZE);
            for (const key of slice) {
                batch[key] = updates[key];
            }
            await db.ref().update(batch);
            console.log(`Processed updates ${Math.min(i + BATCH_SIZE, updateKeys.length)} / ${updateKeys.length}...`);
        }
        console.log('✅ All Firebase RTDB updates completed successfully!');
    } else if (isDryRun) {
        console.log('ℹ️ Dry run completed. No data was modified.');
    } else {
        console.log('ℹ️ No users required migration. Database is already up to date.');
    }

    process.exit(0);
}

runMigration().catch(err => {
    console.error('Migration failed with error:', err);
    process.exit(1);
});
