# Design

## Context

当前播放实现集中在 [PlayerActivity.kt](../../../app/src/main/java/com/dlna/tvplayer/ui/player/PlayerActivity.kt)：页面直接创建并持有 `LibVlcEngine`，`LibVlcEngine` 在构造时即把唯一的 `VLCVideoLayout` 挂到 `MediaPlayer`，页面 `finish()` 后在 `onDestroy()` 释放引擎；媒体元数据、资源地址刷新、进度与字幕偏移写回由 `PlayerViewModel` 完成。返回键在控制栏与字幕面板关闭时直接结束播放。

现有约束：

- `minSdk 22`，目标设备包含 API 22 / `armeabi-v7a` 老盒子；系统画中画（`PictureInPicture`）需要 API 26+ 且电视端支持不一致，不能作为方案。
- 首页 `MainActivity`、媒体源 `LibraryActivity`、设置 `SettingsActivity`、播放页 `PlayerActivity`、字幕搜索 `SubtitleSearchActivity` 是独立 Activity；输入只有五向遥控器。
- 既有规格要求字幕搜索、硬解失败软解回退、seekable 判定、续播规则保持有效；`subtitle-playback` 依赖不重建播放器即可切换字幕。
- 不新增权限（尤其不使用需要授权的悬浮窗权限）与依赖。

动机与行为契约见 [proposal.md](proposal.md) 与 `specs/`。

## Goals / Non-Goals

**Goals:**

- 播放会话跨页面存活：返回进入小窗、切页、重选当前视频恢复全屏均使用同一引擎与同一解码会话，不重新加载媒体。
- 视频输出可在不同页面的 `VLCVideoLayout` 之间安全交接，同一时刻只有一个输出承载处于绑定状态。
- 重选当前视频严格按 `mediaId` 判定并跳过元数据准备、资源刷新、续播提示与重新起播。
- 进度、字幕绑定/校时/轨道选择与小窗状态由会话统一持有，页面仅负责渲染与输入。

**Non-Goals:**

- 不实现系统画中画、跨应用悬浮播放或悬浮窗权限。
- 全屏模式下退到后台只暂停播放并保存进度，保留会话与引擎，不重建或恢复小窗。
- 不增加小窗内控制栏、焦点入口、拖动缩放、双击或长按交互。
- 不调整首页列表结构、焦点算法、字幕搜索流程与软解回退策略。

## Decisions

### D1：应用级 `PlaybackSession` 取代页面持有的播放生命周期

在 `AppContainer` 中新增单例 `PlaybackSession`（`playback` 包），持有唯一的 `PlayerEngine`、媒体上下文（`mediaId`、标题、资源地址、起播位置、字幕绑定、续播提示标记）、实时状态（位置、时长、播放/暂停、seekable、轨道变更计数、错误）与模式状态（`NONE` / `FULLSCREEN` / `MINI`），通过 `StateFlow` 向页面暴露。

- `PlayerViewModel` 中与播放会话强相关的职责（`prepare`、`refreshResourceUrl`、`saveProgress`、字幕偏移/关闭写回）迁入会话；`PlayerActivity` 不再拥有引擎生命周期，只观察会话状态并渲染控件。
- 引擎创建一次并在会话内复用；切换影片或彻底退出时停止并释放，不保留多个解码器。
- 选择理由：播放必须跨越 `PlayerActivity` 销毁与多个承接页面的生命周期，且重选当前视频要求引擎、位置、字幕轨实例全部原样保留；若仍由 Activity/ViewModel 持有，重进页面必然重新加载。
- 备选：保留 `PlayerActivity` 不销毁并缩成小窗窗口。放弃原因：Activity 窗口仍占据顶层输入与焦点，无法让底层首页正常交互，且电视端对窗口缩放支持不可控。

### D2：`PlayerEngine` 支持运行中挂载/卸载视频输出

`LibVlcEngine` 改为构造时不绑定输出，新增输出绑定能力（等价于在会话控制下调用 `attachViews` / `detachViews`）：

- 挂载时记录当前输出视图并执行 `attachViews(layout, null, true, false)`（保持现有字幕渲染参数）；卸载时只解除该视图，不停止 `MediaPlayer`、不释放 `Media`。
- 重新挂载到另一输出视图后播放继续，音频不中断，视频在目标视图恢复渲染。
- `release()` 时若仍有绑定视图先卸载，再停播释放。
- 会话维护唯一绑定所有者（如 `owner: Activity` + `layout`）：任一新所有者绑定前先卸载旧所有者；旧页面 `onPause/onStop` 卸载时仅当所有者匹配才生效，避免交接竞态误卸新输出。

