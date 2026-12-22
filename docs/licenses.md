# 第三方组件与许可清单

本应用为局域网 DLNA 媒体播放客户端，直接依赖与随 APK 分发的原生组件如下。版本号与 `gradle/libs.versions.toml` 保持一致。

## 直接依赖

| 组件 | 版本 | 许可 | 用途 |
| --- | --- | --- | --- |
| org.videolan.android:libvlc-all | 3.7.8 | LGPL-2.1-or-later（libvlc 本身为 GPLv2+/LGPL 双许可，Android 发行包按 LGPL 使用） | 播放内核，含 `armeabi-v7a` 与 `arm64-v8a` 原生库 |
| androidx.core:core-ktx | 1.15.0 | Apache-2.0 | 兼容工具、窗口 Insets |
| androidx.activity:activity-ktx | 1.10.1 | Apache-2.0 | `ComponentActivity`、`viewModels()`、Activity Result API |
| androidx.recyclerview:recyclerview | 1.3.2 | Apache-2.0 | 首页瀑布流与浏览列表 |
| androidx.fragment:fragment | 1.8.6 | Apache-2.0 | 覆盖 libvlc-all 传递依赖的 fragment 1.0.0，满足 Activity Result API 要求 |
| androidx.lifecycle:lifecycle-viewmodel-ktx | 2.9.4 | Apache-2.0 | ViewModel 与 `viewModelScope` |
| androidx.lifecycle:lifecycle-runtime-ktx | 2.9.4 | Apache-2.0 | `lifecycleScope` |
| org.jetbrains.kotlinx:kotlinx-coroutines-android | 1.9.0 | Apache-2.0 | 协程调度 |
| org.jetbrains.kotlin:kotlin-stdlib | 2.1.21（随 Kotlin 插件） | Apache-2.0 | Kotlin 运行时 |

## 仅测试依赖（不进入 APK）

| 组件 | 版本 | 许可 |
| --- | --- | --- |
| junit:junit | 4.13.2 | EPL-1.0 |
| org.jetbrains.kotlinx:kotlinx-coroutines-test | 1.9.0 | Apache-2.0 |

## 构建工具

| 工具 | 版本 | 许可 |
| --- | --- | --- |
| Gradle Wrapper | 8.13 | Apache-2.0 |
| Android Gradle Plugin | 8.8.2 | Apache-2.0 |
| Kotlin Gradle Plugin | 2.1.21 | Apache-2.0 |

## LGPL 义务说明（LibVLC）

- 应用以**动态链接**方式加载 `libvlc.so` / `libvlccore.so`，未修改 LibVLC 源码。
- 依据 LGPL-2.1，用户有权替换 LibVLC 动态库：库文件位于 APK 的 `lib/armeabi-v7a/` 与 `lib/arm64-v8a/` 目录，可按标准 APK 重打包流程替换为自行编译的兼容版本。
- LibVLC 源码获取地址：<https://code.videolan.org/videolan/vlc-android>（发行包对应 tag `3.7.8`）。如需随产品分发，请在产品文档中同时附上该地址与本说明。
- 本应用自身代码不包含 GPL 传染性代码；若将来修改 LibVLC 源码，须按 LGPL/GPL 条款公开对应修改。

## 数据来源

- 字幕搜索使用 OpenSubtitles REST API（<https://api.opensubtitles.com>），仅发送片名、年份、季集与语言偏好，不发送视频、局域网地址、路径与观看记录。用户需自行遵守 OpenSubtitles 服务条款。
- 应用不内置任何字幕文件、影片封面或影视元数据。
