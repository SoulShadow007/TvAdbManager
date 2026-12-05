# TV ADB Manager — контракт проекта (источник истины)

Этот файл — единственный источник истины для всех, кто пишет код в этом проекте.
Не меняй публичный API `AdbManager` без правки этого файла.

## Цель

Перевести репозиторий `SoulShadow007/TvAdbManager` из состояния «файлы в корне,
проект генерируется CI-скриптом» в нормальный Android-проект (Gradle + `app/`),
и исправить найденные баги:

1. сломанная зависимость `lifecycle-runtime-ktx:1.13.1` (не существует);
2. ложный «успех» установки/отправки файла (игнорируются `InstallResult`/`SyncResult`);
3. бесконечный таймаут подключения (`connectTimeout = 0`);
4. потеря соединения при повороте экрана (AdbManager создаётся в Activity);
5. нет разморозки приложений (`pm enable`) — деблоатер односторонний;
6. удаление приложения без подтверждения;
7. `sendText` ломается на кириллице и на `$`, `` ` ``, `'`, `(`, `)`;
8. конфликт `detectTapGestures` + `detectDragGestures` на тачпаде;
9. `allowBackup="true"` при adb-ключе в `filesDir`;
10. `minSdk 24` при использовании `java.nio.file` (API 26+) внутри DADB.

## База (что переписываем)

Исходники-доноры (читать через web_fetch, локальной копии нет):

- https://raw.githubusercontent.com/SoulShadow007/TvAdbManager/main/MainActivity.kt
- https://raw.githubusercontent.com/SoulShadow007/TvAdbManager/main/AdbManager.kt
- https://raw.githubusercontent.com/SoulShadow007/TvAdbManager/main/AndroidManifest.xml
- https://raw.githubusercontent.com/SoulShadow007/TvAdbManager/main/themes.xml
- https://raw.githubusercontent.com/SoulShadow007/TvAdbManager/main/ic_launcher_app.xml
- https://raw.githubusercontent.com/SoulShadow007/TvAdbManager/main/strings.xml

Сохраняем UX и идеи из базы (пульт, тачпад, интерактивный скриншот, деблоатер,
терминал с пресетами, автосканер, мониторинг, отправка файлов), но чиним баги.

## Версии (менять нельзя)

| Что | Значение |
|---|---|
| Версия приложения | **1.5.5** / versionCode `10505` (дефолт локальной сборки; CI берёт из тега `vX.Y.Z`) |
| package / namespace / applicationId | `com.example.tvadbmanager` |
| Gradle | 8.7 |
| AGP | 8.5.2 |
| Kotlin | 2.0.20 (+ `org.jetbrains.kotlin.plugin.compose` 2.0.20) |
| compileSdk / targetSdk | 34 / 34 |
| minSdk | **26** (было 24 — из-за `java.nio.file` в DADB) |
| Java/JVM target | 17 |
| Compose BOM | 2024.09.03 |
| lifecycle | **2.8.4** (`lifecycle-runtime-ktx`, `lifecycle-viewmodel-compose`) |
| core-ktx | 1.13.1 |
| activity-compose | 1.9.2 |
| coroutines | 1.8.1 |
| DADB | `dev.mobile:dadb:2.0.0` |

Новые зависимости добавлять нельзя. Никаких Hilt/Koin/Room/Retrofit.

## Проверенный API DADB 2.0.0 (важно)

Версия **2.0.0**, а не 1.2.x, выбрана сознательно: только начиная с 2.0.0 существуют
`InstallResult` / `SyncResult` / `UninstallResult` и параметр `connectTimeout`.
В 1.2.7–1.2.10 `install`/`push`/`pull`/`uninstall` возвращают `Unit` и бросают `IOException`,
а `create()` не принимает таймаут — код под 1.2.x с этим контрактом НЕ скомпилируется.
`dev.mobile:dadb:2.0.0` собран Kotlin 1.9.20, поэтому совместим с нашим Kotlin 2.0.20.

```kotlin
interface Dadb : AutoCloseable {
    fun close()
    fun shell(command: String): AdbShellResponse   // .output, .errorOutput, .exitCode, .allOutput
    fun install(file: File, vararg options: String): InstallResult
    fun push(src: File, remotePath: String, mode: Int = readMode(src), lastModifiedMs: Long = src.lastModified()): SyncResult
    fun pull(dst: File, remotePath: String): SyncResult
    fun uninstall(packageName: String): UninstallResult
    companion object {
        fun create(
            host: String,
            port: Int,
            keyPair: AdbKeyPair?,
            connectTimeout: Int = 0,   // 0 = бесконечно! всегда передавай значение
            socketTimeout: Int = 0,
            keepAlive: Boolean = false
        ): Dadb
    }
}

// sealed interface -> в when нужны обе ветки
InstallResult  : object Success | data class Failure(val reason: String)
SyncResult     : object Success | data class Failure(val reason: String)
UninstallResult: object Success | data class Failure(val reason: String, val exitCode: Int)

AdbKeyPair.generate(privateKeyFile: File, publicKeyFile: File)
AdbKeyPair.read(privateKeyFile: File, publicKeyFile: File? = null)
```

