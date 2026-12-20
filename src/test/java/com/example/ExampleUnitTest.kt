package com.example

import com.example.model.AppSettings
import com.example.sms.SmsScannerEngine
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ExampleUnitTest {
  @Test
  fun defaultSettings_enableMpesaTillAndPaybillAndAutoFeatures() {
    val defaults = AppSettings()
    assertTrue(defaults.processMpesa)
    assertTrue(defaults.processTill)
    assertTrue(defaults.processPaybill)
    assertTrue(defaults.autoSaveContacts)
    assertTrue(defaults.autoMatchMaskedViaCallsAndSms)
  }

  @Test
  fun parseMpesa_standardPersonalPayment() {
    val sms = "TGL4ABC123 Confirmed.You have received Ksh50.00 from JOHN DOE 0712345678 on 16/12/26 at 10:30 AM. New M-PESA balance is Ksh1,500.00. Separate personal and business funds through Pochi la Biashara on *334#."
    val parsed = SmsScannerEngine.parseMpesaPayment("MPESA", sms)
    assertNotNull(parsed)
    assertEquals("TGL4ABC123", parsed!!.txCode)
    assertEquals(50.0, parsed.amount, 0.01)
    assertEquals("JOHN DOE", parsed.senderName)
    assertEquals("0712345678", parsed.phone)
    assertFalse(parsed.isMasked)
    assertFalse(parsed.isTill)
    assertFalse(parsed.isPaybill)
  }

  @Test
  fun parseMpesa_maskedPhoneVariants() {
    val smsStar = "UA12BC3456 Confirmed. You have received Ksh100.00 from JANE WANJIKU 0712***678 on 16/12/26 at 10:30 AM."
    val parsedStar = SmsScannerEngine.parseMpesaPayment("MPESA", smsStar)
    assertNotNull(parsedStar)
    assertTrue(parsedStar!!.isMasked)
    assertEquals("0712***678", parsedStar.phone)

    val smsX = "UA12BC3457 Confirmed. You have received Ksh20.00 from PETER KAMAU 0712XXX678 on 16/12/26 at 10:30 AM."
    val parsedX = SmsScannerEngine.parseMpesaPayment("MPESA", smsX)
    assertNotNull(parsedX)
    assertTrue(parsedX!!.isMasked)
    assertEquals("0712***678", parsedX.phone)
  }

  @Test
  fun parseMpesa_withoutPhoneNumber_stillCapturedAsMasked() {
    val sms = "UA12BC3458 Confirmed. You have received Ksh50.00 from JOHN DOE on 16/12/26 at 10:30 AM. New M-PESA balance is Ksh500.00."
    val parsed = SmsScannerEngine.parseMpesaPayment("MPESA", sms)
    assertNotNull(parsed)
    assertTrue(parsed!!.isMasked)
    assertEquals("", parsed.phone)
    assertEquals("JOHN DOE", parsed.senderName)
  }

  @Test
  fun parseMpesa_tillAndPaybill_andIgnoresOutgoing() {
    val tillSms = "UA12BC3459 Confirmed. on 16/12/26 at 10:30 AM. You have received Ksh50.00 from JOHN DOE 0712345678. New Business balance is Ksh250.00."
    val parsedTill = SmsScannerEngine.parseMpesaPayment("MPESA", tillSms)
    assertNotNull(parsedTill)
    assertTrue(parsedTill!!.isTill)
    assertFalse(parsedTill.isPaybill)

    val paybillSms = "UA12BC3460 Confirmed. on 16/12/26 at 10:30 AM. You have received Ksh50.00 from JOHN DOE 254712345678 for account 12345. New Business balance is Ksh250.00."
    val parsedPaybill = SmsScannerEngine.parseMpesaPayment("MPESA", paybillSms)
    assertNotNull(parsedPaybill)
    assertTrue(parsedPaybill!!.isPaybill)
    assertEquals("0712345678", parsedPaybill.phone)

    val sentSms = "UA12BC3461 Confirmed. Ksh50.00 sent to JOHN DOE 0712345678 on 16/12/26 at 10:30 AM."
    assertNull(SmsScannerEngine.parseMpesaPayment("MPESA", sentSms))
  }

  @Test
  fun unmaskContactAndFillFullMessage_handles254AndStarAndXAndNoPhone() {
    val contacts = listOf(
      "Alice Wambui" to "+254 711 111 678",
      "John" to "+254 712 345 678",
      "Mary Njeri" to "0722987654"
    )

    val resolved254 = SmsScannerEngine.matchMaskedContact(contacts, "2547******78", "JOHN DOE")
    assertEquals("0712345678", resolved254)

    val resolved0712 = SmsScannerEngine.matchMaskedContact(contacts, "0712***678", "JOHN DOE")
    assertEquals("0712345678", resolved0712)

    val bodyStar = "UA12BC3456 Confirmed. You have received Ksh50.00 from JOHN DOE 0712***678 on 16/12/26 at 10:30 AM."
    assertEquals(
      "UA12BC3456 Confirmed. You have received Ksh50.00 from JOHN DOE 0712345678 on 16/12/26 at 10:30 AM.",
      SmsScannerEngine.fillFullPhoneInMessageBody(bodyStar, "0712345678", "JOHN DOE")
    )

    val body254Mask = "UA12BC3456 Confirmed. You have received Ksh50.00 from JOHN DOE 2547******78 on 16/12/26 at 10:30 AM."
    assertEquals(
      "UA12BC3456 Confirmed. You have received Ksh50.00 from JOHN DOE 0712345678 on 16/12/26 at 10:30 AM.",
      SmsScannerEngine.fillFullPhoneInMessageBody(body254Mask, "0712345678", "JOHN DOE")
    )

    val bodyNoPhone = "UA12BC3458 Confirmed. You have received Ksh50.00 from JOHN DOE on 16/12/26 at 10:30 AM."
    assertEquals(
      "UA12BC3458 Confirmed. You have received Ksh50.00 from JOHN DOE 0712345678 on 16/12/26 at 10:30 AM.",
      SmsScannerEngine.fillFullPhoneInMessageBody(bodyNoPhone, "0712345678", "JOHN DOE")
    )
  }

  @Test
  fun triggerExtractionAndMaskedMatching_handlesPleaseCallMeReverseCallAndText() {
    assertEquals(
      listOf("0712345678"),
      SmsScannerEngine.extractKenyanPhonesFromTrigger("PleaseCallMe", "Please call me. +254 712 345 678. Thank you.")
    )
    assertEquals(
      listOf("0110223344"),
      SmsScannerEngine.extractKenyanPhonesFromTrigger("Safaricom", "0110223344 wants to make a reverse call to you.")
    )
    assertEquals(
      listOf("0722987654"),
      SmsScannerEngine.extractKenyanPhonesFromTrigger("+254722987654", "Nimetuma 20")
    )

    assertTrue(SmsScannerEngine.matchMaskedPattern("0712***678", "0712345678"))
    assertTrue(SmsScannerEngine.matchMaskedPattern("2547******78", "+254712345678"))
    assertFalse(SmsScannerEngine.matchMaskedPattern("0799***111", "0712345678"))

    val now = 1_735_000_000_000L
    val candidates = listOf(
      SmsScannerEngine.MaskedCandidate("m1", "0799***111", "ALICE", "TX1", now - 20_000L),
      SmsScannerEngine.MaskedCandidate("m2", "0712***678", "JOHN DOE", "TX2", now - 10_000L),
      SmsScannerEngine.MaskedCandidate("m3", "", "MARY NJERI", "TX3", now - 5_000L)
    )
    val patternMatches = SmsScannerEngine.matchMaskedEntriesWithTrigger(
      candidates = candidates,
      triggerPhones = listOf("0712345678"),
      triggerText = "Please call me. 0712345678",
      isExplicitCallOrCallback = true,
      triggerTimeMs = now
    )
    assertEquals(listOf("m2" to "0712345678"), patternMatches)

    val unnumberedMatches = SmsScannerEngine.matchMaskedEntriesWithTrigger(
      candidates = candidates,
      triggerPhones = listOf("0722987654"),
      triggerText = "Reverse call from 0722987654",
      isExplicitCallOrCallback = true,
      triggerTimeMs = now
    )
    assertEquals(listOf("m3" to "0722987654"), unnumberedMatches)
  }

  @Test
  fun updatesPhpParser_targetsForwarderOnlyAndComparesVersions() {
    val receiverOnlyJson = """
      {"success":true,"app_type":"receiver","version_code":2,"version_name":"2.0","download_url":"https://nethub.world/bingwa/receiver-v2.apk"}
    """.trimIndent()
    assertNull(
      com.example.data.AppUpdateChecker.parseUpdateResponse(
        rawJson = receiverOnlyJson,
        expectedApp = "forwarder",
        currentVersionCode = 1,
        currentVersionName = "1.0"
      )
    )

    val keyedJson = """
      {
        "receiver": {"version_code": 2, "version_name": "2.0", "download_url": "/bingwa/rec-v2.apk"},
        "forwarder": {"version_code": 2, "version_name": "2.0", "download_url": "/bingwa/fwd-v2.apk", "release_notes": "Forwarder v2"}
      }
    """.trimIndent()
    val parsedForwarder = com.example.data.AppUpdateChecker.parseUpdateResponse(
      rawJson = keyedJson,
      expectedApp = "forwarder",
      currentVersionCode = 1,
      currentVersionName = "1.0"
    )
    assertNotNull(parsedForwarder)
    assertEquals(2, parsedForwarder?.versionCode)
    assertEquals("2.0", parsedForwarder?.versionName)
    assertEquals("https://nethub.world/bingwa/fwd-v2.apk", parsedForwarder?.downloadUrl)
  }

  @Test
  fun messageSearch_matchesMpesaRefAndNormalizedPhone() {
    val msg = com.example.model.MessageItem(
      id = "m1",
      sender = "MPESA",
      timestamp = "14:35",
      body = "ULH7370VEN Confirmed. You have received Ksh18.00 from ABDULLAHI MOGA 254711690686",
      amount = 18.0,
      status = com.example.model.MessageStatus.SENT,
      triggerOfferName = "350 flex mins",
      details = "Forwarded",
      senderName = "ABDULLAHI MOGA",
      customerPhone = "0711690686",
      txCode = "ULH7370VEN"
    )
    assertTrue(com.example.data.AppRepository.matchesMessageSearch(msg, "ulh7370ven"))
    assertTrue(com.example.data.AppRepository.matchesMessageSearch(msg, "0711690686"))
    assertTrue(com.example.data.AppRepository.matchesMessageSearch(msg, "+254711690686"))
    assertTrue(com.example.data.AppRepository.matchesMessageSearch(msg, "254711690686"))
    assertFalse(com.example.data.AppRepository.matchesMessageSearch(msg, "ZZZ999999"))
  }

  @Test
  fun fontOptions_resolveDefaultsAndCustomFonts() {
    assertEquals("System", AppSettings().appFont)
    assertEquals(6, com.example.ui.theme.AppFontOptions.size)
    assertEquals(
      androidx.compose.ui.text.font.FontFamily.Default,
      com.example.ui.theme.resolveAppFontFamily("System")
    )
    assertEquals(
      com.example.ui.theme.SpaceGroteskFontFamily,
      com.example.ui.theme.resolveAppFontFamily("Space Grotesk")
    )
  }

  @Test
  fun disconnectAlarm_detectsDisconnectedDevicesAndRespectsToggle() {
    assertFalse(AppSettings().disconnectAlarmEnabled)

    val dev1 = com.example.model.ConnectedDevice("d1", "Tecno Spark", true, "Ready", 2, "192.168.43.2")
    val dev2 = com.example.model.ConnectedDevice("d2", "Redmi Note", true, "Ready", 5, "192.168.43.3")
    val prev = listOf(dev1, dev2)
    val currOneDropped = listOf(dev1.copy(isConnected = false), dev2)

    val dropped = com.example.network.DisconnectAlarmManager.detectNewlyDisconnectedDevices(prev, currOneDropped)
    assertEquals(1, dropped.size)
    assertEquals("Tecno Spark", dropped.first().name)

    com.example.network.DisconnectAlarmManager.stopAlarm(null)
    com.example.network.DisconnectAlarmManager.onDevicesUpdated(null, prev, currOneDropped, alarmEnabled = false)
    assertNull(com.example.network.DisconnectAlarmManager.activeAlarmMessage.value)

    com.example.network.DisconnectAlarmManager.onDevicesUpdated(null, prev, currOneDropped, alarmEnabled = true)
    assertNotNull(com.example.network.DisconnectAlarmManager.activeAlarmMessage.value)
    assertTrue(com.example.network.DisconnectAlarmManager.activeAlarmMessage.value!!.contains("Tecno Spark"))
    com.example.network.DisconnectAlarmManager.stopAlarm(null)
  }

  @Test
  fun hotspotBridgeServer_buildsWifiAndB5gQrPayloadsWithHostIps() {
    val wifiPayload = com.example.network.HotspotBridgeServer.buildQrPayload(
      ssid = "MyHotspot",
      password = "pass;123",
      primaryHostIp = "192.168.149.1",
      allHostIps = listOf("192.168.149.1", "192.168.1.50"),
      port = 8080
    )
    assertTrue(wifiPayload.startsWith("WIFI:T:WPA;S:MyHotspot;P:pass\\;123;"))
    assertTrue(wifiPayload.contains("H:192.168.149.1;"))
    assertTrue(wifiPayload.contains("PORT:8080;"))
    assertTrue(wifiPayload.contains("IPS:192.168.149.1,192.168.1.50;"))

    val directPayload = com.example.network.HotspotBridgeServer.buildQrPayload(
      ssid = "",
      password = "",
      primaryHostIp = "192.168.43.1",
      allHostIps = listOf("192.168.43.1", "192.168.0.22"),
      port = 8080
    )
    assertTrue(directPayload.startsWith("B5G://connect?"))
    assertTrue(directPayload.contains("host=192.168.43.1"))
    assertTrue(directPayload.contains("port=8080"))
  }
}
