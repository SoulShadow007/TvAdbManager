package com.example.tvmouse;

import android.os.Build;
import android.os.SystemClock;
import android.system.Os;
import android.system.OsConstants;
import android.view.InputDevice;
import android.view.MotionEvent;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileDescriptor;
import java.io.FileReader;
import java.io.InputStreamReader;
import java.lang.reflect.Constructor;
import java.lang.reflect.Method;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Инжектор мыши, который живёт на самом ТВ и запускается через app_process.
 *
 * <h3>Почему не hover</h3>
 * Системный курсор на Android двигает {@code PointerController} из {@code InputReader}.
 * {@code InputManager.injectInputEvent()} попадает сразу в {@code InputDispatcher}, где
 * {@code PointerController} нет ни в одной версии Android. Поэтому hover-события доходят
 * до приложения, но стрелку не рисуют. Курсор появляется только у настоящего input-устройства,
 * поэтому инжектор поднимает виртуальное HID-устройство через {@code /dev/uhid}.
 *
 * <h3>Слои (выбираются по фактическим правам, а не по версии Android)</h3>
 * <ol>
 *   <li>{@code uhid} — настоящее HID-устройство (EV_REL/BTN_LEFT/REL_WHEEL), системный курсор,
 *       кнопки, колесо, drag. На Android 10+ работает из shell без root.</li>
 *   <li>{@code uinput} — то же самое через {@code /dev/uinput}. В Java это возможно не полностью:
 *       {@code Os.ioctlInt} передаёт в ядро указатель на int, а {@code UI_SET_EVBIT/KEYBIT/RELBIT}
 *       ждут значение, поэтому биты возможностей задать нельзя. Слой написан целиком и включается,
 *       если платформа/патч это позволит; причина отказа печатается в диагностике.</li>
 *   <li>{@code hover} — деградация: события {@code SOURCE_MOUSE} с корректным toolType MOUSE,
 *       buttonState и displayId. Наведение и клики доходят, но стрелки на экране не будет.</li>
 *   <li>{@code touch} — последний резерв: абсолютные касания в точке виртуального указателя
 *       (тап/драг/правый клик по удержанию/свайп вместо колеса). Стрелки нет, управление слепое,
 *       поэтому режим всегда сопровождается предупреждением.</li>
 * </ol>
 *
 * <h3>Handshake</h3>
 * <pre>
 *   INFO &lt;строка диагностики&gt;   (несколько строк, по-русски)
 *   INFO pointer_speed=0 scale=1.000 low=500.000 high=3000.000 accel=3.000 source=dumpsys
 *   INFO display=1920x1080 logical=1920x1080
 *   INFO physics=linear-v1 cap=120 tick=8ms
 *   READY &lt;w&gt; &lt;h&gt; &lt;uhid|uinput|hover|touch&gt;
 * </pre>
 * При смене слоя на ходу печатается {@code MODE <режим>}, при отказе — {@code ERR <текст>}.
 *
 * <h3>Команды (stdin, по строке)</h3>
 * <pre>
 *   M dx dy — сдвинуть указатель (относительно, ПИКСЕЛИ экрана);
 *   D / U   — нажать / отпустить левую кнопку;
 *   C       — клик левой (D + U);
 *   R       — клик правой;
 *   S steps — колесо: положительное значение прокручивает содержимое вниз;
 *   P       — ping: в ответ PONG со счётчиками принятых/отклонённых событий;
 *   Q       — выйти.
 * </pre>
 *
 * <h3>Физика: почему не «отправить counts как пришли»</h3>
 * {@code InputReader} прогоняет любую REL-мышь (и нашу UHID) через
 * {@code PointerVelocityControl}: на быстром движении он умножает дельту до
 * {@code acceleration} раз, а {@code scale = 2^(pointer_speed/4)} входит дважды.
 * Поэтому {@code M} — это заказ в пикселях, а {@link PointerPhysics} решает обратную
 * задачу и выдаёт counts, которые после системы дают ровно заказанное. Ход идёт не по
 * приходу команды, а тиками по 8 мс: телефон может прислать пачку, а на ТВ отчёты всё
 * равно уходят равномерно — скорость для {@code VelocityTracker} остаётся ровной.
 */
public final class MouseServer {

    private static final String DEVICE_NAME = "TvAdbManager Mouse";

    // uhid (include/uapi/linux/uhid.h)
    private static final int UHID_CREATE2 = 11;
    private static final int UHID_INPUT2 = 12;
    private static final int UHID_START = 2;
    private static final int UHID_EVENT_SIZE = 4380;
    private static final int UHID_CREATE2_HEADER = 280;
    private static final int BUS_VIRTUAL = 0x06;

    // uinput (include/uapi/linux/uinput.h)
    private static final int UI_DEV_CREATE = 0x00005501;
    private static final int UI_DEV_DESTROY = 0x00005502;
    private static final int UI_SET_EVBIT = 0x40045564;
    private static final int UI_SET_KEYBIT = 0x40045565;
    private static final int UI_SET_RELBIT = 0x40045566;
    private static final int UINPUT_USER_DEV_SIZE = 1116;
    private static final int BUS_USB = 0x03;

    // linux/input.h
    private static final int EV_SYN = 0x00;
    private static final int EV_KEY = 0x01;
    private static final int EV_REL = 0x02;
    private static final int REL_X = 0x00;
    private static final int REL_Y = 0x01;
    private static final int REL_WHEEL = 0x08;
    private static final int BTN_LEFT = 0x110;
    private static final int BTN_RIGHT = 0x111;
    private static final int BTN_MIDDLE = 0x112;
    private static final int SYN_REPORT = 0x00;

    /** Маска кнопок: те же биты, что в HID-репорте и в MotionEvent.BUTTON_*. */
    private static final int BUTTON_LEFT = 0x01;
    private static final int BUTTON_RIGHT = 0x02;
    private static final int BUTTON_MIDDLE = 0x04;

    /**
     * HID-дескриптор мыши из scrcpy (hid_mouse.c): 5 кнопок + 3 бита padding,
     * X/Y/Wheel по 8 бит со знаком, дополнительно AC Pan. Репорт — 5 байт.
     */
    private static final byte[] HID_DESCRIPTOR = {
            (byte) 0x05, (byte) 0x01, (byte) 0x09, (byte) 0x02, (byte) 0xA1, (byte) 0x01,
            (byte) 0x09, (byte) 0x01, (byte) 0xA1, (byte) 0x00,
            (byte) 0x05, (byte) 0x09, (byte) 0x19, (byte) 0x01, (byte) 0x29, (byte) 0x05,
            (byte) 0x15, (byte) 0x00, (byte) 0x25, (byte) 0x01,
            (byte) 0x95, (byte) 0x05, (byte) 0x75, (byte) 0x01, (byte) 0x81, (byte) 0x02,
            (byte) 0x95, (byte) 0x01, (byte) 0x75, (byte) 0x03, (byte) 0x81, (byte) 0x01,
            (byte) 0x05, (byte) 0x01, (byte) 0x09, (byte) 0x30, (byte) 0x09, (byte) 0x31,
            (byte) 0x09, (byte) 0x38,
            (byte) 0x15, (byte) 0x81, (byte) 0x25, (byte) 0x7F, (byte) 0x75, (byte) 0x08,
            (byte) 0x95, (byte) 0x03, (byte) 0x81, (byte) 0x06,
            (byte) 0x05, (byte) 0x0C, (byte) 0x0A, (byte) 0x38, (byte) 0x02, (byte) 0x15,
            (byte) 0x81, (byte) 0x25, (byte) 0x7F, (byte) 0x75, (byte) 0x08,
            (byte) 0x95, (byte) 0x01, (byte) 0x81, (byte) 0x06,
            (byte) 0xC0, (byte) 0xC0
    };

    private static int screenWidth = 1920;
    private static int screenHeight = 1080;

    /**
     * Один замок на всё, что пишет в устройство.
     *
     * Писателей два: поток команд (кнопки, колесо) и пейсер движения. HID-отчёт всегда
     * содержит текущее состояние кнопок, поэтому вклинивание пейсера между нажатием и
     * отпусканием безопасно — но оба обязаны видеть один и тот же {@link #pointer}.
     */
    private static final Object deviceLock = new Object();

