package online.ghostnode.tvlauncher

import android.util.Base64
import android.util.Log
import org.json.JSONArray
import org.json.JSONObject
import java.io.DataInputStream
import java.io.OutputStream
import java.net.HttpURLConnection
import java.net.InetSocketAddress
import java.net.Socket
import java.net.URL
import java.security.SecureRandom
import javax.net.ssl.SSLSocketFactory

/**
 * Home Assistant over its local REST API (plus one WebSocket call for the dashboard
 * list) with a long-lived access token. All calls block.
 */
class HomeAssistant(private val prefs: Prefs) {
    data class Entity(
        val id: String, val name: String, val state: String, val domain: String,
        val area: String? = null, val attrs: JSONObject = JSONObject(),
    ) {
        val isOn get() = state == "on" || state == "open" || state == "playing" || state == "unlocked" ||
            state == "heat" || state == "cool" || state == "heat_cool" || state == "auto" || state == "home"
        val controllable get() = domain in TOGGLE || domain in ACTIVATE
        val unavailable get() = state == "unavailable" || state == "unknown"
        /** 0-100, lights that dim. */
        val brightness: Int? get() = if (domain == "light" && attrs.has("brightness") && !attrs.isNull("brightness"))
            (attrs.optInt("brightness") * 100 + 127) / 255 else null
        val dimmable get() = domain == "light" && (attrs.optJSONArray("supported_color_modes")?.let { m ->
            (0 until m.length()).any { m.optString(it) != "onoff" } } ?: attrs.has("brightness"))
        private val colorModes: Set<String> get() = attrs.optJSONArray("supported_color_modes")?.let { m -> (0 until m.length()).map { m.optString(it) }.toSet() } ?: emptySet()
        /** A light Home Assistant can set to any colour (its supported_color_modes). */
        val colorful get() = domain == "light" && colorModes.any { it in setOf("hs", "rgb", "rgbw", "rgbww", "xy") }
        /** A light with a white colour temperature (warm - cool). */
        val tunableWhite get() = domain == "light" && "color_temp" in colorModes
        val minKelvin get() = attrs.optInt("min_color_temp_kelvin", 2000)
        val maxKelvin get() = attrs.optInt("max_color_temp_kelvin", 6500)
        /** Current colour as hue (0-360) and saturation (0-100), if it has one. */
        val hs: Pair<Float, Float>? get() = attrs.optJSONArray("hs_color")?.takeIf { it.length() == 2 }?.let { it.optDouble(0).toFloat() to it.optDouble(1).toFloat() }
        val kelvin: Int? get() = attrs.optInt("color_temp_kelvin", 0).takeIf { it > 0 }

        /** What the tile says under the name. */
        val summary: String get() = when {
            unavailable -> "Unavailable"
            domain == "light" && state == "on" && brightness != null -> "On · ${brightness}%"
            domain == "climate" -> listOfNotNull(
                attrs.optDouble("current_temperature").takeIf { !it.isNaN() }?.let { "${fmt(it)}°" },
                state.replace('_', ' ').replaceFirstChar { it.uppercase() },
                attrs.optDouble("temperature").takeIf { !it.isNaN() }?.let { "→ ${fmt(it)}°" }).joinToString(" · ")
            domain == "cover" && attrs.has("current_position") -> "${state.replaceFirstChar { it.uppercase() }} · ${attrs.optInt("current_position")}%"
            domain == "media_player" && state == "playing" -> attrs.optString("media_title").ifBlank { "Playing" }
            domain == "sensor" -> state.toDoubleOrNull()?.let { fmt(it) }.orEmpty().ifBlank { state } +
                attrs.optString("unit_of_measurement").let { if (it.isBlank()) "" else " $it" }
            domain == "weather" -> listOfNotNull(state.replace('-', ' ').replaceFirstChar { it.uppercase() },
                attrs.optDouble("temperature").takeIf { !it.isNaN() }?.let { "${fmt(it)}${attrs.optString("temperature_unit")}" }).joinToString(" · ")
            domain == "binary_sensor" -> when (state) { "on" -> binaryOn(attrs.optString("device_class")); "off" -> binaryOff(attrs.optString("device_class")); else -> state }
            domain in ACTIVATE -> "Run"
            else -> state.replace('_', ' ').replaceFirstChar { it.uppercase() }
        }
    }

