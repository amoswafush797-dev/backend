package com.example.service

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.AccessibilityServiceInfo
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.provider.Settings
import android.util.Log
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityManager
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import com.example.data.AppRepository
import com.example.sms.SmsScannerEngine
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeoutOrNull
import java.lang.ref.WeakReference
import java.util.Locale

object ForwarderUssdAccessibilityBridge {
  private const val TAG = "FwdUssdAccessBridge"
  private const val NO_INPUT_SETTLE_WINDOW_MS = 100L
  private const val SUBMIT_RETRY_TIMEOUT_MS = 2_500L
  private const val SUBMIT_RETRY_POLL_MS = 15L
  private val windowUpdateSignal = Channel<Unit>(Channel.CONFLATED)

  data class PopupSnapshot(
    val text: String,
    val hasInputField: Boolean,
    val packageName: String,
    val timestampMs: Long = System.currentTimeMillis()
  )

  class UssdPopupSession {
    val events = Channel<PopupSnapshot>(Channel.UNLIMITED)
    var lastObservedText: String = ""

    fun drainPendingEvents() {
      while (events.tryReceive().isSuccess) {
        // Discard stale queued window/content events before triggering the next USSD hop.
      }
    }
  }

  @Volatile
  internal var serviceRef: WeakReference<ForwarderUssdAccessibilityService>? = null

  @Volatile
  var isServiceConnected: Boolean = false
    internal set

  @Volatile
  private var activeSession: UssdPopupSession? = null

  @Volatile
  var testAccessibilityEnabledOverride: Boolean? = null

  fun isAccessibilityEnabled(context: Context): Boolean {
    testAccessibilityEnabledOverride?.let { return it }
    if (isServiceConnected && serviceRef?.get() != null) return true
    return try {
      val expectedComponent = ComponentName(context, ForwarderUssdAccessibilityService::class.java)
      val am = context.getSystemService(Context.ACCESSIBILITY_SERVICE) as? AccessibilityManager
      val enabledList = am?.getEnabledAccessibilityServiceList(AccessibilityServiceInfo.FEEDBACK_ALL_MASK).orEmpty()
      if (enabledList.any { info ->
          val svc = info.resolveInfo?.serviceInfo
          svc != null && svc.packageName == context.packageName && svc.name == expectedComponent.className
        }
      ) {
        return true
      }
      val settingValue = Settings.Secure.getString(
        context.contentResolver,
        Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES
      ).orEmpty()
      val flat = expectedComponent.flattenToString()
      val shortFlat = expectedComponent.flattenToShortString()
      settingValue.split(':').any { entry ->
        val trimmed = entry.trim()
        trimmed.equals(flat, ignoreCase = true) || trimmed.equals(shortFlat, ignoreCase = true)
      }
    } catch (_: Exception) {
      false
    }
  }

