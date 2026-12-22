# 测试报告、依赖核对与风险记录

记录时间：2026-12-21（初版 2026-12-20；2026-12-22 补充 `auto-adapt-video-formats` 第二内核生产接入与单机真机验证）。环境：Windows / JDK 17 / Android SDK Platform 36 / Gradle Wrapper 8.13 / AGP 8.8.2 / Kotlin 2.1.21。

## 1. 命令执行结果（任务 8.4 / 10.1）

| 命令 | 结果 | 产物 / 摘要 |
| --- | --- | --- |
| `.\gradlew.bat testDebugUnitTest --console=plain` | BUILD SUCCESSFUL | 42 个测试类、315 项测试、0 失败、0 错误、0 跳过；报告 `app/build/reports/tests/testDebugUnitTest/index.html`（2026-12-22 接入第二内核后重新统计） |
| `.\gradlew.bat test --console=plain` | BUILD SUCCESSFUL | Debug 与 Release 单元测试全部通过（`testDebugUnitTest` + `testReleaseUnitTest`） |
| `.\gradlew.bat assembleDebug --console=plain` | BUILD SUCCESSFUL | `app/build/outputs/apk/debug/app-debug.apk`，104,777,207 字节（2026-12-22，含 mpv 第二内核 `armeabi-v7a` 原生库；接入前为 79,716,766 字节） |
| `.\gradlew.bat lintDebug --console=plain` | 失败（非本次改动） | 1 errors，54 warnings：`ui/home/PosterLoader.kt:295` 的 `PriorityQueue` 需要 API 24（`NewApi`，并行会话改动文件）；本次修改的格式解析与播放页未引入 lint 错误 |

构建期间 D8 对 Kotlin 2.2 stdlib 元数据输出若干 `Unexpected error during rewriting of Kotlin metadata` 警告，属 AGP 8.8.2 与 Kotlin 2.1/2.2 组合的已知非致命告警，不影响产物。

## 2. 单元测试清单（42 类 / 315 项）

| 测试类 | 覆盖内容 |
| --- | --- |
| `dlna.SsdpResponseTest` | SSDP 响应解析、UDN 推导、无效响应忽略 |
| `dlna.DeviceDescriptionParserTest` | 设备描述解析、相对 `controlURL`、`URLBase` 优先、重复 UDN |
| `dlna.DidlParserTest` | DIDL 容器/视频解析、时长格式、相对 `albumArtURI` 补全、DOCTYPE 与外部实体拒绝 |
| `dlna.ContentDirectoryClientTest` | SOAP Browse 响应转义、请求体与分页参数、缺失 Result 报错 |
| `dlna.BrowsePagerTest` | `TotalMatches` 不可信、空页/重复页/页数上限终止 |
| `dlna.ResourceSelectorTest` | 多资源择优、查询串保留、非 HTTP 排除 |
| `dlna.LanHttpPolicyTest` | 内网明文 HTTP 允许、外网明文拒绝、HTTPS 允许、非法地址拒绝 |
| `dlna.ManualDeviceAddressTest` | 只输 IP/缺路径提示、完整地址校验 |
| `dlna.LanHttpClientTest` | 本机回环服务二进制 `getBytes` 原样返回、超大小上限拒绝、关闭明文后拒绝 HTTP 图片 |
| `dlna.LanHttpClientRangeTest` | 内网 HTTP Range 探测读取：分段请求、超时/非 200 兜底、关闭明文策略（任务 3.1） |
| `playback.format.VideoFormatProbeTest` | MP4 盒子解析（含 DV P5/P7/P8、HDR10+、HEVC Main10 元数据）、MKV EBML 解析、RPU/增强层扫描、冲突与未知状态、内存缓存命中、文件名/标题线索仅作诊断（任务 3.2–3.6）；2026-12-21 新增真实片源结构回归：末尾超大 `moov`（>2MB）+ `free` + 64 位 `mdat` 流式探测识别 DV P5、读取量远小于 1MB 预算、MKV `TrackEntry` 直下 `BlockAdditionMapping` 识别 DV P5 |
| `playback.color.ColorPathResolverTest` | 设备能力探测边界（API 22 未知、仅 HEVC、显示 DV 未验证、查询异常）、各格式×模式决策、P5 全模式 `BLOCKED` 与精确降级文案、不可用选项原因、第二内核门控与自动回退（任务 4.1–4.3） |
| `playback.color.CompatibleVariantSelectorTest` | 兼容版本静态筛选：仅 SDR/HDR10 资源、SDR 优先与码率降序、排除当前地址、未探测不纳入（任务 9.1） |
| `playback.LibVlcLoadPolicyTest` | 按请求映射硬解开关、`HARDWARE_PREFERRED` 仅一次软解回退、`HARDWARE_ONLY`/`SOFTWARE_FORCED` 不回退、新加载不继承粘性状态（任务 5.2） |
| `playback.TrackRematcherTest` | 轨道描述符语言别名、同语言名称与序号匹配、全局名称匹配、空/unknown 兜底（任务 6.2） |
| `playback.PlaybackSessionColorTest` | 会话级色彩切换：探测异常安全起播、可跳转切换后位置/暂停/音轨/字幕/偏移恢复与外挂字幕重挂载、不可跳转确认/取消、同生效路径不重载、全局默认与单片覆盖及恢复自动、新方案不可用保持原方案、失败只回滚一次且回滚失败不循环、P5 被阻止展示精确文案与兼容版本、受阻后改选仍不可用零加载；2026-12-22 新增 3 项：具备已验证重建能力时创建 `MPV_PLACEBO` 并按重建方案加载、从 mpv 片源切换普通片源释放旧引擎并创建 LibVLC、跨引擎失败只回滚一次并恢复原引擎/原方案/位置/覆盖（任务 6.1–6.4、7.1–7.3、9.1–9.2、8.2） |
| `playback.MpvPlaceboSupportTest` | 第二内核可用性纯函数逐分支：API<23、64 位、缺少 `armeabi-v7a`、缺少原生库均不可用；API 23/28 32 位且库存在时可用；常量与 JNI 约定一致（任务 8.2） |
| `playback.PlaybackLogSanitizerTest` | URL 仅保留 `scheme://host#指纹`、凭据/令牌脱敏、异常描述、日志事件格式、格式摘要、5 种模式存储键往返（任务 7.5） |
| `playback.PlaybackDiagnosticsFormatterTest` | 「播放信息」18 行固定结构、未知字段显示“未知”、降级原因与精确文案、掉帧比例格式化（任务 7.4） |
| `playback.RemoteKeyMapTest` | 遥控器按键与媒体键映射 |
| `playback.PlaybackProgressTest` | 续播阈值、95% 看完判定、续播提示条件、跳转钳制、时间格式化、进度条 0..1000 刻度换算、异步跳转目标跟踪（旧位置屏蔽/接近目标确认/超时回退/重置） |
| `playback.HoldSeekPolicyTest` | 左右键长按加速：单击保持 10 秒、按住越久目标偏移增长越快、×1/×2/×4/×8/×16 逐级倍率 |
| `ui.home.HomeListBuilderTest` | 首页继续观看与按目录分组（目录为分组依据、组内不重复、兜底标题）、空态与发现状态提示 |
| `ui.home.MediaFormatTest` | 时长、分辨率等展示格式 |
| `ui.home.OnlineCoverFetcherTest` | 片名清洗为检索词与别名（含年份/书名号/数字片名/中英别名分组）、豆瓣条目过滤人物并升级大尺寸海报、豆瓣仅保留 HTTPS 与转义解码、猫眼/爱奇艺/优酷/B 站结果解析与类型过滤、爱奇艺 avif 转 jpg、B 站指纹 Cookie 与 412 处理、多站评分拒绝错年份与无关图片、无年份时按多站一致年份选图、别名与去季号匹配、五站搜索地址中文编码 |
| `subtitle.SubtitleFileNameTest` | 中英混合剧集、年份标签、中文集号、数字片名（1917/2001）、纯集号补父目录、语言标签剔除 |
| `subtitle.SubtitleRankerTest` | 评分排序、年份冲突降级、季集冲突排除、去重保高分、中英文相似度、语言偏好 |
| `subtitle.SubtitleQueryPlannerTest` | 最多 3 次降级、无年份单次、零召回建议、同查询跳过 |
| `subtitle.SubtitleArchiveTest` | GZIP/ZIP 解包、多字幕取最大、路径穿越/嵌套压缩/超 50 项/超 10MB/HTML 伪装拒绝 |
| `subtitle.SubtitleEncodingTest` | UTF-8 BOM、GB18030、Big5、ISO-8859-1 兜底、统一输出 UTF-8 |
| `subtitle.SubtitleFileWriterTest` | 各字幕格式时间轴校验、原子替换、失败保留原目标 |
| `subtitle.SubtitlePackSelectorTest` | 多语言包自动选中、无标识多文件需选择、季集不匹配过滤、同季集多候选交由用户 |

