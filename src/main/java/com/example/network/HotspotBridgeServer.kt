package com.example.network

import android.content.Context
import com.example.data.AppRepository
import com.example.model.ConnectedDevice
import com.example.model.MessageStatus
import com.example.model.OfferCategory
import com.example.model.OfferItem
import com.example.sms.SmsScannerEngine
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.Inet4Address
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.Socket
import java.net.URLEncoder
import java.util.Collections
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.atomic.AtomicLong

data class ForwardedCommand(
  val id: String,
  val txCode: String,
  val offerName: String,
  val ussdCommand: String,
  val customerPhone: String,
  val amount: Double,
  val sender: String,
  val timestampMs: Long,
  val offerId: String? = null,
  val offerCategory: OfferCategory? = null,
  val fullMessage: String = "",
  val isAdvanced: Boolean = false
)

data class HostIpCandidate(
  val ip: String,
  val interfaceName: String,
  val label: String,
  val isHotspotLikely: Boolean
)

object HotspotBridgeServer {
  private const val PORT = 8080
  internal const val HEARTBEAT_TIMEOUT_MS = 3_500L
  private const val HEARTBEAT_SWEEP_MS = 500L
  private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
  private var serverJob: Job? = null
  private var heartbeatJob: Job? = null
  private var serverSocket: ServerSocket? = null

  private val deviceQueues = ConcurrentHashMap<String, ConcurrentLinkedQueue<ForwardedCommand>>()
  private val deviceForwardedCounts = ConcurrentHashMap<String, Int>()
  private val deviceNames = ConcurrentHashMap<String, String>()
  private val deviceAddresses = ConcurrentHashMap<String, String>()
  private val deviceSyncedVersion = ConcurrentHashMap<String, Long>()
  private val deviceLastSeen = ConcurrentHashMap<String, Long>()
  private val deletedDeviceIds = ConcurrentHashMap.newKeySet<String>()
  private val offersRevision = AtomicLong(1L)

  @Volatile
  private var appContext: Context? = null

  @Volatile
  var isListening: Boolean = false
    private set

  @Volatile
  var boundPort: Int = PORT
    private set

  fun bindContext(context: Context) {
    appContext = context.applicationContext
  }

  fun notifyOffersOrRoutingChanged() {
    offersRevision.incrementAndGet()
  }

  fun removeDevice(deviceId: String) {
    deletedDeviceIds.add(deviceId)
    deviceQueues.remove(deviceId)
    deviceForwardedCounts.remove(deviceId)
    deviceNames.remove(deviceId)
    deviceAddresses.remove(deviceId)
    deviceSyncedVersion.remove(deviceId)
    deviceLastSeen.remove(deviceId)
    offersRevision.incrementAndGet()
  }

  fun connectedCount(): Int = AppRepository.connectedDevices.value.count { it.isConnected }

  fun detectHostIpCandidates(): List<HostIpCandidate> {
    val candidates = mutableListOf<HostIpCandidate>()
    try {
      val interfaces = NetworkInterface.getNetworkInterfaces() ?: return emptyList()
      for (iface in Collections.list(interfaces)) {
        if (!iface.isUp || iface.isLoopback || iface.isVirtual) continue
        val name = iface.name.orEmpty().lowercase()
        // Never advertise cellular carrier WAN interfaces or VPN tunnels
        if (name.startsWith("rmnet") ||
          name.startsWith("ccmni") ||
          name.startsWith("pdp") ||
          name.startsWith("wwan") ||
          name.startsWith("v4-rmnet") ||
          name.startsWith("tun") ||
          name.startsWith("ppp") ||
          name.startsWith("dummy")
        ) {
          continue
        }
        for (addr in Collections.list(iface.inetAddresses)) {
          if (addr is Inet4Address && !addr.isLoopbackAddress && addr.isSiteLocalAddress) {
            val ip = addr.hostAddress ?: continue
            val isHotspot = name.startsWith("ap") ||
              name.startsWith("swlan") ||
              name.startsWith("softap") ||
              name.startsWith("rndis") ||
              name.startsWith("tether") ||
              name.startsWith("usb") ||
              name == "wlan1" ||
              name == "wlan2" ||
              ip.startsWith("192.168.43.") ||
              ip.startsWith("192.168.137.")
            val label = when {
              isHotspot -> "Hotspot ($name)"
              name.startsWith("wlan") -> "Wi-Fi ($name)"
              name.startsWith("eth") -> "Ethernet ($name)"
              else -> "LAN ($name)"
            }
            candidates.add(
              HostIpCandidate(
                ip = ip,
                interfaceName = name,
                label = label,
                isHotspotLikely = isHotspot
              )
            )
          }
        }
      }
    } catch (_: Exception) {}
    return candidates
      .distinctBy { it.ip }
      .sortedWith(
        compareByDescending<HostIpCandidate> { it.isHotspotLikely }
          .thenByDescending { it.interfaceName.startsWith("wlan") }
          .thenByDescending { it.ip.endsWith(".1") }
          .thenBy { it.ip }
      )
  }

