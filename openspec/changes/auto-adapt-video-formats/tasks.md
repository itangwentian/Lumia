# Tasks

## 1. 基线复现与现有内核验证（G0）

- [x] 1.1 检查并记录当前播放内核版本、视频输出视图、硬解设置、字幕绘制方式与既有功能基线，确认普通 SDR 播放路径可作为回归参照；验证方式：形成当前实现说明并确认现有单测通过（见 `docs/test-report.md` 4.1 节；39 类 294 项单测通过；真机 SDR 回归未执行，见 10.3）
- [ ] 1.2 准备覆盖 SDR（H.264/HEVC）、HDR10、HDR10+、HLG、DV P5/P7/P8.1/P8.4 与元数据缺失/冲突的样片集，记录代表性时间点并用 `ffprobe -v error -select_streams v:0 -show_streams -of json` 采集编码、位深、像素格式、原色、矩阵、传递函数、范围、DV Profile、基础层兼容标记与 RPU/增强层信息；验证方式：样片信息表完整且无法获得的字段标为未知（未执行：本环境无真实样片与 ffprobe，`docs/test-report.md` 5.2 样片表全部标为“待采集”）
- [ ] 1.3 对比同一问题片源的本地播放与 DLNA 播放，记录服务器是否转码、改变编码或丢失元数据；验证方式：在两类真机上完成对比并记录结论（未执行：无真机）
- [ ] 1.4 在小米盒子 MDZ-18-AA（Android 5.1 / API 22）与较新 Android TV 上用当前构建验证 LibVLC 3.7.8 的 P5 → SDR、HDR10 → SDR 与普通 SDR 实际输出，对比硬解/软解及可信参考播放器同帧，分别记录安装兼容性、解码能力、色彩转换能力与实时性能；验证方式：真机记录表含参考帧对比结论，明确 LibVLC 是否可正确完成各路径，而非仅记录选项名称（未执行：无真机）
- [ ] 1.5 依据 G0 结果登记“已验证的 LibVLC 色彩能力表”并判定是否需要启动第二内核准入（G1）；验证方式：决策器能力表与基线记录一致，若 LibVLC 未通过 P5 则明确触发第 2 组任务（未执行：依赖 1.3/1.4 真机结果；当前 `VerifiedEngineCapabilities` 未经真机确认）

## 2. 第二内核准入验证（G1，仅当 G0 未通过 P5 时执行）

- [x] 2.1 构建不接入生产界面的最小播放样例，评估 libmpv + libplacebo 与 FFmpeg + libplacebo 的构建选项、DV 元数据传递、硬解纹理可访问性、GPU 后端、ABI（armeabi-v7a/arm64-v8a/x86_64）、最低系统版本（API 22）与许可；验证方式：产出评估记录，逐项给出可行/不可行及依据（2026-12-22 完成：以 mpv-android 2026-09-17 官方 armeabi-v7a 预编译库在独立工程 `build\g1\poc-mpv` 搭建最小样例（未接入生产工程）；评估记录见 `docs/test-report.md` 5.6：libmpv+libplacebo 可在 GLES 上完成 `pl_shader_dovi_reshape`，软件解码可传 `dolbyvision` 元数据；本机硬解直出启动失败、`mediacodec-copy` 丢失 4K/10bit/DV；仅验证 armeabi-v7a，官方预编译库最低 API 23，API 22 需自编且未验证；FFmpeg 以 gpl/version3 构建，发布需 GPLv3 合规或另行许可；FFmpeg+libplacebo 无额外收益）
- [ ] 2.2 在两类真机上用 P5 等样片运行最小样例，与可信参考帧对比颜色并测量基本性能；验证方式：记录颜色是否正确、是否可实时流畅播放及设备差异（部分执行，未勾选：仅 `ak30a5`（Android 9 / API 28）用真实 DV P5 片源完成验证；小米盒子 MDZ-18-AA（API 22）不在线未测；无可信参考帧，仅以 `vo=gpu` 无重塑紫红画面作反例对照并目视核对，`vo=gpu-next` 色调自然、20s 片头绿色符合影片风格；性能：`gpu-next,hwdec=no` 首帧约 20.5–21.1s、约 0.2x 实时（2.54s 媒体耗时 12.3s，掉帧 39，avsync 7.98s，PSS 644MB），`gpu,hwdec=no` 约 0.11x 实时且画面偏紫红，`mediacodec-copy` 输出 1920x803 nv12 bt.709 丢失 DV 且约 0.62x/掉帧 131，`mediacodec` 直出启动失败；颜色初步有效但不可实时播放，详见 `docs/test-report.md` 5.6）
- [x] 2.3 汇总 G1 结论并做出接入/不接入决定；验证方式：结论记录明确；若通过则第 8 组成为必需条件，若不通过则不引入依赖并在交付文档记录未达成项与降级路径（2026-12-22 记录：按 G1 门控结论为不通过，原决定不接入第二内核；同上日产品明确指示“用测试的可行方案 推进”并选择“接入 mpv+libplacebo 第二内核”，据此将第 8 组作为门控例外推进，仅对 API ≥ 23 的 32 位 `armeabi-v7a` 设备启用，未达成项保留记录，见 `docs/test-report.md` 5.6、5.7）

