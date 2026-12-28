# 决策登记（ADR，append-only）

格式：编号 · 日期 · 状态 · 来源 · 背景 · 决策 · 备选与否决理由 · 影响 · 重访条件。

---

## ADR-001 主连接路径：手机热点 STA + PTP/IP 厂商直读

- 日期: 2026-12-21 · 状态: **拓扑部分已被 ADR-010 取代**（PTP/IP 直连、标准/直读双协议兼容部分仍有效） · 来源: (user, 2026-12-21) 核心流程 + 公开协议资料 E1/E4/E6
- 背景: 用户要「手机开热点，相机连热点，App 预览并勾选下载」。尼康 Z 机身通过「连接到计算机 / 连接到 PC → Wi-Fi 配置文件」加入热点后，在 15740 端口提供 PTP/IP；此时标准对象命令可能被固件锁成 AccessDenied，只开放 `0x9434/0x9421/0x9431/0x9530` 等厂商直读命令（E4）。
- 决策: v1 聚焦「手机热点 + 相机 STA（连接到 PC）」，协议层实现**直读快路径优先探测 + 标准 PTP 回退**；UI 引导按此编写，也兼容「连接至智能设备 STA」与标准对象模式。
- 备选: (a) 仅实现标准 PTP 对象模型，走相机 AP/智能设备模式 —— 否决：不满足用户手机热点流程，且真机 STA 下会被锁；(b) 引入 BLE 激活/配对 —— 否决：范围膨胀且用户流程不要求；(c) 逆向 SnapBridge 私有蓝牙协议 —— 否决：无硬件可测、法律与稳定性风险高。
- 影响: 需要处理两套取图/取缩略图逻辑与模式探测；E2E 以直读 mock 为主、标准 mock 为辅。
- 重访: 真机实测若表明「连接至智能设备 STA」无需直读即可工作，可简化首屏或调整引导文案。

## ADR-002 自研纯 Kotlin PTP/IP 协议核心，不引入第三方协议/图片库

- 日期: 2026-12-21 · 状态: 已采纳 · 来源: 工程判断
- 背景: 需要精确控制事务串行、超时、流式写盘、心跳、事件回调；现成库多为 Python/C 或 Android 绑定，难以直接做故障注入单测。
- 决策: 在 `protocol/` 自行实现 PTP/IP 帧、数据集解析、事务状态机与 Nikon 高层操作，纯 JVM 无 Android 依赖；图片解码用 `BitmapFactory`/`loadThumbnail`；不使用 Coil/Glide/Hilt/Room/Navigation 等重型依赖，状态用单一 `MainViewModel` + `StateFlow`。
- 备选: 接入 libgphoto2 (JNI) —— 否决：交叉编译与包体复杂、难以在 Android 上做后台/流式接口；引入 Coil 等 —— 否决：自带相机字节缩略图与磁盘缓存逻辑，自研更可控且减依赖。
- 影响: 协议细节自己负责，需要充分的单测与故障注入；APK debug 约 61 MB（含 material-icons-extended，可后续裁剪）。
- 重访: 若要支持更多厂商/机型或更复杂 PTP 功能，可评估独立协议模块。

## ADR-003 双路径探测：先标准后直读，失败重开新会话探测配对

- 日期: 2026-12-21 · 状态: 已采纳 · 来源: E1/E4 协议时序
- 背景: 不同机身/模式（AP、智能设备 STA、PC STA、固件版本）对标准与厂商命令的开放程度不同；`0x952B` 必须在 OpenSession 后第一笔发送（E1）。
- 决策:
  1) 握手后若相机未记录为已配对（或用户要求重新配对），**立即**发 `0x952B`；可用则进入配对；不可用则继续读取 DeviceInfo 与列表。
  2) 列表：先尝试标准对象路径（`0x9805` 批量 → `0x1008` 逐条 + 目录递归）；若前两个媒体句柄的 `GetObjectInfo` 均被拒且无批量命中，则探测 `0x9431` + 媒体句柄高 8 位规则，成功则走直读。
  3) 若已标记配对但列表报访问错误，关闭会话、重新 OpenSession（满足“第一笔 0x952B”要求）再探测配对。
- 备选: 只看 DeviceInfo 的 OperationsSupported 判断模式 —— 否决：Z8/ZR 等受限列表与真实可用命令不一致（E1/E2）；只按相机型号硬编码 —— 否决：固件差异不可控。
- 影响: 连接可能多 1–2 个 RTT；逻辑集中在 `NikonCameraClient.listMedia` 与 `CameraSessionManager.connectLocked`。
- 重访: 真机日志显示更简单的判别特征后，可精简探测。

## ADR-004 传输引擎：单任务顺序、8 MB 分段、减半降级、`.part` 续传、App 级保活

- 日期: 2026-12-21 · 状态: 已采纳 · 来源: 用户“快 + 稳”要求 + E4 实机经验
- 背景: PTP/IP 命令通道是单一串行 TCP 管道；下载速度取决于单次事务大小与链路利用率；热点链路可能抖动。
- 决策:
  - 单 worker 顺序下载（不并行开多事务，避免相机端乱序/拒绝）。
  - 直读初始 8 MB 分块（`0x9431`），PTP 错误/超时（且非句柄无效/相机忙）时减半至 0.5 MB；相机返回短块时自适应为短块长度；相机忙 0.4–2.4 秒退避最多 6 次。
  - 标准模式初始走 `0x101B` → 错误切 `0x9431` → 仍失败切 `0x1009` 整文件（重试 2 次从头下载）。
  - 传输中链路异常：保留已写入字节（顺序前缀），自动重连（每任务最多 4 次、重连预算 25 秒）并从 `sink.length()` 续传；协议错乱回滚本分块。
  - `.part` 放 `filesDir/pending`，发布时复制进 MediaStore（复制耗时在“保存中”阶段）。
  - 前台保活：传输期间 `FLAG_KEEP_SCREEN_ON`；缩略图/预览加载在传输期间等待；v1 不实现 Foreground Service。
- 备选: 并发多事务下载 —— 否决：相机端多数固件只接受单会话单事务，风险大且无法在无真机下证明；直接写 MediaStore pending 文件 —— 否决：重试/续传需要本地临时文件与校验；Foreground Service —— 推迟（B2）：增加通知渠道、权限与生命周期复杂度，v1 先保证前台体验。
- 影响: 并行度=1；大文件吞吐依赖单块大小与链路；进程被杀后队列丢失但 `.part` 可被下次同文件续用。
- 修订 (2026-12-21 独立审阅后): `.part` 文件名纳入 `cameraKey + handle + size + 文件名`，避免不同相机/卡复用句柄时误续传；启动时清理超过 14 天的 `.part`；取消检查覆盖 worker 取任务后、首个分块前与发布前；重连期间新 transport 在 `finishConnected` 之前不发布为活动连接，且 `handleLinkLost` 不再取消运行中的重连 job；重连采用总预算（配对后 30 秒 / 自动 20 秒 / 传输 25 秒）。
- 重访: 有真机后测 8 MB 分块是否被多数 Z 机身接受；用户需要后台下载时升级 ForegroundService。

## ADR-005 发现策略：绑定源地址的子网扫描为主，mDNS 辅助，手动 IP 兜底

- 日期: 2026-12-21 · 状态: 已采纳 · 来源: 用户热点流程 + 工程判断
- 背景: 手机作 AP 时，App 无法通过公共 API 列出热点客户端；Android 上 mDNS 组播在热点/部分 ROM 下不可靠；默认路由可能走蜂窝导致连不上热点内客户端。
- 决策:
  - 枚举所有非回环、非蜂窝、非 link-local 的 IPv4 接口（ap/swlan/softap/wlan 优先），对每个 /24（大网段截到本机所在 /24、/28 等按实际前缀）并行探测 48 并发、单地址 250 ms 的 TCP 15740 连接；探测 socket 绑定该接口的本地源 IP。
  - 每个连接（命令/事件）都绑定同一本地源地址，保证出接口正确。
  - 同路由器/相机 AP 场景补充 `NsdManager` 的 `_ptp._tcp.` / `_nikon._tcp.` 发现（带 MulticastLock）。
  - 手动 IPv4 + 端口输入作为最终兜底，并按子网匹配自动选择源地址。
- 备选: 只靠 mDNS —— 否决：热点场景常收不到；读取 `/proc/net/arp` —— 否决：Android 10+ 受限且不可靠；要求用户先手动输入 —— 否决：体验差，仅作兜底。
- 影响: 扫描无命中约 1.5–2 秒；热点网络若有客户端隔离/AP 禁止互访则仍可能失败，需真机验证。
- 修订 (2026-12-22): 按用户要求移除手动输入 IP 入口与对话框（`ManualIpDialog`/`submitManualIp`/`source=manual` 不再存在），发现仅保留相机 AP 网关直连（ADR-012）+ mDNS + 子网扫描兜底。
- 重访: 真机 Android 厂商 ROM 对 AP 接口可见性或源地址绑定有差异时，补充 ConnectivityManager 绑定或手动提示。

## ADR-006 下载落盘：`.part` 临时文件 + MediaStore Images/Video 集合发布

- 日期: 2026-12-21 · 状态: 已采纳（由 L3 实测修正） · 来源: 验证发现（见 validation-report）
- 背景: 初次实现向 `MediaStore.Files` 插入 `RELATIVE_PATH=Pictures/NikonST/`，在 Android 16/17 模拟器上报「Primary directory Pictures not allowed」，所有任务在“保存到系统图库”阶段失败；`.part` 数据本身完整。
- 决策: 发布时按 MIME 选目标集合：`video/*` → `MediaStore.Video.Media`，其余 → `MediaStore.Images.Media`（均 `VOLUME_EXTERNAL_PRIMARY`）；写入后 `IS_PENDING=0`；重名自动加序号；失败清理 MediaStore 行并保留 `.part` 供重试。查询统一走 `MediaStore.Files` 的 `RELATIVE_PATH LIKE 'Pictures/NikonST/%'`。
- 备选: 直接存应用私有目录 —— 否决：系统相册不可见、分享/打开不便；申请 `MANAGE_EXTERNAL_STORAGE` —— 否决：权限过重；继续用 Files 集合并更换目录 —— 否决：不符合用户对系统相册分类的预期，且 Images 集合已验证可用。
- 影响: 发布时多一次本地复制（18.4 MB 在模拟器内无感）；NEF 可存入 Images 集合。
- 重访: 若发现某厂商 ROM 对非标准 MIME 的 Images 插入有限制，可改为先插入 `application/octet-stream` 后再更新。

## ADR-007 UI：Jetpack Compose + Material 3，单一暖金强调色，4 页签

- 日期: 2026-12-21 · 状态: 已采纳 · 来源: (user, 2026-12-21) 指定 MD3
- 背景: 需要现代、统一、可快速迭代且明显符合 MD3 的界面；避免外部字体/图片依赖。
- 决策: Compose Material3（BOM 2026.02.00，material3 1.4.0，Compose 1.10.3）+ material-icons-extended；自建 `NikonStTheme` 亮/暗色板（`#F2D24B` 暖金种子派生）；4 个底部页签（连接/相机/传输/本地）；全局选中态、进度、已连接点等只使用 primary 及其派生；状态语义色仅用 error 色；无外部字体/CDN；查看器独立黑底沉浸层，底部信息/操作面板用 `RoundedCornerShape(28.dp)`；配对用自定义 MD3 Dialog（手动 IP 弹窗已于 2026-12-22 移除），设置用 ModalBottomSheet。
- 备选: 使用系统动态取色（Material You） —— 否决：品牌一致性与截图可控性，且 Android 10/11 无动态取色；View/XML —— 否决：不符合 MD3 迭代效率；加外部字体 —— 否决：离线可用与包体。
- 影响: 页签切换用状态路由（无 Navigation 库）；系统返回由根界面 `BackHandler` 处理：查看器→关闭查看器、相机页选择态→清空选择、其他页签→回到连接页签、连接页再按退出（审阅后补充并已在模拟器验证）。
- 重访: 若需要深链/更多页面，引入 Navigation Compose；若用户希望跟随壁纸动态色，可加开关。

## ADR-008 配对协议兼容两种 `0x952B` 响应形态 + 显式 GUID 持久化

- 日期: 2026-12-21 · 状态: 已采纳 · 来源: E1 vs E4 冲突证据
- 背景: gphoto issue #1314（ZR 固件，2026-10）记录 `0x952B` 返回 `u32 位数 + 数字值字节`，宿主显示/核对后发 `0x935A(0x2001)`，相机弹出确认，事件 `0x4008`，随后不 CloseSession 直接断开重连；N-link 文档与基准实现则记录 `0x952B` 返回 8 字节头 + UTF-16 文本，等待约 8.5 秒后发 `0x935A`。两者在“重连必须同 GUID、`0x935A` 参数 0x2001、配对后相机会重启网络”上一致。
- 决策: 实现运行时自适应两种形态：数字 → 输入 4 位码核对 → 发 0x935A → 等 0x4008（≤8 秒）→ 直接断开重连；文本/空 → 用户确认后等 8.5 秒 → 0x935A（重试 2 次）→ 直接断开重连。GUID 16 字节持久化，默认主机名 `NikonST-<型号>`。
- 备选: 只支持一种形态 —— 否决：证据冲突且真机不可得，双支持成本低；要求用户在手机输入相机码再通过某个参数回传 —— 证据（E1）显示参数固定 0x2001，手机侧仅做本地核对。
- 影响: 配对对话框两套布局；文本形态确认过程约 9 秒需进度提示，确认中提供「取消配对」。`0x935A` 确认成功即本地记录配对（与相机已记住本机一致），随后重连预算 30 秒（单次 connect ≤2.5 秒、handshake ≤8 秒）。
- 修订 (2026-12-21 独立审阅后): 取消配对通过 `pairingPrompt` 身份校验 + `manualDisconnect` 标志中止确认/重连，不再出现取消后又被写成 Failed/Connected 的竞态。
- 重访: 真机确认实际形态后，可把另一形态标为遗留兼容。

## ADR-009 v1 范围裁剪：不做 BLE、遥控、云、后台服务

- 日期: 2026-12-21 · 状态: 已采纳 · 来源: (user, 2026-12-21) 核心流程 + 自主范围控制
- 背景: 用户核心诉求是“热点内预览 + 勾选快传”，SnapBridge 其余功能体量大且依赖 BLE/私有协议/云。
- 决策: v1 只交付连接、相册、预览、下载、本地图库、设置；BLE/遥控/实时取景/云/多相机/ForegroundService 列为非目标或挂起项。
- 备选: 全量复刻 SnapBridge —— 否决：无法在无真机下交付与验证，且偏离“传得快、稳”的重点。
- 影响: 功能面窄但链路完整可验证；文档明确非目标避免误解。
- 重访: 用户提出后续需求时按 ADR 新增增量。

---

## ADR-010 主连接拓扑更正：手机连接相机 Wi‑Fi（相机 AP 模式）

- 日期: 2026-12-21 · 状态: 已采纳（取代 ADR-001 的拓扑部分） · 来源: **(user, 2026-12-21) 明确纠正**：「正确流程是相机点击 Wi‑Fi 连接，然后与智能设备建立 Wi‑Fi 连接，接着相机会显示 Wi‑Fi 的 SSID 和密码。然后手机去连接该相机提供的 Wi‑Fi，连接成功后再打开 App。」
- 背景: 初版把「手机开热点、相机加入热点（STA / 连接到 PC）」当成了主流程，并按此写了引导、默认 mock 模式、文档与截图。用户纠正后确认真实流程是相机自身作为 AP 发出 Wi‑Fi，手机作为客户端接入，再打开 App；这与尼康「连接至智能设备 → Wi‑Fi 连接 → 建立 Wi‑Fi 连接」的官方操作一致，AP 模式下相机通常提供标准 PTP 对象服务且不需要主机配对（E4）。
- 决策:
  1. **主路径改为相机 Wi‑Fi AP**：App 引导改为「相机开启 Wi‑Fi 连接（显示 SSID/密码）→ 手机 WLAN 连接该 SSID → 打开 NikonST 自动发现并连接」；移除手机热点/5 GHz 热点/配对码作为主引导文案。
  2. **发现**：沿用并强化「本机 IPv4 子网 + 绑定源地址扫 15740」——相机 AP 常见给手机 `192.168.1.x/24`、自身 `192.168.1.1`，即候选首个探测目标；mDNS 端点也绑定匹配的 Wi‑Fi 源地址；不依赖互联网。（手动 IP 入口已于 2026-12-22 移除）
  3. **协议**：主路径走标准 PTP 对象模型（`0x9805` 批量列表、`0x90C4`/`0x100A` 缩略图、`0x101B` 8 MB 分段 →`0x9431`→`0x1009`）。（**修订：首连探测顺序已被 ADR-011 取代为列表优先，并加 650ms 事件通道等待与握手重试**。）原直读 `0x9434/0x9421/0x9431/0x9530` 与主机配对 `0x952B/0x935A` 保留为兼容「连接到计算机 / 连接到 PC」STA 或智能设备 STA 请求配对时的能力。
  4. **模拟相机默认值**：`mock_camera.py` 默认改为 `--mode standard --pairing off`（相机 AP 风格）；直读+配对改为显式 `--mode direct --pairing digits`。
  5. **验证与文档**：在模拟器上用默认 AP 风格 mock 重新跑通主路径（自动发现 → `0x952B` 不支持 → `0x9805` 列表 → `0x90C4` 缩略图 → `0x101B` 下载 + 注入 2.5 MB 断线续传 → 本地 NEF 预览），用新截图 01–13 替换旧主截图；原直读+配对 E2E 日志/截图保留为兼容证据；需求、设计、分析、章程、README、验证报告、证据与真机验收清单同步改写。错误/引导文案改为相机 Wi‑Fi 排查（保持连接、勿切回移动数据、确认相机等待画面）。
- 备选: (a) 只改引导不改默认 mock/验证 —— 否决：证据与新主流程脱节；(b) 删除 STA/直读/配对兼容代码 —— 否决：已有 L3 验证且对部分机型/模式有价值，保留为兼容分支成本低；(c) 尝试让 App 自动切换手机 Wi‑Fi 到相机 SSID —— 否决：Android 公共 API 不支持任意切换；系统「Wi‑Fi 网络建议」需用户确认且各 ROM 行为不同，留给用户手动连接（引导写清楚），L4 验证系统切网。
- 影响: 相机 AP 无互联网时依赖 Wi‑Fi 源地址绑定与用户保持连接；兼容分支的配对/直读逻辑不变。（**修订**：ADR-011 已改为列表优先，主路径首次连接不再多一次 `0x952B` 探测 RTT，并增加 650ms 事件通道等待。）旧文档中「手机热点」表述全部改写（历史 ADR-001 保留并标记被取代；独立审阅记录为审阅时快照，顶部加更正说明）。
- 重访: 真机确认 AP 模式下 `0x952B` 的实际响应（是否可能返回非配对数据）与相机 AP 的网关 IP 是否因机型而异；确认真机是否需要额外的 Android 网络绑定（`ConnectivityManager.bindProcessToNetwork`）来对抗系统自动切移动数据。

---

## ADR-011 真机联调后的连接策略修订：列表优先 + 650ms 事件通道等待 + 握手重试 + 诊断日志

- 日期: 2026-12-21 · 状态: 已采纳 · 来源: 用户反馈真机（Nikon Z6II，相机 Wi‑Fi `NIKON_Z_6_2_95782`）连接提示「连接未完成」+ E10（gphoto #976、N-link 真机日志、Z6II 手册）
- 背景: 手机（Xiaomi 14 Pro）安装的是 21:34 构建的旧 APK（含旧「手机热点」引导）；旧实现每次未配对连接都在 OpenSession 后**先发 `0x952B`**，并以 **0ms 间隔**立即建立事件通道、握手失败不重试，且没有 logcat 诊断日志。对照资料：Z6II 等 EXPEED 6 机型在**智能设备（相机 AP）模式**下标准对象命令不加锁（#976）；部分尼康机身在 InitCommandAck 后立即建事件通道会被复位，650ms 稳定等待后成功（N-link `PtpIpLink` 真机日志）；Z6II 官方 Wi‑Fi 模式无需先做蓝牙配对。
- 决策:
  1. **相机 AP 主路径改为列表优先**：首次连接（非手动重新配对）先 `GetDeviceInfo` + `listMedia`，不发送 `0x952B`；只有列表被拒（`CameraAccessException`）或返回空且模式 UNKNOWN 时，才关闭并重开**全新会话**，把 `0x952B` 作为 OpenSession 后第一笔发送以探测主机配对（满足 E1 对配对握手“第一笔”的要求）；手动「重新配对」仍直接探测。配对成功的相机下次直接列表。
  2. **事件通道稳定等待 650ms**：所有握手（初连、重连）在 InitCommandAck 与 InitEventRequest 之间默认等待 650ms；握手遇到链路/超时错误自动重试一次（InitFail 不重试；SessionAlreadyOpen 换 session id 重试）。
  3. **诊断日志**：AppContainer 将 `CameraSessionManager`/`NikonCameraClient`/`PtpIpConnection` 日志写入 logcat（tag `NikonSt`）；`MainViewModel` 记录扫描网段、发现端点（host/来源/本地源地址）、连接目标与失败异常类型/消息，便于真机复现定位。
  4. 复查旧版真机记录：手机曾连接 `NIKON_Z_6_2_95782` 三次（Wi‑Fi 状态正常、约 1.4–8.6 秒后切回家庭 AP），旧 APK 无日志且已被覆盖，无法回溯当时子错误文案；因此不宣称已“确诊旧报错文案”，而以「旧构建 + 已修复的三个高风险点 + 诊断日志」推进真机复测。
- 备选: (a) 保留 probe-first —— 否决：对 Z6II 等旧机身，AP 模式下 `0x952B` 可能不受支持或产生未知副作用，且多一次往返；列表失败后再重开会话探测同样满足 E1。(b) 只改事件等待不改列表顺序 —— 否决：未排除 0x952B 风险且无法诊断。(c) 立即把 650ms 做成可配置设置 —— 暂缓：当前默认固定，真机确认后再决定是否暴露。
- 影响: 模拟器主路径连接少一次 `0x952B` 且每次连接/重连增加 650ms；兼容直读+配对路径在模拟器验证“列表被拒 → 重开会话 → 0x952B 弹配对码”仍正常；真机 logcat 可定位后续失败阶段。
- 重访: 用户解锁手机后，先用 Mac mock 验证完整 UI 连接（当前 Mac `HUAWEI-AP` 同网段），再切到 Z6II 相机 Wi‑Fi 复测并拉取 `adb logcat -s NikonSt:I`；据日志确认/修正剩余兼容点（app 层网络绑定、Z6II 返回码等）。

---

## ADR-012 真机 Z6II 相机 AP 二次失败修复：AP 网关直连（无裸 TCP 探测）+ Wi‑Fi Network 绑定 socket + 事件通道建链即 Probe

- 日期: 2026-12-21 · 状态: 已采纳（L3 已验证，待 Z6II 真机 L4 复测） · 来源: 用户复测反馈（连 Z6II 相机 Wi‑Fi `NIKON_Z_6_2_95782` 后打开 App 仍无法连接，相机显示「无法连接」后退出 Wi‑Fi）+ 真机 logcat（`doc/validation/logs/real-z6ii-ap-failure-2212.txt`）+ E11（ZENCHE / N-link 真机实现）
- 背景: ADR-011 的 22:02 构建（`b9ae909e…`）在真机上的记录：手机已连上相机 AP（`192.168.1.2/24`，网关 `192.168.1.1`，`validation failed` 属相机 AP 无互联网的正常现象）；App 的 `scanFirstSubnet` 命中 `192.168.1.1:15740` 时先做了一次**只建 TCP、不发 PTP、立即关闭**的裸探测；23 ms 后真实命令 socket TCP 建链成功，但相机 5 秒内没有回复 `InitCommandAck`，随后相机退出 Wi‑Fi（AP 消失 → interface down → socket `ECONNABORTED`），重试因 wlan0 已无 IP 报 `EADDRNOTAVAIL`。外部真机实现（E11）：尼康机身同时只允许一个 PTP/IP 客户端，探测/握手会挤占或污染该槽位；相机 AP 无互联网时蜂窝可能仍是系统默认路由，socket 必须由相机 Wi‑Fi `Network.getSocketFactory()` 创建；部分机身 InitEventAck 后需立即 Probe，事件通道就绪后不应保留读超时。
- 决策:
  1. **相机 AP 主路径不再先扫描**（修订 ADR-005/ADR-010 的扫描优先）：`WifiNetworks.cameraApEndpoint` 通过 `ConnectivityManager` 找未 `VALIDATED`（或 SSID 以 `NIKON` 开头）的 Wi‑Fi 链路，直接向 DHCP 网关（无网关且本机为 `192.168.1.x` 时取 `192.168.1.1`）发起真实 PTP/IP 握手；仅当网关 TCP 未建立（`ECONNREFUSED` / 连接超时 / `failed to connect to`）才回退 mDNS + 子网扫描；TCP 已建立后的握手失败不扫描，避免再次裸探测。
  2. **Wi‑Fi Network 绑定 socket**：`PtpIpConnection` 新增可选 `SocketFactory`；`AppContainer` 注入 `WifiNetworks.socketFactoryForHost`（优先匹配 `endpoint.localAddress` 所属 Wi‑Fi Network，其次同子网的 Wi‑Fi Network）；命令/事件/发现探测 socket 均由该 Network 的 SocketFactory 创建，仅在没有网络工厂时退回 `Socket.bind(localAddress)`。
  3. **事件通道**：InitEventAck 后立即发送 Probe(13) 并最多等 1.5 s Pong(14)（无 Pong 也继续），随后事件 socket 设 `soTimeout=0` 无限阻塞读（原实现保留 12 s 握手超时，不回复 Pong 的相机会在空闲 12 s 被误判断线）；心跳仍为每 5 s Probe、16 s 静默判超时。
  4. **诊断日志**：`scan subnets=… [wifi local=… gw=… validated=…]`、`ap direct host:port local=…`、`命令通道已连接 … (wifiNetworkBound=true/false)`、`发送 InitCommandRequest 主机名=…`、`事件通道已建立 (initPong=…)`；`PtpLinkException` 断链失败提示补充「相机可能已退出 Wi‑Fi 模式」。
