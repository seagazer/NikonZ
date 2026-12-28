# 设计文档: NikonZ 1.0

日期: 2026-12-28
代码根包: `com.seagazer.nikz`

## 1. 总体架构

```text
app/src/main/java/com/seagazer/nikz/
├── protocol/    纯 JVM：PTP/IP、PTP/USB、数据集/EXIF/预览解析、遥控协议
├── usb/         Android USB Host：枚举、授权、attach/detach、bulk 管道
├── discovery/   相机 Wi‑Fi 网关直连候选、子网扫描、mDNS、Wi‑Fi SocketFactory
├── connection/  会话编排、GUID、重连、Wi‑Fi/USB 分支、遥控 API
├── transfer/    顺序下载队列、分块读取、续传、速度统计
├── remote/      实时取景循环、参数读写、对焦/快门/自拍/录像
├── data/        SharedPreferences、MediaStore 发布/查询、缩略图缓存、直方图、Wi‑Fi 锁
└── ui/          Material 3 界面与设计令牌
```

- 入口：`MainActivity` → `NikonStRoot`（主题/导航/查看器/BottomNavigation/SettingsSheet）→ `MainViewModel`。
- 依赖容器：`AppContainer` 创建 `AppPreferences`、`LocalGalleryRepository`、`ThumbnailStore`、`WifiPerfLock`、`CameraDiscovery`、`UsbCameraManager`、`CameraSessionManager`、`TransferEngine`。
- 所有 PTP 事务由传输层的命令锁串行化；相机 I/O 在 `Dispatchers.IO`，解码在 `Dispatchers.Default`，UI 状态在 `StateFlow`。

## 2. 连接

### 2.1 相机 Wi‑Fi AP（主路径）

1. 用户点击「搜索相机」（启动时不自动扫描）。
2. `WifiNetworks.cameraApEndpoint()` 在满足「未 validated 或 SSID 以 NIKON 开头」的 Wi‑Fi 链路上，取子网内网关（无网关且为 `192.168.1.x` 时取 `192.168.1.1`），直接以真实 PTP/IP 握手连接 `host:15740`。
3. socket 优先由对应 Wi‑Fi `Network.socketFactory` 创建，避免相机 AP 无互联网时默认路由走蜂窝。
4. 网关 TCP 不可达时回退 mDNS（`_ptp._tcp` / `_nikon._tcp`）与 `CameraDiscovery.scanFirstSubnet()`（绑定源地址的子网扫描，15740 端口）。
5. 标准对象模式下直接 `GetDeviceInfo` + 列表，不需要主机配对。

### 2.2 USB（PTP/USB）

1. `UsbCameraManager` 枚举尼康 VID `0x04B0` 与 Still Image 类（0x06 / 子类 1 / 协议 1）设备，申请系统 USB 权限。
2. `PtpUsbConnection` 在 12 字节 PIMA 15740 容器上实现 `PtpTransport`：`OpenSession` txid 0，后续递增；`0x201E` 残留会话先 `CloseSession` 再重试。
3. `AndroidUsbPtpPipe` 将 `bulkTransfer` 限制在 16 KB 以内。
4. 检测到 USB 相机时连接页进入 USB 优先模式；连接后的列表/缩略图/查看/传输/本地图库复用同一套上层逻辑。

### 2.3 PTP/IP 协议层

- 8 字节小端帧头（长度 + 类型），命令通道 + 事件通道双 TCP。
- `InitCommandRequest/Ack` → 等待约 650 ms → 建立事件通道 → Probe/Ping ↔ Pong → `OpenSession`。
- `NikonCameraClient` 封装标准对象模式：`0x1004`、`0x1007`、`0x9805`、`0x1008`、`0x90C4`、`0x100A`、`0x101B`、`0x9431`、`0x1009`。
- 断线后同一 GUID 重连；手动断开不自动重连。

## 3. 传输引擎

- 单 worker 顺序执行（`TransferEngine`），状态：排队中 / 准备中 / 下载中 / 重试中 / 保存中 / 已暂停 / 已完成 / 失败。
- 初始分块 8 MB（`0x101B`），相机返回短块时自适应为实际长度；`0x101B` 被拒切 `0x9431`，仍失败切整文件 `0x1009`（最多重试 2 次）。
- 断线保留已写前缀，单任务最多重连 4 次（总预算 25 s），从 `.part` 当前长度续传；协议错乱回滚当前分块。
- 暂停保留 `.part`；取消移除任务并删除 `.part`；失败任务可重试或清理。
- 批次汇总只统计当前批次任务（`batchIds`）；速度使用 2 秒窗口。
- 已下载判定：`Completed` 任务或 `Pictures/NikonST/` 中同名同大小文件；本地删除后可重新下载。
- 传输中屏幕常亮；Wi‑Fi 链路持有 `WIFI_MODE_FULL_LOW_LATENCY` 锁（USB 不持有）；缩略图/预览/查看器加载在传输期间让路。

## 4. 相册、预览与查看器

