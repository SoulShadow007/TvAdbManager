package com.example.tvmouse;

/**
 * Физика указателя: ровная подача counts и снятие системного ускорения Android.
 *
 * <h3>Зачем</h3>
 * Телефон присылает команды {@code M dx dy} в <b>пикселях экрана</b> — столько курсор
 * должен пройти. Просто отправить их как counts нельзя: {@code InputReader} прогоняет
 * каждую REL-мышь через {@code PointerVelocityControl} и на быстром движении умножает
 * дельту до {@code acceleration} раз (по умолчанию 3), а на очень быстром — ещё и на
 * {@code scale = 2^(pointer_speed/4)}. Отсюда «улетает через экран» на резком жесте.
 *
 * <h3>Что делает</h3>
 * Формула системы (AOSP {@code libs/input/VelocityControl.cpp}, одинаковая в 7/10/13):
 *
 * <pre>
 *   u = v * scale                      // скорость в counts/s, как её видит система
 *   k(u) = 1                                    , u &lt;= low
 *        = 1 + (u-low)/(high-low) * (accel-1)   , low &lt; u &lt; high
 *        = accel                                , u &gt;= high
 *   A = u * k(u)                       // сколько пикселей в секунду получит курсор
 * </pre>
 *
 * Мы решаем обратную задачу: по желаемой скорости {@code A} находим, сколько counts/s
 * ({@code v}) надо выдать, чтобы после умножения системой получилось ровно {@code A}.
 * Это не подбор на глаз — это обратная функция к коду AOSP, поэтому «медленно = 1:1,
 * быстро = без перелёта» и одинаково на любой прошивке.
 *
 * <h3>Почему класс чистый</h3>
 * Здесь нет ни одного {@code android.*}: ту же математику можно прогнать на JVM
 * синтетическими трассами (см. {@code tvmouse/tools/PointerPhysicsCheck.java}),
 * не имея телевизора под рукой.
 */
final class PointerPhysics {

    /** Частота пейсера: 125 Гц, как у USB-мыши; при 60 Гц композиции — два отчёта на кадр. */
    static final int TICK_MS = 8;

    /** Потолок одного HID-отчёта: в 8-битное поле влезает 127, 120 — безопасный запас. */
    static final float CAP_COUNTS = 120f;

    /**
     * Шумовой гейт на НАКОПЛЕННОЕ за тик движение: меньше — отчёт не шлём, но и не
     * теряем (движение остаётся в pending и выйдет следующим тиком).
     *
     * 1 px, а не 0.02 px: во ViewModel больше нет мёртвой зоны, и без этого порога
     * лежащий на стекле палец (дрожание тачскрина в доли пикселя за событие) медленно
     * уводил бы курсор через экран. Порог на накопленное ничего не выбрасывает:
     * задержка не больше 1 px, зато настоящий медленный дрейф всё равно двигает курсор.
     */
    static final float NOISE_FLOOR_PX = 1f;

    /** Пауза длиннее — {@code VelocityTracker} на ТВ сброшен ({@code STOP_TIME = 500 мс}). */
    static final long PAUSE_RESET_MS = 500L;

    /**
     * Параметры системного {@code VelocityControl}. Их печатает {@code dumpsys input};
     * значения по умолчанию — дефолты AOSP ({@code InputReaderBase.h}): 1 / 500 / 3000 / 3.
     */
    private volatile float scale = 1f;
    private volatile float low = 500f;
    private volatile float high = 3000f;
    private volatile float accel = 3f;

    /** Дробный остаток counts переносится между тиками: иначе медленное движение терялось бы. */
    private float residualX;
    private float residualY;

    /** Когда отправлен последний отчёт: по паузе видно, сброшен ли трекер на ТВ. */
    private long lastReportAt;

    /** Параметры системы могли поменять на ходу (пользователь крутил pointer_speed). */
    void setParameters(float scale, float low, float high, float accel) {
        if (scale > 0.01f && !Float.isNaN(scale)) {
            this.scale = scale;
        }
        if (low >= 0f && high > low) {
            this.low = low;
            this.high = high;
        }
        if (accel >= 1f) {
            this.accel = accel;
        }
    }

    float scale() {
        return scale;
    }

    float low() {
        return low;
    }

    float high() {
        return high;
    }

    float accel() {
        return accel;
    }

    /** Сбросить остаток: новый канал не должен тащить дробь от старого. */
    void reset() {
        residualX = 0f;
        residualY = 0f;
        lastReportAt = 0L;
    }

