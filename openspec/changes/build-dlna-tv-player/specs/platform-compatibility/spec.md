# Spec Delta

## Purpose

保证应用能在旧版 Android 盒子与新 Android TV 上安装运行，并让解码、格式与分发许可的兼容性结论可复核、可追溯。

## ADDED Requirements

### Requirement: 最低版本与 ABI 保留

应用 MUST 以 API 22（Android 5.1）为首要兼容目标，同时支持新款 Android TV，并保留 `armeabi-v7a` 与 `arm64-v8a` 两种 ABI。

#### Scenario: 老盒子安装

- **WHEN** 小米盒子 MDZ-18-AA（Android 5.1 / API 22 / armeabi-v7a）安装该 APK
- **THEN** 应用安装成功并可启动，不出现因最低版本不匹配导致的安装失败

#### Scenario: 新设备安装

- **WHEN** 新款 Android TV（arm64-v8a）安装同一 APK
- **THEN** 应用安装并启动，选择对应的原生库架构

### Requirement: 依赖版本锁定

应用 MUST 逐个锁定依赖版本，并 MUST NOT 强行覆盖依赖声明的最低 SDK；依赖升级前 SHALL 核对合并后的 Manifest、原生库与实机安装结果。

#### Scenario: 依赖要求更高最低版本

- **WHEN** 某个候选依赖的最低 SDK 高于 API 22
- **THEN** 应用选择兼容版本或替代实现，不修改依赖的 `minSdk` 声明来强行兼容

#### Scenario: Manifest 合并检查

- **WHEN** 完成依赖配置后构建
- **THEN** 应用检查合并后的 Manifest 权限、入口与原生库，确认无冲突引入

### Requirement: 播放器兼容性矩阵

应用 SHALL 分别记录封装、编解码、分辨率、码率、音频与字幕的实测结果，并区分模拟验证、实机实测与待测状态；MUST NOT 承诺老设备流畅播放 4K、杜比视界或全部音频格式。

#### Scenario: 记录一类格式

- **WHEN** 某项格式已完成实机播放验证
- **THEN** 兼容性报告标注为实测，并记录硬解/软解与实际失败原因

#### Scenario: 未验证格式

- **WHEN** 某格式尚未在任何设备上验证
- **THEN** 兼容性报告明确标注为待测，不以推测结论填充

### Requirement: 分发许可与原生库合规

应用 MUST 在交付前核对第三方库与原生组件的分发许可、通知义务与源码义务，并 SHALL 在新设备上验证原生库的 16 KB 页兼容性。

#### Scenario: 交付许可清单

- **WHEN** 应用包含 LibVLC 等第三方组件
- **THEN** 交付物包含对应许可与通知文本，明确源码获取方式

#### Scenario: 新设备原生库验证

- **WHEN** 应用在新款设备上安装
- **THEN** 原生库加载成功，不出现页大小不兼容导致的崩溃

### Requirement: 构建与测试结果留痕

应用 SHALL 交付源码、Gradle Wrapper、debug APK、构建安装说明、字幕服务配置示例、许可清单、测试报告与已知限制，并记录 `assembleDebug`、`testDebugUnitTest`、`lintDebug` 的实际结果；未测项目 MUST 明确标注。

#### Scenario: 发布验证

- **WHEN** 进入发布验证阶段
- **THEN** 交付物列出三条命令的实际执行结果，以及未测项目与已知限制

#### Scenario: 测试数据边界

- **WHEN** 使用本地测试服务或测试媒体验证功能
- **THEN** 测试数据仅出现在 debug 构建，验收报告标明未完成的真实联调项
