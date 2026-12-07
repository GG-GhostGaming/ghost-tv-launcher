package online.ghostnode.tvlauncher

import android.os.Parcel
import android.util.Log
import java.util.concurrent.Executors

/**
 * Where the TV's hardware video window (the HDMI picture) sits on screen.
 *
 * This TV never lets an ordinary app's TvView show HDMI: SELinux keeps the picture's
 * sideband handle from reaching the app, so SurfaceFlinger never places it and the
 * hardware shows the input full screen under everything. TCL's display service
 * (`tcl_tv_display`, ITvDisplayManagerService) can move and resize that window
 * directly, and the shell user may call it, so Ghost TV calls it through Shizuku.
 *
 * Coordinates are panel pixels (3840x2160). Window 0 is the main video window.
 * Always put it back with [full] when done, or TCL's own TV app shows HDMI shrunk.
 */
object HdmiWindow {
    private const val TAG = "GhostHdmiWin"
    private const val DESC = "com.tcl.tv.display.ITvDisplayManagerService"
    private const val SET_DISPLAY_WINDOW = 22
    private const val SET_INPUT_COLOR_RANGE = 120
    private const val SET_DYNAMIC_CONTRAST = 47
    private const val GET_DYNAMIC_CONTRAST = 48
    private const val SET_DBC_LEVEL = 102
    private const val GET_DBC_LEVEL = 103
    const val PANEL_W = 3840
    const val PANEL_H = 2160

    private val worker = Executors.newSingleThreadExecutor()
    @Volatile private var pending: IntArray? = null
    private var last: IntArray? = null

    private val binder: android.os.IBinder? by lazy {
        runCatching {
            rikka.shizuku.ShizukuBinderWrapper(rikka.shizuku.SystemServiceHelper.getSystemService("tcl_tv_display"))
        }.onFailure { Log.w(TAG, "no tcl_tv_display", it) }.getOrNull()
    }

    /** Moves the HDMI picture to x,y (w x h), in panel pixels. Only the latest request is sent. */
    fun set(x: Int, y: Int, w: Int, h: Int, force: Boolean = false) {
        val r = intArrayOf(x.coerceIn(0, PANEL_W), y.coerceIn(0, PANEL_H), w.coerceIn(16, PANEL_W), h.coerceIn(16, PANEL_H))
        pending = r
        worker.execute {
            val now = pending ?: return@execute
            pending = null
            if (!force && now.contentEquals(last)) return@execute
            if (send(now)) last = now
        }
    }

    fun full() = set(0, 0, PANEL_W, PANEL_H, force = true)

    /**
     * Colour range of the main window: 0 limited, 1 full, 2 auto. Under an app TCL's auto
     * mode treats limited-range HDMI (16-235) as full, so it looks grey and washed out
     * (TCL's own TV app gets it right through the compositor path we're denied). Never saved.
     */
    const val RANGE_LIMITED = 0
    const val RANGE_AUTO = 2
    fun colorRange(range: Int) = worker.execute {
        call(SET_INPUT_COLOR_RANGE, 0, range, 0)?.let { Log.i(TAG, "setInputColorRange $range -> ${it != 0}") }   // window 0, range, exec (not saved)
    }

    /**
     * TCL's Dynamic Contrast sets the backlight from the brightness of the video alone:
     * under Multiview an empty or dark input dims the whole TV, our panels too. Off while
     * Multiview is open (the TV turns it back on with every input switch, so say it again),
     * the user's own level back when it closes. Never saved.
     */
    @Volatile private var userContrast: Int? = null
    @Volatile private var userDbc: Int? = null
    /**
     * Also TCL's DBC (dynamic backlight): some picture modes (STANDARD, used for an empty
     * input or the PC) switch it on and the backlight follows the video's brightness, so a
     * black input dims everything. Off as well, its level put back by [dynamicContrastRestore].
     */
    fun dynamicContrastOff() = worker.execute {
        if (userContrast == null) call(GET_DYNAMIC_CONTRAST, 0)?.let { if (it > 0) userContrast = it }
        if (userDbc == null) call(GET_DBC_LEVEL)?.let { if (it > 0) userDbc = it }
        val dc = call(SET_DYNAMIC_CONTRAST, 0, 0, 0, 0)   // window 0, current mode, 0, exec
        val dbc = call(SET_DBC_LEVEL, 0, 0, 0)            // current mode, 0, exec
        Log.i(TAG, "dynamic contrast off -> $dc, DBC off -> $dbc (user levels $userContrast / $userDbc)")
    }
    fun dynamicContrastRestore() = worker.execute {
        userContrast?.let { call(SET_DYNAMIC_CONTRAST, 0, 0, it, 0); Log.i(TAG, "dynamic contrast back to $it") }
        userDbc?.let { call(SET_DBC_LEVEL, 0, it, 0); Log.i(TAG, "DBC back to $it") }
        userContrast = null; userDbc = null
    }

    /** One call to TCL's display service with int arguments; its int answer, or null. Worker thread only. */
    internal fun call(code: Int, vararg args: Int): Int? {
        if (!ShizukuShell.hasPermission()) return null
        val b = binder ?: return null
        val data = Parcel.obtain(); val reply = Parcel.obtain()
        return try {
            data.writeInterfaceToken(DESC)
            args.forEach { data.writeInt(it) }
            b.transact(code, data, reply, 0)
            reply.readException()
            reply.readInt()
        } catch (t: Throwable) { Log.w(TAG, "call $code failed", t); null }
        finally { data.recycle(); reply.recycle() }
    }

    private fun send(r: IntArray): Boolean {
        if (!ShizukuShell.hasPermission()) { Log.w(TAG, "no Shizuku"); return false }
        val b = binder
        if (b != null) {
            val data = Parcel.obtain(); val reply = Parcel.obtain()
            try {
                data.writeInterfaceToken(DESC)
                data.writeInt(0)            // window id: main
                data.writeInt(1)            // WindowRect present
                data.writeInt(20)           // WindowRect parcel size (5 ints)
                r.forEach { data.writeInt(it) }
                b.transact(SET_DISPLAY_WINDOW, data, reply, 0)
                reply.readException()
                val ok = reply.readInt() != 0
                Log.i(TAG, "setDisplayWindow ${r.joinToString()} -> $ok")
                return ok
            } catch (t: Throwable) {
                Log.w(TAG, "binder call failed, trying shell", t)
            } finally { data.recycle(); reply.recycle() }
        }
        val res = runCatching {
            ShizukuShell.exec("service call tcl_tv_display $SET_DISPLAY_WINDOW i32 0 i32 1 i32 20 i32 ${r[0]} i32 ${r[1]} i32 ${r[2]} i32 ${r[3]}")
        }.getOrNull()
        return res?.code == 0
    }
}
