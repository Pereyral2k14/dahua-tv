package com.dahuatv.viewer.update

import android.content.Context
import android.content.Intent
import androidx.core.content.FileProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL

data class UpdateInfo(
    val versionName: String,
    val tagName: String,
    val apkUrl: String,
    val sizeBytes: Long,
    val releaseNotes: String
)

/**
 * Checks GitHub Releases (read-only public API) for newer versions of Dahua TV,
 * downloads the signed APK to private cache, and opens Android TV's native installer.
 */
object AppUpdater {

    private const val LATEST_RELEASE_API =
        "https://api.github.com/repos/Pereyral2k14/dahua-tv/releases/latest"

    suspend fun checkForUpdate(currentVersion: String): Result<UpdateInfo?> =
        withContext(Dispatchers.IO) {
            try {
                val conn = (URL(LATEST_RELEASE_API).openConnection() as HttpURLConnection).apply {
                    requestMethod = "GET"
                    connectTimeout = 5000
                    readTimeout = 5000
                    setRequestProperty("Accept", "application/vnd.github+json")
                    setRequestProperty("User-Agent", "DahuaTV/$currentVersion")
                }

                val code = conn.responseCode
                if (code != 200) {
                    conn.disconnect()
                    return@withContext Result.failure(Exception("HTTP $code"))
                }

                val body = conn.inputStream.bufferedReader().use { it.readText() }
                conn.disconnect()

                val json = JSONObject(body)
                val tagName = json.optString("tag_name", "").trim()
                val remoteVersion = tagName.removePrefix("v").removePrefix("V").trim()
                if (remoteVersion.isBlank() || !isNewerVersion(remoteVersion, currentVersion)) {
                    return@withContext Result.success(null)
                }

                val assets = json.optJSONArray("assets")
                var apkUrl = ""
                var sizeBytes = 0L
                if (assets != null) {
                    for (i in 0 until assets.length()) {
                        val asset = assets.getJSONObject(i)
                        val name = asset.optString("name", "")
                        if (name.endsWith(".apk", ignoreCase = true)) {
                            apkUrl = asset.optString("browser_download_url", "")
                            sizeBytes = asset.optLong("size", 0L)
                            break
                        }
                    }
                }

                if (apkUrl.isBlank()) {
                    return@withContext Result.success(null)
                }

                val notes = json.optString("body", "").trim()
                Result.success(
                    UpdateInfo(
                        versionName = remoteVersion,
                        tagName = tagName,
                        apkUrl = apkUrl,
                        sizeBytes = sizeBytes,
                        releaseNotes = notes
                    )
                )
            } catch (e: Exception) {
                Result.failure(e)
            }
        }

    suspend fun downloadApk(
        context: Context,
        apkUrl: String,
        expectedSizeBytes: Long,
        onProgress: (percent: Int, downloadedBytes: Long, totalBytes: Long) -> Unit
    ): Result<File> = withContext(Dispatchers.IO) {
        try {
            val updatesDir = File(context.cacheDir, "updates").apply { mkdirs() }
            val outFile = File(updatesDir, "DahuaTV-update.apk")
            if (outFile.exists()) outFile.delete()

            val conn = openFollowingRedirects(apkUrl)
            val code = conn.responseCode
            if (code !in 200..299) {
                conn.disconnect()
                return@withContext Result.failure(Exception("Error al descargar (HTTP $code)"))
            }

            val totalBytes = conn.contentLengthLong.takeIf { it > 0L } ?: expectedSizeBytes
            var downloaded = 0L
            var lastPercent = -1

            conn.inputStream.use { input ->
                FileOutputStream(outFile).use { output ->
                    val buffer = ByteArray(16 * 1024)
                    while (true) {
                        val read = input.read(buffer)
                        if (read <= 0) break
                        output.write(buffer, 0, read)
                        downloaded += read
                        val pct = if (totalBytes > 0L) {
                            ((downloaded * 100L) / totalBytes).toInt().coerceIn(0, 100)
                        } else {
                            -1
                        }
                        if (pct != lastPercent) {
                            lastPercent = pct
                            withContext(Dispatchers.Main) {
                                onProgress(pct, downloaded, totalBytes)
                            }
                        }
                    }
                    output.flush()
                }
            }
            conn.disconnect()

            Result.success(outFile)
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    fun launchInstaller(context: Context, apkFile: File) {
        val apkUri = FileProvider.getUriForFile(
            context,
            "${context.packageName}.fileprovider",
            apkFile
        )
        val intent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(apkUri, "application/vnd.android.package-archive")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(intent)
    }

    private fun openFollowingRedirects(initialUrl: String): HttpURLConnection {
        var currentUrl = initialUrl
        repeat(6) {
            val conn = (URL(currentUrl).openConnection() as HttpURLConnection).apply {
                instanceFollowRedirects = false
                requestMethod = "GET"
                connectTimeout = 10_000
                readTimeout = 20_000
                setRequestProperty("User-Agent", "DahuaTV-Updater")
            }
            val code = conn.responseCode
            if (code in listOf(301, 302, 303, 307, 308)) {
                val location = conn.getHeaderField("Location")
                conn.disconnect()
                if (location.isNullOrBlank()) return conn
                currentUrl = URL(URL(currentUrl), location).toString()
            } else {
                return conn
            }
        }
        throw IllegalStateException("Demasiadas redirecciones al descargar el APK")
    }

    internal fun isNewerVersion(remote: String, current: String): Boolean {
        val rParts = remote.split(".").map { it.takeWhile(Char::isDigit).toIntOrNull() ?: 0 }
        val cParts = current.split(".").map { it.takeWhile(Char::isDigit).toIntOrNull() ?: 0 }
        val maxLen = maxOf(rParts.size, cParts.size)
        for (i in 0 until maxLen) {
            val r = rParts.getOrElse(i) { 0 }
            val c = cParts.getOrElse(i) { 0 }
            if (r != c) return r > c
        }
        return false
    }
}
