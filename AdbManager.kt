package com.example.tvadbmanager

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.provider.OpenableColumns
import dadb.AdbKeyPair
import dadb.Dadb
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import java.io.File
import java.net.Inet4Address
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.Socket
import java.util.Locale

data class DeviceStats(
    val model: String,
    val manufacturer: String,
    val androidVersion: String,
    val resolution: String,
    val tempCelsius: String,
    val ramInfo: String,
    val storageInfo: String
)

class AdbManager(private val context: Context) {

    private var dadb: Dadb? = null
    var screenWidth: Int = 1920
        private set
    var screenHeight: Int = 1080
        private set

    val isConnected: Boolean
        get() = dadb != null

    private fun getOrCreateKeyPair(): AdbKeyPair {
        val privateKey = File(context.filesDir, "adbkey")
        val publicKey = File(context.filesDir, "adbkey.pub")
        if (!privateKey.exists() || !publicKey.exists()) {
            AdbKeyPair.generate(privateKey, publicKey)
        }
        return AdbKeyPair.read(privateKey, publicKey)
    }

    suspend fun connect(host: String, port: Int = 5555): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            disconnect()
            val client = Dadb.create(host, port, getOrCreateKeyPair())
            val model = client.shell("getprop ro.product.model").output.trim()
            dadb = client
            fetchScreenResolution()
            model.ifEmpty { host }
        }
    }

    fun disconnect() {
        runCatching { dadb?.close() }
        dadb = null
    }

    suspend fun shell(command: String): String = withContext(Dispatchers.IO) {
        val client = dadb ?: return@withContext "Ошибка: нет подключения к ТВ"
        runCatching {
            client.shell(command).allOutput.trim()
        }.getOrElse { "Ошибка: ${it.message}" }
    }

    // --- Пульт и виртуальная мышь ---

    suspend fun sendKeyEvent(keyCode: Int) {
        shell("input keyevent $keyCode")
    }

    suspend fun sendText(text: String) {
        if (text.isEmpty()) return
        val escaped = text
            .replace("\\", "\\\\")
            .replace("\"", "\\\"")
            .replace(" ", "%s")
            .replace("&", "\\&")
            .replace(";", "\\;")
        shell("input text \"$escaped\"")
    }

    suspend fun sendTap(normalizedX: Float, normalizedY: Float) {
        val x = (normalizedX.coerceIn(0f, 1f) * screenWidth).toInt()
        val y = (normalizedY.coerceIn(0f, 1f) * screenHeight).toInt()
        shell("input tap $x $y")
    }

    suspend fun sendSwipe(x1: Float, y1: Float, x2: Float, y2: Float, durationMs: Int = 180) {
        val sx1 = (x1.coerceIn(0f, 1f) * screenWidth).toInt()
        val sy1 = (y1.coerceIn(0f, 1f) * screenHeight).toInt()
        val sx2 = (x2.coerceIn(0f, 1f) * screenWidth).toInt()
        val sy2 = (y2.coerceIn(0f, 1f) * screenHeight).toInt()
        shell("input swipe $sx1 $sy1 $sx2 $sy2 $durationMs")
    }

    private suspend fun fetchScreenResolution() {
        val out = shell("wm size")
        val regex = Regex("(\\d+)x(\\d+)")
        val matches = regex.findAll(out).toList()
        matches.lastOrNull()?.let {
            screenWidth = it.groupValues[1].toInt()
            screenHeight = it.groupValues[2].toInt()
        }
    }

    // --- Установка APK, лаунчеров и отправка файлов ---

    private fun copyUriToTempFile(uri: Uri, fileName: String): File {
        val tempFile = File(context.cacheDir, fileName)
        context.contentResolver.openInputStream(uri)?.use { input ->
            tempFile.outputStream().use { output -> input.copyTo(output) }
        } ?: error("Не удалось прочитать выбранный файл")
        return tempFile
    }

    private fun resolveFileName(uri: Uri, fallback: String): String {
        context.contentResolver.query(uri, null, null, null, null)?.use { cursor ->
            val idx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
            if (idx >= 0 && cursor.moveToFirst()) {
                return cursor.getString(idx) ?: fallback
            }
        }
        return fallback
    }

    @Suppress("DEPRECATION")
    private fun extractPackageName(apkFile: File): String? {
        return runCatching {
            context.packageManager.getPackageArchiveInfo(apkFile.absolutePath, 0)?.packageName
        }.getOrNull()
    }

    suspend fun installApkFromUri(uri: Uri): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            val client = dadb ?: error("Нет подключения к ТВ")
            val tempFile = copyUriToTempFile(uri, "upload_temp.apk")
            val pkgName = extractPackageName(tempFile)
            try {
                client.install(tempFile)
                if (pkgName != null) "APK установлен: $pkgName" else "APK успешно установлен"
            } finally {
                tempFile.delete()
            }
        }
    }

    suspend fun installAndSetLauncher(
        uri: Uri,
        manualPackageName: String = "",
        disableStockLauncher: Boolean = false
    ): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            val client = dadb ?: error("Нет подключения к ТВ")
            val tempFile = copyUriToTempFile(uri, "launcher_temp.apk")
            val pkgName = manualPackageName.trim().ifEmpty {
                extractPackageName(tempFile)
                    ?: error("Не удалось автоматически определить package name. Введите его вручную.")
            }

            try {
                client.install(tempFile)
            } finally {
                tempFile.delete()
            }

            val resolved = shell("cmd package resolve-activity --brief -c android.intent.category.HOME $pkgName")
            val targetActivity = resolved.lines()
                .map { it.trim() }
                .lastOrNull { it.contains("/") && !it.startsWith("priority=") }
                ?: error("В пакете $pkgName не найдена HOME-активность лаунчера")

            val setResult = shell("cmd package set-home-activity $targetActivity")

            var stockInfo = ""
            if (disableStockLauncher) {
                val stockCandidates = listOf(
                    "com.google.android.tvlauncher",
                    "com.google.android.apps.tv.launcherx",
                    "com.android.tv.launcher"
                )
                for (stock in stockCandidates) {
                    if (stock != pkgName) {
                        val out = shell("pm disable-user --user 0 $stock")
                        if (out.contains("disabled", ignoreCase = true)) {
                            stockInfo += "\nОтключён стоковый: $stock"
                        }
                    }
                }
            }

            shell("am start -a android.intent.action.MAIN -c android.intent.category.HOME")
            "Лаунчер активирован: $targetActivity\n$setResult$stockInfo"
        }
    }

    suspend fun pushFileToTv(uri: Uri, remoteDir: String = "/sdcard/Download"): Result<String> =
        withContext(Dispatchers.IO) {
            runCatching {
                val client = dadb ?: error("Нет подключения к ТВ")
                val fileName = resolveFileName(uri, "file_from_phone.bin")
                val tempFile = copyUriToTempFile(uri, "push_temp.bin")
                try {
                    val remotePath = "$remoteDir/$fileName"
                    client.push(tempFile, remotePath)
                    "Файл отправлен в $remotePath"
                } finally {
                    tempFile.delete()
                }
            }
        }

    // --- Менеджер приложений ---

    suspend fun getInstalledPackages(onlyThirdParty: Boolean = true): List<String> = withContext(Dispatchers.IO) {
        val flag = if (onlyThirdParty) "-3" else ""
        shell("pm list packages $flag")
            .lines()
            .mapNotNull { it.removePrefix("package:").trim().takeIf { pkg -> pkg.isNotEmpty() } }
            .sorted()
    }

    suspend fun launchPackage(packageName: String): String {
        return shell("monkey -p $packageName -c android.intent.category.LAUNCHER 1")
    }

    suspend fun disablePackage(packageName: String): String {
        return shell("pm disable-user --user 0 $packageName")
    }

    // --- Инструменты, скриншот, мониторинг и автосканер ---

    suspend fun takeScreenshot(): Bitmap? = withContext(Dispatchers.IO) {
        val client = dadb ?: return@withContext null
        runCatching {
            val remotePath = "/data/local/tmp/tv_screen.png"
            val localFile = File(context.cacheDir, "tv_screen.png")
            client.shell("screencap -p $remotePath")
            client.pull(localFile, remotePath)
            client.shell("rm -f $remotePath")
            BitmapFactory.decodeFile(localFile.absolutePath)
        }.getOrNull()
    }

    suspend fun getDeviceStats(): DeviceStats = withContext(Dispatchers.IO) {
        val model = shell("getprop ro.product.model").ifEmpty { "Неизвестно" }
        val manufacturer = shell("getprop ro.product.manufacturer").ifEmpty { "" }
        val androidVer = shell("getprop ro.build.version.release").ifEmpty { "?" }

        val rawTemp = shell("cat /sys/class/thermal/thermal_zone0/temp").toIntOrNull()
        val temp = when {
            rawTemp == null -> "Н/Д"
            rawTemp > 1000 -> String.format(Locale.US, "%.1f °C", rawTemp / 1000.0)
            else -> "$rawTemp °C"
        }

        val memLine = shell("cat /proc/meminfo | head -n 3")
        val totalKb = Regex("MemTotal:\\s+(\\d+)").find(memLine)?.groupValues?.get(1)?.toLongOrNull()
        val availKb = Regex("MemAvailable:\\s+(\\d+)").find(memLine)?.groupValues?.get(1)?.toLongOrNull()
        val ram = if (totalKb != null && availKb != null) {
            val usedMb = (totalKb - availKb) / 1024
            val totalMb = totalKb / 1024
            "$usedMb / $totalMb МБ"
        } else {
            "Н/Д"
        }

        val dfLine = shell("df -h /data | tail -n 1").split(Regex("\\s+"))
        val storage = if (dfLine.size >= 4) "Свободно ${dfLine[3]} из ${dfLine[1]}" else "Н/Д"

        DeviceStats(
            model = model,
            manufacturer = manufacturer,
            androidVersion = androidVer,
            resolution = "${screenWidth}x${screenHeight}",
            tempCelsius = temp,
            ramInfo = ram,
            storageInfo = storage
        )
    }

    fun getLocalSubnetPrefix(): String {
        runCatching {
            val interfaces = NetworkInterface.getNetworkInterfaces()
            while (interfaces.hasMoreElements()) {
                val iface = interfaces.nextElement()
                if (iface.isLoopback || !iface.isUp) continue
                val addresses = iface.inetAddresses
                while (addresses.hasMoreElements()) {
                    val addr = addresses.nextElement()
                    if (addr is Inet4Address && !addr.isLoopbackAddress) {
                        val ip = addr.hostAddress ?: continue
                        val parts = ip.split(".")
                        if (parts.size == 4) {
                            return "${parts[0]}.${parts[1]}.${parts[2]}"
                        }
                    }
                }
            }
        }
        return "192.168.1"
    }

    suspend fun scanLocalNetwork(subnetPrefix: String = getLocalSubnetPrefix()): List<String> = coroutineScope {
        (1..254).map { host ->
            async(Dispatchers.IO) {
                val ip = "$subnetPrefix.$host"
                runCatching {
                    Socket().use { socket ->
                        socket.connect(InetSocketAddress(ip, 5555), 160)
                        ip
                    }
                }.getOrNull()
            }
        }.awaitAll().filterNotNull()
    }
}
