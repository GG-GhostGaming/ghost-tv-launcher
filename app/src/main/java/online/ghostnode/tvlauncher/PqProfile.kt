package online.ghostnode.tvlauncher

import android.content.Context
import android.util.Log
import org.json.JSONArray
import org.json.JSONObject

/**
 * Multiview's picture profile. In Multiview the TV's backlight must stay steady, but TCL
 * ties these settings to each input's saved picture profile and loads it on every input
 * switch (that is what dimmed and faded the screen):
 *  - Dynamic Contrast and DBC (dynamic backlight): backlight follows the video picture alone,
 *  - micro dimming: the same, finer,
 *  - input colour range: auto shows the Xbox's limited range washed out under an app.
 *
 * So, behind Multiview's setup screen, each connected input is opened in turn and, while
 * it is the TV's current input, its own values are recorded and Multiview's written into
 * its saved profile. Closing Multiview opens them again and writes the recorded values
 * back. The recorded values are stored (Prefs) BEFORE anything is changed, so a crash,
 * Home or a power-off can't lose them: [pending] inputs are restored the next time
 * Ghost TV's Home comes up (RestorePqActivity).
 *
 * TCL's calls only reach the CURRENT input's profile in its current picture mode, hence
 * records keyed by input and picture mode. All calls are binder calls: worker threads only.
 */
object PqProfile {
    private const val TAG = "GhostPq"
    private const val KEY = "mv_pq_saved"

    // tcl_tv_display (ITvDisplayManagerService) transactions.
    private const val GET_PICTURE_MODE = 27
    private const val SET_DC = 47; private const val GET_DC = 48
    private const val SET_DBC = 102; private const val GET_DBC = 103
    private const val SET_MICRO = 98; private const val GET_MICRO = 99
    private const val SET_RANGE = 120; private const val GET_RANGE = 121
    private const val CURRENT = 0          // EnApplyType.EN_APPLY_CURRENT
    private const val EXEC = 0             // EnTclActType: run, don't save
    private const val EXEC_SAVE = 2        // run and save into the profile

    data class Values(val dc: Int, val dbc: Int, val micro: Int, val range: Int) {
        fun toJson() = JSONArray(listOf(dc, dbc, micro, range))
        companion object { fun of(a: JSONArray) = Values(a.getInt(0), a.getInt(1), a.getInt(2), a.getInt(3)) }
    }
    /** Multiview's values: nothing follows the picture, limited colour range. */
    val MULTIVIEW = Values(dc = 0, dbc = 0, micro = 0, range = 0)

    private fun h() = HdmiWindow

    fun pictureMode(): Int? = h().call(GET_PICTURE_MODE)

    fun read(): Values? {
        val dc = h().call(GET_DC, 0) ?: return null
        val dbc = h().call(GET_DBC) ?: return null
        val micro = h().call(GET_MICRO) ?: return null
        val range = h().call(GET_RANGE, 0) ?: return null
        return Values(dc, dbc, micro, range)
    }

    fun write(v: Values, save: Boolean) {
        val act = if (save) EXEC_SAVE else EXEC
        h().call(SET_DC, 0, CURRENT, v.dc, act)
        h().call(SET_DBC, CURRENT, v.dbc, act)
        h().call(SET_MICRO, CURRENT, v.micro, act)
        h().call(SET_RANGE, 0, v.range, act)
    }

    // ---- Records (input|mode -> user's values), kept until written back ----------------

    @Synchronized private fun load(ctx: Context): JSONObject =
        runCatching { JSONObject(Prefs(ctx).raw(KEY) ?: "{}") }.getOrDefault(JSONObject())
    @Synchronized private fun store(ctx: Context, o: JSONObject) {
        Prefs(ctx).putRaw(KEY, if (o.length() == 0) null else o.toString())
    }

    /** Inputs with values still to be put back. */
    fun pending(ctx: Context): Set<String> = load(ctx).keys().asSequence().map { it.substringBeforeLast('|') }.toSet()

    /**
     * The TV's current input is [inputId]: record its values (once) and give its profile
     * Multiview's. Safe to call again: an input already done is left alone.
     */
    @Synchronized fun prepareCurrent(ctx: Context, inputId: String): Boolean {
        val mode = pictureMode() ?: return false
        val cur = read() ?: return false
        val key = "$inputId|$mode"
        val recs = load(ctx)
        if (!recs.has(key)) {
            // Already Multiview's values with no record of this input: if another input in
            // the same picture mode was done, the TV shares the profile and those are the
            // user's real values; otherwise the user had these values anyway.
            var orig = cur
            if (cur == MULTIVIEW) for (k in recs.keys()) if (k.endsWith("|$mode")) { orig = Values.of(recs.getJSONArray(k)); break }
            recs.put(key, orig.toJson())
            store(ctx, recs)                       // saved before anything changes
            Log.i(TAG, "recorded $key = $orig")
        }
        if (cur != MULTIVIEW) write(MULTIVIEW, save = true)
        Log.i(TAG, "prepared $key (was $cur)")
        return true
    }

    /** The TV's current input is [inputId]: put the user's values back for its current mode. */
    @Synchronized fun restoreCurrent(ctx: Context, inputId: String): Boolean {
        val mode = pictureMode() ?: return false
        val key = "$inputId|$mode"
        val recs = load(ctx)
        val orig = if (recs.has(key)) Values.of(recs.getJSONArray(key)) else {
            Log.i(TAG, "nothing recorded for $key"); return true
        }
        write(orig, save = true)
        recs.remove(key)
        store(ctx, recs)
        Log.i(TAG, "restored $key = $orig")
        return true
    }

    /** While Multiview shows [inputId]: if the values were changed (menu, the TV), set them back (not saved). */
    fun enforce(): Boolean {
        val cur = read() ?: return false
        if (cur == MULTIVIEW) return false
        write(MULTIVIEW, save = false)
        Log.i(TAG, "enforced Multiview values (were $cur)")
        return true
    }
}
