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
        versionCode = 14
        versionName = "0.2.12"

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


private fun ByteArray.indexOfBytes(pattern: ByteArray): Int {
    if (pattern.isEmpty() || pattern.size > size) return -1
    outer@ for (i in 0..size - pattern.size) {
        for (j in pattern.indices) {
            if (this[i + j] != pattern[j]) continue@outer
        }
        return i
    }
    return -1
}

private fun String.hexToBytes(): ByteArray =
    chunked(2).map { it.toInt(16).toByte() }.toByteArray()

/**
 * 修复 libvlc 3.7.8 armeabi-v7a 内置 NEON 声道下混系数错误。
 *
 * VLC 3.0.x 的 simple_neon 在 5.1/7.1 下混为立体声时，把前置声道乘了 0.5、环绕乘了 0.33/0.25，
 * 却把中置声道按 1.0 直接相加（C 参考实现为前置 1.0、中置与 5.1 环绕 0.7071、7.1 环绕 0.25），
 * 导致人声（中置）过重、声场塌缩发糊。arm64-v8a 走 C 实现没有该问题，只修 armeabi-v7a。
 *
 * 5.1：把常量改为 [1,1,0.7071,0.7071]，中置相加指令由 vadd 改为 vmla（乘以 d1 中的 0.7071）。
 * 7.1：常量改为 [1,1,0.25,0.25]；重写函数体，用 VLD1 全通道广播加载中置并顺带前移指针，
 *      从函数末尾内嵌的 0.7071 常量做标量 VMLA，指令数不变且函数长度保持不变。
 */
private fun patchArmv7NeonDownmix(bytes: ByteArray) {
    val orig7xConst = "0000003f0000003f0000803e0000803e".hexToBytes()
    val new7xConst = "0000803f0000803f0000803e0000803e".hexToBytes()
    val orig7xCode = ("10402de91c404fe28f0a24f48d4a21f4504d04f38d6721f4116d06f3054d04f2064d04f2" +
        "007a91ed077cb4f3000033e30410810208108112074d04f28d4700f4012052e2f0ffff1a1080bde8").hexToBytes()
    val new7xCode = ("10402de91c404fe28f0a24f48d4a21f4504d04f38d6721f4116d06f3054d04f2064d04f2" +
        "8d7ca1f4068a9fed000053e3041081124841a7f28d4700f4012052e2f1ffff1a1080bde8f304353f").hexToBytes()
    val idx7x = bytes.indexOfBytes(orig7xCode)
    check(idx7x >= 0) { "未找到 armeabi-v7a 7.1 下混 NEON 函数，无法应用音频下混补丁" }
    val const7x = idx7x - orig7xConst.size
    check(const7x >= 0 && bytes.copyOfRange(const7x, idx7x).contentEquals(orig7xConst)) {
        "armeabi-v7a 7.1 下混 NEON 常量与预期不符，无法安全应用音频下混补丁"
    }
    new7xConst.copyInto(bytes, const7x)
    new7xCode.copyInto(bytes, idx7x)

    val orig5xConst = "0000003f0000003fc3f5a83ec3f5a83e".hexToBytes()
    val new5xConst = "0000803f0000803ff304353ff304353f".hexToBytes()
    val orig5xCode = ("10402de91c404fe28f0a24f48d2a21f4004a91ed044cb4f3000033e30410810208108112" +
        "502d02f3032d02f2042d02f28d2700f4012052e2f3ffff1a1080bde8").hexToBytes()
    val new5xCode = ("10402de91c404fe28f0a24f48d2a21f4004a91ed044cb4f3000033e30410810208108112" +
        "502d02f3032d02f2112d04f28d2700f4012052e2f3ffff1a1080bde8").hexToBytes()
    val idx5x = bytes.indexOfBytes(orig5xCode)
    check(idx5x >= 0) { "未找到 armeabi-v7a 5.1 下混 NEON 函数，无法应用音频下混补丁" }
    val const5x = idx5x - orig5xConst.size
    check(const5x >= 0 && bytes.copyOfRange(const5x, idx5x).contentEquals(orig5xConst)) {
        "armeabi-v7a 5.1 下混 NEON 常量与预期不符，无法安全应用音频下混补丁"
    }
    new5xConst.copyInto(bytes, const5x)
    new5xCode.copyInto(bytes, idx5x)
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
                    if (entry.name == "jni/armeabi-v7a/libvlc.so") {
                        patchArmv7NeonDownmix(bytes)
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