Методы помечены `@Throws(AdbException::class)`: при обрыве связи исключение всё равно
вылетает даже из `install`/`push`, поэтому публичные методы `AdbManager` обязаны его
ловить и возвращать `Result`.

## Структура файлов и владельцы

```
TvAdbManager/
├─ CONTRACT.md                     (этот файл, lead)
├─ .gitignore                      (infra)
├─ README.md                       (infra)
├─ build.gradle.kts                (infra)
├─ settings.gradle.kts             (infra)
├─ gradle.properties               (infra)
├─ gradle/wrapper/gradle-wrapper.properties (infra)
├─ .github/workflows/build.yml     (infra)
├─ docs/                           (разборы: mouse-rca.md, pointer-physics.md)
├─ tvmouse/                        (инжектор мыши для ТВ, не приложение)
│  ├─ build.gradle.kts             (infra: компиляция в tvmouse.dex через d8)
│  ├─ src/main/java/com/example/tvmouse/MouseServer.java
│  ├─ src/main/java/com/example/tvmouse/PointerPhysics.java  (физика указателя, без android.*)
│  └─ tools/PointerPhysicsCheck.java                        (синтетические трассы на JVM)
└─ app/
   ├─ build.gradle.kts             (infra)
   ├─ proguard-rules.pro           (infra)
   └─ src/main/
      ├─ AndroidManifest.xml       (infra)
      ├─ assets/shadowdeck.apk     (бинарник вшитого лаунчера; в git не хранится)
      ├─ res/values/strings.xml    (infra)
      ├─ res/values/themes.xml     (infra)
      ├─ res/drawable/ic_launcher_app.xml (infra)
      └─ java/com/example/tvadbmanager/
         ├─ AdbManager.kt          (core)
         ├─ MouseInjector.kt       (core: канал команд к инжектору на ТВ)
         ├─ UpdateManager.kt       (core: проверка обновлений)
         ├─ MainActivity.kt        (ui)
         ├─ MousePadScreen.kt      (ui: вкладка «Мышь» — тачпад, кнопки, диагностика)
         ├─ UiKit.kt               (ui: карточки, блоки, анимации — дизайн-система)
         ├─ AppThemes.kt            (ui: пять тем, переключатель, хранение выбора)
         └─ TvAdbViewModel.kt      (ui)
```

Все файлы — UTF-8 без BOM, LF. Комментарии в коде — по-русски, коротко.

## Контракт `AdbManager` (обязателен для core и ui)

