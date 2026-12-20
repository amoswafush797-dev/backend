package com.example

import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.SystemUpdate
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.example.data.AppRepository
import com.example.data.AppUpdateChecker
import com.example.data.AppUpdateInfo
import com.example.data.AuthState
import com.example.model.Screen
import com.example.network.DisconnectAlarmManager
import com.example.sms.SmsScannerEngine
import com.example.ui.components.AppSidebar
import com.example.ui.screens.*
import com.example.ui.theme.DarkBackground
import com.example.ui.theme.DarkSurface
import com.example.ui.theme.MyApplicationTheme
import com.example.ui.theme.PrimaryGreen
import com.example.ui.theme.StatusRed
import com.example.ui.theme.TextPrimary
import com.example.ui.theme.TextSecondary
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {
  override fun onCreate(savedInstanceState: Bundle?) {
    super.onCreate(savedInstanceState)
    AppRepository.init(applicationContext)
    SmsScannerEngine.startIfEnabled(applicationContext)
    enableEdgeToEdge()
    setContent {
      val settings by AppRepository.settings.collectAsState()
      MyApplicationTheme(appFont = settings.appFont) {
        val context = LocalContext.current
        val lifecycleOwner = LocalLifecycleOwner.current
        val updateScope = rememberCoroutineScope()
        val authState by AppRepository.authState.collectAsState()
        val resetPhone by AppRepository.resetPhone.collectAsState()
        val availableUpdate by AppRepository.availableUpdate.collectAsState()
        val showUpdatePopup by AppRepository.showUpdatePopup.collectAsState()
        val activeDisconnectAlarm by DisconnectAlarmManager.activeAlarmMessage.collectAsState()

        LaunchedEffect(Unit) {
          AppRepository.checkForUpdates(manual = false)
        }

        DisposableEffect(lifecycleOwner) {
          val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
              updateScope.launch { AppRepository.checkForUpdates(manual = false) }
            }
          }
          lifecycleOwner.lifecycle.addObserver(observer)
          onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
        }

        var currentScreen by remember { mutableStateOf<Screen>(Screen.Home) }
        val drawerState = rememberDrawerState(initialValue = DrawerValue.Closed)
        val scope = rememberCoroutineScope()

        when (authState) {
          AuthState.LOGGED_OUT -> {
            LoginScreen()
          }
          AuthState.REGISTERING -> {
            RegisterScreen()
          }
          AuthState.FORGOT_PASSWORD -> {
            ForgotPasswordScreen()
          }
          AuthState.RESET_PASSWORD -> {
            ResetPasswordScreen(resetPhone = resetPhone)
          }
          AuthState.LOGGED_IN, AuthState.LOGGING_IN -> {
            val offers by AppRepository.offers.collectAsState()
            val messages by AppRepository.messages.collectAsState()
            val connectedDevices by AppRepository.connectedDevices.collectAsState()
            val deviceRoutings by AppRepository.deviceRoutings.collectAsState()
            val isServiceRunning by AppRepository.isServiceRunning.collectAsState()

            BackHandler(enabled = currentScreen !is Screen.Home) {
              currentScreen = when (currentScreen) {
                is Screen.AddOffer -> Screen.Offers
                else -> Screen.Home
              }
            }

            ModalNavigationDrawer(
              drawerState = drawerState,
              drawerContent = {
                AppSidebar(
                  currentScreen = currentScreen,
                  onNavigate = { screen ->
                    currentScreen = screen
                  },
                  onCloseDrawer = {
                    scope.launch { drawerState.close() }
                  },
                  onLogout = {
                    AppRepository.logout()
                  }
                )
              }
            ) {
              Surface(modifier = Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                when (val screen = currentScreen) {
                  is Screen.Home -> {
                    HomeScreen(
                      isServiceRunning = isServiceRunning,
                      messages = messages,
                      connectedDevices = connectedDevices,
                      onToggleService = { AppRepository.toggleService() },
                      onRetryAllMissed = { AppRepository.retryAllMissed() },
                      onNavigate = { targetScreen -> currentScreen = targetScreen },
                      onOpenDrawer = { scope.launch { drawerState.open() } }
                    )
                  }
                  is Screen.Offers -> {
                    OffersScreen(
                      offers = offers,
                      onBack = { currentScreen = Screen.Home },
                      onNavigateToAddOffer = { offerToEdit, category ->
                        currentScreen = Screen.AddOffer(
                          offerToEdit = offerToEdit,
                          initialCategory = category
                        )
                      }
                    )
                  }
                  is Screen.AddOffer -> {
                    AddOfferScreen(
                      offerToEdit = screen.offerToEdit,
                      initialCategory = screen.initialCategory,
                      onBack = { currentScreen = Screen.Offers },
                      onSaveOffer = { savedOffer ->
                        if (screen.offerToEdit != null) {
                          AppRepository.updateOffer(savedOffer)
                        } else {
                          AppRepository.addOffer(savedOffer)
                        }
                      }
                    )
                  }
                  is Screen.DeviceOffers -> {
                    val routing = deviceRoutings[screen.deviceId] ?: AppRepository.getRoutingForDevice(screen.deviceId)
                    val isDeviceConnected = connectedDevices.find { it.id == screen.deviceId }?.isConnected == true
                    DeviceOffersScreen(
                      deviceId = screen.deviceId,
                      deviceName = screen.deviceName,
                      isConnected = isDeviceConnected,
                      offers = offers,
                      currentConfig = routing,
                      onSave = { updatedConfig ->
                        AppRepository.setDeviceRouting(screen.deviceId, updatedConfig)
                      },
                      onDeleteDevice = {
                        AppRepository.deleteDevice(screen.deviceId)
                      },
                      onBack = { currentScreen = Screen.Home }
                    )
                  }
                  is Screen.Messages -> {
                    MessagesScreen(
                      messages = messages,
                      initialTab = screen.initialTab,
                      onBack = { currentScreen = Screen.Home },
                      onRetry = { msgId -> AppRepository.retryMessage(msgId) },
                      onRetrySelected = { ids -> AppRepository.retryMessages(ids) },
                      onRetryAllMissed = { AppRepository.retryAllMissed() },
                      onDeleteSelected = { ids -> AppRepository.deleteMessages(ids) },
                      onResolve = { msgId, phone -> AppRepository.resolveMaskedMessage(msgId, phone) }
                    )
                  }
                  is Screen.ScanQr -> {
                    ScanQrScreen(onBack = { currentScreen = Screen.Home })
                  }
                  is Screen.Settings -> {
                    SettingsScreen(
                      settings = settings,
                      onBack = { currentScreen = Screen.Home },
                      onUpdateSettings = { newSettings -> AppRepository.updateSettings(newSettings) }
                    )
                  }
                  is Screen.Subscription -> {
                    SubscriptionScreen(onBack = { currentScreen = Screen.Home })
                  }
                  is Screen.Updates -> {
                    UpdatesScreen(onBack = { currentScreen = Screen.Home })
                  }
                }
              }
            }
          }
        }

        if (showUpdatePopup && availableUpdate != null) {
          val info = availableUpdate!!
          val remoteLabel = info.versionName.ifBlank { info.versionCode.toString() }
          AlertDialog(
            onDismissRequest = { if (!info.forceUpdate) AppRepository.dismissUpdatePopupForLater() },
            containerColor = DarkSurface,
            icon = {
              Icon(
                imageVector = Icons.Default.SystemUpdate,
                contentDescription = null,
                tint = PrimaryGreen,
                modifier = Modifier.size(32.dp)
              )
            },
            title = {
              Text(
                text = "Update Available",
                color = TextPrimary,
                fontWeight = FontWeight.Bold
              )
            },
            text = {
              Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                  text = "Version $remoteLabel is available (your app is version ${BuildConfig.VERSION_NAME}).",
                  style = MaterialTheme.typography.bodyMedium,
                  fontWeight = FontWeight.SemiBold,
                  color = TextPrimary
                )
                if (info.releaseNotes.isNotBlank()) {
                  Text(
                    text = info.releaseNotes,
                    style = MaterialTheme.typography.bodySmall,
                    color = TextSecondary
                  )
                }
                Text(
                  text = "Updating keeps your existing app data, permissions, cache, and messages safe.",
                  style = MaterialTheme.typography.labelSmall,
                  color = PrimaryGreen
                )
              }
            },
            confirmButton = {
              Button(
                onClick = {
                  val opened = AppUpdateChecker.openUpdateDownload(context, info.downloadUrl)
                  if (!opened) {
                    Toast.makeText(
                      context,
                      "Open ${info.downloadUrl.ifBlank { "update portal" }} to install v$remoteLabel",
                      Toast.LENGTH_LONG
                    ).show()
                  }
                  AppRepository.dismissUpdatePopupForLater()
                },
                colors = ButtonDefaults.buttonColors(containerColor = PrimaryGreen, contentColor = DarkBackground),
                modifier = Modifier.testTag("forwarder_update_now_button")
              ) {
                Text("Update", fontWeight = FontWeight.Bold)
              }
            },
            dismissButton = if (!info.forceUpdate) {
              {
                TextButton(
                  onClick = { AppRepository.dismissUpdatePopupForLater() },
                  modifier = Modifier.testTag("forwarder_update_later_button")
                ) {
                  Text("Later", color = TextSecondary)
                }
              }
            } else null
          )
        }
        if (activeDisconnectAlarm != null) {
          AlertDialog(
            onDismissRequest = { DisconnectAlarmManager.stopAlarm(context) },
            containerColor = DarkSurface,
            icon = {
              Icon(
                imageVector = Icons.Default.Warning,
                contentDescription = "Receiver Disconnected",
                tint = StatusRed,
                modifier = Modifier.size(34.dp)
              )
            },
            title = {
              Text(
                text = "Receiving Phone Disconnected",
                color = StatusRed,
                fontWeight = FontWeight.Bold
              )
            },
            text = {
              Text(
                text = activeDisconnectAlarm!!,
                style = MaterialTheme.typography.bodyMedium,
                color = TextPrimary
              )
            },
            confirmButton = {
              Button(
                onClick = { DisconnectAlarmManager.stopAlarm(context) },
                colors = ButtonDefaults.buttonColors(containerColor = StatusRed, contentColor = TextPrimary),
                modifier = Modifier.testTag("fwd_dismiss_alarm_button")
              ) {
                Text("Stop Alarm", fontWeight = FontWeight.Bold)
              }
            }
          )
        }
      }
    }
  }
}