    data class Dashboard(val path: String, val title: String)

    companion object {
        private const val TAG = "GhostHA"
        val TOGGLE = setOf("light", "switch", "fan", "input_boolean", "cover", "lock", "media_player", "climate", "siren", "humidifier", "vacuum")
        val ACTIVATE = setOf("scene", "script", "button", "input_button", "automation")
        /** Shown (read-only) when enabled. */
        val DISPLAY = setOf("sensor", "binary_sensor", "weather", "person")
        val DOMAINS = TOGGLE + ACTIVATE + DISPLAY

        fun fmt(d: Double) = if (d % 1.0 == 0.0) d.toLong().toString() else "%.1f".format(d)
        private fun binaryOn(c: String) = when (c) { "door", "window", "opening", "garage_door" -> "Open"; "motion", "occupancy", "presence" -> "Detected"; "moisture" -> "Wet"; "lock" -> "Unlocked"; else -> "On" }
        private fun binaryOff(c: String) = when (c) { "door", "window", "opening", "garage_door" -> "Closed"; "motion", "occupancy", "presence" -> "Clear"; "moisture" -> "Dry"; "lock" -> "Locked"; else -> "Off" }

        // Rooms change rarely: one lookup every few minutes is plenty.
        @Volatile private var areaCache: Pair<Long, Map<String, String>>? = null
    }

    val configured get() = prefs.haUrl.isNotBlank() && prefs.haToken.isNotBlank()

    private fun call(method: String, path: String, body: JSONObject? = null, url: String = prefs.haUrl, token: String = prefs.haToken): String? {
        val c = URL(url + path).openConnection() as HttpURLConnection
        c.requestMethod = method; c.connectTimeout = 4000; c.readTimeout = 10000
        c.setRequestProperty("Authorization", "Bearer $token")
        c.setRequestProperty("Content-Type", "application/json")
        return try {
            if (body != null) { c.doOutput = true; c.outputStream.use { it.write(body.toString().toByteArray()) } }
            if (c.responseCode in 200..299) c.inputStream.bufferedReader().readText()
            else { Log.w(TAG, "$method $path -> ${c.responseCode}"); null }
        } catch (t: Throwable) { Log.w(TAG, "$method $path: ${t.message}"); null } finally { c.disconnect() }
    }

    fun test(url: String, token: String): Boolean = call("GET", "/api/", url = url.trimEnd('/'), token = token) != null

    /** Entity id -> room (area) name, from Home Assistant's templates. */
    private fun areas(): Map<String, String> {
        areaCache?.let { (at, m) -> if (System.currentTimeMillis() - at < 5 * 60_000) return m }
        val tpl = "{% set ns = namespace(o=[]) %}{% for s in states %}{% set a = area_name(s.entity_id) %}" +
            "{% if a %}{% set ns.o = ns.o + [[s.entity_id, a]] %}{% endif %}{% endfor %}{{ ns.o | tojson }}"
        val m = runCatching {
            val arr = JSONArray(call("POST", "/api/template", JSONObject().put("template", tpl)) ?: return emptyMap())
            (0 until arr.length()).associate { arr.getJSONArray(it).let { p -> p.getString(0) to p.getString(1) } }
        }.getOrElse { Log.w(TAG, "areas: ${it.message}"); emptyMap() }
        areaCache = System.currentTimeMillis() to m
        return m
    }

    /** Everything Ghost TV can show or control, with rooms; null when Home Assistant can't be reached. */
    fun states(withAreas: Boolean = true): List<Entity>? {
        val arr = JSONArray(call("GET", "/api/states") ?: return null)
        val rooms = if (withAreas) areas() else emptyMap()
        return (0 until arr.length()).map { arr.getJSONObject(it) }.mapNotNull { o ->
            val id = o.optString("entity_id"); val domain = id.substringBefore('.')
            if (domain !in DOMAINS) return@mapNotNull null
            val a = o.optJSONObject("attributes") ?: JSONObject()
            Entity(id, a.optString("friendly_name").ifBlank { id }, o.optString("state"), domain, rooms[id], a)
        }.sortedWith(compareBy({ it.area ?: "￿" }, { it.name.lowercase() }))
    }

