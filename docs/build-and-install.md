# 构建、安装与配置说明

## 1. 环境要求

- JDK 17（`compileOptions` 与 `kotlinOptions` 均为 17）。
- Android SDK Platform 36（`compileSdk = 36`，`targetSdk = 35`，`minSdk = 22`）。
- Gradle Wrapper 8.13（随仓库提供，无需本机安装 Gradle）。

## 2. 构建与测试命令

在仓库根目录执行：

```powershell
.\gradlew.bat assembleDebug --console=plain
.\gradlew.bat testDebugUnitTest --console=plain
.\gradlew.bat lintDebug --console=plain
```

- APK 产物：`app/build/outputs/apk/debug/app-debug.apk`
- 单测报告：`app/build/reports/tests/testDebugUnitTest/index.html`
- Lint 报告：`app/build/reports/lint-results-debug.html`

## 3. 安装

```powershell
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

- APK 包含 `armeabi-v7a`、`arm64-v8a` 与 `x86_64` 三种 ABI，支持 Android TV / 盒子及 x86_64 的 WSA（minSdk 22）。
- 应用使用横屏、触摸屏非必需，同时提供 320×180 dp TV 横幅、Leanback TV 与标准 Android 启动器入口；也可通过 `adb shell am start -n com.dlna.tvplayer/.ui.MainActivity` 启动。

## 4. 字幕服务配置

### 4.1 使用 OpenSubtitles（真实服务）

1. 在 OpenSubtitles 官网注册并申请 API Key。
2. 首页按遥控器「选项」键（菜单键）→「设置」，或直接进入字幕搜索页点击右上角「设置」，填入 API Key 与用户名后保存。
3. 播放影片 → 打开字幕面板 →「在线搜索」，首次会弹出隐私说明，确认后自动按片名查询。

说明：

- 搜索接口：`GET https://api.opensubtitles.com/api/v1/subtitles?query=...&languages=zh-cn,ze&order_by=download_count&per_page=20`（`zh-cn` 为简体中文，`ze` 为 OpenSubtitles 的中英双语代码）
- 结果只保留简体中文候选（含简中双语）；明确标注繁体的双语候选与繁体/英文候选会被过滤；压缩包内简繁并存时优先选择简体条目。
- 下载接口：先按搜索结果 `files[0].file_id` 调用 `POST /download` 获取临时链接，再立即下载；不把条目 ID 当作文件 ID。
- 凭据保存在应用私有 `SharedPreferences`（`tvplayer_settings`），不会写入日志，也不随源码提交。
- 401/403 提示 Key 无效或无权限；406 提示检查 Key 与 User-Agent；429 优先展示 `Retry-After` 秒数；请求超时为连接 10 秒、读取 20 秒。

### 4.2 未配置凭据时的行为

debug 与 release 构建保持一致：未配置 API Key 时不返回离线样例字幕，搜索页提示「未配置 OpenSubtitles API Key，请点击右上角“设置”填写后重试」；配置保存后返回搜索页会自动重新检索。

## 5. 目录与数据

- SQLite 数据库：`/data/data/com.dlna.tvplayer/databases/`（设备、媒体、观看进度、字幕绑定四表）。
- 字幕缓存：`/data/data/com.dlna.tvplayer/files/subtitles/<媒体ID>/`，总上限 100 MB，可在设置页手动清理。
- 卸载应用即清除全部本地数据与缓存。

## 6. 已知限制

- 当前构建未在真实 Android TV 盒子上执行完整验收（硬解/软解切换、多音轨、真实 DLNA 服务器互操作、OpenSubtitles 真实调用需实机验证），详见 `docs/test-report.md`。
- 字幕压缩包内有多个候选时，先按季集与语言筛选；仍不唯一时弹出列表由用户选择，不重复下载。
- 编码识别未提供低置信度手动切换入口；GB18030 与 Big5 依赖常用字命中率启发式判断。
- 内嵌字幕轨的选择状态不持久化，仅持久化下载字幕的绑定与偏移、关闭状态。
- 未实现 SMB、刮削、转码、AI 字幕，也不作为 DMR 被投屏。
