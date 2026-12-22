# Tasks

## 1. 目录逐级归并与测试

- [x] 1.1 在 `HomeListBuilder` 恢复完整目录结构分组：以影片直接所属目录为初始分组，不限制分组层级；沿 `directoryParents` 追溯父链并保留环检测；父链在到达根目录前中断时保留可达分组，不向根容器合并；验证：单测覆盖深层目录独立成组、父链缺失与环保护情形。
- [x] 1.2 调整 `directoryGroups` 的归属计算：目录内视频少于 5 个时整体并入上一级目录，合并后仍不足 5 个继续向上合并，直到达到 5 个或没有上级目录，分组名取最终合并成功的目录名；顶层目录、根目录与成人隐藏目录不参与向上合并；验证：单测断言分组 key、标题、影片集合与顺序符合 `specs/tv-home-ui/spec.md` 各场景。
- [x] 1.3 更新 `HomeListBuilderTest` 中受阈值与层级规则影响的既有断言（少于 5 个并入父目录、合并达标停止、深层目录独立成组、多子目录合并达标、重复目录树去重等），并保留根目录/未分类兜底、虚拟目录过滤、成人隐藏与去重用例；验证：`.\gradlew.bat testDebugUnitTest --tests com.dlna.tvplayer.ui.home.HomeListBuilderTest` 全部通过。

## 2. 回归验证

- [x] 2.1 运行 `.\gradlew.bat testDebugUnitTest` 验证全量单测通过，且首页分组相关行为未影响继续观看、排序与去重。
- [x] 2.2 确认首页构建与分组展示链路无编译或类型问题（`.\gradlew.bat compileDebugKotlin` 通过），检查 `HomeListBuilder.build` 输出仍保持继续观看在前、各分组以目录标题开头。

## Workflow follow-up

- 审查通过后归档该 OpenSpec 变更并同步 `tv-home-ui` 规范。
