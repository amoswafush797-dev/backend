package com.example.ui.screens

import android.widget.Toast
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.R
import com.example.data.AppRepository
import com.example.data.AuthState
import com.example.ui.theme.*
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ForgotPasswordScreen() {
  val context = LocalContext.current
  val scope = rememberCoroutineScope()
  var phone by remember { mutableStateOf("") }
  var isLoading by remember { mutableStateOf(false) }

  Scaffold(
    topBar = {
      TopAppBar(
        title = { Text("Forgot Password", color = TextPrimary) },
        navigationIcon = {
          IconButton(onClick = { AppRepository.setAuthState(AuthState.LOGGED_OUT) }) {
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
        .padding(24.dp),
      horizontalAlignment = Alignment.CenterHorizontally,
      verticalArrangement = Arrangement.Center
    ) {
      Image(
        painter = painterResource(id = R.drawable.logo),
        contentDescription = "App Logo",
        contentScale = ContentScale.Crop,
        modifier = Modifier
          .size(100.dp)
          .clip(CircleShape)
      )

      Spacer(modifier = Modifier.height(20.dp))

      Text(
        text = "Reset Your Password",
        style = MaterialTheme.typography.headlineSmall,
        fontWeight = FontWeight.Bold,
        color = TextPrimary
      )
      Spacer(modifier = Modifier.height(6.dp))
      Text(
        text = "Enter your registered phone number to receive a 6-digit reset OTP via SMS.",
        style = MaterialTheme.typography.bodyMedium,
        color = TextSecondary,
        textAlign = TextAlign.Center
      )

      Spacer(modifier = Modifier.height(32.dp))

      Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(8.dp)
      ) {
        Text(text = "Phone Number", style = MaterialTheme.typography.labelMedium, color = TextSecondary)
        OutlinedTextField(
          value = phone,
          onValueChange = { phone = it },
          modifier = Modifier.fillMaxWidth(),
          shape = RoundedCornerShape(12.dp),
          singleLine = true,
          placeholder = { Text("Enter phone number", color = TextSecondary) },
          colors = OutlinedTextFieldDefaults.colors(
            focusedBorderColor = PrimaryGreen,
            unfocusedBorderColor = BorderColor,
            focusedTextColor = TextPrimary,
            unfocusedTextColor = TextPrimary,
            cursorColor = PrimaryGreen
          )
        )
      }

      Spacer(modifier = Modifier.height(28.dp))

      Button(
        onClick = {
          if (phone.isBlank()) {
            Toast.makeText(context, "Please enter your phone number", Toast.LENGTH_SHORT).show()
            return@Button
          }
          isLoading = true
          scope.launch {
            val success = AppRepository.forgotPassword(phone)
            isLoading = false
            if (!success) {
              Toast.makeText(context, "Failed to dispatch OTP. Check number.", Toast.LENGTH_SHORT).show()
            } else {
              Toast.makeText(context, "OTP dispatched successfully via SMS!", Toast.LENGTH_SHORT).show()
            }
          }
        },
        modifier = Modifier
          .fillMaxWidth()
          .height(56.dp),
        shape = RoundedCornerShape(16.dp),
        colors = ButtonDefaults.buttonColors(containerColor = PrimaryGreen)
      ) {
        if (isLoading) {
          CircularProgressIndicator(color = DarkBackground, modifier = Modifier.size(24.dp))
        } else {
          Text(text = "SEND RESET OTP", color = DarkBackground, fontWeight = FontWeight.Bold, fontSize = 16.sp)
        }
      }
    }
  }
}
