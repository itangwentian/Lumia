# Tasks

## 1. 分组路径标题

- [x] 1.1 在 `HomeListBuilder` 中新增按最终分组目录构建完整路径标题的逻辑：基于 `directoryChain` 取得可达非根父链并反转为顶级到最终目录顺序，各级标题非空取 trim 值、缺失目录名以"未分类"兜底，用 `" - "` 拼接；父链为空（根目录直接影片）回退为"根目录"；在 `directoryGroups` 输出分组时使用该路径标题，保持分组 key、归并逻辑与隐藏标记不变；验证：新增/更新 `HomeListBuilderTest` 中断言分组标题为 `"电影 - 动作 - 子分类"` 等完整路径，且归并结果、组顺序与影片集合与修改前一致。
- [x] 1.2 在 `HomeListBuilderTest` 覆盖标题边界场景：最终合并级目录决定路径截断位置（子目录并入后标题为父目录完整路径，深层达标目录标题包含全部可达层级）、顶层目录标题为自身名称、根目录直接影片显示"根目录"、中间层级缺标题时以"未分类"参与拼接、隐藏目录标题按路径拼接且仍固定在列表最后；验证：`.\gradlew.bat testDebugUnitTest --tests com.dlna.tvplayer.ui.home.HomeListBuilderTest` 全部通过。

## 2. 回归与校验

- [x] 2.1 运行 `.\gradlew.bat testDebugUnitTest` 验证全量单测通过，并确认首页分组展示、继续观看、去重与排序行为未被标题改动影响。
- [x] 2.2 运行 `openspec validate home-group-path-title --strict` 验证规格与任务文档结构有效、场景均包含 WHEN/THEN。

## Workflow follow-up

- 审查通过后归档该 OpenSpec 变更并同步 `tv-home-ui` 规范。
