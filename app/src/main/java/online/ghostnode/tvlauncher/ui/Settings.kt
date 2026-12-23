package online.ghostnode.tvlauncher.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.type
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import online.ghostnode.tvlauncher.*

private enum class Page { Main, Jellyfin, HomeAssistant, Screensaver, Privacy, Appearance, HiddenApps, MultiviewApps, Buttons, QuickPanel, HomeScreen, MyMedia, Sound, Picture, Diagnostics, Pip, YouTube, YouTubeMusic, QuickShare }

@Composable
fun SettingsScreen(prefs: Prefs, initialPage: Pair<String, Long>? = null, onAccent: (Long) -> Unit, onClose: () -> Unit) {
    var page by remember(initialPage) { mutableStateOf(Page.entries.firstOrNull { it.name == initialPage?.first } ?: Page.Main) }
    BackHandler { if (page == Page.Main) onClose() else page = Page.Main }
    Box(Modifier.fillMaxSize().background(Bg)) {
        Row(Modifier.fillMaxSize().padding(horizontal = 80.dp, vertical = 50.dp)) {
            Column(Modifier.width(360.dp)) {
                Text("Ghost TV", style = Type.heroTitle.copy(fontSize = Type.heroTitle.fontSize * 0.7f))
                Spacer(Modifier.height(6.dp))
                Text("Settings", style = Type.heroSub.copy(color = TextMid))
                Spacer(Modifier.height(24.dp))
                Text(when (page) {
                    Page.Main -> "Pick a section on the right. Back returns to Home."
                    Page.Jellyfin -> "Connect to your Jellyfin server. Quick Connect lets you approve from your phone, no typing."
                    Page.HomeAssistant -> "Create a long-lived access token in Home Assistant → your profile → Security. Then pick the dashboards and devices Ghost TV may show; everything else stays hidden."
                    Page.Screensaver -> "Screensaver and sleep times are set here (Never = stays on). Put videos in /sdcard/Movies/GhostSaver or a GhostSaver folder on a USB drive, or use random Jellyfin videos."
                    Page.Privacy -> "Each switch turns a TV service on or off for your user. Nothing is uninstalled; you can switch it back any time."
                    Page.Appearance -> "Size, colours, focus zoom, profile picture, player colour and clock. Changes show right away."
                    Page.YouTube -> "YouTube plays in Ghost TV's own player. The YouTube part comes from SmartTube (open source, by yuliskov) as a plugin Ghost TV downloads and keeps up to date, signed with Ghost TV's own key. Signing in uses a code you enter on your phone; Ghost TV never sees your password."
                    Page.YouTubeMusic -> "YouTube Music in Ghost TV: your music, mixes and playlists, Explore, search, lyrics beside the cover art, and the video when you want it. It plays through its own plugin (SmartTube's open-source library, updated like the YouTube one). It uses your YouTube sign-in unless you give it its own account."
                    Page.QuickShare -> "A phone's first share asks you, with the PIN its screen shows; OK allows that phone from then on. Allowed phones share straight in until you revoke them here; a revoked or new phone is asked again."
                    Page.Diagnostics -> "Ghost TV keeps a log of what the TV is doing in /sdcard/GhostTV/logs, up to about 470 MB, oldest deleted first. It survives restarts, so freezes and surprise reboots can be traced. Nothing leaves the TV."
                    Page.Picture -> "Pick any picture on the TV or a USB drive. It's copied into Ghost TV, so you can remove the original."
                    Page.HomeScreen -> "Turn Home rows and top-bar buttons on or off and move them up or down. The welcome text shows when nothing is selected."
                    Page.MyMedia -> "Which of your Jellyfin libraries show in the My media row on Home. Hiding one only takes it off Home; nothing changes on your server. You can also hold OK on one in the row to hide it."
                    Page.Sound -> "Sounds for moving around Ghost TV, and a level for each kind of sound. The TV's volume stays the main one: a level here only makes that kind quieter than the rest, in every app."
                    Page.HiddenApps -> "Hidden apps don't show on Home or in Apps. Select one to show it again."
                    Page.MultiviewApps -> "Two lists of apps Multiview panes may show. TV apps go in big panes: full screen, the four corners and the main pane (scaled to fit; they restart once when placed). Phone and tablet apps go in any pane, and are the only choice for small or tall ones (side panes, halves): they lay themselves out for the pane. A Multiview app stays off Home and Apps unless \"Also on Home\" is on; that's separate from Hidden apps."
                    Page.QuickPanel -> "The panel that opens from the gear on Home, by holding Home, or with the remote's Settings button. In the panel, hold OK on any tile (or pick Edit tiles) to add, remove and reorder tiles."
                    Page.Pip -> "Picture on picture plays a video in a corner over an HDMI input (TV mode only, not in Multiview). Start it from the player's controls. On the mini player: OK play/pause, left/right seek, up full screen, down opens its sound menu (video and HDMI each get a level and mute; the corner is there too), Back closes it and keeps the HDMI input on."
                    Page.Buttons -> "Pick \"Add a button\", press the remote button you want to change, then choose what it should do. Needs the Ghost TV accessibility service (turned on with Home)."
                }, style = Type.body)
            }
            Spacer(Modifier.width(60.dp))
            Box(Modifier.weight(1f)) {
                when (page) {
                    Page.Main -> MainPage(prefs) { page = it }
                    Page.Jellyfin -> JellyfinPage(prefs) { page = Page.Main }
                    Page.HomeAssistant -> HaPage(prefs) { page = Page.Main }
                    Page.Screensaver -> SaverPage(prefs)
                    Page.Privacy -> PrivacyPage()
                    Page.Appearance -> AppearancePage(prefs, onAccent) { page = Page.Picture }
                    Page.HiddenApps -> HiddenAppsPage(prefs)
                    Page.MyMedia -> MyMediaPage(prefs)
                    Page.Sound -> SoundPage(prefs)
                    Page.MultiviewApps -> MultiviewAppsPage(prefs)
                    Page.Buttons -> ButtonsPage()
                    Page.QuickPanel -> QuickPanelPage(prefs)
                    Page.HomeScreen -> HomeScreenPage(prefs)
                    Page.Picture -> PicturePage(prefs) { page = Page.Appearance }
                    Page.Diagnostics -> DiagnosticsPage(prefs)
                    Page.Pip -> PipPage(prefs)
                    Page.YouTube -> YouTubePage()
                    Page.YouTubeMusic -> YouTubeMusicPage()
                    Page.QuickShare -> QuickSharePage()
                }
            }
        }
    }
}

@Composable
private fun SettingRow(icon: ImageVector, title: String, sub: String? = null, trailing: (@Composable () -> Unit)? = null, onClick: () -> Unit) {
    var focused by remember { mutableStateOf(false) }
    val shape = RoundedCornerShape(14.dp)
    Row(Modifier.fillMaxWidth().focusGlow(shape, 1.02f) { focused = it }.background(if (focused) online.ghostnode.tvlauncher.ui.Palette.highlight else Surface2)
        .clickable(interactionSource = null, indication = null, onClick = onClick)
        .padding(horizontal = 22.dp, vertical = 16.dp), verticalAlignment = Alignment.CenterVertically) {
        val fg = if (focused) online.ghostnode.tvlauncher.ui.Palette.onHighlight else TextHi
        Icon(icon, null, tint = fg, modifier = Modifier.size(28.dp))
        Spacer(Modifier.width(18.dp))
        Column(Modifier.weight(1f)) {
            Text(title, style = Type.label.copy(color = fg))
            if (sub != null) Text(sub, style = Type.small.copy(color = if (focused) online.ghostnode.tvlauncher.ui.Palette.onHighlight.copy(alpha = 0.67f) else TextMid))
        }
        trailing?.invoke()
    }
}

/** Bumped by "Reset sound": the level rows read their prefs again. */
private var pipSoundReset by mutableIntStateOf(0)

/** A sound level for picture on picture: Left/Right 10% at a time, OK mutes. The mini player's sound menu sets the same. */
@Composable
private fun PipLevelRow(icon: ImageVector, label: String, level0: Int, muted0: Boolean, setLevel: (Int) -> Unit, setMuted: (Boolean) -> Unit,
    sub: String = "◀ ▶ level · OK mute · the same levels as the mini player's sound menu", onOk: (() -> Unit)? = null) {
    var level by remember(pipSoundReset) { mutableIntStateOf(level0.coerceIn(0, 100)) }
    var muted by remember(pipSoundReset) { mutableStateOf(muted0) }
    var focused by remember { mutableStateOf(false) }
    Box(Modifier.onFocusChanged { focused = it.hasFocus }.onPreviewKeyEvent { e ->
        val d = when (e.nativeKeyEvent.keyCode) {
            android.view.KeyEvent.KEYCODE_DPAD_LEFT -> -10
            android.view.KeyEvent.KEYCODE_DPAD_RIGHT -> 10
            else -> return@onPreviewKeyEvent false
        }
        if (e.nativeKeyEvent.action == android.view.KeyEvent.ACTION_DOWN) {
            level = (level + d).coerceIn(0, 100); muted = false; setLevel(level); setMuted(false)
        }
        true
    }) {
        SettingRow(if (muted) Icons.Rounded.VolumeOff else icon, label,
            sub,
            trailing = {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.width(180.dp).height(8.dp).clip(RoundedCornerShape(4.dp)).background(if (focused) Color(0x33000000) else Color(0x33FFFFFF))) {
                        Box(Modifier.fillMaxWidth(if (muted) 0f else level / 100f).fillMaxHeight().background(Color(0xFF6E8BFF)))
                    }
                    Spacer(Modifier.width(16.dp))
                    Text(if (muted) "Muted" else "$level%", style = Type.label.copy(color = if (muted) Color(0xFFE5484D) else if (focused) online.ghostnode.tvlauncher.ui.Palette.onHighlight else TextHi), modifier = Modifier.width(110.dp))
                }
            }) { if (onOk != null) onOk() else { muted = !muted; setMuted(muted) } }
    }
}

@Composable
private fun SoundPage(prefs: Prefs) {
    val ctx = LocalContext.current
    val nav = online.ghostnode.tvlauncher.core.NavSounds
    val levels = online.ghostnode.tvlauncher.core.SoundLevels
    val shell = remember { online.ghostnode.tvlauncher.core.Shell.available }
    var on by remember { mutableStateOf(prefs.navSounds) }
    LazyColumn(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        item {
            var bar by remember { mutableStateOf(prefs.volumePanel) }
            SettingRow(Icons.Rounded.Tune, "Ghost TV's volume bar", if (bar) "Shows when you change the volume, in any app. Press the three-lines or gear button while it's up for these levels" else "Off: the TV's own bar only",
                trailing = { Switch(bar, null) }) { bar = !bar; prefs.volumePanel = bar }
        }
        item {
            SettingRow(Icons.Rounded.MusicNote, "Navigation sounds", "Soft sounds when you move, select and go back in Ghost TV. Silent over a video",
                trailing = { Switch(on, null) }) { on = !on; prefs.navSounds = on; nav.apply(ctx) }
        }
        if (on) item {
            LevelRow(Icons.Rounded.VolumeUp, "Navigation sound level", prefs.navSoundLevel, "◀ ▶ level · OK plays it", { nav.sample() }) {
                prefs.navSoundLevel = it; nav.apply(ctx); nav.sample()
            }
        }
        items(online.ghostnode.tvlauncher.core.SoundLevels.Kind.entries.toList(), key = { it.key }) { k ->
            val alerts = k == online.ghostnode.tvlauncher.core.SoundLevels.Kind.Alerts
            LevelRow(when (k.key) {
                "alerts" -> Icons.Rounded.Notifications
                "assistant" -> Icons.Rounded.Mic
                "calls" -> Icons.Rounded.Alarm
                else -> Icons.Rounded.Tv
            }, k.title, prefs.soundLevel(k.key), if (!shell) "Needs Shizuku running" else when (k.key) {
                "alerts" -> "Notification sounds and Claude's badge · OK plays it"
                "assistant" -> "What the assistant says and its tones"
                "calls" -> "Apps that ring, call or wake you"
                else -> "The TV's own clicks and tones"
            }, { if (alerts) online.ghostnode.tvlauncher.AgentBadge.chime() }) { prefs.setSoundLevel(k.key, it); levels.apply() }
        }
    }
}

