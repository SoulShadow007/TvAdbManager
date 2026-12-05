package com.example.tvadbmanager

import android.app.Application
import android.content.Context
import android.net.Uri
import android.os.SystemClock
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.util.Locale

/** Насколько готов инжектор мыши на ТВ. */
enum class MouseState(val title: String) {
    /** Нет подключения — двигать нечего. */
    OFF("Нет связи"),

    /** Кладём dex на ТВ и ждём READY от процесса-инжектора. */
    STARTING("Готовлю курсор…"),

    /** Инжектор работает: ТВ двигает свой системный курсор. */
    LIVE("Курсор на ТВ"),

    /** Сокет к ТВ умер: переподключаемся, инжектор поднимем на новом. */
    LOST("Связь с ТВ потеряна"),

    /** Инжектор не поднялся: без него указателя на ТВ не будет. */
    ERROR("Инжектор не запустился")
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

        /** Делать ли ShadowDeck главным экраном сразу после установки (по умолчанию — да). */
        const val KEY_MAKE_HOME = "make_home_after_install"

        const val NO_BUNDLED_LAUNCHER = "В этой сборке нет вшитого лаунчера"
        const val NEED_CONNECTION_SHADOWDECK = "Подключитесь к ТВ"
        const val DEFAULT_PORT = 5555
        const val MAX_TERMINAL_LINES = 400

        /**
         * Сколько «щелчков» колеса даёт жест по всей площадке.
         *
         * Три щелчка на полную площадку — это примерно строка-две списка на
         * каждые пару миллиметров хода пальца, как на ноутбуке.
         */
        const val SCROLL_STEP_PER_SCREEN = 3f

        /** Сколько раз пробуем поднять инжектор, прежде чем показать ошибку. */
        const val MOUSE_START_ATTEMPTS = 3

        /** Пауза между попытками: ТВ успевает отпустить старый exec-поток. */
        const val MOUSE_RETRY_DELAY_MS = 900L

        /** Не чаще раза в пять секунд пробуем поднять мышь по касанию тачпада. */
        const val MOUSE_ATTEMPT_COOLDOWN_MS = 5000L

        /** Пауза перед перезапуском умершего на ходу инжектора. */
        const val MOUSE_RESTART_DELAY_MS = 700L