  fun openAccessibilitySettings(context: Context): Boolean {
    return try {
      val intent = Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS).apply {
        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
      }
      context.startActivity(intent)
      true
    } catch (_: Exception) {
      false
    }
  }

  fun beginInteractiveSession(): UssdPopupSession {
    val session = UssdPopupSession()
    activeSession = session
    return session
  }

  fun endInteractiveSession(session: UssdPopupSession) {
    if (activeSession === session) {
      activeSession = null
    }
    session.events.close()
  }

  suspend fun awaitNextPopup(
    session: UssdPopupSession,
    timeoutMs: Long = 16_000L,
    previousText: String? = null,
    preferInputField: Boolean = false,
    minTimestampMs: Long = 0L
  ): PopupSnapshot? {
    val start = System.currentTimeMillis()
    var pendingNoInput: PopupSnapshot? = null
    var settleDeadlineMs = 0L

    while (true) {
      val now = System.currentTimeMillis()
      val remainingOverall = timeoutMs - (now - start)
      if (remainingOverall <= 0L) {
        pendingNoInput?.let { session.lastObservedText = it.text }
        return pendingNoInput
      }

      val waitWindow = if (pendingNoInput != null) {
        val remainingSettle = settleDeadlineMs - now
        if (remainingSettle <= 0L) {
          session.lastObservedText = pendingNoInput.text
          return pendingNoInput
        }
        minOf(remainingOverall, remainingSettle)
      } else {
        remainingOverall
      }

      val next = withTimeoutOrNull(waitWindow) {
        session.events.receiveCatching().getOrNull()
      }
      if (next == null) {
        pendingNoInput?.let { session.lastObservedText = it.text }
        return pendingNoInput
      }
      if (next.timestampMs < minTimestampMs) {
        continue
      }
      if (previousText != null && next.text.trim() == previousText.trim()) {
        continue
      }
      if (preferInputField && !next.hasInputField) {
        pendingNoInput = next
        if (settleDeadlineMs == 0L) {
          settleDeadlineMs = System.currentTimeMillis() + NO_INPUT_SETTLE_WINDOW_MS
        }
        continue
      }
      session.lastObservedText = next.text
      return next
    }
  }

  internal fun notifyWindowUpdated() {
    windowUpdateSignal.trySend(Unit)
  }

  suspend fun submitInputOnCurrentPopup(
    textToType: String,
    timeoutMs: Long = SUBMIT_RETRY_TIMEOUT_MS
  ): Boolean {
    val service = serviceRef?.get() ?: return false
    val deadline = System.currentTimeMillis() + timeoutMs
    while (true) {
      if (service.typeAndSubmit(textToType)) {
        return true
      }
      val remaining = deadline - System.currentTimeMillis()
      if (remaining <= 0L) return false
      withTimeoutOrNull(minOf(SUBMIT_RETRY_POLL_MS, remaining)) {
        windowUpdateSignal.receiveCatching().getOrNull()
      }
    }
  }

  fun dismissCurrentPopup(): Boolean {
    val service = serviceRef?.get() ?: return false
    return service.dismissDialog()
  }

  internal fun onPopupCaptured(
    context: Context,
    popupText: String,
    hasInputField: Boolean,
    packageName: String
  ) {
    val session = activeSession
    if (session != null) {
      session.events.trySend(
        PopupSnapshot(
          text = popupText,
          hasInputField = hasInputField,
          packageName = packageName
        )
      )
    }

    if (SmsScannerEngine.onSambazaPopupTextObserved(context, popupText)) {
      Log.i(TAG, "Activated pending subscription from Sambaza USSD popup")
    }
  }
}

class ForwarderUssdAccessibilityService : AccessibilityService() {

  @Volatile
  private var lastUssdPackageName: String = ""

  @Volatile
  private var lastUssdRootRef: WeakReference<AccessibilityNodeInfo>? = null

  override fun onServiceConnected() {
    super.onServiceConnected()
    AppRepository.init(applicationContext)
    ForwarderUssdAccessibilityBridge.serviceRef = WeakReference(this)
    ForwarderUssdAccessibilityBridge.isServiceConnected = true
  }

  override fun onInterrupt() {
    // No-op
  }

  override fun onUnbind(intent: Intent?): Boolean {
    if (ForwarderUssdAccessibilityBridge.serviceRef?.get() === this) {
      ForwarderUssdAccessibilityBridge.serviceRef = null
    }
    ForwarderUssdAccessibilityBridge.isServiceConnected = false
    lastUssdRootRef = null
    return super.onUnbind(intent)
  }

  override fun onDestroy() {
    if (ForwarderUssdAccessibilityBridge.serviceRef?.get() === this) {
      ForwarderUssdAccessibilityBridge.serviceRef = null
    }
    ForwarderUssdAccessibilityBridge.isServiceConnected = false
    lastUssdRootRef = null
    super.onDestroy()
  }

