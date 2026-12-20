package com.example.sms

import android.Manifest
import android.annotation.SuppressLint
import android.content.ContentProviderOperation
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.database.ContentObserver
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.provider.ContactsContract
import android.provider.Telephony
import android.telecom.TelecomManager
import android.telephony.SubscriptionManager
import android.util.Log
import androidx.core.content.ContextCompat
import com.example.data.AppRepository
import com.example.data.api.SubscriptionPlanDto
import com.example.model.MessageItem
import com.example.model.MessageStatus
import com.example.model.OfferItem
import com.example.network.ForwardedCommand
import com.example.network.HotspotBridgeServer
import com.example.service.ForwarderUssdAccessibilityBridge
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.abs

object SmsScannerEngine {
  private const val TAG = "SmsScannerEngine"
  private const val POLL_INTERVAL_MS = 1000L
  private const val USSD_TIMEOUT_MS = 3000L
  private const val CONTACTS_CACHE_TTL_MS = 60_000L

  private data class ForwardTask(
    val context: Context,
    val message: MessageItem,
    val offer: OfferItem?
  )

  private data class CachedContact(
    val displayName: String,
    val normalizedPhone: String,
    val digitsOnly: String
  )

  private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
  private var pollingJob: Job? = null
  private var workerJob: Job? = null
  private var smsObserver: ContentObserver? = null
  private val isScanning = AtomicBoolean(false)
  private val rescanRequested = AtomicBoolean(false)
  private val seenInboxIds = ConcurrentHashMap.newKeySet<Long>()

  private data class RecentTrigger(
    val phones: List<String>,
    val text: String,
    val isExplicitCallbackOrCall: Boolean,
    val sourceLabel: String,
    val timestampMs: Long
  )

  private val recentTriggers = ArrayDeque<RecentTrigger>()
  private val recentTriggerLock = Any()

  @Volatile
  private var contactsCache: List<CachedContact> = emptyList()

  @Volatile
  private var contactsCacheTimestampMs: Long = 0L

  // Unbounded FIFO channel so concurrent messages stay cleanly queued in PENDING
  // and execute back-to-back with 0ms gap between forwards.
  private val forwardQueue = Channel<ForwardTask>(Channel.UNLIMITED)

  private val timeFormat = SimpleDateFormat("HH:mm:ss", Locale.getDefault())

  @Volatile
  internal var testSambazaUssdExecutor: (suspend (String) -> Pair<Boolean, String>)? = null

  @Volatile
  internal var testInteractiveSambazaExecutor: (
    suspend (ussdCode: String, adminPhone: String, amount: Int) -> Pair<Boolean, String>
  )? = null

  fun startIfEnabled(context: Context) {
    val appCtx = context.applicationContext
    AppRepository.init(appCtx)
    ensureQueueWorkerRunning()
    if (AppRepository.isServiceRunning.value) {
      com.example.service.B5gForegroundService.startService(appCtx)
      start(appCtx)
    }
  }

  fun start(context: Context) {
    val appCtx = context.applicationContext
    AppRepository.init(appCtx)
    HotspotBridgeServer.bindContext(appCtx)
    ensureQueueWorkerRunning()
    registerObserver(appCtx)

    if (pollingJob?.isActive == true) {
      scope.launch { scanInboxNow(appCtx) }
      return
    }

    pollingJob = scope.launch {
      scanInboxNow(appCtx)
      while (isActive && AppRepository.isServiceRunning.value) {
        delay(POLL_INTERVAL_MS)
        if (hasReadSmsPermission(appCtx)) {
          scanInboxNow(appCtx)
        }
      }
    }
  }

  fun stop() {
    pollingJob?.cancel()
    pollingJob = null
  }

  fun onPermissionsGranted(context: Context) {
    val appCtx = context.applicationContext
    AppRepository.init(appCtx)
    ensureQueueWorkerRunning()
    seenInboxIds.clear()
    scope.launch {
      AppRepository.autoResolveExistingMaskedMessages(appCtx)
      if (AppRepository.isServiceRunning.value) {
        start(appCtx)
      }
    }
  }

  fun onSettingsChanged(context: Context) {
    val appCtx = context.applicationContext
    seenInboxIds.clear()
    if (AppRepository.isServiceRunning.value && hasReadSmsPermission(appCtx)) {
      scope.launch { scanInboxNow(appCtx) }
    }
  }

  fun manualScanInboxNow(context: Context) {
    val appCtx = context.applicationContext
    seenInboxIds.clear()
    scope.launch {
      AppRepository.autoResolveExistingMaskedMessages(appCtx)
      if (AppRepository.isServiceRunning.value && hasReadSmsPermission(appCtx)) {
        scanInboxNow(appCtx)
      }
    }
  }

  private fun ensureQueueWorkerRunning() {
    if (workerJob?.isActive == true) return
    workerJob = scope.launch {
      for (task in forwardQueue) {
        try {
          processQueuedForwardTask(task)
        } catch (e: Exception) {
          Log.e(TAG, "Queue worker error", e)
          AppRepository.updateMessageStatus(
            task.message.id,
            MessageStatus.MISSED,
            "Forward error: ${e.localizedMessage ?: "Unknown"}"
          )
        }
      }
    }
  }

  private fun registerObserver(context: Context) {
    if (smsObserver != null || !hasReadSmsPermission(context)) return
    val observer = object : ContentObserver(Handler(Looper.getMainLooper())) {
      override fun onChange(selfChange: Boolean) {
        super.onChange(selfChange)
        if (AppRepository.isServiceRunning.value) {
          scope.launch { scanInboxNow(context) }
        }
      }

      override fun onChange(selfChange: Boolean, uri: Uri?) {
        super.onChange(selfChange, uri)
        if (AppRepository.isServiceRunning.value) {
          scope.launch { scanInboxNow(context) }
        }
      }
    }
    try {
      context.contentResolver.registerContentObserver(
        Telephony.Sms.CONTENT_URI,
        true,
        observer
      )
      smsObserver = observer
    } catch (e: Exception) {
      Log.e(TAG, "Failed to register SMS ContentObserver", e)
    }
  }

  fun hasReadSmsPermission(context: Context): Boolean {
    return ContextCompat.checkSelfPermission(context, Manifest.permission.READ_SMS) ==
      PackageManager.PERMISSION_GRANTED
  }

  /**
   * Scans Android's Messages app (content://sms/inbox) strictly for messages received
   * at or after installation time (`installTimestampMs`). Never scans older messages
   * and never re-sends messages that have already been processed.
   */
  fun scanInboxNow(context: Context) {
    val appCtx = context.applicationContext
    if (!AppRepository.isServiceRunning.value) return
    if (!hasReadSmsPermission(appCtx)) return
    registerObserver(appCtx)

    if (!isScanning.compareAndSet(false, true)) {
      rescanRequested.set(true)
      return
    }

    try {
      do {
        rescanRequested.set(false)
        performInboxQuery(context.applicationContext)
      } while (rescanRequested.get() && AppRepository.isServiceRunning.value)
    } finally {
      isScanning.set(false)
    }
  }

