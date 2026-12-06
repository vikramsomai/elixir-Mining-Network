# Referral & Verified Active Inviter Audit Plan

**Goal:** Inspect Lynx Network 2.0's Java codebase and Firebase RTDB schema/rules to document how referrals and "verified active referrals" are stored, counted, and protected against fraud, and provide a safe read-only verification query/helper to identify the top verified active inviter for this week's reward check.

**Architecture:** Read-only inspection of `app/src/main/java/` and any RTDB rules / Cloud Functions in the workspace. No production data or reward balances will be modified.

## Steps
- [ ] **Step 1:** Locate all referral, verification, and anti-fraud fields and RTDB paths (`verifiedReferrals`, `referralCount`, `referrals`, `invitedBy`, `activeReferrals`, `emailVerified`, `multiAccountFlag`, `isBanned`, `/publicProfiles`, `/referrals`, `/users`) in `app/src/main/java/` and any RTDB rules/functions.
- [ ] **Step 2:** Read the exact Java logic in `UserRepository.java`, `ReferralFragment.java`, `ReferralUtils.java`, `SquadBoostMath.java`, and `AntiCheatValidator.java` (or equivalent) to document how "verified" and "active" referrals are determined and what anti-fraud signals exist.
- [ ] **Step 3:** Provide a safe, read-only Firebase RTDB query / verification helper listing top users ordered by `verifiedReferrals` (with username/UID, active referral count, and `lastActive` timestamp) excluding flagged/unverified/self-referral accounts, without exposing sensitive user secrets.
