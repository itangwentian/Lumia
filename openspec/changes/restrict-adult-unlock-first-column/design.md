# Design

## Context

见 proposal.md - Why。当前解锁入口位于 `MainActivity.dispatchKeyEvent`：下键按下时若 `canTriggerAdultUnlock()` 为真，则仅在 `repeatCount == 0` 时调用 `countAdultUnlockPress()` 并消费该键；否则重置连按计数并交由原有焦点逻辑处理。`canTriggerAdultUnlock()` 目前检查：存在锁定隐藏分组、尚未解锁、网格持有焦点、`isAtBottomFocusableRow()`。

首页网格使用 `ColumnGridLayoutManager(this, HomeListBuilder.COLUMNS)`，共 6 列；`spanSizeLookup` 规定 `HomeListItem.Poster` 占 1 列，其余整行条目（标题、继续观看、提示行）占满 6 列。`isAtBottomFocusableRow()` / `isAtTopFocusableRow()` 已各自实现从内部获焦视图向上找到网格直接子项的遍历。要求见 `specs/tv-home-ui/spec.md`。

## Goals / Non-Goals

**Goals:**

- 在既有触发条件上叠加"获焦项位于海报网格第一列"这一条限制。
- 保持原有计数、间隔、提示、解锁、滚动与重置逻辑完全不变。
- 判定规则可被单元测试直接验证。

**Non-Goals:**

- 不修改隐藏目录识别、隐藏分组装配与解锁状态管理。
- 不修改提示文案、连按次数或解锁后的滚动定位行为。
- 不新增设置项，不持久化解锁状态。

## Decisions

### 1. 第一列判定依据网格布局参数

- 取获焦项对应的网格直接子项（与现有底部行判定相同：沿父链向上直到父视图为 `homeGrid`），读取其 `GridLayoutManager.LayoutParams`。
- 仅当 `spanSize == 1`（海报项占单列）且 `spanIndex == 0`（该行最左列）时视为第一列。
- 不按 adapter 条目类型判断，也不把整行条目的 `spanIndex == 0` 当作第一列：整行标题/继续观看横排的 `spanIndex` 虽为 0，但 `spanSize == COLUMNS`，据此排除。
- 换行不完整的末行由 `GridLayoutManager` 仍从最左列开始排布，因此该行最左侧海报仍是 `spanIndex == 0`，与"第一列"语义一致。

### 2. 复用一个获焦网格子项定位函数

- 将 `isAtBottomFocusableRow()`、`isAtTopFocusableRow()` 中重复的"从获焦视图向上找网格直接子项"逻辑提取为私有方法 `focusedGridChild()`，新增的第一列判定复用同一结果，避免三处遍历逻辑分歧。

### 3. 判定策略独立为纯函数便于单测

- 新增 `ui/home/` 下的轻量判定函数（如 `HomeUnlockPolicy.isFirstColumn(spanIndex, spanSize)`）承载"单列 + 第 0 列"规则，`MainActivity` 仅负责取获焦子项的布局参数并调用它。
- 备选方案是直接在 `MainActivity.canTriggerAdultUnlock()` 内联比较 `layoutParams`，但 `MainActivity` 依赖完整 Android 运行时，无法为这条规则编写轻量单测；独立纯函数可沿用项目现有 `*Policy` + JUnit 单测的组织方式。

### 4. 不改动按键流转

- `canTriggerAdultUnlock()` 为假时沿用现状：`dispatchKeyEvent` 重置连按计数并返回 `super.dispatchKeyEvent(event)`，焦点不在第一列时的下键不会被吞掉，仍按既有焦点移动逻辑处理。

## Risks / Trade-offs

- [只认 `spanSize == 1` 会漏掉未来新增的跨列可解锁条目] → 当前需求只针对海报网格第一列；若未来新增列宽条目需同时调整策略函数与测试。
- [整行标题 `spanIndex == 0` 被误判为第一列] → 策略同时要求 `spanSize == 1`，并在单测中覆盖整行条目用例。
- [焦点位于海报内部子视图而非卡片根视图] → 沿用现有从获焦视图向上查找网格直接子项的遍历，取到的仍是整张海报项的布局参数。
