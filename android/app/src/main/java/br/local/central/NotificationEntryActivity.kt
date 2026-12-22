package br.local.central

import android.app.Activity
import android.content.Intent
import android.os.Bundle

/** Entry point reserved for this app's immutable notification PendingIntent. */
class NotificationEntryActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val central = (application as CentralApp).central
        intent.getStringExtra("item")?.let { central.showNotificationItem(it, intent.getStringExtra("binding")) }
        intent.getStringExtra("work")?.let { central.showWork(it) }
        // This activity is on top right now, so SINGLE_TOP alone would stack a second MainActivity.
        startActivity(Intent(this, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP))
        finish()
    }
}
