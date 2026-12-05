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
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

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
 *   READY &lt;w&gt; &lt;h&gt; &lt;uhid|uinput|hover|touch&gt;
 * </pre>
 * При смене слоя на ходу печатается {@code MODE <режим>}, при отказе — {@code ERR <текст>}.
 *
 * <h3>Команды (stdin, по строке)</h3>
 * <pre>
 *   M dx dy — сдвинуть указатель (относительно, counts);
 *   D / U   — нажать / отпустить левую кнопку;
 *   C       — клик левой (D + U);
 *   R       — клик правой;
 *   S steps — колесо: положительное значение прокручивает содержимое вниз;
 *   P       — ping: в ответ PONG со счётчиками принятых/отклонённых событий;
 *   Q       — выйти.
 * </pre>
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

    /** Активный слой. */
    private static Pointer pointer;
    /** Режим для handshake и для смены на ходу: uhid|uinput|hover|touch. */
    private static String mode = "blocked";

    /** Дробные остатки: телефон шлёт counts, а HID принимает целые. */
    private static float pendingX;
    private static float pendingY;
    private static double pendingWheel;
    private static long downTime;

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
        System.out.println("READY " + screenWidth + " " + screenHeight + " " + mode);
        System.out.flush();

        loop();
        closeQuietly();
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
                case 'P':
                    System.out.println("PONG mode=" + mode
                            + " sent=" + pointer.sent()
                            + " failed=" + pointer.failed());
                    System.out.flush();
                    return true;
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
                    deliver(pointer.rightClick());
                    return true;
                default:
                    return true;
            }
        } catch (Throwable error) {
            notice("ERR " + error);
            return true;
        }
    }

    private static boolean move(String line) {
        String[] parts = line.split("\\s+");
        if (parts.length < 3) {
            return true;
        }
        try {
            pendingX += Float.parseFloat(parts[1]);
            pendingY += Float.parseFloat(parts[2]);
        } catch (NumberFormatException error) {
            return true;
        }
        // Копим дробную часть: для HID/uinput нужны целые counts, иначе
        // медленное точное движение пальца терялось бы целиком.
        int stepX = (int) pendingX;
        int stepY = (int) pendingY;
        pendingX -= stepX;
        pendingY -= stepY;
        if (stepX != 0 || stepY != 0) {
            deliver(pointer.move(stepX, stepY));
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
            deliver(pointer.wheel(whole));
        }
        return true;
    }

    private static boolean sendButton(int button, boolean pressed) {
        deliver(pointer.button(button, pressed));
        return true;
    }

    private static void click(int button) {
        sendButton(button, true);
        // Пауза между нажатием и отпусканием: без неё часть приложений
        // не успевает увидеть клик и считает его дрожанием.
        sleep(28);
        sendButton(button, false);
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
        pointer = next;
        mode = next.name();
        consecutiveFailures = 0;
        reportedLoss = false;
        notice("MODE " + mode);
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
        if (pointer != null) {
            try {
                pointer.close();
            } catch (Throwable ignored) {
            }
            pointer = null;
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
