package com.example.tvadbmanager

import android.app.Application
import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import android.os.SystemClock
import android.view.Surface
import android.view.TextureView
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

/** Насколько готов инжектор мыши на ТВ. */
enum class MouseState(val title: String) {
    /** Нет подключения — двигать нечего. */
    OFF("Нет связи"),

    /** Кладём dex на ТВ и ждём READY от процесса-инжектора. */
    STARTING("Готовлю курсор…"),

    /** Инжектор работает: ТВ двигает свой системный курсор. */
    LIVE("Курсор на ТВ"),

    /** Инжектор не поднялся — двигаем через `input`, это заметно медленнее. */
    FALLBACK("Медленный режим")
}

/** Строка терминала: отправленная команда или её вывод. */
data class LogLine(val text: String, val isCommand: Boolean)

/** Деструктивное действие, которое надо подтвердить в AlertDialog. */
data class ConfirmRequest(
    val title: String,
    val text: String,
    val confirmLabel: String,
    val onConfirm: () -> Unit
)

/**
 * Всё состояние экрана и вся работа с ТВ.
 * AdbManager живёт здесь (а не в Activity), поэтому соединение переживает поворот экрана,
 * а сокет гарантированно освобождается в [onCleared].
 */
class TvAdbViewModel(application: Application) : AndroidViewModel(application) {

    private companion object {
        const val PREFS = "tv_adb_prefs"
        const val KEY_LAST_IP = "last_ip"
        const val KEY_SENSITIVITY = "sensitivity"
        const val DEFAULT_PORT = 5555
        const val MAX_TERMINAL_LINES = 400

        /**
         * Сколько «щелчков» колеса даёт жест по всей площадке.
         *
         * Три щелчка на полную площадку — это примерно строка-две списка на
         * каждые пару миллиметров хода пальца, как на ноутбуке.
         */
        const val SCROLL_STEP_PER_SCREEN = 3f
    }

    private val prefs = application.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    private val adb = AdbManager(application.applicationContext)

    // ------------------------------------------------------------------ вкладки

    var selectedTab by mutableStateOf(0)
        private set

    fun selectTab(index: Int) {
        selectedTab = index
    }

    // ------------------------------------------------------------ подключение

    var ipInput by mutableStateOf(
        prefs.getString(KEY_LAST_IP, null)?.takeIf { it.isNotBlank() }
            ?: "${adb.localSubnetPrefix()}.100"
    )
        private set

    var statusText by mutableStateOf("Отключено")
        private set

    var connected by mutableStateOf(false)
        private set

    var connecting by mutableStateOf(false)
        private set

    var deviceName by mutableStateOf<String?>(null)
        private set

    var errorMessage by mutableStateOf<String?>(null)
        private set

    /** Номер ошибки: приложение по нему показывает Snackbar, даже если текст повторился. */
    var errorTick by mutableStateOf(0)
        private set

    fun onIpChange(value: String) {
        ipInput = value
    }

    fun clearError() {
        errorMessage = null
    }

    private fun reportMessage(text: String) {
        errorMessage = text.ifBlank { "Неизвестная ошибка" }
        errorTick += 1
    }

    private fun reportError(error: Throwable) {
        reportMessage(error.message?.trim().orEmpty())
    }

    private fun requireConnection(): Boolean {
        if (!connected) {
            reportMessage("Нет подключения к ТВ")
            return false
        }
        return true
    }

    fun connect() {
        if (connecting) return
        val raw = ipInput.trim()
        if (raw.isEmpty()) {
            reportMessage("Введите IP-адрес приставки")
            return
        }
        val host = raw.substringBefore(':').trim()
        val port = raw.substringAfter(':', "").trim().toIntOrNull() ?: DEFAULT_PORT
        if (host.isEmpty()) {
            reportMessage("Некорректный адрес: $raw")
            return
        }
        viewModelScope.launch {
            connecting = true
            statusText = "Подключение к $host:$port…"
            adb.connect(host, port).fold(
                onSuccess = { info ->
                    connected = true
                    val joined = listOf(info.manufacturer, info.model)
                        .filter { it.isNotBlank() }
                        .joinToString(" ")
                    val name = if (joined.isBlank()) info.host else joined
                    deviceName = name
                    statusText = "$name · Android ${info.androidVersion}"
                    prefs.edit().putString(KEY_LAST_IP, raw).apply()
                    // статус ADBKeyboard узнаём только после pm list packages
                    imeChecked = false
                    remoteStatus = null
                    apkStatus = null
                    toolsStatus = null
                    // Если вкладка «Мышь» уже открыта, поток экрана перезапускаем на новом соединении
                    attachedSurface?.let { startVideo(it) }
                    // Мышь поднимаем сразу: курсор нужен на ТВ, а не на телефоне
                    startMouse()
                },
                onFailure = { error ->
                    connected = false
                    deviceName = null
                    statusText = "Не подключено"
                    reportError(error)
                }
            )
            connecting = false
        }
    }

