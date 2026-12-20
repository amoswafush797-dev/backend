package com.example.data

import android.content.Context
import android.content.SharedPreferences
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import com.example.BuildConfig
import com.example.data.api.AuthApiService
import com.example.data.api.ForgotPasswordRequest
import com.example.data.api.LoginRequest
import com.example.data.api.RegisterRequest
import com.example.data.api.ResetPasswordRequest
import com.example.data.api.SubscriptionPlanDto
import com.example.data.api.UserDto
import com.example.model.AppSettings
import com.example.model.ConnectedDevice
import com.example.model.DeviceRoutingConfig
import com.example.model.MessageItem
import com.example.model.MessageStatus
import com.example.model.OfferCategory
import com.example.model.OfferItem
import com.example.network.HotspotBridgeServer
import com.example.sms.SmsScannerEngine
import com.squareup.moshi.Moshi
import com.squareup.moshi.Types
import com.squareup.moshi.kotlin.reflect.KotlinJsonAdapterFactory
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.ceil

enum class AuthState {
  LOGGED_OUT,
  LOGGING_IN,
  REGISTERING,
  LOGGED_IN,
  FORGOT_PASSWORD,
  RESET_PASSWORD
}

data class SubscriptionStatus(
  val isActive: Boolean = false,
  val planName: String = "None",
  val expiresEpochMs: Long = 0L,
  val daysLeft: Int = 0
)

object AppRepository {
  private const val PREFS_NAME = "b5g_connect_prefs"
  private const val KEY_INSTALL_TIME_MS = "install_timestamp_ms"
  private const val KEY_PROCESSED_SMS_KEYS = "processed_sms_keys"
  private const val KEY_MESSAGES_JSON = "messages_json"
  private const val KEY_OFFERS_JSON = "offers_json"
  private const val KEY_SETTINGS_JSON = "settings_json"
  private const val KEY_SERVICE_RUNNING = "service_running"
  private const val KEY_LAST_SCANNED_SMS_ID = "last_scanned_sms_id"
  private const val KEY_ADMIN_PHONE = "admin_sambaza_phone"
  private const val KEY_SAMBAZA_TEMPLATE = "sambaza_ussd_template"
  private const val KEY_PLANS_JSON = "subscription_plans_json"
  private const val KEY_SUB_PLAN_NAME = "sub_plan_name"
  private const val KEY_SUB_EXPIRES_MS = "sub_expires_ms"
  private const val KEY_DEVICE_ROUTINGS_JSON = "device_routings_json"
  private const val KEY_NEXT_DEVICE_ROUTING_JSON = "next_device_routing_json"
  private const val KEY_MPESA_DEFAULTS_MIGRATED = "mpesa_defaults_migrated_v1"
  private const val KEY_FORWARD_ALL_DEFAULT_MIGRATED = "forward_all_default_migrated_v1"

  private val repoScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
  @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
  private val persistDispatcher = Dispatchers.IO.limitedParallelism(1)
  private var networkCallbackRegistered = false

  private var prefs: SharedPreferences? = null
  private var appContext: Context? = null

  private val moshi: Moshi by lazy {
    Moshi.Builder()
      .addLast(KotlinJsonAdapterFactory())
      .build()
  }

  private val offersListAdapter by lazy {
    val type = Types.newParameterizedType(List::class.java, OfferItem::class.java)
    moshi.adapter<List<OfferItem>>(type)
  }

  private val messagesListAdapter by lazy {
    val type = Types.newParameterizedType(List::class.java, MessageItem::class.java)
    moshi.adapter<List<MessageItem>>(type)
  }

  private val settingsAdapter by lazy {
    moshi.adapter(AppSettings::class.java)
  }

  private val deviceRoutingsMapAdapter by lazy {
    val type = Types.newParameterizedType(Map::class.java, String::class.java, DeviceRoutingConfig::class.java)
    moshi.adapter<Map<String, DeviceRoutingConfig>>(type)
  }

  private val deviceRoutingAdapter by lazy {
    moshi.adapter(DeviceRoutingConfig::class.java)
  }

  private val processedKeys = ConcurrentHashMap.newKeySet<String>()
  private val dedupLock = Any()

  @Volatile
  var installTimestampMs: Long = System.currentTimeMillis()
    private set

  @Volatile
  var lastScannedSmsId: Long = 0L
    private set

  private val _authState = MutableStateFlow(AuthState.LOGGED_OUT)
  val authState: StateFlow<AuthState> = _authState.asStateFlow()

  private val _currentUser = MutableStateFlow<UserDto?>(null)
  val currentUser: StateFlow<UserDto?> = _currentUser.asStateFlow()

  private val _authToken = MutableStateFlow<String?>(null)
  val authToken: StateFlow<String?> = _authToken.asStateFlow()

  private val _adminSambazaPhone = MutableStateFlow("0790873635")
  val adminSambazaPhone: StateFlow<String> = _adminSambazaPhone.asStateFlow()

  private val _sambazaUssdTemplate = MutableStateFlow("*140*{{amount}}*{{admin_phone}}#")
  val sambazaUssdTemplate: StateFlow<String> = _sambazaUssdTemplate.asStateFlow()

  private val _subscriptionPlans = MutableStateFlow<List<SubscriptionPlanDto>>(
    listOf(
      SubscriptionPlanDto(1, "Daily Pass", "24 Hours Full Access", 1, 50, false),
      SubscriptionPlanDto(2, "Weekly Pro", "7 Days Unlimited Orders", 7, 250, true),
      SubscriptionPlanDto(3, "Monthly Unlimited", "30 Days Full Automation", 30, 800, false)
    )
  )
  val subscriptionPlans: StateFlow<List<SubscriptionPlanDto>> = _subscriptionPlans.asStateFlow()

  private val _authMessage = MutableStateFlow<String?>(null)
  val authMessage: StateFlow<String?> = _authMessage.asStateFlow()

  private val _resetPhone = MutableStateFlow("")
  val resetPhone: StateFlow<String> = _resetPhone.asStateFlow()