```kotlin
package com.example.tvadbmanager

import android.content.Context
import android.graphics.Bitmap
import android.net.Uri

data class DeviceInfo(
    val host: String,
    val port: Int,
    val model: String,
    val manufacturer: String,
    val androidVersion: String
)

data class DeviceStats(
    val model: String,
    val manufacturer: String,
    val androidVersion: String,
    val resolution: String,
    val tempCelsius: String,
    val ramInfo: String,
    val storageInfo: String
)

data class ShellResult(
    val exitCode: Int,
    val stdout: String,
    val stderr: String
) {
    val ok: Boolean get() = exitCode == 0
    val output: String get() = if (stderr.isBlank()) stdout.trim() else (stdout + stderr).trim()
}

data class AppEntry(
    val packageName: String,
    val system: Boolean,
    val disabled: Boolean
)

// Версия APK — одна структура и для вшитого ShadowDeck, и для установленного на ТВ.
data class LauncherApkInfo(
    val packageName: String,
    val versionCode: Long,
    val versionName: String
) {
    val title: String   // "3.0.0 (сборка 1569)"
}

class AdbManager(private val context: Context) {

    val isConnected: Boolean
    val screenWidth: Int
    val screenHeight: Int

    // Соединение. connect временит TCP не дольше timeoutMs (Socket.connect).
    // Успех = dadb создан + прочитана модель; screenWidth/Height заполнены.
    suspend fun connect(host: String, port: Int = 5555, timeoutMs: Int = 5000): Result<DeviceInfo>

    fun disconnect()

    fun close()   // = disconnect() + освобождение ресурсов, вызывается из onCleared

    // Живой ли сокет. Мёртвый сокет закрывает сам и пробует поднять заново.
    suspend fun heartbeat(): Boolean

    // Поднять связь заново по последнему адресу. true — можно работать дальше.
    suspend fun reconnect(): Boolean

    // Связь умерла / восстановилась: экран показывает статус, мышь перезапускается.
    var onLinkLost: ((String) -> Unit)?
    var onLinkRestored: (() -> Unit)?

    // Любая shell-команда. Никогда не бросает: при отсутствии связи вернёт
    // ShellResult(exitCode = -1, stdout = "", stderr = "Нет подключения к ТВ"),
    // а если сокет умер уже по ходу работы — сам переподключится и повторит.
    suspend fun shell(command: String): ShellResult

    // Remote
    suspend fun sendKeyEvent(keyCode: Int): Result<Unit>
    suspend fun sendText(text: String): Result<Unit>      // ASCII/цифры/базовая пунктуация
    suspend fun sendTextViaIme(text: String): Result<Unit> // ADBKeyboard, unicode-safe, может вернуть failure
    fun hasAdbKeyboardIme(): Boolean                       // по последнему pm list packages
    suspend fun sendTap(normalizedX: Float, normalizedY: Float): Result<Unit>
    suspend fun sendSwipe(
        fromX: Float, fromY: Float, toX: Float, toY: Float, durationMs: Int = 120
    ): Result<Unit>
    suspend fun sendLongPress(
        normalizedX: Float, normalizedY: Float, durationMs: Int = 800
    ): Result<Unit>

    // Приложения
    suspend fun listPackages(includeSystem: Boolean): Result<List<AppEntry>>
    suspend fun launchApp(packageName: String): Result<Unit>
    suspend fun setEnabled(packageName: String, enabled: Boolean): Result<Unit> // pm enable / disable-user
    suspend fun uninstall(packageName: String): Result<Unit>                    // client.uninstall()

    // APK и файлы
    suspend fun installApk(uri: Uri): Result<String>            // проверять InstallResult
    suspend fun installAndSetLauncher(
        uri: Uri,
        manualPackageName: String = "",
        freezeStockLauncher: Boolean = false
    ): Result<String>
    suspend fun pushFile(uri: Uri, remoteDir: String = "/sdcard/Download"): Result<String> // проверять SyncResult

    // Вшитый ShadowDeck (assets/shadowdeck.apk, пакет com.slimbox.pulselauncher)
    suspend fun bundledLauncherInfo(): LauncherApkInfo?   // null — в сборке нет APK
    suspend fun installedLauncherInfo(
        packageName: String = "com.slimbox.pulselauncher"
    ): LauncherApkInfo?                                   // null — пакета на ТВ нет
    suspend fun installBundledLauncher(
        makeHome: Boolean,
        freezeStock: Boolean
    ): Result<String>                                     // pm install -r + (HOME) + (заморозка)
    suspend fun makeShadowDeckHome(): Result<String>      // только set-home-activity
    suspend fun restoreStockLauncher(): Result<String>    // pm enable стоковых + HOME + am start
    suspend fun checkShadowDeckUpdate(): Result<String>   // человеческий текст сравнения версий

    // Инструменты
    suspend fun getDeviceStats(): DeviceStats
    fun localSubnetPrefix(): String
    suspend fun scanNetwork(
        onProgress: (done: Int, total: Int) -> Unit = { _, _ -> }
    ): List<String>
}
```

### Семантика, которую core обязан соблюсти

- **Ни один публичный метод не бросает исключений** — только `Result`/значения.
- **Обрыв связи не оставляет приложение мёртвым.** dadb сообщает о смерти сокета одной
  ошибкой (`AdbConnectionClosedException` → «Connection lost while writing to device»,
  `AdbTimeoutException`, `AdbConnectException`) и после неё не работает уже ничего: ни
  пульт, ни мышь. Поэтому любая такая ошибка = `invalidate()` (закрыть сокет, позвать
  `onLinkLost`) + **одно** `reconnect()` + повтор операции. `onLinkRestored` поднимает
  инжектор мыши заново: он жил на старом сокете.
- `disconnect()` обнуляет `lastHost`: пользователь отключился сам, и автопереподключение
  не должно поднимать сокет за его спиной.
- `shell()` отличает «команда вернула ошибку» от «сокет мёртв» (`shellOnce`):
  только вторая ошибка запускает переподключение.
- `connect`: `Dadb.create(host, port, keyPair, connectTimeout = timeoutMs)`.
  Ключ — `filesDir/adbkey` + `adbkey.pub`, генерируется один раз
  (`AdbKeyPair.generate` / `AdbKeyPair.read`). `disconnect()` — сначала `close()` старого.
  Первое подключение и `reconnect()` идут одним путём (`openConnection`), иначе после
  переподключения мышь работала бы в разрешении предыдущего экрана.