  private fun escapeWifiField(value: String): String {
    return value
      .replace("\\", "\\\\")
      .replace(";", "\\;")
      .replace(",", "\\,")
      .replace(":", "\\:")
  }

  fun buildQrPayload(
    ssid: String,
    password: String,
    primaryHostIp: String?,
    allHostIps: List<String>,
    port: Int = PORT
  ): String {
    val cleanSsid = ssid.trim()
    val cleanPass = password.trim()
    val cleanPrimary = primaryHostIp?.trim()?.takeIf { it.isNotBlank() }
    val ips = (listOfNotNull(cleanPrimary) + allHostIps.map { it.trim() }.filter { it.isNotBlank() })
      .distinct()
    val effectivePrimary = cleanPrimary ?: ips.firstOrNull()
    return if (cleanSsid.isNotBlank()) {
      buildString {
        append("WIFI:T:")
        append(if (cleanPass.isNotBlank()) "WPA" else "nopass")
        append(";S:")
        append(escapeWifiField(cleanSsid))
        append(";")
        if (cleanPass.isNotBlank()) {
          append("P:")
          append(escapeWifiField(cleanPass))
          append(";")
        }
        if (!effectivePrimary.isNullOrBlank()) {
          append("H:")
          append(effectivePrimary)
          append(";")
        }
        append("PORT:")
        append(port)
        append(";")
        if (ips.isNotEmpty()) {
          append("IPS:")
          append(ips.joinToString(","))
          append(";")
        }
        append(";")
      }
    } else {
      val hostParam = URLEncoder.encode(effectivePrimary.orEmpty(), "UTF-8")
      val ipsParam = URLEncoder.encode(ips.joinToString(","), "UTF-8")
      "B5G://connect?host=$hostParam&port=$port&ips=$ipsParam"
    }
  }

  fun start(port: Int = PORT) {
    if (serverJob?.isActive == true) return
    serverJob = scope.launch {
      try {
        val ss = ServerSocket().apply {
          reuseAddress = true
          bind(InetSocketAddress(port))
        }
        serverSocket = ss
        boundPort = ss.localPort
        isListening = true
        while (isActive && !ss.isClosed) {
          val client = try {
            ss.accept()
          } catch (_: Exception) {
            break
          }
          launch { handleClient(client) }
        }
      } catch (_: Exception) {
        isListening = false
      }
    }
    if (heartbeatJob?.isActive != true) {
      heartbeatJob = scope.launch {
        while (isActive) {
          delay(HEARTBEAT_SWEEP_MS)
          evaluateDeviceTimeouts()
        }
      }
    }
  }

  internal fun evaluateDeviceTimeouts(nowMs: Long = System.currentTimeMillis()): List<String> {
    val expired = mutableListOf<String>()
    deviceLastSeen.forEach { (id, lastSeen) ->
      if (nowMs - lastSeen > HEARTBEAT_TIMEOUT_MS) {
        if (deviceLastSeen.remove(id, lastSeen)) {
          expired.add(id)
          AppRepository.setDeviceConnectionStatus(id, false)
        }
      }
    }
    return expired
  }