  private fun performInboxQuery(context: Context) {
    val installTimeMs = AppRepository.installTimestampMs
    val selection = "${Telephony.Sms.DATE} >= ?"
    val selectionArgs = arrayOf(installTimeMs.toString())
    val sortOrder = "${Telephony.Sms.DATE} ASC, ${Telephony.Sms._ID} ASC"

    val cursor = try {
      context.contentResolver.query(
        Telephony.Sms.Inbox.CONTENT_URI,
        arrayOf(
          Telephony.Sms._ID,
          Telephony.Sms.ADDRESS,
          Telephony.Sms.BODY,
          Telephony.Sms.DATE,
          Telephony.Sms.SUBSCRIPTION_ID
        ),
        selection,
        selectionArgs,
        sortOrder
      )
    } catch (_: Exception) {
      try {
        context.contentResolver.query(
          Telephony.Sms.Inbox.CONTENT_URI,
          arrayOf(
            Telephony.Sms._ID,
            Telephony.Sms.ADDRESS,
            Telephony.Sms.BODY,
            Telephony.Sms.DATE
          ),
          selection,
          selectionArgs,
          sortOrder
        )
      } catch (e: Exception) {
        Log.e(TAG, "Error querying SMS inbox", e)
        null
      }
    }

    try {
      cursor?.use { c ->
        val idCol = c.getColumnIndexOrThrow(Telephony.Sms._ID)
        val addrCol = c.getColumnIndexOrThrow(Telephony.Sms.ADDRESS)
        val bodyCol = c.getColumnIndexOrThrow(Telephony.Sms.BODY)
        val dateCol = c.getColumnIndexOrThrow(Telephony.Sms.DATE)
        val subCol = c.getColumnIndex(Telephony.Sms.SUBSCRIPTION_ID)

        while (c.moveToNext()) {
          val smsId = c.getLong(idCol)
          // Skip already-inspected inbox rows in O(1) without reading body or running regex
          if (!seenInboxIds.add(smsId)) continue

          val dateMs = c.getLong(dateCol)
          if (dateMs < installTimeMs) continue
          val subId = if (subCol >= 0) c.getInt(subCol) else -1
          val sender = c.getString(addrCol) ?: ""
          val body = c.getString(bodyCol) ?: ""
          AppRepository.updateLastScannedSmsId(smsId)

          processRawSms(
            context = context,
            smsId = smsId,
            sender = sender,
            body = body,
            timestampMs = dateMs,
            subscriptionId = subId
          )
        }
      }
    } catch (e: Exception) {
      Log.e(TAG, "Error reading SMS inbox", e)
    }
  }

  /**
   * Processes an incoming SMS from SmsReceiver broadcast immediately on Dispatchers.IO.
   */
  fun processIncomingBroadcast(
    context: Context,
    sender: String,
    body: String,
    timestampMs: Long,
    subscriptionId: Int = -1
  ) {
    val appCtx = context.applicationContext
    AppRepository.init(appCtx)
    ensureQueueWorkerRunning()
    if (!AppRepository.isServiceRunning.value) return
    if (!HotspotBridgeServer.isListening) {
      HotspotBridgeServer.start()
    }
    val effectiveTs = if (timestampMs > 0L) timestampMs else System.currentTimeMillis()
    if (effectiveTs < AppRepository.installTimestampMs) return

    val pm = appCtx.getSystemService(Context.POWER_SERVICE) as? PowerManager
    val tempLock = try {
      pm?.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "B5GConnect::SmsBroadcastWakeLock")?.apply {
        setReferenceCounted(false)
        acquire(10_000L)
      }
    } catch (_: Exception) { null }

