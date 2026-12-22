# 调研: 尼康相机 USB 传输方案（针对 Z6II 等 EXPEED 6 老机型）

日期: 2026-12-22。来源: (user, 2026-12-22)「目前实现了 wifi 连接方式，但是 z62 这种老机器传输上限很低，新增一种 usb 连接方式，其他模块功能保持一致。先调研尼康的 usb 传输方案，再基于当前实现的基础上进行扩展实现」。

本文只记录**调研得到的事实与工程判断**，实现见 `doc/plan/design.md` §3.5、决策见 `doc/registers/decisions.md` ADR-016。

## 1. 结论摘要

1. 尼康 Z6II 通过 **USB-C 数据线**连接主机后，机身作为 **USB Still Image Capture（PTP）设备**（USB 接口类 0x06 / 子类 0x01 / 协议 0x01，VID `0x04B0`）工作，走的是标准 **PIMA 15740 / ISO 15740 PTP over USB** 容器协议（12 字节小端容器头 + 批量端点），**不经过 PTP/IP，也不需要主机配对**（没有 `0x952B/0x935A`）。
2. Z6II 机身 USB 链路是 USB-C（SuperSpeed 接口，但实际文件读取约 30 MB/s 量级，受机内读卡与 USB 2.0 级吞吐上限约束；Android 手机 USB-C 主机口多数为 USB 2.0 480 Mbps）。即便按 USB 2.0 的实用吞吐 20–35 MB/s 估算，也远高于本机实测 Z6II 相机 Wi-Fi AP 的 **1.8–2.1 MB/s**（V13）。——这是**外部参考/设计预期**，真实手机 + Z6II 的 USB 吞吐需 L4 真机实测。
3. Z6II 固件 Z 6_2 V1.50 在 USB 上的 `GetDeviceInfo` 支持操作列表（gphoto-devel 真机调试日志）包含：`0x1001..0x100b`、`0x1014..0x1016`、**`0x101b GetPartialObject`**、`0x90c4`（大缩略图）、`0x9421`（对象大小）、**`0x9431 GetPartialObjectEx`**、`0x9434`（批量元数据）、`0x9530`（机身生成预览）等；**未列出 `0x9805 GetObjectPropList`**（MTP 扩展）。因此:
   - 列表：`0x9805` 被拒时回退现有 `0x1008` 逐条（Z6II 文件数 ~百级，USB 往返开销可忽略），或走直读 `0x9434`；
   - 缩略图：`0x90C4` 可用，回退 `0x100A`；
   - 分段/区间读取：`0x101B` 可用，失败回退 `0x9431`；
   - 现有 `NikonCameraClient` 的“标准优先、直读兜底”探测链正好覆盖这些组合，**无需为 USB 另写一套媒体逻辑**。
4. Android 端用 **USB Host API**（`UsbManager` / `UsbDeviceConnection.bulkTransfer`）即可直接收发 PTP USB 容器，无需 root、无需 JNI/libusb：需要声明 `android.hardware.usb.host`（`required=false`），运行时经 `UsbManager.requestPermission` 弹系统授权，`claimInterface(iface, force=true)` 解除内核驱动占用，按端点 `bulkOut`/`bulkIn` 传输；单次 `bulkTransfer` 限制 16384 字节（API 28 以前超长会被截断），需要自行按块读写。
5. **被否决的备选**：`android.mtp.MtpDevice`（只有整文件导入/缩略图等少量能力，拿不到 `0x90C4`/`0x9431`/`0x101B`/区间读与厂商操作，无法复用快预览与 1 MB 分块/暂停取消）、libusb/libgphoto2 JNI 移植（工作量大、包体与构建复杂，无收益）、USB 大容量存储/U 盘模式（Z6II 不提供，且受 Scoped Storage 限制）、只保留 Wi-Fi（2.4 GHz 上限无法突破）。

## 2. 尼康 Z6II USB 事实