- 备选: (a) 继续 TCP 扫描但加大重试间隔 —— 否决：裸探测已踩中相机单客户端槽位，重试只会更慢；(b) 把扫描命中的探测 socket 直接复用为 PTP 会话 —— 否决：扫描线程池并发下命中者未必唯一，重构面大；(c) 申请相机 Wi‑Fi `Network` 并 `bindProcessToNetwork` —— 暂缓：`getAllNetworks()` + `Network.getSocketFactory()` 已做到精确绑定，不改变进程默认网络。
- 影响: 相机 AP 主路径连接不再产生任何裸 TCP 探测；有互联网路由器（STA 兼容）仍走 mDNS/子网扫描；无 PTP 服务的网关毫秒级拒绝后回退扫描。模拟器网络为 `eth0`/cellular，`WifiNetworks` 返回空、`wifiNetworkBound=false`，主路径回归通过；Wi‑Fi 绑定分支由 JVM 集成测试（注入 SocketFactory 验证命令+事件双通道均使用它且 `initPong=true`）覆盖。
- 重访: 用 22:27 构建（`d2198d7b…`，63,265,695 字节，22:28 安装到真机）在 Z6II 上复测，核对 logcat 是否出现 `ap direct 192.168.1.1:15740`、`wifiNetworkBound=true`、`发送 InitCommandRequest`、`InitCommandAck`；若仍无 Ack，则排除裸探测因素，下一步抓取 SnapBridge AP 模式流量对照初始化包/主机名，或改用 Z6II「连接到 PC」兼容路径。

---

## ADR-013 真机 Z6II AP 成功后的体验修订：缩略图方向取原图 EXIF、查看器按需原图/缩放/滑动/详情、已下载遮罩、速度瓶颈确认

- 日期: 2026-12-21 · 状态: 已采纳（L3 已验证；新构建待真机复测 UI） · 来源: 用户 Z6II 真机复测反馈（连接已成功）+ 真机 logcat（`doc/validation/logs/real-z6ii-ap-success-2232.txt`）+ 从手机拉取的 0x90C4 缩略图与原图 EXIF 分析
- 背景:
  1. **连接已确认**（ADR-012 L4 通过）：22:32 会话 `wifiNetworkBound=true` → `InitCommandAck connection=1 camera=Z_6_2_8095782` → `initPong=true` → `OpenSession 0x2001` → `GetObjectPropList 207390 字节` → `mode=STANDARD items=176 pairingProbe=false`；0x101B 8 MB 分段下载成功。
  2. **缩略图方向**：Z6II `0x90C4` 大缩略图为 640×424、无 EXIF/APP1；原图 EXIF Orientation 为 1 或 8（竖拍像素未旋转），因此 App 直接显示缩略图时竖拍照片横向。
  3. **查看器模糊且不可缩放/无详情/有箭头**：旧查看器只取 `0x90C4`（640px）并解码到 1800；手势与左右箭头按钮并存；无拍摄参数。
  4. **速度**：手机 Wi‑Fi 状态为 `Frequency: 2412MHz, Wi‑Fi standard: legacy, Link speed: 54Mbps`；日志中 8 MB `0x101B` 稳定约 1.8–2.1 MB/s，接近 54 Mbps 物理上限，与 SnapBridge 同受限于 Z6II 机身 2.4 GHz AP。
  5. 已下载项只有小勾标；用户希望网格中加灰黑遮罩。
- 决策:
  1. **缩略图方向**：`NikonCameraClient.getOrientation` 用 32 KB 前缀（标准 `0x101B` / 直读 `0x9431`）解析原图 EXIF Orientation（`ExifReader`，纯 JVM 单测）；`ThumbnailStore` 缓存 `.ori` 旁文件，旧磁盘缩略图无旁文件时补取一次方向并按 1–8 旋转/翻转；本地缩略图与查看器同样按 EXIF 方向解码。
  2. **查看器按需高清**：`CameraSessionManager.fetchViewerImage`——JPEG 取完整原图（8 MB 分块 `0x101B`，失败切 `0x9431`；进度回调），RAW 取 256 KB 头 + 最大内嵌 JPEG（`DirectPreviewParser`），其它回退 `0x90C4`；已下载项优先本地副本。解码 ≤2560 px（`sampleSize` 按长边取 2 的幂）并应用 EXIF 方向；最多保留 3 张内存图；仅预取下一张，且传输进行时不预取。
  3. **查看器交互**：`HorizontalPager` 左右滑动切上一张/下一张（移除左右箭头按钮）；`transformable(canPan = { scale > 1 })` 双指缩放 1–5× 与单指平移、双击 2.5×/复位；缩略图占位 + 进度徽标「正在加载高清预览 N%」。
  4. **照片信息**：顶部信息按钮弹出 ModalBottomSheet：文件名、类型、大小、分辨率（按 EXIF Orientation 交换宽高）、拍摄时间（优先 EXIF DateTimeOriginal）、相机、镜头、快门、光圈、ISO、焦距、状态/位置；本地查看器同样显示，并仍保留「打开/分享/删除」。
  5. **已下载遮罩**：相机网格 `CameraCell` 在图片上叠加 `Color.Black.copy(alpha = 0.46f)` 遮罩，勾标、RAW 角标与选择圈绘制在遮罩之上。
  6. **速度**：传输期间持有 `WIFI_MODE_FULL_LOW_LATENCY` Wi‑Fi 锁（新增普通权限 `CHANGE_WIFI_STATE`）；分块维持 8 MB（请求间开销相对 4 s/块可忽略）；在设置与连接页兼容说明中注明 Z6II 机身热点 2.4 GHz 约 2 MB/s，更快可让相机走「连接到计算机 / 连接到 PC」接入手机 5 GHz 热点（兼容 STA 直读+配对路径，已实现）。
- 备选: (a) 增大 `0x101B` 分块到 16/32 MB —— 否决：每块 RTT 开销占比 <1%，无实证收益且部分固件可能拒绝；(b) 仅用 `0x9530` 机身预览替代原图 —— 否决：每块 10 KB 多往返、分辨率/可用性未知；(c) 为 Z6II 把主流程改回手机热点 STA —— 否决：用户明确的相机 AP 流程优先，改为在 App 内提示可选兼容路径。
- 影响: 首次查看未下载原图需经 Wi‑Fi 传输整文件（Z6II 10–13 MB 约 5–6 s，有进度）；网格首刷每张新增 32 KB 方向读取（仅一次，之后走 `.ori`）；新增 `CHANGE_WIFI_STATE` 普通权限、`ExifReader.kt`、`WifiPerfLock.kt`；测试 38 项。
- 重访: 真机验证新查看器/遮罩/方向与 Wi‑Fi 锁（新 APK 22:51 构建）；如需验证 5 GHz 速度收益，在 Z6II 上用「连接到 PC」+ 手机 5 GHz 热点跑兼容路径并记录吞吐；后续可评估查看器内视频播放。

---

## ADR-014 反馈 5 项：暂停/继续与取消清理、本次传输批次汇总、设置 MD3 精简与主题、更名 NikonSpeed 与图标重做

- 日期: 2026-12-21 · 状态: 已采纳（L3 已验证，待真机复测） · 来源: (user, 2026-12-21) 反馈 5 项——① 传输过程点击取消删除已下载部分节省空间；② 新增暂停（可恢复），与取消（直接清理任务和文件）分离；③ 传输顶部只显示本次传输的数量和进度、不累加历史；④ 设置只保留关于/缓存管理/下载文件路径，删除本机名称/配对身份/连接方式/传输策略，新增主题设置并按 MD3 规范设计 UI；⑤ 应用名改 NikonSpeed、优化应用图片并修复安装后桌面图标显示异常
- 背景:
  1. 旧取消仅标记 `CANCELLED` 并保留 `.part` 供下次续传，用户无法在取消时释放空间；暂停能力缺失。
  2. 旧 `TransferSnapshot.overall*` 与顶部文案按全部任务（含历史已完成）累加；跨多次传输后顶部数量/进度失真。
  3. 旧设置面板展示大量不可修改的只读项（本机名称编辑、GUID、连接方式、热点速度、传输策略），且只能跟随系统亮/暗。
  4. 旧自适应图标将金色相机前景画在半径 36 的金色环背景上，两者同色叠加成大片黄色色块（圆/方遮罩下形状粘连），单色层复用彩色前景导致主题图标无镂空成实心团，桌面图标显示异常；渲染对比见 `screenshots/26-launcher-icon-old-vs-new.png`。
- 决策:
  1. **暂停/继续与取消清理（`TransferEngine`）**：新增 `TransferStatus.PAUSED` 与 `pause/resume`；暂停保留 `.part` 与已下载字节、不占传输状态（释放常亮/Wi‑Fi 锁），继续从 `.part` 偏移续传；取消为破坏性清理——排队/暂停/失败任务立即移除并删除 `.part`，进行中/保存中置 `cancelRequests`，worker 在分块边界（或发布前）`sink.discard()` 删除 `.part` 并移除任务；删除 `CANCELLED` 状态；`clearFinished` 同时删除失败任务 `.part`；`DownloadSink` 增加 `discard()`，`DownloadSinkFactory` 增加 `deletePartial()`。
  2. **本次传输批次汇总**：`TransferEngine` 用 `batchIds` 维护当前批次；入队/重试/继续时若旧批次已无进行中/排队/暂停任务则新开批次，否则并入；取消/移除/清除已结束移出批次。`TransferSnapshot` 改为 `batchTaskIds / batchBytesDone / batchTotalBytes / batchProgress`（移除 `overall*`），传输页 TopAppBar 副标题与汇总卡只显示本次批次；历史任务仅在下方的全部任务列表中按筛选查看。
  3. **设置 MD3 重做 + 主题**：`ModalBottomSheet` 内用分区标题 + `ListItem` + `SingleChoiceSegmentedButtonRow/SegmentedButton` + `FilledTonalButton` 重写，仅保留 外观（主题：跟随系统/浅色/深色）、存储（下载文件路径 `内部存储/Pictures/NikonST`、缩略图缓存管理+清理）、关于（NikonSpeed / 版本 / 说明与免责声明）。`AppPreferences` 新增 `themeMode`（`theme_mode` 键）持久化，`NikonStRoot` 按模式计算 `darkTheme` 并同步状态栏明暗；删除 `MainViewModel.updateHostName/hostName/hostGuidHex/resetHostIdentity` 与 `AppPreferences.resetHostIdentity`。
  4. **更名 NikonSpeed**：`strings.xml app_name`、`AppPreferences` 默认主机名 `NikonSpeed-<型号>`、连接引导第三步与设置关于文案更新；`applicationId` 保持 `com.nikonst.app`、图库目录保持 `Pictures/NikonST/`、logcat tag 保持 `NikonSt`，避免升级后丢失已下载照片、GUID/配对与既有排障命令。
  5. **自适应图标重做**：`ic_launcher_background` = 径向渐变（`#30312A`→`#0E0F0B`）+ 淡金细环（r=30）；`ic_launcher_foreground` = 66dp 安全区内暖金相机（凸起/机身/镜头/闪光点，镜头内闪电）；新增 `ic_launcher_monochrome` = 同一造型的 `evenOdd` 镂空单色层；`ic_launcher.xml`/`ic_launcher_round.xml` 均引用新单色层。
- 备选: (a) 取消/暂停时强行中断 PTP 数据事务以立即响应 —— 否决：会打乱帧同步并关闭连接，存在占用尼康唯一 PTP/IP 客户端槽位的风险，保持分块边界生效（与旧取消语义一致）；(b) 取消仍保留 `.part` —— 否决：与用户“删除已下载部分节省空间/取消直接清理任务和文件”直接冲突；(c) 顶部继续累加历史 —— 否决：用户明确要求只显示本次传输；(d) 设置保留只读项或折叠 —— 否决：用户明确要求删除不可改项；(e) 同步改包名/图库目录为 NikonSpeed —— 否决：会生成新应用/丢失既有下载可见性，目录名保持不变，用户如需可再迁移；(f) 仅调整旧图标配色 —— 否决：根因是前景与背景同色叠加及单色层无镂空，必须重构层几何。
- 影响: `TransferEngine/TransferModels/TransferScreen/ViewerScreen/LocalGalleryRepository/AppPreferences/MainViewModel/NikonStRoot/Dialogs/ConnectScreen` 与图标资源改动；`TransferEngineTest` 新增 5 项（共 43 项）；取消/暂停在分块边界生效（8 MB 块在真机 ~2 MB/s 下最多等待约数秒）；暂停中的任务不计入活动数、不阻止缩略图/查看器加载。
- 重访: 真机验证暂停/取消延迟与主题切换观感；如用户希望图库目录同步更名为 `Pictures/NikonSpeed`，可先让本地图库兼容查询旧目录再迁移新下载路径；如后续需要后台任务持久化（B2），PAUSED 状态可随之持久化。

---

## ADR-015 反馈 6：相机/本地页签图标区分、相机查看器快预览 + 后台原图升级 + 全分辨率放大、RAW 预览头 512 KB 修复模糊、本地查看器高清与完整 EXIF（修复边界探测 bug）

- 日期: 2026-12-22（用户消息 2026-12-21 深夜）· 状态: 已采纳（L3 已验证；真机待复测） · 来源: (user, 2026-12-21) 反馈 3 项——① 相机 tab 和本地 tab 的图标一样，优化一下；② 相机图库列表点击打开会出现转圈「正在加载高清预览」，并且有的图片显示依旧很模糊，对比 SnapBridge 原版要清晰很多；③ 本地图库列表都是已经下载的，要支持高清显示，支持 EXIF 完整信息显示
- 背景:
  1. `NikonRoot` 页签里相机用 `Icons.Rounded.PhotoLibrary`、本地用 `Icons.Rounded.Collections`，Material 图标库中两者字形几乎相同。
  2. 旧查看器点击后直接整张下载 10–13 MB 原图（Z6II AP 约 2 MB/s → 5–6 s 转圈进度徽标且遮暗画面）；`rawEmbeddedPreview` 只用 256 KB 头，而 Z6II NEF 的 1620/6048 预览 IFD 位于 SubIFD（约 289 KB 处），导致 RAW 只取到 MakerNote 里的 640×424 预览而明显模糊；真机 Z6II JPEG 实测在文件尾部内嵌 MPF 640×424 与 1620×1080（约 0.66–0.75 MB）两档预览，SnapBridge 风格的 2 MP 快速清晰预览可以直接按区间读取。
  3. 本地查看器的 `ThumbnailStore.decodeSampled(open)` 在 `inJustDecodeBounds=true` 的边界探测里写 `open()?.use { decodeStream(...) } ?: return null`——`decodeStream` 在只读边界时返回 null，导致该函数**永远返回 null**，本地查看器只会回退 `MediaStore.loadThumbnail`，对 11 MB 原图返回约 160 px 的模糊图；本地 NEF 同样受 256 KB 头限制只取 640 预览；`ExifReader` 仅解析 11 个字段。
- 决策:
  1. **页签图标**：相机页签改用 `Icons.Rounded.PhotoCamera`（相机机身），本地页签改用 `Icons.Rounded.PhotoLibrary`（图库叠片），与传输/连接明显区分。
  2. **相机查看器两段式加载**：`CameraSessionManager.fetchViewerPreview`（JPEG：256 KB 头解析 MPF → 区间读 1620×1080 内嵌预览，~0.7 MB/0.4 s；RAW：512 KB 预览头 → `pickRawFastPreview` 取 1620×1080 中间档，~1 MB/0.5 s）先给出清晰图；`fetchViewerFull`（JPEG：1 MB 分块 0x101B 整图，`shouldContinue` 每块检查、滑动即中断且不回退；RAW：最大内嵌 JPEG 6048×4024、约 3 MB，带进度）在停留 400 ms 后由 `MainViewModel` 后台升级，失败保留快预览、`upgrading/upgradeProgress` 驱动底部小胶囊（不遮暗/不居中挡图）。`ViewerImage` 增加 `hdBitmap/upgrading/upgradeProgress/settled`；`drainViewerQueue` 以「各页快预览 → 当前页升级」为序；只预取相邻页快预览；取消/失败/切页状态机见设计 §4.2。
  3. **全分辨率放大**：`ThumbnailStore.decodeHighRes` 在堆预算内（`Runtime.maxMemory()` 剩余 + 旋转双份 + 16 MB 余量，必要时 `System.gc()`）解码全尺寸位图（Z6II 6048×4024）；`ZoomableImage` 只在放大到基础 2560 px 位图会被拉伸时切换 `hdBitmap`，适配视图保留干净降采样；`hdBitmap` 仅当前页持有，切页/关闭即释放；内存不足自动退回基础位图。
  4. **RAW 预览头**：`DirectPreviewParser.PREVIEW_HEAD_BYTES = 512 KB` 用于查看器 RAW 与本地 NEF 预览（网格缩略图仍 256 KB）；NEF 缺失 PixelX/Y 时用 `jpegDimensions` 从全尺寸内嵌预览 SOF 补齐；EXIF 合并改用 `PhotoExif.withFallback`。
  5. **本地高清修复**：修正 `decodeSampled(open)` / `decodeHighRes(open)` 的边界探测（先取流、`use { decodeStream }` 后不看返回值，检查 `outWidth/outHeight`）；本地 JPEG/HEIF 直接解码原文件 2560 基础图 + 全分辨率位图；本地 NEF 512 KB 头取 6048 预览。
  6. **完整 EXIF**：`PhotoExif` 扩展 software、offsetTimeOriginal、focalLength35mm、exposureBias(SRATIONAL)、exposureProgram、meteringMode、flash、whiteBalance、colorSpace、bodySerial、lensSerial、gpsLatitude/Longitude/Altitude（GPS IFD）；`ViewerScreen` 的 `appendExifRows` 与 `UiFormat` 新增 `formatExposureBias/ExposureProgram/MeteringMode/Flash/WhiteBalance/ColorSpace/Gps/Megapixels`；「分辨率」附 MP、「拍摄时间」含秒与时区。
- 备选: (a) 仍只下载整张原图作预览 —— 否决：11 MB@2 MB/s 必转圈 5–6 s，与用户「对比 SnapBridge 要清晰、别转圈」诉求冲突；(b) 只用 `0x90C4` 640×424 大缩略图当预览 —— 否决：放全屏仍模糊；(c) 始终强制解码 24 MP 全尺寸 —— 否决：低内存设备易 OOM，改为堆预算内启用并按放大阈值切换；(d) 仅依赖 `MediaStore.loadThumbnail` 显示本地图 —— 否决：对 11 MB 原图返回 160 px 模糊图（正是本次 bug 现象）；(e) 切页时硬取消 PTP 事务 —— 否决：会破坏帧同步，保持分块边界协作取消。
- 影响: 改动 `ui/NikonStRoot.kt`、`protocol/ExifReader.kt`、`protocol/DirectPreviewParser.kt`、`protocol/PtpDatasets.kt`（`jpegDimensions`）、`protocol/NikonCameraClient.kt`（`readPreviewHead/readRangeWithProgress`）、`connection/CameraSessionManager.kt`（`fetchViewerPreview/fetchViewerFull`、1 MB 分块）、`data/LocalGalleryRepository.kt`（`loadHdImage`、512 KB RAW 头）、`data/ThumbnailStore.kt`（`decodeHighRes`、边界探测修复）、`MainViewModel.kt`、`ui/ViewerScreen.kt`、`ui/UiFormat.kt`；测试 49 项（新增 6 项）；Z6II 真实 JPEG 与 raw.pixls.us Z6II NEF 样本作为分析/临时 mock 素材（未入库）。
- 重访: 真机 Z6II 相机 AP 复测（真实 10–13 MB JPEG 预览返回时间、NEF 1620/6048 预览、滑动取消、全分辨率放大与内存占用）；如低内存机型上全分辨率位图总被预算跳过，可评估按缩放区域解码；后续可把 NEF 的 1620 预览也用于网格大缩略图。

---

## ADR-016 新增 USB 有线连接方式：PTP/USB over Android USB Host，与 PTP/IP 共用媒体/传输/UI 层

- 日期: 2026-12-22 · 状态: 已采纳（L2/L3 已验证；真实 Z6II USB 为 L4 待实测） · 来源: (user, 2026-12-22)「目前实现了 wifi 连接方式，但是 z62 这种老机器传输上限很低，新增一种 usb 连接方式，其他模块功能保持一致。先调研尼康的 usb 传输方案，再基于当前实现的基础上进行扩展实现」 + 调研 `doc/context/nikon-usb-research.md`（E12/E13）
- 背景: Z6II 机身 Wi‑Fi AP 实测 2412 MHz / legacy / 54 Mbps，`0x101B` 8 MB 分块约 1.8–2.1 MB/s，受 2.4 GHz 无线硬件上限约束，App 软件侧无法突破（V13/P1）。调研确认：Z6II 经 USB-C 连接主机时作为标准 USB Still Image / PTP 设备（接口类 0x06 / 子类 0x01；尼康 VID `0x04B0`），走 PIMA 15740 PTP/USB 批量容器协议，无需主机配对；gphoto 的 Z6II V1.50 真机日志显示 USB 上支持 `0x1001–0x100b`、`0x101b`、`0x90c4`、`0x9421`、`0x9431`、`0x9434`、`0x9530`（不含 `0x9805`）；参考第三方实测 Z6 USB 约 30 MB/s、Android USB-C 主机常见 USB 2.0 480 Mbps。现有 `NikonCameraClient`/`TransferEngine`/查看器/本地图库均已与传输解耦，适合抽出统一传送接口后接入 USB。
- 决策:
  1. **抽取 `PtpTransport` 接口**（`open/command/dataIn/close`、`cameraGuid/cameraName/isOpen`）：`PtpIpConnection` 与新增 `PtpUsbConnection` 都实现它；`NikonCameraClient` 改持 `PtpTransport`，`CameraSessionManager.activeTransport` 改为 `PtpTransport`；`TransferEngine`、查看器、缩略图、本地图库、设置 UI 全部不变（"其他模块功能保持一致"）。
  2. **`PtpUsbConnection`（纯 JVM PTP/USB）**：PIMA 15740 12 字节小端容器头（length/type/code/txId；type 1 Command/2 Data/3 Response）；`open()` 直接 `OpenSession`（txid 0）并在 `0x201E SessionAlreadyOpen` 时先 `CloseSession` 再重试；`dataIn` 流式读取 Data 容器（校验 txid 与 `declared ≤ maxBytes`）后读 Response，**允许相机在数据阶段直接回 error Response**（不视为传输错误，链路保持可用）；16 KB 内部读缓冲把任意分片 `bulkIn` 拼满 12 字节头/载荷/响应；`onData` 抛 `IOException` 映射 `PtpSinkException`；协议错乱/IO 异常/超时关闭管道并只回调一次 `onLinkLost`；`close(true)` 尽力发 `CloseSession`。不读中断事件端点、不做心跳（USB 无配对事件需求，链路存活由事务错误与拔出广播判定）。
  3. **Android USB Host 接入（`usb/UsbCameraManager` + `AndroidUsbPtpPipe`）**：清单声明 `<uses-feature android:name="android.hardware.usb.host" android:required="false" />`（不新增权限）；`UsbManager.deviceList` 优先识别 Still Image 类（0x06/子类 1/协议 1 PIMA 15740）且含批量 IN/OUT 端点的接口，尼康 VID 设备额外允许回退 class 6 或 vendor-specific 且带批量端点的接口（不选 mass storage 等），列表与默认选择优先尼康；用户点击时经 `requestPermission(device, PendingIntent FLAG_MUTABLE|FLAG_UPDATE_CURRENT)` 弹系统授权（60 秒超时/设备拔出自动结束挂起并回调失败），接收器以 `RECEIVER_NOT_EXPORTED` 注册；`openDevice` + `claimInterface(force=true)` 解除内核驱动占用；`bulkTransfer` 按 16 KB 上限分块（旧版 Android 超长会截断），`close()` 释放接口/关闭连接；监听 `ACTION_USB_DEVICE_ATTACHED/DETACHED` 更新卡片并通知会话。
  4. **会话与生命周期**：`CameraEndpoint` 增加 `link: CameraLink(WIFI/USB)` 与临时 USB 字段（deviceId/vid/pid/deviceName/serial）；USB 连接跳过 `0x952B` 配对探测与配对重开分支，`rePair/rePairFailed` 对 USB 等价重连，不写配对记录与「上次连接」；`cameraKey` 由 `UsbCameraIdentity.guid(vid, pid, serial ?: displayName ?: deviceName)`（SHA‑256 截 16 字节，避免端口变化导致 key 漂移）派生，用于缩略图缓存与 `.part` 文件隔离；`connect()` 在 `Dispatchers.IO` 执行、拔出事件也在 IO 处理（关闭 USB 管道不阻塞主线程）；`currentEndpoint` 在连接开始即记录，失败卡「重试连接」对 USB 重新打开该端点；显式拔出立即 Failed（不空转重连），传输 I/O 中断仍走既有自动重连（4 次/20 秒预算），失败提示按 USB 切换文案；USB 传输不获取 `WiFiPerfLock`（按会话端点判定，Wi‑Fi 重连期间保持锁）；`ConnectScreen` 新增「USB 连接相机」按钮、检测到的「USB 相机」卡片、USB 引导步骤与已连接提示，失败卡对 USB 隐藏「重新配对」。
  5. **验证**：新增 `MockUsbPtpCamera`（Z6II 风格：无 0x9805，可注入分片/断流/残留会话/禁用 0x101B），`PtpUsbConnectionTest` 9 项，全套 58/58 通过；`assembleDebug` + `lintDebug` 0 errors；Pixel_10 模拟器截图 38–41 与 Wi‑Fi mock 回归（连接→6 项列表→DSC_1001 473 KB 下载完成）。
