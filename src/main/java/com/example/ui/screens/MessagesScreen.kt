package com.example.ui.screens

import android.Manifest
import android.content.pm.PackageManager
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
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
import com.example.model.MessageItem
import com.example.model.MessageStatus
import com.example.sms.SmsScannerEngine
import com.example.ui.theme.*
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.TimeZone

private enum class DateFilterMode {
  ALL, TODAY, YESTERDAY, LAST_7_DAYS, CUSTOM_DAY
}

private val MessageFilterTabs = listOf("Pending", "Sent", "Missed", "Masked", "All")

@OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class)
@Composable
fun MessagesScreen(
  messages: List<MessageItem>,
  initialTab: String = "All",
  onBack: () -> Unit,
  onRetry: (String) -> Unit,
  onRetrySelected: (Set<String>) -> Unit,
  onRetryAllMissed: () -> Unit,
  onDeleteSelected: (Set<String>) -> Unit,
  onResolve: (String, String) -> Unit
) {
  val context = LocalContext.current
  val lifecycleOwner = LocalLifecycleOwner.current
  var selectedTab by remember(initialTab) { mutableStateOf(initialTab) }
  var isSearching by remember { mutableStateOf(false) }
  var searchQuery by remember { mutableStateOf("") }
  var selectedIds by remember { mutableStateOf(setOf<String>()) }

  fun checkSmsGranted(): Boolean {
    return ContextCompat.checkSelfPermission(context, Manifest.permission.READ_SMS) == PackageManager.PERMISSION_GRANTED &&
      ContextCompat.checkSelfPermission(context, Manifest.permission.RECEIVE_SMS) == PackageManager.PERMISSION_GRANTED
  }

  var hasSmsPermission by remember { mutableStateOf(checkSmsGranted()) }
  val smsPermissionLauncher = rememberLauncherForActivityResult(
    contract = ActivityResultContracts.RequestMultiplePermissions()
  ) {
    val granted = checkSmsGranted()
    hasSmsPermission = granted
    if (granted) {
      SmsScannerEngine.onPermissionsGranted(context)
      Toast.makeText(context, "Scanning M-PESA inbox...", Toast.LENGTH_SHORT).show()
    } else {
      Toast.makeText(context, "SMS permission is needed to scan M-PESA messages", Toast.LENGTH_SHORT).show()
    }
  }

  DisposableEffect(lifecycleOwner) {
    val observer = LifecycleEventObserver { _, event ->
      if (event == Lifecycle.Event.ON_RESUME) {
        hasSmsPermission = checkSmsGranted()
      }
    }
    lifecycleOwner.lifecycle.addObserver(observer)
    onDispose {
      lifecycleOwner.lifecycle.removeObserver(observer)
    }
  }

  var dateFilterMode by remember { mutableStateOf(DateFilterMode.ALL) }
  var customDateUtcMillis by remember { mutableStateOf<Long?>(null) }
  var showDateMenu by remember { mutableStateOf(false) }
  var showDatePicker by remember { mutableStateOf(false) }

  var messageToResolve by remember { mutableStateOf<MessageItem?>(null) }
  var manualPhoneInput by remember { mutableStateOf("") }

  val dateLabelFormatter = remember { SimpleDateFormat("dd MMM yyyy", Locale.getDefault()) }

  // Keep selectedIds clean if messages are deleted
  LaunchedEffect(messages) {
    if (selectedIds.isNotEmpty()) {
      val validIds = messages.mapTo(HashSet(messages.size)) { it.id }
      val cleaned = selectedIds.intersect(validIds)
      if (cleaned.size != selectedIds.size) {
        selectedIds = cleaned
      }
    }
  }

  val dateRangeBounds = remember(dateFilterMode, customDateUtcMillis) {
    computeLocalDayBounds(dateFilterMode, customDateUtcMillis)
  }

  val activeDateLabel = remember(dateFilterMode, customDateUtcMillis) {
    when (dateFilterMode) {
      DateFilterMode.ALL -> null
      DateFilterMode.TODAY -> "Today"
      DateFilterMode.YESTERDAY -> "Yesterday"
      DateFilterMode.LAST_7_DAYS -> "Last 7 Days"
      DateFilterMode.CUSTOM_DAY -> customDateUtcMillis?.let { utc ->
        val (startMs, _) = computeLocalDayBounds(DateFilterMode.CUSTOM_DAY, utc) ?: return@let null
        dateLabelFormatter.format(Date(startMs))
      }
    }
  }

  val debouncedSearchQuery by produceState(initialValue = searchQuery, key1 = searchQuery) {
    if (searchQuery.isEmpty()) {
      value = ""
    } else {
      kotlinx.coroutines.delay(120L)
      value = searchQuery
    }
  }

  val filteredMessages = remember(messages, selectedTab, debouncedSearchQuery, dateRangeBounds) {
    messages.filter { msg ->
      val matchesTab = when (selectedTab) {
        "Pending" -> msg.status == MessageStatus.PENDING
        "Sent" -> msg.status == MessageStatus.SENT
        "Missed" -> msg.status == MessageStatus.MISSED
        "Masked" -> msg.status == MessageStatus.MASKED
        else -> true
      }
      val matchesSearch = AppRepository.matchesMessageSearch(msg, debouncedSearchQuery)
      val matchesDate = dateRangeBounds == null ||
        (msg.timestampMs in dateRangeBounds.first..dateRangeBounds.second)
      matchesTab && matchesSearch && matchesDate
    }
  }

  val missedCount = remember(messages) { messages.count { it.status == MessageStatus.MISSED } }
  val filteredIds = remember(filteredMessages) { filteredMessages.mapTo(HashSet(filteredMessages.size)) { it.id } }
  val allVisibleSelected = remember(filteredIds, selectedIds) {
    filteredIds.isNotEmpty() && selectedIds.isNotEmpty() && filteredIds.all { it in selectedIds }
  }
  val selectedMissedIds = remember(messages, selectedIds) {
    if (selectedIds.isEmpty()) {
      emptySet()
    } else {
      messages
        .asSequence()
        .filter { it.id in selectedIds && it.status == MessageStatus.MISSED }
        .mapTo(HashSet()) { it.id }
    }
  }

  Scaffold(
    topBar = {
      TopAppBar(
        title = {
          if (isSearching) {
            TextField(
              value = searchQuery,
              onValueChange = { searchQuery = it },
              placeholder = { Text("Search M-PESA ref or phone...", color = TextSecondary) },
              singleLine = true,
              colors = TextFieldDefaults.colors(
                focusedContainerColor = Color.Transparent,
                unfocusedContainerColor = Color.Transparent,
                focusedTextColor = TextPrimary,
                unfocusedTextColor = TextPrimary,
                cursorColor = PrimaryGreen
              ),
              modifier = Modifier.fillMaxWidth()
            )
          } else {
            Text("Messages", color = TextPrimary)
          }
        },
        navigationIcon = {
          IconButton(onClick = onBack, modifier = Modifier.minimumInteractiveComponentSize()) {
            Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back", tint = TextPrimary)
          }
        },
        actions = {
          IconButton(
            onClick = {
              isSearching = !isSearching
              if (!isSearching) searchQuery = ""
            },
            modifier = Modifier.minimumInteractiveComponentSize()
          ) {
            Icon(if (isSearching) Icons.Default.Close else Icons.Default.Search, contentDescription = "Search", tint = TextPrimary)
          }
          Box {
            IconButton(
              onClick = { showDateMenu = true },
              modifier = Modifier.minimumInteractiveComponentSize()
            ) {
              Icon(
                Icons.Default.DateRange,
                contentDescription = "Filter by Date",
                tint = if (dateFilterMode != DateFilterMode.ALL) PrimaryGreen else TextPrimary
              )
            }
            DropdownMenu(
              expanded = showDateMenu,
              onDismissRequest = { showDateMenu = false },
              containerColor = DarkSurfaceVariant
            ) {
              DropdownMenuItem(
                text = { Text("All Dates", color = TextPrimary) },
                onClick = {
                  dateFilterMode = DateFilterMode.ALL
                  showDateMenu = false
                }
              )
              DropdownMenuItem(
                text = { Text("Today", color = TextPrimary) },
                onClick = {
                  dateFilterMode = DateFilterMode.TODAY
                  showDateMenu = false
                }
              )
              DropdownMenuItem(
                text = { Text("Yesterday", color = TextPrimary) },
                onClick = {
                  dateFilterMode = DateFilterMode.YESTERDAY
                  showDateMenu = false
                }
              )
              DropdownMenuItem(
                text = { Text("Last 7 Days", color = TextPrimary) },
                onClick = {
                  dateFilterMode = DateFilterMode.LAST_7_DAYS
                  showDateMenu = false
                }
              )
              DropdownMenuItem(
                text = { Text("Pick Date...", color = PrimaryGreen, fontWeight = FontWeight.Bold) },
                onClick = {
                  showDateMenu = false
                  showDatePicker = true
                }
              )
            }
          }
          IconButton(
            onClick = {
              if (!checkSmsGranted()) {
                smsPermissionLauncher.launch(
                  arrayOf(Manifest.permission.RECEIVE_SMS, Manifest.permission.READ_SMS)
                )
              } else if (!AppRepository.isServiceRunning.value) {
                Toast.makeText(context, "Service is stopped — tap START on Home", Toast.LENGTH_SHORT).show()
              } else {
                SmsScannerEngine.manualScanInboxNow(context)
                Toast.makeText(context, "Scanning M-PESA inbox...", Toast.LENGTH_SHORT).show()
              }
            },
            modifier = Modifier.minimumInteractiveComponentSize()
          ) {
            Icon(Icons.Default.Sync, contentDescription = "Scan Inbox", tint = PrimaryGreen)
          }
        },
        colors = TopAppBarDefaults.topAppBarColors(containerColor = DarkBackground)
      )
    },
    bottomBar = {
      if (selectedIds.isNotEmpty()) {
        Surface(
          color = DarkSurfaceVariant,
          tonalElevation = 8.dp,
          modifier = Modifier
            .fillMaxWidth()
            .navigationBarsPadding()
        ) {
          Row(
            modifier = Modifier
              .fillMaxWidth()
              .padding(horizontal = 16.dp, vertical = 10.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
          ) {
            Text(
              text = "${selectedIds.size} selected",
              style = MaterialTheme.typography.titleSmall,
              fontWeight = FontWeight.Bold,
              color = TextPrimary
            )

            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
              if (selectedMissedIds.isNotEmpty()) {
                Button(
                  onClick = {
                    if (!AppRepository.hasActiveSubscription()) {
                      Toast.makeText(context, "Active subscription required to forward", Toast.LENGTH_SHORT).show()
                      return@Button
                    }
                    val count = selectedMissedIds.size
                    onRetrySelected(selectedMissedIds)
                    selectedIds = emptySet()
                    Toast.makeText(context, "Retrying $count missed message(s)...", Toast.LENGTH_SHORT).show()
                  },
                  colors = ButtonDefaults.buttonColors(containerColor = PrimaryGreen, contentColor = DarkBackground),
                  shape = RoundedCornerShape(10.dp),
                  contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                  modifier = Modifier.minimumInteractiveComponentSize()
                ) {
                  Icon(Icons.Default.Refresh, contentDescription = null, modifier = Modifier.size(16.dp))
                  Spacer(modifier = Modifier.width(4.dp))
                  Text("Retry (${selectedMissedIds.size})", style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold)
                }
              }

              Button(
                onClick = {
                  val count = selectedIds.size
                  onDeleteSelected(selectedIds)
                  selectedIds = emptySet()
                  Toast.makeText(context, "Deleted $count message(s)", Toast.LENGTH_SHORT).show()
                },
                colors = ButtonDefaults.buttonColors(containerColor = StatusRed, contentColor = DarkBackground),
                shape = RoundedCornerShape(10.dp),
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                modifier = Modifier.minimumInteractiveComponentSize()
              ) {
                Icon(Icons.Default.Delete, contentDescription = null, modifier = Modifier.size(16.dp))
                Spacer(modifier = Modifier.width(4.dp))
                Text("Delete", style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold)
              }
            }
          }
        }
      }
    },
    containerColor = DarkBackground
  ) { padding ->
    Column(
      modifier = Modifier
        .fillMaxSize()
        .padding(padding)
        .padding(horizontal = 16.dp),
      verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
      // Equal-width Filter Tabs Row fitting full screen width
      Row(
        modifier = Modifier
          .fillMaxWidth()
          .padding(vertical = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp)
      ) {
        MessageFilterTabs.forEach { tab ->
          val isSelected = selectedTab == tab
          val activeColor = when (tab) {
            "Pending" -> StatusAmber
            "Sent" -> PrimaryGreen
            "Missed" -> StatusRed
            "Masked" -> StatusPurple
            else -> PrimaryGreen
          }
          Surface(
            shape = RoundedCornerShape(10.dp),
            color = if (isSelected) activeColor else DarkSurface,
            modifier = Modifier
              .weight(1f)
              .minimumInteractiveComponentSize()
              .clip(RoundedCornerShape(10.dp))
              .clickable { selectedTab = tab }
          ) {
            Box(
              modifier = Modifier
                .fillMaxWidth()
                .padding(vertical = 10.dp, horizontal = 2.dp),
              contentAlignment = Alignment.Center
            ) {
              Text(
                text = tab,
                fontSize = 12.sp,
                fontWeight = FontWeight.Bold,
                color = if (isSelected) DarkBackground else TextSecondary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                textAlign = TextAlign.Center
              )
            }
          }
        }
      }

      // Active Date Filter indicator pill
      if (activeDateLabel != null) {
        Row(
          modifier = Modifier.fillMaxWidth(),
          horizontalArrangement = Arrangement.Start,
          verticalAlignment = Alignment.CenterVertically
        ) {
          Surface(
            shape = RoundedCornerShape(8.dp),
            color = PrimaryGreen.copy(alpha = 0.18f),
            modifier = Modifier.clickable { dateFilterMode = DateFilterMode.ALL }
          ) {
            Row(
              modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
              verticalAlignment = Alignment.CenterVertically,
              horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
              Icon(Icons.Default.DateRange, contentDescription = null, tint = PrimaryGreen, modifier = Modifier.size(14.dp))
              Text(
                text = "Date: $activeDateLabel",
                style = MaterialTheme.typography.labelSmall,
                color = PrimaryGreen,
                fontWeight = FontWeight.Bold
              )
              Icon(Icons.Default.Close, contentDescription = "Clear date filter", tint = PrimaryGreen, modifier = Modifier.size(14.dp))
            }
          }
        }
      }

      // Select All + Quick Retry Missed bar
      if (filteredMessages.isNotEmpty() || missedCount > 0) {
        Row(
          modifier = Modifier.fillMaxWidth(),
          horizontalArrangement = Arrangement.SpaceBetween,
          verticalAlignment = Alignment.CenterVertically
        ) {
          if (filteredMessages.isNotEmpty()) {
            Row(
              verticalAlignment = Alignment.CenterVertically,
              modifier = Modifier
                .clip(RoundedCornerShape(8.dp))
                .clickable {
                  selectedIds = if (allVisibleSelected) {
                    selectedIds - filteredIds
                  } else {
                    selectedIds + filteredIds
                  }
                }
                .padding(end = 8.dp)
            ) {
              Checkbox(
                checked = allVisibleSelected,
                onCheckedChange = { checked ->
                  selectedIds = if (checked) {
                    selectedIds + filteredIds
                  } else {
                    selectedIds - filteredIds
                  }
                },
                colors = CheckboxDefaults.colors(checkedColor = PrimaryGreen, uncheckedColor = TextSecondary)
              )
              Text(
                text = if (allVisibleSelected) "Deselect All" else "Select All",
                style = MaterialTheme.typography.labelMedium,
                color = TextSecondary
              )
            }
          } else {
            Spacer(modifier = Modifier.width(1.dp))
          }

          if (missedCount > 0) {
            Button(
              onClick = {
                if (!AppRepository.hasActiveSubscription()) {
                  Toast.makeText(context, "Active subscription required to forward", Toast.LENGTH_SHORT).show()
                  return@Button
                }
                onRetryAllMissed()
                Toast.makeText(context, "Retrying $missedCount missed message(s)...", Toast.LENGTH_SHORT).show()
              },
              colors = ButtonDefaults.buttonColors(
                containerColor = StatusRed.copy(alpha = 0.2f),
                contentColor = StatusRed
              ),
              shape = RoundedCornerShape(10.dp),
              contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
              modifier = Modifier.minimumInteractiveComponentSize()
            ) {
              Icon(Icons.Default.Refresh, contentDescription = null, modifier = Modifier.size(16.dp))
              Spacer(modifier = Modifier.width(4.dp))
              Text("Retry Missed ($missedCount)", style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold)
            }
          }
        }
      }

      if (filteredMessages.isEmpty()) {
        Box(
          modifier = Modifier.fillMaxSize(),
          contentAlignment = Alignment.Center
        ) {
          Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(8.dp)
          ) {
            Icon(Icons.Default.Sms, contentDescription = null, tint = TextSecondary, modifier = Modifier.size(40.dp))
            Text(
              text = "No messages in $selectedTab yet",
              style = MaterialTheme.typography.bodyMedium,
              color = TextSecondary
            )
            Text(
              text = if (hasSmsPermission) {
                "New M-PESA SMS after install appear here instantly"
              } else {
                "Allow SMS permission to scan M-PESA messages"
              },
              style = MaterialTheme.typography.bodySmall,
              color = TextSecondary
            )
            if (!hasSmsPermission) {
              Spacer(modifier = Modifier.height(4.dp))
              Button(
                onClick = {
                  smsPermissionLauncher.launch(
                    arrayOf(Manifest.permission.RECEIVE_SMS, Manifest.permission.READ_SMS)
                  )
                },
                colors = ButtonDefaults.buttonColors(containerColor = PrimaryGreen, contentColor = DarkBackground),
                shape = RoundedCornerShape(10.dp),
                modifier = Modifier.minimumInteractiveComponentSize()
              ) {
                Text("Enable SMS Permission", fontWeight = FontWeight.Bold)
              }
            }
          }
        }
      } else {
        LazyColumn(
          verticalArrangement = Arrangement.spacedBy(12.dp),
          modifier = Modifier.fillMaxSize()
        ) {
          items(
            items = filteredMessages,
            key = { it.id },
            contentType = { "message_card" }
          ) { msg ->
            val isChecked = msg.id in selectedIds
            val statusColor = remember(msg.status) {
              when (msg.status) {
                MessageStatus.PENDING -> StatusAmber
                MessageStatus.SENT -> PrimaryGreen
                MessageStatus.MISSED -> StatusRed
                MessageStatus.MASKED -> StatusPurple
              }
            }
            val statusBgColor = remember(statusColor) { statusColor.copy(alpha = 0.2f) }
            val metaText = remember(msg.sender, msg.timestamp) { "${msg.sender} • ${msg.timestamp}" }
            val amountText = remember(msg.amount) { "KES ${msg.amount.toInt()}" }
            val triggerText = remember(msg.triggerOfferName, msg.details) {
              "Trigger: ${msg.triggerOfferName} • ${msg.details}"
            }

            Card(
              shape = RoundedCornerShape(16.dp),
              colors = CardDefaults.cardColors(
                containerColor = if (isChecked) DarkSurfaceVariant else DarkSurface
              ),
              modifier = Modifier
                .fillMaxWidth()
                .combinedClickable(
                  onClick = {
                    selectedIds = if (isChecked) selectedIds - msg.id else selectedIds + msg.id
                  },
                  onLongClick = {
                    selectedIds = selectedIds + msg.id
                  }
                )
            ) {
              Row(
                modifier = Modifier
                  .fillMaxWidth()
                  .padding(start = 4.dp, end = 14.dp, top = 12.dp, bottom = 12.dp),
                verticalAlignment = Alignment.Top
              ) {
                Checkbox(
                  checked = isChecked,
                  onCheckedChange = { checked ->
                    selectedIds = if (checked) selectedIds + msg.id else selectedIds - msg.id
                  },
                  colors = CheckboxDefaults.colors(checkedColor = PrimaryGreen, uncheckedColor = TextSecondary)
                )

                Column(
                  modifier = Modifier.weight(1f),
                  verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                  Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                  ) {
                    Row(
                      verticalAlignment = Alignment.CenterVertically,
                      horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                      Surface(
                        shape = RoundedCornerShape(6.dp),
                        color = statusBgColor
                      ) {
                        Row(
                          modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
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
                            text = msg.status.name,
                            style = MaterialTheme.typography.labelSmall,
                            color = statusColor,
                            fontWeight = FontWeight.Bold
                          )
                        }
                      }
                      Text(
                        text = metaText,
                        style = MaterialTheme.typography.bodySmall,
                        color = TextSecondary
                      )
                    }

                    Text(
                      text = amountText,
                      style = MaterialTheme.typography.titleMedium,
                      fontWeight = FontWeight.Bold,
                      color = TextPrimary
                    )
                  }

                  Text(
                    text = msg.body,
                    style = MaterialTheme.typography.bodyMedium,
                    color = TextPrimary
                  )

                  Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                  ) {
                    Text(
                      text = triggerText,
                      style = MaterialTheme.typography.bodySmall,
                      color = TextSecondary,
                      modifier = Modifier.weight(1f)
                    )

                    if (msg.status == MessageStatus.MISSED) {
                      Button(
                        onClick = {
                          if (!AppRepository.hasActiveSubscription()) {
                            Toast.makeText(context, "Active subscription required to forward", Toast.LENGTH_SHORT).show()
                            return@Button
                          }
                          onRetry(msg.id)
                          Toast.makeText(context, "Retrying forwarding...", Toast.LENGTH_SHORT).show()
                        },
                        colors = ButtonDefaults.buttonColors(containerColor = StatusRed.copy(alpha = 0.2f), contentColor = StatusRed),
                        shape = RoundedCornerShape(8.dp),
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
                        modifier = Modifier.minimumInteractiveComponentSize()
                      ) {
                        Icon(Icons.Default.Refresh, contentDescription = null, modifier = Modifier.size(14.dp))
                        Spacer(modifier = Modifier.width(4.dp))
                        Text("Retry", style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.Bold)
                      }
                    } else if (msg.status == MessageStatus.MASKED) {
                      Button(
                        onClick = {
                          val autoResolved = SmsScannerEngine.lookupMaskedPhoneInContacts(
                            context,
                            msg.customerPhone,
                            msg.senderName
                          )
                          if (autoResolved != null) {
                            onResolve(msg.id, autoResolved)
                            val toastText = if (AppRepository.hasActiveSubscription()) {
                              "Resolved from contacts: $autoResolved"
                            } else {
                              "Resolved ($autoResolved) — subscribe to forward"
                            }
                            Toast.makeText(context, toastText, Toast.LENGTH_SHORT).show()
                          } else {
                            manualPhoneInput = ""
                            messageToResolve = msg
                          }
                        },
                        colors = ButtonDefaults.buttonColors(containerColor = StatusPurple.copy(alpha = 0.2f), contentColor = StatusPurple),
                        shape = RoundedCornerShape(8.dp),
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
                        modifier = Modifier.minimumInteractiveComponentSize()
                      ) {
                        Icon(Icons.Default.Check, contentDescription = null, modifier = Modifier.size(14.dp))
                        Spacer(modifier = Modifier.width(4.dp))
                        Text("Resolve", style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.Bold)
                      }
                    } else if (msg.status == MessageStatus.SENT) {
                      Icon(Icons.Default.CheckCircle, contentDescription = "Sent", tint = PrimaryGreen, modifier = Modifier.size(20.dp))
                    }
                  }
                }
              }
            }
          }
        }
      }
    }
  }

  if (messageToResolve != null) {
    val msg = messageToResolve!!
    AlertDialog(
      onDismissRequest = { messageToResolve = null },
      containerColor = DarkSurface,
      title = { Text("Resolve Phone Number", color = TextPrimary) },
      text = {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
          Text(
            text = "Not found in contacts for ${msg.senderName.ifBlank { "sender" }} (${msg.customerPhone}). Enter full phone number:",
            style = MaterialTheme.typography.bodySmall,
            color = TextSecondary
          )
          OutlinedTextField(
            value = manualPhoneInput,
            onValueChange = { manualPhoneInput = it },
            singleLine = true,
            placeholder = { Text("e.g. 0712345678", color = TextSecondary) },
            colors = OutlinedTextFieldDefaults.colors(
              focusedBorderColor = PrimaryGreen,
              unfocusedBorderColor = BorderColor,
              focusedTextColor = TextPrimary,
              unfocusedTextColor = TextPrimary
            )
          )
        }
      },
      confirmButton = {
        TextButton(
          onClick = {
            val clean = SmsScannerEngine.normalizeKenyanPhone(manualPhoneInput)
            if (clean.length < 9) {
              Toast.makeText(context, "Enter a valid phone number", Toast.LENGTH_SHORT).show()
              return@TextButton
            }
            messageToResolve = null
            onResolve(msg.id, clean)
            val toastText = if (AppRepository.hasActiveSubscription()) {
              "Forwarding to $clean..."
            } else {
              "Resolved ($clean) — subscribe to forward"
            }
            Toast.makeText(context, toastText, Toast.LENGTH_SHORT).show()
          }
        ) {
          Text("Forward", color = PrimaryGreen, fontWeight = FontWeight.Bold)
        }
      },
      dismissButton = {
        TextButton(onClick = { messageToResolve = null }) {
          Text("Cancel", color = TextSecondary)
        }
      }
    )
  }

  if (showDatePicker) {
    val datePickerState = rememberDatePickerState(initialSelectedDateMillis = customDateUtcMillis)
    DatePickerDialog(
      onDismissRequest = { showDatePicker = false },
      confirmButton = {
        TextButton(
          onClick = {
            customDateUtcMillis = datePickerState.selectedDateMillis
            if (customDateUtcMillis != null) {
              dateFilterMode = DateFilterMode.CUSTOM_DAY
            }
            showDatePicker = false
          }
        ) {
          Text("Apply", color = PrimaryGreen, fontWeight = FontWeight.Bold)
        }
      },
      dismissButton = {
        TextButton(onClick = { showDatePicker = false }) {
          Text("Cancel", color = TextSecondary)
        }
      }
    ) {
      DatePicker(state = datePickerState)
    }
  }
}