    fun disconnect() {
        stopScreen()
        stopMouse()
        mouseState = MouseState.OFF
        mouseStatus = null
        screenState = ScreenState.IDLE
        screenMessage = null
        adb.disconnect()
        connected = false
        connecting = false
        deviceName = null
        statusText = "Отключено"
        packages.clear()
        adbKeyboardAvailable = false
        imeChecked = false
        screenshot = null
        markerX = null
        markerY = null
        stats = null
    }

    // ---------------------------------------------------------------- пульт

    var textToSend by mutableStateOf("")
        private set

    var textBusy by mutableStateOf(false)
        private set

    var remoteStatus by mutableStateOf<String?>(null)
        private set

    var adbKeyboardAvailable by mutableStateOf(false)
        private set

    /** Проверяли ли ADBKeyboard: до первого pm list packages показывать «не найден» нечестно. */
    var imeChecked by mutableStateOf(false)
        private set

    fun onTextChange(value: String) {
        textToSend = value
    }

    fun refreshImeCheck() {
        if (!requireConnection()) return
        remoteStatus = "Проверяю ADBKeyboard…"
        // AdbManager обновляет флаг ADBKeyboard внутри listPackages(), поэтому перечитываем список
        viewModelScope.launch {
            adb.listPackages(includeSystem).fold(
                onSuccess = { list ->
                    applyPackageList(list)
                    remoteStatus = if (adbKeyboardAvailable) {
                        "ADBKeyboard найден на ТВ"
                    } else {
                        "ADBKeyboard не найден — установите ADBKeyboard.apk на ТВ"
                    }
                },
                onFailure = {
                    remoteStatus = "Не удалось проверить ADBKeyboard"
                    reportError(it)
                }
            )
        }
    }

    fun sendKey(keyCode: Int) {
        if (!requireConnection()) return
        viewModelScope.launch {
            adb.sendKeyEvent(keyCode).onFailure { reportError(it) }
        }
    }

    fun sendTap(normalizedX: Float, normalizedY: Float) {
        if (!requireConnection()) return
        viewModelScope.launch {
            adb.sendTap(
                normalizedX.coerceIn(0f, 1f),
                normalizedY.coerceIn(0f, 1f)
            ).onFailure { reportError(it) }
        }
    }

    fun sendSwipe(normalizedX1: Float, normalizedY1: Float, normalizedX2: Float, normalizedY2: Float) {
        if (!requireConnection()) return
        viewModelScope.launch {
            adb.sendSwipe(
                normalizedX1.coerceIn(0f, 1f),
                normalizedY1.coerceIn(0f, 1f),
                normalizedX2.coerceIn(0f, 1f),
                normalizedY2.coerceIn(0f, 1f),
                durationMs = 80
            ).onFailure { reportError(it) }
        }
    }

    fun sendTextFromField() {
        val value = textToSend
        if (value.isEmpty()) return
        if (!requireConnection()) return
        sendTextInternal(value, clearField = true)
    }

    fun sendClipboardText(text: String) {
        if (text.isEmpty()) {
            reportMessage("Буфер обмена пуст")
            return
        }
        if (!requireConnection()) return
        sendTextInternal(text, clearField = false)
    }

    /** ASCII — обычный input text; не-ASCII (кириллица) — только через ADBKeyboard. */
    private fun sendTextInternal(text: String, clearField: Boolean) {
        val ascii = text.all { it.code < 128 }
        viewModelScope.launch {
            textBusy = true
            val result = if (ascii) adb.sendText(text) else adb.sendTextViaIme(text)
            result.fold(
                onSuccess = {
                    remoteStatus = if (ascii) {
                        "Текст отправлен на ТВ"
                    } else {
                        "Текст отправлен через ADBKeyboard"
                    }
                    if (clearField) textToSend = ""
                },
                onFailure = {
                    remoteStatus = "Не удалось отправить текст"
                    reportError(it)
                }
            )
            textBusy = false
        }
    }

