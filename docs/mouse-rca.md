# Почему на ТВ нет системного курсора и мышь ведёт себя не как физическая

RCA для TvAdbManager 1.5.x. Разбор только по исходникам и AOSP/ядру; на телефоне/ТВ в этой среде не проверялось.
Номера строк даны по HEAD `3274945` (1.5.2); `MainActivity.kt` в этот момент правит ui-агент, поэтому в нём
ориентируйтесь на имена функций (`Touchpad`, `MouseTab`), а не только на строки.

## TL;DR

1. **Системный курсор в Android рисует и двигает `PointerController` из `InputReader`.** Он создаётся
   `NativeInputManager::obtainPointerController` по запросу `InputReader` и двигается только кодом
   `CursorInputMapper`/`TouchInputMapper` при событиях **реального input-устройства**.
2. **`InputManager.injectInputEvent()` входит сразу в `InputDispatcher`, минуя `InputReader`.** В
   `InputDispatcher` `PointerController` нет ни в 7.1, ни в 9, ни в 10, ни в 11, ни в 12, ни в 13, ни в `main`.
   Поэтому `ACTION_HOVER_ENTER/MOVE`, отправленные инжекцией, **не могут** ни создать, ни сдвинуть курсор —
   ни до «переезда» (которого не было), ни после. Тезис «Android TV сам нарисует курсор по hover» в
   коде/README/релиз-нотах 1.5.0 ложный.
3. Курсор появляется только тогда, когда в системе появляется **настоящее input-устройство**: USB-мышь,
   uinput-устройство или **UHID-устройство**. Для чистого Java на `app_process` практический путь —
   **UHID** (`/dev/uhid` + `write`, без ioctl), а не uinput: `Os.ioctlInt()` в Android передаёт аргумент
   **указателем** (`ioctl(fd, cmd, &arg)`), тогда как `UI_SET_EVBIT/KEYBIT/RELBIT` в uinput ждут **значение**;
   поэтому настроить uinput из Java нельзя без нативного хелпера. Подробности — §5 и §6.
4. Дополнительно сломаны: `toolType` (сеттера `MotionEvent.setToolType` вообще нет в 7.1–13), физика тачпада,
   приоритеты очереди (потеря `D/U`), `WAIT_FOR_FINISH` с таймаутом 30 с, dex с `--min-api 26` (не грузится
   на Android 7), ложный статус «Курсор на ТВ».

---

## 1. Что делает текущий код

| Место | Что делает | Проблема |
|---|---|---|
| `tvmouse/.../MouseServer.java:52-78` | `app_process`-сервер, читает stdin, печатает `READY <w>x<h>` | режим/диагностика не передаются |
| `MouseServer.java:122-143` | `M dx dy`: `ACTION_HOVER_ENTER` один раз, затем `ACTION_HOVER_MOVE`; при зажатой кнопке `ACTION_MOVE` | hover не двигает системный курсор (§2) |
| `MouseServer.java:198-209` | `MotionEvent.obtain(downAt, now, action, x, y, 0)`, затем `setSource(SOURCE_MOUSE)`, `setDisplayId(0)`, `setButtonState`, `setToolType(0, MOUSE)` | `setToolType` не существует; toolType остаётся UNKNOWN |
| `MouseServer.java:152-196` | колесо: `ACTION_SCROLL` + `AXIS_VSCROLL`, `obtain(...)` с `PointerProperties.toolType=MOUSE` | у колеса toolType корректен, но это единственное такое событие |
| `MouseServer.java:218-233` | `InputManager.injectInputEvent(event, mode)` рефлексией | ASYNC скрывает отказ; WAIT может висеть до 30 с |
| `AdbManager.kt:444-493` | push dex+скрипт, `exec:sh /data/local/tmp/tvmouse.sh` | нет проверки прав/версии/наличия uhid; root-путь не предусмотрен |
| `AdbManager.kt:516-556` | ждёт `READY` 6 с, парсит только префикс | формат `READY <w>x<h>`; режим/диагностика теряются |
| `MouseInjector.kt:63-72` | склеивает движение по 8 мс | при остановке пальца остаток ждёт `flush()`; при драге может «не доехать» |
| `MouseInjector.kt:126-133` | очередь 128, при переполнении выбрасывает старейшую | может выбросить `D/U/R`, а не только `M` |
| `TvAdbViewModel.kt:1019-1027` | `dxFrac * screenWidth * sensitivity` | гейн зависит от разрешения ТВ; нет ускорения/фильтра; дрожание усиливается |
| `TvAdbViewModel.kt:877-908` | `MouseState.LIVE` = процесс жив | не значит, что курсор есть; UI врёт |
| `MainActivity.kt:500-617` | жесты тачпада | long-press ненадёжен, второй палец даёт скачок, правого клика нет |

Историческая причина регрессии: в 1.4.0 (`7b9584c`) курсор **рисовал телефон** поверх видеопотока;
в 1.5.0 (`4af2050`) поток убрали и решили, что «курсор рисует сам ТВ». С этого момента видимого курсора нет
(в 1.5.1 `77e2c50` удалили последний screencap). То есть регрессия архитектурная, а не мелкий баг инжектора.

---

## 2. Механика Android: кто на самом деле рисует курсор

### 2.1 `PointerController` живёт в `InputReader`, а не в `InputDispatcher`

AOSP 10:

* `frameworks/native/services/inputflinger/InputReader.cpp:2596-2602` — в `CursorInputMapper::configure()` для
  `MODE_POINTER` ставится `mSource = AINPUT_SOURCE_MOUSE` и `mPointerController = getPolicy()->obtainPointerController(...)`.
* `InputReader.cpp:2787-2802` — на реальном событии мыши:
  `setPresentation(PRESENTATION_POINTER)`, `move(deltaX,deltaY)`, `setButtonState()`, `unfade()`, затем
  `getPosition()` для координат события. До этого `InputReader.cpp:2782` применяет
  `mPointerVelocityControl.move(...)` — системное ускорение указателя.
* `frameworks/base/services/core/jni/com_android_server_input_InputManagerService.cpp:561-570` — именно
  `NativeInputManager::obtainPointerController()` создаёт `PointerController` (единственный экземпляр).
* `frameworks/base/libs/input/PointerController.cpp:150-206` — `move/setPosition` двигают спрайт через
  `SpriteController`; `fade/unfade` показывают/скрывают его.

Android 11/13 — то же самое, только код разложен по `reader/mapper/`:

* 11: `services/inputflinger/reader/mapper/CursorInputMapper.cpp:135` (`getPointerController`), `:319-329`
  (`setPresentation/move/setButtonState/unfade`).
* 13: `reader/mapper/CursorInputMapper.cpp:148`, `:352`; `reader/InputReader.cpp:436-441`
  (`getPointerControllerLocked`).
* 7.1.2: `services/inputflinger/InputReader.cpp:2486`, `:2644` — та же схема.

