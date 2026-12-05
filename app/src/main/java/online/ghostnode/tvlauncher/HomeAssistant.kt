package online.ghostnode.tvlauncher

import android.util.Log
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

/** Home Assistant over its local REST API with a long-lived access token. All calls block. */
class HomeAssistant(private val prefs: Prefs) {
    data class Entity(val id: String, val name: String, val state: String, val domain: String) {
        val isOn get() = state == "on" || state == "open" || state == "playing" || state == "unlocked"
        val controllable get() = domain in TOGGLE || domain in ACTIVATE
    }

    companion object {
        private const val TAG = "GhostHA"
        val TOGGLE = setOf("light", "switch", "fan", "input_boolean", "cover", "lock", "media_player", "climate")
        val ACTIVATE = setOf("scene", "script", "button")
    }

    val configured get() = prefs.haUrl.isNotBlank() && prefs.haToken.isNotBlank()

    private fun call(method: String, path: String, body: JSONObject? = null, url: String = prefs.haUrl, token: String = prefs.haToken): String? {
        val c = URL(url + path).openConnection() as HttpURLConnection
        c.requestMethod = method; c.connectTimeout = 4000; c.readTimeout = 8000
        c.setRequestProperty("Authorization", "Bearer $token")
        c.setRequestProperty("Content-Type", "application/json")
        return try {
            if (body != null) { c.doOutput = true; c.outputStream.use { it.write(body.toString().toByteArray()) } }
            if (c.responseCode in 200..299) c.inputStream.bufferedReader().readText()
            else { Log.w(TAG, "$method $path -> ${c.responseCode}"); null }
        } catch (t: Throwable) { Log.w(TAG, "$method $path: ${t.message}"); null } finally { c.disconnect() }
    }

    fun test(url: String, token: String): Boolean = call("GET", "/api/", url = url.trimEnd('/'), token = token) != null

    fun states(): List<Entity> {
        val arr = JSONArray(call("GET", "/api/states") ?: return emptyList())
        return (0 until arr.length()).map { arr.getJSONObject(it) }.map { o ->
            val id = o.optString("entity_id")
            Entity(id, o.optJSONObject("attributes")?.optString("friendly_name")?.ifBlank { null } ?: id,
                o.optString("state"), id.substringBefore('.'))
        }.filter { it.controllable }.sortedWith(compareBy({ it.domain }, { it.name.lowercase() }))
    }

    /** Toggle or activate; returns true on success. */
    fun press(e: Entity): Boolean {
        val (domain, service) = when (e.domain) {
            "scene" -> "scene" to "turn_on"
            "script" -> "script" to "turn_on"
            "button" -> "button" to "press"
            "lock" -> "lock" to (if (e.state == "locked") "unlock" else "lock")
            "cover" -> "cover" to "toggle"
            "media_player" -> "media_player" to "media_play_pause"
            "climate" -> "climate" to "toggle"
            else -> "homeassistant" to "toggle"
        }
        return call("POST", "/api/services/$domain/$service", JSONObject().put("entity_id", e.id)) != null
    }
}
