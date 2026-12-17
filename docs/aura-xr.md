# XREAL Aura (Android XR) build

The Aura build is the Quest mixed-reality build (docs/quest-xr.md) packaged
for Google's Android XR runtime. It uses the same native library, the same
renderer and the same game. The differences are:

- **Packaging:** a different Android manifest overlay.
- **Runtime capabilities:** the XR layer adapts to what the runtime offers, not
  to the device's name.
- **Launcher and game UI:** they hide or reword the Quest-only features.

The research and audits behind this port (the platform, aurora's XR layer,
and the Android app, build script and CI) are working notes kept outside
the repository.

## The device

**XREAL Aura** is optical see-through glasses tethered to a compute puck
running Android XR.

- **Display:** additive, so black is transparent. The room is always visible
  and there's no camera passthrough.
- **Input:** hand tracking, the puck's touchpad, and Bluetooth gamepads. There
  are no motion controllers.
- **Play:** fights use a gamepad; hands point, click menus and place the stage.

## Build

```sh
MELEE_XR=aura tools/build_android.sh     # dist/Xelee-Aura-arm64.apk
```

`MELEE_XR=aura` compiles exactly what `MELEE_XR=1` (Quest) does, in the same
build directory. Only Gradle differs:

- `-Pmelee.xr=true -Pmelee.xr.device=aura` selects
  `app/src/aura/AndroidManifest.xml` instead of `app/src/xr/AndroidManifest.xml`.
- Without a release keystore, the APK is signed with a throwaway key instead
  of failing. Each such build then installs only after an `adb uninstall`.

CI's `aura` job builds it on GitHub Actions.

## Contract between the parts

### Device flag
- **Manifest:** the Aura overlay declares
  `<meta-data android:name="dev.melee.xr_device" android:value="aura"/>` in
  `<application>`.
- **Java:** `MeleeActivity` and `MeleeXrActivity` read it and call
  `Os.setenv("MELEE_XR_DEVICE", "aura", true)` before SDL loads the native
  library, alongside the existing `AURORA_XR` setenv. On Quest the variable is
  unset.
- **Game:** `src/pc` exposes `int pc_xr_device_aura(void)`, which is true when
  `MELEE_XR_DEVICE` is `aura`. It's used only for UI and packaging choices:
  launcher pages, updater asset, default fight-controls page, log name.

### XR layer
aurora (`extern/aurora/lib/xr`) never asks which device it's on. It decides
from what the runtime reports:

- **Blend mode.** At startup it reads the modes from
  `xrEnumerateEnvironmentBlendModes` and picks one:
  - `XR_FB_passthrough` active (Quest mixed reality): `OPAQUE` with the
    passthrough layer, as before.
  - Mixed reality without FB passthrough: `ALPHA_BLEND`, else `ADDITIVE`, else
    `OPAQUE`.
  - Full VR: `OPAQUE`, else the first mode offered.
  - `AURORA_XR_BLEND=opaque|alpha|additive` overrides the choice, if the
    runtime offers that mode.
- **Display rate.** Without `XR_FB_display_refresh_rate`, the rate comes from
  `predictedDisplayPeriod`, so the game never runs faster than 60 Hz on a
  72 or 90 Hz display.
- **Additive display.** The stage's surface shadow is dark, so it's invisible:
  it defaults off. `AURORA_XR_SURFACE_SHADOW=1` still forces it.
- **Startup log.** One "XR probe" block logs the runtime and system name,
  every extension offered, blend modes, view configuration and recommended
  size, refresh rates, swapchain formats, max layers, the graphics queue
  family's queue count, and hand-tracking support. It always runs, so the
  first log from a new device answers the open questions below.

### Updater
- The release repo is a configure-time setting: `MELEE_UPDATE_REPO`, through
  `melee_env_url`, default `rhythmerc/xelee`. CI sets it to
  `${{ github.repository }}`.
- An Aura build looks for `Xelee-Aura-arm64.apk`.

## Hybrid launch on Android XR

