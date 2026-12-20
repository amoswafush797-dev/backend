package com.example.ui.screens

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import android.telephony.SubscriptionManager
import android.telephony.TelephonyManager
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import coil.compose.AsyncImage
import androidx.compose.ui.platform.testTag
import com.example.model.AppSettings
import com.example.network.DisconnectAlarmManager
import com.example.service.ForwarderUssdAccessibilityBridge
import com.example.sms.SmsScannerEngine
import com.example.ui.theme.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private val SIM_SLOT_REGEX = Regex("(?:Slot|SIM)\\s*(\\d+)", RegexOption.IGNORE_CASE)
private val UnmatchedActionOptions = listOf("Ignore", "Forward to Device")
private val AppFontRows = AppFontOptions.chunked(2)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(
  settings: AppSettings,
  onBack: () -> Unit,
  onUpdateSettings: (AppSettings) -> Unit
) {
  val context = LocalContext.current
  val lifecycleOwner = LocalLifecycleOwner.current
  val scope = rememberCoroutineScope()

  var selectedSims by remember(settings) {
    mutableStateOf(
      settings.selectedSims.ifEmpty {
        listOfNotNull(settings.selectedSim.takeIf { it.isNotBlank() })
      }.toSet()
    )
  }
  var processMpesa by remember(settings) { mutableStateOf(settings.processMpesa) }
  var processTill by remember(settings) { mutableStateOf(settings.processTill) }
  var processPaybill by remember(settings) { mutableStateOf(settings.processPaybill) }
  var autoSaveContacts by remember(settings) { mutableStateOf(settings.autoSaveContacts) }
  var autoMatchMasked by remember(settings) { mutableStateOf(settings.autoMatchMaskedViaCallsAndSms) }
  var unmatchedAction by remember(settings) { mutableStateOf(settings.unmatchedAction) }
  var avatarUrl by remember(settings) { mutableStateOf(settings.avatarUrl) }
  var selectedFont by remember(settings) { mutableStateOf(settings.appFont) }
  var disconnectAlarmEnabled by remember(settings) { mutableStateOf(settings.disconnectAlarmEnabled) }
  val isAlarmRinging by DisconnectAlarmManager.isAlarmRinging.collectAsState()

  fun checkSmsGranted(): Boolean {
    return ContextCompat.checkSelfPermission(context, Manifest.permission.RECEIVE_SMS) == PackageManager.PERMISSION_GRANTED &&
      ContextCompat.checkSelfPermission(context, Manifest.permission.READ_SMS) == PackageManager.PERMISSION_GRANTED
  }

  fun checkContactsGranted(): Boolean {
    return ContextCompat.checkSelfPermission(context, Manifest.permission.READ_CONTACTS) == PackageManager.PERMISSION_GRANTED &&
      ContextCompat.checkSelfPermission(context, Manifest.permission.WRITE_CONTACTS) == PackageManager.PERMISSION_GRANTED
  }

  fun checkPhoneStateGranted(): Boolean {
    return ContextCompat.checkSelfPermission(context, Manifest.permission.READ_PHONE_STATE) == PackageManager.PERMISSION_GRANTED
  }

  fun checkPhoneCallGranted(): Boolean {
    return checkPhoneStateGranted() &&
      ContextCompat.checkSelfPermission(context, Manifest.permission.CALL_PHONE) == PackageManager.PERMISSION_GRANTED
  }

  fun checkNotificationsGranted(): Boolean {
    return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
      ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
    } else {
      true
    }
  }

  fun checkBatteryUnrestricted(): Boolean {
    val pm = context.getSystemService(Context.POWER_SERVICE) as? PowerManager ?: return true
    return pm.isIgnoringBatteryOptimizations(context.packageName)
  }

  var hasSms by remember { mutableStateOf(checkSmsGranted()) }
  var hasContacts by remember { mutableStateOf(checkContactsGranted()) }
  var hasPhoneState by remember { mutableStateOf(checkPhoneStateGranted()) }
  var hasPhoneCall by remember { mutableStateOf(checkPhoneCallGranted()) }
  var hasNotifications by remember { mutableStateOf(checkNotificationsGranted()) }
  var hasBatteryUnrestricted by remember { mutableStateOf(checkBatteryUnrestricted()) }
  var hasAccessibility by remember { mutableStateOf(ForwarderUssdAccessibilityBridge.isAccessibilityEnabled(context)) }
  var realSims by remember { mutableStateOf<List<RealSimInfo>>(emptyList()) }

  LaunchedEffect(Unit) {
    realSims = withContext(Dispatchers.IO) { queryRealSimCards(context) }
  }

  LaunchedEffect(realSims) {
    if (realSims.isNotEmpty()) {
      val resolved = resolveSelectedSimsForDevice(
        currentSelection = selectedSims,
        realSims = realSims
      )
      if (resolved != selectedSims) {
        selectedSims = resolved
        onUpdateSettings(
          settings.copy(
            selectedSim = resolved.firstOrNull().orEmpty(),
            selectedSims = resolved.toList()
          )
        )
      }
    }
  }

  fun refreshPermissionStates() {
    hasSms = checkSmsGranted()
    hasContacts = checkContactsGranted()
    hasPhoneState = checkPhoneStateGranted()
    hasPhoneCall = checkPhoneCallGranted()
    hasNotifications = checkNotificationsGranted()
    hasBatteryUnrestricted = checkBatteryUnrestricted()
    hasAccessibility = ForwarderUssdAccessibilityBridge.isAccessibilityEnabled(context)
    scope.launch {
      realSims = withContext(Dispatchers.IO) { queryRealSimCards(context) }
    }
    if (hasSms) {
      SmsScannerEngine.onPermissionsGranted(context)
    }
    if (hasNotifications && com.example.data.AppRepository.isServiceRunning.value) {
      com.example.service.B5gForegroundService.startService(context)
    }
  }

  // Instant update as soon as user grants or denies in the system dialog
  val permissionLauncher = rememberLauncherForActivityResult(
    contract = ActivityResultContracts.RequestMultiplePermissions()
  ) { _ ->
    refreshPermissionStates()
  }

  // Instant update when returning from battery optimization system dialog
  val batteryLauncher = rememberLauncherForActivityResult(
    contract = ActivityResultContracts.StartActivityForResult()
  ) {
    refreshPermissionStates()
  }

  // Also refresh instantaneously on resume if changed in System Settings
  DisposableEffect(lifecycleOwner) {
    val observer = LifecycleEventObserver { _, event ->
      if (event == Lifecycle.Event.ON_RESUME) {
        refreshPermissionStates()
      }
    }
    lifecycleOwner.lifecycle.addObserver(observer)
    onDispose {
      lifecycleOwner.lifecycle.removeObserver(observer)
    }
  }

  fun persistSettings(
    sims: Set<String> = selectedSims,
    mpesa: Boolean = processMpesa,
    till: Boolean = processTill,
    paybill: Boolean = processPaybill,
    saveContacts: Boolean = autoSaveContacts,
    matchMasked: Boolean = autoMatchMasked,
    unmatched: String = unmatchedAction,
    avatar: String = avatarUrl,
    font: String = selectedFont,
    disconnectAlarm: Boolean = disconnectAlarmEnabled
  ) {
    onUpdateSettings(
      settings.copy(
        selectedSim = sims.firstOrNull().orEmpty(),
        selectedSims = sims.toList(),
        processMpesa = mpesa,
        processTill = till,
        processPaybill = paybill,
        autoSaveContacts = saveContacts,
        autoMatchMaskedViaCallsAndSms = matchMasked,
        unmatchedAction = unmatched,
        avatarUrl = avatar,
        appFont = font,
        disconnectAlarmEnabled = disconnectAlarm
      )
    )
  }

  val photoPickerLauncher = rememberLauncherForActivityResult(
    contract = ActivityResultContracts.PickVisualMedia()
  ) { uri ->
    if (uri != null) {
      avatarUrl = uri.toString()
      persistSettings(avatar = avatarUrl)
    }
  }

  Scaffold(
    topBar = {
      TopAppBar(
        title = { Text("Settings", color = TextPrimary) },
        navigationIcon = {
          IconButton(onClick = onBack, modifier = Modifier.minimumInteractiveComponentSize()) {
            Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back", tint = TextPrimary)
          }
        },
        colors = TopAppBarDefaults.topAppBarColors(containerColor = DarkBackground)
      )
    },
    containerColor = DarkBackground
  ) { padding ->
    LazyColumn(
      modifier = Modifier
        .fillMaxSize()
        .padding(padding),
      contentPadding = PaddingValues(16.dp),
      verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
      // Profile / Host Card
      item(key = "settings_profile", contentType = "settings_card") {
      Card(
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(containerColor = DarkSurface),
        modifier = Modifier.fillMaxWidth()
      ) {
        Row(
          modifier = Modifier.padding(16.dp),
          verticalAlignment = Alignment.CenterVertically,
          horizontalArrangement = Arrangement.spacedBy(16.dp)
        ) {
          Box(
            modifier = Modifier
              .size(64.dp)
              .clip(CircleShape)
              .background(DarkSurfaceVariant),
            contentAlignment = Alignment.Center
          ) {
            if (avatarUrl.isNotBlank()) {
              AsyncImage(
                model = avatarUrl,
                contentDescription = "Host Avatar",
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize()
              )
            } else {
              Icon(Icons.Default.Person, contentDescription = null, tint = TextSecondary, modifier = Modifier.size(36.dp))
            }
          }
          Column(verticalArrangement = Arrangement.spacedBy(4.dp), modifier = Modifier.weight(1f)) {
            Text(text = "${settings.userName} / Host", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold, color = TextPrimary)
            Text(text = "Host Device • Hotspot Master", style = MaterialTheme.typography.bodySmall, color = TextSecondary)
            OutlinedButton(
              onClick = {
                photoPickerLauncher.launch(
                  PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)
                )
              },
              shape = RoundedCornerShape(8.dp),
              contentPadding = PaddingValues(horizontal = 12.dp, vertical = 2.dp),
              modifier = Modifier.minimumInteractiveComponentSize()
            ) {
              Icon(Icons.Default.Upload, contentDescription = null, modifier = Modifier.size(14.dp))
              Spacer(modifier = Modifier.width(4.dp))
              Text("Edit", style = MaterialTheme.typography.labelSmall)
            }
          }
        }
      }
      }

      // SIM Setup Card (Real SIMs inserted in device)
      item(key = "settings_sim_setup", contentType = "settings_card") {
      Card(
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(containerColor = DarkSurface),
        modifier = Modifier.fillMaxWidth()
      ) {
        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
          Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
          ) {
            Text(text = "SIM SETUP", style = MaterialTheme.typography.labelMedium, color = TextSecondary)
            if (realSims.size >= 2) {
              val allSelected = realSims.all { it.label in selectedSims }
              Surface(
                shape = RoundedCornerShape(8.dp),
                color = if (allSelected) PrimaryGreen.copy(alpha = 0.2f) else DarkSurfaceVariant,
                modifier = Modifier
                  .minimumInteractiveComponentSize()
                  .clip(RoundedCornerShape(8.dp))
                  .clickable {
                    val updated = if (allSelected) {
                      setOf(realSims.first().label)
                    } else {
                      realSims.map { it.label }.toSet()
                    }
                    selectedSims = updated
                    persistSettings(sims = updated)
                  }
              ) {
                Text(
                  text = if (allSelected) "Both Selected ✓" else "Select Both",
                  modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                  style = MaterialTheme.typography.labelSmall,
                  fontWeight = FontWeight.Bold,
                  color = if (allSelected) PrimaryGreen else TextPrimary
                )
              }
            }
          }

          Text(
            text = when {
              !hasPhoneState -> "Allow phone permission to detect inserted SIM card(s):"
              realSims.size >= 2 -> "Select one or both active SIM slots:"
              realSims.size == 1 -> "Active SIM slot detected:"
              else -> "No active SIM card inserted:"
            },
            style = MaterialTheme.typography.bodyMedium,
            color = TextPrimary
          )

          if (!hasPhoneState) {
            OutlinedButton(
              onClick = {
                permissionLauncher.launch(arrayOf(Manifest.permission.READ_PHONE_STATE, Manifest.permission.CALL_PHONE))
              },
              modifier = Modifier
                .fillMaxWidth()
                .minimumInteractiveComponentSize(),
              shape = RoundedCornerShape(10.dp),
              colors = ButtonDefaults.outlinedButtonColors(contentColor = PrimaryGreen)
            ) {
              Icon(Icons.Default.SimCard, contentDescription = null, modifier = Modifier.size(18.dp))
              Spacer(modifier = Modifier.width(8.dp))
              Text("Detect Inserted SIM(s)", fontWeight = FontWeight.Bold)
            }
          } else if (realSims.isEmpty()) {
            Text(
              text = "No SIM card found in this phone.",
              style = MaterialTheme.typography.bodySmall,
              color = StatusAmber
            )
          } else {
            fun toggleSim(simLabel: String) {
              val isCurrentlySelected = simLabel in selectedSims
              if (isCurrentlySelected && selectedSims.size <= 1) {
                Toast.makeText(context, "At least one active SIM must stay selected", Toast.LENGTH_SHORT).show()
                return
              }
              val updated = if (isCurrentlySelected) selectedSims - simLabel else selectedSims + simLabel
              selectedSims = updated
              persistSettings(sims = updated)
            }

            realSims.forEach { sim ->
              val isChecked = sim.label in selectedSims
              Row(
                modifier = Modifier
                  .fillMaxWidth()
                  .minimumInteractiveComponentSize()
                  .clip(RoundedCornerShape(10.dp))
                  .clickable { toggleSim(sim.label) }
                  .padding(vertical = 4.dp, horizontal = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
              ) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                  Icon(
                    Icons.Default.SimCard,
                    contentDescription = null,
                    tint = if (isChecked) PrimaryGreen else TextSecondary,
                    modifier = Modifier.size(20.dp)
                  )
                  Column {
                    Text(text = sim.label, style = MaterialTheme.typography.bodyMedium, color = TextPrimary, fontWeight = FontWeight.Bold)
                    Text(
                      text = if (isChecked) "Active SIM • Enabled" else "Tap to enable",
                      style = MaterialTheme.typography.bodySmall,
                      color = if (isChecked) PrimaryGreen else TextSecondary
                    )
                  }
                }
                Checkbox(
                  checked = isChecked,
                  onCheckedChange = { toggleSim(sim.label) },
                  colors = CheckboxDefaults.colors(
                    checkedColor = PrimaryGreen,
                    checkmarkColor = DarkBackground,
                    uncheckedColor = TextSecondary
                  )
                )
              }
            }
          }
        }
      }
      }

      // Message Processing Card
      item(key = "settings_message_processing", contentType = "settings_card") {
      Card(
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(containerColor = DarkSurface),
        modifier = Modifier.fillMaxWidth()
      ) {
        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
          Text(text = "MESSAGE PROCESSING", style = MaterialTheme.typography.labelMedium, color = TextSecondary)

          listOf(
            "Process M-PESA Messages" to processMpesa,
            "Process Till Messages" to processTill,
            "Process Paybill Messages" to processPaybill
          ).forEach { (label, state) ->
            fun updateToggle(newVal: Boolean) {
              when (label) {
                "Process M-PESA Messages" -> {
                  processMpesa = newVal
                  persistSettings(mpesa = newVal)
                }
                "Process Till Messages" -> {
                  processTill = newVal
                  persistSettings(till = newVal)
                }
                "Process Paybill Messages" -> {
                  processPaybill = newVal
                  persistSettings(paybill = newVal)
                }
              }
            }
            Row(
              modifier = Modifier
                .fillMaxWidth()
                .minimumInteractiveComponentSize()
                .clip(RoundedCornerShape(10.dp))
                .clickable { updateToggle(!state) }
                .padding(vertical = 2.dp),
              verticalAlignment = Alignment.CenterVertically,
              horizontalArrangement = Arrangement.SpaceBetween
            ) {
              Text(text = label, style = MaterialTheme.typography.bodyMedium, color = TextPrimary, fontWeight = FontWeight.Medium)
              Checkbox(
                checked = state,
                onCheckedChange = { newVal -> updateToggle(newVal) },
                colors = CheckboxDefaults.colors(
                  checkedColor = PrimaryGreen,
                  checkmarkColor = DarkBackground,
                  uncheckedColor = TextSecondary
                )
              )
            }
          }
        }
      }
      }

      // Contacts & Masked Matching Card
      item(key = "settings_contacts_masked", contentType = "settings_card") {
      Card(
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(containerColor = DarkSurface),
        modifier = Modifier.fillMaxWidth()
      ) {
        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
          Text(text = "CONTACTS & MASKED MATCHING", style = MaterialTheme.typography.labelMedium, color = TextSecondary)

          Row(
            modifier = Modifier
              .fillMaxWidth()
              .minimumInteractiveComponentSize()
              .clip(RoundedCornerShape(10.dp))
              .clickable {
                autoSaveContacts = !autoSaveContacts
                persistSettings(saveContacts = autoSaveContacts)
              }
              .padding(vertical = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
          ) {
            Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
              Text(text = "Auto-Save Contacts", style = MaterialTheme.typography.bodyMedium, color = TextPrimary, fontWeight = FontWeight.Medium)
              Text(text = "Save paying customer names & numbers automatically", style = MaterialTheme.typography.labelSmall, color = TextSecondary)
            }
            Checkbox(
              checked = autoSaveContacts,
              onCheckedChange = { newVal ->
                autoSaveContacts = newVal
                persistSettings(saveContacts = newVal)
              },
              colors = CheckboxDefaults.colors(
                checkedColor = PrimaryGreen,
                checkmarkColor = DarkBackground,
                uncheckedColor = TextSecondary
              )
            )
          }

          Row(
            modifier = Modifier
              .fillMaxWidth()
              .minimumInteractiveComponentSize()
              .clip(RoundedCornerShape(10.dp))
              .clickable {
                autoMatchMasked = !autoMatchMasked
                persistSettings(matchMasked = autoMatchMasked)
              }
              .padding(vertical = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
          ) {
            Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
              Text(text = "Match Masked via Calls & SMS", style = MaterialTheme.typography.bodyMedium, color = TextPrimary, fontWeight = FontWeight.Medium)
              Text(text = "Resolve masked numbers from Please Call Me, Reverse Call, SMS, or calls", style = MaterialTheme.typography.labelSmall, color = TextSecondary)
            }
            Checkbox(
              checked = autoMatchMasked,
              onCheckedChange = { newVal ->
                autoMatchMasked = newVal
                persistSettings(matchMasked = newVal)
              },
              colors = CheckboxDefaults.colors(
                checkedColor = PrimaryGreen,
                checkmarkColor = DarkBackground,
                uncheckedColor = TextSecondary
              )
            )
          }
        }
      }
      }

      // Unmatched Offers Card
      item(key = "settings_unmatched_offers", contentType = "settings_card") {
      Card(
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(containerColor = DarkSurface),
        modifier = Modifier.fillMaxWidth()
      ) {
        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
          Text(text = "UNMATCHED OFFERS", style = MaterialTheme.typography.labelMedium, color = TextSecondary)
          Text(text = "If amount does not match any offer:", style = MaterialTheme.typography.bodyMedium, color = TextPrimary)

          Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
          ) {
            UnmatchedActionOptions.forEach { action ->
              val isSelected = unmatchedAction == action
              OutlinedButton(
                onClick = {
                  unmatchedAction = action
                  persistSettings(unmatched = action)
                },
                modifier = Modifier
                  .weight(1f)
                  .minimumInteractiveComponentSize(),
                shape = RoundedCornerShape(10.dp),
                colors = ButtonDefaults.outlinedButtonColors(
                  containerColor = if (isSelected) PrimaryGreen else DarkSurfaceVariant,
                  contentColor = if (isSelected) DarkBackground else TextPrimary
                ),
                border = null
              ) {
                Text(action, fontWeight = FontWeight.Bold, style = MaterialTheme.typography.bodySmall)
              }
            }
          }
        }
      }
      }

      // Compact Permissions Card (updates instantaneously when granted)
      item(key = "settings_permissions", contentType = "settings_card") {
      Card(
        shape = RoundedCornerShape(14.dp),
        colors = CardDefaults.cardColors(containerColor = DarkSurface),
        modifier = Modifier.fillMaxWidth()
      ) {
        Column(modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
          Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Icon(Icons.Default.Security, contentDescription = null, tint = PrimaryGreen, modifier = Modifier.size(16.dp))
            Text(text = "APP PERMISSIONS", style = MaterialTheme.typography.labelSmall, color = TextSecondary)
          }

          CompactPermissionRow(
            title = "Receive & Read SMS",
            subtitle = "Instant M-PESA inbox scan",
            enabled = hasSms,
            onRequest = {
              if (!hasSms) {
                permissionLauncher.launch(arrayOf(Manifest.permission.RECEIVE_SMS, Manifest.permission.READ_SMS))
              } else {
                Toast.makeText(context, "SMS permission is enabled", Toast.LENGTH_SHORT).show()
              }
            }
          )

          CompactPermissionRow(
            title = "Contacts Access",
            subtitle = "Masked lookup & auto-save customer contacts",
            enabled = hasContacts,
            onRequest = {
              if (!hasContacts) {
                permissionLauncher.launch(arrayOf(Manifest.permission.READ_CONTACTS, Manifest.permission.WRITE_CONTACTS))
              } else {
                Toast.makeText(context, "Contacts permission is enabled", Toast.LENGTH_SHORT).show()
              }
            }
          )

          CompactPermissionRow(
            title = "SIM & USSD Calling",
            subtitle = "Automatic Sambaza subscription dial",
            enabled = hasPhoneCall,
            onRequest = {
              if (!hasPhoneCall) {
                permissionLauncher.launch(arrayOf(Manifest.permission.READ_PHONE_STATE, Manifest.permission.CALL_PHONE))
              } else {
                Toast.makeText(context, "SIM & USSD permission is enabled", Toast.LENGTH_SHORT).show()
              }
            }
          )

          CompactPermissionRow(
            title = "Notifications",
            subtitle = "Keep background service active",
            enabled = hasNotifications,
            onRequest = {
              if (!hasNotifications && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                permissionLauncher.launch(arrayOf(Manifest.permission.POST_NOTIFICATIONS))
              } else {
                Toast.makeText(context, "Notifications permission is enabled", Toast.LENGTH_SHORT).show()
              }
            }
          )

          CompactPermissionRow(
            title = "USSD Popup Reader (Accessibility)",
            subtitle = "Dial & confirm Sambaza subscriptions",
            enabled = hasAccessibility,
            onRequest = {
              if (!ForwarderUssdAccessibilityBridge.openAccessibilitySettings(context)) {
                Toast.makeText(context, "Open Settings > Accessibility > B5G-Connect USSD Reader", Toast.LENGTH_LONG).show()
              } else if (!hasAccessibility) {
                Toast.makeText(context, "Enable 'B5G-Connect USSD Reader' in Accessibility", Toast.LENGTH_LONG).show()
              }
            }
          )

          CompactPermissionRow(
            title = "Run While Locked (Battery)",
            subtitle = "Scan & stay connected on lock",
            enabled = hasBatteryUnrestricted,
            onRequest = {
              if (!hasBatteryUnrestricted) {
                try {
                  val intent = Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS).apply {
                    data = Uri.parse("package:${context.packageName}")
                  }
                  batteryLauncher.launch(intent)
                } catch (_: Exception) {
                  try {
                    batteryLauncher.launch(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
                  } catch (_: Exception) {
                    Toast.makeText(context, "Open Battery settings and select Unrestricted", Toast.LENGTH_LONG).show()
                  }
                }
              } else {
                Toast.makeText(context, "Unrestricted background mode enabled", Toast.LENGTH_SHORT).show()
              }
            }
          )
        }
      }
      }

      // Appearance & Font Card (last cards)
      item(key = "settings_appearance_font", contentType = "settings_card") {
      Card(
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(containerColor = DarkSurface),
        modifier = Modifier.fillMaxWidth()
      ) {
        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
          Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
          ) {
            Row(
              verticalAlignment = Alignment.CenterVertically,
              horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
              Icon(Icons.Default.TextFields, contentDescription = null, tint = PrimaryGreen, modifier = Modifier.size(18.dp))
              Text(text = "APPEARANCE & FONT", style = MaterialTheme.typography.labelMedium, color = TextSecondary)
            }
            Surface(
              shape = RoundedCornerShape(8.dp),
              color = PrimaryGreen.copy(alpha = 0.16f)
            ) {
              Text(
                text = selectedFont,
                modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                style = MaterialTheme.typography.labelSmall,
                fontWeight = FontWeight.Bold,
                color = PrimaryGreen,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
              )
            }
          }

          Text(
            text = "Choose the font style used across the app:",
            style = MaterialTheme.typography.bodySmall,
            color = TextSecondary
          )

          AppFontRows.forEach { rowOptions ->
            Row(
              modifier = Modifier.fillMaxWidth(),
              horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
              rowOptions.forEach { option ->
                val isSelected = selectedFont.equals(option.id, ignoreCase = true)
                Surface(
                  shape = RoundedCornerShape(12.dp),
                  color = if (isSelected) PrimaryGreen.copy(alpha = 0.18f) else DarkSurfaceVariant,
                  border = BorderStroke(1.dp, if (isSelected) PrimaryGreen else BorderColor.copy(alpha = 0.5f)),
                  modifier = Modifier
                    .weight(1f)
                    .minimumInteractiveComponentSize()
                    .clip(RoundedCornerShape(12.dp))
                    .clickable {
                      selectedFont = option.id
                      persistSettings(font = option.id)
                    }
                ) {
                  Row(
                    modifier = Modifier
                      .fillMaxWidth()
                      .padding(horizontal = 12.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                  ) {
                    Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                      Text(
                        text = option.displayName,
                        fontFamily = option.fontFamily,
                        style = MaterialTheme.typography.bodySmall,
                        fontWeight = FontWeight.Bold,
                        color = if (isSelected) PrimaryGreen else TextPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                      )
                      Text(
                        text = option.subtitle,
                        fontFamily = option.fontFamily,
                        style = MaterialTheme.typography.labelSmall,
                        color = TextSecondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                      )
                    }
                    if (isSelected) {
                      Icon(
                        imageVector = Icons.Default.CheckCircle,
                        contentDescription = "Selected font",
                        tint = PrimaryGreen,
                        modifier = Modifier.size(16.dp)
                      )
                    }
                  }
                }
              }
              if (rowOptions.size == 1) {
                Spacer(modifier = Modifier.weight(1f))
              }
            }
          }
        }
      }
      }

      // Receiver Disconnect Alarm Card (last card)
      item(key = "settings_disconnect_alarm", contentType = "settings_card") {
      Card(
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(containerColor = DarkSurface),
        modifier = Modifier.fillMaxWidth()
      ) {
        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
          Row(
            modifier = Modifier
              .fillMaxWidth()
              .minimumInteractiveComponentSize()
              .clip(RoundedCornerShape(10.dp))
              .clickable {
                disconnectAlarmEnabled = !disconnectAlarmEnabled
                persistSettings(disconnectAlarm = disconnectAlarmEnabled)
              },
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
          ) {
            Row(
              verticalAlignment = Alignment.CenterVertically,
              horizontalArrangement = Arrangement.spacedBy(8.dp),
              modifier = Modifier.weight(1f)
            ) {
              Icon(
                imageVector = Icons.Default.NotificationsActive,
                contentDescription = null,
                tint = if (disconnectAlarmEnabled) StatusAmber else TextSecondary,
                modifier = Modifier.size(18.dp)
              )
              Text(text = "RECEIVER DISCONNECT ALARM", style = MaterialTheme.typography.labelMedium, color = TextSecondary)
            }
            Checkbox(
              checked = disconnectAlarmEnabled,
              onCheckedChange = { enabled ->
                disconnectAlarmEnabled = enabled
                persistSettings(disconnectAlarm = enabled)
              },
              modifier = Modifier.testTag("fwd_disconnect_alarm_switch"),
              colors = CheckboxDefaults.colors(
                checkedColor = PrimaryGreen,
                checkmarkColor = DarkBackground,
                uncheckedColor = TextSecondary
              )
            )
          }

          Text(
            text = "Ring an alarm immediately when one or any connected receiving phone disconnects from this host.",
            style = MaterialTheme.typography.bodySmall,
            color = TextSecondary
          )

          OutlinedButton(
            onClick = {
              if (isAlarmRinging) {
                DisconnectAlarmManager.stopAlarm(context)
              } else {
                DisconnectAlarmManager.triggerDisconnectAlarm(
                  context = context,
                  message = "Test alert: Alarm will sound whenever any receiving phone disconnects."
                )
              }
            },
            shape = RoundedCornerShape(12.dp),
            border = BorderStroke(1.dp, if (isAlarmRinging) StatusRed else StatusAmber),
            modifier = Modifier
              .fillMaxWidth()
              .heightIn(min = 48.dp)
              .testTag("fwd_test_disconnect_alarm_button")
          ) {
            Icon(
              imageVector = if (isAlarmRinging) Icons.Default.NotificationsOff else Icons.Default.VolumeUp,
              contentDescription = null,
              tint = if (isAlarmRinging) StatusRed else StatusAmber,
              modifier = Modifier.size(18.dp)
            )
            Spacer(modifier = Modifier.width(8.dp))
            Text(
              text = if (isAlarmRinging) "Stop Alarm" else "Test Disconnect Alarm",
              color = if (isAlarmRinging) StatusRed else StatusAmber,
              fontWeight = FontWeight.Bold
            )
          }
        }
      }
      }
    }
  }
}

