package com.example.tvadbmanager

import android.content.Context
import android.net.Uri
import android.os.Build
import android.provider.OpenableColumns
import android.util.Base64
import dadb.AdbConnectException
import dadb.AdbConnectionClosedException
import dadb.AdbKeyPair
import dadb.AdbStream
import dadb.AdbTimeoutException
import dadb.Dadb
import dadb.InstallResult
import dadb.SyncResult
import dadb.UninstallResult
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.net.Inet4Address
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.Socket
import java.util.Locale
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

// ---------- Модели (публичный контракт) ----------

data class DeviceInfo(
    val host: String,
    val port: Int,
    val model: String,
    val manufacturer: String,
    val androidVersion: String
)

data class DeviceStats(
    val model: String,
    val manufacturer: String,
    val androidVersion: String,
    val resolution: String,
    val tempCelsius: String,
    val ramInfo: String,
    val storageInfo: String
)

data class ShellResult(
    val exitCode: Int,
    val stdout: String,
    val stderr: String
) {
    val ok: Boolean get() = exitCode == 0
    val output: String get() = if (stderr.isBlank()) stdout.trim() else (stdout + stderr).trim()
}

data class AppEntry(
    val packageName: String,
    val system: Boolean,
    val disabled: Boolean
)

/**
 * Версия APK: одна и та же структура и для вшитого в сборку ShadowDeck,
 * и для того, что реально стоит на ТВ. Так их можно честно сравнивать.
 */
data class LauncherApkInfo(
    val packageName: String,
    val versionCode: Long,
    val versionName: String
) {
    /** Строка для UI: «3.0.0 (сборка 1569)». */
    val title: String
        get() = if (versionName.isBlank()) {
            "сборка $versionCode"
        } else {
            "$versionName (сборка $versionCode)"
        }
}

/**
 * Чем поднялся указатель на ТВ и что об этом сообщил сам инжектор.
 *
 * Нужно для карточки «Диагностика»: режим (`uhid`/`uinput`/`hover`/`touch`), факты
 * о правах и версии Android, которые телефон может прочитать только через shell.
 */
data class MouseStartup(
    val mode: String,
    val width: Int,
    val height: Int,
    /** Строки `INFO` из handshake — уже по-русски, их можно показывать как есть. */
    val serverLines: List<String>,
    /** Запущен ли инжектор через `su` (root-путь нужен на Android 7–9). */
    val rooted: Boolean,
    /**
     * Пробовали ли вообще поднять инжектор через `su`. Бывает `true` при `rooted = false`:
     * су запрашивали (курсора же не было), но прав не дали — диагностика не должна
     * утверждать, что root не использовался.
     */
    val rootTried: Boolean,
    val androidVersion: String,
    val model: String,
    val uhidNode: String,
    val uinputNode: String
)

private const val NO_CONNECTION = "Нет подключения к ТВ"
private const val ADB_KEYBOARD_PACKAGE = "com.android.adbkeyboard"
private const val ADB_KEYBOARD_IME = "com.android.adbkeyboard/.AdbIME"

// Инжектор мыши: dex везём в assets, по подключению кладём на ТВ и запускаем.
private const val MOUSE_DEX_ASSET = "tvmouse.dex"
private const val REMOTE_MOUSE_DEX = "/data/local/tmp/tvmouse.dex"
private const val REMOTE_MOUSE_SCRIPT = "/data/local/tmp/tvmouse.sh"
private const val REMOTE_MOUSE_ROOT_SCRIPT = "/data/local/tmp/tvmouse-root.sh"
// Создание HID-устройства и его регистрация в InputReader не мгновенны: 6 с не хватало.
private const val MOUSE_START_TIMEOUT_MS = 10000L
private const val MOUSE_READY_PREFIX = "READY"

// Сколько ждём ответ на проверку su: если висим, значит на ТВ запрос root.
private const val ROOT_PROBE_TIMEOUT_MS = 4000L

/** Коды отказа инжектора, при которых помогает перезапуск через root. */
private val ROOT_HINT_CODES = setOf("uhid-perm", "uinput-perm", "inject-denied")

/**
 * Режимы без системного курсора. Инжектор в них жив и печатает `READY`, поэтому по
 * одному «запустился» не видно, что мыши нет: на Android 7–9 shell пускает инъекцию,
 * но не в `/dev/uhid`, и `FATAL` не приходит — режим молча деградирует.
 */
private val CURSORLESS_MODES = setOf(MouseInjector.MODE_HOVER, MouseInjector.MODE_TOUCH)

// 420 == 0644. Явный mode обязателен: push() по умолчанию вызывает readMode(),
// который читает "unix:mode" через java.nio.file и на Android вообще может бросить.
private const val PUSH_MODE = 420

// ShadowDeck: вшитый лаунчер. APK кладёт в assets CI (и вручную — локальная
// сборка), а на ТВ он ставится через pm install. Пакет — com.slimbox.pulselauncher.
private const val SHADOWDECK_ASSET = "shadowdeck.apk"
private const val SHADOWDECK_PACKAGE = "com.slimbox.pulselauncher"
private const val REMOTE_SHADOWDECK_APK = "/data/local/tmp/shadowdeck.apk"
private const val NO_BUNDLED_LAUNCHER = "В этой сборке нет вшитого лаунчера"

// Стоковые лаунчеры ТВ, которые умеет будить «Откат на стоковый».
private val STOCK_LAUNCHERS = listOf(
    "com.google.android.tvlauncher",
    "com.google.android.apps.tv.launcherx",
    "com.android.tv.launcher"
)

// dumpsys package печатает версию в одной строке: "versionCode=1569 ... versionName=3.0.0".
private val PACKAGE_VERSION_CODE = Regex("versionCode=(\\d+)")
private val PACKAGE_VERSION_NAME = Regex("versionName=(\\S+)")

private const val DEFAULT_SCAN_PORT = 5555
private const val SCAN_TIMEOUT_MS = 250
private const val SCAN_PARALLELISM = 48
private const val SCAN_TOTAL_HOSTS = 254

private const val RECONNECT_TIMEOUT_MS = 4000

/** Что показываем, когда сокет умер и поднять его не удалось. */
private const val LINK_LOST_MESSAGE =
    "Связь с ТВ потеряна — проверьте, что он включён и в той же сети"

/**
 * Сколько ждём ответ на «жив ли сокет».
 *
 * dadb держит у себя writeTimeout 10 секунд: если Wi-Fi у телефона отвалился без
 * RST, запись в мёртвый сокет висит именно столько. Для проверки связи это
 * слишком долго — свою проверку ограничиваем и сокет закрываем сами.
 */
private const val HEARTBEAT_TIMEOUT_MS = 2500L

// Символы, которые съел бы shell на устройстве, если их не экранировать в `input text`.
private val INPUT_TEXT_SPECIALS: Set<Char> = "\\\"\$`'();&|<>*?[]{}#~".toSet()
private val WHITESPACE = Regex("\\s+")

class AdbManager(private val context: Context) {

    @Volatile
    private var dadb: Dadb? = null

    // Адрес последнего удачного подключения: по нему поднимаем связь заново,
    // когда сокет умер, — иначе пользователю пришлось бы вводить IP повторно.
    @Volatile
    private var lastHost: String? = null

    @Volatile
    private var lastPort: Int = 5555

    // Ключ генерируется один раз и дальше переиспользуется (никакого readDefault()).
    private var keyPair: AdbKeyPair? = null

    // hasAdbKeyboardIme() не suspend, поэтому значение только кэшируется:
    // обновляется в connect() и listPackages().
    @Volatile
    private var adbKeyboardPresent: Boolean = false

    // Вшитый лаунчер копируется из assets в cache один раз; лок не даёт двум
    // корутинам писать один и тот же файл.
    private val launcherCopyLock = Any()

    /**
     * Связь с ТВ умерла на уровне сокета.
     *
     * dadb сообщает об этом одной ошибкой «Connection lost while writing to device»
     * и после неё не работает уже ничего: ни пульт, ни мышь. Поэтому мёртвый сокет
     * закрывается здесь же, а экран получает право показать «переподключаюсь».
     */
    var onLinkLost: ((String) -> Unit)? = null

