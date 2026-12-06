# RTDB security: what rules can't fix yet

`database.rules.json` now has the fixes that rules alone can make safely. Each change was
checked in the RTDB emulator against client write paths. The items below need server or
client work first. Do them in this order.

## 1. Every signed-in user can read every user's private fields

**Problem.** `users/.read: auth != null` returns each user's whole node, including email,
fcmToken and deviceId. A rule on a child node can't narrow a read granted at its parent.

**Why it wasn't changed.** Client code reads across users today:

- Leaderboards query `users` directly: `LeaderBoardActivity` (orderBy seasonCoins/totalcoins),
  `SeasonLeaderboardActivity` (seasonLyx/seasonCoins) and `NetworkFragment`.
- Referral code lookup: `ReferralVerificationManager` (orderBy referralCode).
- Invitee list: `ReferralFragment` (orderBy referredBy).
- `AntiFarmingReferralManager`, `ReferralPingManager` and `SecurityCircleManager` read
  other users' nodes.
- `ReferralCommissionManager` reads the referrer's node.

**Migration.**

1. Add the node `publicProfiles/{uid}` = `{username, avatar, seasonCoins, totalcoins,
   isOgLegend, isAmbassador, emailVerified, lastActiveAt}`. Only a Cloud Function writes it
   (an `onWrite` trigger on `users/{uid}`, mirroring those fields), and any signed-in user
   can read it. Add `.indexOn` for seasonCoins and totalcoins. Backfill it once with an
   Admin script.
2. Add the node `referralCodes/{CODE}` = uid. Write it at signup in a transaction, with
   `.write` allowed only when `!data.exists()` and `newData.val() == auth.uid`, and
   `.read` for any signed-in user. Switch `ReferralVerificationManager` to it.
3. Replace `ReferralFragment`'s `orderByChild("referredBy")` with
   `user_referrals/{myUid}`, which is already owner-readable. Move the
   squad/circle/anti-farming checks of other users' state into callable functions.
4. Switch the leaderboards to `leaderboards/current` (cached every 5 minutes by
   `cacheSeasonLeaderboard`) or to `publicProfiles`.
5. Ship the app version, wait for adoption, then remove `users/.read`. Keep
   `users/$uid/.read` limited to the owner.

## 2. Coin minting

**Problem.** `totalcoins` and `seasonCoins` accept up to +500 per write, with no limit on
the number of writes. Rules can't count writes.

**Why it wasn't changed.** About ten client paths legitimately credit coins: session
settlement (up to 500), ads, spin and flip, milestones, welcome and invite bonuses, the
streak fallback and `WalletManager.addTokens`. A tighter rule, such as requiring
`lastSettledSessionStartTime` to advance, would break the non-session credits.

**Target design.**

- Clients can only read `totalcoins`, `seasonCoins`, `sessionEarnings`, `streak*`,
  `referralCount` and `transactions`. Enforce this with `.validate: "data.val() ==
  newData.val()"` once no client path writes them.
- Every credit goes through a callable function such as `settleSession`, `claimAdReward`
  (verified with AdMob SSV), `claimSpin` or `claimInviteBonus`. Each callable checks
  timing and caps against server time, writes the amount with the Admin SDK in one
  transaction, and appends to a ledger.
- Order: settlement first (the biggest amount), then ads with SSV, then the rest. After
  that, remove the client fallbacks `DailyStreakManager.claimViaRtdb` and
  `claimAdBonusViaRtdb`.

## 3. Cross-user writes that rules already deny

The deny is safe: nothing is lost that isn't already lost today. These features need to
move to Cloud Functions to work at all:

- `ReferralCommissionManager.distributeMiningCommission`: a transaction on the
  referrer's node.
- `LedgerManager.maybeGrantInviteBonus` stage 2 (the referrer's credit).
- `AntiFarmingReferralManager`: increments the inviter's `totalcoins` and `referralCount`.
- `DataMigrationUtil.updateUserActiveStatus`: writes `isActive`/`lastActive` on a
  referral's node. This is a one-shot migration that only logs failures. Delete it, or
  compute `isActive` on the server.

## 4. Flags that clients still write and should be server-set

- `emailVerified` and `verificationLevel` (`EmailVerificationHelper`, `SignupActivity`).
  - The right rule is `newData.val() != true || auth.token.email_verified == true`.
  - It can't be enabled yet: the client writes right after `user.reload()`, which doesn't
    refresh the ID token. The write would be rejected until the token refreshes, and
    `HomeFragment` never retries.
  - Fix first: call `getIdToken(true)` and write only after it completes. Better, set
    these fields from a callable function that reads `auth.token.email_verified`.
- `streakCount`: written by `DailyStreakManager` and also by `MiningStreakManager`,
  which mirrors a different "mining streak" value. Separate the two fields before
  bounding it.
- `isOgFounder`, `ogTier` and `legacyCoins`: client-writable until `v2Migrated` becomes
  true (`LegacyMigrationManager`). Move the migration to the server.
- `referralCount`: `ReferralFragment` writes its own count. Derive it on the server.

## 5. Bans

A banned user can call `removeValue()` on their own node (the in-app account deletion
path) and sign up again. Keep bans in an admin-only `bannedUsers/{uid}`, and add
`!root.child('bannedUsers').child(auth.uid).exists()` to `users/$uid/.write`.

## 6. Housekeeping

- `firebase_database_rules.json` and `firebase_database_rules_updated.json` are stale and
  not deployed. `INTEGRATION_GUIDE.md` (Step 4) references both. Delete them, and update
  that guide paragraph, in the same change.
- Client code reads or writes these RTDB roots, but `database.rules.json` has no rule for
  them, so every access is denied today: `ad_metrics`, `analytics`, `appConfig` and
  `news`. Add owner-scoped write rules (`ad_metrics/{uid}`, `analytics`) and public read
  rules (`appConfig`, `news`) if those features are meant to work.
