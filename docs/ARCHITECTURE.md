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
| `Ghost` | the app context for every module (set by `GhostApp` as the process starts) | `Ghost.app` |
| `Events` | the hub: watches the TV once and tells every subscriber (`Events.start` runs in `HomeKeyService` and `MainActivity`) | `screenOn`, `shellReady`, `frontApp`, `phones`, `inputAdded`; `watch`, `await`, `value` |
| `Shell` | shell commands as the shell user, over Shizuku+ | `run`, `ok`, `async`, `available` |
| `Power` | TV on/off, wake, sleep with the animation, restart | `isOn`, `wake`, `wakeAndWait`, `sleep`, `restart` |
| `Keys` | remote buttons (virtual remote) and typing into the focused field | `press`, `hold`, `type`, `live`, `liveDone` |
| `Media` | what plays (any app) and control over it | `now`, `play`, `pause`, `toggle`, `next`, `previous`, `seekTo`, `seekBy`, `stop` |
| `Clipboard` | the TV's clipboard | `set`, `get` |
| `Open` | YouTube, YouTube Music, links, apps, Home and its tabs, quick panel, Settings, any intent | `youtube`, `music`, `link`, `app`, `launchIntent`, `home`, `homeTab`, `quickPanel`, `settings`, `start` |
| `Notify` | toasts and the heads-up prompt | `toast`, `prompt`, `dismiss` |

Example: a new feature that should wake the TV and play a video.

```kotlin
import online.ghostnode.tvlauncher.core.*

thread { Power.wakeAndWait(); Open.youtube("1f1snWoOKO4") }
```

## Requests and notifications

Two pathways, and nothing else:

- **Requests** go *down* through the modules above: something wants the TV to do a thing
  (`Power.sleep()`, `Open.youtube(id)`, `Keys.press("ok")`). One implementation per thing.
- **Notifications** come *up* through `Events`: the TV changed (screen off, Shizuku up, a phone
  connected, another app in front). Each part that cares subscribes once, by name:

```kotlin
Events.screenOn.watch("PowerKey") { on -> if (on) reapply() else release() }
```

A part never registers its own system listener for something `Events` already watches, and never
polls for it. Watchers run on the main thread, only on changes; `watch(..., now = true)` also runs
once with the current value. Background loops wait on a signal instead of waking on a timer
(`Events.phones.await { it > 0 }`). `adb shell am broadcast -a online.ghostnode.tvlauncher.AGENT
-p online.ghostnode.tvlauncher --es events dump` logs every signal and who watches it (tag GhostAgent).

Subscribed today: PowerAnim (screen), PowerKey (awake, input devices, shell), the
accessibility service (shell: logger and power settings), the phone remote (phones).

All toasts go through `Notify.toast`, and screens are opened through `Open`. What still calls
`startActivity` itself, on purpose: each screen's own `open`/`start` function (its extras and
flags belong to it), `AppWindows` (window options for Multiview), `PanePlay` and the adb test hooks.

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
   media sessions directly. They learn about TV changes from `Events`, not their own listeners.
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
