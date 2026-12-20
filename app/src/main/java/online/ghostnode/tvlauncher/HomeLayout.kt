package online.ghostnode.tvlauncher

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.ui.graphics.vector.ImageVector

/** The customisable parts of the Home screen: which rows, which top-bar icons, in what order. */
object HomeLayout {
    class Entry(val id: String, val label: String, val icon: ImageVector)

    val rows = listOf(
        Entry("resume", "Continue watching", Icons.Rounded.PlayCircle),
        Entry("latest", "Recently added", Icons.Rounded.NewReleases),
        Entry("nextup", "Next up", Icons.Rounded.SkipNext),
        Entry("apps", "Your apps", Icons.Rounded.Apps),
        Entry("favorites", "Favorites", Icons.Rounded.Favorite),
        Entry("libraries", "My media", Icons.Rounded.VideoLibrary),
        Entry("movies", "Latest movies", Icons.Rounded.Movie),
        Entry("episodes", "Latest episodes", Icons.Rounded.Tv),
        Entry("watchnext", "Continue in your apps", Icons.Rounded.History),
        Entry("appchannels", "Your apps' channels (a row each)", Icons.Rounded.LiveTv),
        Entry("youtube", "YouTube (needs the YouTube plugin)", Icons.Rounded.SmartDisplay),
        Entry("ytmusic", "YouTube Music", Icons.Rounded.LibraryMusic),
    )
    val defaultRows = listOf("resume", "latest", "apps", "watchnext", "appchannels", "youtube", "ytmusic", "favorites", "libraries")

    val icons = listOf(
        Entry("inputs", "Inputs", Icons.Rounded.Input),
        Entry("playstore", "Play Store", Icons.Rounded.Shop),
        Entry("screensaver", "Screensaver", Icons.Rounded.Wallpaper),
        Entry("ghost", "Ghost TV settings", Icons.Rounded.Tune),
        Entry("quickpanel", "Quick settings", Icons.Rounded.Settings),
    )
    val defaultIcons = listOf("inputs", "playstore", "screensaver", "ghost", "quickpanel")

    fun row(id: String) = rows.firstOrNull { it.id == id }
    fun icon(id: String) = icons.firstOrNull { it.id == id }
}
