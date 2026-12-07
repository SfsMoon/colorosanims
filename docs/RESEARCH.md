# ColorOS app open/close animations — research notes

Goal: port ColorOS app **launch / close** animations (icon → window, swipe-home window → icon,
recents, quick switch, interrupted gestures) to Pixel (Pixel 8 Pro, rooted) as an LSPosed module.

## Donor firmware

| | |
|---|---|
| Device | OnePlus 15 Global (CPH2747) |
| Build | `CPH2747_17.0.1.201(EX01)` / `CPH2747_11.C.80_1800_202610290518` |
| OS | ColorOS 17 (Android 17), patch 2026-11-01 |
| Source | https://roms.danielspringer.at (catalog API: `/api/ota.php`) |

Partitions are pulled individually (no full 9 GB OTA):

```bash
tools/resolve_build.sh work/web "OP 15" GLO 0
tools/getpart.sh work/web system_ext work/imgs
fsck.erofs --extract=work/fs/system_ext work/imgs/system_ext.img
jadx --no-res -d work/dec/launcher work/fs/system_ext/priv-app/OplusLauncher/OplusLauncher.apk
```

Direct OPlus CDN `downloadCheck` links return `responseCode 2306` without the site's resolver.

## Where the animations live

Since Android 12 app open/close is driven by the **launcher** via remote transitions; system_server
only hands over window leashes. On ColorOS it is all in
`system_ext/priv-app/OplusLauncher/OplusLauncher.apk` (full dex, partially R8-obfuscated).

### Engine — `com.android.launcher3.anim.engine.*`

- `core/LauncherAnimEngine` — central engine: animation registry, interceptor chain, state machine,
  reverse (close → reopen) support, remote-finish watchdog.
- `core/LauncherAnimStateMachine`, `core/LauncherAnimation`
- `factory/*Runner` — one runner per scenario: `AppLaunchAnimRunner`, `AppCloseAnimRunner`,
  `SwipeToHomeAnimRunner`, `SwipeToRecentAnimRunner`, `SwipeBreakLaunchAnimRunner`, …
- `creator/*Creator` — builds the actual animators: `IconLaunchAnimatorCreator`,
  `AppCloseAnimatorCreator`, `SwipeToHomeAnimCreator` (+ `buildSpringAnimation`),
  `SwipeBreakLaunchAnimCreator` (gesture interrupted during open), `PredictiveBackCloseAnimatorCreator`,
  `RecentsLaunchAnimatorCreator`, …
- `interceptor/*` — cross-cutting: frame rate, boost, touch block, content anim, game mode, …
- `request/*` — request objects (`SwipeToHomeAnimRequest`, `ReverseToOpenRequest`, …)

### Icon surface — `com.android.launcher3.anim.iconsurfacemanager.*`
Icon is rendered into its own `SurfaceControl` layered over the app window during the transition
(`IconSurfaceSession`, `IconSurfaceRecord`, `IconSurfaceProvider`). `anim/floatingdrawable/*` holds
the drawables (icon, folder, widget, card).

### Corner radius — `com.android.launcher3.anim.corner.*`
`OplusLauncherRadiusWeightHelperV2`, `WindowRadiusConfig`, `IconRadiusConfig` — radius interpolation
between icon and window.

### Animation types (`com.oplus.animation.core.controller.AnimationType`)
`LAUNCH_FROM_HOME, PRE_START3_LAUNCH, LAUNCH_FROM_INTEGRATION, LAUNCH_FROM_RECENTS, RESIDENT_REMOTE,
REMOTE_CLOSE_TO_HOME, PREDICTIVE_BACK_TO_HOME, REMOTE_CLOSE_TO_INTEGRATION, REMOTE_CLOSE_TO_RECENTS,
REMOTE_CLOSE_TO_CAPSULE, REMOTE_CLOSE_TO_ASSISTANT_DEPRECATED, SWIPE_TO_HOME, SWIPE_TO_CLIENT_HOME,
SWIPE_TO_RECENTS, SWIPE_TO_CAPSULE, SWIPE_BREAK_LAUNCH, SWIPE_TO_ASSISTANT_DEPRECATED,
SWITCH_RECENTS_LAYOUT_EFFECT_PRESET` (3rd ctor arg = isOpenAnim).

## Physics — `CustomRectFSpringAnim` (obfuscated `nj2`)

Window rect is animated by **7 independent spring channels**
(`CustomRectFSpringAnim$SpringChannel`):

`RECT_CENTER_X, RECT_Y, RECT_WIDTH, RECT_RADIO (aspect ratio), RECT_RADIUS, RECT_ALPHA, RECT_ROTATE`

Each channel: `SpringConfig(stiffness, dampingRatio)` (`e8a`), closed-form damped spring
(`k8a` + `h8a`, same math as androidx `SpringForce`) with a **per-channel start delay**.

Stiffness scaling (`nj2.j`): `stiffness / (durationScale * speedFactor)^2` (`* 0.36` in an
"evaluation scene"), so the system animator-duration scale is respected.

Presets are chosen per `AnimationType` by a provider (`cq2` / `qc5` / `ma` — device-class variants)
and indexed by `AppLaunchAnimSpeedHandler.sSpeedLevel` (0 or 1, the user animation-speed setting).

### Open preset (`o7a`) — `[speedLevel0, speedLevel1]`

| Field (im4 getter → channel) | level 0 | level 1 |
|---|---|---|
| m → CENTER_X | 420, 1.04 | 420, 1.12 |
| o → Y | 420, 1.04 | 420, 1.12 |
| g → WIDTH | 420, 1.04 | 420, 1.12 |
| n → RADIO (aspect, via n2c.d) | 420, 1.04 | 420, 1.12 |
| l → RADIUS (via n2c.e) | 400, 1.0 | 400, 1.0 |
| d → ALPHA | 2000, 1.0 | 2000, 1.0 |
| b → ROTATE | 550, 1.0 | 400, 1.0 |
| c → start delay (ms) | 20 | 20 |

### Close preset (`n7a`) — under-damped ⇒ the characteristic ColorOS "bounce"

| Field | level 0 | level 1 |
|---|---|---|
| m → CENTER_X | 250, 0.84 | 160, 0.84 |
| o → Y | 250, 0.84 | 160, 0.84 |
| g → WIDTH | 250, 0.84 | 160, 0.84 |
| n → RADIO (aspect) | 250, 0.84 | 160, 0.84 |
| l → RADIUS | 400, 1.0 | 300, 1.0 |
| d → ALPHA | 3000, 1.0 | 3000, 1.0 |
| b → ROTATE | 550, 1.0 | 400, 1.0 |
| c → start delay (ms) | 110 | 140 |

Other presets still to dump: `r7a, m7a, q7a, p7a, s7a, ym9.q, p81.t, oc5, q81.x, pc5, pv3`
(recents, predictive back, capsule, break-launch, tablet/fold variants).

Mapping verified from `nj2.u()`: `n2c(m, o, g, n, l, d, delay, 1.0, b, …)` → fields `a..i`, then
`z(X,a) z(Y,b) z(W,c) z(RADIUS,e) z(RADIO,d) z(ALPHA,f) z(ROTATE,i)`.
On some devices (`wy.D0()`) ALPHA is overridden to `(2000, 1.2)` and delay to 0.

## Port strategy

Running OplusLauncher itself on Pixel is not viable (hard deps on oplus-framework / OplusOS SDK).
Plan: **LSPosed module hooking Pixel Launcher (Launcher3/Quickstep)**:

1. Re-implement `CustomRectFSpringAnim` (7-channel spring + delays + presets) as a standalone lib.
2. Hook `QuickstepTransitionManager` (app launch from icon / widget) to drive window leash with it.
3. Hook swipe-up home flow (`SwipeUpAnimationLogic` / `RectFSpringAnim` / `LauncherSwipeHandlerV2`)
   to use ColorOS close presets, icon surface layering and radius curves.
4. Recents launch, quick switch, interrupted-open (`SWIPE_BREAK_LAUNCH`) afterwards.

## Target device

| | |
|---|---|
| Device | Pixel 8 Pro (`husky`) |
| Build | `google/husky/husky:17/CP4A.261105.040.A1/16581829`, Android 17 (SDK 37), patch 2026-11-05 |
| Root | KernelSU 3.4.2 + ZygiskNext + SUSFS |
| Hook framework | LSPosed (Zygisk) |
| Launcher | stock Pixel Launcher (`com.google.android.apps.nexuslauncher`, versionName 17) |

Donor and target are both Android 17 → same remote-transition / WM Shell generation.

QuickSwitch (recents provider swap) is installed but unused — must stay off so that Pixel Launcher
remains the recents provider (it is the process that drives app open/close remote animations).

### Reference: Pixel Launcher Evolved v0.1.8 (LSPosed module, does not touch animations)
Uses the modern **libxposed API** (`META-INF/xposed/java_init.list`, minApi 101 / targetApi 102,
static scope `nexuslauncher`, `systemui`, `wallpaper`) + **DexKit** for obfuscated members.
It hooks Launcher3 classes by their real names (`com.android.launcher3.QuickstepTransitionManager`,
`Launcher`, `LauncherState`, `anim.PendingAnimation`, `DeviceProfile`, …) → those core names are
kept un-obfuscated in Pixel Launcher. Our module should follow the same stack (libxposed + DexKit).

## Pixel Launcher (target) — decompiled

APK: `NexusLauncher.apk` from the device, 18 852 824 bytes, md5 `0846748b12b6dfddf8e9f840e8ccfa2e`.
`classes.dex` is **DEX v041 (container format)** — needs jadx ≥ 1.5.5 (1.5.1 fails on checksum).

Key Launcher3/Quickstep classes keep their real names:

| Class | Lines | Role |
|---|---|---|
| `com.android.launcher3.QuickstepTransitionManager` | 2358 | app launch from icon/widget, remote close |
| `com.android.launcher3.LauncherAnimationRunner` | 133 | remote animation runner glue |
| `com.android.quickstep.AbsSwipeUpHandler` | 3085 | gesture nav swipe-up state machine |
| `com.android.quickstep.LauncherSwipeHandlerV2` | 361 | swipe-to-home target (icon/widget) |
| `com.android.quickstep.SwipeUpAnimationLogic` | 571 | window rect animation on swipe home |
| `com.android.quickstep.util.RectFSpringAnim` | 396 | window → icon spring |
| `com.android.launcher3.views.FloatingIconView` | 530 | icon floating above window |
| `com.android.quickstep.RemoteTargetGluer` / `util.TransformParams` / `util.SurfaceTransactionApplier` | | leash transforms |