## 3. 元数据探测与格式分类

- [x] 3.1 为 `LanHttpClient` 增加受限 Range 读取能力（保持局域网策略、逐跳重定向校验、总字节与超时上限，对非 206 响应快速失败）；验证方式：新增单测覆盖请求范围、超限、重定向、非局域网拒绝与超时/异常路径（`LanHttpClientRangeTest` 7 项通过）
- [x] 3.2 定义 `VideoFormatInfo`、未知字段、冲突列表、探测来源与文件名线索分离的数据模型；验证方式：单测确认缺失字段保持未知、线索不写入格式字段（`VideoFormatProbeTest` 覆盖）
- [x] 3.3 实现 MP4/MOV 封装解析（`moov`/`trak`/`stsd` 采样条目、`hvcC`/`av1C`/`colr`/`dvcC`/`dvvC`、增强层轨线索）；验证方式：字节夹具单测覆盖 SDR、HDR10、HLG、P5、P7、P8.1、P8.4、字段缺失与冲突（`VideoFormatProbeTest` 覆盖；2026-12-21 按真实 P5 片源改为流式按 box 头跳读，支持末尾超大 `moov` 与 64 位 `mdat`，新增回归夹具与 <64KB 读取量断言，真机验证见 `docs/test-report.md` 5.5）
- [x] 3.4 实现 MKV EBML 解析（Tracks/TrackEntry/Video/Colour/CodecPrivate/BlockAdditionMapping）与限定预算的码流 RPU/增强层扫描；验证方式：字节夹具单测覆盖各格式及预算内无法确定时返回未知（`VideoFormatProbeTest` 覆盖；2026-12-21 修复 `BlockAdditionMapping` 位于 `TrackEntry` 直接子元素时漏读的问题并补充回归单测）
- [x] 3.5 实现格式分类器，按规范表分类并拒绝仅凭文件名判定；验证方式：单测覆盖 `DV`/`HEVC Main10` 文件名但元数据缺失或为 SDR 时不得判为 DV/P5（`VideoFormatProbeTest` 覆盖）
- [x] 3.6 在会话起播前接入有界探测、超时/失败安全处理与内存缓存，确保不阻塞起播；验证方式：单测覆盖超时、失败、缓存命中与元数据冲突，普通 SDR 起播行为与基线一致（`VideoFormatProbeTest` 与 `PlaybackSessionColorTest` 探测异常安全起播覆盖；真机 SDR 回归见 10.3 未执行）

## 4. 设备能力与独立决策函数

- [x] 4.1 实现 `DeviceCapabilitiesDetector` 与 `DeviceColorCapabilities`，版本保护查询显示 HDR 能力与硬件解码能力，API 22 返回未知且不崩溃，区分 HEVC 解码与 DV 正确显示；验证方式：注入假查询结果的单测覆盖 API 22 未知、仅解码支持、原生完整支持（`ColorPathResolverTest` 覆盖）
- [x] 4.2 实现纯函数 `ColorPathResolver`，覆盖 SDR、HDR10、HDR10+、HLG、DV P5/P7/P8.1/P8.4、未知/冲突在自动/原生/强制 SDR/HDR10 兼容/DV 兼容模式下的目标输出、处理方式、候选引擎与原因，且 P5 不生成剥离元数据按 HDR10 的候选；验证方式：表驱动单测逐分支断言，含输出/处理方式/引擎/原因与禁用原因（`ColorPathResolverTest` 25 项通过）
- [x] 4.3 实现全局模式、单片模式与能力未知/覆盖失效时的回退逻辑；验证方式：单测覆盖 P5 下 HDR10 兼容禁用、链路不支持时原生禁用、无已验证 DV 路径时解释原因及覆盖回退自动（`ColorPathResolverTest` 与 `PlaybackSessionColorTest` 覆盖）

