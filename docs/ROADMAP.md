# Ghost TV Launcher — Roadmap

Goal: a launcher that looks and feels like Google TV, runs faster, shows no ads,
is built around a Jellyfin media server, and keeps the TV from phoning home.
Target: TCL G10 (RTD6748, Android 14). No root; privileged actions go through
Shizuku (standard Shizuku or the Shizuku+ fork, whichever is running).

## Ground rules

- **Look like Google TV, built by us.** Same layout and feel (top tab bar, hero
  backdrop, rounded cards, focus zoom, round app icons). The UI is written
  from scratch in Compose for TV. Google's code and graphics are never copied.
- **Use the stock launcher, don't replace its parts.** Google TV
  (`com.google.android.apps.tv.launcherx`) stays installed and enabled. Its
  screens are opened by intent: settings, inputs, notifications, profiles,
  Gemini chat (`.gemini.chat.ChatActivity`), theme picker.
- **Everything reversible.** Packages are disabled per user
  (`pm disable-user` / `pm uninstall --user 0`) and never removed from
  /system. Each change can be undone from inside the app.
- **Performance budget.** Cold start under 1 s; 60 fps while moving focus;
  no frame over 16 ms during row scroll. Images are downsampled to the size
  they're shown at. Release builds use R8 and baseline profiles. Video
  previews use Jellyfin trickplay sprite sheets (cheap), not full video
  decode, unless the TV handles that well.

## Facts found on the TV (2026-12-04)

- Stock home: launcherx 1.0.1022477184. It also has an "Apps only" home
  (`.home.VanillaModeHomeActivity`).
- TvProvider (Watch Next / preview channels) can be read from the
  shell/Shizuku UID, but it is **empty**: apps on this TV publish "continue
  watching" to Google's servers, not to the device. So third-party "continue
  watching" rows cannot be rebuilt locally. Jellyfin rows come straight from
  the Jellyfin server instead.
- Content recognition and telemetry installed: `tv.samba.ssm.ui` (Samba TV,
  content recognition), `com.tcl.logkit` (`LogkitInputEvent` process running),
  `com.tcl.interactive`, `com.tcl.channelplus`, `com.tcl.dashboard`,
  `com.android.adservices.api`, `com.google.android.feedback`,
  `com.android.tv.feedbackconsent`.
- YouTube: `com.google.android.youtube.tv`, `com.google.android.youtube.tvmusic`
  (system), plus `com.google.android.youtube.tvunplugged` (YouTube TV, user-installed).
- Jellyfin clients: `org.jellyfin.androidtv`, `online.ghostnode.jellyfintv`.
- Screensaver: `com.google.android.apps.tv.dreamx/.service.Backdrop`.

## Decisions (2026-12-04)

- Jellyfin playback: **built-in Media3 player** for now. Later: deeper server
  integration (web UI / server-side changes), planned separately.
- Smart home: **both** Home Assistant (direct LAN control) and a Google Home
  shortcut.
- YouTube: **SmartTube** (`org.smarttube.stable` 32.80, armeabi-v7a; the TV's
  userspace is 32-bit) installed; `com.google.android.youtube.tv` removed
  for user 0. **YouTube Music is kept** until a TV-friendly, ad-free
  replacement is found (open question for v0.4).
- Privacy: disabled now for user 0 (the toggles must still exist in the
  launcher): `tv.samba.ssm.ui`, `com.tcl.logkit`, `com.tcl.interactive`,
  `com.tcl.channelplus`, `com.android.adservices.api`. TV checked
  afterwards: Home, Settings, Hulu OK, no crashes. The root daemon
  `/system_ext/bin/LogkitInputEvent` (init service) keeps running and can't
  be stopped without root; its uploader app is disabled.
  Undo: `pm enable <pkg>`. YouTube undo:
  `cmd package install-existing com.google.android.youtube.tv`.

## Milestones

### v0.2: shell and plumbing
- Fix CI: drop `android-actions/setup-android` (its `sdkmanager` exits 1);
  use the runner's preinstalled SDK; bump actions to Node-24 versions.
- Shizuku client: detect which variant is running, request permission, run a
  one-time setup (set as Home, enable the Home-key service, allow installs,
  silent self-update).
- Compose for TV home: top bar (avatar · Home · Apps · settings ·
  inputs · clock), hero backdrop, "Your apps" row (reorderable, pinnable),
  Apps tab with the full grid.
- Shortcuts into the stock launcher / system: Settings, Inputs, Notifications,
  Profiles, Gemini.
- Home key: the accessibility service catches Home and returns to us.
  Shizuku turns the service back on if the system disables it.

### v0.3: Jellyfin
- Sign in to the server (Quick Connect or username/password); token kept in
  encrypted storage.
- Rows: Continue Watching, Next Up, Latest per library, plus a hero
  carousel from the libraries.
- Thumbnails through Coil, sized to the card.
- Focus preview: trickplay frames cycle on the focused card; the hero
  backdrop crossfades.
- Select → plays right away: built-in Media3/ExoPlayer, direct play
  first, falling back to server transcode; resume position; reports
  progress and watched state back to Jellyfin.

### v0.4: YouTube replacement
- Done early: SmartTube installed, `youtube.tv` removed for user 0.
- Still to do: find a YouTube Music replacement that works with a TV remote,
  then remove `youtube.tvmusic` for user 0 (reversible).
- Morphe only patches the phone YouTube app, which isn't built for a TV
  remote. The TV-native option is **SmartTube** (open source; no ads;
  SponsorBlock; plays music too). Install it from its GitHub releases, pin it,
  and show its shortcuts.

### v0.5: Smart home and Gemini
- Quick panel (one button from anywhere): tiles for lights, scenes,
  climate, cameras.
- Backend: Home Assistant REST/WebSocket with a long-lived token *(to confirm)*.
- Gemini: tab in the top bar → stock Gemini chat activity.

### v0.6: Screensaver
- Our own `DreamService` plays user-provided videos (local folder, USB, or
  a Jellyfin library), with a clock overlay and shuffle.
- Setup flow to pick sources; set as the system screensaver through Shizuku.

### v0.7: Privacy hardening
- Privacy screen with per-item toggles, all off by default until
  confirmed: disable Samba TV, TCL logkit/interactive/channelplus/dashboard,
  adservices, feedback; turn off Google usage & diagnostics and ad
  personalization; optional Private DNS blocklist.

### Ongoing: customization
- Accent colors, backdrop source, row order and visibility, clock format,
  per-app hide/pin.
