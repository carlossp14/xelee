# Xelee for XREAL Aura

A fork of [Xelee](https://github.com/rhythmerc/xelee) for **XREAL Aura**
glasses (Android XR). Xelee is an independent expansion of Melee featuring
XeleeNet (online rollback multiplayer with customizable 2-4 player lobbies!)
and mixed reality: fights on a 3D stage in your room, menus on a floating
screen. This fork builds one thing, the Aura APK, and it hasn't been confirmed
on the hardware yet. [docs/aura-xr.md](docs/aura-xr.md) has the details, the
first-boot checklist and the open questions.

You need your own disc image. **No game data ships here.** The decompiled game
code is not licensed and is not relicensed by this project; only the port code
is GPL-3.0-or-later. Details under [License](#license).

[Discord](https://discord.gg/X4ZQjGTHj) (upstream Xelee's)

## Features

- The game on a floating screen in your room, and fights on a 3D stage. The
  glasses are see-through, so there's no passthrough to manage.
- **Lobby-based online multiplayer** with XeleeNet
- **Slippi cross-play** with Unranked and Direct
- **Bluetooth gamepad** play, with rumble
- **Hand tracking** for pointing at menus and for placing, turning and scaling
  the stage
- **Stage placement**: place the stage once with **Place Stage** and every
  stage starts there; any stage can be adjusted before its fight.
- **Dynamic resolution**, ranging from 80% to 130% of the display resolution
- **Spatial audio** makes sound play properly from fighters, and extra stage
  effects (WIP) give spatial sound effects to stages where vanilla is missing
  them
- **UCF 0.84** as Slippi plays it (dashback, shield drop, SDI, shield SDI, tumble,
  DBOOC fix, 1.0 cardinals), Slippi's no-wobbling, neutral spawn and
  freeze-glitch rules, on by default offline (two toggles on the Gameplay page)
- **C-Stick in 1P**: the C-stick attacks in Classic, Adventure, Training and the
  other 1P modes, as in VS (on by default; a Gameplay toggle)

## Requirements

- An **XREAL Aura** with USB debugging on, to install the APK with `adb`.
- A **Bluetooth gamepad** paired with the Aura. The Aura has no motion
  controllers, so fights need a gamepad.
- Your own **Super Smash Bros. Melee NTSC-U 1.02** disc image (`.iso`, `.gcm`,
  `.ciso` or `.rvz`). The launcher checks it against the Redump database.
- A **Slippi account** for online play (the same one Slippi Launcher uses).

## Installing

1. Get `Xelee-Aura-arm64.apk` from this fork's releases page, or from the
   `xelee-aura` artifact of a GitHub Actions run (download the zip and unzip
   it).
2. Install it: `adb install Xelee-Aura-arm64.apk`. If a copy signed with
   another key is already installed (each Actions build without the signing
   secrets has its own), run `adb uninstall dev.melee.game` first. That also
   deletes the app's settings.
3. Copy your disc image to `Download`, for example
   `adb push melee.iso /sdcard/Download/`.
4. Open **Xelee**, allow hand tracking when it asks, choose the disc and press
   **Play**.

## AI Disclosure

Yes, Claude wrote every line of code. It also wrote sound effect generators, built the XR UI that I needed, ran sweeps for hiding stage pieces for MR play, did comparative analysis and fix work against Dolphin, ran extensive optimization rounds, and a million other things. I’m a software engineer by trade and I’ve made my peace with it. LLMs allowed me to develop this into a polished and optimized release that I’m incredibly proud of, and I hope the end result speaks for itself.

## First launch

The app opens as a panel in Home Space. Choose your disc with the system file
picker, let it verify, and press **Play**: the game starts in Full Space, in
your room on a floating screen. On the first launch (and after an update) the
launcher builds the game's shaders, which takes a few minutes; let it finish
for smooth first fights, or press **Play** to skip it.

Before each fight the stage waits for you to place it (see below); you can
turn that off with **Before each fight** in the launcher.

## Placing the stage

The stage waits before each fight:

| | Hands |
|---|---|
| Move | Point at the stage, pinch and drag |
| Turn | Pinch with both hands and twist |
| Scale | Pinch with both hands, pull apart or together |

**A** or **Start** begins the fight and **B** resets the stage. A paused
fight lets you grab the stage again.

**Place Stage** in Options (and in Online Mode) runs the same placement on a
practice Battlefield and keeps the spot for every stage as a baseline. Online matches can't
pause for placement, so Place Stage runs once on your first online match of
each session.

## Controls

- **Hands:** point at a menu and pinch to click. Pinch to move, turn and scale
  the stage, as in [Placing the stage](#placing-the-stage).
- **Gamepad:** plays player one. Options > Controls opens on the gamepad.

## Playing online

Sign in with **Online Mode → Slippi → Login** (your Slippi email and
password), then pick **Unranked** or **Direct**. Direct uses connect codes, as
in Slippi. Matches are compatible with players on Slippi Dolphin: same rules,
same rollback netcode, same results.

Ranked, Teams and Party are not supported yet.

## Settings

The launcher's settings include:

- **Resolution** and **Foveated rendering (FFR)**
- **Before each fight**: place the stage before every fight, or start right away
- **Spatial audio** and **Expanded stage sounds**

Melee's own Options cover rumble per player and **Place Stage**.

**Known gaps:** SpaceWarp, the stage's shadow on the table and Roomtone
lighting are off, and the launcher has no rows for them. The stage doesn't
detect the table under it yet. The updater only offers
`Xelee-Aura-arm64.apk`, from the releases of the repository the build came
from.

## Building from source

```sh
MELEE_XR=aura tools/build_android.sh     # dist/Xelee-Aura-arm64.apk
```

The build cross-compiles the game with GCC from the Android NDK r26 and Dawn
with NDK r29; [docs/aura-xr.md](docs/aura-xr.md) covers the Aura build and
[docs/building.md](docs/building.md) the desktop builds. CI (the `aura` job in
`.github/workflows/build.yml`) builds it on GitHub Actions. Aurora is a
submodule, so clone with `--recursive`.

## Credits

Xelee is built on [melee-pc](https://github.com/999sian/melee-pc), a native PC
port of Melee from the [doldecomp/melee](https://github.com/doldecomp/melee)
decompilation, running on [aurora](https://github.com/encounter/aurora) (GX and
the Dolphin SDK on WebGPU through [Dawn](https://dawn.googlesource.com/dawn)) and
SDL3. Online play speaks [Slippi](https://slippi.gg)'s protocol and rules.
Spatial audio is [Steam Audio](https://valvesoftware.github.io/steam-audio/).

## License

Three situations, spelled out in [LICENSE.md](licenses/LICENSE.md): the decompiled
game code in `src/melee` and `src/sysdolphin` is **not licensed** and remains
the property of its copyright holders; the port code in `src/pc`, `tools`,
`platforms`, `cmake` and `.github` is **GPL-3.0-or-later** ([COPYING](licenses/COPYING));
bundled third-party components keep their own licenses. Because the game code
cannot be relicensed, the repository as a whole is not distributable under the
GPL. No game assets are in this repository.
