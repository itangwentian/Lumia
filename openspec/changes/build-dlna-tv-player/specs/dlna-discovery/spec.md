# Spec Delta

## Purpose

在局域网内自动发现 DLNA 媒体服务器并把可连接设备呈现给用户，使用户不必输入地址即可进入媒体库；发现失败时给出可操作的恢复路径。

## ADDED Requirements

### Requirement: 局域网访问权限申请

应用 MUST 在发送发现报文前申请发现所需的网络权限；当系统要求本地网络授权（Android 17 且目标 API 37 及以上）时，MUST 申请 `ACCESS_LOCAL_NETWORK`。

#### Scenario: 首次进入时权限已授予

- **WHEN** 用户首次打开应用且所需网络权限已授予
- **THEN** 应用立即开始发现，不额外弹出与发现无关的提示

#### Scenario: 本地网络权限被拒绝

- **WHEN** 用户拒绝本地网络授权
- **THEN** 应用展示权限被拒绝的说明与重试入口，且不进入无限等待的扫描状态

### Requirement: SSDP 自动发现

应用 SHALL 在实际 Wi-Fi 或以太网接口向 `239.255.255.250:1900` 发送 `M-SEARCH` 并搜索 MediaServer；必要时补搜 `ssdp:all` 后按设备类型过滤。首轮搜索约 5 秒，收到有效响应后 MUST 立即展示设备而不等待首轮结束。

#### Scenario: 首轮返回一台服务端

- **WHEN** 首轮搜索在 5 秒窗口内收到一台 MediaServer 的响应
- **THEN** 该设备在收到响应后立即出现在设备列表，顶栏显示扫描状态

#### Scenario: 网络切换

- **WHEN** 用户从 Wi-Fi 切换到以太网或连接另一个接入点
- **THEN** 应用取消上一网络上的发现任务，并在新接口上重新发起发现

#### Scenario: 组播锁

- **WHEN** 应用在一轮 Wi-Fi 发现开始与结束时
- **THEN** 期间短时持有 MulticastLock 并在轮次结束后释放，不长期占用

### Requirement: 设备描述解析与去重

应用 SHALL 读取响应中的 `LOCATION` 描述文档，以 UDN 去重设备，定位 ContentDirectory 服务，并按 `URLBase` 或描述文档地址解析相对 `controlURL`。

#### Scenario: 同一设备多次响应

- **WHEN** 同一 UDN 在多个 LOCATION 或多次搜索中重复出现
- **THEN** 设备列表只保留一条记录，并指向可用的描述地址

#### Scenario: 相对 controlURL 解析

- **WHEN** 描述文档给出的 `controlURL` 为相对路径且未声明 `URLBase`
- **THEN** 应用以描述文档地址为基准解析出完整的控制地址并成功发起首次 Browse

### Requirement: 手动添加设备描述 URL

应用 SHALL 接受用户输入完整的设备描述 URL 作为发现失败时的补充入口，并在用户只输入 IP 时提示通常缺少端口与路径。

#### Scenario: 输入完整描述 URL

- **WHEN** 用户输入形如 `http://192.168.1.10:8200/rootDesc.xml` 的完整描述地址
- **THEN** 应用解析并添加该设备，与自动发现的设备一样可浏览

#### Scenario: 输入只有 IP

- **WHEN** 用户只输入 `192.168.1.10`
- **THEN** 应用提示仅输入 IP 通常缺少端口与路径，并保留用户输入以便修正

### Requirement: 发现失败的可操作提示

应用 SHALL 在发现超时或没有可连接设备时展示排查方向（同网段、访客网络、AP 隔离、组播、服务端开关），并提供重新扫描与手动输入入口。

#### Scenario: 超时无设备

- **WHEN** 首轮搜索结束且没有可用设备
- **THEN** 界面显示"正在查找局域网媒体库"的结束状态，并提供重新扫描、手动输入描述 URL 与网络排查说明

#### Scenario: 检查网络后重试

- **WHEN** 用户按提示修正网络后点击重新扫描
- **THEN** 应用重新发起发现并在发现到设备后刷新设备列表与顶栏状态（重新扫描入口位于首页遥控器「选项」键菜单中）
