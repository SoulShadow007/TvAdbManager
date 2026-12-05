package com.example.tvmouse;

import android.os.SystemClock;
import android.view.InputDevice;
import android.view.MotionEvent;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.lang.reflect.Method;

/**
 * Инжектор мыши, который живёт на самом ТВ.
 *
 * Запускается через app_process и читает команды из stdin:
 *
 * <pre>
 *   M dx dy — сдвинуть указатель на dx/dy пикселей;
 *   D / U   — нажать / отпустить левую кнопку в текущей точке;
 *   C       — клик (D + U);
 *   S steps — колесо мыши: положительное значение крутит вниз, отрицательное — вверх;
 *   P       — проверка канала: телефон так узнаёт, что сокет ещё живой;
 *   Q       — выйти.
 * </pre>
 *
 * Указатель рисует сама система: события уходят как от настоящей USB-мыши, и
 * Android на ТВ показывает свой курсор. Приложению не нужно ни знать, где он,
 * ни рисовать его у себя — поэтому телефон не тратит батарею на трансляцию.
 */
public final class MouseServer {

    private static final int TOOL_TYPE_MOUSE = 3;
    private static final int BUTTON_PRIMARY = 1;

    private static Object injector;
    private static Method injectMethod;
    private static int injectModeFast;
    private static int injectModeWait;

    private static int screenWidth = 1920;
    private static int screenHeight = 1080;
    private static float pointerX;
    private static float pointerY;
    private static long downTime;
    private static boolean pressed;
    private static boolean hovering;
    /** Об отказе инжекции сообщаем только один раз, иначе зальём канал. */
    private static boolean notified;

    private MouseServer() {
    }

    public static void main(String[] args) {
        screenWidth = intArg(args, 0, screenWidth);
        screenHeight = intArg(args, 1, screenHeight);
        pointerX = screenWidth / 2f;
        pointerY = screenHeight / 2f;

        if (!resolveInjector()) {
            System.out.println("FATAL injector-not-available");
            System.out.flush();
            return;
        }

        System.out.println("READY " + screenWidth + "x" + screenHeight);
        System.out.flush();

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
        if (command == 'Q') {
            return false;
        }
        try {
            switch (command) {
                case 'M':
                    return move(line);
                case 'S':
                    return scroll(line);
                case 'P':
                    // Ping: телефон проверяет этим, что канал ещё живой
                    return true;
                case 'D':
                    downTime = SystemClock.uptimeMillis();
                    pressed = true;
                    send(MotionEvent.ACTION_DOWN, BUTTON_PRIMARY, downTime, injectModeWait);
                    return true;
                case 'U':
                    pressed = false;
                    send(MotionEvent.ACTION_UP, 0, downTime, injectModeWait);
                    return true;
                case 'C': {
                    long at = SystemClock.uptimeMillis();
                    send(MotionEvent.ACTION_DOWN, BUTTON_PRIMARY, at, injectModeWait);
                    send(MotionEvent.ACTION_UP, 0, at, injectModeWait);
                    return true;
                }
                default:
                    return true;
            }
        } catch (Throwable error) {
            System.out.println("ERR " + error);
            return true;
        }
    }

    private static boolean move(String line) {
        String[] parts = line.split("\\s+");
        if (parts.length < 3) {
            return true;
        }
        pointerX = clamp(pointerX + Float.parseFloat(parts[1]), 0f, screenWidth - 1f);
        pointerY = clamp(pointerY + Float.parseFloat(parts[2]), 0f, screenHeight - 1f);
        if (pressed) {
            // Кнопка зажата — это перетаскивание, а не наведение.
            send(MotionEvent.ACTION_MOVE, BUTTON_PRIMARY, downTime, injectModeFast);
        } else {
            // HOVER_ENTER нужен один раз на "вход" указателя в экран: именно по нему
            // система заводит курсор. Без него на части прошивок стрелка не появляется,
            // хотя координаты уже едут.
            if (!hovering) {
                hovering = true;
                send(MotionEvent.ACTION_HOVER_ENTER, 0, 0L, injectModeWait);
            }
            send(MotionEvent.ACTION_HOVER_MOVE, 0, 0L, injectModeFast);
        }
        return true;
    }

