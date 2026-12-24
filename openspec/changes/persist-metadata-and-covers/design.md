# Design

## Context

现状（详见 proposal.md - Why）：

- `metadata/MediaCache.kt` 以键的 SHA-256 命名，元数据存 `media_cache/meta/*.json`，封面原图存 `media_cache/covers/*`；`MediaMetadataRepository` 在抓取失败时写入 `found=false` 的负缓存，负缓存只有 6 小时"可用期"，文件本身永不回收。
- `MediaMetadataRepository.fetchIfMissing()` 先 `invalidate()`（删元数据 + `online:<key>` 封面）再抓取；`refresh()` 同样先删后抓；`clearUnstable()` 会把所有非"豆瓣完全匹配"的元数据与封面剪掉。三者都会造成已抓取成果丢失。
- 缓存键 `CoverRequest.cacheKey` 带有 `vNN:` 前缀，版本升级后旧键数据仍在磁盘但不可达，等同于丢失。
- 封面由 `cover/CoverStore.kt`（`filesDir/covers` + SQLite `covers` 索引）持久化，键来自稳定身份；`cover_failures` 表记录失败次数与冷却。扫描器 `library/MediaScanner.kt` 只改 `media` 表，不直接删封面。
- 数据库 `MediaDatabase` 当前版本 8，其中 v8 迁移为一次性纠正会删除 `DLNA_THUMBNAIL` 来源封面，属于已完成的历史修复。

## Goals / Non-Goals

**Goals:**

- 成功抓取的元数据与封面在重启、刷新、重扫、版本升级后仍然可用。
- 抓取失败只记未命中，不覆盖、不删除已有可用数据。
- 连续未命中计数持久化，命中一次立即归零。
- 自动清理只有一个出口：计数 ≥ 50 且从未成功匹配的条目。
- 重新扫描媒体库不触碰元数据缓存与封面索引。

**Non-Goals:**

- 不改变抓取来源、匹配算法与海报优先级（属于既有能力）。
- 不新增或改动手动清理入口；设置页现有行为不变。
- 不为磁盘占用引入额外配额或时间过期清理。

## Decisions

### 决策 1：用稳定内容键替代版本前缀键

`CoverRequest.cacheKey` 改为稳定的 `title#year`（剧集追加 `#tv{season}e{episode}`），版本不再进入键。

- 理由：版本前缀让每次升级都产生一批不可达的孤儿文件，是"升级即丢失"的根因；字段兼容已由 `MediaMetadata.readFrom()` 的默认值与 `isAccurateForRequest()` 校验保证。
- 备选：保留版本前缀并在读取未命中时枚举历史前缀。需要维护前缀清单，且每升一版仍会扩散文件，放弃。
- 迁移：首次读取新键未命中时，扫描 `meta` 目录一次并建立 `title+year(+season/episode) → 文件` 索引，命中旧 `vNN:` 条目则复制到新键，写入并校验成功后再删除旧文件；`online:<旧键>` 封面字节一并迁移。索引常驻内存，后续 O(1)。

### 决策 2：未命中计数落在 SQLite，而非元数据 JSON

新增表 `cache_misses(title_key TEXT PRIMARY KEY, miss_count INTEGER NOT NULL, last_attempt_at INTEGER NOT NULL)`，数据库版本升到 9。

- 理由：计数需要在没有元数据文件（首次即失败）时也存在，且要跨重启；与 `covers`、`cover_failures` 同库便于事务与清理查询。
- 备选：写进负缓存 JSON——首次失败才有文件，且负缓存被删后计数也丢失；SharedPreferences——不便按阈值查询与联表清理。

### 决策 3：抓取结果三态，只有"确定性无匹配"才计数

抓取返回值区分 `Matched` / `NoMatch` / `TransientError`。仅 `NoMatch` 使计数 +1；超时、HTTP 错误、服务器不可达等 `TransientError` 不计数。

- 理由：否则断网或服务器休眠期间会快速累加到 50，把正常缓存误删，与"不能丢失"直接冲突。
- 备选：所有失败统一计数。实现简单但违背持久化目标，放弃。

### 决策 4：失败不覆盖已有数据

- `getOrFetch`：仅在 `Matched` 时写入新元数据；失败时若已有可用条目则原样保留，仅在本地没有任何可用条目时写入 `found=false` 负缓存。
- `fetchIfMissing` / `refresh`：去掉前置 `invalidate()`，改为"强制重新抓取，成功才替换"；失败保留旧数据并计数。
- `clearUnstable()` 无调用方，直接删除；`MediaCache.prune()/clear()` 不再被任何自动流程调用。

### 决策 5：清理只有一个出口

新增缓存维护器（由 `MediaMetadataRepository` 持有，应用启动与每次计数变更后触发，单飞互斥）：

1. 查询 `cache_misses` 中 `miss_count >= 50` 的键；
2. 若该键存在 `found=true` 的元数据或任一成功封面，则跳过并把计数归零（视为曾成功，永久豁免）；
3. 否则删除该键的负缓存 JSON、`online:<key>` 封面字节，并删除对应 `cover_failures` 行，最后删除计数行。

封面本身（`covers` 索引 + `filesDir/covers` 文件）在成功保存后不再被任何自动流程删除；`cover_failures` 仍按成功即清除、达到阈值随上述清理删除。

### 决策 6：扫描与封面解耦

`MediaScanner`、`MediaStore.deleteRemoved/deleteOrphans` 只操作 `media` 表；封面键由身份解析（设备 UDN + objectId + 文件名），扫描不调用 `CoverStore` 的删除接口。后续数据库迁移不得删除 `covers` 中成功来源的记录（历史 v8 一次性纠错已完成，不再重复）。

## Risks / Trade-offs

- [三态改造涉及抓取器返回值与多处调用] → 先由 `CompositeMetadataFetcher` 与 `CoverEngine` 收敛出统一结果类型，仓库与封面引擎共享判定函数，避免各处自行解释 null。
- [50 次阈值可能让失败条目长期占用少量磁盘] → 负缓存 JSON 与封面索引体积极小；清理器在启动时运行且只扫计数达阈值的键，开销可控。
- [稳定键迁移首次需扫描 meta 目录] → 只发生一次并常驻内存索引；迁移在 IO 线程执行，不阻塞首屏。
- [计数语义被误用导致误删] → 明确"确定性无匹配"白名单，并为断网、超时、HTTP 错误编写"不计数、不删除"的回归测试。
- [回滚到旧版本] → 迁移采用"先写新键、校验可读后再删旧键"，回滚后旧版本会重新抓取，但不影响本项目正向升级的数据完整性。

## Migration Plan

1. 数据库 v9：新增 `cache_misses` 表，不修改既有表。
2. 首次启动执行稳定键迁移（幂等）：迁移 `meta` 与 `online:` 封面字节，成功后删除旧键文件；失败保留旧文件，下次重试。
3. 发布后观察一次清理日志，确认只清理计数达 50 的负缓存条目。
4. 回滚策略：代码回退后旧键文件可能已被迁移删除，旧版本会重新抓取；`covers` 索引与文件不受影响。
