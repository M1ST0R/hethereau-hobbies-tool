# HHT Mobile — Android

HHT Mobile is the Android companion app for **Hethereau Hobbies Tool (HHT)**. It automates the **Owner Selection / Подборка владельца** flow in Neverness to Everness (NTE) using user-approved screen capture, on-device OCR, and Android Accessibility gestures.

> **Required characters:** Mint, Nanally, and Baicang (Минт, Наналли и Байканг).
>
> Android cannot inspect the game's accessibility tree. Visitor presence is inferred only from confirmed changes to the income counter; HHT does not claim to visually detect visitors.

## Distribution variants

| Variant | Application ID | Purpose |
|---|---|---|
| `devDebug` | `com.m1stor.hhtmobile.debug` | Development / diagnostics |
| `stableRelease` | `com.m1stor.hhtmobile` | Public stable APK |

Both variants use the same automation engine and the built-in NTE 20:9 landscape tap profile.

### Development build

The dev overlay keeps raw OCR diagnostics such as `frame=2244x1008`, crop dimensions, confidence, luminance statistics, and raw Tesseract text. It also exposes the tap-profile editor, individual endpoint test, and diagnostic status text.

### Stable build

The stable overlay shows user-facing messages only, for example:

- `Доход найден: 1800/1900`
- `Доход не найден`
- `Энергия: 538/700`
- `Энергия не найдена`

The stable overlay has no profile editor or Test button. It exposes a single full-width **Запустить / Остановить** control. The profile remains embedded in the APK and is loaded automatically for supported displays.

## Automation

- Capture the NTE **app/window**, not the entire display. Android asks for permission each time a capture session starts.
- The initial cycle requires confirmed event-menu energy above zero. A confirmed zero stops the cycle.
- Shop is tapped first. The clicker waits for the shop transition and the game's income HUD before it starts Hammer.
- Hammer is always sent in batches of five gestures with 180 ms spacing, including near and slightly above the target. A small overshoot is preferred to slowing the final part into one-hit OCR cycles.
- Every successful Hammer batch is followed by **one fresh income OCR check**. If the value has not increased, HHT waits and repeats the Hammer batch. There is no fixed retry count: the delay backs off to 1.5, 2, then 3 seconds and stays at 3 seconds.
- An invalid/low-confidence income result or an OCR timeout stops the automation instead of repeatedly polling the same frame or tapping blindly. The user can also stop it at any time.
- When the target is reached, HHT taps Exit and Claim, verifies return to the event menu, and starts another challenge while confirmed energy remains above zero.

The clicker does not use a loop of eight OCR attempts after each Hammer batch. The separate initial Shop/HUD confirmation still performs bounded scans; if the HUD cannot be confirmed, the Shop action is retried once and then the automation stops.

## Tap profile and supported layout

The APK contains a versioned built-in profile for **20:9 landscape**. The previously tested four endpoint targets are Shop, Hammer, Exit, and Claim. The profile is selected automatically when the display matches the supported aspect ratio; unsupported layouts are not given guessed coordinates.

The point editor and individual endpoint test are intentionally available only in the dev build. The stable build keeps the same internal profile but hides those developer controls.

Current calibration assumes that NTE occupies the full display. Arbitrary app-window offsets and other aspect ratios are not claimed to be supported. Use the NTE app/window capture option for OCR.

## Permissions and privacy

HHT requires:
- Display over other apps, for the floating panel.
- Screen capture permission from Android, for OCR.
- HHT Tap Control enabled manually in Android Accessibility settings, for configured gestures.
- Notifications on Android 13+ for the foreground capture status.

The Accessibility service has `canPerformGestures=true` and `canRetrieveWindowContent=false`. It can dispatch taps at configured coordinates but cannot read other apps' UI or inspect the game tree. HHT does not request battery-optimization exemptions.

## Build locally

Requirements: JDK 17, Android SDK Platform 36, Build Tools 36.0.0, and Gradle 9.6.0.

From the `android/` directory:

```bash
bash scripts/download_tesseract_model.sh
gradle --no-daemon \
  -PhhtVersionName=1.0.0 \
  -PhhtVersionCode=1000000 \
  :app:testDevDebugUnitTest \
  :app:assembleDevDebug \
  :app:assembleStableRelease
```

The OCR model is downloaded and checked against a pinned Git blob SHA before packaging. The binary model is not committed to the repository.

## Signing and updates

Development and production signing keys must remain separate.

### Development updates

To update an installed dev APK in place, configure these repository Actions secrets:

- `HHT_DEBUG_KEYSTORE_BASE64`
- `HHT_DEBUG_KEYSTORE_PASSWORD`
- `HHT_DEBUG_KEY_ALIAS`
- `HHT_DEBUG_KEY_PASSWORD`

The dev package ID is `com.m1stor.hhtmobile.debug`.

### Stable releases

A stable release is signed with a dedicated production key. Configure:

- `HHT_ANDROID_RELEASE_KEYSTORE_BASE64`
- `HHT_ANDROID_RELEASE_KEYSTORE_PASSWORD`
- `HHT_ANDROID_RELEASE_KEY_ALIAS`
- `HHT_ANDROID_RELEASE_KEY_PASSWORD`

The build verifies the produced APK certificate against that key before uploading the release artifact. The development key must **never** be used for production releases. Keep the production keystore and passwords private and backed up; losing the key prevents future in-place updates of the stable package.

## CI

The unified [Build workflow](../.github/workflows/build.yml) builds desktop packages and Android variants. Android CI runs dev unit tests, assembles the diagnostic dev APK, and assembles the stable release variant. Stable release publication additionally requires the production signing secrets and certificate verification.

