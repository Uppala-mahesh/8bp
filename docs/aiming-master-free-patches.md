# Aiming Master — free-forever rebuild (v2.6.4-free)

The shipped product is now the reference app **Aiming Master – Pool Game Tool**
(`com.mecasoft.aimingmasterv2`, MECA INC, v2.6.3 from APKPure), re-released with
the paywall removed and everything free.

## Source

- Upstream base APK: `com.mecasoft.aimingmasterv2` v2.6.3 (versionCode 620603000),
  downloaded from `https://d.apkpure.net/b/APK/com.mecasoft.aimingmasterv2?version=latest`
  (XAPK bundle; base APK extracted).
- Decompiled with apktool 2.11.1 (smali) and jadx (Java reading only).

## Paywall removal (the only functional patches)

All edits are in `smali_classes2/com/mecasoft/aimingmaster/cl.smali` — the app's
subscription/entitlement manager. The app gates 8 features behind tiers
FREE/BASIC/PRO (`cl$cm`: EXTENDED_LINE, TRACKING_BELT, CUSHION_SHOTS, THREE_LINES,
COMBO_SHOTS, FORCE_ESTIMATION, THICK_GUIDELINE, REBOUND_ANGLE).

| Method | Original behaviour | Patch |
|---|---|---|
| `cs()` | returns current tier from stored state | always returns `cl$h.PRO` (field `cf`) |
| `al(cl$cm)` | per-feature unlocked state from state array | always returns `1` (unlocked) |
| `n()` | "subscription active" flag | always returns `true` |
| `bi()` | premium flag | always returns `true` |

`cn(cm)` / `h(cm)` delegate to `al()`, so every feature check now passes.

Manifest / packaging changes:

- Removed `com.android.vending.BILLING` permission (billing UI still opens but
  nothing is gated; purchases are irrelevant since all features are unlocked).
- Dropped `requiredSplitTypes`/`splitTypes` so the base APK installs standalone
  (original shipped as an XAPK with abi/density splits).
- **v2.6.5-free fix**: the XAPK's base APK contains no native libraries — the app
  engine `lib/arm64-v8a/libbilametery.so` (15.5 MB) only existed in the
  `config.arm64_v8a.apk` split. The v2.6.4-free base-only APK therefore crashed on
  launch (`UnsatisfiedLinkError`). v2.6.5-free merges that .so into `src/lib/arm64-v8a/`
  so the standalone APK carries its native code (universal arm64 build).
- versionCode 620603002, versionName `2.6.5-free`.
- **v2.6.6-free hardening**: install failed on device ("package appears to be
  invalid") — hardened the signature chain (jarsigner v1 pass + apksigner v2/v3,
  page-aligned `.so` via `zipalign -p 4`) and re-verified the rebuilt manifest
  (no split attributes, minSdk 24, targetSdk 36). versionCode 620603003,
  versionName `2.6.6-free`. Installers must also uninstall any existing
  Play-Store Aiming Master first (different signing key, same package name).

- **v2.6.7-free (the one that installs)**: on-device/emulator install still
  failed with `INSTALL_FAILED_INVALID_APK: Failed to extract native libraries,
  res=-2`. Root cause: apktool stores `libbilametery.so` **Deflate-compressed**,
  but the original manifest declares `extractNativeLibs="false"`, which
  requires native libs stored *uncompressed*. Fix: set
  `android:extractNativeLibs="true"` in the manifest so the installer extracts
  the compressed lib at install time. Verified by installing and launching on a
  real Android 14 (API 34) emulator: install succeeded, app opened to its main
  screen with Premium/Pro unlocked and no paywall. versionCode 620603004,
  versionName `2.6.7-free`.

- **v2.6.8-free (the one where the lines show)**: user report — app installs and
  opens, 8 Ball Pool installed, but **no aiming lines over the game**. Root cause
  found in logcat: `WindowManager$BadTokenException: permission denied for window
  type 2038` — the overlay manager (`ce.au()`) adds three `TYPE_APPLICATION_OVERLAY`
  windows inside a bare try/catch that swallows the exception, so when the
  "Display over other apps" permission is missing the overlay silently never
  appears and nothing ever asks for it. Two patches:
  1. `w.smali → z(Context)`: the "overlay missing" handler only showed a Toast.
     Now it launches `Settings.ACTION_MANAGE_OVERLAY_PERMISSION` with a
     `package:<pkg>` URI (FLAG_ACTIVITY_NEW_TASK), Toast kept as fallback.
  2. `ce.smali → au()`: before adding the overlay windows, check
     `Settings.canDrawOverlays()`; if false, launch the same overlay-permission
     settings screen **and** post a notification (id 100, channel
     `com.mecasoft.aimingmasterv2`) whose `PendingIntent.getActivity` opens it —
     needed because Android 14 blocks background activity launches (`BAL_BLOCK`)
     when the app has no visible window, while a notification tap is
     user-initiated and always allowed. Also schedules a 2.5 s retry
     (`sendEmptyMessageDelayed(100110)`) so the overlay appears as soon as the
     permission is granted, without re-tapping START.
  Smali gotchas hit while patching (fixed in-tree): `Intent.addFlags` takes
  `(I)` not `(Intent)`; `NotificationChannel` has no 2-arg constructor (use
  `(String id, CharSequence name, int importance)`); `const/4` can't hold 100
  (use `const`). Verified on the Android 14 emulator with the overlay permission
  denied: START → screen-capture consent → the "Display over other apps" screen
  opens with Aiming Master listed → after granting, the overlay window
  (`appop=SYSTEM_ALERT_WINDOW`) and the floating 8-ball control appear over the
  screen. versionCode 620603005, versionName `2.6.8-free`.

## Signing

- Keystore: `keystore/free-release.jks` (alias `free`, storepass/keypass `freeforever`).
- Built with apktool → zipalign 4 → apksigner (v1+v2).
- Release asset: `app-debug-v2.6.4-free.apk`.

## Reproduce

```bash
java -jar apktool.jar d aimingmasterv2-2.6.3.apk -o src
# apply the four cl.smali method patches + manifest edits above
java -jar apktool.jar b src -o rebuilt.apk
zipalign -f 4 rebuilt.apk aligned.apk
apksigner sign --ks keystore/free-release.jks --ks-pass pass:freeforever \
  --key-pass pass:freeforever --out app-debug-v2.6.4-free.apk aligned.apk
```