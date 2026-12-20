package online.ghostnode.tvlauncher

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.ui.graphics.Color
import online.ghostnode.tvlauncher.ui.GhostTheme
import online.ghostnode.tvlauncher.ui.MusicBrowseScreen
import online.ghostnode.tvlauncher.ui.MusicPlayerScreen
import online.ghostnode.tvlauncher.ui.UiState

/** YouTube Music: Home, Explore, Library, Search, and album / playlist / artist pages ([page]: open one). */
class MusicBrowseActivity : ComponentActivity() {
    companion object {
        fun start(ctx: Context, tab: String? = null, page: String? = null) {
            ctx.startActivity(Intent(ctx, MusicBrowseActivity::class.java).putExtra("tab", tab).putExtra("page", page)
                .apply { if (ctx !is android.app.Activity) addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) })
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val prefs = Prefs(this)
        val tab = intent.getStringExtra("tab"); val page = intent.getStringExtra("page")
        setContent {
            GhostTheme(Color(prefs.accent), prefs.uiScale / 100f, UiState.opts(prefs)) {
                MusicBrowseScreen(tab, page) { finish() }
            }
        }
    }
}

/** YouTube Music's full-screen player (the song keeps playing after Back, while you browse). */
class MusicPlayerActivity : ComponentActivity() {
    companion object {
        fun start(ctx: Context) {
            ctx.startActivity(Intent(ctx, MusicPlayerActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT)
                .apply { if (ctx !is android.app.Activity) addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) })
        }
    }

    @androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        MusicSession.init(this)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        val prefs = Prefs(this)
        setContent {
            GhostTheme(Color(prefs.accent), prefs.uiScale / 100f, UiState.opts(prefs)) {
                // Closed (the quick panel's close button, a video starting): this screen goes too.
                val closing = MusicSession.closing
                val first = androidx.compose.runtime.remember { closing }
                androidx.compose.runtime.LaunchedEffect(closing) { if (closing != first) finish() }
                MusicPlayerScreen { finish() }
            }
        }
    }
}