- 相机相册：3 列 `LazyVerticalGrid`，日期标题跨整行，筛选 Chip（全部/照片/RAW/视频），多选/全选/刷新，自动隐藏滚动条。
- 缩略图：`ThumbnailStore` 内存 + 磁盘缓存；方向取原图 EXIF（`ExifReader`），机身缩略图无 EXIF 时读取原图前缀并缓存 `.ori`。
- 预览：JPEG 取 256 KB 头解析 MPF 取最大内嵌预览；RAW 取 512 KB 预览头解析内嵌预览；随后按 1 MB 分块拉全图（`MAX_VIEWER_BYTES = 48 MB`），可在分块边界取消。
- 查看器：`HorizontalPager` + `detectTransformGestures`（1–5×、双击 2.5×/复位、放大后平移）；超基础分辨率时按堆预算解码全分辨率位图；`PhotoHistogramPanel` 右上角绘制 RGB 直方图（仅照片）；底部信息面板为嵌套滑动单页（概要/操作 + EXIF 明细，返回键先收起）。
- 本地查看器：`ImageDecoder` 解码本地 JPEG 到目标尺寸，RAW 取内嵌 JPEG；支持全分辨率放大、共享元素过渡、打开/分享/删除。

## 5. 遥控拍摄

- `RemoteControlManager`：进入页签自动 `StartLiveView`（`0x9201`），循环 `GetLiveViewImage`（`0x9203`，帧间隔约 90 ms），离开/断开发送 `EndLiveView`（`0x9202`）。
- 触摸对焦：`ContentScale.Fit` 实际图像区域归一化 → `ChangeAfArea`（`0x9205`）→ `AfDrive`（`0x90C1`）；帧头 AF 区域优先用于绘制对焦框。
- 快门：可选 `AfDrive` 后 `InitiateCaptureRecInMedia(0x9207)`，失败依次回退单参、`0x100E`；支持关/2/5/10 s 自拍倒计时。
- 录像：`ChangeApplicationMode(0x9435)` + `0x920A` / `0x920B`，best-effort。
- 属性：`GetDevicePropDesc`（`0x1014`）枚举、`GetDevicePropValue`（`0x1015`）读取、`SetDevicePropValue`（`0x1016`）data-out 写入；快门双源 `0x500D` + `0xD100` 并回读确认。
- 曝光模式锁定（`ExposureModeRules`）：A 锁快门、S 锁光圈、P/AUTO 同时锁快门与光圈、M 全开；锁定/只读项 UI 显示锁标。
- `opLock` 串行化调参写入、对焦、快门、录像与重读；传输进行中不自动开启取景。

## 6. 数据与落盘

- `AppPreferences`：主题、GUID、主机名、配对记录（内部状态）、上次连接端点、本地时间线开关。
- `.part` 临时文件：`filesDir/pending/<cameraKey>_<handle>_<size>_<fileName>.part`；14 天清理。
- 发布：按 MIME 选择 `MediaStore.Images` / `MediaStore.Video`，`RELATIVE_PATH=Pictures/NikonST/`，`IS_PENDING` 写入后置 0，重名自动加序号。
- 本地图库查询：`MediaStore.Files` 按 `RELATIVE_PATH LIKE 'Pictures/NikonST/%'` 过滤图片/视频，按拍摄时间/修改时间降序。

## 7. 界面与主题

- `Theme.kt` 集中设计令牌：`AppDimens`、`AppShapes`、`AppOverlays`、`AppMotion`、`Typography`。
- 5 个底部页签：连接 / 相机 / 遥控 / 传输 / 本地；全屏查看器；设置 `ModalBottomSheet`。
- 主题：跟随系统 / 浅色 / 深色（持久化）；单一暖金强调色；无外部字体/CDN。
- 自适应图标：背景纯黑 + 径向暖金辉光；前景白色单线 Z；monochrome 层供 Material You 着色。

## 8. 安全与隐私

- 权限：`INTERNET`、`ACCESS_NETWORK_STATE`、`ACCESS_WIFI_STATE`、`CHANGE_WIFI_STATE`、`CHANGE_WIFI_MULTICAST_STATE`、`NEARBY_WIFI_DEVICES`；无存储权限、无定位权限。
- 无云端、无账号、无统计 SDK；协议流量仅发生在手机与相机之间。
- USB 使用系统授权弹窗与 `PendingIntent` 授权广播（`FLAG_MUTABLE` where required）。

## 9. 测试

- 纯 JVM 测试 112 项：协议数据集/EXIF/嵌入预览、PTP/IP 与 PTP/USB 进程内 mock 集成、传输引擎故障注入/续传/暂停/取消/批次、子网与相机 AP 选择、直方图、视频进度时钟、滚动几何与 UI 格式化。
- `./gradlew :app:testDebugUnitTest :app:lintDebug :app:assembleDebug` 通过（lint 0 errors）。
- 真机验证：所有功能已在尼康 Z6II 真机验证。
