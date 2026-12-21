package com.hallmaster.app.network.ota

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.content.FileProvider
import com.hallmaster.app.BuildConfig
import com.hallmaster.app.diagnostics.DebugLogger
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.util.concurrent.TimeUnit

data class OtaReleaseInfo(
    val tagName: String,
    val releaseName: String,
    val changelog: String,
    val apkDownloadUrl: String,
    val apkFileName: String,
    val apkSizeBytes: Long,
    val isNewer: Boolean
)

class GitHubOtaUpdater(private val context: Context) {
    private val client = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .followRedirects(true)
        .build()

    suspend fun checkLatestRelease(githubRepo: String): Result<OtaReleaseInfo> = withContext(Dispatchers.IO) {
        val repo = githubRepo.trim()
        if (repo.isBlank() || !repo.contains("/")) {
            return@withContext Result.failure(
                IllegalArgumentException("يرجى إدخال اسم مستودع GitHub بصيغة owner/repo في الإعدادات.")
            )
        }

        val url = "https://api.github.com/repos/$repo/releases/latest"
        DebugLogger.net("OTA", "فحص التحديثات من $url")
        val req = Request.Builder()
            .url(url)
            .header("Accept", "application/vnd.github+json")
            .header("User-Agent", "HallMaster-Android/${BuildConfig.VERSION_NAME}")
            .build()

        runCatching {
            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) {
                    error("فشل الاستعلام من GitHub Releases (HTTP ${resp.code})")
                }
                val json = JSONObject(resp.body?.string().orEmpty())
                val tag = json.optString("tag_name", "").trim()
                val title = json.optString("name", tag).ifBlank { tag }
                val notes = json.optString("body", "")
                val assets = json.optJSONArray("assets")

                var apkUrl = ""
                var apkName = ""
                var apkSize = 0L
                if (assets != null) {
                    for (i in 0 until assets.length()) {
                        val a = assets.getJSONObject(i)
                        val name = a.optString("name", "")
                        if (name.endsWith(".apk", ignoreCase = true)) {
                            apkUrl = a.optString("browser_download_url", "")
                            apkName = name
                            apkSize = a.optLong("size", 0L)
                            break
                        }
                    }
                }
                if (apkUrl.isBlank()) {
                    error("الإصدار $tag لا يحتوي على ملف APK قابل للتنزيل.")
                }

                val isNewer = compareVersions(tag.removePrefix("v"), BuildConfig.VERSION_NAME.removePrefix("v")) > 0
                DebugLogger.info("OTA", "أحدث إصدار: $tag (الحالي: ${BuildConfig.VERSION_NAME}) | أحدث؟ $isNewer")
                OtaReleaseInfo(
                    tagName = tag,
                    releaseName = title,
                    changelog = notes,
                    apkDownloadUrl = apkUrl,
                    apkFileName = apkName,
                    apkSizeBytes = apkSize,
                    isNewer = isNewer
                )
            }
        }
    }

    suspend fun downloadApk(
        release: OtaReleaseInfo,
        onProgress: (Float) -> Unit
    ): Result<File> = withContext(Dispatchers.IO) {
        runCatching {
            val otaDir = File(context.cacheDir, "ota").apply { mkdirs() }
            val targetFile = File(otaDir, release.apkFileName.ifBlank { "hallmaster-update.apk" })
            val req = Request.Builder()
                .url(release.apkDownloadUrl)
                .header("User-Agent", "HallMaster-Android/${BuildConfig.VERSION_NAME}")
                .build()

            DebugLogger.net("OTA", "بدء تنزيل التحديث: ${release.apkDownloadUrl}")
            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) error("فشل تنزيل ملف APK (HTTP ${resp.code})")
                val body = resp.body ?: error("جسم الملف فارغ")
                val total = body.contentLength().takeIf { it > 0 } ?: release.apkSizeBytes
                var downloaded = 0L

                body.byteStream().use { input ->
                    FileOutputStream(targetFile).use { output ->
                        val buffer = ByteArray(16 * 1024)
                        while (true) {
                            val read = input.read(buffer)
                            if (read == -1) break
                            output.write(buffer, 0, read)
                            downloaded += read
                            if (total > 0) {
                                onProgress((downloaded.toFloat() / total.toFloat()).coerceIn(0f, 1f))
                            }
                        }
                    }
                }
            }
            onProgress(1f)
            DebugLogger.info("OTA", "تم تنزيل التحديث بنجاح إلى ${targetFile.absolutePath}")
            targetFile
        }
    }

    fun canInstallPackages(): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            context.packageManager.canRequestPackageInstalls()
        } else {
            true
        }
    }

    fun openInstallPermissionSettings() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val intent = Intent(
                Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                Uri.parse("package:${context.packageName}")
            ).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(intent)
        }
    }

    fun launchApkInstaller(apkFile: File) {
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", apkFile)
        val intent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, "application/vnd.android.package-archive")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(intent)
    }

    companion object {
        fun compareVersions(v1: String, v2: String): Int {
            val parts1 = v1.split(".", "-").mapNotNull { it.toIntOrNull() }
            val parts2 = v2.split(".", "-").mapNotNull { it.toIntOrNull() }
            val maxLen = maxOf(parts1.size, parts2.size)
            for (i in 0 until maxLen) {
                val a = parts1.getOrElse(i) { 0 }
                val b = parts2.getOrElse(i) { 0 }
                if (a != b) return a.compareTo(b)
            }
            return 0
        }
    }
}
