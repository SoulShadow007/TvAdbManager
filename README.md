# TV ADB Manager

Android-приложение на **Kotlin + Jetpack Compose** для управления Android TV по Wi-Fi через встроенный ADB-клиент (`DADB`).

## Как загрузить в GitHub и собрать APK
1. Распакуйте архив `TvAdbManager-v3.zip` в пустую папку.
2. Загрузите **папки и файлы целиком** в корень нового репозитория (через `git push` или перетаскиванием **папок** в окно GitHub *Upload files* — не выбирайте файлы по одному без папок).
3. Убедитесь, что файл `.github/workflows/build-apk.yml` попал в репозиторий (в браузере GitHub иногда пропускает скрытые папки с точкой — тогда создайте `.github/workflows/build-apk.yml` вручную, скопировав его текст из архива).
4. Откройте вкладку **Actions** → дождитесь завершения **Build TV ADB Manager APK** → скачайте готовый APK из раздела **Artifacts**.