## 5. 引擎抽象与 LibVLC 方案接入

- [ ] 5.1 将 `PlayerEngine.load` 扩展为接收 `PlaybackRequest`/`PlaybackPlan`，以引擎无关的 `VideoOutputHost` 替代 `VLCVideoLayout` 直接暴露；验证方式：更新 `PlayerEngine`、`LibVlcEngine`、`PlayerActivity` 与测试 FakeEngine 后编译通过，普通 SDR 播放/小窗/全屏回归通过（代码已完成并编译通过、既有单测通过；真机普通 SDR 播放/小窗/全屏回归未执行，故保持未勾选）
- [x] 5.2 将 `LibVlcEngine` 改为按每次加载应用解码与色彩策略，移除粘性 `hardwareDecoder` 状态，硬解失败时沿用当前色彩方案软解重载一次并记录回退原因；验证方式：单测验证请求映射、单次回退与不影响后续影片策略（`LibVlcLoadPolicyTest` 4 项通过）
- [ ] 5.3 实现单一 HDR → SDR 映射与输出标记策略，并在 G0/G1 已验证的选项集合内映射 LibVLC 方案；验证方式：播放信息与真机测试确认应用输出 SDR 时无系统二次转换、原生输出保持标记（未执行：G0 未完成，`applyPlanMapping` 为空实现、未拼接未验证滤镜；输出标记传递与系统二次映射需真机核对）
- [ ] 5.4 验证并保证字幕、菜单、播放信息与进度条在视频色彩管线之外独立合成；验证方式：用测试字幕与白色控件在 HDR/DV → SDR 播放中检查无偏色/亮度变化，若受影响则改为后置 OSD/应用叠加层并回归字幕功能（未执行：菜单/播放信息/色彩面板/进度条为 Android 独立视图，但字幕当前仍由 LibVLC SPU 在视频表面渲染，待真机 HDR→SDR 核验）

## 6. 播放状态恢复、切换与回滚

- [x] 6.1 定义并实现切换前状态快照（媒体 ID、位置、暂停状态、音轨语言、字幕来源、缓存路径、偏移、可跳转标志、当前方案与引擎）；验证方式：单测覆盖快照采集与字段完整性（`PlaybackSessionColorTest` 覆盖）
- [x] 6.2 实现跨内核轨道重匹配（音轨语言/名称/序号，字幕来源/语言/名称/序号，外挂字幕重新挂载并恢复偏移与缓存路径），禁止复用旧 track id；验证方式：单测模拟新旧引擎不同轨道编号，确认按描述匹配（`TrackRematcherTest` 与 `PlaybackSessionColorTest` 覆盖）
- [x] 6.3 实现切换编排：新方案加载、位置与暂停恢复、不可跳转 DLNA 流切换前提示、失败回滚一次、禁止无限重试与过期回调取消；验证方式：单测覆盖成功恢复、不可跳转确认/取消、新引擎加载失败回滚、回滚也失败进入错误流程且无循环（`PlaybackSessionColorTest` 覆盖）
- [x] 6.4 将探测、决策、能力表与方案切换接入 `PlaybackSession`/`AppPlaybackDependencies`，发布诊断与回退原因状态；验证方式：扩展 `PlaybackSessionTest` 覆盖起播方案选择、运行期方案切换、硬解回退与 SDR 回归（`PlaybackSessionColorTest` 15 项与既有 `PlaybackSessionTest` 通过；含跨引擎选择、释放与失败回滚一次）

## 7. 模式持久化与电视端交互

