# Физика указателя на ТВ: рывки на медленном и прыжок через экран на резком

Статус: **анализ по коду и AOSP, на ТВ/телефоне не проверялся** (у аналитика нет устройства).
Дополняет [mouse-rca.md](mouse-rca.md): там разобрано, почему курсор появляется только через UHID и
какие дефекты были у старого инжектора. Здесь — только физика указателя в режиме `uhid` (1.5.3).

> **Реализовано (вариант A).** Спецификация §6 перенесена в код: `PointerPhysics.java`
> (чистая математика, `inverseSpeed` + `tick`), пейсер 8 мс и `CAP = 120` в `MouseServer`,
> маппинг «доля площадки × экран × чувствительность» в `TvAdbViewModel.touchpadMove`,
> `M dx dy` в протоколе теперь означает пиксели экрана. Синтетические трассы §7.1 и §7.2
> прогоняются на JVM стендом `tvmouse/tools/PointerPhysicsCheck.java`:
> медленный дрейф 100 px/s при sens 0.5 даёт 95–96 px (старый код — 0), резкий flick
> 6000 px/s — 1196 px (старый код — 5655), линейность в пределах −1.04…0 %, хвост после
> остановки — 0 px. Единственное исключение — насыщение `CAP` на первом отчёте после
> паузы при `pointer_speed = −7` или sens 3.5: недобор до 5 %/1 % одной трассы, это
> предел одного HID-отчёта (127 counts), а не ошибка физики.
>
> Компенсация системного ускорения включается **только для `uhid`/`uinput`** (REL-мышь
> проходит через `CursorInputMapper`); `hover`/`touch` инжектят `MotionEvent` напрямую,
> и для них 1 counts = 1 px — иначе быстрый жест в резервном режиме замедлялся бы до 3 раз
> (это же проверяет отдельный блок стенда). Шумовой гейт в реализации — **1 px на
> накопленное**, а не 0.02 px из §6.4: во ViewModel больше нет мёртвой зоны, и порог
> 0.02 px пропускал бы дрожание лежащего пальца (курсор «плыл» бы). Порог на накопленное
> ничего не выбрасывает — задержка не больше 1 px. На живом ТВ по-прежнему не
> проверялось — чек-лист §10 остаётся.

Коротко:

1. Android применяет к **любой** REL-мыши, включая нашу UHID, собственный `VelocityControl`
   (`CursorInputMapper` → `PointerVelocityControl.move`). Это не «особенность физической мыши», а
   безусловный код `InputReader`.
2. У системы по умолчанию `scale = 2^(pointer_speed/4)`, `lowThreshold = 500 counts/s`,
   `highThreshold = 3000 counts/s`, `acceleration = 3.0`. То есть на быстром движении система
   домножает дельту до **3×** (а при `pointer_speed = +7` — до **10.1×**).
3. Наш `POINTER_ACCEL_MAX = 1.9` складывается с системным: на резком рывке суммарный гейн
   доходит до **5.7×** (при `pointer_speed = 0`) и до **19×** при `pointer_speed = +7`.
   Отсюда «улетает через экран».
4. На медленном главный виновник — не ускорение, а `POINTER_DEAD_ZONE = 0.0012`, проверяемая
   **на каждое Compose-событие до накопления остатка**: движение медленнее ~144 px/s пальца
   (при 120 Гц) выбрасывается целиком, а не копится. Отсюда «еле-еле ползёт рывками».
5. Абсолютный HID (ABS_X/ABS_Y) проблему не решает: `EventHub` не считает такое устройство
   курсором без `REL_X/REL_Y`, а `CursorInputMapper` читает только REL. Вариант B невозможен
   без правки framework.
6. Единственный реализуемый путь — остаться на REL HID, убрать свой boost, подавать отчёты
   равномерно и **инвертировать системную кривую** по известным `scale/low/high/acceleration`
   (их печатает `dumpsys input`). Спецификация — §6.

---

## 1. Что происходит сейчас: цепочка до `InputReader`

### 1.1 Compose

`MousePadScreen.kt:381-467` — один `pointerInput` на площадку:

* `:383` — `slopPx = 8.dp`; `:384` — `awaitEachGesture`; `:385` — `awaitFirstDown`.
* `:399-448` — цикл `awaitPointerEvent`; при одном пальце `:443-447`:
  `vm.touchpadMove(delta.x / size.width, delta.y / size.height)`.
  То есть в ViewModel уходит **доля площадки за событие**, а не пиксели и не время.
* `:451-465` — на отпускании: клик, либо `vm.touchpadSettle()` (`:464`).
* События приходят с частотой дисплея/тача (60/120 Гц), но `awaitPointerEvent` отдаёт
  **последнее** состояние; исторические точки Compose здесь не разворачиваются. Это не главная
  причина рывков, но добавляет квантование по времени.

### 1.2 `TvAdbViewModel.touchpadMove`

`app/src/main/java/com/example/tvadbmanager/TvAdbViewModel.kt:1220-1253`:

```text
1222  if (hypot(dxFrac, dyFrac) < POINTER_DEAD_ZONE) return   // 0.0012, до всего остального
1224  now = elapsedRealtime()
1225-1229 elapsed = clamp(now - lastPointerMoveAt, 4, 80) ms (первый раз 16)
1232  dx = dxFrac * POINTER_COUNTS_PER_PAD * sensitivity   // 1700
1233  dy = dyFrac * POINTER_COUNTS_PER_PAD * sensitivity
1236  speed = hypot(dx, dy) / elapsed                       // counts/ms
1237  smoothedPointerSpeed += (speed - smoothed) * 0.35
1238-1241 boost = 1 + 0.9 * min(smoothed / 5.5, 1)
1244-1249 remainder += dx*boost; step = remainder.toInt(); remainder -= step
1250-1252 if (step != 0) injector.move(step, step)
```

Константы — `:79` `POINTER_COUNTS_PER_PAD = 1700f`, `:82` `POINTER_ACCEL_MAX = 1.9f`,
`:85` `POINTER_ACCEL_REF_SPEED = 5.5f` (counts/ms), `:88` `POINTER_SPEED_SMOOTHING = 0.35f`,
`:91` `POINTER_DEAD_ZONE = 0.0012f`. Чувствительность — `:891-897`, диапазон `0.5..3.5`.

Что здесь важно для физики:

* `dx` — **counts**, но `POINTER_COUNTS_PER_PAD` один и тот же для X и Y. На экране 16:9 полный
  проход по горизонтали даёт 1700/1920 = 0.89 ширины, по вертикали 1700/1080 = 1.57 высоты.
  Одна и та же площадка движет курсор по осям с разным гейном — это уже не «как физическая мышь».
* `boost` — не ускорение системы, а **наш** множитель к дельте. Он растёт от 1.0 до 1.9 при
  скорости 0…5.5 counts/ms (0…5500 counts/s).
* `POINTER_DEAD_ZONE` проверяется на **долю площадки за событие** и до накопления остатка;
  при срабатывании `return` — движение этого события **теряется**, а не откладывается.