**В `InputDispatcher` `PointerController` нет.** Проверено по исходникам тегов 7.1.2, 9, 10, 11, 12, 13 и
`main`: в `InputDispatcher.cpp`/`.h` нет ни `PointerController`, ни `mPointerController`, ни `obtainPointerController`.
Ответ на гипотезу из задания: **никакого переезда в `InputDispatcher` не было и нет**, в том числе в API 30;
`PointerController` остаётся частью input-reader-стека. Инжектированное событие поэтому курсор не двигает
ни на одной из этих версий.

### 2.2 Инжекция идёт в `InputDispatcher`, минуя `InputReader`

* `InputManagerService.java:614-637` (Android 10): `injectInputEvent()` берёт `Binder.getCallingPid/Uid` и
  вызывает `nativeInjectInputEvent(...)`.
* `com_android_server_input_InputManagerService.cpp:1493-1518`: JNI передаёт событие прямо в
  `InputDispatcher::injectInputEvent(...)`.
* `InputDispatcher.cpp:2842-2967`: событие ставится в inbound-очередь диспетчера с `InjectionState`;
  `InputReader`/`EventHub` в этой цепочке не участвуют.

Следствие: hover-события доходят до окон (если есть окно под координатой), приложение может получить
`onGenericMotionEvent`, но **спрайт курсора не трогается**, потому что его двигает только `InputReader`.
`InputDispatcher` умеет только маршрутизировать hover и синтезировать недостающий `ACTION_HOVER_ENTER`
(`InputDispatcher.cpp:2088-2104`), но не рисовать указатель.

**Проверка «а вдруг прошивка патчила»**: на стоковом AOSP — нет; OEM может патчить. На устройстве это
проверяется визуально + `dumpsys input`/`getevent` (см. §10). Гарантировать нельзя.

### 2.3 Что с правами shell

На стоковом AOSP инжекция из `app_process` (uid 2000) **разрешена**, потому что `com.android.shell` держит
`INJECT_EVENTS`:

* `frameworks/base/packages/Shell/AndroidManifest.xml:77` — `<uses-permission android:name="android.permission.INJECT_EVENTS" />`.
* `InputDispatcher.cpp:3042-3044` — `hasInjectionPermission()`: uid 0 или
  `mPolicy->checkInjectEventsPermissionNonReentrant(pid, uid)`.
* `InputManagerService.java:1848-1850` — проверка `mContext.checkPermission(INJECT_EVENTS, pid, uid)`.
* `InputDispatcher.cpp:1739-1760` — без разрешения инжекция в чужое окно запрещается; с разрешением — проходит.

Значит, на обычной прошивке **права не являются корневой причиной отсутствия курсора**: события, скорее
всего, инжектятся, приложение их получает, а курсора всё равно нет. Если OEM урезал `Shell`/permission,
`WAIT`-инжекция бросит `SecurityException` (видно как один `ERR ...`), а `ASYNC` — промолчит.

---

## 3. Дефекты текущего инжектора (по коду)

### 3.1 `toolType` всегда UNKNOWN: сеттера не существует

`MouseServer.java:245-252` вызывает рефлексией `MotionEvent.setToolType(int,int)`. **Такого метода нет ни в
одной версии `MotionEvent` 7.1.2, 8.1, 9, 10, 11, 13** (есть только `getToolType(int)` и
`MotionEvent.PointerProperties.toolType`). Исключение глушится `catch (Throwable ignored)`, поэтому:

* `toolType` остаётся `TOOL_TYPE_UNKNOWN` (0). Это подтверждается `MotionEvent.java:1869` (`pp[0].clear()`)
  и `:4049-4051` (`PointerProperties.clear()` → `toolType = TOOL_TYPE_UNKNOWN`).
* `InputDispatcher` для диспетчеризации `toolType` не использует (только логирует, 10:999-1005), поэтому
  hover всё равно уйдёт. Но приложения/Compose, которые смотрят `getToolType()==TOOL_TYPE_MOUSE`, видят
  «не мышь»; не выставляется и mouse-иконка. Это дефект поведения, но **не** причина отсутствия курсора.
* Правильный путь для hover (если оставлять его как деградированный режим) — 14-арг
  `MotionEvent.obtain(... PointerProperties[] ...)` с `pp[0].toolType = TOOL_TYPE_MOUSE` (метод `@hide`,
  вызывать рефлексией), либо 5-арг/6-арг + нативный `setToolType`, которого нет. Лучше — UHID (§5).

### 3.2 `obtain(6 args)`, `displayId`, `buttonState`, `metaState`, `downTime`

* `MotionEvent.obtain(downTime, eventTime, action, x, y, metaState)` (6 арг) создаёт одно-pointer событие
  с `deviceId=0`, `edgeFlags=0`, `xPrecision=yPrecision=1`, `buttonState=0`, `source=SOURCE_UNKNOWN`,
  `toolType=UNKNOWN`; затем `setSource(SOURCE_MOUSE)` меняет source.
* `setDisplayId(0)` **есть** (`MotionEvent.java:2047`, `@hide` public) — рефлексия работает, displayId=0.
* `setButtonState(int)` **есть** (`MotionEvent.java:2582`, `@hide` public) — рефлексия работает.
* `metaState=0`, `deviceId=0` — не блокеры; `edgeFlags=0` — норма.
* Для `ACTION_HOVER_ENTER` в `MouseServer.java:138` передаётся `eventDownTime=0L`, но `send()` в
  `MouseServer.java:200` заменяет 0 на `now`, поэтому фактический `downTime=eventTime`, а не 0. Диспетчеру
  для hover это безразлично.
* Начальный `HOVER_ENTER` **есть** (первый `M`, `MouseServer.java:136-139`), и диспетчер всё равно
  синтезирует его при необходимости (`InputDispatcher.cpp:2101-2104`). Гипотеза «нет начального
  HOVER_ENTER» для текущего кода неверна; курсора это не даёт в любом случае.

Итог: displayId/buttonState/metaState/deviceId — **не** корень проблемы; toolType — реальный дефект, но не
причина отсутствия спрайта. Главная причина — §2.

### 3.3 Режимы инжекции: ASYNC скрывает отказ, WAIT блокирует сервер

* `MouseServer.java:283-284`: `INJECT_INPUT_EVENT_MODE_ASYNC=0`, `WAIT_FOR_FINISH=2`; `move()` для
  `HOVER_MOVE` использует ASYNC (`:140`), для `HOVER_ENTER`/кликов/колеса — WAIT (`:138`, `:101`, `:105`,
  `:110`, `:194`).
* `InputDispatcher.cpp:2986-2988`: при `SYNC_NONE` (ASYNC) результат сразу `SUCCEEDED`, поэтому
  `injectInputEvent()` вернёт `true`, даже если событие потом дропнут по политике/правам. `MouseServer`
  об этом не узнает (сообщает только один раз при `false`/исключении, `:218-233`).
* `InputManagerService.java:250`: `INJECTION_TIMEOUT_MILLIS = 30 * 1000` (30 секунд), а не 5.
  `WAIT_FOR_FINISH` на клике/колесе/`HOVER_ENTER` может заблокировать поток чтения stdin на всё это время:
  телефон продолжает писать, очередь `MouseInjector` (128) переполняется и выбрасывает команды, включая
  `D/U` (см. 3.5).
