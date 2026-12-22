package com.example.updater

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.util.Log
import androidx.core.content.FileProvider
import com.example.BuildConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL

private const val TAG = "AppUpdater"
private const val CACHE_APK_FILE_NAME = "app-debug.apk"
private const val CONNECT_TIMEOUT_MS = 15_000
private const val READ_TIMEOUT_MS = 30_000

data class ReleaseInfo(
    val tagName: String,
    val releaseName: String,
    val releaseNotes: String,
    val htmlUrl: String,
    val apkName: String,
    val apkDownloadUrl: String,
    val apkSizeBytes: Long
)

sealed interface AppUpdateState {
    data object Idle : AppUpdateState
    data object Checking : AppUpdateState
    data class UpToDate(
        val currentVersion: String,
        val latestVersion: String
    ) : AppUpdateState

    data class UpdateAvailable(
        val release: ReleaseInfo,
        val currentVersion: String
    ) : AppUpdateState

    data class Downloading(
        val release: ReleaseInfo,
        val progress: Float,
        val downloadedBytes: Long,
        val totalBytes: Long
    ) : AppUpdateState

    data class ReadyToInstall(
        val release: ReleaseInfo,
        val apkFile: File,
        val waitingForInstallPermission: Boolean = false
    ) : AppUpdateState

    data class Error(val message: String) : AppUpdateState
}

enum class InstallLaunchOutcome {
    LAUNCHED_INSTALLER,
    OPENED_UNKNOWN_SOURCES_SETTINGS,
    FAILED
}

/**
 * Self-updater that checks GitHub Releases API, downloads app-debug.apk into context.cacheDir
 * with live progress updates, and triggers Android's package installer through FileProvider.
 */
object AppUpdater {
    const val DEFAULT_REPOSITORY = "neka160925-code/EQU"

    fun normalizeRepositorySlug(rawInput: String): String {
        val cleaned = rawInput
            .trim()
            .removePrefix("https://github.com/")
            .removePrefix("http://github.com/")
            .removePrefix("github.com/")
            .removePrefix("/")
            .removeSuffix("/")
            .removeSuffix(".git")
        val segments = cleaned.split("/").filter { it.isNotBlank() }
        return if (segments.size >= 2) {
            "${segments[0]}/${segments[1]}"
        } else {
            ""
        }
    }

    suspend fun fetchLatestRelease(repoInput: String): Result<ReleaseInfo> = withContext(Dispatchers.IO) {
        val repoSlug = normalizeRepositorySlug(repoInput)
        if (repoSlug.isEmpty()) {
            return@withContext Result.failure(
                IllegalArgumentException("Repositorio inválido. Usa el formato usuario/repositorio.")
            )
        }

        val endpoint = "https://api.github.com/repos/$repoSlug/releases/latest"
        var connection: HttpURLConnection? = null
        try {
            connection = (URL(endpoint).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = CONNECT_TIMEOUT_MS
                readTimeout = READ_TIMEOUT_MS
                instanceFollowRedirects = true
                setRequestProperty("Accept", "application/vnd.github+json")
                setRequestProperty("User-Agent", "BassAI-EQ/${BuildConfig.VERSION_NAME}")
            }

            val statusCode = connection.responseCode
            if (statusCode == HttpURLConnection.HTTP_NOT_FOUND) {
                return@withContext Result.failure(
                    IllegalStateException("No se encontró ninguna Release publicada en '$repoSlug'.")
                )
            }
            if (statusCode !in 200..299) {
                return@withContext Result.failure(
                    IllegalStateException("GitHub respondió con código HTTP $statusCode.")
                )
            }

            val body = connection.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
            val json = JSONObject(body)
            val tagName = json.optString("tag_name").trim().ifBlank {
                json.optString("name").trim()
            }
            val releaseName = json.optString("name").trim().ifBlank { tagName }
            val releaseNotes = json.optString("body").trim()
            val htmlUrl = json.optString("html_url").trim()

            val assets = json.optJSONArray("assets")
            var preferredAsset: JSONObject? = null
            var fallbackApkAsset: JSONObject? = null
            if (assets != null) {
                for (i in 0 until assets.length()) {
                    val asset = assets.optJSONObject(i) ?: continue
                    val name = asset.optString("name")
                    if (name.equals("app-debug.apk", ignoreCase = true)) {
                        preferredAsset = asset
                        break
                    }
                    if (fallbackApkAsset == null && name.endsWith(".apk", ignoreCase = true)) {
                        fallbackApkAsset = asset
                    }
                }
            }

            val chosenAsset = preferredAsset ?: fallbackApkAsset
                ?: return@withContext Result.failure(
                    IllegalStateException("La release '$tagName' no contiene ningún archivo app-debug.apk adjunto.")
                )

            val downloadUrl = chosenAsset.optString("browser_download_url").trim()
            if (downloadUrl.isEmpty()) {
                return@withContext Result.failure(
                    IllegalStateException("El APK de la release '$tagName' no tiene URL de descarga válida.")
                )
            }

            Result.success(
                ReleaseInfo(
                    tagName = tagName,
                    releaseName = releaseName,
                    releaseNotes = releaseNotes,
                    htmlUrl = htmlUrl,
                    apkName = chosenAsset.optString("name", CACHE_APK_FILE_NAME),
                    apkDownloadUrl = downloadUrl,
                    apkSizeBytes = chosenAsset.optLong("size", -1L)
                )
            )
        } catch (t: Throwable) {
            Log.w(TAG, "Error checking GitHub releases for $repoSlug", t)
            Result.failure(
                IllegalStateException(
                    "Error al consultar GitHub: ${t.localizedMessage ?: "verifica tu conexión a internet"}"
                )
            )
        } finally {
            connection?.disconnect()
        }
    }