* `elapsed` ограничен снизу 4 мс и сверху 80 мс; `lastPointerMoveAt` обновляется только для
  прошедших dead zone событий. После серии выброшенных событий скорость считается по большому
  интервалу и занижается; после двух событий подряд — по 4 мс и завышается.
* Дробный остаток ведётся корректно (`:1244-1249`), потерь накопления нет; но он не спасает
  отброшенные dead zone события.

### 1.3 `MouseInjector`

`app/src/main/java/com/example/tvadbmanager/MouseInjector.kt`:

* `:60` `MOVE_INTERVAL_MS = 8`; `:122-133` `move()` только складывает `pendingDx/pendingDy`.
* `:250-270` `nextCommand()`: кнопки/колесо приоритетно, затем движение не чаще 8 мс;
  `:272-279` `takeMoveLocked()` отдаёт `"M %.2f %.2f"` (float, 2 знака).
* `:136-147` `flush()` обнуляет срок и будит писателя; `:225-241` writer шлёт в ADB-поток.

То есть 8 мс — это **склейка на телефоне**, но не гарантия, что на ТВ два HID-отчёта будут
разделлены 8 мс: ADB/TCP может доставить две команды почти одновременно. Для `VelocityTracker`
это скачок скорости.

### 1.4 `MouseServer` / UHID

`tvmouse/src/main/java/com/example/tvmouse/MouseServer.java`:

* `:111-126` HID-дескриптор мыши (5 кнопок + 3 padding, X/Y/Wheel по 8 бит со знаком).
* `:232-233` команда `M` → `:257-278` `move(line)`; `pendingX += Float.parseFloat(...)`,
  затем `(int) pendingX` — дробь копится, потерь нет.
* `:470-485` `UhidPointer.move()`: если |dx| или |dy| > 127, дельта **режется на несколько
  отчётов** `report(stepX, stepY, 0)` без паузы.
* `:533-555` `report()`: 5 байт `[buttons, dx, dy, wheel, 0]`, `UHID_INPUT2`.

Разрезание >127 — отдельный дефект физики: каждый кусок — отдельный `SYN_REPORT` с почти тем же
временем, а `VelocityControl` считает скорость **по каждому отчёту**. Поэтому даже без нашего
`boost` один большой тик может получить системное ускорение 3×.

### 1.5 `InputReader`: где курсор реально двигается

Для HID-устройства с `BTN_MOUSE + REL_X + REL_Y` `EventHub` ставит класс `CURSOR`:

* `android-13 .../reader/EventHub.cpp:2073-2076`:
  `if (BTN_MOUSE && REL_X && REL_Y) classes |= CURSOR;`.
* `reader/InputDevice.cpp:201-203` — для `CURSOR` создаётся `CursorInputMapper`.

Далее `CursorInputMapper`:

* `:142-148` режим `POINTER`: `mSource = AINPUT_SOURCE_MOUSE`, `mXScale = mYScale = 1.0`,
  `mPointerController = getContext()->getPointerController(...)`.
* `:323-325` `deltaX = mCursorMotionAccumulator.getRelativeX() * mXScale`.
* `:346` `mPointerVelocityControl.move(when, &deltaX, &deltaY);`
* `:350-356` при `moved` — `mPointerController->move(deltaX, deltaY)`.
* `:365-370` в `MotionEvent` кладутся абсолютные `AXIS_X/AXIS_Y` курсора и относительные
  `AXIS_RELATIVE_X/Y` (уже после ускорения).

`PointerController`/`MouseCursorController`:

* `frameworks/base/libs/input/PointerController.cpp:121-130` — `move(dx,dy)` применяет
  трансформацию дисплея и зовёт `mCursorController.move`.
* `frameworks/base/libs/input/MouseCursorController.cpp:88-98` — `pointerX += deltaX`;
  `:125-143` — `setPositionLocked` с clamp в `[logicalLeft, logicalRight-1]`.
* Позиция хранится во `float` (`mLocked.pointerX`), спрайт ставится в `updatePointerLocked()`
  (`:367-375`). То есть дробные counts не теряются внутри Android, но HID-отчёт всё равно
  целочисленный.

Итог: **курсор двигает `InputReader` через `PointerController`, а не `InputDispatcher`**
(подробности и доказательства — в `mouse-rca.md` §2). Наш UHID — обычная REL-мышь для этого кода.

---

## 2. Главный вопрос: применяет ли Android своё ускорение к UHID/REL-мыши

**Да, применяет, безусловно, на всех рассмотренных версиях.** Это не зависит от того, USB это,
UHID или uinput: важно только то, что устройство классифицировано как `CURSOR` и его
`CursorInputMapper` находится в режиме `POINTER`.

### 2.1 Маршрут и доказательство

| Версия | Где вызывается `VelocityControl` | Где двигается курсор |
|---|---|---|
| Android 7.1.2 | `services/inputflinger/InputReader.cpp:2635` | `:2644` `mPointerController->move(deltaX, deltaY)` |
| Android 10 | `services/inputflinger/InputReader.cpp:2782` | `:2791` |
| Android 13 | `services/inputflinger/reader/mapper/CursorInputMapper.cpp:346` | `:355` |

Параметры ставятся в `configure`:

* Android 13 — `CursorInputMapper.cpp:191-202`: если режим не `POINTER_RELATIVE`, то
  `mPointerVelocityControl.setParameters(config->pointerVelocityControlParameters)` (`:199`).
* Android 10 — `InputReader.cpp:2642-2645`; Android 7 — `InputReader.cpp:2501-2504`.

`PointerController` создаётся из `InputReader`:

* `reader/InputReader.cpp:436-445` `getPointerControllerLocked` → `mPolicy->obtainPointerController`;
* JNI `services/core/jni/com_android_server_input_InputManagerService.cpp:646-659` — создаёт
  `PointerController::create(this, mLooper, ...)`.

UHID здесь ничем не отличается от USB: после регистрации это обычное input-устройство,
и физическая USB-мышь на этом же ТВ получает **те же** `scale`/`acceleration`. Поэтому
сравнение с настоящей мышью — хороший baseline: если она тоже «разгоняется», дело в
системных настройках/прошивке, а не в UHID.

### 2.2 Формула `VelocityControl`

`libs/input/VelocityControl.cpp:71-107` (одинаково в 7/10/13):

```c
float scale = mParameters.scale;
float speed = hypotf(vx, vy) * scale;          // scaled counts/s
if (speed >= highThreshold)      scale *= acceleration;
else if (speed > lowThreshold)   scale *= 1 + (speed - lowThreshold)
                                        / (highThreshold - lowThreshold)
                                        * (acceleration - 1);
...
*deltaX *= scale;
*deltaY *= scale;
```

`vx/vy` — скорость из `VelocityTracker` по нашим HID-отчётам, в counts/s. `scale` — это
`pointer_speed`-множитель, а `acceleration` — системное ускорение.

Ключевое: **система умножает и скорость (для выбора режима), и саму дельту**. Поэтому
`scale` входит дважды: в аргумент сравнения с порогами и в выход.

