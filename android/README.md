# HHT Mobile — Android prototype

> Experimental branch: `android/mobile-overlay-prototype`. This is an Android companion prototype for Hethereau Hobbies Tool (HHT), not a production release. The Windows/Linux desktop application remains separate and is not modified by this Android module.

HHT Mobile provides an on-screen control panel, user-approved screen capture, local counter OCR, and Android tap automation primitives for the **Owner Selection / Подборка владельца** flow in Neverness to Everness (NTE).

> **Required characters:** for the Owner Selection challenge, the team must include **Mint, Nanally, and Baicang** (Минт, Наналли и Байканг).
>
> Android cannot inspect the game's accessibility tree. Visitor presence is inferred indirectly from confirmed income changes; when no income increase is detected, HHT waits and retries Hammer rather than claiming that a visitor was visually detected.

## Current status — 2026-12-04

- **Android package:** `com.m1stor.hhtmobile.debug`
- **Version:** `0.1.11-prototype` (`versionCode = 12`; debug version name has the `-debug` suffix)
- **Latest CI:** the 0.1.11 Android workflow validates six Hammer retries and mandatory OCR verification after every series
- **Physical-device validation:** the user confirmed one complete Shop → Hammer → Exit → Claim cycle on 2026-12-04
- **Capture mode:** use the NTE game as an **app/window**, not the entire display
- **Idle OCR:** one scan every 7 seconds; clicker requests immediate income-only or energy-only scans
- **Farming cadence:** five Hammer gestures per batch at 180 ms spacing below 70% progress; one-hit/one-scan precision mode for the final 30%; after no confirmed income change, the full Hammer series is repeated up to 6 times with 1.5–2 second waits
- **Shop loading:** the clicker waits an additional 4 seconds after the tap service's Shop transition delay before the first income OCR scan

- **Energy guard:** any confirmed value above 0 is enough to start a cycle; `0` stops the loop. The previous 32-energy desktop reserve is not applied on Android.
- **Tap reliability:** an Android gesture explicitly rejected or cancelled by the system is retried up to three total attempts, with a 300 ms pause. Hammer gestures use 180 ms inter-tap spacing. This does not retry gestures that Android reports as completed; OCR remains the check that the game actually registered income progress.
- **Visitor retry series:** when OCR cannot confirm income progress after a Hammer batch, HHT waits for the next visitor window, repeats the full Hammer series up to six times, checking the income counter after every series.

- **P2 cycle loop:** verifies event-menu energy, runs one challenge, taps Exit and Claim, verifies return to the event menu, and repeats while energy remains above zero
- **OCR recovery:** ordinary valid reads do not trigger contrast preprocessing; each native OCR operation has an 8-second cancellation watchdog, and the clicker stops after two consecutive 10-second response timeouts or three consecutive invalid income results
- **Point setup:** the built-in `NTE 20:9 landscape` profile and all four endpoints have been physically verified; the user confirmed the full single-cycle flow.

## Included

- Bilingual (English/Russian) onboarding and control screens.
- Draggable floating HHT panel with background OCR metrics, endpoint editing, individual endpoint test, and a guarded clicker Start/Stop control.
- User-approved Android MediaProjection capture in a visible foreground service.
- Dynamic capture resizing through `MediaProjection.Callback.onCapturedContentResize()`; the virtual display and ImageReader surface follow the selected content size.
- On-device Tesseract 5 OCR through Tesseract4Android 4.9.0, using one persistent engine instance on a dedicated worker thread and interruptible hOCR recognition with an 8-second watchdog.
- Separate income and event-menu energy crops, strict ratio parsing, contrast fallback only for invalid/low-confidence reads, and two-frame confirmation for energy.
- OCR diagnostics in the floating panel and Android logcat.
- Four named Owner Selection endpoints: Shop, Hammer, Exit (in-game button), and Claim reward.
- A versioned built-in endpoint profile packaged in APK assets, with optional user overrides stored in app-private SharedPreferences.
- Idle OCR throttled to one scan every 7 seconds, with explicit forced income reads for clicker verification.
- Clicker: confirms event-menu energy before starting, taps Shop, retries once if the income HUD is absent, batches five Hammer taps with a 180 ms inter-tap delay below 70% progress, and switches to one-hit OCR verification near the target. After the target, it taps Exit → Claim, confirms return to the event menu using the Shop-button fingerprint and two energy readings, then starts another cycle while energy remains above zero. A zero-energy reading stops the loop. No-progress batches repeat the full Hammer series up to six times with a 1.5–2 second wait; every initial and retry series is followed by a fresh income OCR scan before another series can start.
- A CI build that runs unit tests, assembles the debug APK, verifies the configured persistent development signing certificate, and uploads `HHT-Mobile-debug`.