  private val defaultOffers = listOf(
    OfferItem(
      id = "4650804c-e89d-4f05-a91f-64f375b14e69",
      name = "1 Gb 1Hr",
      category = OfferCategory.DATA,
      triggerAmount = 19.0,
      ussdCode = "*180*5*2*n*1*1#",
      isAdvanced = true,
      limitActiveHours = false
    ),
    OfferItem(
      id = "2227607d-f668-403b-a052-e9a8fa6f725b",
      name = "1.5. Gb 3hrs (Buy Once)",
      category = OfferCategory.DATA,
      triggerAmount = 50.0,
      ussdCode = "*180*5*2*n*7*1#",
      isAdvanced = true,
      limitActiveHours = false
    ),
    OfferItem(
      id = "6629c336-0fe6-4fc4-8517-ea3c91149bc2",
      name = "1.5GB 24hrs For 99",
      category = OfferCategory.DATA,
      triggerAmount = 99.0,
      ussdCode = "*180*5*2*n*5*1#",
      isAdvanced = true,
      limitActiveHours = false
    ),
    OfferItem(
      id = "b359be9d-bca8-4c15-b41f-5974b73b4635",
      name = "1.5Gb 3Hrs (many times)",
      category = OfferCategory.DATA,
      triggerAmount = 52.0,
      ussdCode = "*544*5*8*n*00*1*0*2*1#",
      isAdvanced = true,
      limitActiveHours = false
    ),
    OfferItem(
      id = "eea25bb8-b5c6-45d4-96fa-80f6880a0099",
      name = "1.5Gb PATA MORE",
      category = OfferCategory.DATA,
      triggerAmount = 98.0,
      ussdCode = "*544*1*1*5*n*3*1#",
      isAdvanced = true,
      limitActiveHours = false
    ),
    OfferItem(
      id = "4d1173f3-f095-46cc-8b85-9ceff7baa5d7",
      name = "100 Mins Midnyt",
      category = OfferCategory.MINUTES,
      triggerAmount = 100.0,
      ussdCode = "*444*6*7*9*n*5*2*1#",
      isAdvanced = true,
      limitActiveHours = false
    ),
    OfferItem(
      id = "0da0bdb0-5e13-41d4-919d-95568fa8207b",
      name = "100 Sms 7Days",
      category = OfferCategory.SMS,
      triggerAmount = 21.0,
      ussdCode = "*188*8*2*1*n*1*2#",
      isAdvanced = true,
      limitActiveHours = false
    ),
    OfferItem(
      id = "4f6d452e-5116-4ae0-92b4-a424dc12cd5d",
      name = "1000Sms 7days",
      category = OfferCategory.SMS,
      triggerAmount = 30.0,
      ussdCode = "*188*8*2*2*n*1*2#",
      isAdvanced = true,
      limitActiveHours = false
    ),
    OfferItem(
      id = "7b44bd41-c3f5-4e91-b655-24f10b05f27f",
      name = "1250 Mins 30days",
      category = OfferCategory.MINUTES,
      triggerAmount = 1050.0,
      ussdCode = "*444*#*3*1*n*5*3*1#",
      isAdvanced = true,
      limitActiveHours = false
    ),
    OfferItem(
      id = "010afb65-988a-4e62-ba73-fda3e6c128d2",
      name = "1500Sms 30days",
      category = OfferCategory.SMS,
      triggerAmount = 105.0,
      ussdCode = "*188*8*3*1*n*1*2#",
      isAdvanced = true,
      limitActiveHours = false
    ),
    OfferItem(
      id = "e6f8a83a-e6f8-4190-b7c3-f58ca50eb68b",
      name = "1Gb 1Hr  (Tunukiwa)",
      category = OfferCategory.TUNUKIWA,
      triggerAmount = 21.0,
      ussdCode = "*544*12*1*n*1*1#",
      isAdvanced = true,
      limitActiveHours = false
    ),
    OfferItem(
      id = "4aef29cf-1750-48c1-957f-7c52188cdecf",
      name = "1GB 24HRS",
      category = OfferCategory.DATA,
      triggerAmount = 29.0,
      ussdCode = "*544*8*2*n*2*2*00*2*0*1#",
      isAdvanced = true,
      limitActiveHours = false
    ),
    OfferItem(
      id = "128f369c-9ee4-427b-b815-7237bd735fad",
      name = "1GB TILL MIDNIGHT",
      category = OfferCategory.DATA,
      triggerAmount = 55.0,
      ussdCode = "*180*5*2*n*6*1#",
      isAdvanced = true,
      limitActiveHours = false
    ),
    OfferItem(
      id = "100efa9b-e631-4f07-9427-93b316fe8c06",
      name = "2.5Gb 7Days",
      category = OfferCategory.DATA,
      triggerAmount = 300.0,
      ussdCode = "*544*12*4*2*n*1*1#",
      isAdvanced = true,
      limitActiveHours = false
    ),
    OfferItem(
      id = "7a7a8fbe-a6dc-40f2-aa3f-8bfbd902f419",
      name = "2.5Gb Monthly",
      category = OfferCategory.DATA,
      triggerAmount = 250.0,
      ussdCode = "*180*5*2*n*0*1*1#",
      isAdvanced = true,
      limitActiveHours = false
    ),
    OfferItem(
      id = "e61b7494-d98b-491d-a193-073970fb2a5c",
      name = "200 Credo Midnyt (Mins)",
      category = OfferCategory.MINUTES,
      triggerAmount = 53.0,
      ussdCode = "*444*#*3*1*n*2*2*1#",
      isAdvanced = true,
      limitActiveHours = false
    ),
    OfferItem(
      id = "22138a16-7b6a-4ce7-9d53-eb564921c729",
      name = "200Sms 24hrs",
      category = OfferCategory.SMS,
      triggerAmount = 10.0,
      ussdCode = "*188*8*1*2*n*1*2#",
      isAdvanced = true,
      limitActiveHours = false
    ),
    OfferItem(
      id = "0ed6694a-93c2-4a81-9da6-53f9024c9054",
      name = "20mins",
      category = OfferCategory.MINUTES,
      triggerAmount = 28.0,
      ussdCode = "*444*#*3*1*n*4*2*1#",
      isAdvanced = true,
      limitActiveHours = false
    ),
    OfferItem(
      id = "96807d17-8f9f-4e7c-b16d-110aabe50b64",
      name = "20sms 24hrs",
      category = OfferCategory.SMS,
      triggerAmount = 5.0,
      ussdCode = "*188*8*1*1*n*1*2#",
      isAdvanced = true,
      limitActiveHours = false
    ),
    OfferItem(
      id = "3475c9de-1dff-4209-930e-fed2bccb74fc",
      name = "21GB 30Days",
      category = OfferCategory.DATA,
      triggerAmount = 1100.0,
      ussdCode = "*180*5*2*n*0*5*1#",
      isAdvanced = true,
      limitActiveHours = false
    ),
    OfferItem(
      id = "f855e9bb-0a31-4802-8cce-14ca4333e012",
      name = "250 Mins 7Days",
      category = OfferCategory.MINUTES,
      triggerAmount = 205.0,
      ussdCode = "*444*#*3*1*n*5*2*1#",
      isAdvanced = true,
      limitActiveHours = false
    ),
    OfferItem(
      id = "69a476e3-fd9c-434b-a0ff-0846c9f690eb",
      name = "250Mb PATA MORE",
      category = OfferCategory.DATA,
      triggerAmount = 23.0,
      ussdCode = "*544*1*1*5*n*2*1#",
      isAdvanced = true,
      limitActiveHours = false
    ),
    OfferItem(
      id = "a5de9a7a-a1cb-4c89-ba11-49df6e78ae85",
      name = "250Mbs 24Hrs (Buy Once)",
      category = OfferCategory.DATA,
      triggerAmount = 20.0,
      ussdCode = "*180*5*2*n*2*1#",
      isAdvanced = true,
      limitActiveHours = false
    ),
    OfferItem(
      id = "51a7898c-1b18-4fe3-9207-7cab211c68a4",
      name = "300 Mins Monthly",
      category = OfferCategory.MINUTES,
      triggerAmount = 500.0,
      ussdCode = "*180*5*2*n*0*2*1#",
      isAdvanced = true,
      limitActiveHours = false
    ),
    OfferItem(
      id = "2ac2b162-4f4a-49a7-a7b9-49d68ee2e362",
      name = "350 flex mins",
      category = OfferCategory.MINUTES,
      triggerAmount = 22.0,
      ussdCode = "*444*5*1*3*n*2*1#",
      isAdvanced = true,
      limitActiveHours = false
    ),
    OfferItem(
      id = "32e65341-cb3b-4bce-be4c-dbb0dd047fe8",
      name = "3500Sms 30Days",
      category = OfferCategory.SMS,
      triggerAmount = 210.0,
      ussdCode = "*188*8*3*2*n*1*2#",
      isAdvanced = true,
      limitActiveHours = false
    ),
    OfferItem(
      id = "fdcb9e4f-121b-4f84-90fe-49935fafccb8",
      name = "400MBS",
      category = OfferCategory.DATA,
      triggerAmount = 49.0,
      ussdCode = "*180*5*2*n*4*1#",
      isAdvanced = true,
      limitActiveHours = false
    ),
    OfferItem(
      id = "62dc1a7c-4fdb-4677-b82b-0af303628545",
      name = "400mbs (Buy once)",
      category = OfferCategory.DATA,
      triggerAmount = 24.0,
      ussdCode = "*180*5*2*n*1*1#",
      isAdvanced = true,
      limitActiveHours = false
    ),
    OfferItem(
      id = "3a22bfcc-4792-4550-a8f4-482ad75a6aa9",
      name = "400mbs (many times)",
      category = OfferCategory.DATA,
      triggerAmount = 24.0,
      ussdCode = "*544*6*8*n*00*1*0*1*1#",
      isAdvanced = true,
      limitActiveHours = false
    ),
    OfferItem(
      id = "d2bd02c6-479f-4cc8-b65a-39eccd609540",
      name = "400mins +400sms",
      category = OfferCategory.MINUTES,
      triggerAmount = 550.0,
      ussdCode = "*544*13*6*9*n*1*4*2*1#",
      isAdvanced = true,
      limitActiveHours = false
    ),
    OfferItem(
      id = "1807dfa2-d15b-466b-a1bc-6d2cd4ff1063",
      name = "45 mins 3Hrs",
      category = OfferCategory.MINUTES,
      triggerAmount = 22.0,
      ussdCode = "*544*13*7*8*1*1*n*1*00*13*8*1*1#",
      isAdvanced = true,
      limitActiveHours = false
    ),
    OfferItem(
      id = "bf00ae7e-bea6-497a-acc2-10f4f6ee8710",
      name = "50 Minutes",
      category = OfferCategory.MINUTES,
      triggerAmount = 51.0,
      ussdCode = "*444*7*9*n*6*2*1#",
      isAdvanced = true,
      limitActiveHours = false
    ),
    OfferItem(
      id = "550628fb-f39c-4198-9876-40eb3a4fed1c",
      name = "5Gb 3Days",
      category = OfferCategory.DATA,
      triggerAmount = 280.0,
      ussdCode = "*544*12*3*1*n*1*1#",
      isAdvanced = true,
      limitActiveHours = false
    ),
    OfferItem(
      id = "ea09d86c-d3ce-4093-8a6c-333566b3d7f7",
      name = "60 MINS MIDNIGHT",
      category = OfferCategory.MINUTES,
      triggerAmount = 51.0,
      ussdCode = "*444*11*8*1*1*n*1*00*#*7*2*1#",
      isAdvanced = true,
      limitActiveHours = false
    ),
    OfferItem(
      id = "de9d08c0-b696-42bc-a3a9-e3b55267f486",
      name = "60 Mins Midnyt",
      category = OfferCategory.MINUTES,
      triggerAmount = 51.0,
      ussdCode = "*544*13*7*8*1*1*n*1*00*13*8*2*1#",
      isAdvanced = true,
      limitActiveHours = false
    ),
    OfferItem(
      id = "30ea6a0c-578d-4fff-94b7-813f00fb0ba2",
      name = "750 mb (Buy Once )",
      category = OfferCategory.DATA,
      triggerAmount = 53.0,
      ussdCode = "*180*5*2*n*3*1#",
      isAdvanced = true,
      limitActiveHours = false
    ),
    OfferItem(
      id = "74ea011a-c07b-4b89-accd-1f46673e4114",
      name = "750 Mbs PATA MORE",
      category = OfferCategory.DATA,
      triggerAmount = 54.0,
      ussdCode = "*544*1*1*5*n*4*1#",
      isAdvanced = true,
      limitActiveHours = false
    ),
    OfferItem(
      id = "edb9142c-698f-42e0-869b-5a52f6e2cb9c",
      name = "7GB MONTLY",
      category = OfferCategory.DATA,
      triggerAmount = 500.0,
      ussdCode = "*180*5*2*n*0*3*1#",
      isAdvanced = true,
      limitActiveHours = false
    ),
    OfferItem(
      id = "c61d7dc4-efbc-47a4-bc68-c3d7f047eb97",
      name = "800 Mins Monthly",
      category = OfferCategory.MINUTES,
      triggerAmount = 1010.0,
      ussdCode = "*180*5*2*n*0*4*1#",
      isAdvanced = true,
      limitActiveHours = false
    ),
    OfferItem(
      id = "309049ac-6b8d-4d7a-b2b6-883089bcc72e",
      name = "8Gb+400Mins Monthly",
      category = OfferCategory.DATA,
      triggerAmount = 1020.0,
      ussdCode = "*180*5*2*n*0*6*1#",
      isAdvanced = true,
      limitActiveHours = false
    ),
    OfferItem(
      id = "91663b23-3572-4134-86b8-23000d3b7110",
      name = "900Mbs Midnyt",
      category = OfferCategory.DATA,
      triggerAmount = 56.0,
      ussdCode = "*544*5*8*n*00*1*0*6*1#",
      isAdvanced = true,
      limitActiveHours = false
    )
  )

