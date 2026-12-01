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
