package online.ghostnode.tvremote

import android.Manifest
import android.content.ClipboardManager
import android.os.Build
import android.os.Bundle
import android.content.Intent
import android.os.SystemClock
import android.speech.RecognizerIntent
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.enableEdgeToEdge
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material.icons.automirrored.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {
    private val askNotify = registerForActivityResult(ActivityResultContracts.RequestPermission()) {}

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(androidx.activity.SystemBarStyle.dark(0), androidx.activity.SystemBarStyle.dark(0))
        TvLink.init(this); Look.init(this); RemoteLayout.init(this)
        if (Build.VERSION.SDK_INT >= 33) askNotify.launch(Manifest.permission.POST_NOTIFICATIONS)
        setContent {
            GhostRemoteTheme { RemoteScreen() }
        }
    }

    override fun onStart() {
        super.onStart()
        TvLink.hold(this, "screen")
        if (TvLink.background) RemoteService.start(this)
    }

    override fun onStop() { TvLink.release("screen"); super.onStop() }
}

@Composable
private fun RemoteScreen() {
    val ctx = LocalContext.current
    val status by TvLink.status.collectAsState()
    val media by TvLink.media.collectAsState()
    var showKeyboard by remember { mutableStateOf(false) }
    var showSettings by remember { mutableStateOf(false) }
    var showNumbers by remember { mutableStateOf(false) }
    val listen = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { r ->
        r.data?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)?.firstOrNull()?.let { TvLink.ask(it) }
    }
    LaunchedEffect(Unit) { TvLink.input.collect { showKeyboard = true } }
    // "" the remote, "look" its colours, "edit" its buttons being moved.
    var page by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf("") }
    when (page) { "look" -> { LookPage { page = "" }; return }; "edit" -> { EditPage { page = "" }; return } }

    fun press(id: String) {
        when (id) {
            "panel" -> TvLink.open("quickpanel"); "input" -> TvLink.open("inputs"); "tv" -> TvLink.open("tv"); "settings" -> TvLink.open("settings")
            "keyboard" -> showKeyboard = !showKeyboard
            "123" -> showNumbers = !showNumbers
            "clip" -> {
                val t = ctx.getSystemService(ClipboardManager::class.java)?.primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(ctx)?.toString()
                if (t.isNullOrEmpty()) Toast.makeText(ctx, "The clipboard is empty", Toast.LENGTH_SHORT).show()
                else { TvLink.clip(t); Toast.makeText(ctx, "Sent to the TV's clipboard", Toast.LENGTH_SHORT).show() }
            }
            // Listens on the phone, then asks on the TV. No speech app: the TV's own assistant.
            "voice" -> runCatching { listen.launch(Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
                .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                .putExtra(RecognizerIntent.EXTRA_PROMPT, "Ask the TV")) }.onFailure { TvLink.open("voice") }
            else -> if (id.startsWith("app:")) TvLink.launch(id.removePrefix("app:")) else TvLink.key(id)
        }
    }
    fun hold(id: String): (() -> Unit)? = when (id) {
        "back", "home" -> ({ TvLink.key(id, long = true) })
        "voice" -> ({ TvLink.open("voice") })
        else -> null
    }

    Column(Modifier.fillMaxSize().systemBarsPadding().imePadding().verticalScroll(rememberScrollState()).padding(horizontal = 20.dp, vertical = 12.dp),
        horizontalAlignment = Alignment.CenterHorizontally) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("Ghost Remote", style = MaterialTheme.typography.titleLarge)
                Text(when (val s = status) {
                    is Status.Connected -> "Connected to ${s.tv}"
                    is Status.Connecting -> "Connecting to ${s.host}…"
                    Status.Searching -> "Looking for Ghost TV on this network…"
                    Status.NeedCode, Status.BadCode -> "Pair with the TV"
                    Status.Off -> "Not connected"
                }, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            IconButton({ showSettings = !showSettings }) { Icon(Icons.Rounded.Settings, "Settings") }
        }
        if (showSettings) SettingsCard(onLook = { page = "look" }, onEdit = { page = "edit" })
        if (status is Status.NeedCode || status is Status.BadCode) PairCard(status is Status.BadCode)
        // A text field on the TV opened the keyboard, and its button isn't on the remote.
        if (showKeyboard && "keyboard" !in RemoteLayout) { Spacer(Modifier.height(12.dp)); KeyboardCard() }
        RemoteLayout.rows.forEach { line -> key(line.first()) {
            when (line[0]) {
                "#media" -> media?.let { Spacer(Modifier.height(14.dp)); MediaCard(it) }
                "#pad" -> { Spacer(Modifier.height(20.dp)); DPad(); Spacer(Modifier.height(6.dp)) }
                "#apps" -> { Spacer(Modifier.height(14.dp)); AppsCard() }
                else -> {
                    Spacer(Modifier.height(14.dp))
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
                        line.forEach { id -> key(id) { Btn(id, repeat = id in setOf("volup", "voldown", "chup", "chdown", "rew", "ff"), onLong = hold(id)) { press(id) } } }
                    }
                    if (showNumbers && "123" in line) { Spacer(Modifier.height(12.dp)); NumbersCard() }
                    if (showKeyboard && "keyboard" in line) { Spacer(Modifier.height(12.dp)); KeyboardCard() }
                }
            }
        } }
        Spacer(Modifier.height(24.dp))
    }
}

