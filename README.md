# ColorOSAnims

An LSPosed module that brings the ColorOS app open/close animations, and everything around them, to the stock
Pixel Launcher. The source is OnePlus 15 `CPH2747_17.0.1.201(EX01)` OplusLauncher.

Pixel provides only the plumbing: remote transitions, the recents animation, leashes and input. The motion itself is
ColorOS's engine, ported, not re-tuned Google springs:

- **Seven-channel rect spring** (`CustomRectFSpringAnim` / `nj2`): center X, tracked Y, width, aspect, corner radius,
  alpha and rotation, each a separate spring. Presets are copied from ColorOS:
  - open `o7a`
  - swipe home `ym9`, an under-damped spring that gives the ColorOS bounce
  - back / remote close `n7a`
  - catching a window `p7a`
- **Release fling** (`F1` + `VelocityParams`): the finger velocity is mapped per channel, depending on where the
  icon is on screen.
- **Window and icon alpha** (`nf8.a` / `ko4.f`): the window fades over a window of spring progress, and the icon stays
  opaque under it.
- **Interruptions**, all of which inherit position and per-channel velocity:
  - Tap the icon of a window that is flying home and it turns around into the app (`ICON_CLICK` reverse).
  - Swipe up during an open and the gesture catches the window mid-flight (`SWIPE_BREAK_LAUNCH`).
  - Press back during an open, or open during a close, and one animation hands off to the other.
  - Open another app while a window flies home and both animate (parallel launch).
- **Launcher content**: the other icons scale, fade and blur on the same springs as the window
  (`LauncherContentAnimManager`). The wallpaper zoom spring follows ColorOS `app_launch` / `app_exit`.

Quick switch (sideways swipe on the gesture bar) is disabled: it scrolls the recents strip into the animations.
Overview, the Pixel Launcher wallpaper blur (including Pixel Launcher Evolved) and everything else stay as they are.

## Requirements

- Pixel with stock Pixel Launcher. Built and tested on a Pixel 8 Pro running Android 17.
- Root with LSPosed. The module uses the modern libxposed API, 101/102.

## Install

1. Install the APK and enable it in LSPosed.
2. Scope it to **Pixel Launcher** (`com.google.android.apps.nexuslauncher`) **and System UI** (`com.android.systemui`).
   The System UI part fixes how the system finishes a gesture after a parallel launch.
3. **Reboot.** Restarting only the launcher and System UI is not enough after an update, because LSPosed can keep the
   old module code in memory.

## Configuration

Every spring is configurable: 6 scenes × 11 channels (7 window channels + icon scale, icon alpha, icon blur and
wallpaper zoom), alpha modes, fling mapping, launcher content and behaviour switches (`config/AnimConfig`). The module
reads the config live from LSPosed remote preferences. Built-in profiles: `ColorOS` (speed level 0) and
`ColorOS (gentle)` (level 1).

The module APK is also the editor: open **ColorOS Anims** from the launcher or from LSPosed (module settings).
- **Simple** tab: profile, speed and bounce, launcher content amounts, behaviour switches, JSON export/import.
- **Advanced** tab: every scene and every spring channel separately, window/icon alpha modes, finger fling, with a
  side-by-side preview (profile vs your config) running the engine's own physics.

Changes reach the launcher live through LSPosed (no restart); the chip in the top bar shows whether LSPosed is
connected.

## Logs

```sh
su -c 'logcat -d | grep ColorOSAnims'
```

The first line after a launcher start shows the version that is actually loaded:
`ColorOSAnims <version> (<code>): launcher attached`.

## Building

```sh
cd module && ./gradlew assembleRelease
```

## Docs

- `docs/RESEARCH.md` records every ColorOS ↔ Pixel mapping: obfuscated class names, constants, and why each hook
  exists.
- `releases/` holds the builds confirmed on a device.

Known limits:
- Tapping two icons very fast across different tasks can make WM Shell force-finish a transition (`finish-for-sync`).
  That is a Shell design limit.
- ColorOS superellipse (smooth) corners can't be done with `SurfaceControl` corner radii.