    /**
     * Обратная функция системного ускорения: сколько counts/s надо выдать, чтобы после
     * {@code scale} и системного {@code acceleration} курсор шёл со скоростью {@code target}.
     *
     * @param target желаемая скорость курсора, px/s (== counts/s после системы)
     * @param scale  системный {@code scale = 2^(pointer_speed/4)}
     * @return counts/s на входе системы; уже поделено на {@code scale}
     */
    static float inverseSpeed(float target, float scale, float low, float high, float accel) {
        if (target <= 0f) {
            return 0f;
        }
        float s = scale > 0.01f ? scale : 0.01f;
        if (accel <= 1f || high <= low || target <= low) {
            // Ускорения нет (или скорость ниже порога) — система отдаёт 1:1.
            return target / s;
        }
        if (target >= high * accel) {
            // Насыщение: система уже на максимуме, делим на него.
            return target / accel / s;
        }
        // target = a*u^2 + b*u, где a = (accel-1)/(high-low), b = 1 - a*low.
        float slope = (accel - 1f) / (high - low);
        float b = 1f - slope * low;
        float discriminant = b * b + 4f * slope * target;
        float u = (float) ((Math.sqrt(discriminant) - b) / (2f * slope));
        return u / s;
    }

    /**
     * Тик для REL-слоя (uhid/uinput): пиксели → counts с обратной компенсацией
     * системного {@code VelocityControl}.
     */
    int[] tick(float dxPx, float dyPx, float dtSeconds, long nowMs) {
        return tick(dxPx, dyPx, dtSeconds, nowMs, true);
    }

    /**
     * Один тик пейсера: сколько counts отправить в устройство прямо сейчас.
     *
     * Три возможных ответа:
     * <ul>
     *   <li>{@code null} — движение ниже шумового порога: тик его вообще не видел,
     *       вызывающий обязан оставить {@code pending} как был;</li>
     *   <li>{@code {0, 0}} — движение съедено в дробный остаток, но целого counts ещё
     *       нет: {@code pending} надо обнулить (иначе на следующем тике оно посчитается
     *       второй раз), отчёт не шлём;</li>
     *   <li>пара counts — отчёт пора отправить.</li>
     * </ul>
     *
     * @param compensateAcceleration {@code true} только для слоёв, которые проходят через
     *        системный {@code VelocityControl} (REL-мышь uhid/uinput). Для hover/touch
     *        MotionEvent уходит прямо в приложение, ускорения нет — делить дельту на
     *        системный гейн нельзя, иначе быстрый жест в резервном режиме замедлялся бы
     *        до 3 раз. При {@code false} 1 counts = 1 пиксель.
     */
    int[] tick(float dxPx, float dyPx, float dtSeconds, long nowMs,
               boolean compensateAcceleration) {
        float dt = dtSeconds;
        if (dt < 0.002f) {
            dt = 0.002f;
        } else if (dt > 0.040f) {
            dt = 0.040f;
        }
        float distance = (float) Math.hypot(dxPx, dyPx);
        if (distance < NOISE_FLOOR_PX) {
            // Шумовой гейт на накопленное: движение остаётся в pending у вызывающего.
            return null;
        }

        float s = scale;
        if (s <= 0.01f) {
            s = 0.01f;
        }
        // Желаемая скорость курсора. dt — фактический интервал, поэтому скорость
        // не зависит от того, ровно ли сработал пейсер.
        float target = distance / dt;
        float factor;
        if (!compensateAcceleration) {
            // hover/touch: MotionEvent идёт прямо в приложение, VelocityControl не участвует.
            factor = 1f;
        } else {
            boolean fresh = lastReportAt == 0L || nowMs - lastReportAt > PAUSE_RESET_MS;
            // Сразу после паузы трекер на ТВ пуст и ускорения не будет: компенсировать нечего,
            // иначе первый отчёт после остановки дал бы недобор. Без ускорения система
            // отдаёт counts * scale, поэтому делим только на scale.
            float vEmit = fresh
                    ? target / s
                    : inverseSpeed(target, s, low, high, accel);
            factor = vEmit / target;
            if (factor <= 0f || Float.isNaN(factor) || Float.isInfinite(factor)) {
                // Считать нечего — движение не потребляем, пусть уйдёт следующим тиком.
                return null;
            }
        }

        float countsX = dxPx * factor + residualX;
        float countsY = dyPx * factor + residualY;
        float magnitude = (float) Math.hypot(countsX, countsY);
        if (magnitude > CAP_COUNTS) {
            float shrink = CAP_COUNTS / magnitude;
            countsX *= shrink;
            countsY *= shrink;
            // Избыток отбрасываем, а не копим: иначе после резкого жеста курсор
            // «доедет» ещё пол-экрана уже после того, как палец остановился.
            residualX = 0f;
            residualY = 0f;
        }

        int stepX = (int) countsX;
        int stepY = (int) countsY;
        residualX = countsX - stepX;
        residualY = countsY - stepY;
        if (stepX == 0 && stepY == 0) {
            // Меньше одного count: копим дальше, отчёт не шлём (иначе нулевые пачки).
            return new int[]{0, 0};
        }
        lastReportAt = nowMs;
        return new int[]{stepX, stepY};
    }
}
