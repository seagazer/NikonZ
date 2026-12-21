# 项目章程: NikonST 1.0

日期: 2026-12-21。来源: 用户一次性授权「自主分析 SnapBridge 功能需求、设计方案并实现 Android App」(user, 2026-12-21)。

## 1. 背景与问题

尼康官方 SnapBridge 覆盖蓝牙常连、自动 2MP 回传、原图下载、遥控拍摄等大量能力，但用户反馈实际传图链路慢且不好用：连接步骤繁琐、Wi-Fi/热点切换不稳定、原图传输耗时。用户希望保留最核心、最高频的场景——**手机开热点、相机连热点、App 预览相机照片并勾选下载到手机**——把它重做成一个传输快、传输稳定、MD3 风格的独立 Android 应用。

## 2. 目标

| 编号 | 目标 | 说明 |
|---|---|---|
| G1 | 核心流程完整 | 热点 → 相机加入 → 搜索/连接 → 首次 4 位码配对 → 相机相册缩略图/大图预览 → 勾选下载原图 → 本地图库查看/分享 |
| G2 | 传输快 | 走原图直读：直读模式用 `0x9434` 一次取全卡元数据、`0x9431` 8 MB 分段流式下载；标准模式优先 `0x9805` 批量元数据与 `0x101B/0x9431` 分段；避免逐文件 RTT 与小包往返。 |
| G3 | 传输稳 | TCP 源地址绑定热点网卡；命令/事件双通道 + 心跳；8→4→2→1→0.5 MB 分块降级；`.part` 临时文件断点续传；断线自动重连后从已落盘偏移继续；失败可手动重试；传输期间保持屏幕常亮并给缩略图加载让路。 |
| G4 | MD3 UI | Jetpack Compose + Material 3：NavigationBar、TopAppBar、Card、FilterChip、FilledButton、ModalBottomSheet、Dialog、Badge、LinearProgressIndicator；暖金色单一强调色；亮/暗双主题；系统字体。 |
| G5 | 可验证、可复现 | 纯 JVM 协议核心 + 可注入故障的模拟尼康相机；JVM 单测/集成测试 + Android 模拟器真实安装 E2E；文档与证据分级。 |

## 3. 范围

**做（v1.0）**
- 手机热点/局域网内发现相机（本机 IPv4 子网绑定源地址扫描 15740 + mDNS 辅助 + 手动 IP）。
- PTP/IP 双通道握手、会话、心跳；GUID 持久化。
- 主机配对（`0x952B`/`0x935A`）：兼容「数字配对码」与「相机端确认」两种响应；配对后自动重连。
- 相册列表：直读模式 `0x9434/0x9421`；标准模式 `0x9805` 批量元数据 + `0x1008` 逐条兜底 + 目录递归。
- 缩略图与预览：直读模式优先内嵌 JPEG（NEF MakerNote PreviewIFD / JPEG 主图 / MPF），否则 `0x9530` 机身生成预览；标准模式 `0x90C4` 高清缩略图 → `0x100A`。
- 原图下载：队列、流式写盘、8 MB 分段、PTP 错误降级、断线重连续传、0x101B→0x9431→0x1009 回退、进度/速度/ETA、取消/重试/移除。
- 系统图库落盘 `Pictures/NikonST`（MediaStore Images/Video），本地图库、大图查看、分享、打开、删除；RAW 本地缩略图用内嵌 JPEG 兜底。
- 设置：本机名称、配对身份（GUID）查看/重置、缓存清理、传输策略说明。

**不做（v1.0）**
- 蓝牙 BLE 配对、常连保活、自动 2MP 回传。
- 遥控拍摄、实时取景、相机参数/录像、时间地点同步、固件升级。
- Nikon Imaging Cloud / NIKON IMAGE SPACE 上传、社交分享平台集成。
- iOS / 桌面端；多相机同时管理。
- 真正的后台前台服务（Foreground Service）下载。

## 4. 约束与事实基线

- 开发机为 macOS arm64，无实体尼康相机；真实相机兼容性与射频吞吐只能标记为 **L4 待实测**。
- 协议依据来自公开 PTP/IP 规范与社区逆向资料（gphoto/libgphoto2 issue #1314、#1135；CIPA DC-X005 摘要；N-link 的 `nikon-conn-kit` 文档与实现；mmattes/ptpip；ZENCHE 协议文档；ZRelay 社区视频），详见 `doc/registers/evidence.md`。
- 仅支持 Android 10+（minSdk 29，MediaStore Scoped Storage 与 `loadThumbnail` 所需）；targetSdk/compileSdk 36（SDK 36.1）。
- 所有传输在本地热点/LAN 内完成，不依赖云端，不上传任何照片或遥测。

## 5. 交付物

1. Android 工程与可安装 Debug APK：`./gradlew :app:assembleDebug`。
2. 30 项 JVM 测试（协议编解码、配对、直读/标准集成、传输引擎、子网工具）。
3. 模拟尼康相机工具 `tools/mock_camera/`（直读/标准模式、配对、限速、故障注入）。
4. 文档：SnapBridge 分析、需求、架构设计、ADR/证据/假设/挂起项、验证报告、独立审阅记录、README。
5. 14 张模拟器实拍截图 + 原始 mock 日志（`doc/validation/`）。

## 6. 成功判据

- L2：Debug APK 构建通过。
- L3：单元/集成测试全绿；模拟器完成「搜索→配对→相册→预览→勾选→下载（含注入断线续传）→本地查看」全链路；标准模式同样可列可下。
- L4（未完成，挂起）：在真实尼康 Z 机身 + 真机 5 GHz 热点上复测，并记录实际吞吐/成功率。详见 `doc/registers/parked.md`。