    /** Активный слой. Меняется в {@link #degrade()}, читается из обоих потоков. */
    private static volatile Pointer pointer;
    /** Режим для handshake и для смены на ходу: uhid|uinput|hover|touch. */
    private static volatile String mode = "blocked";

    /** Накопленное движение в ПИКСЕЛЯХ экрана: пейсер превращает его в counts по тику. */
    private static float pendingX;
    private static float pendingY;
    private static double pendingWheel;
    private static long downTime;

    /** Обратная функция системного ускорения и равномерная подача отчётов. */
    private static final PointerPhysics physics = new PointerPhysics();

    /** Пейсер живёт, пока жив процесс инжектора. */
    private static volatile boolean pacing;

    private static boolean reportedLoss;
    private static int consecutiveFailures;

    /** Код окончательного отказа: по нему телефон решает, пробовать ли root. */
    private static String failureCode = "no-inject";
    private static String failureReason = "инъекция событий недоступна";

    private MouseServer() {
    }

    public static void main(String[] args) {
        int width = intArg(args, 0, 0);
        int height = intArg(args, 1, 0);
        if (width > 0 && height > 0) {
            screenWidth = width;
            screenHeight = height;
        }

        List<String> diagnostics = new ArrayList<String>();
        diagnostics.add("ТВ: Android " + Build.VERSION.RELEASE + " (API " + Build.VERSION.SDK_INT
                + ", " + abi() + ")");
        diagnostics.add(identity());
        diagnostics.add("SELinux: " + selinuxState());

        // Параметры ускорения читаем ДО создания указателя: логический размер экрана
        // нужен и для климпа курсора, и для пересчёта «доля площадки → пиксели».
        readSystemPointer(diagnostics);

        pointer = openUhid(diagnostics);
        if (pointer == null) {
            pointer = openUinput(diagnostics);
        }
        if (pointer == null) {
            pointer = openHover(diagnostics);
        }
        if (pointer == null) {
            pointer = openTouch(diagnostics);
        }

        if (pointer == null) {
            // Ни один слой не поднялся: без инжекции тачпад управлял бы «в пустоту».
            for (String line : diagnostics) {
                System.out.println("INFO " + line);
            }
            System.out.println("FATAL " + failureCode + " " + failureReason);
            System.out.flush();
            return;
        }

        mode = pointer.name();
        diagnostics.add("указатель: " + describeMode(mode));

        for (String line : diagnostics) {
            System.out.println("INFO " + line);
        }
        // Машиночитаемые строки: по ним видно, с какими параметрами считает физика.
        System.out.println("INFO " + physicsInfoLine());
        System.out.println("INFO display=" + screenWidth + "x" + screenHeight
                + " logical=" + screenWidth + "x" + screenHeight);
        System.out.println("INFO physics=linear-v1 cap=" + (int) PointerPhysics.CAP_COUNTS
                + " tick=" + PointerPhysics.TICK_MS + "ms");
        System.out.println("READY " + screenWidth + " " + screenHeight + " " + mode);
        System.out.flush();

        startPacer();
        startPointerWatcher();
        try {
            loop();
        } finally {
            pacing = false;
            closeQuietly();
        }
    }

    // ------------------------------------------------------------------ цикл

    private static void loop() {
        BufferedReader reader = new BufferedReader(new InputStreamReader(System.in), 512);
        try {
            String line;
            while ((line = reader.readLine()) != null) {
                if (!handle(line.trim())) {
                    return;
                }
            }
        } catch (Throwable ignored) {
            // Закрытый stdin значит, что телефон отключился: выходим молча.
        }
    }

    /** @return false, если процессу пора завершиться. */
    private static boolean handle(String line) {
        if (line.isEmpty()) {
            return true;
        }
        char command = line.charAt(0);
        try {
            switch (command) {
                case 'Q':
                    return false;
                case 'P': {
                    // Слой могли сменить на ходу: читаем ссылку один раз.
                    Pointer current = pointer;
                    long sent = current == null ? 0L : current.sent();
                    long failed = current == null ? 0L : current.failed();
                    System.out.println("PONG mode=" + mode + " sent=" + sent + " failed=" + failed);
                    System.out.flush();
                    return true;
                }
                case 'M':
                    return move(line);
                case 'S':
                    return scroll(line);
                case 'D':
                    downTime = SystemClock.uptimeMillis();
                    return sendButton(BUTTON_LEFT, true);
                case 'U':
                    downTime = 0L;
                    return sendButton(BUTTON_LEFT, false);
                case 'C':
                    click(BUTTON_LEFT);
                    return true;
                case 'R':
                    rightClick();
                    return true;
                default:
                    return true;
            }
        } catch (Throwable error) {
            notice("ERR " + error);
            return true;
        }
    }

    /**
     * Команда движения: только копим пиксели, отчёт отсюда не уходит.
     *
     * Пишет пейсер, ровно один раз в 8 мс. Если писать сразу по команде, пачка команд,
     * пришедшая по Wi-Fi, стала бы пачкой HID-отчётов почти без паузы, а
     * {@code VelocityTracker} на ТВ посчитал бы по ним скачок скорости — и системное
     * ускорение сработало бы непредсказуемо.
     */
    private static boolean move(String line) {
        String[] parts = line.split("\\s+");
        if (parts.length < 3) {
            return true;
        }
        float dx;
        float dy;
        try {
            dx = Float.parseFloat(parts[1]);
            dy = Float.parseFloat(parts[2]);
        } catch (NumberFormatException error) {
            return true;
        }
        if (dx == 0f && dy == 0f) {
            return true;
        }
        synchronized (deviceLock) {
            pendingX += dx;
            pendingY += dy;
        }
        return true;
    }

    private static boolean scroll(String line) {
        String[] parts = line.split("\\s+");
        if (parts.length < 2) {
            return true;
        }
        float steps;
        try {
            steps = Float.parseFloat(parts[1]);
        } catch (NumberFormatException error) {
            return true;
        }
        pendingWheel += steps;
        int whole = (int) pendingWheel;
        pendingWheel -= whole;
        if (whole != 0) {
            synchronized (deviceLock) {
                Pointer current = pointer;
                if (current == null) {
                    return true;
                }
                deliver(current.wheel(whole));
            }
        }
        return true;
    }

    private static boolean sendButton(int button, boolean pressed) {
        synchronized (deviceLock) {
            Pointer current = pointer;
            if (current == null) {
                return true;
            }
            deliver(current.button(button, pressed));
        }
        return true;
    }

    private static void click(int button) {
        sendButton(button, true);
        // Пауза между нажатием и отпусканием: без неё часть приложений
        // не успевает увидеть клик и считает его дрожанием.
        sleep(28);
        sendButton(button, false);
    }

    private static void rightClick() {
        synchronized (deviceLock) {
            Pointer current = pointer;
            if (current == null) {
                return;
            }
            deliver(current.rightClick());
        }
    }

    // ---------------------------------------------------------------- пейсер

    /**
     * Равномерная подача движения: раз в 8 мс накопленные пиксели превращаются в counts.
     *
     * Это единственное место, где тикает физика. Частота 125 Гц как у USB-мыши: при
     * 60 Гц композиции на кадр приходится два отчёта, курсор не «зудит». Тайминг задаёт
     * ТВ, а не сеть, поэтому {@code VelocityTracker} видит ровную скорость.
     */
    private static void startPacer() {
        pacing = true;
        Thread thread = new Thread(new Runnable() {
            @Override
            public void run() {
                long next = SystemClock.uptimeMillis();
                // Первый тик считаем как обычные 8 мс, а не как «прошло 0 мс»: иначе
                // мгновенная скорость на старте завысилась бы и компенсация недодала.
                long lastTick = next - PointerPhysics.TICK_MS;
                while (pacing) {
                    long now = SystemClock.uptimeMillis();
                    float dt = (now - lastTick) / 1000f;
                    lastTick = now;
                    try {
                        tickOnce(now, dt);
                    } catch (Throwable error) {
                        // Пейсер не должен умирать из-за одного сбоя: без него тачпад нем.
                        notice("ERR pacer: " + error);
                    }
                    next += PointerPhysics.TICK_MS;
                    long wait = next - SystemClock.uptimeMillis();
                    if (wait > 0) {
                        sleep(wait);
                    } else {
                        // Отстали (degrade, тяжёлый кадр) — не догоняем пачкой отчётов.
                        next = SystemClock.uptimeMillis();
                    }
                }
            }
        });
        thread.setDaemon(true);
        thread.setName("tvmouse-pacer");
        thread.start();
    }

