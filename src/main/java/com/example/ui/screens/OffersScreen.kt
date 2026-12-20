package com.example.ui.screens

import android.widget.Toast
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.data.AppRepository
import com.example.model.OfferCategory
import com.example.model.OfferItem
import com.example.ui.theme.*

private val OfferFabActions = listOf(
  Triple("Data", PrimaryGreen, OfferCategory.DATA),
  Triple("Minutes", StatusBlue, OfferCategory.MINUTES),
  Triple("Sms", StatusPurple, OfferCategory.SMS),
  Triple("Tunukiwa", StatusAmber, OfferCategory.TUNUKIWA)
)

private val OfferCategoryTabs = listOf(
  OfferCategory.ALL to "All",
  OfferCategory.DATA to "Data",
  OfferCategory.MINUTES to "Minutes",
  OfferCategory.SMS to "Sms",
  OfferCategory.TUNUKIWA to "Tunukiwa"
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun OffersScreen(
  offers: List<OfferItem>,
  onBack: () -> Unit,
  onNavigateToAddOffer: (OfferItem?, OfferCategory) -> Unit
) {
  val context = LocalContext.current
  var selectedCategory by remember { mutableStateOf(OfferCategory.ALL) }
  var showFabMenu by remember { mutableStateOf(false) }
  var searchQuery by remember { mutableStateOf("") }
  var isSearching by remember { mutableStateOf(false) }

  // Selected offer for Edit/Delete dialog
  var selectedOfferForAction by remember { mutableStateOf<OfferItem?>(null) }
  var showActionDialog by remember { mutableStateOf(false) }

  val debouncedSearchQuery by produceState(initialValue = searchQuery, key1 = searchQuery) {
    if (searchQuery.isEmpty()) {
      value = ""
    } else {
      kotlinx.coroutines.delay(120L)
      value = searchQuery
    }
  }

  val filteredOffers = remember(offers, selectedCategory, debouncedSearchQuery) {
    offers.filter { offer ->
      val matchesCategory = selectedCategory == OfferCategory.ALL || offer.category == selectedCategory
      val matchesSearch = debouncedSearchQuery.isBlank() || offer.name.contains(debouncedSearchQuery, ignoreCase = true)
      matchesCategory && matchesSearch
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
              placeholder = { Text("Search offers...", color = TextSecondary) },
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
            Text("Offers", color = TextPrimary)
          }
        },
        navigationIcon = {
          IconButton(onClick = onBack, modifier = Modifier.minimumInteractiveComponentSize()) {
            Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back", tint = TextPrimary)
          }
        },
        actions = {
          IconButton(onClick = { isSearching = !isSearching; if (!isSearching) searchQuery = "" }, modifier = Modifier.minimumInteractiveComponentSize()) {
            Icon(if (isSearching) Icons.Default.Close else Icons.Default.Search, contentDescription = "Search", tint = TextPrimary)
          }
        },
        colors = TopAppBarDefaults.topAppBarColors(containerColor = DarkBackground)
      )
    },
    floatingActionButton = {
      Box(contentAlignment = Alignment.BottomEnd) {
        AnimatedVisibility(
          visible = showFabMenu,
          enter = fadeIn(),
          exit = fadeOut()
        ) {
          Column(
            modifier = Modifier.padding(bottom = 80.dp),
            horizontalAlignment = Alignment.End,
            verticalArrangement = Arrangement.spacedBy(12.dp)
          ) {
            OfferFabActions.forEach { (label, color, category) ->
              Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.clickable {
                  showFabMenu = false
                  onNavigateToAddOffer(null, category)
                }
              ) {
                Surface(
                  shape = RoundedCornerShape(8.dp),
                  color = DarkSurfaceVariant,
                  shadowElevation = 4.dp
                ) {
                  Text(
                    text = label,
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                    style = MaterialTheme.typography.bodySmall,
                    color = TextPrimary
                  )
                }
                FloatingActionButton(
                  onClick = {
                    showFabMenu = false
                    onNavigateToAddOffer(null, category)
                  },
                  containerColor = color,
                  contentColor = DarkBackground,
                  modifier = Modifier.size(48.dp)
                ) {
                  Icon(
                    when (label) {
                      "Data" -> Icons.Default.SwapVert
                      "Minutes" -> Icons.Default.Call
                      "Sms" -> Icons.Default.Message
                      else -> Icons.Default.Star
                    },
                    contentDescription = label,
                    modifier = Modifier.size(20.dp)
                  )
                }
              }
            }
          }
        }

        FloatingActionButton(
          onClick = { showFabMenu = !showFabMenu },
          containerColor = PrimaryGreen,
          contentColor = DarkBackground,
          modifier = Modifier.size(56.dp)
        ) {
          Icon(if (showFabMenu) Icons.Default.Close else Icons.Default.Add, contentDescription = "Add Offer", modifier = Modifier.size(28.dp))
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
      verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
      Row(
        modifier = Modifier
          .fillMaxWidth()
          .padding(vertical = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp)
      ) {
        OfferCategoryTabs.forEach { (cat, label) ->
          val isSelected = selectedCategory == cat
          Surface(
            shape = RoundedCornerShape(10.dp),
            color = if (isSelected) PrimaryGreen else DarkSurface,
            modifier = Modifier
              .weight(1f)
              .minimumInteractiveComponentSize()
              .clip(RoundedCornerShape(10.dp))
              .clickable { selectedCategory = cat }
          ) {
            Box(
              modifier = Modifier
                .fillMaxWidth()
                .padding(vertical = 10.dp, horizontal = 2.dp),
              contentAlignment = Alignment.Center
            ) {
              Text(
                text = label,
                fontSize = 11.sp,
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

      LazyColumn(
        verticalArrangement = Arrangement.spacedBy(12.dp),
        modifier = Modifier.fillMaxSize()
      ) {
        items(
          items = filteredOffers,
          key = { it.id },
          contentType = { "offer_row" }
        ) { offer ->
          val (catIcon, catColor, catLabel) = remember(offer.category) {
            when (offer.category) {
              OfferCategory.DATA -> Triple(Icons.Default.SwapVert, PrimaryGreen, "Data")
              OfferCategory.MINUTES -> Triple(Icons.Default.Call, StatusBlue, "Minutes")
              OfferCategory.SMS -> Triple(Icons.Default.Message, StatusPurple, "SMS")
              OfferCategory.TUNUKIWA -> Triple(Icons.Default.Star, StatusAmber, "Tunukiwa")
              OfferCategory.ALL -> Triple(Icons.Default.LocalOffer, PrimaryGreen, "Offer")
            }
          }
          val catBgColor = remember(catColor) { catColor.copy(alpha = 0.18f) }
          val priceText = remember(offer.triggerAmount) { "KES ${offer.triggerAmount.toInt()}" }
          Card(
            shape = RoundedCornerShape(16.dp),
            colors = CardDefaults.cardColors(containerColor = DarkSurface),
            modifier = Modifier
              .fillMaxWidth()
              .height(76.dp)
              .clickable {
                selectedOfferForAction = offer
                showActionDialog = true
              }
          ) {
            Row(
              modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 16.dp),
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
                    .background(catBgColor),
                  contentAlignment = Alignment.Center
                ) {
                  Icon(
                    imageVector = catIcon,
                    contentDescription = catLabel,
                    tint = catColor,
                    modifier = Modifier.size(20.dp)
                  )
                }

                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                  Text(
                    text = offer.name,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    color = TextPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                  )
                  Text(
                    text = catLabel,
                    style = MaterialTheme.typography.labelSmall,
                    color = catColor
                  )
                }
              }

              Spacer(modifier = Modifier.width(8.dp))

              Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
              ) {
                Text(
                  text = priceText,
                  style = MaterialTheme.typography.titleMedium,
                  fontWeight = FontWeight.Bold,
                  color = PrimaryGreen
                )
                Icon(Icons.Default.MoreVert, contentDescription = "Options", tint = TextSecondary, modifier = Modifier.size(20.dp))
              }
            }
          }
        }
      }
    }
  }

  // Edit / Delete Action Dialog
  if (showActionDialog && selectedOfferForAction != null) {
    val offer = selectedOfferForAction!!
    AlertDialog(
      onDismissRequest = { showActionDialog = false },
      containerColor = DarkSurface,
      title = { Text(text = offer.name, color = TextPrimary) },
      text = { Text(text = "Choose an action for this offer:", color = TextSecondary) },
      confirmButton = {
        TextButton(
          onClick = {
            showActionDialog = false
            AppRepository.deleteOffer(offer.id)
            Toast.makeText(context, "Offer deleted", Toast.LENGTH_SHORT).show()
          }
        ) {
          Icon(Icons.Default.Delete, contentDescription = null, tint = StatusRed, modifier = Modifier.size(18.dp))
          Spacer(modifier = Modifier.width(4.dp))
          Text("Delete", color = StatusRed, fontWeight = FontWeight.Bold)
        }
      },
      dismissButton = {
        TextButton(
          onClick = {
            showActionDialog = false
            onNavigateToAddOffer(offer, offer.category)
          }
        ) {
          Icon(Icons.Default.Edit, contentDescription = null, tint = PrimaryGreen, modifier = Modifier.size(18.dp))
          Spacer(modifier = Modifier.width(4.dp))
          Text("Edit", color = PrimaryGreen, fontWeight = FontWeight.Bold)
        }
      }
    )
  }
}
