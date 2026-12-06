# Referral Reward Eligibility Check Plan

**Goal:** Perform a read-only eligibility audit of top referrers in Firebase RTDB for tomorrow's referral reward check, filtering out fake accounts, self-referrals, shared-device clusters, and inactive/unverified invites.

**Architecture:** Read-only Node.js inspection against `/users` and `/user_referrals` using `scripts/firebase-service.json`, cross-referencing Java & Cloud Function anti-fraud rules. Zero production writes.

## Steps
- [ ] **Step 1:** Verify eligibility rules in `UserRepository.java`, `cloud-functions/economy.js`, and `cloud-functions/index.js` (`emailVerified`, `multiAccountFlag`, `isBanned`, `deviceId`, `v2ActiveDays`, `lastActive`).
- [ ] **Step 2:** Run a read-only RTDB query across all referrers and their invitees to compute `verifiedActive`, `activeThisWeek`, `flaggedExcluded`, invitee session activity, and `lastActive`.
- [ ] **Step 3:** Classify each top referrer (`ELIGIBLE - #1`, `ELIGIBLE - RUNNER UP`, `HOLD / MANUAL REVIEW`, or `INELIGIBLE`) with exact reasons, without modifying any production data.
