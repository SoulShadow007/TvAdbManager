# Правила ProGuard/R8 для модуля app.
#
# minify выключен: в build.gradle.kts у release стоит isMinifyEnabled = false,
# поэтому сейчас эти правила фактически не применяются — они нужны, чтобы
# включение минификации в будущем не сломало DADB и его логирование.

# DADB работает через reflection/сериализацию протокола ADB — не трогаем его.
-keep class dadb.** { *; }
-keep interface dadb.** { *; }

# DADB тянет slf4j; на Android его реализация опциональна.
-dontwarn org.slf4j.**

# Информация для отладки стектрейсов без запутывания имён.
-keepattributes SourceFile,LineNumberTable