/** What the remote's 123 button brings up on the TV: numbers and the four colour buttons. */
@Composable
private fun NumbersCard() {
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.fillMaxWidth().padding(16.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(10.dp)) {
            listOf(listOf(1, 2, 3), listOf(4, 5, 6), listOf(7, 8, 9), listOf(0)).forEach { row ->
                Row(horizontalArrangement = Arrangement.spacedBy(18.dp)) {
                    row.forEach { n ->
                        Box(Modifier.size(width = 84.dp, height = 52.dp).clip(RoundedCornerShape(26.dp)).background(MaterialTheme.colorScheme.surface)
                            .pressable(onTap = { TvLink.key("n$n") }), contentAlignment = Alignment.Center) { Text("$n", style = MaterialTheme.typography.titleLarge) }
                    }
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(18.dp)) {
                listOf("red" to 0xFFD93025, "green" to 0xFF1E8E3E, "yellow" to 0xFFF9AB00, "blue" to 0xFF1A73E8).forEach { (k, c) ->
                    Box(Modifier.size(width = 58.dp, height = 30.dp).clip(RoundedCornerShape(15.dp)).background(Color(c)).pressable(onTap = { TvLink.key(k) }))
                }
            }
        }
    }
}

@Composable
private fun SettingsCard(onLook: () -> Unit, onEdit: () -> Unit) {
    val ctx = LocalContext.current
    var bg by remember { mutableStateOf(TvLink.background) }
    var host by remember { mutableStateOf(TvLink.manualHost) }
    Card(Modifier.fillMaxWidth().padding(top = 8.dp)) {
        Column(Modifier.padding(16.dp)) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                FilledTonalButton(onEdit, Modifier.weight(1f)) { Icon(Icons.Rounded.OpenWith, null); Spacer(Modifier.width(8.dp)); Text("Move buttons") }
                FilledTonalButton(onLook, Modifier.weight(1f)) { Icon(Icons.Rounded.Palette, null); Spacer(Modifier.width(8.dp)); Text("Look") }
            }
            Spacer(Modifier.height(12.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("Media controls when closed")
                    Text("Stays connected so what the TV plays shows in your notifications", style = MaterialTheme.typography.bodySmall)
                }
                Switch(bg, { bg = it; TvLink.background = it; if (it) RemoteService.start(ctx) else RemoteService.stop(ctx) })
            }
            Spacer(Modifier.height(8.dp))
            OutlinedTextField(host, { host = it }, Modifier.fillMaxWidth(), singleLine = true,
                label = { Text("TV address (blank = find it)") }, placeholder = { Text("192.168.1.50") },
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Done),
                keyboardActions = KeyboardActions(onDone = { TvLink.manualHost = host }))
        }
    }
}

