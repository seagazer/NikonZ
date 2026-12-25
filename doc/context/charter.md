# 项目章程: ZSpeed 1.0（原 NikonSpeed / NikonST）

日期: 2026-12-21（2026-12-22 增量：USB 有线连接 R22/ADR-016；2026-12-22 遥控增量：新增「遥控」控制模块 R23/ADR-017）。来源: 用户一次性授权「自主分析 SnapBridge 功能需求、设计方案并实现 Android App」(user, 2026-12-21)；**拓扑更正 (user, 2026-12-21)**：正确流程是相机点击 Wi‑Fi 连接 → 与智能设备建立 Wi‑Fi 连接 → 相机显示 SSID 和密码 → 手机连接相机提供的 Wi‑Fi → 打开 App；**USB 增量 (user, 2026-12-22)**：Z6II 等老机器 Wi‑Fi 传输上限低，新增 USB 连接方式，其他模块功能保持一致，先调研尼康 USB 方案再基于当前实现扩展；**遥控增量 (user, 2026-12-22)**：「调研一下snapbridge控制相机的功能，在当前app中新增一个控制模块，可以实现app可以远程操控相机功能」。

## 1. 背景与问题

尼康官方 SnapBridge 覆盖蓝牙常连、自动 2MP 回传、原图下载、遥控拍摄等大量能力，但实际传图链路慢且不好用。用户希望保留最核心、最高频的场景——**相机开启 Wi‑Fi 连接（相机作为热点显示 SSID/密码），手机连接相机 Wi‑Fi，打开 App 预览相机照片并勾选下载原图**——把它重做成一个传输快、传输稳定、MD3 风格的独立 Android 应用。

> 早期设计曾误把「手机开热点、相机加入手机热点（STA/连接到 PC）」当作主流程；用户于 2026-12-21 明确纠正为**手机连接相机 Wi‑Fi（相机 AP）**。v1.0 已按纠正后的流程重写引导、默认发现/连接路径、模拟相机默认模式与验证；原 STA/直读/配对路径保留为兼容分支（见 ADR-010）。

## 2. 目标

| 编号 | 目标 | 说明 |
|---|---|---|
| G1 | 核心流程完整 | 相机开启 Wi‑Fi 连接并显示 SSID/密码 → 手机连接相机 Wi‑Fi → 打开 App 自动发现并连接 → 相机相册缩略图/大图预览 → 勾选下载原图 → 本地图库查看/分享 |
| G2 | 传输快 | 主路径走标准 PTP 对象模式：`0x9805` 一次取全卡元数据、`0x90C4` 大缩略图、`0x101B` 8 MB 分段流式下载；兼容直读模式用 `0x9434` + `0x9431` 8 MB 分段。避免逐文件 RTT 与小包往返。 |
| G3 | 传输稳 | 扫描与 PTP/IP socket 绑定 Wi‑Fi 源地址（相机 Wi‑Fi 无互联网、Android 默认路由可能留在蜂窝）；命令/事件双通道 + 心跳；8→4→2→1→0.5 MB 分块降级；`.part` 临时文件断点续传；断线自动重连后从已落盘偏移继续；失败可手动重试；**暂停保留进度可恢复，取消直接清理任务并删除已下载部分**；顶部汇总只统计本次传输批次；传输期间保持屏幕常亮并给缩略图加载让路。 |
| G4 | MD3 UI | Jetpack Compose + Material 3：NavigationBar、TopAppBar、Card、FilterChip、FilledButton、ModalBottomSheet、Dialog、Badge、LinearProgressIndicator、ListItem、SegmentedButton；暖金色单一强调色；主题设置（跟随系统/浅色/深色）；系统字体；ZSpeed 新自适应图标（背景/前景/单色层）。 |
| G5 | 可验证、可复现 | 纯 JVM 协议核心 + 可注入故障的模拟尼康相机；JVM 单测/集成测试 + Android 模拟器真实安装 E2E；文档与证据分级。 |
| G6 | USB 有线连接（2026-12-22 增量） | Android USB Host 直连 PTP USB 相机（PIMA 15740 容器，尼康 VID 0x04B0 / Still Image 类），绕过 Z6II 2.4 GHz Wi‑Fi 上限；相册/预览/下载/暂停取消/续传/本地图库/设置与 Wi‑Fi 完全一致（ADR-016）。 |
| G7 | 遥控控制（2026-12-22 遥控增量） | 「遥控」页签：实时取景（`0x9201/0x9203/0x9202`）、点击对焦与 AF（`0x9205/0x90C1`）、快门与自拍（`0x90C1`+`0x9207`/`0x100E` 回退）、曝光参数（拍摄模式/快门/光圈/ISO/曝光补偿/白平衡，`0x1014/0x1015/0x1016` + `0xD100` 双源快门）、录像 best-effort（`0x9435/0x920A/0x920B`）；Wi‑Fi 与 USB 共用；调研与协议依据见 `snapbridge-control-research.md`（ADR-017）。 |