尚未覆盖（需真机或 Robolectric/仪器测试）：SQLite 建库与迁移、扫描防环与代次清理、字幕缓存 100MB 淘汰、ViewModel 防抖与序号丢弃、真实网络调用；SharedPreferences 重启后保留覆盖（`ColorOutputOverrideStore` 仅以内存替身验证语义）、Activity/UI 控件交互与对话框实际显示、真实 HDR/DV 解码输出颜色与系统二次映射、真机性能与掉帧统计。

## 3. 依赖锁定核对（任务 1.4）

`gradle/libs.versions.toml` 锁定版本，`.\gradlew.bat :app:dependencies --configuration debugRuntimeClasspath` 解析结果一致：

| 依赖 | 声明版本 | 解析版本 | 说明 |
| --- | --- | --- | --- |
| androidx.core:core-ktx | 1.15.0 | 1.15.0 | 兼容工具 |
| androidx.activity:activity-ktx | 1.10.1 | 1.10.1 | `viewModels()`、Activity Result API |
| androidx.fragment:fragment | 1.8.6 | 1.8.6 | 显式覆盖 libvlc-all 传递的 1.0.0（与 Activity Result API 冲突，lint 报 `InvalidFragmentVersionForActivityResult`） |
| androidx.recyclerview:recyclerview | 1.3.2 | 1.3.2 | 首页与浏览列表 |
| androidx.lifecycle:lifecycle-viewmodel-ktx / runtime-ktx | 2.9.4 | 2.9.4 | ViewModel / lifecycleScope |
| kotlinx-coroutines-android | 1.9.0 | 1.9.0 | 协程 |
| org.videolan.android:libvlc-all | 3.7.8 | 3.7.8 | 播放内核，含 armeabi-v7a 与 arm64-v8a |
| org.jetbrains.kotlin:kotlin-stdlib | 2.1.21（插件） | 2.2.10 | 由依赖对齐解析，向后兼容 |
| junit:junit（test） | 4.13.2 | 4.13.2 | 单测 |
| kotlinx-coroutines-test（test） | 1.9.0 | 1.9.0 | 单测 |

- `minSdk` 保持 22，`targetSdk = 35`，`compileSdk = 36`；AGP 的 AAR 元数据检查与 Manifest 合并均通过，未出现依赖要求更高 `minSdk` 的冲突，未通过覆盖 `minSdk` 规避问题。
- 替代方案记录：若 LibVLC 3.7.8 在 API 22 真机出现解码/兼容问题，备选为同系列 3.6.x 或切换 Media3/ExoPlayer（需重写 `PlayerEngine` 适配层）；若 `fragment 1.8.6` 引入兼容问题，备选为 1.6.x 并保留 `InvalidFragmentVersionForActivityResult` 的替代实现（改用 `onActivityResult`）。
- 视频格式自适应初始基线未新增任何第三方依赖：保持 `libvlc-all 3.7.8`；2026-12-22 经产品授权接入 mpv+libplacebo 第二内核（门控例外，见 5.7），新增的仅为随 APK 分发的 10 个 `armeabi-v7a` 预编译原生库（约 29MB，非 Maven 依赖），未引入转码/服务端组件；`arm64-v8a` 与 `x86_64` 不包含第二内核原生库。

## 4. LibVLC API 核对记录（任务 1.6）

核对来源：`org.videolan.android:libvlc-all:3.7.8` 字节码签名，适配层见 `playback/LibVlcEngine.kt`（文件内注释同步记录）：

| API | 签名/单位 | 适配用法 |
| --- | --- | --- |
| 视频输出挂载 | `MediaPlayer.attachViews(VLCVideoLayout, DisplayManager?, boolean, boolean)` | 绑定 `player_video` 视图；布局已改为 `VideoOutputHost` 包装宿主以隔离视频输出与界面层（任务 5.1） |
| 进度读取 | `MediaPlayer.time` / `MediaPlayer.length`，单位毫秒 | 直接作为毫秒使用，不做秒换算 |
| 跳转 | `MediaPlayer.setTime(long)`，单位毫秒 | 传入毫秒并钳制到有效时长 |
| 字幕延迟 | `MediaPlayer.setSpuDelay(long)`，单位毫秒，**正值表示字幕更晚出现** | 校时步长 500ms，界面语义与之一致 |
| 动态挂载外挂字幕 | `MediaPlayer.addSlave(int type, Uri, boolean)`，`type = IMedia.Slave.Type.Subtitle` | 本地文件以 `Uri.fromFile` 挂载，不重建播放器 |
| 字幕轨枚举 | `MediaPlayer.getSpuTracks()` 返回 `MediaPlayer.TrackDescription`（`id`、`name`），`-1` 表示关闭 | 面板列出内嵌轨；“关闭”传 `-1` |
| 音轨枚举/切换 | `MediaPlayer.getAudioTracks()`、`setAudioTrack(int)` | 音轨对话框切换不重置进度 |
| 硬解开关 | `Media.setHWDecoderEnabled(boolean, boolean)` | 按每次 `PlaybackRequest` 由 `LibVlcLoadPolicy` 决定开关；硬解失败仅回退一次，软解重建沿用同一色彩方案 |

