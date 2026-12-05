package app.sidereply

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import app.sidereply.root.RootManager
import app.sidereply.service.FloatingAssistantService
import kotlin.concurrent.thread

/**
 * Starts the hidden assistant after boot. The settings screen is opened from the
 * notification, so there is no launcher icon to tap.
 */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        if (intent?.action != Intent.ACTION_BOOT_COMPLETED) return
        val pending = goAsync()
        val appContext = context.applicationContext
        thread(name = "sidereply-boot") {
            try {
                if (!RootManager.isReady(appContext)) {
                    runCatching { RootManager.grantPermissionsViaRoot(appContext) }
                        .onFailure { error -> Log.w(TAG, "Boot permission grant failed", error) }
                }
                if (RootManager.canDrawOverlays(appContext)) {
                    appContext.startForegroundService(
                        Intent(appContext, FloatingAssistantService::class.java),
                    )
                }
            } finally {
                pending.finish()
            }
        }
    }

    private companion object {
        const val TAG = "SideReplyBoot"
    }
}