  override fun onAccessibilityEvent(event: AccessibilityEvent?) {
    if (event == null) return
    val eventType = event.eventType
    if (eventType != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED &&
      eventType != AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED
    ) {
      return
    }

    val pkg = event.packageName?.toString().orEmpty()
    if (isIgnoredPackage(pkg)) return

    if (eventType == AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED) {
      val srcClass = event.className?.toString().orEmpty()
      if (srcClass.contains("EditText", ignoreCase = true)) {
        ForwarderUssdAccessibilityBridge.notifyWindowUpdated()
        return
      }
    }

    val className = event.className?.toString().orEmpty()
    val looksLikeDialog = className.contains("Dialog", ignoreCase = true) ||
      className.contains("Ussd", ignoreCase = true)
    if (!isPhoneOrSystemPackage(pkg) && !looksLikeDialog) return

    val root = resolveEventRoot(event, pkg)
    if (root != null) {
      lastUssdPackageName = pkg
      lastUssdRootRef = WeakReference(root)
    }
    ForwarderUssdAccessibilityBridge.notifyWindowUpdated()

    val extracted = if (root != null) {
      extractDialogInfo(root)
    } else {
      val fallbackText = event.text.joinToString("\n") { it?.toString().orEmpty() }.trim()
      DialogInfo(text = fallbackText, hasEditText = false)
    }

    val text = extracted.text.trim()
    if (isLoadingPlaceholder(text, extracted.hasEditText)) return

    ForwarderUssdAccessibilityBridge.onPopupCaptured(
      context = applicationContext,
      popupText = text,
      hasInputField = extracted.hasEditText,
      packageName = pkg
    )
  }

