package com.example.ui.screens

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.example.data.AppRepository
import com.example.model.ConnectedDevice
import com.example.model.DeviceRoutingConfig
import com.example.model.MessageItem
import com.example.model.MessageStatus
import com.example.model.Screen
import com.example.sms.SmsScannerEngine
import com.example.ui.theme.*
import java.util.Calendar

private val DefaultDeviceRouting = DeviceRoutingConfig(forwardAll = true)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HomeScreen(
  isServiceRunning: Boolean,
  messages: List<MessageItem>,
  connectedDevices: List<ConnectedDevice>,
  onToggleService: () -> Unit,
  onRetryAllMissed: () -> Unit,
  onNavigate: (Screen) -> Unit,
  onOpenDrawer: () -> Unit
) {
  val context = LocalContext.current
  val lifecycleOwner = LocalLifecycleOwner.current
  val currentUser by AppRepository.currentUser.collectAsState()
  val subStatus by AppRepository.subscriptionStatus.collectAsState()
  val deviceRoutings by AppRepository.deviceRoutings.collectAsState()
  val offers by AppRepository.offers.collectAsState()
  val userName = currentUser?.fullName?.substringBefore(" ") ?: "User"
  var deviceToDelete by remember { mutableStateOf<ConnectedDevice?>(null) }

  fun checkSmsGranted(): Boolean {
    return ContextCompat.checkSelfPermission(context, Manifest.permission.READ_SMS) == PackageManager.PERMISSION_GRANTED &&
      ContextCompat.checkSelfPermission(context, Manifest.permission.RECEIVE_SMS) == PackageManager.PERMISSION_GRANTED
  }

  var hasSmsPermission by remember { mutableStateOf(checkSmsGranted()) }
  var hasPromptedSmsOnce by remember { mutableStateOf(false) }

  val smsPermissionLauncher = rememberLauncherForActivityResult(
    contract = ActivityResultContracts.RequestMultiplePermissions()
  ) {
    val granted = checkSmsGranted()
    hasSmsPermission = granted
    if (granted) {
      SmsScannerEngine.onPermissionsGranted(context)
      Toast.makeText(context, "SMS scanning enabled", Toast.LENGTH_SHORT).show()
    }
  }

  LaunchedEffect(Unit) {
    val granted = checkSmsGranted()
    hasSmsPermission = granted
    if (!granted && !hasPromptedSmsOnce) {
      hasPromptedSmsOnce = true
      val perms = buildList {
        add(Manifest.permission.RECEIVE_SMS)
        add(Manifest.permission.READ_SMS)
        add(Manifest.permission.READ_CONTACTS)
        add(Manifest.permission.WRITE_CONTACTS)
        add(Manifest.permission.READ_PHONE_STATE)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
          add(Manifest.permission.POST_NOTIFICATIONS)
        }
      }.toTypedArray()
      smsPermissionLauncher.launch(perms)
    } else if (granted) {
      SmsScannerEngine.onPermissionsGranted(context)
    }
  }

  DisposableEffect(lifecycleOwner) {
    val observer = LifecycleEventObserver { _, event ->
      if (event == Lifecycle.Event.ON_RESUME) {
        val granted = checkSmsGranted()
        hasSmsPermission = granted
        if (granted) {
          SmsScannerEngine.onPermissionsGranted(context)
        }
      }
    }
    lifecycleOwner.lifecycle.addObserver(observer)
    onDispose {
      lifecycleOwner.lifecycle.removeObserver(observer)
    }
  }

  val activeConnectedCount = remember(connectedDevices) {
    connectedDevices.count { it.isConnected }
  }

  val statusCounts = remember(messages) {
    var p = 0
    var s = 0
    var mi = 0
    var ma = 0
    for (msg in messages) {
      when (msg.status) {
        MessageStatus.PENDING -> p++
        MessageStatus.SENT -> s++
        MessageStatus.MISSED -> mi++
        MessageStatus.MASKED -> ma++
      }
    }
    intArrayOf(p, s, mi, ma)
  }
  val pendingCount = statusCounts[0]
  val sentCount = statusCounts[1]
  val missedCount = statusCounts[2]
  val maskedCount = statusCounts[3]

  val greeting = rememberGreeting()

  Scaffold(
    topBar = {
      TopAppBar(
        title = {},
        navigationIcon = {
          IconButton(onClick = onOpenDrawer, modifier = Modifier.minimumInteractiveComponentSize()) {
            Icon(Icons.Default.Menu, contentDescription = "Menu", tint = TextPrimary)
          }
        },
        actions = {
          Surface(
            shape = RoundedCornerShape(20.dp),
            color = DarkSurfaceVariant,
            modifier = Modifier
              .padding(end = 8.dp)
              .minimumInteractiveComponentSize()
              .clickable { onNavigate(Screen.ScanQr) }
          ) {
            Row(
              modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
              verticalAlignment = Alignment.CenterVertically,
              horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
              Icon(Icons.Default.QrCodeScanner, contentDescription = null, tint = PrimaryGreen, modifier = Modifier.size(16.dp))
              Text("Scan QR", style = MaterialTheme.typography.labelMedium, color = TextPrimary, fontWeight = FontWeight.Bold)
            }
          }
        },
        colors = TopAppBarDefaults.topAppBarColors(containerColor = DarkBackground)
      )
    },
    floatingActionButton = {
      Button(
        onClick = {
          onToggleService()
          Toast.makeText(
            context,
            if (isServiceRunning) "B5G Hotspot Forwarding Stopped" else "B5G Hotspot Forwarding Started",
            Toast.LENGTH_SHORT
          ).show()
        },
        modifier = Modifier.height(52.dp),
        shape = RoundedCornerShape(26.dp),
        colors = ButtonDefaults.buttonColors(
          containerColor = if (isServiceRunning) StatusRed else PrimaryGreen
        )
      ) {
        Icon(
          imageVector = if (isServiceRunning) Icons.Default.Stop else Icons.Default.PlayArrow,
          contentDescription = null,
          tint = DarkBackground
        )
        Spacer(modifier = Modifier.width(6.dp))
        Text(
          text = if (isServiceRunning) "STOP" else "START",
          color = DarkBackground,
          fontWeight = FontWeight.Bold,
          fontSize = 15.sp
        )
      }
    },
    containerColor = DarkBackground
  ) { padding ->
    LazyColumn(
      modifier = Modifier
        .fillMaxSize()
        .padding(padding)
        .padding(horizontal = 16.dp),
      verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
      // Welcome Greeting
      item(key = "home_greeting", contentType = "greeting") {
        Text(
          text = "$greeting, $userName 👋",
          style = MaterialTheme.typography.headlineSmall,
          fontWeight = FontWeight.Bold,
          color = TextPrimary
        )
      }

      if (!hasSmsPermission) {
        item(key = "home_sms_banner", contentType = "banner") {
          Card(
            shape = RoundedCornerShape(14.dp),
            colors = CardDefaults.cardColors(containerColor = StatusAmber.copy(alpha = 0.14f)),
            border = BorderStroke(1.dp, StatusAmber.copy(alpha = 0.5f)),
            modifier = Modifier.fillMaxWidth()
          ) {
            Row(
              modifier = Modifier
                .fillMaxWidth()
                .padding(14.dp),
              verticalAlignment = Alignment.CenterVertically,
              horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
              Icon(Icons.Default.SmsFailed, contentDescription = null, tint = StatusAmber)
              Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                  text = "SMS Permission Required",
                  style = MaterialTheme.typography.titleSmall,
                  fontWeight = FontWeight.Bold,
                  color = TextPrimary
                )
                Text(
                  text = "Allow Read & Receive SMS to scan incoming M-PESA payments automatically.",
                  style = MaterialTheme.typography.bodySmall,
                  color = TextSecondary
                )
              }
              Button(
                onClick = {
                  smsPermissionLauncher.launch(
                    arrayOf(Manifest.permission.RECEIVE_SMS, Manifest.permission.READ_SMS)
                  )
                },
                colors = ButtonDefaults.buttonColors(containerColor = StatusAmber, contentColor = DarkBackground),
                shape = RoundedCornerShape(10.dp),
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                modifier = Modifier
                  .minimumInteractiveComponentSize()
                  .testTag("grant_sms_permission_button")
              ) {
                Text("Allow", fontWeight = FontWeight.Bold, style = MaterialTheme.typography.labelMedium)
              }
            }
          }
        }
      } else if (!isServiceRunning) {
        item(key = "home_paused_banner", contentType = "banner") {
          Card(
            shape = RoundedCornerShape(14.dp),
            colors = CardDefaults.cardColors(containerColor = StatusRed.copy(alpha = 0.12f)),
            border = BorderStroke(1.dp, StatusRed.copy(alpha = 0.4f)),
            modifier = Modifier.fillMaxWidth()
          ) {
            Row(
              modifier = Modifier
                .fillMaxWidth()
                .padding(14.dp),
              verticalAlignment = Alignment.CenterVertically,
              horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
              Icon(Icons.Default.PauseCircle, contentDescription = null, tint = StatusRed)
              Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                  text = "M-PESA Scanning Paused",
                  style = MaterialTheme.typography.titleSmall,
                  fontWeight = FontWeight.Bold,
                  color = TextPrimary
                )
                Text(
                  text = "Tap START below to resume scanning M-PESA messages.",
                  style = MaterialTheme.typography.bodySmall,
                  color = TextSecondary
                )
              }
            }
          }
        }
      }

      // 6 Compact Status Cards
      item(key = "home_status_grid", contentType = "status_grid") {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
          // Row 1: Pending, Sent, Missed
          Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp)
          ) {
            StatusCard(
              modifier = Modifier.weight(1f),
              title = "Pending",
              count = "$pendingCount",
              subtitle = if (pendingCount > 0) "Queue" else "",
              bgColor = DarkSurface,
              iconColor = StatusAmber,
              icon = Icons.Default.Schedule,
              onClick = { onNavigate(Screen.Messages("Pending")) }
            )
            StatusCard(
              modifier = Modifier.weight(1f),
              title = "Sent",
              count = "$sentCount",
              subtitle = "",
              bgColor = DarkSurface,
              iconColor = PrimaryGreen,
              icon = Icons.Default.CheckCircle,
              onClick = { onNavigate(Screen.Messages("Sent")) }
            )
            StatusCard(
              modifier = Modifier.weight(1f),
              title = "Missed",
              count = "$missedCount",
              subtitle = "",
              badgeAction = "Retry",
              badgeEnabled = missedCount > 0,
              onBadgeClick = {
                if (!AppRepository.hasActiveSubscription()) {
                  Toast.makeText(context, "Active subscription required to forward", Toast.LENGTH_SHORT).show()
                } else if (missedCount > 0) {
                  onRetryAllMissed()
                  Toast.makeText(context, "Retrying $missedCount missed message(s)...", Toast.LENGTH_SHORT).show()
                } else {
                  Toast.makeText(context, "No missed messages to retry", Toast.LENGTH_SHORT).show()
                }
              },
              bgColor = DarkSurface,
              iconColor = StatusRed,
              icon = Icons.Default.Error,
              onClick = { onNavigate(Screen.Messages("Missed")) }
            )
          }

          // Row 2: Subscription, Connection, Masked
          Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp)
          ) {
            StatusCard(
              modifier = Modifier.weight(1f),
              title = "Subscription",
              count = if (subStatus.isActive) "Active" else "Inactive",
              subtitle = if (subStatus.isActive) "${subStatus.daysLeft}d left" else "Subscribe",
              bgColor = DarkSurface,
              iconColor = if (subStatus.isActive) StatusPurple else StatusAmber,
              icon = Icons.Default.CardMembership,
              onClick = { onNavigate(Screen.Subscription) }
            )
            StatusCard(
              modifier = Modifier.weight(1f),
              title = "Connection",
              count = "$activeConnectedCount",
              subtitle = if (activeConnectedCount > 0) "Online" else "",
              bgColor = DarkSurface,
              iconColor = if (activeConnectedCount > 0) PrimaryGreen else StatusBlue,
              icon = Icons.Default.Wifi,
              onClick = { onNavigate(Screen.ScanQr) }
            )
            StatusCard(
              modifier = Modifier.weight(1f),
              title = "Masked",
              count = "$maskedCount",
              subtitle = "",
              bgColor = DarkSurface,
              iconColor = AccentTeal,
              icon = Icons.Default.Security,
              onClick = { onNavigate(Screen.Messages("Masked")) }
            )
          }
        }
      }

      // Connected Devices Header
      item(key = "home_devices_header", contentType = "section_header") {
        Row(
          modifier = Modifier
            .fillMaxWidth()
            .padding(top = 4.dp),
          horizontalArrangement = Arrangement.SpaceBetween,
          verticalAlignment = Alignment.CenterVertically
        ) {
          Text(
            text = "Connected Devices",
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.Bold,
            color = TextPrimary
          )
          Surface(
            shape = RoundedCornerShape(12.dp),
            color = if (activeConnectedCount > 0) PrimaryGreen.copy(alpha = 0.16f) else DarkSurfaceVariant
          ) {
            Text(
              text = "$activeConnectedCount Connected",
              modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
              style = MaterialTheme.typography.labelSmall,
              fontWeight = FontWeight.Bold,
              color = if (activeConnectedCount > 0) PrimaryGreen else TextSecondary
            )
          }
        }
      }

      // Connected Devices List
      if (connectedDevices.isEmpty()) {
        item(key = "home_devices_empty", contentType = "empty_state") {
          Card(
            shape = RoundedCornerShape(16.dp),
            colors = CardDefaults.cardColors(containerColor = DarkSurface),
            modifier = Modifier.fillMaxWidth()
          ) {
            Column(
              modifier = Modifier
                .fillMaxWidth()
                .padding(24.dp),
              horizontalAlignment = Alignment.CenterHorizontally,
              verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
              Icon(Icons.Default.WifiTethering, contentDescription = null, tint = TextSecondary, modifier = Modifier.size(36.dp))
              Text(text = "No devices connected via hotspot", style = MaterialTheme.typography.bodyMedium, color = TextSecondary)
              Text(text = "Scan QR to connect receiving phones", style = MaterialTheme.typography.bodySmall, color = PrimaryGreen)
            }
          }
        }
      } else {
        items(
          items = connectedDevices,
          key = { it.id },
          contentType = { "device_card" }
        ) { device ->
          val routing = deviceRoutings[device.id] ?: DefaultDeviceRouting
          val routingLabel = remember(routing, offers) {
            AppRepository.describeRouting(routing, offers)
          }
          val isOnline = device.isConnected
          val statusColor = if (isOnline) PrimaryGreen else TextSecondary
          val iconBgColor = remember(isOnline) {
            if (isOnline) PrimaryGreen.copy(alpha = 0.16f) else DarkSurfaceVariant
          }
          val chipBgColor = remember(isOnline) {
            if (isOnline) PrimaryGreen.copy(alpha = 0.18f) else DarkSurfaceVariant
          }
          val onlineBorder = remember(isOnline) {
            if (isOnline) BorderStroke(1.dp, PrimaryGreen.copy(alpha = 0.45f)) else null
          }
          Card(
            shape = RoundedCornerShape(16.dp),
            colors = CardDefaults.cardColors(containerColor = DarkSurface),
            border = onlineBorder,
            modifier = Modifier
              .fillMaxWidth()
              .clickable { onNavigate(Screen.DeviceOffers(device.id, device.name)) }
          ) {
            Row(
              modifier = Modifier
                .fillMaxWidth()
                .padding(start = 16.dp, end = 12.dp, top = 14.dp, bottom = 14.dp),
              horizontalArrangement = Arrangement.SpaceBetween,
              verticalAlignment = Alignment.CenterVertically
            ) {
              Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                modifier = Modifier.weight(1f)
              ) {
                Box(
                  modifier = Modifier
                    .size(40.dp)
                    .clip(CircleShape)
                    .background(iconBgColor),
                  contentAlignment = Alignment.Center
                ) {
                  Icon(
                    Icons.Default.PhoneAndroid,
                    contentDescription = null,
                    tint = statusColor,
                    modifier = Modifier.size(22.dp)
                  )
                }
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                  Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                  ) {
                    Text(
                      text = device.name,
                      style = MaterialTheme.typography.titleSmall,
                      fontWeight = FontWeight.Bold,
                      color = TextPrimary,
                      maxLines = 1,
                      overflow = TextOverflow.Ellipsis,
                      modifier = Modifier.weight(1f, fill = false)
                    )
                    Surface(
                      shape = RoundedCornerShape(6.dp),
                      color = chipBgColor
                    ) {
                      Row(
                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                      ) {
                        Box(
                          modifier = Modifier
                            .size(6.dp)
                            .clip(CircleShape)
                            .background(statusColor)
                        )
                        Text(
                          text = if (isOnline) "Connected" else "Offline",
                          style = MaterialTheme.typography.labelSmall,
                          fontWeight = FontWeight.Bold,
                          color = statusColor
                        )
                      }
                    }
                  }
                  Text(
                    text = device.forwardedSummary,
                    style = MaterialTheme.typography.bodySmall,
                    color = TextSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                  )
                  Surface(
                    shape = RoundedCornerShape(8.dp),
                    color = PrimaryGreen.copy(alpha = 0.15f)
                  ) {
                    Row(
                      modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                      verticalAlignment = Alignment.CenterVertically,
                      horizontalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                      Icon(Icons.Default.Tune, contentDescription = null, tint = PrimaryGreen, modifier = Modifier.size(12.dp))
                      Text(
                        text = "Offers: $routingLabel",
                        style = MaterialTheme.typography.labelSmall,
                        color = PrimaryGreen,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                      )
                    }
                  }
                }
              }

              Row(verticalAlignment = Alignment.CenterVertically) {
                IconButton(
                  onClick = { deviceToDelete = device },
                  modifier = Modifier
                    .minimumInteractiveComponentSize()
                    .testTag("delete_device_${device.id}")
                ) {
                  Icon(
                    Icons.Default.DeleteOutline,
                    contentDescription = "Delete ${device.name}",
                    tint = StatusRed,
                    modifier = Modifier.size(20.dp)
                  )
                }
                Icon(
                  Icons.AutoMirrored.Filled.KeyboardArrowRight,
                  contentDescription = "Select Offers for ${device.name}",
                  tint = PrimaryGreen,
                  modifier = Modifier.size(22.dp)
                )
              }
            }
          }
        }
      }

      item(key = "home_bottom_spacer", contentType = "spacer") {
        Spacer(modifier = Modifier.height(60.dp))
      }
    }
  }

  deviceToDelete?.let { target ->
    AlertDialog(
      onDismissRequest = { deviceToDelete = null },
      containerColor = DarkSurface,
      title = { Text("Delete Device", color = TextPrimary, fontWeight = FontWeight.Bold) },
      text = {
        Text(
          text = "Remove ${target.name} from devices? Its forwarded offer selections will also be cleared.",
          color = TextSecondary
        )
      },
      confirmButton = {
        TextButton(
          onClick = {
            AppRepository.deleteDevice(target.id)
            Toast.makeText(context, "Removed ${target.name}", Toast.LENGTH_SHORT).show()
            deviceToDelete = null
          }
        ) {
          Text("Delete", color = StatusRed, fontWeight = FontWeight.Bold)
        }
      },
      dismissButton = {
        TextButton(onClick = { deviceToDelete = null }) {
          Text("Cancel", color = TextSecondary)
        }
      }
    )
  }
}