- `installApk` / `installAndSetLauncher`: смотреть `InstallResult.Success` / `Failure(reason)`
  и возвращать текст ошибки наружу. Временный файл удалять в `finally`.
- `pushFile`: проверять `SyncResult`; `push(file, remotePath, mode = 0644)`
  (явный mode — не полагаться на `readMode`, он использует `unix:mode`).

### Вшитый ShadowDeck: откуда APK и как ставится

- Источник один: релиз `SoulShadow007/ShadowLauncher`
  (`releases/latest/download/app-release.apk`). CI скачивает его в
  `app/src/main/assets/shadowdeck.apk` **до** Gradle-шага в обоих job и падает, если файла
  нет, он меньше 500 КБ или не zip/APK. В git бинарник не хранится (`.gitignore`).
  Локальная сборка без файла собирается, но `bundledLauncherInfo()` вернёт `null`.
- Версии читаются с двух сторон: вшитая — `PackageManager.getPackageArchiveInfo`
  (через копию asset в `cacheDir`, `assets` — не файл), установленная — `dumpsys package
  com.slimbox.pulselauncher` (`versionCode=` / `versionName=`). Любой сбой парсинга — `null`,
  не исключение.
- `installBundledLauncher`: asset → `cacheDir` → `push` в `/data/local/tmp/shadowdeck.apk`
  (mode 0644) → `pm install -r` → разбор результата → `rm -f` временного файла в `finally`.
  `Success` дополнительно проверяется `pm path <package>`: «Success» без пакета — ошибка.
  Затем `makeHome` → `resolveActivity` + `cmd package set-home-activity` + HOME-интент,
  и только после удачного set-home — `freezeStock` (`pm disable-user`). Обратный порядок
  оставил бы ТВ без домашнего экрана.
- Коды `pm install` переводятся в человеческий текст: `INSTALL_FAILED_VERSION_DOWNGRADE` —
  «новее уже стоит, понижать нельзя, можно назначить главным»;
  `INSTALL_FAILED_UPDATE_INCOMPATIBLE` — «другая подпись: удалите пакет на ТВ и поставьте
  вшитый заново»; `INSTALL_FAILED_ALREADY_EXISTS` / `INSTALL_FAILED_INSUFFICIENT_STORAGE` —
  свои подсказки; иначе показывается код и вывод `pm`. Подпись на телефоне отдельно **не**
  сверяется: пакет ставится на ТВ, вердикт выдаёт Android.
- `makeShadowDeckHome` не переустанавливает пакет: только HOME. Если ShadowDeck на ТВ нет —
  внятная ошибка.
- `restoreStockLauncher`: `pm path` отбирает реально установленные стоковые лаунчеры
  (`com.google.android.tvlauncher`, `com.google.android.apps.tv.launcherx`,
  `com.android.tv.launcher`), `pm enable` размораживает, `set-home-activity` назначает HOME,
  HOME-интент запускает экран. Если ни одного нет — ошибка, а не тихий откат.
- Обрыв связи и отсутствие пакета — не исключения, а `Result.failure` с текстом;
  ViewModel показывает `exceptionOrNull()?.message`.
- `uninstall`: `client.uninstall(pkg)` → `UninstallResult` с причиной.
- `setEnabled(false)` — `pm disable-user --user 0 pkg`; `setEnabled(true)` — `pm enable pkg`.
  Успех определять по exitCode == 0 ИЛИ по тексту (`disabled`/`enabled`/`new state`),
  учитывая, что на части прошивок `pm disable-user` пишет в stderr.
- `listPackages`: `pm list packages -3` / `pm list packages`; `system = !includeSystem || pkg` …
  проще: при `includeSystem = true` дополнительно выполнить `pm list packages -d`
  и пометить `disabled = true` для тех, что попали в вывод.
- `sendText`: экранировать `\ " $ ` ' ( ) ; & | < > * ? [ ] { } #` и пробел → `%s`.
  Если в строке есть не-ASCII (кириллица) — **сразу** возвращать Failure с понятным текстом
  («Кириллица не поддерживается input text — включите ADBKeyboard»), а не отправлять мусор.
- `sendTextViaIme`: `am broadcast -a ADB_INPUT_TEXT --es msg "<base64>"` (ADBKeyboard
  принимает `ADB_INPUT_B64`); если IME нет — Failure с просьбой установить.
