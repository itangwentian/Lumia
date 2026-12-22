# Spec Delta

## Purpose

把 DLNA ContentDirectory 中的目录与视频索引成可浏览、可续播的本地媒体库，在索引未完成时也能快速进入浏览与播放。

## ADDED Requirements

### Requirement: 分页 Browse 与终止判定

应用 SHALL 从 ObjectID `0` 以 `BrowseDirectChildren` 开始分页拉取，每页请求 50 项，并按 `NumberReturned` 推进；MUST 结合 `TotalMatches`、空页与重复页判定结束，避免无限翻页。

#### Scenario: 正常翻页到最后一页

- **WHEN** 服务端返回 `NumberReturned` 小于请求数量或总数已到达
- **THEN** 应用停止对该目录的翻页并将结果写入索引

#### Scenario: 服务端总数不可信

- **WHEN** 服务端的 `TotalMatches` 与实际返回不一致或为 0
- **THEN** 应用以空页与连续重复页作为终止信号，不陷入死循环

### Requirement: DIDL-Lite 解析与安全限制

应用 SHALL 解析转义后的 DIDL-Lite，识别命名空间、`container`、`item`、`res`、`protocolInfo`、`duration`、`size` 与 `albumArtURI`；MUST 禁用外部实体并限制响应大小。

#### Scenario: 含转义内容的响应

- **WHEN** 服务端把 DIDL-Lite 作为转义字符串放在 SOAP 响应中
- **THEN** 应用正确还原并解析出条目，标题、时长、大小与封面字段可用

#### Scenario: 含外部实体的响应

- **WHEN** 响应中声明了外部实体或超出大小上限
- **THEN** 应用拒绝解析该响应并记录一次失败，不读取本地文件也不崩溃

### Requirement: 索引去重与目录防环

应用 MUST 以 UDN + ObjectID 作为媒体唯一键，并在扫描中防止目录循环重复入队。

#### Scenario: 服务端目录指向自身

- **WHEN** 某容器的子项中包含已经访问过的 ObjectID
- **THEN** 应用不再重复入队，索引中不产生重复条目

### Requirement: 缓存优先与后台刷新

应用 SHALL 先返回本地缓存并刷新当前可见目录，再在后台按广度优先扫描全库；每台设备最多 2 个并发请求。

#### Scenario: 二次进入已有缓存

- **WHEN** 用户进入一个已索引过的目录
- **THEN** 应用先展示缓存内容，再刷新该目录，界面不出现空白等待

#### Scenario: 扫描期间浏览其他目录

- **WHEN** 全库扫描进行中用户打开另一目录
- **THEN** 可见目录优先获得请求配额，扫描继续但不阻塞用户操作

### Requirement: 索引失效清理

应用 MUST 只在完整扫描成功后清理失效索引，扫描中途失败不得删除已有条目。

#### Scenario: 扫描被网络中断

- **WHEN** 完整扫描未结束就发生网络中断
- **THEN** 已缓存的媒体条目全部保留，用户仍可浏览与播放

#### Scenario: 完整扫描后发现条目消失

- **WHEN** 一次完整扫描成功且某条目不再出现在服务端
- **THEN** 该条目在索引中被标记清理，相关观看记录按离线规则保留

### Requirement: 资源择优与地址刷新

应用 SHALL 按 HTTP GET 可取、可解码、原始清晰度合适优先选择 `res` 地址，失败时尝试备用资源；播放前 SHALL 按需 `BrowseMetadata` 刷新过期地址，并保留 URL 编码与查询串。

#### Scenario: 同一影片多个资源

- **WHEN** 一条 item 提供多个 `res`
- **THEN** 应用选择满足上述优先级的地址，播放失败后可切换到备用地址重试

#### Scenario: 地址带查询串

- **WHEN** 资源地址包含编码字符与查询参数
- **THEN** 应用原样保留编码与查询串发起请求，不因规范化导致 404

### Requirement: 局域网明文 HTTP 约束

应用 MUST 仅对已确认的局域网资源允许明文 HTTP，校验目标主机与每次重定向，字幕服务强制 HTTPS。

#### Scenario: 资源被重定向到外部主机

- **WHEN** 内网资源返回指向局域网外主机的重定向
- **THEN** 应用拒绝跟随该重定向并提示资源不可用

### Requirement: 观看历史与设备离线

应用 SHALL 保存媒体键、播放位置、完成状态与更新时间；设备离线时 MUST 保留观看记录并显示重连入口。

#### Scenario: 服务端离线

- **WHEN** 某设备从局域网消失
- **THEN** 该设备的媒体与继续观看记录仍可见，卡片标注需要重连

#### Scenario: 资源地址变化

- **WHEN** 同一媒体键的资源地址更新但大小与时长未明显变化
- **THEN** 应用更新地址并保留原有播放进度
