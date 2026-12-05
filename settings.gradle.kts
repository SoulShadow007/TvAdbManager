pluginManagement {
    repositories {
        google()
        mavenCentral()
        gradlePluginPortal()
    }
}

dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        mavenCentral()
    }
}

rootProject.name = "TvAdbManager"
include(":app")
// Инжектор мыши для ТВ: отдельный java-модуль, компилируется в tvmouse.dex
include(":tvmouse")