    /** Связь восстановлена: инжектор мыши жил на старом сокете и его надо поднять заново. */
    var onLinkRestored: (() -> Unit)? = null

    private val reconnectLock = Mutex()

    @Volatile
    private var reconnecting: Boolean = false

    /** Идёт восстановление связи — UI не должен в этот момент перезапускать мышь сам. */
    val isReconnecting: Boolean get() = reconnecting

    var screenWidth: Int = 1920
        private set

    var screenHeight: Int = 1080
        private set

    /** Версия Android на ТВ: нужна диагностике мыши (от неё зависит доступ к /dev/uhid). */
    var androidVersion: String = "?"
        private set

    /** Модель ТВ: показывается в диагностике, чтобы отчёт можно было переслать как есть. */
    var modelName: String = ""
        private set

    /** Чем поднялся указатель в последний раз: режим, права, узлы. */
    var lastMouseStartup: MouseStartup? = null
        private set

    /** Результат проверки su кэшируется: пробу делаем один раз за подключение. */
    private var rootProbe: Boolean? = null

    /**
     * Пробовали ли уже перезапуск инжектора через root на этом подключении.
     * Инжектор может подниматься несколько раз (ретраи ViewModel, автоперезапуск
     * после обрыва), а root-запрос не должен повторяться на каждую попытку.
     */
    private var rootInjectorTried: Boolean = false

    /** Текст про /dev/uhid и /dev/uinput: читаем один раз, показываем в диагностике. */
    private var nodeInfo: Pair<String, String>? = null

    val isConnected: Boolean get() = dadb != null

    // ---------- Соединение ----------

    suspend fun connect(host: String, port: Int = 5555, timeoutMs: Int = 5000): Result<DeviceInfo> =
        withContext(Dispatchers.IO) {
            runCatching {
                val address = host.trim()
                if (address.isEmpty()) throw IllegalArgumentException("Пустой адрес ТВ")
                disconnect()
                openConnection(address, port, timeoutMs)
            }
        }

    /**
     * Открывает соединение и заполняет справочные поля.
     *
     * Один путь и для первого подключения, и для восстановления связи: иначе
     * после переподключения мышь работала бы в разрешении предыдущего экрана.
     */
    private suspend fun openConnection(address: String, port: Int, timeoutMs: Int): DeviceInfo {
        // connectTimeout = 0 у DADB означает бесконечное ожидание TCP
        val connectTimeout = if (timeoutMs > 0) timeoutMs else 5000

        lastHost = address
        lastPort = port
        // Разрешение предыдущего ТВ не должно «переехать» на новое,
        // иначе тапы уйдут в неверные пиксели
        screenWidth = 1920
        screenHeight = 1080

        val client = Dadb.create(
            host = address,
            port = port,
            keyPair = getOrCreateKeyPair(),
            connectTimeout = connectTimeout
        )

        // Пропсы читаем сразу: если ключ не принят, рабочим соединение не считаем
        val (model, manufacturer, androidVersion) = try {
            Triple(
                client.shell("getprop ro.product.model").output.trim(),
                client.shell("getprop ro.product.manufacturer").output.trim(),
                client.shell("getprop ro.build.version.release").output.trim()
            )
        } catch (t: Throwable) {
            runCatching { client.close() }
            throw t
        }

        dadb = client
        this.androidVersion = androidVersion.ifEmpty { "?" }
        this.modelName = model
        // Новый ТВ — новые права и новые узлы: старые пробы не переносим.
        rootProbe = null
        rootInjectorTried = false
        nodeInfo = null
        lastMouseStartup = null
        fetchScreenResolution()
        refreshAdbKeyboardState()

        return DeviceInfo(
            host = address,
            port = port,
            model = model.ifEmpty { "Неизвестно" },
            manufacturer = manufacturer.ifEmpty { "Неизвестно" },
            androidVersion = androidVersion.ifEmpty { "?" }
        )
    }

    fun disconnect() {
        val client = dadb
        dadb = null
        // Пользователь отключился сам: автопереподключение не должно поднимать сокет за его спиной
        lastHost = null
        // close() драйвера бросает IOException — глушим, наружу ничего не отдаём
        runCatching { client?.close() }
    }

    fun close() {
        disconnect()
    }

    /** Ошибка на уровне сокета: такое соединение уже не оживить, нужно новое. */
    private fun isLinkFailure(t: Throwable): Boolean =
        t is AdbConnectionClosedException || t is AdbTimeoutException || t is AdbConnectException

    /**
     * Помечает соединение мёртвым и сообщает об этом экрану.
     *
     * Сокет закрываем обязательно: висящая запись иначе держит поток до десяти
     * секунд, и следующее нажатие на пульт тоже будет ждать.
     */
    private fun invalidate(reason: Throwable?) {
        val client = dadb
        dadb = null
        runCatching { client?.close() }
        if (client != null || reason != null) {
            val text = reason?.message?.trim().orEmpty()
            onLinkLost?.invoke(text.ifEmpty { "Связь с ТВ потеряна" })
        }
    }

    /**
     * Поднимает соединение заново по последнему адресу.
     *
     * Переподключается только одна корутина; остальные получают false и пробуют
     * операцию ещё раз уже на готовом сокете, поэтому шторм ошибок не плодит сокеты.
     */
    suspend fun reconnect(): Boolean = withContext(Dispatchers.IO) {
        val address = lastHost ?: return@withContext false
        if (!reconnectLock.tryLock()) return@withContext false
        try {
            if (dadb != null) return@withContext true
            reconnecting = true
            val port = lastPort
            val opened = runCatching { openConnection(address, port, RECONNECT_TIMEOUT_MS) }.isSuccess
            if (opened && dadb != null) {
                onLinkRestored?.invoke()
                true
            } else {
                false
            }
        } finally {
            reconnecting = false
            reconnectLock.unlock()
        }
    }

    // ---------- Shell ----------

    suspend fun shell(command: String): ShellResult = withContext(Dispatchers.IO) {
        var attempt = shellOnce(command)
        if (attempt.linkFailure != null) {
            // Соединения нет и не было (пользователь сам отключился) — поднимать нечего
            if (lastHost == null) return@withContext attempt.result
            // Сокет мёртв: переподключаемся и один раз повторяем команду, чтобы
            // обрыв связи не превращался в «не работает до перезапуска приложения»
            invalidate(attempt.linkFailure)
            attempt = if (reconnect()) {
                shellOnce(command)
            } else {
                // Английский текст dadb ничего не объясняет пользователю
                ShellAttempt(ShellResult(-1, "", LINK_LOST_MESSAGE), null)
            }
        }
        attempt.result
    }

    private data class ShellAttempt(val result: ShellResult, val linkFailure: Throwable?)

    /** Один вызов shell без самолечения: по нему видно, жив ли сокет. */
    private fun shellOnce(command: String): ShellAttempt {
        val client = dadb
            ?: return ShellAttempt(
                ShellResult(-1, "", NO_CONNECTION),
                AdbConnectionClosedException(NO_CONNECTION)
            )
        return try {
            val response = client.shell(command)
            ShellAttempt(
                ShellResult(response.exitCode, response.output, response.errorOutput),
                null
            )
        } catch (t: Throwable) {
            ShellAttempt(
                ShellResult(-1, "", t.message ?: "Команда не выполнена"),
                t.takeIf { isLinkFailure(it) }
            )
        }
    }

    /**
     * Жива ли связь. На мёртвом Wi-Fi запись в сокет висит до таймаута dadb,
     * поэтому проверка ограничена своим таймаутом, а зависший сокет закрывается.
     */
    suspend fun heartbeat(): Boolean = withContext(Dispatchers.IO) {
        val alive = withTimeoutOrNull(HEARTBEAT_TIMEOUT_MS) { shell("echo 1").ok }
        if (alive != null) return@withContext alive
        invalidate(null)
        reconnect()
    }

    private suspend fun runShellCommand(command: String): Result<Unit> {
        val result = shell(command)
        return if (result.ok) {
            Result.success(Unit)
        } else {
            Result.failure(IllegalStateException(result.output.ifBlank { "Команда не выполнена: $command" }))
        }
    }

    // ---------- Пульт и мышь ----------