`STOP_TIME` — 500 мс (`include/input/VelocityControl.h:96`): после паузы >500 мс трекер
сбрасывается; при движении с паузами <500 мс история сохраняется. Наши 8 мс-отчёты её не рвут,
но редкие/рваные отчёты меняют оценку скорости.

### 2.3 Откуда берутся `scale`, `low`, `high`, `acceleration`

`InputReaderConfiguration` в Android 13 (`services/inputflinger/include/InputReaderBase.h:290-296`):

```cpp
pointerVelocityControlParameters(1.0f, 500.0f, 3000.0f,
        static_cast<float>(android::os::IInputConstants::DEFAULT_POINTER_ACCELERATION)),
wheelVelocityControlParameters(1.0f, 15.0f, 50.0f, 4.0f),
```

`DEFAULT_POINTER_ACCELERATION` — **3** (`libs/input/android/os/IInputConstants.aidl:51`), а не 2.
В Android 7 то же самое задано явно: `services/inputflinger/InputReader.h:236`
`pointerVelocityControlParameters(1.0f, 500.0f, 3000.0f, 3.0f)`.

`scale` и `acceleration` переопределяются из Java/JNI при каждой смене настроек:

* `services/core/jni/com_android_server_input_InputManagerService.cpp:629-631`:
  `scale = exp2f(mLocked.pointerSpeed * POINTER_SPEED_EXPONENT); acceleration = mLocked.pointerAcceleration;`
* `POINTER_SPEED_EXPONENT = 1.0f / 4` (`:88`); `pointerSpeed` инициализируется 0 (`:416-417`),
  меняется через `setPointerSpeed` (`:1042-1056`), `setPointerAcceleration` (`:1058-1072`).
* Java: `InputManagerService.java:1829-1837` читает `Settings.System.POINTER_SPEED` и зовёт
  `mNative.setPointerSpeed`; диапазон `MIN_POINTER_SPEED = -7`, `MAX = +7`,
  `DEFAULT = 0` (`InputManager.java:194/200/206`).

Отсюда:

```text
scale = 2^(pointer_speed / 4)
pointer_speed = -7  -> scale = 0.297
pointer_speed =  0  -> scale = 1.000
pointer_speed = +7  -> scale = 3.364
```

`dumpsys input` печатает и `Pointer Speed`, и `Pointer Acceleration`
(родной JNI dump: `com_android_server_input_InputManagerService.cpp:444-445`), и точные
параметры reader: `InputReader.cpp:835-841`:

```text
PointerVelocityControlParameters: scale=1.000, lowThreshold=500.000, highThreshold=3000.000, acceleration=3.000
```

**Важно:** в Android 7/10/13 в `frameworks/base/core/res/res/values/config.xml` **нет**
`config_cursorVelocityControl*` (проверено: там только `config_cursorWindowSize` и т.п.,
например `config.xml:2369`). Эти параметры живут в `InputReaderConfiguration` и JNI; искать
их в `config.xml` бессмысленно — в этих версиях их там нет.

### 2.4 Зависимость от версии Android

Математика `VelocityControl` не менялась: 7/10/13 используют одни и те же поля и формулу
(`VelocityControl.cpp:71-107`, `VelocityControl.h:96`). Менялась только архитектура:

* Android 7/10: `CursorInputMapper` — вложенный класс в `InputReader.cpp`; вызовы
  `:2635`/`:2782`, `PointerController` — в `frameworks/base/libs/input/PointerController.cpp`.
* Android 13: `CursorInputMapper` вынесен в `reader/mapper/CursorInputMapper.cpp`, а курсор —
  в `MouseCursorController.cpp`; вызовы `:346`/`:355`.
* В Android 10 (и 13) есть `POINTER_RELATIVE` (pointer capture). В Android 13 при этом режиме
  параметры **обнуляются** (`CursorInputMapper.cpp:193-197`); в Android 10 они остаются
  системными (`InputReader.cpp:2642-2645`). Но курсор в этом режиме всё равно
  **скрывается** (`fade`, Android 13 `:172`, Android 10 `:2624`), а события идут приложению
  как `SOURCE_MOUSE_RELATIVE`. Для системного курсора это не путь.
* Режима `ABSOLUTE` у `CursorInputMapper` нет ни в одной версии: только
  `POINTER`, `POINTER_RELATIVE`, `NAVIGATION` (`CursorInputMapper.cpp:136-156`).

### 2.5 Как складывается с нашим `boost`

Наш код (`TvAdbViewModel.kt:1236-1241`) считает `speed` в counts/ms и делает
`boost = 1 + 0.9 * min(speed/5.5, 1)`, затем `dx *= boost`. Система видит уже
**увеличенную** дельту и считает скорость по ней.

Суммарный гейн:

```text
G_total(A) = boost(A) * scale * k(A * boost(A) * scale)
```

где `A` — «сырая» скорость пальца в counts/s, `k` — системная кривая из §2.2.

Численно (sens = 0.5, телефонная площадка 1000 px, ТВ 1920×1080, `pointer_speed = 0`):

| Движение пальца | «Сырой» target, px | Старый код, px | Отношение |
|---|---:|---:|---:|
| медленный дрейф 100 px/s, 1 с | 96 | **0** (dead zone) | — |
| средний 1000 px/s, 0.5 с | 480 | 659 | 1.37× |
| быстрый 3000 px/s, 0.2 с | 576 | 2100 | 3.65× |
| резкий flick 6000 px/s, 0.1 с | 576 | 2559 | 4.44× |

При `sens = 1.0` те же трассы: средний 2505 px (2.61×), быстрый 5364 px (4.67×),
flick 5631 px (4.89×). Это уже не «поправка», а другая физика.

Если на ТВ `pointer_speed = +7` (`scale = 3.364`), старый flick на 0.1 с даёт **18940 px**
(≈9.9 ширины экрана 1920 px, или 17.5 его высот) вместо 1152 px. Если `pointer_speed = -7` —
наоборот, 1674 px.
Поэтому `pointer_speed` обязательно читать и учитывать: это множитель, который пользователь
мог выставить в настройках ТВ.

---

## 3. Почему на медленном — рывками

По порядку вклада:

### 3.1 Dead zone выбрасывает движение, а не копит его

`TvAdbViewModel.kt:1222`:

```kotlin
if (hypot(dxFrac, dyFrac) < POINTER_DEAD_ZONE) return
```

`POINTER_DEAD_ZONE = 0.0012` — это доля **площадки за одно событие**. Для площадки 1000 px
это 1.2 px за событие. При 120 Гц всё, что медленнее `1.2 * 120 = 144 px/s` движения пальца,
не доходит до курсора вообще; при 60 Гц — медленнее 72 px/s. При sens = 0.5 это тем более
незаметно: даже прошедшее событие даёт 1–2 counts.

Хуже: `return` стоит **до** `pointerRemainderX += dx`, поэтому отброшенное не накапливается.
Медленный дрейф 100 px/s даёт 0 px на экране (в таблице выше), а когда палец чуть ускоряется,
появляется одиночный шаг 1–2 px. Это и есть «ползёт рывками».