    // ------------------------------------------------------------ приложения

    val packages = mutableStateListOf<AppEntry>()

    var packageQuery by mutableStateOf("")
        private set

    var includeSystem by mutableStateOf(false)
        private set

    var packagesLoading by mutableStateOf(false)
        private set

    var busyPackage by mutableStateOf<String?>(null)
        private set

    var apkStatus by mutableStateOf<String?>(null)
        private set

    fun onPackageQueryChange(value: String) {
        packageQuery = value
    }

    fun filteredPackages(): List<AppEntry> {
        val query = packageQuery.trim()
        return if (query.isEmpty()) {
            packages.toList()
        } else {
            packages.filter { it.packageName.contains(query, ignoreCase = true) }
        }
    }

    fun toggleIncludeSystem() {
        includeSystem = !includeSystem
        loadPackages()
    }

    private fun applyPackageList(list: List<AppEntry>) {
        packages.clear()
        packages.addAll(list)
        // hasAdbKeyboardIme() опирается на последний pm list packages внутри listPackages()
        adbKeyboardAvailable = adb.hasAdbKeyboardIme()
        imeChecked = true
    }

    fun loadPackages() {
        if (!requireConnection()) return
        viewModelScope.launch {
            packagesLoading = true
            adb.listPackages(includeSystem).fold(
                onSuccess = { list -> applyPackageList(list) },
                onFailure = { reportError(it) }
            )
            packagesLoading = false
        }
    }

    fun launchApp(packageName: String) {
        if (!requireConnection()) return
        viewModelScope.launch {
            busyPackage = packageName
            adb.launchApp(packageName).fold(
                onSuccess = { apkStatus = "Запущено: $packageName" },
                onFailure = {
                    apkStatus = "Не удалось запустить $packageName"
                    reportError(it)
                }
            )
            busyPackage = null
        }
    }

    fun requestToggleEnabled(entry: AppEntry) {
        if (entry.disabled) {
            // разморозка: pm enable
            setPackageEnabled(entry.packageName, true)
        } else if (entry.system) {
            confirmRequest = ConfirmRequest(
                title = "Заморозить системное приложение?",
                text = "${entry.packageName}\n\nЭто системный пакет. Заморозка может нарушить работу ТВ " +
                    "(например, лаунчера). Приложение можно разморозить этой же кнопкой.",
                confirmLabel = "Заморозить",
                onConfirm = { setPackageEnabled(entry.packageName, false) }
            )
        } else {
            setPackageEnabled(entry.packageName, false)
        }
    }

    fun setPackageEnabled(packageName: String, enabled: Boolean) {
        if (!requireConnection()) return
        viewModelScope.launch {
            busyPackage = packageName
            adb.setEnabled(packageName, enabled).fold(
                onSuccess = {
                    apkStatus = if (enabled) "Разморожено: $packageName" else "Заморожено: $packageName"
                    // перечитываем список, чтобы флаг disabled обновился
                    loadPackages()
                },
                onFailure = {
                    apkStatus = "Не удалось изменить состояние: $packageName"
                    reportError(it)
                }
            )
            busyPackage = null
        }
    }

    fun requestUninstall(entry: AppEntry) {
        confirmRequest = ConfirmRequest(
            title = "Удалить приложение?",
            text = "${entry.packageName}\n\nПриложение будет удалено с ТВ. Продолжить?",
            confirmLabel = "Удалить",
            onConfirm = { uninstall(entry.packageName) }
        )
    }

    private fun uninstall(packageName: String) {
        if (!requireConnection()) return
        viewModelScope.launch {
            busyPackage = packageName
            adb.uninstall(packageName).fold(
                onSuccess = {
                    apkStatus = "Удалено: $packageName"
                    loadPackages()
                },
                onFailure = {
                    apkStatus = "Не удалось удалить: $packageName"
                    reportError(it)
                }
            )
            busyPackage = null
        }
    }

    // ------------------------------------------------------------- APK/лаунчер

    var installBusy by mutableStateOf(false)
        private set

