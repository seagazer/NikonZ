# SnapBridge 遥控拍摄（控制相机）功能调研与 PTP 实现依据

日期: 2026-12-22。性质: 基于尼康官方功能说明、公开 PTP 规范资料与开源社区真机实现经验的**调研与实现依据**；**未对 SnapBridge 抓包，也未在真实 Z6II 上实测本模块的遥控指令（L4 待验证）**。所有「SnapBridge 实际行为」均为官方页面/使用指南描述，所有协议细节均来自公开源码与社区逆向记录（见 §1 与 `../registers/evidence.md` E14/E15）。

## 1. 资料来源与局限

| 来源 | 用途 | 局限 |
|---|---|---|
| [尼康（中国）SnapBridge 页面](https://www.nikon.com.cn/sc_CN/service-and-support/downloads/app.tag/app/snap_bridge.dcr?from=groupmessage)（「相机遥控可实现多种拍摄风格」段落） | 「使用智能手机屏幕作为相机显示屏，从远处释放快门；设置拍摄模式、曝光补偿、快门速度、光圈、感光度和白平衡；实时取景屏幕确认设置；变焦控制仅 COOLPIX；自拍功能；仅具备 Wi‑Fi 的相机可遥控拍摄；部分相机不支持遥控动画录制」 | 产品介绍页，未列出协议与具体机型差异 |
| [尼康香港 SnapBridge 页面](https://www.nikon.com.hk/zh/software-apps/snapbridge)、[Nikon 2017 SnapBridge 2.0 新闻稿](https://www.nikon.com/company/news/2017/1130_snapbridge_01.html) | 远程释放快门、更改设定、远程拍摄灵活性 | 同上 |
| [Photography Life: How to Use Nikon SnapBridge](https://photographylife.com/how-to-use-nikon-snapbridge) | 使用体验：实时取景中控制对焦点、快门速度、光圈、ISO、曝光补偿 | 个人指南，非规范 |
| [libgphoto2 `ptp.h`](https://github.com/gphoto/libgphoto2/blob/master/camlibs/ptp2/ptp.h)、[`library.c`](https://github.com/gphoto/libgphoto2/blob/master/camlibs/ptp2/library.c)、[`usb.c`](https://github.com/gphoto/libgphoto2/blob/master/camlibs/ptp2/usb.c) | 尼康操作码/属性码、实时取景取帧与 JPEG 定位、拍摄参数与回退、PTP/USB data-out 容器 | 通用实现；不同固件行为有差异；未在 Z6II 相机 AP 模式验证 |
| [N-link 仓库](https://github.com/cloud804d/fork_Wan-1230_N-link)（`nikon-conn-kit/docs/PROTOCOL.md`、`app/.../ApPtpClient.kt`、`RemoteShootingManager.kt`、`LiveViewHeader.kt`、`CameraParameterManager.kt`、`CameraProperty.kt`） | 尼康 Z 系列 AP/STA 实机经验：实时取景、触摸对焦、拍摄、录像、参数读写、0xD100 打包快门、live view 帧头坐标域、SetDevicePropValue data-out 时序 | 社区逆向 + 实机日志，未复制其代码；部分结论为作者经验值（如 AF 等待 1.2 s） |
| [ZENCHE `CAMERA_TEST_CHECKLIST.md`](https://github.com/Tauber01/ZENCHE/blob/main/docs/CAMERA_TEST_CHECKLIST.md) | 尼康实时取景走 `0x9201/0x9202/0x9203`；录像启停 `0x920a/0x920b`；ISO/光圈/快门经 `0x1015/0x1016`，Wi‑Fi data-out 为 请求→StartData(9)→EndData(12)→响应 | 测试清单，具体机型结果需真机复核 |

## 2. SnapBridge 遥控拍摄功能矩阵 → 本 App 落地

| SnapBridge 能力（官方/指南描述） | 本 App「遥控」页（R23 / ADR-017） | 协议/实现 |
|---|---|---|
| 手机屏幕作为相机实时取景画面 | 「遥控」页签进入即开启实时取景，约 8–10 fps 轮询显示；离开页签/断开即停止 | `0x9201 StartLiveView` → 循环 `0x9203 GetLiveViewImage`（data-in：Nikon 帧头 + JPEG）→ `0x9202 EndLiveView` |
| 从远处释放快门 | 大快门按钮；可选「快门自动对焦」；「对焦」按钮单独半按对焦 | `0x90C1 AfDrive`（等待约 1.2 s 合焦）→ `0x9207 InitiateCaptureRecInMedia(0xFFFFFFFF, 0)`；`0x2006` 回退单参 `[0xFFFFFFFF]`；`0x2005` 回退标准 `0x100E InitiateCapture(0,0)` |
| 点击实时取景移动对焦点（触摸对焦） | 点击取景画面 → 显示对焦框并移动对焦点 + 触发 AF | `0x9205 ChangeAfArea(x,y)`（取景帧头 whole/display 坐标域）→ 约 150 ms → `0x90C1 AfDrive` |
| 拍摄模式（P/S/A/M，部分机型 AUTO） | 「拍摄模式」选择器，选项来自相机 DevicePropDesc，只读时加锁标识 | `0x500E ExposureProgramMode`（`0x1014` / `0x1016`） |
| 快门速度 | 「快门速度」选择器；标准 `0x500D` 与尼康 `0xD100` 双源读写 + 回读确认 | `0x500D ExposureTime`（1/10000 s u32）+ `0xD100`（高 16 位分子 / 低 16 位分母打包分数） |
| 光圈 | 「光圈」选择器（f/值 = raw/100） | `0x5007 FNumber` |
| ISO | 「ISO」选择器（0xFFFF 自动） | `0x500F ExposureIndex` |
| 曝光补偿 | 「曝光补偿」选择器（raw/1000 EV） | `0x5010 ExposureBiasCompensation` |
| 白平衡 | 「白平衡」选择器（枚举值来自相机，标签做常见映射） | `0x5005 WhiteBalance` |
| 自拍功能 | 「自拍: 关 / 2s / 5s / 10s」客户端倒计时，倒计时结束后执行 AF + 快门 | App 内倒计时（不依赖相机自拍属性） |
| 遥控动画录制（部分相机不支持） | 「录制 / 停止」按钮，best-effort；失败给出相机错误与「部分机型需切到视频模式」提示 | `0x9435 ChangeApplicationMode(1)` + `0x920A StartMovieRecInCard` / `0x920B EndMovieRec` + `0x9435(0)` |
| 变焦控制（仅 COOLPIX） | 不支持（非尼康 Z 机身能力） | — |

> 本 App 不引入 BLE：现有相机 Wi‑Fi AP（PTP/IP）与 USB（PTP/USB）会话直接承载遥控指令；调研中 SnapBridge 在具备 Wi‑Fi 的机型上经 Wi‑Fi 遥控，与本 App 的连接路径一致。真实 Z6II 智能设备模式下上述指令是否全部开放，需 L4 真机实测（挂起 P8/B7）。

## 3. 协议依据

### 3.1 操作码（Nikon vendor / PTP）

| 操作码 | 名称 | 参数 / 数据阶段 | 说明 |
|---|---|---|---|
| `0x9201` | StartLiveView | 无 | 开启实时取景；`OK` 或 `DeviceBusy(0x2019)` 均视为已受理，后续取帧重试 |
| `0x9202` | EndLiveView | 无 | 关闭实时取景 |
| `0x9203` | GetLiveViewImage | data-in | 返回 Nikon 帧头 + JPEG；需在数据中定位 `FF D8 … FF D9` |
| `0x9205` | ChangeAfArea | `x, y` | 对焦点坐标：帧头 whole 像素域内、display 区域的坐标（见 §3.3） |
| `0x90C1` | AfDrive | 无 | 半按对焦（自动对焦） |
| `0x9206` | AfDriveCancel | 无 | 取消对焦（本模块保留实现，未挂按钮） |
| `0x9207` | InitiateCaptureRecInMedia | `[0xFFFFFFFF, 0]`（不预对焦，写入存储卡） | 拍摄；部分固件只接受单参 `[0xFFFFFFFF]`（`0x2006` 回退）；不支持时回退 `0x100E InitiateCapture(0,0)` |
| `0x100E` | InitiateCapture | `[0, 0]` | 标准 PTP 快门回退 |
| `0x920A` / `0x920B` | StartMovieRecInCard / EndMovieRec | 无 | 视频录制启停（部分机型需先在视频模式 / 应用模式） |
| `0x9435` | ChangeApplicationMode | `1` 进入 / `0` 退出 | 录像前/后 best-effort 调用 |
| `0x90C2` | ChangeCameraMode | `1` 控制模式 | 仅 gphoto 对 Nikon 1 系列调用；N-link 用于 B 门临时进入控制模式；本模块**不主动切换**，避免干扰机身显示 |
| `0x1014` | GetDevicePropDesc | `code`，data-in | 读取属性描述：类型、GetSet（1=可读写，0=只读）、当前值、取値形式（0 无 / 1 区间 / 2 枚举） |
| `0x1015` | GetDevicePropValue | `code`，data-in | 读取当前值原始小端标量（用于 `0xD100`） |
| `0x1016` | SetDevicePropValue | `code`，**data-out** | 写入属性值（代码/类型/范围按 `0x1014` 结果编码） |

### 3.2 属性码

| 属性码 | 含义 | 类型/单位（公开经验） | 备注 |
|---|---|---|---|
| `0x500E` | ExposureProgramMode | UINT16 枚举：1=M、2=P、3=A、4=S（0x8010=AUTO） | 数值来自 N-link 对 Z 机身的实证；枚举值以相机 `0x1014` 返回为准 |
| `0x500D` | ExposureTime | UINT32，单位 1/10000 s；`0xFFFFFFFF` B 门、`0xFFFFFFFE` T 门 | 档位为 1/3 档两位有效数字取整（如 1/125→80、1/800→13）；部分 Z 机身遥控下可能只读/被忽略 |
| `0xD100` | Nikon ShutterSpeed | UINT32 打包分数：`(分子 << 16) | 分母`（1/125=`0x0001007D`、30s=`0x001E0001`） | Z 系列遥控下实际生效通道之一；本模块与 `0x500D` 同时尝试下发并回读确认 |
| `0x5007` | FNumber | UINT16，f×100（f/4=400） | |
| `0x500F` | ExposureIndex (ISO) | UINT16，ISO 数值；`0xFFFF` 自动、`0xFFFE` Lo | |
| `0x5010` | ExposureBiasCompensation | INT16，1/1000 EV（-1.0 EV=-1000） | |
| `0x5005` | WhiteBalance | UINT16 枚举 | 社区记录标准值 2/4/5/6/7 + 尼康值 0x8010–0x8013；本 App 用标准 PTP 标签 + 0x8010+ 常见标签，未知值显示「白平衡 N」 |
| `0xD1A2` | LiveViewStatus | UINT8 | 可选状态检查；本模块未依赖（以 `0x9203` 响应为准） |
| `0xD1A6` | LiveViewSelector | UINT16（0 照片 / 1 视频） | 本模块不主动切换；录像失败时提示用户在相机切到视频模式 |

### 3.3 实时取景帧格式与触摸对焦坐标域

- `0x9203` 的 data-in 数据为「Nikon 版本化 LiveViewObject 头 + JPEG」；libgphoto2 通用做法是在数据中定位 JPEG SOI（`FF D8`）直到 EOI（`FF D9`），N-link 实测帧头通常为 512/1024 字节，直接从头解码会失败。
- 帧头字段（大端）经 N-link 按 versioned 结构核对：偏移 0/2 = major/minor（1..2）；8/12 = 头长度/JPEG 长度；**16/18 = whole 像素域宽高**；20/22 = display 宽高；24/26 = display 中心；28/30 = JPEG 宽高。AF 区域记录与 `ChangeAfArea` 都在 whole 域，而画面只显示 display 区域。
- 本实现：`parseLiveViewFrame` 用现有 `extractJpeg` 截取完整 JPEG；当 major∈1..2 且 whole/display 合理时按 `displayLeft = clamp(cx - w/2, 0, wholeW - w)` 计算显示域，否则回退到 whole 域或默认 4000×3000 坐标箱。点击归一化坐标 `(nx, ny)` → `x = left + nx * width`（限幅到 whole-1）。
- 未携带帧头（旧机身/裸 JPEG）时使用默认 4000×3000 箱，仍可下发 `ChangeAfArea`，精度以真机 L4 校准为准。

### 3.4 data-out 线格式（SetDevicePropValue `0x1016`）

- **PTP/IP**（CIPA DC-X005 / N-link `ApPtpClient.transact`、ZENCHE 检查单一致）：
  1. `OperationRequest(type 6)`，`DataPhaseInfo = 2 (Out)`；
  2. `StartData(type 9)`：`txId(u32) + 总长度(u64)`（本实现 12 字节，低 32 位为长度、高位 0）；
  3. `Data(type 10)` / `EndData(type 12)`：`txId(u32) + 数据分片`（≤64 KB 分片，末帧为 EndData；空数据仅 EndData）；
  4. 等待 `OperationResponse(type 7)`（期间兼容 Probe/Event）。
- **PTP/USB**（PIMA 15740 / libgphoto2 `usb.c`）：`Command` 容器（12 字节头）→ 一个 `Data` 容器（type=2、code=opcode、txId 相同、length=12+len、载荷）→ `Response` 容器。单次 `bulkTransfer ≤16 KB`（`AndroidUsbPtpPipe` 负责分块）。
- 原有 `PtpTransport` 只有 `command`/`dataIn`，本次新增 `dataOut` 并由两种传输各自实现；相机返回的 PTP 错误码照常作为响应返回（不抛异常）。

### 3.5 关键时序与错误语义

- **实时取景**：`0x9201` 返回 OK/DeviceBusy 后立即开始轮询 `0x9203`（本 App 每帧间隔 ~90 ms，模拟器+回环 mock 实测约 8–10 fps）；`DeviceBusy 0x2019`、`Nikon InvalidStatus 0xA004`、`Nikon NotLiveView 0xA00B` 属可重试状态（NotLiveView 6 次后报错，其余 25 次后报错）；`0x2005/0x200F` 等硬错误立即提示。离开页签/断开/失败时尽力发送 `0x9202`。
- **拍摄**：`0x90C1` 后等待约 1.2 s（N-link 经验：立即释放会未合焦；AF 失败仍继续释放快门并记录日志）→ `0x9207 [0xFFFFFFFF, 0]`；`0x2006` 回退单参；`0x2005` 回退 `0x100E [0,0]`；`0x2019/0xA004` 短暂重试（≤5 次 × 350 ms）。拍摄期间与完成后共约 1.2 s 内暂停拉取实时取景帧并保留上一帧（相机曝光/写卡期间会返回黑帧或忙）。
- **触摸对焦**：`0x9205` 后等待约 150 ms（N-link 经验：立刻 AF 可能仍按旧区域对焦）再发 `0x90C1`。
- **快门双源写入**：优先写 `0x500D`（若 DevicePropDesc 可写）+ 同时写 `0xD100`（打包分数，按档位标称值还原精确分数，如 1/800 → 1/800，而不是 13/10000）；写后回读 `0xD100` 秒数与 `0x500D`，在 5% 容差内匹配才算成功；都读不到时按已受理处理；读回不匹配时提示检查拨盘是否在 M/S 档。
- **错误码**：`0x2005` 不支持、`0x2006` 参数不被支持、`0x200A` 属性不支持、`0x201C` 属性值无效、`0x2019` 相机忙、`0xA002` 未合焦、`0xA004` 当前状态不允许、`0xA00B` 未处于实时取景；均映射为中文提示。

### 3.6 实现取舍与已知风险

- **不以 DeviceInfo 操作集为准拦截**：E2 记录 Z8 等机身 PTP/IP 下 DeviceInfo 可能只列受限操作集；本模块直接尝试，失败按错误码隐藏/提示（属性经 `0x1014` 返回失败即不展示；拍摄按 `0x2006/0x2005` 回退）。
- **实时取景与传输互斥**：PTP 单命令通道；实时取景每秒约 10 个 `0x9203` 事务，与 8 MB 分块下载/预览抢通道会双输。传输进行中进入遥控页不自动开启实时取景，提示先在传输页暂停/等待完成。
- **未知项（L4 待测，挂起 P8/B7）**：Z6II 智能设备（相机 AP）模式下 `0x9201/0x9203/0x9207/0x1016` 与 `0xD100` 的实际可用性、实时取景分辨率/帧率、触摸对焦坐标偏移、录像是否需手动切视频模式、属性枚举标签（尤以白平衡/拍摄模式）与机身的对应关系。
- **未做（明确范围外）**：B 门长曝光（`0x920C TerminateCapture` / `0x100F` 路线，N-link 有完整实践但复杂度高）、连续 AF 按住、对焦峰值/直方图、放大对焦、间隔/延时摄影、`ChangeCameraMode` 控制模式切换。

## 4. 参考链接

- 尼康（中国）SnapBridge 功能介绍：https://www.nikon.com.cn/sc_CN/service-and-support/downloads/app.tag/app/snap_bridge.dcr?from=groupmessage
- 尼康香港 SnapBridge：https://www.nikon.com.hk/zh/software-apps/snapbridge
- Nikon SnapBridge 2.0 新闻稿：https://www.nikon.com/company/news/2017/1130_snapbridge_01.html
- Photography Life SnapBridge 指南：https://photographylife.com/how-to-use-nikon-snapbridge
- libgphoto2 ptp.h：https://github.com/gphoto/libgphoto2/blob/master/camlibs/ptp2/ptp.h
- libgphoto2 library.c：https://github.com/gphoto/libgphoto2/blob/master/camlibs/ptp2/library.c
- libgphoto2 usb.c：https://github.com/gphoto/libgphoto2/blob/master/camlibs/ptp2/usb.c
- N-link（MIT）：https://github.com/cloud804d/fork_Wan-1230_N-link
- ZENCHE CAMERA_TEST_CHECKLIST：https://github.com/Tauber01/ZENCHE/blob/main/docs/CAMERA_TEST_CHECKLIST.md