    /**
     * Колесо мыши.
     *
     * Это единственный способ листать «как на ПК»: содержимое едет на столько,
     * на сколько крутнули, и без размашистого свайпа на весь экран, который
     * к тому же срабатывает только после отрыва пальца.
     */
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
        if (steps == 0f) {
            return true;
        }

        MotionEvent.PointerProperties pointer = new MotionEvent.PointerProperties();
        pointer.id = 0;
        pointer.toolType = TOOL_TYPE_MOUSE;
        MotionEvent.PointerCoords coords = new MotionEvent.PointerCoords();
        coords.x = pointerX;
        coords.y = pointerY;
        coords.setAxisValue(MotionEvent.AXIS_VSCROLL, steps);

        long now = SystemClock.uptimeMillis();
        MotionEvent event = MotionEvent.obtain(
                now,
                now,
                MotionEvent.ACTION_SCROLL,
                1,
                new MotionEvent.PointerProperties[]{pointer},
                new MotionEvent.PointerCoords[]{coords},
                0,
                0,
                1f,
                1f,
                0,
                0,
                InputDevice.SOURCE_MOUSE,
                0
        );
        setIntIfPresent(event, "setDisplayId", 0);
        setToolTypeIfPresent(event, TOOL_TYPE_MOUSE);
        inject(event, injectModeWait);
        return true;
    }

    private static void send(int action, int buttons, long eventDownTime, int mode) {
        long now = SystemClock.uptimeMillis();
        long downAt = eventDownTime == 0L ? now : eventDownTime;
        MotionEvent event = MotionEvent.obtain(downAt, now, action, pointerX, pointerY, 0);
        event.setSource(InputDevice.SOURCE_MOUSE);
        setIntIfPresent(event, "setDisplayId", 0);
        setIntIfPresent(event, "setButtonState", buttons);
        setToolTypeIfPresent(event, TOOL_TYPE_MOUSE);
        inject(event, mode);
        // recycle() не зовём: гарантированной точки «событие уже разобрано» для
        // асинхронной инжекции нет, а утечка здесь — один объект в мусор.
    }

    /**
     * Отправить событие в систему.
     *
     * Отказ сообщаем один раз: если прошивка не пускает инжекцию, то на каждое
     * движение пальца печатать ошибку бессмысленно, а одну строку телефон
     * покажет в интерфейсе — по ней сразу видно, что чинить.
     */
    private static void inject(MotionEvent event, int mode) {
        try {
            Object result = injectMethod.invoke(injector, event, mode);
            if (result instanceof Boolean && !((Boolean) result) && !notified) {
                notified = true;
                System.out.println("ERR inject-rejected " + MotionEvent.actionToString(event.getAction()));
                System.out.flush();
            }
        } catch (Throwable error) {
            if (!notified) {
                notified = true;
                System.out.println("ERR " + error);
                System.out.flush();
            }
        }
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

    private static void setToolTypeIfPresent(MotionEvent event, int toolType) {
        try {
            Method method = MotionEvent.class.getMethod("setToolType", int.class, int.class);
            method.setAccessible(true);
            method.invoke(event, 0, toolType);
        } catch (Throwable ignored) {
        }
    }

    /**
     * Ищет способ донести событие до системы.
     *
     * На Android 12+ это InputManagerGlobal, на более старых — InputManager;
     * оба отдают синглтон через getInstance(), а сам метод инжекции скрыт,
     * поэтому вызываем его рефлексией.
     */
    private static boolean resolveInjector() {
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
                Method inject = findInjectMethod(holder);
                if (inject == null) {
                    continue;
                }
                inject.setAccessible(true);
                injector = instance;
                injectMethod = inject;
                injectModeFast = constantOf(inputManager, "INJECT_INPUT_EVENT_MODE_ASYNC", 0);
                injectModeWait = constantOf(inputManager, "INJECT_INPUT_EVENT_MODE_WAIT_FOR_FINISH", 2);
                return true;
            } catch (Throwable ignored) {
                // Пробуем следующий способ.
            }
        }
        return false;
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
                // Первый аргумент — InputEvent (или уже MotionEvent).
                if (!parameters[0].isAssignableFrom(MotionEvent.class)) {
                    continue;
                }
                return method;
            }
        }
        return null;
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

    private static float clamp(float value, float min, float max) {
        return value < min ? min : (value > max ? max : value);
    }
}