## 3. 范围

**做（v1.0）**
- 相机 Wi‑Fi 直连（相机 AP）发现：本机 IPv4 子网绑定源地址扫描 15740（`192.168.1.1` 优先）+ mDNS 辅助（2026-12-22 起移除手动输入 IP 入口）。
- USB 有线连接（2026-12-22 增量）：`UsbCameraManager` 枚举尼康/PTP USB 相机并申请系统授权；`PtpUsbConnection` 实现 PIMA 15740 PTP/USB 容器协议（无配对、无 0x952B）；抽取 `PtpTransport` 使 `NikonCameraClient`/`CameraSessionManager`/`TransferEngine`/查看器/本地图库全部复用；连接页新增 USB 入口、检测卡片、引导与 USB 提示。
- PTP/IP 双通道握手、会话、心跳；GUID 持久化。
- 标准 PTP 对象路径（主路径）：`0x9805` 批量元数据 + `0x1008` 逐条兜底 + 目录递归；`0x90C4`/`0x100A` 缩略图；`0x101B` 分段下载（8 MB 起步，失败切 `0x9431` → `0x1009`）。
- 兼容路径（手机热点/局域网 + 相机 STA/PC 模式）：尼康直读 `0x9434/0x9421/0x9431/0x9530` + 内嵌 JPEG 解析；主机配对 `0x952B/0x935A`（数字配对码与相机确认两种形态），仅在相机要求时弹窗。
- 原图下载：队列、流式写盘、8 MB 分段、PTP 错误降级、断线重连续传、进度/速度/ETA、**暂停/继续、取消清理（删除 `.part`）**、重试/移除；本次传输批次汇总；已下载去重。
- 系统图库落盘 `Pictures/NikonST`（MediaStore Images/Video），本地图库、大图查看、分享、打开、删除；RAW 本地缩略图/预览用内嵌 JPEG 兜底。
- 设置（MD3）：主题（跟随系统/浅色/深色）、下载文件路径、缩略图缓存管理、关于（ZSpeed 版本、开发者 seagazer、主页 github.com/seagazer、联系方式 lifeflowon@gmail.com、说明/免责声明）；应用显示名 ZSpeed 与新自适应图标（ADR-014、R35、R36）。
- 遥控控制模块（2026-12-22 增量）：底部「遥控」页签（实时取景 + 点击对焦 + 对焦/快门/自拍/录像 + 拍摄参数 6 项选择器）；协议层 `PtpTransport.dataOut`（PTP/IP 与 PTP/USB）与 `RemoteControl.kt`；与传输互斥、离开停止并刷新相册、屏幕常亮与 Wi‑Fi 低延迟锁；模拟相机（JVM 与 Python）支持遥控。