Правильная мёртвая зона — **шумовой гейт на накопленное движение**: если за тик меньше
0.02 px, не отправлять отчёт, но оставить значение в `pending`; тогда оно выйдет следующим
тиком. Ничего не теряется.

### 3.2 `elapsed` и `lastPointerMoveAt`

`:1224-1230`: `elapsed = clamp(now - lastPointerMoveAt, 4, 80)`. `lastPointerMoveAt`
обновляется только после dead zone (`:1230`). Если 10 событий подряд отброшены, следующее
прошедшее событие считает скорость по 80 мс (clamp), то есть занижает её в 10 раз. Если два
события пришли через 3 мс, `elapsed = 4` — завышает. От этого `boost` дёргается, а вместе с
ним и дельта.

### 3.3 Квантование counts

REL HID передаёт **целые** counts; 1 count = 1 px (`CursorInputMapper.cpp:146-147` `mXScale = 1.0`).
При медленном движении на тик приходится меньше 1 count. Внутри Android позиция `float`
(`MouseCursorController.cpp:98/125-143`), но HID-отчёт всё равно целочисленный, а спрайт
композитится на 60 Гц. Поэтому минимальный шаг — 1 px; при 30 px/s это 1 px каждые 33 мс,
и глаз видит ступеньки. Это физический предел REL-мыши, а не баг; важно не терять накопление.

### 3.4 8 мс-склейка и сеть

`MouseInjector.kt:250-279` отправляет движение не чаще 8 мс, но ADB-поток может доставить
две команды подряд. `MouseServer` пишет HID-отчёты сразу по каждой `M` (`:257-278`), без
собственного таймера. В итоге интервалы между `SYN_REPORT` на ТВ — не ровные 8 мс, а
«8 мс ± сеть». `VelocityTracker` считает скорость по фактическим временам; при уплотнении
двух отчётов скорость удваивается, при разрежении — падает. Это делает системное ускорение
непредсказуемым даже на средних скоростях.

### 3.5 Склейка и очередь

`MouseInjector` склеивает движение (это не потеря, а укрупнение шага), кнопки идут отдельно
(`:281-296`). Очередь `controls` не выбрасывает `D/U`, это правильно. Для физики важно, что
`M` не имеет таймера на стороне ТВ: пока палец движется, отчёты идут пачками, пока стоит —
ничего. Для `VelocityTracker` пауза <500 мс не сбрасывает историю, поэтому после остановки
и возобновления скорость может скакнуть.

---

## 4. Почему на резком — «улетает через экран»

Складываются три множителя:

1. **Наш boost** до 1.9× (`TvAdbViewModel.kt:1238-1241`).
2. **Системный `scale`** `2^(pointer_speed/4)`; при 0 это 1.0, но пользователь мог поставить +7.
3. **Системное ускорение 3×** при скорости ≥3000 counts/s (`VelocityControl.cpp:75-77`).

Для быстрого flick 6000 px/s пальца на площадке 1000 px при sens = 1.0:
`dx` за 8 мс ≈ 85 counts, `speed ≈ 10 counts/ms`, `boost` насыщается в 1.9; система видит
~19 тыс. counts/s → `k = 3`, итог **≈5.7×**. За 0.1 с курсор проходит ~5.6 тыс. px, то есть
почти 3 ширины экрана 1920 px. Это ровно то, что видит пользователь.

Дополнительно `UhidPointer.move()` режет дельту >127 на несколько отчётов
(`MouseServer.java:470-485`). Если один тик накопил, например, 300 counts, уйдут отчёты
127+127+46 почти без паузы. Каждый отчёт `VelocityTracker` увидит как очень быстрый
(127 counts за ~0 мс), и система применит 3× к каждому. Даже без boost это даёт скачок.
Поэтому в новой схеме — **один отчёт на тик, ≤120 counts**.

---

## 5. Варианты

### A. Остаться на REL HID, убрать boost, линеаризовать систему (рекомендуется)

Идея: мы знаем точную кривую `VelocityControl` (её параметры печатает `dumpsys input`);
заранее делим дельту на системный гейн, чтобы на выходе получить ровно то, что задал палец.
Это не «подбор на глаз», а обратная функция к коду AOSP.

Плюсы:

* системный курсор, настоящий HID, кнопки/колесо без изменений;
* 1.0 = полный проход площадки = ровно ширина/высота экрана (по осям);
* медленное не теряется, быстрое не разгоняется;
* не зависит от `pointer_speed` ТВ и версии Android (7/10/13 — одна формула);
* проверяемо на JVM без ТВ.

Минусы:

* нужен доступ к `dumpsys input`/`settings` из `app_process` (shell это умеет; проверить на ТВ);
* один дополнительный поток-пейсер в `MouseServer`;
* при смене `pointer_speed` на ТВ нужно перечитать параметры (опрос раз в 2–10 с).

### B. Абсолютный HID (ABS_X/ABS_Y + BTN_MOUSE, 0..32767) — **не работает**

Это важный отрицательный результат, чтобы не тратить время:

1. `EventHub` ставит `CURSOR` только при `BTN_MOUSE && REL_X && REL_Y`
   (`EventHub.cpp:2073-2076`). У абсолютного дескриптора без REL этого класса нет;
   `INPUT_PROP_POINTER` в этой проверке не участвует.
   Дескриптор выглядел бы так (без REL_X/REL_Y):

   ```text
   Usage Page (Generic Desktop), Usage (Mouse), Collection (Application)
     Usage (Pointer), Collection (Physical)
       Usage Min 1, Usage Max 5, Logical 0..1, Report Size 1, Report Count 5,
         Input (Data,Var,Abs)                 ; 5 кнопок
       Padding 3
       Usage (X), Logical 0..32767, Report Size 16, Report Count 1,
         Input (Data,Var,Abs)                 ; ABS_X
       Usage (Y), Logical 0..32767, Report Size 16, Report Count 1,
         Input (Data,Var,Abs)                 ; ABS_Y
     End Collection
   End Collection
   ```

   Такой дескриптор даст `EV_ABS/ABS_X/ABS_Y` и `BTN_*`, но не `REL_X/REL_Y`.
2. Без `CURSOR` `CursorInputMapper` не создаётся (`InputDevice.cpp:201-203`); устройство
   с `BTN_MOUSE` и ABS-осями может попасть в `KEYBOARD`/`JOYSTICK` или остаться без
   подходящего маппера (`EventHub.cpp:2065-2071, 2111-2122`), но курсора в любом случае
   не будет.
3. Если добавить `REL_X/REL_Y`, чтобы получить `CURSOR`, `CursorInputMapper` всё равно читает
   **только REL**: `CursorMotionAccumulator::process` обрабатывает `EV_REL/REL_X/REL_Y`
   (`CursorInputMapper.cpp:50-61`), ABS-поля он не смотрит. Абсолютные координаты — мёртвый груз.