    suspend fun sendKeyEvent(keyCode: Int): Result<Unit> = runShellCommand("input keyevent $keyCode")

    suspend fun sendText(text: String): Result<Unit> = withContext(Dispatchers.IO) {
        if (text.isEmpty()) return@withContext Result.success(Unit)
        // input text не понимает не-ASCII: вместо текста уйдёт мусор
        if (text.any { it.code > 0x7F }) {
            return@withContext Result.failure<Unit>(
                IllegalArgumentException("Кириллица не поддерживается input text — используйте ADBKeyboard")
            )
        }
        // Без кавычек: экранирование "\" работает только в «сыром» слове,
        // внутри двойных кавычек "\(" дошёл бы до input как литеральный слэш
        runShellCommand("input text ${escapeInputText(text)}")
    }

    suspend fun sendTextViaIme(text: String): Result<Unit> = withContext(Dispatchers.IO) {
        if (!ensureConnected()) return@withContext Result.failure<Unit>(IllegalStateException(NO_CONNECTION))
        if (text.isEmpty()) return@withContext Result.success(Unit)

        // Флаг уже подтянут в connect()/listPackages(); если IME поставили только что — перепроверим
        if (!adbKeyboardPresent) refreshAdbKeyboardState()
        if (!adbKeyboardPresent) {
            return@withContext Result.failure<Unit>(
                IllegalStateException(
                    "ADBKeyboard не установлена ($ADB_KEYBOARD_PACKAGE): установите APK и повторите"
                )
            )
        }

        // Запоминаем текущую клавиатуру, чтобы вернуть её после ввода:
        // иначе на ТВ остаётся ADBKeyboard вместо штатного IME.
        val previousIme = shell("settings get secure default_input_method").output.trim()

        shell("ime enable $ADB_KEYBOARD_IME")
        shell("ime set $ADB_KEYBOARD_IME")

        val encoded = Base64.encodeToString(text.toByteArray(Charsets.UTF_8), Base64.NO_WRAP)
        val result = shell("am broadcast -a ADB_INPUT_B64 --es msg $encoded")

        if (previousIme.isNotBlank() && previousIme != "null" && previousIme != ADB_KEYBOARD_IME) {
            delay(250) // даём IME время вставить текст
            shell("ime set $previousIme")
        }

        if (result.ok || result.output.contains("Broadcasting", ignoreCase = true)) {
            Result.success(Unit)
        } else {
            Result.failure(IllegalStateException(result.output.ifBlank { "ADBKeyboard не приняла текст" }))
        }
    }

    fun hasAdbKeyboardIme(): Boolean = adbKeyboardPresent

    suspend fun sendTap(normalizedX: Float, normalizedY: Float): Result<Unit> {
        val x = (normalizedX.coerceIn(0f, 1f) * screenWidth).toInt()
        val y = (normalizedY.coerceIn(0f, 1f) * screenHeight).toInt()
        return runShellCommand("input tap $x $y")
    }

    /**
     * Долгое нажатие = свайп нулевой длины.
     * `input` не умеет long press, но DOWN + выдержка + UP — это ровно то, что нужно системе.
     */
    suspend fun sendLongPress(
        normalizedX: Float,
        normalizedY: Float,
        durationMs: Int = 800
    ): Result<Unit> {
        val x = (normalizedX.coerceIn(0f, 1f) * screenWidth).toInt()
        val y = (normalizedY.coerceIn(0f, 1f) * screenHeight).toInt()
        return runShellCommand("input swipe $x $y $x $y $durationMs")
    }

    suspend fun sendSwipe(
        fromX: Float,
        fromY: Float,
        toX: Float,
        toY: Float,
        durationMs: Int = 120
    ): Result<Unit> {
        val startX = (fromX.coerceIn(0f, 1f) * screenWidth).toInt()
        val startY = (fromY.coerceIn(0f, 1f) * screenHeight).toInt()
        val endX = (toX.coerceIn(0f, 1f) * screenWidth).toInt()
        val endY = (toY.coerceIn(0f, 1f) * screenHeight).toInt()
        val duration = if (durationMs > 0) durationMs else 120
        return runShellCommand("input swipe $startX $startY $endX $endY $duration")
    }

    // ---------- Мышь ----------

    /**
     * Ставит на ТВ крошечный инжектор мыши и отдаёт живой канал к нему.
     *
     * Почему не `input tap`: это отдельный процесс на ТВ на каждое событие,
     * десятки миллисекунд задержки, поэтому указатель дёргался и отставал.
     * Инжектор запускается один раз и получает команды по stdin: события мыши
     * уходят в InputManager напрямую, ТВ двигает свой системный курсор так же,
     * как от настоящей USB-мыши.
     *
     * Требует adbd с сервисом `exec:` (Android 7+) — на Google TV он есть.
     */
    suspend fun startMouseInjector(
        onDead: (String) -> Unit = {},
        onNotice: (String) -> Unit = {},
        onModeChange: (String) -> Unit = {}
    ): Result<MouseInjector> = withContext(Dispatchers.IO) {
        runCatching {
            try {
                connectInjector(onDead, onNotice, onModeChange)
            } catch (t: Throwable) {
                // Первый же push после обрыва падает с «connection lost»: поднимаем
                // инжектор уже на свежем сокете, а не оставляем мышь мёртвой
                if (!isLinkFailure(t)) throw t
                invalidate(t)
                if (!reconnect()) throw IllegalStateException(LINK_LOST_MESSAGE, t)
                connectInjector(onDead, onNotice, onModeChange)
            }
        }
    }