    /**
     * Один тик: pending (пиксели) → counts → ровно один отчёт в устройство.
     *
     * Компенсация системного ускорения нужна только слоям, которые ядро отдаёт
     * {@code CursorInputMapper}: {@code uhid} и {@code uinput} — это настоящие REL-мыши.
     * В hover/touch MotionEvent инжектится прямо в приложение, {@code VelocityControl}
     * не участвует, поэтому там 1 counts = 1 пиксель (иначе быстрый жест в резервном
     * режиме замедлялся бы вплоть до 3 раз).
     */
    private static void tickOnce(long now, float dt) {
        float dx;
        float dy;
        boolean compensated;
        synchronized (deviceLock) {
            if (pointer == null) {
                return;
            }
            dx = pendingX;
            dy = pendingY;
            String currentMode = mode;
            compensated = "uhid".equals(currentMode) || "uinput".equals(currentMode);
        }
        if (dx == 0f && dy == 0f) {
            return;
        }
        int[] step = physics.tick(dx, dy, dt, now, compensated);
        if (step == null) {
            // Шум: движение не потребляем, оно остаётся в pending до следующего тика.
            return;
        }
        synchronized (deviceLock) {
            Pointer current = pointer;
            if (current == null) {
                return;
            }
            // pending уменьшаем всегда, когда физика его учла (даже если counts < 1:
            // дробь уже в остатке, иначе на следующем тике она посчиталась бы дважды).
            pendingX -= dx;
            pendingY -= dy;
            if (step[0] != 0 || step[1] != 0) {
                deliver(current.move(step[0], step[1]));
            }
        }
    }

    /**
     * Учёт результата записи в устройство.
     *
     * Если слой перестал принимать события (устройство исчезло, ядро отвалилось),
     * молчать нельзя: переключаемся на следующий доступный слой и сообщаем режим.
     */
    private static void deliver(boolean ok) {
        if (ok) {
            consecutiveFailures = 0;
            return;
        }
        consecutiveFailures++;
        if (consecutiveFailures < 12 || reportedLoss) {
            return;
        }
        reportedLoss = true;
        notice("ERR " + mode + "-write: события больше не принимаются");
        degrade();
    }

    /** Отказ активного слоя: пробуем hover, затем touch — и честно сообщаем режим. */
    private static void degrade() {
        synchronized (deviceLock) {
            List<String> diagnostics = new ArrayList<String>();
            Pointer next = openHover(diagnostics);
            if (next == null) {
                next = openTouch(diagnostics);
            }
            if (next == null) {
                notice("ERR pointer-lost: слоёв не осталось");
                return;
            }
            closeQuietly();
            // Новый слой — новая нулевая точка: дробный остаток от старого не тащим.
            physics.reset();
            pointer = next;
            mode = next.name();
            consecutiveFailures = 0;
            reportedLoss = false;
            notice("MODE " + mode);
        }
    }

    // -------------------------------------------------- параметры системы

    /**
     * Строка, которую печатает {@code InputReader::dumpConfiguration}:
     * {@code PointerVelocityControlParameters: scale=1.000, lowThreshold=500.000, ...}.
     */
    private static final Pattern VELOCITY_PATTERN = Pattern.compile(
            "PointerVelocityControlParameters:\\s*scale=([0-9.]+),\\s*lowThreshold=([0-9.]+),"
                    + "\\s*highThreshold=([0-9.]+),\\s*acceleration=([0-9.]+)");

    /** Логический (viewport курсора) размер дисплея из дампа {@code InputReader}. */
    private static final Pattern LOGICAL_PATTERN =
            Pattern.compile("logicalFrame=\\[(-?\\d+),\\s*(-?\\d+),\\s*(-?\\d+),\\s*(-?\\d+)\\]");

    private static final Pattern POINTER_SPEED_PATTERN =
            Pattern.compile("Pointer Speed:\\s*(-?\\d+)");

    /** Откуда взяты параметры: `dumpsys`, `settings` или `default`. */
    private static String pointerSource = "default";

    /** `pointer_speed` из настроек ТВ (−7..+7); печатается в диагностике. */
    private static int pointerSpeed;

    /** Как часто перечитываем `pointer_speed`, мс. */
    private static final long POINTER_WATCH_INTERVAL_MS = 10000L;

    /**
     * Читает системное ускорение указателя и логический размер экрана.
     *
     * Параметры {@code VelocityControl} известны точно только из {@code dumpsys input}
     * (их печатает сам {@code InputReader}); OEM-прошивка могла поменять
     * {@code acceleration}. Если дамп недоступен, берём {@code settings get system
     * pointer_speed} и дефолты AOSP: {@code scale = 2^(pointer_speed/4)}, 500/3000/3.
     * Откуда что взялось, видно в строке `INFO pointer_speed=... source=...`.
     *
     * Логический размер нужен потому, что {@code PointerController} клампит курсор в
     * логическом viewport дисплея: при override-разрешении {@code wm size} может дать
     * 3840, а курсор живёт в 1920 — и тогда «1.0 = экран» проходил бы два экрана.
     */
    private static void readSystemPointer(List<String> diagnostics) {
        String dump = runCommand("dumpsys input");
        boolean fromDump = false;
        boolean speedKnown = false;
        if (dump != null) {
            Matcher velocity = VELOCITY_PATTERN.matcher(dump);
            if (velocity.find()) {
                physics.setParameters(
                        parseFloat(velocity.group(1), 1f),
                        parseFloat(velocity.group(2), 500f),
                        parseFloat(velocity.group(3), 3000f),
                        parseFloat(velocity.group(4), 3f));
                fromDump = true;
            }
            Matcher speed = POINTER_SPEED_PATTERN.matcher(dump);
            if (speed.find()) {
                pointerSpeed = parseInt(speed.group(1), 0);
                speedKnown = true;
            }
            Matcher logical = LOGICAL_PATTERN.matcher(dump);
            if (logical.find()) {
                int left = parseInt(logical.group(1), 0);
                int top = parseInt(logical.group(2), 0);
                int right = parseInt(logical.group(3), 0);
                int bottom = parseInt(logical.group(4), 0);
                if (right - left >= 320 && bottom - top >= 240) {
                    screenWidth = right - left;
                    screenHeight = bottom - top;
                }
            }
        }
        if (fromDump && !speedKnown) {
            // Дамп дал scale, но не дал Pointer Speed: восстанавливаем из scale
            // (scale = 2^(N/4)), чтобы в диагностике не было «pointer_speed=0» при scale=3.364.
            pointerSpeed = (int) Math.round(4.0 * (Math.log(physics.scale()) / Math.log(2.0)));
        }

        if (fromDump) {
            pointerSource = "dumpsys";
        } else {
            Integer speed = readPointerSpeed();
            if (speed != null) {
                pointerSource = "settings";
                pointerSpeed = speed;
                physics.setParameters((float) Math.pow(2.0, speed / 4.0), 500f, 3000f, 3f);
            } else {
                pointerSource = "default";
                physics.setParameters(1f, 500f, 3000f, 3f);
            }
        }

        diagnostics.add("физика указателя: линейная — 1.0 полного прохода площадки = один экран;"
                + " системное ускорение скомпенсировано (scale=" + fmt(physics.scale())
                + ", accel=" + fmt(physics.accel()) + ", источник: " + pointerSource + ")");
    }

    /** `settings get system pointer_speed` → −7..+7 или null, если прочитать не вышло. */
    private static Integer readPointerSpeed() {
        String raw = runCommand("settings get system pointer_speed");
        if (raw == null) {
            return null;
        }
        String text = raw.trim();
        if (text.isEmpty() || "null".equalsIgnoreCase(text)) {
            // `null` — настройка не выставлена, это ровно AOSP-дефолт.
            return 0;
        }
        try {
            return Math.max(-7, Math.min(7, Integer.parseInt(text)));
        } catch (NumberFormatException error) {
            return null;
        }
    }

