# Status: v0.2 in progress (2026-12-04)

## Works (tested on the TCL G10)

| Feature | How it works | Tested |
|---|---|---|
| App grid launcher | Lists every launchable app (TV + phone), 5 per row, D-pad focus, opens on OK | Opens, scrolls, launches apps |
| CI build + release | Push to `main` → GitHub Actions builds a signed APK and publishes Release `build-N` (versionCode N) | Run #2 green, `build-2` published |
| Update check | On launch/return to Home (at most every 3 h) reads the latest Release from the public GitHub API | Logs `current=1 remote=2` |
| Signature safety | Downloads the APK and compares its signing cert with the installed app; refuses on mismatch | Refused `build-2` (throwaway key) |
| Shizuku | Uses the Shizuku binder (Shizuku+ on this TV); permission granted | Logs `running=true permission=true` |
| Silent install | Matching update → `pm install -r -S <size>` via Shizuku, no prompt; falls back to the system installer prompt if Shizuku is missing | ✅ TV went 0.2.1 → 0.2.4 (`build-4`) by itself, no prompt, no crash |
| Force a check | `adb shell am start -n online.ghostnode.tvlauncher/.MainActivity --ez force_update true` | Used in testing |

## Not working yet / not built

- **After a self-update** Android closes the app and, since it isn't the default
  Home yet, Google TV comes back to the front. Once Ghost TV is Home it comes back by itself.
- **Home button**: Home still goes to Google TV. The Home-key service exists
  and now swallows both key-down and key-up, but it's **not enabled**:
  you wanted to try the app before making it permanent.
- **Google TV look (Compose UI), Jellyfin, smart home, screensaver, privacy
  toggles**: not started. See ROADMAP.md.

## Google TV launcher analysis (launcherx 1.0.1022477184)

Pulled from the TV and read its manifest (`aapt2 dump xmltree`). Screens the
launcher can open (tested from the shell UID, which is what Shizuku gives us):