    var launcherBusy by mutableStateOf(false)
        private set

    var launcherPackage by mutableStateOf("")
        private set

    var freezeStockLauncher by mutableStateOf(false)
        private set

    fun onLauncherPackageChange(value: String) {
        launcherPackage = value
    }

    fun onFreezeStockLauncherChange(value: Boolean) {
        freezeStockLauncher = value
    }

    fun installApk(uri: Uri) {
        if (!requireConnection()) return
        viewModelScope.launch {
            installBusy = true
            apkStatus = "Установка APK на ТВ…"
            adb.installApk(uri).fold(
                onSuccess = {
                    apkStatus = it
                    loadPackages()
                },
                onFailure = {
                    apkStatus = "Ошибка установки: ${it.message ?: "неизвестная ошибка"}"
                    reportError(it)
                }
            )
            installBusy = false
        }
    }

    fun installLauncher(uri: Uri) {
        if (!requireConnection()) return
        if (freezeStockLauncher) {
            confirmRequest = ConfirmRequest(
                title = "Заморозить стоковый лаунчер?",
                text = "Новый лаунчер будет установлен и назначен главным экраном, " +
                    "а стоковый лаунчер ТВ — заморожен.\n\nПродолжить?",
                confirmLabel = "Продолжить",
                onConfirm = { runInstallLauncher(uri) }
            )
        } else {
            runInstallLauncher(uri)
        }
    }

    private fun runInstallLauncher(uri: Uri) {
        viewModelScope.launch {
            launcherBusy = true
            apkStatus = "Установка лаунчера на ТВ…"
            adb.installAndSetLauncher(
                uri = uri,
                manualPackageName = launcherPackage.trim(),
                freezeStockLauncher = freezeStockLauncher
            ).fold(
                onSuccess = {
                    apkStatus = it
                    loadPackages()
                },
                onFailure = {
                    apkStatus = "Ошибка установки лаунчера: ${it.message ?: "неизвестная ошибка"}"
                    reportError(it)
                }
            )
            launcherBusy = false
        }
    }

    // ----------------------------------------------------------- обновления

    private val updates = UpdateManager(application.applicationContext)

    /** Версия, зашитая в APK при сборке: CI берёт её из тега vX.Y.Z. */
    val currentVersion: String = BuildConfig.VERSION_NAME

    var updateInfo by mutableStateOf<UpdateInfo?>(null)
        private set

    var updateChecking by mutableStateOf(false)
        private set

    var updateDownloading by mutableStateOf(false)
        private set

    var updateProgress by mutableStateOf(0)
        private set

    var updateMessage by mutableStateOf<String?>(null)
        private set

    init {
        // Тихая проверка на старте: если сети нет — просто ничего не показываем.
        checkForUpdates(manual = false)
    }

