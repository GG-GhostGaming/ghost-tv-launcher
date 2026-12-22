package online.ghostnode.tvlauncher.core

import online.ghostnode.tvlauncher.ShizukuShell
import kotlin.concurrent.thread

/** Shell commands as the shell user, over Shizuku+. Never on the main thread for [run]. */
object Shell {
    /** Shizuku is up and Ghost TV may use it. */
    val available: Boolean get() = ShizukuShell.isRunning() && ShizukuShell.hasPermission()

    /** Runs [cmd] (sh -c) and waits: exit code and output, or null when the shell isn't available. */
    fun run(cmd: String): ShizukuShell.Result? = if (!available) null
        else runCatching { ShizukuShell.exec(cmd) }.onFailure { android.util.Log.w("GhostShell", cmd, it) }.getOrNull()

    /** True when [cmd] ran and exited 0. */
    fun ok(cmd: String): Boolean = run(cmd)?.code == 0

    /** Runs Ghost TV's shell-side tool (WinTool) with [args]; its output, or null without the shell. */
    fun tool(args: String): String? = run("CLASSPATH=${Ghost.app.applicationInfo.sourceDir} app_process /system/bin online.ghostnode.tvlauncher.WinTool $args 2>&1")?.out?.trim()

    /** Runs [cmd] on a background thread; [done] gets the result there. */
    fun async(cmd: String, done: ((ShizukuShell.Result?) -> Unit)? = null) { thread(isDaemon = true) { val r = run(cmd); done?.invoke(r) } }
}
