package com.example.ui.screens

import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color
import android.provider.Settings
import android.widget.Toast
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Save
import androidx.compose.material.icons.filled.SettingsInputAntenna
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material.icons.filled.Wifi
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.example.data.AppRepository
import com.example.network.HostIpCandidate
import com.example.network.HotspotBridgeServer
import com.example.ui.theme.*
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ScanQrScreen(onBack: () -> Unit) {
  val context = LocalContext.current
  val settings by AppRepository.settings.collectAsState()

  var ipCandidates by remember { mutableStateOf<List<HostIpCandidate>>(emptyList()) }
  var selectedIp by remember { mutableStateOf<String?>(null) }
  var isServerListening by remember { mutableStateOf(HotspotBridgeServer.isListening) }
  var boundPort by remember { mutableStateOf(HotspotBridgeServer.boundPort) }

  var ssidInput by remember(settings.hotspotSsid) { mutableStateOf(settings.hotspotSsid) }
  var passInput by remember(settings.hotspotPassword) { mutableStateOf(settings.hotspotPassword) }
  var showPassword by remember { mutableStateOf(false) }

  suspend fun refreshNetworkInfo() {
    val detected = withContext(Dispatchers.IO) {
      HotspotBridgeServer.detectHostIpCandidates()
    }
    if (ipCandidates != detected) {
      ipCandidates = detected
    }
    val listeningNow = HotspotBridgeServer.isListening
    if (isServerListening != listeningNow) {
      isServerListening = listeningNow
    }
    val portNow = HotspotBridgeServer.boundPort
    if (boundPort != portNow) {
      boundPort = portNow
    }
    if (selectedIp == null || detected.none { it.ip == selectedIp }) {
      selectedIp = detected.firstOrNull()?.ip
    }
  }

  LaunchedEffect(Unit) {
    HotspotBridgeServer.bindContext(context)
    HotspotBridgeServer.start()
    while (isActive) {
      refreshNetworkInfo()
      delay(2_000L)
    }
  }

  val activeIp = selectedIp ?: ipCandidates.firstOrNull()?.ip
  val allIps = ipCandidates.map { it.ip }
  val qrPayload = remember(settings.hotspotSsid, settings.hotspotPassword, activeIp, allIps, boundPort) {
    if (activeIp.isNullOrBlank() && settings.hotspotSsid.isBlank()) {
      null
    } else {
      HotspotBridgeServer.buildQrPayload(
        ssid = settings.hotspotSsid,
        password = settings.hotspotPassword,
        primaryHostIp = activeIp,
        allHostIps = allIps,
        port = boundPort
      )
    }
  }

  val qrBitmap = remember(qrPayload) {
    qrPayload?.let { generateRealQrBitmap(it, 680) }
  }

  Scaffold(
    topBar = {
      TopAppBar(
        title = { Text("Connection QR", color = TextPrimary, fontWeight = FontWeight.Bold) },
        navigationIcon = {
          IconButton(
            onClick = onBack,
            modifier = Modifier
              .minimumInteractiveComponentSize()
              .testTag("fwd_qr_back_button")
          ) {
            Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back", tint = TextPrimary)
          }
        },
        actions = {
          IconButton(
            onClick = {
              HotspotBridgeServer.bindContext(context)
              HotspotBridgeServer.start()
              ipCandidates = HotspotBridgeServer.detectHostIpCandidates()
              isServerListening = HotspotBridgeServer.isListening
              boundPort = HotspotBridgeServer.boundPort
              selectedIp = ipCandidates.firstOrNull()?.ip ?: selectedIp
              Toast.makeText(context, "Refreshed host IP addresses", Toast.LENGTH_SHORT).show()
            },
            modifier = Modifier
              .minimumInteractiveComponentSize()
              .testTag("fwd_qr_refresh_button")
          ) {
            Icon(Icons.Default.Refresh, contentDescription = "Refresh IP", tint = PrimaryGreen)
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
        .navigationBarsPadding()
        .verticalScroll(rememberScrollState())
        .padding(16.dp),
      verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
      // Server status + active IP selector
      Card(
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(containerColor = DarkSurface),
        border = BorderStroke(
          1.dp,
          if (isServerListening && activeIp != null) PrimaryGreen.copy(alpha = 0.45f)
          else StatusAmber.copy(alpha = 0.55f)
        ),
        modifier = Modifier.fillMaxWidth()
      ) {
        Column(
          modifier = Modifier.padding(16.dp),
          verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
          Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
          ) {
            Row(
              verticalAlignment = Alignment.CenterVertically,
              horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
              Icon(
                imageVector = if (isServerListening) Icons.Default.CheckCircle else Icons.Default.SettingsInputAntenna,
                contentDescription = null,
                tint = if (isServerListening) PrimaryGreen else StatusAmber,
                modifier = Modifier.size(20.dp)
              )
              Text(
                text = if (isServerListening) "Bridge Listening • Port $boundPort" else "Bridge Starting...",
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.Bold,
                color = if (isServerListening) PrimaryGreen else StatusAmber
              )
            }
            if (!isServerListening) {
              TextButton(
                onClick = {
                  HotspotBridgeServer.bindContext(context)
                  HotspotBridgeServer.start()
                  isServerListening = HotspotBridgeServer.isListening
                },
                modifier = Modifier.minimumInteractiveComponentSize()
              ) {
                Text("Start", color = PrimaryGreen, fontWeight = FontWeight.Bold)
              }
            }
          }

          if (ipCandidates.isEmpty()) {
            Surface(
              shape = RoundedCornerShape(12.dp),
              color = StatusAmber.copy(alpha = 0.12f),
              border = BorderStroke(1.dp, StatusAmber.copy(alpha = 0.45f)),
              modifier = Modifier.fillMaxWidth()
            ) {
              Column(
                modifier = Modifier.padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
              ) {
                Row(
                  verticalAlignment = Alignment.CenterVertically,
                  horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                  Icon(Icons.Default.Warning, contentDescription = null, tint = StatusAmber, modifier = Modifier.size(20.dp))
                  Text(
                    text = "Turn on Mobile Hotspot or connect both phones to the same Wi-Fi, then tap Refresh.",
                    style = MaterialTheme.typography.bodySmall,
                    color = TextPrimary
                  )
                }
                OutlinedButton(
                  onClick = {
                    try {
                      context.startActivity(Intent(Settings.ACTION_WIRELESS_SETTINGS))
                    } catch (_: Exception) {}
                  },
                  border = BorderStroke(1.dp, StatusAmber),
                  modifier = Modifier.minimumInteractiveComponentSize()
                ) {
                  Icon(Icons.Default.Wifi, contentDescription = null, tint = StatusAmber, modifier = Modifier.size(18.dp))
                  Spacer(modifier = Modifier.width(6.dp))
                  Text("Open Hotspot / Wi-Fi Settings", color = StatusAmber)
                }
              }
            }
          } else {
            Text(
              text = "Detected Host IP(s)",
              style = MaterialTheme.typography.labelMedium,
              color = TextSecondary
            )
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
              ipCandidates.forEach { candidate ->
                val isSelected = candidate.ip == activeIp
                Surface(
                  shape = RoundedCornerShape(10.dp),
                  color = if (isSelected) PrimaryGreen.copy(alpha = 0.15f) else DarkSurfaceVariant,
                  border = BorderStroke(1.dp, if (isSelected) PrimaryGreen else BorderColor),
                  modifier = Modifier
                    .fillMaxWidth()
                    .minimumInteractiveComponentSize()
                    .clip(RoundedCornerShape(10.dp))
                    .clickable { selectedIp = candidate.ip }
                ) {
                  Row(
                    modifier = Modifier
                      .fillMaxWidth()
                      .padding(horizontal = 12.dp, vertical = 10.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                  ) {
                    Text(
                      text = candidate.label,
                      style = MaterialTheme.typography.bodySmall,
                      color = if (isSelected) PrimaryGreen else TextSecondary,
                      fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium
                    )
                    Text(
                      text = "${candidate.ip}:$boundPort",
                      style = MaterialTheme.typography.bodySmall,
                      fontFamily = FontFamily.Monospace,
                      fontWeight = FontWeight.Bold,
                      color = TextPrimary
                    )
                  }
                }
              }
            }
          }
        }
      }

      // QR Code Card
      Card(
        shape = RoundedCornerShape(20.dp),
        colors = CardDefaults.cardColors(containerColor = DarkSurface),
        modifier = Modifier.fillMaxWidth()
      ) {
        Column(
          modifier = Modifier
            .fillMaxWidth()
            .padding(24.dp),
          horizontalAlignment = Alignment.CenterHorizontally
        ) {
          Text(
            text = "Scan on Receiver Device",
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.Bold,
            color = TextPrimary
          )
          Spacer(modifier = Modifier.height(4.dp))
          Text(
            text = "Connect the receiver phone to your Hotspot/Wi-Fi, then scan this QR in the Receiver app.",
            style = MaterialTheme.typography.bodySmall,
            color = TextSecondary,
            textAlign = TextAlign.Center
          )
          Spacer(modifier = Modifier.height(20.dp))

          Box(
            modifier = Modifier
              .size(230.dp)
              .clip(RoundedCornerShape(16.dp))
              .background(androidx.compose.ui.graphics.Color.White)
              .padding(10.dp),
            contentAlignment = Alignment.Center
          ) {
            if (qrBitmap != null) {
              Image(
                bitmap = qrBitmap.asImageBitmap(),
                contentDescription = "Host Connection QR Code",
                filterQuality = FilterQuality.None,
                modifier = Modifier.fillMaxSize()
              )
            } else {
              Text(
                text = "Waiting for Hotspot / Wi-Fi IP...",
                color = android.graphics.Color.DKGRAY.let { androidx.compose.ui.graphics.Color(it) },
                style = MaterialTheme.typography.bodySmall,
                textAlign = TextAlign.Center,
                modifier = Modifier.padding(16.dp)
              )
            }
          }

          Spacer(modifier = Modifier.height(18.dp))

          Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(8.dp)
          ) {
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
              Text(text = "Host Address:", color = TextSecondary, style = MaterialTheme.typography.bodyMedium)
              Text(
                text = if (!activeIp.isNullOrBlank()) "$activeIp:$boundPort" else "Not connected",
                color = if (!activeIp.isNullOrBlank()) PrimaryGreen else StatusAmber,
                fontFamily = FontFamily.Monospace,
                fontWeight = FontWeight.Bold,
                style = MaterialTheme.typography.bodyMedium
              )
            }
            if (settings.hotspotSsid.isNotBlank()) {
              Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text(text = "Hotspot SSID:", color = TextSecondary, style = MaterialTheme.typography.bodyMedium)
                Text(
                  text = settings.hotspotSsid,
                  color = TextPrimary,
                  fontWeight = FontWeight.Bold,
                  style = MaterialTheme.typography.bodyMedium
                )
              }
            }
          }
        }
      }

      // Optional Wi-Fi Auto-Join Credentials
      Card(
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(containerColor = DarkSurface),
        border = BorderStroke(1.dp, BorderColor),
        modifier = Modifier.fillMaxWidth()
      ) {
        Column(
          modifier = Modifier.padding(16.dp),
          verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
          Text(
            text = "Hotspot Wi-Fi Details (Optional)",
            style = MaterialTheme.typography.titleSmall,
            fontWeight = FontWeight.Bold,
            color = TextPrimary
          )
          Text(
            text = "Leave blank if the receiver phone is already connected to your Hotspot or Wi-Fi. Fill your real Hotspot Name & Password only if you want QR scanning to include Wi-Fi credentials.",
            style = MaterialTheme.typography.bodySmall,
            color = TextSecondary
          )
          OutlinedTextField(
            value = ssidInput,
            onValueChange = { ssidInput = it },
            label = { Text("Hotspot Name (SSID)") },
            singleLine = true,
            modifier = Modifier
              .fillMaxWidth()
              .testTag("fwd_qr_ssid_input")
          )
          OutlinedTextField(
            value = passInput,
            onValueChange = { passInput = it },
            label = { Text("Hotspot Password") },
            singleLine = true,
            visualTransformation = if (showPassword) VisualTransformation.None else PasswordVisualTransformation(),
            trailingIcon = {
              IconButton(
                onClick = { showPassword = !showPassword },
                modifier = Modifier.minimumInteractiveComponentSize()
              ) {
                Icon(
                  imageVector = if (showPassword) Icons.Default.VisibilityOff else Icons.Default.Visibility,
                  contentDescription = "Toggle password visibility",
                  tint = TextSecondary
                )
              }
            },
            modifier = Modifier
              .fillMaxWidth()
              .testTag("fwd_qr_pass_input")
          )
          Button(
            onClick = {
              AppRepository.updateSettings(
                settings.copy(
                  hotspotSsid = ssidInput.trim(),
                  hotspotPassword = passInput.trim()
                )
              )
              Toast.makeText(context, "Saved Hotspot QR details", Toast.LENGTH_SHORT).show()
            },
            colors = ButtonDefaults.buttonColors(containerColor = PrimaryGreen, contentColor = DarkBackground),
            modifier = Modifier
              .fillMaxWidth()
              .heightIn(min = 48.dp)
              .testTag("fwd_qr_save_wifi_button")
          ) {
            Icon(Icons.Default.Save, contentDescription = null, modifier = Modifier.size(18.dp))
            Spacer(modifier = Modifier.width(8.dp))
            Text("Save Wi-Fi Credentials to QR", fontWeight = FontWeight.Bold)
          }
        }
      }
    }
  }
}

private fun generateRealQrBitmap(content: String, sizePx: Int): Bitmap? {
  return try {
    val hints = mapOf(
      EncodeHintType.CHARACTER_SET to "UTF-8",
      EncodeHintType.ERROR_CORRECTION to ErrorCorrectionLevel.M,
      EncodeHintType.MARGIN to 2
    )
    val bitMatrix = QRCodeWriter().encode(content, BarcodeFormat.QR_CODE, sizePx, sizePx, hints)
    val w = bitMatrix.width
    val h = bitMatrix.height
    val pixels = IntArray(w * h)
    for (y in 0 until h) {
      val rowOffset = y * w
      for (x in 0 until w) {
        pixels[rowOffset + x] = if (bitMatrix.get(x, y)) Color.BLACK else Color.WHITE
      }
    }
    Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).apply {
      setPixels(pixels, 0, w, 0, 0, w, h)
    }
  } catch (_: Exception) {
    null
  }
}
