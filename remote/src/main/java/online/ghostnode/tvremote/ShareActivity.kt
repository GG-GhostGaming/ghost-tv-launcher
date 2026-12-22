package online.ghostnode.tvremote

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.widget.Toast
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/** "Share" → Ghost TV clipboard: text from any app (or the copy pop-up) onto the TV's clipboard. */
class ShareActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val text = intent?.takeIf { it.action == Intent.ACTION_SEND }?.getStringExtra(Intent.EXTRA_TEXT)
        if (text.isNullOrEmpty()) { finish(); return }
        TvLink.hold(this, "share")
        CoroutineScope(Dispatchers.Main).launch {
            val s = withTimeoutOrNull(9000) { TvLink.status.first { it is Status.Connected || it is Status.NeedCode } }
            if (s is Status.Connected) {
                TvLink.clip(text); delay(300)
                Toast.makeText(this@ShareActivity, "Copied to ${s.tv}", Toast.LENGTH_SHORT).show()
            } else Toast.makeText(this@ShareActivity,
                if (s is Status.NeedCode) "Open Ghost Remote to pair with the TV first" else "Ghost TV not found on this network", Toast.LENGTH_LONG).show()
            TvLink.release("share")
            finish()
        }
    }
}
