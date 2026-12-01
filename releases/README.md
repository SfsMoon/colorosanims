# Known-good builds

| Build | Status | What works |
|---|---|---|
| `ColorOSAnims-0.5.12.apk` | ✅ confirmed on Pixel 8 Pro (Android 17) — "works just like ColorOS" | ColorOS open spring (`o7a`), swipe-home / remote close springs (`ym9` / `n7a`), tap on the flying window/icon reverses to the app (ICON_CLICK → LAST_TASK), touches never kill a running close, new swipe during a reverse takes the window, open/close handoff via the engine registry |

Install: LSPosed → enable module → scope Pixel Launcher → `su -c 'am force-stop com.google.android.apps.nexuslauncher'`.
Source for each build is the commit that adds it (see `git log -- releases/`).
