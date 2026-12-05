package online.ghostnode.tvlauncher

import android.content.Context
import android.util.Log
import kotlin.concurrent.thread

/**
 * Persistent diagnostics log that survives reboots and crashes, so a freeze or a
 * watchdog restart can be traced afterwards.
 *
 * Runs as the shell user through Shizuku (only shell can read every app's and
 * the system's log). Everything goes to /sdcard/GhostTV/logs:
 *  - logcat.txt (+ .1 … .46): main, system, crash and events buffers, rotated by
 *    logcat itself at 10 MB a file, 47 files: about 470 MB at most.
 *  - boots.txt: one entry per boot with the boot reason (watchdog, reboot, …).
 *  - A heartbeat line in the log every minute (load, free memory, temperatures),
 *    followed by `sync` so the last minutes reach storage before a hard reset.
 *
 * Cheap: logcat streaming plus one tiny shell loop that wakes once a minute.
 */
object GhostLog {
    private const val TAG = "GhostLog"
    const val DIR = "/sdcard/GhostTV/logs"
    private const val FILE_KB = 10240
    private const val FILES = 46   // rotated files kept besides the current one

    private val script = """
        D=$DIR
        mkdir -p ${'$'}D
        BOOT=${'$'}(cat /proc/sys/kernel/random/boot_id)
        # Boot history, once per boot.
        if [ "${'$'}(cat ${'$'}D/.boot_id 2>/dev/null)" != "${'$'}BOOT" ]; then
          echo "${'$'}BOOT" > ${'$'}D/.boot_id
          {
            echo "=== Boot seen ${'$'}(date '+%Y-%m-%d %H:%M:%S')  (up ${'$'}(cut -d' ' -f1 /proc/uptime)s)"
            echo "reason: ${'$'}(getprop ro.boot.bootreason)  ${'$'}(getprop sys.boot.reason)"
            echo "history: ${'$'}(getprop persist.sys.boot.reason.history | tr '\n' ' ')"
            echo "last heartbeat before this boot: ${'$'}(cat ${'$'}D/.last_beat 2>/dev/null)"
            dumpsys dropbox 2>/dev/null | grep -E 'SYSTEM_|_crash|_anr|watchdog|TOMBSTONE' | tail -8
            echo
          } >> ${'$'}D/boots.txt
          log -t GhostLog "=== BOOT reason=${'$'}(getprop ro.boot.bootreason) boot_id=${'$'}BOOT"
        fi
        # Keep boots.txt small.
        [ ${'$'}(wc -c < ${'$'}D/boots.txt) -gt 1000000 ] && tail -c 500000 ${'$'}D/boots.txt > ${'$'}D/b.tmp && mv ${'$'}D/b.tmp ${'$'}D/boots.txt

        # Continuous log with rotation (skip if already running).
        if ! pgrep -f "logcat.*GhostTV/logs/logcat.txt" >/dev/null; then
          setsid nohup logcat -v threadtime -b main,system,crash,events -f ${'$'}D/logcat.txt -r $FILE_KB -n $FILES </dev/null >/dev/null 2>&1 &
        fi

        # Heartbeat: once a minute.
        cat > ${'$'}D/.beat.sh <<'BEAT'
        D=$DIR
        while true; do
          T=${'$'}(dumpsys thermalservice 2>/dev/null | grep -m6 'Temperature{' | sed -E 's/.*mValue=([0-9.]+).*mName=([^,]+).*/\2=\1/' | tr '\n' ' ')
          L="up=${'$'}(cut -d' ' -f1 /proc/uptime) load=${'$'}(cut -d' ' -f1-3 /proc/loadavg) memfree_kb=${'$'}(grep MemAvailable /proc/meminfo | tr -s ' ' | cut -d' ' -f2) temps: ${'$'}T"
          log -t GhostHeartbeat "${'$'}L"
          echo "${'$'}(date '+%Y-%m-%d %H:%M:%S') ${'$'}L" > ${'$'}D/.last_beat
          sync
          sleep 60
        done
        BEAT
        if ! pgrep -f "GhostTV/logs/.beat.sh" >/dev/null; then
          setsid nohup sh ${'$'}D/.beat.sh </dev/null >/dev/null 2>&1 &
        fi
        echo started
    """.trimIndent()

    /** Starts the logger if it isn't running. Safe to call often. */
    fun ensureRunning(ctx: Context) {
        if (!Prefs(ctx).diagLogging) return
        thread(isDaemon = true) {
            try {
                if (!ShizukuShell.hasPermission()) return@thread
                ShizukuShell.exec("sh", script.byteInputStream())
            } catch (t: Throwable) { Log.w(TAG, "start failed", t) }
        }
    }

    fun stop() = thread(isDaemon = true) {
        try { if (ShizukuShell.hasPermission()) ShizukuShell.exec("pkill -f 'GhostTV/logs/.beat.sh'; pkill -f 'logcat.*GhostTV/logs/logcat.txt'") }
        catch (t: Throwable) { Log.w(TAG, "stop failed", t) }
    }

    /** "Something just went wrong": a line that's easy to find in the log. */
    fun mark(note: String = "user marked a problem") {
        Log.w("GhostMark", "##### $note #####")
        thread(isDaemon = true) {
            try {
                if (ShizukuShell.hasPermission())
                    ShizukuShell.exec("echo \"$(date '+%Y-%m-%d %H:%M:%S') MARK: ${note.replace("\"", "'")}\" >> $DIR/marks.txt; sync")
            } catch (_: Throwable) {}
        }
    }

    data class Status(val running: Boolean, val sizeMb: Int, val boots: String, val marks: String)

    /** Blocking. */
    fun status(): Status? {
        if (!ShizukuShell.hasPermission()) return null
        val r = ShizukuShell.exec(
            "pgrep -f 'logcat.*GhostTV/logs/logcat.txt' >/dev/null && echo RUN=1 || echo RUN=0; " +
                "echo SIZE=$(du -sk $DIR 2>/dev/null | cut -f1); echo ---; tail -n 40 $DIR/boots.txt 2>/dev/null; echo ---; tail -n 10 $DIR/marks.txt 2>/dev/null"
        ).out
        val parts = r.split("---")
        val head = parts.getOrElse(0) { "" }
        return Status(
            running = head.contains("RUN=1"),
            sizeMb = (Regex("SIZE=(\\d+)").find(head)?.groupValues?.get(1)?.toIntOrNull() ?: 0) / 1024,
            boots = parts.getOrElse(1) { "" }.trim(),
            marks = parts.getOrElse(2) { "" }.trim(),
        )
    }

    fun clear() = thread(isDaemon = true) {
        try { if (ShizukuShell.hasPermission()) ShizukuShell.exec("rm -f $DIR/logcat.txt.* $DIR/marks.txt; : > $DIR/logcat.txt") } catch (_: Throwable) {}
    }
}