@Composable
private fun PairCard(bad: Boolean) {
    var code by remember { mutableStateOf("") }
    Card(Modifier.fillMaxWidth().padding(top = 8.dp)) {
        Column(Modifier.padding(16.dp)) {
            Text(if (bad) "That code didn't match. Try again:" else "Enter the 4-digit code the TV shows")
            Spacer(Modifier.height(8.dp))
            OutlinedTextField(code, { v -> code = v.filter { it.isDigit() }.take(4); if (code.length == 4) TvLink.code(code) },
                Modifier.fillMaxWidth(), singleLine = true, label = { Text("Code") },
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword))
        }
    }
}

@Composable
private fun KeyboardCard() {
    var text by remember { mutableStateOf("") }
    var live by remember { mutableStateOf(false) }
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { runCatching { focus.requestFocus() } }
    fun send() {
        if (live) TvLink.liveDone(enter = true) else TvLink.text(text, enter = true)
        text = ""
    }
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp)) {
            OutlinedTextField(text, { v ->
                    text = v
                    if (live) TvLink.live(v)
                }, Modifier.fillMaxWidth().focusRequester(focus), singleLine = true,
                label = { Text(if (live) "Live: typed on the TV as you go" else "Type, then Enter to send") },
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                keyboardActions = KeyboardActions(onSend = { send() }),
                trailingIcon = { IconButton({ send() }) { Icon(Icons.AutoMirrored.Rounded.Send, "Send") } })
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Live typing", Modifier.weight(1f))
                Switch(live, { on ->
                    if (!on && live) TvLink.liveDone(enter = false)
                    live = on; text = ""
                })
            }
            if (!live) TextButton({ if (text.isNotEmpty()) { TvLink.text(text, enter = false); text = "" } }) { Text("Send without Enter") }
        }
    }
}

@Composable
private fun MediaCard(m: Media) {
    var now by remember { mutableLongStateOf(SystemClock.elapsedRealtime()) }
    LaunchedEffect(m) { while (true) { now = SystemClock.elapsedRealtime(); delay(500) } }
    val pos = if (m.playing) (m.pos + (now - m.at)).coerceAtMost(if (m.dur > 0) m.dur else Long.MAX_VALUE) else m.pos
    var drag by remember { mutableStateOf<Float?>(null) }
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                m.art?.let { Image(it.asImageBitmap(), null, Modifier.size(64.dp).clip(RoundedCornerShape(8.dp)), contentScale = ContentScale.Crop); Spacer(Modifier.width(12.dp)) }
                Column(Modifier.weight(1f)) {
                    Text(m.title, maxLines = 2, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.titleMedium)
                    if (m.sub.isNotEmpty()) Text(m.sub, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodySmall)
                }
            }
            if (m.dur > 0) {
                Slider(drag ?: (pos.toFloat() / m.dur), { drag = it }, onValueChangeFinished = {
                    drag?.let { TvLink.mediaCmd("seek", (it * m.dur).toLong()) }; drag = null
                })
                Row { Text(fmt(pos), style = MaterialTheme.typography.bodySmall); Spacer(Modifier.weight(1f)); Text(fmt(m.dur), style = MaterialTheme.typography.bodySmall) }
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
                IconButton({ TvLink.mediaCmd("prev") }) { Icon(Icons.Rounded.SkipPrevious, "Previous") }
                IconButton({ TvLink.mediaCmd("rew") }) { Icon(Icons.Rounded.Replay10, "Back 10 s") }
                FilledIconButton({ TvLink.mediaCmd("toggle") }, Modifier.size(52.dp)) { Icon(if (m.playing) Icons.Rounded.Pause else Icons.Rounded.PlayArrow, "Play / pause") }
                IconButton({ TvLink.mediaCmd("ff") }) { Icon(Icons.Rounded.Forward30, "Forward 30 s") }
                IconButton({ TvLink.mediaCmd("next") }) { Icon(Icons.Rounded.SkipNext, "Next") }
            }
        }
    }
}

private fun fmt(ms: Long): String { val s = ms / 1000; return if (s >= 3600) "%d:%02d:%02d".format(s / 3600, s / 60 % 60, s % 60) else "%d:%02d".format(s / 60, s % 60) }