- [ ] 7.1 在 `AppSettings` 增加全局默认色彩输出，新增按 `mediaId` 保存的单片覆盖与恢复自动；验证方式：单测覆盖默认自动、设置全局默认、单片覆盖优先、恢复自动及重启后保留（默认自动、全局默认、单片覆盖优先、恢复自动已由 `PlaybackSessionColorTest` 覆盖；SharedPreferences 重启后保留未做仪器测试，故保持未勾选）
- [ ] 7.2 在 `PlayerActivity` 控制栏实现「画面 → 色彩输出」面板，支持五向遥控器焦点/确认/返回，列出自动（默认）、原生输出、强制 SDR、HDR10 兼容模式、杜比视界兼容模式与恢复自动，不可用项解释原因，切换后短暂显示实际生效路径（如“杜比视界 P5 → SDR”）；验证方式：在 WSA/模拟器用遥控器键完成全部操作并截图或记录验证（代码已实现并通过编译/lint；本环境无 WSA/模拟器，未做遥控器实际操作，故保持未勾选）
- [x] 7.3 在 `SettingsActivity` 加入全局默认色彩输出设置并在播放面板展示当前覆盖/全局来源；验证方式：设置后播放未覆盖影片生效，界面文案与 `docs/user-guide.md` 更新一致（全局默认回落由 `PlaybackSessionColorTest` 覆盖、面板来源展示与 `docs/user-guide.md` 第 6 节一致；设备上设置页 UI 实操未做，见 7.2/10.2）
- [ ] 7.4 新增「播放信息」页，展示输入格式、实际解码器、渲染后端、输出模式、回退原因与掉帧数；验证方式：WSA/模拟器打开页面核对字段，未知信息显示“未知”（格式化逻辑由 `PlaybackDiagnosticsFormatterTest` 覆盖并显示“未知”；WSA/模拟器页面核对未执行，故保持未勾选）
- [x] 7.5 实现 `PlaybackLogSanitizer` 并清理本次触及路径的日志，排除完整媒体 URL、认证信息和字幕密钥；验证方式：单测断言含 token/凭据/密钥的输入被脱敏，日志抽查无敏感项（`PlaybackLogSanitizerTest` 通过，应用源码日志仅 `AppPlaybackDependencies` 两处且已脱敏）

## 8. 第二内核接入（原仅当第 2 组结论为通过；2026-12-22 经产品授权按门控例外接入，见 `docs/test-report.md` 5.7）

- [ ] 8.1 实现通过 G1 的 `MpvPlaceboEngine`（或 FFmpeg + libplacebo 路径）所需依赖、ABI/最低系统配置、许可声明与 `PlayerEngine`/`VideoOutputHost` 适配，确保 DV 元数据传递与 P5 颜色重建；验证方式：在两类真机用样片验证颜色正确，构建仅包含已验证 ABI 且许可声明齐全（部分完成，保留未勾选：`MpvPlaceboEngine`、`MpvPlaceboSupport`、`VideoOutputHost` 挂载与会话跨引擎切换/回滚已实现；仅随包 `armeabi-v7a` 的 10 个预编译原生库（约 29MB），API ≥ 23 且 32 位 `armeabi-v7a` 且存在 `libmpv.so` 时声明 P5 重建能力，其余设备保持默认阻断；2026-12-22 在 `ak30a5` 真机用真实 DV P5 片源验证画面颜色正确、不发紫、信息页实际解码/渲染/输出标记一致（详见 `docs/test-report.md` 5.7）；未达成：仅一台真机、无第二类真机验证、无可信参考帧、4K P5 约 0.2–0.3x 实时/首帧约 25s 无法流畅播放、GPLv3 源码归档与发布合规/法务评估未完成；许可声明已补入 `docs/licenses.md`）
- [x] 8.2 在 `EngineFactory` 与决策能力表中登记第二内核候选，未通过 ABI/设备条件时返回不可用原因并走降级提示；验证方式：单测覆盖候选引擎选择、不可用回退与回滚到原引擎（已完成：`MpvPlaceboSupportTest` 6 项覆盖 API<23、64 位、缺 `armeabi-v7a`、缺原生库不可用及 API 23/28 可用；`PlaybackSessionColorTest` 15 项覆盖 P5 能力启用时选择 `MPV_PLACEBO`、mpv→LibVLC 跨引擎释放重建、跨引擎失败只回滚一次并恢复原引擎/原方案/位置/覆盖；原有 P5 阻断用例继续通过验证不可用时走精确文案降级；2026-12-22 全量 42 类 315 项通过）
- [ ] 8.3 采集首帧时间、掉帧、内存与音画同步并接入「播放信息」页与诊断状态；验证方式：播放信息展示实际数值，不可得指标标记未知，方法说明写入交付文档（部分完成，保留未勾选：已采集并展示首帧耗时（`ak30a5` 实测 25207 ms）与 mpv `frame-drop-count` 掉帧数，总帧数/内存/音画同步未采集且内存与音画同步未接入诊断，不伪造；实测中信息页当时掉帧数显示 0；方法说明见 `docs/test-report.md` 5.7）