* Для диагностики прав нужен один пробный `WAIT`-инжект, а не ASYNC.

### 3.4 Dex не грузится на Android 7

* `tvmouse/build.gradle.kts:113-118`: d8 с `--min-api 26`; фактический `tvmouse.dex` в сборке имеет
  магию `dex\n038` (проверено: `64 65 78 0a 30 33 38 00`).
* Android 7.1 ART поддерживает **2** версии dex (`platform/art/runtime/dex_file.h:66`, версии 035/037);
  Android 8.0 — уже 3 (`:49`, добавляется 038). Значит, на ТВ с Android 7 dex 038 не загрузится
  (инжектор завершится ошибкой/`ClassNotFound`), и никакой мыши не будет вообще.
* Для ТВ 7.x нужен `--min-api 24` (dex 037) или отдельная сборка dex; `minSdk 26` в `app/build.gradle.kts`
  относится только к телефону и ТВ не спасает.

### 3.5 Очередь и потеря кнопок

`MouseInjector.kt:126-133`: при переполнении `queue.poll()` выбрасывает **самую старую** команду. Если
очередь заполнена `M`, а затем пришли `D` и ещё пачка `M`, `D` со временем может стать старейшей и быть
выброшена; `U`/`C` придут без `D` — клик/драг теряется. Нужна отдельная приоритетная очередь для
кнопок (`D/U/C/R`) или запрет выброса кнопочных команд.

### 3.6 `MouseServer` координаты/колесо/состояние

* `pointerX/pointerY` — собственные абсолютные координаты (`:41-42`, `:127-128`), стартуют в центре.
  При инжекции они не связаны с реальным курсором (если он есть от USB-мыши), поэтому клик уходит не туда,
  где видит пользователь. При UHID/uinput-подходе абсолютные координаты вообще не нужны — только relative.
* `clamp()` (`:336-338`) обрезает по `screenWidth/Height`; для relative-мыши это лишнее.
* Колесо: `AXIS_VSCROLL` документирован как «-1.0 (down) … 1.0 (up)» (`MotionEvent.java:739-755`), а
  комментарии `MouseServer.java:145-151`/`MouseInjector.kt:95` говорят «положительное — вниз». Знак
  перевёрнут относительно документации; дробные значения < 1 многие `View` умножают на scroll factor и
  округляют до 0 — колесо «не работает».
* `hovering` (`:45`, `:136-139`) никогда не сбрасывается; после клика/драга новый `HOVER_ENTER` не шлётся
  (диспетчер синтезирует, но это ещё один признак, что курсор тут ни при чём).
* `READY` (`:64`) не содержит режима/диагностики; `mouseStatus = "ТВ WxH"` (`TvAdbViewModel.kt:893`)
  выдаётся за «курсор есть».

### 3.7 Handshake/диагностика

`AdbManager.kt:516-556` читает строки до `READY`, сохраняя только последнюю не-`READY`; всё, что сервер
сказал бы про права/режим, теряется. `FATAL` ловится, `ERR` — только после запуска через
`MouseInjector.startReader()` (`:156-173`). Режим (`uhid/uinput/hover/blocked`) и причина отказа в
ViewModel не попадают.

---

## 4. Телефонная физика и жесты

### 4.1 `TvAdbViewModel.touchpadMove` (`:1019-1027`)

```kotlin
injector.move(dxFrac * injector.screenWidth * sensitivity,
              dyFrac * injector.screenHeight * sensitivity)
```

* **Гейн привязан к разрешению ТВ.** На 1080p одно и то же движение пальца даёт 1×, на 4K — ~2× больше
  пикселей; при этом «дрожание» пальца тоже умножается на `screenWidth*1.6`. На 4K точное наведение
  практически невозможно, а на 1080p курсор «ватный».
* **Нет ускорения.** Физическая мышь/тачпад имеет кривую «скорость → усиление»; здесь строго линейно,
  поэтому медленные точные движения либо слишком быстрые, либо слишком медленные в зависимости от слайдера.
  Android-овское `PointerVelocityControl` (`InputReader.cpp:2782`) к инжекции не применяется вообще;
  в UHID/uinput-режиме оно применится само.
* **Нет фильтра/мертвой зоны.** Сырые `delta` Compose содержат квантование и шум; после умножения на
  `screenWidth` получается дрожание в несколько ТВ-пикселей на 1 px пальца.
* **Нет остатка.** `MouseInjector` форматирует `%.2f` (`:118`), а `MouseServer` принимает float; для
  HID/uinput нужны целые counts с накоплением остатка, иначе микро-движения теряются/дёргаются.
* **Зависимость от `screenWidth` вообще не нужна** для настоящей относительной мыши: гейн должен быть
  в counts на dp движения пальца, одинаковый на 1080p/4K.

### 4.2 `MouseInjector` (`:39-194`)

* `MOVE_INTERVAL_MS = 8` (`:41`): батчинг движений; но если палец остановился, накопленный остаток уйдёт
  только по `flush()` (отпускание/клик). При драге «доезд» может задержаться. Нужен таймерный flush или
  отправка по каждому событию с коалесингом.
* `QUEUE_CAPACITY = 128` (`:44`), стратегия drop-oldest — см. §3.5.
* `scroll()` (`:96-100`) шлёт каждый микро-жест отдельной командой, `flush()` перед каждым; на ТВ это
  `WAIT_FOR_FINISH` (см. §3.3) — очередь забивается, колесо «залипает».
* `close()` (`:182-194`) закрывает сокет в фоне — ок; `markDead` (`:175-180`) перезапускает инжектор
  через `TvAdbViewModel.onInjectorDead` (`:931-942`) с задержкой 700 мс; в это время все жесты молча
  теряются (нет буфера/индикации).
* `MouseInjector` не знает режим и не хранит диагностику; UI не может показать «курсор недоступен».

### 4.3 `MainActivity.Touchpad` (`:499-617`)

* **Long-press ненадёжен** (`:528-543`): `withTimeoutOrNull(LONG_PRESS_MS)` вызывается заново на каждой
  итерации, поэтому любой событийный «дрожь»/микродвижение сбрасывает 500-мс таймер. Нужен один дедлайн
  от `down.uptimeMillis()` (или `awaitLongPressOrCancellation`).
* **Второй палец даёт скачок** (`:549-566`): `current` — средняя точка; при постановке второго пальца
  средняя точка прыгает, и этот прыжок уходит в `touchpadScroll`. При снятии одного пальца — второй скачок
  и продолжение scroll. Нужно пересчитывать reference без эмиссии при изменении числа пальцев.
* **Тап после микродвижения** (`:567-580`): `touchpadMove` вызывается даже при `movedPx <= slopPx`, поэтому
  тап кликает уже в сдвинутой точке; при дрожании это заметно. Нужна мёртвая зона/фильтр и клик по
  исходной точке (или без сдвига до slop).
