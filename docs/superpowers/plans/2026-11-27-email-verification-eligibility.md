# Email Verification, Forgot Password, Verified Badge & Future Token Eligibility

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Implement email verification flow, forgot password, a verified badge drawable wired into BadgeService/ProfileFragment, and a deterministic Future Token Eligibility tracker card on ProfileFragment — all Swiss-minimalist, vector-only, zero emojis, zero banned policy words.

**Architecture:** Reuse existing `EmailVerificationHelper` (already built) by wiring it into `ProfileFragment` resume + a "Verify Email" row. Add `emailVerified` field to `UserRepository.UserProfile` and sync it from FirebaseAuth. Add `ic_badge_verified_email.xml` vector drawable + `verified_email` badge type to `BadgeService`. Create `TokenEligibilityHelper.java` with deterministic eligibility evaluation. Add eligibility card UI to `fragment_profile.xml` + `ProfileFragment.java`.

**Tech Stack:** Java, Android XML layouts, Firebase RTDB, Firebase Auth, Vector Drawables.

**Spec:** User-provided task spec (Email Verification, Forgot Password, Verified Badge, Future Token Eligibility tracker).

## Global Constraints

- Swiss-minimalist UI (sharp 0dp corners, neutral palette + coral accent #F2542D, flat cards with 1px border, no gradients/glow/pills/shadows)
- Vector drawables only — zero emojis anywhere
- No cash, USD, payout, withdrawal, raffle, mining, mainnet language in user-facing copy
- Light & Dark mode support
- `emailVerified` boolean synced to `/users/{uid}/emailVerified` in RTDB
- Core browsing allowed; "Verified Account" badge + referral/eligibility credit gated on `emailVerified == true`
- Eligibility requires: emailVerified == true && !isBanned && !multiAccountFlag && v2ActiveDays >= 7 && verifiedReferralCount >= 3 (with teammates v2ActiveDays >= 3)

## Review Focus

1. Forgot password must not expose whether an email exists — generic success message regardless.
2. Email verification must reload FirebaseUser and sync `emailVerified` to RTDB on every resume/check.
3. `multiAccountFlag` and `isBanned` must be read into UserProfile from RTDB for eligibility gating.
4. Eligibility card must show each requirement as Met/In Progress with no emojis or banned words.
5. Vector drawable `ic_badge_verified_email.xml` must exist and be referenced by BadgeService.

---

### Task 1: Add `emailVerified`, `isBanned`, `multiAccountFlag` to UserRepository.UserProfile

**Files:**
- Modify: `app/src/main/java/network/lynx/app/UserRepository.java`

**Interfaces:**
- Consumes: none (adds fields to existing UserProfile)
- Produces: `UserProfile.emailVerified`, `UserProfile.isBanned`, `UserProfile.multiAccountFlag` populated from RTDB snapshot

- [ ] **Step 1:** Add `public boolean emailVerified = false;`, `public boolean isBanned = false;`, `public boolean multiAccountFlag = false;` to UserProfile class.
- [ ] **Step 2:** In `attachUserListener` onDataChange, read `snapshot.child("emailVerified")`, `snapshot.child("isBanned")`, `snapshot.child("multiAccountFlag")` booleans into the new fields.
- [ ] **Step 3:** Build `assembleDebug` and confirm compilation.

### Task 2: Create `ic_badge_verified_email.xml` vector drawable

**Files:**
- Create: `app/src/main/res/drawable/ic_badge_verified_email.xml`

**Interfaces:**
- Consumes: none
- Produces: vector drawable resource `R.drawable.ic_badge_verified_email` (shield + checkmark, Swiss style, tintable)

- [ ] **Step 1:** Write vector drawable XML following the existing badge drawable pattern (24x24 viewport, stroke-based, tint attribute).
- [ ] **Step 2:** Verify drawable compiles by building debug.

### Task 3: Add `verified_email` badge type to BadgeService

**Files:**
- Modify: `app/src/main/java/network/lynx/app/BadgeService.java`

**Interfaces:**
- Consumes: `R.drawable.ic_badge_verified_email`
- Produces: `BadgeType.VERIFIED_EMAIL` enum entry with id "verified_email", title "Verified Account", description "Email verified", icon `R.drawable.ic_badge_verified_email`

- [ ] **Step 1:** Add `VERIFIED_EMAIL("verified_email", "Verified Account", "Email verified", R.drawable.ic_badge_verified_email)` to BadgeType enum.
- [ ] **Step 2:** Build `assembleDebug` and confirm compilation.

### Task 4: Wire email verification into ProfileFragment (resume + Verify Email row)

**Files:**
- Modify: `app/src/main/java/network/lynx/app/ProfileFragment.java`
- Modify: `app/src/main/res/layout/fragment_profile.xml`

**Interfaces:**
- Consumes: `EmailVerificationHelper.checkVerificationStatus`, `EmailVerificationHelper.showVerificationDialog`, `UserRepository.UserProfile.emailVerified`
- Produces: Verified badge displayed when `emailVerified == true`; "Verify Email" row that triggers verification flow

- [ ] **Step 1:** In `fragment_profile.xml`, add a "Verified Account" row (ImageView + TextView) and an ImageView `profileVerifiedBadge` next to the username in the header.
- [ ] **Step 2:** In `initViews`, bind `profileVerifiedBadge` ImageView.
- [ ] **Step 3:** In `populateUserInfo`, show/hide verified badge based on `user.emailVerified`.
- [ ] **Step 4:** On `onResume`, call `EmailVerificationHelper.checkVerificationStatus` to reload FirebaseUser and sync `emailVerified` to RTDB, then refresh UI.
- [ ] **Step 5:** Add "Verify Email" row in layout + click listener calling `EmailVerificationHelper.showVerificationDialog`.
- [ ] **Step 6:** Build `assembleDebug` and confirm compilation.

### Task 5: Create `TokenEligibilityHelper.java`

**Files:**
- Create: `app/src/main/java/network/lynx/app/TokenEligibilityHelper.java`

**Interfaces:**
- Consumes: `UserRepository.UserProfile` fields (emailVerified, isBanned, multiAccountFlag, v2ActiveDays, verifiedReferrals)
- Produces: `TokenEligibilityResult` with `isEligible`, `requirements[]` (each: label, met boolean, current value, required value), `referralBalance` (LYX)

- [ ] **Step 1:** Define `TokenEligibilityRequirement` inner class (label, isMet, current, required) and `TokenEligibilityResult` (isEligible, List<requirement>, referralBalance).
- [ ] **Step 2:** Implement `evaluateEligibility(UserProfile user)` returning `TokenEligibilityResult`:
  - Req 1: emailVerified == true && !isBanned && !multiAccountFlag
  - Req 2: v2ActiveDays >= 7
  - Req 3: verifiedReferrals >= 3
  - isEligible = all met
  - referralBalance = user.balance (LYX)
- [ ] **Step 3:** Build `assembleDebug` and confirm compilation.

### Task 6: Add Eligibility Status card to ProfileFragment

**Files:**
- Modify: `app/src/main/java/network/lynx/app/ProfileFragment.java`
- Modify: `app/src/main/res/layout/fragment_profile.xml`

**Interfaces:**
- Consumes: `TokenEligibilityHelper.evaluateEligibility`, `UserRepository.UserProfile`
- Produces: UI card showing each requirement as Met/In Progress and referral balance (LYX)

- [ ] **Step 1:** In `fragment_profile.xml`, add "Eligibility Status" card with requirement rows (label + status pill) and referral balance row.
- [ ] **Step 2:** In `initViews`, bind eligibility card views.
- [ ] **Step 3:** In `populateUserInfo`, call `TokenEligibilityHelper.evaluateEligibility(user)` and populate the card.
- [ ] **Step 4:** Wire badge evaluation: call `BadgeService.evaluateBadges(...)` including verified_email condition when `emailVerified == true`.
- [ ] **Step 5:** Build `assembleDebug` and run `testDebugUnitTest`; confirm zero errors.

### Task 7: Final verification

**Files:**
- (none new)

- [ ] **Step 1:** Run `./gradlew assembleDebug --no-daemon` — expect BUILD SUCCESSFUL.
- [ ] **Step 2:** Run `./gradlew testDebugUnitTest --no-daemon` — expect BUILD SUCCESSFUL, zero test errors.
- [ ] **Step 3:** Grep codebase for any remaining emojis in user-facing strings and banned words (cash, payout, withdrawal, raffle, mining, mainnet) in user-facing copy.

---

**Execution method supplied:** Native (implement every task in this session). Please review the plan. Does it capture what you want?