    fun isRemoteVersionNewer(remoteTag: String, currentVersion: String = BuildConfig.VERSION_NAME): Boolean {
        val remoteParts = extractNumericSegments(remoteTag)
        val localParts = extractNumericSegments(currentVersion)
        if (remoteParts.isEmpty()) return false
        val maxLen = maxOf(remoteParts.size, localParts.size)
        for (i in 0 until maxLen) {
            val r = remoteParts.getOrElse(i) { 0 }
            val l = localParts.getOrElse(i) { 0 }
            if (r != l) return r > l
        }
        return false
    }

    private fun extractNumericSegments(version: String): List<Int> {
        val cleaned = version.trim().removePrefix("v").removePrefix("V")
        return Regex("\\d+")
            .findAll(cleaned)
            .mapNotNull { it.value.toIntOrNull() }
            .toList()
    }

    suspend fun downloadApkToCache(
        context: Context,
        release: ReleaseInfo,
        onProgress: (progress: Float, downloadedBytes: Long, totalBytes: Long) -> Unit
    ): Result<File> = withContext(Dispatchers.IO) {
        val targetFile = File(context.cacheDir, CACHE_APK_FILE_NAME)
        val tempFile = File(context.cacheDir, "$CACHE_APK_FILE_NAME.part")
        var connection: HttpURLConnection? = null
        try {
            if (tempFile.exists()) tempFile.delete()
            connection = openFollowingRedirects(release.apkDownloadUrl)
            val statusCode = connection.responseCode
            if (statusCode !in 200..299) {
                return@withContext Result.failure(
                    IllegalStateException("Error al descargar APK (HTTP $statusCode).")
                )
            }

            val totalBytes = connection.contentLengthLong.takeIf { it > 0L } ?: release.apkSizeBytes
            var downloaded = 0L
            var lastReportedPercent = -1

            connection.inputStream.use { input ->
                FileOutputStream(tempFile).use { output ->
                    val buffer = ByteArray(16 * 1024)
                    while (true) {
                        val bytesRead = input.read(buffer)
                        if (bytesRead == -1) break
                        output.write(buffer, 0, bytesRead)
                        downloaded += bytesRead
                        val progress = if (totalBytes > 0L) {
                            (downloaded.toFloat() / totalBytes.toFloat()).coerceIn(0f, 1f)
                        } else {
                            0f
                        }
                        val percent = (progress * 100f).toInt()
                        if (percent != lastReportedPercent || totalBytes <= 0L) {
                            lastReportedPercent = percent
                            onProgress(progress, downloaded, totalBytes)
                        }
                    }
                    output.flush()
                }
            }

            if (targetFile.exists()) targetFile.delete()
            if (!tempFile.renameTo(targetFile)) {
                tempFile.copyTo(targetFile, overwrite = true)
                tempFile.delete()
            }

            onProgress(1f, downloaded, if (totalBytes > 0L) totalBytes else downloaded)
            Result.success(targetFile)
        } catch (t: Throwable) {
            Log.e(TAG, "Failed downloading APK update", t)
            runCatching { tempFile.delete() }
            Result.failure(
                IllegalStateException(
                    "Falló la descarga del APK: ${t.localizedMessage ?: "error de red"}"
                )
            )
        } finally {
            connection?.disconnect()
        }
    }

    private fun openFollowingRedirects(startUrl: String, maxRedirects: Int = 5): HttpURLConnection {
        var currentUrl = startUrl
        repeat(maxRedirects) {
            val conn = (URL(currentUrl).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = CONNECT_TIMEOUT_MS
                readTimeout = READ_TIMEOUT_MS
                instanceFollowRedirects = false
                setRequestProperty("User-Agent", "BassAI-EQ/${BuildConfig.VERSION_NAME}")
            }
            val code = conn.responseCode
            if (code in 300..399) {
                val location = conn.getHeaderField("Location")
                conn.disconnect()
                if (location.isNullOrBlank()) {
                    throw IllegalStateException("Redirección sin destino al descargar APK.")
                }
                currentUrl = URL(URL(currentUrl), location).toString()
            } else {
                return conn
            }
        }
        throw IllegalStateException("Demasiadas redirecciones al descargar el APK.")
    }

    fun launchApkInstaller(context: Context, apkFile: File): InstallLaunchOutcome {
        if (!apkFile.exists()) return InstallLaunchOutcome.FAILED
        return try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O &&
                !context.packageManager.canRequestPackageInstalls()
            ) {
                val permIntent = Intent(
                    Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                    Uri.parse("package:${context.packageName}")
                ).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                context.startActivity(permIntent)
                return InstallLaunchOutcome.OPENED_UNKNOWN_SOURCES_SETTINGS
            }

            val apkUri = FileProvider.getUriForFile(
                context,
                "${context.packageName}.fileprovider",
                apkFile
            )
            val installIntent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(apkUri, "application/vnd.android.package-archive")
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(installIntent)
            InstallLaunchOutcome.LAUNCHED_INSTALLER
        } catch (t: Throwable) {
            Log.e(TAG, "Error launching Android APK installer", t)
            InstallLaunchOutcome.FAILED
        }
    }
}