/** A sound level, 0-100%: Left/Right 10% at a time. */
@Composable
private fun LevelRow(icon: ImageVector, label: String, level0: Int, sub: String, onOk: () -> Unit, setLevel: (Int) -> Unit) {
    // OK never mutes here: 0% does.
    PipLevelRow(icon, label, level0, false, setLevel, {}, sub, onOk)
}

@Composable
private fun PipPage(prefs: Prefs) {
    val ctx = LocalContext.current
    var player by remember { mutableStateOf(prefs.pipPlayer) }
    var corner by remember { mutableStateOf(prefs.pipCorner.coerceIn(0, 3)) }
    val others = remember { online.ghostnode.tvlauncher.Pip.videoApps(ctx) }
    val focus = remember { androidx.compose.ui.focus.FocusRequester() }
    LaunchedEffect(Unit) { delay(50); runCatching { focus.requestFocus() } }
    LazyColumn(verticalArrangement = Arrangement.spacedBy(12.dp), contentPadding = PaddingValues(bottom = 40.dp)) {
        item {
            Box(Modifier.focusRequester(focus)) {
                SettingRow(Icons.Rounded.PictureInPictureAlt, "Corner", "${online.ghostnode.tvlauncher.Pip.CORNERS[corner]} · select to change (also in the mini player's sound menu: Down)") {
                    corner = (corner + 1) % 4; prefs.pipCorner = corner
                }
            }
        }
        item { Text("Sound", style = Type.label.copy(color = TextMid), modifier = Modifier.padding(top = 12.dp)) }
        item {
            PipLevelRow(Icons.Rounded.Movie, "Video", prefs.pipVideoVol, prefs.pipVideoMute,
                { prefs.pipVideoVol = it }, { prefs.pipVideoMute = it })
        }
        item {
            PipLevelRow(Icons.Rounded.Input, "HDMI", prefs.pipHdmiVol, prefs.pipHdmiMute,
                { prefs.pipHdmiVol = it }, { prefs.pipHdmiMute = it })
        }
        item {
            SettingRow(Icons.Rounded.RestartAlt, "Reset sound", "Both at 100%, nothing muted") {
                prefs.pipVideoVol = 100; prefs.pipHdmiVol = 100; prefs.pipVideoMute = false; prefs.pipHdmiMute = false
                pipSoundReset++
            }
        }
        item { Text("Players that can do it", style = Type.label.copy(color = TextMid), modifier = Modifier.padding(top = 12.dp)) }
        item {
            SettingRow(Icons.Rounded.PlayCircle, "Ghost TV player", if (player) "On: the player's controls have a Picture on picture button" else "Off",
                trailing = { Switch(player, null) }) { player = !player; prefs.pipPlayer = player }
        }
        if (others.isNotEmpty()) item { Text("Other video apps · not available yet", style = Type.label.copy(color = TextMid), modifier = Modifier.padding(top = 12.dp)) }
        items(others.size) { i ->
            val (_, label) = others[i]
            SettingRow(Icons.Rounded.Apps, label, "Coming later: only Ghost TV's player for now",
                trailing = { Switch(false, null, enabled = false) }) {
                online.ghostnode.tvlauncher.core.Notify.toast("Only Ghost TV's player can do picture on picture for now")
            }
        }
    }
}

@Composable
private fun MainPage(prefs: Prefs, go: (Page) -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var homeOn by remember { mutableStateOf(SystemActions.isGhostHome(ctx)) }
    var ghNow by remember { mutableStateOf(prefs.googleHomeNowPlaying) }
    var status by remember { mutableStateOf("") }
    val shizuku = ShizukuShell.hasPermission()
    val version = remember { ctx.packageManager.getPackageInfo(ctx.packageName, 0).versionName }
    val focus = remember { androidx.compose.ui.focus.FocusRequester() }
    LaunchedEffect(Unit) { delay(50); runCatching { focus.requestFocus() } }

    LazyColumn(verticalArrangement = Arrangement.spacedBy(12.dp), contentPadding = PaddingValues(bottom = 40.dp)) {
        item { Column { ShizukuStatusRow() } }
        item {
            Box(Modifier.focusRequester(focus)) {
                SettingRow(Icons.Rounded.Home, if (homeOn) "Ghost TV is your Home screen" else "Make Ghost TV my Home screen",
                    if (!shizuku) "Needs Shizuku running" else if (homeOn) "Select to turn Google TV back on and give it Home" else "Disables Google TV + Google setup for your user (reversible). Google's quick panel, profiles and Gemini chat go away while off") {
                    if (homeOn) SystemActions.releaseHome { prefs.keepGoogleTv = false; scope.launch { homeOn = false; status = if (it) "Home returned to Google TV" else "Failed" } }
                    else SystemActions.takeHome { scope.launch { homeOn = it; status = if (it) "Ghost TV is now Home" else "Failed (is Shizuku running?)" } }
                }
            }
        }
        item {
            SettingRow(Icons.Rounded.Cast, "Show what's playing in Google Home", if (ghNow)
                "On: while the player is open, the Google Home app shows the title, artwork and timeline, and can play, pause, seek and stop it"
                else "Off: Google Home shows nothing playing",
                trailing = { Switch(ghNow, null) }) { ghNow = !ghNow; prefs.googleHomeNowPlaying = ghNow }
        }
        if (homeOn) item {
            var gem by remember { mutableStateOf(prefs.geminiAnswers) }
            SettingRow(Icons.Rounded.AutoAwesome, "Gemini's full answers", if (gem) "Google TV's app is switched on while Gemini answers, then off again" else "Off: Gemini can only do basic requests, Google TV's app stays off",
                trailing = { Switch(gem, null) }) { gem = !gem; prefs.geminiAnswers = gem }
        }
        item { SettingRow(Icons.Rounded.VideoLibrary, "Jellyfin", if (prefs.jfToken.isNotBlank()) "Signed in as ${prefs.jfUserName} · ${prefs.jfServer}" else "Not connected") { go(Page.Jellyfin) } }
        item { SettingRow(Icons.Rounded.ViewAgenda, "Home screen", "Row order, top bar buttons, welcome text, previews") { go(Page.HomeScreen) } }
        item { SettingRow(Icons.Rounded.Dashboard, "Quick settings panel", "Tiles, side, size, volume, notifications") { go(Page.QuickPanel) } }
        item { SettingRow(Icons.Rounded.PictureInPictureAlt, "Picture on picture", "A video in a corner over HDMI · ${online.ghostnode.tvlauncher.Pip.CORNERS[prefs.pipCorner.coerceIn(0, 3)].lowercase()}") { go(Page.Pip) } }
        item { SettingRow(Icons.Rounded.SettingsRemote, "Remote buttons", "Remap buttons to apps or actions") { go(Page.Buttons) } }
        item { SettingRow(Icons.Rounded.Lightbulb, "Smart home", if (prefs.haUrl.isNotBlank()) "Home Assistant · ${prefs.haShown.size} devices, ${prefs.haDashboards.size} dashboards shown" else "Home Assistant not connected") { go(Page.HomeAssistant) } }
        item { SettingRow(Icons.Rounded.Movie, "Screensaver & sleep", "When they start, and your own videos") { go(Page.Screensaver) } }
        item { SettingRow(Icons.Rounded.VolumeUp, "Sound", "Navigation sounds, notification and assistant volume") { go(Page.Sound) } }
        item { SettingRow(Icons.Rounded.Palette, "Appearance", "Size, colours, focus zoom, profile picture, player") { go(Page.Appearance) } }
        item { SettingRow(Icons.Rounded.Shield, "Privacy", "Turn TV tracking services on or off") { go(Page.Privacy) } }
        item { SettingRow(Icons.Rounded.VisibilityOff, "Hidden apps", "${prefs.hidden.size} hidden") { go(Page.HiddenApps) } }
        if (prefs.jfToken.isNotBlank()) item { SettingRow(Icons.Rounded.VideoLibrary, "My media", "Which libraries show on Home") { go(Page.MyMedia) } }
        item { SettingRow(Icons.Rounded.SpaceDashboard, "Multiview", "Apps for panes: ${prefs.mvApps.size} allowed · ${online.ghostnode.tvlauncher.Apps.mvOnly(prefs).size} kept off Home") { go(Page.MultiviewApps) } }
        item {
            val qs = online.ghostnode.tvlauncher.QuickShare
            var on by remember { mutableStateOf(qs.on(ctx)) }
            val n = remember { qs.devices(ctx).size }
            SettingRow(Icons.Rounded.Share, "Quick Share",
                if (on) "On: phones on this network see \"${qs.name(ctx)}\" in Quick Share. Links play here, files go to Downloads" +
                    ". A new phone is asked once; OK allows it from then on"
                else "Off: the TV doesn't show up in Quick Share",
                trailing = { Switch(on, null) }) { on = !on; qs.setOn(ctx, on) }
            var remotes by remember { mutableStateOf(online.ghostnode.tvlauncher.RemoteServer.phones(ctx).values.toList()) }
            var forget by remember { mutableStateOf(false) }
            SettingRow(Icons.Rounded.PhonelinkLock, "Phone remotes (Ghost Remote app)",
                if (remotes.isEmpty()) "None paired: open Ghost Remote on your phone and enter the code the TV shows"
                else if (forget) "Select again to unpair ${remotes.size} phone(s)" else remotes.joinToString() + " · select to unpair") {
                if (remotes.isEmpty()) return@SettingRow
                if (forget) { online.ghostnode.tvlauncher.RemoteServer.forgetPhones(ctx); remotes = emptyList(); forget = false } else forget = true
            }
            var reach by remember { mutableStateOf(prefs.reachableOff) }
            SettingRow(Icons.Rounded.PowerSettingsNew, "Reachable while the TV is off",
                if (reach) "On: allowed phones can share to it and the phone remote can turn it on" else "Off: the TV is off the network while it sleeps, as TCL set it",
                trailing = { Switch(reach, null) }) {
                reach = !reach; prefs.reachableOff = reach
                val r = reach; kotlin.concurrent.thread { online.ghostnode.tvlauncher.core.Power.reachableWhileOff(r) }
            }
            SettingRow(Icons.Rounded.PhonelinkLock, "Allowed phones", if (n == 0) "None yet: a phone's first share asks you" else "$n allowed · see, and revoke") { go(Page.QuickShare) }
        }
        item { SettingRow(Icons.Rounded.SmartDisplay, "YouTube", "Plugin ${online.ghostnode.tvlauncher.YouTubePlugin.installedName(ctx) ?: "not installed"} · sign in, links, updates") { go(Page.YouTube) } }
        item { SettingRow(Icons.Rounded.LibraryMusic, "YouTube Music", "Plugin ${online.ghostnode.tvlauncher.MusicPlugin.installedName(ctx) ?: "not installed"} · account, video, lyrics, updates") { go(Page.YouTubeMusic) } }
        item { SettingRow(Icons.Rounded.BugReport, "Diagnostics", "Problem log, restart history, report a problem") { go(Page.Diagnostics) } }
        item {
            var auto by remember { mutableStateOf(online.ghostnode.tvlauncher.Updater.autoOn(ctx)) }
            SettingRow(Icons.Rounded.Update, "Automatic updates", if (auto) "On: goes in while the TV is off, never while you're watching"
                else "Off: Ghost TV only updates when you check below", trailing = { Switch(auto, null) }) {
                auto = !auto; online.ghostnode.tvlauncher.Updater.setAuto(ctx, auto)
            }
        }
        item {
            var last by remember { mutableStateOf(online.ghostnode.tvlauncher.Updater.lastResult(ctx)) }
            LaunchedEffect(Unit) { while (true) { delay(2000); last = online.ghostnode.tvlauncher.Updater.lastResult(ctx) } }
            SettingRow(Icons.Rounded.SystemUpdate, "Check for updates", "Version $version · last check: $last") {
                online.ghostnode.tvlauncher.Updater.maybeCheck(ctx, force = true); status = "Checking… if there's an update it goes in now, and the app restarts"
            }
        }
        if (!homeOn) item { SettingRow(Icons.Rounded.Tv, "Open Google TV home", "The stock launcher is still here if you need it") { SystemActions.openGoogleTv(ctx) } }
        item { SettingRow(Icons.Rounded.Settings, "Android TV settings") { SystemActions.openSettings(ctx) } }
        if (status.isNotBlank()) item { Text(status, style = Type.body.copy(color = LocalAccent.current)) }
    }
}