    fun service(domain: String, service: String, data: JSONObject): Boolean =
        call("POST", "/api/services/$domain/$service", data) != null

    /** Toggle or activate; returns true on success. */
    fun press(e: Entity): Boolean {
        val (domain, service) = when (e.domain) {
            "scene", "script" -> e.domain to "turn_on"
            "button", "input_button" -> e.domain to "press"
            "automation" -> "automation" to "trigger"
            "lock" -> "lock" to (if (e.state == "locked") "unlock" else "lock")
            "cover" -> "cover" to "toggle"
            "media_player" -> "media_player" to "media_play_pause"
            "climate" -> "climate" to "toggle"
            "vacuum" -> "vacuum" to (if (e.state == "cleaning") "return_to_base" else "start")
            in DISPLAY -> return false
            else -> "homeassistant" to "toggle"
        }
        return service(domain, service, JSONObject().put("entity_id", e.id))
    }

    fun setBrightness(e: Entity, pct: Int) = if (pct <= 0) service("light", "turn_off", JSONObject().put("entity_id", e.id))
        else service("light", "turn_on", JSONObject().put("entity_id", e.id).put("brightness_pct", pct.coerceIn(1, 100)))
    fun setHs(e: Entity, h: Float, s: Float) = service("light", "turn_on", JSONObject().put("entity_id", e.id)
        .put("hs_color", JSONArray().put(h.toDouble()).put(s.toDouble())))
    fun setKelvin(e: Entity, k: Int) = service("light", "turn_on", JSONObject().put("entity_id", e.id).put("color_temp_kelvin", k))
    fun setTemperature(e: Entity, t: Double) = service("climate", "set_temperature", JSONObject().put("entity_id", e.id).put("temperature", t))
    fun setCoverPosition(e: Entity, p: Int) = service("cover", "set_cover_position", JSONObject().put("entity_id", e.id).put("position", p.coerceIn(0, 100)))
    fun setVolume(e: Entity, v: Double) = service("media_player", "volume_set", JSONObject().put("entity_id", e.id).put("volume_level", v.coerceIn(0.0, 1.0)))
    fun media(e: Entity, service: String) = service("media_player", service, JSONObject().put("entity_id", e.id))

    /**
     * Your Home Assistant profile picture (the person linked to the user this token belongs to,
     * else the only person with a picture), saved to [dest]. False if there's none.
     */
    fun savePersonPicture(dest: java.io.File): Boolean = runCatching {
        val me = runCatching { ws(JSONObject().put("type", "auth/current_user"))?.optJSONObject("result")?.optString("id") }.getOrNull()
        val arr = JSONArray(call("GET", "/api/states") ?: return false)
        val people = (0 until arr.length()).map { arr.getJSONObject(it) }
            .filter { it.optString("entity_id").startsWith("person.") }
            .mapNotNull { o -> o.optJSONObject("attributes")?.takeIf { it.optString("entity_picture").isNotBlank() } }
        val a = people.firstOrNull { me != null && it.optString("user_id") == me } ?: people.singleOrNull() ?: return false
        val pic = a.optString("entity_picture")
        val c = URL(if (pic.startsWith("http")) pic else prefs.haUrl.trimEnd('/') + pic).openConnection() as HttpURLConnection
        c.connectTimeout = 4000; c.readTimeout = 10000
        c.setRequestProperty("Authorization", "Bearer ${prefs.haToken}")
        try {
            if (c.responseCode !in 200..299) return false
            val tmp = java.io.File(dest.path + ".part")
            c.inputStream.use { i -> tmp.outputStream().use { i.copyTo(it) } }
            tmp.length() > 0 && tmp.renameTo(dest)
        } finally { c.disconnect() }
    }.getOrElse { Log.w(TAG, "person picture: ${it.message}"); false }

