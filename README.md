# Unity Spark for Android & iOS/iPadOS

Unofficial mobile & tablet wrapper app for the **Unity Spark** web editor (`spark.unity.com/editor/`), verified on **Xiaomi Pad 7** and available as an **Android APK** and **iOS/iPadOS IPA (beta)**.

Unity Spark blocks mobile and tablet browsers by default. This app launches the editor directly in full-screen landscape mode with a desktop browser profile, seamless OAuth/Unity ID login, and built-in GPU/console diagnostics.

## Features

- **Desktop Mode (No Mobile Block):**
  - **Android:** Desktop Chrome User-Agent matching the installed Android System WebView version, `UserAgentMetadata` (`Windows`, `mobile=false`), and document-start patches (`navigator.platform`, `navigator.userAgentData`, `matchMedia`).
  - **iOS/iPadOS:** Authentic macOS Safari 26 desktop User-Agent, `WKWebView` desktop content mode, and document-start `navigator.maxTouchPoints` / `platform` / `matchMedia` patches while keeping native touch input intact.
- **Immersive Full-Screen Landscape:** Forces landscape orientation, hides system bars, and keeps the screen awake while editing.
- **Flexible Viewport Scaling:** Defaults to `Native` (1:1 Unity canvas / DPR scaling) with instant switching between `Native`, `1280px`, `1440px`, and `1680px`.
- **Unity ID & OAuth Login:** Persistent cookies plus integrated modal popup window for sign-in flows.
- **File Uploads & Exports:** Native file picker plus download support (`http/https`, `blob:`, `data:` saved to `Downloads/UnitySpark/` on Android or via the Files / Share sheet on iOS/iPadOS).
- **Control Menu (`⚙`):** Draggable top pill with live WebGPU/WebGL2 status, **Unity console error log viewer** (with one-tap copy), `WASM32`/`WASM64` engine switcher, and cache management.

---

## Download & Installation

### Android (APK)
1. Download the latest `UnitySpark-*.apk` from **[Releases](https://github.com/Pikaswelt/unity-spark-android/releases)**.
2. Install the APK on your device (allow *"Install unknown apps"* when prompted).
3. Update **Android System WebView** in the Google Play Store to the latest version (required for WebGPU).

### iPadOS / iOS (IPA — Beta, requires iPadOS/iOS 26+)
1. Download the latest `UnitySpark-iOS-*-unsigned.ipa` from **[Releases](https://github.com/Pikaswelt/unity-spark-android/releases)**.
2. Sign and install it using **AltStore**, **SideStore**, **Sideloadly**, **LiveContainer**, or **Xcode** *(unsigned IPA — Apple requires signing with your own Apple ID)*.
3. Requires **iPadOS 26 / iOS 26+** for native **Metal WebGPU** in `WKWebView`.

---

## Supported Devices

### Verified (Tested on Hardware)

| Device | OS / Chipset | Status |
| --- | --- | --- |
| **Xiaomi Pad 7** | Android 15 (HyperOS 2), Snapdragon 7+ Gen 3 (Adreno 732), 3200×2136 (3:2) | ✅ Verified & working |

### Compatible Devices (Same WebGPU / Engine Requirements)

| Category | Examples | Notes |
| --- | --- | --- |
| **Android Tablets (Snapdragon / Mali)** | Xiaomi Pad 6 / 6S Pro / 7 Pro, Samsung Galaxy Tab S8 / S9 / S10 series, OnePlus Pad / Pad 2, Lenovo Legion Tab / Tab P12, Google Pixel Tablet | APK (`v1.0.2+`), defaults to `Native` scaling |
| **Android Foldables** | Samsung Galaxy Z Fold 4 / 5 / 6, OnePlus Open, Google Pixel Fold / 9 Pro Fold, Xiaomi Mix Fold | Works best unfolded in landscape |
| **Android Smartphones** | Modern Android 12+ phones with Snapdragon (Adreno) or newer Mali GPUs | Landscape mode; adjust scaling via `⚙` |
| **Chromebooks (Android Subsystem)** | Chromebooks with Android 12+ container & WebGPU support | Alternatively use desktop Chrome directly |
| **iPadOS 26+ (iPad Air / Pro / Mini)** | Apple Silicon (M1–M4) / A16+ iPads on iPadOS 26+ | 🧪 **Beta IPA:** Native Swift `WKWebView` app with Safari 26 desktop UA & Metal WebGPU (not yet hardware-tested) |
| **iOS 26+ (iPhone)** | Modern iPhones on iOS 26+ | 🧪 **Beta IPA:** Same `WKWebView` + Metal WebGPU stack in landscape (not yet hardware-tested) |

### Minimum Requirements

- **Android:** Android 12+ recommended *(APK installs on Android 8+ / API 26, but WebGPU in Android System WebView requires Android 12+)*, up-to-date **Android System WebView** (Play Store), WebGPU-capable GPU (Qualcomm Adreno, newer ARM Mali, or Imagination), **6–8 GB+ RAM** recommended *(switch to **WASM32** in `⚙` on lower-RAM devices)*.
- **iPadOS / iOS:** **iPadOS 26 / iOS 26+** (native Metal WebGPU in `WKWebView`) plus a sideloading tool (AltStore / SideStore / Sideloadly / Xcode).

---

## Planned Devices & Features

| Platform / Feature | Status | Details |
| --- | --- | --- |
| **iPadOS 26+ & iOS 26+ Hardware Verification** | 🗓️ Planned | Real-device testing on iPad/iPhone, touch & Apple Pencil / Magic Keyboard tuning. |
| **On-Screen Touch Gamepad (`WASD` + `Space`/Drift)** | 🗓️ Planned | Toggleable virtual controls for playing Spark games without a physical keyboard (Android & iOS). |
| **Android Phone Mode (Touch Right-Click & Portrait)** | 🗓️ Planned | Optional touch right-click helper and compact UI ergonomics for small screens. |
| **Samsung DeX / Android Desktop Mode & External Displays** | 🗓️ Planned | Freeform window resizing, enhanced mouse pointer-lock and keyboard shortcut support. |
| **4 GB RAM Android Tablets** | 🗓️ Planned | Automatic startup in memory-saving `WASM32` mode. |

---

## Troubleshooting

- **Editor fails to boot / WebGPU error:** Tap `⚙` at the top to check live GPU status. Update **Android System WebView** via the Play Store and relaunch.
- **Game physics/scripts broken or crash on load:** Open `⚙` → **Engine-Modus → WASM32**, or tap **Unity-Fehlerlog** to inspect and copy console errors.
- **UI too small or too large:** Open `⚙` → **Desktop-Skalierung** and pick `Native`, `1280px`, `1440px`, or `1680px`.

---

## Building from Source

### Android
```bash
export SPARK_KEYSTORE_FILE=/path/to/keystore.jks
export SPARK_KEYSTORE_PASS="..."
export SPARK_KEY_ALIAS="unityspark"
export SPARK_KEY_PASS="..."

gradle assembleRelease
```

### iOS / iPadOS (macOS + Xcode 16+)
```bash
brew install xcodegen
cd ios && xcodegen generate
xcodebuild -project UnitySpark.xcodeproj -scheme UnitySpark -configuration Release -sdk iphoneos -arch arm64 CODE_SIGNING_ALLOWED=NO build
```
An automated macOS workflow (`.github/workflows/build-ios.yml`) also builds and packages unsigned `.ipa` releases via GitHub Actions.

---

## Disclaimer

This is an unofficial community project and is not affiliated with or endorsed by Unity Technologies. **Unity** and **Unity Spark** are trademarks of Unity Technologies.