## Important: choose app/window capture, not full-display capture

**Known-good on-device setting:** in Android's MediaProjection chooser, select the NTE game as an **app/window**. Do not select the entire display for the current calibrated OCR workflow.

This is the capture mode confirmed by the physical-device test on 2026-12-03. After selecting the game window, the income and energy OCR results matched the visible game counters. Full-display capture previously produced unreliable OCR crops because the captured composition could include a different layout/letterboxing and the floating HHT overlay.

The Android 14+ resize callback is implemented as an additional safeguard:

1. Android reports the selected content width and height through `onCapturedContentResize()`.
2. HHT resizes the `VirtualDisplay`.
3. HHT creates a matching `ImageReader`, switches the display surface, and closes the previous reader.
4. A fresh frame is requested before OCR resumes.

The callback reports the captured content dimensions, not an arbitrary screen-space origin. Current tap dispatch is still calibrated against the full display; see [Predefined tap profiles](#roadmap) before extending taps to non-fullscreen or differently positioned app windows.

The user must approve each capture session through the Android system prompt. HHT does not retain or reuse a MediaProjection token. If Android offers an app/window selection, choose the NTE game. Selecting the entire display can include other visible UI and is not the validated mode for the fixed HUD crops.

## On-device OCR validation — 2026-12-03

The two screenshots in the latest device test are the current reference examples. Both are landscape captures at **2244×1008**.

| Screen state | Expected counter | Observed OCR | Confidence | Interpretation |
|---|---:|---|---:|---|
| Owner Selection gameplay / income row | `0/2100` | `raw=0/2100` | 11 | Correct value, but low confidence; require stronger confirmation before automating from this reading |
| Event menu / energy row | `538/700` | `raw=538/700` | 96 | Correct, high-confidence energy read; confirmed and stored |
| Event menu / income crop | No income row visible | `raw=<empty>` | 0 | Expected for this screen; not an OCR failure |

When the game leaves the event menu, the last confirmed energy value is retained. The test panel showed `538/700` retained while the income gameplay screen was active.

The confidence score is Tesseract's `meanConfidence()` value on a 0–100 scale. The clicker rejects readings below 8. The observed `0/2100` sample had confidence 11 and is accepted when the parsed ratio is valid; unchanged or contradictory reads are retried rather than treated as immediate failure.

## OCR engine and image processing

HHT uses Tesseract 5 through `Tesseract4Android` (OpenMP 4.9.0). The engine is initialized once on a dedicated OCR worker because `TessBaseAPI` is not thread-safe.

Tesseract configuration:

- Language/model: English `eng`
- Engine mode: `OEM_LSTM_ONLY`
- Page segmentation: `PSM_SINGLE_LINE`
- Numeric classification enabled
- Character whitelist: `0123456789/`

The `eng.traineddata` file is the `tessdata_fast` 4.0.0 English LSTM model. CI downloads it from the upstream repository and verifies its Git blob SHA before packaging. The verified model is included in APK assets and copied into the app-private directory on first OCR use. The model's `COPYING` text is included in the APK assets.

### Income crop

Calibrated against the supplied 2244×1008 game screenshots:

- X: 83.5–92.5% of captured frame width
- Y: 8.5–16.0% of captured frame height
- At 2244×1008: approximately **202×76 px**

The crop targets only the numeric income ratio in the upper-right HUD row. It is processed when the event-menu energy panel is not considered present.

### Energy crop

Calibrated against the supplied 2244×1008 game screenshots:

- X: 77.0–84.5% of captured frame width
- Y: 0.5–8.0% of captured frame height
- At 2244×1008: approximately **169×75 px**

The crop excludes the adjacent plus and close icons. Energy is only treated as event-menu energy when the full frame also contains the visual fingerprint of the wide, bright `Открыть магазин` button near the bottom-right. This prevents the same energy ratio on a reward screen from being mistaken for the event menu.

### OCR preprocessing and parsing

1. HHT crops the narrow counter region from the latest captured frame.
2. Tesseract first reads the crop at its captured size.
3. If the strict parser rejects the result, HHT retries once with a 2× enlarged, grayscale, contrast-enhanced crop.
4. The parser accepts complete `current / maximum` ratios and validates numeric bounds.
5. The income and energy values are presented separately.

Energy-specific rules:

- Require one unambiguous full ratio.
- Reject a lone number, impossible values where current exceeds maximum, and conflicting ratios.
- Require the same pair in two consecutive captured frames before storing it as confirmed.
- Keep the last confirmed value when the menu disappears.
- After three consecutive menu/ratio misses, leave the event-menu state and resume income scanning.

Income-specific rules:

- Parse the income crop separately from energy.
- Reject impossible values where current exceeds maximum.
- A missing income row on the event-menu screen is expected and should not be treated as a failed gameplay read.
- The P1 clicker applies an 8/100 minimum confidence. A valid baseline read is accepted once; after Hammer, the clicker requires a monotonic increase with the same maximum and retries transient mismatches.

### OCR diagnostics

The floating panel now exposes a compact diagnostic line for each counter:

- `frame`: full MediaProjection frame dimensions
- `crop`: dimensions of the OCR region
- `conf`: Tesseract mean confidence (0–100)
- `luma`: sampled luminance range, percentage of bright pixels, dark pixels, and transparent pixels
- `raw`: text returned by Tesseract before ratio formatting

Example format (illustrative, not a measured result):

```text
frame=2244x1008 crop=202x76 conf=87
luma={Y=2-248 white=17% black=30% alpha0=0%}
raw=0/2100
```

These diagnostics separate several failure classes: wrong frame geometry, a blank/black crop, OCR initialization/runtime errors, and text that Tesseract sees but the ratio parser rejects.

### Image.Plane conversion

The captured RGBA `Image.Plane` is copied row-by-row into a tightly packed bitmap. The frame reader validates pixel format, pixel stride, row stride, and buffer length rather than assuming Android's row padding can be represented as a simple padded bitmap width. OCR receives only the corresponding counter crop.

## Owner Selection tap endpoints

The Android configuration has four semantic endpoint types:

1. **Shop** — `Магазин`, the event-menu button that opens the shop
2. **Hammer** — `Молоток`, the repeated income-producing action in the shop flow
3. **Exit (ESC)** — the visible in-game exit/back button
4. **Claim reward** — `Получить`, the reward-screen button

The desktop reference positions are relative to a 1600×900 game client: Shop (1435, 838), Hammer (65, 383), Claim reward (968, 699). They are desktop reference points only; they must not be copied directly into Android coordinates.

### Built-in endpoint profile — v1

The APK now includes a versioned profile in `app/src/main/assets/tap_profiles.json`.

- Profile ID: `nte-owner-selection-landscape-20-9-v1`
- Profile label: `NTE 20:9 landscape`
- Reference screenshots: three user-supplied game frames from 2026-12-03, each **2244×1008**.
- Matching: landscape display aspect ratio within **±0.01** of the reference frame's 2.22619 ratio. This covers the common 20:9 layout; it does not claim support for every Android aspect ratio.
- Coordinate space: normalized full-display coordinates, converted to current display pixels at dispatch time.
- Unsupported orientations/aspect ratios do not receive guessed built-in points; manual calibration remains available.

Reference point centers (approximate, derived from the supplied images):

| Endpoint | Reference target | Pixel center in 2244×1008 | Normalized X | Normalized Y |
|---|---|---:|---:|---:|
| Shop | Event menu — `Открыть магазин` | `(2018, 976)` | 0.899287 | 0.968254 |
| Hammer | Gameplay — hammer control | `(250, 352)` | 0.111408 | 0.349206 |
| Exit | Gameplay — top-left door/exit icon | `(199, 54)` | 0.088681 | 0.053571 |
| Claim | Result screen — `Получить` | `(1325, 810)` | 0.590463 | 0.803571 |

The result screen also contains a separate `Выйти` button. The built-in `Exit` endpoint deliberately targets the top-left in-game exit icon from the gameplay frame; `Claim` targets only `Получить`. The result-screen `Выйти` control is not substituted for either endpoint.

All four endpoints were subsequently verified on the user's device on 2026-12-03. The user also confirmed that `Defaults / Сброс` restores all four markers to the correct positions. The Shop target remains close to the bottom edge, so future profiles must preserve its verified safe hit area.

A completed Android gesture confirms that Android dispatched the input; the clicker separately checks that the income counter increased before issuing the next Hammer tap.

### Android point storage and user overrides

- `TapPointStore` loads saved user coordinates first. If no override exists, it selects a compatible built-in profile from the APK asset.
- Editing a marker saves the complete endpoint map as a user override in app-private SharedPreferences.
- The point editor opens with built-in markers already placed on supported layouts. It remains available for optional fine-tuning and for manual setup on unsupported layouts.
- `Defaults / Сброс` removes the user override and restores the matching built-in profile.
- Each point stores normalized `xRatio`, `yRatio`, and the current full-display aspect ratio.
- Coordinates are dispatched as full-display pixels. This initial profile assumes the game occupies the full display in the supported landscape layout; it does not solve arbitrary app-window screen-space origins.
- The current coordinate schema remains versioned. A schema-version change invalidates old coordinates because earlier builds mixed raw display and local overlay-window coordinates.
- Existing legacy anonymous lists are still migrated in the established order Shop, Hammer, Claim reward. The Exit endpoint is left unconfigured for those old lists.

The point editor supports endpoint selection, marker movement, Undo, reset-to-defaults, and Done. Individual points can be tested. The editor and tap-debug crosshair use full-screen overlay windows; the debug marker is non-touchable and appears only after a gesture completes.

### Tap execution and guarded clicker

Tap execution requires the user to enable **HHT Tap Control** manually in Android Accessibility settings. Android does not allow HHT to enable this access silently.

The service uses `AccessibilityService.dispatchGesture()`. Its configuration sets:

- `canPerformGestures=true`
- `canRetrieveWindowContent=false`

It can perform user-configured gestures but does not inspect the game's accessibility tree or read other apps' UI text.

The floating panel provides three endpoint tools: edit the built-in profile, test an individual endpoint, and start/stop the guarded clicker.

The P1 clicker currently performs:

1. Require active screen capture and the Accessibility tap service to be enabled and connected. The user starts it from the Owner Selection event menu.
2. Tap **Shop** first. The tap service waits **3,000 ms** after the gesture for the game's countdown to finish.
3. Force an income-only OCR frame, bypassing the normal 7-second idle interval and energy crop. A valid income ratio is the proof that the shop opened.
4. If the income HUD is absent after three forced OCR attempts, retry Shop once. If it is still absent after the second attempt, stop instead of continuing blindly.
5. Accept one valid baseline income reading with Tesseract confidence ≥8/100. The observed `0/2100` sample scored 11.
6. Tap **Hammer** once. The tap service waits **1,400 ms** for the animation and then the clicker requests a fresh income-only read.
7. Accept the first valid monotonic increase with the same maximum. If the reading is unchanged, lower, invalid, or low-confidence, retry the OCR read up to eight times before stopping. No further Hammer tap is sent until the income increase is observed.
8. Stop at the income target, or stop safely on tap failure, capture loss, or exhausted OCR retries.

The floating panel's **Stop clicker** control interrupts the loop. The main HHT **ON/OFF** switch also stops the clicker and screen capture. OCR has no separate Pause or Stop controls; while capture is enabled, idle OCR runs every **7 seconds**.

P1 currently ends when the income target is reached. It does **not** tap Exit or Claim yet; those screen transitions and actions belong to P2. Android reporting that a gesture completed is not proof that the game accepted it—the clicker requires OCR-confirmed income progress after each Hammer tap.

The visible in-game Exit button is a coordinate endpoint. Android system Back remains a separate OS navigation action and is not tapped by HHT.

## Permissions, privacy, and Play Protect

Manifest permissions currently include:

- `SYSTEM_ALERT_WINDOW` — required for the floating HHT panel
- `FOREGROUND_SERVICE` and `FOREGROUND_SERVICE_MEDIA_PROJECTION` — required for the visible screen-capture foreground service
- `POST_NOTIFICATIONS` — used for the ongoing capture notification

HHT does **not** request `REQUEST_IGNORE_BATTERY_OPTIMIZATIONS`; the previous battery-optimisation exemption flow has been removed. Screen capture runs only after the user approves the Android system prompt and remains visible through the foreground-service notification.

The Accessibility service must be enabled separately by the user. It can dispatch taps but cannot retrieve other apps' window content.

### Sideload warning

One device reported an Android warning when installing the sideloaded APK. The application does not attempt to bypass Play Protect or suppress Android verification. Removing the unnecessary battery-optimisation exemption reduced requested privileges, but it does not establish why Play Protect showed the warning. The APK's CI signing certificate is verified; certificate consistency alone does not guarantee Play Protect approval. Any genuine malware verdict must be reviewed through Google's supported process.

## Roadmap

P0 has been physically verified and P1 guarded clicking is implemented. The next stage is **P2 — the complete OCR state machine**. It must not blindly tap on timers alone.

### P0 — Built-in endpoint profiles — implemented for the first layout

The APK now ships a versioned JSON profile for the 20:9 landscape layout derived from the three 2244×1008 reference screenshots.

Implemented:

- The four semantic endpoint IDs remain Shop, Hammer, Exit, and Claim.
- Profile data is packaged inside the APK; SharedPreferences stores only user overrides.
- The profile is selected by landscape orientation and a strict aspect-ratio match (±0.01).
- Endpoints are stored as normalized full-display coordinates and converted to current screen pixels when dispatched.
- Unsupported layouts receive no built-in points and still require manual calibration.
- User-edited positions take precedence; Reset restores the built-in profile.
- The first profile assumes NTE fills the display. Arbitrary app-window offsets are not inferred from MediaProjection dimensions.

P0 validation completed on the user's device on 2026-12-03:

- Shop, Hammer, Exit, and Claim all tapped their intended targets.
- The user tested `Defaults / Сброс`; all four built-in markers returned to the correct positions.
- The first profile remains limited to the supported 20:9 landscape display and assumes that NTE occupies the full display.

**Reference material:** the three 2026-12-03 screenshots show the event-menu Shop button, gameplay Hammer and top-left Exit controls, and the result-screen Claim button.

### P1 — Single-cycle automation — implemented and physically tested

- The main app has one large HHT ON/OFF control and a high-contrast warning to capture NTE as an app/window.
- The floating panel exposes endpoint editing/testing and clicker Start/Stop.
- Shop is the first action; the clicker waits for the game's transition/countdown and requires a valid income HUD before farming.
- If the income HUD does not appear, Shop is retried once.
- The baseline income is confirmed by two nearby readings with the same target.
- The current Android flow uses five Hammer gestures per batch (180 ms spacing) below 70% progress, then switches to one hit followed by OCR in the final 30%.
- A full single-cycle Shop → Hammer → Exit → Claim flow was confirmed by the user on-device on 2026-12-04.

### P2 — Repeated Owner Selection state machine — in progress

Current state flow:

`EVENT_MENU → SHOP_OPENING → SHOP_READY → INCOME_LOOP → EXITING → CLAIMING → VERIFY_RETURN`

Implemented in the current branch:

- Confirm event-menu energy before the first Shop tap.
- Start another Android cycle whenever confirmed event-menu energy is above zero; stop when it reaches zero.
- After Claim, invalidate the old menu reading, request fresh energy scans, require the event-menu Shop-button fingerprint plus two matching energy readings, then repeat while energy is sufficient.
- Stop safely when the event menu/energy is not confirmed within 20 seconds.
- Cancel a native OCR pass after 8 seconds; the clicker stops after two consecutive 10-second OCR response timeouts or three consecutive invalid income results instead of retrying for minutes.
- Avoid expensive contrast preprocessing when a valid reading already meets the clicker confidence threshold.

Still to complete:

- Add a visual fingerprint for the reward screen before tapping Claim. At present, Exit and Claim use the calibrated points and the tap service's transition delays; the return-to-menu step is visually checked.
- Verify repeated cycles and energy depletion on a real device.
- Collect an on-device OCR trace for the remaining rare slow-recognition cases.

### P3 — Device/layout coverage

- Add additional built-in profiles only after reference screenshots and tap targets are verified.
- Test different supported aspect ratios, display densities, app-window sizes, and Android versions.
- Add repeatable on-device diagnostics and regression screenshots for both OCR crops and each endpoint.
- Revisit Play Protect feedback using the exact device warning text and Google's supported review path.

## Build

Requirements:

- JDK 17
- Android SDK Platform 36
- Android SDK Build Tools 36.0.0
- Gradle 9.6.0
- Android Gradle Plugin 9.5.0

From the `android/` directory:

```bash
bash scripts/download_tesseract_model.sh
gradle --no-daemon :app:testDebugUnitTest :app:assembleDebug
```

The model binary is intentionally not committed to Git. The script downloads the pinned upstream `eng.traineddata`, checks its expected Git blob SHA, and places it in `app/src/main/assets/tessdata/`.

The Android workflow uses Google's public Maven Central mirror before Maven Central, with Maven Central retained as a fallback. Gradle dependency caching is enabled for the trusted in-repository Android branch; fork pull requests remain cache-read-only. This was added after run #267 failed because Maven Central returned repeated HTTP 429 responses. Run #268 passed after the mirror/cache change.

CI output:

```
app/build/outputs/apk/debug/app-debug.apk
```

The workflow runs:

```bash
gradle --no-daemon :app:testDebugUnitTest :app:assembleDebug
```

It then verifies the APK certificate against the configured persistent development keystore and uploads the `HHT-Mobile-debug` artifact for 14 days.

The repository does not yet include a Gradle Wrapper.

## Updating development APKs without uninstalling

Debug builds use application ID `com.m1stor.hhtmobile.debug`. Android allows an update only when the package ID and signing certificate match. CI uses the persistent development signing key when the repository Actions secrets are configured.

Required repository Actions secrets:

- `HHT_DEBUG_KEYSTORE_BASE64` — base64 contents of the dedicated development keystore
- `HHT_DEBUG_KEYSTORE_PASSWORD` — keystore password
- `HHT_DEBUG_KEY_ALIAS` — alias (currently `hht-debug`)
- `HHT_DEBUG_KEY_PASSWORD` — key password

Keep this key private and do not use it to sign production releases. CI verifies the APK certificate when the key is configured. If an APK signed with a different temporary key is already installed, Android requires a one-time uninstall to switch certificates; subsequent builds signed with the same persistent key should update in place.