@Composable
private fun CompactPermissionRow(
  title: String,
  subtitle: String,
  enabled: Boolean,
  onRequest: () -> Unit
) {
  Row(
    modifier = Modifier
      .fillMaxWidth()
      .minimumInteractiveComponentSize()
      .clip(RoundedCornerShape(10.dp))
      .clickable(onClick = onRequest)
      .padding(vertical = 2.dp),
    verticalAlignment = Alignment.CenterVertically,
    horizontalArrangement = Arrangement.SpaceBetween
  ) {
    Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
      Text(text = title, style = MaterialTheme.typography.bodySmall, color = TextPrimary, fontWeight = FontWeight.Bold)
      Text(text = subtitle, style = MaterialTheme.typography.labelSmall, color = TextSecondary)
    }
    Checkbox(
      checked = enabled,
      onCheckedChange = { onRequest() },
      colors = CheckboxDefaults.colors(
        checkedColor = PrimaryGreen,
        checkmarkColor = DarkBackground,
        uncheckedColor = StatusAmber
      )
    )
  }
}

data class RealSimInfo(
  val slotIndex: Int,
  val subscriptionId: Int,
  val label: String
)

private fun matchesSimSlotLabel(realLabel: String, savedLabel: String): Boolean {
  if (savedLabel.isBlank()) return false
  if (realLabel.equals(savedLabel, ignoreCase = true)) return true
  val realSlot = SIM_SLOT_REGEX.find(realLabel)?.groupValues?.getOrNull(1)
  val savedSlot = SIM_SLOT_REGEX.find(savedLabel)?.groupValues?.getOrNull(1)
  return realSlot != null && savedSlot != null && realSlot == savedSlot
}

