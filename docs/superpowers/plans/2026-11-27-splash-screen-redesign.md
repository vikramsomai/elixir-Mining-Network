# Splash Screen Redesign Implementation Plan

> **For agentic workers:** Use superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax.

**Goal:** Redesign the Lynx Network 2.0 Splash Screen (XML + themes + Java) to be calm, Swiss-minimalist, theme-aware (Light/Dark), edge-to-edge safe, non-blocking, with UMP consent + auth routing and timeout fallback — zero banned words (`mining`, `cash`, `raffle`, `gift card`, `mainnet`).

**Architecture:**
- `activity_splash.xml`: Flat background `?attr/colorSurface`, centered geometric vector mark (`ic_lynx_logo`) with `#F2542D` accent, "Lynx Network" typography, thin `LinearProgressIndicator` near bottom, `ViewCompat.setOnApplyWindowInsetsListener` for system bars, ConstraintLayout for 360dp-safe spacing.
- `SplashTheme` (values/styles.xml + values-night/styles.xml): theme-aware status/nav bar colors matching background; light/dark icon contrast.
- `values-v31/themes.xml` (new): Android 12+ splash screen `windowSplashScreenAnimatedIcon` + theme.
- `SplashActivity.java` (renamed from `splash.java`): UMP consent init with timeout fallback, route to MainActivity (signed in) or LoginActivity (signed out), `finish()` so Back never returns to splash, no App Open ad on splash.
- `AndroidManifest.xml`: reference `.SplashActivity`.

**Tech Stack:** Java + XML + Material Components (LinearProgressIndicator), AndroidX Core SplashScreen, Firebase Auth, UMP SDK.

**Spec:** User-provided task requirements (3 sections: visual layout, startup flow, verification).

---

## Global Constraints

- Zero banned words in new copy: `mining`, `cash`, `raffle`, `gift card`, `mainnet`
- Zero emojis, no drop shadows, no flashy gradients
- Swiss design: sharp corners (0dp), neutral palette + coral accent `#F2542D`, flat cards, 1dp borders, `tnum` tabular numbers
- Light/Dark theme tokens: `?attr/colorSurface`, `?attr/colorOnSurface`, `colorPrimary`, `colorPrimaryDark`
- Edge-to-edge safe with WindowInsets on all system bars
- Progress indicator: thin `2dp` bar near bottom, clean spacing, no overlap on 360dp screens
- Timeout fallback so navigation always proceeds even if UMP/auth hangs
- `finish()` after routing to MainActivity/LoginActivity
- Build: `./gradlew assembleDebug` and `./gradlew testDebugUnitTest` must pass

---

## Review Focus

1. **Banned word "mining" leakage** — existing `splash.java` has `miningIndicator`, `startMiningAnimation`, "Mining-themed animation" comments; new code must not reuse these names or any "mining" copy.
2. **Timeout fallback** — UMP consent or Firebase auth must never block navigation indefinitely; a fixed timeout always proceeds.
3. **Back navigation** — `finish()` after `startActivity` so splash never reappears on Back press.
4. **No App Open ad on splash** — no cold-launch ad before consent/auth settles.
5. **360dp safe** — progress bar and text must not overlap on smallest width screens.

---

## Tasks

### Task 1: Redesign activity_splash.xml (Swiss-minimalist, theme-aware, edge-to-edge)

**Files:**
- Modify: `app/src/main/res/layout/activity_splash.xml`

**Interfaces:**
- Consumes: theme attrs `?attr/colorSurface`, `?attr/colorOnSurface`, `?attr/colorPrimary`, drawable `@drawable/ic_lynx_logo`
- Produces: flat splash layout with centered logo + "Lynx Network" text + bottom LinearProgressIndicator

- [ ] **Step 1: Rewrite `activity_splash.xml`**

Replace glow gradients, CardView, pulsing dots, retry/error UI with:
- Root ConstraintLayout, `android:background="?attr/colorSurface"`, `fitsSystemWindows="true"`
- `ViewCompat.setOnApplyWindowInsetsListener` applied in Java (not XML) for status/nav insets
- Centered vertical chain: `ic_lynx_logo` ImageView (64dp, tint `?attr/colorOnSurface` or coral accent), "Lynx Network" TextView (20sp bold, `?attr/colorOnSurface`, letterSpacing), thin subtitle (optional)
- `LinearProgressIndicator` (2dp height, `android:indeterminate="true"`, track/indicator colors from theme) near bottom, above a small status caption
- All margins/dimensions from `dimens.xml` (4dp grid); no overlap on 360dp widths
- Remove: glow drawables, CardView, pill tagline, dots, ProgressBar spinner, retry button, no-internet text, "mining" identifiers

Expected: valid XML, compiles, no banned words

---

### Task 2: Update SplashTheme for Light/Dark + Android 12+

**Files:**
- Modify: `app/src/main/res/values/styles.xml` (SplashTheme block)
- Modify: `app/src/main/res/values-night/styles.xml` (SplashTheme block)
- Create: `app/src/main/res/values-v31/themes.xml` (Android 12+ splash screen icon)

