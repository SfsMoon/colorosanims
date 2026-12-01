# colorosanims — working rules

Goal: port ColorOS app open/close animations (and their interruption logic) to Pixel Launcher as an
LSPosed module (`module/`). Findings and the reasoning trail live in `docs/RESEARCH.md`.

## Rule: when blocked, check how ColorOS does it — do not guess
Whenever the port runs into Pixel/Google behaviour that breaks an animation (early finishes, cancels,
relaunches, merges, missing callbacks…), first find the equivalent code path in the decompiled
OplusLauncher (OnePlus 15, `CPH2747_17.0.1.201(EX01)`, `system_ext/priv-app/OplusLauncher`) and mirror
its mechanism. Record the ColorOS class/method and the Pixel counterpart in `docs/RESEARCH.md`.

Useful ColorOS entry points (obfuscated names from that build):
- engine: `com.android.launcher3.anim.engine.*` (`LauncherAnimEngine`, creators, runners, interceptors)
- spring: `nj2` = `CustomRectFSpringAnim`, presets `o7a` (open), `ym9` (swipe home), `n7a` (remote close)
- swipe handler `ii7`, home anim factory `hi7`, gesture state `z74` (`j()` = setEndTarget)
- icon-click reverse: `hi7.setAnimation` → `prepareForRecentAnimReverse(ai7, zh7)`;
  `OplusItemClickHandler` → `clickForRecentAnimReverse()` → `zh7` → `tryReverseRecentAnim`;
  success `fi7` → `setEndTarget(LAST_TASK, false)`
- merge/reverse: `LauncherAnimationRunner` + `MergeAnimDelegate` (`gi6`), `ReverseToOpenRequest`, `ReverseSource`

## Device
Pixel 8 Pro (husky), Android 17, KernelSU + LSPosed (libxposed API 101/102), stock Pixel Launcher.
