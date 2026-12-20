package com.example.data

import android.content.Context
import android.content.Intent
import android.net.Uri
import com.squareup.moshi.Moshi
import java.util.Locale

data class AppUpdateInfo(
  val appType: String,
  val versionCode: Int,
  val versionName: String,
  val downloadUrl: String,
  val releaseNotes: String = "",
  val forceUpdate: Boolean = false,
  val publishedAt: String = ""
) {
  val versionSignature: String
    get() = "${versionCode}_${versionName.trim()}"
}

object AppUpdateChecker {
  private const val BASE_SITE_URL = "https://nethub.world"
  private const val BASE_API_URL = "https://nethub.world/bingwa/api/"

  private val moshi: Moshi by lazy { Moshi.Builder().build() }
  private val anyAdapter by lazy { moshi.adapter(Any::class.java) }

  private val receiverAliases = setOf(
    "receiver", "receiving", "b5g", "b5g_receiver", "b5g-receiver", "client"
  )
  private val forwarderAliases = setOf(
    "forward", "forwarder", "forwarding", "host", "b5g_connect", "b5g-connect", "b5gconnect"
  )
  private val universalAliases = setOf("", "all", "both", "any")

  fun isTargetAppMatch(appTypeRaw: String, expectedApp: String): Boolean {
    val clean = appTypeRaw.trim().lowercase(Locale.ROOT)
    if (clean in universalAliases) return true
    return when (expectedApp.lowercase(Locale.ROOT)) {
      "receiver" -> clean in receiverAliases
      "forwarder" -> clean in forwarderAliases
      else -> clean == expectedApp.lowercase(Locale.ROOT)
    }
  }

  fun parseUpdateResponse(
    rawJson: String,
    expectedApp: String,
    currentVersionCode: Int,
    currentVersionName: String
  ): AppUpdateInfo? {
    val trimmed = rawJson.trim()
    if (trimmed.isEmpty()) return null

    val parsedRoot = try {
      anyAdapter.fromJson(trimmed)
    } catch (_: Exception) {
      return null
    } ?: return null

    val candidates = mutableListOf<AppUpdateInfo>()
    when (parsedRoot) {
      is List<*> -> collectFromList(parsedRoot, expectedApp, candidates)
      is Map<*, *> -> {
        val successVal = parsedRoot["success"] as? Boolean
        if (successVal == false &&
          !parsedRoot.containsKey("updates") &&
          !parsedRoot.containsKey("version_code") &&
          !parsedRoot.containsKey("versionCode")
        ) {
          return null
        }

        collectKeyedMaps(parsedRoot, expectedApp, candidates)

        for (wrapperKey in listOf("updates", "apps", "data", "update", "latest")) {
          when (val child = parsedRoot[wrapperKey]) {
            is Map<*, *> -> {
              collectKeyedMaps(child, expectedApp, candidates)
              parseCandidateMap(child, expectedApp)?.let { candidates.add(it) }
            }
            is List<*> -> collectFromList(child, expectedApp, candidates)
          }
        }

        parseCandidateMap(parsedRoot, expectedApp)?.let { candidates.add(it) }
      }
    }

    val newerCandidates = candidates
      .filter { isNewerVersion(it.versionCode, it.versionName, currentVersionCode, currentVersionName) }
    if (newerCandidates.isEmpty()) return null

    return newerCandidates.maxWithOrNull { a, b ->
      val codeCmp = a.versionCode.compareTo(b.versionCode)
      if (codeCmp != 0) codeCmp else compareVersionNames(a.versionName, b.versionName)
    }
  }

  private fun collectKeyedMaps(
    container: Map<*, *>,
    expectedApp: String,
    out: MutableList<AppUpdateInfo>
  ) {
    val keys = if (expectedApp.equals("receiver", ignoreCase = true)) {
      listOf("receiver", "receiving", "b5g_receiver", "b5g-receiver", "b5g")
    } else {
      listOf("forwarder", "forwarding", "forward", "host", "b5g_connect", "b5g-connect")
    }
    for (key in keys) {
      val map = container[key] as? Map<*, *> ?: continue
      parseCandidateMap(map, expectedApp, defaultAppType = key)?.let { out.add(it) }
    }
  }

  private fun collectFromList(
    list: List<*>,
    expectedApp: String,
    out: MutableList<AppUpdateInfo>
  ) {
    for (item in list) {
      val map = item as? Map<*, *> ?: continue
      parseCandidateMap(map, expectedApp)?.let { out.add(it) }
    }
  }

