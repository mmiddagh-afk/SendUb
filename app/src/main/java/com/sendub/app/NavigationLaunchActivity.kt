package com.sendub.app

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.widget.Toast
import androidx.core.app.NotificationManagerCompat
import kotlinx.coroutines.*

class NavigationLaunchActivity : Activity() {
    companion object {
        private const val EXTRA_ID = "message_id"
        fun intent(context: Context, id: String) = Intent(context, NavigationLaunchActivity::class.java)
            .putExtra(EXTRA_ID, id).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        scope.launch {
            val prefs = getSharedPreferences("sendub_prefs", MODE_PRIVATE)
            val id = intent.getStringExtra(EXTRA_ID)
            val expectedIdentity = PairingStore.fingerprint(this@NavigationLaunchActivity)
            val payload = withContext(Dispatchers.IO) {
                if (id == null || prefs.getBoolean("is_sender_mode", true)) null
                else runCatching {
                    val store = ReceiverService.inbox(this@NavigationLaunchActivity)
                    store.manualOpen(id)
                }.getOrNull()
            }
            if (payload != null && !prefs.getBoolean("is_sender_mode", true) && expectedIdentity != null &&
                PairingStore.fingerprint(this@NavigationLaunchActivity) == expectedIdentity &&
                NavigationIntents.launch(this@NavigationLaunchActivity, payload)) {
                NotificationManagerCompat.from(this@NavigationLaunchActivity).cancel(ReceiverService.NOTIFICATION_NAV_ID)
            } else Toast.makeText(this@NavigationLaunchActivity, "No hay destino reciente o app de mapas disponible", Toast.LENGTH_LONG).show()
            finish()
        }
    }
    override fun onDestroy() { scope.cancel(); super.onDestroy() }
}