选择理由：同一解码会话切换全屏与小窗的最直接方式就是热切换输出视图；LibVLC 已暴露 `attachViews`/`detachViews`，无需重建 `MediaPlayer`。

备选：把会话持有的单个 `VLCVideoLayout` 实例在各页面容器间搬移（先 `removeView` 再加入新容器）。作为真机验证失败时的回退方案保留：该方式同样不重载媒体，但需跨窗口复用 View 上下文，风险是布局参数与主题依赖旧 Activity。

### D3：可复用 `MiniPlayerHost` 作为顶层页面的小窗承载

新增 `res/layout/view_mini_player.xml`（容器 + 边框 + `VLCVideoLayout`）与轻量承载类 `MiniPlayerHost`：

- 在 `MainActivity`、`LibraryActivity`、`SettingsActivity` 的根 `FrameLayout` 最上层加入同一承载布局，默认 `GONE`。
- 尺寸为屏宽约 24%、固定 16:9（1080p 约 460×260 dp 内按安全边距收敛），位于右下角并避开 5% 安全边距；视频通过 `VLCVideoLayout` 等比居中显示。
- 整个小窗设置不可聚焦、不可点击、不转发按键（`descendantFocusability=blocksDescendants`），不参与页面焦点导航，不遮挡遥控器事件分发。
- 可见性由会话状态与页面生命周期共同决定：当前处于前台的顶层页面在 `onStart/onResume` 发现 `mode == MINI` 时显示并绑定小窗输出；其他页面 `onPause/onStop` 卸载自己并隐藏。全屏页存在时顶层页面已停止，因此不会同时出现小窗与全屏两份画面。
- 选择理由：无需权限、不跨应用，符合"应用内小窗"；页面内叠加即可保持各自列表、焦点与滚动逻辑不变。
- 备选：`WindowManager` 悬浮窗。放弃原因：需要悬浮窗权限且会跨应用显示；备选：在每个页面内嵌独立迷你播放器。放弃原因：会重建引擎，违反单一会话要求。

### D4：入口与返回语义改造

- `PlayerActivity.start(context, mediaId)` 签名不变。`onCreate` 不再无条件准备媒体，而是请求会话 `openFullscreen(mediaId)`：
  - 若会话当前 `mediaId` 相同且处于 `MINI`（或已有可继续会话）→ 只切换模式为 `FULLSCREEN` 并由本页绑定输出，跳过媒体查询、资源地址刷新、续播提示与 `engine.load`，直接按会话当前位置与播放/暂停状态渲染。
  - 否则视为新影片：会话先保存并停止/释放旧会话，再按原有 `PlayerViewModel.prepare` 与 `refreshResourceUrl` 逻辑加载新影片并从其续播位置起播。
- 返回键：沿用"面板 → 控制栏 → 其余"的逐层退出；面板与控件均关闭时调用会话 `enterMini()`，保存进度、切换模式为 `MINI`、由播放页卸载输出后 `finish()`，不触发引擎释放。下一承接页面恢复前台时按 D3 显示小窗。
- 全屏关闭按钮不再是单纯 `finish()`，改为调用会话 `exitAndRelease()`：保存进度、停止并释放引擎、清除会话与模式后关闭页面。
- 页面 `onDestroy` 只负责卸载输出与移除监听，不释放会话引擎；字幕搜索结果回调、面板构建继续从会话读取字幕状态。
- 选择理由：保持所有选片入口（首页海报卡、继续观看卡、媒体源列表）不改调用方即可获得"打断 / 无缝恢复"语义，判定只依赖 `mediaId`。

### D5：会话持有进度、字幕与播放上下文

- 进度保存统一由会话在引擎回调与生命周期事件中执行：沿用 `PlaybackProgress` 的 15 秒间隔、30 秒门槛、95% 看完与跳转后立即退出保存目标位置的规则；进入小窗、退出小窗、打断、播放结束/失败、进入后台均强制保存一次。播放页不再重复持久化，避免小窗交接瞬间旧页面 `onDestroy` 用旧状态覆盖新进度。
- 字幕文件挂载、内嵌字幕轨选择、偏移、自动选择中文轨标记、当前音轨均由会话保存；返回全屏只重建控件展示，不重新挂载字幕、不重置偏移。切换新影片时清空这些上下文。
- 结束与失败：`Ended` 时按看完规则保存并由会话 `exitAndRelease()`；`Failed` 时保存当前进度，若为 `MINI` 模式则关闭小窗并通过消息流提示失败原因，若为 `FULLSCREEN` 保持现有错误展示。