### 4.1 基线实现说明（任务 1.1）

- 播放内核：初始基线为单内核 LibVLC（`org.videolan.android:libvlc-all:3.7.8`）；2026-12-22 起在满足条件（API ≥ 23、32 位 `armeabi-v7a`、存在 `libmpv.so`）的设备上增加 mpv+libplacebo 第二内核，仅用于 DV P5 → SDR 颜色重建，其余场景仍由 LibVLC 播放（详见 5.7）。
- 视频输出视图：`activity_player.xml` 与 `view_mini_player.xml` 使用 `VideoOutputHost` 包装 `VLCVideoLayout`，经 `PlayerEngine.attachVideoOutput(host)` / `detachVideoOutput()` 挂载与解绑，视频表面与 Android 控件层分离。
- 硬解设置：默认硬解优先；每次 `load(PlaybackRequest)` 由 `LibVlcLoadPolicy.hardwareDecoderEnabled` 决定 `setHWDecoderEnabled`，`HARDWARE_PREFERRED` 下硬解失败仅以软解重载一次并沿用当前色彩方案，`HARDWARE_ONLY` / `SOFTWARE_FORCED` 不触发回退，新一次加载重置回退标记（无粘性状态）。
- 字幕绘制方式：内嵌与外挂字幕均由 LibVLC SPU 渲染在视频表面之上，属于视频渲染管线的一部分；任务 5.4 要求字幕独立于色彩管线合成，当前未经真机验证，若实测在 HDR→SDR 路径出现偏色/亮度变化，需改为应用后置 OSD 叠加层。
- 界面层：菜单、色彩输出面板、播放信息页与进度条均为 Android 原生视图，独立于视频表面绘制。
- 色彩映射现状：`LibVlcEngine.applyPlanMapping` 为空实现，不拼接未经验证的滤镜选项；`reportRuntimeInfo` 中渲染后端固定标记为“LibVLC 3.7.8 · Android SurfaceView（SDR 输出）”，掉帧数为未知；`VerifiedEngineCapabilities` 的默认直通标记与 LibVLC 实际输出需在 G0 真机核对（任务 5.3 保持未勾选）。
- 回归基线：既有功能单测（首页分组、遥控器映射、进度/跳转/长按加速、字幕解析/排序/解包/编码/写入/选择、DLNA 解析与局域网策略等）与本次新增单测当前共 42 类 315 项全部通过（含第二内核接入新增的 9 项，见 5.7），可作为普通 SDR 播放路径的回归参照；真机 SDR 回归仍需在设备上执行（任务 1.4 / 10.3 未勾选）。

## 5. 视频格式自适应变更（auto-adapt-video-formats）验证记录

### 5.1 本环境已执行的验证（2026-12-21）

| 验证项 | 结果 | 说明 |
| --- | --- | --- |
| 纯函数决策器逐分支单测（4.1–4.3） | 通过（单测） | `ColorPathResolverTest`：API 22 能力未知、仅 HEVC 解码、显示 DV 未验证、查询异常；P5 全模式均 `BLOCKED` 并返回精确文案，不产生 `PQ_TO_SDR_TONEMAP` 或 HDR10 兼容候选；原生输出/HDR10 兼容不可用原因；覆盖不可用自动回退 |
| 探测解析与缓存（3.1–3.6） | 通过（单测） | `LanHttpClientRangeTest`、`VideoFormatProbeTest`：HTTP Range、MP4 盒子（含末尾超大 `moov`/64 位 `mdat` 流式跳读）、MKV EBML（含 `TrackEntry` 直下 `BlockAdditionMapping`）、RPU/增强层扫描、元数据冲突与未知状态、内存缓存命中；文件名/标题线索只作诊断，不参与判定 |
| 会话切换状态机（6.1–6.4、9.1–9.2） | 通过（单测） | `PlaybackSessionColorTest` 15 项：探测异常安全起播、可跳转切换后位置/暂停/音轨/字幕/偏移恢复及外挂字幕重挂载、不可跳转提示与确认/取消、同生效路径不重载、全局默认与单片覆盖及恢复自动、新方案不可用保持原方案并提示、失败只回滚一次且回滚失败不循环、P5 被阻止展示精确文案与兼容版本、受阻后再选仍不可用时零加载；新增 P5 验证能力时选择 MPV_PLACEBO、跨引擎切换释放旧引擎、跨引擎失败只回滚一次并恢复原引擎与原方案（详见 5.7） |
| 第二内核可用性判定（8.1） | 通过（单测） | `MpvPlaceboSupportTest` 6 项：API<23、64 位、缺少 `armeabi-v7a`、缺少原生库均不可用；API 23/28 32 位且库存在时可用；常量与 JNI 约定一致。仅纯函数判定，不代表所有分支设备已真机验证 |
| 请求映射与单次软解回退（5.2） | 通过（单测） | `LibVlcLoadPolicyTest`：`HARDWARE_PREFERRED` 允许一次回退、`HARDWARE_ONLY` 不回退、`SOFTWARE_FORCED` 禁硬解、新一次加载重置回退状态 |
| 轨道重匹配（6.2） | 通过（单测） | `TrackRematcherTest`：语言别名、同语言名称与序号、全局名称匹配、空/unknown 兜底 |
| 兼容版本静态选择（9.1） | 通过（单测） | `CompatibleVariantSelectorTest`：仅纳入 SDR/HDR10 兼容资源、SDR 优先/码率降序、排除当前地址、未探测不纳入 |
| 日志脱敏与播放信息格式化（7.4–7.5） | 通过（单测） | `PlaybackLogSanitizerTest` 与 `PlaybackDiagnosticsFormatterTest`：URL 仅保留 `scheme://host#指纹`、凭据/令牌脱敏、18 行诊断、未知显示“未知”、掉帧计算；全项目应用源码仅 `AppPlaybackDependencies` 两处日志且已脱敏 |
| 编译、lint 与 APK 构建 | 部分通过 | 当前全量单测 42 类 315 项通过（`testDebugUnitTest`，0 失败 0 错误 0 跳过）；`assembleDebug` 产物 104,777,207 字节（含第二内核原生库）；`lintDebug` 因并行会话文件 `PosterLoader.kt` 的 `NewApi` 报 1 error（本次修改文件无 lint 错误） |
| 真机样例：DV P5 阻断与 UI（9.2） | 通过（真机 ak30a5） | 详见 5.5：真实 P5 片源探测 `成功（OK）`、判定“杜比视界 P5 → 不可用”、显示精确降级文案、不输出发紫画面、色彩面板与播放信息可用 |
| 真机 G0 其余项（1.3–1.5）、第二内核 G1（2.x，已在单机执行部分验证，见 5.6）、第二内核生产接入（5.7，2026-12-22 单机验证） | 部分通过 / 未测项保留 | 仅能通过局域网 adb 访问一台 Android 9 设备（ak30a5）；API 22 盒子、较新 Android TV 与 WSA 均未连接，未执行也未伪造结果；对应任务保持未勾选或如实注明 |