    /**
     * Следит, не покрутил ли пользователь ползунок скорости указателя в настройках ТВ.
     *
     * Читаем только `pointer_speed` (дешёвая команда), пороги и acceleration остаются
     * из дампа: их на ходу не меняют. Раз в 10 с — этого достаточно, чтобы физика не
     * «прыгала» посреди жеста, и незаметно по батарее.
     */
    private static void startPointerWatcher() {
        Thread thread = new Thread(new Runnable() {
            @Override
            public void run() {
                int seen = pointerSpeed;
                while (pacing) {
                    sleep(POINTER_WATCH_INTERVAL_MS);
                    if (!pacing) {
                        return;
                    }
                    Integer speed = readPointerSpeed();
                    if (speed == null || speed == seen) {
                        continue;
                    }
                    seen = speed;
                    pointerSpeed = speed;
                    // Меняется только scale: 2^(pointer_speed/4), как в JNI Android.
                    physics.setParameters((float) Math.pow(2.0, speed / 4.0),
                            physics.low(), physics.high(), physics.accel());
                    notice("INFO " + physicsInfoLine());
                }
            }
        });
        thread.setDaemon(true);
        thread.setName("tvmouse-pointer-watch");
        thread.start();
    }

    /** Строка `INFO pointer_speed=...` — по ней видно, с чем именно считает физика. */
    private static String physicsInfoLine() {
        return String.format(Locale.US,
                "pointer_speed=%d scale=%.3f low=%.3f high=%.3f accel=%.3f source=%s",
                pointerSpeed, physics.scale(), physics.low(), physics.high(), physics.accel(),
                pointerSource);
    }

    private static String fmt(float value) {
        return String.format(Locale.US, "%.3f", value);
    }

    /** Сколько ждём `dumpsys`/`settings`, мс: дольше — не стоим, а берём дефолты. */
    private static final long COMMAND_TIMEOUT_MS = 2500L;

    /**
     * Короткая shell-команда: вывод или null, если запустить не удалось.
     *
     * Читает отдельный поток с таймаутом: если на прошивке `dumpsys input` подвиснет,
     * инжектор всё равно напечатает `READY` и мышь поднимется с AOSP-дефолтами,
     * вместо того чтобы молчать до таймаута handshake на телефоне.
     */
    private static String runCommand(String command) {
        Process process = null;
        final StringBuilder text = new StringBuilder();
        try {
            process = new ProcessBuilder("sh", "-c", command).redirectErrorStream(true).start();
            final Process target = process;
            Thread reader = new Thread(new Runnable() {
                @Override
                public void run() {
                    BufferedReader input = null;
                    try {
                        input = new BufferedReader(
                                new InputStreamReader(target.getInputStream()), 8192);
                        String line;
                        while ((line = input.readLine()) != null) {
                            synchronized (text) {
                                text.append(line).append('\n');
                                // dumpsys input на большом ТВ бывает объёмным: не копим бесконечно.
                                if (text.length() > 4 * 1024 * 1024) {
                                    break;
                                }
                            }
                        }
                    } catch (Throwable ignored) {
                    } finally {
                        if (input != null) {
                            try {
                                input.close();
                            } catch (Throwable ignored) {
                            }
                        }
                    }
                }
            });
            reader.setDaemon(true);
            reader.setName("tvmouse-cmd-reader");
            reader.start();
            reader.join(COMMAND_TIMEOUT_MS);
            synchronized (text) {
                return text.toString();
            }
        } catch (Throwable error) {
            return null;
        } finally {
            if (process != null) {
                process.destroy();
            }
        }
    }

    // ------------------------------------------------------------------ uhid

    private static Pointer openUhid(List<String> diagnostics) {
        if (!new File("/dev/uhid").exists()) {
            diagnostics.add("/dev/uhid: узла нет (ядро без CONFIG_UHID) — системный курсор недоступен");
            fail("no-uhid", "/dev/uhid отсутствует: ядро собрано без CONFIG_UHID");
            return null;
        }
        FileDescriptor fd;
        try {
            fd = Os.open("/dev/uhid", OsConstants.O_RDWR, 0);
        } catch (Throwable error) {
            diagnostics.add("/dev/uhid: открыть не удалось (" + describe(error)
                    + ") — нужен root или Android 10+");
            diagnostics.add("нужен root: без него виртуальная мышь на этой прошивке недоступна");
            fail("uhid-perm", "/dev/uhid не открывается: " + describe(error));
            return null;
        }
        try {
            UhidPointer created = UhidPointer.start(fd);
            if (created != null) {
                diagnostics.add("/dev/uhid: виртуальная USB-мышь создана и зарегистрирована");
                return created;
            }
            diagnostics.add("/dev/uhid: ядро не подтвердило устройство (UHID_START)");
            fail("uhid-create", "ядро не подтвердило виртуальное HID-устройство");
        } catch (Throwable error) {
            diagnostics.add("/dev/uhid: " + describe(error));
            fail("uhid-create", "не удалось создать HID-устройство: " + describe(error));
        }
        closeFd(fd);
        return null;
    }

    /** Виртуальная USB-мышь через UHID: write() без ioctl, поэтому работает из Java. */
    private static final class UhidPointer implements Pointer {

        private final FileDescriptor fd;
        private final Object writeLock = new Object();
        private final CountDownLatch started = new CountDownLatch(1);
        private final AtomicBoolean alive = new AtomicBoolean(true);

        private volatile long sent;
        private volatile long failed;
        private int buttons;

        private UhidPointer(FileDescriptor fd) {
            this.fd = fd;
        }

        static UhidPointer start(FileDescriptor fd) throws Throwable {
            ByteBuffer create = ByteBuffer.allocate(UHID_CREATE2_HEADER + HID_DESCRIPTOR.length)
                    .order(ByteOrder.nativeOrder());
            create.putInt(UHID_CREATE2);
            byte[] name = DEVICE_NAME.getBytes(StandardCharsets.UTF_8);
            create.position(4);
            create.put(name, 0, Math.min(name.length, 127));
            // phys[64] и uniq[64] остаются нулями — они необязательны.
            create.position(4 + 256);
            create.putShort((short) HID_DESCRIPTOR.length);
            create.putShort((short) BUS_VIRTUAL);
            create.putInt(0x1234);
            create.putInt(0x5678);
            create.putInt(1);
            create.putInt(0);
            create.put(HID_DESCRIPTOR);
            Os.write(fd, create.array(), 0, UHID_CREATE2_HEADER + HID_DESCRIPTOR.length);

            UhidPointer uhid = new UhidPointer(fd);
            uhid.startReader();
            if (!uhid.started.await(2500, TimeUnit.MILLISECONDS)) {
                uhid.alive.set(false);
                return null;
            }
            // UHID_START значит «ядро приняло устройство», но InputReader открывает
            // его чуть позже: без этой паузы первые события теряются.
            if (!waitRegistration(2500)) {
                uhid.alive.set(false);
                return null;
            }
            return uhid;
        }

        private void startReader() {
            Thread thread = new Thread(new Runnable() {
                @Override
                public void run() {
                    ByteBuffer event = ByteBuffer.allocate(UHID_EVENT_SIZE).order(ByteOrder.nativeOrder());
                    byte[] buffer = event.array();
                    while (alive.get()) {
                        try {
                            int read = Os.read(fd, buffer, 0, buffer.length);
                            if (read <= 0) {
                                break;
                            }
                            if (ByteBuffer.wrap(buffer, 0, read).order(ByteOrder.nativeOrder())
                                    .getInt(0) == UHID_START) {
                                started.countDown();
                            }
                        } catch (Throwable error) {
                            break;
                        }
                    }
                    alive.set(false);
                    started.countDown();
                }
            });
            thread.setDaemon(true);
            thread.setName("tvmouse-uhid");
            thread.start();
        }

        @Override
        public String name() {
            return "uhid";
        }

