package com.example.tvmouse;

import java.util.Locale;

/**
 * Синтетические трассы для физики указателя — проверка без телевизора.
 *
 * <p>Здесь нет ни {@code android.*}, ни сети: берётся та же {@link PointerPhysics},
 * что работает на ТВ, и модель системного {@code VelocityControl} (AOSP
 * {@code libs/input/VelocityControl.cpp}: скорость по окну трекера, затем
 * {@code scale} и {@code acceleration}). На них видно главное:
 *
 * <ol>
 *   <li>медленный дрейф больше не теряется (старый код отбрасывал его мёртвой зоной);</li>
 *   <li>на среднем и быстром курсор проходит ровно столько, сколько прошёл палец
 *       (с учётом чувствительности) — двойного ускорения нет;</li>
 *   <li>после резкого жеста курсор не «доезжает» за пальцем;</li>
 *   <li>один отчёт на тик и не больше {@code CAP} counts в отчёте.</li>
 * </ol>
 *
 * <p>Запуск (JDK, без Android SDK):
 * <pre>
 *   javac -encoding UTF-8 -d out tvmouse/src/main/java/com/example/tvmouse/PointerPhysics.java \
 *                              tvmouse/tools/PointerPhysicsCheck.java
 *   java -cp out com.example.tvmouse.PointerPhysicsCheck
 * </pre>
 */
public final class PointerPhysicsCheck {

    /** Эталонный ТВ: 1080p, как у пользователя. */
    private static final int TV_W = 1920;

    /** Эталонная площадка телефона: 1000 px по ширине (как в docs/pointer-physics.md). */
    private static final float PAD_PX = 1000f;

    private static final int TICK_MS = PointerPhysics.TICK_MS;

    /** Сколько полных проходов площадки даёт чувствительность 1.0 — базовый гейн. */
    private static final float PX_PER_PAD = TV_W / PAD_PX;

    private static int failures;

    /** Худшая относительная ошибка среди трасс без насыщения CAP. */
    private static float worstError;

    private PointerPhysicsCheck() {
    }

    public static void main(String[] args) {
        System.out.println("== Обратная функция VelocityControl (S=1, low=500, high=3000, accel=3) ==");
        System.out.println("   A, px/s      u, counts/s    k(u)      u*k (должно быть A)");
        float[] targets = {100f, 500f, 1000f, 3000f, 9000f, 15000f};
        for (float a : targets) {
            float u = PointerPhysics.inverseSpeed(a, 1f, 500f, 3000f, 3f);
            float k = kOf(u * 1f, 500f, 3000f, 3f);
            System.out.println(String.format(Locale.US,
                    "   %8.1f   %12.2f   %6.3f   %12.2f", a, u, k, u * k));
            expect(Math.abs(u * k - a) <= a * 0.002f, "inverse(" + a + ") даёт " + (u * k));
        }

        System.out.println();
        System.out.println("== Синтетические трассы: палец по площадке " + (int) PAD_PX
                + " px, ТВ " + TV_W + " px = " + PAD_PX + " px площадки по ширине ==");
        System.out.println("   трасса                                        target    новый    старый   ошибка");
        trace("медленный дрейф 100 px/s, 1 с, sens 0.5", 100f, 1.0f, 0.5f, 1f, true);
        trace("медленный дрейф 100 px/s, 1 с, sens 1.0", 100f, 1.0f, 1.0f, 1f, true);
        trace("средний 1000 px/s, 0.5 с, sens 0.5", 1000f, 0.5f, 0.5f, 1f, true);
        trace("средний 1000 px/s, 0.5 с, sens 1.0", 1000f, 0.5f, 1.0f, 1f, true);
        trace("быстрый 3000 px/s, 0.2 с, sens 1.0", 3000f, 0.2f, 1.0f, 1f, true);
        trace("резкий flick 6000 px/s, 0.1 с, sens 1.0", 6000f, 0.1f, 1.0f, 1f, true);
        trace("тот же flick, pointer_speed = +7 (S=3.364)", 6000f, 0.1f, 1.0f,
                (float) Math.pow(2.0, 7.0 / 4.0), true);
        trace("тот же flick, pointer_speed = -7 (S=0.297)", 6000f, 0.1f, 1.0f,
                (float) Math.pow(2.0, -7.0 / 4.0), true);
        trace("медленный 100 px/s, 1 с, sens 3.5", 100f, 1.0f, 3.5f, 1f, true);
        trace("быстрый 3000 px/s, 0.2 с, sens 3.5", 3000f, 0.2f, 3.5f, 1f, true);
        trace("полный проход площадки, sens 1.0", PAD_PX, 1.0f, 1.0f, 1f, false);

        System.out.println();
        flickThenStop();

        System.out.println();
        directTraces();

        System.out.println();
        if (failures == 0) {
            System.out.println(String.format(Locale.US,
                    "ИТОГ: все проверки прошли; худшее отклонение без насыщения — %.2f %%",
                    worstError * 100f));
        } else {
            System.out.println("ИТОГ: провалено проверок — " + failures);
            System.exit(1);
        }
    }

