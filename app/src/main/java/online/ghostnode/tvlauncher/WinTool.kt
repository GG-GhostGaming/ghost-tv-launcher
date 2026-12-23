package online.ghostnode.tvlauncher

/**
 * Runs as the shell user, outside Ghost TV, through Shizuku:
 * `CLASSPATH=<apk> app_process /system/bin online.ghostnode.tvlauncher.WinTool <cmd> ...`.
 * It uses Android's window-organizer API (what desktop mode uses), which apps can't reach,
 * to turn an app's existing full-screen task into a window at given bounds. That way an app
 * opens normally first (splash screens that hand over to a new task included), lays itself
 * out at full-screen size, and then gets scaled down into its pane.
 *
 *   tasks                  list tasks: id mode bounds top-activity
 *   win <id> <l> <t> <r> <b>   make task <id> a freeform window at those bounds
 *   restart <id>           restart task <id>'s app in place, so it lays itself out again for
 *                          the window's current size (Android's size-compat "restart" button)
 *   homeback               move the Home screen's root task to the bottom, under app windows
 *                          (an app opened behind Multiview is otherwise created under Home,
 *                          which hides it, so Android never starts it)
 */
object WinTool {
    private const val FREEFORM = 5

    @JvmStatic
    fun main(args: Array<String>) {
        try {
            when (args.getOrNull(0)) {
                "tasks" -> for (t in tasks()) println(describe(t))
                "win" -> {
                    val id = args[1].toInt()
                    val r = android.graphics.Rect(args[2].toInt(), args[3].toInt(), args[4].toInt(), args[5].toInt())
                    val t = tasks().firstOrNull { field(it, "taskId") == id } ?: run { println("ERR no task $id"); return }
                    val token = field(t, "token")
                    val wctCls = Class.forName("android.window.WindowContainerTransaction")
                    val tokCls = Class.forName("android.window.WindowContainerToken")
                    val wct = wctCls.getConstructor().newInstance()
                    wctCls.getMethod("setWindowingMode", tokCls, Int::class.javaPrimitiveType).invoke(wct, token, FREEFORM)
                    wctCls.getMethod("setBounds", tokCls, android.graphics.Rect::class.java).invoke(wct, token, r)
                    val org = atm().javaClass.getMethod("getWindowOrganizerController").invoke(atm())
                    org.javaClass.methods.first { it.name == "applyTransaction" && it.parameterTypes.size == 1 }.invoke(org, wct)
                    println("OK $id")
                }
                "restart" -> {
                    val id = args[1].toInt()
                    val t = tasks().firstOrNull { field(it, "taskId") == id } ?: run { println("ERR no task $id"); return }
                    val token = field(t, "token")
                    val wo = atm().javaClass.getMethod("getWindowOrganizerController").invoke(atm())
                    val to = wo.javaClass.getMethod("getTaskOrganizerController").invoke(wo)
                    to.javaClass.methods.first { it.name == "restartTaskTopActivityProcessIfVisible" }.invoke(to, token)
                    println("OK $id")
                }
                "homeback" -> {
                    val wo = atm().javaClass.getMethod("getWindowOrganizerController").invoke(atm())
                    val to = wo.javaClass.getMethod("getTaskOrganizerController").invoke(wo)
                    @Suppress("UNCHECKED_CAST")
                    val roots = to.javaClass.methods.first { it.name == "getRootTasks" }.invoke(to, 0, intArrayOf(2 /* ACTIVITY_TYPE_HOME */)) as List<Any>
                    if (roots.isEmpty()) { println("OK none"); return }
                    val wctCls = Class.forName("android.window.WindowContainerTransaction")
                    val tokCls = Class.forName("android.window.WindowContainerToken")
                    val wct = wctCls.getConstructor().newInstance()
                    for (r in roots) wctCls.getMethod("reorder", tokCls, Boolean::class.javaPrimitiveType).invoke(wct, field(r, "token"), false)
                    wo.javaClass.methods.first { it.name == "applyTransaction" && it.parameterTypes.size == 1 }.invoke(wo, wct)
                    println("OK ${roots.map { field(it, "taskId") }}")
                }
                // Low Power Standby (the TV cuts apps off the network while it sleeps):
                // its policy, and a package added to / removed from its exempt list.
                "standby" -> { val p = lps(); println("OK ${describeLps(p)}") }
                "standbyexempt" -> {
                    val pkg = args[1]; val on = args.getOrNull(2) != "off"
                    val p = lps()
                    @Suppress("UNCHECKED_CAST")
                    val list = ArrayList((p.javaClass.getField("exemptPackages").get(p) as? List<String>) ?: emptyList())
                    if (on && pkg !in list) list += pkg
                    if (!on) list.remove(pkg)
                    p.javaClass.getField("exemptPackages").set(p, list)
                    val pm = powerService()
                    pm.javaClass.methods.first { it.name == "setLowPowerStandbyPolicy" }.invoke(pm, p)
                    println("OK ${describeLps(lps())}")
                }
                // The number of the audio service's "list players" call in this Android build (SoundLevels).
                "audiocode" -> println("OK " + Class.forName("android.media.IAudioService\$Stub")
                    .getDeclaredField("TRANSACTION_getActivePlaybackConfigurations").apply { isAccessible = true }.getInt(null))
                else -> println("ERR usage: tasks | win <id> <l> <t> <r> <b> | restart <id> | homeback | standby | standbyexempt <pkg> [off] | audiocode")
            }
        } catch (t: Throwable) {
            println("ERR $t"); (t.cause ?: t).printStackTrace(System.out)
        }
    }