        /**
         * Отчёт о движении. В 8-битное поле дескриптора влезает 127, поэтому большая
         * дельта режется на несколько отчётов подряд.
         *
         * При пейсере и {@code CAP = 120} это страховка, а не рабочий режим: несколько
         * отчётов почти без паузы {@code VelocityTracker} видит как скачок скорости, и
         * системное ускорение сработало бы непредсказуемо. Если разрез всё же случился —
         * значит поток движения обошёл пейсер.
         */
        @Override
        public boolean move(int dx, int dy) {
            if (!alive.get()) {
                return false;
            }
            int remainingX = dx;
            int remainingY = dy;
            boolean ok = true;
            while (ok && (remainingX != 0 || remainingY != 0)) {
                int stepX = clamp(remainingX, -127, 127);
                int stepY = clamp(remainingY, -127, 127);
                ok = report(stepX, stepY, 0);
                remainingX -= stepX;
                remainingY -= stepY;
            }
            return ok;
        }

        @Override
        public boolean button(int button, boolean pressed) {
            if (!alive.get()) {
                return false;
            }
            if (pressed) {
                buttons |= button;
            } else {
                buttons &= ~button;
            }
            return report(0, 0, 0);
        }

        @Override
        public boolean rightClick() {
            boolean ok = button(BUTTON_RIGHT, true);
            sleep(28);
            return button(BUTTON_RIGHT, false) && ok;
        }

        @Override
        public boolean wheel(int notches) {
            if (!alive.get()) {
                return false;
            }
            // HID: +1 — колесо от себя (содержимое вверх). Наш протокол наоборот:
            // положительное значение прокручивает содержимое вниз.
            return report(0, 0, clamp(-notches, -127, 127));
        }

        @Override
        public long sent() {
            return sent;
        }

        @Override
        public long failed() {
            return failed;
        }

        @Override
        public void close() {
            alive.set(false);
            closeFd(fd);
        }

        private boolean report(int dx, int dy, int wheel) {
            byte[] data = new byte[5];
            data[0] = (byte) buttons;
            data[1] = (byte) clamp(dx, -127, 127);
            data[2] = (byte) clamp(dy, -127, 127);
            data[3] = (byte) clamp(wheel, -127, 127);
            data[4] = 0;

            ByteBuffer buffer = ByteBuffer.allocate(6 + data.length).order(ByteOrder.nativeOrder());
            buffer.putInt(UHID_INPUT2);
            buffer.putShort((short) data.length);
            buffer.put(data);
            synchronized (writeLock) {
                try {
                    Os.write(fd, buffer.array(), 0, 6 + data.length);
                    sent++;
                    return true;
                } catch (Throwable error) {
                    failed++;
                    return false;
                }
            }
        }
    }

    // ---------------------------------------------------------------- uinput

    private static Pointer openUinput(List<String> diagnostics) {
        if (!new File("/dev/uinput").exists()) {
            diagnostics.add("/dev/uinput: узла нет");
            fail("no-uinput", "/dev/uinput отсутствует");
            return null;
        }
        FileDescriptor fd;
        try {
            fd = Os.open("/dev/uinput", OsConstants.O_RDWR | OsConstants.O_NONBLOCK, 0);
        } catch (Throwable error) {
            diagnostics.add("/dev/uinput: открыть не удалось (" + describe(error) + ")");
            fail("uinput-perm", "/dev/uinput не открывается: " + describe(error));
            return null;
        }
        try {
            UinputPointer created = UinputPointer.start(fd, diagnostics);
            if (created != null) {
                diagnostics.add("/dev/uinput: виртуальная мышь создана и зарегистрирована");
                return created;
            }
            fail("uinput-ioctl", "uinput создан не был: настройка возможностей через ioctl недоступна");
        } catch (Throwable error) {
            diagnostics.add("/dev/uinput: " + describe(error));
            fail("uinput-create", "не удалось создать uinput-устройство: " + describe(error));
        }
        closeFd(fd);
        return null;
    }

    /**
     * Виртуальная мышь через uinput.
     *
     * Работает только там, где удаётся задать возможности устройства. Штатный libcore
     * передаёт в ioctl указатель на int, а драйвер uinput ждёт само значение, поэтому
     * UI_SET_EVBIT/KEYBIT/RELBIT отвечают EINVAL. Слой не выдумывает успех: он честно
     * сообщает причину и уступает UHID.
     */
    private static final class UinputPointer implements Pointer {

        private final FileDescriptor fd;
        private final int eventSize;
        private final Object writeLock = new Object();

        private volatile long sent;
        private volatile long failed;
        private int buttons;

        private UinputPointer(FileDescriptor fd) {
            this.fd = fd;
            this.eventSize = is64BitProcess() ? 24 : 16;
        }

        static UinputPointer start(FileDescriptor fd, List<String> diagnostics) {
            byte[] userDev = new byte[UINPUT_USER_DEV_SIZE];
            byte[] name = DEVICE_NAME.getBytes(StandardCharsets.UTF_8);
            System.arraycopy(name, 0, userDev, 0, Math.min(name.length, 79));
            putShort(userDev, 80, BUS_USB);   // input_id.bustype
            putShort(userDev, 82, 0x1234);
            putShort(userDev, 84, 0x5678);
            putShort(userDev, 86, 1);
            try {
                Os.write(fd, userDev, 0, userDev.length);
            } catch (Throwable error) {
                diagnostics.add("/dev/uinput: uinput_user_dev не записан (" + describe(error) + ")");
                return null;
            }

            String error = setBit(fd, UI_SET_EVBIT, EV_KEY);
            if (error == null) {
                error = setBit(fd, UI_SET_EVBIT, EV_REL);
            }
            if (error == null) {
                error = setBit(fd, UI_SET_KEYBIT, BTN_LEFT);
            }
            if (error == null) {
                error = setBit(fd, UI_SET_KEYBIT, BTN_RIGHT);
            }
            if (error == null) {
                error = setBit(fd, UI_SET_KEYBIT, BTN_MIDDLE);
            }
            if (error == null) {
                error = setBit(fd, UI_SET_RELBIT, REL_X);
            }
            if (error == null) {
                error = setBit(fd, UI_SET_RELBIT, REL_Y);
            }
            if (error == null) {
                error = setBit(fd, UI_SET_RELBIT, REL_WHEEL);
            }
            if (error != null) {
                diagnostics.add("/dev/uinput: открыт, но задать возможности нельзя (UI_SET_*: "
                        + error + ") — libcore передаёт указатель, драйвер ждёт значение;"
                        + " нужен нативный хелпер");
                return null;
            }

            String createError = ioctlVoid(fd, UI_DEV_CREATE);
            if (createError != null) {
                diagnostics.add("/dev/uinput: UI_DEV_CREATE не выполнен (" + createError + ")");
                return null;
            }
            if (!waitRegistration(1500)) {
                diagnostics.add("/dev/uinput: устройство не появилось в /proc/bus/input/devices");
                ioctlVoid(fd, UI_DEV_DESTROY);
                return null;
            }
            return new UinputPointer(fd);
        }

        @Override
        public String name() {
            return "uinput";
        }

        @Override
        public boolean move(int dx, int dy) {
            return emit(REL_X, dx) && emit(REL_Y, dy) && sync();
        }

        @Override
        public boolean button(int button, boolean pressed) {
            if (pressed) {
                buttons |= button;
            } else {
                buttons &= ~button;
            }
            int code = button == BUTTON_RIGHT ? BTN_RIGHT
                    : button == BUTTON_MIDDLE ? BTN_MIDDLE : BTN_LEFT;
            return emit(EV_KEY, code, pressed ? 1 : 0) && sync();
        }

        @Override
        public boolean rightClick() {
            boolean ok = button(BUTTON_RIGHT, true);
            sleep(28);
            return button(BUTTON_RIGHT, false) && ok;
        }

        @Override
        public boolean wheel(int notches) {
            // REL_WHEEL: +1 — колесо от себя (содержимое вверх), поэтому знак обратный.
            return emit(REL_WHEEL, -notches) && sync();
        }

        @Override
        public long sent() {
            return sent;
        }

        @Override
        public long failed() {
            return failed;
        }

        @Override
        public void close() {
            ioctlVoid(fd, UI_DEV_DESTROY);
            closeFd(fd);
        }

        private boolean emit(int code, int value) {
            return emit(EV_REL, code, value);
        }