- `sendTap`/`sendSwipe`: координаты нормализованы 0..1, умножаются на `screenWidth/Height`.
- `getDeviceStats`: температуру брать не из `thermal_zone0` наугад, а перебрать
  `/sys/class/thermal/thermal_zone*/type` и выбрать зону, чей `type` содержит
  `cpu`/`soc`/`big`/`cluster`; fallback — первая читаемая зона. ОЗУ — `/proc/meminfo`
  (`MemTotal`/`MemAvailable`), диск — `df -h /data`.
- `scanNetwork`: 254 адреса, `Socket` с таймаутом 200–300 мс, ограничить параллелизм
  `Dispatchers.IO` (не больше 64 одновременных), вызывать `onProgress` после каждой пачки,
  поддержать отмену корутины (`ensureActive()` перед отправкой следующей пачки).
  Адрес сканировать как `localSubnetPrefix().<1..254>`.

## Инжектор мыши на ТВ (`:tvmouse` + `MouseInjector`)

`input tap` / `input mouse` на каждое событие — это новый процесс на ТВ (десятки
миллисекунд), поэтому курсор дёргался и отставал. Мышь устроена как у scrcpy:

1. `:tvmouse:dexTvmouse` компилирует `MouseServer.java` через `d8` в `tvmouse.dex`
   (build-tools берутся из SDK, JVM — тот же, что запустил Gradle).
2. APK везёт `tvmouse.dex` в `assets` (`sourceSets.main.assets.srcDir`).
3. При подключении `AdbManager.startMouseInjector()` делает `push` dex и скрипта в
   `/data/local/tmp`, поднимает `exec:sh /data/local/tmp/tvmouse.sh` и ждёт handshake
   (таймаут 10 с: создание HID-устройства и его регистрация в `InputReader` не мгновенны):

   ```
   INFO <строка диагностики по-русски>       0..N строк
   INFO pointer_speed=<N> scale=<S> low=<L> high=<H> accel=<G> source=dumpsys|settings|default
   INFO display=<W>x<H> logical=<W>x<H>
   INFO physics=linear-v1 cap=120 tick=8ms
   READY <w> <h> <uhid|uinput|hover|touch>
   FATAL <код> <текст>                       вместо READY
   ```

   `INFO` собирается в `mouseDiagnostics`; `FATAL` несёт код: `uhid-perm`, `no-uhid`,
   `uhid-create`, `uinput-ioctl`, `inject-denied`, `no-injector`. Старый формат
   `READY <w>x<h>` тоже принимается. `push` проверяется по `SyncResult` — обрезанный
   dex иначе давал бы «непонятный» отказ. `READY` печатает **логический** размер
   дисплея (viewport курсора из `dumpsys input`): при override-разрешении `wm size`
   может дать 3840, а курсор живёт в 1920, и «1.0 = экран» иначе проходил бы два экрана.
4. Root-путь. Приложение **проверяет** `su` (`which su`, затем `su -c id` с таймаутом
   4 с — сама проверка ничего не меняет на ТВ) и повторяет запуск скрипта
   `tvmouse-root.sh` через `su -c <файл>` (файл с шебангом = один токен, кавычки
   в `exec:` не нужны). Root нужен в двух случаях:
   - **явный отказ** `FATAL uhid-perm`/`uinput-perm`/`inject-denied` — приложение
     видит код и сразу идёт в root-перезапуск;
   - **молчаливая деградация**: `READY hover`/`READY touch`, то есть инжектор жив, но
     курсора нет. Так ведёт себя Android 7–9: shell пускает инъекцию, а в `/dev/uhid`
     его не пускают, и `FATAL` не приходит. Живой резервный инжектор закрывается
     (`close()` не зовёт `onDead`, поэтому это не выглядит обрывом связи) и
     запускается заново под `su`.
   Попытка ровно одна за подключение (`rootInjectorTried` сбрасывается в `connect`):
   иначе каждый ретрай ViewModel снова показывал бы root-запрос. Если root не дал
   ни `uhid`, ни `uinput` — возвращается честный резерв `hover`/`touch` без стрелки,
   без бесконечных повторов. Отказы `no-uhid`/`uhid-create`/`uinput-ioctl` root не
   лечит и не повторяется.