  suspend fun typeAndSubmit(inputText: String): Boolean {
    val roots = collectCandidateUssdRoots()
    for (root in roots) {
      val editText = findFirstEditText(root) ?: continue
      val args = Bundle().apply {
        putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, inputText)
      }
      var typed = editText.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
      if (!typed) {
        editText.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
        typed = editText.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
      }
      if (!typed) continue

      for (attempt in 0 until 4) {
        root.refresh()
        if (clickSendOrOkButton(root)) {
          return true
        }
        val otherRoots = collectCandidateUssdRoots()
        for (other in otherRoots) {
          if (other !== root && clickSendOrOkButton(other)) {
            return true
          }
        }
        if (attempt < 3) {
          delay(10L)
        }
      }
    }
    return false
  }

  fun dismissDialog(): Boolean {
    val roots = collectCandidateUssdRoots()
    for (root in roots) {
      if (clickDismissOrCancelButton(root)) {
        return true
      }
    }
    return if (roots.isNotEmpty()) {
      performGlobalAction(GLOBAL_ACTION_BACK)
    } else {
      false
    }
  }

  private fun isIgnoredPackage(pkg: String): Boolean {
    if (pkg.isBlank() || pkg == packageName) return true
    val lowerPkg = pkg.lowercase(Locale.ROOT)
    return lowerPkg.contains("systemui") ||
      lowerPkg.contains("inputmethod") ||
      lowerPkg.contains("keyboard") ||
      lowerPkg.contains("gboard") ||
      lowerPkg.contains("swiftkey") ||
      lowerPkg.contains("honeyboard") ||
      lowerPkg.contains(".ime") ||
      lowerPkg.contains("ime.") ||
      lowerPkg.contains("touchpal") ||
      lowerPkg.contains("fleksy") ||
      lowerPkg.contains("kika") ||
      lowerPkg.contains("facemoji") ||
      lowerPkg.contains("grammarly") ||
      lowerPkg.contains("baidu") ||
      lowerPkg.contains("sogou") ||
      lowerPkg.contains("yandex") ||
      lowerPkg.contains("typewise") ||
      lowerPkg.contains("minuum") ||
      lowerPkg.contains("latin") ||
      lowerPkg.contains("launcher")
  }

  private fun isPhoneOrSystemPackage(pkg: String): Boolean {
    val lowerPkg = pkg.lowercase(Locale.ROOT)
    return lowerPkg == "android" ||
      lowerPkg.contains("phone") ||
      lowerPkg.contains("telecom") ||
      lowerPkg.contains("dialer") ||
      lowerPkg.contains("incallui") ||
      lowerPkg.contains("caller") ||
      lowerPkg.contains("stk") ||
      lowerPkg.contains("ussd") ||
      lowerPkg.contains("telephony") ||
      lowerPkg.contains("mediatek") ||
      lowerPkg.contains("transsion") ||
      lowerPkg.contains("miui")
  }

  private fun resolveEventRoot(event: AccessibilityEvent, eventPkg: String): AccessibilityNodeInfo? {
    val active = rootInActiveWindow
    if (active != null && active.packageName?.toString()?.equals(eventPkg, ignoreCase = true) == true) {
      return active
    }
    val fromWindows = try {
      windows.orEmpty()
        .asSequence()
        .mapNotNull { it.root }
        .firstOrNull { it.packageName?.toString()?.equals(eventPkg, ignoreCase = true) == true }
    } catch (_: Exception) {
      null
    }
    if (fromWindows != null) return fromWindows

    var current = event.source
    while (current != null) {
      val parent = current.parent ?: return current
      current = parent
    }
    return active?.takeUnless { isIgnoredPackage(it.packageName?.toString().orEmpty()) }
  }

  private fun collectCandidateUssdRoots(): List<AccessibilityNodeInfo> {
    val candidates = mutableListOf<AccessibilityNodeInfo>()
    val seenHashes = HashSet<Int>()

    fun addIfValid(node: AccessibilityNodeInfo?) {
      if (node == null) return
      val pkg = node.packageName?.toString().orEmpty()
      if (isIgnoredPackage(pkg)) return
      if (!isPhoneOrSystemPackage(pkg) && !pkg.equals(lastUssdPackageName, ignoreCase = true)) return
      val key = System.identityHashCode(node)
      if (seenHashes.add(key)) {
        candidates.add(node)
      }
    }

    try {
      val winList = windows.orEmpty()
        .sortedWith(
          compareByDescending<AccessibilityWindowInfo> {
            val rootPkg = it.root?.packageName?.toString().orEmpty()
            lastUssdPackageName.isNotBlank() && rootPkg.equals(lastUssdPackageName, ignoreCase = true)
          }.thenByDescending { it.isActive }
            .thenByDescending { it.isFocused }
            .thenBy { it.layer }
        )
      for (win in winList) {
        addIfValid(win.root)
      }
    } catch (_: Exception) {}

    addIfValid(rootInActiveWindow)
    val cached = lastUssdRootRef?.get()
    if (cached != null) {
      try {
        if (cached.refresh()) {
          addIfValid(cached)
        }
      } catch (_: Exception) {}
    }
    return candidates
  }

  private data class DialogInfo(
    val text: String,
    val hasEditText: Boolean
  )

  private fun isLoadingPlaceholder(text: String, hasEditText: Boolean): Boolean {
    val trimmed = text.trim()
    if (trimmed.isBlank()) return true
    val lower = trimmed.lowercase(Locale.ROOT)
    if (lower.contains("ussd code running") ||
      lower.contains("running ussd") ||
      lower == "please wait..." ||
      lower == "please wait" ||
      lower == "wait..." ||
      lower == "dialing..." ||
      lower == "dialing" ||
      lower == "sending..." ||
      lower == "sending" ||
      lower == "loading..." ||
      lower == "loading" ||
      lower == "processing..." ||
      lower == "processing" ||
      lower == "submitting..." ||
      lower == "requesting..."
    ) {
      return true
    }
    if (!hasEditText && lower in setOf("ussd", "phone", "safaricom", "airtel", "telkom", "sim toolkit")) {
      return true
    }
    return false
  }

  private fun extractDialogInfo(root: AccessibilityNodeInfo): DialogInfo {
    val lines = linkedSetOf<String>()
    var hasEditText = false
    val ignoredButtonLabels = setOf("ok", "cancel", "send", "reply", "dismiss", "close", "submit")

    fun traverse(node: AccessibilityNodeInfo?) {
      if (node == null) return
      val cls = node.className?.toString().orEmpty()
      if (cls.contains("EditText", ignoreCase = true) || node.isEditable) {
        hasEditText = true
      } else if (!cls.contains("Button", ignoreCase = true)) {
        val raw = node.text?.toString()?.trim().orEmpty()
        if (raw.isNotBlank() && raw.lowercase(Locale.ROOT) !in ignoredButtonLabels) {
          lines.add(raw)
        }
      }
      for (i in 0 until node.childCount) {
        traverse(node.getChild(i))
      }
    }

    traverse(root)
    return DialogInfo(text = lines.joinToString("\n"), hasEditText = hasEditText)
  }

  private fun findFirstEditText(node: AccessibilityNodeInfo?): AccessibilityNodeInfo? {
    if (node == null) return null
    val cls = node.className?.toString().orEmpty()
    if (cls.contains("EditText", ignoreCase = true) || node.isEditable) return node
    for (i in 0 until node.childCount) {
      val found = findFirstEditText(node.getChild(i))
      if (found != null) return found
    }
    return null
  }

  private fun clickSendOrOkButton(root: AccessibilityNodeInfo): Boolean {
    val cancelLabels = setOf("cancel", "dismiss", "close", "no", "exit", "back")
    val preferredLabels = listOf("send", "reply", "submit", "ok", "confirm", "continue", "yes")
    val buttonIds = listOf(
      "android:id/button1",
      "com.android.phone:id/send",
      "com.android.phone:id/button_send",
      "com.android.phone:id/ok"
    )
    for (id in buttonIds) {
      val nodes = root.findAccessibilityNodeInfosByViewId(id)
      val btn = nodes.firstOrNull { node ->
        val txt = node.text?.toString()?.trim()?.lowercase(Locale.ROOT).orEmpty()
        node.isEnabled && (node.isClickable || txt.isNotEmpty()) && txt !in cancelLabels
      }
      if (btn != null && btn.performAction(AccessibilityNodeInfo.ACTION_CLICK)) return true
    }
    val buttons = collectButtons(root)
    for (label in preferredLabels) {
      val match = buttons.firstOrNull { btn ->
        btn.isEnabled && btn.text?.toString()?.trim()?.equals(label, ignoreCase = true) == true
      }
      if (match != null && match.performAction(AccessibilityNodeInfo.ACTION_CLICK)) return true
    }
    return false
  }

  private fun clickDismissOrCancelButton(root: AccessibilityNodeInfo): Boolean {
    val buttons = collectButtons(root)
    val safeCancelLabels = listOf("cancel", "dismiss", "close")
    for (label in safeCancelLabels) {
      val match = buttons.firstOrNull { btn ->
        btn.isEnabled && btn.text?.toString()?.trim()?.equals(label, ignoreCase = true) == true
      }
      if (match != null && match.performAction(AccessibilityNodeInfo.ACTION_CLICK)) return true
    }
    val forbiddenLabels = setOf("send", "reply", "submit", "confirm", "continue")
    val safeNegativeIds = listOf("android:id/button2", "android:id/button3")
    for (id in safeNegativeIds) {
      val nodes = root.findAccessibilityNodeInfosByViewId(id)
      val btn = nodes.firstOrNull { node ->
        val txt = node.text?.toString()?.trim()?.lowercase(Locale.ROOT).orEmpty()
        node.isEnabled && (node.isClickable || txt.isNotEmpty()) && txt !in forbiddenLabels
      }
      if (btn != null && btn.performAction(AccessibilityNodeInfo.ACTION_CLICK)) return true
    }
    if (findFirstEditText(root) == null) {
      val okMatch = buttons.firstOrNull { btn ->
        btn.isEnabled && btn.text?.toString()?.trim()?.equals("ok", ignoreCase = true) == true
      }
      if (okMatch != null && okMatch.performAction(AccessibilityNodeInfo.ACTION_CLICK)) return true
    }
    return false
  }

  private fun collectButtons(node: AccessibilityNodeInfo?): List<AccessibilityNodeInfo> {
    if (node == null) return emptyList()
    val list = mutableListOf<AccessibilityNodeInfo>()
    val cls = node.className?.toString().orEmpty()
    val isButtonClass = cls.contains("Button", ignoreCase = true)
    val hasLabelText = !node.text.isNullOrBlank()
    if (node.isClickable && (isButtonClass || hasLabelText)) {
      list.add(node)
    }
    for (i in 0 until node.childCount) {
      list.addAll(collectButtons(node.getChild(i)))
    }
    return list
  }
}