### 5.2 样片信息表（任务 1.2，待采集）

| 样片类型 | 预期探测判定 | 文件 / ffprobe 元数据状态 |
| --- | --- | --- |
| SDR H.264 8bit BT.709（MP4/MKV） | `SDR_BT709` | 待采集（环境未提供样片与 ffprobe） |
| HDR10 HEVC Main10 PQ BT.2020 | `HDR10` | 待采集 |
| HDR10+ / HLG | `HDR10_PLUS` / `HLG` | 待采集 |
| 杜比视界 P5（无兼容基础层） | `DV_P5`（所有模式 `BLOCKED`，仅提示兼容版本） | 已用真实片源验证：`Alien.Romulus.2024.2160p.WEB-DL.DV.P5[Ben The Men]`（媒体 3551，`http://192.168.31.235:8200/MediaItems/646.mp4`），`hev1`+`hvcC`+`dvcC`（profile=5、compat=0），无 `colr`；文件末尾 `moov` 9,318,770 字节、`mdat` 为 64 位 largesize；设备上探测成功并阻断，详见 5.5（未用 ffprobe，字段来自容器二进制解析与设备播放信息页） |
| 杜比视界 P7（RPU + 增强层） | `DV_P7` | 待采集 |
| 杜比视界 P8.1（HDR10 基础层）/ P8.4（HLG 基础层） | `DV_P8_1` / `DV_P8_4` | 待采集 |
| 文件名/标题含 DV、DoVi、HEVC Main10 的 SDR 诱饵样片 | 仍判定为 SDR（文件名/标题不参与判定） | 待采集 |
| MKV 封装 HEVC HDR10、元数据冲突、未知格式、损坏文件 | `HDR10` / `CONFLICT` / `UNKNOWN` / `UNKNOWN_FORMAT` | 待采集 |
| 不可跳转流（无 Range / 实时流） | 切换前弹出确认提示 | 待采集 |

当前未提供真实样片文件与 ffprobe 输出，1.2 保持未勾选。

### 5.3 分设备结果表（任务 9.3 / 10.3）

“颜色正确”需通过实拍/采集卡核对输出色彩、黑位与系统是否二次映射；“能实时流畅播放”需核对帧率、掉帧与 10 分钟压力表现。以下均因无设备而**未测**：

| 设备 / 环境 | 场景 | 颜色正确 | 能实时流畅播放 | 结论 |
| --- | --- | --- | --- | --- |
| 小米盒子 MDZ-18-AA（Android 5.1 / API 22 / armeabi-v7a） | SDR 基线回归 | 未测 | 未测 | 未测 |
| 小米盒子 MDZ-18-AA | HDR10 / HDR10+ / HLG → SDR | 未测 | 未测 | 未测 |
| 小米盒子 MDZ-18-AA | 杜比视界 P5 阻止起播、精确文案与兼容版本切换 | 未测 | 未测 | 未测 |
| 小米盒子 MDZ-18-AA | 切换/回滚、不可跳转确认、10 分钟性能采样 | 未测 | 未测 | 未测 |
| 较新 Android TV（arm64-v8a / API 35+） | 原生输出/HDR10 直通、DV 兼容、降级、切换与性能 | 未测 | 未测 | 未测 |
| WSA / 模拟器（仅 UI 与策略） | 色彩输出面板、全局默认、单片覆盖、播放信息页、不可跳转提示、日志脱敏 | 未测 | 未测 | 未测 |
| ak30a5（Android 9 / API 28 / armeabi-v7a，局域网 adb 真机） | 真实 DV P5 片源：阻断起播、精确文案、色彩面板、播放信息页 | 不适用（按策略阻止，未输出错误颜色） | 未测（P5 未起播；4K 性能未采样） | 通过（P5 阻断与 UI 文案，详见 5.5；其余场景未测） |

补充说明：

- `VerifiedEngineCapabilities` 当前默认 `hdr10NativePassthrough = true`、`hlgNativePassthrough = true`；但 `LibVlcEngine` 在 Android 经 `MediaPlayer` 输出 SDR Surface，`applyPlanMapping` 目前为空实现（5.3 的单一 HDR→SDR 映射与输出标记落地、5.4 的播放中抽帧/目视确认均未在 G0 验证），两者的一致性需真机核对，相关任务保持未勾选。
- 杜比视界 P5：当前无已验证的 DV 元数据解析/颜色重建引擎，决策器在所有模式下返回 `BLOCKED` 与精确文案“当前设备无法正确显示此片源，请选择 SDR 或 HDR10 兼容版本”，不剥离元数据按 HDR10 播放，不做固定 RGB/色相/饱和度补偿，不以普通 PQ 色调映射冒充 P5。
- 第二内核（libmpv+libplacebo）原门控要求 G1 真机 PoC 通过后引入；G1 实测未通过（5.6），但 2026-12-22 经产品明确授权按 PoC 可行方案接入生产（门控例外，见 5.7），仅在 API ≥ 23、32 位 `armeabi-v7a` 且打包了 `libmpv.so` 的设备上声明 P5 重建能力；其他设备保持默认能力与 P5 阻断及精确文案。

### 5.4 未达成项、旧盒子瓶颈与 NAS 建议（任务 9.4）

- 未达成/未测项：G0 其余真机核验（SDR 基线、字幕渲染/64 位包体/HDR→SDR 映射核验）、G1 完整门控项（仅一台真机、API 22/64 位 ABI 未验证、4K P5 非实时、无可信参考帧、GPLv3 发布合规未完成，见 5.6/5.7）、样片与 ffprobe 采集、真机 10 分钟性能采样、WSA/模拟器 UI 操作、其余设备 APK 安装与验收矩阵（已在一台 ak30a5 真机完成 DV P5 阻断核对与第二内核颜色正确性单机核验，见 5.5、5.7）。
- 旧盒子瓶颈：目前没有任何实测数据，不能宣称 MDZ-18-AA 可实时流畅播放 4K HDR10、杜比视界 P5/P7 或高码率 HEVC 10bit；HEVC Main10 等仅有系统标签/解码器线索，最终以真机结果为准。
- NAS 转码建议：对仅支持 SDR 或算力有限的设备，优先在 NAS 侧为影片准备独立的 SDR/HDR10 兼容版本（如 1080p SDR 8bit H.264/HEVC），播放器只发现并切换到已有资源；应用本身未新增转码服务、ffmpeg 调用或相关依赖。

### 5.5 真实片源补充验证：DV P5 阻断（2026-12-21，真机 ak30a5）

