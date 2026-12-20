package com.example.model

import androidx.compose.runtime.Immutable
import com.squareup.moshi.JsonClass

enum class OfferCategory {
  ALL,
  DATA,
  MINUTES,
  SMS,
  TUNUKIWA
}

@Immutable
@JsonClass(generateAdapter = true)
data class OfferItem(
  val id: String,
  val name: String,
  val category: OfferCategory,
  val triggerAmount: Double,
  val ussdCode: String,
  val isAdvanced: Boolean = false,
  val limitActiveHours: Boolean = false,
  val startTime: String = "07:00 AM",
  val endTime: String = "07:00 PM"
)

enum class MessageStatus {
  PENDING,
  SENT,
  MISSED,
  MASKED
}

@Immutable
@JsonClass(generateAdapter = true)
data class MessageItem(
  val id: String,
  val sender: String = "MPESA",
  val timestamp: String,
  val body: String,
  val amount: Double,
  val status: MessageStatus,
  val triggerOfferName: String,
  val details: String,
  val senderName: String = "",
  val customerPhone: String = "",
  val txCode: String = "",
  val timestampMs: Long = System.currentTimeMillis()
)

@Immutable
data class ConnectedDevice(
  val id: String,
  val name: String,
  val isConnected: Boolean,
  val forwardedSummary: String,
  val totalForwarded: Int,
  val address: String = ""
)

@Immutable
@JsonClass(generateAdapter = true)
data class DeviceRoutingConfig(
  val forwardAll: Boolean = false,
  val selectedCategories: List<OfferCategory> = emptyList(),
  val selectedOfferIds: List<String> = emptyList()
)

@Immutable
@JsonClass(generateAdapter = true)
data class AppSettings(
  val selectedSim: String = "",
  val selectedSims: List<String> = emptyList(),
  val processMpesa: Boolean = true,
  val processTill: Boolean = true,
  val processPaybill: Boolean = true,
  val autoSaveContacts: Boolean = true,
  val autoMatchMaskedViaCallsAndSms: Boolean = true,
  val unmatchedAction: String = "Forward to Device",
  val activeDevicesForUnmatched: List<String> = listOf("Samsung Galaxy A54", "Redmi Note 12"),
  val userName: String = "User",
  val userRole: String = "Admin / Host",
  val avatarUrl: String = "",
  val appFont: String = "System",
  val disconnectAlarmEnabled: Boolean = false,
  val hotspotSsid: String = "",
  val hotspotPassword: String = ""
)

sealed class Screen {
  object Home : Screen()
  object Offers : Screen()
  data class AddOffer(
    val offerToEdit: OfferItem? = null,
    val initialCategory: OfferCategory = OfferCategory.DATA
  ) : Screen()
  data class DeviceOffers(
    val deviceId: String,
    val deviceName: String
  ) : Screen()
  data class Messages(val initialTab: String = "All") : Screen()
  object ScanQr : Screen()
  object Settings : Screen()
  object Subscription : Screen()
  object Updates : Screen()
}