**Interfaces:**
- Consumes: color tokens from `colors.xml` / `colors.xml` (night)
- Produces: theme-aware status/nav bar colors, light/dark icon contrast, Android 12+ animated icon

- [ ] **Step 1: Update `values/styles.xml` SplashTheme**

Set: `android:statusBarColor`=`?attr/colorSurface`, `android:navigationBarColor`=`?attr/colorSurface`, `android:windowBackground`=`?attr/colorSurface`, `android:windowLightStatusBar`=true (light bg → dark icons), `colorPrimary`=`@color/colorPrimary`, `colorOnPrimary`=`@color/white`

- [ ] **Step 2: Update `values-night/styles.xml` SplashTheme**

Set: `android:windowLightStatusBar`=false (dark bg → light icons), `android:windowLightNavigationBar`=false, same surface colors

- [ ] **Step 3: Create `values-v31/themes.xml`**

```xml
<style name="Theme.Patra.Splash" parent="Theme.SplashScreen">
  <item name="windowSplashScreenBackground">?attr/colorSurface</item>
  <item name="windowSplashScreenAnimatedIcon">@drawable/ic_lynx_logo</item>
  <item name="windowSplashScreenAnimationDuration">400</item>
  <item name="postSplashScreenTheme">@style/Theme.Patra</item>
</style>
```

And point SplashTheme parent to `Theme.Patra.Splash` on API 31+ via override, or keep simple. Expected: valid XML

---

### Task 3: Rewrite SplashActivity.java (UMP consent + auth routing + timeout)

**Files:**
- Create: `app/src/main/java/network/lynx/app/SplashActivity.java`
- Delete: `app/src/main/java/network/lynx/app/splash.java`
- Modify: `AndroidManifest.xml` (`.splash` → `.SplashActivity`)

**Interfaces:**
- Consumes: `UmpConsentManager.requestConsentAndInitializeAds`, `SessionManager.isLoggedIn()`, `FirebaseAuth.getCurrentUser()`
- Produces: Intent to MainActivity or LoginActivity, `finish()`, timeout handler

- [ ] **Step 1: Create `SplashActivity.java`**

```java
public class SplashActivity extends AppCompatActivity {
    private static final int SPLASH_TIMEOUT_MS = 2500;
    private boolean navigated = false;

    @Override protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        EdgeToEdge.enable(this);
        setContentView(R.layout.activity_splash);
        ViewCompat.setOnApplyWindowInsetsListener(findViewById(R.id.splashRoot), (v, insets) -> {
            Insets sb = insets.getInsets(Type.statusBars());
            Insets nb = insets.getInsets(Type.navigationBars());
            v.setPadding(v.getPaddingLeft(), sb.top, v.getPaddingRight(), nb.bottom);
            return insets;
        });
        initializeAndRoute();
    }

    private void initializeAndRoute() {
        // UMP consent with timeout fallback (never block)
        UmpConsentManager.requestConsentAndInitializeAds(this, () -> proceedAfterConsent());
        new Handler(Looper.getMainLooper()).postDelayed(() -> {
            if (!navigated) proceedAfterConsent();
        }, SPLASH_TIMEOUT_MS);
    }

    private void proceedAfterConsent() {
        if (navigated) return;
        navigated = true;
        boolean loggedIn = SessionManager.getInstance(this).isLoggedIn()
            && FirebaseAuth.getInstance().getCurrentUser() != null;
        Intent intent = new Intent(this, loggedIn ? MainActivity.class : LoginActivity.class);
        intent.setFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_NEW_TASK);
        startActivity(intent);
        overridePendingTransition(android.R.anim.fade_in, android.R.anim.fade_out);
        finish();
    }

    @Override protected void onDestroy() {
        super.onDestroy();
        // callbacks are one-shot via navigated flag; no lingering Handler needed
    }
}
```

No App Open ad on splash. No "mining" copy anywhere. Zero banned words.

- [ ] **Step 2: Delete `splash.java`**

- [ ] **Step 3: Update `AndroidManifest.xml`**

Change `android:name=".splash"` → `android:name=".SplashActivity"`. Keep `android:theme="@style/SplashTheme"`, `android:exported="true"`, MAIN/LAUNCHER intent filter.

---

### Task 4: Build verification + banned-word audit

**Files:**
- Verify: `./gradlew assembleDebug`
- Verify: `./gradlew testDebugUnitTest`
- Verify: grep new/modified files for banned words

- [ ] **Step 1: Banned-word audit**

Scan `activity_splash.xml`, `SplashActivity.java`, `styles.xml` (light+night), `values-v31/themes.xml`, `AndroidManifest.xml` for: `mining`, `cash`, `raffle`, `gift card`, `mainnet`

- [ ] **Step 2: `./gradlew assembleDebug --no-daemon`**

Expected: BUILD SUCCESSFUL

- [ ] **Step 3: `./gradlew testDebugUnitTest --rerun-tasks`**

Expected: all tests passing

---

## Execution Handoff

Plan complete. Proceeding with Native execution (I implement every task in this session). Tasks are tightly coupled (XML ↔ Java ↔ themes ↔ manifest all reference each other), so subagent-driven would add context-switch overhead without benefit.