- 备选: (a) `android.mtp.MtpDevice` —— 否决：只提供整文件导入/缩略图等少量接口，无法使用 `0x90C4`/`0x101B`/`0x9431` 区间读与 64 位偏移，不能复用快预览/1 MB 分块/暂停取消，且对 PTP 模式尼康相机支持不确定；(b) libusb/libgphoto2 JNI 移植 —— 否决：构建与包体代价大，Android `UsbManager`+`bulkTransfer` 已足够；(c) USB 大容量存储/读卡器模式 —— 否决：Z6II 不提供且 Scoped Storage 下不可行；(d) 继续只用 Wi‑Fi —— 否决：Z6II 2.4 GHz AP 约 2 MB/s 上限无法突破；(e) USB 插入即自动弹系统授权并连接 —— 否决：会在用户未主动操作时弹出系统对话框；改为显示卡片/按钮由用户点击触发授权；(f) 为 USB 单独写一套相册/下载逻辑 —— 否决：违背"其他模块功能保持一致"，且现有 `NikonCameraClient` 探测链已覆盖 USB 可用操作。
- 影响: 新增 `protocol/PtpTransport.kt`、`protocol/PtpUsbPipe.kt`、`protocol/PtpUsbConnection.kt`、`usb/UsbCameraManager.kt`、`usb/AndroidUsbPtpPipe.kt`、测试 `MockUsbPtpCamera.kt`/`PtpUsbConnectionTest.kt`、调研 `doc/context/nikon-usb-research.md`；修改 `PtpIpConnection`（实现接口、`open()` 无参）、`NikonCameraClient`（`PtpTransport`、中性错误文案）、`CameraState`（`CameraLink`/USB 字段）、`CameraSessionManager`（分支开管道/跳过配对/提示/拔出）、`MainViewModel`（USB 列表、授权连接、失败重试、Wi‑Fi 锁）、`AppContainer`、`ConnectScreen`、`NikonStRoot`、`AndroidManifest`（usb.host feature）；测试 49→58；APK 63,710,117 字节。USB 无中断事件/心跳，空闲断线依赖拔出广播或下一次事务失败；首次真实 Z6II USB 连接需用户按清单实测。
- 重访: 真实 Z6II + Xiaomi 14 Pro USB-C（OTG）按 `real-camera-checklist.md` USB 章节执行 L4：记录枚举、授权弹窗、claim 结果、模式/列表、0x1008 往返耗时、缩略图、8 MB `0x101B` 吞吐（目标 P7 ≥10 MB/s）、查看器快预览、断线/拔出重连与文件落盘；若部分 ROM 上 `claimInterface(force=true)` 失败，考虑设备复位（USB SIC `RESET_DEVICE` 0xFF）/重试策略；若 >4 GB 视频在 USB 上频繁触发 0x101B 回退，可在 USB 模式优先 `0x9431`；若后续支持多台 USB 相机或相机菜单差异，补充按机型提示。

---

## ADR-017 新增「遥控」控制模块：PTP/IP + PTP/USB 共用实时取景、触摸对焦、快门、曝光参数与录像

- 日期: 2026-12-22 · 状态: 已采纳（L2/L3 已验证；真实 Z6II 遥控 L4 待实测） · 来源: (user, 2026-12-22)「调研一下snapbridge控制相机的功能，在当前app中新增一个控制模块，可以实现app可以远程操控相机功能」 + 调研 `doc/context/snapbridge-control-research.md`（E14/E15）
- 背景: SnapBridge 的遥控拍摄以手机屏幕作为实时取景、远程释放快门，并可调整拍摄模式（P/S/A/M）、曝光补偿、快门速度、光圈、ISO、白平衡、触摸对焦与自拍；官方说明仅具备 Wi‑Fi 的机型支持遥控拍摄、变焦仅 COOLPIX、部分机型不支持遥控动画录制。协议侧，libgphoto2/N-link/ZENCHE 记录了尼康 Z 系列的遥控操作码（`0x9201/0x9202/0x9203` 实时取景、`0x9205` 移动 AF 区、`0x90C1/0x9206` AF 驱动/取消、`0x9207/0x100E` 拍摄、`0x920A/0x920B` 录像、`0x9435` 应用模式）与属性（`0x500E/0x500D/0x5007/0x500F/0x5010/0x5005` 经 `0x1014/0x1015/0x1016`，Z 机身快门实际走 `0xD100` 打包分数并与 `0x500D` 双源）。现有 App 的 `PtpTransport` 只有 `command`/`dataIn`，无 data-out 能力，也没有遥控 UI；v1 曾把遥控列为非目标（ADR-009）。
- 决策:
  1. **入口与生命周期**：底部增加第 3 个页签「遥控」（图标 `SettingsRemote`，标签「遥控」）；连接状态下进入页签自动 `0x9201` 开启实时取景并加载参数，离开页签/断开/链路丢失/重连中自动停止（离开/失败时异步 `0x9202`，并在本次进入后拍过照时触发一次相册刷新）；重连成功且仍停留在遥控页时自动重启取景。传输进行中（`isTransferring`）不自动开启实时取景并提示先在「传输」页暂停/等待完成。
  2. **传输层 data-out**：`PtpTransport` 新增 `dataOut(opcode, params, data, timeoutMs): PtpResponse`；`PtpIpConnection` 发送 `OperationRequest(DataPhase=2 Out)` + `StartData(9: txId+u64 长度)` + `Data(10)/EndData(12: txId+分片)`（≤64 KB 分片）后读取响应（期间兼容 Probe/Event）；`PtpUsbConnection` 发送 `Command` 容器 + `Data` 容器（type=2、同 opcode/txId、length=12+len）+ 读取 `Response`；`NikonCameraClient.setDevicePropValue(0x1016)` 使用它。
  3. **协议封装（`protocol/RemoteControl.kt`，纯 JVM）**：`DevicePropDesc`（解析/编码 PTP DevicePropDesc，GetSet=1 可写、0 只读；枚举/区间展开上限 512）；`LiveViewFrame` + `parseLiveViewFrame`（`extractJpeg` 取 SOI..EOI；解析 Nikon 大端帧头 major/whole/display 域，缺头或异常回退默认 4000×3000 坐标箱）；`ShutterValues`（0x500D 1/10000 s 档位表、格式化、`0xD100` 打包分数编解码与秒匹配）；`RemoteValues`（光圈/ISO/EV/拍摄模式/白平衡标签）；`RemoteControlClient`（`loadProperties` / `setProperty` / `startLiveView` / `endLiveView` / `fetchLiveView` / `afDrive` / `touchFocus` / `capture` / `startMovie` / `stopMovie`）。`NikonCameraClient` 与 `CameraSessionManager` 暴露对应只读/写入/取帧遥控方法（IO 线程、沿用传输命令锁）。
  4. **实时取景与资源协调（`remote/RemoteControlManager.kt`）**：帧循环每帧 ~90 ms 拉 `0x9203`（模拟器+回环 mock 实测约 8–10 fps），JPEG 解码上限 1280 px；取景框固定 3:2 + `ContentScale.Fit`（不随帧尺寸变化跳动）；`0x2019/0xA004` 重试 25 次、`0xA00B` 重试 6 次后进入 ERROR，硬错误立即 ERROR；对焦/拍摄/参数写入/录像期间暂停拉帧（单命令通道操作优先）；拍摄保护窗口 1.2 s（完成后 0.7 s 再释放按钮）；代际计数使离开/重连后的旧协程失效；`MainViewModel` 把 `isTransferring || liveViewActive || recording` 纳入屏幕常亮，把 `isTransferring || liveViewActive` 纳入 Wi‑Fi 低延迟锁（USB 不持锁）。
  5. **交互与协议细节**：点击取景按归一化坐标 → `LiveViewFrame.afCoord` → `0x9205` → 150 ms → `0x90C1`，并叠加对焦框；「对焦」按钮单独 `0x90C1`；快门默认先 `0x90C1` 等 1.2 s 再 `0x9207 [0xFFFFFFFF, 0]`（`0x2006` 回退单参、`0x2005` 回退 `0x100E(0,0)`，忙重试 ≤5×350 ms，AF 失败仍尝试释放）；「快门自动对焦」开关与「自拍: 关/2s/5s/10s」Chip（客户端倒计时，覆盖层大数字，结束自动拍摄）；录像 best-effort `0x9435(1)+0x920A` / `0x920B+0x9435(0)`，失败提示部分机型需切视频模式；拍摄参数卡片经 `0x1014` 读取 6 项（拍摄模式、快门、光圈、ISO、曝光补偿、白平衡），仅显示相机返回项，只读项加锁；`0x1016` 写入后整组重读；快门同时尝试 `0x500D`（可写时）与 `0xD100`（打包分数，按档位标称值还原因此 1/800 发送 `0x00010320`），回读 `0xD100` 秒数/`0x500D` 5% 容差确认，不符提示检查拨盘 M/S 档；错误码统一中文映射（`0x2005/0x2006/0x200F/0x200A/0x201C/0x2019/0xA002/0xA004/0xA00B`）。
  6. **模拟与验证**：`MockNikonCamera`/`MockUsbPtpCamera` 支持 data-out、属性表（DevicePropDesc 读写、0x500D↔0xD100 联动）、实时取景帧（512 字节 Nikon 大端头 + 合成 JPEG）、AF/ChangeAfArea/拍摄（新增对象）/录像/应用模式；Python `mock_camera.py` 同能力（实时取景循环真实 JPEG 预览帧 + 512 字节头、拍摄在内存追加新对象并发 `0x400D` 事件）；新增 JVM 测试 9 项（`RemoteControlTest` 4、`RemoteControlIntegrationTest` 4、`PtpUsbConnectionTest` USB 遥控 1）共 67 项；Pixel_10 模拟器 + Python mock 最终构建 E2E（截图 44–53、`logs/remote-e2e-mock.log`、`logs/remote-e2e-logcat.txt`）。
- 备选: (a) 只做遥控快门/取景，不做曝光参数 —— 否决：SnapBridge 遥控拍摄的核心是取景 + 快门 + 曝光/白平衡/模式可调，缺参数与需求「远程操控相机」不匹配；(b) 引入 libgphoto2 JNI/第三方 SDK —— 否决：与 ADR-002 自研纯 Kotlin 协议核心冲突，构建与包体代价大；(c) 快门只写标准 `0x500D` —— 否决：N-link 实证 Z 机身遥控下 `0x500D` 可能只读/被忽略，必须 `0xD100` 双源或反之；双写 + 回读为最稳妥；(d) 实时取景与下载/缩略图并行 —— 否决：单命令通道会互相阻塞且相机易回忙，改为传输中不自动开启取景、离开遥控页即停止；(e) 触摸对焦用固定 4:3 坐标箱 —— 否决：N-link 实证 AF 域为帧头 whole/display 域，固定箱会在有裁切/非 4:3 时偏移；(f) 取景框随每帧宽高比自动变化 —— 否决：模拟器 E2E 中发现帧尺寸变化导致取景框高度和下方按钮位置跳动、点击错位，改为固定 3:2 取景框；(g) 为遥控引入 BLE 配对/激活 —— 否决：现有 Wi‑Fi/USB 会话即可发送遥控指令（Z6II 待 L4 确认），不扩大范围。
- 影响: 新增 `protocol/RemoteControl.kt`、`remote/RemoteControlManager.kt`、`ui/RemoteControlScreen.kt`、测试 `RemoteControlTest.kt`/`RemoteControlIntegrationTest.kt`、调研 `doc/context/snapbridge-control-research.md`；修改 `PtpTransport`/`PtpIpConnection`/`PtpUsbConnection`（dataOut）、`PtpConstants`（操作码/属性码/错误码）、`NikonCameraClient`（遥控方法）、`CameraSessionManager`（遥控 API）、`MainViewModel`（`MainTab.REMOTE`、remote manager 挂载、切页/断线/重连联动、屏幕常亮与 Wi‑Fi 锁 combine）、`NikonStRoot`（5 页签与新页面）、`MockNikonCamera`/`MockUsbPtpCamera`/`PtpUsbConnectionTest`、`tools/mock_camera/mock_camera.py`；测试 58→67；APK 64,519,668 字节（SHA-256 `52730f40…`）；`lintDebug` 0 errors / 14 warnings / 1 hint；未新增权限；现有 58 项测试与 Wi‑Fi mock 连接/相册流程无回归。
- 重访: 用真实 Z6II（相机 Wi‑Fi AP 与 USB 各一次）按 `real-camera-checklist.md` §8 执行 L4：记录 `0x9201/0x9203` 分辨率与帧率/首帧耗时、`0x9205` 后机身 AF 框是否落点一致、`0x90C1` 等待时间是否合适、`0x9207` 拍摄与对象新增、`0xD100`/`0x500D` 写入回读、`0x1016` PTP/IP 与 USB data-out、录像是否需先切视频模式（必要时调用可写的 `0xD1A6` 或提示）、白平衡/拍摄模式枚举标签复核；若真机某操作返回 0x2005 则依赖已实现的隐藏/报错逻辑并在 UI 上给出对应说明；后续可扩展 B 门（`0x920C TerminateCapture`/`0x100F`）、连续对焦按住、放大对焦与对焦峰值。

## ADR-018 反馈修正：连接页去地址/标识信息、对焦框对齐相机回显、参数改行内左右滚轮

- 日期: 2026-12-22 · 状态: 已采纳（L2/L3 已验证；真实 Z6II 对焦框对齐与滚轮手感待 L4 复测） · 来源: (user, 2026-12-22) 反馈 3 项：「1.连接页面，usb连接时，usb相机那里不需要显示USB 04...和尼康相机，高速传输，wifi连接的时候也不需要显示ip和端口。 2.遥控对焦时，对焦框和相机实际的对焦点不一致。3.拍摄参数都需要点击进入二级菜单调整，优化下交互，改成可以直接左右滚轮滑动调整参数」；协议口径参考公开实机实现 N-link 的 `LiveViewHeader`/`FocusTapMapper`（E15）
- 背景: ① 连接页把工程诊断信息暴露给用户：USB 卡片显示 `USB VVVV:PPPP · 尼康相机 · 高速传输`，Wi‑Fi 路径在发现卡/上次连接/连接中状态/已连接卡/失败提示/引导文案展示且仅在调试日志需要的 IP:端口。② 遥控触摸对焦存在两处错位源：Compose 点击把整个 3:2 取景框（含 `ContentScale.Fit` 黑边）当作 0..1 归一化，非 3:2 帧或黑边台面点击会换算偏移；且画面只画本地点击点，不反映相机帧头回报的真实 AF 区域（相机可能吸附到最近 AF 点/主体检测框）。③ 六项拍摄参数需点开 BottomSheet 二级菜单再选择，调节路径长。
- 决策:
  1. **连接页信息精简**：`UsbCameraCard` 移除 VID/PID/「尼康相机/PTP 相机」/「高速传输」副标题，仅保留相机名、USB 图标、授权状态与「USB 连接」操作；`FoundCameraCard` 副标题仅显示来源标签（Wi‑Fi 扫描/mDNS/上次连接）；「上次连接」卡移除 `host:port` 行（名称缺失回退「相机」）；`ConnectedCard` Wi‑Fi 仅显示访问模式、USB 追加「· USB 连接」；`CameraSessionManager` 连接中状态改「正在连接相机…」、失败提示与 `ConnectScreen` 三步引导移除 `192.168.1.1:15740`；`MainViewModel` 发现状态改「检测到相机 Wi‑Fi，正在直接连接相机…」「已发现相机」。IP/端口仍只出现在 `NikonSt` 调试日志中。
  2. **对焦对齐**：UI 按帧位图宽高计算 `ContentScale.Fit` 实际显示矩形（`fitRect`），点击只在该矩形内归一化（黑边点击忽略）；`LiveViewFrame` 新增 `jpegWidth/jpegHeight/cameraAfArea: NormalizedRect?`，`parseLiveViewFrame` 按 N-link 核对版式解析 Nikon 帧头 display 宽高/中心（20–26）、JPEG 宽高（28/30）与 AF 区块（43–46、48 起 4×u16；v1 上限 42 / v2 上限 64；whole 域越界槽位丢弃），角色优先级 跟踪 > 选中主体 > 主体 > 主控制 > 次控制 > 首个有效区域，换算到显示图像域 `(x − origin)/domain`；display 不可用时回退 JPEG 居中域（`(whole − jpeg)/2`）→ whole 域 → 默认 4000×3000。`RemoteControlManager` 每帧把 `cameraAfArea` 写入 `RemoteUiState`，点击时清空回显先画点击点；UI 优先绘制相机回显 AF 区域（最小 36 dp，位置/尺寸按 fit 显示矩形），无回显时回退点击点 44 dp 框。模拟相机（`MockNikonCamera`/`MockUsbPtpCamera`/Python `mock_camera.py`）在 `ChangeAfArea` 后于帧头回显活动 AF 区域。
  3. **参数行内滚轮**：删除 `PropertyRow`+`PropertyPickerSheet` 二级菜单；`PropertyWheelRow` 为每项可写参数渲染左侧标题（64 dp）+ 行内 `ParameterWheel`：`LazyRow` 固定 104 dp 选项、对称 `contentPadding` 居中、`rememberSnapFlingBehavior` 按中心吸附、初始/回中状态以 `(index−1, itemWidthPx)` 预置前一项可见；居中项用 `centeredIndex`（按内容坐标 offset 0 判定）高亮胶囊（`surfaceContainerHighest` + primary 文字），相邻项淡显；`snapshotFlow { isScrollInProgress }` 仅停止后读取居中项，与当前值不同才 `onPick`（`0x1016` 写后整组重读）；`busy` 期间禁用滚动/点击并在行尾叠加 16 dp 进度，`currentIndex/busy` 变化时回中（失败回弹）；只读项保留锁与「只读」，相机值不在枚举列表时前置合成项（回选不写）。
- 备选: (a) 对焦框只在本地点击点加校准系数 —— 否决：相机可能吸附 AF 点/主体识别，没有单一系数能对齐，且无法感知真实落点；帧头已携带相机实际 AF 区域，应以其为准。(b) 把点击归一化继续以整个取景框为基准、把黑边也映射到坐标域 —— 否决：N-link 实机经验表明黑边计入归一化会系统性偏移，点在黑边上也不应触发对焦。(c) 用 `HorizontalPager` 做滚轮 —— 否决：一次只显示一页而非「左右邻居可见」的轮盘观感，且首尾不能自动居中；`LazyRow` + 居中吸附 + 对称 padding 更接近滚轮且可点选侧项。(d) 滑动过程中每次经过选项即写入 —— 否决：一次甩动会触发多次 PTP 写+整组重读，既慢又可能被相机忙拒；改为停止后单次写入。(e) 继续保留二级菜单并加左右按钮 —— 否决：用户明确要直接左右滚轮滑动，二级菜单路径长。
- 影响: 修改 `ui/RemoteControlScreen.kt`（取景 fit 归一化、`AfBoxOverlay`、`fitRect`/`normalizeTap`、`PropertyWheelRow`/`ParameterWheel`/`centeredIndex`，移除 `PropertyPickerSheet`）、`protocol/RemoteControl.kt`（`NormalizedRect`、`LiveViewFrame` 字段、`parseLiveViewFrame`/`parseActiveAfArea`）、`remote/RemoteControlManager.kt`（`RemoteUiState.cameraAfArea` 及帧循环/点击状态）、`ui/ConnectScreen.kt`、`MainViewModel.kt`、`connection/CameraSessionManager.kt`、测试 `RemoteControlTest`（+3 项）/`RemoteControlIntegrationTest`（AF 回显断言）/`MockNikonCamera`/`MockUsbPtpCamera`、`tools/mock_camera/mock_camera.py`；文档 R1/R23/R24、设计 §3.6/§6.2、V19、验证报告 §4.15、真机清单 §8。
- 重访: 用真实 Z6II 按 `real-camera-checklist.md` §8（RC-R2/R5）复测：确认 `NikonChangeAfArea` 落点与机身 AF 框一致、实时取景帧头确实携带 AF 区块且 `cameraAfArea` 与机身对焦框重合（若固件 AF 字段与公开版式不同导致不显示，自动回退点击点框，需记录真实帧头字节后调整）；确认行内滚轮在真机 PTP 写入耗时下的禁用/回弹观感，必要时加入防抖或写入前预览。

## ADR-019 反馈第 8 轮：USB 已连接隐藏 Wi‑Fi 文案、快捷入口统一、已下载屏蔽勾选与本地删除重下、Lumia 风格水平参数拨盘、移除滑动提示、App 内视频播放

- 日期: 2026-12-22 · 状态: 已采纳（L2/L3 已验证；真机 USB 已连接态、拨盘真机手感与真实相机视频待 L4 复测） · 来源: (user, 2026-12-22) 反馈 6 项——①「连接页面如果当前已经usb连接了，就不用再显示wifi连接相关的信息」；②「上次连接这个item的高度和上面搜索相机，usb连接相机这些item字体，高度都保持一致，这样视觉上统一。优化视觉效果」；③「相机列表，已经下载的有灰色遮罩了，但是仍然可以勾选重复下载，本地已经下载的照片屏蔽下载勾选，如果本地删除了则可以重新下载」；④「拍摄页面的参数调整界面重新设计下，设计成水平拨盘那种交互样式，类似之前诺基亚lumia手机拍摄菜单那种」；⑤「本地点击照片，不需要显示左右滑动切换这种提示，这种正常人都能理解」；⑥「本地点击视频，要支持能够预览播放，app内部要支持简单操作的播放」
- 背景: ① 连接页头部副标题（「Wi‑Fi 无线直连 · …」）与已连接 USB 提示仍提 Wi‑Fi；② 两个主按钮 54/48 dp、默认/`titleMedium` 字号，「上次连接」OutlinedCard 为 `titleSmall` 双行内边距高度不统一；③ 已下载格子的灰黑遮罩正确，但选择圈与长按仍可选中，且 `isDownloaded` 把 `TransferEngine` 已完成记录当作永久已下载——本地删除后完成记录仍在，导致无法重下；④ 拍摄参数为六行行内左右滚轮（R24/ADR-018），用户希望改为 Nokia Lumia 专业拍摄相机的「一排虚拟旋钮 + 环形/水平拨盘」体验；⑤ 本地/相机查看器信息胶囊含「左右滑动切换」多余提示；⑥ 本地视频仅显示 MediaStore 帧与「打开」（交系统应用），无法 App 内预览播放（设计 §8 原列后续项）。
- 决策:
  1. **连接页 USB 已连接去 Wi‑Fi 文案**：`ConnectScreen` 计算 `usbConnected = (state as? CameraState.Connected)?.endpoint?.isUsb == true`；为真时副标题改为「USB 高速传输 · 原图快传 · 断点续传」，底部提示改为「提示：传输期间请保持 USB 数据线连接，并让相机保持开机。」；未连接/Wi‑Fi 连接保持原文案。已连接卡「标准 PTP 模式 · USB 连接」等保持。
  2. **快捷入口统一规格**：「搜索相机」「USB 连接相机」「上次连接」三项统一 54 dp 高、`MaterialTheme.shapes.large`、主文案 `titleMedium`（16 sp SemiBold）、前置图标 20 dp、「等待 USB 授权…」同为 `titleMedium`；「上次连接」改为同高 OutlinedCard（`History` 图标 + 「上次连接：名称」+ 右侧 `labelLarge` primary「快速连接」），与前两项间距 10 dp。
  3. **已下载判定收敛到本地副本 + 当前完成记录，删除即恢复可重下**：`MainViewModel.isDownloaded(cameraKey, media) = localCopyOf(media) != null || transfer.isCompleted(taskId)`。`CameraGalleryScreen` 已下载格隐藏选择圈、`combinedClickable` 长按为空操作（不选中、不触发点击）、`全选`/底部全选只选未下载项、`toggleSelect`/`selectAll`/`downloadSingle`/`enqueueAndOpen` 统一跳过已下载项；`CameraViewer` `downloaded` 同源。`deleteLocal` 成功后删除 `localMediaId`/`localUri` 匹配的 COMPLETED 任务记录并刷新本地；`refreshLocal` 在查询前快照已完成任务、查询后对本地 rows 中缺失的完成记录调用 `transfer.remove`（清理 App 外删除导致的失效记录，避免查询/发布竞态误删）；连接成功与 `switchTab(CAMERA/LOCAL)` 触发 `refreshLocal`；`_localMedia` 更新时把已下载 handle 从 `_selection` 剔除。`TransferEngine.enqueue` 对 COMPLETED 的既有语义不变（仍不重复入队）。
  4. **Lumia 风格参数拨盘**：`ExposurePanel` 改为 `ParameterDialRow`（6 个圆形旋钮，按属性码映射图标 `PhotoCamera/ShutterSpeed/CameraAlt/Iso/Exposure/WbSunny`，显示紧凑当前值（模式取首字母 A/P/S/M/AUTO）与名称；选中主色高亮；只读右下锁标；写入中显示进度；点选切换当前属性）+ `ParameterDial`（浅弧刻度盘：`DIAL_RADIUS=108dp`、`DIAL_HEIGHT=156dp`、`DIAL_STEP_DEG=14°`、半扫掠 60°；当前档长刻度 `primary` 高亮、相邻/远处刻度渐隐并夹带 1/3 细分刻度；弧顶固定暖金三角指针与圆点；居中大号 `headlineSmall` 读数；横向拖动 `26 dp/档`，松手弹簧吸附最近档位，点刻度按 `atan2` 角度跳到该档；`LaunchedEffect(currentIndex,busy)` 在外部值变化/失败回弹时动画回中；仅吸附到与相机当前值不同的档位才 `0x1016` 写入，busy/非 LIVE/拍摄中禁用并显示「写入中…」，只读显示「只读」不可拖动，当前值不在枚举内时前置合成项）。删除 `PropertyWheelRow`/`ParameterWheel`/`centeredIndex`。
  5. **移除滑动提示**：`CameraViewer` 与 `LocalViewer` 的 `InfoPills` 删除「左右滑动切换」。
  6. **本地视频 App 内播放**：`LocalViewer` 视频页改用 `LocalVideoPage`：`AndroidView` 包裹系统 `VideoView`（不引入新依赖），按 `LocalMedia` 宽高比（未知回退 16:9）在 `BoxWithConstraints` 内适配；`onPrepared` 后若页面 `active` 自动 `start()`；底部控制条含 40 dp 播放/暂停 `IconButton`、当前时间/总时长（`formatVideoTime`：`m:ss`/`h:mm:ss`）、Material3 `Slider` 拖动 seek（拖动中暂停位置轮询，松手 `seekTo`）；画面中央暂停/重播 `Surface(onClick)` 大按钮与全画面点击切换播放/暂停；完成显示重播；`LaunchedEffect(active)` 在滑离该页、打开照片信息或删除弹窗时暂停；`DisposableEffect` 停止并释放；加载中显示进度、失败显示「无法播放该视频」并保留底部「打开/分享/删除」。