    scope.launch {
      try {
        processRawSms(
          context = appCtx,
          smsId = null,
          sender = sender,
          body = body,
          timestampMs = effectiveTs,
          subscriptionId = subscriptionId
        )
      } finally {
        try {
          if (tempLock?.isHeld == true) tempLock.release()
        } catch (_: Exception) {}
      }
    }
  }

  private fun processRawSms(
    context: Context,
    smsId: Long?,
    sender: String,
    body: String,
    timestampMs: Long,
    subscriptionId: Int = -1
  ) {
    if (body.isBlank()) return
    AppRepository.init(context.applicationContext)
    AppRepository.tryActivateFromSambazaSms(sender, body, timestampMs)
    val settings = AppRepository.settings.value
    val parsed = parseMpesaPayment(sender, body)
    if (parsed == null) {
      if (settings.autoMatchMaskedViaCallsAndSms) {
        val candidatePhones = extractKenyanPhonesFromTrigger(sender, body)
        if (candidatePhones.isNotEmpty()) {
          val isExplicit = isPleaseCallMeOrReverseCallText(body) || isKenyanPhoneAddress(sender)
          val sourceLabel = when {
            body.contains("reverse", ignoreCase = true) -> "Reverse Call SMS"
            isPleaseCallMeOrReverseCallText(body) -> "Please Call Me"
            else -> "SMS"
          }
          handleIncomingMaskTrigger(
            context = context,
            candidatePhones = candidatePhones,
            triggerText = body,
            isExplicitCallOrCallback = isExplicit,
            sourceLabel = sourceLabel,
            timestampMs = timestampMs
          )
        }
      }
      return
    }
    if (!isSimAllowedForProcessing(context, subscriptionId)) return

    val allowedByCategory = when {
      parsed.isPaybill -> settings.processPaybill
      parsed.isTill -> settings.processTill
      else -> settings.processMpesa
    }
    if (!allowedByCategory) return

    val idKey = smsId?.let { "id_$it" }
    val txKey = if (parsed.txCode.isNotBlank()) {
      "tx_${parsed.txCode}"
    } else {
      "fp_${sender.uppercase(Locale.ROOT)}_${parsed.amount}_${body.trim().hashCode()}"
    }

    // Strict one-time claim: once claimed, this message will NEVER be sent again
    if (!AppRepository.tryClaimSms(idKey, txKey)) {
      return
    }

    var resolvedPhone = parsed.phone
    var isMasked = parsed.isMasked

    if (isMasked) {
      val contactPhone = lookupMaskedPhoneInContacts(context, resolvedPhone, parsed.senderName)
      if (contactPhone != null) {
        resolvedPhone = contactPhone
        isMasked = false
      }
    }

    if (isMasked && settings.autoMatchMaskedViaCallsAndSms) {
      val recentPhone = lookupMaskedPhoneInRecentTriggers(
        maskedPhone = resolvedPhone,
        senderName = parsed.senderName,
        txCode = parsed.txCode,
        paymentTimestampMs = timestampMs
      )
      if (recentPhone != null) {
        resolvedPhone = recentPhone
        isMasked = false
      }
    }

    if (!isMasked && resolvedPhone.isNotBlank() && settings.autoSaveContacts && parsed.senderName.isNotBlank()) {
      saveCustomerToAndroidContacts(context, parsed.senderName, resolvedPhone)
    }

    val finalBody = if (!isMasked && resolvedPhone.isNotBlank()) {
      fillFullPhoneInMessageBody(body, resolvedPhone, parsed.senderName)
    } else {
      body
    }

    val matchingOffer = findMatchingOffer(parsed.amount)
    val msgId = "msg_${parsed.txCode.ifBlank { System.nanoTime().toString() }}"
    val formattedTime = timeFormat.format(Date(timestampMs))

    if (isMasked) {
      AppRepository.addMessage(
        MessageItem(
          id = msgId,
          sender = sender.ifBlank { "MPESA" },
          timestamp = formattedTime,
          body = finalBody,
          amount = parsed.amount,
          status = MessageStatus.MASKED,
          triggerOfferName = matchingOffer?.name ?: "Unmatched Offer",
          details = if (resolvedPhone.isNotBlank()) "Masked number ($resolvedPhone). Tap Resolve." else "No phone number in SMS. Tap Resolve.",
          senderName = parsed.senderName,
          customerPhone = resolvedPhone,
          txCode = parsed.txCode,
          timestampMs = timestampMs
        )
      )
      return
    }

    if (!AppRepository.hasActiveSubscription()) {
      AppRepository.addMessage(
        MessageItem(
          id = msgId,
          sender = sender.ifBlank { "MPESA" },
          timestamp = formattedTime,
          body = finalBody,
          amount = parsed.amount,
          status = MessageStatus.MISSED,
          triggerOfferName = matchingOffer?.name ?: "Unmatched Offer",
          details = "Subscription inactive — subscribe to forward",
          senderName = parsed.senderName,
          customerPhone = resolvedPhone,
          txCode = parsed.txCode,
          timestampMs = timestampMs
        )
      )
      return
    }

    if (matchingOffer == null && settings.unmatchedAction != "Forward to Device") {
      AppRepository.addMessage(
        MessageItem(
          id = msgId,
          sender = sender.ifBlank { "MPESA" },
          timestamp = formattedTime,
          body = finalBody,
          amount = parsed.amount,
          status = MessageStatus.MISSED,
          triggerOfferName = "Unmatched Offer",
          details = "No offer configured for KES ${parsed.amount.toInt()}",
          senderName = parsed.senderName,
          customerPhone = resolvedPhone,
          txCode = parsed.txCode,
          timestampMs = timestampMs
        )
      )
      return
    }

    // Add immediately as PENDING (queued) and push to FIFO lightning forward queue
    val item = MessageItem(
      id = msgId,
      sender = sender.ifBlank { "MPESA" },
      timestamp = formattedTime,
      body = finalBody,
      amount = parsed.amount,
      status = MessageStatus.PENDING,
      triggerOfferName = matchingOffer?.name ?: "Unmatched (Forward)",
      details = "Queued for instant forward...",
      senderName = parsed.senderName,
      customerPhone = resolvedPhone,
      txCode = parsed.txCode,
      timestampMs = timestampMs
    )
    AppRepository.addMessage(item)
    ensureQueueWorkerRunning()
    forwardQueue.trySend(ForwardTask(context.applicationContext, item, matchingOffer))
  }

  fun enqueueExistingMessages(context: Context, messages: List<MessageItem>) {
    val appCtx = context.applicationContext
    ensureQueueWorkerRunning()
    for (msg in messages) {
      val matchingOffer = findMatchingOffer(msg.amount)
      forwardQueue.trySend(ForwardTask(appCtx, msg, matchingOffer))
    }
  }

  private suspend fun processQueuedForwardTask(task: ForwardTask) {
    val context = task.context
    val pm = context.getSystemService(Context.POWER_SERVICE) as? PowerManager
    val taskLock = try {
      pm?.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "B5GConnect::ForwardTaskWakeLock")?.apply {
        setReferenceCounted(false)
        acquire(8_000L)
      }
    } catch (_: Exception) { null }

    try {
      if (AppRepository.isServiceRunning.value && !HotspotBridgeServer.isListening) {
        HotspotBridgeServer.start()
      }

      val message = task.message
      if (!AppRepository.hasActiveSubscription()) {
        AppRepository.updateMessageStatus(
          messageId = message.id,
          status = MessageStatus.MISSED,
          details = "Subscription inactive — subscribe to forward"
        )
        return
      }

      val offer = task.offer ?: findMatchingOffer(message.amount)
      val startNs = System.nanoTime()

      val phone = normalizeKenyanPhone(message.customerPhone)
      val fullMessage = fillFullPhoneInMessageBody(message.body, phone, message.senderName)

      if (offer == null) {
        if (AppRepository.settings.value.unmatchedAction == "Forward to Device" && HotspotBridgeServer.connectedCount() > 0) {
          val delivered = HotspotBridgeServer.dispatchCommand(
            ForwardedCommand(
              id = message.id,
              txCode = message.txCode,
              offerName = "Unmatched KES ${message.amount.toInt()}",
              ussdCommand = "",
              customerPhone = phone,
              amount = message.amount,
              sender = message.senderName,
              timestampMs = System.currentTimeMillis(),
              fullMessage = fullMessage
            )
          )
          val elapsedMs = (System.nanoTime() - startNs) / 1_000_000
          AppRepository.updateMessageStatus(
            messageId = message.id,
            status = if (delivered > 0) MessageStatus.SENT else MessageStatus.MISSED,
            details = if (delivered > 0) "Forwarded to $delivered device(s) in ${elapsedMs}ms" else "No matching connected device",
            updatedBody = fullMessage,
            resolvedPhone = phone
          )
        } else {
          AppRepository.updateMessageStatus(
            messageId = message.id,
            status = MessageStatus.MISSED,
            details = "No matching offer for KES ${message.amount.toInt()}",
            updatedBody = fullMessage,
            resolvedPhone = phone
          )
        }
        return
      }

      val ussdCommand = substituteUssdPhone(offer.ussdCode, phone)

      // 1. Instant Hotspot Socket push (sub-millisecond, routed strictly by device offer/category filter)
      val hotspotDevicesDelivered = HotspotBridgeServer.dispatchCommand(
        ForwardedCommand(
          id = message.id,
          txCode = message.txCode,
          offerName = offer.name,
          ussdCommand = ussdCommand,
          customerPhone = phone,
          amount = message.amount,
          sender = message.senderName,
          timestampMs = System.currentTimeMillis(),
          offerId = offer.id,
          offerCategory = offer.category,
          fullMessage = fullMessage,
          isAdvanced = offer.isAdvanced
        )
      )

      // Host phone only forwards messages to connected receiver phone(s) and never dials offer USSD
      if (hotspotDevicesDelivered > 0) {
        val elapsedMs = (System.nanoTime() - startNs) / 1_000_000
        AppRepository.updateMessageStatus(
          messageId = message.id,
          status = MessageStatus.SENT,
          details = "Forwarded to $hotspotDevicesDelivered device(s) in ${elapsedMs}ms",
          updatedBody = fullMessage,
          resolvedPhone = phone,
          offerName = offer.name
        )
      } else {
        val noMatchMsg = if (HotspotBridgeServer.connectedCount() > 0) {
          "No connected device set to receive ${offer.name}"
        } else {
          "No receiver device connected on hotspot"
        }
        AppRepository.updateMessageStatus(
          messageId = message.id,
          status = MessageStatus.MISSED,
          details = noMatchMsg,
          offerName = offer.name
        )
      }
    } finally {
      try {
        if (taskLock?.isHeld == true) taskLock.release()
      } catch (_: Exception) {}
    }
  }

  fun onSambazaPopupTextObserved(context: Context, popupText: String): Boolean {
    AppRepository.init(context.applicationContext)
    val activated = AppRepository.tryActivateFromSambazaPopup(popupText)
    return activated != null
  }

  internal fun findSambazaConfirmOption(popupText: String): String? {
    val lower = popupText.lowercase(Locale.ROOT)
    if (lower.contains("enter pin") ||
      lower.contains("your pin") ||
      lower.contains("sambaza pin") ||
      lower.contains("bonga pin") ||
      lower.contains("mpesa pin")
    ) {
      return null
    }
    val optionRegex = Regex("(?:^|\\n)\\s*([0-9]{1,2})\\s*[.):\\-]\\s*([^\\n]+)")
    val confirmKeywords = listOf("confirm", "yes", "accept", "proceed", "ok", "continue")
    for (match in optionRegex.findAll(popupText)) {
      val num = match.groupValues[1].trim()
      val label = match.groupValues[2].trim().lowercase(Locale.ROOT)
      if (confirmKeywords.any { label.contains(it) }) {
        return num
      }
    }
    val replyMatch = Regex("(?:reply|press|enter)\\s+([0-9])\\s+(?:to|for)\\s+(?:confirm|yes|accept|proceed)", RegexOption.IGNORE_CASE)
      .find(popupText)
    if (replyMatch != null) {
      return replyMatch.groupValues[1].trim()
    }
    return null
  }

  suspend fun executeSambazaSubscription(
    context: Context,
    ussdCode: String,
    plan: SubscriptionPlanDto,
    adminPhone: String
  ): Pair<Boolean, String> {
    val appCtx = context.applicationContext
    AppRepository.init(appCtx)
    val prevExpiresMs = AppRepository.subscriptionStatus.value.expiresEpochMs
    AppRepository.beginPendingSambazaAttempt(plan, adminPhone)

    val (ussdOk, rawResponse) = executeUssdSuspend(appCtx, ussdCode, adminPhone, plan.airtimePrice)
    if (AppRepository.subscriptionStatus.value.expiresEpochMs > prevExpiresMs) {
      AppRepository.clearPendingSambazaAttempt()
      return true to rawResponse.ifBlank { "Sambaza confirmed and subscription activated." }
    }
    val (directSuccess, detailMsg) = AppRepository.isSambazaResponseSuccessful(ussdOk, rawResponse)
    if (directSuccess) {
      AppRepository.activateSubscriptionFromSambaza(plan)
      AppRepository.clearPendingSambazaAttempt()
      return true to detailMsg
    }

    // Even if USSD callback failed/timed out (common when Sambaza sends and replies via SMS from 140),
    // poll SMS inbox & live receiver briefly for an incoming Safaricom/Sambaza confirmation SMS.
    val confirmed = awaitOrCheckSambazaConfirmationSms(appCtx, prevExpiresMs = prevExpiresMs, waitMs = 4_500L)
    if (confirmed) {
      return true to "Confirmed via carrier SMS."
    }
    return false to detailMsg
  }

  suspend fun awaitOrCheckSambazaConfirmationSms(
    context: Context,
    prevExpiresMs: Long = AppRepository.subscriptionStatus.value.expiresEpochMs,
    waitMs: Long = 4_500L
  ): Boolean {
    val appCtx = context.applicationContext
    val deadline = System.currentTimeMillis() + waitMs
    while (true) {
      if (AppRepository.subscriptionStatus.value.expiresEpochMs > prevExpiresMs) {
        return true
      }
      if (scanRecentSambazaConfirmationSms(appCtx) != null) {
        return true
      }
      val remaining = deadline - System.currentTimeMillis()
      if (remaining <= 0L) break
      delay(minOf(650L, remaining))
    }
    return false
  }

  private fun scanRecentSambazaConfirmationSms(context: Context): SubscriptionPlanDto? {
    val pending = AppRepository.getActivePendingSambazaAttempt() ?: return null
    if (!hasReadSmsPermission(context)) return null
    val minDate = pending.startedAtMs - 15_000L
    return try {
      context.contentResolver.query(
        Telephony.Sms.Inbox.CONTENT_URI,
        arrayOf(Telephony.Sms.ADDRESS, Telephony.Sms.BODY, Telephony.Sms.DATE),
        "${Telephony.Sms.DATE} >= ?",
        arrayOf(minDate.toString()),
        "${Telephony.Sms.DATE} DESC"
      )?.use { cursor ->
        val addrCol = cursor.getColumnIndexOrThrow(Telephony.Sms.ADDRESS)
        val bodyCol = cursor.getColumnIndexOrThrow(Telephony.Sms.BODY)
        val dateCol = cursor.getColumnIndexOrThrow(Telephony.Sms.DATE)
        while (cursor.moveToNext()) {
          val addr = cursor.getString(addrCol) ?: ""
          val body = cursor.getString(bodyCol) ?: ""
          val date = cursor.getLong(dateCol)
          val activated = AppRepository.tryActivateFromSambazaSms(addr, body, date)
          if (activated != null) return activated
        }
        null
      }
    } catch (_: Exception) {
      null
    }
  }

  suspend fun executeUssdSuspend(
    context: Context,
    ussdCode: String,
    adminPhone: String = "",
    amount: Int = 0
  ): Pair<Boolean, String> {
    testSambazaUssdExecutor?.let { return it(ussdCode) }
    testInteractiveSambazaExecutor?.let { return it(ussdCode, adminPhone, amount) }

    val appCtx = context.applicationContext
    val useAccessibility = ForwarderUssdAccessibilityBridge.isAccessibilityEnabled(appCtx)
    if (useAccessibility) {
      return executeSambazaViaAccessibility(appCtx, ussdCode)
    }

    if (dialRawUssdDirectly(appCtx, ussdCode)) {
      return false to "Dialed $ussdCode. Enable B5G-Connect USSD Reader in Accessibility Settings to capture and confirm Sambaza prompts automatically."
    }
    return false to "USSD Accessibility service is not enabled. Enable B5G-Connect USSD Reader in Accessibility Settings."
  }

  @SuppressLint("MissingPermission")
  fun dialRawUssdDirectly(context: Context, ussdCode: String): Boolean {
    return try {
      val appCtx = context.applicationContext
      if (ContextCompat.checkSelfPermission(appCtx, Manifest.permission.CALL_PHONE) != PackageManager.PERMISSION_GRANTED) {
        return false
      }
      appCtx.startActivity(createUssdCallIntent(appCtx, ussdCode))
      true
    } catch (_: Exception) {
      false
    }
  }

  @SuppressLint("MissingPermission")
  private suspend fun executeSambazaViaAccessibility(
    context: Context,
    ussdCode: String
  ): Pair<Boolean, String> {
    if (ContextCompat.checkSelfPermission(context, Manifest.permission.CALL_PHONE) != PackageManager.PERMISSION_GRANTED) {
      return false to "Phone Call permission not granted"
    }
    val session = ForwarderUssdAccessibilityBridge.beginInteractiveSession()
    return try {
      context.startActivity(createUssdCallIntent(context, ussdCode))
      var currentPopup = ForwarderUssdAccessibilityBridge.awaitNextPopup(
        session = session,
        timeoutMs = 18_000L
      ) ?: return false to "USSD popup timed out"

      for (hop in 0 until 3) {
        val (alreadyValid, _) = AppRepository.isSambazaResponseSuccessful(true, currentPopup.text)
        if (!alreadyValid) {
          ForwarderUssdAccessibilityBridge.dismissCurrentPopup()
          return false to currentPopup.text
        }
        if (currentPopup.hasInputField) {
          val confirmOption = findSambazaConfirmOption(currentPopup.text)
          if (confirmOption != null) {
            session.drainPendingEvents()
            val submitStartMs = System.currentTimeMillis()
            val submitted = ForwarderUssdAccessibilityBridge.submitInputOnCurrentPopup(confirmOption)
            if (submitted) {
              val nextPopup = ForwarderUssdAccessibilityBridge.awaitNextPopup(
                session = session,
                timeoutMs = 16_000L,
                previousText = currentPopup.text,
                minTimestampMs = submitStartMs
              ) ?: return false to "Sambaza confirmation timed out after step ${hop + 1}"
              currentPopup = nextPopup
              continue
            }
          }
          // Do not auto-dismiss if carrier is waiting for user's PIN
          return false to "USSD prompt requires manual confirmation (${currentPopup.text.take(120)})"
        }
        ForwarderUssdAccessibilityBridge.dismissCurrentPopup()
        return true to currentPopup.text
      }
      ForwarderUssdAccessibilityBridge.dismissCurrentPopup()
      true to currentPopup.text
    } catch (e: Exception) {
      ForwarderUssdAccessibilityBridge.dismissCurrentPopup()
      false to (e.localizedMessage ?: "Interactive Sambaza USSD failed")
    } finally {
      ForwarderUssdAccessibilityBridge.endInteractiveSession(session)
    }
  }

  @SuppressLint("MissingPermission")
  fun createUssdCallIntent(context: Context, ussdCode: String): Intent {
    val intent = Intent(Intent.ACTION_CALL, Uri.parse("tel:" + Uri.encode(ussdCode))).apply {
      addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }
    if (ContextCompat.checkSelfPermission(context, Manifest.permission.READ_PHONE_STATE) != PackageManager.PERMISSION_GRANTED) {
      return intent
    }
    try {
      val settings = AppRepository.settings.value
      val selectedLabels = settings.selectedSims.ifEmpty {
        listOfNotNull(settings.selectedSim.takeIf { it.isNotBlank() })
      }
      if (selectedLabels.isEmpty()) return intent
      val sm = context.getSystemService(Context.TELEPHONY_SUBSCRIPTION_SERVICE) as? SubscriptionManager ?: return intent
      val infos = sm.activeSubscriptionInfoList.orEmpty()
      val matched = infos.find { info ->
        val slotNum = info.simSlotIndex + 1
        val carrier = info.carrierName?.toString()?.trim().orEmpty()
        selectedLabels.any { label ->
          label.contains("Slot $slotNum", ignoreCase = true) ||
            label.contains("SIM $slotNum", ignoreCase = true) ||
            (carrier.isNotBlank() && label.contains(carrier, ignoreCase = true))
        }
      } ?: return intent
      val telecom = context.getSystemService(Context.TELECOM_SERVICE) as? TelecomManager ?: return intent
      val accounts = telecom.callCapablePhoneAccounts
      val matchedSlot = matched.simSlotIndex + 1
      val subIdStr = matched.subscriptionId.toString()
      val iccId = matched.iccId.orEmpty()
      val targetHandle = accounts.firstOrNull { handle ->
        handle.id == subIdStr ||
          (iccId.isNotBlank() && handle.id.contains(iccId, ignoreCase = true))
      } ?: accounts.getOrNull(matchedSlot - 1)
      if (targetHandle != null) {
        intent.putExtra(TelecomManager.EXTRA_PHONE_ACCOUNT_HANDLE, targetHandle)
      }
    } catch (_: Exception) {}
    return intent
  }

  @SuppressLint("MissingPermission")
  private fun isSimAllowedForProcessing(context: Context, subscriptionId: Int): Boolean {
    if (subscriptionId <= 0) return true
    val settings = AppRepository.settings.value
    val selectedLabels = settings.selectedSims.ifEmpty {
      listOfNotNull(settings.selectedSim.takeIf { it.isNotBlank() })
    }
    if (selectedLabels.isEmpty()) return true
    if (ContextCompat.checkSelfPermission(context, Manifest.permission.READ_PHONE_STATE) !=
      PackageManager.PERMISSION_GRANTED
    ) {
      return true
    }
    try {
      val sm = context.getSystemService(Context.TELEPHONY_SUBSCRIPTION_SERVICE) as? SubscriptionManager
        ?: return true
      val activeInfos = sm.activeSubscriptionInfoList
        ?.filter {
          it.simSlotIndex >= 0 &&
            !(Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && it.isOpportunistic)
        }
        ?: return true
      if (activeInfos.size <= 1) return true
      val incomingInfo = activeInfos.find { it.subscriptionId == subscriptionId } ?: return true
      val slotNum = incomingInfo.simSlotIndex + 1
      val carrier = incomingInfo.carrierName?.toString()?.trim().orEmpty()
      return selectedLabels.any { label ->
        label.contains("Slot $slotNum", ignoreCase = true) ||
          label.contains("SIM $slotNum", ignoreCase = true) ||
          (carrier.isNotBlank() && label.contains(carrier, ignoreCase = true))
      }
    } catch (_: Exception) {
      return true
    }
  }

  private fun findMatchingOffer(amount: Double): OfferItem? {
    val offers = AppRepository.offers.value
    return offers.find { offer ->
      abs(offer.triggerAmount - amount) < 0.01 && isWithinActiveHours(offer)
    }
  }

  private fun parseTimeToMinutes(timeStr: String): Int? {
    val clean = timeStr.trim()
    val formats = arrayOf(
      SimpleDateFormat("hh:mm a", Locale.US),
      SimpleDateFormat("HH:mm", Locale.US),
      SimpleDateFormat("h:mm a", Locale.US),
      SimpleDateFormat("H:mm", Locale.US)
    )
    for (fmt in formats) {
      try {
        val date = fmt.parse(clean)
        if (date != null) {
          val cal = Calendar.getInstance().apply { time = date }
          return cal.get(Calendar.HOUR_OF_DAY) * 60 + cal.get(Calendar.MINUTE)
        }
      } catch (_: Exception) {}
    }
    try {
      val parts = clean.split(":")
      if (parts.size == 2) {
        val h = parts[0].trim().toInt()
        val m = parts[1].trim().take(2).toInt()
        return h * 60 + m
      }
    } catch (_: Exception) {}
    return null
  }

  private fun isWithinActiveHours(offer: OfferItem): Boolean {
    if (!offer.limitActiveHours) return true
    val startMinutes = parseTimeToMinutes(offer.startTime) ?: return true
    val endMinutes = parseTimeToMinutes(offer.endTime) ?: return true
    val nowCal = Calendar.getInstance()
    val nowMinutes = nowCal.get(Calendar.HOUR_OF_DAY) * 60 + nowCal.get(Calendar.MINUTE)

    return if (startMinutes <= endMinutes) {
      nowMinutes in startMinutes..endMinutes
    } else {
      nowMinutes >= startMinutes || nowMinutes <= endMinutes
    }
  }

  fun lookupMaskedPhoneInContacts(
    context: Context,
    maskedPhone: String,
    senderName: String
  ): String? {
    if (ContextCompat.checkSelfPermission(context, Manifest.permission.READ_CONTACTS) !=
      PackageManager.PERMISSION_GRANTED
    ) {
      return null
    }

    val now = System.currentTimeMillis()
    val cached = if (contactsCache.isNotEmpty() && now - contactsCacheTimestampMs < CONTACTS_CACHE_TTL_MS) {
      contactsCache
    } else {
      val loaded = mutableListOf<CachedContact>()
      try {
        context.contentResolver.query(
          ContactsContract.CommonDataKinds.Phone.CONTENT_URI,
          arrayOf(
            ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME,
            ContactsContract.CommonDataKinds.Phone.NUMBER
          ),
          null,
          null,
          null
        )?.use { cursor ->
          val nameCol = cursor.getColumnIndex(ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME)
          val numCol = cursor.getColumnIndex(ContactsContract.CommonDataKinds.Phone.NUMBER)
          while (cursor.moveToNext()) {
            val displayName = if (nameCol >= 0) cursor.getString(nameCol) ?: "" else ""
            val rawNum = if (numCol >= 0) cursor.getString(numCol) ?: "" else ""
            val normalized = normalizeKenyanPhone(rawNum)
            val digitsOnly = normalized.filter { it.isDigit() }
            if (digitsOnly.isNotEmpty()) {
              loaded.add(CachedContact(displayName, normalized, digitsOnly))
            }
          }
        }
      } catch (e: Exception) {
        Log.e(TAG, "Contact lookup error", e)
      }
      if (loaded.isNotEmpty()) {
        contactsCache = loaded
        contactsCacheTimestampMs = now
      }
      loaded
    }

    return matchMaskedContact(
      entries = cached.map { it.displayName to it.normalizedPhone },
      maskedPhone = maskedPhone,
      senderName = senderName
    )
  }

  fun matchMaskedContact(
    entries: List<Pair<String, String>>,
    maskedPhone: String,
    senderName: String
  ): String? {
    if (entries.isEmpty()) return null
    val cleanedMasked = maskedPhone
      .replace('x', '*')
      .replace('X', '*')
      .replace(" ", "")
      .trim()
    val prefix = cleanedMasked.substringBefore("*").filter { it.isDigit() }
    val suffix = if (cleanedMasked.contains("*")) {
      cleanedMasked.substringAfterLast("*").filter { it.isDigit() }
    } else {
      ""
    }
    val cleanName = senderName.trim()

    val prefixVariants = buildSet {
      if (prefix.isNotEmpty()) {
        add(prefix)
        if (prefix.startsWith("254") && prefix.length > 3) {
          add("0" + prefix.substring(3))
        } else if (prefix.startsWith("0") && prefix.length > 1) {
          add("254" + prefix.substring(1))
        }
      }
    }

    val normalizedEntries = entries.mapNotNull { (name, rawPhone) ->
      val normalized = normalizeKenyanPhone(rawPhone)
      val digitsOnly = normalized.filter { it.isDigit() }
      if (digitsOnly.isEmpty()) null else Triple(name, normalized, digitsOnly)
    }

    // 1. Both prefix & suffix & name match
    if (suffix.isNotEmpty()) {
      normalizedEntries.firstOrNull { (name, _, digits) ->
        val suffixOk = digits.endsWith(suffix)
        val prefixOk = prefixVariants.isEmpty() || prefixVariants.any { digits.startsWith(it) }
        suffixOk && prefixOk && contactNamesMatch(name, cleanName)
      }?.let { return it.second }

      // 2. Specific prefix + suffix match (e.g. 0712***678 or 2547******78)
      val prefixSuffixMatches = normalizedEntries.filter { (_, _, digits) ->
        digits.endsWith(suffix) && prefixVariants.isNotEmpty() && prefixVariants.any { digits.startsWith(it) }
      }
      if (prefixSuffixMatches.size == 1 || (prefix.length >= 4 && suffix.length >= 3 && prefixSuffixMatches.isNotEmpty())) {
        return prefixSuffixMatches.first().second
      }

      // 3. Suffix + name match
      normalizedEntries.firstOrNull { (name, _, digits) ->
        digits.endsWith(suffix) && contactNamesMatch(name, cleanName)
      }?.let { return it.second }
    } else if (cleanName.isNotBlank()) {
      // 4. SMS had no phone number at all: resolve by unique name match
      val nameMatches = normalizedEntries.filter { (name, _, _) ->
        contactNamesMatch(name, cleanName)
      }.distinctBy { it.second }
      if (nameMatches.size == 1) {
        return nameMatches.first().second
      }
    }
    return null
  }

  private fun contactNamesMatch(contactName: String, mpesaName: String): Boolean {
    val c = contactName.trim()
    val m = mpesaName.trim()
    if (c.isEmpty() || m.isEmpty()) return false
    if (c.contains(m, ignoreCase = true) || m.contains(c, ignoreCase = true)) return true
    val mTokens = m.split(Regex("\\s+")).filter { it.length >= 3 }
    val cTokens = c.split(Regex("\\s+")).filter { it.length >= 3 }
    return mTokens.any { mt -> cTokens.any { ct -> ct.equals(mt, ignoreCase = true) } }
  }

  fun fillFullPhoneInMessageBody(
    body: String,
    resolvedPhone: String,
    senderName: String = ""
  ): String {
    val fullPhone = normalizeKenyanPhone(resolvedPhone)
    if (fullPhone.isBlank()) return body

    val maskedPattern = Regex("(?:\\+?254|0)[0-9]{0,5}(?:[*Xx]+\\s*)+[0-9*Xx]{0,6}")
    if (maskedPattern.containsMatchIn(body)) {
      return maskedPattern.replace(body, Regex.escapeReplacement(fullPhone))
    }

    val intlDigits = if (fullPhone.startsWith("0") && fullPhone.length >= 10) {
      "254" + fullPhone.substring(1)
    } else {
      fullPhone
    }
    if (body.contains(fullPhone) || body.contains(intlDigits)) {
      return body
    }

    if (senderName.isNotBlank()) {
      val fromClauseRegex = Regex(
        "((?:from|recvd from)\\s+${Regex.escape(senderName.trim())})(?=\\s+on\\s+|\\s+at\\s+|\\.|$)",
        RegexOption.IGNORE_CASE
      )
      val match = fromClauseRegex.find(body)
      if (match != null) {
        return body.replaceRange(match.range, "${match.groupValues[1]} $fullPhone")
      }
    }

    return "$body ($fullPhone)"
  }

  data class ParsedMpesa(
    val txCode: String,
    val amount: Double,
    val senderName: String,
    val phone: String,
    val isMasked: Boolean,
    val isTill: Boolean,
    val isPaybill: Boolean
  )

  fun parseMpesaPayment(sender: String, body: String): ParsedMpesa? {
    val normalizedBody = body.replace(Regex("\\s+"), " ").trim()
    if (normalizedBody.isBlank()) return null

    val isMpesaSender = sender.contains("MPESA", ignoreCase = true) ||
      sender.contains("M-PESA", ignoreCase = true)
    val hasCurrency = normalizedBody.contains("Ksh", ignoreCase = true) ||
      normalizedBody.contains("KES", ignoreCase = true)
    if (!isMpesaSender && !hasCurrency) return null

    val lower = normalizedBody.lowercase(Locale.ROOT)
    val isIncoming = lower.contains("received") || lower.contains("recvd")
    if (!isIncoming) return null

    val txRegex = Regex("\\b([A-Z0-9]{8,12})\\s+Confirmed", RegexOption.IGNORE_CASE)
    val txCode = txRegex.find(normalizedBody)?.groupValues?.get(1)?.uppercase(Locale.ROOT) ?: ""

    val receivedPrefixRegex = Regex(
      "(?:received|recvd)\\s+(?:from\\s+.+?\\s+)?(?:KSh|KES|KSH)\\.?\\s*([0-9,]+(?:\\.[0-9]+)?)",
      RegexOption.IGNORE_CASE
    )
    val receivedSuffixRegex = Regex(
      "(?:KSh|KES|KSH)\\.?\\s*([0-9,]+(?:\\.[0-9]+)?)\\s+(?:received|recvd)",
      RegexOption.IGNORE_CASE
    )
    val genericAmountRegex = Regex("(?:KSh|KES|KSH)\\.?\\s*([0-9,]+(?:\\.[0-9]+)?)", RegexOption.IGNORE_CASE)
    val slashEqRegex = Regex("\\b([0-9,]+(?:\\.[0-9]+)?)\\s*/=")
    val amountMatch = receivedPrefixRegex.find(normalizedBody)
      ?: receivedSuffixRegex.find(normalizedBody)
      ?: genericAmountRegex.find(normalizedBody)
      ?: slashEqRegex.find(normalizedBody)
      ?: return null
    val amount = amountMatch.groupValues[1].replace(",", "").toDoubleOrNull() ?: return null

    val fromPhoneRegex = Regex(
      "(?:from|recvd from)\\s+(.+?)\\s+((?:\\+?254|0)[0-9*Xx]{6,12})(?=\\s|\\.|,|$)",
      RegexOption.IGNORE_CASE
    )
    val fromMatch = fromPhoneRegex.find(normalizedBody)
    val senderNameNoPhone = if (fromMatch == null) {
      Regex("(?:from|recvd from)\\s+(.+?)(?:\\s+on\\s+|\\s+at\\s+|\\.|$)", RegexOption.IGNORE_CASE)
        .find(normalizedBody)?.groupValues?.get(1)?.trim()
    } else null
    val senderName = fromMatch?.groupValues?.get(1)?.trim()
      ?: senderNameNoPhone?.takeIf { it.isNotBlank() }
      ?: "CUSTOMER"

    val rawPhone = (fromMatch?.groupValues?.get(2)?.trim() ?: run {
      Regex("(?:\\+?254|0)[0-9*Xx]{7,12}").find(normalizedBody)?.value ?: ""
    }).replace('x', '*').replace('X', '*')

    if (rawPhone.isBlank() && !isMpesaSender && txCode.isBlank()) return null

    val isMasked = rawPhone.isBlank() || rawPhone.contains("*")
    val phone = when {
      rawPhone.isBlank() -> ""
      rawPhone.contains("*") -> rawPhone
      else -> normalizeKenyanPhone(rawPhone)
    }

    val mainClause = lower
      .substringBefore("new m-pesa balance")
      .substringBefore("new pochi balance")
      .substringBefore("separate personal")
    val isPaybill = mainClause.contains("paybill") ||
      mainClause.contains("for account") ||
      mainClause.contains("account number")
    val isTill = !isPaybill && (
      mainClause.contains("till") ||
        mainClause.contains("buy goods") ||
        lower.contains("new business balance")
      )

    return ParsedMpesa(
      txCode = txCode,
      amount = amount,
      senderName = senderName,
      phone = phone,
      isMasked = isMasked,
      isTill = isTill,
      isPaybill = isPaybill
    )
  }

  fun normalizeKenyanPhone(raw: String): String {
    val clean = raw.replace(Regex("[^0-9+]"), "")
    return when {
      clean.startsWith("+254") && clean.length >= 13 -> "0" + clean.substring(4)
      clean.startsWith("254") && clean.length >= 12 -> "0" + clean.substring(3)
      else -> clean
    }
  }

  fun substituteUssdPhone(template: String, phone: String): String {
    if (template.isBlank()) return ""
    return template
      .replace("{{phone}}", phone, ignoreCase = true)
      .replace("{{bh}}", phone, ignoreCase = true)
      .replace("<phone>", phone, ignoreCase = true)
      .replace("BH", phone, ignoreCase = false)
      .replace(Regex("\\bp\\b", RegexOption.IGNORE_CASE), Regex.escapeReplacement(phone))
  }

  fun processIncomingCallAwait(
    context: Context,
    incomingNumber: String,
    timestampMs: Long = System.currentTimeMillis()
  ): Int {
    val appCtx = context.applicationContext
    AppRepository.init(appCtx)
    ensureQueueWorkerRunning()
    if (!AppRepository.isServiceRunning.value) return 0
    if (!AppRepository.settings.value.autoMatchMaskedViaCallsAndSms) return 0

    val normalized = normalizeValidKenyanMobile(incomingNumber) ?: return 0
    return handleIncomingMaskTrigger(
      context = appCtx,
      candidatePhones = listOf(normalized),
      triggerText = "",
      isExplicitCallOrCallback = true,
      sourceLabel = "Incoming Call",
      timestampMs = timestampMs
    )
  }

  fun handleIncomingMaskTrigger(
    context: Context,
    candidatePhones: List<String>,
    triggerText: String,
    isExplicitCallOrCallback: Boolean,
    sourceLabel: String,
    timestampMs: Long = System.currentTimeMillis()
  ): Int {
    val cleanPhones = candidatePhones.mapNotNull { normalizeValidKenyanMobile(it) }.distinct()
    if (cleanPhones.isEmpty()) return 0

    recordRecentTrigger(RecentTrigger(cleanPhones, triggerText, isExplicitCallOrCallback, sourceLabel, timestampMs))

    val maskedItems = AppRepository.messages.value
      .filter { it.status == MessageStatus.MASKED }
      .map {
        MaskedCandidate(
          id = it.id,
          maskedPhone = it.customerPhone,
          senderName = it.senderName,
          txCode = it.txCode,
          timestampMs = it.timestampMs
        )
      }
    if (maskedItems.isEmpty()) return 0

    val matches = matchMaskedEntriesWithTrigger(
      candidates = maskedItems,
      triggerPhones = cleanPhones,
      triggerText = triggerText,
      isExplicitCallOrCallback = isExplicitCallOrCallback,
      triggerTimeMs = timestampMs
    )
    var resolvedCount = 0
    for ((messageId, fullPhone) in matches) {
      if (AppRepository.resolveMaskedMessageIfStillMasked(messageId, fullPhone, sourceLabel)) {
        resolvedCount++
      }
    }
    return resolvedCount
  }

  private fun recordRecentTrigger(trigger: RecentTrigger) {
    val cutoff = trigger.timestampMs - 15 * 60_000L
    synchronized(recentTriggerLock) {
      while (recentTriggers.isNotEmpty() && recentTriggers.first().timestampMs < cutoff) {
        recentTriggers.removeFirst()
      }
      recentTriggers.addLast(trigger)
      while (recentTriggers.size > 50) {
        recentTriggers.removeFirst()
      }
    }
  }

  private fun lookupMaskedPhoneInRecentTriggers(
    maskedPhone: String,
    senderName: String,
    txCode: String,
    paymentTimestampMs: Long
  ): String? {
    val snapshot = synchronized(recentTriggerLock) {
      recentTriggers.filter { paymentTimestampMs - it.timestampMs in -60_000L..(10 * 60_000L) }.asReversed()
    }
    for (trig in snapshot) {
      for (phone in trig.phones) {
        if (maskedPhone.contains("*") && matchMaskedPattern(maskedPhone, phone)) {
          return phone
        }
        val nameOrTxMatch = (txCode.isNotBlank() && trig.text.contains(txCode, ignoreCase = true)) ||
          (senderName.isNotBlank() && contactNamesMatch(trig.text, senderName))
        if (nameOrTxMatch) {
          return phone
        }
      }
    }
    return null
  }

  fun saveCustomerToAndroidContacts(context: Context, name: String, phone: String): Boolean {
    if (ContextCompat.checkSelfPermission(context, Manifest.permission.WRITE_CONTACTS) !=
      PackageManager.PERMISSION_GRANTED
    ) {
      return false
    }
    val cleanName = name.trim()
    val cleanPhone = normalizeValidKenyanMobile(phone) ?: normalizeKenyanPhone(phone)
    if (cleanName.isBlank() || cleanPhone.isBlank() || cleanPhone.contains("*") || cleanPhone.length < 9) {
      return false
    }
    if (contactPhoneAlreadyExists(context, cleanPhone)) {
      return false
    }
    return try {
      val ops = ArrayList<ContentProviderOperation>().apply {
        add(
          ContentProviderOperation.newInsert(ContactsContract.RawContacts.CONTENT_URI)
            .withValue(ContactsContract.RawContacts.ACCOUNT_TYPE, null)
            .withValue(ContactsContract.RawContacts.ACCOUNT_NAME, null)
            .build()
        )
        add(
          ContentProviderOperation.newInsert(ContactsContract.Data.CONTENT_URI)
            .withValueBackReference(ContactsContract.Data.RAW_CONTACT_ID, 0)
            .withValue(ContactsContract.Data.MIMETYPE, ContactsContract.CommonDataKinds.StructuredName.CONTENT_ITEM_TYPE)
            .withValue(ContactsContract.CommonDataKinds.StructuredName.DISPLAY_NAME, cleanName)
            .build()
        )
        add(
          ContentProviderOperation.newInsert(ContactsContract.Data.CONTENT_URI)
            .withValueBackReference(ContactsContract.Data.RAW_CONTACT_ID, 0)
            .withValue(ContactsContract.Data.MIMETYPE, ContactsContract.CommonDataKinds.Phone.CONTENT_ITEM_TYPE)
            .withValue(ContactsContract.CommonDataKinds.Phone.NUMBER, cleanPhone)
            .withValue(ContactsContract.CommonDataKinds.Phone.TYPE, ContactsContract.CommonDataKinds.Phone.TYPE_MOBILE)
            .build()
        )
      }
      context.contentResolver.applyBatch(ContactsContract.AUTHORITY, ops)
      contactsCacheTimestampMs = 0L
      true
    } catch (e: Exception) {
      Log.e(TAG, "Auto-save contact failed", e)
      false
    }
  }

  private fun contactPhoneAlreadyExists(context: Context, cleanPhone: String): Boolean {
    if (ContextCompat.checkSelfPermission(context, Manifest.permission.READ_CONTACTS) !=
      PackageManager.PERMISSION_GRANTED
    ) {
      return false
    }
    if (contactsCache.any { it.digitsOnly == cleanPhone }) return true
    return try {
      val lookupUri = Uri.withAppendedPath(ContactsContract.PhoneLookup.CONTENT_FILTER_URI, Uri.encode(cleanPhone))
      context.contentResolver.query(
        lookupUri,
        arrayOf(ContactsContract.PhoneLookup._ID),
        null,
        null,
        null
      )?.use { cursor ->
        cursor.moveToFirst()
      } == true
    } catch (_: Exception) {
      false
    }
  }

  data class MaskedCandidate(
    val id: String,
    val maskedPhone: String,
    val senderName: String,
    val txCode: String,
    val timestampMs: Long
  )

  fun normalizeValidKenyanMobile(raw: String): String? {
    val clean = raw.replace(Regex("[^0-9+]"), "")
    val normalized = when {
      clean.startsWith("+254") && clean.length == 13 -> "0" + clean.substring(4)
      clean.startsWith("254") && clean.length == 12 -> "0" + clean.substring(3)
      clean.startsWith("0") && clean.length == 10 -> clean
      else -> return null
    }
    return if (normalized.matches(Regex("0[17][0-9]{8}"))) normalized else null
  }

  fun isKenyanPhoneAddress(sender: String): Boolean {
    return normalizeValidKenyanMobile(sender) != null
  }

  fun isPleaseCallMeOrReverseCallText(body: String): Boolean {
    val lower = body.lowercase(Locale.ROOT)
    return lower.contains("please call") ||
      lower.contains("pls call") ||
      lower.contains("call me") ||
      lower.contains("reverse call") ||
      lower.contains("missed call") ||
      lower.contains("callback")
  }

  fun extractKenyanPhonesFromTrigger(sender: String, body: String): List<String> {
    val result = LinkedHashSet<String>()
    normalizeValidKenyanMobile(sender)?.let { result.add(it) }
    val regex = Regex("(?:\\+?254|0)[\\s-]?[17](?:[\\s-]?\\d){8}")
    for (match in regex.findAll(body)) {
      normalizeValidKenyanMobile(match.value)?.let { result.add(it) }
    }
    return result.toList()
  }

  fun matchMaskedPattern(maskedPhone: String, candidatePhone: String): Boolean {
    val candidate = normalizeValidKenyanMobile(candidatePhone) ?: return false
    val intlDigits = "254" + candidate.substring(1)
    val cleanedMasked = maskedPhone
      .replace('x', '*')
      .replace('X', '*')
      .replace("+", "")
      .replace(" ", "")
      .replace("-", "")
      .trim()
    if (!cleanedMasked.contains("*")) return false

    val prefix = cleanedMasked.substringBefore("*").filter { it.isDigit() }
    val suffix = cleanedMasked.substringAfterLast("*").filter { it.isDigit() }
    if (prefix.isEmpty() && suffix.length < 3) return false
    if (suffix.isEmpty() && prefix.length < 4) return false

    val prefixVariants = buildSet {
      if (prefix.isNotEmpty()) {
        add(prefix)
        if (prefix.startsWith("254") && prefix.length > 3) {
          add("0" + prefix.substring(3))
        } else if (prefix.startsWith("0") && prefix.length > 1) {
          add("254" + prefix.substring(1))
        }
      }
    }

    val prefixOk = prefixVariants.isEmpty() ||
      prefixVariants.any { candidate.startsWith(it) || intlDigits.startsWith(it) }
    val suffixOk = suffix.isEmpty() || candidate.endsWith(suffix)
    return prefixOk && suffixOk
  }

  fun matchMaskedEntriesWithTrigger(
    candidates: List<MaskedCandidate>,
    triggerPhones: List<String>,
    triggerText: String,
    isExplicitCallOrCallback: Boolean,
    triggerTimeMs: Long
  ): List<Pair<String, String>> {
    val normalizedTriggers = triggerPhones.mapNotNull { normalizeValidKenyanMobile(it) }.distinct()
    if (candidates.isEmpty() || normalizedTriggers.isEmpty()) return emptyList()

    val matched = mutableListOf<Pair<String, String>>()
    val matchedIds = HashSet<String>()

    // 1. Exact masked pattern matches (e.g. 0712***678 or 2547******78)
    for (item in candidates) {
      val matchingPhone = normalizedTriggers.firstOrNull { phone ->
        matchMaskedPattern(item.maskedPhone, phone)
      }
      if (matchingPhone != null && matchedIds.add(item.id)) {
        matched.add(item.id to matchingPhone)
      }
    }

    // Once a trigger phone matched an explicit masked pattern, don't let heuristic fallback hijack
    // another customer's unnumbered masked transaction.
    if (matched.isNotEmpty()) return matched

    // 2. Unnumbered masked items (SMS had no digits at all, e.g. "" or "MASKED")
    val unnumbered = candidates.filter { item ->
      item.id !in matchedIds &&
        !item.maskedPhone.any { it.isDigit() } &&
        !item.maskedPhone.contains("*")
    }
    if (unnumbered.isEmpty()) return matched

    val primaryPhone = normalizedTriggers.first()
    val nameOrTxMatch = unnumbered
      .filter { item ->
        (item.txCode.isNotBlank() && triggerText.contains(item.txCode, ignoreCase = true)) ||
          (item.senderName.isNotBlank() && contactNamesMatch(triggerText, item.senderName))
      }
      .maxByOrNull { it.timestampMs }

    if (nameOrTxMatch != null) {
      matched.add(nameOrTxMatch.id to primaryPhone)
      return matched
    }

    // Recent-window fallback when phone digits were completely stripped by M-PESA
    val recent30m = unnumbered
      .filter { triggerTimeMs - it.timestampMs in -60_000L..(30 * 60_000L) }
      .sortedByDescending { it.timestampMs }

    val fallbackCandidate = when {
      recent30m.size == 1 -> recent30m.first()
      isExplicitCallOrCallback -> recent30m.firstOrNull { triggerTimeMs - it.timestampMs <= 15 * 60_000L }
      else -> null
    }
    if (fallbackCandidate != null) {
      matched.add(fallbackCandidate.id to primaryPhone)
    }
    return matched
  }
}