    /**
     * Поднимает инжектор, при необходимости — через root.
     *
     * Сначала запуск «как есть»: на Android 10+ shell уже имеет доступ к /dev/uhid,
     * и виртуальная мышь работает без root. Дальше два разных отказа:
     *
     * - `FATAL uhid-perm` (Android 10+, SELinux не пустил): ответ приходит сразу,
     *   и при рабочем `su` инжектор перезапускается под root;
     * - `READY hover`/`READY touch` (Android 7–9): формально «запустился», а курсора
     *   нет — shell пускает инъекцию, но не пускает в `/dev/uhid`. Такой ответ тоже
     *   лечится root-перезапуском, иначе главный сценарий (старая приставка) молча
     *   остаётся без стрелки.
     *
     * Остальные отказы (нет узла, старое ядро без UHID_CREATE2) root не лечит, поэтому
     * их не прячем и не повторяем. Root-попытка ровно одна за подключение.
     */
    private suspend fun connectInjector(
        onDead: (String) -> Unit,
        onNotice: (String) -> Unit,
        onModeChange: (String) -> Unit
    ): MouseInjector {
        val direct = try {
            Result.success(startInjectorOnce(onDead, onNotice, onModeChange, useRoot = false))
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (t: Throwable) {
            Result.failure(t)
        }
        direct.getOrNull()?.let { injector ->
            if (!shouldEscalateToRoot(injector)) return injector
            rootInjectorTried = true
            // Два инжектора одновременно не нужны: второй HID-устройство поверх
            // первого двигало бы указатель дважды. close() не зовёт onDead, поэтому
            // ViewModel не примет это за обрыв связи.
            runCatching { injector.close() }
            return try {
                startInjectorOnce(onDead, onNotice, onModeChange, useRoot = true)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (t: Throwable) {
                // su не дал прав или root не помог: возвращаем честный резерв без
                // стрелки, а не мёртвую мышь. Больше root не пробуем.
                startInjectorOnce(onDead, onNotice, onModeChange, useRoot = false)
            }
        }

        val error = direct.exceptionOrNull() ?: IllegalStateException("Инжектор не запустился")
        val code = (error as? InjectorStartException)?.code
        // Root помогает только когда не пускают права: /dev/uhid, /dev/uinput
        // или сама инъекция событий. «Нет узла» и «старое ядро» root не лечит.
        if (code == null || code !in ROOT_HINT_CODES) throw error
        if (!rootAvailable()) {
            throw InjectorStartException(
                "no-root",
                "${error.message}. Root на ТВ не найден: на Android 7–9 без него системный курсор недоступен"
            )
        }
        // su уже пробовали на этом подключении и не помог: не дёргаем запрос снова.
        if (rootInjectorTried) throw error
        rootInjectorTried = true
        return startInjectorOnce(onDead, onNotice, onModeChange, useRoot = true)
    }

    /**
     * Стоит ли перезапускать живой инжектор под root.
     *
     * Только если курсора заведомо нет (`hover`/`touch`), root ещё не пробовали на этом
     * подключении и `su` действительно отвечает. Пробу `su` кэшируем, так что повторные
     * вызовы из ретраев ViewModel бесплатны, а [rootInjectorTried] гарантирует, что
     * перезапуск будет ровно один — иначе каждый ретрай снова дёргал бы root-запрос.
     */
    private suspend fun shouldEscalateToRoot(injector: MouseInjector): Boolean {
        if (injector.mode !in CURSORLESS_MODES) return false
        if (rootInjectorTried) return false
        return rootAvailable()
    }

    /**
     * Один запуск инжектора: push dex/скрипта, exec, handshake.
     *
     * [useRoot] меняет только способ запуска: скрипт исполняется под `su`, потому что
     * на части прошивок shell не пускает в `/dev/uhid`.
     */
    private suspend fun startInjectorOnce(
        onDead: (String) -> Unit,
        onNotice: (String) -> Unit,
        onModeChange: (String) -> Unit,
        useRoot: Boolean
    ): MouseInjector {
        val client = dadb ?: throw AdbConnectionClosedException(NO_CONNECTION)

        // dex крошечный, поэтому обновляем его при каждом подключении:
        // после обновления приложения на ТВ не остаётся старая версия.
        val dexFile = File(context.cacheDir, MOUSE_DEX_ASSET)
        context.assets.open(MOUSE_DEX_ASSET).use { asset ->
            dexFile.outputStream().use { output -> asset.copyTo(output) }
        }
        pushOrThrow(client, dexFile, REMOTE_MOUSE_DEX)

        // Оба скрипта — файлы, а не длинная команда: в exec:/su кавычки пришлось бы
        // экранировать дважды, а так ADB видит один токен без пробелов.
        val serverCommand = "CLASSPATH=$REMOTE_MOUSE_DEX exec app_process /system/bin " +
            "com.example.tvmouse.MouseServer $screenWidth $screenHeight"
        val scriptFile = File(context.cacheDir, "tvmouse.sh")
        scriptFile.writeText("#!/system/bin/sh\n$serverCommand\n")
        pushOrThrow(client, scriptFile, REMOTE_MOUSE_SCRIPT)

        val destination: String
        if (useRoot) {
            val rootScript = File(context.cacheDir, "tvmouse-root.sh")
            rootScript.writeText("#!/system/bin/sh\n$serverCommand\n")
            pushOrThrow(client, rootScript, REMOTE_MOUSE_ROOT_SCRIPT)
            // push ставит 0644; для su -c файл должен быть исполняемым.
            shell("chmod 755 $REMOTE_MOUSE_ROOT_SCRIPT")
            destination = "exec:su -c $REMOTE_MOUSE_ROOT_SCRIPT"
        } else {
            destination = "exec:sh $REMOTE_MOUSE_SCRIPT"
        }

        val stream = client.open(destination)
        val handshake = try {
            awaitInjectorReady(stream, MOUSE_START_TIMEOUT_MS)
        } catch (t: Throwable) {
            runCatching { stream.close() }
            throw t
        }

        // Экран ТВ инжектор знает точнее: `wm size` мог вернуться с override-размером.
        if (handshake.width > 0 && handshake.height > 0) {
            screenWidth = handshake.width
            screenHeight = handshake.height
        }
        val nodes = probeNodes()
        val startup = MouseStartup(
            mode = handshake.mode,
            width = screenWidth,
            height = screenHeight,
            serverLines = handshake.info,
            rooted = useRoot,
            rootTried = useRoot || rootInjectorTried,
            androidVersion = androidVersion,
            model = modelName,
            uhidNode = nodes.first,
            uinputNode = nodes.second
        )
        lastMouseStartup = startup
        return MouseInjector(
            stream = stream,
            screenWidth = screenWidth,
            screenHeight = screenHeight,
            initialMode = handshake.mode,
            startupLines = handshake.info,
            onDead = onDead,
            onNotice = onNotice,
            onModeChange = onModeChange
        )
    }

    /** push без проверки результата оставлял бы на ТВ обрезанный dex и «непонятный» отказ. */
    private fun pushOrThrow(client: Dadb, file: File, remotePath: String) {
        when (val result = client.push(file, remotePath, PUSH_MODE, System.currentTimeMillis())) {
            is SyncResult.Success -> Unit
            is SyncResult.Failure -> throw IllegalStateException(
                "Не удалось положить $remotePath на ТВ: " +
                    result.reason.ifBlank { "причина неизвестна" }
            )
        }
    }

    /**
     * Ждёт строку `READY <w> <h> <mode>` от инжектора.
     *
     * Вывод `app_process` редко бывает чистым: линкер и сам runtime печатают
     * предупреждения до нашей строки. Поэтому строки `INFO` собираются в диагностику,
     * `FATAL` считается окончательным отказом (с кодом причины), а посторонние строки
     * просто запоминаются для сообщения об ошибке.
     *
     * Зависший exec-поток без таймаута держал бы подключение вечно.
     */
    private fun awaitInjectorReady(stream: AdbStream, timeoutMs: Long): Handshake {
        val info = mutableListOf<String>()
        var ready: Handshake? = null
        var failure: InjectorStartException? = null
        var lastLine: String? = null
        val latch = CountDownLatch(1)
        Thread {
            try {
                while (true) {
                    val line = stream.source.readUtf8Line() ?: break
                    val text = line.trim()
                    if (text.isEmpty()) continue
                    when {
                        text.startsWith(MOUSE_READY_PREFIX) -> {
                            ready = parseReady(text, info.toList())
                            break
                        }
                        text.startsWith("INFO") -> info.add(text.removePrefix("INFO").trim())
                        text.contains("FATAL", ignoreCase = true) -> {
                            failure = parseFatal(text)
                            break
                        }
                        else -> lastLine = text
                    }
                }
            } catch (_: Throwable) {
                // Закрытый поток — это тоже отказ, причина уже в lastLine
            } finally {
                latch.countDown()
            }
        }.apply {
            isDaemon = true
            name = "tvmouse-handshake"
        }.start()

        val finished = latch.await(timeoutMs, TimeUnit.MILLISECONDS)
        ready?.let { return it }
        if (!finished) {
            throw InjectorStartException(
                "timeout",
                "Инжектор мыши не ответил за $timeoutMs мс" +
                    (lastLine?.let { " (последняя строка: $it)" } ?: "")
            )
        }
        failure?.let { throw it }
        throw InjectorStartException(
            "no-ready",
            "Инжектор мыши на ТВ не запустился: ${lastLine ?: "процесс завершился молча"}"
        )
    }

    /** Разбор `READY <w> <h> <mode>`; старый формат `READY 1920x1080` тоже принимаем. */
    private fun parseReady(line: String, info: List<String>): Handshake {
        val tokens = line.removePrefix(MOUSE_READY_PREFIX).trim()
            .split(Regex("\\s+"))
            .filter { it.isNotEmpty() }
        var width = screenWidth
        var height = screenHeight
        var mode = "unknown"
        if (tokens.size >= 3) {
            width = tokens[0].toIntOrNull() ?: width
            height = tokens[1].toIntOrNull() ?: height
            mode = tokens[2]
        } else if (tokens.size == 2) {
            width = tokens[0].toIntOrNull() ?: width
            height = tokens[1].toIntOrNull() ?: height
        } else if (tokens.size == 1 && tokens[0].contains('x')) {
            val parts = tokens[0].split('x')
            width = parts.getOrNull(0)?.toIntOrNull() ?: width
            height = parts.getOrNull(1)?.toIntOrNull() ?: height
        }
        return Handshake(width, height, mode, info)
    }

    /** Разбор `FATAL <код> <текст>`: код нужен, чтобы решить, поможет ли root. */
    private fun parseFatal(line: String): InjectorStartException {
        val text = line.substringAfter("FATAL").trim()
        val code = text.split(Regex("\\s+")).firstOrNull().orEmpty().ifBlank { "unknown" }
        val detail = text.removePrefix(code).trim().ifBlank { line.trim() }
        // Код остаётся в тексте: по нему капитан/поддержка находят причину в README.
        return InjectorStartException(code, "$detail (код отказа: $code)")
    }

    /** Что сервер сказал в handshake: размер экрана, режим и строки диагностики. */
    private class Handshake(
        val width: Int,
        val height: Int,
        val mode: String,
        val info: List<String>
    )

    /** Отказ инжектора с кодом: по нему видно, лечится ли он перезапуском через root. */
    private class InjectorStartException(val code: String, message: String) : IllegalStateException(message)

    /**
     * Есть ли на ТВ рабочий su.
     *
     * Это только проверка: `id` ничего не меняет на устройстве. Ответ ждём ограниченное
     * время, потому что на части прошивок `su` открывает запрос на экране ТВ и молчит.
     */
    private suspend fun rootAvailable(): Boolean {
        rootProbe?.let { return it }
        val which = shell("which su 2>/dev/null || command -v su 2>/dev/null").output.trim()
        if (which.isEmpty()) {
            rootProbe = false
            return false
        }
        val probe = withTimeoutOrNull(ROOT_PROBE_TIMEOUT_MS) { shell("su -c id") }
        val ok = probe != null && probe.output.contains("uid=0")
        rootProbe = ok
        return ok
    }

    /** Тексты про /dev/uhid и /dev/uinput: нужны, чтобы диагноз был конкретным. */
    private suspend fun probeNodes(): Pair<String, String> {
        nodeInfo?.let { return it }
        val uhid = describeNode("/dev/uhid")
        val uinput = describeNode("/dev/uinput")
        val info = uhid to uinput
        nodeInfo = info
        return info
    }

    private suspend fun describeNode(path: String): String {
        val result = shell("ls -l $path")
        val text = result.output.trim()
        return when {
            text.isEmpty() -> "узла нет"
            text.contains("No such file", ignoreCase = true) -> "узла нет"
            text.contains("Permission denied", ignoreCase = true) -> "нет доступа"
            else -> text.lineSequence().firstOrNull { it.contains(path) }?.trim() ?: text
        }
    }

    private fun escapeInputText(text: String): String {
        val builder = StringBuilder(text.length)
        for (ch in text) {
            when {
                // Пробел для input text — это %s; переводы строк и табы тоже даём пробелом,
                // иначе они разорвали бы команду на устройстве
                ch == ' ' || ch == '\n' || ch == '\r' || ch == '\t' -> builder.append("%s")
                // Остальные управляющие символы печатать нечем — выбрасываем
                ch.code < 0x20 || ch.code == 0x7F -> Unit
                ch in INPUT_TEXT_SPECIALS -> builder.append('\\').append(ch)
                else -> builder.append(ch)
            }
        }
        return builder.toString()
    }

    // "Override size" печатается после "Physical size", поэтому нужно последнее совпадение
    private suspend fun fetchScreenResolution() {
        val output = shell("wm size").output
        val match = Regex("(\\d+)x(\\d+)").findAll(output).lastOrNull() ?: return
        val width = match.groupValues[1].toIntOrNull() ?: return
        val height = match.groupValues[2].toIntOrNull() ?: return
        if (width > 0 && height > 0) {
            screenWidth = width
            screenHeight = height
        }
    }

    private suspend fun refreshAdbKeyboardState() {
        if (!isConnected) {
            adbKeyboardPresent = false
            return
        }
        val output = shell("pm list packages $ADB_KEYBOARD_PACKAGE").output
        adbKeyboardPresent = output.contains(ADB_KEYBOARD_PACKAGE)
    }

    // ---------- Приложения ----------

    suspend fun listPackages(includeSystem: Boolean): Result<List<AppEntry>> =
        withContext(Dispatchers.IO) {
            runCatching {
                    if (!ensureConnected()) throw IllegalStateException(NO_CONNECTION)
                refreshAdbKeyboardState()

                val main = shell(if (includeSystem) "pm list packages" else "pm list packages -3")
                val packageNames = parsePackageLines(main.output)
                // Обрыв связи даёт непустой stderr при пустом списке: это ошибка, а не «пакетов нет»
                if (packageNames.isEmpty() && !main.ok) {
                    throw IllegalStateException(
                        main.output.ifBlank { "Не удалось получить список пакетов" }
                    )
                }

                // Отключённые пакеты нужны для кнопки «разморозить»; -d отдаёт и системные, и сторонние
                val disabled = parsePackageLines(shell("pm list packages -d").output).toSet()
                // Системность берём у самой прошивки: эвристика по префиксу не узнаёт
                // вендорские лаунчеры (com.tcl.*, com.mitv.tvhome, com.amazon.*), и они
                // замораживались бы без подтверждения.
                val systemPackages = parsePackageLines(shell("pm list packages -s").output).toSet()

                packageNames.map { pkg ->
                    AppEntry(
                        packageName = pkg,
                        system = pkg in systemPackages || isSystemPackage(pkg),
                        disabled = pkg in disabled
                    )
                }
            }
        }

    suspend fun launchApp(packageName: String): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            val pkg = packageName.trim()
            if (pkg.isEmpty()) throw IllegalArgumentException("Пустой package name")
            if (!ensureConnected()) throw IllegalStateException(NO_CONNECTION)

            val component = resolveActivity(pkg, "android.intent.category.LAUNCHER")
            if (component != null) {
                val start = shell("am start -n $component")
                val failed = start.output.contains("Error", ignoreCase = true) ||
                    start.output.contains("Exception", ignoreCase = true) ||
                    start.output.contains("does not exist", ignoreCase = true)
                if (start.ok && !failed) return@runCatching Unit
            }

            // Fallback: monkey сам подбирает LAUNCHER-активность
            val monkey = shell("monkey -p $pkg -c android.intent.category.LAUNCHER 1")
            val monkeyFailed = monkey.output.contains("No activities found", ignoreCase = true) ||
                monkey.output.contains("aborted", ignoreCase = true) ||
                monkey.output.contains("Error", ignoreCase = true)
            if (monkey.ok && !monkeyFailed) {
                Unit
            } else {
                throw IllegalStateException(monkey.output.ifBlank { "Не удалось запустить $pkg" })
            }
        }
    }