- 备选: (a) 仅用 `requestedOrientation`/系统播放器 Intent 播视频 —— 否决：用户明确要求 App 内简单操作播放；(b) 引入 Media3 ExoPlayer —— 否决：与 ADR-002「不引入重型第三方库」冲突，系统 `VideoView` 足以覆盖本地 MP4 预览播放；(c) `MediaPlayer + TextureView` 手写解码 —— 备选可行但代码量更大，当前 `VideoView` 已在模拟器验证（H.264 MP4 10 s），若真机遇到层级/兼容问题再切换；(d) 拨盘继续沿用行内滚轮/横向 `HorizontalPager` —— 否决：用户明确要求 Lumia 风格水平拨盘；`LazyRow` 一次只显示一页且无环形观感；(e) 六个参数全部做成同心大环 —— 否决：手机竖屏宽度下拥挤且不可点选切换；(f) 已下载继续靠 `completedIds` 判断 —— 否决：删本地文件后记录仍在导致无法重下（正是本次问题根因）；(g) 删除本地文件时直接改 `TransferEngine.enqueue` 允许重入已完成任务 —— 否决：破坏「已完成不重复入队」语义与既有单测，改由调用方删除记录。
- 影响: 修改 `ui/ConnectScreen.kt`、`ui/CameraGalleryScreen.kt`、`ui/NikonStRoot.kt`、`ui/ViewerScreen.kt`、`ui/RemoteControlScreen.kt`、`ui/UiFormat.kt`、`MainViewModel.kt`；新增截图 `screenshots/59`–`67`、日志 `logs/feedback8-*`；JVM 测试保持 70/70（纯 UI/状态逻辑变更，无协议改动）、`assembleDebug` 64,952,100 字节（SHA-256 `e80fcbf1018f6c1da7e07ecac649d728a0c1aef07d55a5e29cdbd5ee68d30c07`）、`lintDebug` 0 errors / 14 warnings / 1 hint；未新增权限、未新增依赖。
- 重访: 真机 Z6II 复测遥控拨盘在 PTP 写入耗时下的禁用/回弹手感与 tick 点选精度（并入 P8）；真实 USB 已连接连接页文案/提示需真机核对（模拟器无法直通 USB PTP，仅 L2/走查）；真实 Z6II 视频（H.264/HEVC）在 `VideoView` 的解码兼容与进度拖动观感按真机结果决定是否改用 Media3/textureView；如后续需要倍速、画中画或后台音频再引入 Media3。

## ADR-020 反馈第 9 轮：启动不自动扫描、UI 设计规范统一、本地网格铺满、本地共享元素、MD3 交互动效、去序列号、预览页直方图

- 日期: 2026-12-24 · 状态: 已采纳（L2/L3 已验证；真实手机上的动效观感/直方图可读性/整体视觉规范待用户 L4 确认） · 来源: (user, 2026-12-24) 反馈 7 项——①「打开app后不要自动扫描」；②「整个app内的ui设计统一规范，包括字体大小，颜色，样式，尺寸等等」；③「本地照片列表的图片组件调整图片缩放模式填充满item，目前有的照片内容会留黑边」；④「本地照片点击查看大图添加共享元素动效」；⑤「app其他交互，分析适合添加交互动效的地方，适当添加交互动效提升体验，但是要严格遵循md3设计规范」；⑥「照片详情把相机和镜头序列号删除不显示」；⑦「照片预览页右上角添加一个半透明区域，显示照片的直方图信息」
- 背景: ① `MainViewModel.init` 在应用启动时无条件 `startScan(autoConnect = true)`，用户一打开 App 就扫描/连接，且连接页第 3 步引导与 R2/R3 文档写的是「打开自动连接」；② UI 迭代中积累了偏差：连接页标题 28 sp vs 其他页 22 sp、相机页标题 16 sp、设置弹层 24 sp vs 照片信息 22 sp、按钮高度 46/48/52 dp 混用、按钮前导图标 17/18/20 dp、网格 12 dp 圆角与 3/4 dp 间距是散落字面量、黑色覆盖层 alpha 值与录制红硬编码在多处、进度条轨道色不一致、`labelSmall` 未在 Typography 显式定义；③ 本地缩略图直接用 `ContentResolver.loadThumbnail(Size(size,size))`，部分 ROM 返回带黑边（letterbox）的方形缩略图，网格 `ContentScale.Crop` 无法去掉已烘焙黑边；④ 本地网格与全屏查看器之间只有整页切换，没有共享元素；⑤ 页面切换/状态变化/选择/列表变化基本是硬切，缺少符合 MD3 的反馈；⑥「照片信息」仍显示机身/镜头序列号（R8 原列）；⑦ 查看器只有信息按钮，无直方图。
- 决策:
  1. **启动不自动扫描**：`MainViewModel.init` 只保留 `refreshLocal()`，删除 `startScan(autoConnect = true)`；扫描/连接仅由显式操作触发（「搜索相机」「上次连接」/发现卡片/USB 卡片/空态「去连接相机」按钮）。同步改写连接页第 3 步引导标题/正文（不再说「打开自动连接」），更新 R1/R2/R3/设计 §3.1。
  2. **统一设计令牌与共享组件**：`ui/Theme.kt` 新增 `AppDimens`（页面 16 / 卡片 18 / 区块 16 / 条目 10；快捷入口 54 dp、标准按钮 48 dp；图标 16/18/20 dp；网格 4/3/16 dp；单元格 12 dp；直方图 112×60 dp）、`AppShapes`（cell 12/badge 8/pill 50/viewerSheet 顶部 28）、`AppOverlays`（badge 黑 64% / scrim 黑 46% / chip 55% / panel 60% / viewport 72% / unselectedFill 35% / focusRing 白 90% / onOverlay 白 / onOverlayMuted 白 72% / recording `#E53935`）、`AppMotion`（Short2 100/Short3 150/Short4 200/Medium1 250/Medium2 300 ms 与 5 条 MD3 标准/强调缓动曲线）、完整 `AppTypography`（补 `labelSmall` 11 sp Medium）。`ui/Components.kt` 新增 `AppTopBar`（全页签 `titleLarge` 22 sp 标题 + `bodySmall` 副标题 + 操作区，相机页用 `titleContent`）与 `SectionTitle`（`titleSmall` 主色分节标题）。连接页头部改用 `titleLarge` + `bodySmall`；设置/照片信息弹层标题统一 `titleLarge`；按钮高度/图标尺寸/网格参数/弹层圆角/进度条默认轨道/覆盖层颜色与录制红全部改引令牌；`app/build.gradle.kts` 显式声明 `androidx.compose.animation:animation`（同 Compose BOM 内已有版本）。
  3. **本地缩略图铺满**：`LocalGalleryRepository.loadThumbnail` 改为 `decodeImageThumb` + fallback：读取 128 KB 头用 `BitmapFactory` 边界探测；可解码图片按 `ExifReader` 方向以 `ThumbnailStore.decodeSampled(open, maxOf(sizePx,512), orientation)` 从源流解码（保持真实宽高比）；不可解码的 RAW 读 512 KB 预览头、`DirectPreviewParser.findEmbeddedJpegs` 取最大内嵌 JPEG 并按 EXIF 方向解码；视频或源解码失败才回退 `MediaStore.loadThumbnail`。`LocalScreen.LocalCell` 图片 `ContentScale.Crop` + `fillMaxSize` + `clip(AppShapes.cell)` 铺满方形单元格。
  4. **本地网格→查看器共享元素**：根界面包 `SharedTransitionLayout` + `AnimatedContent(targetState = activeViewer, contentKey = { viewer/main })`（滑动换页不重放）；`LocalCell` 图片与 `ZoomableImage` fit 后真实图片 Box 挂同一 `sharedBounds`（key `local-photo-<id>`，`ResizeMode.scaleToBounds(ContentScale.Crop, Center)`，boundsTransform 320 ms emphasized-decelerate）；进入时照片从单元格放大到查看器图片矩形，网格/查看器其余内容仅淡入淡出（不做整页缩放，避免 HorizontalPager 邻页露出）；关闭时反向收回，网格滚动位置由 AnimatedContent 的 SaveableStateHolder 保留。`ZoomableImage` 改为「外层手势容器 + 居中 fit 图片 Box（`graphicsLayer` 缩放/平移）」，手势与缩放数学保持原语义。
  5. **MD3 交互动效分析落地**：新增设计 §6.3 表，逐项列出适用/不适用位置与参数：底部页签 Shared Axis X（8% 位移、210 ms 延迟 90 ms 淡入 / 90 ms 淡出、emphasized 缓动）；共享元素 Container Transform；选择态底部栏竖向滑入滑出 + 淡入淡出；连接状态卡 Fade Through（90 ms 淡出缩 0.92 / 延迟 90 ms 淡入缩回）；相机选择圈颜色过渡 150 ms、勾选/已下载徽标缩放淡入、遮罩 200 ms 过渡、刷新图标/进度条 150 ms 淡入淡出；缩略图 Crossfade 200 ms；网格与任务列表 `animateItem()`；相机查看器操作区 5 态交叉淡入淡出；双击缩放 250 ms 动画（手势立即打断）；遥控参数拨盘切换横向滑动淡入淡出、旋钮底色/描边/图标 200 ms 颜色过渡、倒计时数字缩放淡入；直方图面板淡入缩放 200 ms。明确不对高频实时数据（速度/进度数字、实时取景帧、直方图计算）加装饰性动画。
  6. **照片详情去序列号**：`ViewerScreen.appendExifRows` 删除「机身序列号」「镜头序列号」两行（`PhotoExif.bodySerial/lensSerial` 字段与解析保留，不展示）。
  7. **预览页直方图**：新增纯 Kotlin `data/Histogram.kt`（64 档 RGB 归一化，忽略透明像素，峰值跳过 0/255 截断极值箱；`HistogramData`）与 `ui/HistogramPanel.kt`（`rememberHistogram` 在 `Dispatchers.Default` 上对当前位图 96×96 网格采样；`PhotoHistogramPanel` 为 112×60 dp `AppOverlays.panel` 圆角半透明 Surface + Canvas，`BlendMode.Screen` 绘制 R/G/B 面积曲线与基线，淡入缩放出现）。相机/本地查看器在顶栏下方右上角放置该面板（`statusBarsPadding + top 60 dp + end 12 dp`），照片页显示、视频页隐藏，随页面/清晰图更新；`contentDescription="照片直方图"`。
- 备选: (a) 启动时延迟或在「连接」页首次可见时自动扫描 —— 否决：用户明确要求打开 App 后不要自动扫描，显式点击最可控；(b) 仅在 LocalScreen 对带黑边缩略图做检测裁边 —— 否决：黑边尺寸/来源因 ROM 而异，直接从源文件解码且保持真实宽高比 + Compose Crop 更统一可靠，也让 RAW 缩略图走同一路径；(c) 用 `sharedElement` 而非 `sharedBounds` —— 否决：网格为 1:1 Crop、查看器为 fit 原始宽高比，`sharedElement` 非等比缩放会拉伸画面，`sharedBounds + scaleToBounds(Crop)` 全程铺满不变形；(d) 把查看器整页套 `scaleIn` 做容器变换 —— 否决：放大/缩小时 HorizontalPager 相邻页会在边缘露出（L3 截图发现），改为仅共享照片做变换、其余纯淡入淡出；(e) 为所有交互加弹簧/视差/数字滚动 —— 否决：不符合 MD3 功能性动效与用户「极简、单一强调色」偏好，且高频数据动画影响可读性；(f) 在 UI 线程用 `ImageBitmap.readPixels` 全量读像素 —— 否决：2560 px 位图一次性 17 MB+ IntArray，改为后台线程 96×96 采样 `getPixel`/KTX `get` + LRU 无状态重算；(g) 直方图只画亮度曲线 —— 否决：RGB 三通道是相机预览直方图惯例，颜色溢出信息更直观；(h) 保留序列号但折叠隐藏 —— 否决：用户明确要求删除不显示，弹层保持纯信息列表；(i) 用第三方图表库 —— 否决：与 ADR-002 不引第三方库一致，Canvas 自绘几十行足够。
- 影响: 修改 `ui/Theme.kt`、`ui/Components.kt`、`ui/NikonStRoot.kt`、`ui/LocalScreen.kt`、`ui/CameraGalleryScreen.kt`、`ui/ConnectScreen.kt`、`ui/TransferScreen.kt`、`ui/RemoteControlScreen.kt`、`ui/Dialogs.kt`、`ui/ViewerScreen.kt`、`data/LocalGalleryRepository.kt`、`MainViewModel.kt`、`app/build.gradle.kts`；新增 `ui/SharedTransition.kt`、`ui/HistogramPanel.kt`、`data/Histogram.kt`、`data/HistogramTest.kt`（6 项）；新增截图 `screenshots/68`–`77`、日志 `logs/feedback9-*`；JVM 测试 70→**76/76**、`assembleDebug` `app-debug.apk` 65,107,572 字节（SHA-256 `70668d716b7d22df779aaf84acbe6e12ed38cafbd5a979881d615b1c6733a2fd`）、`lintDebug` 0 errors / 14 warnings / 1 hint；未新增权限、未引入第三方库（`androidx.compose.animation:animation` 属 Compose BOM 既有版本，原先经 material3 传递引入）。
- 重访: 真实手机（Xiaomi 14 Pro）上确认共享元素过渡观感（320 ms 是否合适、快速连续点开/关闭）、深色/浅色下直方图面板在亮图/暗图上的对比与可读性、整体 UI 规范是否还有遗漏的页面级差异；如真实设备 MediaStore 视频缩略图也有黑边，再为视频帧（`VideoView`/`MediaMetadataRetriever` 首帧）补同款铺满处理；若后续要支持直方图点击展开/隐藏或对焦区域高亮，可基于 `HistogramPanel` 扩展。

## ADR-021 反馈增量：本地视频进度条平滑外推与精简滑块 UI

- 日期: 2026-12-24 · 状态: 已采纳（L2/L3 已验证；真实手机顺滑度手感与真实 Z6II 视频拖动落点待 L4 确认） · 来源: (user, 2026-12-24)「本地照片中的视频进度条滑块移动不顺滑，一跳一跳的，滑块也不需要这么大，优化一下ui设计」
- 背景: ① `LocalVideoPage` 的进度每 200 ms 轮询一次 `VideoView.currentPosition` 并直接赋值 `positionMs`，Material3 `Slider` 值随之每 200 ms 阶跃一次，播放时滑块一跳一跳；② 使用 Material3 1.4 默认 Slider 外观（4×44 dp 竖向条形滑块 + 16 dp 高轨道 + 停止点），在 10 s 视频/小屏上比例夸张，与查看器极简风格不协调；③ 验证中发现：点按轨道时 `onValueChangeFinished` 里的 `positionMs` 是 composition 期捕获的旧参数值，导致 `ended` 未清除、按钮仍显示「重新播放」；④ 诊断确认 `VideoView.seekTo(int)` 在 Android 上等价 `SEEK_PREVIOUS_SYNC`，关键帧稀疏的视频（测试样本仅 0 s / 8.33 s 两个关键帧）拖动落点会退到前一关键帧，平滑外推必须能按真实播放位置重锚。
- 决策:
  1. **锚点时钟外推**：新增纯 Kotlin `ui/VideoPlaybackClock.kt`：`reset(pos, now)` 记录锚点；`predictedMs(now) = anchorPos + (now - anchorAt)`；`sync(actual, now)`：`|actual - predicted| > 150 ms` 时 `reset(actual, now)` 立即重锚，否则 `anchorPos += delta.coerceIn(-8, 8)`（每次 250 ms 校准最多修 8 ms，肉眼不可见）；`shouldPoll(now)`/`markPolled` 节流 250 ms。`LocalVideoPage` 在 `LaunchedEffect(playing, prepared)` 中每 16 ms 用 `SystemClock.elapsedRealtime()` 计算并更新 `positionMs`（`seeking` 时跳过），播放中每 250 ms 读 `vv.currentPosition` 校准；`onPrepared`/`onCompletion`/重播归零或置末尾并 `reset`；暂停/滑离暂停由 `playing=false` 停止循环，恢复时首轮 `sync` 自动重锚。
  2. **拖动/点按状态**：`onSeek` 置 `seeking=true` 并即时写 `positionMs`；`Slider` 的 `onValueChangeFinished` 不下传参数，在 `LocalVideoPage` 闭包内直接读 state 的 `positionMs` 作为目标 → `seeking=false`、`clock.reset(target, now)`、`vv.seekTo(target)`、`ended` 在目标<时长时清零（修复旧闭包 bug）。
  3. **精简滑块 UI**：`VideoProgressSlider` 使用 Material3 `Slider` 的 `thumb`/`track` 插槽（`@OptIn(ExperimentalMaterial3Api::class)`，不引入新库）：12 dp 主色圆点（`SliderState.isDragging` 时 `animateFloatAsState` 1→1.35×，150 ms 标准缓动）、3 dp 圆头细轨道（主色已播放 + 白色 24% 未播放、Canvas 绘制无停止点/刻度）；Slider 自带 48 dp 最小触控热区与无障碍语义。`VideoPlaybackControls`：36 dp 播放/暂停/重播 `IconButton`（图标 22 dp、白）、等宽数字时间标签（`labelMedium` + `fontFeatureSettings="tnum"`、最小宽 34 dp）分列轨道两侧、行内边距 2 dp；起始时间右对齐、总时长左对齐。
  4. **平台限制记录**：`VideoView.seekTo(int)` 为 `SEEK_PREVIOUS_SYNC`；时钟在下一次校准（≤250 ms）重锚到实际落点，UI 显示真实播放位置而非请求值。真实相机视频关键帧较密时误差预计 ≤ GOP；若真机反馈落点/流畅度仍不满意，重访时再评估 Media3/ExoPlayer（打破 ADR-002 不引重库约束需用户确认）。
- 备选: (a) 把轮询周期缩短到 50 ms —— 否决：仍为阶跃且高频跨进程/MediaPlayer 查询；外推 + 250 ms 校准成本更低且真正 60 fps；(b) 用 `LaunchedEffect` 对每个新位置做 `animateTo` 补间 —— 否决：200 ms 一度的目标与补间叠加会持续落后/抖动；(c) 引入 Media3 ExoPlayer 获得 `SEEK_CLOSEST` 与更平滑缓冲 —— 暂缓：与 ADR-002「不引入重型第三方库」冲突，当前需求可用系统 `VideoView` + 外推满足；仅在真机验证表明落点不可接受时重访；(d) 只用 `VideoView.currentPosition` 每帧读取 —— 否决：16 ms 一次跨 binder/JNI 轮询开销大且部分 ROM 位置更新粒度粗；外推无需每帧查询；(e) 保留默认大滑块仅缩小容器 —— 否决：M3 1.4 默认 thumb 为 44 dp 高竖条，无法满足「滑块不需要这么大」；(f) 自绘整套 Slider —— 否决：用官方 `thumb/track` 插槽可保留触摸拖动、键盘、语义与 48 dp 热区。
- 影响: 新增 `ui/VideoPlaybackClock.kt`、`app/src/test/java/com/nikonst/app/ui/VideoPlaybackClockTest.kt`（7 项）；修改 `ui/ViewerScreen.kt`（`LocalVideoPage` 时钟/控制条/`VideoPlaybackControls`/`VideoTimeLabel`/`VideoProgressSlider`）；JVM 测试 76→**83/83**、`assembleDebug` `app-debug.apk` 65,126,512 字节（SHA-256 `f333e4614c5a09805b425e38eda7ac3252b211fcd34d3d0657b97fd6aa7daadf`）、`lintDebug` 0 errors / 14 warnings / 1 hint；新增截图 `screenshots/78`–`79`、日志 `logs/feedback10-video-motion-sample.txt`；未新增权限/依赖。
- 重访: 真实手机（Xiaomi 14 Pro）上观察播放中滑块是否顺滑、拖动圆点放大与时间标签跟随手感；用真实 Z6II 录制的 MP4/HEVC 验证拖动落点（`seekTo` 回退前一关键帧的距离）与解码流畅度；若落点偏差明显或需要音频/倍速/画中画等能力，再评估引入 Media3 ExoPlayer。

## ADR-022 缺陷修复：本地照片共享元素仅当前照片参与、返回缩略图动效修正

- 日期: 2026-12-24 · 状态: 已采纳（L2/L3 已验证；真实手机观感待 L4 确认） · 来源: (user, 2026-12-24)「缩略图跳转到大图的共享元素动画有bug，会连带周边的图片组件一起执行动画，并且返回缩略图页面的动效也不对，分析修复一下」
- 背景（根因分析，慢放逐帧取证见 `logs/feedback11-shared-element-trace.txt`）：① **周边照片连带动画**：`LocalViewer` 的 `HorizontalPager(beyondViewportPageCount = 1)` 会组合左右邻页（预加载需要），而 `ZoomableImage` 对**每一页**都传入了 `sharedHost/sharedKey`；邻页 key（`local-photo-<邻图id>`）与网格中相邻格子的 sharedBounds key 相同 → 过渡时同时存在 2–3 组匹配：打开时邻格也变成空占位且邻图从屏外邻页飞入画面（`open_1/open_2` 可见右侧邻图竖条）；返回时当前页 + 邻页照片一起飞回网格（`close_swipe_1` 横图与竖图同时在画面飞行），从滑动后的页面返回时尤甚。② **返回缩略图动效不对**：原 `ResizeMode.scaleToBounds(ContentScale.Crop, Center)` 的语义是“把**进入侧**内容（返回时为网格格子的方形裁切缩略图 + 12 dp 圆角 `clip`）按动画矩形再 Crop 缩放”；返回开始时动画矩形是查看器横向图片矩形（3:2），方形内容被按 Crop 放大到覆盖宽度后再垂直裁掉 1/3 → 照片先变成 ~2× 放大的中心裁切、圆角随缩放变成 ~36 dp，之后才逐渐缩小回格子，内容跳变明显；`ZoomableImage` 内层 `Image` 用 `ContentScale.Fit` 在非等比动画矩形中还会留白。另外邻页的多元素动画叠加使返回画面更乱。
- 决策:
  1. **仅当前页参与共享元素**：`LocalViewer` 中 `sharedHost = if (page == currentIndex) photoHost else null`（`currentIndex = pagerState.currentPage.coerceIn(...)`）。邻页继续由 pager 预加载，但不再与任何网格 key 匹配；打开/返回/滑动后返回都只有当前照片一个共享元素。
  2. **RemeasureToBounds + 两侧同构 Crop 内容**：`SharedTransition.kt` 的 `sharedBounds` `resizeMode` 改为 `ResizeMode.RemeasureToBounds`；`ZoomableImage` 的 fit 图片 Box（宽高比=照片宽高比）内 `Image` 的 `contentScale` 由 `Fit` 改为 `Crop`（静止时两者等价）。在 `approachMeasure` 阶段 Compose 会以动画矩形的固定约束逐帧重新测量共享内容：查看器侧 `Image(Crop)` 把完整照片按当前动画矩形裁切填充（打开：方形→完整照片平滑展开；关闭：完整照片→方形平滑收起），网格侧 `Image(Crop)` 同理填充（缩略图内容在动画矩形内始终是完整照片的居中裁切），两侧内容语义一致，没有中心放大跳变、没有留白/拉伸；网格侧 `clip(AppShapes.cell)` 保持在 `sharedBounds` 之后，过渡中圆角恒为 12 dp。
  3. **其余保持不变**：`SharedTransitionLayout` + 根 `AnimatedContent(viewer/main, contentKey)`、320 ms emphasized-decelerate、进入淡入/退出淡出、网格滚动位置保留、双击缩放/手势层不变。
- 备选: (a) 保留 `scaleToBounds` 仅去掉网格 `clip` —— 否决：方形缩略图被 Crop 进横向矩形的双裁切仍会造成中心放大跳变；(b) 把 `beyondViewportPageCount` 设为 0 以去掉邻页 —— 否决：损失左右预加载体验且不解决返回侧内容裁切问题；(c) 返回时改用 `sharedElement`（非 sharedBounds）—— 否决：共享元素内容尺寸不同（方形格子 vs fit 矩形）仍需内容缩放语义，同样需要 RemeasureToBounds；(d) 自绘飞行 overlay —— 否决：当前 Compose 共享 API 已满足，仅需修正作用域与 resizeMode；(e) 网格格子与查看器都改成 `Fit` —— 否决：破坏需求 3“本地网格照片铺满无黑边”。
- 影响: 修改 `ui/SharedTransition.kt`（`ResizeMode.RemeasureToBounds`）、`ui/ViewerScreen.kt`（`LocalViewer` 仅当前页传 sharedHost；`ZoomableImage` 内层 `Image` 改 `ContentScale.Crop`）；JVM 测试 **83/83** 不变、`lintDebug` 0 errors / 14 warnings / 1 hint、`assembleDebug` `app-debug.apk` **63,986,601** 字节（SHA-256 `0fbd87b52d88ce791272c40fd5bdda40cb08ab951765b362251e72ee73342c3e`）；新增截图 `screenshots/80`–`82`、日志 `logs/feedback11-shared-element-trace.txt`；未新增权限/依赖。
- 重访: 真实手机（Xiaomi 14 Pro）上复测打开/返回/滑动后返回/快速连续点开返回的动效观感与点击响应；返回过渡首帧以网格 512 px 缩略图为源放大，若真机高像素照片在首帧清晰度下降明显，可考虑把查看器当前位图临时交给过渡目标或缩短返回时长；滑动到很远的照片（目标格子不在网格恢复视口内）时无共享匹配会回落为淡入淡出，如需要可后续实现返回前自动滚动到目标格子。

## ADR-023 交互优化：查看器底部概要面板上滑拉出详细信息、移除右上角信息按钮