| Screen | How to open | Result |
|---|---|---|
| Quick settings side panel (Dashboard) | action `android.app.action.OPEN_NOTIFICATION_HANDLER_PANEL` (needs STATUS_BAR_SERVICE → go through Shizuku `am start`) | ✅ opens |
| All apps (Google's) | action `android.intent.action.ALL_APPS`, pkg launcherx | ✅ opens `FullscreenAppsActivity` |
| Profile chooser | `launcherx/.profile.chooser.ProfileChooserActivity` | ✅ |
| System settings | `android.settings.SETTINGS` | ✅ |
| Gemini chat | action `android.apps.tv.launcherx.GEMINI_CHAT` | ⚠️ intent accepted, no visible window; needs more work |
| Inputs | `com.android.tv.action.VIEW_INPUTS` | ❌ not handled; use `input keyevent KEYCODE_TV_INPUT` or the Dashboard panel |
| Entity/show pages | `https://tv.google.com/entity/…` VIEW | needs a real entity id; bare URL went to TCL browser |
| "Apps only" home | `.home.VanillaModeHomeActivity` | ❌ not present in this build |

Other components of interest: `.dashboard.DashboardHandler`, `LauncherDeepLink`
(also handles `com.google.android.tv.ads.intent.action.LAUNCH_ATC_MENU`, the
ad menu), `AiCreationDeepLink`, `PageDeepLink` (`tv.google.com/page/…`).
Its content rows come from Google's servers. The local TvProvider
(watch-next/preview channels) is empty on this TV.

Next step: decompile the dex with jadx to see how it builds the Dashboard, its
inputs row, and the Gemini call.

## TCL "Message Box" (`com.tcl.messagebox` 4.13.05)

TCL's push-notification inbox. It runs as the **system UID**
(`android.uid.system`), starts at boot and on wake, and keeps an **XMPP
connection** (Smack library) to TCL servers. It can draw over other apps
(SYSTEM_ALERT_WINDOW / INTERNAL_SYSTEM_WINDOW), reads app usage stats
(PACKAGE_USAGE_STATS), and holds TCL "BI" (analytics) and device-ID
permissions. It also shows full-screen images (`ImagePlayerActivity`). It's
the channel TCL uses for promos/announcements. Nothing needs it; it can be
disabled per-user like the others.


## Quick settings panel (build 11)

| Part | How | Status |
|---|---|---|
| Panel | `QuickPanelActivity`, translucent side sheet over any app; gear on Home, remote Settings key (KEYCODE_SETTINGS) or a remap | built, needs on-TV check |
| Picture / Sound / Energy / CEC / Accessories | TCL pages in com.android.tv.settings by public actions (`android.settings.DISPLAY_SETTINGS`, `com.android.tv.action.VIEW_SOUND_SETTINGS`, `...ENERGY_SAVING`, `...CEC`, `...ACCESSORIES_CONNECTED_DEVICES`) | built |
| Network status | ConnectivityManager + `cmd wifi status` via Shizuku for the SSID | built |
| Volume | AudioManager STREAM_MUSIC, left/right on the slider, OK mutes | built |
| Sleep timer | exact alarm (USE_EXACT_ALARM) -> SleepReceiver -> `input keyevent KEYCODE_SLEEP` via Shizuku | built |
| Notifications | `GhostNotifications` listener, granted with `cmd notification allow_listener` via Shizuku; local only | built |
| Customisation | hold OK / Edit tiles: move, remove, add (fixed tiles, any app, Home Assistant entities); Settings -> Quick settings panel: side, size, volume, notifications, dim, reset | built |

Bluetooth and Wi-Fi tiles open their settings pages instead of toggling: switching Bluetooth off would disconnect the remote.

## Home, Gemini, player (build 18)

- Hold Home: a 500 ms timer starts on key-down (the remote sends no Home repeats), so the panel opens while the button is still held.
- Home rows and top-bar buttons: order and on/off in Settings › Home screen. Default rows: Continue watching, Recently added, Next up, Your apps, Favorites, My media.
- Google TV scrolling: the focused row moves to the top and the top bar slides away below the first row.
- Previews: `previewStreamUrl` has no DeviceId/PlaySessionId and nothing is reported, so previews don't change watch progress. The hero text and scrims fade while a preview plays.
- Settings › Appearance: screen size (80–120%), focus zoom, card titles, background, profile picture source, player colour. Live Shizuku status at the top of Settings.
- Profile picture: `Android/data/online.ghostnode.tvlauncher/files/avatar.png` on the TV (not in the repo), else the Jellyfin user picture.
- Gemini tab: search box sends `GLOBAL_SEARCH` with `SearchManager.QUERY`; suggestion cards are written from Jellyfin items.
- Quick panel "From your apps" tiles: `QS_TILE` services, pressed with `cmd statusbar add-tile/click-tile` via Shizuku. Not yet tested on the TV.
- Player: Jellyfin web layout (title line, red seek bar with chapter marks and trickplay thumbnail, remaining time, prev/next episode and chapter, rating, sleep timer, favourite, subtitles, audio, speed).

## Build 19

- Player: settings cog matches the web player (Aspect Ratio, Playback Speed 0.5–4x, Quality Auto/8 Mbps…420 kbps via HLS transcode, Repeat Mode, Playback Info). Stronger top/bottom scrims, text shadows; sleep-timer minutes turn white on the focused button.
- Notifications: Google TV's launcher registers for `OPEN_NOTIFICATION_HANDLER_PANEL`, but this TV's SystemUI sends it only to `config_notificationHandlerPackage` = launcherx (set by the gtvsconfigx overlay), so Ghost TV can't receive it without changing a system overlay. The panel copies Google's NotificationDetailActivity instead: OK on a notification opens a detail page with the full text, picture, the app's action buttons, Open and Dismiss.
- Google account photo: the Play Store's TvAccountContentProvider has the avatar URL but only answers Google-signed callers; GMS people providers aren't exported. So the photo stays the one captured from Google TV, plus a "Choose your own picture" picker (MediaStore, internal + USB).

## Build 20: diagnostics log

- 2026-12-04 22:58 the TV rebooted with `ro.boot.bootreason=watchdog,V1DSP` (hardware watchdog on the video DSP) a few minutes after closing the player.
- `GhostLog` (shell user via Shizuku): `logcat -b main,system,crash,events -f /sdcard/GhostTV/logs/logcat.txt -r 10240 -n 46` (~470 MB), a once-a-minute `GhostHeartbeat` line (uptime, load, MemAvailable, thermal) followed by `sync`, and `boots.txt` with the boot reason per boot. Started by MainActivity and HomeKeyService once Shizuku is up. Settings › Diagnostics; "Report a problem" quick-panel tile writes `marks.txt`.
- Player logs state changes, decoder names, dropped frames and stalls over 3 s (`GhostPlayer`); previews log under `GhostPreview`.

## Build 22: video chip reset fix

- Reproduced 2026-12-04 23:14: preview playing → open player → reset 1.2 s after the player's HEVC decoder started (log: preview decoder `[0000000b] release` followed by more flush-in/flush-out on it, then new decoder `[0000000c]`, then the log stops during the video-plane switch).
- Previews now default to a server-converted 720p H.264 HLS stream (Settings › Home screen › Preview quality), one ExoPlayer per preview, released (blocking) on ON_PAUSE before the player activity exists; `PreviewGate` makes the player wait 2 s after a preview release.
- This server rejects `?api_key=` on most endpoints including HLS (401); `/stream?static=true` still works. HLS now authenticates with the `Authorization: MediaBrowser … Token=` header (preview and the player's transcode fallback). `StartTimeTicks`/`BreakOnNonKeyFrames` on master.m3u8 made segment requests 400, so the player seeks instead.

## Build 23: Shizuku after restarts

- Root cause of Shizuku+ not restarting: TCL's TclAppBoot rejected `af.shizuku.plus.api/...BootCompleteReceiver` (`AUTO_START: ignore`, "callee_does't_have_OP_AUTO_START_permission"). Fixed on the TV with `appops set af.shizuku.plus.api AUTO_START allow` (and for Ghost TV). Undo: `appops set <pkg> AUTO_START ignore`.
- Fallback: `ShizukuKeeper` (boot receiver, MainActivity, HomeKeyService) sends Shizuku+'s `af.shizuku.plus.api.START` broadcast with the `auth` extra every 30 s for up to 10 min until Shizuku answers. The key is pasted from the clipboard in Settings (user copies it in Shizuku+ › Intents); it is never in the repo.
- The player also sets PreviewGate on release, so Home previews wait after leaving the player.

## Build 24: theater previews, Home focus, Up Next
- When a Home preview starts playing, the top bar and the other rows fade out and the focused row slides to the bottom of the screen (Google TV autoplay). Moving, Back or Up from the first row ends it.
- Home button, starting Ghost TV, and coming back from any app or the player: Home tab, every row back to its start, focus on the first item of the first row.
- Player: "Up Next" card (picture, episode, countdown, Start Now / Hide) from the credits (Outro media segment, if the server has one) or the last 30–40 s. At the end the next episode plays in the same player, so no second decoder overlaps the first. Hide = the player closes at the end.

## Build 25: logos, ratings line, skip buttons, notification pop-ups
- Home hero and player header show the title's logo from Jellyfin (the show's logo for an episode); plain text when the server has none or it fails to load.
- Ratings line under the hero and in the player header: critic score with a fresh/rotten tomato, community rating, age rating, genres, year, length (or Ended/Continuing for a show), and 4K/HD, HDR/Dolby Vision, 5.1/7.1/Atmos badges. Episodes take rating and genres from their show.
- Player: Skip Intro / Skip Credits / Skip Recap / Skip Preview / Skip Ad from the server's Media Segments API (what Intro Skipper fills in; the web player uses the same data). Shown 8 s when a segment starts and whenever the controls are up. Credits of an episode with a next one get the Up Next card instead.
- Notification pop-ups (Google TV's Home app drew these): top-right card for 6 s, accessibility overlay, never takes focus. Settings › Quick settings panel › Notification pop-ups.

## Build 26
- Logos also for "Continue watching" (that request left out logo images).
- Ghost TV puts its key service back in the accessibility list when another app (Shizuku+'s automation bridge) rewrites the list without it; that had silently turned off the Home-button takeover and the pop-ups.

## Build 27: Continue watching + Next up, no pop-in, settings kept
- Continue watching now includes Next up (the next episode of every show you're watching), newest first, like Jellyfin's Home; a show with a half-watched episode isn't listed twice. A separate Next up row only appears if Continue watching is taken off Home.
- Home keeps its rows while another tab is open and refreshes them in place (no reload/pop-in when switching tabs or coming back).
- Video previews off = nothing plays at all: no preview behind the title and no frame animation on the selected card; still pictures stay.
- Card titles use the title's logo when the server has one.
- Player cog settings (aspect ratio, quality, speed, repeat, playback info) are saved and used for every video, across updates.
- Build 28: rows that finish loading above "Your apps" no longer leave Continue watching scrolled off the top; no logo/title over thumb art that already has the title printed on it.
- Build 29: previews play only while a card in the rows has focus (from the top bar the rows hid with nothing left on screen).

## Build 31: media session, Now playing in the quick panel
- The player publishes a media session (media3): title, show, season/episode, artwork, position, play/pause/seek, next/previous episode. The system, Cast/Google Home and Home Assistant's Android TV integrations can see and control what Ghost TV plays. No notification is posted.
- Quick panel: Now playing card for whatever app is playing (any media session), with previous / back 10 s / play-pause / forward 30 s / next; OK on the title opens the app.
- The player keeps playing behind the quick panel (pauses only when it's hidden).
- Google Home's TV "now playing" card for Google TV comes from Google TV's own Home app (launcherx), which is disabled; see the notes in the conversation/README before enabling it.
- The adb test hook `play_id` no longer replays when Home is recreated.
- Build 32: Settings › "Google Home integration". On: Google TV's app stays enabled behind Ghost TV, so its core services answer the Google Home app's now playing / remote again; Ghost TV stays Home (key service takes the Home button and bounces Google TV's home screen, also after boot). Off: Google TV disabled as before. Self-repair of the key service also runs in this mode.
- Build 33: Cast Connect receiver (play-services-cast-tv) on the player's media session, the way TV apps appear in the Google Home app (now playing + controls). Active only while the player is open.

## Build 35: Google Home now playing, without Google TV or registration
- Google Home only lists cast sessions and apps on Google's per-app allowlist. So while the player is open, Ghost TV casts to its own TV: the free Default Media Receiver plays a silent stream (4 kHz 8-bit, 4 KB/s, generated in memory and served on 127.0.0.1 only, with seeking) exactly as long as the video, with its title, show and artwork (`CastDecoy.kt`).
- Synced both ways: Ghost's play/pause/seek go to the Cast session (plus a drift check every 10 s); play/pause/seek from Google Home (or Home Assistant's cast integration) drive the player; "Stop casting" pauses it. Next episode re-loads the session.
- The Cast player comes to the front while it starts: a black overlay covers it and the player comes back with no "user leaving" hint (so the Cast player keeps running in the background). The decoder starts after that.
- Settings › "Show what's playing in Google Home" (on by default). Replaces build 32's Google TV switch. Cast Connect (build 33) removed.
- Quick panel ignores the Cast player's own session when the real player is there.
- Build 36: if the Cast session is slow or fails, the player still comes back on top and starts (10 s at most); timing logs (tag GhostDecoy).
- Measured on the TV (build 35, Pirates playing): Ghost TV's server and Cast threads use no measurable CPU (<0.1 %). The cost is Google's Cast receiver (Chromium) running while the player is open: 3 extra processes, about 150 MB PSS, about 3-5 % of one core. They exit as soon as the player closes. Start-up: about 5-6 s from Play to video (the receiver has to start first).
- Build 37: Google Home's previous/next buttons: the neighbouring episodes are queued in the Cast session; a skip there switches the player to that episode (and re-queues its neighbours).
- Build 38: media next/previous keys in the player = next/previous episode. Google Home's own next/previous buttons stay greyed: the free Default Media Receiver never advertises QUEUE_NEXT/QUEUE_PREV (supportedMediaCommands 274447), even with a queue loaded (tested LOAD+queueData and QUEUE_LOAD). Jellyfin's receiver advertises only ALL_BASIC_MEDIA too. Only a registered receiver of our own could light them. Dragging Google Home's bar to the end still moves on to the next episode (the queue advances).
- Build 39: sync ignores the Cast player's transitional 0:00 statuses after a (re)load (seen: the player jumped to 0:00 and back when the queue was reloaded from another sender).
- Tried for Google Home next/previous (2026-12-05), all dead ends without root or registration: Chromium flags via /data/local/tmp/castshell-command-line (+ am set-debug-app) are blocked by SELinux (mediashell_app domain may not search shell_data_file); Google's sample receiver 4F8B3483 doesn't launch. All changes reverted.
- Build 41 (trial): episodes' Cast subtitle ends in "· Ghost TV" too (phone notification shows the receiver's registered name, "Default Media Receiver", which only a registered receiver can change).
- Build 42: Ghost TV stops its own left-over Cast session on start (after an update or crash closed the player); never touches anyone else's cast.
- Build 43: the left-over session check also runs when the key service reconnects (after an update the Cast screen ended up in front until Home was pressed).

## Build 44: Home Assistant, managed
- Access list: every Home Assistant entity (new ones too) is hidden until turned on in Settings › Smart home; per device: Smart Home tab + quick panel, tab only, quick panel only, or hidden. The old "starred" list is dropped (all hidden at first).
- Settings › Smart home: devices grouped by room (HA areas), collapsible, show/hide all per room, filter all/shown/hidden; dashboards list (from HA's WebSocket API) with on/off; "Opens on" (devices or a dashboard); group-by-room switch.
- Smart Home tab: buttons along the top for Devices, each turned-on dashboard, and Manage (jumps to the settings page). Devices grouped by room, with state summaries (brightness %, temperatures, open/closed, sensors); optimistic toggles; hold OK for a detail panel (brightness, target temperature, cover position, media volume/skip).
- Dashboards open inside Ghost TV signed in with the token (Home Assistant's external auth, like its own app), no sidebar; only your Home Assistant's pages load there and only they get the token; freed when you leave. Back returns to the buttons.
- Sensors, binary sensors, weather and people can be shown too (read-only); automations, input buttons, vacuums, sirens, humidifiers are controllable.
- Quick panel: only devices allowed in the panel can be added or show; a panel tile for a device you hide stays saved for when you allow it again.
- Build 45: Settings › Smart home: address and token fold into a "Connected" row once connected (the keyboard no longer pops up on every visit).

## Build 46: app switcher, light brightness in the quick panel
- App switcher (AppSwitcherActivity): the apps you opened, newest first (from the system's Recents, via Shizuku), plus launchable apps running in the background; each shows running/stopped, memory and when it was last used. OK = back to it where you left it (moveTaskToFront, REORDER_TASKS); hold OK or Down → Close = leaves Recents and stops (`am stack remove` + `am force-stop`); "Close all". Ghost TV, the system and Google's background services are never listed.
- Open it from: a new quick panel tile "Recent apps" (added once to existing panels), Settings › Remote buttons ("Recent apps (app switcher)"), or a remote's Recents / app-switch button if it has one.
- Quick panel: hold OK on a Home Assistant tile = the detail panel (brightness, temperature, position, volume); "Edit tiles" from there.
- Build 47: hold Back = app switcher (Back itself is sent when the button comes up, via the accessibility Back action; injected/remapped Back is left alone).
- Build 48: app switcher keeps you in the same row after closing (card → next card, Close → next Close; Close all when none left). Home: while rows load, focus may sit on the top bar; once they're there it moves to the first item, unless you've pressed a key since Home was asked for (was: only within 8 s).
- Build 49: Home focus fix for real: when Continue watching etc. loaded above "Your apps", the list stayed anchored to "Your apps" so the new first row was off screen and couldn't take focus. It now scrolls back to the top, then focuses the first item.
- Build 50: player starts sound and picture together: it stays paused until the first video frame is on screen (was: sound could start while the picture was still coming up, e.g. after the Google Home cast screen was briefly in front). Never waits more than 6 s. Logs "first frame on screen Nms after prepare".
- Build 51: top bar: coming up from the rows lands on the selected tab (was: whichever pill was above the card, which switched tabs). Series, seasons, collections (Favorites etc.) open their page on your Jellyfin server in a light WebView (own process, killed on exit, Jellyfin TV layout, signed in with Ghost TV's login); hold OK on any card opens its page; libraries open their server page; Play on a page hands the video to Ghost TV's player.
- Build 52: moving along the top bar onto Home no longer drops focus into the rows (the last Home press was being acted on again each time the Home tab came back).
- Build 53–55: Jellyfin pages open in a pop-up over Home (the page lays out at full-screen size and is scaled to 79%, dimmed behind) instead of full screen; Back steps back inside it, then closes it; the WebView is destroyed on close. New "Claude is using the TV" badge (top right, pulsing dot): `adb shell am broadcast -a online.ghostnode.tvlauncher.AGENT --ez on true|false`, shell-only (DUMP permission), hides itself after 10 min.
- Build 58: focus ring breathes (white, faint↔full, 2.6 s cycle) like Google TV. Screensaver & sleep timers set by Ghost TV (Settings › Screensaver & sleep; default: never/never; TV values saved for "Use the TV's own…"; applied at start). Badge: each "on" keeps it up for a few seconds (--ei secs N, default 8) and it chimes when it appears. Jellyfin pop-up is now a plain Android dialog (remote keys reach the page), framed (accent glow + rim), no forced scroll-to-top, user agent includes "Xbox" so Jellyfin uses its Xbox/TV handling and the server's Xbox script adds is-xbox.
- Build 59: Jellyfin pop-up: the remote's D-pad events are re-sent to the page as keyboard arrows/Enter (real remote keys come from a D-pad source); Home with the pop-up open just closes it; opening the same page again always works; one #FF0000 border (the server theme's red) instead of glow + rim. Focus ring breathes slower (4 s cycle). Profile picture can come from Home Assistant (person linked to the token's user).
- Build 60: focus ring drawn outside the item (3 dp gap, then the 3 dp line) instead of over its edge.
- Build 61: live updates: a Jellyfin WebSocket while Home is on screen; LibraryChanged / UserDataChanged / UserUpdated reload the Home rows (batched 3 s). Pop-up: Jellyfin's own Home (home icon) closes the pop-up; page size setting (Settings › Jellyfin › Pop-up page size, default 80%, CSS zoom).
- Build 62: pop-up page paints black behind the zoomed page, so a smaller page size leaves no see-through strip.
- Build 63: Home rows no longer jump when moving left/right (the TV default "pivot" auto-scroll is off for the row list; rows still move only by the focused-row-to-top scroll). Cards get a faint permanent edge (light 1dp line, then a dark 2dp band, outside the picture), like the server's My media cards. Focus ring corners now follow the card's own corners (radius grown with the ring's offset). Pop-up frame line thinner (1.5dp).
- Build 64: player clock and "Ends at" tick every second (the clock only updated when something else on screen changed). Player makes room for overlays (PlayerRoom): quick settings over the player don't dim, the video shrinks into the space beside the panel; the app switcher over the player takes only the bottom 43% and the video plays undimmed above it.
- Build 65: video resize for overlays is a transform (scale + move of the player view) instead of a relayout, so it glides; app switcher fades in with cards rising and fades out before closing (all the time, not only over the player); quick settings and app switcher are exclusive (Overlays): opening one closes the other with its closing animation.
- Build 66: video glide driven frame by frame on the view (Animatable callback, no recomposition of the player screen). Test hooks on the adb-only AGENT broadcast: --es open quickpanel|switcher, --es play <file url> (PlayerActivity test_url: no Jellyfin reporting, no Cast decoy).
- Build 67: overlay entrances built hidden first (Entrance.awaitDrawn: 3 frames), then animated; data that loads meanwhile is applied after the animation; quick panel slide is a graphicsLayer (no AnimatedVisibility composing the panel on the first animation frame) and its scrim is drawn, not recomposed; the other overlay is told to close only when the new one starts animating.
- Build 68: entrance waits for calm frames (3 on-time frames, max 700 ms) instead of a fixed 3; quick panel focus set before the slide; Now playing card appears after the slide and keeps its artwork instead of re-uploading it each second; test clip loops.
- Build 69: overlay fades use ModulateAlpha (no full-screen offscreen layer per frame); agent badge no longer blinks (it redrew every frame); trace sections ghost-panel-in/out, ghost-switcher-in/out for atrace.
- Build 70: overlays animate as a cached layer (CompositingStrategy.Offscreen: drawn once, then moved/faded); Home focus ring stops breathing while its window lacks focus (no full Home redraw behind an overlay).
- Build 71: switching straight between quick settings and the app switcher is a hand-off: the old one slides out, then the new one in (never both animating); the video stays shrunk in between (Overlays.handingOver) instead of bouncing to full size.
- Build 72: player position ticker pauses its UI updates while an overlay is up (it recomposed the whole player screen every 500 ms under the overlay animation); sleep-timer end-of-video check reads the player directly.
- Build 73: overlays wait hidden at alpha 1/255 (not 0), so their cached layer is drawn before the animation instead of on its first frame.
- Build 74: overlay motion is an Animatable read only in draw/layer lambdas (no recomposition of the panel/switcher when it starts); focus rings hold still while an overlay moves (LocalRingStill), so the cached layer isn't redrawn each frame; the player watches PlayerRoom from a coroutine (snapshotFlow) instead of reading it in composition.
- Build 75: closing over the player: video grows back in 300 ms (Entrance.GLIDE_MS) and the overlay window stays (undrawn) until it's done, then finishes; player UI updates held while the video glides. App switcher lists Shizuku and the Play Store when their screens are open; closing Shizuku only removes its screen (never force-stopped).
- Build 76: hold-OK menus (app menu, Home Assistant detail, Jellyfin pop-up) ignore the held OK's repeats and release (HeldOk), so letting go no longer presses the menu's first button (Move).
- Build 77: held-OK fix, take two: menus opened by holding OK ignore every OK event of a press that began before they opened (key down-time), so it works however the hold was detected (the remote's key repeats or Compose's own long-press timer).
- Build 78: app menu (hold OK on an app) has Uninstall, through the system's own confirmation (REQUEST_DELETE_PACKAGES); "Uninstall updates" for updated built-in apps; not shown for built-in apps that can't be removed.
- Build 79: light brightness (hold OK on a light tile): −10% −5% − value + +5% +10%; − / + step 1%. Quick presses are gathered and sent once (250 ms), and a change still pending when the panel closes is sent.
- Build 80: light detail panel sized to its contents (it was a fixed 660 wide, leaving empty space on the right).
- Build 81: the "random" player pauses were the Google Home decoy: Android kills the TV's Cast receiver for memory (cast_process_manager_service, cch+15), the session ends, and that was read as "Stop casting" -> pause. Now a lost session never pauses; the decoy restarts at the next quiet moment (video paused with the player on screen, or on returning to it), at most every 15 s, giving up after 3 failed connections.
- Build 82: black, unresponsive player after pausing. (1) The TV's Cast web player crashes and restarts now and then, pushing its own black screen in front of the player (it takes the remote's keys): the key service now sees it come up and puts the video back (only while our session is still on it, so a phone cast is left alone), resuming if it was playing. (2) Build 81's restart sent its load before the stream server existed (port 0) -> LOAD_FAILED -> 10 s black: the server now starts first, and a failed load gives up at once. The restart covers the screen with the paused frame (PixelCopy) instead of black.
- Build 83: hidden test screen (ProbeActivity, adb only via the AGENT broadcast's probe extra): HDMI inputs in TvViews and the test clip in ExoPlayer, in various layouts, logging to GhostProbe — to find what the TV can show at once.
- Build 84: probe screen: track logging fixed (asked an audio track for its video size, crashing the app).
- Build 85: probe screen: TextureView clip modes (hdmitex, tex2, tex4) — decoded video drawn by the GPU instead of the single hardware video plane.
- Build 86: Multiview (step 1): MultiViewActivity, Ghost TV's own fixed layouts (full, half and half, four corners, main + side), panels = live HDMI (TvView, one at a time), clock + inputs, empty. Arrows move between panels, OK = panel menu (what it shows, full screen, layout), Back = leave full screen / Multiview. Saved in prefs. Quick settings tile "Multiview" (added next to Inputs once). Test hook: AGENT --es open multiview.
- Build 87: Multiview HDMI panel keeps the picture's shape (TCL stretches the input to the box it gets: 948x1068 in a half): 16:9 by default, then the size the input reports.
- Build 88: Multiview HDMI panel actually shows HDMI. This TV's SELinux blocks an app's TvView from getting the HDMI sideband (untrusted_app -> tvservice fd), so the picture sits full screen on the hardware video plane under everything. Now the TvView only opens the input (z-on-top, so no black backdrop), the panel cuts a see-through hole in a translucent window, and HdmiWindow moves the hardware video window to the panel through TCL's tcl_tv_display service (ITvDisplayManagerService.setDisplayWindow, txn 22) via Shizuku. Full screen restored on leaving.
- Build 89: Multiview: switching an HDMI panel to another input really switches (the TvView is rebuilt per input; before, it stayed on the old one and showed Connecting forever).
- Build 90: Multiview HDMI panel no longer grey: under an app TCL's auto colour range shows limited-range HDMI as full range (washed out). The panel sets limited range when its input goes live (tcl_tv_display setInputColorRange, txn 120, not saved) and puts auto back when it closes. Inputs: HDMI 1 = Xbox through an NZXT Signal HD60 capture card (2560x1440, SDR), HDMI 2 = PC (4K, HDR10).
- Build 91: Multiview HDMI panel fades in: it stays covered until the hardware video window has moved to the panel (no full-screen frame snapping to size), and again on every move (layout change, full screen). Switching inputs no longer resets the window to full screen first.
- Build 92: Multiview no longer dims the whole TV on dark or empty inputs: TCL's Dynamic Contrast sets the backlight from the video picture alone, so it's turned off while an HDMI panel is up (re-sent after every switch, since the TV re-applies the picture mode; tcl_tv_display txn 47/48, not saved) and the user's level is put back on leaving.
- Build 93: Multiview also turns off TCL's DBC (dynamic backlight, txn 102/103), which STANDARD picture mode (empty input, PC) switches on: the backlight followed the black picture of an empty input and dimmed the TV. Put back on leaving.
- Build 95: Multiview never holds an input with no signal open: TCL's no-signal power saving drops the backlight to ~30% (adim 77/255) for the whole TV while one is open, whatever the brightness setting (measured: closing the empty HDMI 3 ramps it straight back). Standby / unplugged inputs show their status and open by themselves when the device wakes.
- Build 96: Multiview picture profile. Opening Multiview shows a setup screen that visits each connected HDMI input, records its Dynamic Contrast / DBC / micro dimming / colour range (saved per input + picture mode in Prefs "mv_pq_saved"), and saves Multiview's values (all off, limited range) into that input's profile, so switching inputs in Multiview no longer dims. While open, changed values are set back every 2 s. Back shows a closing screen that writes each input's originals back. Leaving any other way (Home, crash, force-stop) finishes Multiview; the launcher's onResume then runs RestorePqActivity for any records left, behind the same cover.
- Build 97: Multiview's closing screen is gone: Back goes straight to Home, and Home (this app) puts each input's own picture settings back in the background, opening them one by one in a hidden, muted 2 dp player under its own screen (PqRestore / PqWorker). The same runs on any Home resume while records are left (crash, force-stop); one cut short by opening an app keeps its records and runs next time. RestorePqActivity removed.
- Build 98: Multiview controls and Home pane. The remote's TV button (TCL key 4001, which TCL follows with its own Guide key, swallowed) opens Multiview from anywhere (remappable: Remaps "sys:multiview"). Choosing: arrows move a blinking accent ring between panes (Multiview handles them itself, nothing inside a pane can take focus), OK = pane menu, OK twice = into the pane (ring off, keys go in, focus can't leave). Back twice comes out of a pane, Back twice while choosing leaves Multiview (once while zoomed: back to the layout). New pane: Home screen, the real HomeRoot laid out at full-screen width under a smaller density (mini = no background trailers), so Home changes show up there too.
- Build 99: Back in Multiview is taken at the root before Compose sees it: Compose turns an unhandled Back into a focus Exit, which a pane refuses (exit = Cancel), and that used the key up, so Back twice never left a Home pane.
- Build 100: Leaving Multiview always goes to Home (not to whatever was behind it, e.g. TCL's TV app), since Home is what restores the picture settings.
- Build 101: Multiview stands in for Home while it's open: Back while choosing panes does nothing, an app opened from a Home pane comes back to Multiview on Back (Multiview no longer finishes on stop; HDMI let go meanwhile), and the Home button ends it (MainActivity.onResume -> closeIfOpen, then the picture restore). Pane menu: Leave Multiview. Ghost TV's player plays inside the Home pane you're in (PanePlay handler, checked by PlayerActivity.start): ExoPlayer on a TextureView (the video plane stays the HDMI pane's), Jellyfin progress reported, OK pause, Left/Right 10 s, Back once stops, Back twice leaves the pane with it still playing; paused while Multiview is behind an app. Test hook: AGENT --es paneplay <file url>.
- Build 102: A video starting in a Home pane takes the keys: the pane let focus out only while you're not in it (exit = Cancel stopped the player's requestFocus, and OK went to the Home row under the video). Home's focus is cleared and the player keeps asking until it has it.
- Build 103: A Home pane plays with the full Ghost TV player again (OSD, Up Next, skip, menus), drawn at the pane's size: PlayerActivity.startInPane (extra "pane" = screen fractions) makes itself translucent (setTranslucent) over Multiview, lays PlayerScreen out at full-screen width under a smaller density inside the pane, and uses a TextureView PlayerView (res/layout/pane_player.xml, resize fit: letterboxed, never stretched) since the hardware video plane is the HDMI pane's. No Google Home decoy in a pane. Back closes it back to Multiview; Home closes it with Multiview. The build-101 PanePlayer (TextureView stretched to the pane) is gone. TV dev settings (for app panes, next): enable_freeform_support=1, force_resizable_activities=1 (rebooted 2026-12-07 00:28; undo: put 0 and reboot).
- Build 104: Apps in Multiview panes (needs the freeform dev settings above). Pane menu lists apps; an app pane opens the app as a freeform window (shell: am start --windowingMode 5, am task resize to the pane's px rect; AppWindows) under Multiview, which turns see-through (setTranslucent) with a hole there; Home under everything draws nothing meanwhile (MultiViewActivity.hasApps). OK twice brings the app's window to the front (moveTaskToFront, REORDER_TASKS) so it takes the keys; Back twice (HomeKeyService, the first Back still goes to the app) or the app closing comes back to choosing. Windows close (am stack remove) when the pane changes or Multiview ends; the apps aren't stopped.
- Build 106: MultiViewActivity gets its own task (taskAffinity ...multiview): inside Home's task, Home (opaque) hid every app window under it.
- Build 107: App panes: the task lookup also matches affinities with a suffix (SmartTube "pkg:123"). Apps whose splash screen starts the real screen in a new task come up full screen (Android gives that task no window); nesting it into a freeform task by hand (am stack move-task) did put it in the pane but left the window manager broken (NPE/ClassCastException on remove/force-stop, needs a reboot), so such apps are closed again and the pane says it can't hold them.
- Build 108: App panes shrink the app as a whole picture instead of it re-laying itself out for the small window (cut-off, oversized text): the app is marked fixed-size (am compat FORCE_NON_RESIZE_APP; force_resizable_activities 0, enable_non_resizable_multi_window 1) and Ghost TV starts it at full-screen size itself (launch bounds + freeform in the options), so Android scales it down to the pane (size-compat). Pane cutouts (HDMI and app holes) follow the selector's rounded corners.
- Build 109: App panes: tasks are read from `am stack list` (real screen, size, window mode). Apps whose splash screen hands over to the real screen in a new task (YouTube, SmartTube) get that screen started directly at full size, so it scales into the pane too; placing a pane is one at a time (two at once raced and lost track of the window).
- Build 110: App panes stop with Multiview (placements still queued or running when it ends are dropped and their windows closed: build 109 kept relaunching apps after Home). An app that won't open in a window (SmartTube: its real screen isn't startable by other apps) is remembered and not retried, so it doesn't flash full screen over and over.
- Build 111: App panes: the "won't open in a window" check happens inside the one-at-a-time lock (a queued try slipped past it). Diagnostics for the full-size start: options and the new window's size are logged, test hook `--es winstart <pkg/cls> [--ei winmode 0|1|2]`.
- Build 112: App panes, new way: the app is marked fixed-size and opened normally, full screen (splash screens that hand over to a new task included: YouTube, SmartTube), then WinTool (runs as the shell user via app_process; Android's window-organizer API) turns its task into a window over the pane, and Android scales the full-screen layout down into it (YouTube in a quarter pane: scale 0.5, whole UI visible). A resize after the switch puts the picture in place. Replaces the launch-bounds start of builds 108-111.
- Build 113: App panes: the app window (and its cutout) is the biggest 16:9 area centred in the pane, with rounded corners (apps are scaled as a full-screen picture, so no black band). After the window switch the task is resized to a slightly different size first, since Android skips a resize to the same bounds (SmartTube's picture stayed at the top-left).
- Build 114: App panes don't resize a window again for the same pane (Android keeps a window at least its minimum height, so the bounds never matched and every pane refresh resized SmartTube again). Back twice out of an app pane only listens to the real remote (injected keys are skipped), so it can't be tested from adb.
- Build 115: The Home pane's player opens in Multiview's own task, right over it (it opened in Home's task, which brought Home up over Multiview: everything but the playing pane went black).
- Build 116: App panes fill the whole pane at any shape: the app is laid out at the pane's shape blown up to full-screen height/width (WinTool win), restarted in place (WinTool restart = the window organizer's restartTaskTopActivityProcessIfVisible, Android's size-compat restart) so that becomes its size, then shrunk onto the pane: even scaling, so app video keeps its proportions; a pane of another shape lays it out again. LaunchCover hides the setup: a screencap of the screen just before, shown as a full-screen overlay until the app is in place (agent badge raised above it).
- Build 117: LaunchCover logs its screen capture (size, time, sample pixels) and keeps the last one: the cover showed black on the TV.
- Build 118: LaunchCover gets the screen capture straight from the shell as base64 text (a PNG the shell wrote into Ghost TV's files folder couldn't be read back, so the cover was plain black).
- Build 119: Quick panel fixes: hold OK fired twice (hold-handler + long-click), so holding OK to start editing could remove the tile; tiles are now one grid so a tile moved to another line keeps focus (it was rebuilt and focus fell out, so arrows went nowhere until Up); first focus and refocus retried until they take; adding/removing tiles keeps focus on a neighbour. Same double hold fixed in the app switcher and smart home. App panes: after the size-compat restart, wait for the app's new window to have drawn (dumpsys draw state) instead of a fixed 1.75 s, which uncovered slow apps like SmartTube mid-restart; the cover lingers 700 ms and is reused by the next pane instead of dropping and re-capturing.
- Build 120: Quick panel opens on All settings again (Android's own first focus landed on the volume row and the focus retry stopped there); in Edit tiles the drag handle sits in the tile's corner so labels don't break mid-word ("Screensave r").
- Build 121: Hold OK fixed for good: a held key's repeats only count on the item where the press began. In Edit tiles, holding OK removed a tile, focus moved to the next one, and that tile took the still-held key's repeats as its own hold and went too, emptying the panel in a second. Adds an adb-only test hook (qstiles show|restore) to put the quick panel's tiles back.
- Build 122: adb-only test hook holdok <ms>: Ghost TV sends itself a held OK (down, repeats, up) to check hold behaviour exactly as the remote does it.
- Build 123: Hold OK guarded app-wide (HoldGuard): after a hold acts, every OK event belongs to it until OK is quiet for 0.5 s, so one hold can't act twice whatever the remote sends (build 121's per-item check still let a held OK wipe tile after tile in Edit tiles on the real remote). OK events are logged (GhostHold) to see what the remote sends.
- Build 124: Edit tiles: removing (or adding) a tile moves focus to its neighbour first, then changes the list, so focus never drops out and jumps up the panel and back.
- Build 125: The Edit tiles button now puts focus on the first tile (it stayed on the button, which the Add list pushes to the bottom of the panel, so Down did nothing until Up).
- Build 126: Quick panel logs keys and focus (GhostPanel) to find where focus goes when it seems frozen in Edit tiles.
- Build 127: Edit tiles: holding OK no longer removes a tile (it just picks it up, like OK). To remove one, pick it up and move it down past the last row onto the Remove box (shown only while a tile is lifted, lit while it's on it), then OK; Up puts it back.
- Build 128: Multiview app panes: Back leaves the pane (the app keeps playing) instead of going back inside the app menu by menu; Back twice quickly is the app's own Back. A window an app in a pane opens (SmartTube's player, another app) is put into that pane instead of full screen: a watcher (am stack list every 0.6 s while app panes are up) moves new full-screen tasks into the pane of their app, or the pane you're in, without restarting them.
- Build 129: Back in a Multiview app pane is the app's own Back again (no double-Back, no delay); the remote's Multiview (TV) button brings Multiview back from an app pane (also when Multiview still counts as resumed: onNewIntent).
- Build 130: Multiview counts you out of an app pane only when it has the keys again (onTopResumedActivityChanged), not on every resume: with app windows up Android keeps visible activities resumed, so moving SmartTube's player into its pane pulled Multiview over the app (and took the keys).
- Build 131: a pane's menu now starts with "Use this pane" (a slow OK twice used to land on "Full screen", which zoomed the pane and closed the other app panes); Shizuku no longer logs the every-0.6 s window queries (they pushed everything else out of the log).
- Build 132: Settings > Multiview apps: only listed apps can go in a pane (seeded once with the apps already in panes). Each is marked TV app or phone/tablet app (a TV app has a LEANBACK_LAUNCHER entry). A Multiview app is kept off Home and Apps unless "Also on Home" is on (separate from Hidden apps). Phone/tablet apps open straight into the pane as a window of its size (launch bounds + freeform mode): no fixed-size switch, no restart, no full-screen moment.
- Build 133: TV apps only in big panes (16:9 within 20%, or at least 60% of the screen: full screen, four corners, main pane); small and tall panes (side panes, halves) offer phone/tablet apps only. Settings page renamed Multiview, with the two lists (TV versions for big panes, phone/tablet versions for any pane), each row naming the version and package so an app's TV and phone versions are told apart.
- Build 134: Settings > Multiview: per-app "Size in panes" for phone/tablet apps (100/85/70/55%). Below 100% the app goes the TV apps' way: fixed-size, laid out in a window 1/size as big as the pane (at most the screen), then scaled down into it; back to 100% resets the switch and reopens it as a plain window.
- Build 135: phone apps in panes default to Auto size (laid out like a tablet filling the screen, then scaled into the pane like TV apps); Size in panes cycles Auto/100/85/70/55. Arrows, OK and Back pressed while the loading cover is up are kept and given to Multiview when it lifts (they used to go to the app opening behind it). Agent hook --es mvsize pkg=pct. microG exempted from battery optimisation on the TV (adb, not in the app).
- Build 136: probe hooks for phone-app navigation and background opening: the key service now also hears focus moves (logged as GhostFocus when --ez focusprobe true), can tap the screen (--es tap x,y) and sees every interactive window; --es bgopen pkg --es bounds l,t,r,b [--ez behind true] opens an app as a window, optionally asking Android not to bring it to the front.
- Build 137: Multiview opens apps behind itself: each app starts as a window behind Multiview (hidden ActivityOptions avoidMoveToFront), TV and scaled phone apps at their layout size just off the right edge, then shrunk into the pane; no full-screen moment, no restart, and Multiview keeps the remote while panes say Opening. Apps that still come up full screen go the old way under the cover. Focus ring: inside a phone/tablet app pane, a ring in the accent colour shows what has focus (accessibility focus events plus a 4-a-second check for scrolling), clipped to the pane; TV apps draw their own. The key service also hears focus events and may perform gestures.
- Build 138: Multiview: app panes open side by side (each app mostly waits for its own start behind Multiview; only the old full-screen way still goes one at a time), per-app error messages; the fixed-size switch is only set/reset when it is not already (each change stopped the app, forcing a ~10 s cold start); lighter polling while apps start; a window an app opens (e.g. a player) is put in its pane as soon as the accessibility service sees it, not up to 0.6 s later. Focus ring: after a move it dims, waits for the app to finish scrolling the item into view, then glides there (it used to glide to the half-visible spot and be dragged along, looking like it morphed); during scrolls it follows the item frame by frame (scroll events).
- Build 139: Multiview keeps an app window that is already exactly on its pane (left over from before Ghost TV restarted or updated) instead of closing it: closing a task stops the app, and reopening was a ~10 s cold start.
- Build 140: Multiview starts its app panes during "Setting up Multiview" (the ~9 s picture setup), hidden behind it at the spot each pane had last time (remembered per layout and pane), so the apps' ~10 s starts overlap the setup; when the layout appears each pane finds its window there (or moves it).
- Build 141: fix: apps opened behind Multiview when it was opened from Home never started (they were created under Home's screen, which hid them): WinTool homeback moves Home's root task to the bottom before each nudge. Waits up to 25 s (was 15) for an app starting cold to draw before its pane opens.
- Build 142: waits up to 60 s for an app to draw at full size before it is shrunk into its pane (shrunk before it had started, it laid itself out at the pane size: big elements, and its picture landed in the wrong place).
- Build 143: a window left on its pane is only kept if it is really scaled down into it (laid out big); one laid out at the pane's size is reopened.
- Build 144: fix: stuck in a Multiview Home pane, and its player closing on the Multiview (TV) button. The button now always brings you out of the pane you are in (Home panes ate Back, so there was no way out), and a player started in a Home pane opens as its own window over the pane (like an app pane) instead of inside Multiview's task, so bringing Multiview back no longer closes it: it keeps playing in the pane, and OK twice on the pane gives it the keys again. Ghost TV's own Multiview nudges (apps opening) no longer pull you out of a pane. Fixed two characters saved in the wrong encoding in AppWindows comments.
- Build 145: agent hook --es paneplay <file url>: plays a local test clip as if chosen in the Home pane you are in.
- Build 146: the Home pane shows its player's window through it as long as any pane player is open (it went back to drawing Home when a second player closed); removed a duplicate paneplay agent hook added in 145 (the request ran twice).
- Build 147: Multiview is a sealed mode. Starting it closes every app window left from TV mode (Ghost TV's player included); leaving it closes everything opened in it (also after a crash: a saved flag). One Ghost TV player at a time (any other stops first); the full-screen player always gets its own full-screen task (a leftover pane player came back small). Apps opened from the mini Home pane open inside that pane (scaled like an app pane, with an Opening… note), and anything else it opens is taken into the pane; Back out of the pane's player or app returns to mini Home.
- Build 148: what the Multiview Home pane has open (its player, an app it opened) follows the pane when the layout changes (2, 3 or 4 panes, a pane made full screen): the window moves/resizes with it and the player redraws at the new size. A layout without the Home pane closes them.
- Build 149: picture in picture (TV mode, not Multiview): the player's controls have a Picture in picture button; the video goes to a corner (TextureView) over an HDMI input shown full screen (chooser when more than one is on). Mini player keys: OK play/pause, left/right seek, up full screen, down next corner, Back closes it and hands the input to TCL's TV app. Settings > Picture in picture: corner, Ghost TV player on/off, other video apps listed but off. Multiview: every pane's windows (and the Home pane's player) are checked every 0.6 s and put back if they grew out of their pane (a few tries each). Agent hook --es pipplay <url> [--es pipinput <id>].
- Build 150: picture in picture sized for the TV: the mini player is 30% of the screen wide, its controls, hints and the input chooser twice as big (tested on 149: corner move, pause, Back handing HDMI 1 to TCL's TV app).
- Build 151: picture in picture is never offered or started while Multiview is open (the mini Home pane's player, or any player started then); Multiview starting still stops a mini player.
- Build 152: picture on picture (renamed on screen) no longer flickers: the video renderer starts a fresh decoder when the output changes mid-play (full-screen plane <-> the mini player's TextureView); the Realtek decoder pointed at the new output kept cycling a few old frames (seen on 150/151 with a Jellyfin video over HDMI 1, sound fine).
- Build 153: HDMI sound in picture on picture (and Multiview's HDMI pane): the TvView sets the input's volume to full after tuning and when the picture comes up (TCL kept the input muted, likely from Home's muted picture-settings restore).
- Build 154: picture on picture sound menu: Down (or Menu) on the mini player pops out a menu with Video and HDMI rows (left/right level in 10% steps, OK mute) and the corner; kept in Prefs. Video level = ExoPlayer volume, HDMI level = TvView.setStreamVolume (TCL's input session); the remote's volume still sets the TV's overall level.
- Build 155: the player's seek blurb (−10s / +30s) always fades: its 0.9 s timer restarts on every press (it was keyed on the text, so a repeat press landing as it cleared left it on screen). Full-screen player and picture on picture.
- Build 156: picture on picture HDMI level works between 0 and 100. TCL's HDMI input only does on/off (0 or 1), mixed in hardware at the TV's volume, so the TV's volume is set to the louder source and the video scaled under it; the TV's volume comes back when picture on picture ends. HDMI can't be quieter than the video while both play (the menu says so).
- Build 157: picture on picture HDMI and video levels are fully separate. The TV's volume follows HDMI's level; the video is set against it on the TV's volume curve, turned down in the player or boosted past it (LoudnessEnhancer, up to +30 dB). The 'HDMI can't be quieter' limit and its note are gone.
- Build 158: Settings > Picture on picture has a Sound section (Video and HDMI levels, mute, reset; same as the mini player's menu). Home can show the rows other apps publish for the TV's Home: 'Continue in your apps' (Watch Next) and one row per app channel ('App · Channel'), read from the TV provider with READ_EPG_DATA. Both are new Home rows (added once after Your apps); Settings > Home screen lists each app's channels with a switch.
