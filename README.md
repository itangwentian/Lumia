# CineNest · 影巢

> 面向客厅的 Android TV 局域网影音播放器：自动发现 DLNA 媒体库，提供海报墙、断点续播、边看边逛的小窗播放，以及在线字幕搜索。

[![Platform](https://img.shields.io/badge/Android-5.1%2B-3DDC84?logo=android&logoColor=white)](https://developer.android.com/)
[![Kotlin](https://img.shields.io/badge/Kotlin-2.1-7F52FF?logo=kotlin&logoColor=white)](https://kotlinlang.org/)
[![Player](https://img.shields.io/badge/Player-LibVLC%203.7.8-FF8800)](https://www.videolan.org/vlc/libvlc.html)
[![License](https://img.shields.io/badge/License-MIT-blue.svg)](LICENSE)

CineNest（应用内显示名「CineNest · 影巢」）是一个为 Android TV 与电视盒子打造的 DLNA/DMP 播放客户端。无需账号、无需云端、无需转码：连接家里的 NAS 或电脑媒体服务器后，应用会自动发现并索引影片，以海报墙呈现，支持影视介绍页与观众影评、LibVLC 全屏播放、多音轨与字幕轨道、断点续播，以及基于片名与季集的在线字幕模糊搜索。

**边看边逛的小窗播放**是它最顺手的设计之一：全屏播放时按返回键，影片立刻收进右下角 16:9 小窗继续播放，不中断、不重载，你可以同时回到首页翻海报墙、浏览媒体源目录或调整设置；小窗不抢焦点、不拦截遥控器按键，再次打开同一影片即可无缝回到全屏。全流程只需普通五向遥控器即可操作。

![CineNest 首页海报墙](docs/images/home-ui.png)

## 特性

### 小窗播放

- 全屏播放按返回键即切换为右下角 16:9 小窗并收起播放页，视频继续播放，不释放解码器、不重新加载媒体，只重新挂载视频输出。
- 小窗不可聚焦、不消费按键，浏览首页海报墙、媒体源目录、详情页与设置时互不干扰；再次打开同一影片，保持当前进度无缝回到全屏。
- 小窗内暂停或应用退到后台时保存进度并释放解码与视频输出资源，回到前台不自动恢复小窗。

### 局域网发现与索引

- 通过 SSDP（`239.255.255.250:1900`）自动发现局域网内 DLNA MediaServer，支持多台服务器切换与手动输入设备描述 URL。
- SOAP Browse 分页遍历 `ContentDirectory`，解析 DIDL-Lite，先展示缓存再后台增量扫描，SQLite 保存设备、媒体、观看进度与字幕绑定。
- 无需等待索引完成即可从「媒体源」按设备 → 文件夹 → 视频直接浏览与播放。
- 局域网内无外网时仍可浏览和播放；明文 HTTP 仅放行私有网段、回环与链路本地地址，XML 解析禁用 DOCTYPE 与外部实体。

### 海报墙与遥控器体验

- 首页为单个纵向 `RecyclerView`（6 列 2:3 海报），顶部展示「继续观看」，其后按影片所在目录分组，标题显示完整目录路径（各级目录名以 `" - "` 拼接），视频数不超过 4 个的小目录自动逐级向上合并。
- 优先加载 DLNA 提供的 `albumArtURI`；缺失时按清洗后的片名与年份检索豆瓣、猫眼、爱奇艺、B 站、优酷等站点封面，多站评分后仅下载达标的 HTTPS 海报，失败则显示带片名、年份、分辨率的本地占位卡。
- 元数据与封面缓存持久化：抓取失败不会删除或覆盖已有资料，重新扫描媒体库或手动更新也不清空已抓取成果；同一影片连续 50 次未匹配才回收缓存，任一来源匹配成功立即归零计数。
- 「ADULT」目录（忽略大小写与首尾空白）及其所有子目录默认隐藏，在列表底部快速连按 8 次下键提示“继续按开启”后再连按 4 次解锁；其中影片的海报墙、媒体源、详情页、播放页顶栏与播放列表均只显示原始文件名，不解析中文名、不采用网络元数据标题。
- 全部操作可由普通五向遥控器完成：焦点放大与亮色描边、网格保持列号、刷新时保留焦点、返回首页恢复滚动位置。
- 提供 TV 横幅、Leanback 启动入口与标准 Android 启动器入口。

### 影视介绍页与影评

![CineNest 影视介绍页](docs/images/detail.png)

- 自动匹配 TMDB 与豆瓣元数据（支持别名扩展、重音等价、分部后缀兼容与近似错别字匹配），介绍页展示背景大图、原名、评分、年份、时长、类型、主演与简介；评分保留原平台，不跨平台平均。
- 抓取到封面、简介等资料的影片点击后先进入介绍页，按确认键播放或继续播放；可在设置中关闭「显示影视介绍页」改为点击直接播放。
- 介绍页按遥控器左右键可切换同目录的上一部 / 下一部影片，同步刷新元数据、背景、封面与续播状态；小窗播放时同样可浏览介绍页。
- 按遥控器下键进入「观众影评」：两列卡片瀑布流，汇聚豆瓣与猫眼影评并按正文去重，卡片始终显示全文；浏览到末尾附近自动分页增量加载，最多 60 条。

![CineNest 观众影评](docs/images/reviews.png)

### 播放

- 基于 LibVLC 3.7.8，默认硬解，失败后自动切换软解并从原位置继续。
- 支持 MP4、MKV、MOV、AVI、TS、M2TS、WebM 等封装，多音轨（AAC、MP3、AC-3、E-AC-3、DTS、FLAC 等）与内嵌/外挂字幕（SRT、ASS、SSA、WebVTT、内嵌 PGS 等）。
- 左右键单击 ±10 秒，长按逐级加速（×2 → ×4 → ×8 → ×16）并实时预览画面，松开提交最终跳转。
- 进度每 15 秒及暂停、退出、切后台时保存；不足 30 秒不进入续播，达到 95% 视为看完；不可跳转的资源会禁用进度调整并提示原因。
- 同目录播放列表、播放信息与诊断页，以及「画面 · 色彩输出」面板（自动、原生输出、强制 SDR、HDR10 兼容模式、杜比视界兼容模式）。

### 在线字幕（OpenSubtitles）

- 接入 OpenSubtitles REST API：按下菜单键 →「在线搜索字幕」→ 选择结果，自动下载并立即生效，保持当前播放进度。
- 文件名解析：NFKC 归一化、提取季集与年份、剔除分辨率/编码/发布组等标签，保留数字片名与中英文别名。
- 本地相似度排序（标题 55 / 季集 20 / 年份 10 / 语言 10 / 发行名 5），季集冲突排除，年份冲突降级；无结果时自动降级查询并提供改词入口。
- 压缩包解压、编码统一转 UTF-8（BOM / UTF-8 / GB18030 / Big5 识别）、原子写入与安全校验；字幕缓存上限 100 MB，支持离线复用。
- 时间轴校准 ±60 秒（步长 0.5 秒），偏移随影片保存。
- 隐私说明：仅发送片名、年份、季集与语言偏好，不上传视频、局域网地址、完整路径与观看记录。

## 快速开始

### 环境要求

- JDK 17
- Android SDK Platform 36（`compileSdk = 36`，`targetSdk = 35`，`minSdk = 22`）
- Gradle Wrapper 8.13（仓库自带，无需本机安装 Gradle）

### 构建与安装

```powershell
# 克隆项目
git clone git@github.com:itangwentian/CineNest.git
cd CineNest

# 构建 Debug APK
.\gradlew.bat assembleDebug --console=plain

# 安装到已连接的电视盒子 / 模拟器
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

macOS / Linux 下将 `.\gradlew.bat` 替换为 `./gradlew`。APK 包含 `armeabi-v7a`、`arm64-v8a` 与 `x86_64` 三种 ABI。

### 配置 OpenSubtitles

任选其一：

1. **应用内设置**：首页按遥控器「选项」键 →「设置」，填写 API Key 与用户名后保存。
2. **构建期默认值**：在根目录 `local.properties` 中写入（该文件已被 `.gitignore` 忽略，不会提交）：

   ```properties
   OPENSUBTITLES_API_KEY=your_api_key
   ```

未配置 API Key 时，在线搜索会提示先填写凭据，不会返回样例数据。

## 遥控器操作速览

| 按键 | 控制栏隐藏时 | 控制栏可见时 | 字幕面板打开时 |
| --- | --- | --- | --- |
| 确认 / 回车 | 呼出控制栏 | 切换播放 / 暂停 | 选择当前项 |
| 左 / 右 | ±10 秒；长按逐级加速并预览，松开提交 | 焦点在进度条时调整时间 | 字幕提前 / 延后 0.5 秒 |
| 上 | 呼出控制栏 | 焦点上移 | 焦点上移 |
| 下 | 打开同目录播放列表 | 打开同目录播放列表 | 焦点下移 |
| 菜单 | 打开字幕与音轨面板 | 打开字幕与音轨面板 | 关闭字幕面板 |
| 返回 | 退出播放页 | 隐藏控制栏 | 关闭字幕面板 |

完整操作说明（焦点策略、字幕校时、色彩输出、权限说明等）见 [docs/user-guide.md](docs/user-guide.md)。

## 项目结构

```text
app/src/main/java/com/dlna/tvplayer/
├── dlna/         # SSDP 发现、设备描述与 DIDL 解析、SOAP Browse、局域网 HTTP 策略
├── library/      # 媒体扫描与增量同步
├── data/         # SQLite 数据库、媒体/观看记录/字幕绑定存储
├── cover/        # 封面索引、帧提取与图片编解码
├── metadata/     # TMDB/豆瓣元数据抓取、多来源影评与持久化缓存
├── subtitle/     # 文件名解析、查询规划、排序、压缩包与编码处理、OpenSubtitles 客户端
├── playback/     # LibVLC 引擎适配、会话状态、进度策略、色彩输出与格式探测
├── settings/     # 应用设置与单片刻覆盖
└── ui/           # 首页、媒体源、详情、播放页、字幕搜索、设置与控件
```

更多文档：

- [docs/build-and-install.md](docs/build-and-install.md) — 构建、安装、字幕服务配置与已知限制
- [docs/user-guide.md](docs/user-guide.md) — 遥控器、焦点、字幕、色彩输出与权限行为
- [docs/test-report.md](docs/test-report.md) — 测试报告、依赖核对与风险记录
- [docs/licenses.md](docs/licenses.md) — 第三方组件与许可清单

## 技术栈

| 类别 | 选型 |
| --- | --- |
| 语言与 UI | Kotlin、XML Views、RecyclerView、ViewModel、Coroutines |
| 播放内核 | LibVLC Android 3.7.8（LGPL-2.1-or-later） |
| 媒体发现 | SSDP / UPnP AV ContentDirectory / DIDL-Lite |
| 本地存储 | SQLite + 文件缓存（设备、媒体、观看进度、字幕绑定、元数据与封面） |
| 元数据与影评 | TMDB、豆瓣（基础资料与影评）、猫眼影评 |
| 字幕服务 | OpenSubtitles REST API |
| 封面来源 | DLNA `albumArtURI`，缺失时检索豆瓣、猫眼、爱奇艺、B 站、优酷，并结合 TMDB 海报与背景图 |
| 构建 | Gradle 8.13、AGP 8.8.2、Kotlin 2.1.21 |

## 测试

```powershell
.\gradlew.bat testDebugUnitTest --console=plain
```

单元测试覆盖 DLNA 解析与策略、字幕解析/排序/解压/编码、播放进度与色彩路径决策、首页分组与封面检索等逻辑。详细结果与需真机验证的项目见 [docs/test-report.md](docs/test-report.md)。

## 已知限制

- 仅作为 DLNA 播放客户端（DMP），不支持 DMR 投屏接收、SMB、账号同步、服务端转码与 AI 字幕生成。
- 老设备性能有限，无法保证 4K、HDR10/HEVC 10bit 等片源流畅播放，也不承诺兼容全部音频格式。
- 播放兼容性与真实 DLNA 服务器互操作仍以真机验证为准。
- 更多限制与配置说明见 [docs/build-and-install.md](docs/build-and-install.md)。

## 许可与声明

- 本项目自身代码采用 [MIT License](LICENSE)。
- 播放内核 LibVLC 以动态链接方式使用，遵循 LGPL-2.1-or-later；第三方组件清单与合规说明见 [docs/licenses.md](docs/licenses.md)。
- 应用不内置任何影片、字幕或封面内容。请仅播放你拥有合法访问权限的媒体，并遵守 OpenSubtitles 等服务条款。
