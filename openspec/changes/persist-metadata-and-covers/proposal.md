# Proposal

## Why

影视元数据与封面虽然已经落盘缓存，但现有流程会主动丢弃已抓取成果：后台补全先删除旧缓存再抓取，一旦网络失败，原有资料会被"未找到"的负缓存覆盖；手动"更新封面等信息"只保留豆瓣完全匹配项，其余全部清理；负缓存没有任何回收上限；封面失败也没有累计次数约束。同时用户明确要求：抓取成果必须持久保存，重新扫描媒体库不得清除，只有同一部影片累计 50 次无匹配后才允许清理，期间只要成功匹配一次就必须把计数器归零。

## What Changes

- 缓存写入改为"成功后覆盖、失败只记次数"：抓取失败不再删除或覆盖已有的可用元数据与封面，仅更新未命中计数与时间。
- 新增持久化的连续未命中计数器：以影片缓存键为粒度，未命中 +1，任一来源匹配成功立即重置为 0，计数跨进程、跨重启保留。
- 清理策略收敛为唯一出口：计数达到 50 且该条目从未成功匹配时，才删除该条目的元数据负缓存与失败封面；其余条目（含全部成功条目）永不自动清理。
- 移除破坏性流程：后台补全不再先 `invalidate` 再抓取；"更新信息"不再批量剪除未完全匹配的缓存；重新扫描媒体库不触碰元数据缓存与封面索引。
- 缓存键版本升级不得造成数据丢失：旧版本键的成功条目 SHALL 迁移或继续可读，禁止用"升级即重建"的方式丢弃成果。
- 一次性封面纠错（如把 DLNA 缩略图来源的错误 Logo 清理掉）属于已完成的修复，后续数据库升级不得再以迁移为由删除成功抓取的封面。

## Capabilities

### New Capabilities

- `media-cache-persistence`: 规定抓取到的元数据与封面的持久化边界、连续未命中计数、以及"累计 50 次无匹配才清理、命中即归零"的清理策略。

### Modified Capabilities

（无）

## Impact

- 元数据缓存：`app/src/main/java/com/dlna/tvplayer/metadata/MediaCache.kt`、`MediaMetadataRepository.kt`、`MediaMetadata.kt`。
- 封面持久化：`app/src/main/java/com/dlna/tvplayer/cover/CoverStore.kt`、`CoverEngine.kt`、`CoverIndex.kt`。
- 持久化计数：`app/src/main/java/com/dlna/tvplayer/data/MediaDatabase.kt` 新增计数存储与版本升级。
- 首页补全与刷新入口：`app/src/main/java/com/dlna/tvplayer/ui/home/HomeViewModel.kt`、设置页清理入口。
- 单元测试：新增计数累加/归零、清理阈值、失败不覆盖、重扫不丢缓存等用例。
- 用户可见行为：重新扫描或刷新不会清空已抓取资料；只有连续 50 次无匹配的影片才会被回收。