- **Launcher:** `MeleeActivity` stays a normal activity, which Android XR
  shows as a 2D panel in Home Space.
- **Game:** `MeleeXrActivity` declares
  `android.window.PROPERTY_XR_ACTIVITY_START_MODE` =
  `XR_ACTIVITY_START_MODE_FULL_SPACE_UNMANAGED`, plus the
  `org.khronos.openxr.intent.category.IMMERSIVE_HMD` category. It runs in
  the `:xr` process, as on Quest.
- **Back to the panel:** Quest uses Horizon's
  `extra_launch_in_home_pending_intent` to reopen the panel. On Aura it
  starts the activity directly.
- **Start mode per activity is valid:** Google's reference lists
  `PROPERTY_XR_ACTIVITY_START_MODE` as an application- or activity-level
  property (developer.android.com/reference/androidx/xr/runtime/manifest/ManifestProperty).
  Unmanaged OpenXR activities need no head-tracking permission
  (.../ManifestPermission).
- **XR failure:** if OpenXR can't start, or its session ends for good, the
  game logs it and goes back to the launcher panel (`src/pc/vi.c`), instead
  of drawing to a window the glasses never show.
- **Default stage spot:** 12 cm under the eyes at 90 cm
  (`AURORA_XR_ARENA_POS=0,-0.12,-0.9`, set in `src/pc/main.c`), because the
  Aura's view is about 40 deg tall. `melee-env.txt` can override it.

## Permissions (Aura overlay)

- **Declared:**
  - `android.permission.HAND_TRACKING` (a runtime permission, which the
    launcher requests)
  - `org.khronos.openxr.permission.OPENXR` and `_SYSTEM`
- **Other entries:**
  - `<uses-native-library android:name="libopenxr.google.so" android:required="false"/>`
  - `<uses-feature android:name="android.software.xr.api.openxr" android:version="0x00010000" android:required="true"/>`
- **Left out:** nothing from `com.oculus.*`, `horizonos.*` or `metavr`, and
  no `android.hardware.vr.headtracking`.
- **Later:** scene understanding (`SCENE_UNDERSTANDING_COARSE`) arrives with
  the raycast port.

## Not ported (yet)

| Quest feature | On Aura |
|---|---|
| Passthrough, room grade, colour LUT, Guardian hiding | Nothing to do: see-through glasses show the room |
| Roomtone camera capture (`RoomCapture`) | Off: no documented camera access. The launcher hides Lighting |
| SpaceWarp | Listed by Android XR, unverified on Aura. The launcher hides it until tested |
| Surface raycast (shadow height, room light) | Off. Planned with `XR_ANDROID_raycast` / `XR_ANDROID_trackables` |
| Anchors (stage spot across launches) | Off by default on Quest too. Android uses `XR_EXT_spatial_anchor` |

## First-boot checklist (on the device)

1. `adb install Xelee-Aura-arm64.apk`. After a throwaway-key build, run
   `adb uninstall dev.melee.game` first.
2. Push a disc image to `Download`, open Xelee, pick the disc, and press Play.
3. Run `adb logcat -c` before launching. Afterwards, send the whole
   `adb logcat -d > aura-first-boot.txt` (not only the "XR probe" lines:
   failures are logged as other lines) plus
   `adb pull /sdcard/Android/data/dev.melee.game/files/logs` (the game's
   own per-process logs, which survive a restart).
4. Check:
   - The menus show on the floating screen.
   - A fight shows the 3D stage.
   - Hands point and pinch.
   - A Bluetooth gamepad plays.
   - The game runs at normal speed.

## Open questions (the probe answers them)

- **Blend modes:** which ones Aura reports (additive only, or alpha-blend
  with dimming).
- **Extensions:** which ones Aura really supports.
- **Hybrid launch:** whether a panel can start the Full Space activity.
- **Gamepad:** whether gamepad events reach the immersive activity.
- **Vulkan:** sync-FD export, multiview, and 2 or more graphics queues (the
  renderer needs a spare queue).
- **Display rates:** which ones Aura offers.
