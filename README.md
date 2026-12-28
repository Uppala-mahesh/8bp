# 8BP Aim Assistant

A standalone Android overlay app that watches **8 Ball Pool** (Miniclip, stock Play Store
game), detects the table and balls from screen pixels, runs its own billiards physics
simulation, and draws the predicted shot on top of the game.

- **Screen vision only** — no root, no game memory, no offsets, no modified APK.
- **Pure Kotlin** — no OpenCV, no NDK, no native code. Detection, homography and physics are
  plain functions over arrays and are verified by JVM unit tests.
- **Dependencies** — `androidx.appcompat` and `junit` only.
- **One colour overlay** — every overlay pixel is exactly `0xFFFF00FF` (magenta), drawn with
  anti-aliasing off. The detector masks near-magenta pixels out of the captured frame before
  looking for balls.

## Install

1. Download `app-debug.apk` from the latest GitHub Release (or the workflow artifact).
2. On the phone allow installing from unknown sources for the browser/file manager.
3. Install and open **8BP Aim Assistant**.
4. Grant **Display over other apps** (overlay) permission when prompted. On Android 13+
   allow notifications so the capture service can show its foreground notification.
   Screen capture consent is requested each time you press **Start**.

The APK is a debug build (debug-signed); there is no release signing configuration.

## Use

1. In **8BP Aim Assistant** press **Start**. The app requests overlay permission, the
   Android 13+ notification permission and the `MediaProjection` consent, then auto-launches
   **8 Ball Pool** and starts the capture service.
2. Go to a table (landscape). Everything is fully automatic — no user input: the detector
   finds the felt rectangle (HSV green/blue mask + extreme points), the six pockets, every
   ball, the cue ball, the aim line/stick and the power bar on its own.
3. While the balls are still the overlay draws: table outline, pocket rings, ball rings
   (thick cue-ball ring), ghost ball, solid cue path, dashed object-ball paths, cushion
   bounce dots, rest markers, tick marks every half table-length with a total distance
   label, and a ten-tick power-sweep fan with the potting power highlighted. A status line
   shows `power=… dist=…L pot=…`.
4. The floating **8BP** icon opens the menu panel: layer toggles (table, ball rings, ghost,
   cue path, object paths, bounce markers, rest markers, chain numbers, power sweep) and
   the power / top-spin / side-spin controls.
5. **Demo table** (main screen) runs a fixed synthetic scene through the exact same
   detector → predictor → overlay pipeline, so the whole assistant can be verified without
   launching 8 Ball Pool. **Save frame** dumps the newest captured frame to
   `filesDir/capture.png`; **Settings** opens the same controls from the app.

If the game goes back to portrait or the display rotates for any reason, capture resizes
automatically and the virtual display is rebuilt at the new bounds.

## Permissions

| Permission | Why |
| --- | --- |
| `SYSTEM_ALERT_WINDOW` (Display over other apps) | Draw the touch-through prediction overlay over the game. |
| `FOREGROUND_SERVICE`, `FOREGROUND_SERVICE_MEDIA_PROJECTION` | Keep screen capture alive while the game is in front. |
| `POST_NOTIFICATIONS` | Show the required foreground-service notification on Android 13+. |

Screen capture uses the standard `MediaProjection` consent dialog; the user can stop the
service at any time with **Stop** in the app or by revoking capture.

## Build and test

Requirements: JDK 17, Android SDK platform 35 + build-tools 35.0.0, Gradle wrapper 8.11.1.

```bash
export JAVA_HOME=/path/to/jdk-17
export ANDROID_HOME=/path/to/android-sdk      # or put sdk.dir= in local.properties
./gradlew :app:assembleDebug :app:testDebugUnitTest --no-daemon
```

CI (`.github/workflows/build.yml`) builds the debug APK and runs all JVM tests on every
push/PR; pushes of `v*` tags create a GitHub Release with `app-debug.apk` attached.

### JVM tests

- `TableGeometryTest` — four corners map to `(0,0) (2000,0) (2000,1000) (0,1000)` within
  0.5 units, points round-trip through the inverse homography, the six pockets sit at the
  fixed table positions and the corner order runs clockwise from top-left.
