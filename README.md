# Aiming Master — Free Forever

A repackaged, **paywall-free** build of the Android pool/billiards aiming assistant
**Aiming Master** (`com.mecasoft.aimingmasterv2`). All premium tiers and features are
unlocked, the billing permission is removed, and there are no subscriptions, trials, or
time limits — everything is free forever.

The app draws aiming guideline lines, rebound angles, cushion/combo shot paths and power
estimates as a **transparent overlay on top of your pool game** (it is built around
*8 Ball Pool* by Miniclip). It captures the game screen, analyzes the table with its native
engine (`libbilametery.so`), and renders the predictions over the game.

## Install

1. Download `app-debug-v2.6.8-free.apk` from the latest GitHub Release
   (or the repo root). The file must be **~41 MB**.
2. **Uninstall any existing Aiming Master first** — the Play Store copy is signed with a
   different key, so Android will refuse to "update" it with this build.
3. Install the APK (allow *install from unknown sources* for your browser/file manager).
4. Open **Aiming Master**.

## Make the aiming lines appear

The lines are drawn **over your pool game**, not inside the app, so the app needs these
permissions and steps:

1. Tap **START** → **Continue & Launch Game** (the "Allow Screen Access" dialog).
2. Allow **"Share your screen"** → **Start now** (screen capture / MediaProjection).
3. Allow **notifications** when asked (foreground capture service).
4. Enable **Display over other apps** for Aiming Master
   (`Settings → Apps → Aiming Master → Display over other apps`). *This is the most common
   reason the lines don't show — especially on Xiaomi/Samsung/Realme ROMs.* The free build
   now opens this screen for you automatically (and posts a notification you can tap) when
   the permission is missing.
5. Open your pool game (8 Ball Pool or any pool/billiards game). The aiming lines render on
   top of the table while you play.

A small floating **8-ball** control appears once the overlay is active — if you see it, the
overlay layer is working and the lines should follow.

## What was changed (vs. the original app)

- **Entitlement manager patched** so every tier/feature check passes (all tiers → PRO);
  all 8 premium features unlocked: extended line, tracking belt, cushion shots, three
  lines, combo shots, force estimation, thick guideline, rebound angle.
- **`com.android.vending.BILLING` permission removed** — no in-app purchases.
- **Split APKs merged** into a single standalone base APK (dropped `requiredSplitTypes` /
  `splitTypes`), bundling the native engine `libbilametery.so` (arm64-v8a) so it installs
  and runs on its own.
- **`extractNativeLibs="true"`** so the compressed native library extracts correctly at
  install time (fixes `INSTALL_FAILED_INVALID_APK: Failed to extract native libraries`).
- Fresh signing identity (`keystore/free-release.jks`).

Full patch record and repro steps: [`docs/aiming-master-free-patches.md`](docs/aiming-master-free-patches.md).

## Signing

- Keystore: `keystore/free-release.jks` (alias `free`, storepass/keypass `freeforever`).
- Built with apktool → zipalign (page-aligned `.so`) → apksigner (v1+v2+v3).

## Repo layout

| Path | Purpose |
| --- | --- |
| `app-debug-v2.6.8-free.apk` | The repackaged, free Aiming Master APK (~41 MB, arm64-v8a). |
| `docs/aiming-master-free-patches.md` | Patch record + rebuild/repro steps. |
| `keystore/free-release.jks` | Signing keystore for the free builds. |
| `output(IWANTLIKETHESE)/` | Reference material: screenshots, demo videos, source APK. |
| `.github/workflows/build.yml` | Release workflow for `v*` tags. |

## Versioning

Releases are tagged `vX.Y.Z-free` (e.g. `v2.6.8-free`). The CI workflow skips the Gradle
build for `-free` tags and attaches the APK from the repo to the GitHub Release.