5. Слои инжектора — выбор по фактическим правам, а не по версии Android:
   - `uhid` — виртуальное HID-устройство через `/dev/uhid` (`UHID_CREATE2`: 280 байт
     заголовка + дескриптор, затем `UHID_INPUT2` с 5-байтовым репортом: кнопки,
     dx, dy, колесо, pan). Настоящий системный курсор; на Android 10+ работает из
     shell без root.
   - `uinput` — `/dev/uinput`: legacy `uinput_user_dev` (ровно 1116 байт),
     `UI_SET_EVBIT/KEYBIT/RELBIT`, `UI_DEV_CREATE`, события `struct input_event`
     (24 байта на 64-bit, 16 на 32-bit). В чистом Java `UI_SET_*` недостижимы:
     `Os.ioctlInt` передаёт в ядро указатель, а драйвер ждёт значение. Слой написан
     целиком и включается только там, где платформа это позволит; его ресурсы и
     причина отказа попадают в диагностику.
   - `hover` — деградация без курсора: `SOURCE_MOUSE`, `toolType = TOOL_TYPE_MOUSE`
     через `PointerProperties` при `obtain` (сеттера `setToolType` в MotionEvent
     7.1–13 нет), `displayId = 0`, `buttonState`, `HOVER_ENTER` перед первым
     движением. Android рисует курсор только из `InputReader`, поэтому hover его
     не создаёт — это записано в `docs/mouse-rca.md`.
   - `touch` — последний резерв без курсора: абсолютные касания в точку виртуального
     указателя, правый клик — удержание, колесо — короткий свайп.
6. Команды идут построчно в stdin процесса:

   | команда | смысл |
   |---|---|
   | `M dx dy` | заказ: на сколько ПИКСЕЛЕЙ экрана должен пройти курсор (float) |
   | `D` / `U` | нажать / отпустить левую кнопку |
   | `C` | клик левой (D + U) |
   | `R` | правый клик |
   | `S steps` | колесо: положительное значение прокручивает содержимое вниз |
   | `P` | ping: ответ `PONG mode=<режим> sent=<n> failed=<n>` |
   | `Q` | выход |

   При смене слоя на ходу сервер печатает `MODE <режим>`, при отказе — `ERR <текст>`.
7. `MouseInjector`: кнопки/колесо — отдельная очередь (`ArrayDeque`, при переполнении
   выбрасывается только `S`), движение — с накоплением и склейкой по 8 мс; писатель
   просыпается по сигналу, поэтому остаток уходит через ≤8 мс после остановки пальца,
   не дожидаясь отрыва. `flush()` (его зовут `click`/`rightClick`/`press` и
   `touchpadSettle`) отправляет накопленное движение **раньше** кнопки: иначе `C`/`R`
   обгоняли последний `M`, и клик приходился на прежнюю позицию курсора. Канал хранит
   `mode`, `startupLines`, счётчики из `PONG` (`eventsConfirmed`, `eventsText()`,
   `diagnosticsLines()`) и сообщает наружу `onDead`/`onNotice`/`onModeChange`.
8. Сторож (`startWatchdog`, раз в 4 с) пингует канал, обновляет диагностику и
   перезапускает инжектор, если тот умер. `MouseState.LIVE` — только для `uhid`/`uinput`:
   «процесс жив» ещё не значит «курсор на экране».

Трансляции экрана в приложении нет, снимков экрана ТВ приложение тоже не делает:
указатель живёт на телевизоре, а не на телефоне.
Если инжектор не поднялся, `MouseState.ERROR` и причина в строке состояния вкладки —
тапать вслепую приложение не станет. Причина обрыва связи — `MouseState.LOST` плюс
кнопка «Переподключить».

### Контракт ViewModel для вкладки «Мышь»

```kotlin
var mouseState: MouseState        // LIVE только для uhid/uinput
var mouseStatus: String?          // человеческая причина/подсказка
var mouseMode: String             // "uhid" | "uinput" | "hover" | "touch" | "blocked"
var mouseDiagnostics: String      // многострочный русский отчёт
var sensitivity: Float
fun updateSensitivity(value: Float)
fun touchpadMove(dxFrac: Float, dyFrac: Float)  // пиксели экрана = доля площадки × экран × sens
fun touchpadSettle()
fun touchpadClick()
fun touchpadRightClick()
fun touchpadPress()
fun touchpadRelease()
fun touchpadScroll(dyFrac: Float)               // два пальца → настоящее колесо
fun scrollContent(down: Boolean)
fun reconnectNow()
```

Физика (не менять без причины). Публичный API остался прежним, изменилась только
математика внутри:

- `touchpadMove` считает **заказ в пикселях экрана**: `dxPx = dxFrac * screenWidth *
  sensitivity`, `dyPx = dyFrac * screenHeight * sensitivity`, и отдаёт его float-ом.
  Ни мёртвой зоны, ни собственного ускорения во ViewModel нет — ранний `boost` до 1.9×
  складывался с системными 3× и бросал курсор через экран, а мёртвая зона 0.0012
  выбрасывала медленный дрейф целиком.
- `sensitivity`: `1.0` — полный проход площадки ровно по ширине (и отдельно по высоте)
  экрана, `0.5` — половина, `3.5` — три с половиной; диапазон `0.5..3.5` не менялся.
