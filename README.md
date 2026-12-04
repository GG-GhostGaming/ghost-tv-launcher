# Ghost TV Launcher

No-root Android TV / Google TV launcher + control suite. Target: TCL G10 (Realtek RTD6748, Android 14), but works on any Android TV / Google TV over ADB.

## Status: v0.1 (plumbing)

Proves the full loop: builds an APK on every push, publishes a Release, installs over ADB, and can self-update. Fluid Compose UI and the full feature set land in later versions.

## Install (over wireless ADB / aShell)

1. Download the latest APK from the Releases page.
2. Install it:
   ```
   adb install -r ghost-tv-launcher-<n>.apk
   ```
3. Set it as the default Home:
   ```
   cmd package set-home-activity --user 0 online.ghostnode.tvlauncher/.MainActivity
   ```
4. Enable the Home-button capture service:
   ```
   settings put secure enabled_accessibility_services online.ghostnode.tvlauncher/online.ghostnode.tvlauncher.HomeKeyService
   settings put secure accessibility_enabled 1
   ```
5. Allow self-update installs:
   ```
   appops set online.ghostnode.tvlauncher REQUEST_INSTALL_PACKAGES allow
   ```

## Optional: Device Owner (max no-root control + silent updates)

Removes the install prompt and unlocks strong device control. Requires NO Google accounts on the device first (sign out; this is not a factory reset).
```
dpm set-device-owner online.ghostnode.tvlauncher/.DeviceAdmin
```

## Self-update notes

- The updater reads this repo's latest Release. For token-free auto-update the repo must be **public**, or an access token must be supplied in-app.
- For updates to install over each other, every build must be signed with the **same key**. Add repo secrets `SIGNING_KEYSTORE_B64`, `SIGNING_STORE_PASSWORD`, `SIGNING_KEY_ALIAS`, `SIGNING_KEY_PASSWORD`. Without them, builds are debug-signed (installable, but not update-consistent across machines).

## Brick-safety

- The stock launcher is never uninstalled, only optionally disabled, so Home always has a fallback.
- The updater is non-destructive: if it can't fetch or verify a newer build, it does nothing.
