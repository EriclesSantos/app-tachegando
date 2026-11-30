package org.example.project.core.utils

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.example.project.MainActivity
import org.example.project.R

private const val RouteNotificationChannel = "vendor-location"
private const val RouteNotificationId = 103
private const val RouteSessionExtra = "route-session-id"
private const val StopSharingAction = "org.example.project.STOP_ROUTE_SHARING"

private val androidRouteSession = LiveRouteSession()

class VendorRouteLocationService : Service() {
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var activeId: String? = null
    private var destroyed = false

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val sessionId = intent?.getStringExtra(RouteSessionExtra)
        if (intent?.action == StopSharingAction) {
            if (sessionId != null && sessionId == activeId) {
                androidRouteSession.stop()
                stopSelf()
            }
            return START_NOT_STICKY
        }
        if (sessionId == null) {
            stopSelfResult(startId)
            return START_NOT_STICKY
        }
        if (activeId == sessionId) return START_NOT_STICKY

        try {
            val notice = notification(sessionId)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                startForeground(RouteNotificationId, notice, ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION)
            } else {
                startForeground(RouteNotificationId, notice)
            }
        } catch (_: RuntimeException) {
            androidRouteSession.fail(sessionId, "Não foi possível manter o GPS ativo. Confira a permissão de localização.")
            stopSelfResult(startId)
            return START_NOT_STICKY
        }

        val tracker = AndroidLocationTracker(applicationContext) { false }
        val sharing = androidRouteSession.start(serviceScope, sessionId, tracker, background = true)
        if (sharing == null) {
            if (activeId == null) stopSelfResult(startId)
        } else {
            activeId = sessionId
            sharing.invokeOnCompletion {
                if (!destroyed && activeId == sessionId) stopSelf()
            }
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        destroyed = true
        serviceScope.cancel()
        super.onDestroy()
    }

    @Suppress("DEPRECATION")
    private fun notification(sessionId: String): Notification {
        val builder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            getSystemService(NotificationManager::class.java).createNotificationChannel(
                NotificationChannel(RouteNotificationChannel, "GPS do vendedor", NotificationManager.IMPORTANCE_LOW)
            )
            Notification.Builder(this, RouteNotificationChannel)
        } else {
            Notification.Builder(this)
        }
        val stop = Intent(this, VendorRouteLocationService::class.java)
            .setAction(StopSharingAction)
            .putExtra(RouteSessionExtra, sessionId)
        val openApp = Intent(this, MainActivity::class.java)
        val pendingFlags = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        return builder
            .setSmallIcon(R.drawable.ic_route_location)
            .setContentTitle("Tá Chegando · GPS ativo")
            .setContentText("Sua jornada compartilha a localização com os clientes.")
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(PendingIntent.getActivity(this, 0, openApp, pendingFlags))
            .addAction(Notification.Action.Builder(null, "Parar GPS", PendingIntent.getService(this, 1, stop, pendingFlags)).build())
            .build()
    }
}

@Composable
internal actual fun rememberLiveRouteSharing(): LiveRouteSharing {
    val context = LocalContext.current.applicationContext
    return remember(context) {
        object : LiveRouteSharing {
            override val worksInBackground = true
            override val status = androidRouteSession.status

            override fun start(tracker: LocationTracker) {
                val id = androidRouteSession.reserve() ?: return
                val intent = Intent(context, VendorRouteLocationService::class.java).putExtra(RouteSessionExtra, id)
                try {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) context.startForegroundService(intent)
                    else context.startService(intent)
                } catch (_: RuntimeException) {
                    androidRouteSession.fail(id, "Abra o app e tente iniciar o GPS novamente.")
                }
            }

            override fun stop() {
                androidRouteSession.stop()
                context.stopService(Intent(context, VendorRouteLocationService::class.java))
            }
        }
    }
}