  internal fun handleDisconnect(deviceId: String): String {
    val cleanId = deviceId.trim()
    if (cleanId.isNotEmpty()) {
      deviceLastSeen.remove(cleanId)
      AppRepository.setDeviceConnectionStatus(cleanId, false)
    }
    return JSONObject().apply {
      put("ok", true)
      put("deviceId", cleanId)
      put("isConnected", false)
    }.toString()
  }

  internal fun recordDeviceHeartbeatForTest(deviceId: String, lastSeenMs: Long) {
    deviceLastSeen[deviceId] = lastSeenMs
  }

  fun stop() {
    isListening = false
    heartbeatJob?.cancel()
    heartbeatJob = null
    try {
      serverSocket?.close()
    } catch (_: Exception) {}
    serverSocket = null
    serverJob?.cancel()
    serverJob = null
    AppRepository.markAllDevicesDisconnected()
  }

  /**
   * Immediately queues a command ONLY to connected hotspot devices whose offer/category routing matches.
   * Returns the number of matching connected devices that received it.
   */
  fun dispatchCommand(command: ForwardedCommand): Int {
    if (!AppRepository.hasActiveSubscription()) return 0
    val activeIds = deviceQueues.keys.toList()
    if (activeIds.isEmpty()) return 0
    var delivered = 0
    for (id in activeIds) {
      if (!AppRepository.doesDeviceAcceptCommand(id, command.offerId, command.offerCategory)) {
        continue
      }
      deviceQueues[id]?.add(command)
      delivered++
      val newCount = (deviceForwardedCounts[id] ?: 0) + 1
      deviceForwardedCounts[id] = newCount
      val name = deviceNames[id] ?: "Hotspot Device"
      AppRepository.upsertConnectedDevice(
        ConnectedDevice(
          id = id,
          name = name,
          isConnected = true,
          forwardedSummary = "Last: ${command.offerName} • $newCount forwarded",
          totalForwarded = newCount,
          address = deviceAddresses[id] ?: ""
        )
      )
    }
    return delivered
  }

  private data class ParsedHttpRequest(
    val method: String,
    val pathWithQuery: String,
    val body: String
  )

  private fun readHttpRequest(input: java.io.InputStream): ParsedHttpRequest? {
    val maxHeaderBytes = 32 * 1024
    val maxBodyBytes = 1024 * 1024
    val headerBuf = java.io.ByteArrayOutputStream()
    var matchedEnd = 0
    while (headerBuf.size() < maxHeaderBytes) {
      val b = input.read()
      if (b == -1) return null
      headerBuf.write(b)
      matchedEnd = when {
        matchedEnd == 0 && b == '\r'.code -> 1
        matchedEnd == 1 && b == '\n'.code -> 2
        matchedEnd == 2 && b == '\r'.code -> 3
        matchedEnd == 3 && b == '\n'.code -> 4
        matchedEnd == 2 && b == '\n'.code -> 4
        matchedEnd == 0 && b == '\n'.code -> 2
        else -> if (b == '\r'.code) 1 else 0
      }
      if (matchedEnd == 4) break
    }
    val headerText = headerBuf.toString(Charsets.ISO_8859_1.name())
    val lines = headerText.split(Regex("\r?\n"))
    val requestLine = lines.firstOrNull()?.trim().orEmpty()
    if (requestLine.isEmpty()) return null
    val parts = requestLine.split(" ")
    val method = parts.getOrNull(0)?.uppercase() ?: "GET"
    val pathWithQuery = parts.getOrNull(1) ?: "/"

    var contentLength = 0
    for (i in 1 until lines.size) {
      val hdr = lines[i]
      if (hdr.isBlank()) break
      val colon = hdr.indexOf(':')
      if (colon > 0) {
        val name = hdr.substring(0, colon).trim()
        if (name.equals("Content-Length", ignoreCase = true)) {
          contentLength = hdr.substring(colon + 1).trim().toIntOrNull()?.coerceIn(0, maxBodyBytes) ?: 0
        }
      }
    }

    val bodyBytes = if (contentLength > 0) {
      val buf = ByteArray(contentLength)
      var readTotal = 0
      while (readTotal < contentLength) {
        val n = input.read(buf, readTotal, contentLength - readTotal)
        if (n <= 0) break
        readTotal += n
      }
      if (readTotal == contentLength) buf else buf.copyOf(readTotal)
    } else {
      ByteArray(0)
    }
    return ParsedHttpRequest(
      method = method,
      pathWithQuery = pathWithQuery,
      body = String(bodyBytes, Charsets.UTF_8)
    )
  }

