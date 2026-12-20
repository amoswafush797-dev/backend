package com.example.data.api

import com.squareup.moshi.Json
import com.squareup.moshi.JsonClass
import okhttp3.ResponseBody
import retrofit2.Response
import retrofit2.Retrofit
import retrofit2.converter.moshi.MoshiConverterFactory
import retrofit2.http.Body
import retrofit2.http.GET
import retrofit2.http.Header
import retrofit2.http.POST
import retrofit2.http.Query

@JsonClass(generateAdapter = true)
data class RegisterRequest(
  @Json(name = "full_name") val fullName: String,
  @Json(name = "phone") val phone: String,
  @Json(name = "password") val password: String
)

@JsonClass(generateAdapter = true)
data class LoginRequest(
  @Json(name = "phone") val phone: String,
  @Json(name = "password") val password: String
)

@JsonClass(generateAdapter = true)
data class ForgotPasswordRequest(
  @Json(name = "phone") val phone: String
)

@JsonClass(generateAdapter = true)
data class ResetPasswordRequest(
  @Json(name = "phone") val phone: String,
  @Json(name = "otp") val otp: String,
  @Json(name = "new_password") val newPassword: String
)

@JsonClass(generateAdapter = true)
data class UserDto(
  @Json(name = "id") val id: Int,
  @Json(name = "full_name") val fullName: String,
  @Json(name = "phone") val phone: String,
  @Json(name = "plan_name") val planName: String,
  @Json(name = "subscription_expires_at") val subscriptionExpiresAt: String,
  @Json(name = "subscription_expires_epoch_ms") val subscriptionExpiresEpochMs: Long,
  @Json(name = "status") val status: String
)

@JsonClass(generateAdapter = true)
data class SubscriptionPlanDto(
  @Json(name = "id") val id: Int,
  @Json(name = "name") val name: String,
  @Json(name = "description") val description: String,
  @Json(name = "duration_days") val durationDays: Int,
  @Json(name = "airtime_price") val airtimePrice: Int,
  @Json(name = "is_popular") val isPopular: Boolean
)

@JsonClass(generateAdapter = true)
data class AuthResponse(
  @Json(name = "success") val success: Boolean,
  @Json(name = "message") val message: String,
  @Json(name = "token") val token: String?,
  @Json(name = "server_time") val serverTime: String?,
  @Json(name = "server_epoch_ms") val serverEpochMs: Long?,
  @Json(name = "admin_sambaza_phone") val adminSambazaPhone: String?,
  @Json(name = "sambaza_ussd_template") val sambazaUssdTemplate: String?,
  @Json(name = "user") val user: UserDto?,
  @Json(name = "subscription_plans") val subscriptionPlans: List<SubscriptionPlanDto>?
)

@JsonClass(generateAdapter = true)
data class SubscriptionPackagesResponse(
  @Json(name = "success") val success: Boolean,
  @Json(name = "server_time") val serverTime: String?,
  @Json(name = "admin_sambaza_phone") val adminSambazaPhone: String?,
  @Json(name = "sambaza_ussd_template") val sambazaUssdTemplate: String?,
  @Json(name = "subscription_plans") val subscriptionPlans: List<SubscriptionPlanDto>?
)

@JsonClass(generateAdapter = true)
data class SimpleApiResponse(
  @Json(name = "success") val success: Boolean,
  @Json(name = "message") val message: String
)

interface AuthApiService {
  @POST("register.php")
  suspend fun register(@Body request: RegisterRequest): Response<AuthResponse>

  @POST("login.php")
  suspend fun login(@Body request: LoginRequest): Response<AuthResponse>

  @POST("forgot_password.php")
  suspend fun forgotPassword(@Body request: ForgotPasswordRequest): Response<SimpleApiResponse>

  @POST("reset_password.php")
  suspend fun resetPassword(@Body request: ResetPasswordRequest): Response<SimpleApiResponse>

  @GET("subscription_packages.php")
  suspend fun getSubscriptionPackages(
    @Header("Authorization") authHeader: String? = null
  ): Response<SubscriptionPackagesResponse>

  @GET("updates.php")
  suspend fun checkUpdates(
    @Query("app") appType: String,
    @Query("version_code") versionCode: Int,
    @Query("version_name") versionName: String
  ): Response<ResponseBody>

  companion object {
    private const val BASE_URL = "https://nethub.world/bingwa/api/"

    val instance: AuthApiService by lazy {
      Retrofit.Builder()
        .baseUrl(BASE_URL)
        .addConverterFactory(MoshiConverterFactory.create())
        .build()
        .create(AuthApiService::class.java)
    }
  }
}
