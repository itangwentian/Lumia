import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
}

val localProperties = Properties().apply {
    val file = rootProject.file("local.properties")
    if (file.exists()) file.inputStream().use { load(it) }
}
val defaultOpenSubtitlesApiKey = localProperties.getProperty("OPENSUBTITLES_API_KEY", "")
// 发布环境优先使用环境变量注入，其次 local.properties；二者均为空时自动降级国内来源，不在界面提示配置。
val tmdbApiKey = System.getenv("TMDB_API_KEY")?.takeIf { it.isNotBlank() }
    ?: localProperties.getProperty("TMDB_API_KEY", "")
val tmdbReadAccessToken = System.getenv("TMDB_READ_ACCESS_TOKEN")?.takeIf { it.isNotBlank() }
    ?: localProperties.getProperty("TMDB_READ_ACCESS_TOKEN", "")
fun escapedBuildConfig(value: String): String = value.trim().replace("\\", "\\\\").replace("\"", "\\\"")
val keystorePropertiesFile = rootProject.file("keystore.properties")
val keystoreProperties = Properties().apply {
    if (keystorePropertiesFile.exists()) keystorePropertiesFile.inputStream().use { load(it) }
}

android {
    namespace = "com.dlna.tvplayer"
    compileSdk = 36

    defaultConfig {
        applicationId = "com.dlna.tvplayer"
        minSdk = 22
        targetSdk = 35
        versionCode = 6
        versionName = "0.2.4"

        ndk {
            abiFilters += listOf("armeabi-v7a", "arm64-v8a", "x86_64")
        }

        buildConfigField(
            "String",
            "OPEN_SUBTITLES_API_KEY",
            "\"${defaultOpenSubtitlesApiKey.replace("\\", "\\\\").replace("\"", "\\\"")}\"",
        )
        buildConfigField("String", "TMDB_API_KEY", "\"${escapedBuildConfig(tmdbApiKey)}\"")
        buildConfigField("String", "TMDB_READ_ACCESS_TOKEN", "\"${escapedBuildConfig(tmdbReadAccessToken)}\"")
    }

    signingConfigs {
        if (keystorePropertiesFile.exists()) {
            create("release") {
                storeFile = rootProject.file(keystoreProperties.getProperty("storeFile"))
                storePassword = keystoreProperties.getProperty("storePassword")
                keyAlias = keystoreProperties.getProperty("keyAlias")
                keyPassword = keystoreProperties.getProperty("keyPassword")
            }
        }
    }

    buildTypes {
        debug {
            // 内部配置，不向用户暴露；与 Release 保持相同的屏保时长。
            buildConfigField("long", "POSTER_SCREENSAVER_IDLE_TIMEOUT_MS", "300_000L")
            buildConfigField("long", "POSTER_SCREENSAVER_SWITCH_INTERVAL_MS", "60_000L")
        }
        release {
            isMinifyEnabled = false
            buildConfigField("long", "POSTER_SCREENSAVER_IDLE_TIMEOUT_MS", "300_000L")
            buildConfigField("long", "POSTER_SCREENSAVER_SWITCH_INTERVAL_MS", "60_000L")
            if (keystorePropertiesFile.exists()) {
                signingConfig = signingConfigs.getByName("release")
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
        viewBinding = true
        buildConfig = true
    }

    testOptions {
        unitTests.isIncludeAndroidResources = true
    }
}

dependencies {
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.activity.ktx)
    implementation(libs.androidx.recyclerview)
    // libvlc-all 传递依赖 fragment 1.0.0，与 Activity Result API 不兼容；显式提升到 1.8.x。
    implementation(libs.androidx.fragment)
    implementation(libs.androidx.lifecycle.viewmodel.ktx)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.libvlc.all)

    testImplementation(libs.junit)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.robolectric)
}
