# BYD Open Remote

[![English](https://img.shields.io/badge/Language-English-006C4C?style=for-the-badge)](README.md)
[![Bahasa Indonesia](https://img.shields.io/badge/Bahasa-Indonesia-00658E?style=for-the-badge)](README.id.md)

Free, open-source, unofficial Android remote control & Material You home-screen widget app for BYD vehicles connected to BYD DiLink Cloud (`com.bydopenremote.app`).

[![Download Android APK](https://img.shields.io/badge/Download_APK-Latest_Release-006C4C?style=for-the-badge&logo=android&logoColor=white)](https://github.com/kennyric/byd-open-remote/releases/latest)
[![Direct APK Download](https://img.shields.io/badge/Direct_Download-BYD--Open--Remote.apk-00658E?style=for-the-badge)](https://github.com/kennyric/byd-open-remote/releases/latest/download/BYD-Open-Remote.apk)

> **Quick Install:** **[Download BYD-Open-Remote.apk](https://github.com/kennyric/byd-open-remote/releases/latest/download/BYD-Open-Remote.apk)** or view **[GitHub Releases](https://github.com/kennyric/byd-open-remote/releases/latest)**, then complete the **[Pre-Login Setup Guide](#pre-login-setup-guide-2nd-account--password--pin)** below before signing in.

> [!IMPORTANT]
> **Security Recommendation — Use a Secondary BYD Account:** Do **not** sign in with your primary owner account. Authorize a secondary email address from your main BYD account with Remote Control permissions, register or sign into that secondary account in the official BYD App, configure its login password and 6-digit Operation PIN, verify a remote command once in the official app, and then sign into BYD Open Remote.

> [!NOTE]
> **Watch Companion Notice:** This repository originated alongside a Huawei Watch GT 4 bridge (`watch-gt4/`), so legacy watch modules and Java package namespaces (`com.bydwatch.companion`) remain in the codebase. **Huawei Watch integration is currently not working** — use the **Android phone app, Quick Settings tile, and home-screen widgets**, which work standalone without a watch.

> **Disclaimer:** Independent open-source community project by **Kenny Ricardo**, not affiliated with, endorsed by, or connected to BYD Co. Ltd. **Free software — not for commercial sale or resale (*Tidak diperuntukkan untuk jual beli*).**

---

## Feature Demo & Screenshots

*All screenshots below were captured on an Android emulator using synthetic dummy data.*

<table>
  <tr>
    <td align="center"><b>Vehicle Controls &amp; Telemetry</b></td>
    <td align="center"><b>Manual / Auto Climate Popup</b></td>
    <td align="center"><b>Home-Screen 4×3 Widget</b></td>
  </tr>
  <tr>
    <td align="center"><img src="docs/screenshots/controls.png" alt="Vehicle Controls" width="240"/></td>
    <td align="center"><img src="docs/screenshots/climate_dialog.png" alt="Climate Settings Popup" width="240"/></td>
    <td align="center"><img src="docs/screenshots/widget_4x3.png" alt="Home Screen 4x3 Widget" width="240"/></td>
  </tr>
  <tr>
    <td align="center"><b>4×3 Widget Style Switcher</b></td>
    <td align="center"><b>Action Lock &amp; Biometric Security</b></td>
    <td align="center"><b>In-App 2nd Account Setup Guide</b></td>
  </tr>
  <tr>
    <td align="center"><img src="docs/screenshots/preferences.png" alt="Preferences and Widget Style Switcher" width="240"/></td>
    <td align="center"><img src="docs/screenshots/preferences_security.png" alt="Single-Flight Action Lock and Biometric Security" width="240"/></td>
    <td align="center"><img src="docs/screenshots/setup_guide.png" alt="In-App Setup Guide" width="240"/></td>
  </tr>
  <tr>
    <td align="center" colspan="4"><b>All 4 Selectable Battery Styles (4×3 Widget)</b></td>
  </tr>
  <tr>
    <td align="center"><b>Capsule</b></td>
    <td align="center"><b>Ring</b></td>
    <td align="center"><b>Bento</b></td>
    <td align="center"><b>Tank</b></td>
  </tr>
  <tr>
    <td align="center"><img src="docs/screenshots/widget_style_capsule.png" alt="Capsule Battery Style" width="230"/></td>
    <td align="center"><img src="docs/screenshots/widget_style_ring.png" alt="Ring Battery Style" width="230"/></td>
    <td align="center"><img src="docs/screenshots/widget_style_bento.png" alt="Bento Battery Style" width="230"/></td>
    <td align="center"><img src="docs/screenshots/widget_style_tank.png" alt="Tank Battery Style" width="230"/></td>
  </tr>
  <tr>
    <td align="center" colspan="4"><b>Resizable to Any Size — Same Styles (Capsule shown)</b></td>
  </tr>
  <tr>
    <td align="center"><b>2×2</b></td>
    <td align="center"><b>4×1</b></td>
    <td align="center" colspan="2"><b>4×2</b></td>
  </tr>
  <tr>
    <td align="center"><img src="docs/screenshots/widget_2x2.png" alt="2x2 Widget" width="180"/></td>
    <td align="center"><img src="docs/screenshots/widget_4x1.png" alt="4x1 Widget" width="290"/></td>
    <td align="center" colspan="2"><img src="docs/screenshots/widget_4x2.png" alt="4x2 Widget" width="290"/></td>
  </tr>
</table>

---

## Pre-Login Setup Guide (2nd Account + Password + PIN)

Configuring a dedicated secondary account in the official **BYD App** takes ~2 minutes and keeps your primary owner session uninterrupted:

1. **Authorize a Secondary Email**
   - In the official BYD App on your **primary owner account**, navigate to **My Car → Vehicle Authorization → Add Authorized Account**.
   - Enter a secondary email address and enable **Remote Control** permissions (Door Lock/Unlock, Climate/AC, Flash/Horn). *The email address does not need to be registered with BYD prior to sending the authorization.*
2. **Register the Secondary Account &amp; Set a Login Password**
   - Sign out of the official BYD App and register or sign in using that secondary email in the **same country/region** as your vehicle.
   - Ensure a login password is set under **My → Settings → Account &amp; Security → Password**. *Accounts configured for email OTP sign-in only cannot authenticate without a password.*
3. **Accept Authorization &amp; Configure the 6-Digit Operation PIN**
   - While signed into the secondary account in the official BYD App, accept the vehicle authorization invitation.
   - Navigate to **My → Settings → Account &amp; Security → Operation Password** and set a **6-digit Operation PIN** (distinct from your account login password).
   - Trigger **Lock** or **Climate On** once in the official BYD App to confirm the Operation PIN is active on BYD Cloud.
4. **Verify VIN &amp; Save Credentials in BYD Open Remote**
   - Open **BYD Open Remote → BYD Account &amp; Region**.
   - Select your **Cloud Region** (for example, `Indonesia (ID)`), then enter the secondary account email, login password, and 6-digit Operation PIN.
   - Tap **Fetch VIN** to verify your credentials and populate your vehicle's VIN, then tap **Save**.

> [!TIP]
> **Why use a secondary account?**
> - Prevents session conflicts and automatic logouts on your primary BYD App when widgets sync in the background.
> - Allows you to revoke or pause third-party remote access at any time from your primary owner account.
> - Ensures the 6-digit Operation PIN is initialized on BYD's servers prior to issuing remote commands.

### Adding Home-Screen Widgets

1. After saving your credentials and verifying that telemetry loads on the homepage, return to your Android home screen.
2. Long-press an empty area on the home screen, select **Widgets**, and locate **BYD Open Remote**.
3. Place **`BYD Remote Status`** (`4×3`, `4×2`, `4×1`, or `2×2`) or **`Car Location`** on your home screen. Widget visual styles, sync intervals, biometric protection, and action buttons can be customized under **Preferences**.

### Troubleshooting

| Issue | Cause | Resolution |
| :--- | :--- | :--- |
| **Save** button is disabled | Credentials or region have not been verified via **Fetch VIN** (or were modified after fetching). | Tap **Fetch VIN** and wait for the VIN field to populate, then tap **Save**. |
| `ACCOUNT_UNBOUND` (`code=2003`) | No verified VIN is bound for the active session, or the vehicle sharing invitation has not been accepted. | Confirm the invitation is accepted in the official BYD App, verify the selected **Cloud Region**, then tap **Fetch VIN** followed by **Save**. |
| `PIN_INVALID` on remote commands | Incorrect 6-digit Operation PIN, or the Operation PIN has not been initialized in the official BYD App. | Verify that **Operation Password** is set under **My → Settings → Account &amp; Security** and test **Lock** once in the official BYD App, then update the PIN in **BYD Account → Fetch VIN → Save**. |
| Official BYD App signs out unexpectedly | Signed into BYD Open Remote with the primary owner account instead of a secondary account. | Switch BYD Open Remote to a dedicated secondary account authorized via **Vehicle Authorization**. |

---

## Features

- **Real-Time Telemetry & Vehicle Health**
  - Pull-to-refresh on the dashboard (`SwipeRefreshLayout`) plus on-demand status sync.
  - State of Charge (`%`), estimated range, aggregate charging power (`kW`) & remaining charge time, total odometer, outside temperature, door/window/trunk closure status, and 4-wheel TPMS tire pressure.
  - Switchable display units for distance (`km` / `mi`), temperature (`°C` / `°F`), and pressure (`kPa` / `PSI` / `bar`).
  - *(Note: BYD DiLink Cloud API exposes aggregate charging power in `kW` and remaining charge duration; raw charger voltage `V` and current `A` are not provided by the cloud telemetry endpoint.)*
- **Remote Vehicle Controls & Custom Homepage Layout**
  - Lock / Unlock doors, Flash Lights, Honk Horn, Vent / Close Windows, Battery Preconditioning Heat, and Driver Seat Heat (`Level 0–2`).
  - **Configurable Single-Flight Action Lock** (Preferences, default **ON**): disables other action controls until the active command completes so taps don't queue unintentionally (can be toggled off in Preferences).
  - Dual Climate Modes: **Auto Climate** (`°C` / `°F`) and **Manual AC Mode** (e.g., BYD Atto 1 / Seagull with Temp Level `1–9`, Fan Level `1–7`, and `Body` / `Body+Feet` / `Feet` vent direction).
  - **Editable Homepage Layout & Custom Buttons**: tap **Edit** on the controls card (or in **Preferences**) to show/hide homepage sections and add, reorder, or customize up to 12 one-tap single-action or **Action Combo** buttons directly on the homepage.
- **Biometric / Device PIN Security (App & Widget)**
  - Protect **App only**, **Widget only**, **Both**, or **Off** under **Preferences → Biometric / PIN Security** using Fingerprint, Face Unlock, or Device PIN.
  - **Configurable Re-auth Grace Period (`0–1440` min):** `0` prompts every time; values `> 0` persist across app restarts/swiping from Recents until expired or device reboot.
  - **Widget-only overlay prompt:** Tapping a protected widget button pops the system biometric sheet directly over your home screen without opening the main app.
  - **Advanced option:** Widget sync/refresh does not require biometrics by default, and can be toggled on under **Advanced options**.
- **Home-Screen Widgets (Material You) & Quick Settings Tile**
  - Adaptive `2×2`, `4×1`, `4×2`, and `4×3` vehicle widgets (each with 4 customizable buttons — default `Lock`, `Unlock`, `AC On/Off`, `Sync`) plus a dedicated **Car Location** widget with reverse-geocoded street names that opens the in-app map in one tap.
  - **Live `4×3` Preview in Preferences**: updates live as you change widget style, car model name, units, language, or button assignments (shows synthetic `Sample` telemetry before your first sync); tap any button in the preview or the `1–4` **Widget Buttons** strip to customize it, or tap **Reset** to restore defaults.
  - **Customizable Buttons & Action Combos**: assign any of the 4 widget buttons (with an optional custom short label) to any of 11 single actions (`Lock`, `Unlock`, `AC On/Off`, `Sync`, `Lights`, `Horn`, `Vent Win`, `Close Win`, `Bat Heat`, `Seat Heat`, `Locate`) or your own **Action Combos** (up to 6 ordered actions per combo, e.g., `Unlock → Start AC → Flash Lights`, with per-step `Auto °C` or `Manual` climate presets, `Seat Heat` level, 8 icons, and 4 colors). Combos can be run directly from **Preferences** or any widget slot.
  - **4 Selectable `4×2` / `4×3` Battery Card Styles** in **Preferences**:
    1. **Capsule** — Balanced SoC & Range with a capsule progress bar
    2. **Ring** — Circular ring gauge on left with stacked range metrics
    3. **Bento** — Side-by-side Battery and Range KPI tiles
    4. **Tank** — Full-height tank fill charge card
  - Configurable widget auto-sync interval (minutes or hours).
  - Android Quick Settings tile (**EV Quick Lock**).
- **Multi-Language Support (English & Bahasa Indonesia)**
  - Switch between **System**, **English**, and **Indonesia (Bahasa Indonesia)** inside **Preferences**, applying immediately across the app, home-screen widgets, and Quick Settings tile.
- **Global Regions & Multi-Vehicle Support**
  - Automatic VIN discovery and switching across multiple BYD vehicles on the same account.
  - Supports BYD overseas regions (`eu`, `sg`, `au`, `br`, `jp`, `uz`, `no`, `mx`, `id`, `tr`, `kr`, `in`, `vn`, `sa`, `om`, `kz`) and mainland China (`cn`).
- **On-Device Security**
  - Direct HTTPS + BYD Cloud E2EE communication to regional BYD DiLink Cloud servers — no intermediary backend or analytics SDKs.
  - Password, Operation PIN, session tokens, and cached telemetry remain locally encrypted via Android Keystore-backed `EncryptedSharedPreferences`.

---

## Building & Testing

### APK signing (mandatory)

All distributable APKs are signed with one fixed key. Using a different key makes Android
reject updates with “App not installed”, even at a higher versionCode.

- SHA-256 `D1:67:0D:07:3C:1A:85:42:B7:80:80:2A:DF:CC:41:DE:58:87:5B:C5:98:AD:CC:76:44:D8:CC:8F:15:5C:B8:99`
- Key: `~/.android/byd-open-remote.jks` (fallback `~/.android/debug.keystore`), alias
  `androiddebugkey`, password `android`
- `app/build.gradle` enforces this for every build type/flavor and fails the build if the
  key is missing or wrong. Details and release steps: [`docs/RELEASING.md`](docs/RELEASING.md).

### Requirements
- Android SDK Platform `34` (`compileSdk 34`, `minSdk 26`, `targetSdk 34`)
- Java `17`

### Build Debug APK & Run Unit Tests

The app has two editions (`flavorDimensions 'edition'`):

| Flavor | Application ID | Output APK | Purpose |
| :--- | :--- | :--- | :--- |
| `standard` | `com.bydopenremote.app` | `BYD-Open-Remote.apk` | The real app. Identical to the release build. |
| `demo` | `com.bydopenremote.demo` | `BYD-Open-Remote-Demo.apk` | Screenshot/marketing build. Sample data only. |

On Linux / macOS:
```bash
cd android-companion
./gradlew testStandardDebugUnitTest assembleStandardDebug
./gradlew assembleDemoDebug          # screenshot build
```

On Windows PowerShell:
```powershell
cd android-companion
.\gradlew.bat testStandardDebugUnitTest assembleStandardDebug
.\gradlew.bat assembleDemoDebug
```

Assembled APKs are written to `android-companion/app/build/outputs/apk/<flavor>/debug/`.

### Screenshot (Demo) Build

The demo APK is a **separate app**, so it installs alongside the real one without conflict:

- Own application ID `com.bydopenremote.demo`, own launcher label **BYD Open Remote (Demo)**, own Splash badge *DEMO BUILD · SAMPLE DATA*.
- Own provider authority (`com.bydopenremote.demo.vehicle`), own permission, own refresh action, and widget/QS labels suffixed **(Demo)**. Nothing is shared with `com.bydopenremote.app`.
- Opens straight into a two-car garage:
  - **BYD Atto 1** — 78 %, charging at 7.2 kW, 12,450 km, Jakarta location.
  - **BYD SEAL** — 64 %, not charging, 8,310 km, own GPS fix.
- Switching cars: tap the car name in the header (`▾`) to open the **Your garage** sheet. Each row
  shows model, masked VIN, charge, range and charging state; the active car carries an `ACTIVE`
  badge. Picking a row switches and refreshes telemetry immediately.
- The **Account** page has a matching **Garage** card that reports what was fetched
  (`2 vehicles · Fetched 09:02 · ATTO 1 active`), with `Refresh vehicles`.
- Rename any car with the pencil on its garage row. Names are stored per VIN, so renaming the
  Seal never renames the Atto; the header and widgets follow the active car. `Reset` returns the
  car to its detected model.
- There is no login screen and no cloud traffic; every control is simulated and restamps the
  "last updated" clock.
- Long press the **Add Demo Widgets** Quick Settings tile to pin both the status and location widgets in one tap.
- Optional intents for scripted captures:

```bash
# Single-car layout (no header switcher, no garage sheet)
adb shell am start -n com.bydopenremote.demo/com.bydwatch.companion.ui.SplashActivity \
  --ez demo_mode true --es demo_scenario single
# Specific page / popup
adb shell am start -n com.bydopenremote.demo/com.bydwatch.companion.ui.SplashActivity \
  --ez demo_mode true --es demo_page preferences --ez demo_climate_dialog true
```

Accepted extras: `demo_mode` (bool), `demo_page` (`controls` | `account` | `preferences` | `watch`),
`demo_scenario` (`single`; `multi` is the default), `demo_climate_dialog`, `demo_setup_guide`, `demo_lang` (`en` | `in`), `demo_widget_style` (0–3).

The demo code is gated on `BuildConfig.DEMO_BUILD`, a compile-time constant, so the standard release strips every demo branch.

---

## Repository Structure

```text
.
├── android-companion/   # Android app (com.bydopenremote.app), Material You widgets, BYD cloud client & Robolectric tests
├── docs/screenshots/    # Emulator screenshots used in documentation
├── watch-gt4/           # Legacy HarmonyOS / Huawei Watch GT 4 app (currently not working)
└── watch-gt4-store/     # Legacy Huawei AppGallery watch package variant
```

---

## Privacy & Security Architecture

- Connects directly from your device to regional BYD DiLink Cloud endpoints (`https`); there is no middleman server or analytics SDK.
- Passwords, 6-digit Operation PINs, session keys, and widget cache live inside Keystore-backed `EncryptedSharedPreferences`.
- Saved credentials and Operation PINs are masked in the UI and never re-populated in plain text fields.

---

## Android Auto

Android Auto only lists media apps it believes were installed through Play. A sideloaded build
(`adb install`, a file manager, or a third-party installer) reports no Play installer, and the host
may hide the climate panel because of it — the app shows a notice on the main screen and under
**Advanced settings → Android Auto** whenever it detects a non-Play install.

- **Why it happens:** the host asks the package manager for the installer. If it is not
  `com.android.vending`, Android Auto treats the app as not coming from Play and may keep it out of
  the media source list.
- **Install with KingInstaller:** KingInstaller attributes the install to Play, so the host sees a
  Play installer package.
- **Verify the APK:** compare the downloaded APK's SHA-256 with the checksum in the release notes
  before installing.
- **Caveat:** KingInstaller needs install privileges, which makes it a third-party tool you must
  trust. Only use a copy you obtained from a source you trust.
- **No workaround needed with Play:** distributing through Play internal testing (or any Play track)
  removes the problem entirely, because the installer is Play itself.

---

## Support

**BYD Open Remote** is free and open-source. If this app makes your daily drive easier, you can support ongoing development:

[![Sponsor on Ko-fi](https://img.shields.io/badge/Ko--fi-Support_Project-00658E?style=for-the-badge&logo=kofi&logoColor=white)](https://ko-fi.com/kenny40049)

### QRIS

<img src="docs/qris_support.jpg" alt="QRIS" width="240"/>

---

## Acknowledgments

- Created by **Kenny Ricardo**
- BYD overseas region mapping & cloud protocol research informed by [`hass-byd-vehicle`](https://github.com/tomer-w/hass-byd-vehicle) (MIT).

---

## Trademarks & License

**BYD**, **DiLink** and BYD vehicle model names are trademarks of BYD Company Limited. This is an independent, unofficial community project. It is not affiliated with, endorsed by, sponsored by, or connected to BYD Company Limited, and no BYD logo or wordmark artwork is included in this repository. Those names appear here only to describe what this software is compatible with.

Licensed under the **Apache License 2.0** — see [LICENSE](LICENSE). Third-party attributions are listed in [NOTICE](NOTICE).