- 日期: 2026-12-24 · 状态: 已采纳（L2/L3 已验证；真实手机上滑手感与观感待 L4 确认） · 来源: (user, 2026-12-24)「目前图片详情底部显示概要信息，要查看详细信息需要点击右上角的详情图标。优化下交互，底部显示概要信息，把概要信息向上滑动，可以拉出详细信息，而不需要进行右上角点击操作」
- 背景: 相机/本地查看器底部面板仅显示概要（文件名/大小/信息胶囊/操作区），「照片信息」完整 EXIF 明细需点击顶栏右上角 `Icons.Rounded.Info` 按钮打开独立 `ModalBottomSheet`（带 scrim，还需额外关闭）；用户希望直接在底部概要信息上向上滑动把明细拉出，去掉右上角点击入口。
- 决策:
  1. **内聚式可展开底部面板**：删除 `PhotoInfoSheet`（`ModalBottomSheet`）与两处顶栏信息按钮；新增共用 `ViewerInfoSheet`（相机/本地查看器）+ `ViewerInfoSheetState` + `InfoDetailsReveal` + `PhotoInfoRows` + `InfoSheetScrim`。收起态为原概要内容 + 顶部居中 32×4 dp 把手；展开态在把手与概要区之间插入明细区：`Box(height = detailHeight × progress, clipToBounds)` 内放垂直滚动的「照片信息」标题 + 原全部信息行（复用原行列表与样式）；概要区/操作区固定在屏幕底部（实测收起与展开 bounds 一致）；`progress > 0` 时才组合明细内容，收起时无障碍树无隐藏行。
  2. **拖动与吸附**：新增纯 Kotlin `ViewerInfoPanelMotion`（`progressAfterDrag` 位移按明细高度 1:1 映射并钳制 0–1；`settleTarget` 速度优先 `FLING_THRESHOLD_DP = 125 dp/s`，否则进度 `>= 0.5` 展开）。`ViewerInfoSheet` 对把手与概要/操作区挂 `Modifier.draggable(Orientation.Vertical)`（`onDragStarted` 取消进行中的吸附；`onDragStopped` 按 velocity 计算目标），`ViewerInfoSheetState.settle` 以 `animate` 补间：展开 `Medium2 = 300 ms` + `EmphasizedDecelerateEasing`，收起 `Medium1 = 250 ms` + `StandardEasing`；`progress` 用 `mutableFloatStateOf`、`expanded = progress > 0.001f` 独立布尔状态，避免拖动逐帧触发查看器整页重组。
  3. **高度与视觉**：`BoxWithConstraints` 取屏幕可用高度 `maxHeight`，`detailHeight = (maxHeight - 360.dp).coerceIn(180.dp, 600.dp)`（预留状态栏/顶栏/概要/操作区/导航栏；Pixel_10 实测为 563 dp，相机 EXIF 约 20 行时可在明细区滚动查看全部，本地 7 行时明细区底部留白属固定展开高度）；展开过程中 `InfoSheetScrim` 以 `36% × progress` 黑遮罩压暗图片与直方图（位于顶栏之下、面板之下）；把手为 `onSurfaceVariant` 40% 的 32×4 dp 胶囊。
  4. **与其他交互协调**：`HorizontalPager.userScrollEnabled = !zoomed && !expanded`（展开时顶部画面横滑不翻页）；`LocalVideoPage.active = 当前页 && !expanded && !confirmDelete`（沿用「打开信息暂停、关闭保持暂停」语义）；`ViewerInfoSheet` 内 `BackHandler(enabled = expanded)` 先 `collapse()`（子组合晚于根 `NikonStRoot` 的查看器返回处理，因此优先），收起后再按返回才关闭查看器；`LaunchedEffect(expanded)` 在收起时 `scrollState.scrollTo(0)` 复位滚动；查看器页变化收集器里 `sheetState.reset()` 以防切页残留展开态；拖动仅挂在把手/概要/操作区，明细区滚动由 `verticalScroll` 处理，按钮点击不受影响（实测「删除」弹窗正常）。
  5. **数据与文案不变**：`cameraInfoRows`/`localInfoRows`/`appendExifRows` 未改，仍遵循 R26 去序列号口径；相机操作区 5 态与本地打开/分享/删除不变。
- 备选: (a) 继续用 `ModalBottomSheet`（`skipPartiallyExpanded=false` 两段式）——否决：独立窗口/遮罩无法从现有底部概要面板连续形变，无法让概要区/操作区固定在底部，且仍是「点按钮→弹层」；(b) 用 `AnchoredDraggableState` 做两锚点吸附——暂不采用：该 API 在 Compose Foundation 版本间标注实验/签名有变动，自定义 `progress` + `draggable` + `animate` 无新依赖、可直接映射高度裁切与遮罩；(c) 仅点击把手展开/收起——否决：用户明确要求上滑拉出；(d) 同时保留右上角信息按钮作为快捷入口——否决：与「不需要右上角点击」及极简 UI 原则冲突（也与右上角直方图同区易误触）；(e) 用整屏 `Dialog`/新路由展示明细——否决：打断查看器上下文且失去「从概要拉出」的连续性；(f) 明细区按实际行高动态决定展开高度（短内容不留白）——暂不采用：需 `SubcomposeLayout`/额外测量，固定展开高度行为稳定一致，本地短内容底部留白可接受（见重访）。
- 影响: 修改 `ui/ViewerScreen.kt`（移除 `PhotoInfoSheet`/`ModalBottomSheet`/`rememberModalBottomSheetState`/`Icons.Rounded.Info` 与顶栏信息按钮；CameraViewer/LocalViewer 根 `Box` 改 `BoxWithConstraints` + 共用 `ViewerInfoSheet`/`InfoSheetScrim`/`ViewerInfoSheetState`；`PhotoInfoRows`/`InfoDetailsReveal`；翻页禁用/视频暂停/返回收起/滚动复位）；新增 `ui/ViewerInfoPanelMotion.kt`、`app/src/test/java/com/nikonst/app/ui/ViewerInfoPanelMotionTest.kt`（7 项）；JVM 测试 83→**90/90**、`assembleDebug` `app-debug.apk` **64,002,985** 字节（SHA-256 `1cf901cc3b44186ec0324de6e883495fe09136f8fc27bec8e0a7e5c4a7366250`）、`lintDebug` 0 errors / 14 warnings / 1 hint；新增截图 `screenshots/83`–`88`、日志 `logs/feedback12-info-panel-e2e.txt`；未新增权限/依赖。
- 重访: 真实手机（Xiaomi 14 Pro）上确认上滑/甩动手感、50% 阈值与 125 dp/s 甩动阈值是否自然、展开留白与 36% 遮罩观感、明细区滚动是否顺畅；本地短内容（7 行）展开后底部留白是否可接受，若希望展开高度贴合内容可改用实测内容高度；若用户习惯在明细区直接下滑收起，可加嵌套滚动（明细列表位于顶部继续下滑时收起面板）；小屏/横屏下 `360 dp` 预留公式（`detailHeight` 下限 180 dp）需真机或小屏模拟器复测；当前把手仅作视觉提示（点击不切换展开），如需要可加点击/无障碍动作。

## ADR-024 反馈增量：检测到 USB 相机时锁定并置灰 Wi‑Fi 连接入口

- 日期: 2026-12-25 · 状态: 已采纳（L2/L3 已验证；真实 USB 相机接入为 L4 待实测） · 来源: (user, 2026-12-25)「当检测到usb连接时，就不能操控wifi连接相关的信息，搜索相机和上次连接就可以置灰」
- 背景: R25 只在 USB **已连接**（`CameraState.Connected` 且 `endpoint.isUsb`）时隐藏 Wi‑Fi 文案，但空闲连接页在 USB 相机已插入/被 `UsbCameraManager` 检测到（`usbCameras` 非空）时仍显示可点击的「搜索相机」「上次连接」与 Wi‑Fi 引导；用户插着 USB 数据线时会误触 Wi‑Fi 扫描或连接，且 R26「启动不自动扫描」后扫描仍可通过按钮/空态「去连接相机」触发。
- 决策:
  1. **判定口径**：连接页 `usbDetected = usbCameras.isNotEmpty()`（含未授权/已授权/USB 连接中/USB 已连接后数据线仍插着的所有检测到 PTP USB 相机的状态）；`usbOnly = usbConnected || usbDetected`。
  2. **连接页置灰**：`usbDetected` 时副标题切换为 USB-only「USB 高速传输 · 原图快传 · 断点续传」；「搜索相机」Button `enabled = !busy && !discovery.scanning && !usbDetected`（MD3 disabled 容器/内容色即置灰）；「上次连接」OutlinedCard `enabled = !busy && !usbDetected`，`History` 图标与「快速连接」显式颜色改为 `if (enabled) primary else onSurface.copy(alpha = 0.38f)` 以随卡片一起置灰；「发现的设备」卡同样 `enabled = !busy && !usbDetected`，右侧「连接」文字同级置灰；「USB 连接相机」按钮与「USB 相机」卡片保持可用；`GuideCard(usbOnly)` 在 `usbDetected` 时隐藏 Wi‑Fi 三步与兼容脚注，仅保留「USB 有线连接（更快）」说明与 USB 三步。失败卡 `FailedCard(..., usbDetected)`：Wi‑Fi 端点（或无端点）的「重试连接 / 重新配对 / 重新搜索」禁用置灰（`TextButton` 颜色条件化），USB 端点的「重试连接」保持可用。
  3. **扫描守卫与清理**：`MainViewModel` 的 `usbCamera.cameras.collect` 在列表由空变非空时取消 `scanJob`、关闭 mDNS、清空 `autoConnectKey` 并把 `_discovery` 重置为 `DiscoveryUiState()`（不再显示旧扫描状态/发现结果）；`startScan()` 在 `_usbCameras.value.isNotEmpty()` 时直接返回——覆盖空态「去连接相机」、失败卡、其他页签等所有触发路径；`onDiscovered` 的自动连接随 scanJob 取消而停止。未加 `connectTo` 守卫，以免影响已建立的 Wi‑Fi 会话/自动重连。
  4. **恢复**：拔出 USB 相机后 `usbCameras` 变空，连接页自动恢复 Wi‑Fi 文案、引导卡与可点击的「搜索相机」「上次连接」；不会自动扫描（保持 R26 行为），`lastEndpoint` 仍保留。
- 备选: (a) 检测到 USB 时直接隐藏「搜索相机」「上次连接」——否决：用户明确说「就可以置灰」，置灰保留入口可发现性并明确表达不可用原因；(b) 仅在 USB 已连接时屏蔽——否决：已连接态本就只显示已连接卡，用户实际遇到的是 USB 已检测/插入时的空闲连接页；(c) 仅做 UI 禁用不做 `startScan` 守卫——否决：空态「去连接相机」等其他入口仍会触发 Wi‑Fi 扫描/自动连接；(d) 在 `connectTo` 中一刀切拦截 Wi‑Fi——否决：会打断已连接 Wi‑Fi 会话的重连/重新配对，超出本轮范围。
- 影响: 修改 `MainViewModel.kt`（USB 列表 collector 清理扫描、`startScan` 守卫）、`ui/ConnectScreen.kt`（`usbDetected`/`usbOnly` 状态、按钮/上次连接/发现设备/引导卡/失败卡门控与置灰）；未新增权限/依赖，无协议变更；`assembleDebug` 64,002,985 字节（SHA-256 `890c70a23acb50ada34c1cfd359b02efe78560fb365d459096f37614275184fc`）、90/90 JVM 测试、`lintDebug` 0 errors / 14 warnings / 1 hint；新增截图 89–90、日志 `logs/feedback13-*`。
- 重访: 真实 Z6II + 手机 USB-C 接入：核对插入后数秒内「搜索相机」「上次连接」置灰与 USB 卡片可用、点击置灰项无反应、Wi‑Fi 引导隐藏；拔出后恢复可点；若希望 USB 插入时也允许 Wi‑Fi（例如仅充电线误识别为 PTP 设备的机型），按真机反馈放宽为仅 USB 连接中/已连接时锁定。

## ADR-025 反馈第 11 轮：列表返回保持滚动位置、遥控写入排队与防闪动、按拍摄模式锁定参数、网格间距与自动隐藏滚动条

- 日期: 2026-12-25 · 状态: 已采纳（L2/L3 已验证；真实 Z6II 的模式锁定/0x200F 行为与手感待 L4 确认） · 来源: (user, 2026-12-25)「1.连接相机后，点击相机图片列表查看大图，再返回，列表会自动滑动回顶部 2.遥控拍摄，每次调整参数后，上面的对接，快门会闪一下 3.模式和参数可设置不匹配，例如A档是不可以调整快门的，需要给快门加锁，否则调整后一直报错0x200F 4.相机和本地图片列表的item间距稍微调大点，优化下UI的设计，让界面更加美观一点，列表右侧加上自动隐藏的滑动条」
- 背景: ① 查看器通过根 `AnimatedContent` 替换整个主界面（`contentKey` viewer/main），主界面离场时 `LazyVerticalGrid` 内的 `rememberLazyGridState()` 被销毁，返回时回到顶部——相机与本地两个网格均受影响；② `RemoteShutterRow` 的 `busy` 含 `busyProperty != null`，每次拨盘写入开始/结束都会让对焦按钮禁用、快门 `Surface` 在 primary↔surfaceContainerHighest 间切换，视觉上闪一下；且写入期间 `tapFocus` 被 `busyProperty` 直接拦下而 `afDrive` 不拦，行为不一致；③ 客户端只信 DevicePropDesc 的 GetSet 标记，而 A 档下快门 `0x500D` 标记可写（且 `0xD100` 常可读），UI 允许调节后写入被相机以 `AccessDenied (0x200F)` 拒绝——`addShutter` 用 `d100 != null` 更使快门恒可写；P/S/AUTO 同理存在自动控制的槽位；④ 网格令牌 4/3/16 dp 与 12 dp 圆角偏紧，缺滚动位置提示。
- 决策:
  1. **滚动位置保持**：`NikonStRoot` 顶层（`NikonStTheme` 内、`AnimatedContent` 之外）持有 `rememberLazyGridState()` 两个实例并传入 `CameraGalleryScreen`/`LocalScreen`；查看器开合或页签切换只销毁网格组合而不销毁状态对象，返回时 Compose 按 `firstVisibleItemIndex/ScrollOffset` 恢复布局，无需手动保存/恢复；两个网格的 `LazyVerticalGrid` 接收 `state = gridState`。
  2. **遥控调参不闪动 + 写操作排队**：`RemoteShutterRow` 的 `busy` 改为仅 `capturing || focusing || movieBusy || countdown != null`（去掉 `busyProperty`），对焦/快门/录制按钮在参数写入期间保持原色可用；`RemoteControlManager` 新增 `opLock = Mutex()`，将 `setProperty` 的「`remoteSetProperty` + 整组 `remoteProperties` 重读」包成一个临界区，`tapFocus`/`afDrive`/`doCapture`/`toggleRecording` 与 `launchPropertiesRefresh` 的相机 I/O 用 `opLock.withLock` 串行化；`tapFocus` 去掉 `busyProperty != null` 早退，写入期间触发的对焦/触摸对焦/拍摄/录像按 FIFO 排队到写入完成后执行（`capturing/focusing/movieBusy` 等状态仍立即置位以驱动 UI 与暂停拉帧）；参数拨盘写入期间仍禁用并显示「写入中…」。
  3. **按拍摄模式锁定不可调参数**：新增纯 JVM `ExposureModeRules`：`isModeGated` 覆盖快门槽位（`EXPOSURE_TIME 0x500D`、`NIKON_SHUTTER_SPEED 0xD100`）与光圈（`F_NUMBER 0x5007`）；`lockReason(code, programMode)` —— M(1) 不锁；A(3) 锁快门；S(4) 锁光圈；P(2)/AUTO(0x8010) 锁快门与光圈；未知/缺失模式不锁（仅听相机 GetSet）；原因文案「P/A/S/AUTO 档自动控制」。`RemotePropertyState` 增加可选 `lockReason: String?`；`RemoteControlClient.loadProperties()` 先读 `0x500E` 得到当前模式，`addStandard`/`addShutter` 生成 `writable = desc.writable && lockReason == null` 与 `lockReason`；`setProperty()`（经 `setStandard` 的 `modeLockMessage`）与 `setShutter()` 在模式锁定项上直接返回 `RemoteOpResult(false, PtpRc.ACCESS_DENIED, "当前拍摄模式下不可调整：<原因>")`，不发送 `0x1016`/`0xD100`，从源头避免 0x200F；切换拍摄模式写入完成后管理器的整组重读自动更新各属性可写性与锁定原因；UI 沿用既有 `writable=false` 锁标（旋钮锁标 contentDescription 为 `lockReason ?: "只读"`，拨盘标题行显示锁图标 + `lockReason ?: "只读"`），拨盘 `interactive` 需 `writable`，故锁定项不可拖动。
  4. **网格间距与自动隐藏滚动条**：`AppDimens` 令牌 `GridEdge` 4→12 dp、`GridGap` 3→8 dp、`GridBottom` 16→24 dp、`CellCorner` 12→14 dp（日期标题内边距改为 start 4 / top 14 / bottom 6 dp，文字左缘与 16 dp 页面边距对齐；`contentPadding` top 4 dp）；新增纯 Kotlin `GridScrollbarGeometry.thumb(totalItems, visibleItems, firstVisibleIndex, firstVisibleOffset, firstVisibleSize)` 计算 thumb 高度占比（`visible/total` 钳制在 0.08–1）与滚动位置占比（`(index + offset/itemSize) / (total - visible)` 钳制 0–1，不可滚动返回 null）；新增 `AutoHideScrollbar(state, modifier)`：`snapshotFlow(isScrollInProgress, firstVisibleItemIndex, firstVisibleItemScrollOffset).drop(1)` 触发 `active=true`，在 `isScrollInProgress` 变 false 后延迟 900 ms 置 false，`animateFloatAsState` 200 ms 标准缓动驱动透明度；`Canvas` 在绘制阶段读取 `layoutInfo`/索引/偏移（避免组合期读高频状态与多余重组），绘制 4 dp 宽圆角 `onSurfaceVariant` 55% 透明度缩略条（最小 28 dp 高，轨道上下留白 6 dp / 底部 `GridBottom+6 dp`，距右缘 3 dp）；纯绘制不挂手势修饰符不拦截触摸；内容不足一屏不绘制。
- 备选: (a) 把网格滚动位置存进 `ViewModel`（`firstVisibleItemIndex/Offset`）返回时 `LaunchedEffect` 恢复——否决：需手动同步且恢复帧会跳变，hoist `LazyGridState` 才能平滑保持；给根 `AnimatedContent` 加 `SaveableStateHolder`——否决：改动根导航状态容器影响面大，收益与 hoist 相同；(b) 调参期间仅把按钮文案隐藏/不改颜色（假禁用）——否决：不诚实且点击无效；调参时直接取消写——否决：用户明确要调参；(c) 只在 UI 禁拖不拦协议——否决：其他入口/竞态仍可能下发 0x1016 触发 0x200F 报错；把所有非 M 模式的快门/光圈都锁死——否决：S 档快门、A 档光圈在机身上本就可调，会误伤正常操作；把曝光补偿/ISO/白平衡也纳入模式规则——否决：Nikon 在 P/A/S 等模式下可由用户或 Auto ISO 调整，是否拒写依固件与 GetSet 标记，交由相机标记决定（见 A22 重访）；(d) 滚动条每帧在组合期读 `state.firstVisibleItemIndex`——否决：lint `FrequentlyChangingValue` 报警且滚动每帧重组；改用 `Canvas` 绘制阶段读取；引入第三方滚动条库——否决：零依赖原则且自绘 ~100 行足够；(e) 用 `Modifier.scrollable` 支持拖动 thumb——本轮不做：用户只要求自动隐藏的滑动条，避免与网格手势冲突与额外状态。
- 影响: 修改 `ui/NikonStRoot.kt`（hoist 两个 `rememberLazyGridState` 并传参）、`ui/CameraGalleryScreen.kt`/`ui/LocalScreen.kt`（接收 `gridState`、`Box` 包裹网格 + `AutoHideScrollbar`、日期标题内边距与顶部 padding）、新增 `ui/GridScrollbar.kt`/`ui/GridScrollbarGeometry.kt`、`ui/Theme.kt`（4 个网格令牌）、`protocol/RemoteControl.kt`（`ExposureModeRules`、`RemotePropertyState.lockReason`、`loadProperties`/`setStandard`/`setShutter` 模式门控）、`remote/RemoteControlManager.kt`（`opLock` 串行化、`tapFocus` 去 `busyProperty` 早退）、`ui/RemoteControlScreen.kt`（`RemoteShutterRow` 忙态去 `busyProperty`、锁标/标题展示 `lockReason`）、测试模拟器 `MockNikonCamera`/`MockUsbPtpCamera`/`tools/mock_camera/mock_camera.py`（模式锁定写入返回 0x200F、拍摄模式枚举含 `0x8010`）；新增 `RemoteControlTest.exposureModeRules_lockAutoControlledParameters`、`RemoteControlIntegrationTest.exposureModeLocks_followProgramModeAndRejectLockedWrites`、`ui/GridScrollbarGeometryTest`（4 项），更新既有遥控测试的 A 档锁定预期；JVM 测试 90→**96/96**，`./gradlew :app:clean :app:testDebugUnitTest :app:assembleDebug :app:lintDebug`：`app-debug.apk` **64,035,753** 字节（SHA-256 `aff27f1e8dc5076e59e4f23c941ecf33adc5333af4e1d6c3028e272abec4fc66`）、lint 0 errors / 14 warnings / 1 hint；新增截图 91–100、日志 `logs/feedback14-*`；未新增权限/依赖。
- 重访: 真实 Z6II 上确认：A/S/P/AUTO/M 各档下快门/光圈锁定与解锁是否与实际机身一致（若某固件对 EV/ISO/WB 也返回 0x200F，扩展 `ExposureModeRules` 或在写入被拒后自动重读并锁定该属性）；调参写入耗时较长时排队的对焦/拍摄体验与超时边界（`opLock` 无超时，依赖相机响应/链路断开取消）；真实手机上 8 dp 间距/14 dp 圆角/12 dp 边距的观感与滚动条明显度、900 ms 隐藏时长是否合适；本地图库网格项达数千时 `layoutInfo.totalItemsCount` 的全量计数是否仍足够准确（若缩略条比例偏差明显，改为按已布局项高度估算总高或限制 `totalItemsCount` 精度）。

## ADR-026 性能优化：图库滑动卡顿根因修复与全应用帧率/内存/稳定性优化

