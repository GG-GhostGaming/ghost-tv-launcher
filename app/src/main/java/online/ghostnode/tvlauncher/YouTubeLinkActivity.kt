package online.ghostnode.tvlauncher

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.util.Log
import android.widget.Toast

/**
 * A YouTube link (watch, youtu.be, shorts, live; or text shared with one in it) opened on the
 * TV: plays in Ghost TV's own player through the YouTube plugin. No screen of its own.
 */
class YouTubeLinkActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val link = when (intent.action) {
            Intent.ACTION_SEND -> intent.getStringExtra(Intent.EXTRA_TEXT)
                ?.let { t -> Regex("https?://\\S+").findAll(t).map { it.value }.firstOrNull { YouTubePlugin.videoId(it) != null } ?: t }
            else -> intent.dataString
        }
        val id = YouTubePlugin.videoId(link)
        Log.i("GhostYouTube", "link from ${referrer?.host ?: "?"}: ${if (id != null) "video $id" else "no video in it"}")
        if (id == null) Toast.makeText(this, "That isn't a YouTube video link", Toast.LENGTH_LONG).show()
        else PlayerActivity.startYouTube(this, id, YouTubePlugin.startMs(link))
        finish()
    }
}
