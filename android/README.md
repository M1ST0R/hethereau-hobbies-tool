# HHT Mobile — Android prototype

> Experimental branch: `android/mobile-overlay-prototype`. The Android companion is a prototype and is not yet a release build.

HHT Mobile combines an on-screen HHT control panel, a dedicated income OCR crop, and named tap endpoints for Neverness to Everness.

## Included

- Bilingual (English/Russian) one-time onboarding and control screens.
- Permission setup for overlay display, battery restrictions, notifications, and optional tap automation. Screen capture permission is requested when starting capture, not during onboarding.
- Floating HHT panel with Start/Scan, Pause/Resume, Stop, endpoint editing, individual endpoint test, ordered endpoint smoke-test sequence, and one Quit HHT action.
- Adaptive screen capture through Android MediaProjection.
- On-device Tesseract 5 OCR through Tesseract4Android, using one persistent engine instance on a dedicated worker thread.
- Income and energy use separate narrow crops containing only the numeric counter. Tesseract is configured for a single text line, numeric classification, and the whitelist `0123456789/`.
- Counters are first read at their captured resolution. If the strict ratio parser rejects the result, HHT retries once with a 2× grayscale/contrast-enhanced crop.
- The English `tessdata_fast` model is downloaded by a script and SHA-1 Git-blob verified before CI builds the APK. The verified model is packaged into the APK assets and copied into the app-private directory on first OCR use.

## Owner Selection tap endpoints

The Android configuration now has four named endpoints, matching the Owner Selection flow:

1. **Shop** — `Магазин`, the button near the bottom of the event screen
2. **Hammer** — `Молоток`, the repeated income action inside the shop
3. **Exit (ESC)** — the visible in-game exit/back button on the phone
4. **Claim reward** — `Получить`, the reward-screen button

The desktop reference positions are relative to a 1600×900 game client: Shop (1435, 838), Hammer (65, 383), Claim reward (968, 699). They are reference points only; Android stores separately calibrated normalized coordinates for the current screen.

The point editor asks the user to select an action and then tap its matching game button. Its top grip can be dragged out of the way, and saved markers can be dragged for fine adjustment. The full display is available for calibration, including the bottom game area. `Undo` restores the previous endpoint map, `Clear` removes all endpoints, and `Done` saves the configuration.

The endpoint map is saved locally on the phone in app-private `SharedPreferences` storage and survives app restarts. Coordinates are normalized from raw display pixels (`MotionEvent.rawX` / `rawY`) and checked against the saved aspect ratio; changing orientation or aspect ratio requires recalibration. The point editor, saved markers, and tap-debug crosshair use full-screen overlay windows with `FLAG_LAYOUT_IN_SCREEN | FLAG_LAYOUT_NO_LIMITS`, so they share the display origin used by `GestureDescription`. Existing coordinate profiles are preserved by this update.

A legacy anonymous list of up to three saved points is migrated in its original order to Shop, Hammer, and Claim reward. The new Exit endpoint is left unconfigured until the user calibrates it.

Each endpoint can be tested individually. The **Test cycle** button runs a guarded one-tap sequence in the order Shop → Hammer (once) → Exit → Claim reward, after confirmation. This is only an endpoint smoke test, not the OCR-controlled repeated hammer loop or a screen-transition-aware automation cycle. Run it only from the Owner Selection event screen, and expect the reward button to be tapped at the end. Single-point tests send the exact calibrated display pixel to `dispatchGesture()` without adding or subtracting status-bar or navigation-bar offsets. Tap duration follows `ViewConfiguration.getTapTimeout()`, as in Android CTS. After Android completes the injected gesture, a short non-touchable crosshair is drawn in a full-screen overlay using the same coordinate origin as the calibration editor; the panel reports the exact `(x, y)` and display size. A completed Accessibility gesture confirms Android completed the injection; it does not prove that the game accepted the tap.

**Exit (ESC) is a coordinate endpoint on Android** because the game displays an on-screen button. It belongs between income completion and Claim reward. Android system Back remains a separate OS navigation action and is not tapped by HHT. All four endpoints can be tested individually; the complete automatic cycle remains disabled until its screen transitions and OCR conditions are implemented.

## Tap automation and privacy

Tap execution requires the user to enable **HHT Tap Control** manually in Android Accessibility settings. Android does not allow HHT to enable this access silently.

The service uses Android's `AccessibilityService.dispatchGesture()` API to send a tap at a saved coordinate. Its configuration sets `canPerformGestures=true` and `canRetrieveWindowContent=false`: it can perform the gesture requested by the user, but it does not inspect the game's accessibility tree or read other apps' UI text.

## Energy and income scan lifecycle

Android now has a separate energy OCR path alongside the existing income OCR:

- Energy is read from a narrow top-right crop calibrated against the supplied 2244×1008 phone screenshots (`x=77.0–84.5%`, `y=0.5–8.0%` of the captured frame). The crop excludes the adjacent plus and close icons.
- The crop must contain one unambiguous full `current / maximum` ratio. A lone number, an impossible value where current exceeds maximum, or conflicting ratios are rejected.
- The full frame must also contain the wide, bright `Открыть магазин` button fingerprint in the bottom-right. This extra visual gate matters because the energy ratio is also visible on the reward screen, before reward cost is deducted.
- The exact same energy pair must be recognized in two consecutive captured frames before it is stored as confirmed.
- While the energy ratio and event-menu button fingerprint remain visible, Android treats the event-menu energy panel as present and continues checking it.
- When the menu fingerprint/ratio disappears for three consecutive frames, Android leaves the energy-menu state and resumes the normal income crop. The last confirmed energy value is retained; missing energy OCR never clears it.
- When the energy region and menu fingerprint reappear after the challenge/reward flow, the new value must be confirmed twice before replacing the retained value.
- The floating HHT panel displays the current energy OCR state separately from income.

