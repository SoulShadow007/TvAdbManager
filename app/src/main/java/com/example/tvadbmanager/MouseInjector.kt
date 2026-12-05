package com.example.tvadbmanager

import android.os.SystemClock
import dadb.AdbStream
import java.io.Closeable
import java.util.Locale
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
 * Обратное направление тоже живое: ТВ отвечает строкой `P x y`, и по ней
 * телефон понимает, где на экране сейчас указатель, — курсор на трансляции
 * стоит ровно там же, где настоящий.
 */
class MouseInjector(
    private val stream: AdbStream,
    val screenWidth: Int,
    val screenHeight: Int,
    private val onCursor: (x: Int, y: Int) -> Unit = { _, _ -> }
) : Closeable {

    private companion object {
        /** Минимальный интервал между командами движения, мс. */
        const val MOVE_INTERVAL_MS = 8L
    }

    private val lock = Any()
    private val closed = AtomicBoolean(false)
    private var pendingDx = 0f
    private var pendingDy = 0f
    private var lastMoveAt = 0L

    init {
        // Читать stdout обязательно в любом случае: иначе заполнится буфер
        // канала и процесс на ТВ встанет на записи.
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
            flushLocked()
        }
    }

    /** Досылает накопленный сдвиг: вызывается, когда палец оторвался от тачпада. */
    fun flush() {
        if (closed.get()) return
        synchronized(lock) { flushLocked() }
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

    private fun flushLocked() {
        if (pendingDx == 0f && pendingDy == 0f) return
        val dx = pendingDx
        val dy = pendingDy
        pendingDx = 0f
        pendingDy = 0f
        lastMoveAt = SystemClock.elapsedRealtime()
        send(String.format(Locale.US, "M %.2f %.2f", dx, dy))
    }

    private fun send(command: String) {
        if (closed.get()) return
        synchronized(lock) {
            runCatching {
                stream.sink.writeUtf8(command).writeByte('\n'.code).flush()
            }
        }
    }

    private fun startReader() {
        Thread {
            runCatching {
                while (!closed.get()) {
                    val line = stream.source.readUtf8Line() ?: break
                    parseCursor(line)
                }
            }
        }.apply {
            isDaemon = true
            name = "tvmouse-cursor"
        }.start()
    }

    private fun parseCursor(line: String) {
        if (!line.startsWith("P ")) return
        val parts = line.split(' ')
        if (parts.size < 3) return
        val x = parts[1].toIntOrNull() ?: return
        val y = parts[2].toIntOrNull() ?: return
        runCatching { onCursor(x, y) }
    }

    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        // Закрытый канал = EOF в stdin процесса на ТВ, он выходит сам.
        runCatching { stream.close() }
    }
}
