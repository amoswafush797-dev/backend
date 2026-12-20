package com.example.ui.screens

import android.widget.Toast
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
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
import androidx.compose.ui.unit.sp
import com.example.BuildConfig
import com.example.data.AppRepository
import com.example.data.AppUpdateChecker
import com.example.ui.theme.*
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun UpdatesScreen(onBack: () -> Unit) {
  val context = LocalContext.current
  val scope = rememberCoroutineScope()
  val availableUpdate by AppRepository.availableUpdate.collectAsState()
  val isChecking by AppRepository.isCheckingUpdates.collectAsState()
  val statusMessage by AppRepository.updateStatusMessage.collectAsState()

  LaunchedEffect(Unit) {
    AppRepository.checkForUpdates(manual = false)
  }

  Scaffold(
    topBar = {
      TopAppBar(
        title = { Text("Updates", color = TextPrimary) },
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
    Column(
      modifier = Modifier
        .fillMaxSize()
        .padding(padding)
        .verticalScroll(rememberScrollState())
        .padding(16.dp),
      verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
      Card(
        shape = RoundedCornerShape(20.dp),
        colors = CardDefaults.cardColors(containerColor = DarkSurface),
        modifier = Modifier.fillMaxWidth()
      ) {
        Column(
          modifier = Modifier.padding(24.dp),
          verticalArrangement = Arrangement.spacedBy(16.dp),
          horizontalAlignment = Alignment.CenterHorizontally
        ) {
          Icon(Icons.Default.SystemUpdate, contentDescription = null, tint = PrimaryGreen, modifier = Modifier.size(48.dp))
          Text(
            text = "B5G-Connect v${BuildConfig.VERSION_NAME} (Build ${BuildConfig.VERSION_CODE})",
            style = MaterialTheme.typography.titleLarge,
            fontWeight = FontWeight.Bold,
            color = TextPrimary
          )
          val subText = when {
            isChecking -> "Checking updates..."
            availableUpdate != null -> "Version ${availableUpdate!!.versionName.ifBlank { availableUpdate!!.versionCode.toString() }} is available"
            statusMessage != null -> statusMessage!!
            else -> "You are running the latest version"
          }
          Text(
            text = subText,
            style = MaterialTheme.typography.bodyMedium,
            color = if (availableUpdate != null) StatusAmber else PrimaryGreen,
            fontWeight = FontWeight.SemiBold
          )

          HorizontalDivider(color = BorderColor)

          if (availableUpdate != null) {
            val info = availableUpdate!!
            val nextLabel = info.versionName.ifBlank { info.versionCode.toString() }
            Column(modifier = Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
              Text(
                text = "Version $nextLabel is available (your app is version ${BuildConfig.VERSION_NAME}). Updating preserves all app data, permissions, cache, and messages.",
                color = TextPrimary,
                style = MaterialTheme.typography.bodyMedium
              )
              if (info.releaseNotes.isNotBlank()) {
                Text(
                  text = info.releaseNotes,
                  color = TextSecondary,
                  style = MaterialTheme.typography.bodySmall
                )
              }
            }
            Button(
              onClick = {
                val opened = AppUpdateChecker.openUpdateDownload(context, info.downloadUrl)
                if (!opened) {
                  Toast.makeText(context, "No download link provided yet for v$nextLabel", Toast.LENGTH_SHORT).show()
                }
              },
              colors = ButtonDefaults.buttonColors(containerColor = PrimaryGreen, contentColor = DarkBackground),
              shape = RoundedCornerShape(12.dp),
              modifier = Modifier
                .fillMaxWidth()
                .height(50.dp)
                .testTag("forwarder_updates_screen_download_button")
            ) {
              Icon(Icons.Default.Download, contentDescription = null, modifier = Modifier.size(18.dp))
              Spacer(modifier = Modifier.width(8.dp))
              Text("UPDATE TO v$nextLabel", fontWeight = FontWeight.Bold, fontSize = 15.sp)
            }
          } else {
            Column(modifier = Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
              Text("• High-frequency millisecond M-PESA scanning", color = TextSecondary, style = MaterialTheme.typography.bodySmall)
              Text("• Advanced USSD multi-step prompt routing", color = TextSecondary, style = MaterialTheme.typography.bodySmall)
              Text("• Masked phonebook auto-lookup resolver", color = TextSecondary, style = MaterialTheme.typography.bodySmall)
              Text("• App data, permissions, cache, and messages are preserved across updates", color = TextSecondary, style = MaterialTheme.typography.bodySmall)
            }
          }

          Spacer(modifier = Modifier.height(4.dp))

          OutlinedButton(
            onClick = {
              scope.launch {
                val found = AppRepository.checkForUpdates(manual = true)
                if (found == null) {
                  Toast.makeText(
                    context,
                    AppRepository.updateStatusMessage.value ?: "App is fully up to date!",
                    Toast.LENGTH_SHORT
                  ).show()
                }
              }
            },
            enabled = !isChecking,
            border = BorderStroke(1.dp, PrimaryGreen),
            modifier = Modifier
              .fillMaxWidth()
              .height(50.dp)
              .testTag("forwarder_check_updates_button"),
            shape = RoundedCornerShape(12.dp)
          ) {
            if (isChecking) {
              CircularProgressIndicator(color = PrimaryGreen, strokeWidth = 2.dp, modifier = Modifier.size(18.dp))
              Spacer(modifier = Modifier.width(8.dp))
              Text("CHECKING...", color = PrimaryGreen, fontWeight = FontWeight.Bold, fontSize = 15.sp)
            } else {
              Text("CHECK FOR UPDATES", color = PrimaryGreen, fontWeight = FontWeight.Bold, fontSize = 15.sp)
            }
          }
        }
      }
    }
  }
}
