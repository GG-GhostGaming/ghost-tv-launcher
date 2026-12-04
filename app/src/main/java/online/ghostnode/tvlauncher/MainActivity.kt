package online.ghostnode.tvlauncher

import android.content.Intent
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

        Updater.checkInBackground(this)
    }

    override fun onResume() {
        super.onResume()
        (findViewById<RecyclerView>(R.id.grid).adapter as? AppsAdapter)?.update(loadApps())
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