**The crop coordinates are calibrated against the two attached 2244×1008 phone screenshots.** The income counter crop is `x=83.5–92.5%`, `y=8.5–16.0%`; the energy crop is `x=77.0–84.5%`, `y=0.5–8.0%`. In both cases the number-only crop was checked visually against the supplied images. The bottom-right `Открыть магазин` fingerprint also matches the attached event-menu frame. This does not yet prove that the live MediaProjection frame is pixel-identical to the supplied screenshots; an on-device run with this build is still required. When no energy ratio is found, HHT continues to show the raw recognized text from the crop.

This is energy recognition and retention only. The Android worker does not yet use energy to decide whether to start another cycle; that safety gate belongs to the later OCR-driven automation state machine.

## OCR engine and calibration

HHT uses Tesseract 5 through the Android wrapper `Tesseract4Android` (OpenMP 4.9.0). The engine is initialized once on a dedicated OCR worker because `TessBaseAPI` is not thread-safe. It uses `OEM_LSTM_ONLY`, `PSM_SINGLE_LINE`, numeric classification, and a whitelist containing only digits and `/`. This avoids treating unrelated labels or icons as useful OCR output.

The `eng.traineddata` file is the `tessdata_fast` 4.0.0 English LSTM model. The build downloads it from the upstream repository and verifies its Git blob SHA before packaging. The upstream model data and the Tesseract4Android wrapper are Apache-2.0; the model's `COPYING` text is included in the APK assets at `tessdata/COPYING`.

The attached screenshots place the income counter digits at approximately 83.5–92.5% of screen width and 8.5–16.0% of screen height. Energy is cropped separately at 77.0–84.5% width and 0.5–8.0% height. Both crops were inspected against the supplied screenshots. If the game changes its interface, aspect ratio, or HUD placement, either crop may need recalibration.

The same `Image.Plane` row-by-row extraction pattern used by ScreenTranslation is used to create a tightly packed RGBA bitmap. The frame reader validates pixel format, pixel stride, row stride and buffer length rather than assuming Android's row padding can be represented as a simple padded bitmap width. OCR then receives only the corresponding counter crop.

## Permissions and Android behaviour

- Minimum Android version: Android 8.0 (API 26), required for `TYPE_APPLICATION_OVERLAY`.
- The user must explicitly allow HHT to display over other apps.
- The user must approve each screen-capture session through the Android system prompt when capture is started. HHT does not retain or reuse a MediaProjection token. Screen capture is not part of onboarding because it is required on each start anyway.
- On Android 14+, HHT follows `MediaProjection.Callback.onCapturedContentResize()` and resizes both the virtual display and ImageReader surface to the selected app/display region. This prevents fixed HUD crops from being shifted by system-added letterboxing when the user shares a single app window.
- Screen capture runs in a foreground service with the `mediaProjection` service type.
- The service registers `MediaProjection.Callback` and releases its virtual display and image reader when capture stops.
- The user must separately enable HHT Tap Control in Accessibility settings before taps can be sent. Its service can dispatch user-configured gestures but has `canRetrieveWindowContent=false` and does not read other apps' UI tree.
- HHT does not request `REQUEST_IGNORE_BATTERY_OPTIMIZATIONS`; the active screen-capture session uses the user-approved MediaProjection foreground service.
- The floating HHT panel and point editor reserve visible system-bar insets; hidden navigation bars do not create an artificial no-tap area at the bottom of the game.
- If the user selects the entire display in the Android capture prompt, the overlay may also appear in the captured image. Select the game app/window when Android offers that option.
- Play Protect or other Android installation verification is controlled by the operating system; HHT does not attempt to bypass it.

## Build

Requirements:

- JDK 17
- Android SDK Platform 36
- Android SDK Build Tools 36.0.0
- Gradle 9.6.0
- Android Gradle Plugin 9.5.0

Before a local build, download and verify the trained data model from the `android/` directory:

```bash
bash scripts/download_tesseract_model.sh
gradle --no-daemon :app:testDebugUnitTest :app:assembleDebug
```

The workflow runs the same download script automatically before building. The model binary is intentionally not committed to Git; the script checks its expected Git blob SHA before placing it in `app/src/main/assets/tessdata/`.

Debug APK output:

```
app/build/outputs/apk/debug/app-debug.apk
```

The branch includes an Android GitHub Actions workflow that builds this debug APK and uploads it as an artifact. This repository snapshot does not yet include a Gradle wrapper.


## Updating development APKs without uninstalling

Debug builds use the application ID `com.m1stor.hhtmobile.debug`. Android allows an update only when the package ID and signing certificate match. GitHub-hosted runners generate a temporary default debug key, so builds signed with that fallback may not update each other.

To make CI debug APKs update-installable, configure these repository Actions secrets (Settings → Secrets and variables → Actions):

- `HHT_DEBUG_KEYSTORE_BASE64`: base64 contents of the dedicated development keystore file provided separately
- `HHT_DEBUG_KEYSTORE_PASSWORD`: keystore password
- `HHT_DEBUG_KEY_ALIAS`: `hht-debug`
- `HHT_DEBUG_KEY_PASSWORD`: key password

Once the secrets are configured, CI signs all debug APKs with the same certificate. Keep this key private and do not use it to sign production releases. Pull-request builds without secrets use the default runner key and are not guaranteed to be update-compatible. If an APK signed with the runner's temporary key is already installed, Android requires a **one-time uninstall** to switch certificates. Install the first APK signed with the persistent key after that; subsequent CI APKs should update in place. CI now verifies the APK certificate against the configured keystore.