        private boolean emit(int type, int code, int value) {
            ByteBuffer event = ByteBuffer.allocate(eventSize).order(ByteOrder.LITTLE_ENDIAN);
            // Layout struct input_event: timeval (16 байт на 64-bit, 8 на 32-bit),
            // затем u16 type, u16 code, s32 value. timeval оставляем нулевым:
            // драйвер не трогает невалидную метку времени и ставит свою.
            int base = eventSize - 8;
            event.putShort(base, (short) type);
            event.putShort(base + 2, (short) code);
            event.putInt(base + 4, value);
            synchronized (writeLock) {
                try {
                    Os.write(fd, event.array(), 0, eventSize);
                    sent++;
                    return true;
                } catch (Throwable error) {
                    failed++;
                    return false;
                }
            }
        }

        private boolean sync() {
            return emit(EV_SYN, SYN_REPORT, 0);
        }
    }

    // ----------------------------------------------------------------- hover

    private static Pointer openHover(List<String> diagnostics) {
        SystemInjector injector = SystemInjector.create();
        if (injector == null) {
            diagnostics.add("инъекция событий: InputManager недоступен");
            fail("no-injector", "InputManager недоступен в этой прошивке");
            return null;
        }
        HoverPointer hover = new HoverPointer(injector);
        String error = hover.probe();
        if (error != null) {
            diagnostics.add("инъекция событий: " + error);
            fail("inject-denied", "инъекция событий запрещена: " + error);
            return null;
        }
        diagnostics.add("инъекция событий: разрешена (проверено WAIT-событием),"
                + " но системный курсор так не появится");
        return hover;
    }

    /**
     * Деградированный слой: hover-события настоящей мыши.
     *
     * Все дефекты старой версии исправлены: toolType задаётся через PointerProperties
     * при создании события (сеттера setToolType не существует), displayId и buttonState
     * выставляются, HOVER_ENTER уходит перед первым движением, а не только один раз
     * за сессию, ожидание результата — только на пробе и кликах.
     */
    private static final class HoverPointer implements Pointer {

        private final SystemInjector injector;
        private float x;
        private float y;
        private int buttons;
        private boolean hovering;
        private volatile long sent;
        private volatile long failed;

        HoverPointer(SystemInjector injector) {
            this.injector = injector;
            this.x = screenWidth / 2f;
            this.y = screenHeight / 2f;
        }

        /** @return null, если инъекция разрешена, иначе текст причины. */
        String probe() {
            MotionEvent event = SystemInjector.build(
                    SystemClock.uptimeMillis(), SystemClock.uptimeMillis(),
                    MotionEvent.ACTION_HOVER_MOVE, InputDevice.SOURCE_MOUSE,
                    MotionEvent.TOOL_TYPE_MOUSE, x, y, 0, 0f);
            if (event == null) {
                return "не удалось собрать MotionEvent";
            }
            probeWait(injector, event);
            String error = injector.lastError();
            return error;
        }

        @Override
        public String name() {
            return "hover";
        }

        @Override
        public boolean move(int dx, int dy) {
            x = clamp(x + dx, 0f, screenWidth - 1f);
            y = clamp(y + dy, 0f, screenHeight - 1f);
            boolean ok;
            if (buttons != 0) {
                // Кнопка зажата — это перетаскивание, а не наведение.
                ok = send(MotionEvent.ACTION_MOVE, downTime, false);
            } else {
                if (!hovering) {
                    hovering = true;
                    ok = send(MotionEvent.ACTION_HOVER_ENTER, 0L, false);
                } else {
                    ok = true;
                }
                ok = ok && send(MotionEvent.ACTION_HOVER_MOVE, 0L, false);
            }
            return ok;
        }

        @Override
        public boolean button(int button, boolean pressed) {
            if (pressed) {
                buttons |= button;
                downTime = SystemClock.uptimeMillis();
            } else {
                buttons &= ~button;
            }
            int action = pressed ? MotionEvent.ACTION_DOWN : MotionEvent.ACTION_UP;
            boolean ok = send(action, downTime, true);
            if (!pressed && buttons == 0) {
                // После клика указатель снова «входит» на экран: следующий HOVER_ENTER
                // нужен, если система сбросила наведение.
                hovering = false;
                downTime = 0L;
            }
            return ok;
        }

        @Override
        public boolean rightClick() {
            boolean ok = button(BUTTON_RIGHT, true);
            sleep(28);
            return button(BUTTON_RIGHT, false) && ok;
        }

        @Override
        public boolean wheel(int notches) {
            // AXIS_VSCROLL: +1 — вверх по содержимому; наш протокол: + = вниз.
            return send(MotionEvent.ACTION_SCROLL, 0L, true, -notches);
        }

        @Override
        public long sent() {
            return sent;
        }

        @Override
        public long failed() {
            return failed;
        }

        @Override
        public void close() {
        }

        private boolean send(int action, long downAt, boolean wait) {
            return send(action, downAt, wait, 0f);
        }

        private boolean send(int action, long downAt, boolean wait, float vScroll) {
            long now = SystemClock.uptimeMillis();
            long down = downAt == 0L ? now : downAt;
            MotionEvent event = SystemInjector.build(down, now, action, InputDevice.SOURCE_MOUSE,
                    MotionEvent.TOOL_TYPE_MOUSE, x, y, buttons, vScroll);
            if (event == null) {
                failed++;
                return false;
            }
            if (injector.inject(event, wait)) {
                sent++;
                return true;
            }
            failed++;
            return false;
        }
    }

    // ----------------------------------------------------------------- touch

    private static Pointer openTouch(List<String> diagnostics) {
        if ("inject-denied".equals(failureCode) || "no-injector".equals(failureCode)) {
            // Инъекция запрещена прошивкой целиком: касания не пройдут так же,
            // как hover. Обещать «touch работает» было бы обманом.
            return null;
        }
        SystemInjector injector = SystemInjector.create();
        if (injector == null) {
            return null;
        }
        diagnostics.add("резерв: касания в точке указателя (ACTION_DOWN/MOVE/UP),"
                + " стрелки система не рисует");
        return new TouchPointer(injector);
    }

    /**
     * Последний резерв — абсолютные касания.
     *
     * Это управление без курсора: тап кликает в точку, куда «приехал» палец по площадке,
     * drag тянет от нажатия, правый клик — удержание, колесо — короткий свайп.
     * Пользователь обязан узнать, что стрелки не будет: сообщение печатает сервер
     * и повторяет интерфейс.
     */
    private static final class TouchPointer implements Pointer {

        private final SystemInjector injector;
        private float x;
        private float y;
        private boolean down;
        private volatile long sent;
        private volatile long failed;

        TouchPointer(SystemInjector injector) {
            this.injector = injector;
            this.x = screenWidth / 2f;
            this.y = screenHeight / 2f;
        }

        @Override
        public String name() {
            return "touch";
        }

        @Override
        public boolean move(int dx, int dy) {
            x = clamp(x + dx, 1f, screenWidth - 2f);
            y = clamp(y + dy, 1f, screenHeight - 2f);
            if (!down) {
                // Без ACTION_DOWN касание ничего не значит: двигаем только точку.
                return true;
            }
            return send(MotionEvent.ACTION_MOVE, x, y);
        }

        @Override
        public boolean button(int button, boolean pressed) {
            if (pressed) {
                down = true;
                return send(MotionEvent.ACTION_DOWN, x, y);
            }
            down = false;
            return send(MotionEvent.ACTION_UP, x, y);
        }

        @Override
        public boolean rightClick() {
            // На тачскрине правый клик — удержание: меню открывается по long press.
            boolean ok = button(BUTTON_LEFT, true);
            sleep(750);
            return button(BUTTON_LEFT, false) && ok;
        }

        @Override
        public boolean wheel(int notches) {
            // Колеса у касаний нет: короткий свайп в нужную сторону.
            int total = clamp(notches * 120, -600, 600);
            boolean ok = send(MotionEvent.ACTION_DOWN, x, y);
            down = true;
            int step = total / 8;
            for (int i = 0; i < 7 && ok; i++) {
                y = clamp(y + step, 1f, screenHeight - 2f);
                ok = send(MotionEvent.ACTION_MOVE, x, y);
                sleep(10);
            }
            down = false;
            return send(MotionEvent.ACTION_UP, x, y) && ok;
        }

