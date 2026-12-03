# Verified Squad Invite Leaderboard & Monthly Squad Standings Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Implement a policy-compliant, anti-cheat-gated Verified Squad Invite Leaderboard & Monthly Squad Standings in Lynx Network 2.0 with 4-layer anti-fake-account verification, server-side enforcement via Cloud Functions + database.rules.json, and clean empty-state UI — zero banned words anywhere.

**Architecture:**
- Existing client-side anti-farming (ReferralVerificationManager, AntiFarmingReferralManager) stays as-is for client UX.
- New Cloud Function `verifyReferralsServerSide` runs hourly on RTDB trigger/schedule to enforce 4-layer verification server-side (3-day active proof, 1 device = 1 credit, block self-referral + duplicate device), flipping `pending` → `verified` only when all server conditions pass.
- New RTDB path `/monthly_squad_standings/{seasonId}/{uid}` written by Cloud Function with verified invite count + LYX contribution per user per season.
- New `MonthlySquadStandingsManager` client class reads `/monthly_squad_standings/{currentSeasonId}` and renders a card/section in the Squad tab (ReferralFragment) with own-rank + top list + clean empty state.
- `database.rules.json` updated so `verified = true` and invite bonus LYX cannot be written by client directly.

**Tech Stack:** Java + XML + Firebase RTDB + Cloud Functions (Node.js), Native Android (minSDK 24, targetSDK 36), Swiss design tokens (sharp corners, 1dp borders, tnum, Light/Dark themes).

**Spec:** User-provided task requirements (4 sections: policy-safe standings, 4-layer anti-fake verification, light/dark UI, build verification).

---

## Global Constraints

- Zero banned words in any new copy: `raffle`, `lottery`, `gift card`, `cash`, `money`, `$`, `USD`, `payout`, `withdraw`, `mainnet`
- Zero dummy names (no `AlphaLynx`, `CryptoHunter`, etc.)
- Swiss design: sharp corners (0dp), neutral palette + coral accent `#F2542D`, flat cards with 1px border, no gradients/glow/pills/shadows
- Tabular numbers (`tnum`) on numeric values, `1dp` borders, Light/Dark theme tokens, edge-to-edge insets
- Zero emojis in badges/ranks
- Monthly competition framed purely around "Season Squad Standings" (verified inviters + active LYX squad contributors)
- Rewarded ads strictly tied to `2x Speed Boost` (10/day, 1h duration, 30s cooldown) and `2x Streak Bonus` — no ad-to-ticket/raffle coupling
- Build: `./gradlew assembleDebug` and `./gradlew testDebugUnitTest` must pass (74 unit tests already passing)

---

## Review Focus

1. **Client tries to write `verified=true` directly** — database.rules.json must reject client writes to `user_referrals/{inviterUid}/{inviteeUid}/status` when new value is `verified`; only Cloud Function (admin SDK) can set it.
2. **Duplicate device farming** — `/devices/{deviceId}` must bind to first UID; server-side check rejects verification if deviceId already bound to different UID.
3. **Self-referral** — server-side must reject if inviterUid == inviteeUid.
4. **Empty state shows no dummy names** — Monthly Squad Standings empty state must show instructional copy only, never `AlphaLynx`/`CryptoHunter`.
5. **Banned words leak into standings copy** — any new strings.xml entries must avoid all 10 banned terms.
6. **v2ActiveDays >= 3 enforced server-side** — Cloud Function must read `users/{inviteeUid}/v2ActiveDays` and only verify when >= 3.

---

## Tasks

### Task 1: Update database.rules.json for server-side verification enforcement

**Files:**
- Modify: `database.rules.json:64-72` (user_referrals block)

**Interfaces:**
- Consumes: existing `user_referrals` rules structure
- Produces: rules where `status` can only transition `pending` → `verified` via server/admin, `inviteBonusClaimed` write-once guard

- [ ] **Step 1: Edit `user_referrals` block in `database.rules.json`**

Change `.validate` on `$inviteeUid` so:
- `status` can only be set to `pending` by client (inviter or invitee)
- `status` = `verified` requires `auth.token.admin == true` OR server-side (not client-writable)
- Add `inviteBonusClaimed` write-once validation (boolean, flip false→true only)
- Keep existing `v2ActiveDays >= 3` and `multiAccountFlag != true` condition for verified

