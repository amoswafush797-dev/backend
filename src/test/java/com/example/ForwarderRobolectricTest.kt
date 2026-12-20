package com.example

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.example.data.AppRepository
import com.example.data.api.SubscriptionPlanDto
import com.example.model.MessageItem
import com.example.model.MessageStatus
import com.example.sms.SmsScannerEngine
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class ForwarderRobolectricTest {

  @Test
  fun appNameResource_isB5GConnect() {
    val ctx = ApplicationProvider.getApplicationContext<Context>()
    assertEquals("B5G-Connect", ctx.getString(R.string.app_name))
  }

  @Test
  fun pleaseCallMeAndIncomingCall_completeMaskedMessageBodyAndEnqueueForward() {
    val ctx = ApplicationProvider.getApplicationContext<Context>()
    AppRepository.init(ctx)
    AppRepository.activateSubscriptionFromSambaza(
      SubscriptionPlanDto(1, "Daily Pass", "24h", 1, 50, false)
    )

    val now = System.currentTimeMillis()
    AppRepository.addMessage(
      MessageItem(
        id = "masked_pcm_1",
        sender = "MPESA",
        timestamp = "10:30:00",
        body = "UA12BC3456 Confirmed. You have received Ksh20.00 from JANE WANJIKU 0712***678 on 16/12/26 at 10:30 AM.",
        amount = 20.0,
        status = MessageStatus.MASKED,
        triggerOfferName = "Tunukiwa Special Offer",
        details = "Masked number (0712***678). Tap Resolve.",
        senderName = "JANE WANJIKU",
        customerPhone = "0712***678",
        txCode = "UA12BC3456",
        timestampMs = now - 5_000L
      )
    )
    AppRepository.addMessage(
      MessageItem(
        id = "masked_unnumbered_2",
        sender = "MPESA",
        timestamp = "10:31:00",
        body = "UA12BC9999 Confirmed. You have received Ksh50.00 from JOHN DOE on 16/12/26 at 10:31 AM.",
        amount = 50.0,
        status = MessageStatus.MASKED,
        triggerOfferName = "Safaricom 1GB 24Hr Data",
        details = "No phone number in SMS. Tap Resolve.",
        senderName = "JOHN DOE",
        customerPhone = "",
        txCode = "UA12BC9999",
        timestampMs = now - 2_000L
      )
    )

    val resolvedSmsCount = SmsScannerEngine.handleIncomingMaskTrigger(
      context = ctx,
      candidatePhones = SmsScannerEngine.extractKenyanPhonesFromTrigger(
        sender = "PleaseCallMe",
        body = "Please call me. +254712345678."
      ),
      triggerText = "Please call me. +254712345678.",
      isExplicitCallOrCallback = true,
      sourceLabel = "Please Call Me",
      timestampMs = now
    )
    assertEquals(1, resolvedSmsCount)

    val updatedMasked = AppRepository.messages.value.first { it.id == "masked_pcm_1" }
    assertEquals("0712345678", updatedMasked.customerPhone)
    assertTrue(updatedMasked.body.contains("JANE WANJIKU 0712345678"))
    assertTrue(updatedMasked.status != MessageStatus.MASKED)

    val resolvedCallCount = SmsScannerEngine.processIncomingCallAwait(
      context = ctx,
      incomingNumber = "+254722987654",
      timestampMs = now + 1_000L
    )
    assertEquals(1, resolvedCallCount)

    val updatedUnnumbered = AppRepository.messages.value.first { it.id == "masked_unnumbered_2" }
    assertEquals("0722987654", updatedUnnumbered.customerPhone)
    assertTrue(updatedUnnumbered.body.contains("JOHN DOE 0722987654"))
    assertTrue(updatedUnnumbered.status != MessageStatus.MASKED)
  }

  @Test
  fun receiverPleaseCallMeForwardedViaHotspot_resolvesHostMaskedAndDispatchesFullMessage() {
    val ctx = ApplicationProvider.getApplicationContext<Context>()
    AppRepository.init(ctx)
    AppRepository.activateSubscriptionFromSambaza(
      SubscriptionPlanDto(1, "Daily Pass", "24h", 1, 50, false)
    )

    com.example.network.HotspotBridgeServer.stop()
    com.example.network.HotspotBridgeServer.bindContext(ctx)
    com.example.network.HotspotBridgeServer.start(port = 0)
    val deadline = System.currentTimeMillis() + 3000L
    while (!com.example.network.HotspotBridgeServer.isListening && System.currentTimeMillis() < deadline) {
      Thread.sleep(20)
    }
    assertTrue(com.example.network.HotspotBridgeServer.isListening)
    val port = com.example.network.HotspotBridgeServer.boundPort

    try {
      // 1. Register receiver device on Host bridge
      val regConn = java.net.URL("http://127.0.0.1:$port/register?deviceId=rx-dev-1&name=B5G").openConnection() as java.net.HttpURLConnection
      assertEquals(200, regConn.responseCode)
      regConn.inputStream.bufferedReader().readText()
      regConn.disconnect()

      // 2. Host has a masked M-PESA message matching 0712***678 for Ksh 20 (Tunukiwa Special Offer)
      val now = System.currentTimeMillis()
      AppRepository.addMessage(
        MessageItem(
          id = "host_masked_bridge_1",
          sender = "MPESA",
          timestamp = "11:00:00",
          body = "BRDG12345 Confirmed. You have received Ksh20.00 from LUCY MUTHONI 0712***678 on 17/12/26 at 11:00 AM.",
          amount = 20.0,
          status = MessageStatus.MASKED,
          triggerOfferName = "Tunukiwa Special Offer",
          details = "Masked number (0712***678). Tap Resolve.",
          senderName = "LUCY MUTHONI",
          customerPhone = "0712***678",
          txCode = "BRDG12345",
          timestampMs = now - 5_000L
        )
      )

      // 3. Receiving phone receives Please Call Me (0712345678) and forwards trigger to Host /masked-trigger
      val encPhones = java.net.URLEncoder.encode("0712345678", "UTF-8")
      val encText = java.net.URLEncoder.encode("Please call me. +254712345678", "UTF-8")
      val encSource = java.net.URLEncoder.encode("Please Call Me", "UTF-8")
      val trigConn = java.net.URL(
        "http://127.0.0.1:$port/masked-trigger?deviceId=rx-dev-1&phones=$encPhones&text=$encText&isExplicit=true&source=$encSource&ts=$now"
      ).openConnection() as java.net.HttpURLConnection
      assertEquals(200, trigConn.responseCode)
      val trigBody = trigConn.inputStream.bufferedReader().readText()
      trigConn.disconnect()
      assertTrue(trigBody.contains("\"resolvedCount\":1"))

      // 4. Wait briefly for forwardQueue worker to dispatch full command to receiver's queue, then poll
      var pollPayload = ""
      val pollDeadline = System.currentTimeMillis() + 3000L
      while (System.currentTimeMillis() < pollDeadline) {
        val pollConn = java.net.URL("http://127.0.0.1:$port/poll?deviceId=rx-dev-1&name=B5G&offersVersion=1").openConnection() as java.net.HttpURLConnection
        pollPayload = pollConn.inputStream.bufferedReader().readText()
        pollConn.disconnect()
        if (pollPayload.contains("0712345678")) break
        Thread.sleep(30)
      }

      assertTrue("Expected completed phone in forwarded command: $pollPayload", pollPayload.contains("\"customerPhone\":\"0712345678\""))
      assertTrue("Expected completed fullMessage body: $pollPayload", pollPayload.contains("LUCY MUTHONI 0712345678"))

      val statusDeadline = System.currentTimeMillis() + 1000L
      var resolvedMsg = AppRepository.messages.value.first { it.id == "host_masked_bridge_1" }
      while (resolvedMsg.status == MessageStatus.PENDING && System.currentTimeMillis() < statusDeadline) {
        Thread.sleep(15)
        resolvedMsg = AppRepository.messages.value.first { it.id == "host_masked_bridge_1" }
      }
      assertEquals(MessageStatus.SENT, resolvedMsg.status)
      assertEquals("0712345678", resolvedMsg.customerPhone)
    } finally {
      com.example.network.HotspotBridgeServer.stop()
    }
  }

  @Test
  fun hostQueriesConnectedReceiverContacts_viaPollAndResolveMasked() {
    val ctx = ApplicationProvider.getApplicationContext<Context>()
    AppRepository.init(ctx)
    AppRepository.activateSubscriptionFromSambaza(
      SubscriptionPlanDto(1, "Daily Pass", "24h", 1, 50, false)
    )

    com.example.network.HotspotBridgeServer.stop()
    com.example.network.HotspotBridgeServer.bindContext(ctx)
    com.example.network.HotspotBridgeServer.start(port = 0)
    val deadline = System.currentTimeMillis() + 3000L
    while (!com.example.network.HotspotBridgeServer.isListening && System.currentTimeMillis() < deadline) {
      Thread.sleep(20)
    }
    assertTrue(com.example.network.HotspotBridgeServer.isListening)
    val port = com.example.network.HotspotBridgeServer.boundPort

    try {
      val regConn = java.net.URL("http://127.0.0.1:$port/register?deviceId=rx-dev-2&name=B5G").openConnection() as java.net.HttpURLConnection
      assertEquals(200, regConn.responseCode)
      regConn.inputStream.bufferedReader().readText()
      regConn.disconnect()

      val now = System.currentTimeMillis()
      AppRepository.addMessage(
        MessageItem(
          id = "host_contact_lookup_1",
          sender = "MPESA",
          timestamp = "11:15:00",
          body = "CNT12345 Confirmed. You have received Ksh20.00 from MARY WANJIKU 0712***678 on 17/12/26 at 11:15 AM.",
          amount = 20.0,
          status = MessageStatus.MASKED,
          triggerOfferName = "Tunukiwa Special Offer",
          details = "Masked number (0712***678). Tap Resolve.",
          senderName = "MARY WANJIKU",
          customerPhone = "0712***678",
          txCode = "CNT12345",
          timestampMs = now - 3_000L
        )
      )

      // 1. Receiver polls Host and sees maskedQueries containing host_contact_lookup_1
      val firstPollConn = java.net.URL("http://127.0.0.1:$port/poll?deviceId=rx-dev-2&name=B5G&offersVersion=1").openConnection() as java.net.HttpURLConnection
      val firstPollBody = firstPollConn.inputStream.bufferedReader().readText()
      firstPollConn.disconnect()
      assertTrue("Expected maskedQueries in poll response: $firstPollBody", firstPollBody.contains("host_contact_lookup_1"))
      assertTrue("Expected masked phone in maskedQueries: $firstPollBody", firstPollBody.contains("0712***678"))

      // 2. Receiver resolves contact match and reports via /resolve-masked
      val encPhone = java.net.URLEncoder.encode("0712345678", "UTF-8")
      val encSource = java.net.URLEncoder.encode("Receiver Contacts", "UTF-8")
      val resolveConn = java.net.URL(
        "http://127.0.0.1:$port/resolve-masked?deviceId=rx-dev-2&messageId=host_contact_lookup_1&phone=$encPhone&source=$encSource"
      ).openConnection() as java.net.HttpURLConnection
      assertEquals(200, resolveConn.responseCode)
      val resolveBody = resolveConn.inputStream.bufferedReader().readText()
      resolveConn.disconnect()
      assertTrue("Expected resolved:true in /resolve-masked response: $resolveBody", resolveBody.contains("\"resolved\":true"))

      // 3. Subsequent poll receives full completed ForwardedCommand
      var cmdPollBody = ""
      val cmdDeadline = System.currentTimeMillis() + 3000L
      while (System.currentTimeMillis() < cmdDeadline) {
        val pollConn = java.net.URL("http://127.0.0.1:$port/poll?deviceId=rx-dev-2&name=B5G&offersVersion=1").openConnection() as java.net.HttpURLConnection
        cmdPollBody = pollConn.inputStream.bufferedReader().readText()
        pollConn.disconnect()
        if (cmdPollBody.contains("0712345678")) break
        Thread.sleep(30)
      }
      assertTrue("Expected full customerPhone in command: $cmdPollBody", cmdPollBody.contains("\"customerPhone\":\"0712345678\""))
      assertTrue("Expected completed fullMessage body: $cmdPollBody", cmdPollBody.contains("MARY WANJIKU 0712345678"))
    } finally {
      com.example.network.HotspotBridgeServer.stop()
    }
  }

  @Test
  fun forwarderApp_sambazaConfirmOption_picksConfirmAndSkipsPinPrompts() {
    assertEquals(
      "1",
      com.example.sms.SmsScannerEngine.findSambazaConfirmOption(
        "Transfer Ksh 250 airtime to 0790873635?\n1. Confirm\n2. Cancel"
      )
    )
    assertEquals(
      "1",
      com.example.sms.SmsScannerEngine.findSambazaConfirmOption(
        "Reply 1 to confirm Sambaza of Sh 50 to 0790873635."
      )
    )
    assertEquals(
      null,
      com.example.sms.SmsScannerEngine.findSambazaConfirmOption(
        "Please enter your Sambaza PIN to transfer Ksh 250:"
      )
    )
  }

  @Test
  fun forwarderApp_sambazaPopupAndCarrierSms_activatePendingSubscriptionReliably() =
    kotlinx.coroutines.runBlocking {
      val ctx = ApplicationProvider.getApplicationContext<Context>()
      AppRepository.init(ctx)
      val plan = com.example.data.api.SubscriptionPlanDto(
        id = 2,
        name = "Weekly Pro",
        description = "7 Days Unlimited Orders",
        durationDays = 7,
        airtimePrice = 250,
        isPopular = true
      )

      // 1. Live popup confirmation activates pending subscription and ignores failures
      AppRepository.beginPendingSambazaAttempt(plan, "0790873635")
      assertFalse(
        com.example.sms.SmsScannerEngine.onSambazaPopupTextObserved(
          ctx,
          "Sorry, insufficient airtime balance to transfer Ksh 250."
        )
      )
      assertTrue(
        com.example.sms.SmsScannerEngine.onSambazaPopupTextObserved(
          ctx,
          "Dear Customer, you have successfully transferred Ksh 250.00 to 0790873635."
        )
      )
      assertTrue(AppRepository.hasActiveSubscription())
      assertEquals("Weekly Pro", AppRepository.subscriptionStatus.value.planName)

      // 2. If USSD callback timed out after carrier sent Sambaza, Safaricom 140 confirmation SMS activates it
      val prevInteractive = com.example.sms.SmsScannerEngine.testInteractiveSambazaExecutor
      val prevExpires = AppRepository.subscriptionStatus.value.expiresEpochMs
      try {
        com.example.sms.SmsScannerEngine.testInteractiveSambazaExecutor = { ussd, _, _ ->
          assertEquals("*140*250*0790873635#", ussd)
          // Simulate Safaricom sending 140 confirmation SMS while USSD callback failed/closed
          AppRepository.tryActivateFromSambazaSms(
            sender = "140",
            body = "Confirmed. You have transferred Ksh250.00 airtime to 0790873635.",
            timestampMs = System.currentTimeMillis()
          )
          false to "USSD popup closed"
        }
        val (ok, msg) = com.example.sms.SmsScannerEngine.executeSambazaSubscription(
          context = ctx,
          ussdCode = "*140*250*0790873635#",
          plan = plan,
          adminPhone = "0790873635"
        )
        assertTrue(msg, ok)
        assertTrue(AppRepository.subscriptionStatus.value.expiresEpochMs > prevExpires)
      } finally {
        com.example.sms.SmsScannerEngine.testInteractiveSambazaExecutor = prevInteractive
      }
    }

  @Test
  fun forwarderApp_accessibilityBridge_drainsStaleEventsAndSettlesPreferInputField() =
    kotlinx.coroutines.runBlocking {
      val session = com.example.service.ForwarderUssdAccessibilityBridge.beginInteractiveSession()
      try {
        val now = System.currentTimeMillis()
        session.events.trySend(
          com.example.service.ForwarderUssdAccessibilityBridge.PopupSnapshot(
            text = "Pre-submit old menu",
            hasInputField = true,
            packageName = "com.android.phone",
            timestampMs = now - 500L
          )
        )
        session.drainPendingEvents()

        val submitStart = now
        session.events.trySend(
          com.example.service.ForwarderUssdAccessibilityBridge.PopupSnapshot(
            text = "Stale timestamp snapshot",
            hasInputField = true,
            packageName = "com.android.phone",
            timestampMs = submitStart - 10L
          )
        )
        session.events.trySend(
          com.example.service.ForwarderUssdAccessibilityBridge.PopupSnapshot(
            text = "Transferring...",
            hasInputField = false,
            packageName = "com.android.phone",
            timestampMs = submitStart + 20L
          )
        )
        session.events.trySend(
          com.example.service.ForwarderUssdAccessibilityBridge.PopupSnapshot(
            text = "Reply 1 to confirm Sambaza of Sh 50",
            hasInputField = true,
            packageName = "com.android.phone",
            timestampMs = submitStart + 60L
          )
        )

        val resolved = com.example.service.ForwarderUssdAccessibilityBridge.awaitNextPopup(
          session = session,
          timeoutMs = 3_000L,
          previousText = "Dialing *140#",
          preferInputField = true,
          minTimestampMs = submitStart
        )
        assertTrue(resolved != null)
        assertTrue(resolved!!.hasInputField)
        assertEquals("Reply 1 to confirm Sambaza of Sh 50", resolved.text)
      } finally {
        com.example.service.ForwarderUssdAccessibilityBridge.endInteractiveSession(session)
      }
    }

  @Test
  fun forwarderApp_executeUssdSuspend_requiresAccessibilityAndNeverUsesTelephony() =
    kotlinx.coroutines.runBlocking {
      val ctx = ApplicationProvider.getApplicationContext<Context>()
      AppRepository.init(ctx)
      val prevUssd = SmsScannerEngine.testSambazaUssdExecutor
      val prevInteractive = SmsScannerEngine.testInteractiveSambazaExecutor
      val prevOverride = com.example.service.ForwarderUssdAccessibilityBridge.testAccessibilityEnabledOverride
      try {
        SmsScannerEngine.testSambazaUssdExecutor = null
        SmsScannerEngine.testInteractiveSambazaExecutor = null
        com.example.service.ForwarderUssdAccessibilityBridge.testAccessibilityEnabledOverride = false

        val (ok, msg) = SmsScannerEngine.executeUssdSuspend(ctx, "*140*50*0790873635#", "0790873635", 50)
        assertFalse(ok)
        assertTrue("Expected Accessibility guidance, got: $msg", msg.contains("Accessibility", ignoreCase = true))
      } finally {
        SmsScannerEngine.testSambazaUssdExecutor = prevUssd
        SmsScannerEngine.testInteractiveSambazaExecutor = prevInteractive
        com.example.service.ForwarderUssdAccessibilityBridge.testAccessibilityEnabledOverride = prevOverride
      }
    }

  @Test
  fun hotspotBridgeServer_pollSerializesIsAdvancedFlag() {
    val ctx = ApplicationProvider.getApplicationContext<Context>()
    AppRepository.init(ctx)
    AppRepository.activateSubscriptionFromSambaza(
      SubscriptionPlanDto(1, "Daily Pass", "24h", 1, 50, false)
    )

    com.example.network.HotspotBridgeServer.stop()
    com.example.network.HotspotBridgeServer.bindContext(ctx)
    com.example.network.HotspotBridgeServer.start(port = 0)
    val deadline = System.currentTimeMillis() + 3_000L
    while (!com.example.network.HotspotBridgeServer.isListening && System.currentTimeMillis() < deadline) {
      Thread.sleep(20)
    }
    assertTrue(com.example.network.HotspotBridgeServer.isListening)
    val port = com.example.network.HotspotBridgeServer.boundPort

    try {
      val regConn = java.net.URL("http://127.0.0.1:$port/register?deviceId=rx-adv-1&name=B5G").openConnection() as java.net.HttpURLConnection
      assertEquals(200, regConn.responseCode)
      regConn.inputStream.bufferedReader().readText()
      regConn.disconnect()

      val delivered = com.example.network.HotspotBridgeServer.dispatchCommand(
        com.example.network.ForwardedCommand(
          id = "adv_cmd_1",
          txCode = "ADV123",
          offerName = "Advanced 250MB",
          ussdCommand = "*180# -> 5 -> 2 -> 0712345678 -> 1",
          customerPhone = "0712345678",
          amount = 20.0,
          sender = "ALICE",
          timestampMs = System.currentTimeMillis(),
          fullMessage = "ADV123 Confirmed. Ksh20.00 received from ALICE 0712345678",
          isAdvanced = true
        )
      )
      assertTrue("Expected at least 1 delivered device, got $delivered", delivered >= 1)

      val pollConn = java.net.URL("http://127.0.0.1:$port/poll?deviceId=rx-adv-1&name=B5G&offersVersion=1").openConnection() as java.net.HttpURLConnection
      val pollBody = pollConn.inputStream.bufferedReader().readText()
      pollConn.disconnect()
      assertTrue("Expected isAdvanced:true in poll JSON: $pollBody", pollBody.contains("\"isAdvanced\":true"))
    } finally {
      com.example.network.HotspotBridgeServer.removeDevice("rx-adv-1")
      com.example.network.HotspotBridgeServer.stop()
    }
  }

  @Test
  fun hotspotBridgeServer_twoWayOfferSync_createsEditsDeletesAndBroadcastsToPeers() {
    val ctx = ApplicationProvider.getApplicationContext<Context>()
    AppRepository.init(ctx)
    AppRepository.activateSubscriptionFromSambaza(
      SubscriptionPlanDto(1, "Daily Pass", "24h", 1, 50, false)
    )

    com.example.network.HotspotBridgeServer.stop()
    com.example.network.HotspotBridgeServer.bindContext(ctx)
    com.example.network.HotspotBridgeServer.start(port = 0)
    val deadline = System.currentTimeMillis() + 3_000L
    while (!com.example.network.HotspotBridgeServer.isListening && System.currentTimeMillis() < deadline) {
      Thread.sleep(20)
    }
    assertTrue(com.example.network.HotspotBridgeServer.isListening)
    val port = com.example.network.HotspotBridgeServer.boundPort

    fun postOfferSync(deviceId: String, jsonBody: String): org.json.JSONObject {
      val conn = java.net.URL("http://127.0.0.1:$port/offer-sync?deviceId=$deviceId")
        .openConnection() as java.net.HttpURLConnection
      conn.requestMethod = "POST"
      conn.doOutput = true
      conn.setRequestProperty("Content-Type", "application/json; charset=utf-8")
      val bytes = jsonBody.toByteArray(Charsets.UTF_8)
      conn.setFixedLengthStreamingMode(bytes.size)
      conn.outputStream.use { it.write(bytes) }
      assertEquals(200, conn.responseCode)
      val respText = conn.inputStream.bufferedReader().readText()
      conn.disconnect()
      return org.json.JSONObject(respText)
    }

    try {
      // Register two receivers: rx-sync-a (mutator) and rx-sync-b (peer observer)
      (java.net.URL("http://127.0.0.1:$port/register?deviceId=rx-sync-a&name=RxA").openConnection() as java.net.HttpURLConnection).apply {
        assertEquals(200, responseCode)
        inputStream.bufferedReader().readText()
        disconnect()
      }
      val regB = (java.net.URL("http://127.0.0.1:$port/register?deviceId=rx-sync-b&name=RxB").openConnection() as java.net.HttpURLConnection).let { conn ->
        assertEquals(200, conn.responseCode)
        val txt = conn.inputStream.bufferedReader().readText()
        conn.disconnect()
        org.json.JSONObject(txt)
      }
      val initialRev = regB.getLong("offersVersion")

      // 1. Restrict rx-sync-a routing to MINUTES only, then create a DATA offer from rx-sync-a -> must stay visible to rx-sync-a
      AppRepository.setDeviceRouting(
        "rx-sync-a",
        com.example.model.DeviceRoutingConfig(
          forwardAll = false,
          selectedCategories = listOf(com.example.model.OfferCategory.MINUTES)
        )
      )
      val createResp = postOfferSync(
        "rx-sync-a",
        """
        {
          "deviceId": "rx-sync-a",
          "upserts": [
            {"id": "sync_rx_99", "name": "500MB Rx Created", "category": "DATA", "triggerAmount": 49.0, "ussdCode": "*180*5*9*BH#", "isAdvanced": true}
          ],
          "deletes": []
        }
        """.trimIndent()
      )
      assertTrue(createResp.getBoolean("ok"))
      assertTrue(createResp.getLong("offersVersion") > initialRev)
      assertTrue(AppRepository.offers.value.any { it.id == "sync_rx_99" && it.name == "500MB Rx Created" })
      assertTrue(createResp.getJSONArray("offers").toString().contains("sync_rx_99"))

      // Peer rx-sync-b polling with old offersVersion receives the created offer immediately
      val pollBAfterCreate = (java.net.URL("http://127.0.0.1:$port/poll?deviceId=rx-sync-b&name=RxB&offersVersion=$initialRev")
        .openConnection() as java.net.HttpURLConnection).let { conn ->
        val txt = conn.inputStream.bufferedReader().readText()
        conn.disconnect()
        org.json.JSONObject(txt)
      }
      assertTrue(pollBAfterCreate.getBoolean("offersUpdated"))
      assertTrue(pollBAfterCreate.getJSONArray("offers").toString().contains("500MB Rx Created"))
      val revAfterCreate = pollBAfterCreate.getLong("offersVersion")

      // 2. Edit from rx-sync-a updates Forwarder and broadcasts to rx-sync-b
      val editResp = postOfferSync(
        "rx-sync-a",
        """
        {
          "deviceId": "rx-sync-a",
          "upserts": [
            {"id": "sync_rx_99", "name": "500MB Rx Edited", "category": "DATA", "triggerAmount": 55.0, "ussdCode": "*180*5*9*BH#", "isAdvanced": false}
          ],
          "deletes": []
        }
        """.trimIndent()
      )
      assertTrue(editResp.getBoolean("ok"))
      val edited = AppRepository.offers.value.first { it.id == "sync_rx_99" }
      assertEquals("500MB Rx Edited", edited.name)
      assertEquals(55.0, edited.triggerAmount, 0.01)

      val pollBAfterEdit = (java.net.URL("http://127.0.0.1:$port/poll?deviceId=rx-sync-b&name=RxB&offersVersion=$revAfterCreate")
        .openConnection() as java.net.HttpURLConnection).let { conn ->
        val txt = conn.inputStream.bufferedReader().readText()
        conn.disconnect()
        org.json.JSONObject(txt)
      }
      assertTrue(pollBAfterEdit.getBoolean("offersUpdated"))
      assertTrue(pollBAfterEdit.getJSONArray("offers").toString().contains("500MB Rx Edited"))

      // 3. Delete from rx-sync-a removes offer from Forwarder & cleans explicit routing
      val deleteResp = postOfferSync(
        "rx-sync-a",
        """
        {
          "deviceId": "rx-sync-a",
          "upserts": [],
          "deletes": ["sync_rx_99"]
        }
        """.trimIndent()
      )
      assertTrue(deleteResp.getBoolean("ok"))
      assertFalse(AppRepository.offers.value.any { it.id == "sync_rx_99" })
      assertFalse(AppRepository.getRoutingForDevice("rx-sync-a").selectedOfferIds.contains("sync_rx_99"))
    } finally {
      AppRepository.deleteOffer("sync_rx_99")
      com.example.network.HotspotBridgeServer.removeDevice("rx-sync-a")
      com.example.network.HotspotBridgeServer.removeDevice("rx-sync-b")
      com.example.network.HotspotBridgeServer.stop()
    }
  }

  @Test
  fun realtimeConnectionStatus_disconnectEndpointAndFastTimeoutUpdateImmediately() {
    val ctx = ApplicationProvider.getApplicationContext<Context>()
    AppRepository.init(ctx)
    val port = 18099
    com.example.network.HotspotBridgeServer.bindContext(ctx)
    com.example.network.HotspotBridgeServer.start(port = port)
    val deadline = System.currentTimeMillis() + 3_000L
    while (!com.example.network.HotspotBridgeServer.isListening && System.currentTimeMillis() < deadline) {
      Thread.sleep(20)
    }

    try {
      // 1. Register two devices
      listOf("rx-live-1", "rx-live-2").forEach { id ->
        val regConn = java.net.URL("http://127.0.0.1:$port/register?deviceId=$id&name=$id")
          .openConnection() as java.net.HttpURLConnection
        val txt = regConn.inputStream.bufferedReader().readText()
        regConn.disconnect()
        assertTrue(org.json.JSONObject(txt).getBoolean("ok"))
      }
      assertTrue(AppRepository.connectedDevices.value.first { it.id == "rx-live-1" }.isConnected)
      assertTrue(AppRepository.connectedDevices.value.first { it.id == "rx-live-2" }.isConnected)

      // 2. Immediate /disconnect marks rx-live-1 offline instantaneously
      val discConn = java.net.URL("http://127.0.0.1:$port/disconnect?deviceId=rx-live-1")
        .openConnection() as java.net.HttpURLConnection
      val discJson = org.json.JSONObject(discConn.inputStream.bufferedReader().readText())
      discConn.disconnect()
      assertTrue(discJson.getBoolean("ok"))
      assertFalse(AppRepository.connectedDevices.value.first { it.id == "rx-live-1" }.isConnected)
      assertTrue(AppRepository.connectedDevices.value.first { it.id == "rx-live-2" }.isConnected)

      // 3. Stale heartbeat past HEARTBEAT_TIMEOUT_MS (3.5s) expires rx-live-2 immediately
      val baseNow = System.currentTimeMillis()
      com.example.network.HotspotBridgeServer.recordDeviceHeartbeatForTest("rx-live-2", baseNow)
      assertTrue(
        com.example.network.HotspotBridgeServer.evaluateDeviceTimeouts(baseNow + 2_000L).isEmpty()
      )
      assertTrue(AppRepository.connectedDevices.value.first { it.id == "rx-live-2" }.isConnected)

      val expired = com.example.network.HotspotBridgeServer.evaluateDeviceTimeouts(
        baseNow + com.example.network.HotspotBridgeServer.HEARTBEAT_TIMEOUT_MS + 100L
      )
      assertTrue("rx-live-2" in expired)
      assertFalse(AppRepository.connectedDevices.value.first { it.id == "rx-live-2" }.isConnected)
    } finally {
      com.example.network.HotspotBridgeServer.removeDevice("rx-live-1")
      com.example.network.HotspotBridgeServer.removeDevice("rx-live-2")
      AppRepository.deleteDevice("rx-live-1")
      AppRepository.deleteDevice("rx-live-2")
      com.example.network.HotspotBridgeServer.stop()
    }
  }

  @Test
  fun loginConnectionErrors_showConnectionErrorWhenOfflineOrUnreachable() =
    kotlinx.coroutines.runBlocking {
      val ctx = ApplicationProvider.getApplicationContext<Context>()
      AppRepository.init(ctx)

      assertTrue(
        AppRepository.formatLoginException(java.net.UnknownHostException("no dns"))
          .contains("Connection error", ignoreCase = true)
      )
      assertTrue(
        AppRepository.formatLoginException(java.net.SocketTimeoutException("timeout"))
          .contains("Connection error", ignoreCase = true)
      )
      assertTrue(
        AppRepository.formatLoginHttpError(502, "Bad Gateway")
          .contains("Connection error", ignoreCase = true)
      )
      assertTrue(
        AppRepository.formatLoginHttpError(401, null)
          .contains("Wrong phone number or password", ignoreCase = true)
      )

      val cm = ctx.getSystemService(Context.CONNECTIVITY_SERVICE) as android.net.ConnectivityManager
      org.robolectric.Shadows.shadowOf(cm).setActiveNetworkInfo(null)
      val ok = AppRepository.login("0712000000", "secret")
      assertFalse(ok)
      assertTrue(
        "Expected connection error, got: ${AppRepository.authMessage.value}",
        AppRepository.authMessage.value.orEmpty().contains("Connection error", ignoreCase = true)
      )
    }
}