@Composable
private fun DPad() {
    val size = (260 * Look.size / 100f).dp
    Box(Modifier.size(size).clip(CircleShape).background(MaterialTheme.colorScheme.surfaceVariant)) {
        PadKey(Icons.Rounded.KeyboardArrowUp, "Up", "up", Modifier.align(Alignment.TopCenter).padding(top = 10.dp))
        PadKey(Icons.Rounded.KeyboardArrowDown, "Down", "down", Modifier.align(Alignment.BottomCenter).padding(bottom = 10.dp))
        PadKey(Icons.AutoMirrored.Rounded.KeyboardArrowLeft, "Left", "left", Modifier.align(Alignment.CenterStart).padding(start = 10.dp))
        PadKey(Icons.AutoMirrored.Rounded.KeyboardArrowRight, "Right", "right", Modifier.align(Alignment.CenterEnd).padding(end = 10.dp))
        Box(Modifier.align(Alignment.Center).size(100.dp).clip(CircleShape).background(MaterialTheme.colorScheme.primary)
            .pressable(onTap = { TvLink.key("ok") }, onLong = { TvLink.key("ok", long = true) }),
            contentAlignment = Alignment.Center) { Text("OK", color = MaterialTheme.colorScheme.onPrimary, style = MaterialTheme.typography.titleMedium) }
    }
}

@Composable
private fun PadKey(icon: ImageVector, label: String, k: String, m: Modifier) {
    Box(m.size(72.dp).clip(CircleShape).pressable(onTap = { TvLink.key(k) }, repeat = true), contentAlignment = Alignment.Center) {
        Icon(icon, label, Modifier.size(44.dp), tint = onButton())
    }
}

/** Text and icons on a button: black on a light one. */
@Composable
fun onButton(): Color = if (MaterialTheme.colorScheme.surfaceVariant.luminance() > 0.45f) Color.Black else Color.White

/** A button's name; an app's own for "app:<package>". */
@Composable
fun labelOf(id: String): String {
    val apps by TvLink.apps.collectAsState()
    return keyById[id]?.label ?: apps.firstOrNull { "app:${it.pkg}" == id }?.name ?: "App"
}

/** A button's icon, or its app's picture. */
@Composable
fun Face(id: String, tint: Color) {
    val k = keyById[id]
    if (k != null) { Icon(k.icon, k.label, tint = tint); return }
    val pic = TvLink.icons[id.removePrefix("app:")]
    if (pic != null) Image(pic.asImageBitmap(), labelOf(id), Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
    else Text(labelOf(id).take(1), color = tint, style = MaterialTheme.typography.titleLarge)
}

@Composable
private fun Btn(id: String, repeat: Boolean = false, onLong: (() -> Unit)? = null, onTap: () -> Unit) {
    var down by remember { mutableStateOf(false) }
    val size = (58 * Look.size / 100f).dp
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        val hi = Look.nowHighlight
        Box(Modifier.size(size).clip(Look.buttonShape).background(if (down) hi else MaterialTheme.colorScheme.surfaceVariant)
            .pressable(onTap = onTap, onLong = onLong, repeat = repeat, onDown = { down = it }), contentAlignment = Alignment.Center) {
            Face(id, if (down) (if (hi.luminance() > 0.45f) Color.Black else Color.White) else onButton())
        }
        if (Look.labels) Text(labelOf(id), style = MaterialTheme.typography.labelSmall, maxLines = 1, overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(top = 4.dp).widthIn(max = maxOf(size, 76.dp)))
    }
}

/** Tap; hold = [onLong] (once) or, with [repeat], the tap again every 120 ms like a held remote button. */
@Composable
private fun Modifier.pressable(onTap: () -> Unit, onLong: (() -> Unit)? = null, repeat: Boolean = false, onDown: (Boolean) -> Unit = {}): Modifier {
    val haptic = LocalHapticFeedback.current
    val tap by rememberUpdatedState(onTap); val long by rememberUpdatedState(onLong)
    return pointerInput(repeat) {
        detectTapGestures(onPress = {
            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
            var fired = false
            onDown(true)
            coroutineScope {
                val job = launch {
                    delay(450)
                    if (repeat) { while (true) { fired = true; tap(); delay(120) } }
                    else long?.let { fired = true; haptic.performHapticFeedback(HapticFeedbackType.LongPress); it() }
                }
                val released = tryAwaitRelease()
                job.cancel(); onDown(false)
                if (released && !fired) tap()
            }
        })
    }
}
