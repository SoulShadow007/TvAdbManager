package com.example.tvadbmanager

import android.os.SystemClock
import dadb.AdbStream
import java.io.Closeable
import java.util.Locale
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.locks.ReentrantLock

/**
 * Живой канал к инжектору мыши на ТВ.
 *
 * Инжектор запускается один раз и поднимает на телевизоре виртуальное HID-устройство
 * (`uhid`), поэтому на экране ТВ появляется обычный системный курсор, а кнопки и колесо
 * ведут себя как у настоящей USB-мыши. Если прошивка не пускает виртуальную мышь,
 * сервер честно сообщает режим (`hover`/`touch`) — канал работает, но стрелки не будет.
 *
 * Движение склеивается по 8 мс, но остаток уходит сам: писатель просыпается по сигналу
 * и досылает накопленное сразу, как только палец остановился, — не нужно ждать отрыва.
 *
 * Кнопки (`D`/`U`/`C`/`R`) и колесо идут отдельной очередью и никогда не выбрасываются
 * ради движения: потерянный `D` превращал бы клик в «ничего не произошло».
 *
 * Сокет в мёртвой сети «залипает» до десяти секунд, поэтому тачпад только кладёт команду
 * в очередь и сразу свободен — пишет отдельный поток.
 */
class MouseInjector(
    private val stream: AdbStream,
    val screenWidth: Int,
    val screenHeight: Int,
    initialMode: String,
    /** Строки `INFO` из handshake: версия Android, uid/root, доступ к узлам. */
    val startupLines: List<String>,
    /** Канал умер: старый инжектор уже не оживить, экран поднимет новый. */
    private val onDead: (String) -> Unit = {},
    /** Инжектор пожаловался изнутри ТВ — эту строку полезно показать в интерфейсе. */
    private val onNotice: (String) -> Unit = {},
    /** Режим сменился на ходу (например, uhid → hover): об этом надо сказать пользователю. */
    private val onModeChange: (String) -> Unit = {}
) : Closeable {

    companion object {
        /** Режим системного курсора: стрелку рисует сам Android TV. */
        const val MODE_UHID = "uhid"

        /** Виртуальная мышь через uinput (тот же системный курсор, другой слой). */
        const val MODE_UINPUT = "uinput"

        /** Наведение без курсора: прошивка не пускает виртуальную мышь. */
        const val MODE_HOVER = "hover"

        /** Касания без курсора: последний резерв. */
        const val MODE_TOUCH = "touch"

        /** Инжектор не поднялся. */
        const val MODE_BLOCKED = "blocked"

        /** Минимальный интервал между командами движения, мс. */
        private const val MOVE_INTERVAL_MS = 8L

        /** Кнопки и колесо: очередь маленькая, но их не выбрасываем. */
        private const val CONTROL_CAPACITY = 64
    }

    private val lock = ReentrantLock()
    private val signal = lock.newCondition()

    private val closed = AtomicBoolean(false)

    private val controls = ArrayDeque<String>()

    private var pendingDx = 0f
    private var pendingDy = 0f
    private var lastMoveAt = 0L

    /** Режим, о котором сервер сказал в READY; дальше его может сменить строка MODE. */
    @Volatile
    var mode: String = initialMode
        private set

    /** Сколько событий сервер принял и сколько отклонил (по PONG). */
    @Volatile
    private var sentEvents = 0L

    @Volatile
    private var failedEvents = 0L

    /** Когда последний раз пришёл PONG: по нему видно, что канал реально работает. */
    @Volatile
    private var lastAckAt = 0L

    /** Дополнительные строки INFO, пришедшие уже после READY. */
    private val runtimeInfo = mutableListOf<String>()

    /** Канал ещё живой: по нему решается, слать ping или перезапускать инжектор. */
    val isAlive: Boolean get() = !closed.get()

    /** Системный курсор действительно рисует ТВ — только для uhid/uinput. */
    val systemCursor: Boolean
        get() = mode == MODE_UHID || mode == MODE_UINPUT

    /**
     * Подтверждены ли события: сервер ответил PONG, а в ответе нет отказов.
     *
     * `null` — проверки ещё не было (нажатий не было или ping не успел вернуться).
     */
    val eventsConfirmed: Boolean?
        get() {
            if (lastAckAt == 0L) return null
            return failedEvents == 0L
        }

    init {
        startWriter()
        startReader()
    }

    // ------------------------------------------------------------- команды

    /** Сдвигает указатель: dx/dy — на сколько ПИКСЕЛЕЙ экрана ТВ должен пройти курсор. */
    fun move(dx: Float, dy: Float) {
        if (closed.get()) return
        if (dx == 0f && dy == 0f) return
        lock.lock()
        try {
            pendingDx += dx
            pendingDy += dy
            signal.signalAll()
        } finally {
            lock.unlock()
        }
    }

    /**
     * Досылает накопленный остаток немедленно: палец оторвался или начинается клик.
     *
     * Срок сбрасывается в ноль, поэтому писатель отправит движение раньше любых
     * кнопок: клик должен случиться там, куда курсор уже доехал, а не там, где был.
     */
    fun flush() {
        if (closed.get()) return
        lock.lock()
        try {
            if (pendingDx == 0f && pendingDy == 0f) return
            // Срок следующей отправки уже наступил — писатель отправит сразу.
            lastMoveAt = 0L
            signal.signalAll()
        } finally {
            lock.unlock()
        }
    }

    fun click() {
        flush()
        sendControl("C")
    }

    /** Правый клик: меню/контекст в приложениях ТВ. */
    fun rightClick() {
        flush()
        sendControl("R")
    }

    fun press() {
        flush()
        sendControl("D")
    }

    fun release() {
        flush()
        sendControl("U")
    }

    /**
     * Колесо мыши: положительное значение прокручивает содержимое вниз.
     * Дробные «щелчки» копятся на ТВ, поэтому микро-движение двумя пальцами тоже работает.
     */
    fun scroll(steps: Float) {
        if (steps == 0f) return
        flush()
        sendControl(String.format(Locale.US, "S %.3f", steps))
    }

    /**
     * Проверка канала: мёртвый сокет отваливается на записи, и мы узнаём об этом
     * раньше, чем пользователь начнёт водить пальцем. Сервер отвечает `PONG`
     * со счётчиками — по ним видно, принимает ли он события на самом деле.
     */
    fun ping() {
        sendControl("P")
    }

    // ---------------------------------------------------------- диагностика

    /** Многострочный отчёт о том, как поднялась мышь: его показывает карточка «Диагностика». */
    fun diagnosticsLines(): List<String> {
        val lines = mutableListOf<String>()
        lines.addAll(startupLines)
        val extra = synchronized(runtimeInfo) { runtimeInfo.toList() }
        lines.addAll(extra)
        lock.lock()
        try {
            val now = SystemClock.elapsedRealtime()
            val lastMove = lastAckAt
            if (lastMove > 0L) {
                lines.add("события: ${eventsText()}, ответ ${(now - lastMove) / 1000} с назад")
            }
        } finally {
            lock.unlock()
        }
        if (systemCursor) {
            lines.add("указатель: системный, стрелку рисует Android TV")
        } else {
            lines.add("указатель: без стрелки — прошивка не принимает виртуальную мышь")
        }
        lines.add("канал: exec:, экран $screenWidth×$screenHeight")
        return lines
    }

    /** Короткая строка «принимает ли инжектор события» — для карточки состояния. */
    fun eventsText(): String = when {
        lastAckAt == 0L -> "ещё не проверялись"
        failedEvents == 0L -> "приняты (отправлено $sentEvents, отказов 0)"
        else -> "отказов $failedEvents из ${sentEvents + failedEvents}"
    }

    // ------------------------------------------------------------- писатель

    private fun startWriter() {
        Thread {
            try {
                while (true) {
                    val command = nextCommand()
                    if (closed.get()) return@Thread
                    // dadb лочит запись внутри себя, поэтому команды не перемешиваются
                    stream.sink.writeUtf8(command).writeByte('\n'.code).flush()
                }
            } catch (t: Throwable) {
                markDead(t.message)
            }
        }.apply {
            isDaemon = true
            name = "tvmouse-writer"
        }.start()
    }

    /**
     * Что отправить следующим.
     *
     * Приоритет: движение, которое уже пора или которое велел дослать `flush()` →
     * кнопки/колесо → движение по сроку. Если ждать нечего, поток спит до первого
     * события — таймера нет, поэтому «остаток при остановке пальца» уходит на
     * ближайшем пробуждении (`flush()` обнуляет срок).
     *
     * Движение раньше кнопок именно при `flush()`: иначе `C`/`R` обгоняли последний
     * `M`, и клик приходился на прежнюю позицию курсора.
     */
    private fun nextCommand(): String {
        lock.lock()
        try {
            while (true) {
                if (closed.get()) return "Q"
                val now = SystemClock.elapsedRealtime()
                if (lastMoveAt == 0L && (pendingDx != 0f || pendingDy != 0f)) {
                    return takeMoveLocked(now)
                }
                controls.removeFirstOrNull()?.let { return it }
                if (pendingDx != 0f || pendingDy != 0f) {
                    val due = lastMoveAt + MOVE_INTERVAL_MS
                    if (now >= due) {
                        return takeMoveLocked(now)
                    }
                    signal.await((due - now).coerceAtLeast(1L), TimeUnit.MILLISECONDS)
                    continue
                }
                signal.await()
            }
        } finally {
            lock.unlock()
        }
    }

    private fun takeMoveLocked(now: Long): String {
        val dx = pendingDx
        val dy = pendingDy
        pendingDx = 0f
        pendingDy = 0f
        lastMoveAt = now
        return String.format(Locale.US, "M %.2f %.2f", dx, dy)
    }

    private fun sendControl(command: String) {
        if (closed.get()) return
        lock.lock()
        try {
            if (controls.size >= CONTROL_CAPACITY) {
                // Движение сюда не попадает, значит очередь забита колесом:
                // жертвуем первым «S», а не нажатием кнопки.
                val wheel = controls.indexOfFirst { it.startsWith("S") }
                if (wheel >= 0) controls.removeAt(wheel) else controls.removeFirstOrNull()
            }
            controls.addLast(command)
            signal.signalAll()
        } finally {
            lock.unlock()
        }
    }

    // --------------------------------------------------------------- читатель

    private fun startReader() {
        Thread {
            try {
                while (!closed.get()) {
                    val line = stream.source.readUtf8Line() ?: break
                    val text = line.trim()
                    if (text.isEmpty()) continue
                    when {
                        text.startsWith("PONG") -> handlePong(text)
                        text.startsWith("MODE") -> handleMode(text)
                        text.startsWith("INFO") -> addInfo(text.removePrefix("INFO").trim())
                        text.startsWith("ERR") || text.startsWith("FATAL") -> onNotice(text)
                    }
                }
                // stdout закрылся — процесс-инжектор на ТВ больше не работает
                markDead("инжектор на ТВ завершился")
            } catch (t: Throwable) {
                markDead(t.message)
            }
        }.apply {
            isDaemon = true
            name = "tvmouse-drain"
        }.start()
    }

    /** `PONG mode=uhid sent=12 failed=0` — единственное доказательство, что события доходят. */
    private fun handlePong(text: String) {
        var newMode: String? = null
        var sent = 0L
        var failed = 0L
        for (token in text.split(' ')) {
            val key = token.substringBefore('=', "")
            val value = token.substringAfter('=', "")
            if (value.isEmpty()) continue
            when (key) {
                "mode" -> newMode = value
                "sent" -> sent = value.toLongOrNull() ?: 0L
                "failed" -> failed = value.toLongOrNull() ?: 0L
            }
        }
        lock.lock()
        try {
            sentEvents = sent
            failedEvents = failed
            lastAckAt = SystemClock.elapsedRealtime()
        } finally {
            lock.unlock()
        }
        newMode?.let { applyMode(it) }
    }

    /** `MODE hover` — сервер сменил слой на ходу и не скрывает это. */
    private fun handleMode(text: String) {
        val value = text.removePrefix("MODE").trim().substringBefore(' ')
        if (value.isNotEmpty()) applyMode(value)
    }

    private fun applyMode(value: String) {
        if (value == mode) return
        mode = value
        onModeChange(value)
    }

    private fun addInfo(text: String) {
        if (text.isEmpty()) return
        synchronized(runtimeInfo) {
            runtimeInfo.add(text)
            if (runtimeInfo.size > 12) runtimeInfo.removeAt(0)
        }
    }

    private fun markDead(reason: String?) {
        if (!closed.compareAndSet(false, true)) return
        lock.lock()
        try {
            controls.clear()
            pendingDx = 0f
            pendingDy = 0f
            signal.signalAll()
        } finally {
            lock.unlock()
        }
        runCatching { stream.close() }
        onDead(reason?.trim().orEmpty().ifEmpty { "канал к инжектору закрылся" })
    }

    override fun close() {
        // Закрытый канал = EOF в stdin процесса на ТВ, он выходит сам.
        if (!closed.compareAndSet(false, true)) return
        lock.lock()
        try {
            controls.clear()
            pendingDx = 0f
            pendingDy = 0f
            signal.signalAll()
        } finally {
            lock.unlock()
        }
        // stream.close() пишет CLSE в сокет, а на мёртвой сети запись залипает на
        // секунды: отпускаем канал в фоне, чтобы не морозить UI-поток
        Thread {
            runCatching { stream.close() }
        }.apply {
            isDaemon = true
            name = "tvmouse-close"
        }.start()
    }
}