    suspend fun setEnabled(packageName: String, enabled: Boolean): Result<Unit> =
        withContext(Dispatchers.IO) {
            runCatching {
                val pkg = packageName.trim()
                if (pkg.isEmpty()) throw IllegalArgumentException("Пустой package name")
                if (!ensureConnected()) throw IllegalStateException(NO_CONNECTION)

                val result = shell(if (enabled) "pm enable $pkg" else "pm disable-user --user 0 $pkg")
                // На части прошивок pm пишет вердикт в stderr, поэтому смотрим весь вывод.
                // Важно: "new state: disabled" НЕ должно считаться успешной разморозкой.
                val text = result.output.lowercase(Locale.US)
                val stateEnabled = Regex("new state:\\s*enabled").containsMatchIn(text)
                val stateDisabled = Regex("new state:\\s*disabled").containsMatchIn(text)
                val hasException = text.contains("exception")
                val changed = if (enabled) {
                    stateEnabled || (result.ok && !stateDisabled && !hasException)
                } else {
                    stateDisabled || (result.ok && !stateEnabled && !hasException)
                }

                if (!changed) {
                    throw IllegalStateException(
                        result.output.ifBlank {
                            if (enabled) "Не удалось разморозить $pkg" else "Не удалось заморозить $pkg"
                        }
                    )
                }
            }
        }

    suspend fun uninstall(packageName: String): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            val client = requireClient()
            val pkg = packageName.trim()
            if (pkg.isEmpty()) throw IllegalArgumentException("Пустой package name")