  private val _offers = MutableStateFlow(defaultOffers)
  val offers: StateFlow<List<OfferItem>> = _offers.asStateFlow()

  private val _messages = MutableStateFlow<List<MessageItem>>(emptyList())
  val messages: StateFlow<List<MessageItem>> = _messages.asStateFlow()

  private val _connectedDevices = MutableStateFlow<List<ConnectedDevice>>(emptyList())
  val connectedDevices: StateFlow<List<ConnectedDevice>> = _connectedDevices.asStateFlow()

  private val _deviceRoutings = MutableStateFlow<Map<String, DeviceRoutingConfig>>(emptyMap())
  val deviceRoutings: StateFlow<Map<String, DeviceRoutingConfig>> = _deviceRoutings.asStateFlow()

  private val _nextDeviceRouting = MutableStateFlow(DeviceRoutingConfig(forwardAll = true))
  val nextDeviceRouting: StateFlow<DeviceRoutingConfig> = _nextDeviceRouting.asStateFlow()

  private val _settings = MutableStateFlow(AppSettings())
  val settings: StateFlow<AppSettings> = _settings.asStateFlow()

  private val _isServiceRunning = MutableStateFlow(true)
  val isServiceRunning: StateFlow<Boolean> = _isServiceRunning.asStateFlow()

  private val _subscriptionStatus = MutableStateFlow(SubscriptionStatus())
  val subscriptionStatus: StateFlow<SubscriptionStatus> = _subscriptionStatus.asStateFlow()

  private val _isFetchingPackages = MutableStateFlow(false)
  val isFetchingPackages: StateFlow<Boolean> = _isFetchingPackages.asStateFlow()

  private val _availableUpdate = MutableStateFlow<AppUpdateInfo?>(null)
  val availableUpdate: StateFlow<AppUpdateInfo?> = _availableUpdate.asStateFlow()

  private val _showUpdatePopup = MutableStateFlow(false)
  val showUpdatePopup: StateFlow<Boolean> = _showUpdatePopup.asStateFlow()

  private val _isCheckingUpdates = MutableStateFlow(false)
  val isCheckingUpdates: StateFlow<Boolean> = _isCheckingUpdates.asStateFlow()

  private val _updateStatusMessage = MutableStateFlow<String?>(null)
  val updateStatusMessage: StateFlow<String?> = _updateStatusMessage.asStateFlow()

  @Volatile
  private var snoozedUpdateSignature: String? = null

  @Volatile
  private var lastUpdateCheckMs: Long = 0L

  fun init(context: Context) {
    val appCtx = context.applicationContext
    HotspotBridgeServer.bindContext(appCtx)
    val sp = appCtx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    if (prefs === sp) return
    appContext = appCtx
    prefs = sp

    // Anchor installation timestamp once so older SMS messages before install are never scanned
    val savedInstallTime = sp.getLong(KEY_INSTALL_TIME_MS, 0L)
    if (savedInstallTime > 0L) {
      installTimestampMs = savedInstallTime
    } else {
      val pkgInstallTime = try {
        appCtx.packageManager.getPackageInfo(appCtx.packageName, 0).firstInstallTime
      } catch (_: Exception) {
        System.currentTimeMillis()
      }
      val resolvedTime = if (pkgInstallTime > 0L) pkgInstallTime else System.currentTimeMillis()
      installTimestampMs = resolvedTime
      sp.edit().putLong(KEY_INSTALL_TIME_MS, resolvedTime).apply()
    }

    lastScannedSmsId = sp.getLong(KEY_LAST_SCANNED_SMS_ID, 0L)
    _isServiceRunning.value = sp.getBoolean(KEY_SERVICE_RUNNING, true)

    val savedKeys = sp.getStringSet(KEY_PROCESSED_SMS_KEYS, emptySet()) ?: emptySet()
    processedKeys.addAll(savedKeys)

    loadPersistedOffers(sp)
    loadPersistedMessages(sp)
    loadPersistedSettings(sp)
    loadPersistedSubscriptionAndPlans(sp)
    loadPersistedDeviceRoutings(sp)
    registerNetworkConnectivityObserver(appCtx)
  }

  private fun isTrialSubscription(planName: String?, status: String? = null): Boolean {
    val nameLower = planName?.lowercase(Locale.ROOT).orEmpty()
    val statusLower = status?.lowercase(Locale.ROOT).orEmpty()
    return nameLower.contains("trial") ||
      nameLower.contains("free") ||
      statusLower.contains("trial") ||
      statusLower.contains("free")
  }

  private fun filterPaidPlans(plans: List<SubscriptionPlanDto>): List<SubscriptionPlanDto> {
    return plans.filter { plan ->
      plan.airtimePrice > 0 &&
        !plan.name.contains("trial", ignoreCase = true) &&
        !plan.name.contains("free", ignoreCase = true) &&
        !plan.description.contains("free trial", ignoreCase = true)
    }
  }

  private fun loadPersistedSubscriptionAndPlans(sp: SharedPreferences) {
    sp.getString(KEY_ADMIN_PHONE, null)?.takeIf { it.isNotBlank() }?.let {
      _adminSambazaPhone.value = it
    }
    sp.getString(KEY_SAMBAZA_TEMPLATE, null)?.takeIf { it.isNotBlank() }?.let {
      _sambazaUssdTemplate.value = it
    }
    sp.getString(KEY_PLANS_JSON, null)?.let { json ->
      try {
        val type = Types.newParameterizedType(List::class.java, SubscriptionPlanDto::class.java)
        val adapter = moshi.adapter<List<SubscriptionPlanDto>>(type)
        adapter.fromJson(json)?.let { parsed ->
          val paidPlans = filterPaidPlans(parsed)
          if (paidPlans.isNotEmpty()) {
            _subscriptionPlans.value = paidPlans
          }
        }
      } catch (_: Exception) {}
    }
    val subPlan = sp.getString(KEY_SUB_PLAN_NAME, "None") ?: "None"
    val subExpires = sp.getLong(KEY_SUB_EXPIRES_MS, 0L)
    if (isTrialSubscription(subPlan)) {
      sp.edit()
        .remove(KEY_SUB_PLAN_NAME)
        .remove(KEY_SUB_EXPIRES_MS)
        .apply()
      refreshSubscriptionStatus("None", 0L)
    } else {
      refreshSubscriptionStatus(subPlan, subExpires)
    }
  }