        @Override
        public long sent() {
            return sent;
        }

        @Override
        public long failed() {
            return failed;
        }

        @Override
        public void close() {
        }

        private boolean send(int action, float atX, float atY) {
            long now = SystemClock.uptimeMillis();
            MotionEvent event = SystemInjector.build(now, now, action,
                    InputDevice.SOURCE_TOUCHSCREEN, MotionEvent.TOOL_TYPE_FINGER,
                    atX, atY, 0, 0f);
            if (event == null) {
                failed++;
                return false;
            }
            if (injector.inject(event, false)) {
                sent++;
                return true;
            }
            failed++;
            return false;
        }
    }

    // ------------------------------------------------------- инъекция в систему

    /**
     * Тонкая обёртка над скрытым InputManager.injectInputEvent.
     *
     * На Android 12+ это InputManagerGlobal, на более старых — InputManager;
     * оба отдают синглтон через getInstance(), сам метод инжекции скрыт.
     */
    private static final class SystemInjector {

        private static Method obtain;
        private static int obtainArgs;
        private static boolean obtainResolved;

        private final Object manager;
        private final Method inject;
        private final int waitMode;
        private final int asyncMode;
        private volatile String lastError;
        private boolean reported;

        private SystemInjector(Object manager, Method inject, int waitMode, int asyncMode) {
            this.manager = manager;
            this.inject = inject;
            this.waitMode = waitMode;
            this.asyncMode = asyncMode;
        }

        static SystemInjector create() {
            Class<?> inputManager = null;
            try {
                inputManager = Class.forName("android.hardware.input.InputManager");
            } catch (Throwable ignored) {
            }
            String[] holders = {"android.hardware.input.InputManagerGlobal", "android.hardware.input.InputManager"};
            for (String className : holders) {
                try {
                    Class<?> holder = Class.forName(className);
                    Object instance = holder.getMethod("getInstance").invoke(null);
                    if (instance == null) {
                        continue;
                    }
                    Method method = findInjectMethod(holder);
                    if (method == null) {
                        continue;
                    }
                    method.setAccessible(true);
                    return new SystemInjector(instance, method,
                            constantOf(inputManager, "INJECT_INPUT_EVENT_MODE_WAIT_FOR_FINISH", 2),
                            constantOf(inputManager, "INJECT_INPUT_EVENT_MODE_ASYNC", 0));
                } catch (Throwable ignored) {
                    // Пробуем следующий способ.
                }
            }
            return null;
        }

        private static Method findInjectMethod(Class<?> holder) {
            for (Class<?> type = holder; type != null; type = type.getSuperclass()) {
                for (Method method : type.getDeclaredMethods()) {
                    if (!"injectInputEvent".equals(method.getName())) {
                        continue;
                    }
                    Class<?>[] parameters = method.getParameterTypes();
                    if (parameters.length != 2) {
                        continue;
                    }
                    if (!parameters[0].isAssignableFrom(MotionEvent.class)) {
                        continue;
                    }
                    return method;
                }
            }
            return null;
        }

        boolean inject(MotionEvent event, boolean wait) {
            try {
                Object result = inject.invoke(manager, event, wait ? waitMode : asyncMode);
                if (result instanceof Boolean && !((Boolean) result)) {
                    lastError = "injectInputEvent вернул false (" + MotionEvent.actionToString(event.getAction()) + ")";
                    return false;
                }
                return true;
            } catch (Throwable error) {
                if (!reported) {
                    reported = true;
                    lastError = describe(error);
                }
                return false;
            }
        }

        String lastError() {
            return lastError;
        }

        /**
         * Собрать MotionEvent мыши/касания.
         *
         * 14-арг (или 13-арг) {@code obtain} с PointerProperties — единственный способ
         * задать toolType: сеттера setToolType в MotionEvent 7.1–13 не существует.
         * displayId и buttonState выставляются рефлексией (они там есть).
         */
        static MotionEvent build(long downTime, long eventTime, int action, int source,
                                 int toolType, float x, float y, int buttonState, float vScroll) {
            resolveObtain();
            MotionEvent.PointerProperties properties = new MotionEvent.PointerProperties();
            properties.id = 0;
            properties.toolType = toolType;
            MotionEvent.PointerCoords coords = new MotionEvent.PointerCoords();
            coords.x = x;
            coords.y = y;
            coords.pressure = 1f;
            coords.size = 1f;
            if (vScroll != 0f) {
                coords.setAxisValue(MotionEvent.AXIS_VSCROLL, vScroll);
            }

            if (obtain != null) {
                try {
                    Object[] args = obtainArgs == 14
                            ? new Object[]{downTime, eventTime, action, 1,
                            new MotionEvent.PointerProperties[]{properties},
                            new MotionEvent.PointerCoords[]{coords},
                            0, buttonState, 1f, 1f, 0, 0, source, 0}
                            : new Object[]{downTime, eventTime, action, 1,
                            new MotionEvent.PointerProperties[]{properties},
                            new MotionEvent.PointerCoords[]{coords},
                            0, buttonState, 1f, 1f, 0, 0, source};
                    Object result = obtain.invoke(null, args);
                    if (result instanceof MotionEvent) {
                        setIntIfPresent((MotionEvent) result, "setDisplayId", 0);
                        return (MotionEvent) result;
                    }
                } catch (Throwable ignored) {
                    // Некоторые прошивки урезают скрытый obtain — падаем на 6-арг.
                }
            }

            MotionEvent event = MotionEvent.obtain(downTime, eventTime, action, x, y, 0);
            event.setSource(source);
            setIntIfPresent(event, "setButtonState", buttonState);
            setIntIfPresent(event, "setDisplayId", 0);
            if (vScroll != 0f) {
                // Без PointerProperties ось колеса задать невозможно — честно
                // сообщаем нулём, а не выдаём «колесо работает».
                return null;
            }
            return event;
        }

        private static void resolveObtain() {
            if (obtainResolved) {
                return;
            }
            obtainResolved = true;
            for (Method method : MotionEvent.class.getDeclaredMethods()) {
                if (!"obtain".equals(method.getName()) || !java.lang.reflect.Modifier.isStatic(method.getModifiers())) {
                    continue;
                }
                Class<?>[] parameters = method.getParameterTypes();
                if (parameters.length != 14 && parameters.length != 13) {
                    continue;
                }
                if (parameters[4] != MotionEvent.PointerProperties[].class
                        || parameters[5] != MotionEvent.PointerCoords[].class) {
                    continue;
                }
                method.setAccessible(true);
                obtain = method;
                obtainArgs = parameters.length;
                return;
            }
        }
    }

    /** Пробное WAIT-событие: именно оно показывает, разрешена ли инъекция прошивкой. */
    private static void probeWait(final SystemInjector injector, final MotionEvent event) {
        Thread thread = new Thread(new Runnable() {
            @Override
            public void run() {
                injector.inject(event, true);
            }
        });
        thread.setDaemon(true);
        thread.start();
        try {
            // WAIT_FOR_FINISH может висеть до 30 секунд: ждём максимум 3,
            // чтобы handshake не превращался в «инжектор не ответил».
            thread.join(3000);
        } catch (InterruptedException ignored) {
            Thread.currentThread().interrupt();
        }
    }

    // ------------------------------------------------------------- помощники

    private interface Pointer {
        String name();

        boolean move(int dx, int dy);

        boolean button(int button, boolean pressed);

        /**
         * Правый клик. У настоящей мыши это BTN_RIGHT, у касаний — удержание:
         * короткий тап на тачскрине становится обычным левым кликом.
         */
        boolean rightClick();

        boolean wheel(int notches);

        long sent();

        long failed();

        void close();
    }

    private static void notice(String line) {
        System.out.println(line);
        System.out.flush();
    }

    /** Запомнить код окончательного отказа: телефон покажет его, а не «не работает». */
    private static void fail(String code, String reason) {
        failureCode = code;
        failureReason = reason;
    }

    private static void closeQuietly() {
        synchronized (deviceLock) {
            if (pointer != null) {
                try {
                    pointer.close();
                } catch (Throwable ignored) {
                }
                pointer = null;
            }
        }
    }

    private static void closeFd(FileDescriptor fd) {
        try {
            Os.close(fd);
        } catch (Throwable ignored) {
        }
    }

