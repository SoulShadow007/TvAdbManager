import java.util.Properties

/*
 * Инжектор мыши для ТВ.
 *
 * Это не приложение: крошечный Java-класс компилируется в tvmouse.dex, кладётся
 * в assets основного APK и запускается на самом ТВ через app_process (так же
 * устроен scrcpy). Поэтому модуль — обычная java-library, а не android-модуль:
 * на ТВ все android.* классы уже есть в системе, компилировать их не нужно.
 */

plugins {
    `java-library`
}

java {
    // Java 8 достаточно: класс маленький, а d8 десугарит остальное.
    sourceCompatibility = JavaVersion.VERSION_1_8
    targetCompatibility = JavaVersion.VERSION_1_8
}

/** Каталог Android SDK: env-переменные, затем sdk.dir из local.properties. */
fun androidSdkDir(): File {
    val candidates = mutableListOf<String>()
    System.getenv("ANDROID_HOME")?.let { candidates += it }
    System.getenv("ANDROID_SDK_ROOT")?.let { candidates += it }
    val localProperties = rootProject.file("local.properties")
    if (localProperties.isFile) {
        val properties = Properties()
        localProperties.inputStream().use { properties.load(it) }
        properties.getProperty("sdk.dir")?.let { candidates += it }
    }
    val dir = candidates.firstOrNull { it.isNotBlank() }?.let { File(it) }
        ?: error("Android SDK не найден: задайте ANDROID_HOME или sdk.dir в local.properties")
    return dir
}

/** Самый свежий android.jar из установленных платформ. */
fun androidJar(sdk: File): File {
    val platforms = File(sdk, "platforms")
    val platform = platforms.listFiles().orEmpty()
        .mapNotNull { dir -> dir.name.removePrefix("android-").toIntOrNull()?.let { it to dir } }
        .maxByOrNull { it.first }
        ?: error("В ${platforms.absolutePath} нет ни одной платформы android-XX")
    return File(platform.second, "android.jar")
}

/** d8 лежит в build-tools; Gradle качает их сам при сборке APK. */
fun d8Jar(sdk: File): File {
    val buildTools = File(sdk, "build-tools")
    val candidates = buildTools.listFiles().orEmpty()
        .filter { File(it, "lib/d8.jar").isFile }
        .map { dir ->
            val version = dir.name.split('.').mapNotNull { part -> part.toIntOrNull() }
            version to dir
        }
        .filter { it.first.isNotEmpty() }
        .sortedByDescending { it.first[0] * 10000 + (it.first.getOrNull(1) ?: 0) * 100 + (it.first.getOrNull(2) ?: 0) }
    return candidates.firstOrNull()?.let { File(it.second, "lib/d8.jar") }
        ?: error("d8.jar не найден в ${buildTools.absolutePath}: установите build-tools через sdkmanager")
}

val sdkDir = androidSdkDir()
val androidJarFile = androidJar(sdkDir)
val d8JarFile = d8Jar(sdkDir)

dependencies {
    // Только для компиляции: на ТВ android.* предоставляет система.
    compileOnly(files(androidJarFile))
}

// d8 принимает jar, а не каталог с классами — поэтому сначала упаковываем.
tasks.jar {
    archiveFileName.set("tvmouse.jar")
    destinationDirectory.set(layout.buildDirectory.dir("jar"))
}

val dexOutputDir = layout.buildDirectory.dir("generated/dex")

/**
 * Компилирует инжектор в tvmouse.dex.
 *
 * d8 запускается тем же JVM, что и Gradle: отдельный JDK на машине не нужен
 * ни локально, ни в CI.
 */
val dexTvmouse = tasks.register<Exec>("dexTvmouse") {
    group = "build"
    description = "Собирает инжектор мыши в tvmouse.dex для запуска через app_process на ТВ"

    val jarFile = layout.buildDirectory.file("jar/tvmouse.jar")
    // d8 не умеет писать в файл .dex — только в каталог или в zip,
    // поэтому собираем во временный каталог и переименовываем.
    val rawDir = layout.buildDirectory.dir("d8-raw").get().asFile
    val outputDir = dexOutputDir.get().asFile
    val dexFile = File(outputDir, "tvmouse.dex")
    val javaExecutable = File(System.getProperty("java.home"), "bin/java").let { file ->
        if (System.getProperty("os.name").startsWith("Windows")) File("${file.path}.exe") else file
    }

    dependsOn(tasks.named("jar"))
    inputs.file(jarFile)
    inputs.file(androidJarFile)
    outputs.dir(outputDir)

    doFirst {
        rawDir.deleteRecursively()
        rawDir.mkdirs()
        outputDir.deleteRecursively()
        outputDir.mkdirs()
    }

    executable = javaExecutable.absolutePath
    args(
        "-cp", d8JarFile.absolutePath,
        "com.android.tools.r8.D8",
        "--lib", androidJarFile.absolutePath,
        // min-api 24, а не 26: инжектор запускается на самом ТВ, а Android 7
        // понимает только dex 035/037. С 26 d8 выдавал dex 038, и на ТВ с
        // Android 7 инжектор не загружался вообще.
        "--min-api", "24",
        "--output", rawDir.absolutePath,
        jarFile.get().asFile.absolutePath
    )

    doLast {
        val produced = File(rawDir, "classes.dex")
        if (!produced.isFile) {
            error("d8 не создал classes.dex в ${rawDir.absolutePath}")
        }
        produced.copyTo(dexFile, overwrite = true)
        logger.lifecycle("Инжектор мыши: ${dexFile.path} (${dexFile.length()} байт)")
    }
}
