# XREAL Aura (Android XR) build

This fork builds one thing: Xelee's mixed-reality game for the XREAL Aura,
on Google's Android XR runtime. It is upstream Xelee's XR build (its native
library, renderer and game) with:

- **Packaging:** an Android XR manifest overlay (`platforms/android/app/src/aura`).
- **Runtime capabilities:** the XR layer adapts to what the runtime offers, not
  to the device's name.
- **Launcher and game UI:** no rows for what the Aura can't do (SpaceWarp,
  the stage's surface shadow, Roomtone lighting), gamepad-first controls.

Upstream's Meta Quest build (its manifest overlay, Horizon OS launch intents,
passthrough-camera capture, Quest-only tools and CI job) is not part of this
fork; the git history has it.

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

`MELEE_XR=1` means the same. The native library is built with OpenXR
(`-DAURORA_ENABLE_OPENXR=ON`, Dawn from the melee-xr fork) in
`build/android-arm64-xr`; Gradle gets `-Pmelee.xr=true`, which merges
`app/src/aura/AndroidManifest.xml` over the main manifest. `MELEE_XR=0` (the
default) is still the flat phone build, which CI doesn't build.

- Without a release keystore, the APK is signed with a throwaway key instead
  of failing (`MELEE_SIGN_FALLBACK=throwaway`, CI outside tags). Each such
  build then installs only after an `adb uninstall`.
- The APK ships `platforms/android/xr-pipeline-cache.db` as its pipeline seed.
  It was recorded on upstream's Quest 3, not on an Aura; replace it with an
  Aura's `pipeline_cache.db` once one exists.

CI (`.github/workflows/build.yml`) has one build job, `aura`; a `v*` tag also
runs `release`, which publishes `Xelee-Aura-arm64.apk` as a GitHub release.

## Contract between the parts

### Which build this is
- **Native:** an Android build with `AURORA_ENABLE_OPENXR` is the Aura's;
  nothing is decided at run time. The launcher's layout class is `aura`
  (`platform_class`, `src/pc/launcher.cpp`), and `pc_settings_aura()` is true
  for it (or with `MELEE_LAUNCHER_PLATFORM=aura` on a desktop, to check the
  layout). Only UI and packaging follow it: launcher and Options rows, the
  updater's asset, the logs' platform (`aura`), the default arena position,
  and going back to the panel when OpenXR fails.
- **Java:** `MeleeXrActivity` sets `AURORA_XR=1` and `MELEE_XR_ACTIVITY=1`
  before SDL loads the native library; `MeleeActivity` is the panel.

### XR layer
aurora (`extern/aurora/lib/xr`) never asks which device it's on. It decides
from what the runtime reports:

- **Blend mode.** At startup it reads the modes from
  `xrEnumerateEnvironmentBlendModes` and picks one:
  - Mixed reality: `ALPHA_BLEND`, else `ADDITIVE`, else `OPAQUE`.
    (`XR_FB_passthrough` is Meta's and not on Android XR's list.)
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
  the `:xr` process.
- **Back to the panel:** `MeleeActivity.launchPanel` starts the launcher
  activity directly; Options' Restart now starts `RestartActivity` directly.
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
- **Left out:** `android.hardware.vr.headtracking`, which Android XR lists
  as unsupported.
- **Later:** scene understanding (`SCENE_UNDERSTANDING_COARSE`) arrives with
  the raycast port.

## Not in this build (yet)

| Upstream XR feature | On Aura |
|---|---|
| Passthrough, room grade, colour LUT, boundary hiding | Nothing to do: see-through glasses show the room |
| Roomtone lighting from the headset cameras | Off: no documented camera access. The camera capture (Java) is removed; the launcher has no Lighting row and pins it to Vanilla |
| SpaceWarp | Listed by Android XR, unverified on Aura. No launcher row; pinned off until tested (`AURORA_XR_APPSW` still turns it on) |
| Surface raycast (shadow height, room light) | Off; no Stage shadow row. Planned with `XR_ANDROID_raycast` / `XR_ANDROID_trackables` |
| Anchors (stage spot across launches) | Off by default upstream too. Android uses `XR_EXT_spatial_anchor` |
| Touch controller Fight Controls page | Unused: Options > Controls opens on the gamepad and never switches to it |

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
