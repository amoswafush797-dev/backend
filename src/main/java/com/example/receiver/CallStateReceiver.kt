package com.example.receiver

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.PowerManager
import android.telephony.TelephonyManager
import android.util.Log
import com.example.data.AppRepository
import com.example.sms.SmsScannerEngine
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

class CallStateReceiver : BroadcastReceiver() {
  @Suppress("DEPRECATION")
  override fun onReceive(context: Context?, intent: Intent?) {
    if (context == null || intent?.action != TelephonyManager.ACTION_PHONE_STATE_CHANGED) return
    val state = intent.getStringExtra(TelephonyManager.EXTRA_STATE)
    if (state != TelephonyManager.EXTRA_STATE_RINGING) return

    val incomingNumber = intent.getStringExtra(TelephonyManager.EXTRA_INCOMING_NUMBER)
      ?.takeIf { it.isNotBlank() }
      ?: intent.getStringExtra("incoming_number")?.takeIf { it.isNotBlank() }
      ?: return

    val appCtx = context.applicationContext
    AppRepository.init(appCtx)
    if (!AppRepository.isServiceRunning.value) return

    val pendingResult = goAsync()
    val pm = appCtx.getSystemService(Context.POWER_SERVICE) as? PowerManager
    val wakeLock = try {
      pm?.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "B5GConnect::CallMatchWakeLock")?.apply {
        setReferenceCounted(false)
        acquire(8_000L)
      }
    } catch (_: Exception) {
      null
    }

    CoroutineScope(Dispatchers.IO).launch {
      try {
        Log.d("CallStateReceiver", "Incoming call trigger check")
        SmsScannerEngine.processIncomingCallAwait(appCtx, incomingNumber)
      } finally {
        try {
          if (wakeLock?.isHeld == true) wakeLock.release()
        } catch (_: Exception) {}
        try {
          pendingResult.finish()
        } catch (_: Exception) {}
      }
    }
  }
}
