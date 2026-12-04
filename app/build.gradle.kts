plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

android {
    namespace = "com.example.tvadbmanager"
    compileSdk = 34

    defaultConfig {
        applicationId = "com.example.tvadbmanager"
        minSdk = 26
        targetSdk = 34
        // CI передаёт -PappVersionName/-PappVersionCode из тега vX.Y.Z,
        // поэтому номер версии живёт в теге, а не в этом файле.
        versionCode = (findProperty("appVersionCode") as String?)?.toIntOrNull() ?: 3
        versionName = (findProperty("appVersionName") as String?) ?: "1.3.0"

        vectorDrawables {
            useSupportLibrary = true
        }
    }

    signingConfigs {
        // Keystore подкладывает CI и передаёт пути/пароли через переменные окружения.
        // Локально переменных нет — release собирается без подписи, debug не затрагивается.
        create("release") {
            val storePath = System.getenv("TVADB_KEYSTORE_FILE")
            if (storePath != null && File(storePath).isFile) {
                storeFile = File(storePath)
                storePassword = System.getenv("TVADB_KEYSTORE_PASSWORD")
                keyAlias = System.getenv("TVADB_KEY_ALIAS")
                keyPassword = System.getenv("TVADB_KEY_PASSWORD")
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
            val releaseSigning = signingConfigs.getByName("release")
            if (releaseSigning.storeFile != null) {
                signingConfig = releaseSigning
            }
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlinOptions {
        jvmTarget = "17"
    }

    buildFeatures {
        compose = true
        // BuildConfig.VERSION_NAME нужен кнопке «Проверить обновления».
        buildConfig = true
    }

    packaging {
        resources {
            excludes += setOf(
                "/META-INF/{AL2.0,LGPL2.1}",
                "META-INF/DEPENDENCIES",
                "META-INF/LICENSE*",
                "META-INF/NOTICE*",
                "META-INF/INDEX.LIST",
                "META-INF/versions/9/OSGI-INF/MANIFEST.MF"
            )
        }
    }
}

dependencies {
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.4")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.8.4")
    // viewModelScope живёт здесь: не полагаемся на транзитивную поставку
    implementation("androidx.lifecycle:lifecycle-viewmodel-ktx:2.8.4")
    implementation("androidx.activity:activity-compose:1.9.2")
    implementation(platform("androidx.compose:compose-bom:2024.09.03"))
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-graphics")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.8.1")
    implementation("dev.mobile:dadb:2.0.0")
    debugImplementation("androidx.compose.ui:ui-tooling")
}