4. Если добавить `BTN_TOUCH`, устройство станет `TOUCH` (`EventHub.cpp:2098-2100`) и пойдёт
   в `TouchInputMapper`; это тачскрин/тачпад, а не системный курсор. Причём pointer-режим
   `TouchInputMapper` тоже вызывает `mPointerVelocityControl.move`
   (`TouchInputMapper.cpp:2860`), то есть ускорение не обходится.
5. Режима `ABSOLUTE` в `CursorInputMapper` нет (`:136-156`).

Вывод: вариант B невозможен на стоковом Android без правки `InputReader`/`EventHub`.
Если нужен абсолютный ввод, это отдельное приложение на ТВ, рисующее свой курсор, а не
системный.

### C. Другие варианты — почему не лучше

* **Pointer capture** (`SOURCE_MOUSE_RELATIVE`): в Android 13 параметры обнуляются
  (`CursorInputMapper.cpp:193-197`), но курсор скрывается (`fade`, `:172`), события получает
  только приложение. В Android 10 обнуления ещё нет, но курсор тоже скрывается (`:2624`).
  Для системного курсора не подходит.
* **HID-тачпад (ABS_MT + `INPUT_PROP_POINTER`)**: `TouchInputMapper` станет
  `DeviceMode::POINTER` (`TouchInputMapper.cpp:891-894`) и будет двигать курсор через
  `PointerController` (`:2865`), но перед этим всё равно применит
  `mPointerVelocityControl.move` (`:2860`) с теми же параметрами. Плюс сложный
  multi-touch дескриптор и IDC. Не лучше A.
* **Сменить `pointer_speed` через `settings put system pointer_speed`**: это меняет только
  `scale` (`2^(N/4)`), но **не** `acceleration = 3` и не пороги. Быстрый flick всё равно
  получит 3×; менять глобальную настройку пользователя ради своего приложения — плохо.
* **Отключить `pointerAcceleration` через скрытый API**: в `InputManagerService` есть
  внутренний `setPointerAcceleration` (`:1840-1843`), но в AOSP 13 в `IInputManager.aidl`
  нет публичного метода (только `tryPointerSpeed`, `:59`), и это не контракт для
  `app_process`; на разных прошивках по-разному. Не закладываться.
* **Нативный uinput-хелпер**: та же REL-мышь, тот же `CursorInputMapper` и то же ускорение;
  сложнее и требует root/NDK. Не лучше A.

Итог: **A**, с обязательной компенсацией, а не «просто убрать boost».

---

## 6. Спецификация A (готова к реализации)

### 6.1 Карта «палец → пиксели → counts»

Публичный API ViewModel не меняем: `touchpadMove(dxFrac, dyFrac)`, `sensitivity` 0.5..3.5,
`touchpadSettle()`. Меняется только внутренняя математика.

1. В `TvAdbViewModel.touchpadMove` больше нет ни `POINTER_DEAD_ZONE`-return, ни `boost`,
   ни `POINTER_SPEED_SMOOTHING` на гейн.
2. Целевое перемещение в **пикселях экрана**:

```text
targetDx = dxFrac * screenWidth  * sensitivity
targetDy = dyFrac * screenHeight * sensitivity
```

где `screenWidth/Height` — из `MouseInjector.screenWidth/Height` (пришли в `READY`, см.
`MouseInjector.kt:30-31`, `AdbManager.kt:664-667`); fallback 1920×1080.

   На 4K/override-разрешениях `wm size` может дать 3840, а логический viewport курсора —
   1920. Для gain нужен именно **логический размер в пикселях** (не dp): сервер должен
   напечатать `INFO display logical=WxH` (из `dumpsys display`, поля `DisplayInfo`
   `logicalWidth/Height`, или из `wm size`, если они совпадают), а ViewModel использовать
   его; `screenWidth/Height` из `READY` остаются для hover-координат.

   При `sensitivity = 1.0` полный проход по ширине площадки = ровно `screenWidth` px,
   по высоте = `screenHeight` px. При 0.5 — половина экрана, при 3.5 — 3.5 экрана.

3. Дробный `targetX/targetY` копится в ViewModel (float) и отправляется в инжектор
   как float `M dx dy` (протокол уже float, `MouseInjector.kt:278`). Округление — только
   на стороне ТВ, в тике. Никаких `toInt()` в ViewModel: иначе на медленном теряются
   суб-пиксельные дельты.
4. `touchpadSettle()` досылает остаток (как сейчас `:1256-1262`), но без boost.

### 6.2 Обратная функция `VelocityControl`

На ТВ при старте читаем:

* `settings get system pointer_speed` → `N` (null → 0, clamp −7..7);
* `dumpsys input` → строка
  `PointerVelocityControlParameters: scale=S, lowThreshold=L, highThreshold=H, acceleration=G`.

Если `dumpsys` не удался: `S = 2^(N/4)`, `L = 500`, `H = 3000`, `G = 3` (AOSP-дефолты,
`InputReaderBase.h:290-296`, `IInputConstants.aidl:51`). Если `S` из dump есть — используем
его (он уже включает `pointer_speed`).

Пусть `A` — желаемая скорость курсора в px/s (== counts/s после системы), `u` — скорость
на входе `VelocityControl` **после** умножения на `S`, `v = u/S` — то, что должны выдать
наши counts/s. Система делает `A = u * k(u)`, где

```text
k(u) = 1                                   , u <= L
     = 1 + (u-L)/(H-L) * (G-1)             , L < u < H
     = G                                   , u >= H
```

Обратная функция:

```text
if (G <= 1 || A <= L)          u = A
else if (A >= H*G)             u = A / G
else:
    a = (G - 1) / (H - L)
    b = 1 - a*L
    u = (-b + sqrt(b*b + 4*a*A)) / (2*a)      // положительный корень
v_emit = u / S
counts_per_tick = v_emit * dt
```

Проверка (S=1, L=500, H=3000, G=3):

| A, px/s | u, counts/s | k(u) | u·k |
|---:|---:|---:|---:|
| 100 | 100.00 | 1.000 | 100.0 |
| 500 | 500.00 | 1.000 | 500.0 |
| 1000 | 804.25 | 1.243 | 1000.0 |
| 3000 | 1597.47 | 1.878 | 3000.0 |
| 9000 | 3000.00 | 3.000 | 9000.0 |
| 15000 | 5000.00 | 3.000 | 15000.0 |

Именно это даёт линейность: медленное идёт 1:1, среднее компенсируется, быстрое
не выходит за 3×, а `pointer_speed` сокращается.

Псевдокод тика (Java, `MouseServer`):