- 现象：设备（`ak30a5`，Android 9 / API 28 / armeabi-v7a，adb `192.168.31.89:5555`）播放《Alien.Romulus.2024.2160p.WEB-DL.DV.P5[Ben The Men]》（媒体 3551，`http://192.168.31.235:8200/MediaItems/646.mp4`，MiniDLNA 1.3.0）时画面发紫。
- 根因：该文件为真实 P5 片源（`ftyp` + `free`(10,243,942 字节) + 64 位 `mdat` + `free` + 空 `mdat` + 末尾 `moov` 9,318,770 字节；视频采样条目 `hev1`，含 `hvcC` 与 `dvcC`（profile=5、compat=0、rpu=1、bl=1），无 `colr`）。旧 `Mp4ProbeParser` 要求整块读取 `moov` 且上限 2MB（HTTP 总预算 1MB），探测抛 `ProbeParseException("moov 大小超出探测预算")` → `ProbeStatus.FAILED` → 分类 `UNKNOWN` → 决策器按“安全直通”由 LibVLC 直接输出 IPTPQc2 原始码流 → 画面发紫。同时发现 MKV 解析只在 `Video` 子树读取 `BlockAdditionMapping`，会漏读 mkvmerge 写在 `TrackEntry` 直下的 `dvcC`/`dvvC`。
- 修复：`Mp4ProbeParser` 改为按 box 头流式跳读（512 字节头窗口合并小范围请求，跳过 `free`/`mdat`/`stsz` 等大 box，仅下钻 `trak→mdia→hdlr`（只读 12 字节）`→minf→stbl→stsd`（上限 256KB），支持 64 位 largesize 与末尾 `moov`）；`MkvProbeParser` 的 `TrackEntry` 解析补充 `BlockAdditionMapping` 直接子元素；播放页在阻断状态下不再误显示“该影片没有可播放的资源地址”。
- 回归：`VideoFormatProbeTest` 新增“末尾 >2MB `moov` + 64 位 `mdat` 识别 DV P5”“该结构探测请求字节 < 64KB（预算 1MB）”“MKV `TrackEntry` 直下映射识别 DV P5”三项；全量 41 类 306 项通过（2026-12-21 当时统计；接入第二内核后当前为 42 类 315 项，见 5.7）。
- 设备验证（2026-12-21，`app-debug.apk` 79,716,766 字节）：
  - `adb install -r` 安装成功，以媒体 3551 启动播放页；
  - 画面保持占位不播放，提示“当前设备无法正确显示此片源，请选择 SDR 或 HDR10 兼容版本”，不再输出发紫视频；
  - 点击提示打开色彩面板：“当前生效：杜比视界 P5 → 不可用”，兼容版本检查结果“未发现可用的 SDR / HDR10 兼容版本”；
  - “播放信息”页可打开，显示探测状态 `成功（OK）`、输入格式（MP4 封装 / HEVC / 10-bit / 杜比视界 Profile 5 / 兼容基础层 NONE / RPU 存在）与阻断原因。
- 说明：以上仅证明 DV P5 被正确识别并阻断，不证明 HDR10/HDR10+/HLG/P8.x 的 HDR→SDR 实际着色正确（`applyPlanMapping` 仍为空实现，相关任务仍未勾选）。

### 5.6 G1 第二内核准入验证（libmpv + libplacebo，2026-12-22）

- 范围与门控：应产品要求在 G0 未完整执行的情况下启动 G1，仅验证第二内核可行性，不接入生产界面与依赖；最小样例位于 `build\g1\poc-mpv`（独立 Gradle 工程，applicationId `is.xyz.mpv.poc`，复用 mpv-android `2026-09-17` 官方 `armeabi-v7a` 发布版预编译原生库，未修改生产 `settings.gradle`/源码/依赖）。本机无 NDK/cmake/ninja/meson，未在本机编译 libmpv/FFmpeg/libplacebo。
- 任务 2.1 评估记录：

| 评估项 | 结论 | 依据 |
| --- | --- | --- |
| 构建选项 | libmpv + libplacebo 可由上游预编译产物直接验证；FFmpeg + libplacebo 需自建播放/渲染壳且无额外收益 | mpv-android 构建脚本：FFmpeg n9.0 `--enable-{jni,mediacodec,libdav1d,libxml2} --disable-vulkan --enable-{gpl,version3}`，libplacebo meson `-Dvulkan=disabled -Ddemos=false`，mpv `-Dlibmpv=true -Dcplayer=false`、Lua/libcurl/libass 启用；`libmpv.so` 含 `pl_shader_dovi_reshape`、`pl_hdr_metadata_from_dovi_rpu`、`gpu-next`、`dolbyvision`；FFmpeg 软解路径相同，另写内核壳不能绕过 4K 软件解码性能瓶颈 |
| DV 元数据传递 | 软件解码路径可行：MP4 `dvcC` → FFmpeg DOVI 配置 → mpv `video-params/colormatrix=dolbyvision` → libplacebo DOVI 重塑 | 真机日志 `video-params/pixelformat=yuv420p10`、`primaries=bt.2020`、`gamma=pq`、`colormatrix=dolbyvision`；`vo=gpu-next` 输出 `video-out-params/pixelformat=rgba/primaries=bt.709/gamma=srgb`（SDR），`vo=gpu` 输出仍为 `yuv420p10/pq/dolbyvision` 且画面发紫红（见下方对照） |
| 硬解纹理可访问性 | 不可行（本机）：直出硬解启动失败；`mediacodec-copy` 虽可解码但丢失 4K/10bit/DV | `hwdec=mediacodec`（`vo=gpu` 与 `vo=gpu-next` 均测）报 `Failed to start codec OMX.amlogic.hevc.decoder.awesome (status = -542398533)`，回退 `hwdec-current=no`；`hwdec=mediacodec-copy` 输出变为 `1920x803 nv12 bt.709/bt.1886`，`colormatrix` 不再为 `dolbyvision`，libplacebo 无法做 P5 重塑 |
| GPU 后端 | 可行但仅 GLES/EGL：`gpu-context=android` + `opengl-es=yes` 下 `gpu-next`（libplacebo）可初始化并渲染 | 真机启动 `vo=gpu-next` 成功完成 `pl_shader_dovi_reshape` 着色（无 shaderc 也不影响 GLES GLSL 生成；libplacebo 已禁用 Vulkan，库内亦无 Vulkan 后端可用证据） |
| ABI | 仅验证 `armeabi-v7a`；`arm64-v8a`/`x86_64` 未下载未验证 | 上游构建脚本支持多 ABI，但本次仅取 `app-default-armeabi-v7a-release.apk` 并在真机运行；生产工程包含的 `arm64-v8a`/`x86_64` 需另取预编译库或自编，未验证 |
| 最低系统版本（API 22） | 官方预编译产物不可用于 API 22；自编能否支持未验证 | `aapt2 dump badging` 显示 `sdkVersion:'23'`，mpv-android `apilvl=23`；MDZ-18-AA（API 22）需以 `apilvl=22` 重新编译 libmpv/FFmpeg/libplacebo，而本机缺 NDK，且 mpv/FFmpeg n9 对 API 22 的兼容性未验证 |
| 许可 | 可运行但发布需满足 GPLv3 合规或另行获取许可 | mpv-android 的 FFmpeg 以 `--enable-gpl --enable-version3` 构建，libmpv/mpv 为 GPL 系；生产集成需开源相应修改或法务评估，最小样例仅用于内部验证、未发布 |

