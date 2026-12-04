package com.example.tvadbmanager

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.core.content.FileProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

/** Сведения о релизе на GitHub, который новее установленной версии. */
data class UpdateInfo(
    val versionName: String,
    val tag: String,
    val notes: String,
    val apkUrl: String,
    val apkSizeBytes: Long,
    val pageUrl: String
)

/**
 * Проверка и установка обновлений через GitHub Releases.
 *
 * Репозиторий публичный, поэтому API читается без токена и без хранения секретов
 * в приложении. Скачанный APK передаётся системному установщику через FileProvider:
 * приложение не может поставить пакет само — оно лишь показывает диалог установки,
 * а согласие пользователя остаётся за системой.
 */
class UpdateManager(private val context: Context) {

    private companion object {
        const val OWNER = "SoulShadow007"
        const val REPO = "TvAdbManager"
        const val RELEASES_PAGE = "https://github.com/$OWNER/$REPO/releases"
        const val LATEST_URL = "https://api.github.com/repos/$OWNER/$REPO/releases/latest"
        const val USER_AGENT = "TvAdbManager-Android"
        const val CONNECT_TIMEOUT_MS = 10_000
        const val READ_TIMEOUT_MS = 15_000

        /** Должно совпадать с android:authorities провайдера в манифесте. */
        const val AUTHORITY_SUFFIX = ".updates"
    }

    /**
     * Возвращает описание более новой версии или null, если обновляться некуда.
     * Ошибки сети пробрасываются наружу: вызывающая сторона решает, как их показать.
     */
    suspend fun checkForUpdate(currentVersion: String): UpdateInfo? = withContext(Dispatchers.IO) {
        val root = JSONObject(readText(LATEST_URL))
        val tag = root.optString("tag_name").trim()
        val version = normalizeVersion(tag)
        if (version.isBlank() || !isNewer(version, currentVersion)) {
            return@withContext null
        }

        val apk = findApkAsset(root) ?: return@withContext null
        UpdateInfo(
            versionName = version,
            tag = tag,
            notes = root.optString("body").trim(),
            apkUrl = apk.first,
            apkSizeBytes = apk.second,
            pageUrl = root.optString("html_url").ifBlank { RELEASES_PAGE }
        )
    }

    /** Скачивает APK в кэш и отдаёт готовый файл. Прогресс приходит в главном потоке. */
    suspend fun download(info: UpdateInfo, onProgress: (Int) -> Unit): File =
        withContext(Dispatchers.IO) {
            val dir = File(context.cacheDir, "update")
            if (!dir.exists() && !dir.mkdirs()) {
                throw IllegalStateException("Не удалось создать папку для загрузки")
            }
            // Прошлые загрузки не нужны и занимают место.
            dir.listFiles()?.forEach { stale -> if (stale.isFile) stale.delete() }

            val target = File(dir, "TvAdbManager-${info.versionName}.apk")
            val partial = File(dir, "download.part")
            if (partial.exists()) partial.delete()

            val connection = openConnection(info.apkUrl, "application/octet-stream")
            try {
                val code = connection.responseCode
                if (code !in 200..299) {
                    throw IllegalStateException("GitHub вернул HTTP $code при скачивании APK")
                }
                val total = connection.contentLengthLong
                connection.inputStream.use { input ->
                    partial.outputStream().use { output ->
                        val buffer = ByteArray(64 * 1024)
                        var written = 0L
                        var lastPercent = -1
                        while (true) {
                            val read = input.read(buffer)
                            if (read < 0) break
                            output.write(buffer, 0, read)
                            written += read
                            if (total > 0) {
                                val percent = (written * 100 / total).toInt().coerceIn(0, 100)
                                if (percent != lastPercent) {
                                    lastPercent = percent
                                    withContext(Dispatchers.Main.immediate) { onProgress(percent) }
                                }
                            }
                        }
                    }
                }
                if (partial.length() == 0L) {
                    throw IllegalStateException("Скачанный файл пуст")
                }
                if (target.exists()) target.delete()
                if (!partial.renameTo(target)) {
                    partial.copyTo(target, overwrite = true)
                    partial.delete()
                }
                target
            } finally {
                connection.disconnect()
            }
        }

    /** Открывает системный установщик для скачанного APK. */
    fun install(file: File) {
        val authority = context.packageName + AUTHORITY_SUFFIX
        val uri: Uri = FileProvider.getUriForFile(context, authority, file)
        val intent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, "application/vnd.android.package-archive")
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        context.startActivity(intent)
    }

    // ------------------------------------------------------------------ internal

    private fun readText(url: String): String {
        val connection = openConnection(url, "application/vnd.github+json")
        try {
            val code = connection.responseCode
            if (code !in 200..299) {
                throw IllegalStateException("GitHub вернул HTTP $code при проверке обновлений")
            }
            return connection.inputStream.bufferedReader().use { it.readText() }
        } finally {
            connection.disconnect()
        }
    }

    private fun openConnection(url: String, accept: String): HttpURLConnection =
        (URL(url).openConnection() as HttpURLConnection).apply {
            connectTimeout = CONNECT_TIMEOUT_MS
            readTimeout = READ_TIMEOUT_MS
            instanceFollowRedirects = true
            // GitHub отклоняет запросы без User-Agent.
            setRequestProperty("User-Agent", USER_AGENT)
            setRequestProperty("Accept", accept)
        }

    /** Первый ассет с расширением .apk и его размер в байтах. */
    private fun findApkAsset(root: JSONObject): Pair<String, Long>? {
        val assets = root.optJSONArray("assets") ?: return null
        for (index in 0 until assets.length()) {
            val asset = assets.optJSONObject(index) ?: continue
            val name = asset.optString("name")
            if (!name.endsWith(".apk", ignoreCase = true)) continue
            val url = asset.optString("browser_download_url").trim()
            if (url.isBlank()) continue
            return url to asset.optLong("size")
        }
        return null
    }

    private fun normalizeVersion(raw: String): String =
        raw.trim().removePrefix("v").removePrefix("V").trim()

    /** Сравнивает версии по числовым сегментам: 1.10.0 новее 1.9.9, суффиксы игнорируются. */
    internal fun isNewer(candidate: String, current: String): Boolean {
        val left = numericParts(candidate)
        val right = numericParts(current)
        val size = maxOf(left.size, right.size)
        for (index in 0 until size) {
            val a = left.getOrElse(index) { 0 }
            val b = right.getOrElse(index) { 0 }
            if (a != b) return a > b
        }
        return false
    }

    private fun numericParts(version: String): List<Int> =
        version
            .substringBefore('-')
            .substringBefore('+')
            .split('.')
            .map { part -> part.filter { it.isDigit() }.toIntOrNull() ?: 0 }
}