```java
// pendingX/pendingY — px, накопленные из команд M (float)
// residualX/residualY — дробные counts, переносятся между тиками
// dt = 0.008f, CAP = 120

float dx = pendingX, dy = pendingY;
pendingX = pendingY = 0f;
if (Math.hypot(dx, dy) < 0.02f) {          // шумовой гейт, НЕ потеря
    pendingX += dx; pendingY += dy;         // вернуть в очередь
    return;
}
float A = (float)(Math.hypot(dx, dy) / dt); // px/s == counts/s после системы
float u = inverseScaledSpeed(A, S, L, H, G);
float vEmit = u / S;                        // counts/s
float factor = vEmit / A;                   // counts на px
float cx = dx * factor + residualX;
float cy = dy * factor + residualY;
float mag = (float)Math.hypot(cx, cy);
if (mag > CAP) {                            // ограничение скорости
    float k = CAP / mag;
    cx *= k; cy *= k;
    // важно: избыток НЕ копим, иначе курсор «доедет» после пальца
}
int ix = (int) cx, iy = (int) cy;
residualX = cx - ix; residualY = cy - iy;
if (ix != 0 || iy != 0) pointer.move(ix, iy);
```

Пояснения:

* `factor` — не константа: на медленном он `1/S`, на быстром `1/(S*G)`, в середине —
  из квадратного уравнения. Поэтому нельзя просто «поделить на 3».
* `residual` обязателен: иначе на медленном 0.3 counts/тик вечно округляется в 0.
* `CAP = 120` counts/tick = 15 000 counts/s; при `dt = 8 мс` это один HID-отчёт
  (лимит 127). Если `S` низкий, предел по экрану ниже (`120*S*G` px/s); это осознанное
  ограничение, чтобы flick не «телепортировал».
* При `mag > CAP` избыток **отбрасывается**, а не переносится: иначе после резкого
  движения курсор продолжит ехать по инерции после остановки пальца.
* Первый отчёт после паузы >500 мс: `VelocityTracker` сброшен (`STOP_TIME`,
  `VelocityControl.h:96`), `getVelocity()` может вернуть `false` — система не применит
  ускорение, и компенсация в этот тик даст недобор. Это максимум один тик (8 мс);
  если важно, первые 1–2 тика после паузы не компенсировать (`factor = 1/S`).


### 6.3 Равномерная подача: пейсер на ТВ

Сейчас `MouseServer.move()` (`:257-278`) сразу пишет отчёт на каждую `M`; интервалы
определяются сетью. Нужно:

1. `M` только добавляет в `pendingX/pendingY` (float px), не пишет HID.
2. Отдельный поток (или `ScheduledExecutorService`) каждые **8 мс** вызывает `tick()` из §6.2
   и делает ровно один `pointer.move(ix, iy)`.
3. Кнопки/колесо (`D/U/C/R/S`) по-прежнему обрабатываются сразу; `report()` уже включает
   текущее состояние кнопок, поэтому вклинивание между тиками безопасно.
4. `MouseInjector` можно оставить как есть (8 мс-склейка), но она перестаёт быть источником
   тайминга: ТВ сам решает, когда писать отчёт. Это устраняет «пачки» из ADB.
5. `UhidPointer.move()` оставить с резкой >127 как страховку, но при `CAP=120` и одном
   отчёте на тик она не должна срабатывать. Если сработала — это сигнал, что `CAP`/пейсер
   настроены неверно.
6. Потокобезопасность: тик и кнопки пишут в один `Pointer`; `deliver()`/`degrade()`
   (`MouseServer.java:319-350`) сейчас не рассчитаны на два писателя. Нужен один lock
   вокруг `pending`, `pointer.move` и `deliver`, либо остановка тика на время `degrade`.
   `pendingX/Y` — под тем же lock, что и `move(String)`.

Почему 8 мс: 125 Гц — стандартная частота USB-мыши; при 60 Гц композиции это 2 отчёта на
кадр, курсор не «зудит». Можно 4 мс (250 Гц), если на ТВ заметна ступенька; но тогда
`CAP` надо уменьшить до ~60, чтобы не резать >127.

### 6.4 Мёртвая зона, остаток, ограничение

* **Мёртвая зона**: только на накопленный тик, порог 0.02 px (2.5 px/s). Если меньше —
  вернуть в `pending`, не выбрасывать. Никаких `return` до накопления.
* **Остаток**: float `residualX/Y` в `MouseServer`; в ViewModel — float `targetX/Y`.
  Округление — `(int)` с переносом остатка, как в псевдокоде. Не `round()` на каждом тике:
  это даёт +0.5 px ошибки на тик и «дрожание» на медленном.
* **Ограничение скорости**: `CAP = 120` counts/tick. При `S=1, G=3` это 15 000 px/s
  (14 экранов 1080p в секунду) — с запасом; при `S=0.297` — ~13 400 px/s. Всё, что выше,
  режется; это лучше, чем «улетел через экран».
* **Сглаживание**: не нужно на дельту. Если хочется гасить дрожание Compose, сглаживать
  **оценку A** (EMA α≈0.5), а `dx/dy` брать текущие; иначе появится лаг. Начинать без
  сглаживания — пейсер сам усредняет.
* **Направление**: `factor` — скаляр, применяется к обеим осям; угол сохраняется.
  При `dx=dy=0` отчёт не шлём.

### 6.5 Handshake и диагностика

Добавить в `INFO` (не меняя `READY`):

```text
INFO pointer_speed=0 scale=1.000 low=500.000 high=3000.000 accel=3.000 source=dumpsys
INFO display=1920x1080 density=320 logical=1920x1080
INFO physics=linear-v1 cap=120 tick=8ms
```

* `source=dumpsys|settings|default` — откуда взяты параметры; это первое, что нужно видеть
  в «Диагностике».
* Если `dumpsys` вернул `Pointer Acceleration: 3.000` и `scale`, использовать их.
* Если `pointer_speed` изменился (пользователь покрутил настройку ТВ) — перечитать
  `settings get system pointer_speed` раз в 2 с и обновить `S`; `L/H/G` можно не трогать.
* В `mouseDiagnostics` (`TvAdbViewModel`) это уже отобразится: `MouseInjector` парсит `INFO`
  (`MouseInjector.kt:307-311`) и складывает в `runtimeInfo` (`:363-369`).

### 6.6 Что меняется в файлах (обзор, без правок аналитика)

| Файл | Что |
|---|---|
| `TvAdbViewModel.kt:79-91, 1220-1274` | убрать `POINTER_DEAD_ZONE`-return, `POINTER_ACCEL_*`, `POINTER_SPEED_SMOOTHING`; считать `target = frac * screen * sensitivity`; float-накопление; `settle` без boost |
| `MouseInjector.kt:250-279` | оставить 8 мс-склейку как транспорт; можно отправлять `M` без округления; не добавлять ускорение |
| `MouseServer.java:257-278` | `M` → только `pendingX/Y`; вынести `tick()` в поток 8 мс |
| `MouseServer.java:354-384` | при старте прочитать `settings`/`dumpsys`, напечатать `INFO` |
| `MouseServer.java:470-485, 533-555` | один отчёт на тик, `CAP=120`; резка >127 — только страховка |
| `MouseInjector.kt:30-31` / `AdbManager.kt:664-667` | использовать `screenWidth/Height` из `READY` для gain |

Публичный API ViewModel (`sensitivity`, `touchpadMove`, `touchpadSettle`, `MouseState`)
не меняется; UI-слайдер 0.5..3.5 остаётся.

