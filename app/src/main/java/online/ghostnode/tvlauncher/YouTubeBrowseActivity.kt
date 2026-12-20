package online.ghostnode.tvlauncher

import android.content.Context
import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.ui.graphics.Color
import online.ghostnode.tvlauncher.ui.GhostTheme
import online.ghostnode.tvlauncher.ui.UiState
import online.ghostnode.tvlauncher.ui.YouTubeBrowseScreen

/** Browse YouTube (Home, Subscriptions, Trending, History, Search) through the plugin; videos play in Ghost TV's player. */
class YouTubeBrowseActivity : ComponentActivity() {
    companion object {
        fun start(ctx: Context, tab: String? = null) {
            ctx.startActivity(Intent(ctx, YouTubeBrowseActivity::class.java).putExtra("tab", tab)
                .apply { if (ctx !is android.app.Activity) addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) })
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val prefs = Prefs(this)
        val tab = intent.getStringExtra("tab")
        setContent {
            GhostTheme(Color(prefs.accent), prefs.uiScale / 100f, UiState.opts(prefs)) {
                YouTubeBrowseScreen(tab) { finish() }
            }
        }
    }
}