  private fun parseCandidateMap(
    map: Map<*, *>,
    expectedApp: String,
    defaultAppType: String = ""
  ): AppUpdateInfo? {
    val rawAppType = firstNonBlank(
      map,
      "app_type", "appType", "target_app", "targetApp", "app", "target", "channel", "role"
    ).ifBlank { defaultAppType }

    if (!isTargetAppMatch(rawAppType, expectedApp)) {
      return null
    }

    val versionCode = firstPositiveInt(
      map,
      "version_code", "versionCode", "latest_version_code", "latestVersionCode", "build", "version_number"
    )
    val versionName = firstNonBlank(
      map,
      "version_name", "versionName", "latest_version_name", "latestVersionName", "version_label", "version"
    )

    val resolvedCode = if (versionCode > 0) {
      versionCode
    } else {
      versionName.trim().toIntOrNull() ?: 0
    }
    val resolvedName = versionName.ifBlank {
      if (resolvedCode > 0) resolvedCode.toString() else ""
    }

    if (resolvedCode <= 0 && resolvedName.isBlank()) {
      return null
    }

    val rawUrl = firstNonBlank(
      map,
      "download_url", "downloadUrl", "apk_url", "apkUrl", "url", "link", "file_url", "fileUrl"
    )
    val downloadUrl = resolveDownloadUrl(rawUrl)
    val releaseNotes = firstNonBlank(
      map,
      "release_notes", "releaseNotes", "changelog", "notes", "message", "description"
    )
    val forceUpdate = asBoolean(map["force_update"]) ||
      asBoolean(map["forceUpdate"]) ||
      asBoolean(map["mandatory"])
    val publishedAt = firstNonBlank(map, "published_at", "updated_at", "created_at", "date")

    return AppUpdateInfo(
      appType = rawAppType.ifBlank { expectedApp },
      versionCode = resolvedCode,
      versionName = resolvedName,
      downloadUrl = downloadUrl,
      releaseNotes = releaseNotes,
      forceUpdate = forceUpdate,
      publishedAt = publishedAt
    )
  }

  private fun asBoolean(value: Any?): Boolean {
    return when (value) {
      is Boolean -> value
      is Number -> value.toInt() == 1
      is String -> value.equals("true", ignoreCase = true) || value.trim() == "1"
      else -> false
    }
  }

  private fun firstNonBlank(map: Map<*, *>, vararg keys: String): String {
    for (key in keys) {
      val v = map[key] ?: continue
      val raw = when (v) {
        is Number -> {
          val d = v.toDouble()
          if (d % 1.0 == 0.0) v.toLong().toString() else v.toString()
        }
        else -> v.toString().trim()
      }
      if (raw.isNotEmpty() && !raw.equals("null", ignoreCase = true)) {
        return raw
      }
    }
    return ""
  }

  private fun firstPositiveInt(map: Map<*, *>, vararg keys: String): Int {
    for (key in keys) {
      val v = map[key] ?: continue
      val parsed = when (v) {
        is Number -> v.toInt()
        is String -> v.trim().toIntOrNull() ?: v.trim().toDoubleOrNull()?.toInt() ?: -1
        else -> -1
      }
      if (parsed > 0) return parsed
    }
    return 0
  }

  fun resolveDownloadUrl(rawUrl: String): String {
    val clean = rawUrl.trim()
    if (clean.isBlank()) return ""
    return when {
      clean.startsWith("http://", ignoreCase = true) || clean.startsWith("https://", ignoreCase = true) -> clean
      clean.startsWith("/") -> "$BASE_SITE_URL$clean"
      else -> "$BASE_API_URL$clean"
    }
  }

  fun isNewerVersion(
    remoteVersionCode: Int,
    remoteVersionName: String,
    currentVersionCode: Int,
    currentVersionName: String
  ): Boolean {
    if (remoteVersionCode > 0 && currentVersionCode > 0) {
      if (remoteVersionCode > currentVersionCode) return true
      if (remoteVersionCode < currentVersionCode) return false
    }
    return compareVersionNames(remoteVersionName, currentVersionName) > 0
  }

  fun compareVersionNames(remote: String, current: String): Int {
    val rParts = extractVersionSegments(remote)
    val cParts = extractVersionSegments(current)
    if (rParts.isEmpty() && cParts.isEmpty()) return 0
    val maxLen = maxOf(rParts.size, cParts.size)
    for (i in 0 until maxLen) {
      val rVal = rParts.getOrElse(i) { 0 }
      val cVal = cParts.getOrElse(i) { 0 }
      if (rVal != cVal) return rVal.compareTo(cVal)
    }
    return 0
  }

  private fun extractVersionSegments(version: String): List<Int> {
    return Regex("\\d+")
      .findAll(version.trim())
      .mapNotNull { it.value.toIntOrNull() }
      .toList()
  }

  fun openUpdateDownload(context: Context, downloadUrl: String): Boolean {
    val target = downloadUrl.trim()
    if (target.isBlank()) return false
    return try {
      val intent = Intent(Intent.ACTION_VIEW, Uri.parse(target)).apply {
        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
      }
      context.startActivity(intent)
      true
    } catch (_: Exception) {
      false
    }
  }
}