Expected: rules file parses as valid JSON; `verified` status not client-writable

- [ ] **Step 2: Add `/devices` write restriction** (already exists at lines 79-84, verify)

Expected: `devices/{deviceId}` write only when `!data.exists()` (first binding wins)

- [ ] **Step 3: Add `/monthly_squad_standings` rules block**

New block under root rules:
- `.read`: `auth != null`
- `.write`: `auth != null && auth.token.admin == true` (client reads only; Cloud Function writes via admin SDK)
- `$seasonId`: `{ $uid: { verifiedInvites: number, lyxContribution: number, rank: number, updatedAt: number } }` with validate on each field

Expected: valid JSON block added

---

### Task 2: Create Cloud Function for server-side referral verification + monthly standings

**Files:**
- Modify: `cloud-functions/index.js` — add `verifyReferralsServerSide` (hourly schedule) and `updateMonthlySquadStandings` (daily schedule)

**Interfaces:**
- Consumes: RTDB paths `users/{uid}`, `user_referrals/{inviterUid}/{inviteeUid}`, `devices/{deviceId}`
- Produces: flips `status` to `verified`, sets `inviteBonusClaimed = true`, credits 500 LYX to inviter via transaction, writes `/monthly_squad_standings/{seasonId}/{uid}`

- [ ] **Step 1: Add `verifyReferralsServerSide` Cloud Function**

Hourly pubsub schedule. For each user with `referredBy` set and `referralVerifiedRewardPaid != true`:
- Read `users/{inviteeUid}`: check `v2ActiveDays >= 3`, `multiAccountFlag != true`, `referredBy` not self, not `REJECTED_*`
- Read `/devices/{deviceId}`: check device bound to inviteeUid (or bind if free), reject if bound to different UID
- Atomically claim `referralVerifiedRewardPaid` via transaction
- Flip `user_referrals/{inviterUid}/{inviteeUid}/status` to `verified`, set `verifiedAt`, `inviteBonusClaimed = false`
- Credit 500 LYX to invitee via `ServerValue.increment(500)`
- Write invitee transaction record
- Return count processed

- [ ] **Step 2: Add inviter reward claiming inside same function**

For each newly verified referral where `inviterRewardClaimed != true`:
- Atomically claim `inviterRewardClaimed` via transaction
- Credit 500 LYX to inviter via `ServerValue.increment(500)`, increment `referralCount`
- Write inviter transaction record

- [ ] **Step 3: Add `updateMonthlySquadStandings` Cloud Function**

Daily pubsub schedule. Compute current season ID. For each user:
- Read `/user_referrals/{uid}`: count verified referrals where `inviteBonusClaimed == true` (this season)
- Read `users/{uid}/totalcoins` season contribution (or a season-specific LYX earned field)
- Write `/monthly_squad_standings/{seasonId}/{uid}` with `verifiedInvites`, `lyxContribution`, `updatedAt`
- Compute ranks server-side (sorted by lyxContribution desc, then verifiedInvites desc)

- [ ] **Step 4: Deploy/verify functions syntax**

Expected: `firebase functions:config` not needed; syntax check via `node --check index.js` (if node available) or manual review

---

### Task 3: Create MonthlySquadStandingsManager client class

**Files:**
- Create: `app/src/main/java/network/lynx/app/MonthlySquadStandingsManager.java`

**Interfaces:**
- Consumes: FirebaseAuth uid, FirebaseDatabase reference to `/monthly_squad_standings/{seasonId}`
- Produces: `StandingsEntry` list sorted by rank, own entry, listener callback `onStandingsLoaded(List<StandingsEntry>, StandingsEntry ownEntry)`

- [ ] **Step 1: Create `StandingsEntry.java` model**

Fields: `uid`, `username`, `verifiedInvites` (int), `lyxContribution` (double), `rank` (int), `isOwn` (boolean), `seasonId` (String)

- [ ] **Step 2: Create `MonthlySquadStandingsManager.java`**

