# Google Maps Automotive on the DiLink 3 head unit (MicroG-RE + fangkampanat bundle)

Target: **BYD DiLink 3 head unit, Android 10 (API 29), arm64-v8a, 4 KiB memory pages**, with
**MicroG-RE** installed. Install-alongside: the patched app does not replace the factory
Google Maps.

Patch bundle: [`fangkampanat/google-maps-automotive-patches`](https://github.com/fangkampanat/google-maps-automotive-patches)
(v0.2.0), which is built specifically for this unit and MicroG-RE.

Related in this repo:
`docs/superpowers/specs/2026-11-17-byd-range-in-maps-eta-design.md` (why a re-signed app can
never use native Google sign-in), `android-companion/README.md` → *Android Auto Battery &
Arrival SoC* (phone-side equivalent, different bundle).

---

## 1. What actually gets installed

| | Value | Source |
|---|---|---|
| Input APK | Google Maps (Android Automotive) **26.10.120003.E**, versionCode **1068833413**, single `.apk` | bundle `patches-bundle.json` / README |
| Input manifest package | `com.google.android.apps.maps` — **not** `.maps.automotive` | `ORIGINAL_PACKAGE_NAME` |
| Input minSdk | **30** (rejected otherwise) | `INPUT_MIN_SDK` |
| Input signature | Google AAOS cert, SHA-256 `1975b2f1…c82afa00`, or the Android 13+ AAOS cert `d22cc500…50cb7678` | `AAOS_CERT_SHA256*` |
| Output package | **`app.morphe.android.apps.maps.automotive`** | `PATCHED_PACKAGE_NAME` |
| Output minSdk | **29** — this is what makes an Automotive build run on Android 10 | `OUTPUT_MIN_SDK` |
| Output label | `Maps` (renamable via the *App name* option) | `AutomotiveMicroGPatch` |
| microG peer | **MicroG-RE 7.3.0**, GMS package `app.revanced.android.gms` | `GMS_CORE_PACKAGE_NAME` |
| Patcher | Morphe Desktop **2.2.0+**, Java **21** | README |

The Automotive APK is unusual: it keeps the phone package name `com.google.android.apps.maps`
and is distinguished only by `android.hardware.type.automotive`, minSdk 30, and Google's AAOS
signing key. That is exactly what the patcher checks.

## 2. Why the patcher says "wrong APK"

`AutomotiveMicroGPatch.kt` refuses an APK before patching anything unless **all** of these hold:

1. `apkFileType = APK_REQUIRED` — an `.apkm` / `.apks` bundle is rejected outright.
2. `packageName = com.google.android.apps.maps` and one of the two AAOS certificates — the
   phone Maps build is **not** accepted, even though its package name matches.
3. `minSdkVersion` **exactly 30** — `PatchException("Expected the AAOS Maps build with minSdk 30, found '…'")`.
4. application class `com.google.android.apps.gmm.car.embedded.app.EmbeddedGoogleMapsApplication`.
5. exactly one `android.hardware.type.automotive` `uses-feature` declaration.

So the two failures seen so far map to:

| What was tried | Result | Cause |
|---|---|---|
| Phone Maps (e.g. `GoogleMaps_26.44.06.apk`) | refused | phone cert, minSdk 29, no automotive feature |
| Automotive Maps from APKMirror as a bundle | "wrong APK" | `.apkm` (split) instead of a single `.apk`, or the wrong automotive version family |

Confirm in one command before patching:

```bash
AAPT2="C:/Users/kenny/AppData/Local/Android/Sdk/build-tools/36.0.0/aapt2.exe"
"$AAPT2" dump badging "GoogleMaps_26.10.120003.E.apk" | head -4
"$AAPT2" dump xmltree --file AndroidManifest.xml "GoogleMaps_26.10.120003.E.apk" | grep -c "android.hardware.type.automotive"
# signing cert must be the AAOS key
apksigner verify --print-certs "GoogleMaps_26.10.120003.E.apk" | grep SHA-256
```

Expected: `versionCode='1068833413'`, `minSdkVersion:'30'`, exactly `1` automotive feature,
and a SHA-256 equal to one of the two AAOS values in §1. If `unzip -l` shows `split_config.*.apk`
inside, it is a bundle — merge it first, the patcher will not touch it.

## 3. MicroG-RE must be 7.3.0

The bundle routes GMS calls to `app.revanced.android.gms` and is tested against
`microg-7.3.0-icon-arm64-v8a.apk` from the [MicroG-RE 7.3.0 release](https://github.com/MorpheApp/MicroG-RE/releases/tag/7.3.0).
A 7.2.x install can look fine in MicroG's self-check and still break Maps sign-in, because the
patched app speaks to the package the patch was written for.

- If another microG is installed, uninstall it first.
- BYD **Settings → Disable Autostart**: turn **MicroG RE** *off*, so BYD stops killing it.
- Sign in to Google in MicroG-RE, and leave **Device registration** and **Cloud messaging** on
  (needed for *Send to car*).
- Self-check will report "signature spoofing not supported" on this unit — expected, and the
  reason this bundle carries its own microG support patch.

## 4. Patch

### Option A — Morphe Desktop (recommended, GUI)

1. **Settings → Advanced → Expert mode** on.
2. Add the remote source and switch off other Maps sources:
   `https://github.com/fangkampanat/google-maps-automotive-patches`
3. Drop the single `GoogleMaps_26.10.120003.E.apk` on **Drop APK here** → **Continue**.
4. Optional: *Configure options → App name* to change the launcher label.
5. **Patch**. Leave *Continue on error* off; never patch in a synced folder.

### Option B — CLI on this machine

Morphe 2.2.0 and a JRE 21 already live in `C:\Users\kenny\.config\opencode\tools\morphe`, and
the bundle is at `E:\Kenny\maps-analysis\patches-0.2.0-automotive.mpp`:

```bash
cd "E:/Kenny/maps-analysis"
MORPHE="C:/Users/kenny/.config/opencode/tools/morphe"
"$MORPHE/jdk-21.0.13+9-jre/bin/java.exe" -jar "$MORPHE/morphe-desktop-2.2.0-all.jar" patch \
  -p patches-0.2.0-automotive.mpp \
  -e "Google Maps Automotive for MicroG-RE" \
  -o maps-automotive-microg.apk \
  GoogleMaps_26.10.120003.E.apk
```

Then verify the output before it goes anywhere near the car:

```bash
"$AAPT2" dump badging maps-automotive-microg.apk | head -2
# expect: package: name='app.morphe.android.apps.maps.automotive' … minSdkVersion:'29'
apksigner verify --print-certs maps-automotive-microg.apk | head -5   # not Google's cert
```

## 5. Install and first run

```bash
adb install -r -i com.android.vending maps-automotive-microg.apk
# or copy to a FAT32 USB stick and use the unit's file manager
```

1. Install, then open **Maps** and grant every permission Android asks for — location *Allow all
   the time* included.
2. When Maps shows **"MicroG-RE needs a setting"**, tap **Do it now**, choose *Always allow* on
   Android's prompt, then **Allow**. Without this, MicroG-RE stops delivering location to Maps on
   DiLink 3 and the map goes grey after a while.
3. Add **Display over other apps** permission if you want the floating turn window (it shows only
   in D, and never over the rear camera).
4. BYD **Settings → Disable Autostart**: turn **Maps** *off*. BYD re-enables it after every
   install or update, so check again after each update.

| Install error | Cause | Fix |
|---|---|---|
| `INSTALL_FAILED_UPDATE_INCOMPATIBLE` | package already installed with another cert | uninstall `app.morphe.android.apps.maps.automotive`, reinstall |
| `INSTALL_FAILED_OLDER_SDK` | output minSdk was not lowered to 29 | re-patch with this bundle; do not hand-edit the manifest |
| `INSTALL_FAILED_INSUFFICIENT_STORAGE` | tight userdata | clear a large app's cache |
| "App not installed" with no code | file manager policy | retry with `adb install -i com.android.vending -r` |

## 6. Voice guidance (TTS)

Maps falls back to the head unit's own TTS voice when Google's online voice has nothing ready,
which is what makes street names audible on DiLink 3. For the Google voices themselves install
[`fangkampanat/google-tts-microg`](https://github.com/fangkampanat/google-tts-microg) and download
your language pack; then check *Settings → Language & input → Text-to-speech output* points at it.
Maps' own *Navigation settings → Voice level* is separate — check that before blaming TTS.

## 7. What this build gives you, and what it does not

Works on DiLink 3 (tested on a Dolphin, Android 10):
sign-in and search through MicroG-RE, navigation, display size / language / driver-side / day-night
colour settings, 3D buildings, Home & Work under the search box, floating turn window, cluster map
colours where the cluster shows Maps, BYD battery in EV routing (battery on arrival, chargers),
BYD navigation volume, 500 ms GPS interval, BYD trip-log seeding, *Send to car* from phone Maps,
in-app problem report, update check and safe mode.

Not this build:
- DiLink 5 / Android 11+ and PHEVs are untested.
- The BYD home-screen map card stays with the factory Maps.
- Untested with a microG other than 7.3.0, or a Maps version other than 26.10.120003.E (the bundle
  says "any version" but only that one is tested).

## 8. When it misbehaves

1. Open the red **Report Maps** icon and hit **Send** — before restarting the head unit if the app
   is stuck on a grey screen.
2. Crash file, if no report can be sent: `/sdcard/Documents/Morphe/`.
3. Safe mode kicks in after two crashes in 10 minutes; re-enable features one at a time in *Report
   Maps* to find the offender.
4. Rollback: `adb uninstall app.morphe.android.apps.maps.automotive`, then re-grant location to the
   factory Maps if you changed it. Nothing here modifies `/system`.

## 9. The phone-side alternative (different bundle)

If you ever want the *phone* Maps build patched instead (Android Auto projection, BYD SoC pill in
the ETA line), that is a separate bundle — `nl-morphe-patches` in `E:\Kenny\maps-analysis`,
pinned to phone Maps `26.44.06.1006895251` / versionCode `1068856906`, output package
`org.ungoogled.android.apps.maps.microg`. It rejects automotive APKs and vice versa: the two
bundles verify different certificates and different minSdk values by design.