private fun computeLocalDayBounds(mode: DateFilterMode, customUtcMillis: Long?): Pair<Long, Long>? {
  if (mode == DateFilterMode.ALL) return null
  val cal = Calendar.getInstance()
  return when (mode) {
    DateFilterMode.TODAY -> {
      setStartOfDay(cal)
      val start = cal.timeInMillis
      setEndOfDay(cal)
      start to cal.timeInMillis
    }
    DateFilterMode.YESTERDAY -> {
      cal.add(Calendar.DAY_OF_YEAR, -1)
      setStartOfDay(cal)
      val start = cal.timeInMillis
      setEndOfDay(cal)
      start to cal.timeInMillis
    }
    DateFilterMode.LAST_7_DAYS -> {
      setEndOfDay(cal)
      val end = cal.timeInMillis
      cal.add(Calendar.DAY_OF_YEAR, -6)
      setStartOfDay(cal)
      cal.timeInMillis to end
    }
    DateFilterMode.CUSTOM_DAY -> {
      val utcMs = customUtcMillis ?: return null
      val utcCal = Calendar.getInstance(TimeZone.getTimeZone("UTC")).apply { timeInMillis = utcMs }
      cal.set(
        utcCal.get(Calendar.YEAR),
        utcCal.get(Calendar.MONTH),
        utcCal.get(Calendar.DAY_OF_MONTH)
      )
      setStartOfDay(cal)
      val start = cal.timeInMillis
      setEndOfDay(cal)
      start to cal.timeInMillis
    }
    DateFilterMode.ALL -> null
  }
}

private fun setStartOfDay(cal: Calendar) {
  cal.set(Calendar.HOUR_OF_DAY, 0)
  cal.set(Calendar.MINUTE, 0)
  cal.set(Calendar.SECOND, 0)
  cal.set(Calendar.MILLISECOND, 0)
}

private fun setEndOfDay(cal: Calendar) {
  cal.set(Calendar.HOUR_OF_DAY, 23)
  cal.set(Calendar.MINUTE, 59)
  cal.set(Calendar.SECOND, 59)
  cal.set(Calendar.MILLISECOND, 999)
}