## 9. 性能、兼容版本与降级提示

- [ ] 9.1 实现服务端已有兼容资源选择（仅从现有 DLNA 资源中挑选 SDR/HDR10 兼容版本，不新建转码任务）；验证方式：单测覆盖存在/不存在兼容资源的选择与回退，真机验证优先播放已有版本（`CompatibleVariantSelectorTest` 与 `PlaybackSessionColorTest` 兼容版本切换已通过；真机“优先播放已有版本”验证未执行，故保持未勾选）
- [x] 9.2 当本机无法正确显示或实时播放时展示精确提示“当前设备无法正确显示此片源，请选择 SDR 或 HDR10 兼容版本”，并保持手动选择与播放信息可用；验证方式：单测覆盖提示条件，模拟器/真机核对文案且不崩溃、不静默输出错误颜色（提示条件与精确文案由 `ColorPathResolverTest`/`PlaybackSessionColorTest` 覆盖；2026-12-21 在真机 ak30a5 Android 9 上用真实 DV P5 片源核对：显示精确文案且不发紫播放，色彩面板“当前生效：杜比视界 P5 → 不可用”与播放信息页均可用，详见 `docs/test-report.md` 5.5）
- [ ] 9.3 在两类真机分别对 1080p 与 4K 连续播放 10 分钟，记录源帧率、掉帧比例、峰值内存与音画同步情况；验证方式：性能记录表按设备/分辨率/片源填写，区分“颜色正确”与“能实时流畅播放”（未执行：无真机）
- [x] 9.4 整理 NAS 转码建议并确认首版未新增转码服务、未修改服务端行为；验证方式：交付文档含独立建议章节，代码/依赖检查无转码服务（`docs/test-report.md` 5.4 节，未新增任何第三方依赖或服务端组件）

## 10. 验收与交付

- [x] 10.1 运行完整单元测试套件（决策全分支、探测解析、分类、状态恢复/回滚、脱敏、会话与既有测试）并确认全部通过；验证方式：执行 `gradlew test` 成功，无回归失败（`testDebugUnitTest` 当前 42 类 315 项通过，0 失败 0 错误 0 跳过；含第二内核可用性 6 项与会话跨引擎 3 项，见 `docs/test-report.md` 5.7）
- [ ] 10.2 构建可安装 APK 并在两类真机（或按实际兼容性记录）与 WSA 验证安装/启动；验证方式：产出 APK，记录各设备安装兼容性与启动结果（APK 已产出 `app/build/outputs/apk/debug/app-debug.apk`，104,777,207 字节，含 mpv 第二内核原生产物；2026-12-21 在 ak30a5 验证 DV P5 阻断，2026-12-22 在 ak30a5 验证第二内核 P5 重建颜色、控制/信息页/退出与 LibVLC 回归，详见 `docs/test-report.md` 5.5、5.7；API 22 盒子与 WSA 尚未安装启动，故保持未勾选）
- [ ] 10.3 在两类真机执行规范验收矩阵：P5 → SDR（肤色、中性灰、暗部、高光对比可信参考帧）、P7/P8.1/P8.4 路径与日志一致、HDR10/HDR10+/HLG 传递函数、SDR 回归（H.264/HEVC 及 DV 切回 SDR 无残留）、控件与字幕（暂停、跳转、音轨、内嵌字幕、在线字幕下载、延迟、续播）、模式切换（位置、暂停、回滚）、异常路径（元数据缺失、设备不支持、硬解失败、服务器不可跳转不崩溃/不循环重启）；验证方式：结果表逐项标注通过/失败/未测（未执行：无真机，结果表全部标为未测）
- [x] 10.4 汇总样片信息表、真机结果表、性能数据、旧盒子瓶颈（如有）、已验证替代路径与未达成项，分别给出“颜色正确”和“能实时流畅播放”结论，不宣称未验证的全面兼容；验证方式：更新 `docs/test-report.md` 与 `docs/user-guide.md` 并与实测记录一致（已更新：5.2 样片表、5.3 分设备表、5.4 未达成项与 NAS 建议；未测项均标“未测”，不宣称未验证兼容性）
