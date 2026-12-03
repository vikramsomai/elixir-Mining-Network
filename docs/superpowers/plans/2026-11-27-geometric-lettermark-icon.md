# Geometric Lettermark Monogram ("LX") Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Replace the legacy animal/fox logo with a clean, big-tech Swiss-minimalist geometric "LX" monogram across the adaptive launcher icon (`ic_launcher`), themed launcher icon (`monochrome`), and in-app/splash vector drawables (`ic_lynx_logo_swiss.xml` and `ic_lynx_logo.xml`).

**Architecture:** Pure vector XML assets (`VectorDrawable`) built with mathematical precision on a standard `108dp × 108dp` adaptive viewport (content strictly bounded within the `66dp–72dp` circular/squircle mask safe zone) and `120dp × 120dp` in-app viewport. The lettermark features a bold architectural "L" stem in `#F2542D` Flame Orange interwoven with a crisp `#FFFFFF` dynamic "X" diagonal on a deep `#0D0F12` dark ground.

**Tech Stack:** Android VectorDrawable XML, Adaptive Icons (`adaptive-icon` v26+), Gradle / Android Studio, Android Vector Asset Pipeline.

**Spec:** User prompt to replace animal/fox icon with a clean, big-tech geometric lettermark ("L" or "LX" monogram) for Lynx Network 2.0 with Swiss-minimalist principles (flat geometry, crisp edges, zero gradients, zero shadows, zero emojis, exact brand palette `#F2542D`, `#0D0F12`, `#FAFAFA`).

## Global Constraints
- Strictly flat geometry, crisp edges, zero gradients, zero drop shadows, zero emojis.
- Brand palette: `#F2542D` (Flame Orange), `#0D0F12` (Dark Surface), `#FFFFFF` (White), `#FAFAFA` (Light Surface).
- Adaptive launcher safe zone: all foreground vector paths must lie strictly within the `72dp` diameter circle centered at `(54, 54)` (bounding box `[32, 32]` to `[76, 76]`) so circular, rounded-square, squircle, and teardrop OEM masks never clip.
- Zero AAPT, resource, or compile errors; all unit tests must pass (`./gradlew testDebugUnitTest`).

## Review Focus
1. **Mask clipping on diverse launchers:** Icon content must not bleed outside the 66-72dp diameter safe circle.
2. **Light & Dark mode contrast:** The in-app logo must remain legible and punchy on both `#FAFAFA` light mode and `#0D0F12` dark mode.
3. **Themed icon support (Android 13+):** `ic_launcher_monochrome.xml` must provide single-color paths so Material You tinting works cleanly.
4. **Layout asset references:** `activity_splash.xml`, `activity_login.xml`, `activity_signup.xml`, and `activity_referral.xml` must render cleanly with the updated lettermark.
5. **No broken density fallbacks:** Bitmap mipmaps (`mipmap-mdpi`, `hdpi`, etc.) are superseded by `mipmap-anydpi-v26/ic_launcher.xml` on Android 8.0+ devices.

---

### Task 1: Create Adaptive Launcher Vector Drawables (`ic_launcher_background`, `ic_launcher_foreground`, `ic_launcher_monochrome`)

**Files:**
- Modify: `app/src/main/res/drawable/ic_launcher_background.xml`
- Modify: `app/src/main/res/drawable/ic_launcher_foreground.xml`
- Modify: `app/src/main/res/drawable/ic_launcher_monochrome.xml`
- Inspect: `app/src/main/res/mipmap-anydpi-v26/ic_launcher.xml`
- Inspect: `app/src/main/res/mipmap-anydpi-v26/ic_launcher_round.xml`

**Steps:**
- [ ] 1. Update `ic_launcher_background.xml` to use a solid deep dark `#0D0F12` background (`108dp × 108dp` viewport).
- [ ] 2. Update `ic_launcher_foreground.xml` to construct the geometric "LX" monogram within the `[32, 32]` to `[76, 76]` safe zone (centered at `54, 54`):
  - Bold architectural "L" stem and base in `#F2542D` Flame Orange.
  - Interlocking dynamic "X" diagonal elements in crisp `#FFFFFF` white.
  - Clean hairlines and precise 45°/90° Swiss geometry.
- [ ] 3. Update `ic_launcher_monochrome.xml` to contain the single-color silhouette for Material You dynamic theming.
- [ ] 4. Verify `mipmap-anydpi-v26/ic_launcher.xml` and `ic_launcher_round.xml` correctly reference background, foreground, and monochrome.

---

### Task 2: Update In-App & Splash Vector Marks (`ic_lynx_logo_swiss.xml` & `ic_lynx_logo.xml`)

**Files:**
- Modify: `app/src/main/res/drawable/ic_lynx_logo_swiss.xml`
- Modify: `app/src/main/res/drawable/ic_lynx_logo.xml`
- Inspect: `app/src/main/res/layout/activity_splash.xml`
- Inspect: `app/src/main/res/layout/activity_login.xml`
- Inspect: `app/src/main/res/layout/activity_signup.xml`
- Inspect: `app/src/main/res/layout/activity_referral.xml`

**Steps:**
- [ ] 1. Update `ic_lynx_logo_swiss.xml` to match the geometric "LX" lettermark monogram:
  - High-craft Swiss modernist execution with self-contained deep `#0D0F12` geometric container and `#F2542D` / `#FFFFFF` lettermark so it renders with maximum contrast on both Light and Dark surfaces.
- [ ] 2. Update `ic_lynx_logo.xml` to match `ic_lynx_logo_swiss.xml` identically, ensuring legacy and current layout references both resolve to the geometric lettermark.
- [ ] 3. Review `activity_splash.xml`, `activity_login.xml`, `activity_signup.xml`, and `activity_referral.xml` to ensure logo views display with proper sizing (72dp–84dp) and zero distortion.

---

### Task 3: Build Verification, Unit Tests & Real-Device Testing

**Files:**
- Inspect: `build_log.txt`

**Steps:**
- [ ] 1. Run `./gradlew testDebugUnitTest` and verify all 78 tests pass.
- [ ] 2. Run `./gradlew assembleDebug` and confirm zero AAPT, resource, or compilation errors.
- [ ] 3. Install APK on connected Android test device (`192.168.1.164:39853`).
- [ ] 4. Launch `SplashActivity` and `MainActivity`, and inspect the home screen launcher icon and splash logo on device.
- [ ] 5. Take screenshots of Splash / Auth screen and device home screen to visually verify the lettermark icon.
