package com.example.ui.screens

import android.widget.Toast
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Login
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.R
import com.example.data.AppRepository
import com.example.data.AuthState
import com.example.ui.theme.*
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LoginScreen() {
  val context = LocalContext.current
  val scope = rememberCoroutineScope()

  var phone by remember { mutableStateOf("") }
  var password by remember { mutableStateOf("") }
  var passwordVisible by remember { mutableStateOf(false) }
  var rememberMe by remember { mutableStateOf(true) }
  var isLoading by remember { mutableStateOf(false) }

  Scaffold(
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
      Spacer(modifier = Modifier.height(32.dp))

      Image(
        painter = painterResource(id = R.drawable.logo),
        contentDescription = "App Logo",
        modifier = Modifier
          .size(100.dp)
          .clip(CircleShape)
      )

      Spacer(modifier = Modifier.height(28.dp))

      Text(
        text = "Welcome Back",
        style = MaterialTheme.typography.headlineSmall,
        fontWeight = FontWeight.Bold,
        color = TextPrimary
      )

      Spacer(modifier = Modifier.height(32.dp))

      Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(8.dp)
      ) {
        Row(
          verticalAlignment = Alignment.CenterVertically,
          horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
          Icon(Icons.Default.Phone, contentDescription = null, tint = PrimaryGreen, modifier = Modifier.size(18.dp))
          Text(text = "Phone Number", style = MaterialTheme.typography.labelMedium, color = TextSecondary)
        }

        OutlinedTextField(
          value = phone,
          onValueChange = { phone = it },
          modifier = Modifier.fillMaxWidth(),
          shape = RoundedCornerShape(12.dp),
          singleLine = true,
          placeholder = { Text("Enter phone number", color = TextSecondary) },
          leadingIcon = { Icon(Icons.Default.PhoneAndroid, contentDescription = null, tint = TextSecondary) },
          colors = OutlinedTextFieldDefaults.colors(
            focusedBorderColor = PrimaryGreen,
            unfocusedBorderColor = BorderColor,
            focusedTextColor = TextPrimary,
            unfocusedTextColor = TextPrimary,
            cursorColor = PrimaryGreen
          )
        )
      }

      Spacer(modifier = Modifier.height(16.dp))

      Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(8.dp)
      ) {
        Row(
          verticalAlignment = Alignment.CenterVertically,
          horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
          Icon(Icons.Default.Lock, contentDescription = null, tint = PrimaryGreen, modifier = Modifier.size(18.dp))
          Text(text = "Password / PIN", style = MaterialTheme.typography.labelMedium, color = TextSecondary)
        }

        OutlinedTextField(
          value = password,
          onValueChange = { password = it },
          modifier = Modifier.fillMaxWidth(),
          shape = RoundedCornerShape(12.dp),
          singleLine = true,
          visualTransformation = if (passwordVisible) VisualTransformation.None else PasswordVisualTransformation(),
          placeholder = { Text("Enter password", color = TextSecondary) },
          leadingIcon = { Icon(Icons.Default.Lock, contentDescription = null, tint = TextSecondary) },
          trailingIcon = {
            IconButton(onClick = { passwordVisible = !passwordVisible }) {
              Icon(
                imageVector = if (passwordVisible) Icons.Default.Visibility else Icons.Default.VisibilityOff,
                contentDescription = null,
                tint = TextSecondary
              )
            }
          },
          colors = OutlinedTextFieldDefaults.colors(
            focusedBorderColor = PrimaryGreen,
            unfocusedBorderColor = BorderColor,
            focusedTextColor = TextPrimary,
            unfocusedTextColor = TextPrimary,
            cursorColor = PrimaryGreen
          )
        )
      }

      Spacer(modifier = Modifier.height(12.dp))

      Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
      ) {
        Row(
          verticalAlignment = Alignment.CenterVertically,
          horizontalArrangement = Arrangement.spacedBy(4.dp)
        ) {
          Checkbox(
            checked = rememberMe,
            onCheckedChange = { rememberMe = it },
            colors = CheckboxDefaults.colors(checkedColor = PrimaryGreen)
          )
          Text(text = "Remember me", style = MaterialTheme.typography.bodySmall, color = TextSecondary)
        }

        TextButton(onClick = { AppRepository.setAuthState(AuthState.FORGOT_PASSWORD) }) {
          Text(text = "Forgot Password?", style = MaterialTheme.typography.bodySmall, color = PrimaryGreen, fontWeight = FontWeight.Bold)
        }
      }

      Spacer(modifier = Modifier.height(24.dp))

      Button(
        onClick = {
          if (phone.isBlank() || password.isBlank()) {
            Toast.makeText(context.applicationContext, "Please enter phone and password", Toast.LENGTH_SHORT).show()
            return@Button
          }
          isLoading = true
          scope.launch {
            val success = AppRepository.login(phone, password)
            isLoading = false
            if (success) {
              val msg = AppRepository.authMessage.value.orEmpty()
                .ifBlank { "Login successful" }
              Toast.makeText(context.applicationContext, msg, Toast.LENGTH_SHORT).show()
            } else {
              val msg = AppRepository.authMessage.value.orEmpty()
                .ifBlank { "Connection error: Unable to reach the server. Check your internet connection." }
              Toast.makeText(context.applicationContext, msg, Toast.LENGTH_LONG).show()
            }
          }
        },
        modifier = Modifier
          .fillMaxWidth()
          .height(56.dp)
          .testTag("forwarder_login_button"),
        shape = RoundedCornerShape(16.dp),
        colors = ButtonDefaults.buttonColors(containerColor = PrimaryGreen)
      ) {
        if (isLoading) {
          CircularProgressIndicator(color = DarkBackground, modifier = Modifier.size(24.dp))
        } else {
          Icon(Icons.AutoMirrored.Filled.Login, contentDescription = null, tint = DarkBackground)
          Spacer(modifier = Modifier.width(8.dp))
          Text(text = "SIGN IN", color = DarkBackground, fontWeight = FontWeight.Bold, fontSize = 16.sp)
        }
      }

      Spacer(modifier = Modifier.height(24.dp))

      Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp)
      ) {
        Text(text = "Don't have an account?", style = MaterialTheme.typography.bodyMedium, color = TextSecondary)
        TextButton(onClick = { AppRepository.setAuthState(AuthState.REGISTERING) }) {
          Text(text = "Register", style = MaterialTheme.typography.bodyMedium, color = PrimaryGreen, fontWeight = FontWeight.Bold)
        }
      }
    }
  }
}