### Pixel `RectFSpringAnim` vs ColorOS `CustomRectFSpringAnim`

Pixel: **3 channels** — `RECT_CENTER_X`, `RECT_Y` (springs, `mStiffnessX/Y`, `mDampingX/Y` from
`R.dimen.swipe_up_rect_*`) and `RECT_SCALE_PROGRESS` (`rectStiffness`); configs `DefaultSpringConfig`,
`TaskbarHotseatSpringConfig`, `WidgetSpringConfig`. Output: `OnUpdateListener(RectF, progress)`.

ColorOS: **7 channels** (X, Y, W, aspect, radius, alpha, rotate) with per-channel delays and presets.

→ First hook target: replace the spring driving inside `RectFSpringAnim.start()` with a port of
`CustomRectFSpringAnim`, keep emitting the same `OnUpdateListener` callbacks so the rest of Pixel's
pipeline (FloatingIconView, leash transforms) keeps working. Then: radius/alpha from our channels,
then the launch path in `QuickstepTransitionManager` (Pixel uses duration+interpolator there,
ColorOS uses the open spring preset).

## Interruption / reverse-to-open — how ColorOS does it

**Decision:** Google's launch/close pipeline is replaced entirely, not re-tuned. Mixing Pixel springs with
ColorOS numbers was tried before and feels wrong; and stock Pixel Launcher can't intercept a running
transition, so fast open→close→open tears.

Findings:
- ColorOS `android.window.IRemoteTransition` = AOSP (`startAnimation`=1, `mergeAnimation`=2,
  `takeOverAnimation`=3, `onTransitionConsumed`=4) **+ Oplus-only `onTransitionAbort`=5**.
  Extra Oplus AIDL: `IRemoteTransitionInputCallback.notifyInterceptKeyEvent`, `IOplusTaskOrganizer`.
- Reverse-to-open (R2O) rides on the **standard `mergeAnimation`**: launcher's remote (`za9`) forwards
  merge requests to `MergeAnimDelegate` (`gi6.b`), which takes the incoming open transition for the
  task whose close is still animating, keeps the existing leash, and calls
  `LauncherAnimEngine.reverseAnimation(ReverseToOpenRequest(taskId, iconRect, …))` → the running
  `CustomRectFSpringAnim` is re-targeted from icon back to fullscreen, preserving velocity.
  The merged transition's finish callback is replaced (`"R2O finish replaced for merge"`).
- Swipe during launch = `SWIPE_BREAK_LAUNCH` (`SwipeBreakLaunchAnimCreator`): the running open spring
  is broken and its state (`y2c` break param: current rect, velocity) handed to the swipe handler.
- Pixel Launcher ignores `mergeAnimation` → Shell queues the new transition until the old finishes.

## Module architecture (plan)

OplusLauncher's dex cannot be loaded into Pixel Launcher (same `com.android.launcher3.*` package
names, different classes; hard deps on oplus framework). So: **our own reimplementation of the
ColorOS engine** inside the module, wired into Pixel Launcher entry points:

```
engine/   AnimEngine (registry, state machine, reverse/break), AnimationType, requests
physics/  MultiChannelRectSpring (7 channels, delays, presets o7a/n7a/…), closed-form spring
render/   window leash transforms (crop/scale/radius/alpha), icon layer above window
remote/   our IRemoteTransition: startAnimation + mergeAnimation (R2O, break-launch) + consumed
hooks/    Pixel Launcher entry points:
          - QuickstepTransitionManager: launch-from-icon/widget + remote close → our remote/engine
          - AbsSwipeUpHandler / LauncherSwipeHandlerV2: swipe-home window anim → engine
          - break-launch: swipe during open hands running spring state to the gesture
```

Open question to verify on device: does Pixel's WM Shell actually offer `mergeAnimation` to the
launcher remote for (a) open-while-closing and (b) recents-while-opening? → Shell transition protolog.
If not, also hook WM Shell `Transitions` / `RemoteTransitionHandler` in SystemUI (LSPosed can).

## Device evidence — WM Shell transitions log (Pixel 8 Pro, stock launcher)

Captured with `WM_SHELL_TRANSITIONS` protolog while doing fast open→home→open and open→swipe.

1. **Launch remote gets merge offers.** Pixel Launcher's launch remote is `debugName = QuickstepLaunch`:
   ```
   Transition (#84) ready while (#82) is still animating. Notify the animating transition in case they can be merged
      Requesting merge (#84) into remote: RemoteTransition { … debugName = QuickstepLaunch … }
   Received remote transition finished callback for (#82)      ← 1 ms later: Pixel just kills its anim
   ```
   → implementing `mergeAnimation` in our own remote is enough (launcher-side), same as ColorOS
   `REMOTE_MERGE`.
2. **Swipe-home is a recents transition owned by WM Shell (SystemUI)**
   (`START_RECENTS_TRANSITION`, `RecentsTransitionHandler`). Tapping the icon while the window still
   flies home produces:
   ```
   RecentsController.merge
   W/RecentsTransitionHandler: Don't know how to merge this transition, recentsChanging=false
   RecentsController.cancel: toHome=true … reason=didn't merge
   ```
   The recents controller is still alive during the fly-home animation (Pixel finishes it at the end).

## ColorOS reverse sources (`com.oplus.animation.core.record.ReverseSource`)
`ICON_CLICK`, `RECENTS_TASK_TAP`, `REMOTE_MERGE`.

- `ICON_CLICK` (`zh7` → `tryReverseRecentAnim` in their swipe handler `ii7`): the launcher intercepts
  the icon tap **itself, before starting any activity**. If a swipe-home animation for that task is still
  running, it reverses the spring locally (`ReverseToOpenRequest`, source `ICON_CLICK`) and on success
  (`fi7`) sets `GestureState.GestureEndTarget.LAST_TASK` → recents transition finishes with
  `toHome=false` (return to app). **No new transition, no Shell merge** → avoids the
  `Don't know how to merge` path entirely. Pure AOSP Quickstep mechanism ⇒ launcher-only.
- `REMOTE_MERGE` (`LauncherAnimationRunner` + `MergeAnimDelegate`): for remote (non-gesture) close
  anims, the incoming open transition is merged into the running remote.
- Swipe during launch (`SWIPE_BREAK_LAUNCH`): Shell offers merge of the recents transition into the
  running `QuickstepLaunch` remote; ColorOS finishes the launch remote but writes the current spring
  state into the finish transaction (break param `y2c.a(transaction, leash)`) and seeds the gesture
  handler with rect+velocity → no jump.

**Conclusion:** all three interruption paths are launcher-side. SystemUI/WM Shell hooks are optional
(edge cases, e.g. making `RecentsController.merge` accept TO_FRONT of the same task).

## Swipe-home preset selection (phone)

`AnimationType` field order == enum order (`c`=LAUNCH_FROM_HOME … `A`=SWIPE_TO_HOME, `E`=SWIPE_BREAK_LAUNCH).
Provider for phones (`cq2`): open → `o7a`; capsule → `r7a`; SWIPE_BREAK_LAUNCH → `p7a`;
other swipe types → `ym9.q` (or `n7a` when a `h().d()` flag is set); remote closes (`g()`) → `n7a`.
Tablet/fold provider `qc5`: open → `p81.t`, swipe home → `pc5` / `pv3`.

| preset | X | Y | W | aspect | radius | alpha | rotate | alpha delay |
|---|---|---|---|---|---|---|---|---|
| `ym9` swipe home | 200/0.82 | 200/0.80 | 200/0.82 | 200/0.82 | 400/1.0 | 1000/1.0 | 550/1.0 | 20 ms |
| `p7a` break launch | 400/1.0 | 400/1.0 | 400/1.0 | 400/1.0 | 400/1.0 | 400/1.0 | 550/1.0 | – |
| `pc5` (tablet) | 200/0.85 | 200/0.85 | 200/0.85 | 200/0.85 | 200/1.0 | 3000/1.0 | 550/1.0 | 110 ms |
| `pv3` (tablet) | 250/0.86 | 250/0.86 | 250/0.86 | 250/0.86 | 250/1.0 | 3000/1.0 | 550/1.0 | 110 ms |
| `p81` open (tablet) | 450/1.2 | 450/1.2 | 450/1.2 | 400/1.2 | 400/1.0 | 2000/1.0 | 550/1.0 | 0 |

The preset start delay (`im4.c`) is applied to the **alpha** spring only (`nj2`: `k8a h0.h = f0`).
Y tracking pivot (`nf8.getTrackingTopRatio`): icon top mapped from workspace top..hotseat bottom to 0..0.5
(0 = track window top, 0.5 = track center).

## Module v0.1.0 (stage 1)

`module/` — LSPosed module, libxposed API 101+ (compileOnly 102), scope `com.google.android.apps.nexuslauncher`.

- `physics/Spring` — closed-form damped spring (verified against numeric integration), ColorOS rest thresholds.
- `physics/RectSpringAnimator` — 7-channel `CustomRectFSpringAnim` port, Choreographer-driven,
  stiffness / durationScale².
- `physics/SpringPreset` — `o7a`, `ym9`, `n7a`.
- `hooks/RectFSpringAnimHook` — takes over `RectFSpringAnim.start/end/cancel/onTargetPositionChanged`;
  Google springs are never created. Preset by caller: `QuickstepTransitionManager` → `n7a`, swipe handler → `ym9`.

Build: `cd module && ./gradlew assembleRelease` (needs Android SDK platform 36).

## Pixel app launch (target) and module v0.2.0 (stage 2: open)

Pixel icon launch: `QuickstepTransitionManager$AppLaunchAnimationRunner.onAnimationStart` → one
`ValueAnimator(0..1)`, **500 ms LINEAR**, listener `QuickstepTransitionManager$7`
(`MultiValueUpdateListener`) with `FloatProp`s `mDx, mDy, mIconScaleToFitScreen, mCropRect{CenterX,CenterY,Width,Height},
mWindowRadius, mIconAlpha, …`, each mapped through its own interpolator (`AnimOpenProperties`).
Widget launch = `$9`, fallback close = `$13`. `AnimationResult.setAnimation` only accepts an `AnimatorSet`.

