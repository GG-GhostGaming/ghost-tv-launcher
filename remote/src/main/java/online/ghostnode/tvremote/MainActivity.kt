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
        TvLink.init(this)
        if (Build.VERSION.SDK_INT >= 33) askNotify.launch(Manifest.permission.POST_NOTIFICATIONS)
        setContent {
            val dark = darkColorScheme(primary = Color(0xFF8AB4FF), background = Color.Black, surface = Color(0xFF121212))
            val scheme = if (Build.VERSION.SDK_INT >= 31) dynamicDarkColorScheme(this).copy(background = Color.Black) else dark
            MaterialTheme(colorScheme = scheme) { Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) { RemoteScreen() } }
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
        if (showSettings) SettingsCard()
        if (status is Status.NeedCode || status is Status.BadCode) PairCard(status is Status.BadCode)
        Spacer(Modifier.height(12.dp))
        media?.let { MediaCard(it) }
        Spacer(Modifier.height(12.dp))
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
            Btn(Icons.Rounded.PowerSettingsNew, "Power") { TvLink.key("power") }
            Btn(Icons.Rounded.Tune, "Quick panel") { TvLink.open("quickpanel") }
            Btn(Icons.Rounded.Keyboard, "Keyboard") { showKeyboard = !showKeyboard }
            Btn(Icons.Rounded.ContentPaste, "Send clipboard") {
                val t = ctx.getSystemService(ClipboardManager::class.java)?.primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(ctx)?.toString()
                if (t.isNullOrEmpty()) Toast.makeText(ctx, "The clipboard is empty", Toast.LENGTH_SHORT).show()
                else { TvLink.clip(t); Toast.makeText(ctx, "Sent to the TV's clipboard", Toast.LENGTH_SHORT).show() }
            }
        }
        Spacer(Modifier.height(12.dp))
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
            Btn(Icons.AutoMirrored.Rounded.Input, "Input") { TvLink.open("inputs") }
            Btn(Icons.Rounded.Mic, "Voice", onLong = { TvLink.open("voice") }) {
                // Listens on the phone, then asks on the TV. No speech app: the TV's own assistant.
                runCatching { listen.launch(Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
                    .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                    .putExtra(RecognizerIntent.EXTRA_PROMPT, "Ask the TV")) }.onFailure { TvLink.open("voice") }
            }
            Btn(Icons.Rounded.LiveTv, "TV") { TvLink.open("tv") }
            Btn(Icons.Rounded.Dialpad, "123") { showNumbers = !showNumbers }
        }
        if (showNumbers) { Spacer(Modifier.height(12.dp)); NumbersCard() }
        if (showKeyboard) { Spacer(Modifier.height(12.dp)); KeyboardCard() }
        Spacer(Modifier.height(20.dp))
        DPad()
        Spacer(Modifier.height(20.dp))
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
            Btn(Icons.AutoMirrored.Rounded.ArrowBack, "Back", onLong = { TvLink.key("back", long = true) }) { TvLink.key("back") }
            Btn(Icons.Rounded.Home, "Home", onLong = { TvLink.key("home", long = true) }) { TvLink.key("home") }
            Btn(Icons.Rounded.Menu, "Menu") { TvLink.key("menu") }
            Btn(Icons.Rounded.Info, "Info") { TvLink.key("info") }
        }
        Spacer(Modifier.height(12.dp))
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
            Btn(Icons.AutoMirrored.Rounded.VolumeDown, "Volume down", repeat = true) { TvLink.key("voldown") }
            Btn(Icons.AutoMirrored.Rounded.VolumeOff, "Mute") { TvLink.key("mute") }
            Btn(Icons.AutoMirrored.Rounded.VolumeUp, "Volume up", repeat = true) { TvLink.key("volup") }
        }
        Spacer(Modifier.height(12.dp))
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
            Btn(Icons.Rounded.KeyboardArrowDown, "Channel down", repeat = true) { TvLink.key("chdown") }
            Btn(Icons.Rounded.GridView, "Guide") { TvLink.key("guide") }
            Btn(Icons.Rounded.KeyboardArrowUp, "Channel up", repeat = true) { TvLink.key("chup") }
        }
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
private fun SettingsCard() {
    val ctx = LocalContext.current
    var bg by remember { mutableStateOf(TvLink.background) }
    var host by remember { mutableStateOf(TvLink.manualHost) }
    Card(Modifier.fillMaxWidth().padding(top = 8.dp)) {
        Column(Modifier.padding(16.dp)) {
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
    val size = 260.dp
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
        Icon(icon, label, Modifier.size(44.dp))
    }
}

@Composable
private fun Btn(icon: ImageVector, label: String, repeat: Boolean = false, onLong: (() -> Unit)? = null, onTap: () -> Unit) {
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Box(Modifier.size(58.dp).clip(CircleShape).background(MaterialTheme.colorScheme.surfaceVariant)
            .pressable(onTap = onTap, onLong = onLong, repeat = repeat), contentAlignment = Alignment.Center) { Icon(icon, label) }
        Text(label, style = MaterialTheme.typography.labelSmall, modifier = Modifier.padding(top = 4.dp))
    }
}

/** Tap; hold = [onLong] (once) or, with [repeat], the tap again every 120 ms like a held remote button. */
@Composable
private fun Modifier.pressable(onTap: () -> Unit, onLong: (() -> Unit)? = null, repeat: Boolean = false): Modifier {
    val haptic = LocalHapticFeedback.current
    val tap by rememberUpdatedState(onTap); val long by rememberUpdatedState(onLong)
    return pointerInput(repeat) {
        detectTapGestures(onPress = {
            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
            var fired = false
            coroutineScope {
                val job = launch {
                    delay(450)
                    if (repeat) { while (true) { fired = true; tap(); delay(120) } }
                    else long?.let { fired = true; haptic.performHapticFeedback(HapticFeedbackType.LongPress); it() }
                }
                val released = tryAwaitRelease()
                job.cancel()
                if (released && !fired) tap()
            }
        })
    }
}
