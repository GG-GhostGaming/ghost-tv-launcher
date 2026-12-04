package online.ghostnode.tvlauncher

import android.content.Intent
import android.content.pm.PackageInstaller
import android.graphics.drawable.Drawable
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView

class MainActivity : AppCompatActivity() {

    data class AppEntry(val label: String, val pkg: String, val icon: Drawable?, val launch: Intent)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        val rv = findViewById<RecyclerView>(R.id.grid)
        rv.layoutManager = GridLayoutManager(this, 5)
        rv.adapter = AppsAdapter(loadApps()) { entry ->
            try { startActivity(entry.launch) } catch (_: Exception) {}
        }

        rikka.shizuku.Shizuku.addBinderReceivedListenerSticky(shizukuReady)
        handleIntent(intent)
    }

    // Ask for Shizuku access once its binder arrives (the server may start after us).
    private val shizukuReady = rikka.shizuku.Shizuku.OnBinderReceivedListener {
        runOnUiThread { ShizukuShell.requestPermissionIfNeeded() }
    }

    override fun onDestroy() {
        rikka.shizuku.Shizuku.removeBinderReceivedListener(shizukuReady)
        super.onDestroy()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleIntent(intent)
    }

    private fun handleIntent(intent: Intent?) {
        // Callback from the PackageInstaller fallback: show the system confirm screen.
        if (intent?.getIntExtra(PackageInstaller.EXTRA_STATUS, -999) == PackageInstaller.STATUS_PENDING_USER_ACTION) {
            @Suppress("DEPRECATION")
            (intent.getParcelableExtra<Intent>(Intent.EXTRA_INTENT))?.let {
                try { startActivity(it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) } catch (_: Exception) {}
            }
        }
        // `am start -n online.ghostnode.tvlauncher/.MainActivity --ez force_update true`
        if (intent?.getBooleanExtra("force_update", false) == true) Updater.maybeCheck(this, force = true)
    }

    override fun onResume() {
        super.onResume()
        (findViewById<RecyclerView>(R.id.grid).adapter as? AppsAdapter)?.update(loadApps())
        Updater.maybeCheck(this)
    }

    private fun loadApps(): List<AppEntry> {
        val pm = packageManager
        val seen = HashSet<String>()
        val out = ArrayList<AppEntry>()
        for (category in listOf(Intent.CATEGORY_LEANBACK_LAUNCHER, Intent.CATEGORY_LAUNCHER)) {
            val intent = Intent(Intent.ACTION_MAIN).addCategory(category)
            for (ri in pm.queryIntentActivities(intent, 0)) {
                val pkg = ri.activityInfo.packageName
                if (pkg == packageName || !seen.add(pkg)) continue
                val launch = pm.getLeanbackLaunchIntentForPackage(pkg)
                    ?: pm.getLaunchIntentForPackage(pkg) ?: continue
                out.add(AppEntry(ri.loadLabel(pm).toString(), pkg, ri.loadIcon(pm), launch))
            }
        }
        return out.sortedBy { it.label.lowercase() }
    }

    class AppsAdapter(private var items: List<AppEntry>, val onClick: (AppEntry) -> Unit) :
        RecyclerView.Adapter<AppsAdapter.VH>() {

        fun update(newItems: List<AppEntry>) { items = newItems; notifyDataSetChanged() }

        class VH(v: View) : RecyclerView.ViewHolder(v) {
            val icon: ImageView = v.findViewById(R.id.icon)
            val label: TextView = v.findViewById(R.id.label)
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
            val v = LayoutInflater.from(parent.context).inflate(R.layout.item_app, parent, false)
            return VH(v)
        }

        override fun onBindViewHolder(holder: VH, position: Int) {
            val e = items[position]
            holder.icon.setImageDrawable(e.icon)
            holder.label.text = e.label
            holder.itemView.setOnClickListener { onClick(e) }
            holder.itemView.isFocusable = true
        }

        override fun getItemCount() = items.size
    }
}