@Composable
fun StatusCard(
  modifier: Modifier = Modifier,
  title: String,
  count: String,
  subtitle: String,
  badgeAction: String? = null,
  badgeEnabled: Boolean = true,
  onBadgeClick: (() -> Unit)? = null,
  bgColor: androidx.compose.ui.graphics.Color,
  iconColor: androidx.compose.ui.graphics.Color,
  icon: androidx.compose.ui.graphics.vector.ImageVector,
  onClick: () -> Unit
) {
  Card(
    shape = RoundedCornerShape(14.dp),
    colors = CardDefaults.cardColors(containerColor = bgColor),
    modifier = modifier
      .height(86.dp)
      .clickable { onClick() }
  ) {
    Column(
      modifier = Modifier
        .fillMaxSize()
        .padding(horizontal = 8.dp, vertical = 8.dp),
      horizontalAlignment = Alignment.CenterHorizontally,
      verticalArrangement = Arrangement.Center
    ) {
      Row(
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically
      ) {
        Icon(icon, contentDescription = null, tint = iconColor, modifier = Modifier.size(16.dp))
        if (badgeAction != null) {
          Spacer(modifier = Modifier.width(6.dp))
          val pillBg = if (badgeEnabled) iconColor.copy(alpha = 0.25f) else DarkSurfaceVariant
          val pillFg = if (badgeEnabled) iconColor else TextSecondary
          Surface(
            shape = RoundedCornerShape(6.dp),
            color = pillBg,
            modifier = if (onBadgeClick != null) {
              Modifier.clickable { onBadgeClick() }
            } else {
              Modifier
            }
          ) {
            Row(
              modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
              verticalAlignment = Alignment.CenterVertically,
              horizontalArrangement = Arrangement.spacedBy(2.dp)
            ) {
              Icon(Icons.Default.Refresh, contentDescription = "Retry Missed", tint = pillFg, modifier = Modifier.size(10.dp))
              Text(
                text = badgeAction,
                style = MaterialTheme.typography.labelSmall,
                fontSize = 10.sp,
                color = pillFg,
                fontWeight = FontWeight.Bold
              )
            }
          }
        }
      }

      Spacer(modifier = Modifier.height(4.dp))

      Text(
        text = title,
        style = MaterialTheme.typography.labelSmall,
        color = TextSecondary,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
        textAlign = TextAlign.Center
      )

      Row(
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically
      ) {
        Text(
          text = count,
          style = MaterialTheme.typography.titleMedium,
          fontWeight = FontWeight.Bold,
          color = TextPrimary,
          maxLines = 1,
          textAlign = TextAlign.Center
        )
        if (badgeAction == null && subtitle.isNotBlank()) {
          Spacer(modifier = Modifier.width(4.dp))
          Text(
            text = "· $subtitle",
            style = MaterialTheme.typography.labelSmall,
            fontSize = 10.sp,
            color = TextSecondary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
          )
        }
      }
    }
  }
}

@Composable
fun rememberGreeting(): String {
  return remember {
    when (Calendar.getInstance().get(Calendar.HOUR_OF_DAY)) {
      in 0..11 -> "Good morning"
      in 12..16 -> "Good afternoon"
      else -> "Good evening"
    }
  }
}
