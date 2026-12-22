# Proposal

## Why

家庭局域网里已有 NAS 或电脑开启 DLNA/UPnP 媒体服务器，但电视端缺少一个只做播放、不依赖账号与转码的原生客户端：用户要拿着五向遥控器，从影片墙直接选片播放，并在几秒内为陌生片源找到可用的中文字幕。首版必须先在老旧 Android 盒子（小米盒子 MDZ-18-AA / Android 5.1 / API 22）上把真实 DLNA 播放、内嵌字幕和在线字幕搜索跑通，再补齐首页视觉，避免在视觉打磨上消耗掉兼容性验证的时间。

## What Changes

- 新建 Android TV 应用（Kotlin 原生，单 Activity，XML Views + RecyclerView + ViewModel + 协程，SQLite 索引），实现 DLNA 播放客户端（DMP），保留 `armeabi-v7a` 与 `arm64-v8a`，优先兼容 API 22。
- 新增 SSDP 自动发现、设备描述解析、SOAP Browse 分页索引、DIDL-Lite 解析、多资源择优与按需元数据刷新。
- 新增电视端首页瀑布流：顶栏状态区与遥控器选项键菜单（媒体源、重新扫描、设置）、继续观看、按目录分组的全部影片、媒体源原始目录浏览，配套遥控器焦点放大与焦点保持。
- 新增基于 LibVLC 的全屏播放：遥控器操作映射、控制栏、音轨切换、断点续播、seekable 探测与硬解失败软解重试。
- 新增在线字幕闭环（最高优先级）：文件名解析、模糊搜索与相似度排序、OpenSubtitles.com REST 适配、下载解压与编码兜底、动态挂载切换、±0.5 s 校时、私有缓存与选择恢复。
- 新增兼容性与发布交付：依赖版本锁定与 Manifest 合并检查、硬/软解与格式实测矩阵、第三方许可与 16 KB 页验证、`assembleDebug` / `testDebugUnitTest` / `lintDebug` 实测记录。

不在本 change 范围（明确排除）：手机投屏接收（DMR）、SMB、账号同步、在线影视库刮削、服务端转码、AI 字幕生成；不自建 DLNA 媒体服务器；不承诺老盒子流畅播放 4K、杜比视界或全部音频格式；不依赖网页抓取字幕。

## Capabilities

### New Capabilities

- `dlna-discovery`: SSDP M-SEARCH 发现、设备描述读取与 UDN 去重、ContentDirectory 定位、手动输入描述 URL、网络切换与权限拒绝后的恢复路径。
- `media-library`: SOAP Browse 分页与终止判定、DIDL-Lite 解析与转义处理、按 UDN + ObjectID 去重和防环、缓存优先刷新、多资源择优、观看历史与索引失效清理。
- `tv-home-ui`: 瀑布流首页分区与分页追加、遥控器焦点行为与焦点/滚动位置恢复、海报与占位卡、无设备与扫描失败态、媒体源原始目录浏览。
- `video-playback`: LibVLC 播放与全屏控件、遥控器与媒体键映射、进度保存与续播规则、seekable 判定、硬解优先与一次软解重试、音轨与内嵌字幕轨道事件。
- `subtitle-search`: 文件名解析与查询字段生成、语言/年份/季集筛选、三级查询降级策略、本地相似度评分排序、结果展示与分页、SubtitleProvider 适配与错误/配额处理。
- `subtitle-playback`: 下载与解压安全校验、编码检测与 UTF-8 输出、会话内动态挂载与失败回滚、字幕偏移校时、按影片与内容 ID 的选择恢复、LRU 缓存与离线可用。
- `platform-compatibility`: 最低 API 与 ABI 约束、依赖版本锁定与 Manifest/原生库检查、播放器兼容性矩阵记录方式、第三方分发许可与 16 KB 页验证、构建与测试命令的实际结果留痕。

### Modified Capabilities

无（项目此前没有既有 spec）。

## Impact

- 代码：全新 `app` 模块，按职责分包为 `discovery`/`dlna`、`library`/`data`、`playback`、`subtitle`、`ui`；新增 SQLite 表（设备、媒体、观看、字幕绑定）及迁移测试。
- 依赖：LibVLC Android 稳定版（需核对所选版本的 `addSlave`、字幕轨枚举、`setSpuDelay` 接口与时间单位）、AndroidX RecyclerView/ViewModel/Lifecycle、协程、网络与 XML 解析库，全部锁定版本并核对 `minSdk` 不被覆盖。
- 平台与权限：`INTERNET`、`ACCESS_NETWORK_STATE`、`ACCESS_WIFI_STATE`、`CHANGE_WIFI_MULTICAST_STATE`，Android 17 / targetSdk 37 及以上需 `ACCESS_LOCAL_NETWORK`；局域网明文 HTTP 仅放行已确认的内网资源，字幕服务强制 HTTPS。
- 外部服务：OpenSubtitles.com REST API（`GET /subtitles` 搜索、`POST /download` 按文件级 `file_id` 下载），需注册应用并读取服务端实际配额；提供可替换 provider 接口与本地测试服务配置入口。
- 交付物：源码、Gradle Wrapper、debug APK、构建安装说明、字幕服务配置示例、第三方许可清单、测试报告与已知限制。
- 风险：API 22 上的 LibVLC 兼容性、Android 17 本地网络权限、OpenSubtitles 凭据与配额、无 Range 服务端的跳转限制，均需在 risk 阶段先验证。