- Обратную задачу к системному `VelocityControl` решает инжектор:
  `u = inverse(A, scale, low, high, accel)` (квадратное уравнение из
  `VelocityControl.cpp`), `counts = u/scale * dt`. Параметры берутся из `dumpsys input`
  (`PointerVelocityControlParameters`), fallback — `settings get system pointer_speed`
  (`scale = 2^(N/4)`) и дефолты AOSP `500/3000/3`. Компенсация включается **только**
  для `uhid`/`uinput`: это REL-устройства, которые ядро отдаёт `CursorInputMapper`.
  `hover`/`touch` инжектят `MotionEvent` прямо в приложение, `VelocityControl` там не
  участвует — для них 1 counts = 1 пиксель, иначе быстрый жест в резервном режиме
  замедлялся бы до 3 раз.
- Равномерность: пейсер на ТВ каждые 8 мс отдаёт **один** отчёт ≤ `CAP = 120` counts;
  дробный остаток counts и накопленные пиксели переносятся между тиками; шумовой гейт
  **1 px на накопленное** (не на событие) ничего не теряет: движение ниже порога остаётся
  в `pending` и выйдет следующим тиком, задержка не больше 1 px. Порог 0.02 px из
  спецификации оказался ниже дрожания тачскрина — без мёртвой зоны во ViewModel лежащий
  палец медленно уводил бы курсор. Хвост после остановки пальца — не больше 1–2 px.
- Колесо — дробные «щелчки» с отправкой целых (без изменений).

### Контракт ViewModel для ShadowDeck

```kotlin
val launcherBusy: Boolean          // уже был: общий флаг установки лаунчера
val shadowDeckInstalled: String?   // "3.0.0 (сборка 1569)" или null
val shadowDeckBundled: String?     // версия из assets/shadowdeck.apk или null
val shadowDeckStatus: String       // человеческий статус: что на ТВ, что в сборке
val makeHomeAfterInstall: Boolean  // prefs, default = true
fun setMakeHomeAfterInstall(value: Boolean)
fun installShadowDeck()
fun makeShadowDeckHome()
fun restoreStockLauncher()
fun checkShadowDeckUpdate()
```

- Существующий API лаунчера сохранён: `installLauncher(uri)`, `launcherPackage`,
  `onLauncherPackageChange`, `freezeStockLauncher`, `onFreezeStockLauncherChange`.
- Нет вшитого APK → `shadowDeckStatus = «В этой сборке нет вшитого лаунчера»`, попытки
  установки не начинаются. Нет связи → «Подключитесь к ТВ».
- Установленная версия новее вшитой → не понижаем, статус объясняет и предлагает
  «Сделать главным». Все ошибки — текстом из `exceptionOrNull()?.message`.
- Состояние (`installed`/`bundled`) перечитывается при старте, после подключения и после
  каждой операции; `shadowDeckBundled` известен и без ТВ.
- `:ui` только рисует по этим полям и зовёт методы; логика версий и `pm` — здесь.

## Требования к UI (`ui`)

- `TvAdbViewModel : AndroidViewModel` — хранит `AdbManager`, переживает поворот,
  в `onCleared()` вызывает `adb.close()`. Вся работа — в `viewModelScope`.
- `MainActivity` только рисует и вызывает методы ViewModel. AdbManager в Activity не создаётся.
- State в ViewModel через `mutableStateOf` / `mutableStateListOf` (без Flow-обвязки, чтобы не усложнять).
- Обязательно:
  1. индикатор загрузки (`LinearProgressIndicator` / `CircularProgressIndicator`) на всех
     долгих операциях: connect, install, scan, список пакетов, reboot;
  2. текст ошибки из `Result.failure(...)` — не «Ошибка», а `exceptionOrNull()?.message`;
  3. кнопка «Отключиться» + авто-заполнение последнего IP;
  4. у пакета — кнопки: запустить, заморозить/разморозить (по флагу `disabled`), удалить;
  5. удаление и заморозка стокового лаунчера — только через `AlertDialog` с подтверждением;
  6. вкладка «Мышь» — **тачпад**, как на ноутбуке: палец двигает указатель относительно
     (чувствительность настраивается), тап — клик, задержка + движение — перетаскивание,
     два пальца — прокрутка, кнопка «ПКМ» — правый клик. Указатель — системный: на ТВ
     поднимается виртуальная USB-мышь (`uhid`). Если прошивка её не пускает, режим
     `hover`/`touch`: тачпад работает, но стрелки нет — интерфейс обязан показать
     `mouseMode` и `mouseDiagnostics` и не утверждать, что курсор есть. Своего экрана
     приложение не показывает и курсор у себя не рисует — ни трансляции, ни снимков
     экрана ТВ из приложения нет;
  7. терминал — история как `SnapshotStateList<LogLine>` + `LazyColumn` (не одна строка
     с конкатенацией), кнопка «Очистить», копирование вывода;
  8. `FlowRow` (`androidx.compose.foundation.layout.FlowRow`, нужен
     `@OptIn(ExperimentalLayoutApi::class)`) для групп кнопок — чтобы не переполнялись;
  9. хаптик на кнопках пульта (`LocalHapticFeedback`), пустое состояние у списка пакетов,
     `LazyColumn` c `key = { it.packageName }`.