    /** Одна трасса: ровное движение пальца с постоянной скоростью. */
    private static void trace(String title, float fingerPxPerSec, float seconds,
                              float sensitivity, float scale, boolean compareOld) {
        // Тиков целое число, поэтому и «эталон» считаем по фактическому времени трассы:
        // иначе 0.5 с = 63 тика и в сравнение закрадывается +0.6 % артефакта стенда.
        int ticks = Math.round(seconds * 1000f / TICK_MS);
        float actualSeconds = ticks * (float) TICK_MS / 1000f;
        Result result = run(fingerPxPerSec, ticks, sensitivity, scale);
        float target = fingerPxPerSec * PX_PER_PAD * sensitivity * actualSeconds;
        float old = compareOld ? oldCode(fingerPxPerSec, ticks, sensitivity, scale) : Float.NaN;
        float error = (result.totalPx - target) / Math.max(target, 1f);
        // Уперлись в CAP — это насыщение, а не ошибка физики: в один HID-отчёт влезает
        // не больше 127 counts, и первый отчёт после паузы система ещё не ускоряет.
        boolean saturated = result.maxCounts >= PointerPhysics.CAP_COUNTS - 0.5f;
        System.out.println(String.format(Locale.US,
                "   %-44s %7.0f  %7.0f  %7s  %+5.1f%%  отчётов %d, макс. отчёт %.0f counts%s",
                title.trim(), target, result.totalPx,
                compareOld ? String.format(Locale.US, "%.0f", old) : "—",
                error * 100f, result.reports, result.maxCounts, saturated ? " (насыщение)" : ""));
        if (saturated) {
            // Перелёта быть не может, недобор ограничен первым отчётом: не больше 8 %.
            expect(error <= 0.01f && error >= -0.08f,
                    title + ": насыщение дало " + result.totalPx + " px вместо " + target);
        } else {
            // Допуск из §7.2: линейность 1.00 ± 3 % (и не меньше ±1 px на короткой трассе).
            // Остаток меньше 1 px остаётся в residual — это не потеря, а дробный counts.
            float tolerance = Math.max(1f, target * 0.03f);
            expect(Math.abs(result.totalPx - target) <= tolerance,
                    title + ": ушло " + result.totalPx + " px вместо " + target
                            + " (допуск " + tolerance + ")");
            worstError = Math.max(worstError, Math.abs(error));
        }
        // Медленный дрейф обязан двигать курсор каждые пару тиков, а не «залипать».
        expect(result.maxGapTicks <= 2, title + ": пауза " + result.maxGapTicks + " тиков без движения");
    }

    /**
     * Резкий жест и остановка: после последней команды курсор не должен ехать дальше.
     *
     * Именно это ломало старый код (boost + системные 3×) и что проверяют на ТВ глазами.
     */
    private static void flickThenStop() {
        PointerPhysics physics = new PointerPhysics();
        physics.setParameters(1f, 500f, 3000f, 3f);
        SystemModel system = new SystemModel(1f, 500f, 3000f, 3f);
        int moveTicks = Math.round(0.1f * 1000f / TICK_MS);
        // Скорость пальца 6000 px/s на площадке 1000 px → 11520 px/s курсора.
        float targetPerSec = 6000f * PX_PER_PAD;
        float pending = 0f;
        long now = 0;
        float afterStop = 0f;
        for (int i = 0; i < moveTicks + 60; i++) {
            now += TICK_MS;
            if (i < moveTicks) {
                pending += targetPerSec * (TICK_MS / 1000f);
            }
            int[] step = physics.tick(pending, 0f, TICK_MS / 1000f, now);
            if (step == null) {
                continue;
            }
            pending = 0f;
            if (step[0] == 0 && step[1] == 0) {
                continue;
            }
            float before = system.totalPx;
            system.report(now, step[0], step[1]);
            if (i >= moveTicks) {
                afterStop += system.totalPx - before;
            }
        }
        System.out.println(String.format(Locale.US,
                "   после остановки пальца курсор прошёл ещё %.2f px (норма ≤ 2)", afterStop));
        expect(afterStop <= 2f, "хвост после остановки " + afterStop + " px");
        float expected = targetPerSec * moveTicks * (float) TICK_MS / 1000f;
        expect(Math.abs(system.totalPx - expected) <= expected * 0.01f,
                "flick прошёл " + system.totalPx + " вместо " + expected);
    }

