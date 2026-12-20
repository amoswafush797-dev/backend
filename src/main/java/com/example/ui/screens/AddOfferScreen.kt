package com.example.ui.screens

import android.widget.Toast
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Check
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.model.OfferCategory
import com.example.model.OfferItem
import com.example.ui.theme.*
import java.util.UUID

private val ForwarderOfferCategoryChoices = listOf(
  OfferCategory.DATA to "Data",
  OfferCategory.MINUTES to "Minutes",
  OfferCategory.SMS to "SMS",
  OfferCategory.TUNUKIWA to "Tunukiwa"
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AddOfferScreen(
  offerToEdit: OfferItem? = null,
  initialCategory: OfferCategory = OfferCategory.DATA,
  onBack: () -> Unit,
  onSaveOffer: (OfferItem) -> Unit
) {
  val context = LocalContext.current
  val isEditing = offerToEdit != null

  var selectedCategory by remember(offerToEdit?.id, initialCategory) {
    mutableStateOf(offerToEdit?.category ?: initialCategory)
  }
  val offerNameState = remember(offerToEdit?.id) {
    mutableStateOf(offerToEdit?.name ?: "")
  }
  val triggerAmountState = remember(offerToEdit?.id) {
    mutableStateOf(
      if (offerToEdit != null) {
        if (offerToEdit.triggerAmount % 1.0 == 0.0) {
          offerToEdit.triggerAmount.toInt().toString()
        } else {
          offerToEdit.triggerAmount.toString()
        }
      } else {
        ""
      }
    )
  }
  val ussdCodeState = remember(offerToEdit?.id) {
    mutableStateOf(offerToEdit?.ussdCode ?: "")
  }
  var isAdvanced by remember(offerToEdit?.id) {
    mutableStateOf(offerToEdit?.isAdvanced ?: false)
  }
  var limitActiveHours by remember(offerToEdit?.id) {
    mutableStateOf(offerToEdit?.limitActiveHours ?: false)
  }
  val startTimeState = remember(offerToEdit?.id) {
    mutableStateOf(offerToEdit?.startTime ?: "07:00 AM")
  }
  val endTimeState = remember(offerToEdit?.id) {
    mutableStateOf(offerToEdit?.endTime ?: "07:00 PM")
  }

  fun saveCurrentOffer() {
    val name = offerNameState.value.trim()
    val code = ussdCodeState.value.trim()
    val amount = triggerAmountState.value.trim().toDoubleOrNull()
    if (name.isBlank() || code.isBlank() || amount == null || amount <= 0.0) {
      Toast.makeText(context, "Please enter offer name, valid amount, and USSD code", Toast.LENGTH_SHORT).show()
      return
    }
    val saved = OfferItem(
      id = offerToEdit?.id ?: UUID.randomUUID().toString(),
      name = name,
      category = selectedCategory,
      triggerAmount = amount,
      ussdCode = code,
      isAdvanced = isAdvanced,
      limitActiveHours = limitActiveHours,
      startTime = startTimeState.value.trim(),
      endTime = endTimeState.value.trim()
    )
    onSaveOffer(saved)
    Toast.makeText(
      context,
      if (isEditing) "Offer updated successfully!" else "Offer saved successfully!",
      Toast.LENGTH_SHORT
    ).show()
    onBack()
  }

  Scaffold(
    topBar = {
      TopAppBar(
        title = { Text(if (isEditing) "Edit Offer" else "Add New Offer", color = TextPrimary) },
        navigationIcon = {
          IconButton(onClick = onBack, modifier = Modifier.minimumInteractiveComponentSize()) {
            Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back", tint = TextPrimary)
          }
        },
        actions = {
          IconButton(onClick = { saveCurrentOffer() }, modifier = Modifier.minimumInteractiveComponentSize()) {
            Icon(Icons.Default.Check, contentDescription = "Save", tint = PrimaryGreen)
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
        .imePadding(),
      contentPadding = PaddingValues(16.dp),
      verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
      // Offer Category Selector
      item(key = "offer_category_card", contentType = "card") {
        Card(
          shape = RoundedCornerShape(16.dp),
          colors = CardDefaults.cardColors(containerColor = DarkSurface),
          modifier = Modifier.fillMaxWidth()
        ) {
          Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(text = "OFFER CATEGORY", style = MaterialTheme.typography.labelMedium, color = TextSecondary)
            Row(
              modifier = Modifier.fillMaxWidth(),
              horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
              ForwarderOfferCategoryChoices.forEach { (cat, label) ->
                val isSelected = selectedCategory == cat
                Surface(
                  shape = RoundedCornerShape(10.dp),
                  color = if (isSelected) PrimaryGreen else DarkSurfaceVariant,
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
          }
        }
      }

      item(key = "offer_name_card", contentType = "input_card") {
        ForwarderOfferTextFieldCard(
          label = "Offer Name",
          placeholder = "e.g. Safaricom 1GB Data",
          state = offerNameState,
          keyboardOptions = remember {
            KeyboardOptions(
              keyboardType = KeyboardType.Text,
              autoCorrectEnabled = false,
              imeAction = ImeAction.Next
            )
          }
        )
      }

      item(key = "offer_amount_card", contentType = "input_card") {
        ForwarderOfferTextFieldCard(
          label = "Trigger Amount (KES)",
          placeholder = "e.g. 50",
          state = triggerAmountState,
          keyboardOptions = remember {
            KeyboardOptions(
              keyboardType = KeyboardType.Decimal,
              autoCorrectEnabled = false,
              imeAction = ImeAction.Next
            )
          }
        )
      }

      // USSD Code Command & Advanced Execution
      item(key = "offer_ussd_card", contentType = "card") {
        Card(
          shape = RoundedCornerShape(16.dp),
          colors = CardDefaults.cardColors(containerColor = DarkSurface),
          modifier = Modifier.fillMaxWidth()
        ) {
          Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(text = "USSD Code Command", style = MaterialTheme.typography.labelMedium, color = TextSecondary)
            ForwarderIsolatedOfferField(
              state = ussdCodeState,
              placeholder = "e.g. *180*1*2*p#",
              keyboardOptions = remember {
                KeyboardOptions(
                  keyboardType = KeyboardType.Ascii,
                  autoCorrectEnabled = false,
                  imeAction = ImeAction.Done
                )
              }
            )

            Spacer(modifier = Modifier.height(4.dp))
            Row(
              modifier = Modifier
                .fillMaxWidth()
                .minimumInteractiveComponentSize()
                .clip(RoundedCornerShape(10.dp))
                .clickable { isAdvanced = !isAdvanced },
              verticalAlignment = Alignment.CenterVertically,
              horizontalArrangement = Arrangement.SpaceBetween
            ) {
              Text(text = "Advanced Execution", style = MaterialTheme.typography.bodyMedium, color = TextPrimary, fontWeight = FontWeight.Bold)
              Checkbox(
                checked = isAdvanced,
                onCheckedChange = { isAdvanced = it },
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

      // Limit Active Hours
      item(key = "offer_hours_card", contentType = "card") {
        Card(
          shape = RoundedCornerShape(16.dp),
          colors = CardDefaults.cardColors(containerColor = DarkSurface),
          modifier = Modifier.fillMaxWidth()
        ) {
          Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(
              modifier = Modifier
                .fillMaxWidth()
                .minimumInteractiveComponentSize()
                .clip(RoundedCornerShape(10.dp))
                .clickable { limitActiveHours = !limitActiveHours },
              verticalAlignment = Alignment.CenterVertically,
              horizontalArrangement = Arrangement.SpaceBetween
            ) {
              Text(text = "Limit Active Hours", style = MaterialTheme.typography.bodyMedium, color = TextPrimary, fontWeight = FontWeight.Bold)
              Checkbox(
                checked = limitActiveHours,
                onCheckedChange = { limitActiveHours = it },
                colors = CheckboxDefaults.colors(
                  checkedColor = PrimaryGreen,
                  checkmarkColor = DarkBackground,
                  uncheckedColor = TextSecondary
                )
              )
            }

            if (limitActiveHours) {
              Spacer(modifier = Modifier.height(4.dp))
              Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp)
              ) {
                Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                  Text(text = "Start Time", style = MaterialTheme.typography.labelMedium, color = TextSecondary)
                  ForwarderIsolatedOfferField(
                    state = startTimeState,
                    placeholder = "07:00 AM",
                    keyboardOptions = remember {
                      KeyboardOptions(
                        keyboardType = KeyboardType.Ascii,
                        autoCorrectEnabled = false,
                        imeAction = ImeAction.Next
                      )
                    }
                  )
                }
                Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                  Text(text = "End Time", style = MaterialTheme.typography.labelMedium, color = TextSecondary)
                  ForwarderIsolatedOfferField(
                    state = endTimeState,
                    placeholder = "07:00 PM",
                    keyboardOptions = remember {
                      KeyboardOptions(
                        keyboardType = KeyboardType.Ascii,
                        autoCorrectEnabled = false,
                        imeAction = ImeAction.Done
                      )
                    }
                  )
                }
              }
            }
          }
        }
      }

      item(key = "offer_save_button", contentType = "button") {
        Button(
          onClick = { saveCurrentOffer() },
          modifier = Modifier
            .fillMaxWidth()
            .padding(top = 8.dp)
            .height(56.dp),
          shape = RoundedCornerShape(16.dp),
          colors = ButtonDefaults.buttonColors(containerColor = PrimaryGreen)
        ) {
          Icon(Icons.Default.Check, contentDescription = null, tint = DarkBackground)
          Spacer(modifier = Modifier.width(8.dp))
          Text(
            text = if (isEditing) "UPDATE OFFER" else "SAVE OFFER",
            color = DarkBackground,
            fontWeight = FontWeight.Bold,
            fontSize = 16.sp
          )
        }
      }
    }
  }
}

@Composable
private fun ForwarderOfferTextFieldCard(
  label: String,
  placeholder: String,
  state: MutableState<String>,
  keyboardOptions: KeyboardOptions
) {
  Card(
    shape = RoundedCornerShape(16.dp),
    colors = CardDefaults.cardColors(containerColor = DarkSurface),
    modifier = Modifier.fillMaxWidth()
  ) {
    Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
      Text(text = label, style = MaterialTheme.typography.labelMedium, color = TextSecondary)
      ForwarderIsolatedOfferField(
        state = state,
        placeholder = placeholder,
        keyboardOptions = keyboardOptions
      )
    }
  }
}

@Composable
private fun ForwarderIsolatedOfferField(
  state: MutableState<String>,
  placeholder: String,
  keyboardOptions: KeyboardOptions
) {
  val colors = OutlinedTextFieldDefaults.colors(
    focusedBorderColor = PrimaryGreen,
    unfocusedBorderColor = BorderColor,
    focusedTextColor = TextPrimary,
    unfocusedTextColor = TextPrimary,
    cursorColor = PrimaryGreen
  )
  OutlinedTextField(
    value = state.value,
    onValueChange = { state.value = it },
    singleLine = true,
    maxLines = 1,
    keyboardOptions = keyboardOptions,
    modifier = Modifier.fillMaxWidth(),
    shape = RoundedCornerShape(12.dp),
    placeholder = { Text(placeholder, color = TextSecondary) },
    colors = colors
  )
}