- Все строки интерфейса — по-русски, как в базе. Выбранная тема сохраняется между запусками.
- Нельзя добавлять навигацию, библиотеки, разрешения.

### Дизайн-система, темы и обвязка экрана (`ui`, 1.5.5)

Внешний вид собран в двух файлах: `AppThemes.kt` — темы и их хранение, `UiKit.kt` —
типографика, скругления и готовые блоки. Экраны берут стили оттуда, а не задают по месту.

- Темы (`AppThemes.kt`): `graphite` «Графит» (по умолчанию), `midnight` «Полночь»,
  `emerald` «Изумруд», `flame` «Пламя», `light` «Светлая». Каждая — полный
  `ColorScheme` Material 3 (23 роли заданы явно, `surfaceContainer*`/`surfaceDim`/
  `surfaceBright`/`errorContainer`/`inverse*` выводятся смешиванием через `lerp`),
  поэтому базовые фиолетовые цвета M3 не протекают ни в один элемент.
- Никаких «случайных» `Color(0x...)` в экранах: только `MaterialTheme.colorScheme`.
  Хардкод палитры (`TvColors`, `AppDarkColors`, `AppBackgroundTop/Bottom`) удалён;
  фон экрана — градиент из `background` + `primaryContainer`.
- `TvAdbTheme(themeId)` оборачивает весь интерфейс и на каждой смене темы обновляет
  системные панели через `applyWindowChrome` (фон окна, статус-бар, навбар, светлые/
  тёмные иконки по `luminance()`), без новых библиотек.
- Хранение выбора: `AppThemeStore` — `SharedPreferences` `tvmouse_ui`, ключ `theme_id`.
  Читается в `MainActivity.onCreate` до `setContent`, поэтому сохранённая тема
  открывается без вспышки дефолтной.
- Переключатель: карточка «Оформление» (`ThemePickerCard`) первым блоком вкладки
  «Фишки» — `FlowRow` свотчей с четырьмя живыми цветами темы, анимированными рамкой,
  подложкой и масштабом, хаптик на выборе; применяется сразу.
- Блоки: `AppCard`, `SectionCard`, `SectionHeader`, `StatusPill`, `EmptyState`,
  `OfflineNotice`, `ProgressLine`, `KeyValueRow`, `AppDimens`, `pressScale`.
- Анимации: смена вкладок через `AnimatedContent` (fade + короткий сдвиг, 140–260 мс,
  без «прыжков» разметки), появление панели подключения — `AnimatedVisibility`,
  раскрытие карточек — `animateContentSize`, нажатия — `pressScale` и хаптик.
- Верх экрана: пока связи нет — форма подключения видна на **всех** вкладках;
  когда подключено — `ConnectedBar` (устройство, статус, «Отключить») показывается
  на «APK», «Shell» и «Фишках», а на «Пульте» и «Мыши» скрыт: там важна каждая
  строка под пульт и тачпад. «Отключить» не должно исчезать совсем — оно остаётся
  на трёх вкладках.
- Тачпад «Мыши» — крупная площадка (0.5 высоты экрана), карточка состояния в одну
  строку (устройство · режим · состояние), ползунок чувствительности с подписями.
- Вкладка «APK»: плитка «Лаунчер» — ShadowDeck (установленная и вшитая версии,
  основная кнопка «Установить» / «Обновить» / «Сделать главным», галочка
  «Сделать главным после установки», «Вернуть стандартный лаунчер»).


## Definition of done

- Файлы лежат по путям из раздела «Структура файлов», в них нет `TODO`.
- Ни один файл не ссылается на методы, которых нет в контракте.
- Импорты только из: `androidx.compose.*`, `androidx.activity.*`, `androidx.lifecycle.*`,
  `kotlinx.coroutines.*`, `dadb.*`, `android.*`, `java.*`. Никаких `com.google.*`.
- Итоговая проверка делает lead: читает все файлы, правит расхождения, собирает отчёт.
