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
├─ tvmouse/                        (инжектор мыши для ТВ, не приложение)
│  ├─ build.gradle.kts             (infra: компиляция в tvmouse.dex через d8)
│  └─ src/main/java/com/example/tvmouse/MouseServer.java
└─ app/
   ├─ build.gradle.kts             (infra)
   ├─ proguard-rules.pro           (infra)
   └─ src/main/
      ├─ AndroidManifest.xml       (infra)
      ├─ res/values/strings.xml    (infra)
      ├─ res/values/themes.xml     (infra)
      ├─ res/drawable/ic_launcher_app.xml (infra)
      └─ java/com/example/tvadbmanager/
         ├─ AdbManager.kt          (core)
         ├─ MouseInjector.kt       (core: канал команд к инжектору на ТВ)
         ├─ UpdateManager.kt       (core: проверка обновлений)
         ├─ MainActivity.kt        (ui)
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
   `/data/local/tmp`, поднимает `exec:sh /data/local/tmp/tvmouse.sh` и ждёт строку
   `READY <w>x<h>` (таймаут 6 с). Вывод `app_process` не обязан быть чистым — линкер и
   runtime печатают служебные строки, поэтому хендшейк ищет именно `READY`
   (`awaitInjectorReady`), а `FATAL` считает окончательным отказом.
   `push` проверяется по `SyncResult` — обрезанный dex иначе давал бы «непонятный» отказ.
4. Команды идут построчно в stdin процесса:

   | команда | смысл |
   |---|---|
   | `M dx dy` | сдвинуть указатель (пиксели экрана ТВ) |
   | `D` / `U` | нажать / отпустить левую кнопку |
   | `C` | клик (D + U) |
   | `S steps` | колесо мыши |
   | `P` | ping: телефон проверяет, что канал ещё живой |
   | `Q` | выход |

5. События инжектятся как `SOURCE_MOUSE`: `ACTION_HOVER_ENTER` один раз при входе
   указателя, дальше `ACTION_HOVER_MOVE`, поэтому курсор рисует сам ТВ. `MouseInjector`
   склеивает движения по 8 мс: на ТВ уходят пачки, а не каждое дрожание пальца.
6. Пишет отдельный поток с очередью (`tvmouse-writer`), а не UI-поток: у мёртвой сети
   запись в сокет залипает до 10 секунд, и тачпад не должен замирать на это время.
   Очередь переполнилась — выбрасывается самое старое, иначе курсор поедет по инерции.
7. Канал обязан сообщать о смерти (`onDead`): иначе тачпад молча перестаёт работать и
   пользователь видит «мышь не работает» без причины. `MouseServer` в свою очередь
   сообщает `ERR …`/`FATAL …`, а приложение показывает эту строку в состоянии вкладки.
   Сторож (`startWatchdog`, раз в 4 с) пингует канал и перезапускает инжектор, если тот
   умер.

Трансляции экрана в приложении нет, снимков экрана ТВ приложение тоже не делает:
указатель живёт на телевизоре, а не на телефоне.
Если инжектор не поднялся, `MouseState.ERROR` и причина в строке состояния вкладки —
тапать вслепую приложение не станет. Причина обрыва связи — `MouseState.LOST` плюс
кнопка «Переподключить».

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
     два пальца — прокрутка. Указатель живёт на самом ТВ: приложение шлёт настоящие события
     мыши, и Android TV рисует свой системный курсор. Своего экрана приложение не показывает
     и курсор у себя не рисует — ни трансляции, ни снимков экрана ТВ из приложения нет;
  7. терминал — история как `SnapshotStateList<LogLine>` + `LazyColumn` (не одна строка
     с конкатенацией), кнопка «Очистить», копирование вывода;
  8. `FlowRow` (`androidx.compose.foundation.layout.FlowRow`, нужен
     `@OptIn(ExperimentalLayoutApi::class)`) для групп кнопок — чтобы не переполнялись;
  9. хаптик на кнопках пульта (`LocalHapticFeedback`), пустое состояние у списка пакетов,
     `LazyColumn` c `key = { it.packageName }`.
- Все строки интерфейса — по-русски, как в базе. Тёмная тема сохраняется.
- Нельзя добавлять навигацию, библиотеки, разрешения.

## Definition of done

- Файлы лежат по путям из раздела «Структура файлов», в них нет `TODO`.
- Ни один файл не ссылается на методы, которых нет в контракте.
- Импорты только из: `androidx.compose.*`, `androidx.activity.*`, `androidx.lifecycle.*`,
  `kotlinx.coroutines.*`, `dadb.*`, `android.*`, `java.*`. Никаких `com.google.*`.
- Итоговая проверка делает lead: читает все файлы, правит расхождения, собирает отчёт.