- 日期: 2026-12-25 · 状态: 已采纳（L2/L3 已验证；真实手机手感与帧率待 L4 复测） · 来源: (user, 2026-12-25)「页面上下滑动明显卡顿，尤其图库列表。对整个应用代码进行深入分析，尤其是性能方面，对帧率，内存，稳定性进行优化」
- 背景: 对全应用（`ui/`、`MainViewModel`、`data/`、`remote/`、`protocol/`、`transfer/`）做性能走查并在 Pixel_10 模拟器（host GPU Metal，271 个本地文件）用 `dumpsys gfxinfo framestats`/`meminfo`/`/proc/pid/stat` 复现：冷启动快滑基线总帧中位 24.2–24.4 ms、legacy janky 86.5–89.2%、UI 线程 5.4 ms、RenderThread 11.4–12.0 ms、PSS 181.6–231.7 MB。根因：① `LocalScreen` 对每个网格单元套 `Modifier.sharedBounds`，`SharedBoundsNode` 每次绘制执行 `layer.record { drawContent() }` 为每格录制 GraphicsLayer（18 个可见格即 18 次离屏记录 + 合成，并随滚动反复 attach/detach 创建释放层），即使没有共享转场也常驻；② 每格缩略图外包 `Crossfade`，其实现始终保留 `Box(Modifier.graphicsLayer{alpha})`（每格一个 RenderNode 层）；③ 列表 `animateItem()` 默认 `fadeInSpec/fadeOutSpec` 在 Compose `LazyLayoutItemAnimator` 中按 `previousIndex == -1` 对新进入视口的格子触发入场淡入，离开视口触发 overlay 退场淡出——滚动时每行都淡入淡出并驱动逐格 alpha 动画；④ `localThumbs/cameraThumbs/viewerImages` 是整张 `Map` StateFlow，每个缩略图到达都使整个图库/查看器根重组合（并且 60 项 map 与 LRU 各自截断，淘汰后返回会重新请求/闪烁）；⑤ 根 `NikonStRoot` 收集 `transferSnapshot`（80 ms 一更）与 `remoteState`（10 fps 帧），任何传输/取景 tick 都重组合 Scaffold/当前页；`RemoteUiState` 含 frame 使遥控整页 10 fps 重组合；⑥ 缩略图请求在 `viewModelScope` 启动不可取消任务，快速滚动会把数百个解码/串行 PTP 取图请求堆进信号量；⑦ 本地缩略图每次 `resolver.getType` IPC + 读 128 KB/512 KB 头 + 两次打开流（JPEG bounds 再过一遍 provider），RAW 还会重复读前 128 KB；相机缩略图的磁盘读写与 `.ori`/SHA-1 在主线程；⑧ 内存：`viewerImages` 关闭查看器不释放 2560 px 基础位图（最多 3 张约 50 MB 常驻）、缩略图双份持有、HD 解码余量固定 16 MB；⑨ 稳定性/主线程：`localCopyOf`/`matchesMedia` 每次线性扫本地列表（`_localMedia.collect` 与 `refreshLocal` 为 O(N×M)）、`refreshLocal` 在 `Connected(refreshing=…)` 每次触发且主线程过滤、`isDownloaded` 在每格加锁查询 `TransferEngine`；本地查询按 DATE_TAKEN DESC 但显示日期回退 DATE_MODIFIED 时可出现不连续同名日期分组，LazyGrid 重复 key 有崩溃风险；`DateLabeler` 的 `formatDateLabel` 每项新建 3 个 Calendar + SimpleDateFormat；查看器相机动作区多子节点直接放入 `AnimatedContent` 互相重叠；视频播放 16 ms 进度更新导致整页重组（含 BoxWithConstraints/AndroidView）；直方图逐像素 `getPixel` 9216 次 JNI；实时取景每帧 `decodeSampled` 二次 `createScaledBitmap` 与 `dataInBytes` 32 B 起增长的 BAOS；`extractJpeg` 对已是完整 JPEG 仍拷贝；设置页缓存占用同步磁盘遍历。
- 决策:
  1. **移除常驻图形层**：新增 `FadeInThumbnail`（`ui/Components.kt`）：`Canvas` 内按 ContentScale.Crop 源矩形 `drawImage(bitmap, alpha)`，淡入值（`animateFloatAsState`）只在绘制阶段读取、不引起重组合，替换本地/相机格子的 `Crossfade`；`LocalScreen` 仅在 `localSharedCellId` 等于当前格时启用 `sharedPhotoBounds`，根 `NikonStRoot` 在点按打开本地查看器时同步置位、查看器打开期间跟随当前页、关闭后延迟 450 ms 收起（退出动效 320 ms + 淡出 150 ms 之外）；相机网格无共享元素不再含任何 `sharedBounds`。
  2. **列表动画只保留 placement**：`AppMotion.ItemPlacementSpec`（`spring(stiffness = StiffnessMediumLow, visibilityThreshold = IntOffset.VisibilityThreshold)`），本地/相机网格与传输列表改用 `animateItem(fadeInSpec = null, placementSpec = AppMotion.ItemPlacementSpec, fadeOutSpec = null)`——数据筛选/重排仍有位置动画，滚动不再对每个进出视口项做淡入/淡出。
  3. **按 key 派生 + 根状态下移**：`localThumbs`/`cameraThumbs` 在页面只收集为 `State<Map>` 不读值，格子内 `remember(id){ derivedStateOf { mapState.value[id] } }`；`completedTaskIds`、查看器当前页 `ViewerImage`、每页图片与 `CameraViewerActions` 的 `task` 均按 key 派生；`NikonStRoot` 仅收集导航级状态（session/tab/viewer/selection/settings），新增 `KeepScreenOnEffect`、`AppBottomBar`（内含 `AppNavigationBar` 的 `pendingTransfers` 派生与 `SelectionBottomBar` 的 filter/快照派生）、`ConnectScreen` 自行收集 discovery/lastEndpoint/usbCameras/usbPendingDeviceId；`MainViewModel` 标注 `@Stable`、`SharedPhotoHost` 标注 `@Stable` 并在根内容 `remember`；遥控新增独立 `remoteFrame: StateFlow<ImageBitmap?>`（`RemoteUiState` 移除 frame），`ViewfinderCard` 仅从派生 `frameSize` 读宽高、`LiveFrameImage` 单独读帧，10 fps 只重组合图片叶节点。
  4. **可取消缩略图请求**：`MainViewModel.requestThumb/requestLocalThumb` 改为 `suspend`，由格子的 `LaunchedEffect` 调用；等待信号量/传输空闲时随格子离开视口取消，占用信号量后的解码或 PTP 请求在 `NonCancellable` 内完成并写入缓存（失败/取消不误标记）；移除按 key 统计的 `thumbLoading/localThumbLoading` 集合（以缓存复检 + 信号量内二次检查去重）；失败项保留 `cameraThumbsFailed/localThumbsFailed`，刷新/清缓存/epoch 变化时重试。
  5. **更快本地解码**：`LocalGalleryRepository.loadThumbnail(uri, sizePx, mimeType, isRaw)` 直接使用 `LocalMedia.mimeType`（空白才回退 `getType`）；JPEG 用已读 128 KB 头解析 bounds/EXIF 方向后 `ThumbnailStore.decodeSampled(open, maxDim, orientation, sampleSize)` 单次打开流；RAW 直接读 512 KB 预览头并走内嵌 JPEG；`ThumbnailStore.loadCameraThumb` 先取/缓存方向再取缩略图（取消时最多损失 32 KB 头读），磁盘字节/`.ori` 读写全部 `Dispatchers.IO`，SHA-1 十六进制改为 ThreadLocal MessageDigest + 手写 hex。
  6. **有界内存与释放**：LRU 预算相机 16 MB / 本地 24 MB（原 24+24 MB 加 60 项独立 map），`LruCache.entryRemoved` 回调同步移除 UI map 键（`onCameraEvicted`/`onLocalEvicted`），`clearMemory` 同步清空 map；`closeViewer` 取消 viewer worker、立即清 `hdBitmap`、450 ms 后释放 `_viewerImages`（保留关闭动效所需的基础位图，`focusViewer` 取消待释放任务）；`highResSampleSize` 安全余量改为 `max(16 MB, maxHeap/8)`；`clearThumbCache`/`thumbCacheBytes` 改为 suspend + IO + `NonCancellable`；`SettingsSheet` 用 `LaunchedEffect`/`rememberCoroutineScope` 异步读缓存与清理。
  7. **主线程与稳定性**：新增 `data/LocalCopyMatcher`（按 `(size, displayName)` 精确表 + 同大小候选扫描重名后缀），`MainViewModel.localCopyOf` 缓存索引（本地列表实例变化才重建）；`isDownloaded(cameraKey, media, completedTaskIds)` 供网格/选择栏使用派生完成集合；`refreshLocal` 改为串行最新优先（序号防旧 finally 覆盖 loading）、列表相等不更新、`localLoading` 仅列表为空或显式刷新按钮时显示（`refreshLocalWithLoading`）；`session.state.collect` 仅在新建会话/换台相机时刷新本地，`_selection` 未变化不新建集合；本地 `query()` 在 IO 按有效 `dateMillis` 排序，分组 Header 使用序数 key 防重复 key 崩溃；网格/相机进度条移到网格 Box 顶部叠加避免 4 dp 布局跳动；`DateLabeler`/ThreadLocal `SimpleDateFormat`；`NikonCameraClient.dataInBytes/readRange/readRangeWithProgress/directPartialImage` 预分配缓冲，`extractJpeg` 已是标准 JPEG 时零拷贝；`ThumbnailStore.decodeLiveFrame` 仅二次幂采样（≤2048）；`RemoteControlManager` 合并 cameraAfArea 仅在变化时更新；本地视频进度改为 `MutableIntState` 仅由 `PositionTimeLabel` 与 `VideoProgressSlider` 读取；`HistogramPanel` 按采样行 `getPixels` 一次取一行；相机查看器动作区包 `Column(Modifier.fillMaxWidth())`。
  8. **可回归单测**：新增 `data.LocalCopyMatcherTest`（6 项：精确匹配、重名后缀、大小/扩展名不匹配、仅重名项、无扩展名、文件名解析）与 `ui.UiFormatTest`（3 项：日期桶、跨日缓存、时间格式）；JVM 96→**105/105**。
- 备选: (a) 仅给 `sharedBounds` 加 `drawWithCache`/减少层记录——否决：`SharedBoundsNode` 是 animation 库内部行为，不能绕过 `layer.record`，正确做法是普通滚动时不 attach； (b) 删除共享元素动效换取流畅——否决：用户 R28 明确要求保留本地图库开合共享元素；改为仅在过渡期间启用当前格，慢放截图验证开合仍连续； (c) 删除缩略图淡入/列表 `animateItem` 所有动效——否决：保留缩略图 alpha 淡入（不建层）与 placement 弹簧，仅去掉造成滚动逐格淡入/淡出的 appearance/disappearance 规格； (d) 缩略图用 `RGB_565` 减半内存——暂缓：画面渐变/天空可能有色带，先用 LRU 同步 + 预算收紧（已降 Native 30 MB+）满足目标； (e) 用 `ImageDecoder` 替代 `BitmapFactory` 做任意比例缩放——暂缓：minSdk 29 可用但行为/测试风险较大，先用单流 + 预计算 sample 消除多余 provider 读取； (f) 保留下滑缩略图所有请求由 `viewModelScope` 继续——否决：真实大图/NEF 下一个解码 100–300 ms，快速滚动会积压数十个过期任务并持续唤醒 UI；取消排队 + 已开始任务缓存兼顾流畅与不浪费已发网络字节； (g) 在 Compose 层引入 Paging/Coil 等图片库——否决：与 ADR-002 不引第三方库一致，现有两层缓存 + 自研解码已足够； (h) 把本地缩略图也落盘缓存——暂缓：首屏前向滚动无收益，且增加磁盘写入与清理范围； (i) `com.github` 等启动优化/基线配置——未涉及：当前卡顿根因在绘制层与主线程工作，非启动期；若真机仍慢再评估。
- 影响: 修改 `ui/NikonStRoot.kt`、`ui/LocalScreen.kt`、`ui/CameraGalleryScreen.kt`、`ui/TransferScreen.kt`、`ui/ViewerScreen.kt`、`ui/RemoteControlScreen.kt`、`ui/ConnectScreen.kt`、`ui/Dialogs.kt`、`ui/Components.kt`、`ui/GridScrollbar.kt`、`ui/HistogramPanel.kt`、`ui/Theme.kt`、`ui/SharedTransition.kt`、`ui/UiFormat.kt`、`MainViewModel.kt`、`remote/RemoteControlManager.kt`、`data/ThumbnailStore.kt`、`data/LocalGalleryRepository.kt`、`data/LocalCopyMatcher.kt`（新）、`protocol/NikonCameraClient.kt`、`protocol/PtpDatasets.kt`、测试 `data/LocalCopyMatcherTest.kt`/`ui/UiFormatTest.kt`（新）；未新增权限/依赖，无协议格式变更。验证：`./gradlew :app:testDebugUnitTest :app:assembleDebug :app:lintDebug` 通过（105/105、`app-debug.apk` 64,117,673 字节、SHA-256 `4ca2669d31836c0c7da2af1a3a68b93977c4218053dab61179ed93b2a86aae96`、lint 0 errors / 14 warnings）；Pixel_10（host GPU Metal）271 文件本地图库 120 ms 快滑 A/B 两轮 + 终版：legacy janky 86.3–89.2%→12.5–26.3%，UI 线程中位 5.3–5.4→3.4–3.5 ms、RenderThread 11.4–12.0→0.9–1.0 ms、总帧中位 24.2–24.4→17.0–17.3 ms，PSS 181.6–231.7→158.4–183.8 MB、Native Heap 73.2–98.1→52.0–61.3 MB、CPU ticks 924–958→841–856（-9%~-12%）；慢放验证本地共享元素开合、本地视频播放 0:04/0:10、mock 相机相册 6 缩略图、相机查看器/直方图/动作区、遥控实时取景与参数、设置清缓存 0 B（截图 101–104、`logs/perf-r32-*`）。说明：模拟器 headless 默认 SwiftShader 软渲染会把帧时间钉在 ~48 ms，A/B 必须用 `-gpu host`（Metal）；软渲染轮次仅用于内存对比（Native Heap 98→60 MB）。
- 重访: 真实用户手机（预算机/中端机）上复测 500–2000 项本地图库与相机相册（含真实 Z6II 20–40 MB JPEG 与 30 MB NEF 缩略图）的滑动帧率、切页签/回退重载速度、查看器开合共享元素与内存峰值；若大图库首次快滑仍不够顺，优先评估：本地缩略图磁盘缓存（按 id+size 键）、`ImageDecoder` 原生缩放解码、缩略图/查看器位图 `RGB_565` 试验（需要用户确认画质）；若真机帧率问题与 GPU 纹理上传有关，再评估 `ImageBitmap` 硬件位图与列表 `contentType`/预取窗口调优；若用户反馈动画被削弱，可在「数据变化（筛选/删除）」而非「滚动」时单独启用项淡入（需区分触发源）。

## ADR-027 启动首滑与本地查看器共享元素过渡卡顿优化

- 日期: 2026-12-25 · 状态: 已采纳（L2/L3 已验证；真实手机 120 Hz 首滑手感与真实 24 MP 照片过渡待 L4 复测） · 来源: (user, 2026-12-25)「1.刚打开app，立即在首页（连接）页面上下滑动会卡顿，2.本地图片点击查看大图，元素共享动画过程也会卡顿一下，分析并优化一下」
- 背景: ① 启动首滑：走查发现启动期与应用首个手势窗口重叠——`MainViewModel.init` 立即发起 MediaStore 本地图库查询；Compose 依赖链的 `androidx.emoji2.text.EmojiCompatInitializer`（androidx.startup）在首帧后约 650 ms 由后台线程执行 `FontProvider` 查询 + `EmojiCompat.MetadataRepo.create`（冷启动 atrace 实测后台 CPU ~70.9 ms，其中 FontProvider 4 ms、buildTypeface 37.5 ms、MetadataRepo 33.4 ms）；`Application.onCreate` 主线程执行 `filesDir/pending` `mkdirs()` + 14 天前 `.part` 清理、`cacheDir/camera_thumbs_v1` `mkdirs()`、`UsbManager.deviceList` 枚举（binder + 权限检查）。② 查看器打开过渡：点击本地照片后 `gallery.loadFullImage` 立即解码 6048×4024 JPEG（`BitmapFactory` sample=2→3024×2012 24 MB、`createScaledBitmap`→2560×1703 17 MB、EXIF 旋转副本；真机 app_process 实测 183–208 ms），结果在 320 ms 共享边界过渡进行到 ~200 ms 时回写：整页 `LocalViewer` 重组合（根读取 `currentImage`）、17 MB 位图纹理上传、`PhotoHistogramPanel` 的 `produceState` 重置为 null 导致淡出/重入；`LocalViewer`/`CameraViewer` 的 `BoxWithConstraints` 把整页内容推迟到 measure/draw 阶段二次组合（atrace：首帧 animation 18 ms + draw 内 `measureAndLayout` 24.6 ms），`HorizontalPager(beyondViewportPageCount = 1)` 首帧额外组合左右邻页（各带无限转圈），分页初始 `setViewerIndex` 触发重复 `focusViewer`；邻居预览与本地 HD 全分辨率解码打开后立即排队；根 `AnimatedContent` 的退出 fadeOut 仅 120 ms，网格与 18 个格子 effect 在 320 ms 共享变形中段被销毁（scale=1 atrace 可见第二帧 applyChanges/onForgotten ~13 ms）。
- 决策:
  1. **启动期去重**：删除 `MainViewModel.init` 的 `refreshLocal()`（本地/相机页签切换、新建连接、传输完成已触发刷新；`LocalScreen` 空态由 `localLoading` 驱动）；Manifest 用 `tools:node="remove"` 移除 `androidx.emoji2.text.EmojiCompatInitializer`（minSdk 29 直接使用系统 emoji 字体，`tools:ignore="MissingClass"` 处理 runtime-only 的 startup-runtime 引用）；`AndroidDownloadSinkFactory` 构造只保留目录对象，`mkdirs()` + 旧 `.part` 清理在首次 `open()`（传输 worker）执行一次；`ThumbnailStore` 去掉构造成 `mkdirs()`，在 IO 写路径（`loadCameraThumb` 落盘、`saveOrientation`）按需创建；`UsbCameraManager.init` 只注册广播接收器，`AppContainer` 在 `appScope.launch(Dispatchers.IO)` 执行初始 `refresh()`。
  2. **查看器首帧减负**：`LocalViewer`/`CameraViewer` 用 `Box(fillMaxSize)` + `LocalWindowInfo.current.containerSize`（`LocalDensity` 转 dp）计算 `detailHeight`，移除 `BoxWithConstraints`；`HorizontalPager` 去掉 `beyondViewportPageCount=1`（ViewModel 预取不变，翻页时组合即用已预取数据）；分页 `LaunchedEffect` 用 `drop(1)` 忽略初始 `currentPage`；`ViewerInfoSheet.rows` 改为 `() -> List<Pair<String,String>>`，`InfoDetailsReveal` 仅在 `progress > 0` 时读取 `viewerImages`（收起时不订阅）；直方图下沉为 `ViewerHistogram` 叶子按 `imageKey` `derivedStateOf` 取 `bitmap ?: hdBitmap ?: thumb`；`rememberHistogram(bitmap, imageKey)` 同 key 升级保留旧 `HistogramData` 直到新值就绪、换图才重置；`LocalViewer`/`CameraViewer` 根不再读取 `currentImage`。
  3. **本地查看器过渡门控**：`MainViewModel` 在 `openLocalViewer` 记录 `viewerGateUntilMs = now + 360 ms × motionScale` 与 `viewerPrefetchGateUntilMs = now + 700 ms × max(motionScale, 1)`（`motionScale` 取 `ValueAnimator.getDurationScale()`（API 33+）或 `Settings.Global.ANIMATOR_DURATION_SCALE`）；主预览解码立即在 IO 执行，`loadLocalPreview` 在 `viewerIsPrimary` 时等门控结束再 `updateViewerState`；`drainViewerQueue` 对非主预览工作每 100 ms 轮询等待预取门控，便于滑页/关闭立即解除；`setViewerIndex` 真实翻页、`retryViewerImage`、`closeViewer` 清零门控；本地 `loadViewerUpgrade` 与相机一致先等 `UPGRADE_DWELL_MS=400 ms`；`closeViewer` 位图释放延迟 450 ms 也乘 `max(motionScale, 1)`。
  4. **本地预览解码**：`LocalGalleryRepository.loadFullImage` 对非 RAW 图片优先 `ImageDecoder.createSource(resolver, uri)` + `decodeBitmap` 的 `OnHeaderDecodedListener`：按 `info.size`（系统已按 EXIF 方向报告）保持比例将长边限制到 `maxDim`（`setTargetSize`）、`ALLOCATOR_SOFTWARE`、`setOnPartialImageListener { false }`，单次解码直接得到目标尺寸且由系统应用方向，避免 24 MB 中间位图 + 缩放 + 旋转副本；异常/空回退原 `ThumbnailStore.decodeSampled(open, maxDim, orientation)` 与 MediaStore 缩略图；`VIEWER_MAX_DIM` 2560→1920（手机竖屏 fit 最大约 1800 px，放大仍由 `hdBitmap` 接管；相机快速预览同样降至 1920）。RAW 仍走 512 KB 头 + 最大内嵌 JPEG + 自有方向逻辑。
  5. **退出页销毁时机**：`NikonStRoot` 的查看器切换 `AnimatedContent` 退出 fade 改用 `keyframes`：打开时 120 ms 透明度降到 0 后保持、关闭时 150 ms 降到 0 后保持，均持续到 `VIEWER_SWITCH_DISPOSE_HOLD_MS=360 ms`（>320 ms 共享边界 + 首帧启动余量）才让 `AnimatedContent` 销毁离开页面，行为与视觉淡出时长不变，避免网格/查看器在共享变形中段被销毁丢帧。
  6. **共享格子状态粒度**：`NikonStRoot` 将 `localSharedCellId` 改为 `remember { mutableStateOf<Long?>(null) }` 的 State 对象传入 `LocalScreen`/`LocalCell`，每个格子用 `remember(local.id, photoHost) { derivedStateOf { photoHost != null && !local.isVideo && sharedCellIdState?.value == local.id } }` 判断 `sharedActive`，点击/翻页/关闭只重组合状态变化的两格，不再整屏与全部可见格重组合。
- 备选: (a) 保留启动 `refreshLocal()` 改为延迟 1–2 s——否决：仍可能与用户首个手势重叠，且连接页不需要本地列表，按需刷新即可；(b) 保留 EmojiCompat 初始化——否决：minSdk 29 系统字体已覆盖，初始化只为向后兼容旧系统，代价是首帧后 ~71 ms 后台 CPU 与字体提供方查询；(c) 打开时先只显示 360 px 缩略图、300 ms 后再开始解码——否决：清晰图要等到过渡结束 + 200 ms 才出现，观感更差；改为解码立即在 IO 执行、仅把回写门控到过渡结束；(d) 保持 2560 px 基础图只用 `ImageDecoder`——部分采纳：`ImageDecoder` 消除中间分配，但 2560 输出在手机 fit 视图下像素冗余（17 MB 纹理上传/带宽），降到 1920 仍覆盖 1200×2670 的 fit 需求（最大约 1800 px），放大交给 `hdBitmap`；(e) 将主页面移出 `AnimatedContent` 常驻以彻底消除销毁——暂缓：需自建 `AnimatedVisibilityScope`、处理触摸穿透/无障碍语义与共享元素匹配，风险高于收益；先用 360 ms 透明保持把销毁移出共享变形窗口；(f) 把过渡门控写成固定 360 ms——否决：系统动画时长缩放为 0 时（开发者/无障碍关闭动画）会平白等 360 ms；改为读取 `ANIMATOR_DURATION_SCALE`/`ValueAnimator.getDurationScale()` 并随其缩放；(g) 新增测试依赖或第三方图片库——否决：沿用 ADR-002 零第三方库，`ImageDecoder` 为平台 API 29+。
- 影响: 修改 `MainViewModel.kt`、`data/LocalGalleryRepository.kt`、`data/ThumbnailStore.kt`、`usb/UsbCameraManager.kt`、`AppContainer.kt`、`ui/NikonStRoot.kt`、`ui/LocalScreen.kt`、`ui/ViewerScreen.kt`、`ui/HistogramPanel.kt`、`AndroidManifest.xml`；未新增依赖/权限。验证：`./gradlew :app:clean :app:testDebugUnitTest :app:assembleDebug :app:lintDebug` 通过（105/105、lint 0 errors / 14 warnings、`app-debug.apk` 64,117,633 字节、SHA-256 `e37ec714834702dadfc5c4f9f245e80a853af2ce4e0669dae2d9ec654c636a5c`）；Pixel_10（Android 17，1080×2424，host GPU Metal，`animator_duration_scale=1.0`，1 张本地照片）6 次开合 A/B（`logs/perf-r33-*`）：打开帧 UI p90 15.3→4.9 ms、max 54.6→25.0 ms、UI>6 ms 帧 23→12、janky(>1.5×vsync) 27.7%→20.0%（早一轮 16.1%），RT max 17.8→7.1 ms；关闭帧 UI p90 1.7→1.5 ms（janky 9.5%→11.3% 在噪声内）；冷启动立即 10×120 ms 快滑连接页 4 轮：`am start -W` TotalTime 521–604→504–545 ms，稳态滚动 UI 0.4–0.5 ms（两端持平），启动 atrace 中 EmojiCompat 初始化（~70.9 ms 后台）消失；真机（Xiaomi 14 Pro，app_process）24 MP JPEG 解码到 1920 px：BitmapFactory 183–208 ms、ImageDecoder 197–213 ms（无中间 24 MB + 缩放/旋转拷贝）；模拟器 mock 相机连接/相机查看器/下载 189 KB/本地查看器开合、直方图、信息面板展开与慢放中间帧回归通过。
- 重访: 在真实小米 14 Pro（120 Hz）上复测启动后立即上下滑动连接页（含系统动画开启/关闭两种设置）、本地 24 MP JPEG / NEF 打开与返回的共享元素观感、滑页与双击放大；若启动首滑仍卡，优先进一步排查连接页首帧整页 CJK 文本布局（模拟器首帧 traversal ~260–300 ms）与系统刷新率切换，评估基线 Profile 或按需延迟非首屏引导内容；若打开过渡仍偶发掉帧，评估常驻主页面（自建 `AnimatedVisibilityScope`）彻底消除销毁帧，或将本地 24 MP JPEG 的基础预览进一步降采样到屏幕 fit 尺寸并用短交叉淡入替换清晰图。

## ADR-028 图片组件去圆角

- 日期: 2026-12-25 · 状态: 已采纳（L2/L3 已验证；真机视觉观感待 L4 确认） · 来源: (user, 2026-12-25)「所有图片组件设计改成不需要圆角，提升性能」
- 背景: 本地/相机网格单元格使用 `Modifier.clip(AppShapes.cell)`（`RoundedCornerShape(14.dp)`），每个可见格子都带一个圆角 clip 遮罩；本地照片共享元素过渡期间圆角 clip 随动画尺寸逐帧重算；传输任务卡内 56 dp 缩略图也套 `AppShapes.cell`；遥控实时取景画面放在 `MaterialTheme.shapes.large` 的 `Surface` 中，四角被圆角裁切。用户要求所有图片组件改为直角以降低每格/每帧圆角裁切开销。
- 决策:
  1. 移除图片组件的圆角裁剪：`LocalScreen.LocalCell`、`CameraGalleryScreen.CameraCell`、`TransferScreen.TaskCard` 缩略图去掉 `.clip(AppShapes.cell)`；`RemoteControlScreen.ViewfinderCard` 的 `Surface` 由 `MaterialTheme.shapes.large` 改为 `RectangleShape`（其内部取景帧、对焦框、状态胶囊不变）。
  2. 查看器图片（`ZoomableImage`）本身无圆角；网格格 clip 移除后共享元素 `sharedBounds` 全程直角，不再有每帧圆角 clipPath。
  3. 非图片组件保持不变：直方图浮层仍用 `AppShapes.cell`（`AppDimens.CellCorner` 注释改为“直方图浮层圆角”，`AppShapes.cell` 注释说明仅用于浮层）、徽标 `AppShapes.badge`、胶囊 `AppShapes.pill`、底部面板 `AppShapes.viewerSheet`、按钮/卡片/选择圈/芯片等均保留原圆角。
- 备选: (a) 把圆角从 14 dp 改小到 4/8 dp——否决：用户明确要求「不需要圆角」，且任意非零圆角仍需 `clip` 遮罩；(b) 用 `Modifier.drawWithCache`/自定义矩形绘制替代 `clip`——否决：无圆角时直接去掉 clip 最简单、无额外绘制成本；(c) 仅去掉网格格圆角、保留取景框与传输缩略图——否决：用户要求所有图片组件一致；(d) 同步去掉直方图浮层/徽标/按钮圆角——否决：它们不是图片组件，保留现有视觉层级。
- 影响: 修改 `ui/LocalScreen.kt`、`ui/CameraGalleryScreen.kt`、`ui/TransferScreen.kt`、`ui/RemoteControlScreen.kt`、`ui/Theme.kt`；无逻辑/数据/权限/依赖变更。验证：`./gradlew :app:testDebugUnitTest :app:assembleDebug :app:lintDebug` 通过（105/105、lint 0 errors / 14 warnings、`app-debug.apk` 64,117,633 字节、SHA-256 `ad85e11f1099c3fef2de0ce33ed26b0d366869e5b4badbd97561246c93f524b8`）；Pixel_10 模拟器截图核对：本地网格 272 格直角、本地查看器图片四角直角（直方图浮层保持圆角）、mock 相机相册 6 格直角（选择圈/RAW 徽标保持圆形/圆角）、遥控实时取景画面直角（取景胶囊保持圆角），无崩溃/布局回归。
- 重访: 用户真机确认直角视觉；若后续需要恢复圆角，仅需在图片容器重新加 `clip(shape)`，但会重新引入逐格/逐帧遮罩成本。

## ADR-029 应用图标重设计：黑底尼康黄光晕 + 白色原创单线 Z