- 任务 2.2 真机验证（部分执行，未达到完整门控要求）：
  - 设备：仅 `ak30a5`（Android 9 / API 28 / armeabi-v7a，2GB RAM，adb `192.168.31.89:5555`）可用；要求的小米盒子 MDZ-18-AA（Android 5.1 / API 22）不在线，未测。
  - 片源：真实 DV P5《Alien.Romulus.2024.2160p.WEB-DL.DV.P5[Ben The Men]》（媒体 3551，`http://192.168.31.235:8200/MediaItems/646.mp4`），HEVC Main10 3840x1606 24fps，`dvcC` profile=5。
  - 颜色对照（同片源 mpv `screenshot-to-file video` 输出 3840x1606 PNG，平均 RGB 仅作辅助，实际结论结合画面内容目视）：

| 时间点 | `vo=gpu-next`（libplacebo DV 重塑，gpu-next 默认 SDR 输出） | `vo=gpu`（无 DV 重塑，输出仍为 pq/dolbyvision） | 结论 |
| --- | --- | --- | --- |
| 20s（片头 20th Century Studios logo） | 画面整体绿色调（平均 RGB [39,48,20]），为影片对 Alien 3 风格片头的绿色演绎 | 画面整体橙红/品红偏色（平均 RGB [71,39,29]） | gpu-next 与影片风格一致；gpu 为未重塑错误颜色 |
| 300s（殖民星球日落剪影） | 日落金橙渐变自然（平均 RGB [41,34,19]） | 未单独采集同帧 | 色相/渐变自然，无明显紫色或绿色偏移 |
| 600s（殖民地工人行走） | 暖色灯光、灰褐服装与金属地面色调自然（平均 RGB [24,20,12]） | 整体紫红偏色（平均 RGB [47,26,39]），与生产 LibVLC 发紫现象一致 | 证明 gpu-next 的 P5 → SDR 重塑有效且 `vo=gpu` 可作反例对照 |

  - 颜色证据限制：没有外部 DV 认证播放器/相机采集的可信参考帧，无法完成规范级“与可信参考帧对比”；以上为 `vo=gpu` 反例对照 + 画面内容目视核验（未见肤色近景帧），因此颜色结论仅标注为“初步有效”，不宣称已达到认证级正确。
  - 性能实测（同一 4K P5 片源，`runSec` 轮询 `time-pos`/掉帧/音画同步，`dumpsys meminfo` 采样）：

| 路径 | 首帧耗时（LOADFILE→首帧） | 实际播放速度 | 掉帧 | 音画同步 / 内存 | 结论 |
| --- | --- | --- | --- | --- | --- |
| `vo=gpu-next, hwdec=no`（libplacebo 重塑） | 20.5–21.1s（含末尾 `moov` HTTP 探测约 18s） | 约 0.2x 实时（2.54s 媒体耗时 12.3s） | `frame-drop-count=39`（约 2.5s 内） | `avsync=7.98s`，音频欠载；PSS 644MB / Native Heap 433MB / GL mtrack 185MB | 颜色正确但远不能实时，不可用 |
| `vo=gpu, hwdec=no`（无重塑反例） | 18.4s | 约 0.11x 实时（2.46s 媒体耗时 22.2s） | `frame-drop-count=27` | `avsync=10.38s`，`demuxer-cache-duration=47.6s` | 不实时且颜色错误 |
| `vo=gpu, hwdec=mediacodec-copy` | 19.0s | 约 0.62x 实时（7.79s 媒体耗时 12.5s） | `frame-drop-count=131` | `avsync=2.75s` | 输出降为 1920x803 nv12 bt.709，丢失 4K/10bit/DV 且仍掉帧 |
| `vo=gpu-next, hwdec=mediacodec`（直出） | 21.1s（硬解启动失败后回退软解） | 约 0.2x 实时（2.54s 媒体耗时 12.3s） | `frame-drop-count=39` | `avsync=7.98s`，`hwdec-current=no` | 硬解不可用 |

