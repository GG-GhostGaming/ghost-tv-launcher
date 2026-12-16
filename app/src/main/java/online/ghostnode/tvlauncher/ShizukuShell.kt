package online.ghostnode.tvlauncher

import android.content.pm.PackageManager
import android.util.Log
import rikka.shizuku.Shizuku
import java.io.File
import java.io.InputStream

/**
 * Runs shell commands as the `shell` user through Shizuku (works with stock
 * Shizuku and forks like Shizuku+ that speak the same binder protocol).
 */
object ShizukuShell {
    private const val TAG = "GhostShizuku"
    const val REQUEST_CODE = 4711

    /** Server is running and has sent us its binder. */
    fun isRunning(): Boolean = try { Shizuku.pingBinder() } catch (_: Throwable) { false }

    fun hasPermission(): Boolean = try {
        isRunning() && !Shizuku.isPreV11() &&
            Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED
    } catch (_: Throwable) { false }

    fun requestPermissionIfNeeded() {
        try {
            if (isRunning() && !hasPermission() && !Shizuku.shouldShowRequestPermissionRationale()) {
                Shizuku.requestPermission(REQUEST_CODE)
            }
        } catch (t: Throwable) { Log.w(TAG, "requestPermission failed", t) }
    }

    data class Result(val code: Int, val out: String)

    /** Runs [cmd] via `sh -c`, optionally piping [stdin] in. Needs [hasPermission]. */
    fun exec(cmd: String, stdin: InputStream? = null): Result {
        // Shizuku.newProcess is hidden in API 13 but still present; it is the
        // simplest way to get a shell-uid process without a UserService.
        val m = Shizuku::class.java.getDeclaredMethod(
            "newProcess", Array<String>::class.java, Array<String>::class.java, String::class.java
        )
        m.isAccessible = true
        val p = m.invoke(null, arrayOf("sh", "-c", cmd), null, null) as Process
        if (stdin != null) {
            p.outputStream.use { out -> stdin.use { it.copyTo(out) } }
        } else {
            p.outputStream.close()
        }
        val out = p.inputStream.bufferedReader().readText() + p.errorStream.bufferedReader().readText()
        val code = p.waitFor()
        // Read-only queries run every ~0.6 s while Multiview has app panes; logging them all
        // pushed everything else out of the log within a minute. Log them only when they fail.
        val query = cmd.startsWith("am stack list") || cmd.startsWith("dumpsys ")
        if (!query || code != 0) Log.i(TAG, "exec[$code] $cmd -> ${out.trim().take(300)}")
        return Result(code, out.trim())
    }

    /**
     * Silent install/upgrade of [apk] as the shell user. The install kills our
     * process, but the shell process keeps running, so it reopens [relaunch].
     */
    fun installApk(apk: File, relaunch: String? = null): Boolean {
        if (relaunch != null) {
            // Shizuku kills our child processes when our app dies (which the
            // install does), so start a detached watcher first: it waits for the
            // old process to go away, then reopens the launcher.
            val pkg = relaunch.substringBefore('/')
            exec("setsid sh -c 'sleep 2; for i in \$(seq 1 40); do pidof $pkg >/dev/null || break; sleep 1; done; " +
                // As Home (MAIN + HOME): started as a plain activity, the app that was open before
                // (YouTube after the update of 7 Dec) could end up in front of it.
                "sleep 2; am start -a android.intent.action.MAIN -c android.intent.category.HOME -n $relaunch' >/dev/null 2>&1 < /dev/null &")
        }
        val r = exec("pm install -r -S ${apk.length()}", apk.inputStream())
        return r.code == 0 && r.out.contains("Success")
    }
}