    /** The dashboards (Lovelace) set up in Home Assistant, Overview first. Needs one WebSocket call. */
    fun dashboards(): List<Dashboard>? {
        val res = runCatching { ws(JSONObject().put("type", "lovelace/dashboards/list")) }
            .onFailure { Log.w(TAG, "dashboards: ${it.message}") }.getOrNull() ?: return null
        val arr = res.optJSONArray("result") ?: return null
        val list = (0 until arr.length()).map { arr.getJSONObject(it) }
            .filter { it.optBoolean("show_in_sidebar", true) || it.optString("url_path").isNotBlank() }
            .map { Dashboard(it.optString("url_path"), it.optString("title").ifBlank { it.optString("url_path") }) }
        return listOf(Dashboard("lovelace", "Overview")) + list
    }

    // ---- Minimal WebSocket client (one request, then close) -----------------------------

    private fun ws(cmd: JSONObject): JSONObject? {
        val u = URL(prefs.haUrl)
        val secure = u.protocol == "https"
        val port = if (u.port > 0) u.port else if (secure) 443 else 80
        val raw = Socket().apply { connect(InetSocketAddress(u.host, port), 4000); soTimeout = 8000 }
        val s = if (secure) (SSLSocketFactory.getDefault() as SSLSocketFactory).createSocket(raw, u.host, port, true) else raw
        s.use { sock ->
            val out = sock.getOutputStream(); val inp = DataInputStream(sock.getInputStream())
            val key = Base64.encodeToString(ByteArray(16).also { SecureRandom().nextBytes(it) }, Base64.NO_WRAP)
            out.write(("GET ${u.path.trimEnd('/')}/api/websocket HTTP/1.1\r\nHost: ${u.host}:$port\r\nUpgrade: websocket\r\n" +
                "Connection: Upgrade\r\nSec-WebSocket-Key: $key\r\nSec-WebSocket-Version: 13\r\n\r\n").toByteArray())
            out.flush()
            // Response headers
            val head = StringBuilder()
            while (!head.endsWith("\r\n\r\n")) { val b = inp.read(); if (b < 0) return null; head.append(b.toChar()) }
            if (!head.startsWith("HTTP/1.1 101")) { Log.w(TAG, "ws: ${head.lineSequence().first()}"); return null }
            fun recv(): JSONObject? {
                while (true) {
                    val b0 = inp.readUnsignedByte(); val b1 = inp.readUnsignedByte()
                    var len = (b1 and 0x7f).toLong()
                    if (len == 126L) len = inp.readUnsignedShort().toLong() else if (len == 127L) len = inp.readLong()
                    val data = ByteArray(len.toInt()); inp.readFully(data)
                    when (b0 and 0x0f) {
                        1 -> return JSONObject(String(data))
                        8 -> return null
                        9 -> send(out, data, 0xA) // ping -> pong
                    }
                }
            }
            if (recv()?.optString("type") != "auth_required") return null
            send(out, JSONObject().put("type", "auth").put("access_token", prefs.haToken).toString().toByteArray(), 1)
            if (recv()?.optString("type") != "auth_ok") { Log.w(TAG, "ws auth failed"); return null }
            send(out, JSONObject(cmd.toString()).put("id", 1).toString().toByteArray(), 1)
            while (true) { val m = recv() ?: return null; if (m.optInt("id") == 1) return m }
        }
    }

    private fun send(out: OutputStream, data: ByteArray, op: Int) {
        val mask = ByteArray(4).also { SecureRandom().nextBytes(it) }
        val h = java.io.ByteArrayOutputStream()
        h.write(0x80 or op)
        when {
            data.size < 126 -> h.write(0x80 or data.size)
            data.size < 65536 -> { h.write(0x80 or 126); h.write(data.size shr 8); h.write(data.size and 0xff) }
            else -> { h.write(0x80 or 127); for (i in 7 downTo 0) h.write(((data.size.toLong() shr (8 * i)) and 0xff).toInt()) }
        }
        h.write(mask)
        h.write(ByteArray(data.size) { (data[it].toInt() xor mask[it % 4].toInt()).toByte() })
        out.write(h.toByteArray()); out.flush()
    }
}
