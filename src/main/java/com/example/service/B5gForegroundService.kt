package com.example.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.wifi.WifiManager
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.example.MainActivity
import com.example.R
import com.example.data.AppRepository
import com.example.model.MessageStatus
import com.example.network.HotspotBridgeServer
import com.example.sms.SmsScannerEngine
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch

class B5gForegroundService : Service() {
  private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
  private var statusJob: Job? = null
  private var wakeLock: PowerManager.WakeLock? = null
  private var wifiLock: WifiManager.WifiLock? = null

  override fun onBind(intent: Intent?): IBinder? = null

  override fun onCreate() {
    super.onCreate()
    AppRepository.init(applicationContext)
    createNotificationChannel()
    acquireLocks()
  }

  override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
    if (intent?.action == ACTION_STOP) {
      com.example.network.DisconnectAlarmManager.stopAlarm(applicationContext)
      stopSelf()
      return START_NOT_STICKY
    }
    if (intent?.action == ACTION_STOP_ALARM) {
      com.example.network.DisconnectAlarmManager.stopAlarm(applicationContext)
      return START_STICKY
    }

    val notification = buildNotification(
      sentCount = AppRepository.messages.value.count { it.status == MessageStatus.SENT },
      deviceCount = AppRepository.connectedDevices.value.count { it.isConnected }
    )
    val fgsType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
      ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
    } else {
      0
    }
    ServiceCompat.startForeground(this, NOTIFICATION_ID, notification, fgsType)

    HotspotBridgeServer.bindContext(applicationContext)
    HotspotBridgeServer.start()
    SmsScannerEngine.start(applicationContext)
    observeStatusUpdates()

    return START_STICKY
  }

  private fun observeStatusUpdates() {
    if (statusJob?.isActive == true) return
    statusJob = serviceScope.launch {
      combine(AppRepository.messages, AppRepository.connectedDevices) { msgs, devices ->
        msgs.count { it.status == MessageStatus.SENT } to devices.count { it.isConnected }
      }
        .distinctUntilChanged()
        .collect { (sent, devices) ->
          val nm = getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
          nm?.notify(NOTIFICATION_ID, buildNotification(sent, devices))
        }
    }
  }

  private fun acquireLocks() {
    try {
      val pm = getSystemService(Context.POWER_SERVICE) as? PowerManager
      if (pm != null && wakeLock == null) {
        wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, WAKE_LOCK_TAG).apply {
          setReferenceCounted(false)
          acquire()
        }
      }
    } catch (_: Exception) {}

    try {
      val wm = applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
      if (wm != null && wifiLock == null) {
        val lockMode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
          WifiManager.WIFI_MODE_FULL_LOW_LATENCY
        } else {
          @Suppress("DEPRECATION")
          WifiManager.WIFI_MODE_FULL_HIGH_PERF
        }
        wifiLock = wm.createWifiLock(lockMode, WIFI_LOCK_TAG).apply {
          setReferenceCounted(false)
          acquire()
        }
      }
    } catch (_: Exception) {}
  }

  private fun releaseLocks() {
    try {
      if (wakeLock?.isHeld == true) wakeLock?.release()
    } catch (_: Exception) {}
    wakeLock = null

    try {
      if (wifiLock?.isHeld == true) wifiLock?.release()
    } catch (_: Exception) {}
    wifiLock = null
  }

  private fun createNotificationChannel() {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
      val nm = getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
      val channel = NotificationChannel(
        CHANNEL_ID,
        "B5G-Connect Background Scanner",
        NotificationManager.IMPORTANCE_LOW
      ).apply {
        description = "Keeps M-PESA scanning, forwarding, and hotspot connection active while screen is locked"
        setShowBadge(false)
      }
      nm.createNotificationChannel(channel)
    }
  }

  private fun buildNotification(sentCount: Int, deviceCount: Int): Notification {
    val openIntent = Intent(this, MainActivity::class.java).apply {
      flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
    }
    val pendingIntent = PendingIntent.getActivity(
      this,
      0,
      openIntent,
      PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
    )

    return NotificationCompat.Builder(this, CHANNEL_ID)
      .setContentTitle("B5G-Connect Active (Lock-Screen Ready)")
      .setContentText("Scanning SMS • Sent: $sentCount • Hotspot Devices: $deviceCount")
      .setSmallIcon(R.drawable.logo)
      .setOngoing(true)
      .setOnlyAlertOnce(true)
      .setCategory(NotificationCompat.CATEGORY_SERVICE)
      .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
      .setContentIntent(pendingIntent)
      .build()
  }

  override fun onTimeout(startId: Int, fgsType: Int) {
    stopSelf()
  }

  override fun onDestroy() {
    statusJob?.cancel()
    serviceScope.cancel()
    releaseLocks()
    if (!AppRepository.isServiceRunning.value) {
      SmsScannerEngine.stop()
      HotspotBridgeServer.stop()
    }
    super.onDestroy()
  }

  companion object {
    private const val CHANNEL_ID = "b5g_forwarding_service_channel"
    private const val NOTIFICATION_ID = 5001
    private const val WAKE_LOCK_TAG = "B5GConnect::LockScreenScanWakeLock"
    private const val WIFI_LOCK_TAG = "B5GConnect::HotspotWifiLock"
    private const val ACTION_STOP = "com.example.service.ACTION_STOP"
    const val ACTION_STOP_ALARM = "com.example.service.ACTION_STOP_ALARM"

    fun startService(context: Context) {
      val appCtx = context.applicationContext
      val intent = Intent(appCtx, B5gForegroundService::class.java)
      try {
        ContextCompat.startForegroundService(appCtx, intent)
      } catch (_: Exception) {
        HotspotBridgeServer.start()
        SmsScannerEngine.start(appCtx)
      }
    }

    fun stopService(context: Context) {
      val appCtx = context.applicationContext
      try {
        appCtx.stopService(Intent(appCtx, B5gForegroundService::class.java))
      } catch (_: Exception) {}
      SmsScannerEngine.stop()
      HotspotBridgeServer.stop()
    }
  }
}