- `DetectorTest` — synthetic 960x540 RGBA table with felt, cushion frame, six pockets,
  16 balls and magenta overlay rings: auto-detects the quad without calibration, finds 16
  balls within 50 table units and picks the white cue ball; plus size-window filtering
  (0.3x/1x/3x radius), per-colour hue labels, cue pick among coloured balls, aim-line
  angle estimation and the demo scene through the same pipeline.
- `PhysicsTest` — straight-shot stopping distance, 45° cut leaving at ~90°, 3-ball chain,
  bank shot off a cushion, pocket capture without potting other balls, no overlaps or
  out-of-bounds balls, event/sim-time caps, spin perturbation, a corner pot, max-power
  no-tunnelling in seven directions and pocket-mouth rail crossings.
- `PredictorTest` — ghost ball, cue/object paths, rest markers, power sweep ticks, bounce
  contacts and the potting-power highlight in the sweep.

## Architecture

| Path | Purpose |
| --- | --- |
| `app/src/main/java/com/uppala/eightbp/geometry/TableGeometry.kt` | Pure Kotlin homography (8x8 Gaussian elimination + inverse), table constants and pockets. |
| `.../detection/Detector.kt` | Pure Kotlin screen-vision detector over ARGB `IntArray`. |
| `.../detection/DemoScene.kt` | Pure-Kotlin fixed demo scene (felt quad, pockets, balls, aim line, power bar) for the Demo table fallback. |
| `.../physics/Physics.kt` | Event-driven billiard simulator with sliding/rolling friction, collisions, cushions, pocket mouths, pockets and optional spin. |
| `.../prediction/Predictor.kt` | Builds prediction snapshots from detected balls, aim and power; power sweep. |
| `.../overlay/OverlayView.kt` | Single-colour magenta overlay drawing and 20 Hz invalidation. |
| `.../capture/CaptureService.kt` | Foreground MediaProjection service, ImageReader, rotation resize, detection at <= 10 Hz, demo mode, debug files. |
| `.../MainActivity.kt`, `SettingsActivity.kt`, `MenuOverlay.kt` | Start/Demo/Stop/Save-frame screen, settings, floating-icon menu panel. |
| `.../AppSettings.kt`, `AppPrefs.kt` | SharedPreferences helpers for layers/shot settings. |

## Assumptions and design choices

- **Table space** is `2000 x 1000` units, ball radius `22.5`, pocket radius `42`, with
  pockets at the four corners and `(1000, 0)` / `(1000, 1000)`. The playable rectangle is
  the inner cushion-nose rectangle, recovered automatically each frame.