v0.2.0 `AppLaunchHook`:
- `ValueAnimator.addUpdateListener` with a `$7` → build `RectSpringModel` (`o7a`, icon → window,
  window alpha 0→1 with 20 ms delay), set animator duration = spring settle time (~536 ms on husky).
- `$7.onUpdate` (before Pixel's body) → evaluate springs at `fraction × T` (closed form) and overwrite the
  geometry props so the window/floating icon rect equals the spring rect: `iconScale = min(w,h)/iconSide`,
  crop = window cropped to the rect's aspect around the window center, `d = rectCenter − iconCenter`,
  radius interpolated in screen space then divided by window scale, icon alpha = start × (1 − windowAlpha).
- `AppLaunchAnimationRunner.onAnimationStart` deoptimized so direct calls hit the hooks.
- Rotation launches, widgets and recents launches keep Pixel motion for now.

## Module v0.3.0 (stage 3: reverse-to-open, ICON_CLICK)

Pixel swipe-home completion: `AbsSwipeUpHandler.animateToProgressInternal` → `createWindowAnimationToHome`
(adds `$10` window-to-home listener: recents cleanup + `onSwipeUpToHomeComplete`) → `$6`
`onAnimationSuccess` → `GestureState.STATE_END_TARGET_ANIMATION_FINISHED` → finish recents to home.
`SwipeUpAnimationLogic.SpringAnimationRunner.onUpdate` drives the workspace reveal with
`mHomeAnim.setPlayFraction(progress)`, radius and window alpha by progress; `onCancel()` cleans the
floating icon without the success path. `resumeLastTask()` = `recentsController.finish(toHome=false)`.

Implementation:
- `IconClickHook`: `ItemClickHandler.startAppShortcutOrInfoActivity` → if the tapped package's window is
  still flying home (`GestureState.getRunningTask().getPackageName()`) and the recents controller is alive,
  consume the tap (no activity start).
- `RectFSpringAnimHook`: tracks `createWindowAnimationToHome` → handler; `RectSpringAnimator.reverse()`
  switches every channel to `o7a`, keeps value **and velocity**, targets the full window
  (`WindowManager.getMaximumWindowMetrics`). Progress is clamped at 0 so Pixel's workspace/radius/alpha
  run backwards too. On landing: `resumeLastTask()`, then `OnUpdateListener.onCancel()` and
  `onAnimationCancel/End` on animator listeners (no "arrived home" success callbacks).
- Not yet: remote close (back button) merge, swipe during launch (break-launch), recents tap.

## Why 0.3.0 reverse did nothing (device log)

```
10:35:58.149 start swipeHome/ym9 … (gesture)
10:35:58.372 ShellRecents RecentsController.finishInner: toHome=true … reason=requested   ← Pixel finishes the gesture ~220 ms after release
10:35:58.402 ActivityTaskManager START … com.google.android.dialer                        ← the tap is a plain new launch
```
Pixel finishes the recents transition to home long before the window animation ends (the leash keeps
flying on its own until `setCanRelease(true)`), so "keep the gesture alive and resumeLastTask()" is
impossible on stock Pixel. → Abandon Google's gesture state entirely.

## Module v0.4.0 — ColorOS engine registry (interruption core)

`engine/AnimEngine` ports the ColorOS `LauncherAnimEngine` + `AnimationRegistry` idea:
- every open (`AppLaunchHook.Launch`) and close (`RectFSpringAnimHook.Driver`) registers with its app
  package and a live `MotionState` (rect, per-channel velocity, tracking pivot, alpha, corner "iconness");
- a new animation of the opposite kind for the same package calls `takeOver(pkg, kind)`: the running one
  is interrupted and its state becomes the new spring's initial conditions (ColorOS break param);
- if Pixel/Shell already killed it (early finish, merge request), its last state stays inheritable for 160 ms.

Paths covered:
- swipe home → tap icon while flying: new launch transition → open inherits the close (rect + velocity).
- back/remote close → tap icon: same.
- tap icon → back while opening: remote close inherits the open.
Package sources: swipe = `GestureState.getRunningTask().getPackageName()`; remote close =
`RemoteAnimationTarget(mode=CLOSING).taskInfo` captured in `QTM.createWallpaperOpenAnimations` and tagged
on the `RectFSpringAnim` constructor; launch = `$7.val$v.getTag().getTargetPackage()`.
All engine events log as `ENGINE …` (register / unregister / HANDOFF live|recent / no handoff / ended by Pixel).

## v0.4.1 — keep the close alive until it is taken over

Device log of 0.4.0: every handoff was `recent` (107–145 ms old) and preceded by
`close … ended by Pixel via end()`. Source: `AbsSwipeUpHandler.invalidateHandler()` →
`endRunningWindowAnim(false)` → `RectFSpringAnim.end()` as soon as the launcher pauses on the icon tap
(also `onActivityRestartAttempt` → `cancel()`). Honouring `end()` snapped the window into the icon and
released the leash ~110 ms before the launch started from the stale snapshot → visible jump + gap.

Fix (ColorOS behaviour: a close lives until whatever replaces it takes it over): Pixel's end()/cancel()
on a still-moving close is deferred up to 220 ms; the springs keep driving the leash
(`setCanRelease(false)` kept), so the launch performs a **live** handoff from the current rect and
velocity. No takeover in time → Pixel's end() is applied. Handoff starts the open opaque
(Pixel fades the closing window by its own progress curve, not by our alpha channel).

## v0.5.0 — ColorOS gesture lifecycle for reverse-on-tap

0.4.1 log: every tap during swipe-home produced `Pixel cancel()` and no open animation at all. Pixel path:
`InputConsumerProxy` (gesture input consumer still active) → touch-down callback `AbsSwipeUpHandler.lambda$new$3`
→ `endRunningWindowAnim(HOME)` → `RectFSpringAnim.cancel()`; the tap is then forwarded as an icon click →
the system reports `onActivityRestartAttempt` → `AbsSwipeUpHandler.onActivityRestartAttempt` →
`ActivityManagerWrapper.startActivityFromRecents(taskId, null)` — relaunch **without** a remote animation.
Separately `finishCurrentTransitionToHome` finishes the recents transition ~220 ms after release.

ColorOS (`hi7.setAnimation` → `OplusBubbleTextView/OplusFloatingIconView.prepareForRecentAnimReverse(ai7 touch, zh7 click)`,
`IconSurfaceSession.setOnTouchListener/OnClickListener`): the flying icon surface consumes the tap itself,
`zh7` → `tryReverseRecentAnim` → `LauncherAnimEngine.reverseAnimation(ReverseToOpenRequest(source=ICON_CLICK))`
→ on success `GestureState.setEndTarget(LAST_TASK)`; the gesture is alive for the whole spring.

Port:
- `finishCurrentTransitionToHome` deferred while our close spring flies; invoked when it lands.
- `InputConsumerProxy.onInputConsumerMotionEvent`: ACTION_DOWN inside the flying window or its target icon
  (+24 dp) → reverse; the whole touch sequence is consumed (Pixel never cancels, never clicks).
- `RectSpringAnimator.reverse()` → `o7a`, velocity kept; on landing `resumeLastTask()` (finish toHome=false),
  listeners via cancel path.
- Logs: `ENGINE gesture … finish-to-home deferred`, `ENGINE REVERSE-TO-OPEN … from … -> …`, `… done (LAST_TASK)`.

## v0.5.1 — reverse exactly like ColorOS (click-driven, LAST_TASK through the state machine)

0.5.0 log: reverse + `done (LAST_TASK)` worked, but Pixel kept calling `end()` during the reverse and a
second launch "from icon" played right after it (the icon click still reached the launcher and its
launch was queued behind the gesture). 0.5.0 also finished the gesture by hand (direct `resumeLastTask`,
listeners via cancel) while Pixel's state machine still believed the target was HOME.

ColorOS (checked in code):
- touch-down on the armed icon → `ai7.accept` → only `GestureState(we7).o0 = true` ("Down touch for recent anim reverse");
- the **click** → `OplusItemClickHandler` → `OplusBubbleTextView.clickForRecentAnimReverse()` → `zh7.a()` →
  reverse; click consumed;
- success `fi7` → `z74.j(LAST_TASK, false)` = `GestureState.setEndTarget(LAST_TASK, false)`; the gesture then ends
  through the normal path (`onSettledOnEndTarget` → LAST_TASK → `STATE_RESUME_LAST_TASK`). Pixel has the same path.

Port: DOWN on window/icon arms (`downForReverse`) and Pixel's `endRunningWindowAnim` is skipped while armed or
reversing; `ItemClickHandler.startAppShortcutOrInfoActivity` → `onIconClick(pkg)` reverses and consumes;
`setEndTarget(LAST_TASK, false)`; spring lands → listeners' normal `onAnimationEnd` → Pixel resumes the task.
Fallback after 400 ms: `resumeLastTask()` if the recents controller is still alive (logged as WARN).

## v0.5.2 — one animation per task (ColorOS prior-client rule)

0.5.1 log + screenshot: reverse worked, but a new swipe gesture started while the reverse was running
(`register #33 CLOSE … (gesture) (running=2)`); Pixel's end() on the old one was ignored "during reverse",
so two animators wrote the same task leash → double animation, a stuck cropped window strip, ~1 s of no input.
Pixel's post-gesture input consumer is `InputProxyHandlerFactory` → `LauncherInputConsumer` (forwards touches
into the launcher), so the tap itself does not start a gesture.

ColorOS: `x52` (`ClientAnimationRecord`) — a new animation for the same task displaces the prior one
(`priorClientDecide`, `inheritWindowStateFrom`, `setSpringConnectedFromPrior`); its touch-down predicate
`i3.R()` never ends the running window animation.

Port: `AnimEngine.interruptAll(pkg)` on every non-inheriting close start; Pixel end()/cancel() during a reverse
= displaced → stop in place, no LAST_TASK resume; Pixel's `endRunningWindowAnim` is only suppressed when it comes
from the touch-down callback (`AbsSwipeUpHandler.lambda$new$*`), never from `invalidateHandler` /
`onActivityRestartAttempt`.

## v0.5.4 — diagnostics found the real killers of the reverse

