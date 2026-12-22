package online.ghostnode.tvlauncher.core

import online.ghostnode.tvlauncher.currentMedia

/** What plays on the TV (any app with a media session), and control over it. */
object Media {
    data class NowPlaying(val title: String, val subtitle: String?, val playing: Boolean,
                          val positionMs: Long, val durationMs: Long, val app: String)

    /** What plays now, or null when nothing does. */
    fun now(): NowPlaying? = runCatching { currentMedia(Ghost.app) }.getOrNull()?.let {
        NowPlaying(it.title, it.sub, it.playing, it.pos, it.dur, it.c.packageName)
    }

    private fun controls() = runCatching { currentMedia(Ghost.app) }.getOrNull()

    fun play() { controls()?.c?.transportControls?.play() }
    fun pause() { controls()?.c?.transportControls?.pause() }
    fun toggle() { val p = controls() ?: return; if (p.playing) p.c.transportControls.pause() else p.c.transportControls.play() }
    fun next() { controls()?.c?.transportControls?.skipToNext() }
    fun previous() { controls()?.c?.transportControls?.skipToPrevious() }
    fun seekTo(ms: Long) { controls()?.c?.transportControls?.seekTo(ms.coerceAtLeast(0)) }
    fun seekBy(ms: Long) { val p = controls() ?: return; p.c.transportControls.seekTo((p.pos + ms).coerceAtLeast(0)) }
    fun stop() { controls()?.c?.transportControls?.stop() }
}
