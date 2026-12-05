package com.example.tvadbmanager

import android.os.SystemClock
import dadb.AdbStream
import java.io.Closeable
import java.util.Locale
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Живой канал к инжектору мыши на ТВ.
 *
 * Команды идут текстом в stdin процесса, который уже работает на ТВ, поэтому
 * на каждое движение пальца не запускается новый процесс (как было бы с
 * `input tap`) и указатель не дёргается.
 *
 * Движения склеиваются по времени: за 8 мс набегает несколько событий тачпада,
 * и они уходят на ТВ одной командой — так нажатие не ждёт очереди из мелочи.
 *
 * Пишет отдельный поток. Сокет в мёртвой сети «залипает» до десяти секунд, и
 * делать такую запись в UI-потоке значит заморозить тачпад ровно тогда, когда он
 * нужен; здесь же тачпад только кладёт команду в очередь и сразу свободен.
 *
 * Указатель рисует сам телевизор, поэтому приложению не нужно знать, где он:
 * обратное направление канала просто вычитывается, чтобы stdin процесса на ТВ
 * не заблокировался на полном буфере.
 */
class MouseInjector(
    private val stream: AdbStream,
    val screenWidth: Int,
    val screenHeight: Int,
    /** Канал умер: старый инжектор уже не оживить, экран поднимет новый. */
    private val onDead: (String) -> Unit = {},
    /** Инжектор пожаловался изнутри ТВ — эту строку полезно показать в интерфейсе. */
    private val onNotice: (String) -> Unit = {}
) : Closeable {

    private companion object {
        /** Минимальный интервал между командами движения, мс. */
        const val MOVE_INTERVAL_MS = 8L

        /** Очередь небольшая: события мыши важны свежие, а не все подряд. */
        const val QUEUE_CAPACITY = 128
    }

    private val lock = Any()
    private val closed = AtomicBoolean(false)
    private val queue = ArrayBlockingQueue<String>(QUEUE_CAPACITY)
    private var pendingDx = 0f
    private var pendingDy = 0f
    private var lastMoveAt = 0L

    /** Канал ещё живой: по нему решается, слать ping или перезапускать инжектор. */
    val isAlive: Boolean get() = !closed.get()

    init {
        startWriter()
        startReader()
    }

    /** Сдвигает указатель: dx/dy — в пикселях экрана ТВ. */
    fun move(dx: Float, dy: Float) {
        if (closed.get()) return
        synchronized(lock) {
            pendingDx += dx
            pendingDy += dy
            val now = SystemClock.elapsedRealtime()
            if (now - lastMoveAt < MOVE_INTERVAL_MS) return
            enqueue(flushLocked())
        }
    }

    /** Досылает накопленный сдвиг: вызывается, когда палец оторвался от тачпада. */
    fun flush() {
        if (closed.get()) return
        synchronized(lock) { enqueue(flushLocked()) }
    }

    fun click() {
        flush()
        send("C")
    }

    fun press() {
        flush()
        send("D")
    }

    fun release() {
        flush()
        send("U")
    }

    /** Колесо мыши: положительное значение листает вниз, отрицательное — вверх. */
    fun scroll(steps: Float) {
        if (steps == 0f) return
        flush()
        send(String.format(Locale.US, "S %.3f", steps))
    }

    /**
     * Проверка канала: мёртвый сокет отваливается на записи, и мы узнаём об этом
     * раньше, чем пользователь начнёт водить пальцем. Инжектор на ТВ эту
     * команду игнорирует.
     */
    fun ping() {
        send("P")
    }

    private fun flushLocked(): String? {
        if (pendingDx == 0f && pendingDy == 0f) return null
        val dx = pendingDx
        val dy = pendingDy
        pendingDx = 0f
        pendingDy = 0f
        lastMoveAt = SystemClock.elapsedRealtime()
        return String.format(Locale.US, "M %.2f %.2f", dx, dy)
    }

    private fun send(command: String) {
        if (closed.get()) return
        enqueue(command)
    }

    private fun enqueue(command: String?) {
        if (command == null || closed.get()) return
        if (queue.offer(command)) return
        // ТВ не успевает читать: выбрасываем самое старое, иначе курсор поедет
        // по инерции уже после того, как палец убран с площадки
        queue.poll()
        queue.offer(command)
    }

    private fun startWriter() {
        Thread {
            try {
                while (true) {
                    val command = queue.poll(500, TimeUnit.MILLISECONDS)
                    if (command == null) {
                        if (closed.get()) return@Thread
                        continue
                    }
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

    private fun startReader() {
        Thread {
            try {
                while (!closed.get()) {
                    val line = stream.source.readUtf8Line() ?: break
                    val text = line.trim()
                    if (text.startsWith("ERR") || text.startsWith("FATAL")) onNotice(text)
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

    private fun markDead(reason: String?) {
        if (!closed.compareAndSet(false, true)) return
        queue.clear()
        runCatching { stream.close() }
        onDead(reason?.trim().orEmpty().ifEmpty { "канал к инжектору закрылся" })
    }

    override fun close() {
        // Закрытый канал = EOF в stdin процесса на ТВ, он выходит сам.
        if (!closed.compareAndSet(false, true)) return
        queue.clear()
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