    private fun powerService(): Any {
        val b = Class.forName("android.os.ServiceManager").getMethod("getService", String::class.java).invoke(null, "power")
        return Class.forName("android.os.IPowerManager\$Stub").getMethod("asInterface", android.os.IBinder::class.java).invoke(null, b)!!
    }
    private fun lps(): Any = powerService().let { it.javaClass.getMethod("getLowPowerStandbyPolicy").invoke(it) } ?: error("no standby policy")
    private fun describeLps(p: Any) = listOf("identifier", "exemptPackages", "allowedReasons", "allowedFeatures")
        .joinToString(" ") { f -> "$f=" + runCatching { p.javaClass.getField(f).get(p) }.getOrNull() }

    private fun atm(): Any = Class.forName("android.app.ActivityTaskManager").getMethod("getService").invoke(null)!!

    @Suppress("UNCHECKED_CAST")
    private fun tasks(): List<Any> {
        val a = atm()
        val m = a.javaClass.methods.first { it.name == "getTasks" }
        val args: Array<Any?> = when (m.parameterTypes.size) {
            4 -> arrayOf(100, false, false, -1)
            3 -> arrayOf(100, false, false)
            else -> arrayOf(100)
        }
        return m.invoke(a, *args) as List<Any>
    }

    private fun field(o: Any, name: String): Any? {
        var c: Class<*>? = o.javaClass
        while (c != null) {
            runCatching { return c!!.getDeclaredField(name).apply { isAccessible = true }.get(o) }
            c = c.superclass
        }
        return null
    }

    private fun describe(t: Any): String {
        val cfg = field(t, "configuration") as? android.content.res.Configuration
        val wc = cfg?.let { field(it, "windowConfiguration") }
        val mode = wc?.let { runCatching { it.javaClass.getMethod("getWindowingMode").invoke(it) }.getOrNull() }
        val bounds = wc?.let { runCatching { it.javaClass.getMethod("getBounds").invoke(it) }.getOrNull() }
        val top = (field(t, "topActivity") as? android.content.ComponentName)?.flattenToShortString()
        return "${field(t, "taskId")} mode=$mode bounds=$bounds top=$top"
    }
}