  private fun saveSubscriptionConfig(
    adminPhone: String?,
    template: String?,
    plans: List<SubscriptionPlanDto>?
  ) {
    val sp = prefs ?: return
    val edit = sp.edit()
    if (!adminPhone.isNullOrBlank()) edit.putString(KEY_ADMIN_PHONE, adminPhone)
    if (!template.isNullOrBlank()) edit.putString(KEY_SAMBAZA_TEMPLATE, template)
    val paidPlans = plans?.let(::filterPaidPlans)
    if (!paidPlans.isNullOrEmpty()) {
      try {
        val type = Types.newParameterizedType(List::class.java, SubscriptionPlanDto::class.java)
        val adapter = moshi.adapter<List<SubscriptionPlanDto>>(type)
        edit.putString(KEY_PLANS_JSON, adapter.toJson(paidPlans))
      } catch (_: Exception) {}
    }
    edit.apply()
  }

  private fun refreshSubscriptionStatus(planName: String, expiresEpochMs: Long) {
    val now = System.currentTimeMillis()
    val isTrial = isTrialSubscription(planName)
    val remainingMs = if (isTrial) 0L else expiresEpochMs - now
    val isActive = !isTrial && remainingMs > 0L
    val daysLeft = if (isActive) {
      ceil(remainingMs.toDouble() / 86_400_000.0).toInt().coerceAtLeast(1)
    } else {
      0
    }
    _subscriptionStatus.value = SubscriptionStatus(
      isActive = isActive,
      planName = if (isActive) planName else "None",
      expiresEpochMs = if (isActive) expiresEpochMs else 0L,
      daysLeft = daysLeft
    )
  }

  fun hasActiveSubscription(): Boolean {
    val sub = _subscriptionStatus.value
    val now = System.currentTimeMillis()
    if (!sub.isActive || isTrialSubscription(sub.planName) || sub.expiresEpochMs <= now) {
      if (sub.isActive) {
        prefs?.edit()
          ?.remove(KEY_SUB_PLAN_NAME)
          ?.remove(KEY_SUB_EXPIRES_MS)
          ?.apply()
        refreshSubscriptionStatus("None", 0L)
      }
      return false
    }
    return true
  }