Methods:
- `getCurrentSeasonId()` — derive from `SeasonTimeHelper` or a simple month-based string (`yyyy-MM`)
- `loadStandings(Context, StandingsCallback)` — single-value read of `/monthly_squad_standings/{seasonId}`, ordered by `lyxContribution` desc, limit 50
- `getOwnStandingsEntry(Context, uid, callback)` — read own entry under current season

Callback interface: `StandingsCallback { void onLoaded(List<StandingsEntry> entries, StandingsEntry ownEntry); }`

Expected: compiles cleanly, no banned words in any strings

---

### Task 4: Add Monthly Squad Standings card/section to Squad tab (ReferralFragment)

**Files:**
- Modify: `app/src/main/res/layout/fragment_referral_new.xml` — add Monthly Squad Standings card section below Pending Verification list
- Create: `app/src/main/res/layout/component_monthly_squad_standings.xml` — card layout (header, own-stat row, top list recycler, empty state, community note)
- Create: `app/src/main/res/layout/item_standings_entry.xml` — single standings row (rank, avatar placeholder, username, verified invites, LYX contribution)
- Modify: `app/src/main/java/network/lynx/app/ReferralFragment.java` — integrate MonthlySquadStandingsManager, populate card
- Modify: `app/src/main/res/values/strings.xml` — add standings strings (copy-safe)

- [ ] **Step 1: Add strings to `strings.xml`**

New strings (copy-safe, zero banned words):
- `monthly_squad_standings_title` = "Monthly Squad Standings"
- `monthly_squad_standings_subtitle` = "Top verified inviters and active LYX contributors this season"
- `monthly_squad_standings_own_label` = "Your standing"
- `monthly_squad_standings_own_invites` = "Verified invites: %d"
- `monthly_squad_standings_own_lyx` = "Season LYX: %.2f"
- `monthly_squad_standings_empty` = "No verified squad builders yet this season. Invite friends and mine 3+ active days to appear here."
- `monthly_squad_standings_community_note` = "Monthly community recognition is announced on our Telegram and X channels."
- `standings_rank_header` = "Rank"
- `standings_invites_header` = "Verified Invites"
- `standings_lyx_header` = "Season LYX"

- [ ] **Step 2: Create `component_monthly_squad_standings.xml`**

Swiss-design card:
- Header: title + subtitle + divider
- Own standing row: label + value (verified invites + season LYX)
- Top list header: Rank | Username | Verified Invites | Season LYX
- RecyclerView for entries (limit 10 visible)
- Empty state: centered text + instruction (no dummy names)
- Community note: subtle text pointing to Telegram/X

- [ ] **Step 3: Create `item_standings_entry.xml`**

Single row: rank number (tnum), username, verified invites (tnum), LYX contribution (tnum)

- [ ] **Step 4: Integrate into `ReferralFragment.java`**

- In `onCreateView`: inflate/include the standings card, init `MonthlySquadStandingsManager`
- In `loadReferralData()` / `onResume()`: load standings, populate own stat + recycler
- Empty state: hide recycler, show empty text when no entries
- Wire `MonthlySquadStandingsManager.StandingsCallback`

Expected: card renders with real data or clean empty state; zero banned words; no emojis in badges/ranks

---

### Task 5: Build verification and banned-word audit

**Files:**
- Verify: `./gradlew assembleDebug`
- Verify: `./gradlew testDebugUnitTest`
- Verify: zero banned words in new/changed files

- [ ] **Step 1: Run banned-word audit**

Scan all new/modified files for: `raffle`, `lottery`, `gift card`, `cash`, `money`, `$`, `USD`, `payout`, `withdraw`, `mainnet`

- [ ] **Step 2: Run `./gradlew assembleDebug --no-daemon`**

Expected: BUILD SUCCESSFUL

- [ ] **Step 3: Run `./gradlew testDebugUnitTest`**

Expected: all 74 tests passing, no new failures

---

## Execution Handoff

Plan complete and saved to `docs/superpowers/plans/2026-11-27-verified-squad-invite-leaderboard.md`. Please review the plan. Does it capture what you want, and which execution approach should we use?

- **Native** — I implement every task myself in this session (recommended: tasks are tightly coupled through shared RTDB paths and UI, cheapest/fastest).
- **Subagent-driven** — fresh subagent per task with reviewer between each.
