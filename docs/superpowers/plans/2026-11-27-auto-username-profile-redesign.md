# Automatic Username Generation + Profile Redesign

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Auto-generate and persist a fallback `username` when `/users/{uid}` has a null/blank username, and keep the Profile screen clean, theme-aware (Light/Dark), edge-to-edge safe, vector-only (zero emojis), and free of banned cash/raffle/payout copy.

**Architecture:** Add deterministic username generation + persistence inside `UserRepository.attachUserListener` (and on creation paths), so every account always has a valid username propagated to Home/Squad/Network/Profile. Keep Profile UI Swiss-minimalist using existing color/drawable tokens; no new emoji, no banned words.

**Tech Stack:** Java, Android XML layouts, Firebase RTDB, Vector Drawables.

**Spec:** User-provided task spec (Automatic username when not set + Profile screen redesign).

## Global Constraints

- Username fallback: sanitized email prefix before `@`, or `lynx_` + first 6 alphanumeric chars of `uid`, lowercased/trimmed to 3–20 chars.
- Persist generated username to `/users/{uid}/username` only when missing/empty; preserve existing non-empty username.
- Swiss-minimalist UI (sharp 0dp corners, neutral palette + coral accent #F2542D, flat cards with 1px border, no gradients/glow/pills/shadows)
- Vector drawables only — zero emojis anywhere
- No cash, USD, payout, withdrawal, raffle, mining, mainnet language in user-facing copy
- Light & Dark mode support; edge-to-edge safe (WindowInsets)

## Review Focus

1. Username generation must be deterministic and collision-aware enough (sanitized email prefix or uid-based).
2. Generated username must be written back to RTDB so it persists across sessions/screens.
3. Existing non-empty usernames must never be overwritten.
4. Profile screen must show the username prominently and remain theme-aware/edge-to-edge safe.
5. Zero emojis and zero banned words in all user-facing copy.

---

### Task 1: Add username generation helper + persistence to UserRepository

**Files:**
- Modify: `app/src/main/java/network/lynx/app/UserRepository.java`

**Interfaces:**
- Consumes: `snapshot.child("username")`, `snapshot.child("email")`, `uid`
- Produces: `currentUser.username` always non-blank; writes generated username to `userRef.child("username")` when missing/empty

- [ ] **Step 1:** Add a `generateFallbackUsername(String email, String uid)` private static method: sanitize email prefix before `@` (alphanumeric + underscore only, lowercase), fallback to `lynx_` + first 6 alphanumeric of uid; trim to 3–20 chars; ensure minimum length by padding.
- [ ] **Step 2:** In `attachUserListener` onDataChange, after reading username: if blank/null, compute fallback, set `currentUser.username`, and `userRef.child("username").setValue(fallback)`.
- [ ] **Step 3:** Build `assembleDebug` and confirm compilation.

### Task 2: Wire username generation on account creation (Signup/Login)

**Files:**
- Modify: `app/src/main/java/network/lynx/app/SignupActivity.java`
- Modify: `app/src/main/java/network/lynx/app/LoginActivity.java`

**Interfaces:**
- Consumes: `UserRepository`-style fallback logic (duplicate small helper or call into UserRepository)
- Produces: New accounts always have a username persisted on creation

- [ ] **Step 1:** In `SignupActivity.saveUserToDatabase`, if `username` is blank, compute fallback from email/uid and put it into `userData` before `setValue`.
- [ ] **Step 2:** In `LoginActivity.updateUI`/`firebaseAuthWithGoogle` new-user path, if `displayName`/username blank, compute fallback and store it.
- [ ] **Step 3:** Build `assembleDebug` and confirm compilation.

### Task 3: Profile screen cleanup & username prominence

**Files:**
- Modify: `app/src/main/res/layout/fragment_profile.xml`
- Modify: `app/src/main/java/network/lynx/app/ProfileFragment.java`

**Interfaces:**
- Consumes: `UserRepository.UserProfile.username`
- Produces: Username shown prominently in header; clean Swiss-minimalist layout; edge-to-edge insets preserved; vector-only icons

- [ ] **Step 1:** In `fragment_profile.xml`, ensure header shows `profileName` (username) clearly; keep all icons vector (`@drawable/` refs); no emoji text; no banned words.
- [ ] **Step 2:** In `ProfileFragment.populateUserInfo`, set `profileName` from `user.username` with a non-blank guard.
- [ ] **Step 3:** Build `assembleDebug` and confirm compilation.

### Task 4: Final verification

**Files:**
- (none new)

- [ ] **Step 1:** Run `./gradlew assembleDebug --no-daemon` — expect BUILD SUCCESSFUL.
- [ ] **Step 2:** Run `./gradlew testDebugUnitTest --no-daemon` — expect BUILD SUCCESSFUL, zero test errors.
- [ ] **Step 3:** Grep modified Java/XML for emojis and banned words (cash, payout, withdrawal, raffle, mining, mainnet) in user-facing copy.

---

**Execution method supplied:** Native (implement every task in this session). Please review the plan. Does it capture what you want?