**不做（v1.0）**
- 蓝牙 BLE 配对、常连保活、自动 2MP 回传。
- 相机参数/时间地点同步、固件升级；B 门长曝光、间隔/延时摄影、对焦峰值/直方图等专业遥控功能（遥控基础能力已新增，见 G7）。
- Nikon Imaging Cloud / NIKON IMAGE SPACE 上传、社交分享平台集成。
- iOS / 桌面端；多相机同时管理。
- 真正的后台前台服务（Foreground Service）下载；自动切换手机 Wi‑Fi（由用户在系统设置连接相机 Wi‑Fi）。

## 4. 约束与事实基线

- 开发机为 macOS arm64，无实体尼康相机；真实相机兼容性与射频吞吐只能标记为 **L4 待实测**。
- 协议依据来自公开 PTP/IP 规范与社区逆向资料（gphoto/libgphoto2 issue #1314、#1135；CIPA DC-X005 摘要；N-link 的 `nikon-conn-kit` 文档与实现；mmattes/ptpip；ZENCHE 协议文档），详见 `doc/registers/evidence.md`。N-link 记录 AP 模式无主机注册门控、标准对象命令不被锁；ZENCHE/社区视频显示相机 AP 地址常为 `192.168.1.1:15740`，SnapBridge STA 模式需连接同一 SSID。
- 仅支持 Android 10+（minSdk 29，MediaStore Scoped Storage 与 `loadThumbnail` 所需）；targetSdk/compileSdk 36（SDK 36.1）。
- USB 事实基线：Z6II USB 为标准 USB Still Image/PTP 设备（class 6/子类 1、VID 0x04B0），PTP/USB 无主机配对、无 `0x9805`（`0x1008` 回退），`0x90C4/0x101B/0x9431/0x9434` 可用；Android `bulkTransfer` 单次 ≤16 KB、授权需系统弹窗（详情见 `doc/context/nikon-usb-research.md`、`evidence.md` E12/E13）。
- 所有传输在相机 Wi‑Fi / 本地网络内完成，不依赖云端，不上传任何照片或遥测。

## 5. 交付物

1. Android 工程与可安装 Debug APK：`./gradlew :app:assembleDebug`。
2. 67 项 JVM 测试（协议编解码、EXIF 解析、配对、直读/标准集成、传输引擎含暂停/取消清理/批次汇总、子网/相机 AP 选择与 Wi‑Fi 绑定工具、USB PTP/USB 容器与模拟相机 9 项、遥控协议/帧头/快门换算/属性读写/拍摄回退/USB data-out 9 项）。
3. 模拟尼康相机工具 `tools/mock_camera/`（**默认模拟相机 Wi‑Fi AP 标准模式**；可选直读+配对兼容、限速、故障注入；支持实时取景/属性读写/拍摄/录像/自拍的遥控模拟）。
4. 文档：SnapBridge 分析、遥控调研、需求、架构设计、ADR/证据/假设/挂起项、验证报告、独立审阅、真机验收清单、README。
5. 模拟器实拍截图与原始 mock 日志（`doc/validation/`；`screenshots/44`–`53` 与 `logs/remote-e2e-*` 为遥控控制模块证据）。

## 6. 成功判据

- L2：Debug APK 构建通过、lint 0 errors。
- L3：JVM 测试全绿；模拟器在**相机 AP 风格 mock（标准 PTP、无配对）**下完成「引导 → 搜索自动连接 → 相册 → 预览 → 勾选 → 下载（含注入断线续传）→ 本地查看」；兼容直读+配对路径同样可列可下；**遥控页签在模拟器 + mock 下完成实时取景、点击对焦、快门拍摄与相册刷新、曝光参数读写、录像与自拍**。
- L4（未完成，挂起）：在真实尼康机身 Wi‑Fi（相机 AP 显示 SSID/密码）与真机手机上复测，按 `real-camera-checklist.md` 记录实际吞吐/成功率/系统切网行为与 §8 遥控验收。详见 `doc/registers/parked.md`。