        /**
         * Как часто проверяем, что сокет ещё живой.
         *
         * Проверка идёт по тому же каналу, что и мышь, поэтому она же не даёт
         * Wi-Fi уснуть и заодно ловит обрыв до первого нажатия на пульт.
         */
        const val WATCHDOG_INTERVAL_MS = 4000L
    }

    private val prefs = application.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    private val adb = AdbManager(application.applicationContext)

    init {
        // Мёртвый сокет dadb иначе так и остался бы «подключённым»: пульт и мышь
        // продолжали бы падать с «Connection lost while writing to device»
        adb.onLinkLost = { reason ->
            if (connected) {
                statusText = "Связь с ТВ прервалась — переподключаюсь…"
                if (mouseState == MouseState.LIVE) {
                    mouseState = MouseState.LOST
                    mouseStatus = reason
                }
            }
        }
        // Инжектор мыши жил на старом сокете: на новом его нужно поднять заново
        adb.onLinkRestored = {
            if (connected) {
                statusText = "${deviceName ?: "ТВ"} · связь восстановлена"
                restartMouse()
            }
        }
    }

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

    private var lastMessage = ""
    private var lastMessageAt = 0L

    private fun reportMessage(text: String) {
        val message = text.ifBlank { "Неизвестная ошибка" }
        // Одинаковые ошибки сыпались бы на каждое нажатие пульта: одну и ту же
        // строку показываем не чаще, чем раз в две секунды
        val now = SystemClock.elapsedRealtime()
        if (message == lastMessage && now - lastMessageAt < 2000L) return
        lastMessage = message
        lastMessageAt = now
        errorMessage = message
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
                    // Мышь поднимаем сразу: указатель нужен на ТВ, а не на телефоне
                    restartMouse()
                    // Сторож проверяет сокет, пока приложение открыто
                    startWatchdog()
                    // Версию ShadowDeck на ТВ видно только после подключения
                    refreshShadowDeck()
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
        stopMouse()
        stopWatchdog()
        mouseState = MouseState.OFF
        mouseStatus = null
        mouseMode = ""
        mouseDiagnostics = ""
        adb.disconnect()
        connected = false
        connecting = false
        deviceName = null
        statusText = "Отключено"
        packages.clear()
        adbKeyboardAvailable = false
        imeChecked = false
        stats = null
        shadowDeckInstalled = null
        shadowDeckStatus = if (shadowDeckBundled == null) {
            NO_BUNDLED_LAUNCHER
        } else {
            "Подключитесь к ТВ, чтобы увидеть установленную версию ShadowDeck"
        }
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

    // ------------------------------------------------------------- ShadowDeck
    //
    // Лаунчер вшит в сборку: assets/shadowdeck.apk. Его версию знает телефон,
    // установленную — ТВ (dumpsys package). Сравнение версий делаем здесь, чтобы
    // UI не пришлось самому разбираться, почему установка не понижает версию.

    init {
        // Состояние нужно ещё до подключения: по вшитой версии UI решает,
        // показывать ли кнопку установки вообще.
        viewModelScope.launch { readShadowDeckState() }
    }

    /** Версия вшитого в сборку ShadowDeck; null — сборка без APK. */
    var shadowDeckBundled by mutableStateOf<String?>(null)
        private set

    /** Версия ShadowDeck на ТВ; null — не установлен либо ещё не прочитан. */
    var shadowDeckInstalled by mutableStateOf<String?>(null)
        private set

    /** Человеческий статус: что на ТВ, что в сборке, чем это грозит. */
    var shadowDeckStatus by mutableStateOf("")
        private set

    /**
     * Делать ShadowDeck главным экраном сразу после установки.
     *
     * `val` + явный сеттер: имя `setMakeHomeAfterInstall` закреплено контрактом,
     * а неявный сеттер `var` дал бы тот же JVM-слот и конфликт объявлений.
     */
    val makeHomeAfterInstall: Boolean
        get() = makeHomeState

    private var makeHomeState by mutableStateOf(prefs.getBoolean(KEY_MAKE_HOME, true))

    fun setMakeHomeAfterInstall(value: Boolean) {
        makeHomeState = value
        prefs.edit().putBoolean(KEY_MAKE_HOME, value).apply()
    }

    fun installShadowDeck() {
        if (launcherBusy) return
        viewModelScope.launch {
            val bundled = adb.bundledLauncherInfo()
            shadowDeckBundled = bundled?.title
            if (bundled == null) {
                shadowDeckStatus = NO_BUNDLED_LAUNCHER
                reportMessage(shadowDeckStatus)
                return@launch
            }
            if (!connected) {
                shadowDeckStatus = NEED_CONNECTION_SHADOWDECK
                reportMessage(shadowDeckStatus)
                return@launch
            }
            launcherBusy = true
            shadowDeckStatus = "Установка ShadowDeck ${bundled.title}…"
            adb.installBundledLauncher(
                makeHome = makeHomeAfterInstall,
                freezeStock = freezeStockLauncher
            ).fold(
                onSuccess = {
                    shadowDeckStatus = it
                    loadPackages()
                },
                onFailure = {
                    shadowDeckStatus = "Не удалось установить ShadowDeck: " +
                        (it.message ?: "неизвестная ошибка")
                    reportError(it)
                }
            )
            readShadowDeckState(keepStatus = true)
            launcherBusy = false
        }
    }

    fun makeShadowDeckHome() {
        if (launcherBusy) return
        if (!connected) {
            shadowDeckStatus = NEED_CONNECTION_SHADOWDECK
            reportMessage(shadowDeckStatus)
            return
        }
        viewModelScope.launch {
            launcherBusy = true
            adb.makeShadowDeckHome().fold(
                onSuccess = { shadowDeckStatus = it },
                onFailure = {
                    shadowDeckStatus = "Не удалось назначить главный экран: " +
                        (it.message ?: "неизвестная ошибка")
                    reportError(it)
                }
            )
            readShadowDeckState(keepStatus = true)
            launcherBusy = false
        }
    }

    fun restoreStockLauncher() {
        if (launcherBusy) return
        if (!connected) {
            shadowDeckStatus = NEED_CONNECTION_SHADOWDECK
            reportMessage(shadowDeckStatus)
            return
        }
        viewModelScope.launch {
            launcherBusy = true
            adb.restoreStockLauncher().fold(
                onSuccess = { shadowDeckStatus = it },
                onFailure = {
                    shadowDeckStatus = "Не удалось вернуть стоковый лаунчер: " +
                        (it.message ?: "неизвестная ошибка")
                    reportError(it)
                }
            )
            readShadowDeckState(keepStatus = true)
            launcherBusy = false
        }
    }

    fun checkShadowDeckUpdate() {
        if (launcherBusy) return
        viewModelScope.launch {
            val bundled = adb.bundledLauncherInfo()
            shadowDeckBundled = bundled?.title
            if (bundled == null) {
                shadowDeckStatus = NO_BUNDLED_LAUNCHER
                reportMessage(shadowDeckStatus)
                return@launch
            }
            if (!connected) {
                shadowDeckStatus = NEED_CONNECTION_SHADOWDECK
                reportMessage(shadowDeckStatus)
                return@launch
            }
            launcherBusy = true
            adb.checkShadowDeckUpdate().fold(
                onSuccess = { shadowDeckStatus = it },
                onFailure = {
                    shadowDeckStatus = "Не удалось проверить версию: " +
                        (it.message ?: "неизвестная ошибка")
                    reportError(it)
                }
            )
            readShadowDeckState(keepStatus = true)
            launcherBusy = false
        }
    }

    private fun refreshShadowDeck() {
        viewModelScope.launch { readShadowDeckState() }
    }

    /**
     * Перечитать вшитую и установленную версии.
     *
     * @param keepStatus не затирать статус, который только что выставила операция
     */
    private suspend fun readShadowDeckState(keepStatus: Boolean = false) {
        val bundled = adb.bundledLauncherInfo()
        shadowDeckBundled = bundled?.title
        if (bundled == null) {
            shadowDeckInstalled = null
            if (!keepStatus) shadowDeckStatus = NO_BUNDLED_LAUNCHER
            return
        }
        if (!connected) {
            shadowDeckInstalled = null
            if (!keepStatus) {
                shadowDeckStatus = "Подключитесь к ТВ, чтобы увидеть установленную версию ShadowDeck"
            }
            return
        }
        val installed = adb.installedLauncherInfo()
        shadowDeckInstalled = installed?.title
        if (keepStatus) return
        shadowDeckStatus = when {
            installed == null ->
                "ShadowDeck на ТВ не установлен. Вшитая версия: ${bundled.title}"
            installed.versionCode > bundled.versionCode ->
                "На ТВ новее: ${installed.title} против ${bundled.title} — понижать не будем"
            installed.versionCode == bundled.versionCode ->
                "На ТВ та же версия: ${installed.title}"
            else ->
                "На ТВ ${installed.title}, в сборке ${bundled.title} — можно обновить"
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
            stopWatchdog()
            mouseState = MouseState.OFF
            mouseStatus = null
            mouseMode = ""
            mouseDiagnostics = ""
            adb.disconnect()
            connected = false
            deviceName = null
            statusText = "Перезагрузка: соединение потеряно"
            packages.clear()
            rebootBusy = false
        }
    }

    // ------------------------------------------------------------------- мышь

    var mouseState by mutableStateOf(MouseState.OFF)
        private set

    /** Пояснение к состоянию мыши: причина отказа или разрешение экрана ТВ. */
    var mouseStatus by mutableStateOf<String?>(null)
        private set

    /**
     * Режим указателя, о котором сказал инжектор: `uhid`/`uinput` — системный курсор,
     * `hover`/`touch` — управление без стрелки. Пустая строка — режим ещё не известен.
     */
    var mouseMode by mutableStateOf("")
        private set

    /**
     * Многострочный отчёт для карточки «Диагностика»: версия Android ТВ, uid/root,
     * доступ к `/dev/uinput` и `/dev/uhid`, выбранный режим и приняты ли события.
     */
    var mouseDiagnostics by mutableStateOf("")
        private set

    /**
     * Чувствительность тачпада: 1.0 — полный проход пальца по площадке = ровно
     * ширина (и отдельно высота) экрана ТВ; 0.5 — половина, 3.5 — три с половиной.
     *
     * Ускорение не наше: система сама разгоняет HID-мышь, поэтому тачпад только
     * заказывает перемещение в пикселях, а компенсирует систему инжектор на ТВ.
     */
    var sensitivity by mutableStateOf(prefs.getFloat(KEY_SENSITIVITY, 1.6f))
        private set

    fun updateSensitivity(value: Float) {
        sensitivity = value.coerceIn(0.5f, 3.5f)
        prefs.edit().putFloat(KEY_SENSITIVITY, sensitivity).apply()
    }

    private var mouseInjector: MouseInjector? = null

    private var mouseJob: Job? = null

    private var watchdogJob: Job? = null

    /** Когда последний раз пробовали поднять инжектор: защита от шторма попыток. */
    private var lastMouseAttemptAt = 0L

    /** Дробные «щелчки» колеса: на ТВ уходят только целые. */
    private var wheelAccum = 0f

    /**
     * Поднимает инжектор мыши на ТВ.
     *
     * Инжектор поднимает на телевизоре настоящее HID-устройство (`uhid`), поэтому
     * системный курсор рисует сам Android TV — как от физической USB-мыши. Режим и
     * причина отказа приходят в handshake и показываются в интерфейсе: если прошивка
     * не пускает виртуальную мышь, приложение честно говорит, что стрелки не будет.
     *
     * Попыток несколько: после обрыва связи ТВ ещё держит старый exec-поток, и
     * первый запуск может не ответить. Один отказ не должен убивать мышь до
     * перезапуска приложения.
     */
    private fun restartMouse() {
        if (!connected) return
        if (mouseJob?.isActive == true) return
        lastMouseAttemptAt = SystemClock.elapsedRealtime()
        releaseInjector()
        mouseJob = viewModelScope.launch {
            mouseState = MouseState.STARTING
            mouseStatus = null
            mouseMode = ""
            updateMouseDiagnostics()
            var lastError = "Инжектор не запустился"
            for (attempt in 1..MOUSE_START_ATTEMPTS) {
                if (!connected) return@launch
                val result = adb.startMouseInjector(
                    onDead = ::onInjectorDead,
                    onNotice = ::onInjectorNotice,
                    onModeChange = ::onInjectorMode
                )
                val injector = result.getOrNull()
                if (injector != null && injector.isAlive) {
                    mouseInjector = injector
                    applyInjectorReady(injector)
                    return@launch
                }
                injector?.close()
                lastError = result.exceptionOrNull()?.message?.trim().orEmpty()
                    .ifEmpty { "Инжектор не запустился" }
                if (attempt < MOUSE_START_ATTEMPTS) {
                    mouseState = MouseState.STARTING
                    mouseStatus = "Попытка $attempt из $MOUSE_START_ATTEMPTS: $lastError"
                    delay(MOUSE_RETRY_DELAY_MS)
                }
            }
            mouseState = MouseState.ERROR
            mouseStatus = lastError
            mouseMode = MouseInjector.MODE_BLOCKED
            updateMouseDiagnostics()
        }
    }

    /**
     * Инжектор поднялся: режим решает, что показать пользователю.
     *
     * `LIVE` — только для настоящей виртуальной мыши: в режимах `hover`/`touch`
     * системного курсора на экране нет, и зелёная плашка «Курсор на ТВ» была бы обманом.
     */
    private fun applyInjectorReady(injector: MouseInjector) {
        mouseMode = injector.mode
        applyModeState(injector.mode)
        updateMouseDiagnostics()
        // Сразу проверяем, что инжектор не просто жив, а принимает события.
        injector.ping()
    }

    private fun applyModeState(mode: String) {
        when (mode) {
            MouseInjector.MODE_UHID, MouseInjector.MODE_UINPUT -> {
                mouseState = MouseState.LIVE
                mouseStatus = "системная мышь · ${adb.screenWidth}×${adb.screenHeight}"
            }
            MouseInjector.MODE_HOVER -> {
                mouseState = MouseState.ERROR
                mouseStatus = buildString {
                    append(
                        if (adb.lastMouseStartup?.rootTried == true) {
                            "Ни shell, ни su не пустили виртуальную мышь: "
                        } else {
                            "Прошивка не принимает виртуальную мышь: "
                        }
                    )
                    append("наведение и клики работают, но стрелки на экране нет")
                }
            }
            MouseInjector.MODE_TOUCH -> {
                mouseState = MouseState.ERROR
                mouseStatus = buildString {
                    append(
                        if (adb.lastMouseStartup?.rootTried == true) {
                            "Ни shell, ни su не пустили виртуальную мышь: "
                        } else {
                            "Прошивка не принимает виртуальную мышь: "
                        }
                    )
                    append("работают только касания, стрелки на экране нет")
                }
            }
            else -> {
                mouseState = MouseState.ERROR
                mouseStatus = "Режим указателя не определён"
            }
        }
    }

    /** Режим сменился на ходу (uhid → hover): об этом нельзя молчать. */
    private fun onInjectorMode(mode: String) {
        viewModelScope.launch {
            mouseMode = mode
            applyModeState(mode)
            updateMouseDiagnostics()
        }
    }

    /** Отчёт для карточки «Диагностика»: собирается из handshake и живого состояния канала. */
    private fun updateMouseDiagnostics() {
        if (!connected) {
            mouseDiagnostics = "Нет подключения к ТВ."
            return
        }
        val injector = mouseInjector
        val startup = adb.lastMouseStartup
        val lines = mutableListOf<String>()
        if (injector == null) {
            lines += if (mouseState == MouseState.STARTING) {
                "Режим: поднимаю инжектор…"
            } else {
                "Режим: инжектор не поднялся"
            }
            lines += "ТВ: ${deviceName ?: "неизвестно"} · Android ${adb.androidVersion}"
            mouseStatus?.takeIf { it.isNotBlank() }?.let { lines += it }
        } else {
            lines += "Режим: ${modeText(injector.mode)}"
            lines += "ТВ: ${startup?.model?.takeIf { it.isNotBlank() } ?: (deviceName ?: "неизвестно")}" +
                " · Android ${startup?.androidVersion ?: adb.androidVersion}" +
                " · ${injector.screenWidth}×${injector.screenHeight}"
            lines += when {
                startup?.rooted == true ->
                    "Запуск: через su (root), потому что shell не пускали в /dev/uhid"
                startup?.rootTried == true ->
                    "Запуск: из shell; root пробовали, но su прав не дал"
                else -> "Запуск: напрямую из shell, root не использовался"
            }
            lines += "События: ${injector.eventsText()}"
            lines += "Тачпад: ${String.format(Locale.US, "%.1f", sensitivity)}× —" +
                " полный проход площадки = ${String.format(Locale.US, "%.1f", sensitivity)} экрана" +
                " (ускорение системы компенсируется на ТВ)"
            startup?.uhidNode?.let { lines += "/dev/uhid: $it" }
            startup?.uinputNode?.let { lines += "/dev/uinput: $it" }
            if (!injector.systemCursor) {
                lines += "Внимание: системного курсора нет — только наведение/касания"
            }
            lines += "— отчёт инжектора —"
            lines += injector.diagnosticsLines()
        }
        mouseDiagnostics = lines.joinToString("\n")
    }

    private fun modeText(mode: String): String = when (mode) {
        MouseInjector.MODE_UHID -> "uhid — виртуальная USB-мышь, системный курсор"
        MouseInjector.MODE_UINPUT -> "uinput — виртуальная мышь, системный курсор"
        MouseInjector.MODE_HOVER -> "hover — наведение без стрелки"
        MouseInjector.MODE_TOUCH -> "touch — касания без стрелки"
        MouseInjector.MODE_BLOCKED -> "blocked — инжектор не поднялся"
        else -> mode.ifBlank { "не определён" }
    }

    /**
     * Попытка поднять мышь по требованию (палец на тачпаде), но не чаще раза
     * в несколько секунд: иначе каждое движение слало бы новую пачку запусков.
     */
    private fun requestMouse() {
        val now = SystemClock.elapsedRealtime()
        if (now - lastMouseAttemptAt < MOUSE_ATTEMPT_COOLDOWN_MS) return
        restartMouse()
    }

    private fun stopMouse() {
        mouseJob?.cancel()
        mouseJob = null
        releaseInjector()
    }

    private fun releaseInjector() {
        mouseInjector?.close()
        mouseInjector = null
        resetPointerPhysics()
    }

    /** Новый инжектор — новая физика: накопленные остатки от старого канала не тащим. */
    private fun resetPointerPhysics() {
        wheelAccum = 0f
    }

    /** Инжектор на ТВ умер во время работы: молча оставлять тачпад нельзя. */
    private fun onInjectorDead(reason: String) {
        viewModelScope.launch {
            if (!connected) return@launch
            // Связь уже восстанавливается — новый инжектор поднимет onLinkRestored
            if (adb.isReconnecting) return@launch
            mouseState = MouseState.LOST
            mouseStatus = reason
            updateMouseDiagnostics()
            delay(MOUSE_RESTART_DELAY_MS)
            restartMouse()
        }
    }

    /** Инжектор пожаловался изнутри ТВ — показываем причину, а не «не работает». */
    private fun onInjectorNotice(text: String) {
        viewModelScope.launch {
            mouseStatus = text
            updateMouseDiagnostics()
        }
    }

    /**
     * Сторож связи.
     *
     * Проверяет канал по тому же сокету: у живой мыши — ping в инжектор, иначе
     * короткая команда. Так обрыв обнаруживается до первого нажатия, а не в
     * момент, когда пользователь уже ждёт, что пульт сработает.
     */
    private fun startWatchdog() {
        stopWatchdog()
        watchdogJob = viewModelScope.launch {
            while (connected) {
                delay(WATCHDOG_INTERVAL_MS)
                if (!connected) return@launch
                val injector = mouseInjector
                if (injector != null && injector.isAlive) {
                    // Ping заодно обновляет счётчики принятых событий: по ним видно,
                    // действительно ли ТВ принимает мышь (режимы hover/touch тоже живые,
                    // но курсора там нет — об этом говорит mouseMode).
                    injector.ping()
                    updateMouseDiagnostics()
                } else {
                    adb.heartbeat()
                    // Мышь сама не поднимется, если первый запуск не удался:
                    // пробуем снова, пока пользователь не трогает тачпад
                    if (mouseJob?.isActive != true) {
                        requestMouse()
                    }
                }
            }
        }
    }

    private fun stopWatchdog() {
        watchdogJob?.cancel()
        watchdogJob = null
    }

    /** Ручное переподключение: кнопка на случай, когда связь точно потеряна. */
    fun reconnectNow() {
        if (connecting) return
        viewModelScope.launch {
            connecting = true
            statusText = "Переподключаюсь…"
            val ok = adb.reconnect()
            connecting = false
            if (ok) {
                connected = true
                statusText = "${deviceName ?: "ТВ"} · связь восстановлена"
                restartMouse()
                startWatchdog()
            } else {
                statusText = "ТВ не отвечает"
                reportMessage("Переподключиться не удалось: проверьте, что ТВ включён и в той же сети")
            }
        }
    }

    // ---------------------------------------------------------------- тачпад

    /**
     * Канал к инжектору, если он жив.
     *
     * Мёртвый канал не должен превращаться в «тачпад молчит»: касание площадки —
     * самый естественный момент поднять инжектор заново.
     */
    private fun liveInjector(): MouseInjector? {
        val injector = mouseInjector
        if (injector == null || !injector.isAlive) {
            requestMouse()
            return null
        }
        return injector
    }

    /**
     * Движение пальца по площадке: dx/dy — доля её ширины и высоты.
     *
     * Физика как у ноутбука, но без собственного ускорения. Считаем, сколько пикселей
     * экрана ТВ должен пройти курсор:
     *
     * ```
     * dxPx = dxFrac * screenWidth  * sensitivity
     * dyPx = dyFrac * screenHeight * sensitivity
     * ```
     *
     * и отдаём это инжектору как заказ. Ни мёртвой зоны, ни boost здесь больше нет:
     * раньше boost складывался с системным ускорением Android (до 3×) — отсюда был
     * перелёт через экран, а мёртвая зона выбрасывала медленное движение целиком.
     * Теперь система компенсируется на ТВ (`PointerPhysics`), а дробные пиксели копит
     * пейсер инжектора, поэтому медленный дрейф идёт мелкими ровными шагами.
     */
    fun touchpadMove(dxFrac: Float, dyFrac: Float) {
        val injector = liveInjector() ?: return
        if (dxFrac == 0f && dyFrac == 0f) return
        // Логический размер экрана из READY: по нему же Android клампит курсор.
        val width = injector.screenWidth.coerceAtLeast(1).toFloat()
        val height = injector.screenHeight.coerceAtLeast(1).toFloat()
        injector.move(dxFrac * width * sensitivity, dyFrac * height * sensitivity)
    }

    /** Досылает накопленное движение — вызывается, когда палец оторвался. */
    fun touchpadSettle() {
        liveInjector()?.flush()
    }

    /** Клик в текущей точке указателя: палец тапнул по площадке. */
    fun touchpadClick() {
        if (!requireConnection()) return
        val injector = liveInjector()
        if (injector == null) {
            reportMessage(noInjectorReason())
            return
        }
        injector.click()
    }

    /** Правый клик: меню/контекст в приложениях ТВ (так же работает два пальца по площадке). */
    fun touchpadRightClick() {
        if (!requireConnection()) return
        val injector = liveInjector()
        if (injector == null) {
            reportMessage(noInjectorReason())
            return
        }
        injector.rightClick()
    }

    /** Палец задержался на площадке — берём кнопку мыши, чтобы тащить объект. */
    fun touchpadPress() {
        val injector = liveInjector()
        if (injector == null) {
            reportMessage(noInjectorReason())
            return
        }
        injector.press()
    }

    fun touchpadRelease() {
        liveInjector()?.release()
    }

    /** Молчать нельзя: без инжектора команда просто не уходит, а пользователь ждёт клик. */
    private fun noInjectorReason(): String {
        val reason = mouseStatus?.takeIf { it.isNotBlank() }
        return if (reason != null) {
            "Инжектор мыши не поднялся: $reason"
        } else {
            "Инжектор мыши не поднялся: команда не отправлена"
        }
    }

    /**
     * Сдвиг двумя пальцами — настоящее колесо мыши.
     *
     * Список на ТВ едет на столько, на сколько крутнули, и прямо во время жеста.
     * Дробные «щелчки» копятся здесь, на ТВ уходят только целые: иначе мелкие
     * движения пальца давали бы 0 и колесо «не работало».
     */
    fun touchpadScroll(dyFrac: Float) {
        val injector = liveInjector() ?: return
        // Палец вверх (dy < 0) — содержимое вниз: положительное значение = вниз.
        wheelAccum += -dyFrac * SCROLL_STEP_PER_SCREEN * (0.6f + 0.4f * sensitivity)
        val whole = wheelAccum.toInt()
        wheelAccum -= whole
        if (whole != 0) {
            injector.scroll(whole.toFloat())
        }
    }

    /** Прокрутка кнопками — когда двух пальцев не хочется. */
    fun scrollContent(down: Boolean) {
        if (!requireConnection()) return
        val injector = mouseInjector
        if (injector != null && injector.isAlive) {
            // Настоящее колесо: содержимое едет на щелчок, а не на пол-экрана свайпом.
            injector.scroll(if (down) SCROLL_STEP_PER_SCREEN else -SCROLL_STEP_PER_SCREEN)
            return
        }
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
        // Сначала отпускаем инжектор: он держит exec-поток на ТВ
        stopWatchdog()
        stopMouse()
        adb.close()
        super.onCleared()
    }
}