- **Detector**: downsampled to 480 px width; HSV felt mask (green + blue hues) OR an
  adaptive RGB match against the median colour of the central patch, so any table theme
  (orange, gold, purple) counts as felt; largest region and its four extreme points give the
  homography to table space; balls are non-felt blobs inside the quad with circularity
  >= 0.72 (erosion-based acceptance so thin cue/aim structures don't wreck it) and radius
  within `[0.5x, 2.0x]` of the expected disk radius; pocket-adjacent blobs are rejected;
  ball colours come from median hue (stripes get +8). The cue ball is the lowest
  mean-saturation blob, with a saturation tolerance before brightness tie-breaking so a
  dark 8-ball cannot beat the white cue ball. Aim is the longest thin bright straight
  run touching the cue ball; the power bar is scanned at BOTH table edges AND the
  screen-edge vertical strength slider 8 Ball Pool draws outside the table (filled
  fraction = dragged strength). Detection is
  gated on the balls being still (0.5 s) and the last quad is held for 3 s through menus.
- **Aim detection**: rays from the cue ball in table space are scored for white/grey
  non-felt pixels (the game's aim guideline). The best angle is smoothed with a 5-frame
  circular mean; if no line is visible the last known line is held, and before any line is
  seen the fallback points from the cue ball toward table centre. This is a screen-vision
  heuristic and is the most likely part to need tuning on a real phone. `Log.i("8BP",
  "aim=angleDeg")` is emitted once per second.
- **Physics**: default `maxSpeed = 9000` units/s, `slideDecel = 6000`, `rollDecel = 4200`,
  `ballRestitution = 0.95`, `ballFriction = 0.06`, `cushionRestitution = 0.80`,
  `cushionFriction = 0.12`, `pocketMouthR = 60`, `stopSpeed = 8`. A struck ball slides at
  `slideDecel` until it acquires natural roll at `5/7` of its sliding speed (the classic
  slip model), then rolls at `rollDecel`. Ball-ball contact times solve the quartic from
  equal-acceleration relative motion via recursive derivative root isolation;
  cushion/pocket contacts solve the along-line distance equation analytically. Equal-mass
  normal impulse plus Coulomb-clamped tangential friction for throw; cushions reflect
  normal with restitution and scale tangent by `1 - cushionFriction`, with a tangential
  spin kick that decays over time; pockets are checked before cushions and rail crossings
  within `pocketMouthR` of a pocket are swallowed by the mouth (no invisible wall across
  the jaws). Loop caps: 20 s simulated time, 200 contact events. Optional spin: at the
  cue ball's first ball contact, `topSpin` adds/subtracts velocity along the shot
  direction and `sideSpin` adds a lateral deflection (scaled by `spinStrength` and
  `spinDecay`), giving follow/draw and side throw; zero spin leaves default physics
  untouched.
- **Power sweep**: 10 simulations at power 0.1..1.0; each tick direction is the first object
  ball's departure direction (falling back to aim direction if no ball is contacted). Ticks
  are drawn from the current ghost point with length `120 + 600 * power` table units; the
  tick nearest the current power is thicker. Sweep results are cached until a ball moves
  more than 2.5 table units or aim changes by more than 1°, keeping the 10 Hz capture thread
  responsive.
- **Overlay mapping**: full-frame fractions map straight to view pixels, since capture is
  full-screen mirroring at the display size. All overlay paint uses `0xFFFF00FF`,
  `isAntiAlias = false`, and no other colour; labels sit beside filled rest markers because
  the overlay is single-colour.
- **Debug files**: `filesDir/detect_debug.png` (annotated detection with green kept /
  red rejected rings, written by **Save frame** and every 30 processed frames) and
  `filesDir/debug_frame.png` (fallback raw debug frame when no detection exists yet).

## Milestones

- `v0.1.0` M0 — Gradle skeleton, launcher Activity, CI workflow.
- `v0.2.0` M1 — MediaProjection foreground service, overlay dot and frame counter.
- `v0.3.0` M2 — rotation-safe capture, calibration, detector + golden test, debug rings.
- `v0.4.0` M3 — event-driven physics + JVM tests.
- `v0.5.0` M4 — aim estimation, ghost ball, cue/object paths, rest markers.
- `v0.6.0` M5 — power sweep, bounce markers, chain numbering, spin.
- `v1.0.0` M6 — settings toggles, recalibrate, save debug frame, README, release.
- `v1.1.0` STEP 1 — one-tap Start (permissions → auto-launch → capture), frame counter.
- `v1.2.0` STEP 2/3 — fully automatic detection (quad, pockets, balls, cue, colours, aim,
  power) + magenta prediction rendering + floating menu panel.
- `v1.3.0` STEP 3 — physics polish: documented Params, cushion side spin, per-ball spin.
- `v1.4.0` STEP 4 — expanded JUnit suite (25 tests), Demo table fallback scene,
  research-backed pocket mouths and cushion restitution.
- `v1.5.0` — Aiming Master-style rebrand: dark free-forever UI with big START pill and
  feature card, adaptive felt mask for ANY table colour (orange/gold included),
  screen-edge power-slider reading (the strength the player drags), power read even
  before balls are detected.

**Device check pending**: this repository was built and unit-tested in a Codespace without
an Android device or emulator. On-device items still needing a real-phone pass are the
MediaProjection + rotation flow, overlay permission/positioning across devices, real-game
aim-line detection tuning, felt-colour thresholds under different tables/lighting, and the
exact feel of the physics constants.
