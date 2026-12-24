# Tasks

## 1. 稳定缓存键与旧键迁移

- [x] 1.1 将 `CoverRequest.cacheKey` 从 `vNN:title#year` 改为稳定键 `title#year`（剧集追加 `#tv{season}e{episode}`），验证：`OnlineCoverFetcherTest` 与相关单测全部通过，且新增断言确认键不再含版本前缀
- [x] 1.2 在 `MediaCache` 增加旧键索引与迁移：新键未命中时按 `title+year(+season/episode)` 找到 `vNN:` 旧条目，复制到新键并校验可读后再删除旧文件，验证：新增单测覆盖"旧键成功条目迁移后新键可读、旧文件已清理"
- [x] 1.3 迁移幂等与失败保护：写入失败或校验失败时保留旧文件供下次重试，验证：单测模拟只读目录/校验失败，断言旧文件仍在且新键未写入半成品
- [x] 1.4 同步迁移 `online:<key>` 封面字节与 `MediaMetadata` 内的 key 字段，验证：单测断言迁移后封面字节与元数据 key 一致指向新键

## 2. 未命中计数与抓取结果三态

- [x] 2.1 数据库升级到 v9，新增 `cache_misses(title_key, miss_count, last_attempt_at)` 表与访问接口，验证：迁移单测确认旧库升级后表存在、既有数据不受影响
- [x] 2.2 将元数据与封面抓取结果统一为 `Matched` / `NoMatch` / `TransientError` 三态，验证：新增单测覆盖"无匹配"与"网络超时/HTTP 错误"分别归类
- [x] 2.3 实现计数服务：`NoMatch` 时 `miss_count+1`；任一来源 `Matched` 时归零，验证：单测覆盖连续三次无匹配累加为 3、成功后归零、进程重建后计数保留
- [x] 2.4 `TransientError` 不计数，验证：单测断言超时与 HTTP 失败后计数保持不变

## 3. 非破坏性刷新与补全

- [x] 3.1 `getOrFetch` 仅在 `Matched` 时写入；失败时已有可用元数据保持不变，验证：单测"已有简介后抓取失败，简介与演员表仍在"
- [x] 3.2 `fetchIfMissing` 与 `refresh` 去掉前置 `invalidate()`，失败保留旧数据，验证：单测"强制刷新失败后旧元数据与 `online:` 封面字节均未删除"
- [x] 3.3 删除无调用方的 `clearUnstable()`，并确认自动流程不再调用 `MediaCache.prune()/clear()`，验证：全局检索无调用点，`.\gradlew.bat :app:testDebugUnitTest --offline` 通过

## 4. 50 次阈值清理

- [x] 4.1 实现缓存维护器：仅当 `miss_count >= 50` 且该键无 `found=true` 元数据、无成功封面时，删除负缓存 JSON、`online:<key>` 封面与对应 `cover_failures` 行，验证：单测覆盖 49 次不删、50 次删除、曾成功条目满 50 次仍保留
- [x] 4.2 清理触发时机：应用启动后与每次计数变更后触发，单飞互斥避免并发重复执行，验证：单测并发触发两次仅执行一次清理
- [x] 4.3 清理日志只包含键哈希与计数、不含片名与 URL 凭证，验证：单测捕获日志字段并断言不含凭据

## 5. 封面持久化与扫描隔离

- [x] 5.1 为 `CoverTarget` 补充标题缓存键，使封面成功时同步归零该影片计数，验证：单测"封面保存成功后计数归零"
- [x] 5.2 扫描与封面解耦回归测试：模拟 `MediaStore.deleteRemoved/deleteOrphans` 删除条目后，`covers` 索引与 `filesDir/covers` 文件保持不变，验证：新增单测断言删除前后封面记录与文件数量一致
- [x] 5.3 确认数据库升级逻辑不再删除成功封面（历史 v8 一次性纠错除外），验证：审阅 `MediaDatabase.onUpgrade` 并新增迁移测试断言 `covers` 行数在 v8→v9 升级后不变

## 6. 集成验证

- [x] 6.1 运行 `.\gradlew.bat :app:testDebugUnitTest --offline`，验证：全部单测通过
- [x] 6.2 构建并部署 TV，触发一次重新扫描，验证：`files/media_cache/meta` 与 `files/covers` 文件数量不减少，首页封面与简介保持
- [x] 6.3 TV 断网后对同一影片多次触发刷新，验证：元数据与封面仍显示，`cache_misses` 计数不增长

## Workflow follow-up

- 实现完成并通过评审后，执行 `openspec archive persist-metadata-and-covers` 归档本次变更。
- 归档后确认主规格 `openspec/specs/media-cache-persistence/spec.md` 已生成且包含 Purpose。
