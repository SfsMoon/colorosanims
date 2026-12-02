# Known-good builds

| Build | Status | What works |
|---|---|---|
| `ColorOSAnims-0.10.1.apk` | ✅ confirmed on Pixel 8 Pro (Android 17) | Everything in 0.5.12 plus: a swipe catches an opening / reversing window (SWIPE_BREAK_LAUNCH) with the ColorOS release fling (F1), the reversing window takes touches, launching another app while a close flies (parallel launch, SystemUI finish fix), reverse only by a click on the original icon, launcher content scale/alpha/icon blur and wallpaper zoom springs, close corner radius from the spring. Scope: Pixel Launcher **and** System UI |
| `ColorOSAnims-0.5.12.apk` | ✅ confirmed on Pixel 8 Pro (Android 17) — "works just like ColorOS" | ColorOS open spring (`o7a`), swipe-home / remote close springs (`ym9` / `n7a`), tap on the flying window/icon reverses to the app (ICON_CLICK → LAST_TASK), touches never kill a running close, new swipe during a reverse takes the window, open/close handoff via the engine registry |

Install: LSPosed → enable module → scope Pixel Launcher (+ System UI from 0.9.0) → **reboot** (LSPosed may keep the
old module code in memory if only the processes are restarted).
Source for each build is the commit that adds it (see `git log -- releases/`).