  private fun handleClient(socket: Socket) {
    socket.use { s ->
      try {
        s.tcpNoDelay = true
        s.soTimeout = 3000
        val req = readHttpRequest(s.getInputStream()) ?: return
        val path = req.pathWithQuery.substringBefore("?")
        val query = req.pathWithQuery.substringAfter("?", "")
        val params = parseQuery(query)
        val remoteIp = s.inetAddress?.hostAddress ?: "unknown"

        val responseJson = when (path) {
          "/offer-sync" -> {
            val fallbackId = params["deviceId"] ?: remoteIp
            handleOfferSyncJson(req.body, fallbackId, remoteIp)
          }
          "/register" -> {
            val deviceId = params["deviceId"] ?: remoteIp
            val deviceName = params["name"] ?: "Device ($remoteIp)"
            deletedDeviceIds.remove(deviceId)
            deviceQueues.putIfAbsent(deviceId, ConcurrentLinkedQueue())
            deviceNames[deviceId] = deviceName
            deviceAddresses[deviceId] = remoteIp
            deviceLastSeen[deviceId] = System.currentTimeMillis()
            val count = deviceForwardedCounts[deviceId] ?: 0
            val explicitCats = parseCategoriesParam(params["categories"])
            val explicitIds = parseOfferIdsParam(params["offerIds"])
            AppRepository.onDeviceConnected(
              deviceId = deviceId,
              deviceName = deviceName,
              address = remoteIp,
              forwardedCount = count,
              explicitCategories = explicitCats,
              explicitOfferIds = explicitIds
            )
            AppRepository.setDeviceConnectionStatus(deviceId, true)
            val currentRev = offersRevision.get()
            deviceSyncedVersion[deviceId] = currentRev
            val assignedOffers = AppRepository.getOffersForDevice(deviceId)
            val routingDesc = AppRepository.describeRouting(
              AppRepository.getRoutingForDevice(deviceId),
              AppRepository.offers.value
            )
            JSONObject().apply {
              put("ok", true)
              put("service", "B5G-Connect")
              put("port", boundPort)
              put("deviceId", deviceId)
              put("routing", routingDesc)
              put("offersVersion", currentRev)
              put("offersUpdated", true)
              put("offers", buildOffersJsonArray(assignedOffers))
              put("maskedQueries", buildMaskedQueriesJsonArray())
              put("message", "Registered to B5G-Connect Host")
            }.toString()
          }
          "/disconnect" -> {
            val deviceId = params["deviceId"] ?: remoteIp
            handleDisconnect(deviceId)
          }
          "/poll" -> {
            val deviceId = params["deviceId"] ?: remoteIp
            if (deviceId in deletedDeviceIds) {
              JSONObject().apply {
                put("ok", false)
                put("removed", true)
                put("commands", JSONArray())
              }.toString()
            } else {
              val deviceName = params["name"] ?: deviceNames[deviceId] ?: "Device ($remoteIp)"
              val queue = deviceQueues.getOrPut(deviceId) { ConcurrentLinkedQueue() }
              deviceLastSeen[deviceId] = System.currentTimeMillis()
              if (!deviceNames.containsKey(deviceId)) {
                deviceNames[deviceId] = deviceName
                deviceAddresses[deviceId] = remoteIp
                AppRepository.onDeviceConnected(
                  deviceId = deviceId,
                  deviceName = deviceName,
                  address = remoteIp,
                  forwardedCount = deviceForwardedCounts[deviceId] ?: 0
                )
              } else {
                AppRepository.setDeviceConnectionStatus(deviceId, true)
              }
              val arr = JSONArray()
              while (true) {
                val item = queue.poll() ?: break
                arr.put(
                  JSONObject().apply {
                    put("id", item.id)
                    put("txCode", item.txCode)
                    put("offerName", item.offerName)
                    put("ussdCommand", item.ussdCommand)
                    put("customerPhone", item.customerPhone)
                    put("amount", item.amount)
                    put("sender", item.sender)
                    put("timestampMs", item.timestampMs)
                    put("offerId", item.offerId ?: "")
                    put("offerCategory", item.offerCategory?.name ?: "")
                    put("fullMessage", item.fullMessage)
                    put("body", item.fullMessage)
                    put("message", item.fullMessage)
                    put("isAdvanced", item.isAdvanced)
                  }
                )
              }
              val currentRev = offersRevision.get()
              val clientRev = params["offersVersion"]?.toLongOrNull()
              val lastAcked = deviceSyncedVersion[deviceId] ?: 0L
              val needsOfferSync = (clientRev != null && clientRev != currentRev) || (lastAcked != currentRev)

              JSONObject().apply {
                put("ok", true)
                put("commands", arr)
                put("offersVersion", currentRev)
                put("offersUpdated", needsOfferSync)
                put("maskedQueries", buildMaskedQueriesJsonArray())
                if (needsOfferSync) {
                  put("offers", buildOffersJsonArray(AppRepository.getOffersForDevice(deviceId)))
                  deviceSyncedVersion[deviceId] = currentRev
                }
              }.toString()
            }
          }
          "/offers" -> {
            val deviceId = params["deviceId"] ?: remoteIp
            val currentRev = offersRevision.get()
            deviceSyncedVersion[deviceId] = currentRev
            val assignedOffers = AppRepository.getOffersForDevice(deviceId)
            JSONObject().apply {
              put("ok", true)
              put("deviceId", deviceId)
              put("offersVersion", currentRev)
              put("offers", buildOffersJsonArray(assignedOffers))
            }.toString()
          }
          "/masked-trigger" -> {
            val phonesParam = params["phones"].orEmpty()
            val phones = phonesParam.split(",").map { it.trim() }.filter { it.isNotBlank() }
            val text = params["text"].orEmpty()
            val isExplicit = params["isExplicit"]?.toBooleanStrictOrNull() ?: true
            val source = params["source"].orEmpty().ifBlank { "Please Call Me" }
            val ts = params["ts"]?.toLongOrNull() ?: System.currentTimeMillis()
            val ctx = appContext
            val canResolve = ctx != null &&
              AppRepository.isServiceRunning.value &&
              AppRepository.settings.value.autoMatchMaskedViaCallsAndSms
            val resolvedCount = if (ctx != null &&
              AppRepository.isServiceRunning.value &&
              AppRepository.settings.value.autoMatchMaskedViaCallsAndSms
            ) {
              SmsScannerEngine.handleIncomingMaskTrigger(
                context = ctx,
                candidatePhones = phones,
                triggerText = text,
                isExplicitCallOrCallback = isExplicit,
                sourceLabel = if (source.startsWith("Receiver", ignoreCase = true)) source else "Receiver $source",
                timestampMs = ts
              )
            } else {
              0
            }
            JSONObject().apply {
              put("ok", true)
              put("recorded", canResolve)
              put("resolvedCount", resolvedCount)
            }.toString()
          }
          "/resolve-masked" -> {
            val messageId = params["messageId"].orEmpty()
            val phone = params["phone"].orEmpty()
            val source = params["source"].orEmpty().ifBlank { "Receiver Contacts" }
            val resolved = if (
              messageId.isNotBlank() &&
              phone.isNotBlank() &&
              AppRepository.isServiceRunning.value
            ) {
              AppRepository.resolveMaskedMessageIfStillMasked(
                messageId = messageId,
                resolvedPhone = phone,
                sourceLabel = source
              )
            } else {
              false
            }
            JSONObject().apply {
              put("ok", true)
              put("resolved", resolved)
            }.toString()
          }
          else -> {
            JSONObject().apply {
              put("ok", true)
              put("service", "B5G-Connect")
              put("port", boundPort)
              put("offersVersion", offersRevision.get())
              put("connectedDevices", deviceQueues.size)
            }.toString()
          }
        }

        val bodyBytes = responseJson.toByteArray(Charsets.UTF_8)
        val headers = (
          "HTTP/1.1 200 OK\r\n" +
            "Content-Type: application/json; charset=utf-8\r\n" +
            "Content-Length: ${bodyBytes.size}\r\n" +
            "Connection: close\r\n\r\n"
          ).toByteArray(Charsets.US_ASCII)
        val out = s.getOutputStream()
        out.write(headers)
        out.write(bodyBytes)
        out.flush()
      } catch (_: Exception) {}
    }
  }