  private fun registerNetworkConnectivityObserver(context: Context) {
    if (networkCallbackRegistered) return
    val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return
    try {
      // Immediate fetch if already online
      val caps = cm.getNetworkCapabilities(cm.activeNetwork)
      if (caps?.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) == true) {
        repoScope.launch {
          fetchSubscriptionPackages()
          checkForUpdates(manual = false)
        }
      }

      cm.registerDefaultNetworkCallback(object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) {
          repoScope.launch {
            fetchSubscriptionPackages()
            checkForUpdates(manual = false)
          }
        }

        override fun onCapabilitiesChanged(network: Network, networkCapabilities: NetworkCapabilities) {
          if (networkCapabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)) {
            repoScope.launch {
              fetchSubscriptionPackages()
              checkForUpdates(manual = false)
            }
          }
        }
      })
      networkCallbackRegistered = true
    } catch (_: Exception) {}
  }

  suspend fun checkForUpdates(manual: Boolean = false): AppUpdateInfo? {
    val now = System.currentTimeMillis()
    if (!manual && now - lastUpdateCheckMs < 60_000L && _availableUpdate.value == null) {
      return _availableUpdate.value
    }
    if (_isCheckingUpdates.value) return _availableUpdate.value
    _isCheckingUpdates.value = true
    return try {
      val response = AuthApiService.instance.checkUpdates(
        appType = "forwarder",
        versionCode = BuildConfig.VERSION_CODE,
        versionName = BuildConfig.VERSION_NAME
      )
      lastUpdateCheckMs = System.currentTimeMillis()
      if (response.isSuccessful) {
        val rawBody = response.body()?.string().orEmpty()
        val parsed = AppUpdateChecker.parseUpdateResponse(
          rawJson = rawBody,
          expectedApp = "forwarder",
          currentVersionCode = BuildConfig.VERSION_CODE,
          currentVersionName = BuildConfig.VERSION_NAME
        )
        _availableUpdate.value = parsed
        if (parsed != null) {
          val label = parsed.versionName.ifBlank { parsed.versionCode.toString() }
          _updateStatusMessage.value = "Version $label is available"
          if (manual || snoozedUpdateSignature != parsed.versionSignature) {
            _showUpdatePopup.value = true
          }
        } else {
          _showUpdatePopup.value = false
          _updateStatusMessage.value = if (manual) "You are running the latest version (${BuildConfig.VERSION_NAME})" else null
        }
        parsed
      } else {
        if (manual) {
          _updateStatusMessage.value = "Could not check updates (HTTP ${response.code()})"
        }
        null
      }
    } catch (_: Exception) {
      if (manual) {
        _updateStatusMessage.value = "Network error while checking updates"
      }
      null
    } finally {
      _isCheckingUpdates.value = false
    }
  }

  fun dismissUpdatePopupForLater() {
    _availableUpdate.value?.let { snoozedUpdateSignature = it.versionSignature }
    _showUpdatePopup.value = false
  }

  data class PendingSambazaAttempt(
    val plan: SubscriptionPlanDto,
    val adminPhone: String,
    val startedAtMs: Long
  )

  @Volatile
  private var pendingSambazaAttempt: PendingSambazaAttempt? = null

  fun beginPendingSambazaAttempt(plan: SubscriptionPlanDto, adminPhone: String) {
    val cleanPhone = adminPhone.trim()
    pendingSambazaAttempt = PendingSambazaAttempt(
      plan = plan,
      adminPhone = cleanPhone,
      startedAtMs = System.currentTimeMillis()
    )
    prefs?.edit()
      ?.putString("pending_sambaza_plan_name", plan.name)
      ?.putInt("pending_sambaza_plan_days", plan.durationDays)
      ?.putInt("pending_sambaza_plan_price", plan.airtimePrice)
      ?.putString("pending_sambaza_phone", cleanPhone)
      ?.putLong("pending_sambaza_ts", System.currentTimeMillis())
      ?.apply()
  }

  fun clearPendingSambazaAttempt() {
    pendingSambazaAttempt = null
    prefs?.edit()
      ?.remove("pending_sambaza_plan_name")
      ?.remove("pending_sambaza_plan_days")
      ?.remove("pending_sambaza_plan_price")
      ?.remove("pending_sambaza_phone")
      ?.remove("pending_sambaza_ts")
      ?.apply()
  }

  fun getActivePendingSambazaAttempt(): PendingSambazaAttempt? {
    val inMemory = pendingSambazaAttempt
    val attempt = if (inMemory != null) {
      inMemory
    } else {
      val sp = prefs ?: return null
      val planName = sp.getString("pending_sambaza_plan_name", null) ?: return null
      val days = sp.getInt("pending_sambaza_plan_days", 0)
      val price = sp.getInt("pending_sambaza_plan_price", 0)
      val phone = sp.getString("pending_sambaza_phone", "") ?: ""
      val ts = sp.getLong("pending_sambaza_ts", 0L)
      if (days <= 0 || ts <= 0L) null else PendingSambazaAttempt(
        plan = SubscriptionPlanDto(0, planName, "", days, price, false),
        adminPhone = phone,
        startedAtMs = ts
      )
    }
    if (attempt != null && System.currentTimeMillis() - attempt.startedAtMs <= 10 * 60_000L) {
      return attempt
    }
    return null
  }

  fun tryActivateFromSambazaSms(
    sender: String,
    body: String,
    timestampMs: Long
  ): SubscriptionPlanDto? {
    val pending = getActivePendingSambazaAttempt() ?: return null
    if (timestampMs > 0L && timestampMs < pending.startedAtMs - 15_000L) return null
    val lowerBody = body.lowercase(Locale.ROOT)
    val upperSender = sender.trim().uppercase(Locale.ROOT)

    val failureIndicators = listOf(
      "insufficient",
      "not enough",
      "low balance",
      "balance is low",
      "failed",
      "unable",
      "invalid",
      "cannot",
      "error",
      "declined",
      "exceeded",
      "not allowed",
      "sorry",
      "try again",
      "unsuccessful",
      "less than",
      "cancelled",
      "canceled"
    )
    if (failureIndicators.any { lowerBody.contains(it) }) return null

    val fromCarrier = upperSender == "140" ||
      upperSender.contains("140") ||
      upperSender.contains("SAFARICOM") ||
      upperSender.contains("SAMBAZA") ||
      upperSender.contains("AIRTEL")
    val mentionsTransfer = lowerBody.contains("sambaza") ||
      ((lowerBody.contains("airtime") || lowerBody.contains("ksh") || lowerBody.contains("sh")) &&
        (lowerBody.contains("transfer") || lowerBody.contains("transferred") ||
          lowerBody.contains("sent") || lowerBody.contains("credited") ||
          lowerBody.contains("successfully")))
    if (!fromCarrier && !lowerBody.contains("sambaza")) return null
    if (!mentionsTransfer) return null

    val adminDigits9 = pending.adminPhone.filter { it.isDigit() }.takeLast(9)
    val bodyDigits = body.filter { it.isDigit() }
    val phoneMatched = adminDigits9.length >= 9 && bodyDigits.contains(adminDigits9)
    val priceStr = pending.plan.airtimePrice.toString()
    val amountMatched = Regex("\\b$priceStr\\b").containsMatchIn(body)
    if (!phoneMatched && !amountMatched) return null

    activateSubscriptionFromSambaza(pending.plan)
    clearPendingSambazaAttempt()
    return pending.plan
  }

  fun tryActivateFromSambazaPopup(popupText: String): Pair<SubscriptionPlanDto, String>? {
    val pending = getActivePendingSambazaAttempt() ?: return null
    val (ok, _) = isSambazaResponseSuccessful(true, popupText)
    if (!ok) return null
    val lower = popupText.lowercase(Locale.ROOT)
    val positiveWords = listOf(
      "transfer", "transferred", "sent", "successful", "successfully",
      "sambaza", "confirmed", "processed", "received", "will receive an sms"
    )
    if (positiveWords.none { lower.contains(it) }) return null
    activateSubscriptionFromSambaza(pending.plan)
    clearPendingSambazaAttempt()
    return pending.plan to popupText
  }

  fun isSambazaResponseSuccessful(ussdSuccess: Boolean, responseText: String): Pair<Boolean, String> {
    val clean = responseText.trim()
    val lower = clean.lowercase(Locale.ROOT)
    val failureIndicators = listOf(
      "insufficient",
      "not enough",
      "low balance",
      "balance is low",
      "failed",
      "unable",
      "invalid",
      "cannot",
      "error",
      "declined",
      "exceeded",
      "not allowed",
      "sorry",
      "try again",
      "unsuccessful",
      "less than",
      "cancelled",
      "canceled"
    )
    val matchedFailure = failureIndicators.firstOrNull { lower.contains(it) }
    if (matchedFailure != null) {
      return false to clean
    }
    if (!ussdSuccess) {
      return false to clean.ifBlank { "USSD execution failed" }
    }
    if (clean.isBlank()) {
      return false to "Empty USSD response"
    }
    return true to clean
  }

  fun activateSubscriptionFromSambaza(plan: SubscriptionPlanDto) {
    val now = System.currentTimeMillis()
    val currentExpires = _subscriptionStatus.value.expiresEpochMs
    val base = maxOf(now, currentExpires)
    val newExpires = base + plan.durationDays * 86_400_000L
    prefs?.edit()
      ?.putString(KEY_SUB_PLAN_NAME, plan.name)
      ?.putLong(KEY_SUB_EXPIRES_MS, newExpires)
      ?.apply()
    refreshSubscriptionStatus(plan.name, newExpires)
  }

  private fun loadPersistedOffers(sp: SharedPreferences) {
    val json = sp.getString(KEY_OFFERS_JSON, null) ?: return
    try {
      offersListAdapter.fromJson(json)?.let { _offers.value = it }
    } catch (_: Exception) {}
  }

  private fun saveOffers(list: List<OfferItem>) {
    val sp = prefs ?: return
    repoScope.launch(persistDispatcher) {
      try {
        sp.edit().putString(KEY_OFFERS_JSON, offersListAdapter.toJson(list)).apply()
      } catch (_: Exception) {}
    }
  }

  private fun loadPersistedMessages(sp: SharedPreferences) {
    val json = sp.getString(KEY_MESSAGES_JSON, null) ?: return
    try {
      messagesListAdapter.fromJson(json)?.let { _messages.value = it }
    } catch (_: Exception) {}
  }

  private fun saveMessages(list: List<MessageItem>) {
    val sp = prefs ?: return
    val snapshot = list.take(300)
    repoScope.launch(persistDispatcher) {
      try {
        sp.edit().putString(KEY_MESSAGES_JSON, messagesListAdapter.toJson(snapshot)).apply()
      } catch (_: Exception) {}
    }
  }

  private fun loadPersistedSettings(sp: SharedPreferences) {
    val json = sp.getString(KEY_SETTINGS_JSON, null)
    if (json != null) {
      try {
        settingsAdapter.fromJson(json)?.let { _settings.value = it }
      } catch (_: Exception) {}
    }
    if (!sp.getBoolean(KEY_MPESA_DEFAULTS_MIGRATED, false)) {
      val current = _settings.value
      val migrated = if (!current.processMpesa && !current.processTill && !current.processPaybill) {
        current.copy(processMpesa = true, processTill = true, processPaybill = true)
      } else {
        current
      }
      _settings.value = migrated
      sp.edit()
        .putBoolean(KEY_MPESA_DEFAULTS_MIGRATED, true)
        .putString(KEY_SETTINGS_JSON, settingsAdapter.toJson(migrated))
        .apply()
    }
  }

  private fun saveSettings(appSettings: AppSettings) {
    val sp = prefs ?: return
    repoScope.launch(persistDispatcher) {
      try {
        sp.edit().putString(KEY_SETTINGS_JSON, settingsAdapter.toJson(appSettings)).apply()
      } catch (_: Exception) {}
    }
  }

  fun updateLastScannedSmsId(smsId: Long) {
    if (smsId > lastScannedSmsId) {
      lastScannedSmsId = smsId
      val sp = prefs ?: return
      repoScope.launch(persistDispatcher) {
        sp.edit().putLong(KEY_LAST_SCANNED_SMS_ID, smsId).apply()
      }
    }
  }

  /**
   * Atomically checks and claims SMS keys so a message can NEVER be processed or resent twice.
   * Returns true if claimed now (new message), false if already processed before.
   */
  fun tryClaimSms(vararg keys: String?): Boolean {
    val validKeys = keys.filterNotNull().filter { it.isNotBlank() }
    if (validKeys.isEmpty()) return false
    var shouldPersist = false
    val claimed: Boolean
    synchronized(dedupLock) {
      if (validKeys.any { processedKeys.contains(it) }) {
        if (processedKeys.addAll(validKeys)) {
          shouldPersist = true
        }
        claimed = false
      } else {
        processedKeys.addAll(validKeys)
        shouldPersist = true
        claimed = true
      }
    }
    if (shouldPersist) {
      val sp = prefs
      if (sp != null) {
        repoScope.launch(persistDispatcher) {
          val copy = synchronized(dedupLock) { HashSet(processedKeys) }
          sp.edit().putStringSet(KEY_PROCESSED_SMS_KEYS, copy).apply()
        }
      }
    }
    return claimed
  }

  fun addMessage(item: MessageItem) {
    var updatedList: List<MessageItem> = emptyList()
    _messages.update { current ->
      updatedList = listOf(item) + current
      updatedList
    }
    saveMessages(updatedList)
  }

  fun updateMessageStatus(messageId: String, status: MessageStatus, details: String, updatedBody: String? = null, resolvedPhone: String? = null, offerName: String? = null) {
    var updatedList: List<MessageItem> = emptyList()
    _messages.update { current ->
      updatedList = current.map { msg ->
        if (msg.id == messageId) {
          msg.copy(
            status = status,
            details = details,
            body = updatedBody ?: msg.body,
            customerPhone = resolvedPhone ?: msg.customerPhone,
            triggerOfferName = offerName ?: msg.triggerOfferName
          )
        } else msg
      }
      updatedList
    }
    saveMessages(updatedList)
  }

  fun upsertConnectedDevice(device: ConnectedDevice) {
    _connectedDevices.update { current ->
      val existing = current.find { it.id == device.id }
      if (existing != null) {
        current.map { if (it.id == device.id) device else it }
      } else {
        current + device
      }
    }
  }

  fun setDeviceConnectionStatus(deviceId: String, connected: Boolean) {
    var previousList: List<ConnectedDevice> = emptyList()
    var updatedList: List<ConnectedDevice> = emptyList()
    var transitionedToDisconnected = false
    _connectedDevices.update { current ->
      previousList = current
      var changed = false
      val updated = current.map { dev ->
        if (dev.id == deviceId && dev.isConnected != connected) {
          changed = true
          if (!connected) transitionedToDisconnected = true
          dev.copy(isConnected = connected)
        } else {
          dev
        }
      }
      updatedList = if (changed) updated else current
      updatedList
    }
    if (transitionedToDisconnected) {
      com.example.network.DisconnectAlarmManager.onDevicesUpdated(
        context = appContext,
        previous = previousList,
        current = updatedList,
        alarmEnabled = _settings.value.disconnectAlarmEnabled
      )
    }
  }

  fun markAllDevicesDisconnected() {
    var previousList: List<ConnectedDevice> = emptyList()
    var updatedList: List<ConnectedDevice> = emptyList()
    var changed = false
    _connectedDevices.update { current ->
      previousList = current
      if (current.none { it.isConnected }) {
        updatedList = current
        current
      } else {
        changed = true
        updatedList = current.map { if (it.isConnected) it.copy(isConnected = false) else it }
        updatedList
      }
    }
    if (changed && _isServiceRunning.value) {
      com.example.network.DisconnectAlarmManager.onDevicesUpdated(
        context = appContext,
        previous = previousList,
        current = updatedList,
        alarmEnabled = _settings.value.disconnectAlarmEnabled
      )
    }
  }

  fun deleteDevice(deviceId: String) {
    _connectedDevices.update { current ->
      current.filterNot { it.id == deviceId }
    }
    var updatedMap: Map<String, DeviceRoutingConfig> = emptyMap()
    var removedRouting = false
    _deviceRoutings.update { current ->
      if (current.containsKey(deviceId)) {
        removedRouting = true
        updatedMap = current - deviceId
        updatedMap
      } else {
        current
      }
    }
    if (removedRouting) {
      saveDeviceRoutings(updatedMap)
    }
    HotspotBridgeServer.removeDevice(deviceId)
  }

  private fun loadPersistedDeviceRoutings(sp: SharedPreferences) {
    sp.getString(KEY_DEVICE_ROUTINGS_JSON, null)?.let { json ->
      try {
        deviceRoutingsMapAdapter.fromJson(json)?.let { _deviceRoutings.value = it }
      } catch (_: Exception) {}
    }
    sp.getString(KEY_NEXT_DEVICE_ROUTING_JSON, null)?.let { json ->
      try {
        deviceRoutingAdapter.fromJson(json)?.let { _nextDeviceRouting.value = it }
      } catch (_: Exception) {}
    }
    if (!sp.getBoolean(KEY_FORWARD_ALL_DEFAULT_MIGRATED, false)) {
      val updatedMap = _deviceRoutings.value.mapValues { (_, cfg) ->
        if (!cfg.forwardAll && cfg.selectedCategories.isEmpty() && cfg.selectedOfferIds.isEmpty()) {
          cfg.copy(forwardAll = true)
        } else {
          cfg
        }
      }
      _deviceRoutings.value = updatedMap
      val nextCfg = _nextDeviceRouting.value
      val migratedNext = if (!nextCfg.forwardAll && nextCfg.selectedCategories.isEmpty() && nextCfg.selectedOfferIds.isEmpty()) {
        nextCfg.copy(forwardAll = true)
      } else {
        nextCfg
      }
      _nextDeviceRouting.value = migratedNext
      sp.edit()
        .putBoolean(KEY_FORWARD_ALL_DEFAULT_MIGRATED, true)
        .putString(KEY_DEVICE_ROUTINGS_JSON, deviceRoutingsMapAdapter.toJson(updatedMap))
        .putString(KEY_NEXT_DEVICE_ROUTING_JSON, deviceRoutingAdapter.toJson(migratedNext))
        .apply()
    }
  }

  private fun saveDeviceRoutings(map: Map<String, DeviceRoutingConfig>) {
    val sp = prefs ?: return
    repoScope.launch(persistDispatcher) {
      try {
        sp.edit().putString(KEY_DEVICE_ROUTINGS_JSON, deviceRoutingsMapAdapter.toJson(map)).apply()
      } catch (_: Exception) {}
    }
  }

  private fun saveNextDeviceRouting(config: DeviceRoutingConfig) {
    val sp = prefs ?: return
    repoScope.launch(persistDispatcher) {
      try {
        sp.edit().putString(KEY_NEXT_DEVICE_ROUTING_JSON, deviceRoutingAdapter.toJson(config)).apply()
      } catch (_: Exception) {}
    }
  }

  fun setNextDeviceRouting(config: DeviceRoutingConfig) {
    val normalized = normalizeRoutingConfig(config)
    _nextDeviceRouting.value = normalized
    saveNextDeviceRouting(normalized)
    HotspotBridgeServer.notifyOffersOrRoutingChanged()
  }

  fun setDeviceRouting(deviceId: String, config: DeviceRoutingConfig) {
    val normalized = normalizeRoutingConfig(config)
    var updatedMap: Map<String, DeviceRoutingConfig> = emptyMap()
    _deviceRoutings.update { current ->
      updatedMap = current + (deviceId to normalized)
      updatedMap
    }
    saveDeviceRoutings(updatedMap)
    HotspotBridgeServer.notifyOffersOrRoutingChanged()
  }

  private fun normalizeRoutingConfig(config: DeviceRoutingConfig): DeviceRoutingConfig {
    val cats = config.selectedCategories.filter { it != OfferCategory.ALL }.distinct()
    val ids = config.selectedOfferIds.distinct()
    return config.copy(selectedCategories = cats, selectedOfferIds = ids)
  }

  fun getRoutingForDevice(deviceId: String): DeviceRoutingConfig {
    return _deviceRoutings.value[deviceId] ?: DeviceRoutingConfig(forwardAll = true)
  }

  fun getOffersForDevice(deviceId: String): List<OfferItem> {
    val routing = getRoutingForDevice(deviceId)
    val allOffers = _offers.value
    if (routing.forwardAll) return allOffers
    return allOffers.filter { offer ->
      offer.category in routing.selectedCategories || offer.id in routing.selectedOfferIds
    }
  }

  fun onDeviceConnected(
    deviceId: String,
    deviceName: String,
    address: String,
    forwardedCount: Int,
    explicitCategories: List<OfferCategory>? = null,
    explicitOfferIds: List<String>? = null
  ) {
    val hasExplicit = !explicitCategories.isNullOrEmpty() || !explicitOfferIds.isNullOrEmpty()
    if (hasExplicit) {
      setDeviceRouting(
        deviceId,
        DeviceRoutingConfig(
          forwardAll = false,
          selectedCategories = explicitCategories.orEmpty(),
          selectedOfferIds = explicitOfferIds.orEmpty()
        )
      )
    } else if (!_deviceRoutings.value.containsKey(deviceId)) {
      setDeviceRouting(deviceId, _nextDeviceRouting.value)
    }
    upsertConnectedDevice(
      ConnectedDevice(
        id = deviceId,
        name = deviceName,
        isConnected = true,
        forwardedSummary = if (forwardedCount > 0) "$forwardedCount forwarded" else "Ready on hotspot",
        totalForwarded = forwardedCount,
        address = address
      )
    )
  }

  fun doesDeviceAcceptCommand(
    deviceId: String,
    offerId: String?,
    offerCategory: OfferCategory?
  ): Boolean {
    val routing = getRoutingForDevice(deviceId)
    if (routing.forwardAll) return true
    if (offerId == null && offerCategory == null) return false
    if (offerCategory != null && offerCategory in routing.selectedCategories) return true
    if (offerId != null && offerId in routing.selectedOfferIds) return true
    return false
  }

  fun describeRouting(config: DeviceRoutingConfig, offers: List<OfferItem>): String {
    if (config.forwardAll) return "All Offers"
    val catLabels = config.selectedCategories
      .filter { it != OfferCategory.ALL }
      .map { cat ->
        when (cat) {
          OfferCategory.DATA -> "Data"
          OfferCategory.MINUTES -> "Minutes"
          OfferCategory.SMS -> "SMS"
          OfferCategory.TUNUKIWA -> "Tunukiwa"
          OfferCategory.ALL -> "All"
        }
      }
    val extraOfferNames = offers
      .filter { it.id in config.selectedOfferIds && it.category !in config.selectedCategories }
      .map { it.name }
    val parts = buildList {
      addAll(catLabels)
      when {
        extraOfferNames.size == 1 -> add(extraOfferNames.first())
        extraOfferNames.size > 1 -> add("${extraOfferNames.size} Offers")
      }
    }
    return if (parts.isEmpty()) "None Selected" else parts.joinToString(" • ")
  }

  fun setAuthState(state: AuthState) {
    _authState.value = state
  }

  fun setResetPhone(phone: String) {
    _resetPhone.value = phone
  }

  internal fun isDeviceOnlineForLogin(context: Context?): Boolean {
    if (context == null) return true
    return try {
      val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? android.net.ConnectivityManager
        ?: return true
      val network = cm.activeNetwork ?: return false
      val caps = cm.getNetworkCapabilities(network) ?: return false
      caps.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_INTERNET)
    } catch (_: Exception) {
      true
    }
  }

  internal fun formatLoginHttpError(code: Int, rawErrorBody: String?): String {
    val body = rawErrorBody?.trim().orEmpty()
    val extracted = if (body.startsWith("{")) {
      try {
        val json = org.json.JSONObject(body)
        json.optString("message", "").ifBlank { json.optString("error", "") }.trim()
      } catch (_: Exception) {
        ""
      }
    } else {
      body
    }
    return when {
      code in 500..599 -> "Connection error: Server is temporarily unavailable ($code). Please try again."
      code == 401 || code == 403 -> extracted.ifBlank { "Wrong phone number or password. Please check your credentials." }
      extracted.isNotBlank() -> extracted
      else -> "Wrong phone number or password. Please check your credentials."
    }
  }

  internal fun formatLoginException(e: Throwable): String {
    return when (e) {
      is java.net.UnknownHostException,
      is java.net.ConnectException,
      is java.net.NoRouteToHostException,
      is java.net.SocketTimeoutException,
      is java.io.InterruptedIOException,
      is javax.net.ssl.SSLException,
      is java.io.IOException -> "Connection error: Unable to reach the server. Check your internet connection and try again."
      else -> "Connection error: ${e.localizedMessage ?: "Unable to sign in right now. Check your internet connection."}"
    }
  }

  suspend fun login(phone: String, pass: String): Boolean {
    _authMessage.value = null
    if (!isDeviceOnlineForLogin(appContext)) {
      _authMessage.value = "Connection error: No internet connection. Please check your data or Wi-Fi and try again."
      return false
    }
    return try {
      val response = AuthApiService.instance.login(LoginRequest(phone, pass))
      if (response.isSuccessful && response.body() != null) {
        val body = response.body()!!
        _authToken.value = body.token
        _currentUser.value = body.user
        if (!body.adminSambazaPhone.isNullOrBlank()) {
          _adminSambazaPhone.value = body.adminSambazaPhone
        }
        if (!body.sambazaUssdTemplate.isNullOrBlank()) {
          _sambazaUssdTemplate.value = body.sambazaUssdTemplate
        }
        val paidPlans = body.subscriptionPlans?.let(::filterPaidPlans).orEmpty()
        if (paidPlans.isNotEmpty()) {
          _subscriptionPlans.value = paidPlans
        }
        saveSubscriptionConfig(body.adminSambazaPhone, body.sambazaUssdTemplate, paidPlans)
        body.user?.let { user ->
          if (!isTrialSubscription(user.planName, user.status) &&
            user.subscriptionExpiresEpochMs > _subscriptionStatus.value.expiresEpochMs
          ) {
            prefs?.edit()
              ?.putString(KEY_SUB_PLAN_NAME, user.planName)
              ?.putLong(KEY_SUB_EXPIRES_MS, user.subscriptionExpiresEpochMs)
              ?.apply()
            refreshSubscriptionStatus(user.planName, user.subscriptionExpiresEpochMs)
          }
        }
        _authMessage.value = body.message
        _authState.value = AuthState.LOGGED_IN
        fetchSubscriptionPackages()
        true
      } else {
        val errBody = try { response.errorBody()?.string() } catch (_: Exception) { null }
        _authMessage.value = formatLoginHttpError(response.code(), errBody)
        false
      }
    } catch (e: Exception) {
      _authMessage.value = formatLoginException(e)
      false
    }
  }

  suspend fun register(fullName: String, phone: String, pass: String): Boolean {
    return try {
      val response = AuthApiService.instance.register(RegisterRequest(fullName, phone, pass))
      if (response.isSuccessful && response.body() != null) {
        val body = response.body()!!
        _authToken.value = body.token
        _currentUser.value = body.user
        if (!body.adminSambazaPhone.isNullOrBlank()) {
          _adminSambazaPhone.value = body.adminSambazaPhone
        }
        if (!body.sambazaUssdTemplate.isNullOrBlank()) {
          _sambazaUssdTemplate.value = body.sambazaUssdTemplate
        }
        val paidPlans = body.subscriptionPlans?.let(::filterPaidPlans).orEmpty()
        if (paidPlans.isNotEmpty()) {
          _subscriptionPlans.value = paidPlans
        }
        saveSubscriptionConfig(body.adminSambazaPhone, body.sambazaUssdTemplate, paidPlans)
        // Never grant an automatic free trial on new registration
        prefs?.edit()
          ?.remove(KEY_SUB_PLAN_NAME)
          ?.remove(KEY_SUB_EXPIRES_MS)
          ?.apply()
        refreshSubscriptionStatus("None", 0L)
        _authMessage.value = body.message
        _authState.value = AuthState.LOGGED_IN
        fetchSubscriptionPackages()
        true
      } else {
        _authMessage.value = "Registration failed: ${response.errorBody()?.string() ?: "Phone already registered"}"
        false
      }
    } catch (e: Exception) {
      _authMessage.value = "Network error: ${e.localizedMessage}"
      false
    }
  }

  suspend fun fetchSubscriptionPackages(): Boolean {
    if (_isFetchingPackages.value) return false
    _isFetchingPackages.value = true
    return try {
      val token = _authToken.value
      val authHeader = token?.let { "Bearer $it" }
      val response = AuthApiService.instance.getSubscriptionPackages(authHeader)
      if (response.isSuccessful && response.body() != null) {
        val body = response.body()!!
        if (!body.adminSambazaPhone.isNullOrBlank()) {
          _adminSambazaPhone.value = body.adminSambazaPhone
        }
        if (!body.sambazaUssdTemplate.isNullOrBlank()) {
          _sambazaUssdTemplate.value = body.sambazaUssdTemplate
        }
        val paidPlans = body.subscriptionPlans?.let(::filterPaidPlans).orEmpty()
        if (paidPlans.isNotEmpty()) {
          _subscriptionPlans.value = paidPlans
        }
        saveSubscriptionConfig(body.adminSambazaPhone, body.sambazaUssdTemplate, paidPlans)
        true
      } else {
        false
      }
    } catch (_: Exception) {
      false
    } finally {
      _isFetchingPackages.value = false
    }
  }

  suspend fun forgotPassword(phone: String): Boolean {
    return try {
      val response = AuthApiService.instance.forgotPassword(ForgotPasswordRequest(phone))
      if (response.isSuccessful && response.body() != null) {
        _resetPhone.value = phone
        _authMessage.value = response.body()!!.message
        _authState.value = AuthState.RESET_PASSWORD
        true
      } else {
        _authMessage.value = "Error: Invalid phone number"
        false
      }
    } catch (e: Exception) {
      _authMessage.value = "Network error: ${e.localizedMessage}"
      false
    }
  }

  suspend fun resetPassword(phone: String, otp: String, newPass: String): Boolean {
    return try {
      val response = AuthApiService.instance.resetPassword(ResetPasswordRequest(phone, otp, newPass))
      if (response.isSuccessful && response.body() != null) {
        _authMessage.value = response.body()!!.message
        _authState.value = AuthState.LOGGED_OUT
        true
      } else {
        _authMessage.value = "Reset failed: Invalid OTP"
        false
      }
    } catch (e: Exception) {
      _authMessage.value = "Network error: ${e.localizedMessage}"
      false
    }
  }

  fun logout() {
    _authToken.value = null
    _currentUser.value = null
    _authState.value = AuthState.LOGGED_OUT
  }

  fun toggleService() {
    val newState = !_isServiceRunning.value
    _isServiceRunning.value = newState
    prefs?.edit()?.putBoolean(KEY_SERVICE_RUNNING, newState)?.apply()
    val ctx = appContext
    if (newState) {
      if (ctx != null) {
        com.example.service.B5gForegroundService.startService(ctx)
      } else {
        HotspotBridgeServer.start()
      }
    } else {
      if (ctx != null) {
        com.example.service.B5gForegroundService.stopService(ctx)
      } else {
        SmsScannerEngine.stop()
        HotspotBridgeServer.stop()
      }
    }
  }

  fun addOffer(offer: OfferItem) {
    var updatedList: List<OfferItem> = emptyList()
    _offers.update { current ->
      updatedList = listOf(offer) + current
      updatedList
    }
    saveOffers(updatedList)
    HotspotBridgeServer.notifyOffersOrRoutingChanged()
  }

  fun deleteOffer(offerId: String) {
    var updatedList: List<OfferItem> = emptyList()
    _offers.update { current ->
      updatedList = current.filter { it.id != offerId }
      updatedList
    }
    saveOffers(updatedList)
    HotspotBridgeServer.notifyOffersOrRoutingChanged()
  }

  fun updateOffer(updatedOffer: OfferItem) {
    var updatedList: List<OfferItem> = emptyList()
    _offers.update { current ->
      updatedList = current.map { if (it.id == updatedOffer.id) updatedOffer else it }
      updatedList
    }
    saveOffers(updatedList)
    HotspotBridgeServer.notifyOffersOrRoutingChanged()
  }

  data class OfferSyncBatchResult(
    val changed: Boolean,
    val appliedUpsertIds: List<String>,
    val appliedDeleteIds: List<String>
  )

  fun applyOfferSyncBatch(
    upserts: List<OfferItem>,
    deleteIds: List<String>,
    sourceDeviceId: String = ""
  ): OfferSyncBatchResult {
    val cleanDeletes = deleteIds.map { it.trim() }.filter { it.isNotBlank() }.toSet()
    val upsertList = upserts.filter { it.id.isNotBlank() }
    val upsertIds = upsertList.map { it.id }.toSet()
    var changed = false
    var updatedList: List<OfferItem> = emptyList()

    _offers.update { current ->
      val mutable = current.toMutableList()
      // Apply deletes first (skip any ID that is simultaneously being upserted in the same batch)
      for (delId in cleanDeletes) {
        if (delId in upsertIds) continue
        val removed = mutable.removeAll { it.id == delId }
        if (removed) changed = true
      }
      // Apply upserts (update in-place if present, prepend if new)
      for (offer in upsertList) {
        val idx = mutable.indexOfFirst { it.id == offer.id }
        if (idx >= 0) {
          if (mutable[idx] != offer) {
            mutable[idx] = offer
            changed = true
          }
        } else {
          mutable.add(0, offer)
          changed = true
        }
      }
      updatedList = mutable.toList()
      updatedList
    }

    // Keep explicit per-device routings clean on delete and ensure newly created offers from a Receiver stay visible to it
    var routingChanged = false
    var updatedRoutings: Map<String, DeviceRoutingConfig> = _deviceRoutings.value
    if (cleanDeletes.isNotEmpty() || (sourceDeviceId.isNotBlank() && upsertList.isNotEmpty())) {
      _deviceRoutings.update { current ->
        val next = current.toMutableMap()
        if (cleanDeletes.isNotEmpty()) {
          for ((devId, cfg) in current) {
            val filtered = cfg.selectedOfferIds.filterNot { it in cleanDeletes && it !in upsertIds }
            if (filtered.size != cfg.selectedOfferIds.size) {
              next[devId] = cfg.copy(selectedOfferIds = filtered)
              routingChanged = true
            }
          }
        }
        if (sourceDeviceId.isNotBlank() && upsertList.isNotEmpty()) {
          val srcCfg = next[sourceDeviceId]
          if (srcCfg != null && !srcCfg.forwardAll) {
            val extraIds = upsertList
              .filter { offer ->
                offer.category !in srcCfg.selectedCategories && offer.id !in srcCfg.selectedOfferIds
              }
              .map { it.id }
            if (extraIds.isNotEmpty()) {
              next[sourceDeviceId] = srcCfg.copy(
                selectedOfferIds = (srcCfg.selectedOfferIds + extraIds).distinct()
              )
              routingChanged = true
            }
          }
        }
        updatedRoutings = next.toMap()
        updatedRoutings
      }
    }

    if (changed) {
      saveOffers(updatedList)
    }
    if (routingChanged) {
      saveDeviceRoutings(updatedRoutings)
    }
    if (changed || routingChanged) {
      HotspotBridgeServer.notifyOffersOrRoutingChanged()
    }
    return OfferSyncBatchResult(
      changed = changed || routingChanged,
      appliedUpsertIds = upsertList.map { it.id },
      appliedDeleteIds = cleanDeletes.filterNot { it in upsertIds }
    )
  }

  fun updateSettings(newSettings: AppSettings) {
    _settings.value = newSettings
    saveSettings(newSettings)
    if (!newSettings.disconnectAlarmEnabled) {
      com.example.network.DisconnectAlarmManager.stopAlarm(appContext)
    }
    appContext?.let { SmsScannerEngine.onSettingsChanged(it) }
  }

  fun deleteMessages(messageIds: Set<String>) {
    if (messageIds.isEmpty()) return
    val deletedMessages = _messages.value.filter { it.id in messageIds }
    if (deletedMessages.isNotEmpty()) {
      synchronized(dedupLock) {
        for (msg in deletedMessages) {
          if (msg.txCode.isNotBlank()) {
            processedKeys.add("tx_${msg.txCode}")
          }
          processedKeys.add("fp_${msg.sender.uppercase()}_${msg.amount}_${msg.body.trim().hashCode()}")
          processedKeys.add("deleted_${msg.id}")
        }
      }
      val sp = prefs
      if (sp != null) {
        repoScope.launch(persistDispatcher) {
          val copy = synchronized(dedupLock) { HashSet(processedKeys) }
          sp.edit().putStringSet(KEY_PROCESSED_SMS_KEYS, copy).apply()
        }
      }
    }
    var updatedList: List<MessageItem> = emptyList()
    _messages.update { current ->
      updatedList = current.filterNot { it.id in messageIds }
      updatedList
    }
    saveMessages(updatedList)
  }

  fun retryMessage(messageId: String) {
    retryMessages(setOf(messageId))
  }

  fun retryMessages(messageIds: Set<String>) {
    if (!hasActiveSubscription()) return
    val ctx = appContext ?: return
    val toRetry = _messages.value.filter { it.id in messageIds }
    if (toRetry.isEmpty()) return
    var updatedList: List<MessageItem> = emptyList()
    _messages.update { current ->
      updatedList = current.map { msg ->
        if (msg.id in messageIds) {
          msg.copy(status = MessageStatus.PENDING, details = "Queued for lightning retry...")
        } else msg
      }
      updatedList
    }
    saveMessages(updatedList)
    SmsScannerEngine.enqueueExistingMessages(ctx, toRetry)
  }

  fun retryAllMissed() {
    if (!hasActiveSubscription()) return
    val missedIds = _messages.value
      .filter { it.status == MessageStatus.MISSED }
      .map { it.id }
      .toSet()
    if (missedIds.isNotEmpty()) {
      retryMessages(missedIds)
    }
  }

  fun resolveMaskedMessage(messageId: String, resolvedPhone: String, sourceLabel: String = "") {
    val ctx = appContext ?: return
    val msg = _messages.value.find { it.id == messageId } ?: return
    val cleanPhone = SmsScannerEngine.normalizeKenyanPhone(resolvedPhone).ifBlank { resolvedPhone }
    val updatedBody = SmsScannerEngine.fillFullPhoneInMessageBody(msg.body, cleanPhone, msg.senderName)
    if (_settings.value.autoSaveContacts && msg.senderName.isNotBlank()) {
      SmsScannerEngine.saveCustomerToAndroidContacts(ctx, msg.senderName, cleanPhone)
    }
    val viaTag = if (sourceLabel.isNotBlank()) " via $sourceLabel" else ""
    if (!hasActiveSubscription()) {
      updateMessageStatus(
        messageId = messageId,
        status = MessageStatus.MISSED,
        details = "Resolved ($cleanPhone$viaTag) • Subscription inactive — subscribe to forward",
        updatedBody = updatedBody,
        resolvedPhone = cleanPhone
      )
      return
    }
    updateMessageStatus(
      messageId = messageId,
      status = MessageStatus.PENDING,
      details = "Resolved ($cleanPhone$viaTag). Queued...",
      updatedBody = updatedBody,
      resolvedPhone = cleanPhone
    )
    SmsScannerEngine.enqueueExistingMessages(ctx, listOf(msg.copy(customerPhone = cleanPhone, body = updatedBody)))
  }

  @Synchronized
  fun resolveMaskedMessageIfStillMasked(
    messageId: String,
    resolvedPhone: String,
    sourceLabel: String = ""
  ): Boolean {
    val msg = _messages.value.find { it.id == messageId } ?: return false
    if (msg.status != MessageStatus.MASKED) return false
    resolveMaskedMessage(messageId, resolvedPhone, sourceLabel)
    return true
  }

  fun autoResolveExistingMaskedMessages(context: Context) {
    val maskedMessages = _messages.value.filter { it.status == MessageStatus.MASKED }
    for (msg in maskedMessages) {
      val contactPhone = SmsScannerEngine.lookupMaskedPhoneInContacts(
        context = context,
        maskedPhone = msg.customerPhone,
        senderName = msg.senderName
      )
      if (contactPhone != null) {
        resolveMaskedMessageIfStillMasked(msg.id, contactPhone, "Contacts")
      }
    }
  }

  private val nonPhoneCharRegex = Regex("[^0-9+]")

  private fun normalizePhoneForSearch(raw: String): String {
    val clean = raw.replace(nonPhoneCharRegex, "")
    return when {
      clean.startsWith("+254") && clean.length >= 13 -> "0" + clean.substring(4)
      clean.startsWith("254") && clean.length >= 12 -> "0" + clean.substring(3)
      else -> clean
    }.filter { it.isDigit() }
  }

  fun matchesMessageSearch(msg: MessageItem, query: String): Boolean {
    val q = query.trim()
    if (q.isBlank()) return true

    if (msg.txCode.contains(q, ignoreCase = true) ||
      msg.customerPhone.contains(q, ignoreCase = true) ||
      msg.senderName.contains(q, ignoreCase = true) ||
      msg.sender.contains(q, ignoreCase = true) ||
      msg.triggerOfferName.contains(q, ignoreCase = true) ||
      msg.body.contains(q, ignoreCase = true)
    ) {
      return true
    }

    val qDigits = q.filter { it.isDigit() }
    if (qDigits.length >= 4) {
      val qNormalized = normalizePhoneForSearch(qDigits)
      val msgPhoneNormalized = normalizePhoneForSearch(msg.customerPhone)
      val msgPhoneRaw = msg.customerPhone.filter { it.isDigit() }
      val bodyDigits = msg.body.filter { it.isDigit() }
      val qTail = qNormalized.removePrefix("0")
      if (msgPhoneNormalized.contains(qNormalized) ||
        msgPhoneRaw.contains(qDigits) ||
        bodyDigits.contains(qDigits) ||
        (qTail.length >= 4 && (msgPhoneNormalized.contains(qTail) || bodyDigits.contains(qTail)))
      ) {
        return true
      }
    }
    return false
  }
}
