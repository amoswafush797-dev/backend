package com.example.ui.screens

import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.model.DeviceRoutingConfig
import com.example.model.OfferCategory
import com.example.model.OfferItem
import com.example.ui.theme.*

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DeviceOffersScreen(
  deviceId: String,
  deviceName: String,
  isConnected: Boolean,
  offers: List<OfferItem>,
  currentConfig: DeviceRoutingConfig,
  onSave: (DeviceRoutingConfig) -> Unit,
  onDeleteDevice: () -> Unit,
  onBack: () -> Unit
) {
  val context = LocalContext.current
  var showDeleteDialog by remember { mutableStateOf(false) }

  var forwardAll by remember(deviceId, currentConfig) {
    mutableStateOf(currentConfig.forwardAll)
  }

  var checkedIds by remember(deviceId, currentConfig, offers) {
    mutableStateOf(
      if (currentConfig.forwardAll) {
        offers.map { it.id }.toSet()
      } else {
        offers.filter { offer ->
          offer.id in currentConfig.selectedOfferIds ||
            offer.category in currentConfig.selectedCategories
        }.map { it.id }.toSet()
      }
    )
  }

  val allChecked = forwardAll || (offers.isNotEmpty() && checkedIds.size == offers.size)

  fun persistSelection(newIds: Set<String>, markAllIfFull: Boolean = false) {
    val shouldForwardAll = markAllIfFull && (offers.isEmpty() || newIds.size == offers.size)
    forwardAll = shouldForwardAll
    checkedIds = newIds
    val config = DeviceRoutingConfig(
      forwardAll = shouldForwardAll,
      selectedCategories = emptyList(),
      selectedOfferIds = newIds.toList()
    )
    onSave(config)
  }

  Scaffold(
    topBar = {
      TopAppBar(
        title = {
          Column {
            Text(
              text = deviceName,
              color = TextPrimary,
              fontWeight = FontWeight.Bold,
              maxLines = 1,
              overflow = TextOverflow.Ellipsis
            )
            Row(
              verticalAlignment = Alignment.CenterVertically,
              horizontalArrangement = Arrangement.spacedBy(5.dp)
            ) {
              Box(
                modifier = Modifier
                  .size(7.dp)
                  .clip(CircleShape)
                  .background(if (isConnected) PrimaryGreen else TextSecondary)
              )
              Text(
                text = if (isConnected) "Connected" else "Offline",
                style = MaterialTheme.typography.labelSmall,
                color = if (isConnected) PrimaryGreen else TextSecondary,
                fontWeight = FontWeight.SemiBold
              )
            }
          }
        },
        navigationIcon = {
          IconButton(
            onClick = onBack,
            modifier = Modifier.minimumInteractiveComponentSize()
          ) {
            Icon(
              Icons.AutoMirrored.Filled.ArrowBack,
              contentDescription = "Back",
              tint = TextPrimary
            )
          }
        },
        actions = {
          if (offers.isNotEmpty()) {
            TextButton(
              onClick = {
                if (allChecked) {
                  persistSelection(emptySet(), markAllIfFull = false)
                } else {
                  persistSelection(offers.map { it.id }.toSet(), markAllIfFull = true)
                }
              },
              modifier = Modifier
                .minimumInteractiveComponentSize()
                .testTag("device_offers_toggle_all")
            ) {
              Text(
                text = if (allChecked) "Uncheck All" else "Select All",
                color = PrimaryGreen,
                fontWeight = FontWeight.Bold
              )
            }
          }
          IconButton(
            onClick = { showDeleteDialog = true },
            modifier = Modifier
              .minimumInteractiveComponentSize()
              .testTag("device_offers_delete_button")
          ) {
            Icon(
              Icons.Default.DeleteOutline,
              contentDescription = "Delete $deviceName",
              tint = StatusRed
            )
          }
        },
        colors = TopAppBarDefaults.topAppBarColors(containerColor = DarkBackground)
      )
    },
    bottomBar = {
      Surface(
        color = DarkBackground,
        tonalElevation = 4.dp,
        modifier = Modifier
          .fillMaxWidth()
          .navigationBarsPadding()
      ) {
        Button(
          onClick = {
            Toast.makeText(
              context,
              if (checkedIds.isEmpty()) "No offers selected for $deviceName"
              else "Saved ${checkedIds.size} offer(s) for $deviceName",
              Toast.LENGTH_SHORT
            ).show()
            onBack()
          },
          modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 12.dp)
            .height(52.dp)
            .testTag("device_offers_done_button"),
          shape = RoundedCornerShape(14.dp),
          colors = ButtonDefaults.buttonColors(containerColor = PrimaryGreen)
        ) {
          Icon(
            Icons.Default.Check,
            contentDescription = null,
            tint = DarkBackground,
            modifier = Modifier.size(18.dp)
          )
          Spacer(modifier = Modifier.width(8.dp))
          Text(
            text = if (forwardAll) "DONE (ALL ${offers.size} OFFERS)" else "DONE (${checkedIds.size} SELECTED)",
            color = DarkBackground,
            fontWeight = FontWeight.Bold
          )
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
      verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
      Card(
        shape = RoundedCornerShape(14.dp),
        colors = CardDefaults.cardColors(
          containerColor = if (forwardAll) PrimaryGreen.copy(alpha = 0.14f) else DarkSurface
        ),
        modifier = Modifier
          .fillMaxWidth()
          .clip(RoundedCornerShape(14.dp))
          .clickable {
            if (forwardAll) {
              persistSelection(offers.map { it.id }.toSet(), markAllIfFull = false)
            } else {
              persistSelection(offers.map { it.id }.toSet(), markAllIfFull = true)
            }
          }
      ) {
        Row(
          modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 14.dp, vertical = 12.dp),
          verticalAlignment = Alignment.CenterVertically,
          horizontalArrangement = Arrangement.SpaceBetween
        ) {
          Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(
              text = "Forward All Packages",
              style = MaterialTheme.typography.titleSmall,
              fontWeight = FontWeight.Bold,
              color = TextPrimary
            )
            Text(
              text = "Auto-syncs all offers (including new ones) to $deviceName",
              style = MaterialTheme.typography.bodySmall,
              color = TextSecondary
            )
          }
          Checkbox(
            checked = forwardAll,
            onCheckedChange = { enableAll ->
              if (enableAll) {
                persistSelection(offers.map { it.id }.toSet(), markAllIfFull = true)
              } else {
                persistSelection(offers.map { it.id }.toSet(), markAllIfFull = false)
              }
            },
            colors = CheckboxDefaults.colors(
              checkedColor = PrimaryGreen,
              uncheckedColor = TextSecondary,
              checkmarkColor = DarkBackground
            ),
            modifier = Modifier.testTag("forwarder_forward_all_checkbox")
          )
        }
      }

      Row(
        modifier = Modifier
          .fillMaxWidth()
          .padding(top = 4.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
      ) {
        Text(
          text = "Check offers to forward to this device",
          style = MaterialTheme.typography.bodyMedium,
          color = TextSecondary
        )
        Text(
          text = "${checkedIds.size}/${offers.size}",
          style = MaterialTheme.typography.labelMedium,
          fontWeight = FontWeight.Bold,
          color = if (checkedIds.isNotEmpty()) PrimaryGreen else TextSecondary
        )
      }

      if (offers.isEmpty()) {
        Box(
          modifier = Modifier.fillMaxSize(),
          contentAlignment = Alignment.Center
        ) {
          Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(8.dp)
          ) {
            Icon(
              Icons.Default.LocalOffer,
              contentDescription = null,
              tint = TextSecondary,
              modifier = Modifier.size(40.dp)
            )
            Text(
              text = "No offers available",
              style = MaterialTheme.typography.titleSmall,
              color = TextPrimary
            )
            Text(
              text = "Add offers in the Offers tab first.",
              style = MaterialTheme.typography.bodySmall,
              color = TextSecondary
            )
          }
        }
      } else {
        LazyColumn(
          verticalArrangement = Arrangement.spacedBy(10.dp),
          contentPadding = PaddingValues(bottom = 16.dp),
          modifier = Modifier.fillMaxSize()
        ) {
          items(
            items = offers,
            key = { it.id },
            contentType = { "device_offer_row" }
          ) { offer ->
            val isChecked = offer.id in checkedIds
            val (catIcon, catColor, catLabel) = remember(offer.category) {
              when (offer.category) {
                OfferCategory.DATA -> Triple(Icons.Default.SwapVert, PrimaryGreen, "Data")
                OfferCategory.MINUTES -> Triple(Icons.Default.Call, StatusBlue, "Minutes")
                OfferCategory.SMS -> Triple(Icons.Default.Message, StatusPurple, "SMS")
                OfferCategory.TUNUKIWA -> Triple(Icons.Default.Star, StatusAmber, "Tunukiwa")
                OfferCategory.ALL -> Triple(Icons.Default.LocalOffer, PrimaryGreen, "Offer")
              }
            }
            val checkedBg = remember(isChecked, catColor) {
              if (isChecked) catColor.copy(alpha = 0.12f) else DarkSurface
            }
            val checkedBorder = remember(isChecked, catColor) {
              if (isChecked) catColor.copy(alpha = 0.6f) else null
            }
            val iconBg = remember(catColor) { catColor.copy(alpha = 0.16f) }
            val priceText = remember(offer.triggerAmount) { "KES ${offer.triggerAmount.toInt()}" }

            Card(
              shape = RoundedCornerShape(14.dp),
              colors = CardDefaults.cardColors(containerColor = checkedBg),
              modifier = Modifier
                .fillMaxWidth()
                .minimumInteractiveComponentSize()
                .clip(RoundedCornerShape(14.dp))
                .then(
                  if (checkedBorder != null) {
                    Modifier.border(1.dp, checkedBorder, RoundedCornerShape(14.dp))
                  } else {
                    Modifier
                  }
                )
                .clickable {
                  val next = if (isChecked) checkedIds - offer.id else checkedIds + offer.id
                  persistSelection(next, markAllIfFull = false)
                }
                .testTag("device_offer_item_${offer.id}")
            ) {
              Row(
                modifier = Modifier
                  .fillMaxWidth()
                  .padding(horizontal = 12.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
              ) {
                Row(
                  verticalAlignment = Alignment.CenterVertically,
                  horizontalArrangement = Arrangement.spacedBy(10.dp),
                  modifier = Modifier.weight(1f)
                ) {
                  Checkbox(
                    checked = isChecked,
                    onCheckedChange = null,
                    colors = CheckboxDefaults.colors(
                      checkedColor = PrimaryGreen,
                      checkmarkColor = DarkBackground,
                      uncheckedColor = TextSecondary
                    )
                  )
                  Box(
                    modifier = Modifier
                      .size(36.dp)
                      .clip(CircleShape)
                      .background(iconBg),
                    contentAlignment = Alignment.Center
                  ) {
                    Icon(
                      imageVector = catIcon,
                      contentDescription = catLabel,
                      tint = catColor,
                      modifier = Modifier.size(18.dp)
                    )
                  }
                  Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(
                      text = offer.name,
                      style = MaterialTheme.typography.titleSmall,
                      fontWeight = FontWeight.Bold,
                      color = TextPrimary,
                      maxLines = 1,
                      overflow = TextOverflow.Ellipsis
                    )
                    Text(
                      text = catLabel,
                      style = MaterialTheme.typography.bodySmall,
                      color = catColor
                    )
                  }
                }

                Surface(
                  shape = RoundedCornerShape(8.dp),
                  color = DarkSurfaceVariant
                ) {
                  Text(
                    text = priceText,
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                    style = MaterialTheme.typography.labelMedium,
                    color = PrimaryGreen,
                    fontWeight = FontWeight.Bold
                  )
                }
              }
            }
          }
        }
      }
    }
  }

  if (showDeleteDialog) {
    AlertDialog(
      onDismissRequest = { showDeleteDialog = false },
      containerColor = DarkSurface,
      title = { Text("Delete Device", color = TextPrimary, fontWeight = FontWeight.Bold) },
      text = {
        Text(
          text = "Remove $deviceName from devices? Its forwarded offer selections will also be cleared.",
          color = TextSecondary
        )
      },
      confirmButton = {
        TextButton(
          onClick = {
            showDeleteDialog = false
            onDeleteDevice()
            Toast.makeText(context, "Removed $deviceName", Toast.LENGTH_SHORT).show()
            onBack()
          }
        ) {
          Text("Delete", color = StatusRed, fontWeight = FontWeight.Bold)
        }
      },
      dismissButton = {
        TextButton(onClick = { showDeleteDialog = false }) {
          Text("Cancel", color = TextSecondary)
        }
      }
    )
  }
}