  private fun buildMaskedQueriesJsonArray(): JSONArray {
    val arr = JSONArray()
    if (!AppRepository.isServiceRunning.value) return arr
    val maskedList = AppRepository.messages.value
      .asSequence()
      .filter { it.status == MessageStatus.MASKED }
      .take(25)
    for (msg in maskedList) {
      arr.put(
        JSONObject().apply {
          put("id", msg.id)
          put("maskedPhone", msg.customerPhone)
          put("senderName", msg.senderName)
          put("txCode", msg.txCode)
          put("timestampMs", msg.timestampMs)
        }
      )
    }
    return arr
  }

  internal fun handleOfferSyncJson(
    rawBody: String,
    fallbackDeviceId: String = "unknown",
    remoteIp: String = "unknown"
  ): String {
    return try {
      val obj = if (rawBody.isBlank()) JSONObject() else JSONObject(rawBody)
      val deviceId = obj.optString("deviceId", "").trim().ifBlank { fallbackDeviceId }
      if (deviceId.isNotBlank() && deviceId != "unknown" && deviceId !in deletedDeviceIds) {
        deviceLastSeen[deviceId] = System.currentTimeMillis()
        if (remoteIp != "unknown" && !deviceAddresses.containsKey(deviceId)) {
          deviceAddresses[deviceId] = remoteIp
        }
      }

      val upserts = mutableListOf<OfferItem>()
      val deletes = mutableListOf<String>()

      // Batch form: {"upserts":[...], "deletes":[...]}
      obj.optJSONArray("upserts")?.let { arr ->
        for (i in 0 until arr.length()) {
          val itemObj = arr.optJSONObject(i) ?: continue
          parseIncomingOfferJson(itemObj)?.let { upserts.add(it) }
        }
      }
      obj.optJSONArray("deletes")?.let { arr ->
        for (i in 0 until arr.length()) {
          val id = arr.optString(i, "").trim()
          if (id.isNotEmpty()) deletes.add(id)
        }
      }

      // Single-action convenience form: {"action":"upsert","offer":{...}} or {"action":"delete","offerId":"..."}
      when (obj.optString("action", "").lowercase()) {
        "upsert" -> obj.optJSONObject("offer")?.let { parseIncomingOfferJson(it)?.let { offer -> upserts.add(offer) } }
        "delete" -> obj.optString("offerId", "").trim().takeIf { it.isNotEmpty() }?.let { deletes.add(it) }
      }

      val result = AppRepository.applyOfferSyncBatch(
        upserts = upserts,
        deleteIds = deletes,
        sourceDeviceId = if (deviceId != "unknown") deviceId else ""
      )
      val currentRev = offersRevision.get()
      if (deviceId.isNotBlank() && deviceId != "unknown") {
        deviceSyncedVersion[deviceId] = currentRev
      }
      val offersForDevice = if (deviceId.isNotBlank() && deviceId != "unknown") {
        AppRepository.getOffersForDevice(deviceId)
      } else {
        AppRepository.offers.value
      }
      JSONObject().apply {
        put("ok", true)
        put("changed", result.changed)
        put("offersVersion", currentRev)
        put("offers", buildOffersJsonArray(offersForDevice))
        put("appliedUpserts", JSONArray().apply { result.appliedUpsertIds.forEach { put(it) } })
        put("appliedDeletes", JSONArray().apply { result.appliedDeleteIds.forEach { put(it) } })
      }.toString()
    } catch (e: Exception) {
      JSONObject().apply {
        put("ok", false)
        put("error", e.localizedMessage ?: "Invalid offer sync payload")
      }.toString()
    }
  }

