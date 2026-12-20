package com.example.network

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.media.AudioAttributes
import android.media.AudioManager
import android.media.MediaPlayer
import android.media.RingtoneManager
import android.media.ToneGenerator
import android.os.Build
import androidx.core.app.NotificationCompat
import com.example.MainActivity
import com.example.R
import com.example.model.ConnectedDevice
import com.example.service.B5gForegroundService
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

object DisconnectAlarmManager {
  private const val ALARM_CHANNEL_ID = "b5g_forwarder_disconnect_alarm"
  private const val ALARM_NOTIFICATION_ID = 5101
  private const val AUTO_SILENCE_MS = 25_000L

  private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
  private var mediaPlayer: MediaPlayer? = null
  private var autoStopJob: Job? = null

  private val _isAlarmRinging = MutableStateFlow(false)
  val isAlarmRinging: StateFlow<Boolean> = _isAlarmRinging.asStateFlow()

  private val _activeAlarmMessage = MutableStateFlow<String?>(null)
  val activeAlarmMessage: StateFlow<String?> = _activeAlarmMessage.asStateFlow()

  fun detectNewlyDisconnectedDevices(
    previous: List<ConnectedDevice>,
    current: List<ConnectedDevice>
  ): List<ConnectedDevice> {
    if (previous.isEmpty()) return emptyList()
    val currentMap = current.associateBy { it.id }
    return previous.filter { prev ->
      prev.isConnected && currentMap[prev.id]?.isConnected == false
    }
  }

  fun onDevicesUpdated(
    context: Context?,
    previous: List<ConnectedDevice>,
    current: List<ConnectedDevice>,
    alarmEnabled: Boolean
  ) {
    if (!alarmEnabled) return
    val disconnected = detectNewlyDisconnectedDevices(previous, current)
    if (disconnected.isEmpty()) return
    val names = disconnected.joinToString(", ") { it.name.ifBlank { it.id } }
    val msg = if (disconnected.size == 1) {
      "Receiving phone \"$names\" has disconnected from the host hotspot."
    } else {
      "${disconnected.size} receiving phones ($names) disconnected from the host hotspot."
    }
    triggerDisconnectAlarm(context, msg)
  }

  fun triggerDisconnectAlarm(context: Context?, message: String) {
    _activeAlarmMessage.value = message
    val ctx = context?.applicationContext ?: return
    startAlarmSound(ctx)
    postAlarmNotification(ctx, message)
  }

  fun stopAlarm(context: Context? = null) {
    autoStopJob?.cancel()
    autoStopJob = null
    try {
      mediaPlayer?.let { mp ->
        if (mp.isPlaying) mp.stop()
        mp.release()
      }
    } catch (_: Exception) {}
    mediaPlayer = null
    _isAlarmRinging.value = false
    _activeAlarmMessage.value = null
    try {
      val nm = context?.applicationContext?.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
      nm?.cancel(ALARM_NOTIFICATION_ID)
    } catch (_: Exception) {}
  }

  private fun startAlarmSound(context: Context) {
    try {
      mediaPlayer?.let { mp ->
        if (mp.isPlaying) mp.stop()
        mp.release()
      }
    } catch (_: Exception) {}
    mediaPlayer = null
    _isAlarmRinging.value = true

    try {
      val alarmUri = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM)
        ?: RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION)
        ?: RingtoneManager.getDefaultUri(RingtoneManager.TYPE_RINGTONE)

      if (alarmUri != null) {
        val mp = MediaPlayer().apply {
          setAudioAttributes(
            AudioAttributes.Builder()
              .setUsage(AudioAttributes.USAGE_ALARM)
              .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
              .build()
          )
          setDataSource(context, alarmUri)
          isLooping = true
          prepare()
          start()
        }
        mediaPlayer = mp
      } else {
        ToneGenerator(AudioManager.STREAM_ALARM, 90).startTone(ToneGenerator.TONE_CDMA_ALERT_CALL_GUARD, 1500)
      }
    } catch (_: Exception) {
      try {
        ToneGenerator(AudioManager.STREAM_ALARM, 90).startTone(ToneGenerator.TONE_CDMA_ALERT_CALL_GUARD, 1500)
      } catch (_: Exception) {}
    }

    autoStopJob?.cancel()
    autoStopJob = scope.launch {
      delay(AUTO_SILENCE_MS)
      try {
        mediaPlayer?.let { mp ->
          if (mp.isPlaying) mp.stop()
          mp.release()
        }
      } catch (_: Exception) {}
      mediaPlayer = null
      _isAlarmRinging.value = false
    }
  }

  private fun postAlarmNotification(context: Context, message: String) {
    try {
      val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
      if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
        val channel = NotificationChannel(
          ALARM_CHANNEL_ID,
          "Receiver Disconnect Alarm",
          NotificationManager.IMPORTANCE_HIGH
        ).apply {
          description = "Alerts immediately when any receiving phone disconnects from hotspot"
          enableVibration(true)
        }
        nm.createNotificationChannel(channel)
      }

      val openIntent = Intent(context, MainActivity::class.java).apply {
        flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
      }
      val openPending = PendingIntent.getActivity(
        context,
        5102,
        openIntent,
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
      )

      val stopIntent = Intent(context, B5gForegroundService::class.java).apply {
        action = B5gForegroundService.ACTION_STOP_ALARM
      }
      val stopPending = PendingIntent.getService(
        context,
        5103,
        stopIntent,
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
      )

      val notification = NotificationCompat.Builder(context, ALARM_CHANNEL_ID)
        .setSmallIcon(R.drawable.logo)
        .setContentTitle("Receiving Phone Disconnected")
        .setContentText(message)
        .setStyle(NotificationCompat.BigTextStyle().bigText(message))
        .setPriority(NotificationCompat.PRIORITY_HIGH)
        .setCategory(NotificationCompat.CATEGORY_ALARM)
        .setAutoCancel(true)
        .setContentIntent(openPending)
        .addAction(0, "Stop Alarm", stopPending)
        .build()

      nm.notify(ALARM_NOTIFICATION_ID, notification)
    } catch (_: Exception) {}
  }
}