| 项 | 内容 | 来源 / 级别 |
|---|---|---|
| 连接方式 | 使用随机附带的 USB 线连接相机与电脑，**连接前先关机、连接后开机**；传输中不要关机/拔线；电池尽量充满；不要经 USB Hub。Z6II 在线手册的“Connecting to Computers Via USB”未出现 USB 模式菜单（插线开机即进入 PTP） | [Z7II/Z6II Online Manual — Connecting to Computers Via USB](https://onlinemanual.nikonimglib.com/z7II_z6II/en/11_connecting_to_computers_and_hdmi_devices_01.html)（官方手册） |
| 新机型 USB 菜单 | Z8/Z9/Z6III/Z5II/Z50II 等：**网络菜单 → USB / USB 数据连接 → 选择 [MTP/PTP]**（连接计算机或 Android 设备）；选 `[iPhone]` 会禁用 USB 供电与内置网络功能 | [Z6III USB 说明](https://onlinemanual.nikonimglib.com/z6III/zh-cn/nwm_usb_data_connection_368.html)、[Z9 USB](https://chsv-origin-onlinemanual.nikonimglib.com/z9/zh-cn-prc/15_menu_guide_07_07.html)、[Z5II 问题与解决](https://onlinemanual.nikonimglib.com/z5II/en/problems_and_solutions_369.html)、[Z50II 问题与解决](https://onlinemanual.nikonimglib.com/z50II/zh-cn/14-02.html) |
| Z6II USB 设备信息（真机） | gphoto-devel 2022-12-01 的 Z6II V1.50 USB 调试日志：`Manufacturer: Nikon Corporation`、`Model: Z 6_2`、`device version: V1.50`、`PTP Standard Version: 100`；支持操作含 `0x1001–0x100b`、`0x1014–0x1016`、`0x101b`、`0x90c0–0x90cf`（含 `0x90c4`）、`0x9421`、`0x9431`、`0x9434`、`0x9530`、`0x941c`（GetEventEx）、`0x9201/0x9202`（LiveView）等；事件含 `0x4008 DeviceInfoChanged`；**不含 `0x9805`** | [gphoto-devel: Capture tethered fails on Nikon Z6 II](https://sourceforge.net/p/gphoto/mailman/message/37742952/)（真机调试日志，单固件版本） |
| 吞吐（参考） | 原版 Z6 经 USB 实测约 30 MB/s（“基本上就是 USB 2.0 读卡器的上限”）；Z6II 接口为 USB-C（SuperSpeed），Z6 系列 Wi-Fi AP 实测约 2–2.5 MB/s；Android USB-C 主机常见 USB 2.0 480 Mbps（理论 60 MB/s） | [Thom Hogan — Nikon Z6 Review](https://www.sansmirror.com/cameras/camera-reviews/nikon-z-mirrorless-camera/nikon-z6-camera-review.html)（第三方评测；Z6 非 Z6II）、本仓库 V13（Z6II Wi-Fi AP 1.8–2.1 MB/s） |
| 是否需要主机配对 | 不需要：PTP/USB 是标准会话（`OpenSession`/`CloseSession`），libgphoto2 直接打开会话即可读写；`0x952B/0x935A` 是 PTP/IP 智能设备/电脑配对握手 | gphoto 日志中未见 0x952B；libgphoto2 `usb.c` 标准流程（设计推导，L1） |
| USB 厂商/产品 ID | 尼康 USB VID `0x04B0`；PTP 模式接口为 Still Image 类（class 6），不同机型/固件 PID 不同，不宜只靠 PID 匹配 | 公开 USB ID 与常见实现（设计默认：VID + class 6 双条件识别） |

## 3. PTP over USB 协议要点（PIMA 15740 / ISO 15740）

- **接口与端点**：USB Still Image Capture 类：`bInterfaceClass=0x06`、`bInterfaceSubClass=0x01`、`bInterfaceProtocol=0x01`；批量 OUT（主机→相机：命令与数据输出）、批量 IN（相机→主机：数据与响应），可选中断 IN 端点上报事件（事件容器 type=4，属性 `EventCode` 等）。本实现只使用批量 OUT/IN；USB 无需 `0x4008` 事件（无配对流程），也不做中断读。
- **容器格式**（全部小端；容器头 12 字节 = `2*u32 + 2*u16`）：
  - `length: u32`（含 12 字节头的整个容器总长）
  - `type: u16`：`0x0001` Command / `0x0002` Data / `0x0003` Response / `0x0004` Event
  - `code: u16`：命令容器为 opcode；数据容器为对应 opcode；响应容器为 response code；事件容器为 event code
  - `transactionId: u32`
  - Command 容器：最多 5 个 u32 参数（12 + 4n 字节）
  - Data 容器：头部之后是数据载荷（IN 数据阶段总长 = `length - 12`）
  - Response 容器：最多 5 个 u32 参数（12 + 4n 字节）
  - 来源: libgphoto2 `ptp.h`（`PTP_USB_BULK_HDR_LEN = 2*sizeof(uint32_t)+2*sizeof(uint16_t)=12`、`PTP_USB_CONTAINER_COMMAND/DATA/RESPONSE/EVENT`、`PTP_USB_BULK_REQ_LEN = 12+5*4`）与 `usb.c` 的组包/解析逻辑（[ptp.h](https://github.com/gphoto/libgphoto2/blob/master/camlibs/ptp2/ptp.h)、[usb.c](https://github.com/gphoto/libgphoto2/blob/master/camlibs/ptp2/usb.c)）；[Wikipedia — Picture Transfer Protocol](https://en.wikipedia.org/wiki/Picture_Transfer_Protocol)（USB 批量传输、PIMA 15740 标准）。
- **事务形态**：
  1. `OpenSession`：command(txid=0) → response；之后 txid 从 1 递增。`CloseSession` 结束。若相机已残留会话，`OpenSession` 可能返回 `0x201E SessionAlreadyOpen`（可先 `CloseSession` 再重试）。
  2. 有数据阶段的命令（如 `GetDeviceInfo`、`GetObjectHandles`、`GetObjectInfo`、`GetPartialObject`、`0x90C4`、`0x9431`、`0x9434`）：command → data 容器（`code=opcode`、`txid` 相同、`length` 为数据总长+12）→ response。**出错时相机可能不发数据容器而直接回 error response**（libgphoto2 的 `ptp_usb_getdata` 专门处理“收到 RESPONSE 而非 DATA”的情况）。
  3. 无数据阶段的命令（如 `OpenSession`/`CloseSession`）：command → response。
  4. 读取大容器：先读 12 字节头，再按 `length-12` 连续读取载荷；单次 USB 批量传输的边界与容器边界无关（容器可跨多个 URB/短包），所以主机侧需要“缓冲读满 N 字节”的适配器。
  5. libgphoto2 实现细节供参考：用 512 KB 大块读数据、IN 端 IO 错误时清 halt 重试一次、读完后按 `length` 校验并读取响应容器（`ptp_usb_getresp` 校验 `type=RESPONSE` 与 `length`，错误码作为返回值而非传输错误）。
- **Android 侧约束**：
  - `UsbManager.deviceList` 枚举已连接设备；`openDevice(device)` 需先授权（`requestPermission(device, PendingIntent)`，Android 12+ 用 `FLAG_MUTABLE` 才能由系统填入 `EXTRA_DEVICE`/`EXTRA_PERMISSION_GRANTED`；Android 13+ 动态接收器用 `RECEIVER_NOT_EXPORTED`）。[Android USB host 概览](https://developer.android.com/guide/topics/connectivity/usb/host)
  - `claimInterface(intf, force=true)` 抢占内核驱动（Linux usbfs/MTP/PTP 处理）；`bulkTransfer(endpoint, buffer, offset, length, timeout)` 同步批量收发；**单次长度上限 16384 字节**（API 28 之前超长会被静默截断，现在仍以 16 KB 为安全上限）。[UsbDeviceConnection.BulkTransfer 文档](https://learn.microsoft.com/en-us/dotnet/api/android.hardware.usb.usbdeviceconnection.bulktransfer?view=net-android-35.0)
  - 超时/断开时 `bulkTransfer` 返回负值（-1 等）或抛 `IOException`；`UsbDevice.serialNumber` 需授权后读取；设备拔出会触发 `ACTION_USB_DEVICE_DETACHED` 广播，之后端点传输失败。
  - 应用清单需 `<uses-feature android:name="android.hardware.usb.host" android:required="false" />`；使用 USB Host 不需要运行时权限，只需上述逐设备授权。
  - 相机 USB 协议栈需要一定时间枚举；首次打开会话失败可重试一次（与现有 PTP/IP 握手重试一致）。
  - 设备复位：USB Still Image 类请求 `RESET_DEVICE`（`bRequest=0xFF`，`bmRequestType=0x21`，`wValue=0`，`wIndex=接口号`）可作为异常兜底；最稳妥的恢复仍是关闭并重新打开 USB 连接 + `OpenSession`（本实现采用）。

## 4. 对现有实现的复用分析

| 现有模块 | 是否可直接复用 | 说明 |
|---|---|---|
| `NikonCameraClient.listMedia` | ✅ | 先 `0x9805` 批量（Z6II USB 不支持→返回错误）→ `0x1008` 逐条 + 目录递归；失败再直读 `0x9434/0x9421/0x9431`。USB 往返快，176 项 `0x1008` 可接受 |
| 缩略图/方向 | ✅ | `0x90C4` 大缩略图 → `0x100A` → `0x9530`；方向读 32 KB 头 `0x101B`/`0x9431`；本地缓存 `.ori` 不变 |
| 查看器快预览/后台原图 | ✅ | 256 KB MPF / 512 KB NEF 头 + 区间读 + 1 MB 分块升级全部走 `readRange*` → `0x101B`→`0x9431` |
| 下载/暂停/取消/续传 | ✅ | 标准 `0x101B` 8 MB 分块（USB 下每块更快）→ `0x9431` → `0x1009`；`.part` 键含 `cameraKey`（USB 用设备序列号派生 16 字节 key） |
| `TransferEngine` / UI 各页 / 本地图库 / EXIF | ✅ | 只依赖 `TransferCamera` 与 `CameraMedia`，与传输方式无关 |
| `PtpIpConnection` | 提取接口 | 抽出 `PtpTransport`（`command` / `dataIn` / `close` / `isOpen` / `cameraGuid` / `cameraName`），PTP/IP 与新增 `PtpUsbConnection` 都实现它 |
| `CameraSessionManager` | 扩展 | `openTransport` 按 endpoint 类型分支；USB 跳过配对探测；重连/错误提示区分 USB 与 Wi-Fi |
| 连接页（`ConnectScreen`） | 扩展 | 新增 USB 相机卡片 / 「USB 连接相机」入口 / USB 引导步骤；已连接卡区分显示 USB |

## 5. 风险与待验证（L4）

- **真机 L4 未验证**：本机无实体 Z6II 与可用 USB Host 真机；USB 协议层用纯 JVM 的 PTP/USB 模拟相机（按 Z6II 能力裁剪：无 `0x9805`、有 `0x90C4`/`0x101B`/`0x9431`/`0x9434`）单测/集成测试验证到 L3；真实 Z6II + 手机的枚举、授权、吞吐、断线重连见 `doc/validation/real-camera-checklist.md`。
- **手机 USB-C 主机能力**：需要手机支持 OTG/USB Host 且支持数据传输的 C 口线；部分线材仅充电。相机端需开机；部分机型需在菜单把 USB 设为 MTP/PTP。
- **供电**：相机通过 USB 连接手机时，手机需向相机供电（Z6II 可 USB 供电）；低电量/劣质线可能导致掉线。
- **其他机型差异**：本方案按 PTP USB 标准类识别（VID 0x04B0 优先，其次 class 6），Z6/Z7/Z5/Z50 等其他 EXPEED 6 机身应同样适用，未逐一实测；新机型（Z8/Z9/Z6III 等）需确认 USB 菜单为 MTP/PTP 而非 iPhone/USB-LAN。
- **Android 生态差异**：部分 ROM 可能在相机插入时自动弹出系统导入界面或占用接口；本实现以 `claimInterface(force=true)` 接管，若失败会给出提示。
- **`0x9805` 行为**：Z6II USB 不支持（证据为单固件日志），若某固件支持则自动走批量路径；两种都已有回退。
