import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.Properties
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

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
val tpdbApiKey = System.getenv("TPDB_API_KEY")?.takeIf { it.isNotBlank() }
    ?: localProperties.getProperty("TPDB_API_KEY", "")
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
        versionCode = 12
        versionName = "0.2.10"

        ndk {
            abiFilters += listOf("armeabi-v7a", "arm64-v8a", "x86_64")
        }

        buildConfigField(
            "String",
            "OPEN_SUBTITLES_API_KEY",
            "\"${defaultOpenSubtitlesApiKey.replace("\\", "\\\\").replace("\"", "\\\"")}\"",
        )
        buildConfigField("String", "TMDB_API_KEY", "\"${escapedBuildConfig(tmdbApiKey)}\"")
        buildConfigField("String", "TPDB_API_KEY", "\"${escapedBuildConfig(tpdbApiKey)}\"")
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

// LibVLC 3.7.8 的 MediaCodec_GetName 只把 SPS 里的 profile（Hi10P=High10）与解码器声明的
// profileLevels 比对；Amlogic 硬解 OMX.amlogic.avc.decoder.awesome 未声明 High10，但实际可解
// （系统原生播放器即走该解码器），LibVLC 会因此跳过硬解回退到软解，造成卡顿与花屏。
// 上游源码中唯一绕过该比对的是未暴露 profile 的 OMX.LUMEVideoDecoder。构建期将该常量原位替换为
// Amlogic 解码器名前 20 字节（长度一致，不改变二进制布局），让 LibVLC 同样接受 Amlogic 硬解。
val libvlcOriginalAar by configurations.creating {
    isCanBeConsumed = false
    isCanBeResolved = true
    isTransitive = false
    description = "libvlc-all 原始 AAR，仅作为补丁任务输入"
}
val patchedLibVlcAar = layout.buildDirectory.file("patched-libvlc/libvlc-all-patched.aar")
val patchLibVlcAar by tasks.registering {
    description = "Patch libvlc.so to accept Amlogic AVC hardware decoder for Hi10P"
    val input = libvlcOriginalAar
    val output = patchedLibVlcAar
    inputs.files(input)
    outputs.file(output)
    doLast {
        val lumeName = "OMX.LUMEVideoDecoder"
        val amlogicPrefix = "OMX.amlogic.avc.deco"
        val lumeBytes = lumeName.toByteArray(Charsets.US_ASCII)
        val amlogicBytes = amlogicPrefix.toByteArray(Charsets.US_ASCII)
        check(lumeBytes.size == amlogicBytes.size) { "补丁前后长度必须一致" }
        val target = output.get().asFile
        target.parentFile.mkdirs()
        val temp = File(target.parentFile, "${target.name}.tmp")
        ZipFile(input.singleFile).use { zip ->
            ZipOutputStream(temp.outputStream().buffered()).use { out ->
                for (entry in zip.entries()) {
                    if (entry.isDirectory) continue
                    val bytes = zip.getInputStream(entry).use { it.readBytes() }
                    if (entry.name.startsWith("jni/") && entry.name.endsWith("/libvlc.so")) {
                        var matchedAt = -1
                        var matches = 0
                        var index = 0
                        while (index <= bytes.size - lumeBytes.size) {
                            if (bytes[index] == lumeBytes[0] &&
                                lumeBytes.indices.all { bytes[index + it] == lumeBytes[it] }
                            ) {
                                matches++
                                if (matchedAt < 0) matchedAt = index
                                index += lumeBytes.size
                            } else {
                                index++
                            }
                        }
                        if (matches != 1) error("${entry.name} 中 '$lumeName' 出现 $matches 次，无法安全打补丁")
                        System.arraycopy(amlogicBytes, 0, bytes, matchedAt, amlogicBytes.size)
                    }
                    out.putNextEntry(ZipEntry(entry.name).apply { time = entry.time })
                    out.write(bytes)
                    out.closeEntry()
                }
            }
        }
        Files.move(
            temp.toPath(),
            target.toPath(),
            StandardCopyOption.REPLACE_EXISTING,
        )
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
    add(libvlcOriginalAar.name, libs.libvlc.all)
    implementation(files(patchedLibVlcAar).builtBy(patchLibVlcAar))
    // 本地 AAR 依赖不携带 Maven 传递依赖，按 libvlc-all-3.7.8 的元数据补齐。
    implementation("androidx.annotation:annotation:1.7.1")
    implementation("androidx.legacy:legacy-support-v4:1.0.0")
    implementation("org.jetbrains.kotlin:kotlin-stdlib:2.2.10")

    testImplementation(libs.junit)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.robolectric)
}