  private fun parseIncomingOfferJson(obj: JSONObject): OfferItem? {
    val id = obj.optString("id", "").trim()
    val name = obj.optString("name", "").trim()
    val ussdCode = obj.optString("ussdCode", "").trim()
    if (id.isEmpty() || name.isEmpty() || ussdCode.isEmpty()) return null
    val catStr = obj.optString("category", "DATA").trim().uppercase()
    val category = try {
      OfferCategory.valueOf(catStr).let { if (it == OfferCategory.ALL) OfferCategory.DATA else it }
    } catch (_: Exception) {
      OfferCategory.DATA
    }
    val triggerAmount = obj.optDouble("triggerAmount", 0.0).let { if (it.isNaN() || it.isInfinite()) 0.0 else it }
    return OfferItem(
      id = id,
      name = name,
      category = category,
      triggerAmount = triggerAmount.coerceAtLeast(0.0),
      ussdCode = ussdCode,
      isAdvanced = obj.optBoolean("isAdvanced", false),
      limitActiveHours = obj.optBoolean("limitActiveHours", false),
      startTime = obj.optString("startTime", "07:00 AM").ifBlank { "07:00 AM" },
      endTime = obj.optString("endTime", "07:00 PM").ifBlank { "07:00 PM" }
    )
  }

