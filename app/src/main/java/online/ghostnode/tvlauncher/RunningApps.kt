package online.ghostnode.tvlauncher

import android.app.ActivityManager
import android.content.Context
import android.content.Intent
import android.util.Log

/**
 * What's open and what's running, for the app switcher. Android TV has no recents
 * screen; the shell (Shizuku) can read the system's recent tasks and processes.
 */
object RunningApps {
    private const val TAG = "GhostRecents"

    data class App(
        val pkg: String,
        val tasks: List<Int>,          // its windows in Recents, newest first (may be empty)
        val running: Boolean,          // has a live process
        val memKb: Long,               // resident memory of its processes
        val inactiveSec: Long?,        // since it was last on screen
        val openedBy: String? = null,  // the other app that opened it (null: Ghost TV, or not known)
    )

    /** Never listed: Ghost TV itself, the system and Google's background bits. */
    private val SKIP = setOf(
        "android", "com.android.systemui", "com.google.android.apps.mediashell", "com.google.android.katniss",
        "com.google.android.apps.tv.launcherx", "com.google.android.tvlauncher", "com.android.tv.settings",
        "com.google.android.tungsten.setupwraith", "com.google.android.inputmethod.latin",
        "com.google.android.tvrecommendations", "com.google.android.gms",
    )

    /**
     * Ghost TV runs on these (Shizuku): listed when their screen is open (in Recents), but
     * closing one only removes its screen, it isn't stopped, or Ghost TV would lose its
     * shell access. Not listed when only running in the background.
     */
    val KEEP_RUNNING = setOf("moe.shizuku.privileged.api", "af.shizuku.plus.api")

    /** Recent apps first (newest first), then other launchable apps that are running in the background. */
    fun list(ctx: Context, launchable: Set<String>): List<App> {
        if (!ShizukuShell.hasPermission()) return emptyList()
        val own = ctx.packageName
        // Processes: name -> RSS (KB). "pkg" or "pkg:sub".
        val mem = HashMap<String, Long>()
        ShizukuShell.exec("ps -A -o RSS,NAME").out.lineSequence().drop(1).forEach { l ->
            val parts = l.trim().split(Regex("\\s+"), 2)
            if (parts.size == 2) parts[0].toLongOrNull()?.let { kb -> val p = parts[1].substringBefore(':'); mem[p] = (mem[p] ?: 0) + kb }
        }
        // Recent tasks, newest first.
        data class T(val id: Int, val pkg: String, val inactive: Long?)
        val tasks = ArrayList<T>()
        var id = -1; var pkg: String? = null; var type = 1; var inactive: Long? = null
        fun flush() { val p = pkg; if (id >= 0 && p != null && type == 1) tasks += T(id, p, inactive); id = -1; pkg = null; type = 1; inactive = null }
        ShizukuShell.exec("dumpsys activity recents").out.lineSequence().forEach { raw ->
            val l = raw.trim()
            when {
                l.startsWith("* Recent #") -> { flush(); id = Regex("#(\\d+) type=").find(l)?.groupValues?.get(1)?.toIntOrNull() ?: -1
                    type = if ("type=standard" in l || "type=undefined" in l) 1 else 0 }
                l.startsWith("mActivityComponent=") -> pkg = l.removePrefix("mActivityComponent=").substringBefore('/')
                l.startsWith("intent={") && pkg == null -> pkg = Regex("cmp=([^/ }]+)/").find(l)?.groupValues?.get(1)
                l.startsWith("lastActiveTime=") -> inactive = Regex("inactive for (\\d+)s").find(l)?.groupValues?.get(1)?.toLongOrNull()
            }
        }
        flush()
        // Who opened each window (Android keeps it for as long as the window is open). The first
        // screen of a task is listed last, and it's the one that says how the app was opened.
        val openers = HashMap<Int, String>(); var inTask = -1
        ShizukuShell.exec("dumpsys activity activities | grep -E '^  \\* Task|launchedFromPackage='").out.lineSequence().forEach { l ->
            Regex("^  \\* Task\\{\\S+ #(\\d+)").find(l)?.let { inTask = it.groupValues[1].toInt() }
            Regex("launchedFromPackage=(\\S+)").find(l)?.let { if (inTask >= 0) openers[inTask] = it.groupValues[1] }
        }
        fun opener(t: Int, p: String) = openers[t]?.takeIf { it != own && it != p && it != "null" }
        val out = LinkedHashMap<String, App>()
        tasks.filter { it.pkg != own && it.pkg !in SKIP }.forEach { t ->
            val prev = out[t.pkg]
            out[t.pkg] = prev?.copy(tasks = prev.tasks + t.id)
                ?: App(t.pkg, listOf(t.id), mem.containsKey(t.pkg), mem[t.pkg] ?: 0, t.inactive, opener(t.id, t.pkg))
        }
        // Apps you can open that run in the background without a window in Recents.
        launchable.filter { it != own && it !in SKIP && it !in KEEP_RUNNING && it !in out && mem.containsKey(it) }.sorted().forEach {
            out[it] = App(it, emptyList(), true, mem[it] ?: 0, null)
        }
        return out.values.toList()
    }

    /** Ghost TV's own windows that nothing is left of (closed players, an update, a restart) leave Recents. */
    fun dropDead(ctx: Context) {
        runCatching {
            for (t in ctx.getSystemService(ActivityManager::class.java).appTasks) {
                val i = t.taskInfo
                if (i.numActivities == 0 && i.baseIntent.component?.className?.endsWith(".MainActivity") != true) t.finishAndRemoveTask()
            }
        }.onFailure { Log.w(TAG, "own old windows", it) }
    }

    /** Back to [app] where it was left. */
    fun switchTo(ctx: Context, app: App, launch: Intent?) {
        val am = ctx.getSystemService(ActivityManager::class.java)
        val task = app.tasks.firstOrNull()
        if (task != null) try { am.moveTaskToFront(task, 0); return } catch (t: Throwable) { Log.w(TAG, "moveTaskToFront $task: ${t.message}") }
        launch?.let { online.ghostnode.tvlauncher.core.Open.start(Intent(it).addFlags(Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED), ctx) }
    }

    /** Close [app]: its windows leave Recents and it stops (like "Force stop"). */
    fun close(app: App) {
        val stop = if (app.pkg in KEEP_RUNNING) emptyList() else listOf("am force-stop ${app.pkg}")
        val cmd = (app.tasks.map { "am stack remove $it" } + stop).joinToString("; ")
        if (cmd.isEmpty()) return
        ShizukuShell.exec(cmd)
    }
}