---

## 7. Проверка без ТВ

### 7.1 Синтетические трассы

Эталон: площадка телефона 1000 px, ТВ 1920×1080, `S=1`, `L=500`, `H=3000`, `G=3`,
`CAP=120`, тик 8 мс. «Target» — сколько px должно быть пройдено по формуле
`frac * screen * sensitivity`.

| Трасса | Вход | Target, px | Старый код, px | Новый код, px |
|---|---|---:|---:|---:|
| медленный дрейф | 100 px/s пальца, 1 с, sens 0.5 | 96 | **0** (dead zone) | 96 ± 2 |
| медленный дрейф | 100 px/s, 1 с, sens 1.0 | 192 | **0** | 192 ± 2 |
| средний | 1000 px/s, 0.5 с, sens 0.5 | 480 | 659 | 480 ± 5 |
| средний | 1000 px/s, 0.5 с, sens 1.0 | 960 | 2505 | 960 ± 8 |
| быстрый | 3000 px/s, 0.2 с, sens 1.0 | 1152 | 5364 | 1152 ± 10 |
| flick | 6000 px/s, 0.1 с, sens 1.0 | 1152 | 5631 | 1152 ± 10 |
| flick, ТВ +7 | 6000 px/s, 0.1 с, sens 1.0, S=3.364 | 1152 | 18940 | 1152 ± 12 |
| flick, ТВ −7 | 6000 px/s, 0.1 с, sens 1.0, S=0.297 | 1152 | 1674 | 1152 ± 12 |
| медленный, sens 3.5 | 100 px/s, 1 с | 672 | 0 | 672 ± 8 |
| быстрый, sens 3.5 | 3000 px/s, 0.2 с | 4032 | 20184 | 4032 ± 40 |

Старые значения — из модели старого кода (dead zone + boost 1.9 + система 3×), не замер с ТВ.
Они объясняют жалобу: на 0.5 медленное = 0, на быстром перелёт в 3.7–4.9 раза.

### 7.2 Метрики приёмки

Для каждой трассы считать:

1. **Суммарное перемещение** `Σ ix, Σ iy` против target: допуск ±1 px на 1 с,
   ±0.5 % на длинных трассах.
2. **Линейность**: отношение `output/target` на slow/medium/fast/flick должно быть
   1.00 ± 0.03 (кроме участков, где сработал `CAP`; там фиксировать saturation).
3. **Максимальный шаг**: `max hypot(ix,iy) ≤ 120` counts/tick; в HID-отчёт — ≤127.
4. **Нет «мёртвых» окон**: на медленном дрейфе не должно быть интервалов >2 тиков
   без движения, если target растёт.
5. **Нет перелёта после остановки**: после последнего `M` курсор не должен пройти больше
   1–2 px (остаток), иначе `pending` где-то копится.
6. **Один отчёт на тик**: счётчик `report()` не должен превышать число тиков с ненулевой
   дельтой (кроме кнопок/колеса).

### 7.3 Тесты на JVM

1. `VelocityControlModel` — точная копия `VelocityControl.cpp:71-107` (S/L/H/G). Подать
   последовательность counts с шагом 8 мс, получить output; проверить, что inverse-функция
   даёт output = target ±0.5 % для A = 100, 500, 1000, 3000, 9000, 15000.
2. `PointerPhysicsTest` с фейковыми часами:
   * slow 100 px/s 1 с → 96/192 px;
   * fast 6000 px/s 0.1 с → 1152 px;
   * full pad sens 1.0 → ровно `screenWidth` px;
   * sens 0.5 → ровно половина;
   * `S` = 0.297/1/3.364 → одинаковый output (в пределах допуска);
   * `CAP` → saturation и отсутствие «хвоста».
3. `DumpsysParserTest` на реальных строках:

```text
Pointer Speed: 0
Pointer Acceleration: 3.000
PointerVelocityControlParameters: scale=1.000, lowThreshold=500.000, highThreshold=3000.000, acceleration=3.000
```

   и на отсутствии строки (fallback).
4. Property-test: случайные трассы, `Σ output` всегда в пределах ±1 px от `Σ target`
   (кроме saturation), направление сохраняется.

---

## 8. Ограничения и источники

Ограничения:

* Нет ТВ/телефона: ни одна трасса не измерена на железе; таблицы — модель старого и нового
  кода, а не `screencap`/лог.
* OEM-прошивки могут менять `pointerAcceleration`, пороги, `pointer_speed`, поведение
  `dumpsys`, права `app_process` на `dumpsys input`; поэтому в handshake — `source=` и
  фактические значения.
* `dumpsys input` может быть недоступен из `app_process` на конкретной прошивке; тогда
  fallback по `settings get system pointer_speed` + дефолты AOSP, и это видно в `INFO`.
* Формула компенсации предполагает, что `VelocityTracker` оценивает скорость по нашим
  отчётам с шагом 8 мс; при сильном джиттере пейсера допуск ±3 % может не выполняться.
* На 4K/override-разрешениях `wm size` может не совпадать с логическим viewport
  `PointerController`; это отдельная проверка §10.5.

Источники (AOSP; номера строк — из этих тегов):

* Android 13:
  * `services/inputflinger/reader/EventHub.cpp:2067-2076, 2090-2100, 2111-2122` —
    классификация CURSOR/TOUCH/KEYBOARD/JOYSTICK.
  * `services/inputflinger/reader/mapper/CursorInputMapper.cpp:50-61, 136-156, 191-202,
    323-325, 346, 350-370` — REL-аккумулятор, режимы, velocity control, курсор.
  * `libs/input/VelocityControl.cpp:71-107`; `include/input/VelocityControl.h:29-103`.
  * `services/inputflinger/include/InputReaderBase.h:290-296` — дефолты 1.0/500/3000/3.
  * `libs/input/android/os/IInputConstants.aidl:51` — `DEFAULT_POINTER_ACCELERATION = 3`.
  * `services/core/jni/com_android_server_input_InputManagerService.cpp:88, 416-417,
    629-631, 1042-1072` — `scale=2^(N/4)`, `acceleration`, `setPointerSpeed`.
  * `frameworks/base/libs/input/PointerController.cpp:121-130`;
    `frameworks/base/libs/input/MouseCursorController.cpp:88-98, 125-143, 367-375`.
  * `services/inputflinger/reader/InputReader.cpp:436-445, 835-841` — pointer controller,
    dump параметров.
  * `services/inputflinger/reader/mapper/TouchInputMapper.cpp:436-450, 891-894, 2860-2865` —
    touchpad/pointer mode тоже использует `VelocityControl`.
* Android 10:
  * `services/inputflinger/InputReader.cpp:2642-2645, 2782, 2791`;
  * JNI `.../com_android_server_input_InputManagerService.cpp:547-548`.
* Android 7.1.2:
  * `services/inputflinger/InputReader.cpp:2501-2504, 2635, 2644`;
  * `services/inputflinger/InputReader.h:236` — дефолт 1.0/500/3000/3.0;
  * JNI `.../com_android_server_input_InputManagerService.cpp:457-458`.
