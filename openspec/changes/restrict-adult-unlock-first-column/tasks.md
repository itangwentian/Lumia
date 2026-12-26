# Tasks

## 1. 第一列判定策略

- [x] 1.1 新增隐藏目录解锁触发判定纯函数（`HomeUnlockPolicy.isFirstColumn(spanIndex, spanSize)`，仅 `spanSize == 1` 且 `spanIndex == 0` 返回真），并新增对应单测覆盖第一列海报、非第一列海报与整行条目；验证：`.\gradlew.bat testDebugUnitTest --tests "*HomeUnlockPolicyTest"` 通过
- [x] 1.2 在 `MainActivity` 中提取 `focusedGridChild()` 供 `isAtBottomFocusableRow()` 与 `isAtTopFocusableRow()` 复用；验证：编译通过且现有焦点相关单测不受影响

## 2. 解锁触发限制与文档

- [ ] 2.1 在 `MainActivity.canTriggerAdultUnlock()` 中叠加第一列判定（读取获焦网格子项的 `GridLayoutManager.LayoutParams` 并调用判定函数），其余原有条件与计数逻辑保持不变；验证：TV 上焦点位于底部行非第一列时下键不提示不解锁且按键不被吞，焦点在第一列时仍按原规则 8 次提示、12 次解锁
- [ ] 2.2 更新 `README.md` 中英文隐藏目录解锁说明，补充"焦点需位于影视列表第一列"的限制；验证：中英文说明均与新行为一致

## 3. 集成验证

- [ ] 3.1 运行完整单元测试与 Debug 构建（`.\gradlew.bat testDebugUnitTest assembleDebug`），验证：全部通过且无新增编译告警或失败

## Workflow follow-up

- 验证通过后按项目流程归档本次变更。