            when (val result = client.uninstall(pkg)) {
                is UninstallResult.Success -> Unit
                is UninstallResult.Failure -> throw IllegalStateException(
                    result.reason.ifBlank {
                        "Не удалось удалить $pkg (exitCode=${result.exitCode})"
                    }
                )
            }
        }
    }

    // ---------- APK и файлы ----------

    suspend fun installApk(uri: Uri): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            val client = requireClient()
            val tempFile = copyUriToCache(uri, "install_${System.currentTimeMillis()}.apk")
            try {
                val packageName = extractPackageName(tempFile)
                when (val result = client.install(tempFile)) {
                    is InstallResult.Success ->
                        if (packageName != null) "APK установлен: $packageName" else "APK успешно установлен"

                    is InstallResult.Failure -> throw IllegalStateException(
                        "Установка APK не удалась: ${result.reason.ifBlank { "причина неизвестна" }}"
                    )
                }
            } finally {
                tempFile.delete()
            }
        }
    }

    suspend fun installAndSetLauncher(
        uri: Uri,
        manualPackageName: String = "",
        freezeStockLauncher: Boolean = false
    ): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            val client = requireClient()
            val tempFile = copyUriToCache(uri, "launcher_${System.currentTimeMillis()}.apk")
            try {
                val packageName = manualPackageName.trim().ifEmpty {
                    extractPackageName(tempFile)
                        ?: throw IllegalStateException("Не удалось определить package name — введите его вручную")
                }

                when (val result = client.install(tempFile)) {
                    is InstallResult.Success -> Unit
                    is InstallResult.Failure -> throw IllegalStateException(
                        "Установка лаунчера не удалась: ${result.reason.ifBlank { "причина неизвестна" }}"
                    )
                }

                val homeActivity = setHomeActivity(packageName)
                val stockInfo = if (freezeStockLauncher) freezeStockLaunchers(packageName) else ""

                shell("am start -a android.intent.action.MAIN -c android.intent.category.HOME")

                buildString {
                    append("Лаунчер активирован: $homeActivity")
                    append(stockInfo)
                }
            } finally {
                tempFile.delete()
            }
        }
    }

    // ---------- Вшитый лаунчер ShadowDeck ----------
    //
    // Сценарий: APK ShadowDeck лежит в assets (его скачивает CI из релиза
    // ShadowLauncher), по кнопке уезжает на ТВ во временный путь, ставится
    // через `pm install -r`, при желании становится главным экраном, а стоковый
    // лаунчер замораживается. Откат — `pm enable` + снова set-home-activity.

    /** Версия вшитого APK. null — сборка без лаунчера (локальная сборка без assets). */
    suspend fun bundledLauncherInfo(): LauncherApkInfo? = withContext(Dispatchers.IO) {
        val file = bundledLauncherFile() ?: return@withContext null
        launcherApkInfo(file)
    }

    /**
     * Что стоит на ТВ. null — пакета нет.
     *
     * Это индикатор, а не действие: любые сбои чтения гасим в null, чтобы
     * вкладка не падала из-за незнакомого формата `dumpsys`.
     */
    suspend fun installedLauncherInfo(
        packageName: String = SHADOWDECK_PACKAGE
    ): LauncherApkInfo? = withContext(Dispatchers.IO) {
        runCatching {
            val dump = shell("dumpsys package $packageName").output
            // На отсутствующем пакете dumpsys честно печатает "Unable to find package".
            if (dump.contains("Unable to find package", ignoreCase = true)) return@runCatching null
            val code = PACKAGE_VERSION_CODE.find(dump)?.groupValues?.get(1)?.toLongOrNull()
                ?: return@runCatching null
            val name = PACKAGE_VERSION_NAME.find(dump)?.groupValues?.get(1)
                ?.takeIf { it.isNotBlank() && it != "null" }
                .orEmpty()
            LauncherApkInfo(packageName, code, name)
        }.getOrNull()
    }

    /**
     * Ставит вшитый ShadowDeck на ТВ.
     *
     * Подпись на телефоне отдельно не сверяем: APK ставится на ТВ, и вердикт по
     * подписи выдаёт сам Android — `INSTALL_FAILED_UPDATE_INCOMPATIBLE`.
     *
     * @param makeHome назначить ShadowDeck главным экраном сразу после установки
     * @param freezeStock заморозить стоковые лаунчеры ТВ (только после удачного set-home)
     */
    suspend fun installBundledLauncher(
        makeHome: Boolean,
        freezeStock: Boolean
    ): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            val apkFile = bundledLauncherFile()
                ?: throw IllegalStateException(NO_BUNDLED_LAUNCHER)
            val info = launcherApkInfo(apkFile)
                ?: throw IllegalStateException("Вшитый лаунчер повреждён: не читается package info")
            val client = requireClient()

            try {
                when (val pushed = client.push(apkFile, REMOTE_SHADOWDECK_APK, PUSH_MODE, System.currentTimeMillis())) {
                    is SyncResult.Success -> Unit
                    is SyncResult.Failure -> throw IllegalStateException(
                        "Не удалось отправить лаунчер на ТВ: " +
                            pushed.reason.ifBlank { "причина неизвестна" }
                    )
                }
                val install = shell("pm install -r $REMOTE_SHADOWDECK_APK")
                // exitCode у pm install не показатель: отказ тоже приходит с нулём.
                // «Failure» проверяем отдельно — слово Success в выводе бывает и рядом с ним.
                val installed = install.output.contains("Success") &&
                    !install.output.contains("Failure")
                if (!installed) {
                    throw IllegalStateException(installFailureText(install.output))
                }
            } finally {
                // Временный файл на ТВ не нужен ни при успехе, ни при ошибке.
                runCatching { shell("rm -f $REMOTE_SHADOWDECK_APK") }
            }

            // pm install мог ответить Success для split/чужого пакета — проверяем факт.
            if (!shell("pm path ${info.packageName}").output.contains("package:")) {
                throw IllegalStateException(
                    "pm install сообщил об успехе, но ${info.packageName} на ТВ не найден"
                )
            }

            val homeActivity = if (makeHome) setHomeActivity(info.packageName) else null
            val stockInfo = if (freezeStock) freezeStockLaunchers(info.packageName) else ""
            if (homeActivity != null) {
                shell("am start -a android.intent.action.MAIN -c android.intent.category.HOME")
            }

            buildString {
                append("ShadowDeck ${info.title} установлен")
                if (homeActivity != null) append(", главный экран: $homeActivity")
                append(stockInfo)
            }
        }
    }

    /** Назначить главным экраном уже установленный ShadowDeck — без переустановки. */
    suspend fun makeShadowDeckHome(): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            requireClient()
            val installed = installedLauncherInfo()
                ?: throw IllegalStateException(
                    "ShadowDeck на ТВ не установлен — сначала установите вшитый лаунчер"
                )
            val homeActivity = setHomeActivity(installed.packageName)
            shell("am start -a android.intent.action.MAIN -c android.intent.category.HOME")
            "Главный экран: $homeActivity (ShadowDeck ${installed.title})"
        }
    }

    /**
     * Откат на стоковый лаунчер: разморозить, назначить главным, запустить HOME.
     *
     * Ничего не удаляем: если стокового лаунчера на ТВ нет, честно говорим об этом,
     * а не оставляем пользователя без домашнего экрана.
     */
    suspend fun restoreStockLauncher(): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            requireClient()

            val present = STOCK_LAUNCHERS.filter { stock ->
                shell("pm path $stock").output.contains("package:")
            }
            if (present.isEmpty()) {
                throw IllegalStateException(
                    "На ТВ не найден стоковый лаунчер (${STOCK_LAUNCHERS.joinToString()}). " +
                        "Возможно, он удалён прошивкой — вернуть домашний экран можно только восстановлением системы."
                )
            }

            val enabled = mutableListOf<String>()
            for (stock in present) {
                // pm enable на уже включённом пакете безвреден и возвращает его в строй
                // после нашей же заморозки.
                shell("pm enable $stock")
                enabled += stock
            }

            var chosen: String? = null
            val failures = StringBuilder()
            for (stock in enabled) {
                val home = resolveActivity(stock, "android.intent.category.HOME") ?: continue
                val setHome = shell("cmd package set-home-activity $home")
                if (setHome.ok) {
                    chosen = home
                    break
                }
                failures.append("\n$stock: ").append(
                    setHome.output.ifBlank { "команда set-home-activity отклонена" }
                )
            }
            val homeActivity = chosen ?: throw IllegalStateException(
                "Не удалось назначить стоковый лаунчер главным:$failures"
            )

            shell("am start -a android.intent.action.MAIN -c android.intent.category.HOME")

            buildString {
                append("Домашний экран вернулся системе: $homeActivity")
                append("\nРазморожено: ${enabled.joinToString()}")
            }
        }
    }

    /**
     * Сравнить установленный ShadowDeck с вшитым.
     *
     * Понижать версию Android не даст (`INSTALL_FAILED_VERSION_DOWNGRADE`),
     * поэтому такой случай описываем словами и предлагаем «Сделать главным».
     */
    suspend fun checkShadowDeckUpdate(): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            requireClient()
            val bundled = bundledLauncherInfo()
                ?: throw IllegalStateException(NO_BUNDLED_LAUNCHER)
            val installed = installedLauncherInfo()
            when {
                installed == null ->
                    "ShadowDeck на ТВ не установлен. В этой сборке — ${bundled.title}."
                installed.versionCode == bundled.versionCode ->
                    "Обновление не нужно: на ТВ и в сборке одна версия — ${installed.title}."
                installed.versionCode > bundled.versionCode ->
                    "На ТВ новее, чем в сборке: ${installed.title} против ${bundled.title}. " +
                        "Понижать версию нельзя — можно назначить установленную главным экраном."
                else ->
                    "Доступно обновление: на ТВ ${installed.title}, в сборке ${bundled.title}. " +
                        "Нажмите «Установить ShadowDeck»."
            }
        }
    }

    /** assets/shadowdeck.apk → файл в cache: PackageManager и push умеют только с файлом. */
    private fun bundledLauncherFile(): File? {
        val assetNames = runCatching { context.assets.list("")?.toList() }.getOrNull()
        if (assetNames?.contains(SHADOWDECK_ASSET) != true) return null
        // Имя с versionCode: после обновления приложения старый cache-файл не должен
        // выдавать себя за новый вшитый APK.
        val target = File(context.cacheDir, "shadowdeck-${BuildConfig.VERSION_CODE}.apk")
        synchronized(launcherCopyLock) {
            if (target.isFile && target.length() > 0) return target
            return runCatching {
                // Копируем во временный файл и переименовываем: параллельный вызов
                // не должен увидеть недописанный APK.
                val tmp = File(context.cacheDir, "shadowdeck-bundled.tmp")
                context.assets.open(SHADOWDECK_ASSET).use { source ->
                    tmp.outputStream().use { destination -> source.copyTo(destination) }
                }
                if (!tmp.renameTo(target)) {
                    tmp.copyTo(target, overwrite = true)
                    tmp.delete()
                }
                target.takeIf { it.isFile && it.length() > 0 }
            }.getOrNull()
        }
    }

    private fun launcherApkInfo(file: File): LauncherApkInfo? = runCatching {
        val info = context.packageManager.getPackageArchiveInfo(file.absolutePath, 0)
            ?: return@runCatching null
        @Suppress("DEPRECATION")
        val code = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            info.longVersionCode
        } else {
            info.versionCode.toLong()
        }
        LauncherApkInfo(
            packageName = info.packageName ?: return@runCatching null,
            versionCode = code,
            versionName = info.versionName?.trim().orEmpty()
        )
    }.getOrNull()

    /** Текст отказа `pm install` — по коду ошибки, а не по простыне вывода. */
    private fun installFailureText(rawOutput: String): String {
        val text = rawOutput.trim()
        val code = Regex("INSTALL_FAILED_[A-Z_]+").find(text)?.value
        return when {
            text.contains("INSTALL_FAILED_VERSION_DOWNGRADE") ->
                "На ТВ уже стоит более новая версия ShadowDeck — понижать её нельзя. " +
                    "Оставьте установленную: кнопка «Сделать главным» назначит её домашним экраном."

            text.contains("INSTALL_FAILED_UPDATE_INCOMPATIBLE") ->
                "На ТВ стоит ShadowDeck с другой подписью (сборка из другого источника), " +
                    "Android не даёт обновить её поверх. Удалите пакет на ТВ и установите вшитый заново."

            text.contains("INSTALL_FAILED_ALREADY_EXISTS") ->
                "ShadowDeck уже установлен на ТВ. Обновление поверх не удалось — " +
                    "удалите пакет на ТВ и установите вшитый заново."

            text.contains("INSTALL_FAILED_INSUFFICIENT_STORAGE") ->
                "На ТВ не хватает места для установки ShadowDeck — освободите память и повторите."

            !code.isNullOrBlank() -> "pm install отказал: $code\n$text"

            else -> "pm install отказал: ${text.ifBlank { "пустой ответ" }}"
        }
    }

    /** Назначить HOME-компонент пакета главным. Возвращает выбранный компонент. */
    private suspend fun setHomeActivity(packageName: String): String {
        val homeActivity = resolveActivity(packageName, "android.intent.category.HOME")
            ?: throw IllegalStateException("В пакете $packageName не найдена HOME-активность")

        val setHome = shell("cmd package set-home-activity $homeActivity")
        // На части прошивок команды нет или она отклоняется. Проверяем ДО заморозки:
        // иначе стоковый лаунчер уже отключён, а ТВ остаётся без HOME-экрана.
        if (!setHome.ok) {
            throw IllegalStateException(
                "Не удалось назначить лаунчер главным: " +
                    setHome.output.ifBlank { "команда set-home-activity отклонена" }
            )
        }
        return homeActivity
    }

    /** Заморозить стоковые лаунчеры. Возвращает строки-отчёт для статуса. */
    private suspend fun freezeStockLaunchers(keepPackage: String): String {
        val report = StringBuilder()
        for (stock in STOCK_LAUNCHERS) {
            if (stock == keepPackage) continue
            val frozen = shell("pm disable-user --user 0 $stock")
            val frozenText = frozen.output.lowercase(Locale.US)
            // «Exception occurred…» тоже содержит слово disabled-контекста,
            // поэтому исключение проверяем отдельно.
            if (frozenText.contains("disabled") && !frozenText.contains("exception")) {
                report.append("\nОтключён стоковый: $stock")
            }
        }
        return report.toString()
    }

    suspend fun pushFile(uri: Uri, remoteDir: String = "/sdcard/Download"): Result<String> =
        withContext(Dispatchers.IO) {
            runCatching {
                val client = requireClient()
                val fileName = resolveFileName(uri, "tvadb_${System.currentTimeMillis()}.bin")
                val dir = remoteDir.trim().trimEnd('/').ifEmpty { "/sdcard/Download" }
                val tempFile = copyUriToCache(uri, "push_${System.currentTimeMillis()}.bin")
                try {
                    val remotePath = "$dir/$fileName"
                    when (val result = client.push(tempFile, remotePath, mode = PUSH_MODE)) {
                        is SyncResult.Success -> "Файл отправлен в $remotePath"
                        is SyncResult.Failure -> throw IllegalStateException(
                            "Не удалось отправить файл: ${result.reason.ifBlank { "причина неизвестна" }}"
                        )
                    }
                } finally {
                    tempFile.delete()
                }
            }
        }

    // ---------- Инструменты ----------

    suspend fun getDeviceStats(): DeviceStats = withContext(Dispatchers.IO) {
        val model = shell("getprop ro.product.model").output.trim().ifEmpty { "Неизвестно" }
        val manufacturer = shell("getprop ro.product.manufacturer").output.trim().ifEmpty { "Неизвестно" }
        val androidVersion = shell("getprop ro.build.version.release").output.trim().ifEmpty { "?" }

        DeviceStats(
            model = model,
            manufacturer = manufacturer,
            androidVersion = androidVersion,
            resolution = if (screenWidth > 0 && screenHeight > 0) "${screenWidth}x${screenHeight}" else "Н/Д",
            tempCelsius = readTemperatureCelsius(),
            ramInfo = readRamInfo(),
            storageInfo = readStorageInfo()
        )
    }

    fun localSubnetPrefix(): String {
        val fallback = "192.168.1"
        return runCatching {
            val interfaces = NetworkInterface.getNetworkInterfaces() ?: return@runCatching fallback
            while (interfaces.hasMoreElements()) {
                val iface = interfaces.nextElement()
                if (!iface.isUp || iface.isLoopback) continue
                val addresses = iface.inetAddresses
                while (addresses.hasMoreElements()) {
                    val address = addresses.nextElement()
                    if (address is Inet4Address && !address.isLoopbackAddress && !address.isLinkLocalAddress) {
                        val ip = address.hostAddress ?: continue
                        val parts = ip.split(".")
                        if (parts.size == 4) {
                            return@runCatching "${parts[0]}.${parts[1]}.${parts[2]}"
                        }
                    }
                }
            }
            fallback
        }.getOrDefault(fallback)
    }

    suspend fun scanNetwork(
        onProgress: (done: Int, total: Int) -> Unit = { _, _ -> }
    ): List<String> = withContext(Dispatchers.IO) {
        val prefix = localSubnetPrefix()
        val semaphore = Semaphore(SCAN_PARALLELISM)

        val jobs = (1..SCAN_TOTAL_HOSTS).map { host ->
            async {
                semaphore.withPermit {
                    // Отмена должна срабатывать до сети, а не после 254 таймаутов
                    currentCoroutineContext().ensureActive()
                    val ip = "$prefix.$host"
                    if (isPortOpen(ip)) ip else null
                }
            }
        }

        val found = mutableListOf<String>()
        jobs.forEachIndexed { index, job ->
            job.await()?.let { found.add(it) }
            val done = index + 1
            // Прогресс после каждой пачки, чтобы UI не дёргался на каждом адресе
            if (done % 16 == 0 || done == SCAN_TOTAL_HOSTS) onProgress(done, SCAN_TOTAL_HOSTS)
        }

        found.sortedBy { it.substringAfterLast('.').toIntOrNull() ?: 0 }
    }

    // ---------- Приватные помощники ----------

    /**
     * Гарантирует живой сокет, поднимая его при необходимости.
     *
     * Нужно операциям, которым важен сам клиент dadb: без этого после обрыва
     * связи вкладка приложений просто отвечала бы «Нет подключения к ТВ»,
     * хотя переподключение решает вопрос за секунду.
     */
    private suspend fun ensureConnected(): Boolean {
        if (dadb != null) return true
        return reconnect()
    }

    private suspend fun requireClient(): Dadb =
        dadb ?: (if (reconnect()) dadb else null)
            ?: throw IllegalStateException(NO_CONNECTION)

    private fun getOrCreateKeyPair(): AdbKeyPair {
        keyPair?.let { return it }

        val privateKey = File(context.filesDir, "adbkey")
        val publicKey = File(context.filesDir, "adbkey.pub")
        if (!privateKey.exists() || privateKey.length() == 0L ||
            !publicKey.exists() || publicKey.length() == 0L
        ) {
            AdbKeyPair.generate(privateKey, publicKey)
        }

        // Битый/недописанный ключ — одна попытка перегенерировать
        val loaded = try {
            AdbKeyPair.read(privateKey, publicKey)
        } catch (t: Throwable) {
            AdbKeyPair.generate(privateKey, publicKey)
            AdbKeyPair.read(privateKey, publicKey)
        }

        keyPair = loaded
        return loaded
    }

    private fun copyUriToCache(uri: Uri, fileName: String): File {
        val target = File(context.cacheDir, fileName)
        val input = context.contentResolver.openInputStream(uri)
            ?: throw IllegalStateException("Не удалось прочитать выбранный файл")
        try {
            input.use { source ->
                target.outputStream().use { destination -> source.copyTo(destination) }
            }
        } catch (t: Throwable) {
            target.delete()
            throw t
        }
        return target
    }

    private fun resolveFileName(uri: Uri, fallback: String): String {
        runCatching {
            context.contentResolver.query(uri, null, null, null, null)?.use { cursor ->
                val index = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                if (index >= 0 && cursor.moveToFirst()) {
                    val name = cursor.getString(index)
                    if (!name.isNullOrBlank()) {
                        // Отсекаем "путь" из имени, чтобы не уехать в другой каталог на ТВ
                        val safe = name.substringAfterLast('/').substringAfterLast('\\').trim()
                        if (safe.isNotEmpty()) return safe
                    }
                }
            }
        }
        return fallback
    }

    private fun extractPackageName(apkFile: File): String? = runCatching {
        context.packageManager.getPackageArchiveInfo(apkFile.absolutePath, 0)?.packageName
    }.getOrNull()

    private fun parsePackageLines(output: String): List<String> =
        output.lines()
            .map { it.trim() }
            .filter { it.startsWith("package:") }
            .map { it.removePrefix("package:").trim() }
            .filter { it.isNotEmpty() }
            .distinct()
            .sorted()

    // Эвристика: этого достаточно, чтобы отделить системный хлам от пользовательских APK
    private fun isSystemPackage(packageName: String): Boolean =
        packageName == "android" ||
            packageName.startsWith("android.") ||
            packageName.startsWith("com.android.") ||
            packageName.startsWith("com.google.")

    // --brief печатает только компонент. Без -a MAIN resolve-activity может вернуть
    // не ту активность (в т.ч. чужой обработчик), поэтому action задаём явно.
    private suspend fun resolveActivity(packageName: String, category: String): String? =
        shell(
            "cmd package resolve-activity --brief -a android.intent.action.MAIN " +
                "-c $category $packageName"
        )
            .output
            .lines()
            .map { it.trim() }
            .lastOrNull { it.contains("/") && !it.startsWith("priority=") }

    private fun isPortOpen(
        ip: String,
        port: Int = DEFAULT_SCAN_PORT,
        timeoutMs: Int = SCAN_TIMEOUT_MS
    ): Boolean = runCatching {
        Socket().use { socket ->
            socket.connect(InetSocketAddress(ip, port), timeoutMs)
            true
        }
    }.getOrDefault(false)

    // Температура: перебираем зоны и берём первую «процессорную» (soc/cpu/cluster/big),
    // fallback — первая читаемая зона. Всё одним shell-запросом, чтобы не гонять 20 команд.
    private suspend fun readTemperatureCelsius(): String {
        val dump = shell(
            "for z in /sys/class/thermal/thermal_zone*; " +
                "do echo \"\$z|\$(cat \$z/type 2>/dev/null)|\$(cat \$z/temp 2>/dev/null)\"; done"
        ).output

        val keywords = listOf("soc", "cpu", "cluster", "big")
        var firstReadable: Long? = null
        var preferred: Long? = null

        for (line in dump.lines()) {
            val parts = line.trim().split("|")
            if (parts.size != 3) continue
            val type = parts[1].trim().lowercase(Locale.US)
            val raw = parts[2].trim().toLongOrNull() ?: continue
            if (raw <= 0L) continue // 0/минус — зона не отдаёт температуру

            if (firstReadable == null) firstReadable = raw
            if (keywords.any { type.contains(it) }) {
                preferred = maxOf(preferred ?: 0L, raw)
            }
        }

        return when (val value = preferred ?: firstReadable) {
            null -> "Н/Д"
            else -> if (value >= 1000L) {
                String.format(Locale.US, "%.1f °C", value / 1000.0) // миллиградусы
            } else {
                "$value °C" // некоторые прошивки отдают уже градусы
            }
        }
    }

    private suspend fun readRamInfo(): String {
        val meminfo = shell("cat /proc/meminfo").output
        val totalKb = Regex("MemTotal:\\s+(\\d+)").find(meminfo)?.groupValues?.get(1)?.toLongOrNull()
        val availableKb = Regex("MemAvailable:\\s+(\\d+)").find(meminfo)?.groupValues?.get(1)?.toLongOrNull()
        if (totalKb == null || availableKb == null || totalKb <= 0L) return "Н/Д"

        val totalMb = totalKb / 1024
        val usedMb = (totalKb - availableKb).coerceAtLeast(0L) / 1024
        return "$usedMb / $totalMb МБ"
    }

    private suspend fun readStorageInfo(): String {
        val rows = shell("df -h /data").output.lines()
            .map { it.trim().split(WHITESPACE) }
            .filter { it.isNotEmpty() }

        // Берём строку данных: первое поле — файловая система (содержит "/"), а не заголовок
        val row = rows.lastOrNull { it.size >= 4 && it[0].contains("/") } ?: return "Н/Д"
        return "Свободно ${row[3]} из ${row[1]}"
    }
}