* `frameworks/base/core/res/res/values/config.xml` (13): `config_cursorVelocityControl*`
  отсутствуют; есть только `config_cursorWindowSize` (`:2369`).

Ссылки на исходники (для перехода по строкам):

* https://android.googlesource.com/platform/frameworks/native/+/refs/tags/android-13.0.0_r83/services/inputflinger/reader/mapper/CursorInputMapper.cpp
* https://android.googlesource.com/platform/frameworks/native/+/refs/tags/android-13.0.0_r83/libs/input/VelocityControl.cpp
* https://android.googlesource.com/platform/frameworks/native/+/refs/tags/android-13.0.0_r83/services/inputflinger/reader/EventHub.cpp
* https://android.googlesource.com/platform/frameworks/native/+/refs/tags/android-13.0.0_r83/services/inputflinger/include/InputReaderBase.h
* https://android.googlesource.com/platform/frameworks/base/+/refs/tags/android-13.0.0_r83/services/core/jni/com_android_server_input_InputManagerService.cpp
* https://android.googlesource.com/platform/frameworks/base/+/refs/tags/android-13.0.0_r83/libs/input/MouseCursorController.cpp
* https://android.googlesource.com/platform/frameworks/base/+/refs/tags/android-13.0.0_r83/libs/input/PointerController.cpp
* https://android.googlesource.com/platform/frameworks/native/+/refs/tags/android-13.0.0_r83/services/inputflinger/reader/mapper/TouchInputMapper.cpp
* Android 10: https://android.googlesource.com/platform/frameworks/native/+/refs/tags/android-10.0.0_r47/services/inputflinger/InputReader.cpp
* Android 7.1.2: https://android.googlesource.com/platform/frameworks/native/+/refs/tags/android-7.1.2_r39/services/inputflinger/InputReader.cpp

---

## 9. Что делать инженеру

1. **Вынести физику в чистый модуль** (Kotlin `PointerPhysics` или Java-класс в `tvmouse`):
   `inverseScaledSpeed(A,S,L,H,G)`, `tick(pending, dt, params)`, `residual`.
   Сначала тесты §7.3, потом подключение.
2. **`TvAdbViewModel.touchpadMove` (`:1220-1253`)**:
   * удалить `POINTER_DEAD_ZONE`-return (`:1222`) и `boost` (`:1235-1241`);
   * `targetX += dxFrac * injector.screenWidth * sensitivity`, аналогично Y;
   * хранить `targetX/Y` во float, отправлять `injector.move(targetX, targetY)` без
     `toInt()`; обнулять после отправки;
   * `touchpadSettle` (`:1256-1262`) — дослать остаток, без boost.
3. **`MouseServer`**:
   * в `move(String)` (`:257-278`) убрать `pointer.move` — только `pendingX/Y +=`;
   * добавить поток 8 мс, который вызывает `tick()` §6.2 и `pointer.move(ix,iy)`;
   * при старте (`main`, `:152-198`) выполнить `settings get system pointer_speed` и
     `dumpsys input`, распарсить `PointerVelocityControlParameters`, напечатать `INFO`;
   * `CAP=120`, один отчёт на тик; `residualX/Y` — float;
   * `UhidPointer.move` (`:470-485`) оставить, но не рассчитывать на него.
4. **Handshake/диагностика**: добавить `INFO pointer_speed/scale/low/high/accel/source`
   и `INFO physics=linear-v1`; `MouseInjector` уже показывает `INFO` в диагностике.
5. **Не менять** публичный API ViewModel и диапазон `sensitivity` 0.5..3.5. Семантика:
   1.0 = полный проход площадки = ширина/высота экрана; 0.5 = половина, 3.5 = 3.5 экрана.
   Дефолт `1.6` можно оставить, но в UI подписать; старые сохранённые значения продолжат
   работать (они станут чуть медленнее/предсказуемее).
6. **Не делать** вариант B (ABS) и не пытаться «просто убрать boost» — без компенсации
   система всё равно даст 3× на быстром и `pointer_speed` ТВ.
7. **Проверить на ТВ** (§10): если `dumpsys` недоступен или `scale` не совпадает с
   `2^(N/4)`, зафиксировать это в `INFO` и использовать fallback; если `acceleration != 3`,
   компенсация всё равно работает (формула с `G`).
8. **Сборка**: это правки `TvAdbViewModel.kt`, `MouseServer.java`, возможно `MouseInjector.kt`;
   `docs/pointer-physics.md` — спецификация, не код.

---

---

## 10. Что проверить на ТВ

> Ниже — обязательные проверки на железе; в этой среде ТВ нет, все числа выше — модель.

**Параметры системы (до и после запуска):**

```bash
adb shell settings get system pointer_speed
adb shell dumpsys input | grep -E "Pointer Speed|Pointer Acceleration|PointerVelocityControlParameters"
```

Ожидание: `scale` совпадает с `2^(pointer_speed/4)`; `low=500`, `high=3000`, `accel=3.000`
(или другие — тогда `INFO` должен показать фактические). Если `pointer_speed` не 0 —
проверить, что новая физика не зависит от него (одинаковый проход при −7/0/+7).

**Устройство:**

```bash
adb shell getevent -pl | grep -A20 -i "TvAdbManager"
adb shell dumpsys input | grep -A30 -i "TvAdbManager"
```

Ожидание: `EV_REL REL_X/REL_Y/WHEEL`, `EV_KEY BTN_LEFT/RIGHT/MIDDLE`, `Sources: 0x00002002`
(мышь), устройство в списке `InputReader`.

**Ощущения (сравнить с настоящей USB-мышью на том же ТВ):**

1. Медленный дрейф пальцем: курсор начинает движение сразу, без «залипания» и без рывков
   через 1–2 px; на sens 0.5 полный проход = половина экрана.
2. Средний темп: курсор идёт пропорционально пальцу, без неожиданных ускорений.
3. Резкий flick: курсор проходит примерно столько же, сколько палец (с учётом sens),
   а не через весь экран; после остановки пальца не «доезжает».
4. Sens 0.5 / 1.0 / 3.5: 1.0 — ровно один экран по ширине/высоте; 0.5 — половина;
   3.5 — 3.5 экрана (на очень резком — saturation, это ожидаемо).
5. 1080p и 4K (если есть): на 4K проверить, что `screenWidth` из `READY` совпадает с
   логическим размером курсора (`dumpsys display`/`wm size`); если нет — использовать
   logical size, иначе 1.0 будет проходить 2 экрана.
6. Смена `pointer_speed` на ТВ во время работы: физика не должна «прыгать» (перечитывание
   раз в 2 с); если прыгает — зафиксировать в отчёте.
7. Wi-Fi с плохим сигналом: не должно быть пачек/рывков; если есть — проверить, что
   пейсер на ТВ, а не в телефоне.
8. Кнопки/колесо/drag не сломались: `D/U/C/R/S` идут вне тиков, HID-отчёт всегда содержит
   текущее состояние кнопок.

---