    private static boolean waitRegistration(long timeoutMs) {
        long deadline = SystemClock.uptimeMillis() + timeoutMs;
        while (SystemClock.uptimeMillis() < deadline) {
            if (inputDevicesContain(DEVICE_NAME)) {
                return true;
            }
            sleep(100);
        }
        return inputDevicesContain(DEVICE_NAME);
    }

    /** Проверка «устройство действительно есть в системе», а не «write не упал». */
    private static boolean inputDevicesContain(String name) {
        BufferedReader reader = null;
        try {
            reader = new BufferedReader(new FileReader("/proc/bus/input/devices"));
            String line;
            while ((line = reader.readLine()) != null) {
                if (line.startsWith("N: Name=") && line.contains(name)) {
                    return true;
                }
            }
        } catch (Throwable ignored) {
        } finally {
            if (reader != null) {
                try {
                    reader.close();
                } catch (Throwable ignored) {
                }
            }
        }
        return false;
    }

    private static String describeMode(String value) {
        if ("uhid".equals(value)) {
            return "виртуальная USB-мышь (системный курсор)";
        }
        if ("uinput".equals(value)) {
            return "виртуальная мышь uinput (системный курсор)";
        }
        if ("hover".equals(value)) {
            return "наведение без курсора: прошивка не принимает виртуальную мышь";
        }
        if ("touch".equals(value)) {
            return "касания без курсора: система стрелку не рисует";
        }
        return value;
    }

    private static String identity() {
        int uid = -1;
        String groups = "";
        BufferedReader reader = null;
        try {
            reader = new BufferedReader(new FileReader("/proc/self/status"));
            String line;
            while ((line = reader.readLine()) != null) {
                if (line.startsWith("Uid:")) {
                    String[] parts = line.substring(4).trim().split("\\s+");
                    if (parts.length > 0) {
                        uid = parseInt(parts[0], -1);
                    }
                } else if (line.startsWith("Gid:")) {
                    groups = "gid=" + line.substring(4).trim().split("\\s+")[0];
                }
            }
        } catch (Throwable ignored) {
        } finally {
            if (reader != null) {
                try {
                    reader.close();
                } catch (Throwable ignored) {
                }
            }
        }
        return "uid=" + uid + (groups.isEmpty() ? "" : " " + groups)
                + ", root: " + (uid == 0 ? "да" : "нет");
    }

    private static String selinuxState() {        String enforce = readFileQuiet("/sys/fs/selinux/enforce");
        if ("1".equals(enforce)) {
            return "Enforcing";
        }
        if ("0".equals(enforce)) {
            return "Permissive";
        }
        return "неизвестно";
    }

    private static String readFileQuiet(String path) {
        BufferedReader reader = null;
        try {
            reader = new BufferedReader(new FileReader(path));
            String line = reader.readLine();
            return line == null ? "" : line.trim();
        } catch (Throwable ignored) {
            return "";
        } finally {
            if (reader != null) {
                try {
                    reader.close();
                } catch (Throwable ignored) {
                }
            }
        }
    }

    private static String abi() {
        try {
            if (Build.SUPPORTED_ABIS != null && Build.SUPPORTED_ABIS.length > 0) {
                return Build.SUPPORTED_ABIS[0];
            }
        } catch (Throwable ignored) {
        }
        return "?";
    }

    /**
     * Битность процесса: от неё зависит размер struct input_event (24 или 16 байт).
     * /proc/self/exe указывает на app_process32/app_process64 — самый надёжный признак.
     */
    private static boolean is64BitProcess() {
        try {
            String path = Os.readlink("/proc/self/exe");
            if (path != null) {
                if (path.contains("64")) {
                    return true;
                }
                if (path.contains("app_process")) {
                    return false;
                }
            }
        } catch (Throwable ignored) {
        }
        String arch = System.getProperty("os.arch", "");
        return arch.contains("64");
    }

    // --------------------------------------------------------- ioctl (uinput)

    private static String setBit(FileDescriptor fd, int command, int value) {
        return ioctl(fd, command, value, true);
    }

    private static String ioctlVoid(FileDescriptor fd, int command) {
        Method two = findIoctl(2, null);
        if (two != null) {
            try {
                two.invoke(null, fd, command);
                return null;
            } catch (Throwable error) {
                return describe(error);
            }
        }
        return ioctl(fd, command, 0, true);
    }

    private static String ioctl(FileDescriptor fd, int command, int value, boolean needValue) {
        Object reference = newIntReference(value);
        Method method = findIoctl(3, reference);
        if (method == null) {
            return "ioctlInt с аргументом не найден";
        }
        try {
            method.invoke(null, fd, command, reference);
            return null;
        } catch (Throwable error) {
            return describe(error);
        }
    }

    private static Method findIoctl(int paramCount, Object reference) {
        for (Method method : Os.class.getDeclaredMethods()) {
            if (!"ioctlInt".equals(method.getName())) {
                continue;
            }
            Class<?>[] parameters = method.getParameterTypes();
            if (parameters.length != paramCount) {
                continue;
            }
            if (paramCount == 3 && (reference == null || !parameters[2].isInstance(reference))) {
                continue;
            }
            method.setAccessible(true);
            return method;
        }
        return null;
    }

    /**
     * Третий аргумент ioctlInt: на 7.1/8.1 это MutableInt, на 9–11 — Int32Ref.
     * Класс ищем рефлексией, чтобы не зависеть от версии платформы.
     */
    private static Object newIntReference(int value) {
        String[] names = {"android.system.Int32Ref", "android.util.MutableInt", "libcore.util.MutableInt"};
        for (String name : names) {
            try {
                Class<?> type = Class.forName(name);
                Constructor<?> constructor = type.getDeclaredConstructor(int.class);
                constructor.setAccessible(true);
                return constructor.newInstance(value);
            } catch (Throwable ignored) {
            }
        }
        return null;
    }

    private static void putShort(byte[] target, int offset, int value) {
        target[offset] = (byte) (value & 0xFF);
        target[offset + 1] = (byte) ((value >> 8) & 0xFF);
    }

    private static int parseInt(String text, int fallback) {
        try {
            return Integer.parseInt(text.trim());
        } catch (Throwable ignored) {
            return fallback;
        }
    }

    private static float parseFloat(String text, float fallback) {
        try {
            float value = Float.parseFloat(text.trim());
            return Float.isNaN(value) || Float.isInfinite(value) ? fallback : value;
        } catch (Throwable ignored) {
            return fallback;
        }
    }

    private static int intArg(String[] args, int index, int fallback) {
        if (args == null || args.length <= index) {
            return fallback;
        }
        try {
            int value = Integer.parseInt(args[index].trim());
            return value > 0 ? value : fallback;
        } catch (Throwable ignored) {
            return fallback;
        }
    }

    private static String describe(Throwable error) {
        Throwable cause = error;
        if (cause instanceof java.lang.reflect.InvocationTargetException
                && ((java.lang.reflect.InvocationTargetException) cause).getCause() != null) {
            cause = ((java.lang.reflect.InvocationTargetException) cause).getCause();
        }
        String message = cause.getMessage();
        String name = cause.getClass().getSimpleName();
        if (message == null || message.isEmpty()) {
            return name;
        }
        return name + ": " + message;
    }

    private static void sleep(long ms) {
        try {
            Thread.sleep(ms);
        } catch (InterruptedException ignored) {
            Thread.currentThread().interrupt();
        }
    }

    private static int clamp(int value, int min, int max) {
        return value < min ? min : (value > max ? max : value);
    }

    private static float clamp(float value, float min, float max) {
        return value < min ? min : (value > max ? max : value);
    }

    private static void setIntIfPresent(MotionEvent event, String name, int value) {
        try {
            Method method = MotionEvent.class.getMethod(name, int.class);
            method.setAccessible(true);
            method.invoke(event, value);
        } catch (Throwable ignored) {
            // Метод скрытый и в конкретной прошивке может отсутствовать — не беда.
        }
    }

    private static int constantOf(Class<?> type, String name, int fallback) {
        if (type == null) {
            return fallback;
        }
        try {
            return type.getField(name).getInt(null);
        } catch (Throwable ignored) {
            return fallback;
        }
    }
}