### D6：应用后台识别与小窗回收

`TvPlayerApp` 注册 `ActivityLifecycleCallbacks` 维护前台 Activity 计数：

- 计数从 1 归零即应用离开前台并调用会话后台回收：`MINI` 模式暂停、保存进度、释放引擎、清除会话（小窗随状态隐藏），回到前台不自动重建小窗，重选该影片按保存位置全屏续播；`FULLSCREEN` 模式暂停播放并保存进度，保留会话与引擎，回到前台停在上次位置可继续播放。
- 计数用于区分应用内切页与真正退到后台；应用内切页计数不归零，不会误触发暂停或回收。
- Activity 之间的正常切换（如首页进入播放页）计数不归零，不会误触发回收。
- 选择理由：以应用级计数区分"应用内切页"与"真正退到后台"，避免首页 `onStop` 被启动播放页误判。

### D7：模式状态机与互斥

会话模式只允许以下迁移，每个状态不变量由会话保证：

- `NONE → FULLSCREEN`：选片起播。
- `FULLSCREEN → MINI`：返回键进入小窗（控件与面板已关闭）。
- `MINI → FULLSCREEN`：重选当前 `mediaId`，不重载；`MINI → FULLSCREEN(新影片)` 先保存并停止旧会话再加载。
- `FULLSCREEN → NONE`：关闭按钮、播放结束、失败。
- `MINI → NONE`：选择其他视频（先 `NONE` 再进入新 `FULLSCREEN`）、播放结束、失败、应用退后台。
- 任意时刻最多一个引擎、一个输出绑定所有者、一个可见小窗。

## Risks / Trade-offs

- [LibVLC 在 API 22 老盒子上反复 `detachViews` / `attachViews` 可能出现黑屏、Surface 异常或无法恢复渲染] → 在风险阶段优先用真实视频在 MDZ-18-AA 与新设备验证"全屏→小窗→全屏→切页"多次往返；若不可用，切换为 D2 回退方案（会话持有单个 `VLCVideoLayout` 在页面容器间搬移），仍保持不重载媒体；两者都失败时再评估用保存位置重建引擎并记录与规格的差异，不静默降级。
- [播放页销毁与新页面恢复之间存在输出卸载间隙，可能短暂黑帧或音频继续而无画面] → 会话绑定所有者机制避免双输出与误卸载；承接页面在 `onStart` 尽早绑定并隐藏占位，真机确认间隙可接受且不出现进度跳变。
- [小窗叠加在列表上遮挡右下角卡片或拦截遥控器焦点] → 小窗不可聚焦、不消费按键，尺寸收敛在安全边距内；在首页与媒体源页验证方向导航、确认选片与滚动到底部均正常，必要时通过列表底部内边距避免卡片被完全遮挡（不改变列表结构）。
- [进度与字幕状态在页面与会话间双写导致覆盖或字幕重复挂载] → 写回与字幕挂载只保留会话一处入口；播放页仅渲染；验证小窗中打断后进度、字幕偏移与音轨与操作时一致。
- [重选当前影片误走新片加载，出现从头播放或续播提示] → 以 `mediaId` 严格匹配且要求会话处于可继续状态；验证播放中/暂停中/有字幕偏移三种场景均无缝恢复。
- [老盒子内存与解码压力] → 始终只保留一个 `PlayerEngine`，新片与后台均显式释放；不引入第二解码实例。

## Migration Plan

- 无数据库结构变更，无持久化数据迁移。
- 现有单 Activity/多 Activity 结构不变，仅调整播放会话归属与新增小窗承载视图；可逐步落地：先改造引擎输出热挂载与会话，再接入播放页与小窗承载，最后补齐后台回收与真机验证。
- 回滚策略：移除小窗承载与后台回收，恢复 `PlayerActivity` 直接创建/释放引擎与返回 `finish()` 的旧路径；代码集中在 `playback` 会话与播放/首页相关页面，不影响媒体库、字幕搜索与设置的数据层。