- 日期: 2026-12-25 · 状态: 已采纳（L2/L3 已验证；真机桌面观感与主题图标待 L4 确认） · 来源: (user, 2026-12-25)「重新设计一个应用图标，要求凸出尼康标志性的 Z，先给我看效果，我确认后再替换」；后续确认「改做原创 Z（推荐）」「方案3，Z用白色，背景光晕用尼康黄色，不需要对焦框，简洁明了，背景黑加尼康黄光晕，一个Z为前景即可」「光晕淡一点，像刚才那个3设计…Z不需要描边也和刚刚那个3设计一样即可」
- 背景: 旧图标（ADR-014）为深色径向底 + 淡金细环 + 金色相机 + 镜头闪电，相机为通用图形，Z 元素不突出。用户要求以 Z 为视觉中心重做。首轮按尼康 Z 系列标志（双斜线 Z）制作 3 套预览（尼康黄·黑 Z / 黑金·光 Z / 黄圆徽章·黑 Z），用户询问是否涉及侵权；评估确认：尼康双斜线 Z 标志、NIKON 字样、黄黑配色属于尼康品牌资产，即使自行重绘仍是指向尼康的混淆性近似，公开上架 / 商用风险更高（应用名 `NikonSpeed` 本身也含 NIKON 字样，属既有风险），遂改做原创 Z 方向。
- 决策:
  1. **原创结构**：不复刻尼康双斜线 Z 标志，不使用大面积尼康黄底色，画面不出现 NIKON 字样；改用通用单线 Z（圆头圆角），沿用应用现有炭黑 + 暖金配色（光晕取尼康黄系）。探索 3 套原创方向（闪电 Z / 光圈 Z / 对焦 Z，见 `screenshots/100-icon-redesign-original-options.png`）后，按用户最终要求定稿：**纯黑底 + 居中淡尼康黄径向光晕 + 唯一前景白色单线 Z**，去掉对焦框与白 Z 外沿描边，Z 沿用对焦 Z 的造型与尺寸。
  2. **背景层** `ic_launcher_background.xml`：108×108 纯黑底（`#070805`）+ 全幅径向渐变光晕，圆心 (54,54)、半径 48，三段颜色 `startColor #D0A71C` → `centerColor #6E580E` → `endColor #070805`（对应 VectorDrawable 径向渐变 0 / 0.5 / 1 三个停靠点，无模糊滤镜）。
  3. **前景层** `ic_launcher_foreground.xml`：仅一条白色描边路径 `M34.5,40.6 H73.5 L34.5,67.4 H73.5`，`strokeWidth 5.9`、`strokeLineCap/Join=round`、无填充；视觉宽约 45、高约 33，最外点距中心约 26.6（< 33 安全半径），圆形 / 超椭圆 / 圆角方形遮罩下均不裁切。
  4. **单色层** `ic_launcher_monochrome.xml`：同一 Z 路径纯白（无光晕、无描边），供 Android 13+ 主题图标按壁纸取色；`mipmap-anydpi-v26/ic_launcher.xml` 与 `ic_launcher_round.xml` 引用不变。
  5. **配色**：光晕 `#D0A71C` → `#6E580E` → `#070805`，Z 纯白 `#FFFFFF`；全部为纯色 + 径向渐变，可 1:1 翻译为 VectorDrawable。
- 备选: (a) 保留尼康双斜线 Z 的 3 套方案——否决：用户提出商标顾虑，双斜线 Z + 黄黑底色指向尼康，公开分发风险高；(b) 原创方案 1 闪电 Z / 方案 2 光圈 Z——保留在预览记录（`screenshots/100-icon-redesign-original-options.png`），用户最终选择在方案 3 对焦 Z 基础上简化；(c) 亮黄光晕 + 白 Z 加炭黑描边（上一版预览）——否决：用户要求光晕更淡、去掉描边；(d) 白 Z 用 evenOdd 填充轮廓而非描边——否决：单线描边路径更简单且与预览 / VectorDrawable 渲染一致。
- 影响: 仅修改 `app/src/main/res/drawable/ic_launcher_background.xml`、`ic_launcher_foreground.xml`、`ic_launcher_monochrome.xml`；无代码 / 逻辑 / 数据 / 权限 / 依赖变更。验证：`./gradlew :app:assembleDebug` 通过（`app-debug.apk` 64,117,245 字节、SHA-256 `c17091bfab522d2cc8b87ef89c31eee34643b73f13d8c1684daa2aa50879b15e`）；`./gradlew :app:testDebugUnitTest :app:lintDebug` 通过（105/105 JVM 测试、lint 0 errors / 14 warnings）；Pixel_10 模拟器安装后应用抽屉显示新图标（圆形遮罩：黑底 + 暖黄光晕 + 白 Z，`screenshots/103-launcher-new-icon.png`）；遮罩 / 小尺寸 / 主题单色模拟见 `screenshots/102-icon-redesign-final-preview.png`。
- 重访: 用户真机确认桌面观感与主题图标；如公开上架 / 商用，建议做商标检索；若需调整光晕浓淡，仅改背景层渐变的 3 个颜色 / 半径，若需调整 Z 粗细改前景 / 单色层 `strokeWidth`。

## ADR-030 应用更名：NikonSpeed → ZSpeed

- 日期: 2026-12-25 · 状态: 已采纳（L2/L3 已验证；真机显示与主机名回显待 L4 确认） · 来源: (user, 2026-12-25)「重新设计一个应用名，不带nikon字眼，但是要有凸出z系列和app功能有关联」；AskUserQuestion 选定「ZSpeed」
- 背景: 上一轮图标重设计已确认尼康双斜线 Z 标志 / NIKON 字样 / 黄黑配色存在商标与混淆风险；应用显示名 `NikonSpeed` 仍含 "Nikon" 字样，是同一类风险且比图标更显眼。用户要求去掉 "Nikon" 字眼，同时突出相机 Z 系列并与 App 功能（Wi‑Fi / USB 原图快传）关联。
- 决策:
  1. **新名称 ZSpeed**：Z（相机 Z 系列指向，承接新图标的白色单线 Z + 淡黄光晕）+ Speed（快传速度，由 NikonSpeed 去掉 Nikon、保留既有 Speed 认知）；短、桌面图标下不截断。
  2. **候选与初步查重**：比较 ZBeam（Z + 光束 / 无线投送）、ZSpeed、ZFetch（取回原图）、ZSync（同步）与备选 ZRush / ZPort；用户选定 **ZSpeed**。初步网络查重未见同名同类 App；ZSPEED 在 SSD / 触控笔等硬件上已有同名品牌，正式上架 / 商用前仍建议做商标检索。
  3. **改动点**：`res/values/strings.xml` `app_name` → `ZSpeed`；`ui/Dialogs.kt` 设置「关于」标题 → `"ZSpeed"`；`data/AppPreferences.kt` `defaultHostName()` → `"ZSpeed-<型号>"`；`ui/ConnectScreen.kt` Wi‑Fi / USB 引导第 3 步文案与 `connection/CameraSessionManager.kt` USB 授权失败提示中的 `NikonSpeed` → `ZSpeed`。关于页免责声明保持不变（「本应用为独立第三方工具，与尼康公司无关；SnapBridge 是尼康公司的商标」）。
  4. **兼容边界**：`applicationId` 保持 `com.nikonst.app`、系统图库目录保持 `Pictures/NikonST/`、诊断日志 tag 保持 `NikonSt`、内部类名 / 包名不变；配对 GUID 仍存于同一 SharedPreferences，已下载照片、配对记录与设置不因更名丢失。图标沿用 R35（黑底 + 淡尼康黄光晕 + 白色单线 Z），无需改动。
- 备选: (a) ZBeam / ZFetch / ZSync / ZRush / ZPort——保留为候选，用户选择 ZSpeed（延续 NikonSpeed 的 Speed 认知）；(b) 仅改显示名而保留主机名 `NikonSpeed-<型号>`——否决：主机名是相机端可见的设备名，仍含 Nikon 字眼；(c) 同步重命名包名 / 图库目录 / 日志 tag——否决：会导致升级后丢失已下载照片、配对信息与既有配置，且此前已确认保持兼容。
- 影响: 修改 `app/src/main/res/values/strings.xml`、`ui/Dialogs.kt`、`data/AppPreferences.kt`、`ui/ConnectScreen.kt`、`connection/CameraSessionManager.kt`；无协议 / 数据 / 权限 / 依赖变更。验证：`./gradlew :app:assembleDebug :app:testDebugUnitTest :app:lintDebug` 通过（`app-debug.apk` 64,117,241 字节、SHA-256 `b0856cc57e976b305bcfa8ac526fd947e81b89865bb0ea9c8238e27469c06130`、105/105 JVM 测试、lint 0 errors / 14 warnings）；`aapt2 dump badging` 显示 `application-label:'ZSpeed'` 且 `package: name='com.nikonst.app'` 不变；Pixel_10 模拟器应用抽屉显示 **ZSpeed** 与新图标（`screenshots/104-launcher-zspeed.png`）、连接页引导显示「在 ZSpeed 中点击「搜索相机」」（`105-connect-guide-zspeed.png`）、设置关于页显示「ZSpeed / 版本 1.0.0」且下载路径仍为「内部存储/Pictures/NikonST」（`106-settings-about-zspeed.png`）；图标预览 `102-icon-redesign-final-preview.png` 已用 ZSpeed 标签重渲染。
- 重访: 用户真机确认桌面名称与关于页；若后续决定公开上架 / 商用，再做正式商标检索，并评估是否需要连同包名（`com.nikonst.app`）与图库目录一并迁移的兼容方案。

## ADR-031 本地图库新增「时间线」开关

- 日期: 2026-12-28 · 状态: 已采纳（L2/L3 已验证；真机观感待 L4 确认） · 来源: (user, 2026-12-28)「本地图库当前显示是时间线分块列表，增加一个时间线开关，打开保持当前显示，关闭则按连续列表显示」
- 背景: 本地图库当前始终按日期标题分块（`DateLabeler`：今天 / 昨天 / M月d日 / yyyy年M月d日）显示 3 列网格，用户希望在保留默认分块视图的同时可以切换为不带日期标题的连续列表。
- 决策:
  1. **开关位置与交互**：`LocalScreen` 顶栏（`AppTopBar` actions）刷新按钮左侧新增「时间线」标签 + MD3 `Switch`；整行使用 `toggleable(role = Role.Switch)`、高 48 dp，整行可点且无障碍合并为单个开关；本地无照片（空态）时不显示开关。
  2. **显示规则**：开启时沿用当前的日期分块列表——`buildList` 在日期标签变化处插入 `LocalEntry.Header`（span 占满整行），其余为 `LocalEntry.Cell`；关闭时不生成任何 `Header` 条目，全部媒体按时间顺序连续排成 3 列网格。两种模式共用同一 3 列网格、间距与 `lc:<id>` 单元格 key。
  3. **持久化**：`AppPreferences.localTimeline`（`local_timeline`，默认 `true`）保存用户选择，`MainViewModel.localTimeline` StateFlow 驱动界面，切换立即生效并跨重启保留。
- 备选: (a) 只放在设置面板——否决：开关属于本地图库视图控制，放在图库顶栏更直接且切换时可见效果；(b) 用 `FilterChip` / 菜单项代替 `Switch`——否决：用户明确说「开关」，且 `Switch` 的开/关状态最直观；(c) 默认关闭——否决：用户要求「打开保持当前显示」，因此默认开启保持现有时间线分块视图。
- 影响: 修改 `ui/LocalScreen.kt`、`MainViewModel.kt`、`data/AppPreferences.kt`；无协议 / 数据 / 权限 / 依赖变更。验证：见 ADR-032 之后的整体构建与 Pixel_10 模拟器截图（`screenshots/107-local-timeline-on.png`、`108-local-timeline-off.png`）。
- 重访: 用户真机确认开关位置/尺寸；若需保留滚动锚点或记忆列表位置，可追加滚动位置映射。

## ADR-032 应用更名：ZSpeed → Z

- 日期: 2026-12-28 · 状态: 已采纳（L2/L3 已验证；真机显示与主机名回显待 L4 确认） · 来源: (user, 2026-12-28)「此外，把应用名改成Z」
- 背景: R36（ADR-030）已将应用从 NikonSpeed 更名为 ZSpeed；用户现要求把应用名改为单字母 **Z**，与图标中的白色单线 Z 保持一致，进一步精简显示名。
- 决策:
  1. **新名称 Z**：应用显示名、关于页标题、默认主机名与引导/提示文案统一改为 `Z`。
  2. **改动点**：`res/values/strings.xml` `app_name` → `Z`；`ui/Dialogs.kt` 设置「关于」标题 → `"Z"`；`data/AppPreferences.kt` `defaultHostName()` → `"Z-<型号>"`；`ui/ConnectScreen.kt` Wi‑Fi / USB 引导第 3 步文案 →「在 Z 中点击「搜索相机」」/「回到 Z 点击「USB 连接相机」」；`connection/CameraSessionManager.kt` USB 授权失败提示 →「请在系统弹窗中允许 Z 访问 USB 设备」。
  3. **兼容边界**：`applicationId` 保持 `com.nikonst.app`、系统图库目录保持 `Pictures/NikonST/`、诊断日志 tag 保持 `NikonSt`、内部类名 / 包名 / 配对 GUID 存储不变；关于页免责声明与 R35 图标沿用。
- 备选: (a) 只改 `app_name` 而保留 ZSpeed 主机名/引导/关于文案——否决：与 R36 一致，主机名和界面文案都是用户可见名称，应统一为 Z；(b) 同步重命名包名 / 图库目录 / 日志 tag——否决：会导致升级后丢失已下载照片、配对信息与既有配置。
- 影响: 修改 `app/src/main/res/values/strings.xml`、`ui/Dialogs.kt`、`data/AppPreferences.kt`、`ui/ConnectScreen.kt`、`connection/CameraSessionManager.kt`；无协议 / 数据 / 权限 / 依赖变更。整体验证（含 ADR-031）：`./gradlew :app:assembleDebug :app:testDebugUnitTest :app:lintDebug` 通过（`app-debug.apk` 65,380,416 字节、SHA-256 `3d786968336d8ae52f8193f84160921435e6f242565ad49a3e275a9e0b9addb5`、105/105 JVM 测试、lint 0 errors / 14 warnings）；`aapt2 dump badging` 显示 `application-label:'Z'`、`package: name='com.nikonst.app'` 不变；Pixel_10 模拟器设置关于页显示「Z / 版本 1.0.0」（`screenshots/109-settings-about-z.png`）、连接页引导显示「在 Z 中点击「搜索相机」」（`screenshots/110-connect-guide-z.png`）。
- 重访: 用户真机确认桌面名称 / 关于页显示与相机端 PTP/IP 主机名（`Z-<型号>`）回显；如公开上架 / 商用，建议再评估正式商标检索。

## ADR-033 未连接相机提示统一

- 日期: 2026-12-28 · 状态: 已采纳（L2/L3 已验证；真机观感待 L4 确认） · 来源: (user, 2026-12-28)「当未连接相机时候，相机和遥控的提示不统一，相机提示是只有建议wifi连接，遥控是有wifi或usb。全面检查一下这种场景，要求提示统一，不要出现遗漏或者不合理的文案」
- 背景: 未连接相机时「相机」页空态只提示 Wi‑Fi 连接（「在相机上开启 Wi‑Fi 连接，手机连接相机 Wi‑Fi 后…」），「遥控」页空态提示「连接相机 Wi‑Fi（或 USB 数据线）后…」；Wi‑Fi 扫描无网络/未发现相机状态与 USB 连接失败 Toast 也只给出单一连接方式，与 R22 已支持的 USB 连接方式不一致。
- 决策:
  1. **两页空态统一句式**：相机相册与遥控空态统一为「通过 Wi‑Fi 或 USB 数据线连接相机后，…」（标题均为「尚未连接相机」、按钮均为「去连接相机」），分别承接「即可在这里预览相机中的照片并勾选下载。」与「可在这里实时取景、遥控快门并调整曝光参数。」。
  2. **扫描/连接失败提示补全另一方式**：`MainViewModel.startScan` 无可用 Wi‑Fi 网络与未发现相机状态、`CameraDiscovery.scanFirstSubnet` 空网络进度追加「，或改用 USB 数据线连接相机」；`connectUsb` 未检测到 USB 设备/未获授权 Toast 追加「，或改用 Wi‑Fi 连接（相机）」。
  3. **全场景核对边界**：连接页未连接态本身同时提供「搜索相机」（Wi‑Fi）与「USB 连接相机」双入口 + 双引导，保持；本地/传输空态只描述页面内容并提供「去连接相机」入口，不限定连接方式，保持；配对弹窗与已连接/失败提示仍按当前连接方式分支（配对仅 Wi‑Fi 路径，USB 失败提示按 USB 端点），不强行混写。
- 备选: (a) 只改相机相册一行文案——否决：扫描失败与 USB 失败提示仍只提单一方式，属于同一类遗漏；(b) 把本地/传输空态也改成连接方式说明——否决：这两个空态只说明页面用途与 CTA，不构成连接指引，强行加入会重复连接页内容；(c) 抽取共享字符串资源——暂不引入：仅两处同句式文案，字面统一并纳入 R39 约束即可，避免为两行字新增资源体系。
- 影响: 修改 `ui/CameraGalleryScreen.kt`、`ui/RemoteControlScreen.kt`、`MainViewModel.kt`、`discovery/CameraDiscovery.kt`；无协议 / 数据 / 权限 / 依赖变更。验证：`./gradlew :app:testDebugUnitTest :app:assembleDebug :app:lintDebug`（105/105 JVM 测试、lint 0 errors / 14 warnings，`app-debug.apk` 65,423,468 字节、SHA-256 `45f3738e…`），Pixel_10 模拟器未连接空态核对（`screenshots/111-unconnected-camera.png`、`112-unconnected-remote.png`）；详见 `doc/validation/validation-report.md` §4.29、证据 V33。
- 重访: 后续新增连接方式或新页签空态时沿用同一句式；真机字体排版观感待 L4 确认（纯文案改动）。

## ADR-034 本地图库下拉刷新/双击标题回顶与全局页头统一

- 日期: 2026-12-28 · 状态: 已采纳（L2/L3 已验证；真机手感/观感待 L4 确认） · 来源: (user, 2026-12-28)「1.本地照片刷新按钮去掉，改成下拉刷新，双击本地照片自动滑回顶部。 2.本地照片这个标题和其他4个tab距离顶部的边距不一致，风格设计不统一，全局再扫描一下，统一设计语言设计规范。」；交互确认 (user, 2026-12-28)：双击触发区选定「双击顶部标题栏（推荐）」
- 背景: 本地照片顶栏有独立刷新按钮，与下拉刷新习惯不一致；连接页仍使用自建紧凑头部（标题距顶 16 dp、设置图标右缘 28 dp），而相机/遥控/传输/本地使用 `AppTopBar`（有副标题 10 dp、无副标题 18 dp 的视觉行高位置），导致 5 个页签标题顶部与操作图标均不一致；另有连接页扫描进度条硬编码 `surfaceVariant` 轨道、空态/遥控覆盖层按钮未用 48 dp 标准高度、筛选 Chip 行 12 dp 与页面 16 dp 不齐等零散偏差。
- 决策:
  1. **本地图库下拉刷新**：移除顶栏刷新 IconButton 与网格顶部 `LinearProgressIndicator`，改用 MD3 `PullToRefreshBox` + `rememberPullToRefreshState` + 主色 `PullToRefreshDefaults.Indicator`；`onRefresh` 调用 `vm.refreshLocalWithLoading()`；`startLocalRefresh(showLoading=true)` 以 `LOCAL_REFRESH_MIN_VISIBLE_MS = 400 ms` 保持 `localLoading`，避免 MediaStore 快速返回时指示闪退；空态用 `LazyColumn` 单 item `fillParentMaxSize` 承载 `EmptyState` 使空态也可下拉；初始加载（列表空且非下拉）仍显示居中 `CircularProgressIndicator`。
  2. **双击标题栏平滑回顶**：`AppTopBar` 新增 `onTitleDoubleTap`，仅在标题/副标题块用 `detectTapGestures(onDoubleTap)`（不遮挡右侧时间线开关、无点击涟漪）；本地有照片时双击调用 `gridState.animateScrollToItem(0)`；不为照片格加 `combinedClickable` 双击，避免单击打开查看器被系统双击超时拖慢。
  3. **5 个页签统一页头**：连接页迁移为共享 `AppTopBar`（设置按钮作为 action，标题/副标题/图标位置与其他页一致）；`AppTopBar` 无副标题时渲染同字号同 `maxLines` 的透明占位字符占据副标题行，使标题块高度恒定（不写虚构副标题文案，也不依赖 `lineHeight` 换算，因中文字形实际行高略大于 `lineHeight`）。
  4. **全局设计语言扫描修正**：`AppDimens` 新增 `ContentTop = 4 dp` / `PageBottom = 24 dp`（相机/本地网格顶部、传输列表顶部/底部、连接/遥控/传输滚动内容底部统一）；`EmptyState` 主按钮与遥控取景覆盖层「重试/开启实时取景」按钮统一 `ButtonHeight = 48 dp`；相机/传输筛选 Chip 行水平边距 12 → 16 dp 与页标题对齐；连接页扫描 `LinearProgressIndicator` 去掉 `surfaceVariant` 轨道覆盖改用 MD3 默认轨道；相机已下载遮罩由硬编码 `Color.Black.copy(0.46f…)` 改取 `AppOverlays.scrim` 令牌；连接/遥控/传输滚动内容水平边距与传输列表间距改用 `PageHorizontal` / `PageBottom` / `ContentTop` / `ItemGap` / `GridGap` 令牌。
- 备选: (a) 照片格子挂 `combinedClickable(onDoubleClick)` 回顶——否决：会为单击打开查看器引入系统双击等待（~300 ms），且与「点图看大图」冲突，用户确认改为双击顶部标题栏；(b) 仅把连接页顶部 padding 调到 10 dp——否决：图标右缘 28 dp 与页面水平 padding 仍不统一，迁移共享 `AppTopBar` 更彻底；(c) 无副标题页显示虚构副标题以占位——否决：遵循「稿外提示文案不写」，改用透明占位字符；(d) 空态不支持下拉刷新——否决：移除刷新按钮后空态仍需刷新入口；(e) 下拉刷新不做最短显示——否决：MediaStore 本地查询通常 <100 ms，指示无法感知，400 ms 上限仅影响手动刷新且不阻塞数据更新。
- 影响: 修改 `ui/LocalScreen.kt`、`ui/Components.kt`、`ui/ConnectScreen.kt`、`ui/CameraGalleryScreen.kt`、`ui/RemoteControlScreen.kt`、`ui/TransferScreen.kt`、`ui/Theme.kt`、`MainViewModel.kt`；无协议 / 数据 / 权限 / 依赖变更。验证：`./gradlew :app:testDebugUnitTest :app:lintDebug :app:assembleDebug` 通过（105/105 JVM 测试、lint 0 errors / 14 warnings、`app-debug.apk` 65,422,424 字节、SHA-256 `4c154ebda45a4fc53a21ab841de2159f71f54ea3b78c421e6359f8db8d2fb1e2`）；Pixel_10 模拟器 L3：5 页标题 bounds 顶部均 y=162 px、下拉刷新数据闭环 274↔273 与空态下拉恢复、双击标题回顶、时间线开关回归（`screenshots/113`–`115`、`logs/feedback15-pull-refresh-and-header-bounds.txt`）。
- 重访: 真机确认下拉刷新指示/最短 400 ms 手感、标题双击回顶动画与 5 页标题观感；后续新增页签或空态统一走 `AppTopBar` 与 `AppDimens` 令牌。

## ADR-035 连接页副标题移除与设置弹层固定高度

- 日期: 2026-12-28 · 状态: 已采纳（L2/L3 已验证；小米真机复测待 L4 确认） · 来源: (user, 2026-12-28)「连接相机标题下面那行wifi无线直连...的小字删除。点击连接右上角的设置，从下往上弹出设置页面，顶部本机会出现慢慢移动填充满全屏的问题」；补充 (user, 2026-12-28)「模拟器上是点设置打开后，触摸页面向上滑才会出现这个问题。小米真机上是自动回出现这个问题」
- 背景: 连接页在 R40 迁移共享 `AppTopBar` 后仍保留「Wi‑Fi 无线直连 · USB 高速传输 · 原图快传 · 断点续传」/ USB-only 副标题；设置底部弹层内容按内容高度测量，在较短视口或向上拖动内容时弹层顶部会慢慢上移直到贴住状态栏/撑满全屏（模拟器 1200×2670@480 复现：上滑后弹层顶部 y 从 56 px 变为 0，原因为内容高度接近视口 + ModalBottomSheet 向上滚动耦合）。
- 决策:
  1. **删除连接页副标题**：`ConnectScreen` 的 `AppTopBar` 不再传 `subtitle`，删除仅服务该副标题的 `usbOnly` 变量；`AppTopBar` 继续用透明占位副标题行保持标题高度与其他页签一致。
  2. **设置弹层固定高度并关闭弹层手势**：`SettingsSheet` 的内容 `Column` 在 `verticalScroll` 前加 `fillMaxHeight(0.9f)`，弹层始终占约 90% 屏高并保留顶部边距，内容只在弹层内部滚动；同时 `sheetGesturesEnabled = false` 关闭 `ModalBottomSheet` 的拖拽与嵌套滚动（初版保留手势，真机从内容区上滑时手势与内部 `verticalScroll` 争抢导致弹层上下持续抖动，2026-12-28 真机反馈后修正）。
  3. **关闭入口**：点击遮罩、返回键与点击拖拽把手可关闭（下滑手势关闭因抖动问题不再启用）。
- 备选: (a) 保留 `sheetGesturesEnabled` 仅固定高度——模拟器通过但真机上滑会与内部列表产生嵌套滚动抖动，否决；(b) 改成整页全屏设置页——改动范围更大且与现有底部面板交互不一致，未采用；(c) 仅用 `heightIn(max=…)` 限制内容高度——内容随字体/数据变化时高度仍可能漂移，90% 固定比例更稳定。
- 影响: 修改 `ui/ConnectScreen.kt`、`ui/Dialogs.kt`；无协议 / 数据 / 权限 / 依赖变更。最终验证（含并行合入的 R42 测试）：`./gradlew :app:testDebugUnitTest :app:assembleDebug :app:lintDebug` 通过（**107/107** JVM 测试、lint 0 errors / 14 warnings，`app-debug.apk` 64,150,005 字节、SHA-256 `37e10d3b…`）；Pixel_10 模拟器默认 1080×2424 与小米尺寸 1200×2670@480 均核对：连接页无副标题，设置弹层上滑前后顶部像素 y 不变（223/245）、内容正常滚动（`screenshots/116`–`118`）；`sheetGesturesEnabled = false` 组合在小米尺寸模拟器核对内容正常滚动且顶部固定（下滑关闭手势按设计停用）；详见 `doc/validation/validation-report.md` §4.31、证据 V35。
- 重访: 小米真机复测设置弹层打开与内容上滑是否无抖动（adb 注入输入受 MIUI 权限限制，需用户真机确认）；若后续设置内容变短/加长，固定 90% 高度仍稳定，必要时再调比例或恢复自定义下滑关闭。