0.5.3-diag call chains (single tap during swipe-home):
1. `RectFSpringAnim.end()` at touch-down comes from `ListenerView.onControllerInterceptTouchEvent → handleClose →
   FloatingIconView.fastFinish → LauncherSwipeHandlerV2$3` — any touch while the floating icon flies fast-finishes it.
2. The reverse was killed by `AbsSwipeUpHandler.onInvalidStateReached → reset → invalidateHandler → endRunningWindowAnim`.
   Source: `AbsSwipeUpHandler.mStateListener.onStateTransitionComplete` — when the launcher reaches a state not in
   `endTarget.allowedStates` it calls `recentsController.finish(false)` + `reset()`. With `LAST_TASK` set at reverse
   start, the launcher finishing its NORMAL (home) transition was "invalid" → task resumed instantly mid-flight,
   leash released → window snapped/disappeared. Not a new gesture.

Fix (ColorOS sets LAST_TASK in its reverse-success path and never resets mid-reverse):
- `setEndTarget(LAST_TASK, false)` moved to the moment the reversed spring lands (before Pixel's listeners run);
- `onInvalidStateReached` suppressed while a reverse is in flight;
- `fastFinish` from `FloatingIconView` ignored while the touch is armed for reverse (ColorOS icon surface consumes
  the touch instead of fast-finishing).

## v0.5.5 — reverse completes through Pixel's own state machine

0.5.4 log: full chain works — `ignore fastFinish` → `REVERSE-TO-OPEN` → `icon click … consumed` → `landed, gesture
ends as LAST_TASK` → `reset < AbsSwipeUpHandler.resumeLastTask` (Pixel's state machine resumed the task itself).
But the 400 ms safety net fired anyway (`gesture did not resume by itself`) because Pixel does not null
`mRecentsAnimationController` after `resumeLastTask`, and called `resumeLastTask()` a second time.
ColorOS has no such fallback at all (only the state machine finishes the gesture). Fix: hook `resumeLastTask` to
record that it ran; the fallback only fires if it never did.

## v0.5.6 — setWillFinishToHome(false) on reverse (ColorOS redirectAllRecentsEndTargetTo)

0.5.5 Shell log after a clean launcher-side chain:
`RecentsController.finishInner: toHome=false userLeave=false willFinishToHome=true … Non-transition affecting wct`
→ Shell kept home on top (Pixel set `setWillFinishToHome(true)` when the gesture ended toward HOME,
`AbsSwipeUpHandler` ~l.2334). Symptoms: window vanishes when it reaches full size, swipes/taps on it hit the launcher
(app drawer opens).

ColorOS `fxa.c` = `TaskViewInterruptAnimTouchController.redirectAllRecentsEndTargetTo(target)`:
`GestureState.setEndTarget(target, false)` + launcher state for target + `RecentsAnimationController.o(target.isLauncher)`
(`qz8.o` = setWillFinishToHome) + `we7.o0 = true`.
Port: `RecentsAnimationController.setWillFinishToHome(false)` at reverse start (end target still set on landing).

## v0.5.7 — willFinishToHome follows the window during a reverse

0.5.6: `setWillFinishToHome(false)` was sent, Shell still logged `willFinishToHome=true`. Cause:
`AbsSwipeUpHandler.lambda$setupWindowAnimationToHome$0` (OnUpdateListener on the home spring) calls
`updateSysUiFlags(max(progress, getCurrentShiftValue()))` every frame → `setWillFinishToHome(shift > 0.15 && HOME)`;
the shift at release never changes during the fly-home, so the flag is rewritten to true each frame.
ColorOS `i3.x0(shift)` is the same rule (`qz8.o(shift > 0.15)`) but its shift follows the window, so it drops to
false as the reverse reaches full size. Port: while reversing, `updateSysUiFlags` receives the spring's progress.

## v0.5.8 — gesture shift follows the window; touches during a reverse are swallowed

0.5.7 result: app comes back (`toHome=false willFinishToHome=false`, `Queuing TRANSIT_END_RECENTS_TRANSITION`) but
(a) on landing the window first shrinks then grows to full; (b) a touch during the reverse made Pixel invalidate the
gesture and finish it to HOME (`down touch for reverse` → `invalidateHandler` → `finishInner: toHome=true`).

(a) Pixel's `mCurrentShift` (AnimatedFloat) stays at the release value during the fly-home; after landing the LAST_TASK
path redraws the task at that shift (smaller), then Shell resets it to full. ColorOS keeps the shift in step with the
window (`i3.x0` consumes it per frame). Port: during the reverse, `mCurrentShift.value` is written (no listener
notification) as `releaseShift * (fullW − w)/(fullW − releaseW)`, and 0 on landing.
(b) While a reverse is in flight the whole touch sequence on Pixel's `InputConsumerProxy` is swallowed.

Still open (next): a new swipe during a reverse / during a launch must inherit the running window state
(ColorOS `OplusBaseTouchInteractionService.onInputEvent` → `isInheritForReverseAnim`, `SWIPE_BREAK_LAUNCH`).

## v0.5.9 — touches never kill a running close (like ColorOS / older Pixel)

Pixel (Android 17) has two "any touch kills the fly-home" paths: `InputConsumerProxy` touch-down callback
(`AbsSwipeUpHandler.lambda$new$3 → endRunningWindowAnim`) and `ListenerView → FloatingIconView.fastFinish`.
ColorOS has neither (its touch predicate `i3.R` never ends the window animation). Both are now suppressed for every
running close, not only for a touch armed for reverse; the touch itself still reaches the launcher.
(User: older Pixel builds did not kill the animation on touch either.)

## v0.5.10 — new swipe during a reverse no longer finishes to home

0.5.9 log: the reverse was killed by `TouchInteractionHandler.onInputEvent` (DOWN in the swipe-up region → new
gesture) → `AbsSwipeUpHandler.onConsumerAboutToBeSwitched` → (endTarget HOME is a launcher target) →
`STATE_FINISH_WITH_NO_END + reset()` → `finishInner: toHome=true`.
Pixel: `onConsumerAboutToBeSwitched` with a running recents animation and a **non-launcher** end target calls
`cancelCurrentAnimation()` instead (old handler canceled, recents animation continues for the new gesture).
ColorOS switches the end target at reverse start (`redirectAllRecentsEndTargetTo(LAST_TASK)`).
Port: `setEndTarget(LAST_TASK)` at reverse start (state guard is suppressed during the reverse), and after Pixel's
`onConsumerAboutToBeSwitched` the reversing driver stops in place, handing the window to the new gesture.
Next: seed the new gesture with the window's current state (ColorOS `isInheritForReverseAnim`) to remove the jump.

## v0.5.11 — a tap on the target icon never becomes a new system gesture

0.5.10: swipe during reverse works. New failure: after a couple of cycles a tap on the (hotseat) icon while the window
flew home produced `reset < onConsumerAboutToBeSwitched < OtherActivityInputConsumer < TouchInteractionHandler.onInputEvent`
→ `finishInner toHome=true` and no `icon click`: Pixel's TIS took the touch near the bottom as the start of a new swipe,
reset the running gesture and the new consumer ate the tap (~1 s "no reaction").
ColorOS handles a tap on the flying icon in the icon itself (`ai7`/`bi7` on the icon surface), never as a gesture.
Port: hook `TouchInteractionHandler.onInputEvent`; a DOWN inside the target icon (+24 dp) of a close still flying home
hides that whole touch sequence from TIS; the tap reaches the launcher via the gesture's `InputConsumerProxy` → click → reverse.
Swipes starting elsewhere are unchanged.

## v0.5.12 — reverse from the flying icon surface (ListenerView), not from the hidden icon's click

0.5.11 log, 2nd cycle: `down touch for reverse` → `fastFinish < ListenerView.handleClose < onControllerInterceptTouchEvent`
→ (no `icon click` at all). Pixel's `ListenerView` (overlay while the floating icon flies) intercepts the touch; the
original icon is hidden under the floating copy, so whether a click reaches `ItemClickHandler` is luck.
ColorOS: the reverse click listener lives on the flying icon surface (`IconSurfaceSession.setOnClickListener(ci7)` →
`zh7`), not on the original icon. Port: when `ListenerView → FloatingIconView.fastFinish` arrives for a touch armed
on the window/icon, reverse right there; a later icon click is consumed as "already reversing".

## ✅ Milestone: 0.5.12 confirmed on device

User: "works just like ColorOS". Saved as `releases/ColorOSAnims-0.5.12.apk`. Interruption chain that works:
open (o7a) ↔ swipe-home (ym9) ↔ tap on flying window/icon → reverse (ListenerView touch, ColorOS icon-surface click) →
LAST_TASK + setWillFinishToHome(false) + shift follows window → Pixel's own state machine resumes the task;
new swipe during reverse → handed to the new gesture; touches never kill a running close.

## v0.6.0 — launcher content (other icons) scale & alpha, ColorOS style

ColorOS `LauncherContentAnimManager.startLauncherContentAnim` (`kn5`, ~l.470): the launcher DragLayer (or Workspace)
gets one spring for scale and alpha (`AnimationImpl.h(bf)` / `.e(bf)`, `h8a` stiffness/damping):
- spring = `kn5.a(type)`: phone tables `o7a.z` (open 420/1.0), `n7a.z` (remote close 300/1.0 | 200/1.0),
  `ym9.z` (swipe home 300/1.0 | 200/1.0); stiffness / durationScale²;
- target scale `zqb.g(type).b` = 0.9 on phones (0.94 / 0.96 on some devices);
- open: scale 1 → 0.9, alpha 1 → 0; close: scale 0.9 → 1, alpha 0 → 1 (+ icon blur, wallpaper "app_exit" zoom — not ported yet).

Pixel: open = `QuickstepTransitionManager.getLauncherContentAnimator(delay, isAppOpening, …)` (Workspace + Hotseat/QSB
→ `workspaceContentScale`, 350 ms DECELERATE_1_5, no fade); close = `ScalingWorkspaceRevealAnim` (PendingAnimation 1000 ms,
scale 0.85 → 1 on a PathInterpolator, alpha in the first 20 %, blur).

Port (`ContentAnimHook` + `SpringInterpolator`): ColorOS content springs are critically damped and start at rest, so their
normalised motion is a fixed curve → sampled once into an Interpolator, duration = time to rest (open 468 ms, close 552 ms).
Pixel's own animators are re-targeted in place (values / duration / interpolator); open additionally fades Workspace + Hotseat
to 0 and restores alpha in Pixel's reset runnable. DragLayer is not scaled (Pixel's floating icon lives in it; ColorOS draws
its icon on a separate surface), so pivots stay per view (hotseat scales around its own center — differs slightly from ColorOS).

## v0.6.1 — launcher content: own engine instead of re-targeting Pixel's animators

0.6.0 (re-targeting Pixel's `getLauncherContentAnimator` / `ScalingWorkspaceRevealAnim` animators) had no visible
effect on device: Workspace/Hotseat scale & alpha have several Pixel writers (state machine applies, `mHomeAnim`
state animation, reveal anim, content animator). Same lesson as the window: own the motion.

`engine/ContentEngine` = port of ColorOS `AnimationImpl` springs driven by `startLauncherContentAnim`:
- two retargetable springs (scale, alpha), Choreographer-driven, value + velocity kept on retarget;
- open/reverse → scale 0.9, alpha 0 (420/1.0); close → scale 1, alpha 1 (300/1.0); close starts from 0.9/0 when idle;
- writes: Workspace + Hotseat `setScaleX/Y` with pivot at the screen center, alpha via `View.setTransitionAlpha`
  (separate channel, multiplied with Pixel's alpha → no fight);
- after a launch / reverse lands the content is silently reset behind the app (never left hidden).
Pixel writers muted: content animator set replaced by an empty one (its reset runnable kept); reveal anim's
Workspace/Hotseat scale/alpha ObjectAnimators retargeted to a detached dummy view. Launcher captured in `Launcher.onCreate`.
Triggers: launch start → open; close start → close; reverse start → open; launch done / reverse landed → settle.
Logs: `CONTENT …`.

## v0.6.2 — don't mute Pixel's reveal alpha (it owns visibility)

0.6.1 on device: content engine ran (`CONTENT launch … / close … / back to normal`), but after an open the hotseat + search
bar were gone. `ScalingWorkspaceRevealAnim` sets `hotseat.setAlpha(0)` and restores it with `PendingAnimation.setViewAlpha`,
which also toggles VISIBLE/INVISIBLE; muting that animator (and an interrupted reveal skipping its end listener) left the
hotseat alpha 0 / INVISIBLE. Our alpha is `View.transitionAlpha` (multiplied with Pixel's), so only Pixel's scale animators
are muted now.

## v0.6.3 — gesture-bar touch during fly-home, recents strip during reverse

1. Touching the gesture bar while the window flies home made it "arrive instantly": TIS starts a new gesture →
   old handler `onConsumerAboutToBeSwitched` → reset → `end()` → (after the 220 ms takeover wait) snap to the icon.
   ColorOS: the new gesture inherits the running spring (`x52.inheritWindowStateFrom(prior)` + `setSpringConnectedFromPrior`,
   `aa7.onInputEvent` continuePreviousGesture; `we7.g0..k0` are only flags). Port (step 1): TIS DOWN while a close flies is
   held; UP before 8 dp slop = tap → dropped, window keeps flying; past the slop the held DOWN is replayed with the
   ORIGIN invoker and the swipe becomes a new Pixel gesture, while our close stops in place (no snap).
   Still TODO: seed the new gesture with the in-flight window (finger-driven spring like ColorOS).
2. Neighbour task visible during a reverse: `GestureEndTarget.LAST_TASK.recentsAttachedToAppWindow = true` (HOME false),
   so `maybeUpdateRecentsAttachedState` slid the recents strip next to the reversing window. Skipped while reversing.

## v0.6.4 — quick switch disabled (user request)

0.6.3 log: reverse start rects drifted right past the screen edge (`[1130,352][2052,2404]` on a 1344-wide screen):
Pixel's quick switch scrolls the whole recents strip with the window during any gesture, showing the neighbour app.
User doesn't use quick switch → disabled: `AbsSwipeUpHandler.getRecentsViewDispatcher` → no-op consumer (no strip scroll
from horizontal motion), `linkRecentsViewScroll` skipped (window not tied to strip scroll), `calculateEndTarget*`
NEW_TASK → LAST_TASK. Gesture-bar swipe catching a flying window (ColorOS finger-driven spring) still TODO.

## v0.6.5 — content springs vote for a high refresh rate

0.6.4: quick switch off confirmed (reverse start rects no longer drift sideways). User: content scale springs look 60 fps.
ColorOS: `FrameRateInterceptor` is empty in this build, `AnimBoostInterceptor` only calls the vendor booster
(`LauncherBooster` "OSENSE_ACTION_LAUNCHER_OPEN/CLOSE_APP_ANIMATION"); the refresh rate comes from their system.
Pixel (Android 15+ frame-rate voting): Workspace + Hotseat now `setRequestedFrameRate(REQUESTED_FRAME_RATE_CATEGORY_HIGH)`
while the content springs run, `…_DEFAULT` after.

Next (ColorOS bridge, `gesture/c.applyScrollAndTransform`): when a new gesture starts while a close/reverse spring is
running (`isRectFSpringAnimRunning`), seed the new gesture's TaskViewSimulator from the spring's current rect + shift.

## v0.6.6 — restore linkRecentsViewScroll (frame-synced window transforms)

User: after disabling quick switch the window scale steps like 60 fps on fast open/close. `AbsSwipeUpHandler.linkRecentsViewScroll`
also installs a `SurfaceTransactionApplier` on the remote target handles (window transforms applied in sync with the
RecentsView frame) — skipping it dropped that sync. Quick switch stays off through the no-op `getRecentsViewDispatcher`
(no strip scroll → nothing to follow) and the NEW_TASK → LAST_TASK end-target mapping.

## v0.7.0 — SWIPE_BREAK_LAUNCH: a new swipe catches an opening / reversing window

0.6.6 confirmed smooth. Bridge "catch the flying window", read from ColorOS first:

| step | ColorOS | Pixel counterpart (ours) |
|---|---|---|
| start | recents-animation start runnable `t77` → `gesture/c.n1()` = registry `ck.g()` (running anims that are *open or reversed*) → `SwipeBreakLaunchAnimRunner` / `SwipeBreakLaunchAnimCreator` → `x52.connectFromPriorAnimIfNeeded` → `nj2.g()` (copyNextAnimState: new spring from the old rect + per-channel velocity, alpha forced to 1 `t0.x = 1`) | `AbsSwipeUpHandler.onRecentsAnimationStart` → `AnimEngine.takeOver(pkg, CLOSE)` (running `Launch`), or the state a reversing close offered when this gesture's consumer switch displaced it |
| spring | `AnimationType.SWIPE_BREAK_LAUNCH` → preset `p7a`: every channel 400 / 1.0 (radius `t`, alpha `v` too), rotate 550, no delay | `SpringPreset.SWIPE_BREAK` |
| every frame | `gesture/c.applyScrollAndTransform`: if the break spring runs, `RectF b = gza.b()` (TaskViewSimulator rect) → `nj2.G(rect)` = retarget only; the surface is drawn from the spring (`SwipeBreakLaunchAnimCreator$…$3.onUpdate`) | `TaskViewSimulator.onBuildTargetParams`: after Pixel built its matrix, `getCurrentRect()` → `RectSpringAnimator.follow()`, then crop (spring aspect, centered) + `setRectToRect(crop, springRect)` replace Pixel's matrix/crop. Our own frames re-run `TaskViewSimulator.apply` so the window keeps moving while the finger rests |
| release HOME | release animation connects from the break spring (`connectFromPriorAnimIfNeeded`) | `startDriver` → `SwipeBreakHook.claim(handler)` → close spring `startFrom(breakState, …, SWIPE_TO_HOME)` |
| release LAST_TASK / RECENTS | gesture end anim lands with the spring | `onSettledOnEndTarget` deferred until the break spring rests (max 450 ms); content: back-to-app → `settleBehindApp`, recents → `close` |

Not a break (checked): a swipe while a window flies **home** — `onConsumerAboutToBeSwitched` has
`maybeContinueAnim = … && !endTarget.isLauncher`, and `OplusResetGestureInputConsumer` (`gq7`) finishes the previous
recents animation to home on DOWN when its end target is HOME. Same as Pixel's reset → finish-to-home, kept.

## v0.7.1 — break target relative to the caught window

0.7.0 log (tap-icon / swipe / tap / swipe loop on the dialer): every break lasted ~120 ms and released to home from
an almost full-screen rect (`[33,103][1294,2884]`) while Pixel's own finger rect was `[180,308][1162,2494]`. The
close then had ~100 ms before the next icon tap reversed it — the user saw only the open spring going back and forth.
Cause: Pixel's TaskViewSimulator rect at shift 0 is the full window, so the break spring first chased full screen
(plus the open's outward velocity). ColorOS uses the raw TVS rect (`gza.b()` = `r` mapped by `x`, no offset). Here,
while the finger is down (`GestureState.getEndTarget() == null`), the TVS rect is mapped by gesture-start-rect →
caught-rect, so the window shrinks with the finger from where it was caught; once an end target is chosen the raw rect
is the target again (back to app → full window, overview → card).

## v0.7.2 — caught window released home flies with the finger's fling

0.7.1 log: the user's loop is tap icon (reverse, correct) → short swipe (~110 ms) → tap → … Each swipe caught the
reversing window near full size with outward velocity (`w+2685`), the break spring barely moved in 110 ms and the
close started from ~`[29,415][1190,2803]` with the break's lagging velocity — visually the open spring going back and
forth, no ym9 flight. ColorOS inherits the break spring's velocity too (`nj2.g` inheritVelocity), but its break follows
the raw gesture rect from the first frame; ours lags. Release to home now keeps the break **position** (no jump) and
takes the **finger fling** for the close velocity, exactly like a normal swipe home (`RectSpringAnimator.start`
velocity mapping). Close log line now prints `fling=` and the inherited state.

## v0.7.3 — ColorOS release velocity (F1) for every swipe-home spring; break target raw again

User asked to drop the 0.7.1/0.7.2 workarounds and do it exactly like ColorOS. Findings:
- ColorOS drag curve is the same Launcher3 structure as Pixel: `gesture/c.G0(displacement)` = displacement /
  transitionDragLength with DEACCEL pull-back (Pixel `updateDisplacement`), `n97.a` = `addAppToOverviewAnim`
  (fullScreenProgress 1→0, recentsViewScale), `gza.i` ≈ `TaskViewSimulator.apply`. At shift 0 both give the full
  window, so the break target is the raw gesture rect on ColorOS too → 0.7.1 catch mapping reverted.
- The real difference was the release: `SwipeToHomeAnimCreator` takes the position from
  `connectFromPriorAnimIfNeeded` (break spring) and then **`cVar2.F1(spring, velocityPxPerMs)` → `nj2.C(...)`
  overwrites the velocity** with the finger fling mapped through `VelocityParams` (`etb`, phone = `ym9.B..G`):
  - `k = target.centerY / screenHeight` (`nj2.k`)
  - x = clamp(vx · lerp(0.4, 0.6, k), lerp(9, 10, k)) px/ms
  - yBase = clamp(vy · lerp(0.2, 0.6, k), lerp(6, 10, k)); y = yBase · lerp(0.2, 0.3, k)
  - width = clamp(yBase · lerp(1.3, 1.5, 1 − k), 10)
  - ratio = `nj2.o`: |Δaspect| · |width·1000 / Δwidth| capped 5, /1000, sign of width
  - `nj2.C` ×1000 → per second; `hw2.r` = lerp with fallback to the upper bound, `hw2.z` = clamp |v|.
  Ported as `physics/FlingVelocity`, used for **all** gesture closes (fresh swipe and caught window). Remote close
  (back) unchanged. Note this also changes the plain swipe-home feel: far less upward y velocity, faster shrink.

## v0.7.4 — reversing window takes touches (ColorOS disableInputConsumer)

0.7.3 touch log:
- normal launch: a tap at 50 ms → `InputDispatcher: No new touched window at (778,1740)`. Input regions follow the
  leash transform (SurfaceFlinger window infos), so during an open the app only gets touches inside its current rect —
  same on ColorOS (it only hands *key* events over at a progress threshold: `LauncherAnimationRunner.b` →
  `setInterceptKeyEventEnabled(false, …)`, an oplus system API).
- reverse: every touch went to `recents_animation_input_consumer` → our proxy swallowed it until the spring landed and
  Pixel resumed the task (~500 ms dead window).
ColorOS `zh7` (click reverse, `tryReverseRecentAnim`) calls `qz8.f()` → `cv0(5)` → `r49.u(…, false,
"disableInputConsumer")` → `IRecentsAnimationController.setInputConsumerEnabled(false)`. Ported in `tryReverse()`
(off the UI thread, like Pixel's `enableInputConsumer`). AOSP keeps focus on the transient-hide task while the recents
transition plays (`TransitionController.shouldKeepFocus`), so the touch reaches the app. A new gesture re-enables the
consumer through Pixel's own `startInterceptingTouchesForGesture`.
Pixel counterpart of ColorOS `OplusResetGestureInputConsumer` (`gq7`): `ResetGestureInputConsumer` →
`finishRunningRecentsAnimation`.

## v0.8.0 — parallel launch while a close flies; reverse really takes touches

0.7.4 log:
- reverse: `recents input consumer disabled` logged but touches still hit `recents_animation_input_consumer`. AOSP Shell
  `RecentsController.setInputConsumerEnabled(false)` does nothing (true only moves focus to recents); the consumer is the
  launcher's own window (`InputConsumerController.getRecentsAnimationInputConsumer()`, registered once in
  `TouchInteractionHandler.onUserUnlocked`). Now `tryReverse()` unregisters it (via the handler's
  `InputConsumerProxy.mInputConsumerController`) and the driver re-registers it on end / displacement.
- tap on another icon while a close flies: click → `START` → Shell merges the OPEN into the recents transition
  (`Transition was merged: (#519) into (#518)`) → Pixel `AbsSwipeUpHandler.onTasksAppeared` → task not started by the
  gesture → `onInvalidTasksAppeared` → `finish(toHome=false)` at once: B pops up unanimated, A vanishes.
ColorOS (`gesture/c` task-appeared path, ~l.15040): shows the appeared leash (alpha 0, layer above the closing app),
`setEndTarget`, `qz8.f()` (input consumer off), then `startParallelOpenAnim(targets, …, finishCallback)` — B opens with
the normal launch animation while A keeps flying. Ported as `ParallelOpenHook`: `onTasksAppeared` while our close flies
home and the appeared package matches a fresh icon click → B's leash is driven by the open spring (`o7a`) from the
clicked icon (crop to the rect's aspect + scale/position + corner radius + alpha, public SurfaceControl API); A's
deferred `finishCurrentTransitionToHome` is held; when B lands Pixel's original `onTasksAppeared` runs (ORIGIN invoker)
and finishes the recents animation to B.

## v0.8.1 — a swipe during a parallel launch catches it

0.8.0: reverse touches confirmed working. Parallel launch "very strange": the user swipes again ~250 ms after tapping
B; the new gesture makes Pixel reset the old handler and finish the recents animation (`NOT_RUNNING` ~40 ms after
"finish-to-home held"), while our spring kept writing B's leash and the next gesture drew B from scratch (no catch,
leftover crop/scale/alpha). ColorOS: the parallel open is a launch animation (`startParallelOpenAnim` → open record in
the registry), so a new swipe breaks it like any launch (`ck.g()` → SWIPE_BREAK_LAUNCH). Now the parallel open registers
in `AnimEngine` as an OPEN handle: `SwipeBreakHook` takes it over at the next gesture's `onRecentsAnimationStart`
(spring state handed on, alpha restored to 1, gesture TVS draws from then on). If the recents animation ends under it,
it keeps drawing B until it lands and then skips Pixel's (already done) finish.

## v0.8.2 — a swipe during a parallel launch acts on the launching app

0.8.1 log: the swipe during B's parallel open arrives while A's recents animation (end target HOME) still runs, so
Pixel's TIS picks the launcher input consumer (`previous gesture is still animating to launcher`) — the swipe is spent
on home and only the next swipe catches B ("can't minimize until it's fully open").
ColorOS `gesture/c` onTasksAppeared (~l.13955–14160): for a task appearing during a HOME gesture
(`multiInterruptionHandle`) it sets the end target to LAST_TASK and `z74.n(taskId)` (last started task = B), so the next
swipe continues the same recents animation on B. Not portable 1:1: Pixel never adds appeared targets to the recents
targets (`RecentsAnimationCallbacks.onTasksAppeared` only notifies), the next handler's TaskViewSimulator would draw A.
Equivalent here: when a gesture-bar swipe passes the slop during a parallel launch, the recents animation is finished to
B right away (Pixel's own `onTasksAppeared` → `onInvalidTasksAppeared` → `finish(false)`), the touch stream is buffered
until `onRecentsAnimationFinished` (≤250 ms) and then replayed to TIS (ORIGIN invoker). B is then a normal launching app
still drawn by its spring, and the new gesture catches it through the engine (SWIPE_BREAK).

## v0.8.3 — parallel launch caught by the next swipe, ColorOS way (no early finish)

User: no crutches (0.8.2 finished the recents animation early and buffered the swipe). Ported the ColorOS
`multiInterruptionHandle` path instead (`gesture/c` onTasksAppeared ~l.13955–14160):
- old gesture → end target LAST_TASK (`z74.j(LAST_TASK, false)`) and its task becomes the appeared app B (`z74.n(taskId)`):
  Pixel `GestureState.setEndTarget` + `updateRunningTask(new CachedTaskInfo([B, …]))`. Pixel's
  `TouchInteractionHandler.createGestureState` gives a gesture continuing a running recents animation the previous
  gesture's running task, so the next swipe is on B; with a non-launcher end target TIS no longer picks the launcher
  consumer and `onConsumerAboutToBeSwitched` cancels instead of finishing (same path as a swipe during a reverse);
- `setWillFinishToHome(false)`; `updateSysUiFlags` fed 0 while the parallel launch owns the animation;
  `onInvalidStateReached` / `maybeUpdateRecentsAttachedState` suppressed (as during a reverse);
- B joins the recents targets for the continuing gesture (ColorOS merges appeared targets): at the consumer switch a new
  `RecentsAnimationTargets` (old apps + B with the closing target mode, shared release checks) replaces
  `TaskAnimationManager.mTargets`. A new object so the old gesture's window animation (own targets object) never draws B;
- A is not interrupted: Pixel's end/cancel of A's window animation is ignored, A lands on its own; its handler's deferred
  `finishCurrentTransitionToHome` stays held for good (the animation belongs to the new gesture);
- the new gesture's `onRecentsAnimationStart` takes B's parallel spring through the engine (SWIPE_BREAK).
Removed 0.8.2's early finish + touch replay.

## v0.8.4 — continuing gesture owns only the appeared app

0.8.3 log: retarget → merge → SWIPE-BREAK chain worked, but the merged targets held A and B, so Pixel built two remote
target handles: during the drag the new TaskViewSimulator also transformed A (already flying on its own spring) and on
release `createWindowAnimationToHome` made two RectFSpringAnims (B inherited, plus `CLOSE null` for A) — two drivers on
A's leash. Also A's retired handler reached `onSettledOnEndTarget(LAST_TASK)` → `resumeLastTask` on the shared
controller. Now the continuing gesture's targets are the non-app-mode targets (home/recents) + B only; A stays with its
old gesture's window animation. `resumeLastTask` is skipped for retired handlers.
Seen separately (not parallel): swipe during a normal launch, recents #1539 merged into the QuickstepLaunch remote then
ended 17 ms later by a `TaskFragmentComponent` CLOSE merge → handler invalidated. Pixel/Shell side, left for later.

## v0.9.0 — first SystemUI (WM Shell) hook: finish-to-home after a merged launch

Pixel SystemUIGoogle decompiled (`dec/sysui`, `mergeAnimation` re-decompiled with `--show-bad-code`).
`RecentsTransitionHandler.mergeAnimation`: an OPEN during recents is merged — `TransitionUtil.newTarget` gives the
appeared task a fresh leash above the others, it goes to `mOpeningTasks`, the launcher gets `onTasksAppeared`, and
`mState = true`. `RecentsController.finishInner(toHome, …)`: `z5 = !toHome && !mWillFinishToHome && pausing && !mState`
(return to pausing+opening tasks); `toHome && mOpeningSeparateHome` → reorder home; else → `cleanUpTasksOnFinish` only.
So after a merged launch a finish-to-home never reorders home above B (B was moved to top by its launch): 0.8.4 log
shows the next swipe landing on the dialer right after it was "closed home" — the "previous app opens" symptom.
ColorOS passes B its own finish callback (`startParallelOpenAnim(…, IRemoteTransitionFinishedCallback)`), so B never
depends on the recents finish there.
Fix (`shell/RecentsFinishHook`, scope `com.android.systemui`): during `finishInner(toHome=true)`, if `mState` and
`mOpeningTasks` non-empty, `cleanUpTasksOnFinish` additionally reorders `mRecentsTask` (home) to the top and hides the
merged app surfaces — the same thing Shell's own `mOpeningSeparateHome` branch does.

## v0.9.1 — reverse hitbox = the target icon (ColorOS), not the flying window

0.9.0 log: Shell finish fix fires on every merged-launch cycle; no "previous app" anymore. One cycle broke by Shell
design: a launch while an earlier instant launch still sat on track 1 → `finish-for-sync … via a SLEEP proxy` (Shell
force-finishes every running transition, no parallel). Left as is.
User: "the window's hitbox feels huge". ColorOS installs the reverse listeners (`ai7` touch, `zh7` click) on the
original icon the window flies into: `hi7` → `IconSurfaceSession.prepareForRecentAnimReverse` →
`OplusFloatingIconView.prepareForRecentAnimReverse` → `mOriginalIcon` (`OplusBubbleTextView` / folder / card). Since
0.5.12 we armed the reverse for a touch anywhere on the flying window (+24 dp) — early in the flight that is almost the
whole screen. Now only the target icon rect (+24 dp) arms it; Pixel's `ListenerView.onControllerInterceptTouchEvent`
returns false, so other touches reach what is under the finger (another icon → launch → parallel open).

## v0.9.2 — reverse hitbox and trigger 1:1 with ColorOS

User (0.9.1): a tap 1.5 rows above the icon still reversed. ColorOS: the reverse listeners live on the original icon
view (`OplusBubbleTextView` — icon + label + padding), `ai7` only marks the DOWN (`we7.o0 = true`), the reverse runs from
the click listener `zh7` (UP on the same view). Now: on every DOWN the original icon view is looked up live in Pixel's
Hotseat/Workspace (view whose tag's target package is the closing app, nearest to the animation target; fallback the
target rect) and its exact on-screen bounds are the hitbox; DOWN inside arms, a MOVE past the touch slop / CANCEL
disarms, UP inside → reverse. Pixel's `ListenerView` fast-finish no longer reverses. Logs: `original icon of …`,
`down on the original icon … armed`, `click on the original icon … -> reverse`.

## v0.10.0 — ColorOS icon blur, wallpaper zoom springs, close corner radius from its channel

0.9.2 confirmed (after a reboot — LSPosed had kept the old module dex in memory; module now logs its version on start).
ColorOS, read first:
- **Icon blur** — `kn5.h(open, …, k, ζ)` animates the depth controller's icon blur 0→1 (open) / 1→0 (close) with
  `kn5.b(type)` = `zqb.g(type)`, i.e. the same spring as the content scale/alpha (o7a.z 420/1.0, ym9.z/n7a.z 300/1.0).
  `WorkSpaceScrimView.setIconBlur(p)`: radius = (Kawase ? 260 : 80) · p · factor (factor 0.1→0.2 over p 0..0.01,
  0.2→1 over 0.01..0.02, then 1), applied as a RenderEffect (Kawase r/3.25 ≈ gaussian 80). Ported in `ContentEngine`
  as a third spring + `View.setRenderEffect(createBlurEffect)` on Workspace and Hotseat.
- **Wallpaper zoom** — `OplusDepthController.startWallpaperAnimation` → `sendWallpaperCommand("oplus.wallpaper.animation")`:
  `app_launch` scale 1.0→1.2 spring 50/1.0, `app_exit` 1.2→1.0 spring 40/1.0, pivot center. Pixel: `BaseDepthControllerImpl
  .applyDepthAndBlur` → `WallpaperManager.setWallpaperZoomOut(token, max(depth, zoomOnly))` (0..1, the framework maps it
  to the wallpaper's max scale). Ported as a spring on the zoom value (open → 1 at 50, close → 0 at 40); while the
  engine owns it, Pixel's `setWallpaperZoomOut` calls get the engine value.
- **No wallpaper blur** in those transitions on ColorOS (the icon blur replaces it): Pixel's `mapDepthToBlur` returns 0
  while the content engine runs an app transition.
- **Corner radius** — ColorOS `nj2` has a radius channel (400/1.0 in o7a/ym9/n7a); Pixel's `SpringAnimationRunner` maps
  radius from the width progress (`mapRange(progress, mStartRadius, mEndRadius)`). The close now feeds Pixel the radius
  channel (both ends set to `lerp(start, end, iconness)` before each update). Open already used it. Not portable:
  ColorOS smooth (superellipse) corners / `SmoothRoundedManager` weights — SurfaceControl only has circular radii.

## v0.10.1 — keep Pixel's wallpaper blur

0.10.0 log: Pixel's depth blur (90 px on the launcher window = the wallpaper blur behind apps, used by the user's Pixel
Launcher Evolved setup) was forced to 0 for the whole close (`Applying blur: 0` every frame). Hook removed — the user
keeps that blur. Content engine open/close/reverse/break all fired with blur + zoom; no errors. Visibility note: during
an open the icons fade out (alpha → 0) on the same spring as the blur, and the wallpaper is covered by the growing app,
so both effects mostly read on the close.

## v0.11.0 — polish: audit against ColorOS, Google curves out of the transitions

0.10.1 confirmed on device (after a reboot). Full audit of the module against the decompiled OplusLauncher, looking for
anything still driven by Pixel logic instead of the ColorOS engine:

- **Window alpha** — ColorOS never fades an app window by time or by an interpolator. Every icon transition listener
  sets `surfaceParams.b = nf8.a(surfaceParams, opening, targetAlpha)`: a linear window over the spring progress
  (`hj2`: `z0 = getValidProgress(width, start, target)` bounded 0..1) — open `o7a.x` {0.2, 0.5} on `p`, swipe home
  `ym9.H` {0.3, 0.6} and remote close `n7a.x` {0.1, 0.4} on `1 − p`. The spring's alpha channel (`f4`) is used only for
  widgets (`pow(f4, 1.4)` / `pow(f4, 1.6)`) and icon-extended surfaces. Pixel used `HomeAnimationFactory.getWindowAlpha`
  (ACCELERATE_1_5 up to `mAlphaEndProgress`), the same inline in `remoteanimations.SpringAnimRunner`, and the open's
  `mIconAlpha` (LINEAR 25..75 ms of the 500 ms timeline, window = 1 − icon); our open used the alpha channel.
  Now `WindowAlpha` (nf8.a port) feeds all of them: `AlphaHook` overrides `getWindowAlpha`, the closing leash's
  `SurfaceProperties.setAlpha` inside `SpringAnimRunner`, and the open's `mIconAlpha` prop — only around our own frame
  dispatch (thread-local).
- **Icon alpha** — `ko4.f` (re-decompiled with `--show-bad-code`): the icon surface is opaque (1) under the window;
  only an open continued from a break param (`ch7`: `y2c.m`) hides it once the window is > 15 % opaque. Pixel fades
  the floating icon in by `clampToProgress(LINEAR, p, 0, 0.9)` (close) / out with the window (open). `AlphaHook`
  overrides `FloatingIconView.update`'s alpha during our frames. Layering checked: Shell keeps the app above the
  launcher in both open and close transitions, so the floating icon is under the window like the ColorOS icon surface.
- **No-icon swipe home** — ColorOS (`homeAnimationFactory.e()` false): window alpha = 1 − progress; kept for Pixel's
  non-icon factory.
- **Reverse keeps the close's alpha** — ColorOS `ej2` reverseToOpen reuses the same `nj2` and listener: `A0 = z0`,
  `D0 = true`, progress remapped A0 → 0 over current → full rect. So a reversed close keeps fading by the close window;
  an open taking over a remote close, or a back taking over an opening window, continues the interrupted animation's
  window on the remapped progress (`WindowAlpha.reversedProgress`; `MotionState.preset/progress`).
- **Remote close corner radius** — `SpringAnimRunner` mapped `mapRange(progress, startRadius, endRadius)`; now fed the
  radius channel like the swipe-home runner (both ends collapsed onto `lerp(start, end, iconness)`).
- **copyNextAnimState** (`nj2.g`) — the next animation inherits all seven channels' value and velocity, evaluated one
  frame ahead (`k8a.a(RefreshRateTracker.getSingleFrameMs)`). We now carry the radius and alpha velocities and
  predict one measured frame ahead (`Spring.predict`).
- **Rest thresholds** — `nj2` minimum visible changes: centerX 0.1, rectY 1, width 1, radio 0.005, alpha 0.05,
  rotate 0.05 (radius 1 px; ours is 0..1 iconness, kept at 0.002). The alpha start delay applies in both directions
  (`k8a.h = mAlphaStartDelay`).
- **Tracking ratio** — `nf8.g`: `mapToRange(icon.top, firstScreenTop, hotseatBottom − 200, 0, 0.5)` from
  `WorkspaceBoundsQueryUtil` (first page top, hotseat bottom). Was approximated from the display height; now read from
  the launcher's layout (transform-free, so the content scale does not skew it).
- **Stack-trace heuristics removed** — gesture vs remote close is decided by the creating handler
  (`createWindowAnimationToHome`) only; Pixel's touch-down callback is recognised by hooking
  `InputConsumerProxy.initInputConsumerIfNeeded(true)` (where it runs), the floating icon fast-finish by hooking
  `FloatingIconView.fastFinish`, instead of walking the call stack on every call.
- **Removed** — the reverse `resumeLastTask` safety net (never fired in any device log: Pixel's state machine resumes
  by itself), the unused window-hit test, all DIAG logs and call-chain dumps.
- **Kept, by design** — `TAKEOVER_WINDOW_MS` (Pixel ends a remote close before the launch that replaces it starts;
  ColorOS merges them — 49 of 60 logged cases were taken over in that window), the engine's 160 ms grace snapshot,
  the swipe-break settle guard (450 ms, never hit), the 1.5 s click freshness for parallel launches.
- Version line also logged on `Launcher.onCreate` (`… launcher attached`): the `onPackageReady` line often only
  reaches the LSPosed journal, not logcat.

## v0.11.1 — gesture-bar touches never reach the launcher during fly-home

0.11.0 device log: "all apps opens instead of the animation" = a gesture-bar swipe while a window flew home (both times
during a parallel launch). The touch reaches TouchInteractionHandler (held and replayed as a new gesture) **and** the
launcher through the recents `InputConsumerProxy` (`InputProxyHandlerFactory` → `LauncherInputConsumer`); when the
system gesture does not pilfer it, the launcher reads a swipe up on the workspace → ALL_APPS (`targetState: AllApps`
15 ms after `gesture-bar swipe during fly-home`). ColorOS never hands nav-bar touches to the launcher. The proxy now
swallows a touch sequence that starts in the gesture bar (`navigation_bar_gesture_height`) while a close flies home.
The broken drawer blur in that log was this accidental all-apps opening on top of a running transition.

Other findings: "animation skips" during very fast open → swipe = Shell `Don't know how to merge this transition`
→ `onRecentsAnimationCanceled` (Shell limit, unchanged). The engine registry leaked launch handles whose animator was
cancelled before it ran (dozens of `DISPLACE OPEN` at once); handles inactive for 2 s are now dropped on register.

## v0.12.0 — configurable engine (groundwork for the animation editor)

Every number the engine animates with now comes from one immutable `config.AnimConfig`, swapped live from LSPosed
remote preferences (`getRemotePreferences("anim")`, key `config`, JSON) by `ConfigStore`. Animations read their scene
once at start; a change applies from the next animation, no restart.

- **Scenes** (`AnimConfig.Scene`): open, swipeHome, remoteClose, reverse, swipeBreak, parallelOpen. Reverse and
  parallel open used the open preset; they are separate scenes now (defaults = o7a).
- **Channels per scene** (`SpringPreset.Channel`): the 7 window channels of `nj2` + 4 launcher channels — content
  scale, content alpha, icon blur, wallpaper zoom. ColorOS drives scale/alpha/blur with one spring (`kn5.a` →
  `o7a.z` / `ym9.z` / `n7a.z`, phone path; `zqb.g` `.y` is the fi.b()/tablet path, `zqb.e` `.A` another surface);
  they share defaults but can be split. Each channel: stiffness, damping, start delay, rest threshold.
- **Window / icon alpha modes**: PROGRESS (nf8.a, default), CHANNEL (the alpha spring, ColorOS widget path), OPAQUE;
  icon OPAQUE (ko4.f, default) or FOLLOW_WINDOW (Pixel-like see-through).
- **Fling** (etb VelocityParams), **content** (hidden scale 0.9, alpha 0, blur 80 px, wallpaper zoom amount),
  **behaviour** switches (reverse on tap, swipe break, parallel launch, quick switch off, content engine, icon blur,
  wallpaper zoom), **tuning** macros for the simple tab (speed: stiffness × s², delays ÷ s; bounce: position-channel
  damping × (1 − 0.35·b)).
- **Profiles**: `ColorOS` = speed level 0, `ColorOS (gentle)` = `sSpeedLevel` 1, both read from the im4 tables
  (getter map: m→centerX, o→Y, g→width, n→ratio, l→radius, d→alpha, b→rotate, c→alpha delay; p7a: d→v alpha
  400/1.0, delay 0). Level 1 is slower, not faster (ym9 200→120, n7a 250→160, alpha delay 20→140).
- JSON overlays a base profile (missing fields kept) and clamps every number. JVM unit tests
  (`AnimConfigTest`) pin level 0 to the presets shipped before, level 1, round trip, overlay, clamping, macros.

## v0.13.0 — animation editor app

The module APK now has an editor activity (launcher icon + LSPosed `MODULE_SETTINGS`), Jetpack Compose + Material 3
(dynamic colour). `io.github.libxposed:service:102.0.0` (needs compileSdk 37) gives the app an `XposedService`;
`ConfigRepository` writes the config JSON to remote preferences `anim/config` (debounced 120 ms) plus a local copy,
and the hook's `ConfigStore` listener swaps the config live. Compose BOM 2026.06.01 (Compose 1.11) — 1.12 needs
AGP 9.1. Release builds use R8 with the whole module package kept (LSPosed loads the hooks by name).

- Simple tab: profile (ColorOS / gentle), speed + bounce macros, content amounts, behaviour switches, JSON
  export/import via clipboard, reset.
- Advanced tab: scene chips; side-by-side preview (`PreviewSim` evaluates `RectSpringModel`, `Spring`,
  `WindowAlpha`, `FlingVelocity` by time for the profile and for the edited config on one clock); window alpha mode +
  window range, icon alpha mode; 11 channel cards (stiffness log slider, damping, delay, rest threshold, reset);
  fling card on the swipe-home scene; reset scene.

## v0.13.1 — workspace blur ownership, editor preview fixes

0.13.0 log: editor → launcher config works live (`CONFIG changed: … speed 0.5` on every slider move).
- **Drawer blur** — Pixel's `LauncherDepthController.blurWorkspaceDepthTargets` (after every depth/blur apply) writes
  `View.setRenderEffect` on `mDepthBlurTargets` (workspace, hotseat…): a DECAL blur of `mCurrentBlur` when the stable
  state `shouldBlurWorkspace` (all apps), else null. The content engine wrote the same property: during a transition
  Pixel's null wiped the ColorOS icon blur (the "icon blur works half of the time" report), and when a transition
  ended the engine's null wiped the all-apps blur (Pixel only rewrites it when its value changes). Now one owner at a
  time: hook after `blurWorkspaceDepthTargets` re-applies the engine blur while a transition runs; when the engine
  hands the views back it invokes `blurWorkspaceDepthTargets` itself so Pixel's own state is restored.
- **Editor preview** — the phones never moved: Kotlin 2.x Compose strong skipping memoizes draw/layer lambdas that
  capture the same (mutable) frame object, so the first frame stayed. The frame is now a `derivedStateOf` read inside
  the draw/layer lambdas (draw-phase invalidation per tick), blur is a layer `renderEffect`. The content direction was
  inverted (open must hide the icons, close show them).

## v0.13.2 — caught window hides its icon, Pixel's swipe region, content yields to all apps

0.13.1 log:
- **"Icon stays in place, does not fly and become the window"** — a swipe 24 ms after a launch (`open … T=732ms`,
  `INTERRUPTED` at icon size, `SWIPE-BREAK … icon=0.96`): Pixel cancels the launch animator, its FloatingIconView
  ends and shows the original workspace icon again, while the caught window (opaque, ColorOS `t0.x = 1`) flies from
  icon size. ColorOS `SwipeBreakLaunchAnimRunner.handleIconSurface`: `hideIconSurfaceOnRecentsAnimationStart`, client
  icon leash alpha 0, `OplusFloatingIconView.setFivHide(true)` — the original icon stays hidden until the window lands.
  The break now hides the original icon view (`setTransitionAlpha(0)`, a channel Pixel does not use on icons) and
  restores it when the break ends (on release home the close's FloatingIconView hides it itself). Window alpha in the
  break confirmed: `buildBreakOpenAnimation$3` sets `surfaceParams.b = f4` (alpha channel) with `t0.x = 1` → opaque.
- **All apps again** — `PortraitStatesTouchController` → `AllApps` from a gesture-bar swipe while a close flew:
  `navigation_bar_gesture_height` is narrower than Pixel's swipe-up region. The proxy now asks Pixel itself:
  `AbsSwipeUpHandler.mRotationTouchHelper.isInSwipeUpTouchRegion(ev)`.
- **Drawer blur** — when all apps opens while the content engine still animates (e.g. right after a close), the
  engine kept owning the workspace RenderEffect. `StateManager.onStateTransitionStart(AllApps / Overview /
  QuickSwitch)` now makes the engine hand everything back at once (`yieldToPixel`: views reset, Pixel's
  `blurWorkspaceDepthTargets` re-applied, wallpaper zoom released).

## v0.13.3 — from the 0.13.2 screen recording

First screen recording (60 s, 1344×2992), cut into frame sheets and matched to the log (video t + 49.43 s = log time):
- **"App opens instantly"** — Messages launch: icon grows and flies (.167–.200 s), then **one frame of the window at
  full screen**, then the caught window small again. Shell finished the cancelled launch (`INTERRUPTED` 26.412) at
  its end state (full screen) and the swipe break drew its first frame only after `onRecentsAnimationStart`
  (26.436+). The break now applies its rect immediately when it starts.
- **"Window flies in from the side"** — during fast reverse/swipe chains the caught window slid a page to the right
  with a neighbour card visible: TaskViewSimulator adds `recentsViewScroll` (RecentsView a page away from the running
  task after the quick gestures). While a break holds a TVS, its scroll is zeroed before `apply` computes the matrix
  (the caught window is the running task, the strip is centred on it).
- **All apps still opening** — `yield to Pixel (AllAppsState)` logged *before* the gesture-bar replay: the swipe reached
  the launcher's `PortraitStatesTouchController` by another route than the recents input proxy (parallel launch). The
  down time of every gesture-bar touch started during a fly-home (Pixel's swipe-up region) is remembered and
  `AbstractStateChangeTouchController` / `PortraitStatesTouchController.onControllerInterceptTouchEvent` refuse it.

## v0.14.0 — presets

`config.Presets`: the two ColorOS speed levels plus six variations built on the same engine (scenes, channels,
nf8.a / ko4.f alpha logic) with different springs — Упругий (under-damped window/corners/icons), Резкий (ColorOS
shapes at 1.5×: stiffness × 2.25, delays ÷ 1.5), Шёлк (stiffness × 0.55, critically damped, longer alpha windows,
see-through icon, stronger blur), Желе (width/aspect ζ 0.42), Глубина (content 0.82 scale, 170 px blur, softer content
spring), Почти Pixel (ζ = 1 position channels, early cross-fade, see-through icon, no icon blur). The preset name is the
config `profile`; `Defaults.byProfile` resolves built-ins (the hook's JSON base). Unit tests: every preset resolves,
round-trips through JSON with its own base, differs from ColorOS.

Editor: the simple tab starts with a preset dropdown (built-in with descriptions + the user's own presets stored in the
editor app), "modified" chip, save-as (name dialog), reset to the selected preset, delete, JSON export / import (an
import becomes a user preset). The advanced tab's reference (reset, left preview phone) is the selected preset. A
built-in preset keeps the user's behaviour switches except the icon blur (part of a preset's look).