    fun checkForUpdates(manual: Boolean = true) {
        if (updateChecking || updateDownloading) return
        viewModelScope.launch {
            updateChecking = true
            if (manual) updateMessage = "Проверяем обновления…"
            try {
                val info = updates.checkForUpdate(currentVersion)
                updateInfo = info
                updateMessage = when {
                    info != null -> "Доступна версия ${info.versionName}"
                    manual -> "Установлена последняя версия"
                    else -> null
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                if (manual) {
                    updateMessage = "Не удалось проверить: ${error.message ?: "нет сети"}"
                }
            } finally {
                updateChecking = false
            }
        }
    }

    fun downloadAndInstallUpdate() {
        val info = updateInfo ?: return
        if (updateDownloading) return
        viewModelScope.launch {
            updateDownloading = true
            updateProgress = 0
            updateMessage = "Скачиваем ${info.versionName}…"
            try {
                val file = updates.download(info) { percent -> updateProgress = percent }
                updateMessage = "Открываем установщик…"
                updates.install(file)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                updateMessage = "Не удалось скачать: ${error.message ?: "неизвестная ошибка"}"
            } finally {
                updateDownloading = false
            }
        }
    }

    // -------------------------------------------------------------- терминал

    val terminalLines = mutableStateListOf<LogLine>(
        LogLine("ADB Shell готов. Выберите пресет или введите команду.", false)
    )

    var shellInput by mutableStateOf("")
        private set

    var shellBusy by mutableStateOf(false)
        private set

    fun onShellInputChange(value: String) {
        shellInput = value
    }

    fun clearTerminal() {
        terminalLines.clear()
    }

    fun terminalText(): String = terminalLines.joinToString("\n") { it.text }

    fun runShellInput() {
        val command = shellInput
        shellInput = ""
        runShell(command)
    }

    fun runShell(command: String) {
        val cmd = command.trim()
        if (cmd.isEmpty()) return
        if (!requireConnection()) return
        viewModelScope.launch {
            shellBusy = true
            terminalLines.add(LogLine("${'$'} $cmd", true))
            val result = adb.shell(cmd)
            val output = result.output.ifBlank {
                if (result.ok) "(пустой вывод)" else "exit code ${result.exitCode}"
            }
            terminalLines.add(LogLine(output, false))
            trimTerminal()
            shellBusy = false
        }
    }

    private fun trimTerminal() {
        if (terminalLines.size <= MAX_TERMINAL_LINES) return
        val extra = terminalLines.size - MAX_TERMINAL_LINES
        repeat(extra) {
            if (terminalLines.isNotEmpty()) terminalLines.removeAt(0)
        }
    }

    // ------------------------------------------------------------ инструменты

    var scanBusy by mutableStateOf(false)
        private set

    var scanDone by mutableStateOf(0)
        private set

    var scanTotal by mutableStateOf(254)
        private set

    val foundIps = mutableStateListOf<String>()

    var stats by mutableStateOf<DeviceStats?>(null)
        private set

    var statsBusy by mutableStateOf(false)
        private set

    var screenshot by mutableStateOf<Bitmap?>(null)
        private set

    var screenshotBusy by mutableStateOf(false)
        private set

    var markerX by mutableStateOf<Float?>(null)
        private set

    var markerY by mutableStateOf<Float?>(null)
        private set

    var toolsStatus by mutableStateOf<String?>(null)
        private set

    var pushBusy by mutableStateOf(false)
        private set

    var rebootBusy by mutableStateOf(false)
        private set

    fun useFoundIp(ip: String) {
        ipInput = "$ip:$DEFAULT_PORT"
        statusText = "Выбран $ip — нажмите «Подключиться»"
    }

    fun scanNetwork() {
        if (scanBusy) return
        viewModelScope.launch {
            scanBusy = true
            foundIps.clear()
            scanDone = 0
            scanTotal = 254
            toolsStatus = "Сканирую ${adb.localSubnetPrefix()}.1–254 (порт $DEFAULT_PORT)…"
            try {
                val found = adb.scanNetwork { done, total ->
                    scanDone = done
                    scanTotal = total
                }
                foundIps.clear()
                foundIps.addAll(found)
                toolsStatus = if (found.isEmpty()) {
                    "Устройств с ADB не найдено"
                } else {
                    "Найдено устройств: ${found.size}"
                }
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (error: Exception) {
                toolsStatus = "Сканирование прервано"
                reportError(error)
            } finally {
                scanBusy = false
            }
        }
    }

    fun loadStats() {
        if (!requireConnection()) return
        viewModelScope.launch {
            statsBusy = true
            toolsStatus = "Читаю параметры устройства…"
            try {
                stats = adb.getDeviceStats()
                toolsStatus = null
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (error: Exception) {
                reportError(error)
            } finally {
                statsBusy = false
            }
        }
    }

    fun takeScreenshot() {
        if (!requireConnection()) return
        viewModelScope.launch {
            screenshotBusy = true
            adb.takeScreenshot().fold(
                onSuccess = { bitmap ->
                    screenshot = bitmap
                    markerX = null
                    markerY = null
                    toolsStatus = "Скриншот обновлён"
                },
                onFailure = { reportError(it) }
            )
            screenshotBusy = false
        }
    }

    /** Тап по скриншоту: маркер рисуем сразу (оптимистично), сам скриншот — только по кнопке. */
    fun tapOnScreenshot(normalizedX: Float, normalizedY: Float) {
        val x = normalizedX.coerceIn(0f, 1f)
        val y = normalizedY.coerceIn(0f, 1f)
        markerX = x
        markerY = y
        if (!requireConnection()) return
        viewModelScope.launch {
            adb.sendTap(x, y).onFailure { reportError(it) }
        }
    }

    fun pushFile(uri: Uri) {
        if (!requireConnection()) return
        viewModelScope.launch {
            pushBusy = true
            toolsStatus = "Отправка файла на ТВ…"
            adb.pushFile(uri).fold(
                onSuccess = { toolsStatus = it },
                onFailure = {
                    toolsStatus = "Ошибка отправки: ${it.message ?: "неизвестная ошибка"}"
                    reportError(it)
                }
            )
            pushBusy = false
        }
    }

    fun requestReboot(mode: String) {
        val target = when (mode) {
            "recovery" -> "Recovery"
            "bootloader" -> "Bootloader"
            else -> "обычную перезагрузку"
        }
        confirmRequest = ConfirmRequest(
            title = "Перезагрузить ТВ?",
            text = "Приставка выполнит $target. Соединение с ней будет потеряно.",
            confirmLabel = "Перезагрузить",
            onConfirm = { reboot(mode) }
        )
    }

    private fun reboot(mode: String) {
        if (!requireConnection()) return
        viewModelScope.launch {
            rebootBusy = true
            val command = if (mode.isBlank()) "reboot" else "reboot $mode"
            val result = adb.shell(command)
            toolsStatus = if (result.ok) {
                "Отправлено: $command"
            } else {
                "Отправлено: $command (${result.output.take(120)})"
            }
            // после reboot связь обрывается в любом случае
            stopMouse()
            mouseState = MouseState.OFF
            mouseStatus = null
            adb.disconnect()
            connected = false
            deviceName = null
            statusText = "Перезагрузка: соединение потеряно"
            packages.clear()
            rebootBusy = false
        }
    }

    // ------------------------------------------------------------ мышь и экран

    var mouseState by mutableStateOf(MouseState.OFF)
        private set

    /** Пояснение к состоянию мыши: причина отказа или разрешение экрана ТВ. */
    var mouseStatus by mutableStateOf<String?>(null)
        private set

    /** Чувствительность тачпада: 1.6 — палец через всю площадку ≈ полтора экрана ТВ. */
    var sensitivity by mutableStateOf(prefs.getFloat(KEY_SENSITIVITY, 1.6f))
        private set

    fun updateSensitivity(value: Float) {
        sensitivity = value.coerceIn(0.5f, 3.5f)
        prefs.edit().putFloat(KEY_SENSITIVITY, sensitivity).apply()
    }

    private var mouseInjector: MouseInjector? = null

    /** Где сейчас указатель на экране ТВ, в долях экрана: по этому рисуется курсор. */
    var cursorX by mutableStateOf(0.5f)
        private set

    var cursorY by mutableStateOf(0.5f)
        private set

    private var cursorSentAt = 0L

    /** Позиция для запасного режима: `input mouse` принимает абсолютные координаты. */
    private var fallbackX = 0.5f
    private var fallbackY = 0.5f
    private var fallbackSentAt = 0L
    private var scrollAccum = 0f

    var screenState by mutableStateOf(ScreenState.IDLE)
        private set

    var screenMessage by mutableStateOf<String?>(null)
        private set

    var videoWidth by mutableStateOf(0)
        private set

    var videoHeight by mutableStateOf(0)
        private set

    /** Кадр покадрового режима: нужен, когда screenrecord на прошивке недоступен. */
    var fallbackFrame by mutableStateOf<Bitmap?>(null)
        private set

    /** Счётчик кликов: по нему на трансляции вспыхивает кольцо вокруг курсора. */
    var clickTick by mutableStateOf(0)
        private set

    private var stream: ScreenStream? = null
    private var poller: FramePoller? = null
    private var attachedSurface: Surface? = null
    private var attachedOwner: TextureView? = null

    /**
     * Вызывается из слушателя TextureView, когда поверхность готова.
     *
     * Владелец важен: экран показывают две вкладки, и при переключении старая
     * вьюха уходит уже после того, как новая заняла поверхность. Без этой
     * проверки она гасила бы только что запущенный поток.
     */
    fun attachScreen(surface: Surface, owner: TextureView) {
        if (attachedOwner === owner && attachedSurface === surface) return
        releaseAttached()
        attachedOwner = owner
        attachedSurface = surface
        if (!connected) {
            screenState = ScreenState.IDLE
            screenMessage = "Подключитесь к ТВ"
            return
        }
        startVideo(surface)
    }

    /** Полное освобождение: вызывается, когда вкладка с трансляцией ушла с экрана. */
    fun detachScreen(owner: TextureView) {
        if (attachedOwner !== owner) return
        releaseAttached()
    }

    /** Освобождение без владельца: используется при уничтожении ViewModel. */
    fun detachScreen() {
        releaseAttached()
    }

    private fun releaseAttached() {
        stopScreen()
        attachedSurface?.release()
        attachedSurface = null
        attachedOwner = null
        fallbackFrame = null
        screenState = ScreenState.IDLE
        screenMessage = null
    }

    private fun stopScreen() {
        stream?.stop()
        stream = null
        poller?.stop()
        poller = null
        fallbackFrame = null
    }

    fun restartScreen() {
        val surface = attachedSurface
        if (surface == null) {
            screenState = ScreenState.ERROR
            screenMessage = "Нет поверхности для вывода"
            return
        }
        startVideo(surface)
    }

    private fun startVideo(surface: Surface) {
        stopScreen()
        screenState = ScreenState.STARTING
        screenMessage = null

        val created = ScreenStream(adb, viewModelScope)
        created.onState = { state, message ->
            if (state == ScreenState.ERROR) {
                // Чёрный экран вместо картинки недопустим — уходим в покадровый режим.
                viewModelScope.launch { startPolling(message) }
            } else {
                screenState = state
                if (message != null) screenMessage = message
            }
        }
        created.onVideoSize = { width, height ->
            videoWidth = width
            videoHeight = height
        }
        stream = created
        created.start(surface)
    }

    private fun startPolling(reason: String?) {
        if (poller != null) return
        stream?.stop()
        stream = null
        screenState = ScreenState.FALLBACK
        screenMessage = reason ?: "Покадровый режим"
        val created = FramePoller(adb, viewModelScope)
        poller = created
        created.start(
            intervalMs = 400L,
            onFrame = { frame -> fallbackFrame = frame },
            onError = { error -> screenMessage = error.message ?: "Кадр не получен" }
        )
    }

    /**
     * Поднимает инжектор мыши на ТВ.
     *
     * Если он почему-то не запустился, вкладка не ломается: переходим на `input`,
     * который умеет то же самое, только заметно медленнее.
     */
    private fun startMouse() {
        stopMouse()
        mouseState = MouseState.STARTING
        mouseStatus = null
        // Инжектор стартует с центра экрана — курсор сразу показываем там же
        cursorX = 0.5f
        cursorY = 0.5f
        viewModelScope.launch {
            adb.startMouseInjector(onCursor = ::onInjectorCursor).fold(
                onSuccess = { injector ->
                    mouseInjector = injector
                    mouseState = MouseState.LIVE
                    mouseStatus = "ТВ ${injector.screenWidth}×${injector.screenHeight}"
                },
                onFailure = { error ->
                    mouseState = MouseState.FALLBACK
                    mouseStatus = error.message?.trim()
                        ?.takeIf { it.isNotBlank() }
                        ?: "Инжектор не запустился, шлю через input"
                }
            )
        }
    }

    /**
     * Позиция указателя с ТВ.
     *
     * Приходит из потока чтения инжектора, то есть не с главного потока:
     * писать в состояние Compose из другого потока можно, но лишние кадры
     * (до 125 событий в секунду) всё равно не нужны — ограничиваем 60 в секунду.
     */
    private fun onInjectorCursor(x: Int, y: Int) {
        val injector = mouseInjector ?: return
        val now = SystemClock.elapsedRealtime()
        if (now - cursorSentAt < 16L) return
        cursorSentAt = now
        cursorX = (x.toFloat() / injector.screenWidth).coerceIn(0f, 1f)
        cursorY = (y.toFloat() / injector.screenHeight).coerceIn(0f, 1f)
    }

    private fun stopMouse() {
        mouseInjector?.close()
        mouseInjector = null
        fallbackX = 0.5f
        fallbackY = 0.5f
        cursorX = 0.5f
        cursorY = 0.5f
        scrollAccum = 0f
    }

    // ---------------------------------------------------------------- тачпад

    /** Движение пальца по площадке: dx/dy — доля её ширины и высоты. */
    fun touchpadMove(dxFrac: Float, dyFrac: Float) {
        val injector = mouseInjector
        if (injector != null) {
            // В пиксели экрана ТВ: тачпад и телевизор живут в разных масштабах
            injector.move(
                dxFrac * injector.screenWidth * sensitivity,
                dyFrac * injector.screenHeight * sensitivity
            )
            return
        }
        if (mouseState != MouseState.FALLBACK) return
        fallbackX = (fallbackX + dxFrac * sensitivity).coerceIn(0f, 1f)
        fallbackY = (fallbackY + dyFrac * sensitivity).coerceIn(0f, 1f)
        cursorX = fallbackX
        cursorY = fallbackY
        // `input` — отдельный процесс на ТВ, поэтому чаще 10 раз в секунду не шлём
        val now = SystemClock.elapsedRealtime()
        if (now - fallbackSentAt < 100L) return
        fallbackSentAt = now
        val x = (fallbackX * adb.screenWidth).toInt()
        val y = (fallbackY * adb.screenHeight).toInt()
        viewModelScope.launch { adb.sendMouseHover(x, y) }
    }

    /** Досылает остаток накопленного движения — вызывается, когда палец оторвался. */
    fun touchpadSettle() {
        mouseInjector?.flush()
    }

    /** Клик в текущей точке указателя: палец тапнул по площадке. */
    fun touchpadClick() {
        clickTick += 1
        if (!requireConnection()) return
        val injector = mouseInjector
        if (injector != null) {
            injector.click()
            return
        }
        // Инжектор ещё поднимается: абсолютный тап по центру был бы ложным кликом
        if (mouseState != MouseState.FALLBACK) return
        val x = fallbackX
        val y = fallbackY
        viewModelScope.launch { adb.sendTap(x, y).onFailure { reportError(it) } }
    }

    /** Палец задержался на площадке — берём кнопку мыши, чтобы тащить объект. */
    fun touchpadPress() {
        clickTick += 1
        mouseInjector?.press()
    }

    fun touchpadRelease() {
        mouseInjector?.release()
    }

    /**
     * Сдвиг двумя пальцами.
     *
     * С инжектором это настоящее колесо мыши: список едет на столько, на сколько
     * крутнули, и прямо во время жеста. Раньше накопленный сдвиг превращался в
     * один свайп по отрыву пальца — отсюда и ощущение «прыжков».
     */
    fun touchpadScroll(dyFrac: Float) {
        val injector = mouseInjector
        if (injector != null) {
            // Палец вверх (dy < 0) — содержимое вниз, как на ноутбуке
            injector.scroll(dyFrac * SCROLL_STEP_PER_SCREEN * sensitivity)
            return
        }
        scrollAccum = (scrollAccum + dyFrac).coerceIn(-0.6f, 0.6f)
    }

    fun touchpadScrollEnd() {
        val accum = scrollAccum
        scrollAccum = 0f
        if (accum == 0f) return
        if (!requireConnection()) return
        // Свайп туда же, куда ушли пальцы: палец вверх — содержимое листается вниз
        val from = (0.5f - accum / 2f).coerceIn(0.05f, 0.95f)
        val to = (0.5f + accum / 2f).coerceIn(0.05f, 0.95f)
        viewModelScope.launch {
            adb.sendSwipe(0.5f, from, 0.5f, to, durationMs = 200).onFailure { reportError(it) }
        }
    }

    /** Прокрутка кнопками — когда двух пальцев не хочется. */
    fun scrollContent(down: Boolean) {
        if (!requireConnection()) return
        viewModelScope.launch {
            val result = if (down) {
                // «Вниз» по содержимому = палец идёт вверх, как на тачскрине
                adb.sendSwipe(0.5f, 0.72f, 0.5f, 0.28f, durationMs = 240)
            } else {
                adb.sendSwipe(0.5f, 0.28f, 0.5f, 0.72f, durationMs = 240)
            }
            result.onFailure { reportError(it) }
        }
    }

    // ------------------------------------------------------------- диалоги

    var confirmRequest by mutableStateOf<ConfirmRequest?>(null)
        private set

    fun dismissConfirm() {
        confirmRequest = null
    }

    fun confirmAction() {
        val action = confirmRequest?.onConfirm
        confirmRequest = null
        action?.invoke()
    }

    // ------------------------------------------------------------- жизненный цикл

    override fun onCleared() {
        detachScreen()
        // Сначала отпускаем инжектор: он держит exec-поток на ТВ
        stopMouse()
        adb.close()
        super.onCleared()
    }
}