## ADR-036 查看器底部信息面板改为嵌套滑动单页整体

- 日期: 2026-12-28 · 状态: 已采纳（L2/L3 已验证；真实手机上滑/滚动/吸附属手感待 L4 确认；部分取代 ADR-023 的「概要固定底部 + 明细裁切」布局，吸附阈值/时长/遮罩语义沿用） · 来源: (user, 2026-12-28)「本地照片详情，底部上拉参数详情页面，明显让人感觉2层页面叠加，简介和3底部个按钮盖在这层上滑页面之上。设计优化下，改成嵌套滑动那种交互，让上滑感觉详情和简介按钮是同一个整体」
- 背景: R29（ADR-023）的 `ViewerInfoSheet` 把可裁切的明细区插在把手与概要区之间，概要区与操作按钮固定在屏幕底部不动；上滑时明细高度裁切增长、内容被切在概要区上沿，视觉上像「一张上滑的详情页 + 叠加在上的简介/按钮条」两层页面（截图 84 明细行被按钮条截断）。同时明细区高度固定为 `detailHeight = (windowHeight − 360.dp).coerceIn(180, 600)`，本地短内容（6 行）展开后留下大段空白（截图 85）。
- 决策:
  1. **单一滚动表面**：`ViewerInfoSheet` 只保留一个 `Surface`（把手固定在顶部），把手下方唯一的 `Column(verticalScroll(scrollState, overscrollEffect = null))` 依次放「概要区（文件名/大小/胶囊）+ 操作区 + 导航栏底距」与「`PhotoInfoRows`（「照片信息」标题 + 原全部行）+ 导航栏底距」。删除 `InfoDetailsReveal` 裁切层与固定底部概要列；`PhotoInfoRows` 改为在叶子内部调用 `rows()`，图片/EXIF 更新只重组合明细区。
  2. **整面部位移 + 内容自适应高度**：`Surface.heightIn(max = maxSheetHeight)` 按内容自适应（`maxSheetHeight = minOf(窗口高 − 152.dp, 800.dp).coerceAtLeast(minOf(360.dp, 窗口高 − 56.dp))`），短内容无底部空白、长内容贴上限并在内部滚动；`ViewerInfoSheetMetrics` 通过 `onSizeChanged` 采集 `sheetHeightPx`、`handleHeightPx`、`summaryHeightPx`（含导航栏底距），`collapsedHeightPx = handle + summary`、`rangePx = sheetHeight − collapsedHeight`；`graphicsLayer` 在绘制阶段读取 `state.progress` 设置 `translationY = rangePx × (1 − progress)`（测量完成前 `alpha=0` 防止首帧展开闪动），收起态仅露出顶部「把手 + 概要 + 操作区」，拖动时整张表面（含概要/按钮）随手指 1:1 位移，明细从操作区下方同一表面连续露出。
  3. **嵌套滑动接管**：`Surface` 挂 `Modifier.nestedScroll`；`onPreScroll` 向上拖动优先按 `ViewerInfoPanelMotion.consumeDragDelta(availableY, progress, rangePx)` 消费剩余面板行程（负值向上），向下拖动仅在明细列表 `scrollState.value == 0` 时消费收起；`onPostScroll` 接收列表消费后的剩余拖动（列表回滚到顶后继续收起 / 展开未完成时补足）；面板到达展开位后剩余拖动与惯性自动交给内部 `verticalScroll` 滚动明细（概要/按钮随内容滚出顶部、把手固定）；向下拖动先滚回明细顶部，到底后继续下拉才收起；`onPreFling` 在 `0 < progress < 1` 时调 `settleTarget`（125 dp/s 甩动阈值 / 50% 进度）并消费速度；展开 300 ms emphasized-decelerate、收起 250 ms standard 沿用；把手保留竖直 `draggable` 以便仅拖把手操作；`overscrollEffect = null` 关闭列表在面板边缘的过滚拉伸。
  4. **联动保持不变**：`InfoSheetScrim` 仍按 `36% × progress` 压暗；`expanded`（`progress > 0.001`）驱动 `BackHandler` 先收起（收起时并行 `scrollState.animateScrollTo(0)` 把明细滚回顶部）、`HorizontalPager.userScrollEnabled = !zoomed && !expanded`、`LocalVideoPage.active = 当前页 && !expanded && !confirmDelete`；`LaunchedEffect(expanded)` 在收起时 `scrollTo(0)`；切页 `sheetState.reset()` 收起；`LocalViewer`/`CameraViewer` 原 `detailHeight` 计算替换为 `maxSheetHeight`；`cameraInfoRows`/`localInfoRows` 行数据不变。
- 备选: (a) 保持明细在上、概要固定底部，仅柔化裁切边缘（渐变/圆角过渡）——仍是两层叠加，不符合「同一个整体」，未采用；(b) 用 `ModalBottomSheet`/`AnchoredDraggable` 两档锚点——仍需自管滚轮联动且会新增 Material3 手势/遮罩行为，与查看器全屏手势冲突，未采用；(c) 让概要/按钮固定在展开后的顶部作为 header——最终态按钮位置与习惯差异大，未采用。
- 影响: 修改 `ui/ViewerScreen.kt`（`ViewerInfoSheetState.consumeDrag`、新增 `ViewerInfoSheetMetrics`/`viewerMaxSheetHeight`、重写 `ViewerInfoSheet`、`PhotoInfoRows` 签名、删除 `InfoDetailsReveal`、两处调用点）、`ui/ViewerInfoPanelMotion.kt`（新增纯函数 `consumeDragDelta`）、`ViewerInfoPanelMotionTest.kt`（+2 项：消费行程按进度钳制、零行程/零拖动安全）；无协议/数据/权限/依赖变更。验证：`./gradlew :app:testDebugUnitTest :app:assembleDebug :app:lintDebug` 通过（107/107 JVM 测试、lint 0 errors / 14 warnings，`app-debug.apk` 65,436,592 字节、SHA-256 `9f21ac07…`）；Pixel_10 模拟器核对拖动整体位移、展开/收起吸附、嵌套滚动溢出行、返回键先收起、展开态横滑锁定、删除弹窗与把手拖动（`screenshots/119`–`123`、`logs/feedback16-info-sheet-nested-scroll.txt`）；详见 `doc/validation/validation-report.md` §4.32、证据 V36。
- 重访: 真实手机上确认整面上滑跟手感、概要/按钮与明细一体位移的观感、50%/125 dp/s 吸附、展开后连续滚动与下滑先回滚再收起的节奏；确认展开态操作按钮下方的导航栏底距（16 dp + 系统导航栏 inset）是否观感合适；小屏/横屏/大字体下的 `maxSheetHeight` 与 800 dp 上限需真机复核。

## ADR-037 查看器信息面板收起态轻量化与按进度增高的开合恢复

- 日期: 2026-12-28 · 状态: 已采纳（L2/L3 已验证；真实手机打开/关闭与拖动观感待 L4 确认；保留 ADR-036 的嵌套滑动单页交互与阈值/时长语义，取代其「常驻全高离屏位移层 + 收起态常驻组合明细」实现） · 来源: (user, 2026-12-28)「这样改了之后，点击照片打开关闭照片详情会很卡顿」
- 背景: R42（ADR-036）把概要与明细合成单一滚动态后，收起态仍始终组合 `PhotoInfoRows` 并在其叶子读取 `viewerImages`（本地预览/EXIF 到达即触发重组合与整表重测量），且 `Surface` 以内容全高（上限 800 dp）常驻并靠 `graphicsLayer.translationY` 整体下移离屏，叠一层圆角裁切 RenderNode；点击照片打开/关闭查看器时首帧组合/布局与 320 ms 共享元素过渡的每帧都要处理整块高面板与全部信息行，破坏了 R29/R33「收起态不组合明细、保持轻量收起面板」的性能约束，真机出现明显卡顿。
- 决策:
  1. **收起态恢复轻量**：`PhotoInfoRows` 及其底部导航栏占位仅在 `expanded`（`progress > 0.001`）时组合；收起态不读取行数据/`viewerImages`、不参与布局、无障碍树无隐藏明细；展开时仍由叶子内部取 `rows()`，图片升级只重组合明细区。
  2. **按进度增高的布局**：`Surface` 底部对齐、内容顶部对齐；`ViewerInfoSheetMetrics` 用 `onSizeChanged` 采集 `handleHeightPx`/`summaryHeightPx`（含底距）/`contentHeightPx`，`collapsedHeightPx = handle + summary`、`expandedHeightPx = min(handle + contentHeight, maxSheetHeight)`（`maxSheetHeight = min(窗口高 − 152.dp, 800.dp)`，下限 `min(360.dp, 窗口高 − 56.dp)`；明细未组合或尚未测出时以 `maxSheetHeight` 作为拖动行程回退，明细组合测量后收敛到真实内容高度）；`Modifier.layout` 在布局阶段读取 `state.progress` 计算 `height = collapsed + (expanded − collapsed) × progress`（只触发布局、不触发重组）；移除全高离屏 `Surface` 与 `graphicsLayer` 位移层，收起高度等于 R29 轻量收起态（把手 + 概要 + 操作区）。
  3. **保留 R42 统一交互**：拖动时顶边上移，概要/操作随顶边一起移动、明细从按钮下方同一表面连续露出；`nestedScroll` 的 `onPreScroll`/`onPostScroll` 消费面板行程、展开后交由列表滚动、下滑先回滚再收起、`onPreFling` 按 125 dp/s 或 50% 吸附；展开 300 ms emphasized-decelerate / 收起 250 ms standard；`InfoSheetScrim` 改为 `drawBehind` 在绘制阶段读取 `progress`（不再拖拽逐帧重组遮罩）；`BackHandler` 先收起并并行 `animateScrollTo(0)`、`HorizontalPager` 横滑锁定、视频暂停、切页 `reset()` 与按钮/删除弹窗不变；`overscrollEffect = null`、把手 `draggable` 保留。
- 备选: (a) 保留离屏位移层但用 `alpha` 隐藏明细组合（仍要承担全高布局/层）——未采用；(b) 等打开动画结束（≥360 ms）后再延迟组合明细——会引入定时器且首次拖动仍需按需组合，复杂且收益与懒组合相当，未采用；(c) 恢复 R29 的裁切明细盒子——会回到「两层叠加」的原始反馈，未采用。
- 影响: 修改 `ui/ViewerScreen.kt`（`ViewerInfoSheetMetrics` 改采集 handle/summary/content 高度并提供 `expandedHeightPx`/`rangePx`、`ViewerInfoSheet` 改用 `Modifier.layout` 高度动画与 `expanded` 条件组合、`InfoSheetScrim` 改 `drawBehind`）；`ViewerInfoPanelMotion` 与 JVM 测试不变（107/107）；无协议/数据/权限/依赖变更。验证：`./gradlew :app:testDebugUnitTest :app:assembleDebug :app:lintDebug` 通过（107/107 JVM 测试、lint 0 errors / 14 warnings，`app-debug.apk` 65,443,392 字节、SHA-256 `85974876…`）；Pixel_10 模拟器对比改动前基线 `0f3b990`、旧 R42 实现与本修复的打开/关闭 `gfxinfo framestats`（基准/旧实现/新实现 UI 帧中位/ p90 均在模拟器噪声内，收起态结构恢复为基线同形：不组合明细且 Surface 高度=收起高度；模拟器 RT 受 host GPU 环境影响约 14–17 ms，不具真机区分度，已如实记为 L3 局限）；交互回归（收起/拖动/展开、快甩与返回先收起、删除弹窗、小窗溢出滚动与回滚收起）通过（`logs/feedback17-info-sheet-lazy-compose-perf.txt`）；详见 `doc/validation/validation-report.md` §4.33、证据 V37。
- 重访: 真机确认点击照片打开/关闭查看器恢复顺滑、上滑/下滑面板跟手无卡顿；确认首拖瞬间组合明细与高度收敛无可感知跳动；若真机仍卡顿需用 Perfetto 抓打开/关闭 trace 区分组合/布局/GPU 层（必要时再延迟预组合明细或进一步简化收起态语义）。


## ADR-038 本地图库标题副标题间距与时间线开关排版

- 日期: 2026-12-28 · 状态: 已采纳（L2/L3 已验证；真机观感待 L4 确认） · 来源: (user, 2026-12-28)「本地照片和下面小字的间距改大点，时间线开关重新设计排版一下，目前给人感觉很紧凑」
- 背景: R40 将 5 个页签标题顶部统一到同一位置后，本地页的「本地照片」标题与下方 12 sp 副标题行盒紧贴；同时时间线开关与「时间线」标签挤在顶栏右侧 action 区，与左侧标题/副标题在同一行共处，整体显得紧凑。
- 决策:
  1. **标题与副标题间距**：`AppDimens` 新增 `TitleSubtitleGap = 4 dp`，`AppTopBar` 标题后插入 `Spacer(4 dp)`；无副标题页继续以同字号同 `maxLines` 的透明占位字符占位，使 5 个页签标题块高度与标题顶部仍完全一致。
  2. **顶栏高度补偿**：`AppDimens.TopBarHeight = 68 dp`（64 dp + 4 dp），`AppTopBar` 通过 `TopAppBar(expandedHeight = TopBarHeight)` 使用；块高增加 4 dp 同时栏高增加 4 dp，标题顶部视觉位置保持 y=162 px 不变，新增空间用于标题–副标题间距。
  3. **时间线开关独立控制条**：`LocalScreen` 顶栏 actions 不再放开关；在 `AppTopBar` 下方、网格上方增加整行控制条 `Row(fillMaxWidth, height 48 dp, toggleable(Role.Switch), padding(horizontal = PageHorizontal))`，左侧「时间线」`labelLarge` onSurface（`weight(1f)`），右侧 `Switch(checked = timeline)`，仅 `localMedia` 非空时显示；点击整行切换、无障碍合并为单个开关，保持原有 `local_timeline` 持久化与下拉刷新/双击回顶行为。
- 备选: (a) 仅在本地页加间距——否决：破坏 R40 的 5 页标题顶部对齐；且共享 `AppTopBar` 的副标题间距全局统一更一致；(b) 只加间距不增加栏高——否决：标题块变高后整体上移 2 dp，贴近状态栏；(c) 时间线开关改成顶栏图标/FilterChip——否决：用户仍称「开关」且 `Switch` 状态最直观，独立控制条沿用设置页「左标签右开关」布局；(d) 把控制条并入可滚动列表——否决：切视图控制保持固定可见，与相机页筛选行位置一致。
- 影响: 修改 `ui/Theme.kt`、`ui/Components.kt`、`ui/LocalScreen.kt`；无协议 / 数据 / 权限 / 依赖变更。验证：`./gradlew :app:testDebugUnitTest :app:lintDebug :app:assembleDebug` 通过（107/107 JVM 测试、lint 0 errors / 14 warnings、`app-debug.apk` 64,166,389 字节、SHA-256 `b84b42849846cd3454e98ea0946e0a91bf65dfa6dbc7eb2746ecf4c98c16bd11`）；Pixel_10 模拟器 L3：5 页标题顶部 y=162 px 不变、本地副标题 top 244→255 px、时间线控制条 [0,321][1080,447]（48 dp）、开关切换正常（`screenshots/124-local-timeline-row.png`、`logs/feedback18-local-timeline-row.txt`）。
- 重访: 真机确认 4 dp 间距观感、68 dp 顶栏高度与独立控制条的视觉比例；若后续给时间线控制条增加说明文案，沿用左标签右开关的 MD3 设置行布局。


## ADR-039 时间线模式双击标题回顶改为单段平滑滚动

- 日期: 2026-12-28 · 状态: 已采纳（L2/L3 已验证；真机手感待 L4 确认） · 来源: (user, 2026-12-28)「本地照片选择时间线模式时，先滑到底部，再双击顶部标题区域，会一段一段的滑动到顶部」
- 背景: R40 使用 `gridState.animateScrollToItem(0)` 回顶。Compose Foundation `LazyLayoutScrollScope.animateScrollToItem` 对长距离按 `TargetDistance = 2500 dp` / `BoundDistance = 1500 dp` 循环起 spring、依赖 `visibleLinesAverageMainAxisSize` 估算未组合行；时间线模式中全跨度日期标题行与方形照片行高度差异大（约 40 dp vs 124 dp），行高与行数估算同时偏离，产生多段起停的视觉分段。
- 决策:
  1. **精确距离计算**：新增 `ui/LocalGalleryScroll.kt` 的纯函数 `distanceToTopPx`，按本地网格真实行结构（全跨度标题独占一行；普通单元格每行最多 3 个；每行后加 `GridGap` 8 dp）累加首个可见行之前所有行高，再加 `firstVisibleItemScrollOffset`；`LocalScreen` 用 `TextMeasurer` 按 `titleSmall` + 14/6 dp 上下 padding 实测标题行高，从 `layoutInfo.visibleItemsInfo` 的可见单元格取实测高度（方形）。
  2. **单段 tween 滚动**：`animateScrollToTop` 调用 `gridState.animateScrollBy(-(distance + 2 dp), tween(durationMs, AppMotion.StandardEasing))`，一个动画覆盖全程；`durationMs = 220 + distanceDp * 0.04`，限制 260–700 ms；2 dp 过冲由顶部 clamp 吸收，避免停在离顶几像素处；若仍不在顶部则兜底 `scrollToItem(0)`。
  3. **适用范围与兜底**：时间线开/关都走新逻辑；无法取得可见单元格高度时退回 `animateScrollToItem(0)`；双击区域、下拉刷新、时间线状态不变。
- 备选: (a) 沿用 `animateScrollToItem(0)` 仅缩短每段距离——无法改变其分块与平均估算机制；(b) 直接 `scrollToItem(0)` 瞬移——失去平滑回顶观感；(c) 自定义 `LazyLayoutScrollScope.animateScrollToItem` 循环——该扩展为 internal 且仍需复制分段 spring 逻辑，不如直接按行结构精确算距离后单次 `animateScrollBy`；(d) 为标题行与照片行改用等高占位——改变视觉布局，成本更高。
- 影响: 新增 `ui/LocalGalleryScroll.kt`、`LocalGalleryScrollTest.kt`；修改 `ui/LocalScreen.kt`；无协议 / 数据 / 权限 / 依赖变更。验证：`./gradlew :app:testDebugUnitTest :app:lintDebug :app:assembleDebug` 通过（112/112 JVM 测试、lint 0 errors / 14 warnings、`app-debug.apk` 64,166,389 字节、SHA-256 `10c0b04856785c45bd65391f08084987aed2ce93528e46a37da1768413848f3b`）；Pixel_10 模拟器 L3：150 项时间线网格滑到底双击标题，连续截帧为单段连续位移，日期标题落点 top=495 px 与首次进入顶部一致（`screenshots/125-local-scroll-top-after-doubletap.png`、`logs/feedback19-local-scroll-top.txt`）。
- 重访: 真机 120 Hz 下的滚动时长/缓动手感与多日期分组（大量标题行）观感待 L4 确认；若本地网格列数或日期标题内边距调整，需同步更新 `LocalGalleryScroll` 的常量与单测。


## ADR-040 连接页引导卡文案与 Wi‑Fi 图标调整

- 日期: 2026-12-28 · 状态: 已采纳（L2/L3 已验证；真机观感待 L4 确认） · 来源: (user, 2026-12-28)「连接相机页面，三步连接相机这个文案改一下，改成WIFI无线连接，并且把手机图标改成wifi图标，下面的USB有线连接后面不要显示“（更快）”」
- 背景: 连接页引导卡第一段标题为「三步连接相机」并配手机图标，用户希望直接体现 Wi‑Fi 无线连接并改用 Wi‑Fi 图标；第二段「USB 有线连接（更快）」中的「（更快）」带主观速度对比，用户要求去掉。
- 决策:
  1. **Wi‑Fi 段标题与图标**：`GuideCard` 第一段标题「三步连接相机」→「Wi-Fi 无线连接」（沿用应用内统一 Wi‑Fi 写法与中英文间空格），左侧 34 dp 圆形主色容器内图标 `Icons.Rounded.PhoneAndroid` → `Icons.Rounded.Wifi`（19 dp 不变）。
  2. **USB 段标题**：`"USB 有线连接（更快）"` → `"USB 有线连接"`，说明段正文与三步步骤不变。
  3. **不变量**：步骤 1–3 文案、分隔线、USB-only 模式隐藏 Wi‑Fi 段与脚注、图标尺寸/容器形状、卡片内边距 `CardPadding` 均不改。
- 备选: (a) 标题照用户原文全大写「WIFI无线连接」——否决：与应用内「Wi‑Fi」写法不一致，统一为「Wi-Fi 无线连接」；(b) 仅改文字保留手机图标——否决：用户明确要求 Wi‑Fi 图标；(c) 同时删除「更快」相关说明段落中的「明显更快」——否决：用户仅要求去掉标题后的「（更快）」，说明正文未要求改动。
- 影响: 修改 `ui/ConnectScreen.kt`（导入 `Icons.Rounded.Wifi` 替代 `PhoneAndroid`、两处标题文案）；无协议 / 数据 / 权限 / 依赖变更。验证：`./gradlew :app:testDebugUnitTest :app:lintDebug :app:assembleDebug` 通过（112/112 JVM 测试、lint 0 errors / 14 warnings、`app-debug.apk` 64,166,389 字节、SHA-256 `484aa45bf062738ebf3c7cfc088c31f361136292eca81a6cd359bc1628e8cdec`）；Pixel_10 模拟器核对 uiautomator「Wi-Fi 无线连接」`[204,792][483,853]`、「USB 有线连接」`[204,1597][466,1658]` 与 Wi‑Fi 图标截图（`screenshots/126-connect-wifi-guide.png`、`logs/feedback20-connect-guide-copy.txt`）。
- 重访: 真机确认 Wi‑Fi 图标观感与文案排版；如后续补充中文以外标题，保持与全局 Wi‑Fi 写法一致。

## ADR-041 仓库更名 NikonZ、双语 README 与 Apache-2.0 许可

- 日期: 2026-12-28 · 状态: 已采纳（文档 / 元数据变更，L2 已验证） · 来源: (user, 2026-12-28)「1.把当前工作空间文件夹名称也改成NikonZ 2.生成一份完善的readme（中英文，要有截图效果），补充需要的licence（阿帕奇）和其他信息，把本地推送到我的github上的NikonZ」
- 背景: 应用显示名已在 R38/ADR-032 改为 **Z**；工作空间目录与 Gradle 根工程仍为 `NikonST`，README 为 74 KB 开发日志（R1–R46 逐轮记录），缺少面向访客的项目主页、英文说明、许可证与 GitHub 仓库信息。GitHub 上已创建空仓库 `seagazer/NikonZ`（仅含初始 `.gitignore` 提交）。
- 决策:
  1. **目录与根工程名**：工作空间目录 `NikonST` → `NikonZ`，`settings.gradle.kts` 的 `rootProject.name` → `NikonZ`；`applicationId`（`com.nikonst.app`）、包名、`Pictures/NikonST/` 图库目录、日志 tag `NikonSt` 与应用显示名 `Z` 均保持不变（升级兼容边界同 ADR-032）。
  2. **首页 README**：重写 `README.md` 为中文项目主页，新增 `README.en.md` 英文版：项目简介、最新界面截图（`doc/readme/`，由当前 APK + mock 相机在 Pixel_10 模拟器重拍并压缩到 900 px 高）、功能亮点、构建与安装、Wi‑Fi / USB / 遥控 / 模拟相机使用步骤、兼容性与验证状态、协议要点、项目结构、文档索引、FAQ、致谢声明与许可证；原开发日志完整归档为 `README.dev-log.md`（保留 R1–R46 与原有链接），并在文首加归档说明。
  3. **许可证与其他信息**：新增根目录 `LICENSE`（Apache License 2.0，Copyright 2026 seagazer）与 `NOTICE`（独立第三方非官方声明、参考来源、Unsplash 样本与商标说明）；README 增加 shields.io 徽章、截图展示网格、贡献 / 联系方式与许可证段落；新增 `doc/readme/icon.png`（由 `ic_launcher` 矢量参数渲染）与 `doc/readme/icon.svg`。
  4. **GitHub 推送**：保留原 `origin`（Gitee），新增 `github` remote 指向 `https://github.com/seagazer/NikonZ.git`；合并远程初始 `.gitignore` 提交（并集整合本地忽略项）后推送 `main`，上游设为 `github/main`，不使用 force push。
- 备选: (a) 只替换 README 标题不重写内容——否决：「完善的 readme」需要面向用户的双语项目主页；(b) 直接覆盖旧 README 丢弃开发日志——否决：R1–R46 验证与决策上下文有溯源价值，归档保留；(c) 重命名包名 / 图库目录为 NikonZ——否决：会导致覆盖安装后丢失已下载照片、配对与既有配置（沿用 ADR-032 兼容边界）；(d) 直接 force push 覆盖 GitHub 初始提交——否决：保留远程初始提交并合并 `.gitignore` 更安全。
- 影响: 工作空间目录改名；`settings.gradle.kts`（`rootProject.name`）；新增 `README.md`、`README.en.md`、`LICENSE`、`NOTICE`、`doc/readme/`（图标与 10 张压缩截图）；`README.md` → `README.dev-log.md` 归档；合并 `.gitignore`；无应用代码 / 协议 / 数据 / 权限 / 依赖变更。验证：README 图片与文档链接存在性检查、`./gradlew :app:testDebugUnitTest`（112/112）、GitHub 推送后 API 核对仓库内容。
- 重访: 后续发布 GitHub Release 时补充预编译 APK 与变更日志；如需正式商标 / 商用，再评估名称检索。