    /**
     * hover/touch: MotionEvent уходит прямо в приложение, системного {@code VelocityControl}
     * нет. Здесь обратная компенсация НЕ должна применяться — иначе быстрый жест в
     * резервном режиме замедлялся бы вплоть до 3 раз. 1 counts = 1 пиксель.
     */
    private static void directTraces() {
        System.out.println("== hover/touch: без системного ускорения, 1 counts = 1 px ==");
        System.out.println("   трасса                                        target    новый   ошибка");
        direct("медленный 100 px/s, 1 с, sens 0.5", 100f, 1.0f, 0.5f);
        direct("средний 1000 px/s, 0.5 с, sens 1.0", 1000f, 0.5f, 1.0f);
        direct("быстрый 3000 px/s, 0.2 с, sens 1.0", 3000f, 0.2f, 1.0f);
        direct("быстрый 1000 px/s, 0.5 с, sens 3.5", 1000f, 0.5f, 3.5f);
    }

    private static void direct(String title, float fingerPxPerSec, float seconds,
                               float sensitivity) {
        int ticks = Math.round(seconds * 1000f / TICK_MS);
        float actualSeconds = ticks * (float) TICK_MS / 1000f;
        float perTick = fingerPxPerSec * PX_PER_PAD * sensitivity * (TICK_MS / 1000f);
        float target = perTick * ticks;
        PointerPhysics physics = new PointerPhysics();
        physics.setParameters(1f, 500f, 3000f, 3f);
        float pending = 0f;
        long now = 0;
        int total = 0;
        int maxCounts = 0;
        for (int i = 0; i < ticks; i++) {
            now += TICK_MS;
            pending += perTick;
            int[] step = physics.tick(pending, 0f, TICK_MS / 1000f, now, false);
            if (step == null) {
                continue;
            }
            pending = 0f;
            int magnitude = (int) Math.hypot(step[0], step[1]);
            maxCounts = Math.max(maxCounts, magnitude);
            total += magnitude;
        }
        float error = (total - target) / Math.max(target, 1f);
        System.out.println(String.format(Locale.US,
                "   %-44s %7.0f  %7d  %+5.1f%%  макс. отчёт %d counts",
                title.trim(), target, total, error * 100f, maxCounts));
        expect(Math.abs(total - target) <= Math.max(2f, target * 0.03f),
                title + ": hover ушёл " + total + " px вместо " + target);
        expect(maxCounts <= PointerPhysics.CAP_COUNTS,
                title + ": отчёт " + maxCounts + " counts больше CAP");
    }

    /** Итог одной трассы. */
    private static final class Result {
        float totalPx;
        float maxCounts;
        float maxStepPx;
        int reports;
        int maxGapTicks;
    }

    /** Прогон новой физики: пейсер 8 мс + обратная функция. */
    private static Result run(float fingerPxPerSec, int ticks, float sensitivity, float scale) {
        PointerPhysics physics = new PointerPhysics();
        physics.setParameters(scale, 500f, 3000f, 3f);
        SystemModel system = new SystemModel(scale, 500f, 3000f, 3f);
        float targetPerSec = fingerPxPerSec * PX_PER_PAD * sensitivity;
        float pending = 0f;
        long now = 0;
        int gap = 0;
        Result result = new Result();
        for (int i = 0; i < ticks; i++) {
            now += TICK_MS;
            // Палец двигается ровно: Compose отдаёт событие, телефон шлёт M.
            pending += targetPerSec * (TICK_MS / 1000f);
            int[] step = physics.tick(pending, 0f, TICK_MS / 1000f, now);
            if (step == null) {
                gap++;
                result.maxGapTicks = Math.max(result.maxGapTicks, gap);
                continue;
            }
            pending = 0f;
            if (step[0] == 0 && step[1] == 0) {
                gap++;
                result.maxGapTicks = Math.max(result.maxGapTicks, gap);
                continue;
            }
            gap = 0;
            system.report(now, step[0], step[1]);
        }
        result.totalPx = system.totalPx;
        result.maxCounts = system.maxCounts;
        result.maxStepPx = system.maxStepPx;
        result.reports = system.reports;
        return result;
    }

