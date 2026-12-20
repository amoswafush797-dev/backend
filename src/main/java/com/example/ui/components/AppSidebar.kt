package com.example.ui.components

import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ExitToApp
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.model.Screen
import com.example.ui.theme.*

data class NavItem(val title: String, val icon: ImageVector, val screen: Screen)

private val ForwarderSidebarNavItems = listOf(
  NavItem("Home", Icons.Default.Home, Screen.Home),
  NavItem("Offers", Icons.Default.LocalOffer, Screen.Offers),
  NavItem("Subscription", Icons.Default.CardMembership, Screen.Subscription),
  NavItem("Settings", Icons.Default.Settings, Screen.Settings),
  NavItem("Updates", Icons.Default.SystemUpdate, Screen.Updates),
)

@Composable
fun AppSidebar(
  currentScreen: Screen,
  onNavigate: (Screen) -> Unit,
  onCloseDrawer: () -> Unit,
  onLogout: () -> Unit
) {
  ModalDrawerSheet(
    drawerContainerColor = DarkSurface,
    drawerContentColor = TextPrimary
  ) {
    Column(
      modifier = Modifier
        .fillMaxHeight()
        .width(300.dp)
        .padding(24.dp)
    ) {
      // Header with user's app logo and B5G-Connect branding
      Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier.padding(bottom = 24.dp)
      ) {
        Image(
          painter = painterResource(id = R.drawable.logo),
          contentDescription = "B5G-Connect Logo",
          contentScale = ContentScale.Crop,
          modifier = Modifier
            .size(52.dp)
            .clip(CircleShape)
        )
        Spacer(modifier = Modifier.width(16.dp))
        Column {
          Text(
            text = "B5G-Connect",
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.Bold,
            color = TextPrimary
          )
          Text(text = "Hotspot Host v1.0", style = MaterialTheme.typography.bodySmall, color = TextSecondary)
        }
      }

      HorizontalDivider(color = BorderColor, modifier = Modifier.padding(bottom = 16.dp))

      // Nav Items
      ForwarderSidebarNavItems.forEach { item ->
        val isSelected = when (item.screen) {
          is Screen.Home -> currentScreen is Screen.Home || currentScreen is Screen.DeviceOffers
          is Screen.Offers -> currentScreen is Screen.Offers || currentScreen is Screen.AddOffer
          is Screen.Subscription -> currentScreen is Screen.Subscription
          is Screen.Settings -> currentScreen is Screen.Settings
          is Screen.Updates -> currentScreen is Screen.Updates
          else -> false
        }

        NavigationDrawerItem(
          label = { Text(item.title) },
          selected = isSelected,
          onClick = {
            onNavigate(item.screen)
            onCloseDrawer()
          },
          icon = { Icon(item.icon, contentDescription = null) },
          colors = NavigationDrawerItemDefaults.colors(
            selectedContainerColor = PrimaryGreen.copy(alpha = 0.2f),
            selectedTextColor = PrimaryGreen,
            selectedIconColor = PrimaryGreen,
            unselectedTextColor = TextSecondary,
            unselectedIconColor = TextSecondary
          ),
          modifier = Modifier.padding(vertical = 4.dp)
        )
      }

      Spacer(modifier = Modifier.weight(1f))

      HorizontalDivider(color = BorderColor, modifier = Modifier.padding(vertical = 16.dp))

      // Logout
      NavigationDrawerItem(
        label = { Text("Logout", color = StatusRed) },
        selected = false,
        onClick = {
          onLogout()
          onCloseDrawer()
        },
        icon = { Icon(Icons.AutoMirrored.Filled.ExitToApp, contentDescription = null, tint = StatusRed) },
        colors = NavigationDrawerItemDefaults.colors(
          unselectedTextColor = StatusRed,
          unselectedIconColor = StatusRed
        )
      )
    }
  }
}