- 任务 2.3 结论（G1 不通过，不接入第二内核）：
  - 决定：不引入 `MpvPlaceboEngine`、libmpv/libplacebo 或任何相关依赖；第 8 组保持关闭；生产继续使用 LibVLC 并对 DV P5 保持阻断与精确提示“当前设备无法正确显示此片源，请选择 SDR 或 HDR10 兼容版本”。
  - 未达成项：① `ak30a5` 上 4K P5 软件解码仅约 0.1–0.2x 实时、无法实时播放；② 本机硬件解码直出启动失败，`mediacodec-copy` 丢失 4K/10bit/DV；③ MDZ-18-AA（API 22）与 arm64/x86_64 ABI 未验证，官方预编译库仅支持 API 23+；④ 缺少规范要求的可信参考帧；⑤ 许可为 GPLv3 系，生产发布合规风险高。
  - 降级路径：DV P5 片源继续提示用户选择 SDR 或 HDR10 兼容版本（NAS/媒体库侧准备对应版本，不新增转码服务）；若未来更换具备可访问硬解纹理且可实时解码 4K P5 的设备，或产品接受 GPLv3 与体积/内存代价，再在新设备上重新执行 G1。
  - 取证产物：日志与截图位于 `build\g1\`（如 `log_gpu_hwdec_no.txt`、`log_gpunext_mc.txt`、`log_gpu_mc_copy.txt`、`log_gpu_mc_direct.txt`、`shots\gpunext_*.png` 与 `shots\gpu_*.png`），为中间验证产物，不进入发布包。

### 5.7 生产接入 mpv + libplacebo 第二内核（2026-12-22，门控例外；已移除）

> 后续处理（2026-12-22）：因杜比解码适配存在问题，已移除 mpv + libplacebo 第二内核、随包原生库与跨引擎切换代码，恢复 LibVLC 单内核解码逻辑，DV P5 恢复阻断与精确提示。以下内容为移除前的验证记录，仅作历史留档。

- 决策与范围：G1 结论仍为不通过（5.6 中性能、设备覆盖、可信参考帧、许可四项未达成）；产品明确指示“用测试的可行方案 推进”并选择“接入 mpv+libplacebo 第二内核”，据此按授权将 PoC 可行方案接入生产。目标是让支持设备上的 DV P5 颜色正确而不是发紫或阻断，**不承诺 4K P5 实时流畅播放**；不满足条件的设备保持 LibVLC 单内核与原 P5 阻断及精确文案。

- 决策与范围：G1 结论仍为不通过（5.6 中性能、设备覆盖、可信参考帧、许可四项未达成）；产品明确指示“用测试的可行方案 推进”并选择“接入 mpv+libplacebo 第二内核”，据此按授权将 PoC 可行方案接入生产。目标是让支持设备上的 DV P5 颜色正确而不是发紫或阻断，**不承诺 4K P5 实时流畅播放**；不满足条件的设备保持 LibVLC 单内核与原 P5 阻断及精确文案。
- 实现范围：
  - 能力判定：`MpvPlaceboSupport` 仅在 `API ≥ 23`、非 64 位、`SUPPORTED_ABIS` 含 `armeabi-v7a` 且 `nativeLibraryDir/libmpv.so` 存在时注入 `VerifiedEngineCapabilities(dvReconstructEngine = MPV_PLACEBO, dvReconstructProfiles = {P5})`；否则返回默认能力（P5 全模式阻断并显示“当前设备无法正确显示此片源，请选择 SDR 或 HDR10 兼容版本”）。异常按不可用处理，不崩溃。
  - 引擎：新增 `MpvPlaceboEngine`（`EngineId.MPV_PLACEBO`），使用会话内 libmpv 实例，隔离引擎线程串行 JNI 调用；`vo=gpu-next`、`gpu-context=android`、`opengl-es=yes`、`hwdec=no`、`ao=audiotrack,opensles`、禁用脚本/OSC/快捷键/自动保存进度；通过 `VideoOutputHost` 挂载 `SurfaceView`，支持 `load`/`play`/`pause`/`stop`/`seekTo`/`setSpeed`/音轨/字幕轨/外挂字幕/字幕延迟/`release`；运行信息上报引擎 `MPV_PLACEBO`、解码器“软件解码（FFmpeg libavcodec · H.265/HEVC）”与渲染后端“mpv + libplacebo（vo=gpu-next · GLES · 软件渲染）”。
  - 会话与跨引擎切换：`PlaybackSession` 按方案 `candidateEngine` 选择并复用/释放/重建引擎，保留切换前位置、暂停、音轨、字幕来源与偏移并尝试重匹配，Surface 自动重新挂载；跨引擎切换失败只回滚一次到原方案与原引擎，回滚也失败不循环重试。
  - APK 内置原生库：`app/src/main/jniLibs/armeabi-v7a/` 增加 mpv-android `2026-09-17` 发布版的 10 个未修改 `.so`（`libmpv`、`libplayer`、FFmpeg 7 个库、`libc++_shared`，约 29MB）；调试包由 79,716,766 字节增至 104,777,207 字节（+25,060,441）。`libc++_shared.so` 与 LibVLC 条目同名合并为单份打包，已做真机双引擎加载/播放核对。许可清单与 GPLv3 义务已补入 `docs/licenses.md`。
- 单测：全量 42 类 315 项通过（0 失败、0 错误、0 跳过）。新增 `MpvPlaceboSupportTest` 6 项（API<23、64 位、缺 `armeabi-v7a`、缺原生库、API 23/28 可用分支与常量）；`PlaybackSessionColorTest` 新增 3 项（P5 能力启用时创建 `MPV_PLACEBO`、从 mpv 切换普通片源释放旧引擎并创建 LibVLC、跨引擎失败只回滚一次并恢复原引擎/原方案/位置/覆盖设置）。原有 P5 阻断用例继续通过，确认默认能力未被改变。
- 真机验证（2026-12-22，`ak30a5`，Android 9 / API 28 / armeabi-v7a，2GB RAM，adb `192.168.31.89:5555`，安装 `app-debug.apk` 104,777,207 字节；以媒体 2275 启动，片源与 5.5 的媒体 3551 相同，`http://192.168.31.235:8200/MediaItems/646.mp4`，HEVC Main10 4K DV P5）：
  - 方案与引擎启动：logcat `color_plan` 记录 `DV_P5_RECONSTRUCT_TO_SDR target=SDR_BT709 candidate=MPV_PLACEBO`；mpv 引擎初始化成功，日志可见 `vo=gpu-next`、`gpu-context=android`、`opengl-es=yes`、`hwdec=no`，输出 `video-out-params/pixelformat=rgba`（SDR）；未出现 `mpv is already initialized` 或进程退出。
  - 颜色：首帧后截图显示室内暖色场景，肤色与金属暖光还原自然，未发紫；与 5.5 LibVLC 发紫、5.6 `vo=gpu` 反例一致。仍无可信外部参考帧，结论为“目视与反例对照初步有效”，不宣称认证级正确。
  - 性能：播放信息页“首帧耗时”25207 ms（含末尾 `moov` 探测与软件解码）；间隔 15 秒墙钟前后进度由 13:35 推进到 13:39（约 +4s 媒体，约 0.27x 实时），与 G1 的约 0.2x 一致，**4K P5 无法流畅实时播放**。当时播放信息页掉帧数显示 0，仅为该次采样值，不推断全程无掉帧。
  - 信息页：显示方案原因码 `OK_DV_P5_RECONSTRUCT`、处理方式 `DV_P5_RECONSTRUCT_TO_SDR → SDR/BT.709`、输出标记 `SDR/BT.709`、实际解码器“软件解码（FFmpeg libavcodec · H.265/HEVC）”、渲染后端“mpv + libplacebo（vo=gpu-next · GLES · 软件渲染）”、引擎 `MPV_PLACEBO`、回退原因“使用 DV 元数据重建颜色，未剥离元数据按 HDR10 处理”、首帧耗时 25207 ms、兼容版本“未发现”；控制栏显示当前时间与总时长（1:58:53）。
  - 操作：从信息页返回触发 Surface 解绑/重新挂载后，暂停/恢复正常，等待重绘后画面颜色仍正确；DPAD_RIGHT 跳转后进度约 14:42、画面正常；退出播放页无 FATAL/AndroidRuntime 异常。
  - LibVLC 回归：同一进程退出 P5 后加载普通 SDR 媒体，LibVLC 引擎正常创建并硬件解码播放（logcat 中 MediaCodec 活跃、输出 1280x720）；Android 硬件视频叠加层无法被 `screencap` 捕获，截图为黑不作为画面/颜色判定，也未发现 `libc++_shared` 合并导致加载或解码异常。
- 未达成项（不勾选对应验收，不伪造）：
  1. 4K P5 仅约 0.2–0.3x 实时、首帧约 25 秒，不满足流畅播放；1080p P5 与长时间播放性能未采样。
  2. 仅 `ak30a5` 一台真机；`MDZ-18-AA`（API 22）不在线且预编译库 `sdkVersion=23`，API 22 设备不启用第二内核、保持 P5 阻断；`arm64-v8a`/`x86_64` 未打包对应库，不启用第二内核。
  3. 仍缺可信参考帧、音画同步与内存长时间采样；生产播放信息页只采集首帧耗时与 mpv `frame-drop-count`，未接入内存/同步指标。
  4. GPLv3 许可条目与合规义务已写入 `docs/licenses.md`，但源码归档/随包要约与法务评估未完成，当前包仅用于内部验证，不得直接对外分发。
- 结论：第二内核已按授权接入并在单机上验证 DV P5 颜色正确、信息页与实际解码/渲染一致、基础控制与跨片源回归可用；但性能未达实时、设备/ABI 覆盖有限且 GPLv3 发布合规待办，限制与 5.6 一致。

## 6. 风险报告与待真机联调项

以下项目无法在本机构建环境中验证，保持任务清单未勾选：

