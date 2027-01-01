# Lumia · 流映

> 把家里的 NAS，变成客厅里的流媒体体验。
>
> Turn your NAS into a living-room streaming experience on Android TV.

[![Platform](https://img.shields.io/badge/Android-5.1%2B-3DDC84?logo=android&logoColor=white)](https://developer.android.com/)
[![Kotlin](https://img.shields.io/badge/Kotlin-2.1-7F52FF?logo=kotlin&logoColor=white)](https://kotlinlang.org/)
[![Player](https://img.shields.io/badge/Player-LibVLC%203.7.8-FF8800)](https://www.videolan.org/vlc/libvlc.html)
[![License](https://img.shields.io/badge/License-MIT-blue.svg)](LICENSE)

[简体中文](#简体中文) · [English](#english)

---

## 简体中文

### 简介

Lumia（应用内显示名「Lumia · 流映」）是一个为 Android TV 与电视盒子打造的 DLNA/DMP 播放客户端。**无需账号、无需云端、无需转码**：连接家里的 NAS 或电脑媒体服务器后，应用会自动发现并索引影片，以海报墙呈现，并自动补全 TMDB 影视元数据；支持影视介绍页与瀑布流观众影评、LibVLC 全屏播放、多音轨与内嵌/外挂字幕、断点续播、边看边逛的小窗播放，以及基于片名与季集的在线字幕模糊搜索。全流程只需普通五向遥控器即可完成。

**小窗播放**是它最顺手的设计之一：全屏播放时按返回键，影片立刻收进右下角 16:9 小窗继续播放，不中断、不重载；你可以同时回到首页翻海报墙、浏览媒体源目录、查看介绍页或调整设置。小窗不抢焦点、不拦截遥控器按键，再次打开同一影片即可无缝回到全屏。

**优雅的分组方案**让海报墙既保留目录结构，又不显得零碎：影片按所在目录分组，标题显示完整目录路径；视频数不超过 4 个的小目录会自动逐级向上合并，直到凑够数量或到达顶层，让散落在浅层文件夹里的影片自然聚合成少数几组。

![Lumia 首页海报墙](docs/images/home-ui.png)

![Lumia 主页模糊海报背景](docs/images/home-backdrop.png)

### 核心特色

#### 海报墙与优雅分组

- 首页为单个纵向 `RecyclerView`（6 列 2:3 海报），顶部「继续观看」横向卡片，其后按影片所在目录分组，标题显示完整目录路径（各级目录名以 `" - "` 拼接）。
- **主页预览影视海报**：主界面当前选中的影片有 TMDB 横版海报时，以缩小后多次模糊再放大铺满的虚化海报作为主页背景，跟随焦点切换；无横版海报时使用默认背景。可在设置中开启 / 关闭。
- 视频数不超过 4 个的小目录自动逐级向上合并，避免碎片化分组；组顺序按影片首次出现，组内按文件名自然升序，同一影片只出现一次。
- 封面优先使用 DLNA 提供的 `albumArtURI`；缺失时按清洗后的片名与年份检索豆瓣、猫眼、爱奇艺、B 站、优酷等站点封面，多站评分后仅下载达标的 HTTPS 海报，失败则显示带片名、年份、分辨率的本地占位卡。
- 元数据与封面缓存持久化：抓取失败不会删除或覆盖已有资料，重新扫描媒体库或手动更新也不清空已抓取成果；同一影片连续 50 次未匹配才回收缓存，任一来源匹配成功立即归零计数。
- **首页分组排序**：当首页有 3 个或以上可见目录分组时，可从「选项」菜单打开「分组排序」，用遥控器自定义各目录分组的上下顺序；只调整分组顺序，不改变组内影片顺序，返回或关闭弹窗时自动保存，新分组会排在已保存顺序之后。
- 「ADULT」目录（忽略大小写与首尾空白）及其所有子目录默认隐藏，仅当焦点位于主页影视列表第一列时，在列表底部快速连按 8 次下键提示“继续按开启”后再连按 4 次解锁；其中影片只显示原始文件名，不解析中文名、不采用网络元数据标题。
- 全部操作可由普通五向遥控器完成：焦点放大与亮色描边、网格保持列号、刷新时保留焦点、返回首页恢复滚动位置。
- 提供 TV 横幅、Leanback 启动入口与标准 Android 启动器入口。

#### TMDB 影视元数据与介绍页

- 自动匹配 TMDB 与豆瓣元数据（支持别名扩展、重音等价、分部后缀兼容与近似错别字匹配），介绍页展示背景大图、原名、评分、年份、时长、类型、主演与简介；评分保留原平台，不跨平台平均。
- 抓取到封面、简介等资料的影片点击后先进入介绍页，按确认键播放或继续播放；可在设置中关闭「显示影视介绍页」改为点击直接播放。
- 介绍页按遥控器左右键可切换同目录的上一部 / 下一部影片，同步刷新元数据、背景、封面与续播状态；小窗播放时同样可浏览介绍页。
- **海报屏保**：停留在详情页首屏超过 5 分钟无操作，自动进入同分组海报轮播，每 1 分钟随机切换一部影片（一轮内不重复）；按任意键退出，确认键直接播放当前影片，下键查看影评，返回恢复最初打开的影片。可在设置中开启 / 关闭。

![Lumia 影视介绍页](docs/images/detail.png)

#### 瀑布流观众影评

- 介绍页按遥控器下键进入「观众影评」：两列卡片瀑布流，汇聚豆瓣与猫眼影评并按正文去重，卡片始终显示全文。
- 浏览到末尾附近自动分页增量加载，最多 60 条，边翻边加载。

![Lumia 观众影评](docs/images/reviews.png)

#### 小窗播放

- 全屏播放按返回键即切换为右下角 16:9 小窗并收起播放页，视频继续播放，不释放解码器、不重新加载媒体，只重新挂载视频输出。
- 小窗不可聚焦、不消费按键，浏览首页海报墙、媒体源目录、介绍页与设置时互不干扰；再次打开同一影片，保持当前进度无缝回到全屏。
- 小窗内暂停或应用退到后台时保存进度并释放解码与视频输出资源，回到前台不自动恢复小窗。

#### 局域网发现与索引

- 通过 SSDP（`239.255.255.250:1900`）自动发现局域网内 DLNA MediaServer，支持多台服务器切换与手动输入设备描述 URL。
- SOAP Browse 分页遍历 `ContentDirectory`，解析 DIDL-Lite，先展示缓存再后台增量扫描，SQLite 保存设备、媒体、观看进度与字幕绑定。
- 无需等待索引完成即可从「媒体源」按设备 → 文件夹 → 视频直接浏览与播放。
- 局域网内无外网时仍可浏览和播放；明文 HTTP 仅放行私有网段、回环与链路本地地址，XML 解析禁用 DOCTYPE 与外部实体。

#### 播放体验

- 基于 LibVLC 3.7.8，默认硬解，失败后自动切换软解并从原位置继续。
- 支持 MP4、MKV、MOV、AVI、TS、M2TS、WebM 等封装，多音轨（AAC、MP3、AC-3、E-AC-3、DTS、FLAC 等）与内嵌/外挂字幕（SRT、ASS、SSA、WebVTT、内嵌 PGS 等）。
- 左右键单击 ±10 秒，长按逐级加速（×2 → ×4 → ×8 → ×16）并实时预览画面，松开提交最终跳转。
- 打开有未看完进度的影片时恢复上次位置，并显示“按左，从头播放”提示；进度每 15 秒及暂停、退出、切后台时保存；不足 30 秒不进入续播，达到 95% 视为看完。
- 不可跳转的资源（无 Range）会禁用进度调整并提示原因。
- 同目录播放列表、播放信息与诊断页，以及「画面 · 色彩输出」面板（自动、原生输出、强制 SDR、HDR10 兼容模式、杜比视界兼容模式）。

#### 在线字幕（OpenSubtitles）

- 接入 OpenSubtitles REST API：按下菜单键 →「在线搜索字幕」→ 选择结果，自动下载并立即生效，保持当前播放进度。
- 文件名解析：NFKC 归一化、提取季集与年份、剔除分辨率/编码/发布组等标签，保留数字片名与中英文别名。
- 本地相似度排序（标题 55 / 季集 20 / 年份 10 / 语言 10 / 发行名 5），季集冲突排除，年份冲突降级；无结果时自动降级查询并提供改词入口。
- 压缩包解压、编码统一转 UTF-8（BOM / UTF-8 / GB18030 / Big5 识别）、原子写入与安全校验；字幕缓存上限 100 MB，支持离线复用。
- 时间轴校准 ±60 秒（步长 0.5 秒），偏移随影片保存。
- 隐私说明：仅发送片名、年份、季集与语言偏好，不上传视频、局域网地址、完整路径与观看记录。

### 重点功能使用说明

#### 字幕搜索

1. 播放影片时按遥控器「菜单」键，打开字幕与音轨面板。
2. 选择「在线搜索字幕」；首次使用会显示隐私说明，确认后按片名、年份、季集和语言偏好检索 OpenSubtitles。
3. 选择结果后自动下载、解压、校验并挂载字幕，播放进度不变；压缩包内有多个候选时，先按季集和语言筛选，仍不唯一时由用户选择。
4. 可在「已下载」中离线复用字幕；左右键以 0.5 秒为步长调整字幕时间，偏移会按影片保存。字幕服务凭据在「首页 → 选项 → 设置」中配置。

#### 自动元数据

- 扫描到影片后，应用从文件名提取片名、年份、季集和别名，自动匹配 TMDB 与豆瓣资料，并在后台缓存匹配结果。
- 匹配成功后，首页卡片和详情页可显示片名、原名、年份、评分、时长、类型、主演、简介及横版背景；点击影片默认先进入介绍页，可在设置中关闭「显示影视介绍页」改为直接播放。
- 自动匹配失败不会覆盖已有资料。需要重新识别时，可在首页对影片打开选项菜单并选择「更新当前视频元数据」；成人私密目录中的影片不会进行中文标题解析或网络元数据匹配。

#### 海报抓取与显示

- 海报优先级为：已保存缓存 → DLNA `albumArtURI` → TMDB/豆瓣等影视资料中的海报 → 豆瓣、猫眼、爱奇艺、B 站、优酷等站点的候选海报 → DLNA 缩略图/视频截帧 → 本地占位卡。
- 在线抓取会根据片名、别名、年份、季集和时长对候选进行匹配与质量筛选，仅下载 HTTPS 图片；网络不可用或没有可靠候选时，保留已有海报并显示片名、年份和分辨率占位卡。
- 首页使用竖版 2:3 海报，详情页使用横版背景；缓存持久化，重新扫描不会清空已成功抓取的海报。主页当前选中影片的横版海报还可作为模糊背景，开关位于「设置 → 主页预览影视海报」。

#### 私密目录与显示方法

- 目录名为 `ADULT`（不区分大小写，忽略首尾空格）的目录及其所有子目录在首页海报墙中默认隐藏；媒体源目录仍可直接浏览和播放。
- 如需显示：回到首页影片海报网格，将焦点移动到**第一列**，在列表底部快速连续按 **8 次下键**；出现「继续按开启」提示后，再快速连续按 **4 次下键**，看到「已开启隐藏视频」即表示解锁。
- 解锁后，私密目录会出现在首页分组中；其中影片只显示原始文件名，不解析中文片名、不抓取网络元数据或在线海报。重新启动应用后默认再次隐藏，需要时重复上述操作。

#### 首页分组排序

1. 首页存在 3 个或以上可见目录分组时，按遥控器「选项」键 →「分组排序」打开排序弹窗。
2. 用上下键移动焦点，按确认键选中分组；选中后用上下键移动它，再按确认键完成本次调整。
3. 按返回键或关闭弹窗自动保存。排序只影响首页目录分组的显示顺序，不改变组内影片顺序；以后新增的分组会自动追加到已保存顺序之后。

### 快速开始

#### 拖拽转码为电视兼容格式

- Windows 用户可将一个或多个视频文件直接拖到 [`tools/transcode_for_tv.bat`](tools/transcode_for_tv.bat) 上运行。脚本需要系统 PATH 中存在 `ffmpeg.exe`，不会覆盖原文件。
- 输出文件放在每个源文件旁的 `TV_Converted` 目录，统一为 1080p、H.264 8-bit、BT.709 SDR、AAC 双声道、MP4（`faststart`），适合大多数电视直接播放；超宽或超高视频会等比缩放并补黑边。
- 脚本会检测 HDR10、HLG 与 Dolby Vision。HDR/DV 片源优先使用 FFmpeg 的 `libplacebo` 进行 SDR 色调映射；没有该滤镜时使用 `zscale + tonemap` 备用路径。SDR 片源不重复做色调映射。
- 该批处理只保留第一条视频和第一条音轨，不写入字幕流；字幕可继续通过播放器的外挂/在线字幕功能使用。转码结果请在目标电视上抽查，尤其是 Dolby Vision P5/P7 片源和音频兼容性。

#### 环境要求

- JDK 17
- Android SDK Platform 36（`compileSdk = 36`，`targetSdk = 35`，`minSdk = 22`）
- Gradle Wrapper 8.13（仓库自带，无需本机安装 Gradle）

#### 构建与安装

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

#### 配置 OpenSubtitles

任选其一：

1. **应用内设置**：首页按遥控器「选项」键 →「设置」，填写 API Key 与用户名后保存。
2. **构建期默认值**：在根目录 `local.properties` 中写入（该文件已被 `.gitignore` 忽略，不会提交）：

   ```properties
   OPENSUBTITLES_API_KEY=your_api_key
   ```

未配置 API Key 时，在线搜索会提示先填写凭据，不会返回样例数据。

### 遥控器操作速览

| 按键 | 控制栏隐藏时 | 控制栏可见时 | 字幕面板打开时 |
| --- | --- | --- | --- |
| 确认 / 回车 | 呼出控制栏 | 切换播放 / 暂停 | 选择当前项 |
| 左 / 右 | ±10 秒；长按逐级加速并预览，松开提交 | 焦点在进度条时调整时间 | 字幕提前 / 延后 0.5 秒 |
| 上 | 呼出控制栏 | 焦点上移 | 焦点上移 |
| 下 | 打开同目录播放列表 | 打开同目录播放列表 | 焦点下移 |
| 菜单 | 打开字幕与音轨面板 | 打开字幕与音轨面板 | 关闭字幕面板 |
| 返回 | 退出播放页 | 隐藏控制栏 | 关闭字幕面板 |

完整操作说明（焦点策略、字幕校时、色彩输出、权限说明等）见 [docs/user-guide.md](docs/user-guide.md)。

### 项目结构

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

### 技术栈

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

### 测试

```powershell
.\gradlew.bat testDebugUnitTest --console=plain
```

单元测试覆盖 DLNA 解析与策略、字幕解析/排序/解压/编码、播放进度与色彩路径决策、首页分组与封面检索等逻辑。详细结果与需真机验证的项目见 [docs/test-report.md](docs/test-report.md)。

### 已知限制

- 仅作为 DLNA 播放客户端（DMP），不支持 DMR 投屏接收、SMB、账号同步、服务端转码与 AI 字幕生成。
- 老设备性能有限，无法保证 4K、HDR10/HEVC 10bit 等片源流畅播放，也不承诺兼容全部音频格式。
- 播放兼容性与真实 DLNA 服务器互操作仍以真机验证为准。
- 更多限制与配置说明见 [docs/build-and-install.md](docs/build-and-install.md)。

### 许可与声明

- 本项目自身代码采用 [MIT License](LICENSE)。
- 播放内核 LibVLC 以动态链接方式使用，遵循 LGPL-2.1-or-later；第三方组件清单与合规说明见 [docs/licenses.md](docs/licenses.md)。
- 应用不内置任何影片、字幕或封面内容。请仅播放你拥有合法访问权限的媒体，并遵守 OpenSubtitles 等服务条款。

[回到顶部](#lumia--流映)

---

## English

### Overview

Lumia is a DLNA/DMP playback client for Android TV and TV boxes. **No account, no cloud, no transcoding**: connect it to the NAS or PC media server in your home, and it automatically discovers and indexes your videos, presents them as a poster wall, and enriches them with TMDB metadata. It adds detail pages with masonry audience reviews, LibVLC full-screen playback with multiple audio and subtitle tracks, resume playback, a floating mini-player, and fuzzy online subtitle search by title and season/episode. Everything works with a standard five-way TV remote.

**The floating mini-player** is one of its most convenient touches: press Back during full-screen playback, and the video immediately tucks into a 16:9 mini-player in the bottom-right corner and keeps playing without interruption or reload. You can go back to the home poster wall, browse the media source tree, open detail pages, or adjust settings at the same time. The mini-player never steals focus or intercepts remote keys, and opening the same video again drops you seamlessly back into full screen.

**Smart folder grouping** keeps the poster wall structured without feeling fragmented: videos are grouped by their parent directory, with the full folder path as the group title, and small folders with at most 4 videos are merged upward one level at a time until the group is large enough or reaches the top level.

![Lumia home poster wall](docs/images/home-ui.png)

![Lumia home blurred poster backdrop](docs/images/home-backdrop.png)

### Highlights

#### Poster wall and smart grouping

- The home screen is a single vertical `RecyclerView` (6 columns of 2:3 posters): a horizontal "Continue Watching" row on top, followed by groups based on each video's directory, with the full folder path as the title (levels joined by `" - "`).
- **Home backdrop preview**: when the currently focused video on the home screen has a TMDB landscape backdrop, a blurred version (downscaled, blurred in several passes, then scaled up to fill) is shown as the home background and follows focus changes; otherwise the default background is used. It can be enabled or disabled in settings.
- Folders with 4 or fewer videos are merged upward level by level to avoid fragmented groups. Groups keep the order in which their videos first appear, and videos inside a group are sorted by natural filename order without duplicates.
- Covers prefer the `albumArtURI` provided by DLNA. When missing, the app searches Douban, Maoyan, iQiyi, Bilibili, Youku, and other sites using the cleaned title and year, scores candidates across sites, and only downloads HTTPS posters above the threshold; otherwise it shows a local placeholder card with title, year, and resolution.
- Metadata and cover caches are persistent: failed fetches never delete or overwrite existing data, and rescanning or manually refreshing keeps what has already been fetched. A cache entry is only reclaimed after 50 consecutive misses for the same video, and any successful match resets the counter to zero.
- **Home group ordering**: when the home screen has 3 or more visible directory groups, open **Group ordering** from the **Options** menu to customize their vertical order with the remote. Only group order changes; the order of videos inside each group is unchanged. The order is saved when the dialog is closed or dismissed, and new groups are appended after the saved order.
- The "ADULT" folder (case-insensitive, trimmed) and all its subdirectories are hidden by default. Only when focus is in the first column of the home video grid, press Down 8 times quickly at the bottom of the list until prompted, then 4 more times to unlock. Videos inside only show their original file names, with no Chinese title parsing or online metadata titles.
- The whole app is operable with a regular five-way remote: focused items scale up with a bright outline, grids keep the column index, refreshes preserve focus, and returning home restores the scroll position.
- Includes a TV banner, a Leanback launcher entry, and a standard Android launcher entry.

#### TMDB metadata and detail pages

- Automatically matches TMDB and Douban metadata (with alias expansion, accent equivalence, part-suffix tolerance, and near-typo matching). Detail pages show a backdrop, original title, rating, year, runtime, genres, cast, and synopsis; ratings stay tied to their original source instead of being averaged across platforms.
- Videos with fetched covers or synopses open on the detail page first; press OK to play or resume. You can turn off "Show detail page" in settings to play directly on click.
- Left/Right on the detail page switches to the previous/next video in the same folder and refreshes metadata, backdrop, cover, and resume state together. Detail pages also work while the mini-player is playing.
- **Poster screensaver**: after 5 minutes of inactivity on the first screen of a detail page, the app enters a screensaver that cycles through posters from the same group, switching randomly every minute without repeating within a round. Any key exits; OK plays the current video, Down opens reviews, and Back restores the originally opened video. It can be enabled or disabled in settings.

![Lumia detail page](docs/images/detail.png)

#### Masonry audience reviews

- Press Down on a detail page to open "Audience Reviews": a two-column masonry wall that aggregates reviews from Douban and Maoyan, deduplicates them by body text, and always shows full review text.
- More reviews load incrementally as you approach the end, up to 60 reviews.

![Lumia audience reviews](docs/images/reviews.png)

#### Mini-player

- Pressing Back during full-screen playback switches to a 16:9 mini-player in the bottom-right corner and closes the player page. Playback continues without releasing the decoder or reloading the media; only the video output is reattached.
- The mini-player is not focusable and does not consume keys, so it does not interfere with browsing the home poster wall, media source tree, detail pages, or settings. Reopening the same video returns to full screen at the current position.
- Pausing in the mini-player or sending the app to the background saves progress and releases decoding and video output resources; returning to the foreground does not restore the mini-player automatically.

#### LAN discovery and indexing

- Automatically discovers DLNA MediaServers on the local network via SSDP (`239.255.255.250:1900`), with support for switching between multiple servers and entering a device description URL manually.
- Walks `ContentDirectory` page by page via SOAP Browse and parses DIDL-Lite. Cached data is shown first while incremental scanning runs in the background; SQLite stores devices, media, watch progress, and subtitle bindings.
- You can browse and play directly from "Media Sources" (device → folder → video) without waiting for indexing to finish.
- Browsing and playback still work without internet access. Cleartext HTTP is allowed only for private ranges, loopback, and link-local addresses, and XML parsing disables DOCTYPE and external entities.

#### Playback

- Built on LibVLC 3.7.8 with hardware decoding by default; on failure it switches to software decoding automatically and continues from the same position.
- Supports MP4, MKV, MOV, AVI, TS, M2TS, WebM, and more, with multiple audio tracks (AAC, MP3, AC-3, E-AC-3, DTS, FLAC, etc.) and embedded/external subtitles (SRT, ASS, SSA, WebVTT, embedded PGS, etc.).
- Left/Right seeks ±10 seconds on tap; holding accelerates step by step (×2 → ×4 → ×8 → ×16) with live preview and commits the final position on release.
- Reopening a partially watched video restores the last position and shows a "Press Left to start over" hint. Progress is saved every 15 seconds and on pause, exit, or backgrounding; videos under 30 seconds are not added to Continue Watching, and reaching 95% counts as finished.
- Non-seekable resources (no Range support) disable seeking and show the reason.
- Same-folder playlist, playback info and diagnostics pages, and a "Picture · Color Output" panel (Auto, Native, Force SDR, HDR10 compatible, Dolby Vision compatible).

#### Online subtitles (OpenSubtitles)

- Integrated with the OpenSubtitles REST API: press Menu → "Search Subtitles Online" → pick a result to download and apply it immediately while keeping the current playback position.
- Filename parsing: NFKC normalization, season/episode and year extraction, removal of resolution/codec/release-group tags, and preservation of numeric titles and Chinese/English aliases.
- Local similarity ranking (title 55 / season-episode 20 / year 10 / language 10 / release name 5), with season/episode conflicts excluded and year conflicts downgraded. Falls back to broader queries with an option to edit the query when nothing matches.
- Archive extraction, unified UTF-8 conversion (BOM / UTF-8 / GB18030 / Big5 detection), atomic writes, and safety checks. Subtitle cache is capped at 100 MB and supports offline reuse.
- Timeline calibration of ±60 seconds (0.5-second steps), with the offset saved per video.
- Privacy: only title, year, season/episode, and language preference are sent; videos, LAN addresses, full paths, and watch history are never uploaded.

### Feature Guide

#### Subtitle search

1. While a video is playing, press **Menu** to open the subtitle and audio-track panel.
2. Choose **Search Subtitles Online**. The first search shows a privacy notice; after confirmation, OpenSubtitles is queried by title, year, season/episode, and language preference.
3. Select a result to download, extract, validate, and mount it automatically without changing playback position. If an archive contains multiple candidates, season/episode and language are used first; the user chooses when it is still ambiguous.
4. Reuse downloaded subtitles from **Downloaded** while offline. Use Left/Right to adjust timing in 0.5-second steps; the offset is saved per video. Configure service credentials at **Home → Options → Settings**.

#### Automatic metadata

- After a video is indexed, the app extracts its title, year, season/episode, and aliases from the filename, then matches TMDB and Douban metadata and caches the result in the background.
- Successful matches can provide the title, original title, year, rating, runtime, genres, cast, synopsis, and landscape backdrop on the home card and detail page. Videos open on the detail page by default; disable **Show detail page** in Settings to play directly.
- A failed match never overwrites existing data. To identify a title again, open the video's Options menu on the home screen and choose **Update current video metadata**. Videos in private directories skip Chinese title parsing and online metadata matching.

#### Poster fetching and display

- Poster priority is: saved cache → DLNA `albumArtURI` → TMDB/Douban poster data → candidates from Douban, Maoyan, iQiyi, Bilibili, Youku, and similar sources → DLNA thumbnail/video frame → local placeholder card.
- Online fetching scores candidates using title, aliases, year, season/episode, and runtime, and downloads only HTTPS images. When offline or no reliable candidate is found, an existing poster is kept; otherwise a placeholder shows the title, year, and resolution.
- The home screen uses 2:3 portrait posters and the detail page uses a landscape backdrop. Caches survive rescans. The selected video's landscape poster can also become the blurred home background; control it with **Settings → Home backdrop preview**.

#### Private directories and how to display them

- A directory named `ADULT` (case-insensitive, with surrounding whitespace ignored) and all of its descendants are hidden from the home poster wall by default; they remain directly browseable and playable from Media Sources.
- To display them, return to the home poster grid, move focus to the **first column**, and quickly press **Down 8 times** at the bottom of the list. When **Continue pressing to enable** appears, quickly press **Down 4 more times**. **Hidden videos enabled** confirms that the directory is unlocked.
- Once unlocked, private-directory groups appear on the home screen. Their videos show only the original filename; Chinese title parsing, online metadata, and online posters are disabled. The app hides them again after restart, so repeat the sequence when needed.

#### Home group ordering

1. When 3 or more visible directory groups exist on the home screen, press **Options** → **Group ordering** to open the ordering dialog.
2. Use Up/Down to move focus and press OK to select a group. While selected, use Up/Down to move it, then press OK again to finish that adjustment.
3. Press Back or close the dialog to save automatically. Ordering changes only the display order of directory groups, not the order of videos within a group; newly added groups are appended after the saved order.

### Quick Start

#### Drag-and-drop TV transcoding

- On Windows, drag one or more video files onto [`tools/transcode_for_tv.bat`](tools/transcode_for_tv.bat). `ffmpeg.exe` must be available on `PATH`; source files are never overwritten.
- Each source directory receives a `TV_Converted` folder containing a 1080p H.264 8-bit BT.709 SDR, stereo AAC, MP4 output with `faststart`, suitable for direct playback on most TVs. Ultra-wide or ultra-tall sources are scaled proportionally and padded with black bars.
- The batch file detects HDR10, HLG, and Dolby Vision. HDR/DV sources prefer FFmpeg's `libplacebo` SDR tone mapping and fall back to `zscale + tonemap` when unavailable. SDR sources are not tone-mapped again.
- Only the first video stream and first audio track are kept; subtitle streams are omitted. Use external or online subtitles in the player when needed. Test the result on the target TV, especially for Dolby Vision P5/P7 sources and unusual audio formats.

#### Requirements

- JDK 17
- Android SDK Platform 36 (`compileSdk = 36`, `targetSdk = 35`, `minSdk = 22`)
- Gradle Wrapper 8.13 (bundled in the repository; no local Gradle installation needed)

#### Build and install

```powershell
# Clone the project
git clone git@github.com:itangwentian/CineNest.git
cd CineNest

# Build the debug APK
.\gradlew.bat assembleDebug --console=plain

# Install to a connected TV box / emulator
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

On macOS / Linux, replace `.\gradlew.bat` with `./gradlew`. The APK includes `armeabi-v7a`, `arm64-v8a`, and `x86_64` ABIs.

#### Configure OpenSubtitles

Either option works:

1. **In-app settings**: press the Options key on the home screen → "Settings", then enter the API Key and username and save.
2. **Build-time default**: add the following to `local.properties` in the project root (already ignored by `.gitignore`):

   ```properties
   OPENSUBTITLES_API_KEY=your_api_key
   ```

Without an API Key, online search prompts for credentials instead of returning sample data.

### Remote Control Cheat Sheet

| Key | Controls hidden | Controls visible | Subtitle panel open |
| --- | --- | --- | --- |
| OK / Enter | Show controls | Play / Pause | Select current item |
| Left / Right | ±10 s; hold to accelerate with preview, release to commit | Adjust time when focused on the progress bar | Subtitle earlier / later by 0.5 s |
| Up | Show controls | Move focus up | Move focus up |
| Down | Open same-folder playlist | Open same-folder playlist | Move focus down |
| Menu | Open subtitle & audio panel | Open subtitle & audio panel | Close subtitle panel |
| Back | Exit player | Hide controls | Close subtitle panel |

See [docs/user-guide.md](docs/user-guide.md) for the full guide (focus strategy, subtitle timing, color output, permissions, etc.).

### Project Structure

```text
app/src/main/java/com/dlna/tvplayer/
├── dlna/         # SSDP discovery, device descriptions, DIDL parsing, SOAP Browse, LAN HTTP policy
├── library/      # media scanning and incremental sync
├── data/         # SQLite database, media/watch history/subtitle binding stores
├── cover/        # cover indexing, frame extraction, image codec
├── metadata/     # TMDB/Douban metadata fetching, multi-source reviews, persistent cache
├── subtitle/     # filename parsing, query planning, ranking, archives and encodings, OpenSubtitles client
├── playback/     # LibVLC engine adapter, session state, progress policy, color output, format probing
├── settings/     # app settings and per-video overrides
└── ui/           # home, media source, detail, player, subtitle search, settings, and widgets
```

More docs:

- [docs/build-and-install.md](docs/build-and-install.md) — build, install, subtitle service setup, and known limitations
- [docs/user-guide.md](docs/user-guide.md) — remote keys, focus, subtitles, color output, and permission behavior
- [docs/test-report.md](docs/test-report.md) — test report, dependency audit, and risk notes
- [docs/licenses.md](docs/licenses.md) — third-party components and license inventory

### Tech Stack

| Area | Choice |
| --- | --- |
| Language & UI | Kotlin, XML Views, RecyclerView, ViewModel, Coroutines |
| Playback engine | LibVLC Android 3.7.8 (LGPL-2.1-or-later) |
| Media discovery | SSDP / UPnP AV ContentDirectory / DIDL-Lite |
| Local storage | SQLite + file cache (devices, media, watch progress, subtitle bindings, metadata, covers) |
| Metadata & reviews | TMDB, Douban (details and reviews), Maoyan reviews |
| Subtitles | OpenSubtitles REST API |
| Cover sources | DLNA `albumArtURI`; otherwise Douban, Maoyan, iQiyi, Bilibili, Youku, plus TMDB posters/backdrops |
| Build | Gradle 8.13, AGP 8.8.2, Kotlin 2.1.21 |

### Testing

```powershell
.\gradlew.bat testDebugUnitTest --console=plain
```

Unit tests cover DLNA parsing and policies, subtitle parsing/ranking/archive extraction/encoding, progress and color-path decisions, home grouping, cover lookup, and more. See [docs/test-report.md](docs/test-report.md) for detailed results and items that require real-device verification.

### Known Limitations

- Acts only as a DLNA playback client (DMP); DMR casting receivers, SMB, account sync, server-side transcoding, and AI subtitle generation are not supported.
- Older devices have limited performance; smooth playback of 4K, HDR10/HEVC 10-bit, and similar sources is not guaranteed, nor is compatibility with every audio format.
- Playback compatibility and interoperability with real DLNA servers still depend on real-device verification.
- See [docs/build-and-install.md](docs/build-and-install.md) for more limitations and configuration notes.

### License and Notices

- Project code is licensed under the [MIT License](LICENSE).
- The LibVLC playback engine is used via dynamic linking under LGPL-2.1-or-later; see [docs/licenses.md](docs/licenses.md) for the third-party component list and compliance notes.
- The app ships with no videos, subtitles, or covers. Please play only media you are legally entitled to access and comply with the terms of services such as OpenSubtitles.

[Back to top](#lumia--流映)