* **Нет правого клика** (и среднего): только `D/U/C`; `touchpadRightClick` в контракте UI отсутствует.
* **Потеря клика при мёртвом инжекторе** (`TvAdbViewModel.kt:1010-1038`): `liveInjector()` вернёт `null`,
  `touchpadClick()`/`press()`/`release()` молча ничего не делают; пользователь видит хаптик, но клика нет.
* **`NO_TIMEOUT_MS = 600_000`** (`MainActivity.kt:141`) — теоретическое зависание coroutine на 10 минут;
  не критично, но лучше `Long.MAX_VALUE`/`awaitPointerEvent` без таймаута после long-press.
* **`consume()`** (`:521`, `:554`) съедает все изменения; для тачпада это нормально, но родительские
  жесты/скролл не получат событий — учитывать при редизайне.

---

## 5. Что действительно гарантирует системный курсор: UHID (рекомендуемый путь)

### 5.1 Почему UHID

UHID — это `/dev/uhid`, в который userspace пишет HID-репорты; ядро поднимает **настоящее HID-устройство**,
HID-стек создаёт input-устройство с `BTN_LEFT/RIGHT/MIDDLE` и `REL_X/REL_Y/WHEEL`. Дальше работает обычный
путь Android: `EventHub` классифицирует его как `INPUT_DEVICE_CLASS_CURSOR`
(`EventHub.cpp:1302-1306` — `BTN_MOUSE` + `REL_X` + `REL_Y`), `InputReader` создаёт `CursorInputMapper`
(`InputReader.cpp:498-500`), тот двигает `PointerController` (§2.1). Курсор появляется как от USB-мыши.