| 风险项 | 现状 | 验证方式 / 替代方案 |
| --- | --- | --- |
| API 22（MDZ-18-AA / armeabi-v7a）安装启动 | 未实机验证 | 安装 `app-debug.apk`，核对合并 Manifest 权限与启动入口；`NetworkMonitor.isOnline` 已按 API 23 分支兼容 `activeNetworkInfo` |
| Android 17 / targetSdk 37 的 `ACCESS_LOCAL_NETWORK` | 已按 `Build.VERSION` 与权限声明分支实现，未在新系统实测 | 新设备拒绝授权后点击重试；当前 `targetSdk = 35` 需后续升级验证 |
| 真机硬解/软解切换、多音轨、内嵌字幕、连续切换两次外挂字幕 | 代码已实现，未实测 | 用真实 HTTP 视频逐项记录；失败时回退 LibVLC 3.6.x 或切换 Media3 |
| OpenSubtitles 真实查询/下载 | 客户端已实现并按简中（zh-cn/ze）过滤，未用真实 Key 联调 | 配置真实 Key 后抓包确认仅发送片名/年份/季集/语言，且结果只含简中与简中双语；无凭据时提示前往设置填写 Key |
| 两台真实 DLNA 服务端发现与 5 秒展示、网络切换重发现 | 单测覆盖解析与分页，未实测 | 双服务端 + Wi-Fi/以太网切换，日志确认组播锁释放 |
| DLNA 封面显示与影视站封面检索 | 已实现豆瓣、猫眼、爱奇艺、B 站（番剧/影视）与优酷并发检索，统一按片名/别名匹配强度、年份吻合度与多站同年份一致性评分，仅下载达标的 HTTPS 海报；已移除必应/百度等无校验搜索引擎兜底；单测覆盖检索词清洗、五站解析与评分；2026-12-21 宿主机实测五站搜索接口与四站海报直链（猫眼/爱奇艺/优酷/B 站均返回 JPEG/PNG，豆瓣 `subject_suggest` 当前返回空数组） | 无 `albumArtURI` 的影片实测封面准确且无关影片保留占位卡；断外网/无结果时确认保留占位背景且不崩溃；在目标盒子实测各站接口与图片可达性 |
| 扫描进行中从媒体源立即播放 | 媒体源浏览页已实现（实时 Browse + 写入索引后播放），未实测 | 大目录扫描期间进入媒体源选择视频验证 |
| 真机播放 30 分钟、弱网、断外网重开缓存字幕 | 逻辑已实现，未实测 | 按验收场景表逐项记录 |
| 真机快进/快退、进度条拖拽与跳转后退出续播 | 已修复进度条刻度（SeekBar `android:max=1000`）与异步 seek 旧位置污染，并实现长按左右键逐级加速（×2→×4→×8→×16，松开单次提交）与续播“按左，从头播放”5 秒提示；单测覆盖加速策略、刻度换算与跳转跟踪；未实测真机与 DLNA 服务端 seek 延迟 | 分别测试：播放中连续点按/长按加速快进快退、松开只跳转一次、拖动进度条、暂停时跳转、跳转后立即退出再续播、续播 5 秒内按左从头且过期后恢复快退；弱网下确认 5 秒超时后显示真实位置 |
| 新设备 16KB 页大小兼容 | 未验证 | 在 16KB page size 设备安装运行，检查 `libvlc.so` 与第二内核 `.so` |
| 第二内核（mpv+libplacebo）4K DV P5 性能 | 已接入并在 ak30a5 单机验证颜色正确，但仅约 0.2–0.3x 实时、首帧约 25s，无法流畅播放；仅支持 API ≥ 23 的 32 位 `armeabi-v7a` 设备 | 仅用于颜色重建；更流畅方案仍需硬解纹理可用且可实时解码的设备，或 NAS 侧准备 SDR/HDR10 兼容版本；其他设备保持 P5 阻断 |
| 第二内核 GPLv3 合规 | 原生库随 APK 分发，许可表与义务已写入 `docs/licenses.md`；源码归档/发布合规与法务评估未完成 | 对外发布前完成 GPLv3 源码提供/许可文本/法务确认，或在发布包移除第二内核原生库回退单内核 |

## 7. 分设备兼容性矩阵（任务 8.2）

当前仅在 ak30a5（Android 9 / API 28 / armeabi-v7a）上完成 DV P5 阻断验证（5.5）与第二内核生产接入颜色/操作单机核验（5.7）；第二内核仅在 API ≥ 23 的 32 位 `armeabi-v7a` 且带 `libmpv.so` 的设备启用，以下设备中 MDZ-18-AA（API 22）与模拟器/新 TV（arm64-v8a）不会启用第二内核、P5 保持阻断。其余格式/设备组合均未测，标注为「待测」，后续实测后回填：

| 设备 / 环境 | 封装格式 | 视频编码 | 硬解 / 软解 | 音频 | 字幕（内嵌/外挂） | 跳转 | 结论 |
| --- | --- | --- | --- | --- | --- | --- | --- |
| MDZ-18-AA（Android 5.1 / API 22 / armeabi-v7a） | 待测 | 待测 | 待测 | 待测 | 待测 | 待测 | 待测 |
| 新 Android TV 设备（arm64-v8a / API 35+） | 待测 | 待测 | 待测 | 待测 | 待测 | 待测 | 待测 |
| 模拟器（arm64-v8a，无硬件解码） | 待测 | 待测 | 待测 | 待测 | 待测 | 待测 | 待测 |

## 8. 已知限制

- 压缩包内多个候选先按季集与语言筛选，仍不唯一时弹窗由用户选择（复用已下载内容，不重复请求网络）。
- 编码识别未提供低置信度手动切换入口；GB18030 与 Big5 使用常用字命中率启发式区分。
- 内嵌字幕轨选择不持久化；仅持久化下载字幕绑定、偏移与关闭状态。
- 429 响应优先读取数字型 `Retry-After`，HTTP 日期格式按通用提示处理。
- 未实现 SMB、刮削、转码、AI 字幕，不作为 DMR 被投屏。
- 视频格式自适应当前为双内核：LibVLC 为默认/主播放引擎；仅在 API ≥ 23、32 位 `armeabi-v7a` 且随包存在 `libmpv.so` 的设备上，对 DV P5 使用 mpv+libplacebo 软件解码重建为 SDR/BT.709。P5 在其他设备（如 API 22、64 位 ABI）仍保持阻断并显示精确文案；P7 及其他不支持路径仍阻断；P8 系列按 HDR10/HLG 兼容基础层处理仍需真机验证；兼容版本只筛选已有资源，不自动转码或生成新版本。
- 2026-12-22 G1 验证未通过（4K 软件解码仅约 0.1–0.2x 实时、硬解不满足、缺 API 22 设备与可信参考帧、GPLv3 风险），经产品授权按门控例外接入 PoC 可行方案，详见 5.6、5.7。接入后生产路径实测 4K P5 首帧约 25 秒、约 0.27x 实时，颜色正确但无法流畅播放；仅一台 `ak30a5` 真机验证，测试包约 104.8MB 含约 29MB `armeabi-v7a` 原生库，GPLv3 发布合规待完成。
- 播放信息页的“实际解码器”“渲染后端”仅反映引擎上报的粗粒度标签；LibVLC 当前掉帧数为未知，首帧耗时依据状态回调估算。