  private fun buildOffersJsonArray(offers: List<OfferItem>): JSONArray {
    val arr = JSONArray()
    for (offer in offers) {
      arr.put(
        JSONObject().apply {
          put("id", offer.id)
          put("name", offer.name)
          put("category", offer.category.name)
          put("triggerAmount", offer.triggerAmount)
          put("ussdCode", offer.ussdCode)
          put("isAdvanced", offer.isAdvanced)
          put("limitActiveHours", offer.limitActiveHours)
          put("startTime", offer.startTime)
          put("endTime", offer.endTime)
        }
      )
    }
    return arr
  }

  private fun parseCategoriesParam(raw: String?): List<OfferCategory>? {
    if (raw.isNullOrBlank()) return null
    val list = raw.split(",").mapNotNull { token ->
      try {
        OfferCategory.valueOf(token.trim().uppercase())
      } catch (_: Exception) {
        null
      }
    }.filter { it != OfferCategory.ALL }
    return list.takeIf { it.isNotEmpty() }
  }

  private fun parseOfferIdsParam(raw: String?): List<String>? {
    if (raw.isNullOrBlank()) return null
    val list = raw.split(",").map { it.trim() }.filter { it.isNotEmpty() }
    return list.takeIf { it.isNotEmpty() }
  }

  private fun parseQuery(query: String): Map<String, String> {
    if (query.isBlank()) return emptyMap()
    return query.split("&").mapNotNull { pair ->
      val idx = pair.indexOf("=")
      if (idx > 0) {
        val k = java.net.URLDecoder.decode(pair.substring(0, idx), "UTF-8")
        val v = java.net.URLDecoder.decode(pair.substring(idx + 1), "UTF-8")
        k to v
      } else null
    }.toMap()
  }
}