Ключевое: **UHID настраивается через `write()`, без ioctl**, поэтому полностью реализуется на Java из
`app_process`. Это проверено на практике в scrcpy: его сервер (`UhidManager.java`) открывает `/dev/uhid`
через `android.system.Os.open`, пишет `UHID_CREATE2`/`UHID_INPUT2` через `Os.write`, и `--mouse=uhid` даёт
курсор на устройстве ([scrcpy mouse.md](https://github.com/Genymobile/scrcpy/blob/master/doc/mouse.md),
[UhidManager.java](https://github.com/Genymobile/scrcpy/blob/master/server/src/main/java/com/genymobile/scrcpy/control/UhidManager.java)).

### 5.2 Права и SELinux по версиям

| Android | `/dev/uhid` | `/dev/uinput` | shell | Вывод |
|---|---|---|---|---|
| 7.0–7.1 | `0660 system net_bt_stack` (`ueventd.rc:43-44`) | `0660 system net_bt_stack` | нет AID_UHID, нет allow в `shell.te` | только root |
| 8.0–8.1 | `0660 uhid uhid` (`ueventd.rc:72`) | `0660 system bluetooth` (`:73`) | AID_UHID есть с 8.1 (`adb/daemon/main.cpp:110-113`), но в AOSP `public/shell.te` нет allow на `uhid_device` | root (или проверять OEM-политику) |
| 9 | `0660 uhid uhid` | `0660 system bluetooth` | AID_UHID есть, allow в `shell.te` нет | root |
| 10–13 | `0660 uhid uhid` (`ueventd.rc:48`) | `0660 uhid uhid` | AID_UHID есть (`adb/daemon/main.cpp:115-125`); `private/shell.te:4`: `allow shell uhid_device:chr_file rw_file_perms;`; `rw_file_perms` включает `ioctl` (`public/global_macros:25,29`) | **без root** (стоковый AOSP) |

Дополнительно: `/dev/uhid` и `/dev/uinput` имеют метку `uhid_device`
(`private/file_contexts:165-166` в 10; `file_contexts:134-135` в 7.1.2). На Android 10+ shell
целенаправленно пускают в `uhid_device` («allow shell input injection»), на 8.1/9 — нет. OEM-прошивки
могут отличаться: обязательна проверка на устройстве (§9).

Root-путь: если `adb root` доступен (userdebug/eng) или есть `su` (Magisk и т.п.), скрипт запускается
через `su`; AOSP `su` permissive на userdebug (`private/su.te`), Magisk-политика обычно разрешает
`uhid_device`. В handshake нужно печатать фактический `uid`.

### 5.3 Протокол UHID (Java)

Константы (`include/uapi/linux/uhid.h`):

* `UHID_CREATE2 = 11`, `UHID_INPUT2 = 12`, `UHID_OUTPUT = 6`, `UHID_START = 2`;
* `BUS_VIRTUAL = 0x06`; `HID_MAX_DESCRIPTOR_SIZE = 4096`; `sizeof(struct uhid_event) = 4380`;
* `struct uhid_create2_req`: `name[128]`, `phys[64]`, `uniq[64]`, `u16 rd_size`, `u16 bus`,
  `u32 vendor`, `u32 product`, `u32 version`, `u32 country`, `u8 rd_data[...]` — заголовок 280 байт;
* `struct uhid_input2_req`: `u16 size`, `u8 data[4096]` — заголовок 6 байт.

Java (проверено по scrcpy `UhidManager.java`):

```java
FileDescriptor fd = Os.open("/dev/uhid", OsConstants.O_RDWR, 0);

byte[] nameBytes = "TvAdbManager Mouse".getBytes(StandardCharsets.UTF_8);
int n = Math.min(nameBytes.length, 127);
ByteBuffer b = ByteBuffer.allocate(280 + desc.length).order(ByteOrder.nativeOrder());
b.putInt(11);                          // UHID_CREATE2
b.position(4); b.put(nameBytes, 0, n); // name, 128 байт, NUL-терминировано
b.position(4 + 128);                   // phys[64] и uniq[64] остаются нулями
b.position(4 + 256);
b.putShort((short) desc.length);
b.putShort((short) 0x0006);            // BUS_VIRTUAL
b.putInt(0); b.putInt(0);              // vendor, product
b.putInt(1); b.putInt(0);              // version, country
b.put(desc);
Os.write(fd, b.array(), 0, 280 + desc.length);

// читать события (в отдельном потоке), ждать type == 2 (UHID_START)
ByteBuffer ev = ByteBuffer.allocate(4380).order(ByteOrder.nativeOrder());
Os.read(fd, ev); // type = ev.getInt(0)

// HID-репорт мыши: buttons, dx, dy, wheel, hpan
byte[] r = new byte[5];
r[0] = buttons;                        // bit0 left, bit1 right, bit2 middle
r[1] = (byte) clamp(dx, -127, 127);
r[2] = (byte) clamp(dy, -127, 127);
r[3] = (byte) wheel;
r[4] = (byte) hpan;
ByteBuffer in = ByteBuffer.allocate(6 + r.length).order(ByteOrder.nativeOrder());
in.putInt(12);                         // UHID_INPUT2
in.putShort((short) r.length);
in.put(r);
Os.write(fd, in.array(), 0, 6 + r.length);
```

* `Os.open/read/write/close` — публичный `android.system.Os`, компилируется в `:tvmouse` против `android.jar`.
* `close(fd)` уничтожает устройство (ядро удаляет его при закрытии); `UI_DEV_DESTROY` не нужен.
* HID-дескриптор и 5-байтовый репорт можно взять из scrcpy `app/src/hid/hid_mouse.c`:
  5 кнопок + 3 бита padding, X/Y/Wheel по 8 бит signed, AC Pan; репорт 5 байт.

HID-дескриптор (из scrcpy `hid_mouse.c`, 5 кнопок + X/Y/Wheel + AC Pan; `rd_size = sizeof(desc)`):

```c
0x05,0x01, 0x09,0x02, 0xA1,0x01, 0x09,0x01, 0xA1,0x00,
0x05,0x09, 0x19,0x01, 0x29,0x05, 0x15,0x00, 0x25,0x01,
0x95,0x05, 0x75,0x01, 0x81,0x02,
0x95,0x01, 0x75,0x03, 0x81,0x01,
0x05,0x01, 0x09,0x30, 0x09,0x31, 0x09,0x38,
0x15,0x81, 0x25,0x7F, 0x75,0x08, 0x95,0x03, 0x81,0x06,
0x05,0x0C, 0x0A,0x38,0x02, 0x15,0x81, 0x25,0x7F, 0x75,0x08, 0x95,0x01, 0x81,0x06,
0xC0,0xC0
```

* `dx/dy` в HID-репорте — **int8**, поэтому большие дельты нужно резать на куски ≤127 и отправлять
  несколько репортов (или ограничивать скорость на телефоне). При 60–120 Гц это до ~7.6k–15k px/s —
  достаточно, но клик/движение на 4K надо резать.
* Кнопки: отдельный репорт с изменённым битом (даже при dx=dy=0) и задержкой 20–40 мс для клика;
  для драга — motion-репорты с удерживаемым битом.
* Колесо: `wheel` ±1 за щелчок; дробные накопления — на телефоне/в сервере, отправлять только целые.
* Имя устройства: `TvAdbManager Mouse`; проверять в `dumpsys input`/`getevent -pl`.

### 5.4 Порядок и проверка

1. Открыть `/dev/uhid` (`O_RDWR`). Ошибки: `ENOENT` → нет модуля/узла; `EACCES/EPERM` → права/SELinux.
2. Записать `UHID_CREATE2`; прочитать `UHID_START`; если ядро старое и `CREATE2` не поддержан — `EINVAL`
   (для Android 10+ ядра 4.9/4.14/4.19/5.x `UHID_CREATE2` есть; для 4.4 — проверить).
3. Дождаться появления input-устройства: poll `/sys/class/input/event*/device/name` или
   `dumpsys input | grep -A... "TvAdbManager Mouse"` (до 2–3 с). Только после этого печатать `READY`.
4. Слать репорты; при смерти процесса fd закрывается — курсор исчезает; приложение перезапускает инжектор.
5. Проверка на ТВ: `getevent -pl` показывает `name: "TvAdbManager Mouse"`, `EV_REL REL_X/REL_Y/WHEEL`,
   `EV_KEY BTN_LEFT/RIGHT/MIDDLE`; `dumpsys input` — устройство с `Sources: 0x00002002` (mouse).

**Старые ТВ (Android 7–9).** На 10+ UHID работает без root; на 8.1/9 AOSP-SELinux shell не пускает в
`uhid_device` (нужен root), а на Android 7 (ядро 3.10/4.4) `UHID_CREATE2`, скорее всего, отсутствует —
остаётся uinput через **нативный helper** под root (или TV-side приложение с overlay-курсором, если root
принципиально нет). Обещать «курсор без root на Android 7» нельзя; в UI это должно быть честно сказано.

---

## 6. uinput: полная спецификация (если нужен именно uinput)

### 6.1 Константы и layout

`include/uapi/linux/uinput.h`:

| Константа | Значение | Комментарий |
|---|---|---|
| `UI_DEV_CREATE` | `0x00005501` | `_IO('U',1)` |
| `UI_DEV_DESTROY` | `0x00005502` | `_IO('U',2)` |
| `UI_SET_EVBIT` | `0x40045564` | `_IOW('U',100,int)` |
| `UI_SET_KEYBIT` | `0x40045565` | `_IOW('U',101,int)` |
| `UI_SET_RELBIT` | `0x40045566` | `_IOW('U',102,int)` |
| `UI_SET_ABSBIT` | `0x40045567` | для мыши не нужен |
| `UI_SET_PHYS` | `0x4008556c` (64-bit) / `0x4004556c` (32-bit) | размер = `sizeof(char*)`, лучше не использовать |
| `UI_DEV_SETUP` | `0x405c5503` | `struct uinput_setup` 92 байта; **только ядро 4.5+** |

`struct input_event` (`include/uapi/linux/input.h`):

* arm64/x86_64: `timeval` 16 (sec 8 + usec 8) + `u16 type` + `u16 code` + `s32 value` = **24 байта**;
* arm/x86 32-bit: `timeval` 8 + 2 + 2 + 4 = **16 байт**;
* `timeval` можно заполнить нулями: `uinput_inject_events()` проверяет timestamp и при невалидном
  (нули) не трогает его (`uinput.c:656-660`).

`struct uinput_user_dev` (`uinput.h:223-232`): `name[80]` + `input_id` (4×u16 = 8) + `u32 ff_effects_max`
+ `absmax[64]`, `absmin[64]`, `absfuzz[64]`, `absflat[64]` по `s32` = 80+8+4+1024 = **1116 байт**.
`uinput.c:553` требует записать **ровно** `sizeof(struct uinput_user_dev)` (1116), иначе `EINVAL`.

Коды: `EV_SYN=0`, `EV_KEY=1`, `EV_REL=2`; `SYN_REPORT=0`; `REL_X=0`, `REL_Y=1`, `REL_WHEEL=8`,
`REL_HWHEEL=6`; `BTN_LEFT=0x110`, `BTN_RIGHT=0x111`, `BTN_MIDDLE=0x112`; `BUS_USB=0x03`,
`BUS_VIRTUAL=0x06`.

### 6.2 Создание (legacy, работает на старых ядрах)

```c
int fd = open("/dev/uinput", O_RDWR | O_NONBLOCK);
ioctl(fd, UI_SET_EVBIT, EV_KEY);  ioctl(fd, UI_SET_EVBIT, EV_REL);
ioctl(fd, UI_SET_KEYBIT, BTN_LEFT);   ioctl(fd, UI_SET_KEYBIT, BTN_RIGHT);
ioctl(fd, UI_SET_KEYBIT, BTN_MIDDLE);
ioctl(fd, UI_SET_RELBIT, REL_X); ioctl(fd, UI_SET_RELBIT, REL_Y);
ioctl(fd, UI_SET_RELBIT, REL_WHEEL);

struct uinput_user_dev uidev = {0};
strncpy(uidev.name, "TvAdbManager Mouse", UINPUT_MAX_NAME_SIZE - 1);
uidev.id.bustype = BUS_USB; uidev.id.vendor = 0x1234;
uidev.id.product = 0x5678;  uidev.id.version = 1;
write(fd, &uidev, sizeof(uidev));      // ровно 1116 байт
ioctl(fd, UI_DEV_CREATE);

struct input_event ev = {0};
ev.type = EV_REL; ev.code = REL_X; ev.value = dx; write(fd, &ev, sizeof(ev));
ev.type = EV_REL; ev.code = REL_Y; ev.value = dy; write(fd, &ev, sizeof(ev));
ev.type = EV_SYN; ev.code = SYN_REPORT; ev.value = 0; write(fd, &ev, sizeof(ev));
// кнопка: EV_KEY / BTN_LEFT / 1 или 0 + SYN_REPORT
ioctl(fd, UI_DEV_DESTROY); close(fd);
```

После `UI_DEV_CREATE` подождать 200–500 мс (или поллить `dumpsys input`/`/sys/class/input`), иначе первые
события потеряются, пока `InputReader` не открыл устройство.

### 6.3 Открытие и ioctl из Java: **здесь принципиальная проблема**

Открыть/писать можно из Java:

```java
FileDescriptor fd = Os.open("/dev/uinput", OsConstants.O_RDWR, 0);
Os.write(fd, uidev1116, 0, 1116);
// либо: new FileOutputStream(fd).write(uidev1116)  (закрывать осторожно: закроет fd)

// UI_DEV_CREATE — без аргумента: Os.ioctlInt(fd, 0x5501) на API 31+ (12+)
// или 3-арг (MutableInt/Int32Ref) на API 24–30; сигнатуры разные:
//   7.1/8.1: ioctlInt(FileDescriptor,int,android.util.MutableInt)
//   9–11:    ioctlInt(FileDescriptor,int,android.system.Int32Ref)
//   12+:     ioctlInt(FileDescriptor,int)
```

Но **настроить биты через `android.system.Os.ioctlInt()` нельзя**:

* `libcore/luni/src/main/native/libcore_io_Linux.cpp:1766-1775`:
  `jint arg = env->GetIntField(javaArg, ...); ... ioctl(fd, cmd, &arg)` — в ядро уходит **указатель** на int,
  а не значение.
* `drivers/input/misc/uinput.c:953-955` (и 3.10/4.4): `uinput_set_bit(arg, evbit, EV_MAX)` использует
  `arg` как **число**; `arg` = адрес стека > `EV_MAX` → `EINVAL`. То же для `UI_SET_KEYBIT/RELBIT/ABSBIT`.
* `UI_DEV_SETUP` ждёт указатель на `struct uinput_setup`, а `Os.ioctlInt` передаёт указатель на 4-байтовый
  int — тоже неверно.

То есть `Os.ioctlInt` годится только для **arg-less** `UI_DEV_CREATE/DESTROY`, но без `UI_SET_*` устройство
не будет иметь возможностей и мыши не получится. Вывод: **чистый Java-uinput невозможен**; нужен один из
вариантов:

1. **Нативный helper** (крошечный C/JNI или статический бинарник, запускаемый через `su`), который делает
   `UI_SET_*`, `write(uinput_user_dev)`, `UI_DEV_CREATE` и пишет `input_event`. Это добавляет NDK/ABI
   (arm64-v8a, armeabi-v7a) и выходит за рамки текущего `:tvmouse` (java-library).
2. **UHID** (§5) — тот же «настоящий» ввод, но без ioctl и без нативного кода; рекомендуется.

Если всё же делать Java-обёртку `Os.ioctlInt`, учитывайте различия API:
`android.system.Os` 7.1/8.1 — `ioctlInt(FileDescriptor,int,MutableInt)`, 9–11 — `ioctlInt(...,Int32Ref)`,
12+ — `ioctlInt(FileDescriptor,int)`; на 9–11 третий аргумент нельзя передавать `null` (JNI делает
`GetIntField` — упадёт), нужно рефлексией создать `Int32Ref(0)`/`MutableInt(0)`. Но это не решает проблему
значения для `UI_SET_*`.

### 6.4 Права uinput

См. таблицу §5.2: на 10+ shell имеет DAC/SELinux-доступ к `/dev/uinput`, но это бесполезно без ioctl;
на 7–9 нужен root. Root-путь: `su -c`/`adb root`, `su` permissive (AOSP userdebug); OEM — проверять.

---

## 7. Слои, режимы и handshake

### 7.1 Приоритет режимов

1. **`uhid`** — основной. Настоящее HID-устройство, системный курсор, кнопки/колесо, без root на 10+.
2. **`uinput`** — только если появится нативный helper (или устройство без UHID, но с root). Тот же
   результат, но сложнее.
3. **`hover`** — деградированный: инжекция `SOURCE_MOUSE` + hover. Курсора **не будет** (AOSP), но
   приложение может получать hover/клики. Показывать это честно; не писать «курсор на ТВ».
4. **`blocked`** — ни UHID, ни инжекция: только пульт/D-pad; тачпад отключить с объяснением.

`touch`/`input tap` как pointer-режим не предлагать: абсолютный тап без курсора — «слепой» клик.

### 7.2 Handshake

Сервер печатает **после** проверки и создания устройства:

```
READY <w> <h> <mode>
INFO api=<sdk> abi=<abi> uid=<uid> gid=<gid> groups=<...> uhid=<ok|no|perm> uinput=<ok|no> selinux=<...> inject=<ok|denied>
```

`mode` ∈ `uhid|uinput|hover|blocked`. `INFO` — диагностика для UI (`mouseDiagnostics`), можно несколько
строк; `awaitInjectorReady` должен вернуть `READY`-строку, а `MouseInjector` — дочитывать `INFO`/`ERR`.

Ошибки:

```
FATAL no-uhid         /dev/uhid отсутствует (CONFIG_UHID выключен или нет узла)
FATAL uhid-perm       EACCES/EPERM (SELinux/права; нужен root)
FATAL uhid-create2    EINVAL: ядро не умеет UHID_CREATE2 (старое 4.4)
FATAL no-root         Android <10 и su недоступен: системный курсор невозможен
FATAL no-inject       INJECT_EVENTS запрещён прошивкой
FATAL dex-version     dex 038 на Android 7 — пересобрать с min-api 24
ERR   uhid-write ...  ошибка записи репорта
```

`AdbManager.awaitInjectorReady` (`:516-556`) должен принимать оба формата (`READY 1920x1080` — старый,
`READY 1920 1080 uhid` — новый) на время миграции; `MOUSE_START_TIMEOUT_MS` (`:78`) увеличить до 10 с:
создание HID-устройства и его регистрация в `InputReader` не мгновенны.

### 7.3 Контракт ViewModel для UI (согласовано с ui-агентом)

`TvAdbViewModel` (engineer):

```kotlin
var mouseState: MouseState          // LIVE только для uhid/uinput; для hover — отдельное предупреждение
var mouseStatus: String?            // человеческая причина/подсказка
var mouseMode: String               // "uhid" | "uinput" | "hover" | "blocked"
var mouseDiagnostics: String        // INFO-строки/причина отказа
fun touchpadRightClick()            // BTN_RIGHT click
```

`MouseState.LIVE` нельзя выставлять по факту «процесс жив» (`TvAdbViewModel.kt:890-894`) — только по
`READY ... uhid`/`uinput` и успешной проверке устройства.

### 7.4 Сообщения пользователю

| Режим/исход | Текст | Действие |
|---|---|---|
| `uhid` | «Курсор: системный (виртуальная USB-мышь)» | тачпад активен |
| `uinput` | «Курсор: системный (uinput)» | тачпад активен |
| `hover` | «Курсор системой не поддерживается: стрелки не будет; клики/наведение — без указателя» | предложить root (Android <10) или другую прошивку; не обещать курсор |
| `no-root` | «Android <10: без root системный курсор недоступен. Включите root на ТВ или используйте ТВ с Android 10+» | кнопка «Повторить» |
| `no-uhid` | «На ТВ нет /dev/uhid — прошивка не поддерживает виртуальную мышь» | обновить прошивку/другой бокс |
| `uhid-perm` | «SELinux/права не пускают /dev/uhid; нужен root» | root |
| `no-inject` | «Прошивка запрещает инъекцию событий (INJECT_EVENTS)» | root/другая прошивка |
| `dex-version` | «Инжектор собран для Android 8+; ТВ на Android 7 — нужна сборка с min-api 24» | сообщить разработчику |

---

## 8. Спецификация физики тачпада (для engineer)

1. **Relative counts, не пиксели ТВ.** Для UHID/uinput телефон шлёт `dx,dy` в counts; гейн не зависит от
   `screenWidth/Height`. База: `counts = dp_движения * gain`, `gain ≈ 1.0–2.0`, слайдер 0.5–3.5×.
2. **Ускорение.** Реализовать на телефоне кривую «скорость → усиление» (например, `gain = base * (1 + k *
   speed)` с насыщением), фильтровать скорость (EMA 30–50 мс), иначе медленное наведение «дрожит», а
   быстрое — не успевает. Для UHID/uinput системное `PointerVelocityControl` тоже применится; проверить
   `dumpsys input | grep PointerVelocityControlParameters` и не удвоить ускорение.
3. **Фильтр/мертвая зона.** Мёртвая зона 0.5–1 dp; EMA/одно-европейский фильтр на дельту; не отправлять
   0-движения.
4. **Накопление остатка.** Внутри сервера/хаба хранить `double residual`; отправлять целые counts; для
   HID резать на ±127; не терять дробную часть.
5. **Батчинг.** 8–12 мс для движения (как сейчас), но с таймерным flush, чтобы остаток при остановке
   пальца уходил без ожидания отпускания; кнопки — вне батча/приоритетно.
6. **Кнопки.** `D/U/C` — левая; добавить `DR/UR/R` — правая, `DM/UM` — средняя; клик = press + 25–40 мс +
   release; в HID-репорте всегда передавать текущее состояние кнопок.
7. **Колесо.** Накапливать дробные «щелчки»; отправлять целые ±1; направление: палец вверх — содержимое
   вниз (проверить на ТВ; HID wheel +1 = вверх по HID, Android `AXIS_VSCROLL` +1 = вверх по документации).
8. **Жесты.** Один дедлайн long-press от `down.uptimeMillis()`; при изменении числа пальцев
   пересчитывать reference без эмиссии; два пальца — scroll; два пальца без движения — правый клик;
   тап без движения > slop — левый клик; при движении > slop клик не слать; drag — удержание + движение;
   при потере инжектора — не хаптить «успех», показать причину.
9. **Очередь.** Отдельная приоритетная очередь для кнопок; drop-oldest только для `M`; ограничить
   количество `S` (колесо) — коалесить, а не слать каждое событие.
10. **Режим hover.** Если UHID/uinput недоступны — не притворяться: тачпад можно оставить только как
    «наведение без курсора» с явным предупреждением; лучше — отключить и предложить root/ТВ 10+.

---

## 9. Что делать инженеру (список)

1. **Заменить hover-инжекцию на UHID** в `:tvmouse` (новый `UhidMouse.java` или режим в `MouseServer`):
   `Os.open("/dev/uhid")`, `UHID_CREATE2` (280 + HID descriptor), чтение `UHID_START`, `UHID_INPUT2`
   (5-байтовый репорт), split ±127, кнопки/колесо, `close(fd)` при выходе. Курсор появится как от USB-мыши.
2. **Оставить hover только как деградированный режим** (или убрать): никогда не писать «курсор на ТВ».
   Если оставлять — исправить `toolType` через 14-арг `obtain` с `PointerProperties.toolType=MOUSE`
   (рефлексия), а не через несуществующий `setToolType`.
3. **Режимы и handshake**: `READY <w> <h> <mode>`; `INFO` с api/abi/uid/groups/uhid/uinput/selinux/inject;
   `FATAL <code> <detail>`; `AdbManager.awaitInjectorReady` — парсить режим, таймаут 10 с; `MouseInjector`
   — хранить mode/diagnostics; ViewModel — `mouseMode`, `mouseDiagnostics`, `touchpadRightClick()`.
4. **Проверка прав/root в AdbManager**: `id`, `/dev/uhid`, `getenforce`, `su -c id`; если shell не может
   открыть `/dev/uhid` — перезапуск скрипта через `su` (root-путь) и честный `FATAL`-код, если root нет.
5. **uinput**: не пытаться настраивать через `Os.ioctlInt` (см. §6.3) — либо нативный helper/NDK, либо
   отказаться в пользу UHID. Если делать helper — константы/layout из §6.1–6.2, ровно 1116 байт,
   `UI_DEV_CREATE`, ждать появления в `dumpsys input`.
6. **Dex**: `--min-api 24` (dex 037) для ТВ Android 7 или две сборки; проверить магию `tvmouse.dex`.
7. **Физика**: убрать `dxFrac * screenWidth * sensitivity`; перейти на counts + ускорение + фильтр +
   мертвую зону + целочисленный остаток (§8).
8. **Жесты**: один дедлайн long-press; фикс скачка второго пальца; правый клик (два пальца — тап);
   не кликать после движения; не терять клик при мёртвом инжекторе; приоритет кнопок.
9. **Очередь/батчинг**: приоритет `D/U/C/R`, drop-oldest только для `M`; таймерный flush остатка;
   для колеса — коалесинг и целые щелчки.
10. **`WAIT_FOR_FINISH`**: не использовать на каждое колесо/движение; один `WAIT` для проверки прав,
    дальше — ASYNC/`WAIT_FOR_RESULT` с контролем; учитывать `INJECTION_TIMEOUT_MILLIS=30s`.
11. **Статус**: `MouseState.LIVE` — только если `mode=uhid/uinput` и устройство видно; `hover` — отдельное
    предупреждение; убрать «ТВ WxH» как доказательство курсора.
12. **Документация**: README/`CONTRACT.md`/release notes 1.5.0 — убрать ложный тезис «курсор рисует сам ТВ
    по hover»; описать UHID/режимы и ограничения Android 7–9.

## 10. Что проверить на устройстве (чек-лист)

> В этой среде ТВ/телефона нет; пункты ниже — обязательная проверка на железе, выводы выше статические.

**База/версия/права**

```bash
adb shell getprop ro.build.version.sdk
adb shell getprop ro.build.version.release
adb shell getprop ro.product.cpu.abi
adb shell id
adb shell ls -lZ /dev/uhid /dev/uinput
adb shell getenforce
adb shell 'zcat /proc/config.gz 2>/dev/null | grep -E "CONFIG_UHID|CONFIG_INPUT_UINPUT"'
adb shell 'ls -l /sys/module/uhid /sys/module/uinput 2>/dev/null'
adb shell 'su -c id'        # только если root разрешён и это безопасно
```

Ожидания: Android 10+ AOSP — `/dev/uhid` `0660 uhid uhid`, `u:object_r:uhid_device:s0`, `id` содержит
`uhid`; Android 8.1/9 — `uid=2000` с `uhid`, но SELinux может не пускать; Android 7 — root.

**Курсор**

1. Подключить реальную USB-мышь к ТВ: курсор есть? Это baseline (если нет — ТВ/лончер не показывает
   курсор даже для настоящей мыши, проблема не в приложении).
2. Запустить инжектор в режиме `uhid`; после `READY` — двинуть палец: курсор должен появиться/поехать.
3. `adb shell getevent -pl` — видно `name: "TvAdbManager Mouse"`, `EV_REL REL_X/REL_Y/WHEEL`,
   `EV_KEY BTN_LEFT/RIGHT/MIDDLE`.
4. `adb shell dumpsys input | grep -A30 -i "TvAdbManager"` — устройство в списке, `Sources: 0x00002002`.
5. Проверить hover-режим отдельно: события доходят (лог/приложение), но курсора нет — подтверждение §2.
6. Проверить, что после смерти инжектора устройство исчезает (`dumpsys input`), а после рестарта —
   появляется снова.
7. Проверить засыпание/пробуждение ТВ: после `fade` курсор появляется на первом движении.

**Клики/жесты/физика**

- левый клик, правый клик (новый), drag (long-press + движение), колесо в обе стороны, скролл в
  YouTube/Chrome/Kodi/настройках.
- тап без движения vs тап с дрожанием; клик после drag; потеря клика при рестарте инжектора.
- 1080p и 4K (если есть): точность/дрожание/скорость; слайдер 0.5/1.6/3.5.
- два пальца: нет скачка при постановке/снятии; направление; коалесинг.
- Android 7 (если есть): dex 037/038, загрузка, root; Android 8.1/9: нужен ли root; Android 10+:
  работает ли без root.

**Диагностика**

- `dumpsys input | grep PointerVelocityControlParameters` — какое ускорение применяет система (для
  калибровки телефонного гейна).
- `logcat -b all -s InputReader InputDispatcher hid-generic` — ошибки HID/регистрации.
- `screencap`/визуально — есть ли курсор (спрайт может не попадать в скриншот на некоторых прошивках;
  тогда только глазами).

## 11. Ограничения анализа

* Нет доступа к телефону/ТВ: ни один сценарий не проверен на железе; все выводы — из AOSP 7.1.2/9/10/11/12/13,
  ядра Linux/Android и кода репозитория.
* OEM-прошивки могут менять `ueventd.rc`, `file_contexts`, `shell.te`, набор модулей ядра (`UHID/UINPUT`),
  права `su`; поэтому в handshake и в §10 — обязательные пробы.
* Номера строк — HEAD `3274945`; `MainActivity.kt` уже правится ui-агентом, `AdbManager.kt`/`TvAdbViewModel.kt`
  будет править engineer — сверяйтесь по именам функций/контракту.
* UHID_CREATE2 отсутствовал в старых ядрах (4.4 и ранее); на Android 7/8.1 это отдельная проверка.

## Источники (AOSP/ядро/док)

- InputReader/PointerController (Android 10):
  https://android.googlesource.com/platform/frameworks/native/+/refs/tags/android-10.0.0_r47/services/inputflinger/InputReader.cpp#2602
  (и `:2787-2802`), `.../libs/input/PointerController.cpp` (frameworks/base),
  https://android.googlesource.com/platform/frameworks/base/+/refs/tags/android-10.0.0_r47/libs/input/PointerController.cpp
- JNI `obtainPointerController`:
  https://android.googlesource.com/platform/frameworks/base/+/refs/tags/android-10.0.0_r47/services/core/jni/com_android_server_input_InputManagerService.cpp#561
- InputDispatcher 10 (в нём нет PointerController; hover-маршрутизация):
  https://android.googlesource.com/platform/frameworks/native/+/refs/tags/android-10.0.0_r47/services/inputflinger/InputDispatcher.cpp#2088
- InputManagerService 10 (инжекция/права):
  https://android.googlesource.com/platform/frameworks/base/+/refs/tags/android-10.0.0_r47/services/core/java/com/android/server/input/InputManagerService.java#614
- MotionEvent 10 (`obtain`, `PointerProperties.clear`, `setButtonState`, `setDisplayId`, AXIS_VSCROLL):
  https://android.googlesource.com/platform/frameworks/base/+/refs/tags/android-10.0.0_r47/core/java/android/view/MotionEvent.java#1861
- Shell `INJECT_EVENTS`:
  https://android.googlesource.com/platform/frameworks/base/+/refs/tags/android-10.0.0_r47/packages/Shell/AndroidManifest.xml#77
- ueventd.rc / shell.te / adb groups (Android 10):
  https://android.googlesource.com/platform/system/core/+/refs/tags/android-10.0.0_r47/rootdir/ueventd.rc#48
  https://android.googlesource.com/platform/system/sepolicy/+/refs/tags/android-10.0.0_r47/private/shell.te#4
  https://android.googlesource.com/platform/system/core/+/refs/tags/android-10.0.0_r47/adb/daemon/main.cpp#115
- Android 7.1.2: `InputReader.cpp:2486/2644`, `ueventd.rc:44`, `file_contexts:135`, ART `dex_file.h:66`.
- libcore `ioctlInt` (указатель, а не значение):
  https://android.googlesource.com/platform/libcore/+/refs/tags/android-10.0.0_r47/luni/src/main/native/libcore_io_Linux.cpp#1766
- uinput uapi/драйвер:
  https://android.googlesource.com/kernel/common/+/refs/heads/android13-5.10/include/uapi/linux/uinput.h
  https://android.googlesource.com/kernel/common/+/refs/heads/android13-5.10/drivers/input/misc/uinput.c
- UHID uapi/драйвер:
  https://android.googlesource.com/kernel/common/+/refs/heads/android13-5.10/include/uapi/linux/uhid.h
- kernel docs: https://docs.kernel.org/input/uinput.html , https://docs.kernel.org/hid/uhid.html
- scrcpy UHID (Java, app_process): https://github.com/Genymobile/scrcpy/blob/master/server/src/main/java/com/genymobile/scrcpy/control/UhidManager.java
  и HID descriptor: https://github.com/Genymobile/scrcpy/blob/master/app/src/hid/hid_mouse.c
- scrcpy mouse modes: https://github.com/Genymobile/scrcpy/blob/master/doc/mouse.md
