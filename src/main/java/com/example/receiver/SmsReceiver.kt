package com.example.receiver

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.provider.Telephony
import android.util.Log
import com.example.sms.SmsScannerEngine

class SmsReceiver : BroadcastReceiver() {
  override fun onReceive(context: Context?, intent: Intent?) {
    if (context == null || intent?.action != Telephony.Sms.Intents.SMS_RECEIVED_ACTION) return
    val pendingResult = goAsync()
    try {
      val messages = Telephony.Sms.Intents.getMessagesFromIntent(intent)
      if (messages != null) {
        // Reassemble multi-part SMS from same sender
        val grouped = linkedMapOf<String, Pair<StringBuilder, Long>>()
        for (sms in messages) {
          val sender = sms.displayOriginatingAddress ?: ""
          val body = sms.messageBody ?: ""
          val ts = sms.timestampMillis
          val entry = grouped.getOrPut(sender) { StringBuilder() to ts }
          entry.first.append(body)
        }
        val subId = intent.getIntExtra("android.telephony.extra.SUBSCRIPTION_INDEX", -1)
          .let { if (it <= 0) intent.getIntExtra("subscription", -1) else it }
        for ((sender, pair) in grouped) {
          val fullBody = pair.first.toString()
          Log.d("SmsReceiver", "Instant SMS from $sender (subId=$subId)")
          SmsScannerEngine.processIncomingBroadcast(context, sender, fullBody, pair.second, subId)
        }
      }
    } finally {
      pendingResult.finish()
    }
  }
}