@Composable
private fun Field(label: String, value: String, password: Boolean = false, onChange: (String) -> Unit) {
    OutlinedTextField(value, onChange, label = { Text(label) }, singleLine = true,
        visualTransformation = if (password) PasswordVisualTransformation() else androidx.compose.ui.text.input.VisualTransformation.None,
        keyboardOptions = KeyboardOptions(keyboardType = if (password) KeyboardType.Password else KeyboardType.Uri, imeAction = ImeAction.Done),
        modifier = Modifier.fillMaxWidth())
}

@Composable
private fun JellyfinPage(prefs: Prefs, done: () -> Unit) {
    val jf = remember { Jellyfin(prefs) }
    val scope = rememberCoroutineScope()
    var servers by remember { mutableStateOf<List<Jellyfin.Server>?>(null) }
    var url by remember { mutableStateOf(prefs.jfServer) }
    var user by remember { mutableStateOf(prefs.jfUserName) }
    var pw by remember { mutableStateOf("") }
    var qcCode by remember { mutableStateOf<String?>(null) }
    var msg by remember { mutableStateOf("") }

    LaunchedEffect(Unit) { servers = withContext(Dispatchers.IO) { jf.discover() } }

    LazyColumn(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        if (jf.signedIn) item {
            SettingRow(Icons.Rounded.Logout, "Sign out of ${prefs.jfUserName}", prefs.jfServer) { jf.signOut(); msg = "Signed out"; done() }
        }
        if (jf.signedIn) item {
            var z by remember { mutableIntStateOf(prefs.webZoom) }
            SettingRow(Icons.Rounded.ZoomIn, "Pop-up page size", "$z% · how big your server's pages look in the pop-up · select to change") {
                val opts = listOf(60, 70, 80, 90, 100); z = opts[(opts.indexOf(z) + 1) % opts.size]; prefs.webZoom = z
            }
        }
        item { Text(if (servers == null) "Looking for servers on your network…" else "Found ${servers!!.size} server(s)", style = Type.rowTitle) }
        items(servers ?: emptyList()) { s -> SettingRow(Icons.Rounded.Dns, s.name, s.address) { url = s.address; msg = "Selected ${s.name}" } }
        item { Field("Server address (e.g. http://192.168.1.10:8096)", url) { url = it } }
        item {
            SettingRow(Icons.Rounded.PhonelinkLock, "Sign in with Quick Connect", "Approve the code from the Jellyfin app or web on your phone") {
                scope.launch {
                    msg = "Starting Quick Connect…"
                    val r = withContext(Dispatchers.IO) { jf.quickConnectStart(url) }
                    if (r == null) { msg = "Quick Connect isn't enabled on the server (Dashboard → General). Use username/password."; return@launch }
                    qcCode = r.second; msg = "Enter code ${r.second} in Jellyfin → Settings → Quick Connect"
                    repeat(120) {
                        delay(2500)
                        if (withContext(Dispatchers.IO) { jf.quickConnectPoll(url, r.first) }) { msg = "Signed in as ${prefs.jfUserName}"; qcCode = null; done(); return@launch }
                    }
                    msg = "Quick Connect timed out"; qcCode = null
                }
            }
        }
        qcCode?.let { c -> item { Text(c, style = Type.heroTitle.copy(color = LocalAccent.current)) } }
        item { Field("Username", user) { user = it } }
        item { Field("Password", pw, password = true) { pw = it } }
        item {
            SettingRow(Icons.Rounded.Login, "Sign in with username and password") {
                scope.launch {
                    msg = "Signing in…"
                    val ok = withContext(Dispatchers.IO) { jf.login(url, user, pw) }
                    msg = if (ok) "Signed in as ${prefs.jfUserName}" else "Sign-in failed: check address, username and password"
                    if (ok) done()
                }
            }
        }
        if (msg.isNotBlank()) item { Text(msg, style = Type.body.copy(color = LocalAccent.current)) }
    }
}