private fun resolveSelectedSimsForDevice(
  currentSelection: Set<String>,
  realSims: List<RealSimInfo>
): Set<String> {
  if (realSims.isEmpty()) return emptySet()
  val labels = realSims.map { it.label }
  val matched = currentSelection.mapNotNull { saved ->
    labels.firstOrNull { real -> matchesSimSlotLabel(real, saved) }
  }.toSet()
  return if (matched.isNotEmpty()) matched else setOf(labels.first())
}

@SuppressLint("MissingPermission")
fun queryRealSimCards(context: Context): List<RealSimInfo> {
  val sims = mutableListOf<RealSimInfo>()
  try {
    if (ContextCompat.checkSelfPermission(context, Manifest.permission.READ_PHONE_STATE) != PackageManager.PERMISSION_GRANTED) {
      return emptyList()
    }
    val subscriptionManager = context.getSystemService(Context.TELEPHONY_SUBSCRIPTION_SERVICE) as? SubscriptionManager
      ?: return emptyList()
    val telephonyManager = context.getSystemService(Context.TELEPHONY_SERVICE) as? TelephonyManager
    val infoList = subscriptionManager.activeSubscriptionInfoList.orEmpty()
    val seenSlots = mutableSetOf<Int>()
    for (info in infoList.sortedBy { it.simSlotIndex }) {
      val slotIndex = info.simSlotIndex
      if (slotIndex < 0) continue
      if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && info.isOpportunistic) continue
      if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && telephonyManager != null) {
        val simState = telephonyManager.getSimState(slotIndex)
        if (simState == TelephonyManager.SIM_STATE_ABSENT || simState == TelephonyManager.SIM_STATE_UNKNOWN) {
          continue
        }
      }
      if (!seenSlots.add(slotIndex)) continue
      val carrier = info.carrierName?.toString()?.trim()?.takeIf { it.isNotBlank() }
        ?: info.displayName?.toString()?.trim()?.takeIf { it.isNotBlank() }
        ?: "SIM ${slotIndex + 1}"
      sims.add(
        RealSimInfo(
          slotIndex = slotIndex,
          subscriptionId = info.subscriptionId,
          label = "$carrier (Slot ${slotIndex + 1})"
        )
      )
    }
  } catch (_: Exception) {}
  return sims
}
