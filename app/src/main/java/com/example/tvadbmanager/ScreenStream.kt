package com.example.tvadbmanager

import android.graphics.Bitmap
import android.media.MediaCodec
import android.media.MediaFormat
import android.view.Surface
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.nio.ByteBuffer

/** Что сейчас показывает область экрана на вкладке «Мышь». */
enum class ScreenState { IDLE, STARTING, STREAMING, FALLBACK, ERROR }

/**
 * Живой экран ТВ без root и без сторонних серверов.
 *
 * Картинка берётся у самого Android: `screenrecord --output-format=h264 -` в exec-сервисе ADB
 * отдаёт чистый H.264 (без контейнера), MediaCodec декодирует его прямо в Surface.
 * Так же устроен scrcpy — только там ещё и свой сервер на устройстве, нам он не нужен.
 *
 * Если прошивка не умеет screenrecord, [FramePoller] даёт редкий, но рабочий покадровый режим.
 */
class ScreenStream(
    private val adb: AdbManager,
    private val scope: CoroutineScope
) {

    private companion object {
        const val MIME = "video/avc"
        const val NAL_SLICE = 1
        const val NAL_IDR = 5
        const val NAL_SPS = 7
        const val NAL_PPS = 8
        const val NAL_AUD = 9
        const val MAX_AU_BYTES = 4 * 1024 * 1024
        /** Сколько ждём первый кадр, прежде чем объявить поток нерабочим. */
        const val FRAME_TIMEOUT_MS = 6000L
        /** screenrecord принудительно останавливается на 180 с — перезапускаем чуть раньше. */
        const val TIME_LIMIT_SEC = 170
        /** Шире 1280 на ТВ не нужно: меньше битрейта — отзывчивее картинка. */
        const val MAX_SIZE = 1280
        const val BIT_RATE = 4_000_000
    }

    var onState: ((ScreenState, String?) -> Unit)? = null
    var onVideoSize: ((Int, Int) -> Unit)? = null

    private var job: Job? = null
    private var watchdog: Job? = null
    private var surface: Surface? = null

    @Volatile
    private var running = false

    /** Сессия нужна, чтобы разбудить заблокированное чтение при stop(). */
    @Volatile
    private var activeSession: ScreenSession? = null

    @Volatile
    private var frames = 0

    fun start(target: Surface) {
        if (running && surface === target) return
        stop()
        surface = target
        frames = 0
        running = true
        onState?.invoke(ScreenState.STARTING, null)

        job = scope.launch(Dispatchers.IO) {
            var failures = 0
            while (isActive && running) {
                try {
                    pump(target)
                    failures = 0
                } catch (cancel: CancellationException) {
                    throw cancel
                } catch (error: Throwable) {
                    failures += 1
                    if (failures >= 2) {
                        running = false
                        onState?.invoke(ScreenState.ERROR, error.message ?: "Поток экрана прерван")
                        break
                    }
                    delay(300)
                }
                // Поток закончился сам (лимит screenrecord) — продолжаем с нового.
                if (isActive && running) delay(120)
            }
        }

        watchdog = scope.launch {
            delay(FRAME_TIMEOUT_MS)
            if (running && frames == 0) {
                running = false
                job?.cancel()
                job = null
                closeActiveStream()
                onState?.invoke(ScreenState.ERROR, "screenrecord не отдал ни одного кадра")
            }
        }
    }

    fun stop() {
        running = false
        watchdog?.cancel()
        watchdog = null
        job?.cancel()
        job = null
        closeActiveStream()
        surface = null
    }

    private fun closeActiveStream() {
        val session = activeSession
        activeSession = null
        runCatching { session?.close() }
    }

    private suspend fun pump(target: Surface) = withContext(Dispatchers.IO) {
        val service = "exec:screenrecord --output-format=h264 --bit-rate $BIT_RATE " +
            "--time-limit $TIME_LIMIT_SEC${sizeArgs()} -"
        // Своё TCP-соединение: видео не должно стоять в одной очереди с командами пульта
        val session = adb.openScreenSession(service).getOrElse { throw it }
        activeSession = session
        try {
            val input = BufferedInputStream(session.stream.source.inputStream(), 256 * 1024)
            decode(input, target)
        } finally {
            if (activeSession === session) activeSession = null
            runCatching { session.close() }
        }
    }

    /**
     * `--size` нужен только чтобы не гнать 4K там, где хватит 720p.
     * Пропорции сохраняем (координаты всё равно нормализованы), размеры — чётные:
     * некоторые аппаратные энкодеры иначе отказываются стартовать.
     */
    private fun sizeArgs(): String {
        val width = adb.screenWidth
        val height = adb.screenHeight
        if (width <= 0 || height <= 0) return ""
        val longest = maxOf(width, height)
        if (longest <= MAX_SIZE) return ""
        val scale = MAX_SIZE.toFloat() / longest
        val scaledWidth = ((width * scale).toInt() / 2) * 2
        val scaledHeight = ((height * scale).toInt() / 2) * 2
        if (scaledWidth < 16 || scaledHeight < 16) return ""
        return " --size ${scaledWidth}x$scaledHeight"
    }

    /**
     * Разбирает Annex-B поток на кадры и отдаёт их декодеру.
     * Границу кадра определяем по `first_mb_in_slice == 0` — так же, как это делает scrcpy.
     */
    private fun decode(input: InputStream, target: Surface) {
        var codec: MediaCodec? = null
        var sps: ByteArray? = null
        var pps: ByteArray? = null
        val au = ByteArrayOutputStream(256 * 1024)
        val nal = ByteArrayOutputStream(64 * 1024)
        val info = MediaCodec.BufferInfo()
        var ptsUs = 0L

        fun ensureCodec(): MediaCodec? {
            val s = sps ?: return null
            val p = pps ?: return null
            codec?.let { return it }
            val created = createDecoder(target, s, p)
            codec = created
            return created
        }

        fun drain() {
            val c = codec ?: return
            while (true) {
                val index = c.dequeueOutputBuffer(info, 0)
                when {
                    index == MediaCodec.INFO_TRY_AGAIN_LATER -> return
                    index == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                        val format = c.outputFormat
                        val width = format.getInteger(MediaFormat.KEY_WIDTH)
                        val height = format.getInteger(MediaFormat.KEY_HEIGHT)
                        if (width > 0 && height > 0) onVideoSize?.invoke(width, height)
                    }
                    index >= 0 -> {
                        c.releaseOutputBuffer(index, true)
                        frames += 1
                        if (frames == 1) onState?.invoke(ScreenState.STREAMING, null)
                    }
                    else -> return
                }
            }
        }

        fun flush() {
            if (au.size() == 0) return
            val data = au.toByteArray()
            au.reset()
            if (data.size > MAX_AU_BYTES) return
            val c = ensureCodec() ?: return
            var index = c.dequeueInputBuffer(10_000)
            var tries = 0
            while (index < 0 && tries < 3) {
                drain()
                index = c.dequeueInputBuffer(10_000)
                tries += 1
            }
            if (index < 0) return
            val buffer = c.getInputBuffer(index) ?: return
            buffer.clear()
            buffer.put(data)
            c.queueInputBuffer(index, 0, data.size, ptsUs, 0)
            ptsUs += 33_333L
            drain()
        }

        try {
            while (running) {
                val type = readNal(input, nal)
                if (type < 0) break
                val payload = nal.toByteArray()
                when (type) {
                    NAL_SPS -> {
                        // SPS начинает новый кадр: всё, что накопилось, — прошлый кадр
                        flush()
                        val withPrefix = withStartCode(payload)
                        sps = withPrefix
                        au.write(withPrefix)
                    }
                    NAL_PPS -> {
                        val withPrefix = withStartCode(payload)
                        pps = withPrefix
                        au.write(withPrefix)
                    }
                    NAL_AUD -> flush()
                    NAL_SLICE, NAL_IDR -> {
                        if (firstMbInSlice(payload) == 0) flush()
                        au.write(withStartCode(payload))
                    }
                    else -> au.write(withStartCode(payload))
                }
            }
        } finally {
            codec?.let { c ->
                runCatching { c.stop() }
                runCatching { c.release() }
            }
        }
    }

    private fun createDecoder(target: Surface, sps: ByteArray, pps: ByteArray): MediaCodec {
        val width = adb.screenWidth.coerceAtLeast(16)
        val height = adb.screenHeight.coerceAtLeast(16)
        val format = MediaFormat.createVideoFormat(MIME, width, height)
        format.setByteBuffer("csd-0", ByteBuffer.wrap(sps))
        format.setByteBuffer("csd-1", ByteBuffer.wrap(pps))
        format.setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 2 * 1024 * 1024)
        val codec = MediaCodec.createDecoderByType(MIME)
        codec.configure(format, target, null, 0)
        codec.start()
        return codec
    }

    private fun withStartCode(payload: ByteArray): ByteArray {
        val result = ByteArray(payload.size + 4)
        result[0] = 0
        result[1] = 0
        result[2] = 0
        result[3] = 1
        payload.copyInto(result, 4)
        return result
    }

    /**
     * Читает один NAL (без старт-кода) в [out].
     * Возвращает тип NAL или -1, когда поток закончился.
     */
    private fun readNal(input: InputStream, out: ByteArrayOutputStream): Int {
        out.reset()
        var zeros = 0
        while (true) {
            val b = input.read()
            if (b < 0) return -1
            if (b == 0) {
                zeros += 1
                continue
            }
            if (b == 1 && zeros >= 2) break
            zeros = 0
        }

        var first = -1
        // Нули, которые могут оказаться началом следующего старт-кода: 00 00 [00] 01
        var pending = 0
        while (true) {
            val b = input.read()
            if (b < 0) break
            if (b == 0) {
                pending += 1
                if (pending > 32) {
                    repeat(pending - 32) { out.write(0) }
                    pending = 32
                }
                continue
            }
            if (b == 1 && pending >= 2) break
            repeat(pending) { out.write(0) }
            pending = 0
            out.write(b)
            if (first < 0) first = b
        }
        if (first < 0) return -1
        return first and 0x1F
    }

    /** `first_mb_in_slice == 0` означает «здесь начинается новый кадр». */
    private fun firstMbInSlice(nal: ByteArray): Int {
        if (nal.size < 2) return -1
        // Убираем emulation prevention (00 00 03 -> 00 00), дальше читаем первые биты
        val rbsp = ByteArray(nal.size)
        var size = 0
        var zeros = 0
        for (i in 1 until nal.size) {
            val b = nal[i].toInt() and 0xFF
            if (zeros >= 2 && b == 3) {
                zeros = 0
                continue
            }
            rbsp[size] = b.toByte()
            size += 1
            zeros = if (b == 0) zeros + 1 else 0
            if (size >= 16) break
        }
        if (size == 0) return -1

        var bit = 0
        var leading = 0
        while (true) {
            if (bit >= size * 8) return -1
            val b = (rbsp[bit / 8].toInt() shr (7 - bit % 8)) and 1
            bit += 1
            if (b == 0) {
                leading += 1
                if (leading > 31) return -1
            } else {
                break
            }
        }
        var value = 0
        repeat(leading) {
            if (bit >= size * 8) return -1
            val b = (rbsp[bit / 8].toInt() shr (7 - bit % 8)) and 1
            bit += 1
            value = (value shl 1) or b
        }
        return (1 shl leading) - 1 + value
    }
}

/**
 * Покадровый режим: PNG-снимки экрана через `exec:screencap -p`.
 * Медленно (2–4 кадра в секунду), зато работает почти на любой прошивке.
 */
class FramePoller(
    private val adb: AdbManager,
    private val scope: CoroutineScope
) {
    private var job: Job? = null

    fun start(
        intervalMs: Long,
        onFrame: (Bitmap) -> Unit,
        onError: (Throwable) -> Unit
    ) {
        stop()
        job = scope.launch(Dispatchers.IO) {
            var failures = 0
            while (isActive) {
                val startedAt = System.currentTimeMillis()
                adb.grabFrame().fold(
                    onSuccess = { frame ->
                        failures = 0
                        onFrame(frame)
                    },
                    onFailure = { error ->
                        failures += 1
                        if (failures == 1) onError(error)
                    }
                )
                val spent = System.currentTimeMillis() - startedAt
                delay((intervalMs - spent).coerceIn(16L, intervalMs))
            }
        }
    }

    fun stop() {
        job?.cancel()
        job = null
    }
}