@Composable
private fun HaPage(prefs: Prefs, done: () -> Unit) {
    val ha = remember { HomeAssistant(prefs) }
    val scope = rememberCoroutineScope()
    var url by remember { mutableStateOf(prefs.haUrl.ifBlank { "http://homeassistant.local:8123" }) }
    var token by remember { mutableStateOf(prefs.haToken) }
    var msg by remember { mutableStateOf("") }
    var all by remember { mutableStateOf<List<HomeAssistant.Entity>?>(null) }
    var dashes by remember { mutableStateOf<List<HomeAssistant.Dashboard>?>(null) }
    var shown by remember { mutableStateOf(prefs.haShown) }
    var dashOn by remember { mutableStateOf(prefs.haDashboards) }
    var start by remember { mutableStateOf(prefs.haStartView) }
    var rooms by remember { mutableStateOf(prefs.haGroupRooms) }
    var filter by remember { mutableIntStateOf(0) }             // 0 all, 1 shown, 2 hidden
    var open by remember { mutableStateOf<Set<String>>(emptySet()) } // expanded rooms
    var connected by remember { mutableStateOf(ha.configured) }
    var editConn by remember { mutableStateOf(false) }
    val firstFocus = remember { androidx.compose.ui.focus.FocusRequester() }
    LaunchedEffect(Unit) { if (connected) { delay(80); runCatching { firstFocus.requestFocus() } } }

    suspend fun load() {
        all = withContext(Dispatchers.IO) { ha.states() } ?: run { msg = "Couldn't reach Home Assistant at ${prefs.haUrl}"; null }
        dashes = withContext(Dispatchers.IO) { ha.dashboards() }
        dashes?.let { d -> prefs.haDashboardTitles = d.associate { it.path to it.title } }
    }
    LaunchedEffect(connected) { if (connected) load() }
    fun setWhere(id: String, w: Int) { shown = if (w == 0) shown - id else shown + (id to w); prefs.haShown = shown }
    fun whereLabel(w: Int) = when (w) { 0 -> "Hidden"; Prefs.HA_TAB -> "Smart Home tab"; Prefs.HA_PANEL -> "Quick panel"; else -> "Tab + panel" }
    // Hidden -> tab + panel -> tab only -> panel only -> hidden
    fun next(w: Int) = when (w) { 0 -> 3; 3 -> Prefs.HA_TAB; Prefs.HA_TAB -> Prefs.HA_PANEL; else -> 0 }

    LazyColumn(verticalArrangement = Arrangement.spacedBy(12.dp), contentPadding = PaddingValues(bottom = 60.dp)) {
        // Once connected, the address and token fold away (no keyboard popping up on every visit).
        if (connected && !editConn) item {
            Box(Modifier.focusRequester(firstFocus)) {
                SettingRow(Icons.Rounded.CheckCircle, "Connected to Home Assistant", "${prefs.haUrl} · select to change the address or token") { editConn = true }
            }
        }
        if (!connected || editConn) {
        item { Field("Home Assistant address", url) { url = it } }
        item { Field("Long-lived access token", token, password = true) { token = it } }
        item {
            SettingRow(Icons.Rounded.Link, if (connected) "Test and save" else "Test and save") {
                scope.launch {
                    msg = "Testing…"
                    val ok = withContext(Dispatchers.IO) { ha.test(url, token) }
                    if (ok) { prefs.haUrl = url; prefs.haToken = token; connected = true; editConn = false; msg = "Connected"; load() }
                    else msg = "Couldn't connect: check the address and token"
                }
            }
        }
        }
        if (msg.isNotBlank()) item { Text(msg, style = Type.body.copy(color = LocalAccent.current)) }
        if (!connected) return@LazyColumn

        // ---- Smart Home tab ----
        item { Text("Smart Home tab", style = Type.rowTitle, modifier = Modifier.padding(top = 12.dp)) }
        item {
            val views = listOf("") + dashOn
            val titles = dashes?.associate { it.path to it.title } ?: prefs.haDashboardTitles
            SettingRow(Icons.Rounded.Start, "Opens on", if (start == "") "Devices (Ghost TV tiles)" else "Dashboard: ${titles[start] ?: start}") {
                start = views[(views.indexOf(start) + 1) % views.size]; prefs.haStartView = start
            }
        }
        item {
            SettingRow(Icons.Rounded.MeetingRoom, "Group devices by room", if (rooms) "Rooms from Home Assistant's areas" else "One list, A to Z",
                trailing = { Switch(rooms, null) }) { rooms = !rooms; prefs.haGroupRooms = rooms }
        }

        // ---- Dashboards ----
        item { Text("Dashboards", style = Type.rowTitle, modifier = Modifier.padding(top = 12.dp)) }
        item { Text("Turned-on dashboards get a button at the top of the Smart Home tab. What's on them is set up in Home Assistant.", style = Type.small) }
        when (val d = dashes) {
            null -> item { Text("Loading dashboards…", style = Type.small) }
            else -> items(d, key = { "d:" + it.path }) { db ->
                val on = db.path in dashOn
                SettingRow(Icons.Rounded.Dashboard, db.title, "/${db.path}", trailing = { Switch(on, null) }) {
                    dashOn = if (on) dashOn - db.path else dashOn + db.path; prefs.haDashboards = dashOn
                    if (on && start == db.path) { start = ""; prefs.haStartView = "" }
                }
            }
        }

        // ---- Devices ----
        item { Text("Devices", style = Type.rowTitle, modifier = Modifier.padding(top = 12.dp)) }
        item { Text("Everything starts hidden, new devices too. Select a device to change where it shows: Smart Home tab + quick panel, tab only, quick panel only, or hidden. A room opens when you select it.", style = Type.small) }
        item {
            SettingRow(Icons.Rounded.FilterList, "Show", listOf("All devices", "Only shown ones", "Only hidden ones")[filter] + " · ${shown.size} shown") {
                filter = (filter + 1) % 3
            }
        }
        val list = all
        if (list == null) item { Text("Loading devices…", style = Type.small) }
        else {
            val filtered = list.filter { when (filter) { 1 -> it.id in shown; 2 -> it.id !in shown; else -> true } }
            filtered.groupBy { it.area ?: "No room" }.forEach { (room, ents) ->
                val isOpen = room in open || filter == 1
                val nShown = ents.count { it.id in shown }
                item(key = "r:$room") {
                    SettingRow(if (isOpen) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore, room, "${ents.size} devices · $nShown shown") {
                        open = if (room in open) open - room else open + room
                    }
                }
                if (isOpen) {
                    item(key = "a:$room") {
                        Row(horizontalArrangement = Arrangement.spacedBy(12.dp), modifier = Modifier.padding(start = 40.dp)) {
                            Box(Modifier.weight(1f)) { SettingRow(Icons.Rounded.Visibility, "Show all in $room") { ents.forEach { if (it.id !in shown) setWhere(it.id, 3) } } }
                            Box(Modifier.weight(1f)) { SettingRow(Icons.Rounded.VisibilityOff, "Hide all in $room") { ents.forEach { setWhere(it.id, 0) } } }
                        }
                    }
                    items(ents, key = { "e:" + it.id }) { e ->
                        val w = shown[e.id] ?: 0
                        Box(Modifier.padding(start = 40.dp)) {
                            SettingRow(online.ghostnode.tvlauncher.ui.iconFor(e), e.name, "${e.id} · ${e.summary}",
                                trailing = { Text(whereLabel(w), style = Type.label.copy(color = if (w == 0) TextMid else LocalAccent.current)) }) {
                                setWhere(e.id, next(w))
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SaverPage(prefs: Prefs) {
    val scope = rememberCoroutineScope()
    var msg by remember { mutableStateOf("") }
    var folder by remember { mutableStateOf(prefs.saverFolder) }
    var useJf by remember { mutableStateOf(prefs.saverUseJellyfin) }
    var clock by remember { mutableStateOf(prefs.saverClock) }
    var managed by remember { mutableStateOf(prefs.powerManaged) }
    var saverMin by remember { mutableStateOf(prefs.saverAfterMin) }
    var sleepMin by remember { mutableStateOf(prefs.sleepAfterMin) }
    fun apply() { scope.launch(Dispatchers.IO) { SystemActions.applyPower(prefs) } }
    fun label(m: Int, none: String) = when { m == 0 -> none; m < 60 -> "$m min"; else -> "${m / 60} h" }
    LazyColumn(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        // Ghost TV's own timers (the TV's started the screensaver at 10 min and slept at ~19).
        item { SettingRow(Icons.Rounded.Timer, "Start screensaver after", if (managed) label(saverMin, "Never") else "The TV's own setting") {
            val opts = listOf(0, 5, 10, 15, 30, 60)
            saverMin = opts[(opts.indexOf(saverMin) + 1) % opts.size]; prefs.saverAfterMin = saverMin
            managed = true; prefs.powerManaged = true; apply()
        } }
        item { SettingRow(Icons.Rounded.Bedtime, "Put the TV to sleep after", if (managed) label(sleepMin, "Never") + (if (sleepMin > 0) " without input" else "") else "The TV's own setting") {
            val opts = listOf(0, 30, 60, 120, 240)
            sleepMin = opts[(opts.indexOf(sleepMin) + 1) % opts.size]; prefs.sleepAfterMin = sleepMin
            managed = true; prefs.powerManaged = true; apply()
        } }
        if (managed) item { SettingRow(Icons.Rounded.Undo, "Use the TV's own screensaver and sleep settings", "As they were before Ghost TV") {
            managed = false; scope.launch(Dispatchers.IO) { SystemActions.restorePower(prefs) }
        } }
        item { SettingRow(Icons.Rounded.CheckCircle, "Use Ghost TV video screensaver", "Replaces Google's Ambient mode") {
            SystemActions.setOurScreensaver { scope.launch { msg = if (it) "Ghost TV screensaver is on" else "Failed (is Shizuku running?)" } }
        } }
        item { SettingRow(Icons.Rounded.Undo, "Go back to Google's screensaver") {
            SystemActions.restoreGoogleScreensaver { scope.launch { msg = if (it) "Google screensaver restored" else "Failed" } }
        } }
        item { Field("Video folder on the TV", folder) { folder = it; prefs.saverFolder = it } }
        item { SettingRow(Icons.Rounded.VideoLibrary, "Random Jellyfin videos", if (useJf) "On" else "Off",
            trailing = { Switch(useJf, null) }) { useJf = !useJf; prefs.saverUseJellyfin = useJf } }
        item { SettingRow(Icons.Rounded.Schedule, "Show clock", if (clock) "On" else "Off", trailing = { Switch(clock, null) }) { clock = !clock; prefs.saverClock = clock } }
        item { SettingRow(Icons.Rounded.PlayArrow, "Preview now") { SystemActions.startScreensaverNow() } }
        item { Text("Tip: copy videos with the Files app, or: adb push clip.mp4 /sdcard/Movies/GhostSaver/", style = Type.small) }
        if (msg.isNotBlank()) item { Text(msg, style = Type.body.copy(color = LocalAccent.current)) }
    }
}

@Composable
private fun PrivacyPage() {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var states by remember { mutableStateOf<Map<String, Boolean?>>(emptyMap()) }
    suspend fun load() { states = withContext(Dispatchers.IO) { SystemActions.trackerStates(ctx) } }
    LaunchedEffect(Unit) { load() }
    LazyColumn(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        items(SystemActions.trackers, key = { it.pkg }) { t ->
            val on = states[t.pkg]
            SettingRow(Icons.Rounded.Shield, t.name, if (on == null) "Not installed" else t.what,
                trailing = { if (on != null) Switch(on, null) }) {
                if (on != null) SystemActions.setPackageEnabled(t.pkg, !on) { scope.launch { load() } }
            }
        }
        item { Text("Switch ON = service running. Off = disabled for your user.", style = Type.small) }
    }
}

/** Live Shizuku state, checked every 2 seconds. */
@Composable
private fun ShizukuStatusRow() {
    val ctx = LocalContext.current
    val prefs = remember { Prefs(ctx) }
    var hasKey by remember { mutableStateOf(prefs.shizukuKey.isNotBlank()) }
    var note by remember { mutableStateOf("") }
    var running by remember { mutableStateOf(ShizukuShell.isRunning()) }
    var granted by remember { mutableStateOf(ShizukuShell.hasPermission()) }
    LaunchedEffect(Unit) { while (true) { running = ShizukuShell.isRunning(); granted = ShizukuShell.hasPermission(); delay(2000) } }
    val (title, sub, color) = when {
        granted -> Triple("Shizuku: connected", "Ghost TV can run its system actions, updates and tiles", Color(0xFF81C995))
        running -> Triple("Shizuku: running, not allowed yet", "Select to ask for permission", Color(0xFFFDD663))
        else -> Triple("Shizuku: not running", "Select to open Shizuku and start it. Updates, Home button and tiles wait for it", Color(0xFFF28B82))
    }
    SettingRow(Icons.Rounded.Circle, title, sub, trailing = {
        Box(Modifier.size(20.dp).clip(CircleShape).background(color))
    }) {
        if (running && !granted) ShizukuShell.requestPermissionIfNeeded()
        else listOf("af.shizuku.plus.api", "moe.shizuku.privileged.api").firstOrNull { online.ghostnode.tvlauncher.core.Open.app(it, ctx) }
    }
    Spacer(Modifier.height(12.dp))
    SettingRow(Icons.Rounded.Key, if (hasKey) "Shizuku+ start key saved" else "Paste Shizuku+ start key",
        if (hasKey) "Ghost TV starts Shizuku+ by itself after a restart. Select to paste a new key"
        else "In Shizuku+, open Intents, press the copy icon next to auth, then select this") {
        val clip = ctx.getSystemService(android.content.ClipboardManager::class.java)?.primaryClip
        val text = clip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(ctx)?.toString()?.trim().orEmpty()
            .removePrefix("auth:").trim()
        if (text.length < 16) note = "Clipboard doesn't hold a key. Copy the auth value in Shizuku+ › Intents first."
        else { prefs.shizukuKey = text; hasKey = true; note = "Saved. Ghost TV will use it to start Shizuku+ when it isn't running." }
    }
    if (hasKey) {
        Spacer(Modifier.height(12.dp))
        SettingRow(Icons.Rounded.PlayArrow, "Start Shizuku now", "Sends Shizuku+'s start command") {
            note = if (ShizukuKeeper.startNow(ctx)) "Start sent. The status above turns green in a few seconds." else "Couldn't send"
        }
    }
    if (note.isNotBlank()) Text(note, style = Type.body.copy(color = LocalAccent.current))
}

@Composable
private fun AppearancePage(prefs: Prefs, onAccent: (Long) -> Unit, onPickPicture: () -> Unit) {
    val colors = listOf(0xFF8AB4F8, 0xFFA142F4, 0xFFF28B82, 0xFFFDD663, 0xFF81C995, 0xFF78D9EC, 0xFFFF8BCB, 0xFFFFFFFF)
    val playerColors = listOf(0xFFFF0000, 0xFF00A4DC, 0xFFAA5CC3, 0xFF81C995, 0xFFFDD663, 0xFFFFFFFF)
    var clock by remember { mutableStateOf(prefs.clock24h) }
    var scale by remember { mutableIntStateOf(prefs.uiScale) }
    var zoom by remember { mutableIntStateOf(prefs.focusZoom) }
    var titles by remember { mutableStateOf(prefs.cardTitles) }
    var bg by remember { mutableIntStateOf(prefs.bgStyle) }
    var avatar by remember { mutableIntStateOf(prefs.avatarSource) }
    var player by remember { mutableLongStateOf(prefs.playerAccent) }
    var accent by remember { mutableLongStateOf(prefs.accent) }
    var highlight by remember { mutableLongStateOf(prefs.highlight) }
    var glow by remember { mutableLongStateOf(prefs.glowColor) }
    val highlightColors = listOf(0xFFFFFFFF, 0xFF8AB4F8, 0xFFFDD663, 0xFF81C995, 0xFFF28B82, 0xFFFF8BCB, 0xFFA142F4, 0xFF78D9EC)
    LazyColumn(verticalArrangement = Arrangement.spacedBy(14.dp), contentPadding = PaddingValues(bottom = 40.dp)) {
        item { ColorChoice("Accent color", "Buttons, progress, the glow behind Home", colors, accent) { c -> prefs.accent = c; accent = c; onAccent(c) } }
        item { ColorChoice("Highlight color", "The ring around what's selected, and the selected row", highlightColors, highlight) { c ->
            prefs.highlight = c; highlight = c; Palette.highlight = Color(c) } }
        item { ColorChoice("Background glow", "The glow behind Home (with Background: Accent glow)", listOf(0L) + colors, glow, followLabel = "Same as accent") { c ->
            prefs.glowColor = c; glow = c; Palette.glow = c.takeIf { it != 0L }?.let { Color(it) } } }
        item {
            SettingRow(Icons.Rounded.ZoomOutMap, "Screen size", "$scale% · select to change (100% = Google TV size)") {
                scale = if (scale >= 120) 80 else scale + 5; prefs.uiScale = scale; UiState.bump()
            }
        }
        item {
            SettingRow(Icons.Rounded.CenterFocusStrong, "Focus zoom", listOf("None", "Subtle", "Normal", "Large")[zoom]) {
                zoom = (zoom + 1) % 4; prefs.focusZoom = zoom; UiState.bump()
            }
        }
        item {
            SettingRow(Icons.Rounded.Title, "Titles on cards", if (titles) "On" else "Off", trailing = { Switch(titles, null) }) {
                titles = !titles; prefs.cardTitles = titles; UiState.bump()
            }
        }
        item {
            SettingRow(Icons.Rounded.Wallpaper, "Background", listOf("Accent glow", "Dark", "Black")[bg] + " · when nothing is selected") {
                bg = (bg + 1) % 3; prefs.bgStyle = bg; UiState.bump()
            }
        }
        item {
            SettingRow(Icons.Rounded.AccountCircle, "Profile picture", listOf(
                "Google account photo", "Jellyfin profile picture", "First letter of your name", "Your own picture", "Home Assistant profile picture")[avatar.coerceIn(0, 4)] + " · select to change") {
                avatar = (avatar + 1) % 5; prefs.avatarSource = avatar; UiState.bump()
            }
        }
        item { SettingRow(Icons.Rounded.AddPhotoAlternate, "Choose your own picture", "From the TV's storage or a USB drive") { onPickPicture() } }
        item { ColorChoice("Player colour", "The video player's progress bar and buttons", playerColors, player) { c -> prefs.playerAccent = c; player = c } }
        item {
            var pa by remember { mutableStateOf(prefs.powerAnim) }
            SettingRow(Icons.Rounded.PowerSettingsNew, "Sleep and wake animation", if (pa) "On: a line opens into the picture on waking, and closes when Ghost TV puts the TV to sleep" else "Off",
                trailing = { Switch(pa, null) }) { pa = !pa; prefs.powerAnim = pa; if (!pa) online.ghostnode.tvlauncher.PowerAnim.hide() }
        }
        item {
            val ctx = LocalContext.current
            var pk by remember { mutableStateOf(prefs.powerKey) }
            SettingRow(Icons.Rounded.PowerSettingsNew, "Remote's power button through Ghost TV", if (pk) "On: press to play the sleep animation and turn off, hold for the quick panel" else "Off: the TV turns off at once",
                trailing = { Switch(pk, null) }) {
                pk = !pk; prefs.powerKey = pk
                if (pk) online.ghostnode.tvlauncher.PowerKey.apply(ctx) else online.ghostnode.tvlauncher.PowerKey.disable(ctx)
            }
        }
        item {
            SettingRow(Icons.Rounded.Schedule, "24-hour clock", if (clock) "On" else "Off", trailing = { Switch(clock, null) }) {
                clock = !clock; prefs.clock24h = clock; UiState.bump()
            }
        }
    }
}

/**
 * A colour setting: a row of swatches and a Custom swatch (rainbow). Custom opens hue,
 * saturation and brightness rows underneath, each changed with Left/Right on the remote,
 * applied as you go. [followLabel]: a swatch for 0 ("Same as accent"), drawn hatched.
 */
@Composable
private fun ColorChoice(title: String, sub: String, swatches: List<Long>, current: Long, followLabel: String? = null, onPick: (Long) -> Unit) {
    var custom by remember { mutableStateOf(false) }
    val isCustom = current != 0L && current !in swatches
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(title, style = Type.rowTitle)
        Text(if (current == 0L && followLabel != null) "$sub · $followLabel" else if (isCustom) "$sub · Custom #${"%06X".format(current and 0xFFFFFF)}" else sub, style = Type.small)
        LazyRow(horizontalArrangement = Arrangement.spacedBy(18.dp), contentPadding = PaddingValues(8.dp)) {
            items(swatches) { c ->
                val fill = if (c == 0L) Modifier.background(Brush.linearGradient(listOf(LocalAccent.current, Surface2))) else Modifier.background(Color(c))
                Box(Modifier.size(64.dp).focusGlow(CircleShape, 1.15f).then(fill)
                    .then(if (current == c) Modifier.border(4.dp, Color.Black, CircleShape) else Modifier)
                    .clickable { custom = false; onPick(c) })
            }
            item {
                Box(Modifier.size(64.dp).focusGlow(CircleShape, 1.15f)
                    .background(Brush.sweepGradient(listOf(Color.Red, Color.Yellow, Color.Green, Color.Cyan, Color.Blue, Color.Magenta, Color.Red)))
                    .then(if (isCustom) Modifier.border(4.dp, Color.Black, CircleShape) else Modifier)
                    .clickable { custom = !custom }, contentAlignment = Alignment.Center) {
                    if (isCustom) Box(Modifier.size(30.dp).clip(CircleShape).background(Color(current)))
                }
            }
        }
        if (custom) {
            val hsv = remember(current) { FloatArray(3).also { android.graphics.Color.colorToHSV((if (current == 0L) 0xFF8AB4F8 else current).toInt(), it) } }
            fun set(i: Int, v: Float) { hsv[i] = v; onPick(android.graphics.Color.HSVToColor(hsv).toLong() and 0xFFFFFFFFL) }
            SliderRow("Hue", hsv[0] / 360f, Brush.horizontalGradient(listOf(Color.Red, Color.Yellow, Color.Green, Color.Cyan, Color.Blue, Color.Magenta, Color.Red))) { set(0, (it * 360f).coerceIn(0f, 359.9f)) }
            SliderRow("Saturation", hsv[1], Brush.horizontalGradient(listOf(Color.White, Color(android.graphics.Color.HSVToColor(floatArrayOf(hsv[0], 1f, 1f)))))) { set(1, it) }
            SliderRow("Brightness", hsv[2], Brush.horizontalGradient(listOf(Color.Black, Color(android.graphics.Color.HSVToColor(floatArrayOf(hsv[0], hsv[1], 1f)))))) { set(2, it) }
        }
    }
}

/** A 0..1 value changed with Left/Right (5% a press), drawn as a bar over [track]. */
@Composable
private fun SliderRow(label: String, value: Float, track: Brush, onChange: (Float) -> Unit) {
    var focused by remember { mutableStateOf(false) }
    val shape = RoundedCornerShape(14.dp)
    Row(Modifier.fillMaxWidth().focusGlow(shape, 1.02f) { focused = it }.background(Surface2)
        .onPreviewKeyEvent { e ->
            if (e.type != androidx.compose.ui.input.key.KeyEventType.KeyDown) return@onPreviewKeyEvent false
            when (e.key) {
                androidx.compose.ui.input.key.Key.DirectionLeft -> { onChange((value - 0.05f).coerceIn(0f, 1f)); true }
                androidx.compose.ui.input.key.Key.DirectionRight -> { onChange((value + 0.05f).coerceIn(0f, 1f)); true }
                else -> false
            }
        }
        .clickable(interactionSource = null, indication = null) {}
        .padding(horizontal = 22.dp, vertical = 14.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(label, style = Type.label, modifier = Modifier.width(150.dp))
        Row(Modifier.weight(1f).height(26.dp).clip(RoundedCornerShape(9.dp)).background(track), verticalAlignment = Alignment.CenterVertically) {
            val v = value.coerceIn(0.001f, 0.999f)
            Spacer(Modifier.weight(v))
            Box(Modifier.width(6.dp).fillMaxHeight().background(Color.White).border(1.dp, Color.Black))
            Spacer(Modifier.weight(1f - v))
        }
        Spacer(Modifier.width(16.dp))
        Text("${(value * 100).toInt()}%", style = Type.small, modifier = Modifier.width(56.dp))
        if (focused) Text("◀ ▶", style = Type.small)
    }
}

/** Grid of pictures on the TV (MediaStore: internal storage and USB drives). */
@Composable
private fun PicturePage(prefs: Prefs, done: () -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var pics by remember { mutableStateOf<List<android.net.Uri>?>(null) }
    var msg by remember { mutableStateOf("") }
    LaunchedEffect(Unit) {
        pics = withContext(Dispatchers.IO) {
            val perm = if (android.os.Build.VERSION.SDK_INT >= 33) "android.permission.READ_MEDIA_IMAGES" else "android.permission.READ_EXTERNAL_STORAGE"
            if (ctx.checkSelfPermission(perm) != android.content.pm.PackageManager.PERMISSION_GRANTED && ShizukuShell.hasPermission())
                runCatching { ShizukuShell.exec("pm grant ${ctx.packageName} $perm") }
            val out = ArrayList<android.net.Uri>()
            runCatching {
                val vols = if (android.os.Build.VERSION.SDK_INT >= 29) android.provider.MediaStore.getExternalVolumeNames(ctx) else setOf("external")
                for (v in vols) {
                    val base = android.provider.MediaStore.Images.Media.getContentUri(v)
                    ctx.contentResolver.query(base, arrayOf(android.provider.MediaStore.Images.Media._ID), null, null,
                        android.provider.MediaStore.Images.Media.DATE_MODIFIED + " DESC")?.use { c ->
                        while (c.moveToNext() && out.size < 300) out.add(android.content.ContentUris.withAppendedId(base, c.getLong(0)))
                    }
                }
            }
            out
        }
    }
    Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
        if (msg.isNotBlank()) Text(msg, style = Type.body.copy(color = LocalAccent.current))
        val list = pics
        when {
            list == null -> Text("Looking for pictures…", style = Type.body)
            list.isEmpty() -> Text("No pictures found. Copy a JPG or PNG to the TV (for example into Pictures or Download) or plug in a USB drive, then open this again." +
                if (!ShizukuShell.hasPermission()) " Shizuku needs to be running so Ghost TV can be allowed to see pictures." else "", style = Type.body)
            else -> androidx.compose.foundation.lazy.grid.LazyVerticalGrid(androidx.compose.foundation.lazy.grid.GridCells.Fixed(5),
                horizontalArrangement = Arrangement.spacedBy(16.dp), verticalArrangement = Arrangement.spacedBy(16.dp),
                contentPadding = PaddingValues(8.dp)) {
                items(list.size) { i ->
                    val uri = list[i]
                    Box(Modifier.aspectRatio(1f).focusGlow(RoundedCornerShape(16.dp), 1.06f).background(Surface2).clickable {
                        scope.launch {
                            val ok = withContext(Dispatchers.IO) {
                                runCatching {
                                    val src = ctx.contentResolver.openInputStream(uri)?.use { android.graphics.BitmapFactory.decodeStream(it) } ?: return@runCatching false
                                    // Centre square crop, 512 px, saved as PNG.
                                    val side = minOf(src.width, src.height)
                                    val sq = android.graphics.Bitmap.createBitmap(src, (src.width - side) / 2, (src.height - side) / 2, side, side)
                                    val out = android.graphics.Bitmap.createScaledBitmap(sq, 512, 512, true)
                                    java.io.File(ctx.getExternalFilesDir(null), "avatar_custom.png").outputStream().use { out.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }
                                    true
                                }.getOrDefault(false)
                            }
                            if (ok) { prefs.avatarSource = 3; UiState.bump(); done() } else msg = "Couldn't read that picture"
                        }
                    }) {
                        coil.compose.AsyncImage(coil.request.ImageRequest.Builder(ctx).data(uri).size(256).build(), null,
                            contentScale = androidx.compose.ui.layout.ContentScale.Crop, modifier = Modifier.fillMaxSize())
                    }
                }
            }
        }
    }
}

@Composable
private fun DiagnosticsPage(prefs: Prefs) {
    val ctx = LocalContext.current
    var on by remember { mutableStateOf(prefs.diagLogging) }
    var st by remember { mutableStateOf<GhostLog.Status?>(null) }
    var msg by remember { mutableStateOf("") }
    var refresh by remember { mutableIntStateOf(0) }
    LaunchedEffect(refresh) { while (true) { st = withContext(Dispatchers.IO) { runCatching { GhostLog.status() }.getOrNull() }; delay(5000) } }
    LazyColumn(verticalArrangement = Arrangement.spacedBy(12.dp), contentPadding = PaddingValues(bottom = 40.dp)) {
        item {
            val s = st
            SettingRow(Icons.Rounded.Article, "Diagnostics log",
                when { !on -> "Off"; s == null -> "Needs Shizuku"; s.running -> "Recording · ${s.sizeMb} MB of about 470 MB used"; else -> "Starting…" },
                trailing = { Switch(on, null) }) {
                on = !on; prefs.diagLogging = on
                if (on) GhostLog.ensureRunning(ctx) else GhostLog.stop()
                refresh++
            }
        }
        item {
            SettingRow(Icons.Rounded.Flag, "Report a problem now", "Puts a marker at this moment, so it's easy to find what happened just before") {
                GhostLog.mark("Settings: report a problem"); msg = "Marked. Tip: add the \"Report a problem\" tile to the quick panel to do this from anywhere."
                refresh++
            }
        }
        item {
            SettingRow(Icons.Rounded.DeleteSweep, "Clear the log", "Deletes old log files (restart history is kept)") { GhostLog.clear(); msg = "Log cleared"; refresh++ }
        }
        if (msg.isNotBlank()) item { Text(msg, style = Type.body.copy(color = LocalAccent.current)) }
        st?.let { s ->
            if (s.marks.isNotBlank()) {
                item { Text("Your markers", style = Type.rowTitle) }
                item { Text(s.marks, style = Type.small) }
            }
            item { Text("Restart history", style = Type.rowTitle) }
            item { Text(s.boots.ifBlank { "No restarts recorded yet." }, style = Type.small) }
        }
    }
}

/** A list of on/off entries that can be moved up and down. [order] holds the enabled ids in order. */
@Composable
private fun OrderList(all: List<online.ghostnode.tvlauncher.HomeLayout.Entry>, order: List<String>, onChange: (List<String>) -> Unit) {
    val shown = order.mapNotNull { id -> all.firstOrNull { it.id == id } } + all.filter { it.id !in order }
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        shown.forEach { e ->
            val on = e.id in order
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.weight(1f)) {
                    SettingRow(e.icon, e.label, if (on) "Shown · position ${order.indexOf(e.id) + 1}" else "Hidden", trailing = { Switch(on, null) }) {
                        onChange(if (on) order - e.id else order + e.id)
                    }
                }
                if (on) {
                    Spacer(Modifier.width(10.dp))
                    MoveButton(Icons.Rounded.KeyboardArrowUp, "Move up") {
                        val i = order.indexOf(e.id); if (i > 0) onChange(order.toMutableList().apply { add(i - 1, removeAt(i)) })
                    }
                    Spacer(Modifier.width(10.dp))
                    MoveButton(Icons.Rounded.KeyboardArrowDown, "Move down") {
                        val i = order.indexOf(e.id); if (i < order.lastIndex) onChange(order.toMutableList().apply { add(i + 1, removeAt(i)) })
                    }
                }
            }
        }
    }
}

@Composable
private fun MoveButton(icon: ImageVector, desc: String, onClick: () -> Unit) {
    var f by remember { mutableStateOf(false) }
    Box(Modifier.size(64.dp).focusGlow(CircleShape, 1.1f) { f = it }.background(if (f) online.ghostnode.tvlauncher.ui.Palette.highlight else Surface2)
        .clickable(interactionSource = null, indication = null, onClick = onClick), contentAlignment = Alignment.Center) {
        Icon(icon, desc, tint = if (f) online.ghostnode.tvlauncher.ui.Palette.onHighlight else TextHi, modifier = Modifier.size(34.dp))
    }
}

@Composable
private fun HomeScreenPage(prefs: Prefs) {
    var rows by remember { mutableStateOf(prefs.homeRows) }
    var icons by remember { mutableStateOf(prefs.topIcons) }
    var brand by remember { mutableStateOf(prefs.welcomeBrand) }
    var title by remember { mutableStateOf(prefs.welcomeTitle) }
    var sub by remember { mutableStateOf(prefs.welcomeSub) }
    var previews by remember { mutableStateOf(prefs.previews) }
    LazyColumn(verticalArrangement = Arrangement.spacedBy(14.dp), contentPadding = PaddingValues(bottom = 40.dp)) {
        item { Text("Rows", style = Type.rowTitle) }
        item { OrderList(online.ghostnode.tvlauncher.HomeLayout.rows, rows) { rows = it; prefs.homeRows = it; UiState.bump() } }
        item { AppChannelsSection(prefs) }
        item { Text("Top bar buttons", style = Type.rowTitle) }
        item { OrderList(online.ghostnode.tvlauncher.HomeLayout.icons, icons) { icons = it; prefs.topIcons = it; UiState.bump() } }
        item {
            SettingRow(Icons.Rounded.SmartDisplay, "Video previews", if (previews) "Plays the selected item behind the title after a few seconds, and animates the selected card. Muted, never reported to Jellyfin" else "Off: pictures only, nothing ever plays",
                trailing = { Switch(previews, null) }) { previews = !previews; prefs.previews = previews; UiState.bump() }
        }
        item {
            var light by remember { mutableStateOf(prefs.previewLight) }
            SettingRow(Icons.Rounded.Speed, "Preview quality", if (light) "Light: your server sends a small 720p version (easier on the TV's video chip, recommended)"
                else "Original file (heavier; this TV's video chip has reset itself after previews)", trailing = { Switch(light, null) }) {
                light = !light; prefs.previewLight = light
            }
        }
        item { Text("Welcome text", style = Type.rowTitle) }
        item { Field("Small line (also next to the clock)", brand) { brand = it; prefs.welcomeBrand = it; UiState.bump() } }
        item { Field("Title", title) { title = it; prefs.welcomeTitle = it; UiState.bump() } }
        item { Field("Subtitle", sub) { sub = it; prefs.welcomeSub = it; UiState.bump() } }
        item {
            SettingRow(Icons.Rounded.RestartAlt, "Reset Home screen layout", "Default rows, buttons and text") {
                rows = online.ghostnode.tvlauncher.HomeLayout.defaultRows; icons = online.ghostnode.tvlauncher.HomeLayout.defaultIcons
                brand = "Ghost TV"; title = "Welcome home"; sub = "Your apps and your media, no ads."
                prefs.homeRows = rows; prefs.topIcons = icons; prefs.welcomeBrand = brand; prefs.welcomeTitle = title; prefs.welcomeSub = sub
                UiState.bump()
            }
        }
    }
}

@Composable
private fun HiddenAppsPage(prefs: Prefs) {
    var hidden by remember { mutableStateOf(prefs.hidden.toList()) }
    LazyColumn(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        if (hidden.isEmpty()) item { Text("No hidden apps. Hold OK on an app to hide it.", style = Type.body) }
        items(hidden) { p -> SettingRow(Icons.Rounded.Visibility, p, "Select to show again") { prefs.hidden = prefs.hidden - p; hidden = prefs.hidden.toList() } }
    }
}

/** Every library on the server, each on or off in the My media row. */
@Composable
private fun MyMediaPage(prefs: Prefs) {
    var libs by remember { mutableStateOf<List<online.ghostnode.tvlauncher.Jellyfin.Library>?>(null) }
    LaunchedEffect(Unit) { libs = withContext(Dispatchers.IO) { runCatching { online.ghostnode.tvlauncher.Jellyfin(prefs).libraries() }.getOrDefault(emptyList()) } }
    var hidden by remember(libs) { mutableStateOf(libs.orEmpty().filter { prefs.libraryHidden(it) }.map { it.id }.toSet()) }
    val first = remember { FocusRequester() }
    LaunchedEffect(libs) { if (!libs.isNullOrEmpty()) { delay(50); runCatching { first.requestFocus() } } }
    LazyColumn(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        val l = libs
        if (l == null) item { Text("Asking your server…", style = Type.body) }
        else if (l.isEmpty()) item { Text("Couldn't reach your Jellyfin server.", style = Type.body) }
        else items(l, key = { it.id }) { lib ->
            val on = lib.id !in hidden
            Box(if (lib == l.first()) Modifier.focusRequester(first) else Modifier) { SettingRow(when (lib.type) {
                "movies" -> Icons.Rounded.Movie; "tvshows" -> Icons.Rounded.Tv; "music" -> Icons.Rounded.LibraryMusic
                "livetv" -> Icons.Rounded.LiveTv; "boxsets" -> Icons.Rounded.VideoLibrary; else -> Icons.Rounded.Folder
            }, lib.name, if (on) "Shown in My media" else "Hidden", trailing = { Switch(on, null) }) {
                prefs.hideLibrary(lib, on); hidden = if (on) hidden + lib.id else hidden - lib.id
                UiState.bump()
            } }
        }
    }
}

@Composable
private fun MultiviewAppsPage(prefs: Prefs) {
    val ctx = LocalContext.current
    var apps by remember { mutableStateOf<List<AppEntry>>(emptyList()) }
    LaunchedEffect(Unit) { apps = withContext(Dispatchers.Default) { Apps.load(ctx) } }
    var allowed by remember { mutableStateOf(prefs.mvApps) }
    var onHome by remember { mutableStateOf(prefs.mvOnHome) }
    fun saved() { prefs.mvApps = allowed; prefs.mvOnHome = onHome; UiState.bump() }
    val (phone, tv) = apps.filter { it.pkg != ctx.packageName }.partition { !it.tv }
    LazyColumn(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        for ((title, list) in listOf("TV apps · big panes (full screen, four corners, main pane)" to tv,
                "Phone and tablet apps · any pane, the only choice for small ones" to phone)) {
            item(key = title) { Text(title, style = Type.rowTitle, modifier = Modifier.padding(top = 8.dp)) }
            if (list.isEmpty()) item(key = "$title-none") {
                Text(if (list === phone) "None installed. Phone and tablet apps have no TV launcher entry; install one from your phone (adb) to use it here."
                    else "None installed.", style = Type.body)
            }
            items(list, key = { it.pkg }) { a ->
                val on = a.pkg in allowed
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    // Same name for an app's TV and phone versions: the version and package tell them apart.
                    SettingRow(if (a.tv) Icons.Rounded.Tv else Icons.Rounded.TabletAndroid,
                        "${a.label} · ${if (a.tv) "TV version" else "phone/tablet version"}",
                        (if (on) "In Multiview" else "Not in Multiview") + " · ${a.pkg}",
                        trailing = { Switch(on, null) }) {
                        if (on) { allowed = allowed - a.pkg; onHome = onHome - a.pkg } else allowed = allowed + a.pkg
                        saved()
                    }
                    if (on && !a.tv) {
                        // Phone apps draw for a hand-held screen: big on a TV. Smaller = laid out
                        // in a bigger window and scaled down into the pane.
                        var size by remember(a.pkg) { mutableIntStateOf(prefs.mvSize(a.pkg)) }
                        Row(Modifier.padding(start = 48.dp)) {
                            SettingRow(Icons.Rounded.FormatSize, "Size in panes: " + if (size == 0) "Auto" else "$size%",
                                when {
                                    size == 0 -> "Laid out like a tablet filling the screen, then scaled into the pane like TV apps · select to change"
                                    size >= 100 -> "As the app draws itself for the pane: biggest, opens fastest · select to change"
                                    else -> "Laid out ${100 * 100 / size}% as big as the pane, then scaled into it · select to change"
                                } + " (applies the next time it opens)") {
                                size = when (size) { 0 -> 100; 100 -> 85; 85 -> 70; 70 -> 55; else -> 0 }
                                prefs.setMvSize(a.pkg, size)
                            }
                        }
                    }
                    if (on) {
                        val home = a.pkg in onHome
                        Row(Modifier.padding(start = 48.dp)) {
                            SettingRow(if (home) Icons.Rounded.Home else Icons.Rounded.VisibilityOff, "Also on Home",
                                if (home) "Shown on Home and in Apps too" else "Only in Multiview: kept off Home and Apps",
                                trailing = { Switch(home, null) }) {
                                onHome = if (home) onHome - a.pkg else onHome + a.pkg
                                saved()
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ButtonsPage() {
    val ctx = LocalContext.current
    val remaps = remember { Remaps(ctx) }
    var all by remember { mutableStateOf(remaps.all()) }
    var capturing by remember { mutableStateOf(false) }
    var picked by remember { mutableStateOf<Int?>(null) }
    var apps by remember { mutableStateOf<List<AppEntry>>(emptyList()) }
    LaunchedEffect(Unit) { apps = withContext(Dispatchers.Default) { Apps.load(ctx) } }
    DisposableEffect(Unit) { onDispose { HomeKeyService.captureListener = null } }

    val code = picked
    if (code != null) {
        // Step 2: choose the action for this button.
        LazyColumn(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            item { Text("${Remaps.keyName(code)}: choose what it does", style = Type.rowTitle) }
            item { SettingRow(Icons.Rounded.Restore, "Default (don't remap)") { remaps.set(code, null); all = remaps.all(); picked = null } }
            items(Remaps.builtIn) { (action, label) ->
                SettingRow(Icons.Rounded.Bolt, label) { remaps.set(code, action); all = remaps.all(); picked = null }
            }
            items(apps, key = { it.pkg }) { a ->
                SettingRow(Icons.Rounded.Apps, "Open ${a.label}") { remaps.set(code, "app:${a.pkg}"); all = remaps.all(); picked = null }
            }
        }
        return
    }
    LazyColumn(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        item {
            SettingRow(Icons.Rounded.Add, if (capturing) "Press a button on the remote…" else "Add a button",
                if (!HomeKeyService.running) "Ghost TV accessibility service is off: turn on Home in Settings first" else "The next button you press is captured") {
                if (!HomeKeyService.running) return@SettingRow
                capturing = true
                HomeKeyService.captureListener = { k -> android.os.Handler(android.os.Looper.getMainLooper()).post { capturing = false; picked = k } }
            }
        }
        if (all.isEmpty()) item { Text("No buttons remapped yet.", style = Type.body) }
        items(all.entries.toList(), key = { it.key }) { (k, action) ->
            SettingRow(Icons.Rounded.SettingsRemote, Remaps.keyName(k), "→ ${Remaps.label(ctx, action)} · select to change") { picked = k }
        }
        item {
            var keys by remember { mutableStateOf(HomeKeyService.recent.toList()) }
            LaunchedEffect(Unit) { while (true) { keys = HomeKeyService.recent.toList(); delay(500) } }
            Text("Recent buttons Ghost TV received: " + keys.joinToString(", ").ifBlank { "none yet" } +
                ". A button that never shows up here is handled by TCL before apps see it, so it can't be remapped.", style = Type.small)
        }
    }
}

@Composable
private fun QuickPanelPage(prefs: Prefs) {
    val ctx = LocalContext.current
    var left by remember { mutableStateOf(prefs.qsLeft) }
    var wide by remember { mutableStateOf(prefs.qsWide) }
    var vol by remember { mutableStateOf(prefs.qsVolume) }
    var notif by remember { mutableStateOf(prefs.qsNotifications) }
    var dim by remember { mutableStateOf(prefs.qsDim) }
    var msg by remember { mutableStateOf("") }
    val focus = remember { androidx.compose.ui.focus.FocusRequester() }
    LaunchedEffect(Unit) { delay(50); runCatching { focus.requestFocus() } }
    LazyColumn(verticalArrangement = Arrangement.spacedBy(12.dp), contentPadding = PaddingValues(bottom = 40.dp)) {
        item { Box(Modifier.focusRequester(focus)) { SettingRow(Icons.Rounded.Dashboard, "Open the panel now", "Edit tiles from inside the panel") { QuickPanelActivity.open(ctx) } } }
        item { SettingRow(Icons.Rounded.SwapHoriz, "Side", if (left) "Left edge" else "Right edge (like Google TV)") { left = !left; prefs.qsLeft = left } }
        item { SettingRow(Icons.Rounded.ViewColumn, "Size", if (wide) "Wide: 3 tiles per row" else "Google TV size: 2 tiles per row") { wide = !wide; prefs.qsWide = wide } }
        item { SettingRow(Icons.Rounded.VolumeUp, "Volume slider", if (vol) "On" else "Off", trailing = { Switch(vol, null) }) { vol = !vol; prefs.qsVolume = vol } }
        item {
            var br by remember { mutableStateOf(prefs.qsBrightness) }
            SettingRow(Icons.Rounded.LightMode, "Brightness slider", if (br) "On: the same brightness as the TV's own menu" else "Off", trailing = { Switch(br, null) }) { br = !br; prefs.qsBrightness = br }
        }
        item { SettingRow(Icons.Rounded.Notifications, "Notifications", if (notif) "Shown in the panel (stays on the TV, nothing is sent anywhere)" else "Off",
            trailing = { Switch(notif, null) }) { notif = !notif; prefs.qsNotifications = notif; QuickPanelActivity.ensureNotificationAccess(ctx, notif) } }
        item {
            var pop by remember { mutableStateOf(prefs.notifPopups) }
            SettingRow(Icons.Rounded.NotificationsActive, "Notification pop-ups", if (pop) "New notifications pop up in the top corner for a few seconds" else "Off",
                trailing = { Switch(pop, null) }) { pop = !pop; prefs.notifPopups = pop }
        }
        item { SettingRow(Icons.Rounded.Contrast, "Dim what's behind", if (dim) "On" else "Off", trailing = { Switch(dim, null) }) { dim = !dim; prefs.qsDim = dim } }
        item { SettingRow(Icons.Rounded.Restore, "Reset tiles", "Back to the default set and order") { prefs.qsTiles = QuickTiles.defaults; msg = "Tiles reset" } }
        item { Text("To open it from another remote button: Remote buttons → Add a button → Ghost TV quick settings panel. The remote's Settings button opens it by default.", style = Type.small) }
        if (msg.isNotBlank()) item { Text(msg, style = Type.body.copy(color = LocalAccent.current)) }
    }
}

/**
 * The rows other apps publish for the TV's Home (their preview channels): each app its own
 * section, a switch per channel. They show on Home where "Your apps' channels" sits in Rows.
 */
@Composable
private fun AppChannelsSection(prefs: Prefs) {
    val ctx = LocalContext.current
    var byApp by remember { mutableStateOf<Map<String, List<online.ghostnode.tvlauncher.TvChannels.Channel>>?>(null) }
    var off by remember { mutableStateOf(prefs.hiddenChannels) }
    LaunchedEffect(Unit) { byApp = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { online.ghostnode.tvlauncher.TvChannels.byApp(ctx) } }
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text("Your apps' channels", style = Type.rowTitle, modifier = Modifier.padding(top = 12.dp))
        val m = byApp
        when {
            m == null -> Text("Looking…", style = Type.small.copy(color = TextMid))
            m.isEmpty() -> Text("Nothing to show: this TV only lets Google TV's own launcher and a few TCL system apps read the rows other apps publish (a system-only permission). Ghost TV can't get it without root, so these rows stay empty here.", style = Type.small.copy(color = TextMid))
            else -> m.values.forEach { chans ->
                Text(chans.first().app, style = Type.label.copy(color = TextMid), modifier = Modifier.padding(top = 6.dp))
                chans.forEach { c ->
                    val on = c.key !in off
                    SettingRow(Icons.Rounded.LiveTv, c.name.ifBlank { c.app }, "${c.programs.size} items" + if (on) " · on Home" else " · hidden",
                        trailing = { Switch(on, null) }) {
                        off = if (on) off + c.key else off - c.key
                        prefs.hiddenChannels = off; UiState.bump()
                    }
                }
            }
        }
    }
}

@Composable
private fun QuickSharePage() {
    val ctx = LocalContext.current
    val qs = online.ghostnode.tvlauncher.QuickShare
    var list by remember { mutableStateOf(qs.devices(ctx)) }
    var armed by remember { mutableStateOf<String?>(null) }   // press OK twice to revoke
    val fmt = remember { java.text.SimpleDateFormat("MMM d, yyyy h:mm a", java.util.Locale.getDefault()) }
    LazyColumn(verticalArrangement = Arrangement.spacedBy(12.dp), contentPadding = PaddingValues(bottom = 40.dp)) {
        if (list.isEmpty()) item { Text("No phones allowed yet. The first time a phone shares to the TV you'll be asked, with its PIN.", style = Type.body.copy(color = TextMid)) }
        items(list.size) { i ->
            val d = list[i]
            val sub = buildString {
                append("Allowed ${fmt.format(java.util.Date(d.first))}")
                if (d.last > 0) append(" · last share ${fmt.format(java.util.Date(d.last))}")
                append(" · ${d.count} share${if (d.count == 1) "" else "s"}")
                if (armed == d.name) append("  ·  OK again to revoke")
            }
            SettingRow(if (armed == d.name) Icons.Rounded.PhonelinkErase else Icons.Rounded.Smartphone, d.name, sub) {
                if (armed == d.name) { qs.revoke(ctx, d.name); list = qs.devices(ctx); armed = null } else armed = d.name
            }
        }
        if (list.size > 1) item {
            SettingRow(Icons.Rounded.DeleteSweep, "Revoke all phones", if (armed == "*") "OK again to revoke all" else "Every phone is asked again next time") {
                if (armed == "*") { qs.forgetTrusted(ctx); list = qs.devices(ctx); armed = null } else armed = "*"
            }
        }
    }
}

@Composable
private fun YouTubeMusicPage() {
    val ctx = LocalContext.current
    val ym = online.ghostnode.tvlauncher.MusicPlugin
    val prefs = remember { online.ghostnode.tvlauncher.Prefs(ctx) }
    val scope = rememberCoroutineScope()
    var refresh by remember { mutableIntStateOf(0) }
    var msg by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var separate by remember { mutableStateOf(prefs.ytmSeparate) }
    var account by remember { mutableStateOf<org.json.JSONObject?>(null) }
    val installed = remember(refresh) { ym.installedName(ctx) }
    val pending = remember(refresh) { ym.pending(ctx) }
    fun work(start: String, f: () -> String) { if (busy) return; busy = true; msg = start
        scope.launch { msg = withContext(Dispatchers.IO) { runCatching(f).getOrElse { "Failed: ${it.message}" } }; busy = false; refresh++ } }
    LaunchedEffect(refresh, separate) {
        while (true) { account = withContext(Dispatchers.IO) { runCatching { online.ghostnode.tvlauncher.YtMusic.account(ctx) }.getOrNull() }; delay(3000) } }
    LazyColumn(verticalArrangement = Arrangement.spacedBy(12.dp), contentPadding = PaddingValues(bottom = 40.dp)) {
        item {
            SettingRow(Icons.Rounded.Extension, if (installed == null) "Install the YouTube Music plugin" else "YouTube Music plugin",
                if (installed == null) "About 27 MB from Ghost TV's GitHub releases (installs by itself the first time you play)" else "Installed: $installed") {
                work("Checking…") { ym.check(ctx, install = true) }
            }
        }
        if (pending != null) item {
            SettingRow(Icons.Rounded.SystemUpdate, "Install update: ${pending.second}", "Takes effect the next time Ghost TV starts") {
                work("Installing…") { ym.check(ctx, install = true) }
            }
        }
        item {
            var auto by remember { mutableStateOf(ym.autoUpdate(ctx)) }
            SettingRow(Icons.Rounded.Update, "Update the plugin automatically",
                if (auto) "On: new plugin builds install quietly" else "Off: Ghost TV tells you when there's one, and you install it here",
                trailing = { Switch(auto, null) }) { auto = !auto; ym.setAutoUpdate(ctx, auto) }
        }
        item {
            SettingRow(Icons.Rounded.LibraryMusic, "Open YouTube Music", "Home, Explore, your Library and Search") {
                online.ghostnode.tvlauncher.MusicBrowseActivity.start(ctx) }
        }
        item { Text("Account", style = Type.label.copy(color = TextMid), modifier = Modifier.padding(top = 12.dp)) }
        item {
            SettingRow(Icons.Rounded.People, "Separate YouTube Music account",
                if (separate) "On: YouTube Music signs in on its own (a second account)" else "Off: YouTube Music uses your YouTube account (Settings › YouTube)",
                trailing = { Switch(separate, null) }) { separate = !separate; prefs.ytmSeparate = separate; account = null }
        }
        item {
            val a = account
            val signed = a?.optBoolean("signedIn") == true
            if (!separate) SettingRow(Icons.Rounded.AccountCircle, if (signed) "Using YouTube's account${a?.optString("account")?.takeIf { it.isNotBlank() }?.let { ": $it" } ?: ""}" else "Not signed in",
                if (signed) "Your mixes, playlists and liked songs come from it" else "Sign in under Settings › YouTube (or turn on a separate account above)") { }
            else SettingRow(Icons.Rounded.AccountCircle, if (signed) "Signed in${a?.optString("account")?.takeIf { it.isNotBlank() }?.let { ": $it" } ?: ""}" else "Sign in to YouTube Music",
                when {
                    installed == null -> "Install the plugin first (above)"
                    signed -> "Your music, mixes and playlists. OK to sign out"
                    a?.has("code") == true -> "On your phone go to youtube.com/activate and enter  ${a.optString("code")}"
                    a?.has("error") == true -> "Couldn't get a code: ${a.optString("error")}"
                    else -> "Shows a code to enter at youtube.com/activate on your phone"
                }) {
                if (installed == null) return@SettingRow
                if (signed) work("Signing out…") { ym.signOut(ctx); "Signed out" }
                else work("Getting a code…") { ym.signInStart(ctx); "Enter the code above on your phone" }
            }
        }
        item { Text("Playing", style = Type.label.copy(color = TextMid), modifier = Modifier.padding(top = 12.dp)) }
        item {
            var on by remember { mutableStateOf(prefs.ytmVideo) }
            SettingRow(Icons.Rounded.Videocam, "Start with the video",
                if (on) "On: songs play with their video" else "Off (as in YouTube Music): audio only with the cover art; switch to the video in the player",
                trailing = { Switch(on, null) }) { on = !on; prefs.ytmVideo = on }
        }
        item {
            var on by remember { mutableStateOf(prefs.ytmLyrics) }
            SettingRow(Icons.Rounded.Lyrics, "Lyrics",
                if (on) "On: beside the cover art (timed lyrics follow the song)" else "Off: the right side stays black, or shows Up next",
                trailing = { Switch(on, null) }) { on = !on; prefs.ytmLyrics = on }
        }
        item {
            var on by remember { mutableStateOf(prefs.ytmBestAudio) }
            SettingRow(Icons.Rounded.HighQuality, "Best audio quality",
                if (on) "On: always the best audio the song has" else "Off: adapts to the connection",
                trailing = { Switch(on, null) }) { on = !on; prefs.ytmBestAudio = on }
        }
        item {
            var a by remember { mutableIntStateOf(prefs.ytmOfftopic) }
            SettingRow(Icons.Rounded.FastForward, "Non-music parts (SponsorBlock)", online.ghostnode.tvlauncher.sbActionName(a) + " — intros, talking and skits in music videos") {
                a = online.ghostnode.tvlauncher.sbNext(a); prefs.ytmOfftopic = a; online.ghostnode.tvlauncher.MusicSession.sbWake() }
        }
        item {
            var on by remember { mutableStateOf(prefs.ytmHistory) }
            SettingRow(Icons.Rounded.History, "Add plays to your history",
                if (on) "On: what you play shapes your mixes and recommendations" else "Off: plays aren't recorded",
                trailing = { Switch(on, null) }) { on = !on; prefs.ytmHistory = on }
        }
        item {
            val tabs = listOf("home" to "Home", "explore" to "Explore", "library" to "Library", "search" to "Search")
            var s by remember { mutableStateOf(prefs.ytmStart) }
            SettingRow(Icons.Rounded.Start, "Opens on", tabs.firstOrNull { it.first == s }?.second ?: "Home") {
                s = tabs[(tabs.indexOfFirst { it.first == s } + 1) % tabs.size].first; prefs.ytmStart = s }
        }
        item {
            var on by remember { mutableStateOf(prefs.ytmHome) }
            SettingRow(Icons.Rounded.Home, "Show YouTube Music on Home",
                if (on) "On: a YouTube Music row (Browse YouTube Music, then your quick picks)" else "Off", trailing = { Switch(on, null) }) {
                on = !on; prefs.ytmHome = on }
        }
        if (msg.isNotBlank()) item { Text(msg, style = Type.body.copy(color = LocalAccent.current)) }
    }
}

@Composable
private fun YouTubePage() {
    val ctx = LocalContext.current
    val yt = online.ghostnode.tvlauncher.YouTubePlugin
    val scope = rememberCoroutineScope()
    var refresh by remember { mutableIntStateOf(0) }
    var msg by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var account by remember { mutableStateOf<org.json.JSONObject?>(null) }
    var sbOn by remember { mutableStateOf(online.ghostnode.tvlauncher.Prefs(ctx).ytSkipSponsors) }
    val installed = remember(refresh) { yt.installedName(ctx) }
    val pending = remember(refresh) { yt.pending(ctx) }
    fun work(start: String, f: () -> String) { if (busy) return; busy = true; msg = start
        scope.launch { msg = withContext(Dispatchers.IO) { runCatching(f).getOrElse { "Failed: ${it.message}" } }; busy = false; refresh++ } }
    // Sign-in state (and the code while signing in), every 3 s.
    LaunchedEffect(refresh, installed) { if (installed == null) return@LaunchedEffect
        while (true) { account = withContext(Dispatchers.IO) { runCatching { yt.signInState(ctx) }.getOrNull() }; delay(3000) } }
    LazyColumn(verticalArrangement = Arrangement.spacedBy(12.dp), contentPadding = PaddingValues(bottom = 40.dp)) {
        item {
            SettingRow(Icons.Rounded.Extension, if (installed == null) "Install the YouTube plugin" else "YouTube plugin",
                if (installed == null) "About 27 MB from Ghost TV's GitHub releases" else "Installed: $installed") {
                work("Checking…") { yt.check(ctx, install = true) }
            }
        }
        if (pending != null) item {
            SettingRow(Icons.Rounded.SystemUpdate, "Install update: ${pending.second}", "Takes effect the next time Ghost TV starts") {
                work("Installing…") { yt.check(ctx, install = true) }
            }
        }
        item {
            var auto by remember { mutableStateOf(yt.autoUpdate(ctx)) }
            SettingRow(Icons.Rounded.Update, "Update the plugin automatically",
                if (auto) "On: new plugin builds install quietly" else "Off: Ghost TV tells you when there's one, and you install it here",
                trailing = { Switch(auto, null) }) { auto = !auto; yt.setAutoUpdate(ctx, auto) }
        }
        if (installed != null) {
            val a = account
            val signed = a?.optBoolean("signedIn") == true
            item {
                SettingRow(Icons.Rounded.AccountCircle, if (signed) "Signed in${a?.optString("account")?.takeIf { it.isNotBlank() }?.let { ": $it" } ?: ""}" else "Sign in to YouTube",
                    when {
                        signed -> "Your subscriptions, history and recommendations. OK to sign out"
                        a?.has("code") == true -> "On your phone go to youtube.com/activate and enter  ${a.optString("code")}"
                        a?.has("error") == true -> "Couldn't get a code: ${a.optString("error")}"
                        else -> "Shows a code to enter at youtube.com/activate on your phone"
                    }) {
                    if (signed) work("Signing out…") { yt.signOut(ctx); "Signed out" }
                    else work("Getting a code…") { yt.signInStart(ctx); "Enter the code above on your phone" }
                }
            }
        }
        item {
            var on by remember { mutableStateOf(online.ghostnode.tvlauncher.YouTubeLinks.on(ctx)) }
            SettingRow(Icons.Rounded.Link, "Open YouTube links in Ghost TV",
                if (on) "On: links and shares play here, not in the YouTube app" else "Off: links open in the YouTube app",
                trailing = { Switch(on, null) }) {
                val want = !on
                work(if (want) "Taking over YouTube links…" else "Giving links back…") {
                    online.ghostnode.tvlauncher.YouTubeLinks.set(ctx, want).also { on = online.ghostnode.tvlauncher.YouTubeLinks.on(ctx) }
                }
            }
        }
        if (installed != null) item {
            SettingRow(Icons.Rounded.PlayCircle, "Play a test video", "Big Buck Bunny (Blender's open film), to check playback") {
                online.ghostnode.tvlauncher.PlayerActivity.startYouTube(ctx, "aqz-KE-bpKQ")
            }
        }
        if (installed != null) {
            val prefs = online.ghostnode.tvlauncher.Prefs(ctx)
            item { Text("Home", style = Type.label.copy(color = TextMid), modifier = Modifier.padding(top = 12.dp)) }
            item {
                var on by remember { mutableStateOf(prefs.ytHome) }
                SettingRow(Icons.Rounded.Home, "Show YouTube on Home",
                    if (on) "On: a YouTube row on Home (Home, Subscriptions, Trending, Search…)" else "Off", trailing = { Switch(on, null) }) {
                    on = !on; prefs.ytHome = on
                }
            }
            item { Text("Playback", style = Type.label.copy(color = TextMid), modifier = Modifier.padding(top = 12.dp)) }
            item {
                val steps = listOf(0, 2160, 1440, 1080, 720, 480, 360)
                var q by remember { mutableIntStateOf(prefs.ytQuality) }
                SettingRow(Icons.Rounded.HighQuality, "Default quality", if (q == 0) "Auto (best for this TV and connection)" else "Up to ${q}p") {
                    q = steps[(steps.indexOf(q).coerceAtLeast(0) + 1) % steps.size]; prefs.ytQuality = q
                }
            }
            item {
                var on by remember { mutableStateOf(prefs.ytAutoplay) }
                SettingRow(Icons.Rounded.PlayCircle, "Autoplay",
                    if (on) "On: when a video ends, YouTube's next suggestion plays after an 8-second countdown (Cancel stops it)" else "Off: the player stops at the end",
                    trailing = { Switch(on, null) }) { on = !on; prefs.ytAutoplay = on }
            }
            item {
                var on by remember { mutableStateOf(prefs.ytShortsAuto) }
                SettingRow(Icons.Rounded.SwipeUp, "Autoplay Shorts",
                    if (on) "On: a Short plays once, then the next one starts (repeats while a menu is open)" else "Off: each Short repeats until you press Down",
                    trailing = { Switch(on, null) }) { on = !on; prefs.ytShortsAuto = on }
            }
            item {
                var on by remember { mutableStateOf(prefs.ytSkipSponsors) }
                SettingRow(Icons.Rounded.FastForward, "Skip sponsors (SponsorBlock)",
                    if (on) "On: each kind below is skipped, gets a Skip button, or is left alone" else "Off: nothing is skipped and no Skip buttons",
                    trailing = { Switch(on, null) }) { on = !on; prefs.ytSkipSponsors = on; sbOn = on }
            }
            // Each SponsorBlock category on its own (as in SmartTube): OK steps through
            // Skip automatically -> Show a Skip button -> Off.
            if (sbOn) items(online.ghostnode.tvlauncher.SB_CATS.size) { i ->
                val (key, label) = online.ghostnode.tvlauncher.SB_CATS[i]
                var a by remember { mutableIntStateOf(prefs.ytSbAction(key)) }
                SettingRow(Icons.Rounded.FastForward, label, online.ghostnode.tvlauncher.sbActionName(a)) {
                    a = online.ghostnode.tvlauncher.sbNext(a); prefs.setYtSbAction(key, a) }
            }
            // SmartTube's own settings, kept by the plugin's library.
            item { Text("Feeds (SmartTube settings)", style = Type.label.copy(color = TextMid), modifier = Modifier.padding(top = 12.dp)) }
            item {
                var st by remember { mutableStateOf<org.json.JSONObject?>(null) }
                LaunchedEffect(Unit) { st = withContext(Dispatchers.IO) { runCatching { yt.settings(ctx) }.getOrNull() } }
                val s = st
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    if (s == null || s.has("error")) Text(if (s == null) "Loading…" else "The plugin needs updating for these (Install update above)",
                        style = Type.body.copy(color = TextMid))
                    else listOf(
                        Triple("hideShorts", "Hide Shorts", "In Home, Subscriptions, Search, Trending and channels"),
                        Triple("hideWatchedHome", "Hide watched videos on Home", null),
                        Triple("hideWatchedSubs", "Hide watched videos in Subscriptions", null),
                        Triple("hideUpcoming", "Hide upcoming premieres and streams", null),
                        Triple("hideMixes", "Hide mixes", "YouTube's auto-generated playlists"),
                        Triple("moreSubtitles", "More subtitle languages", "Unlock auto-translated subtitles in every language"),
                    ).forEach { (key, title, sub) ->
                        val on = s.optBoolean(key)
                        SettingRow(Icons.Rounded.Tune, title, sub, trailing = { Switch(on, null) }) {
                            scope.launch { val r = withContext(Dispatchers.IO) { yt.setSetting(ctx, key, !on) }; if (!r.has("error")) st = r }
                        }
                    }
                }
            }
            if (account?.optBoolean("signedIn") == true) {
                item { Text("Your YouTube account", style = Type.label.copy(color = TextMid), modifier = Modifier.padding(top = 12.dp)) }
                item {
                    var paused by remember { mutableStateOf(prefs.ytHistoryPaused) }
                    SettingRow(Icons.Rounded.History, "Pause watch history",
                        if (paused) "Paused: what you watch isn't added to your YouTube history" else "Off: watching updates your history and Continue watching",
                        trailing = { Switch(paused, null) }) {
                        val want = !paused
                        work(if (want) "Pausing history…" else "Resuming history…") {
                            val r = yt.setSetting(ctx, "pauseHistory", want)
                            if (r.has("error")) "Couldn't: ${r.optString("error")}" else { prefs.ytHistoryPaused = want; paused = want; "Done" }
                        }
                    }
                }
                item {
                    SettingRow(Icons.Rounded.DeleteSweep, "Clear watch history", "Removes everything from your YouTube watch history") {
                        work("Clearing…") { yt.setSetting(ctx, "clearHistory").let { if (it.has("error")) "Couldn't: ${it.optString("error")}" else "Watch history cleared" } }
                    }
                }
                item {
                    SettingRow(Icons.Rounded.SearchOff, "Clear search history", null) {
                        work("Clearing…") { yt.setSetting(ctx, "clearSearchHistory").let { if (it.has("error")) "Couldn't: ${it.optString("error")}" else "Search history cleared" } }
                    }
                }
            }
        }
        if (msg.isNotBlank()) item { Text(msg, style = Type.body.copy(color = LocalAccent.current)) }
    }
}
