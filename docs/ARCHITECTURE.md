# Ghost TV architecture

Ghost TV is one Android app (`app/`, package `online.ghostnode.tvlauncher`), a phone companion
(`remote/`, `online.ghostnode.tvremote`) and two plugins built separately (`ytplugin/`, YouTube and
YouTube Music). This page is the map: where things live, and which front door to use.

## The core: call these first

`app/.../core/` holds small modules with a stable, documented API. Each one is a front door
onto code that already works, so using it changes nothing on screen. New features call the core
instead of reaching into screens and services. When a core function is missing, add it there,
next to its relatives, and have it call the existing implementation.

| Module | What it does | Main calls |
|---|---|---|
| `Ghost` | the app context for every module (`Ghost.init` runs in `HomeKeyService` and `MainActivity`) | `Ghost.app` |
| `Shell` | shell commands as the shell user, over Shizuku+ | `run`, `ok`, `async`, `available` |
| `Power` | TV on/off, wake, sleep with the animation, restart | `isOn`, `wake`, `wakeAndWait`, `sleep`, `restart` |
| `Keys` | remote buttons (virtual remote) and typing into the focused field | `press`, `hold`, `type`, `live`, `liveDone` |
| `Media` | what plays (any app) and control over it | `now`, `play`, `pause`, `toggle`, `next`, `previous`, `seekTo`, `seekBy`, `stop` |
| `Clipboard` | the TV's clipboard | `set`, `get` |
| `Open` | YouTube, YouTube Music, links, apps, Home, quick panel, Settings | `youtube`, `music`, `link`, `app`, `home`, `quickPanel`, `settings` |
| `Notify` | toasts and the heads-up prompt | `toast`, `prompt`, `dismiss` |

Example: a new feature that should wake the TV and play a video.

```kotlin
import online.ghostnode.tvlauncher.core.*

thread { Power.wakeAndWait(); Open.youtube("1f1snWoOKO4") }
```

## Where the rest lives (by area)

The implementations are still in the flat main package. These are the files behind each area,
and the ones to read when changing how something works.

- **Always-on service and keys:** `HomeKeyService` (accessibility: remote keys, Home/Back,
  overlays), `Remaps`, `FocusRing`, `LaunchCover`, `AgentBadge` (adb test hooks).
- **Power:** `PowerAnim` (sleep/wake animation), `PowerKey` (the remote's power button through
  Ghost TV), `SystemActions.applyPower`.
- **Shell and system:** `ShizukuShell`, `ShizukuKeeper`, `SystemActions`, `AppWindows`/`WinTool`,
  `DeviceAdmin`, `GhostLog`, `Updater`.
- **Home and UI:** `MainActivity`, `ui/Home`, `ui/Theme`, `ui/Settings`, `ui/Meta`, `HomeLayout`,
  `Apps`, `RunningApps`, `QuickPanelActivity`, `QuickTiles`, `AppSwitcherActivity`, `HeadsUp`.
- **Video player:** `PlayerActivity`, `PlayerRoom`, `FreshCodecRenderers`, `Pip`, `PanePlay`,
  `PqProfile`, `PqCover`, `VideoDream`.
- **Multiview and HDMI:** `MultiViewActivity`, `HdmiWindow`, `TvChannels`.
- **Jellyfin:** `Jellyfin`, `JellyfinLive`, `ui/JellyfinPopup`.
- **YouTube and YouTube Music:** `PluginHost`, `YouTubePlugin`, `YouTubeLinkActivity`,
  `YouTubeBrowseActivity`, `ui/YouTubeBrowse`, `YtMusic`, `MusicSession`, `MusicActivities`, `ui/Music`.
- **Phones:** `QuickShare` (receive Quick Share), `RemoteServer` (the Ghost Remote app;
  also `VirtualKeys`, `Typing`), `CastDecoy`.
- **Smart home and Gemini:** `HomeAssistant`, `ui/SmartHome`, `ui/Gemini`.
- **Settings storage:** `Prefs`.

## Rules for new code

1. New features call `core` modules; they don't start activities, run shell commands or touch
   media sessions directly.
2. A core module only forwards to the implementation. Behaviour changes go in the implementation,
   so every caller gets them.
3. Core functions are safe from any thread unless the comment says otherwise. Anything that
   waits (`Shell.run`, `Power.wakeAndWait`) runs on a background thread.
4. Keep names plain and module-scoped (`Power.sleep()`, not `sleepTvWithAnimation()`).

## Next steps (not done yet)

Moving the implementation files into packages per area (`power/`, `player/`, `phones/`...) is
the next stage. It touches the manifest (class names), ProGuard keep rules, reflection
(`WinTool`, Shizuku) and the plugins' host interface, so it should happen one area at a time,
each one checked on the TV before the next.
