# 证据登记

日期: 2026-12-21。级别约定沿用规格驱动工作流：**L1** 设计推导；**L2** 编译/构建通过；**L3** 本机测试/模拟器/工具验证；**L4** 目标环境实测（真机 + 真实相机/热点）。

## 1. 外部资料（事实与二手经验）

| 编号 | 主张 | 来源 | 级别/局限 | 用于 |
|---|---|---|---|---|
| E1 | 新 Z 机身（ZR 固件 V1.11 实测）在 STA/PC 类网络配置下用 GUID 识别主机；未配对 GUID 收到 `InitFail(1)`；`0x952B` 返回 `u32 位数 + 0..9 数字字节`；`0x935A(0x2001)` 确认；相机确认后事件 `0x4008`；配对后相机重启 Wi-Fi，需同 GUID 重连；`0x952B` 应在 OpenSession 后第一笔发送；mDNS `_ptp._tcp`，TXT `apps=PAIR/$DSC` | [gphoto/libgphoto2 issue #1314](https://github.com/gphoto/libgphoto2/issues/1314)（2026-10）；作者 PoC 脚本 [gist](https://gist.github.com/e100/bf845fb47936cc32ff81c5d2a844249a) | 强实证但仅 ZR 单机型固件；与 E4 响应格式冲突 | 配对流程（数字形态）、GUID、重连时序 |
| E2 | Z 8 等机身的 DeviceInfo 在 PTP/IP 下可能只列出受限操作集（`1001 1002 1003 935A 9439 9440 9441 9442 952B`），不能据此判断真实可用命令；AP 模式相机地址常为 `192.168.1.1`，端口 15740 | [gphoto/libgphoto2 issue #1135](https://github.com/gphoto/libgphoto2/issues/1135) | 真实日志；不同固件行为有差异 | 不依赖 DeviceInfo 白名单、`0x90C4` 能力判断放宽 |
| E3 | PTP/IP 帧格式：8 字节小端头（长度+类型）；类型 1–14；InitCommand = GUID(16)+UTF-16LE 主机名+NUL+版本 `0x00010000`；第二 TCP 连接作事件通道；`OperationRequest`: DataPhaseInfo(u32)+Opcode(u16)+TxID(u32)+参数；`StartData` 含 u64 总长；Probe/Ping(type 13) ↔ Pong(type 14)；事件通道需持续读取并回应 Probe | ZENCHE 协议文档 `docs/PTPIP_PROTOCOL.md`（[GitHub](https://github.com/Tauber01/ZENCHE)），引用 CIPA DC-X005 与 ISO 15740 | 二手整理；Probe/心跳策略是产品偏离而非规范硬性 | 帧编解码、心跳、事件读取 |
| E4 | 尼康 Z 机身「连接到电脑」STA 模式：`0x1008/0x100A/0x101B/0x9805` 被固件锁成 `0x200F AccessDenied`；`0x9434 GetObjectsMetaData(storageId,0,0)` 一次取全卡 handle/size/拍摄时间（u32 ver, u32 count, count×16B）；`0x9421 GetObjectSize` 返回 u64；`0x9431 GetPartialObjectEx(h, offLo, offHi, lenLo, lenHi)` 任意区间读；`0x9530 GetPartialImage(h, type, offset, maxBytes)` 机身生成预览 JPEG（响应参数[1] 为总长，块 10 KB）；句柄高 8 位表示类别（0x09/0x0A RAW，0x29/0x2A JPEG，0x59/0x5A/0x61/0x62/0x65/0x75 视频）；下载分块 5 GHz 8 MB / 其他 4 MB，失败减半到 1 MB；事件通道在 InitEventAck 后立即 Probe 可避免部分机身数秒后断开 | [N-link 仓库](https://github.com/cloud804d/fork_Wan-1230_N-link)（MIT）：`nikon-conn-kit/docs/PROTOCOL.md`、`ApPtpClient.kt`、`StaDirectRead.kt`、`StaDirectAlbum.kt`、`TransferManager.kt`、`PtpIpLink.kt`；另见 ZRelay 社区视频（[BV1WTbS6XEwF](https://www.bilibili.com/video/BV1WTbS6XEwF)、[BV1geC2BZESW](https://www.bilibili.com/video/BV1geC2BZESW)） | 社区逆向 + 真机日志（Z30 等）；`0x952B` 格式描述（8 字节头+UTF-16 文本、等待 8.5 秒）与 E1 冲突；部分实现细节为基准 App 静态分析，未见完整规范 | 直读路径、分块策略、0x952B 文本形态、句柄命名 |
| E5 | PTP/IP 基础实现（Nikon D5300 实测）：双 TCP、OpenSession、GetObjectHandles/GetObjectInfo/GetObject/GetThumb、事件轮询 0x90C7 | [mmattes/ptpip](https://github.com/mmattes/ptpip) | 旧机型、Python 2 风格；仅作握手参考 | 握手与标准对象操作 |
| E6 | SnapBridge 能力列表（蓝牙/Wi-Fi、最多 5 台、自动 2MP、遥控、位置/时钟、云/固件等）；Wi-Fi AP/STA 模式说明；Spotlight 热点流程「连接到计算机→创建配置文件→搜索热点→自动 IP→App 搜索→4 位配对码」 | [Google Play SnapBridge](https://play.google.com/store/apps/details?id=com.nikon.snapbridge.cmru)、尼康在线帮助 [Z30 连接至智能设备](https://onlinemanual.nikonimglib.com/z30/zh-cn/10-03.html)、[Z5II 无线连接](https://chsv-origin-onlinemanual.nikonimglib.com/z5II/zh-cn/wireless_connections_96.html)、ZRelay 视频 | 产品说明/社区演示；未对 SnapBridge 抓包或计时 | 功能拆解、目标流程、慢因假设 |
| E7 | `GetObjectPropList 0x9805` 批量属性（文件名/大小/格式/日期/保护位），可把 N 次 `GetObjectInfo` 往返压到 1 次；部分响应带/不带 count 前缀；MTP 数据类型编码 | N-link `PtpProtocol.kt` / `TransferManager.kt`；本仓库 `MtpPropListParser` 单测 | 社区实现 + 自测 | 标准模式批量列表 |
| E8 | 内嵌预览位置：TIFF IFD1（EXIF 缩略图）、MPF 附加图、Nikon MakerNote `0x0011 PreviewIFD`（`Nikon\0`+4 字节+TIFF 头，位于 MakerNote+10） | N-link `StaDirectRead.kt`；TIFF/EXIF 规范常识；本仓库单测 | 解析器为自研简化实现，只取 JPEG 区间 | 直读缩略图/预览 |
| E9 | **主流程拓扑（用户确认）**：相机点击 Wi‑Fi 连接 → 与智能设备建立 Wi‑Fi 连接 → 相机屏幕显示 Wi‑Fi SSID 与密码 → 手机连接相机提供的 Wi‑Fi → 连接成功后再打开 App。相机 AP 模式下走标准 PTP 对象服务、无需主机配对（配合 E4 的 AP 无门控记录与常见 `192.168.1.1:15740`） | (user, 2026-12-21) 会话内明确纠正；与尼康在线帮助「连接至智能设备 → Wi‑Fi 连接」操作一致 | 用户确认的流程事实；真机网关 IP/`0x952B` 响应仍待 L4 | 主引导、发现顺序、默认 mock 模式、README/需求/设计/验证 |

> 许可说明：N-link 为 MIT，ZENCHE 为公开仓库；本项目未复制其源码，仅依据其公开文档描述的事实与实机经验，用 Kotlin 独立重写协议与解析逻辑。Lumia 项目的 Gradle wrapper 脚本/ jar 仅用于本机构建包装（Gradle 官方 Apache-2.0 产物）。

## 2. 本项目自产证据

| 编号 | 主张 | 位置 | 级别 | 局限 |
|---|---|---|---|---|
| V1 | 协议核心、数据解析、传输引擎、子网工具 31 项 JVM 测试全部通过（含相机 AP 风格无配对标准列表、MPF Entry 表、独立 EOI、`192.168.1.1` 首探目标断言） | `app/src/test/java/com/nikonst/app/**`；`./gradlew :app:testDebugUnitTest` | L3 | 模拟相机与合成样本，不代表真实固件 |
| V2 | Debug APK 构建成功（63,182,140 字节 ≈ 60.3 MiB，SHA-256 `336e2ff8…`，2026-12-21 21:46 构建）；`./gradlew :app:lintDebug --rerun-tasks` 0 errors / 14 warnings；最终 APK 已安装并冒烟启动（`logs/final-apk-smoke.txt`：AP 风格 mock 自动连接、`topResumedActivity=MainActivity`、最近 300 行 logcat 无 FATAL） | `app/build/outputs/apk/debug/app-debug.apk`；`logs/final-apk-smoke.txt` | L2 | Debug 未混淆/未签名发布 |
| V3 | **[主路径] 相机 AP 风格（标准 PTP、无配对）模拟器 E2E**：全新安装无相机时显示相机 Wi‑Fi 三步引导；启动默认 mock（`--mode standard --pairing off`，即相机 Wi‑Fi AP 语义）后点搜索自动发现 `10.0.2.2:15740` → `0x952B` 探测返回不支持、无配对弹窗 → `GetDeviceInfo`/`GetStorageIDs`/`GetObjectHandles`/`0x9805` 成功 → `0x90C4` 缩略图加载 → 相册 6 文件 19.7 MB（标准 PTP 对象模式）；查看器、设置、手动 IP 对话框、深色主题、返回键正常 | `logs/mock-ap-e2e.log`、截图 01–13 | L3 | 模拟器经 `10.0.2.2` 访问主机 mock，未经过真实相机 AP 的 SSID/无互联网路由；主路径 mock 不做主机配对 |
| V4 | **[主路径] 注入断线 + 续传 + 落盘**：主路径批量下载 3 文件（473 KB JPEG + 12.0 MB NEF + 5.9 MB JPEG = 18.4 MB）；默认标准 mock 在 NEF 首个 8 MB `0x101B` 请求发送 2,500,000 字节后断开（21:43:59）→ App 同 GUID 重连（conn 103）并从 `0x2625a0` 续传（`0x101B`），完成 NEF 尾部与 `DSC_1006.JPG`；UI「全部完成 3/3 · 18.4 MB」；MediaStore 3 行于 `Pictures/NikonST/`（`_id=43/44/45`，大小 484,358 / 12,600,000 / 6,200,000）；`files/pending` 为空 | `logs/mock-ap-e2e.log`、截图 04–07 | L3 | 注入断线非真实 RF 断线；速度由 mock 限速 4 MB/s 决定 |
| V5 | 本地图库 3 文件，NEF 本地缩略图/查看器使用内嵌 JPEG 兜底成功，查看器信息胶囊显示「RAW 原片」（截图 08–09）；本地查看器提供 打开/分享/删除 按钮，但系统分享面板、外部应用跳转、删除确认对话框**未逐一实机点击验证** | 截图 08–09；验证报告 §6 | L3 | 仅验证了网格/查看器渲染与按钮存在；本地拍摄时间回退见挂起 P6 |
| V6 | **[兼容路径] 手机热点/局域网 STA 直读 + 4 位配对码**：mock `--mode direct --pairing digits`（配对码 4821）→ 配对弹窗 → `0x935A` → 事件 `0x4008` → 不 CloseSession 断开并以同 GUID 重连（`paired=True`）→ `0x9434` 一次性元数据 → 相册 6 文件 → 3 文件 18.4 MB 下载（`0x9431`，注入 2.5 MB 断线后偏移 `0x2625a0` 续传）全部完成 | `logs/mock-direct-e2e.log`、`logs/mock-auto-reconnect-first-run.log`、`logs/final-direct-e2e.log`、截图 `compat-sta-pairing-dialog.png`、`compat-sta-direct-progress.png` | L3 | 兼容分支；旧 E2E 截图 05/06 已保留为兼容截图；主截图已更新为主路径 |
| V7 | 设置/手动 IP/已连接页/深色主题渲染正常（新主路径截图 10–13）；手动 IP 连接在 20:37 兼容构建上验证成功（conn 104）；最终构建冒烟中含自动连接 | 截图 10–13；`mock-direct-e2e.log` 第 86 行；`final-apk-smoke.txt` | L3 | 最终构建未重新点击手动 IP「连接」（仅展示对话框） |
| V8 | L3 过程发现并修复：`MediaStore.Files` 插入 `Pictures/NikonST/` 在 Android 16/17 模拟器报 `Primary directory Pictures not allowed`，改用 Images/Video 集合后发布成功；本地 NEF 预览用内嵌 JPEG 兜底；返回键、权限收敛、独立审阅 15 项修复见 `validation-report.md` §5 | 验证报告 §5；`independent-review.md` | L3（问题与修复均复测） | 其他厂商 ROM 行为未测 |
| V9 | 独立审阅后的回归验证（标准 PTP 兼容模式）：① `logs/final-direct-e2e.log` 直读重连续传；② 手动断开后 5 秒内 mock 未收到新 `InitCommand`（4→4）；③ 已下载 RAW 全选下载被跳过（数据操作 1→1，提示「所选照片均已下载，无需重复下载」）；④ 31/31 测试、lint 0 errors | `logs/final-direct-e2e.log`、`validation-report.md` §4.6 | L3 | 模拟器 + mock |

## 3. 证据缺口（不得越级声称）

- **没有**任何真实尼康相机、真实 5 GHz 手机热点、真实 Android 手机（非模拟器）上的运行记录 → 所有真机兼容性、实际 MB/s、配对码形态、NEF 文件名均停留在 L1/L3，不得写成“真机验证/实测达标”。
- 没有对 SnapBridge 做抓包/计时；SnapBridge 慢因分析是公开资料上的推断。
- 无 iOS/桌面端验证。
