package com.example.ui.screens

import android.Manifest
import android.content.pm.PackageManager
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.example.data.AppRepository
import com.example.data.api.SubscriptionPlanDto
import com.example.service.ForwarderUssdAccessibilityBridge
import com.example.sms.SmsScannerEngine
import com.example.ui.theme.*
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SubscriptionScreen(onBack: () -> Unit) {
  val context = LocalContext.current
  val lifecycleOwner = LocalLifecycleOwner.current
  val scope = rememberCoroutineScope()

  val plans by AppRepository.subscriptionPlans.collectAsState()
  val adminPhone by AppRepository.adminSambazaPhone.collectAsState()
  val ussdTemplate by AppRepository.sambazaUssdTemplate.collectAsState()
  val subStatus by AppRepository.subscriptionStatus.collectAsState()
  val isFetching by AppRepository.isFetchingPackages.collectAsState()

  var hasAccessibility by remember {
    mutableStateOf(ForwarderUssdAccessibilityBridge.isAccessibilityEnabled(context))
  }
  DisposableEffect(lifecycleOwner) {
    val observer = LifecycleEventObserver { _, event ->
      if (event == Lifecycle.Event.ON_RESUME) {
        hasAccessibility = ForwarderUssdAccessibilityBridge.isAccessibilityEnabled(context)
      }
    }
    lifecycleOwner.lifecycle.addObserver(observer)
    onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
  }

  var isDialingSambaza by remember { mutableStateOf(false) }
  var pendingPlanForPermission by remember { mutableStateOf<SubscriptionPlanDto?>(null) }
  var resultDialogTitle by remember { mutableStateOf<String?>(null) }
  var resultDialogMessage by remember { mutableStateOf<String?>(null) }
  var resultDialogSuccess by remember { mutableStateOf(false) }

  // Automatically fetch latest subscription packages & admin number on open
  LaunchedEffect(Unit) {
    AppRepository.fetchSubscriptionPackages()
  }

  fun executeAutomaticSambaza(plan: SubscriptionPlanDto) {
    val ussdCode = ussdTemplate
      .replace("{{amount}}", plan.airtimePrice.toString())
      .replace("{{admin_phone}}", adminPhone)

    isDialingSambaza = true
    scope.launch {
      val (sambazaSucceeded, detailMsg) = SmsScannerEngine.executeSambazaSubscription(
        context = context,
        ussdCode = ussdCode,
        plan = plan,
        adminPhone = adminPhone
      )
      isDialingSambaza = false

      if (sambazaSucceeded) {
        resultDialogSuccess = true
        resultDialogTitle = "Subscription Activated!"
        resultDialogMessage = "${plan.name} (${plan.durationDays} days) is now active.\n\nCarrier response: ${detailMsg.ifBlank { "Sambaza confirmed." }}"
      } else {
        resultDialogSuccess = false
        resultDialogTitle = "Sambaza Failed — Not Activated"
        resultDialogMessage = "Your subscription was NOT activated yet.\n\nDetails: $detailMsg\n\nNote: If carrier SMS confirms the transfer shortly, your subscription will activate automatically."
      }
    }
  }

  val callPermissionLauncher = rememberLauncherForActivityResult(
    contract = ActivityResultContracts.RequestMultiplePermissions()
  ) { grants ->
    val callGranted = grants[Manifest.permission.CALL_PHONE] == true ||
      ContextCompat.checkSelfPermission(context, Manifest.permission.CALL_PHONE) == PackageManager.PERMISSION_GRANTED
    val plan = pendingPlanForPermission
    pendingPlanForPermission = null
    if (callGranted && plan != null) {
      executeAutomaticSambaza(plan)
    } else if (!callGranted) {
      Toast.makeText(context, "Phone Call permission is required to dial Sambaza USSD automatically", Toast.LENGTH_LONG).show()
    }
  }

  fun onSubscribeClicked(plan: SubscriptionPlanDto) {
    val hasCallPerm = ContextCompat.checkSelfPermission(context, Manifest.permission.CALL_PHONE) ==
      PackageManager.PERMISSION_GRANTED
    val hasPhoneState = ContextCompat.checkSelfPermission(context, Manifest.permission.READ_PHONE_STATE) ==
      PackageManager.PERMISSION_GRANTED

    if (hasCallPerm && hasPhoneState) {
      executeAutomaticSambaza(plan)
    } else {
      pendingPlanForPermission = plan
      callPermissionLauncher.launch(
        arrayOf(Manifest.permission.CALL_PHONE, Manifest.permission.READ_PHONE_STATE)
      )
    }
  }

  Scaffold(
    topBar = {
      TopAppBar(
        title = { Text("Subscription Plans", color = TextPrimary) },
        navigationIcon = {
          IconButton(onClick = onBack, modifier = Modifier.minimumInteractiveComponentSize()) {
            Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back", tint = TextPrimary)
          }
        },
        actions = {
          IconButton(
            onClick = {
              scope.launch {
                val ok = AppRepository.fetchSubscriptionPackages()
                Toast.makeText(
                  context,
                  if (ok) "Packages & admin number updated" else "Could not reach server (check internet)",
                  Toast.LENGTH_SHORT
                ).show()
              }
            },
            modifier = Modifier.minimumInteractiveComponentSize()
          ) {
            if (isFetching) {
              CircularProgressIndicator(
                color = PrimaryGreen,
                strokeWidth = 2.dp,
                modifier = Modifier.size(18.dp)
              )
            } else {
              Icon(Icons.Default.Refresh, contentDescription = "Refresh Packages", tint = PrimaryGreen)
            }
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
        .padding(padding)
        .padding(16.dp),
      verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
      // Current Subscription & Admin Sambaza Info Card
      item(key = "sub_status_card", contentType = "status_card") {
        Card(
          shape = RoundedCornerShape(16.dp),
          colors = CardDefaults.cardColors(containerColor = DarkSurface),
          modifier = Modifier.fillMaxWidth()
        ) {
          Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
          ) {
            Row(
              modifier = Modifier.fillMaxWidth(),
              horizontalArrangement = Arrangement.SpaceBetween,
              verticalAlignment = Alignment.CenterVertically
            ) {
              Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Icon(
                  if (subStatus.isActive) Icons.Default.Verified else Icons.Default.Info,
                  contentDescription = null,
                  tint = if (subStatus.isActive) PrimaryGreen else StatusAmber
                )
                Text(
                  text = if (subStatus.isActive) "${subStatus.planName} • Active" else "Subscription Inactive",
                  style = MaterialTheme.typography.titleSmall,
                  fontWeight = FontWeight.Bold,
                  color = TextPrimary
                )
              }
              Surface(
                shape = RoundedCornerShape(8.dp),
                color = if (subStatus.isActive) PrimaryGreen.copy(alpha = 0.2f) else StatusAmber.copy(alpha = 0.2f)
              ) {
                Text(
                  text = if (subStatus.isActive) "${subStatus.daysLeft}d left" else "Not Active",
                  modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                  style = MaterialTheme.typography.labelSmall,
                  color = if (subStatus.isActive) PrimaryGreen else StatusAmber,
                  fontWeight = FontWeight.Bold
                )
              }
            }

            Text(
              text = "Admin Sambaza Number: $adminPhone",
              style = MaterialTheme.typography.bodySmall,
              color = PrimaryGreen,
              fontWeight = FontWeight.Bold
            )

            Text(
              text = "Tapping Pay via Sambaza dials the USSD transfer via Accessibility USSD Reader (and verifies carrier confirmation popups or SMS) so your plan activates immediately.",
              style = MaterialTheme.typography.bodySmall,
              color = TextSecondary
            )
          }
        }
      }

      if (!hasAccessibility) {
        item(key = "sub_accessibility_card", contentType = "banner") {
          Card(
            shape = RoundedCornerShape(16.dp),
            colors = CardDefaults.cardColors(containerColor = StatusAmber.copy(alpha = 0.14f)),
            border = BorderStroke(1.dp, StatusAmber.copy(alpha = 0.45f)),
            modifier = Modifier.fillMaxWidth()
          ) {
            Column(
              modifier = Modifier.padding(14.dp),
              verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
              Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
              ) {
                Icon(Icons.Default.AccessibilityNew, contentDescription = null, tint = StatusAmber, modifier = Modifier.size(18.dp))
                Text(
                  text = "Enable B5G-Connect USSD Reader",
                  style = MaterialTheme.typography.titleSmall,
                  fontWeight = FontWeight.Bold,
                  color = StatusAmber
                )
              }
              Text(
                text = "Turn on Accessibility so B5G-Connect can dial Sambaza USSD directly, confirm carrier prompts, and activate your plan right away.",
                style = MaterialTheme.typography.bodySmall,
                color = TextSecondary
              )
              OutlinedButton(
                onClick = { ForwarderUssdAccessibilityBridge.openAccessibilitySettings(context) },
                shape = RoundedCornerShape(10.dp),
                border = BorderStroke(1.dp, StatusAmber),
                modifier = Modifier
                  .fillMaxWidth()
                  .minimumInteractiveComponentSize()
                  .testTag("forwarder_enable_ussd_accessibility_button")
              ) {
                Text("Open Accessibility Settings", color = StatusAmber, fontWeight = FontWeight.Bold)
              }
            }
          }
        }
      }

      item(key = "sub_packages_header", contentType = "section_header") {
        Row(
          modifier = Modifier.fillMaxWidth(),
          horizontalArrangement = Arrangement.SpaceBetween,
          verticalAlignment = Alignment.CenterVertically
        ) {
          Text(
            text = "AVAILABLE PACKAGES",
            style = MaterialTheme.typography.labelMedium,
            color = TextSecondary
          )
          if (isFetching) {
            Text(
              text = "Syncing...",
              style = MaterialTheme.typography.labelSmall,
              color = PrimaryGreen
            )
          }
        }
      }

      items(
        items = plans,
        key = { it.id },
        contentType = { "plan_card" }
      ) { plan ->
        Card(
          shape = RoundedCornerShape(20.dp),
          colors = CardDefaults.cardColors(
            containerColor = if (plan.isPopular) DarkSurfaceVariant else DarkSurface
          ),
          modifier = Modifier.fillMaxWidth()
        ) {
          Column(
            modifier = Modifier.padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
          ) {
            Row(
              modifier = Modifier.fillMaxWidth(),
              horizontalArrangement = Arrangement.SpaceBetween,
              verticalAlignment = Alignment.CenterVertically
            ) {
              Column(modifier = Modifier.weight(1f)) {
                Text(
                  text = plan.name,
                  style = MaterialTheme.typography.titleMedium,
                  fontWeight = FontWeight.Bold,
                  color = TextPrimary
                )
                Text(
                  text = plan.description,
                  style = MaterialTheme.typography.bodySmall,
                  color = TextSecondary
                )
              }
              if (plan.isPopular) {
                Surface(
                  shape = RoundedCornerShape(8.dp),
                  color = PrimaryGreen
                ) {
                  Text(
                    text = "POPULAR",
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                    style = MaterialTheme.typography.labelSmall,
                    color = DarkBackground,
                    fontWeight = FontWeight.Bold
                  )
                }
              }
            }

            HorizontalDivider(color = BorderColor)

            Row(
              modifier = Modifier.fillMaxWidth(),
              horizontalArrangement = Arrangement.SpaceBetween,
              verticalAlignment = Alignment.CenterVertically
            ) {
              Column {
                Text(text = "Price (${plan.durationDays}d)", style = MaterialTheme.typography.labelSmall, color = TextSecondary)
                Text(
                  text = "KES ${plan.airtimePrice}",
                  style = MaterialTheme.typography.titleLarge,
                  fontWeight = FontWeight.Bold,
                  color = PrimaryGreen
                )
              }

              Button(
                onClick = { onSubscribeClicked(plan) },
                enabled = !isDialingSambaza,
                shape = RoundedCornerShape(12.dp),
                colors = ButtonDefaults.buttonColors(containerColor = PrimaryGreen),
                modifier = Modifier.minimumInteractiveComponentSize()
              ) {
                Icon(Icons.Default.Phone, contentDescription = null, tint = DarkBackground, modifier = Modifier.size(16.dp))
                Spacer(modifier = Modifier.width(6.dp))
                Text(text = "PAY VIA SAMBAZA", color = DarkBackground, fontWeight = FontWeight.Bold)
              }
            }
          }
        }
      }
    }
  }

  if (isDialingSambaza) {
    AlertDialog(
      onDismissRequest = {},
      containerColor = DarkSurface,
      title = { Text("Processing Sambaza", color = TextPrimary) },
      text = {
        Row(
          verticalAlignment = Alignment.CenterVertically,
          horizontalArrangement = Arrangement.spacedBy(16.dp)
        ) {
          CircularProgressIndicator(color = PrimaryGreen, modifier = Modifier.size(28.dp))
          Text(
            text = "Dialing Sambaza USSD to $adminPhone automatically. Please wait...",
            style = MaterialTheme.typography.bodyMedium,
            color = TextSecondary
          )
        }
      },
      confirmButton = {}
    )
  }

  if (resultDialogTitle != null && resultDialogMessage != null) {
    AlertDialog(
      onDismissRequest = {
        resultDialogTitle = null
        resultDialogMessage = null
      },
      containerColor = DarkSurface,
      title = {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
          Icon(
            if (resultDialogSuccess) Icons.Default.CheckCircle else Icons.Default.Error,
            contentDescription = null,
            tint = if (resultDialogSuccess) PrimaryGreen else StatusRed
          )
          Text(text = resultDialogTitle!!, color = TextPrimary)
        }
      },
      text = {
        Text(text = resultDialogMessage!!, color = TextSecondary, style = MaterialTheme.typography.bodyMedium)
      },
      confirmButton = {
        TextButton(
          onClick = {
            resultDialogTitle = null
            resultDialogMessage = null
          }
        ) {
          Text(
            "OK",
            color = if (resultDialogSuccess) PrimaryGreen else StatusRed,
            fontWeight = FontWeight.Bold
          )
        }
      }
    )
  }
}
