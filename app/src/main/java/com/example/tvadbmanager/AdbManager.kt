package com.example.tvadbmanager

import android.content.Context
import android.net.Uri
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

private const val NO_CONNECTION = "Нет подключения к ТВ"
private const val ADB_KEYBOARD_PACKAGE = "com.android.adbkeyboard"
private const val ADB_KEYBOARD_IME = "com.android.adbkeyboard/.AdbIME"

// Инжектор мыши: dex везём в assets, по подключению кладём на ТВ и запускаем.
private const val MOUSE_DEX_ASSET = "tvmouse.dex"
private const val REMOTE_MOUSE_DEX = "/data/local/tmp/tvmouse.dex"
private const val REMOTE_MOUSE_SCRIPT = "/data/local/tmp/tvmouse.sh"
private const val MOUSE_START_TIMEOUT_MS = 6000L
private const val MOUSE_READY_PREFIX = "READY"

// 420 == 0644. Явный mode обязателен: push() по умолчанию вызывает readMode(),
// который читает "unix:mode" через java.nio.file и на Android вообще может бросить.
private const val PUSH_MODE = 420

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
        onNotice: (String) -> Unit = {}
    ): Result<MouseInjector> = withContext(Dispatchers.IO) {
        runCatching {
            try {
                startInjectorOnce(onDead, onNotice)
            } catch (t: Throwable) {
                // Первый же push после обрыва падает с «connection lost»: поднимаем
                // инжектор уже на свежем сокете, а не оставляем мышь мёртвой
                if (!isLinkFailure(t)) throw t
                invalidate(t)
                if (!reconnect()) throw IllegalStateException(LINK_LOST_MESSAGE, t)
                startInjectorOnce(onDead, onNotice)
            }
        }
    }

    private suspend fun startInjectorOnce(
        onDead: (String) -> Unit,
        onNotice: (String) -> Unit
    ): MouseInjector {
        val client = dadb ?: throw AdbConnectionClosedException(NO_CONNECTION)

        // dex крошечный, поэтому обновляем его при каждом подключении:
        // после обновления приложения на ТВ не остаётся старая версия.
        val dexFile = File(context.cacheDir, MOUSE_DEX_ASSET)
        context.assets.open(MOUSE_DEX_ASSET).use { asset ->
            dexFile.outputStream().use { output -> asset.copyTo(output) }
        }
        pushOrThrow(client, dexFile, REMOTE_MOUSE_DEX)

        // Скрипт вместо длинной команды: в `exec:` кавычки пришлось бы
        // экранировать дважды, а так ADB видит ровно "sh /data/local/tmp/tvmouse.sh".
        val scriptFile = File(context.cacheDir, "tvmouse.sh")
        scriptFile.writeText(
            "CLASSPATH=$REMOTE_MOUSE_DEX exec app_process /system/bin " +
                "com.example.tvmouse.MouseServer $screenWidth $screenHeight\n"
        )
        pushOrThrow(client, scriptFile, REMOTE_MOUSE_SCRIPT)

        val stream = client.open("exec:sh $REMOTE_MOUSE_SCRIPT")
        try {
            awaitInjectorReady(stream, MOUSE_START_TIMEOUT_MS)
        } catch (t: Throwable) {
            runCatching { stream.close() }
            throw t
        }
        return MouseInjector(stream, screenWidth, screenHeight, onDead, onNotice)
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
     * Ждёт строку `READY` от инжектора и возвращает её.
     *
     * Вывод `app_process` редко бывает чистым: линкер и сам runtime печатают
     * предупреждения до нашей строки. Раньше любая такая строка считалась
     * отказом инжектора — теперь посторонние строки пропускаем, а последнюю
     * непустую оставляем для сообщения об ошибке.
     *
     * Зависший exec-поток без таймаута держал бы подключение вечно.
     */
    private fun awaitInjectorReady(stream: AdbStream, timeoutMs: Long): String {
        var ready: String? = null
        var failure: String? = null
        var lastLine: String? = null
        val latch = CountDownLatch(1)
        Thread {
            try {
                while (true) {
                    val line = stream.source.readUtf8Line() ?: break
                    val text = line.trim()
                    if (text.isEmpty()) continue
                    if (text.startsWith(MOUSE_READY_PREFIX)) {
                        ready = text
                        break
                    }
                    lastLine = text
                    // FATAL — окончательный отказ, ждать остаток таймаута незачем
                    if (text.contains("FATAL", ignoreCase = true)) {
                        failure = text
                        break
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
            throw IllegalStateException("Инжектор мыши не ответил за $timeoutMs мс")
        }
        throw IllegalStateException(
            "Инжектор мыши на ТВ не запустился: ${failure ?: lastLine ?: "процесс завершился молча"}"
        )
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

                var stockInfo = ""
                if (freezeStockLauncher) {
                    val stockLaunchers = listOf(
                        "com.google.android.tvlauncher",
                        "com.google.android.apps.tv.launcherx",
                        "com.android.tv.launcher"
                    )
                    for (stock in stockLaunchers) {
                        if (stock == packageName) continue
                        val frozen = shell("pm disable-user --user 0 $stock")
                        val frozenText = frozen.output.lowercase(Locale.US)
                        // «Exception occurred…» тоже содержит слово disabled-контекста,
                        // поэтому исключение проверяем отдельно.
                        if (frozenText.contains("disabled") && !frozenText.contains("exception")) {
                            stockInfo += "\nОтключён стоковый: $stock"
                        }
                    }
                }

                shell("am start -a android.intent.action.MAIN -c android.intent.category.HOME")

                buildString {
                    append("Лаунчер активирован: $homeActivity")
                    if (setHome.output.isNotBlank()) append('\n').append(setHome.output.trim())
                    append(stockInfo)
                }
            } finally {
                tempFile.delete()
            }
        }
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