    /**
     * Модель старого кода (1.5.3): мёртвая зона на долю площадки, boost по сглаженной
     * скорости, отправка на каждое событие. Нужна только для сравнения в отчёте.
     */
    private static float oldCode(float fingerPxPerSec, int ticks, float sensitivity,
                                 float scale) {
        SystemModel system = new SystemModel(scale, 500f, 3000f, 3f);
        float fracPerEvent = fingerPxPerSec * (TICK_MS / 1000f) / PAD_PX;
        float remainder = 0f;
        float smoothed = 0f;
        long now = 0;
        for (int i = 0; i < ticks; i++) {
            now += TICK_MS;
            if (Math.abs(fracPerEvent) < 0.0012f) {
                // POINTER_DEAD_ZONE: событие выбрасывается целиком, до накопления остатка.
                continue;
            }
            float dx = fracPerEvent * 1700f * sensitivity;
            float elapsed = i == 0 ? 16f : TICK_MS;
            float speed = dx / elapsed;
            smoothed += (speed - smoothed) * 0.35f;
            float boost = 1f + 0.9f * Math.min(smoothed / 5.5f, 1f);
            dx *= boost;
            remainder += dx;
            int step = (int) remainder;
            remainder -= step;
            if (step != 0) {
                system.report(now, step, 0);
            }
        }
        return system.totalPx;
    }

    /** Модель AOSP {@code VelocityControl}: окно трекера 100 мс, затем scale и acceleration. */
    private static final class SystemModel {

        private static final int MAX = 64;
        private static final long HORIZON_MS = 100L;
        private static final long STOP_TIME_MS = 500L;

        private final float scale;
        private final float low;
        private final float high;
        private final float accel;

        private final long[] times = new long[MAX];
        private final float[] cumX = new float[MAX];
        private final float[] cumY = new float[MAX];
        private int count;

        private float sumX;
        private float sumY;

        float totalPx;
        /** Максимум counts в одном отчёте — это то, что обязано влезать в CAP. */
        float maxCounts;
        /** Максимум пикселей за один отчёт после системы — для наглядности. */
        float maxStepPx;
        int reports;

        SystemModel(float scale, float low, float high, float accel) {
            this.scale = scale;
            this.low = low;
            this.high = high;
            this.accel = accel;
        }

        void report(long whenMs, int dxCounts, int dyCounts) {
            if (dxCounts == 0 && dyCounts == 0) {
                return;
            }
            if (count > 0 && whenMs - times[count - 1] > STOP_TIME_MS) {
                // Трекер сброшен по STOP_TIME: история не влияет на скорость.
                count = 0;
            }
            if (count == 0) {
                sumX = 0f;
                sumY = 0f;
            }
            sumX += dxCounts;
            sumY += dyCounts;
            if (count == MAX) {
                System.arraycopy(times, 1, times, 0, MAX - 1);
                System.arraycopy(cumX, 1, cumX, 0, MAX - 1);
                System.arraycopy(cumY, 1, cumY, 0, MAX - 1);
                count--;
            }
            times[count] = whenMs;
            cumX[count] = sumX;
            cumY[count] = sumY;
            count++;

            int first = 0;
            while (first < count - 1 && whenMs - times[first] > HORIZON_MS) {
                first++;
            }
            float vx = 0f;
            float vy = 0f;
            if (count - first >= 2) {
                float dt = (times[count - 1] - times[first]) / 1000f;
                if (dt > 0f) {
                    vx = (cumX[count - 1] - cumX[first]) / dt;
                    vy = (cumY[count - 1] - cumY[first]) / dt;
                }
            }
            float speed = (float) Math.hypot(vx, vy) * scale;
            float k = kOf(speed, low, high, accel);
            float outX = dxCounts * scale * k;
            float outY = dyCounts * scale * k;
            float magnitude = (float) Math.hypot(outX, outY);
            totalPx += magnitude;
            float counts = (float) Math.hypot(dxCounts, dyCounts);
            if (counts > maxCounts) {
                maxCounts = counts;
            }
            if (magnitude > maxStepPx) {
                maxStepPx = magnitude;
            }
            reports++;
        }
    }

    /** Кусочная кривая ускорения из {@code VelocityControl.cpp}. */
    private static float kOf(float speed, float low, float high, float accel) {
        if (speed >= high) {
            return accel;
        }
        if (speed > low) {
            return 1f + (speed - low) / (high - low) * (accel - 1f);
        }
        return 1f;
    }

    private static void expect(boolean ok, String message) {
        if (!ok) {
            failures++;
            System.out.println("   ПРОВАЛ: " + message);
        }
    }
}
