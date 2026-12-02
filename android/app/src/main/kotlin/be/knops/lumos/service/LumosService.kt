package be.knops.lumos.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleService
import androidx.lifecycle.lifecycleScope
import be.knops.lumos.LumosApp
import be.knops.lumos.R
import be.knops.lumos.graph
import be.knops.lumos.ui.MainActivity
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch

/** Keeps the glasses session and the HA connection alive while the phone is locked. */
class LumosService : LifecycleService() {
  companion object {
    private const val CHANNEL = "lumos"
    private const val ID = 1
    private const val ACTION_STOP = "be.knops.lumos.STOP"

    fun start(context: Context) {
      ContextCompat.startForegroundService(context, Intent(context, LumosService::class.java))
    }

    fun stop(context: Context) {
      context.startService(Intent(context, LumosService::class.java).setAction(ACTION_STOP))
    }
  }

  override fun onCreate() {
    super.onCreate()
    val nm = getSystemService(NotificationManager::class.java)
    nm.createNotificationChannel(NotificationChannel(CHANNEL, getString(R.string.notif_channel), NotificationManager.IMPORTANCE_LOW))
    startForeground(ID, notification(getString(R.string.notif_idle)), ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE)
    (application as LumosApp).initWearablesIfAllowed()
    graph.glasses.start()
    lifecycleScope.launch {
      graph.glasses.state.combine(graph.ha.status) { gl, ha -> gl to ha }.collect { (gl, ha) ->
        val text =
            when {
              gl.session != "STARTED" -> getString(R.string.notif_idle)
              !graph.settings.armed -> "Connected · paused"
              else -> getString(R.string.notif_armed)
            } + " · HA: ${ha.javaClass.simpleName}"
        nm.notify(ID, notification(text))
      }
    }
  }

  override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
    super.onStartCommand(intent, flags, startId)
    if (intent?.action == ACTION_STOP) {
      graph.glasses.stop()
      stopForeground(STOP_FOREGROUND_REMOVE)
      stopSelf()
      return START_NOT_STICKY
    }
    return START_STICKY
  }

  private fun notification(text: String): Notification {
    val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
    val stop =
        PendingIntent.getService(this, 1, Intent(this, LumosService::class.java).setAction(ACTION_STOP), PendingIntent.FLAG_IMMUTABLE)
    return NotificationCompat.Builder(this, CHANNEL)
        .setSmallIcon(R.drawable.ic_stat_lumos)
        .setContentTitle("Lumos")
        .setContentText(text)
        .setOngoing(true)
        .setContentIntent(open)
        .addAction(0, "Stop", stop)
        .build()
  }
}
