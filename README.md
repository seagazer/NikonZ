# Z

> 为「相机开启 Wi‑Fi 连接（显示 SSID/密码）→ 手机连接相机 Wi‑Fi → 打开 App 预览相机照片 → 勾选下载原图」重做的尼康无线快传 Android App。原生 Kotlin + Jetpack Compose，Material 3 设计，PTP/IP 与 PTP/USB 直连，无云端、无登录、无第三方 SDK。
>
> **2026-12-22 新增 USB 有线连接方式**：用支持数据传输的 USB‑C 数据线直连相机与手机（Android USB Host），走 PIMA 15740 PTP/USB 容器协议；Z6II 等 Wi‑Fi 上限低（实测 ~2 MB/s）的老机型可通过 USB 突破无线瓶颈，相册、查看器、下载/暂停/取消、本地图库等全部模块与 Wi‑Fi 完全一致（调研见 [`doc/context/nikon-usb-research.md`](doc/context/nikon-usb-research.md)）。
>
> **2026-12-22 新增「遥控」控制模块**：底部第 3 个页签支持实时取景（~8–10 fps）、点击取景移动对焦点并自动对焦（点击按实际显示图像区域归一化、对焦框优先跟随相机帧头回显的真实 AF 区域）、对焦按钮、遥控快门（可选自动对焦与 2/5/10 s 自拍）、录像启停（best-effort）以及拍摄模式/快门速度/光圈/ISO/曝光补偿/白平衡的 **Lumia 相机风格水平拨盘**（顶部 6 个参数旋钮 + 大号弧形刻度拨盘：横向拖动旋转吸附、点刻度跳档、停止后单次写入、失败回弹；Wi‑Fi 与 USB 共用；SnapBridge 遥控能力调研与协议依据见 [`doc/context/snapbridge-control-research.md`](doc/context/snapbridge-control-research.md)）。**真实 Z6II 的遥控行为待 L4 真机验证**。
>
> **2026-12-22 反馈第 8 轮优化（R25/ADR-019）**：连接页 USB 已连接时不再显示 Wi‑Fi 相关文案；「搜索相机 / USB 连接相机 / 上次连接」三项统一 54 dp 高度与 `titleMedium` 字号；相机相册中已下载照片保留灰黑遮罩但隐藏勾选圈、长按不选中、「全选」跳过，本地删除后可重新下载；拍摄参数改为 Nokia Lumia 专业拍摄风格的水平拨盘；本地/相机查看器去掉「左右滑动切换」提示；本地视频支持 App 内预览播放（播放/暂停/进度/时间/重播）。

> **2026-12-24 反馈第 9 轮优化（R26/ADR-020）**：打开 App 不再自动扫描/连接（点「搜索相机」/「上次连接」/USB 卡片才连接）；全应用统一设计规范（`Theme.kt` 集中 `AppDimens`/`AppShapes`/`AppOverlays`/`AppMotion` 与完整 Typography，共享 `AppTopBar`/`SectionTitle`，全页签 22 sp 标题 + 12 sp 副标题、标准按钮 48 dp、快捷入口 54 dp、弹层标题统一）；本地照片网格缩略图按源文件 EXIF 方向解码并以 `ContentScale.Crop` 铺满格子（不再留黑边）；本地照片点开大图加入共享元素放大/收回动效；按 MD3 规范补充页签 Shared Axis X、状态卡 Fade Through、列表 `animateItem`、选择圈/遮罩/徽标、双击缩放、遥控旋钮/倒计时等交互动效；照片信息移除机身/镜头序列号；照片预览页右上角新增半透明 RGB 直方图面板（见下方功能亮点与设计 §6.3）。

> **2026-12-24 缺陷修复（R28/ADR-022）**：本地照片共享元素动画仅当前照片参与（`HorizontalPager` 邻页不再与网格邻格同 key 匹配，修复周边照片一起飞入/飞出），返回动效改为 `RemeasureToBounds` + 两侧 `Image(ContentScale.Crop)` 完整照片逐帧重测量（打开平滑展开、返回平滑收回，无中心放大裁切/留白）。
>
> **2026-12-24 反馈增量（R27/ADR-021）**：本地视频播放进度条由 200 ms 轮询阶跃改为 **16 ms 锚点时钟外推 + 250 ms 实际位置校准**（偏差 ≤8 ms/次修正不跳变，seek/恢复即时重锚），滑块改为 **12 dp 主色圆点 + 3 dp 细轨道**（拖动时圆点放大 1.35×），播放按钮缩为 36 dp、时间标签等宽数字；修复结束态点按轨道后按钮仍显示「重新播放」的问题。
>
> **2026-12-24 交互优化（R29/ADR-023）**：查看器底部概要面板支持**上滑拉出详细信息**——相机/本地查看器移除顶栏右上角信息按钮，底部面板顶部增加居中拖拽把手，在把手或概要信息/操作区上向上拖动即可随手指拉出「照片信息」完整明细（概要区与操作区固定在底部；松手按 50% 进度或 125 dp/s 甩动吸附，展开 300 ms emphasized-decelerate / 收起 250 ms standard；明细超出可上下滚动；展开时 36% 遮罩、返回键先收起、禁止横滑切图并暂停视频）。
>
> **2026-12-25 反馈增量（R30/ADR-024）**：检测到 USB 相机（`usbCameras` 非空）时连接页进入 USB-only 模式——副标题只留 USB 文案、Wi‑Fi 三步引导隐藏、「搜索相机」与「上次连接」禁用置灰（USB 连接按钮/相机卡片保持可用），并取消/拦截 Wi‑Fi 扫描与空态「去连接相机」的扫描触发；拔出 USB 后自动恢复，不自动扫描。
>
> **2026-12-25 反馈第 11 轮（R31/ADR-025）**：① 相机/本地列表打开查看器再返回**保持滚动位置**（`LazyGridState` 提升到根组合，不再滑回顶部）；② 遥控调参时**对焦/快门不再闪一下**（调参写入与对焦/拍摄/录像以 `opLock` 排队，按钮保持原色可用）；③ **按拍摄模式锁定不可调参数**——A 档锁快门、S 档锁光圈、P/AUTO 锁快门+光圈（M 档全开），锁定项显示锁标与「A 档自动控制」等原因且不可拖动，客户端写入前直接拦截，避免反复报 `0x200F`，切模式后整组重读即时解锁；④ 相机/本地网格间距与圆角调大（12 dp 边距 / 8 dp 间隙 / 14 dp 圆角）并新增**右侧自动隐藏滚动条**（滚动淡入、停止约 1 s 后淡出）。

> **2026-12-25 性能优化（R32/ADR-026）**：修复页面上下滑动明显卡顿（尤其图库列表）。根因：本地网格逐格套 `Modifier.sharedBounds`（每帧各自录制 GraphicsLayer）与逐格 `Crossfade` 常驻图形层、列表 `animateItem` 默认在滚动时对每个进入/离开视口的项做淡入淡出、缩略图 map 每次更新导致整屏重组合、根组合随传输 80 ms/取景 10 fps tick 重组合、缩略图解码/相机取图队列不可取消、本地解码重复 provider 读取、关闭查看器不释放基础位图、本地已下载判定/日期格式化在主线程 O(N×M)、视频进度每 16 ms 重组合整页等。优化：仅本地查看器过渡期间当前格启用共享边界；`FadeInThumbnail` 直接 `drawImage(alpha)`（不建层）；列表仅保留 placement 弹簧；格子/查看器按 key `derivedStateOf`、根状态与遥控取景帧拆到小组合/独立流；缩略图请求在 `LaunchedEffect` 内 suspend 可取消（已开始解码/网络 `NonCancellable` 完成并缓存）；本地 JPEG 单流预计算 sample/RAW 直读 512 KB、相机缩略图方向先取并缓存且磁盘 IO 下移；LRU（相机 16 MB/本地 24 MB）与 UI map 同步、关闭查看器 450 ms 释放位图、HD 余量 `max(16 MB, maxHeap/8)`；`LocalCopyMatcher` 索引与 `refreshLocal` 串行、本地列表按有效日期排序防重复 key、`DateLabeler`/ThreadLocal 格式化；`decodeLiveFrame` 去掉二次缩放拷贝、`extractJpeg` 零拷贝、视频进度局部重组合、直方图按行 `getPixels`；并修复相机查看器动作区在 `AnimatedContent` 中多子节点重叠。Pixel_10（host GPU Metal）271 文件冷启动快滑 A/B：legacy janky 86.3–89.2% → 12.5–26.3%，总帧中位 24.2–24.4 → 17.0–17.3 ms，UI 5.4 → 3.4 ms，RenderThread 11.4–12.0 → 0.9 ms，PSS 231.7 → 160.0–183.8 MB，Native Heap 98.1 → 52.0–61.3 MB（截图 101–104、`logs/perf-r32-*`）。**真机手感待 L4**。
> **2026-12-25 反馈第 12 轮优化（R33/ADR-027）**：修复「刚打开 App 立即在连接页上下滑动卡顿」与「本地图片点开大图时共享元素动画卡顿一下」。① 启动期：移除 `androidx.emoji2.text.EmojiCompatInitializer`（首帧后 ~71 ms 后台字体查询/元数据构建，minSdk 29 使用系统 emoji 字体），本地图库刷新改为进入本地/相机页签、新建连接或传输完成时按需触发，`Application.onCreate` 的 `pending` 目录创建/旧 `.part` 清理、缩略图目录 `mkdirs`、USB 初始枚举全部移出主线程。② 查看器打开过渡：`LocalViewer`/`CameraViewer` 去掉 `BoxWithConstraints` 子组合（`LocalWindowInfo.containerSize` 取窗口高度），分页器不再预组合邻页，信息面板行仅在展开时读取图片状态，直方图下沉为叶子并按同图保留旧曲线直到新值就绪；本地 JPEG 改用 `ImageDecoder` 直接解码到目标长边 ≤1920 px（单次解码应用 EXIF 方向，省去 24 MB 中间位图/缩放/旋转拷贝）；本地打开时主预览解码立即在 IO 执行、结果在 320 ms 共享边界过渡结束（门控 360 ms，按系统动画时长缩放）后才回写，邻页预览与 HD 升级延后 700 ms，真实滑页/重试/关闭立即解除；查看器切换的退出页淡出后在 360 ms 前保持透明，避免网格在共享变形中段被销毁；`localSharedCellId` 改为按格 `derivedStateOf`，点击/翻页只重组合相关两格。Pixel_10（host GPU Metal，`animator_duration_scale=1.0`，1 张本地照片）A/B：查看器打开帧 UI p90 15.3→4.9 ms、max 54.6→25.0 ms、UI>6 ms 帧 23→12、janky(>1.5×vsync) 27.7%→20.0%；冷启动 `am start -W` 521–604→504–545 ms，启动 trace 中 EmojiCompat ~70.9 ms 后台初始化消失（`logs/perf-r33-*`）。**真实手机 120 Hz 首滑手感与真实 24 MP 照片过渡观感待 L4**。
> **2026-12-25 反馈增量（R34/ADR-028）**：所有图片组件改为直角以去掉逐格/逐帧圆角裁剪开销——本地/相机网格单元格、传输列表缩略图移除 `Modifier.clip(AppShapes.cell)`，遥控实时取景 `Surface` 改 `RectangleShape`；查看器图片本身无圆角，本地共享元素变形随网格格去 clip 全程直角；直方图浮层、徽标、按钮、卡片、底部面板等非图片组件保持原圆角（`AppShapes.cell` 仅保留给直方图浮层）。Pixel_10 截图核对本地网格/本地查看器/相机相册/遥控取景均为直角且无回归；105/105 测试、lint 0 errors / 14 warnings、`app-debug.apk` 64,117,633 字节（SHA-256 `ad85e11f…`）。
> **2026-12-25 应用图标重设计（R35/ADR-029）**：图标重做为**纯黑底 + 居中淡尼康黄径向光晕 + 唯一前景白色单线 Z**（无对焦框、无描边），不复刻尼康双斜线 Z 标志与黄黑底色。背景层为纯黑 `#070805` + 3 段径向渐变光晕（`#D0A71C → #6E580E → #070805`，r=48），前景层为白色单线 Z 描边（视觉宽约 45 / 高约 33，安全区内），单色层仅保留 Z 路径供主题图标着色；Pixel_10 应用抽屉截图核对新图标（`doc/validation/screenshots/103-launcher-new-icon.png`），最终预览 `102-icon-redesign-final-preview.png`、原创探索 `100-icon-redesign-original-options.png`；`app-debug.apk` 64,117,245 字节（SHA-256 `c17091bf…`），105/105 测试、lint 0 errors / 14 warnings。
> **2026-12-25 应用更名（R36/ADR-030）**：应用显示名由 **NikonSpeed** 改为 **ZSpeed**（去掉 "Nikon" 字眼，保留 Z 系列 + Speed 快传含义）：`app_name`、设置「关于」标题、默认 PTP/IP 主机名（`ZSpeed-<型号>`）、连接引导第 3 步（Wi‑Fi / USB 两处）与 USB 授权失败提示同步更新；关于页免责声明保留「与尼康公司无关；SnapBridge 是尼康公司的商标」。包名 `com.nikonst.app`、图库目录 `Pictures/NikonST/`、日志 tag `NikonSt` 保持不变。Pixel_10 应用抽屉显示 **ZSpeed** 与新图标（`doc/validation/screenshots/104-launcher-zspeed.png`）、连接页引导与设置关于页核对（`105` / `106`）；`app-debug.apk` 64,117,241 字节（SHA-256 `b0856cc5…`），105/105 测试、lint 0 errors / 14 warnings。

> **2026-12-28 反馈增量（R37/R38 / ADR-031、ADR-032）**：① 本地图库顶栏新增「时间线」开关（`Switch`，默认开启并持久化到 `local_timeline`）——开启保持按日期标题分块的 3 列网格，关闭则去掉日期标题、全部照片连续 3 列网格显示；② 应用名由 **ZSpeed** 改为 **Z**：`app_name`、设置关于标题、默认 PTP/IP 主机名（`Z-<型号>`）、Wi‑Fi/USB 连接引导第 3 步与 USB 授权失败提示同步改为 Z；包名 `com.nikonst.app`、图库目录 `Pictures/NikonST/`、日志 tag `NikonSt` 与免责声明不变。Pixel_10 模拟器核对开关开/关与持久化、连接引导与设置关于页（`doc/validation/screenshots/107`–`110`）；`app-debug.apk` 65,380,416 字节（SHA-256 `3d786968…`），105/105 测试、lint 0 errors / 14 warnings。
>
> **2026-12-28 未连接相机提示统一（R39/ADR-033）**：相机相册与遥控未连接空态统一为「通过 Wi‑Fi 或 USB 数据线连接相机后，…」（标题「尚未连接相机」、按钮「去连接相机」一致），消除相机页只提 Wi‑Fi、遥控页提 Wi‑Fi/USB 的不一致；Wi‑Fi 扫描无网络/未发现相机状态与 USB 未检测到设备/未授权提示补充「或改用 USB 数据线连接相机」/「或改用 Wi‑Fi 连接」；本地/传输空态保持页面用途说明 + 「去连接相机」入口。Pixel_10 模拟器核对未连接态（`doc/validation/screenshots/111`–`112`）；`app-debug.apk` 65,423,468 字节（SHA-256 `45f3738e…`），105/105 测试、lint 0 errors / 14 warnings。
>
> **2026-12-28 本地图库下拉刷新/双击回顶与全局页头统一（R40/ADR-034）**：本地照片顶栏移除刷新按钮，改为 MD3 下拉刷新（`PullToRefreshBox`，空态也可下拉；手动刷新指示最短 400 ms），双击「本地照片」标题/副标题区域平滑滑回顶部（双击区域经用户确认选顶部标题栏，不含时间线开关）；连接页改用共享 `AppTopBar`，`AppTopBar` 无副标题时以透明占位字符恒定保留副标题行，使连接/相机/遥控/传输/本地 5 个页签及空态/有数据状态标题顶部完全一致；同步统一空态主按钮与遥控取景按钮 48 dp、筛选 Chip 行水平边距 16 dp、滚动内容 16/4/24 dp 边距令牌、连接页扫描进度条默认轨道与相机已下载遮罩令牌。Pixel_10 模拟器核对 5 页标题 bounds、下拉刷新 274↔273 数据闭环/空态恢复与双击回顶（`doc/validation/screenshots/113`–`115`、`logs/feedback15-pull-refresh-and-header-bounds.txt`）；`app-debug.apk` 65,422,424 字节（SHA-256 `4c154ebd…`），105/105 测试、lint 0 errors / 14 warnings。
>
> **2026-12-28 连接页副标题移除与设置弹层固定高度（R41/ADR-035）**：连接页删除标题下「Wi‑Fi 无线直连 · USB 高速传输 · 原图快传 · 断点续传」/ USB-only 小字；设置底部弹层内容列改为固定 `fillMaxHeight(0.9f)` 并内部滚动，保留顶部约 10% 屏高边距，修复向上滑动（小米真机上自动出现）时弹层顶部慢慢上移并撑满全屏的问题，下滑关闭/遮罩/返回键仍可用；Pixel_10 默认与 1200×2670@480 模拟器核对（`doc/validation/screenshots/116`–`118`）；`app-debug.apk` 65,405,828 字节（SHA-256 `9f056884…`），105/105 测试、lint 0 errors / 14 warnings。


> 应用显示名现为 **Z**（NikonST → NikonSpeed → ZSpeed → Z，2026-12-28 R38/ADR-032 更名）；包名保持 `com.nikonst.app`、系统图库目录保持 `Pictures/NikonST/`、诊断日志 tag 保持 `NikonSt`，以免升级后丢失已下载照片与既有配置。

![连接引导](doc/validation/screenshots/01-connect-guide.png)

## 功能亮点

- **相机 Wi‑Fi 直连（主路径）**：相机进入「连接至智能设备 → Wi‑Fi 连接 → 建立 Wi‑Fi 连接」并显示 SSID/密码；手机在系统 WLAN 设置中连接该相机 Wi‑Fi 后打开 Z（**打开 App 不自动扫描**），点击「搜索相机」后直接向相机 Wi‑Fi 网关（常见 `192.168.1.1:15740`）发起真实 PTP/IP 握手（**不再先做 TCP 扫描探测**，避免占用尼康机身唯一的 PTP/IP 客户端槽位；命令/事件 socket 优先由相机 Wi‑Fi `Network.getSocketFactory()` 创建，避免无互联网时误走蜂窝），仅网关无 PTP 服务时回退 mDNS `_ptp._tcp.` / `_nikon._tcp.` 与绑定源地址的子网扫描。相机 AP 模式下走**标准 PTP 对象模式**，无需主机配对即可浏览下载。连接页不展示 IP/端口与 USB VID:PID 等工程信息（仅发现卡来源标签、已连接访问模式、USB 相机名称；地址只写入调试日志）；USB 已连接时副标题/提示不再提 Wi‑Fi，三项快捷入口 54 dp 高度与字号统一。
- **USB 有线连接（新增，更快）**：连接页点「USB 连接相机」或检测到的「USB 相机」卡片 → 系统弹窗授权 → 通过 Android USB Host + `UsbDeviceConnection.bulkTransfer`（16 KB 分块）走 PIMA 15740 PTP/USB（12 字节小端容器：Command/Data/Response；`OpenSession` txid 0；无 `InitCommand`/事件通道/主机配对）。按尼康 VID `0x04B0` 优先、Still Image 类（0x06/子类 1/协议 1）识别设备（尼康设备仅回退 class 6/vendor-specific 批量接口，排除 mass storage 等）；Z6II 等 USB 上不提供 `0x9805` 时自动回退 `0x1008` 逐条列表（批量可用则直接用 `0x9805`），缩略图 `0x90C4`→`0x100A`→`0x9530`，下载 `0x101B` 8 MB 分块（失败回退 `0x9431`→`0x1009`），其余快预览/全分辨率/完整 EXIF/断点续传/暂停取消/批次汇总/本地图库与 Wi‑Fi 完全一致；拔出数据线（`ACTION_USB_DEVICE_DETACHED`）立即给出 USB 断开提示（传输 I/O 中断仍自动重连）；USB 端点不写入「上次连接」，`cameraKey` 由 VID/PID+序列号（不可得时相机显示名）派生；系统授权 60 秒未响应或设备拔出自动结束挂起状态。**真机 USB 吞吐待 L4 实测（预期数十 MB/s）**。
- **兼容「连接到计算机 / 连接到 PC」STA 模式**：手机热点或同一局域网下，支持尼康直读指令（`0x9434` 一次全卡大小/拍摄时间、`0x9421`、`0x9431` 分段下载、`0x9530` 机身预览）以及主机配对（`0x952B`/`0x935A`，兼容 4 位数字配对码与相机端确认两种形态；GUID 持久化）。
- **传输快与速度边界**：单事务流式写盘；初始 8 MB 分段（标准模式 `0x101B` 与直读 `0x9431` 相同）；元数据尽量 1 次往返（`0x9805` 批量属性 / `0x9434`）；传输期间缩略图/预览/高清查看器加载让路、屏幕常亮并持有 Wi‑Fi 低延迟锁（`WIFI_MODE_FULL_LOW_LATENCY`，USB 传输不持有）。**实测 Z6II 机身热点为 2412 MHz / 54 Mbps，0x101B 8 MB 分块约 1.8–2.1 MB/s（与 SnapBridge 同级，受机身 2.4 GHz 硬件上限约束）**；如需更快，可改用 **USB 有线连接**（新增）或让相机走「连接到计算机 / 连接到 PC」接入手机 5 GHz 热点（兼容路径，App 内有提示）。
- **传输稳与可控**：分块失败自动降级 8→4→2→1→0.5 MB；相机忙退避；链路异常保留已写字节、自动重连（同 GUID）并从 `.part` 当前偏移续传（标准模式 `0x101B` → `0x9431` → `0x1009` 回退）；协议错乱回滚本块再试；**暂停**保留 `.part` 可点击继续恢复，**取消**直接移除任务并删除已下载的 `.part` 释放空间（失败任务也可重试续传或清理）；`.part` 文件名含相机 key + 句柄 + 大小，避免跨相机误续传。传输页顶部汇总只统计**本次传输批次**的数量与进度，不累加历史任务。
- **相册、方向与查看器**：3 列日期分组网格（全部/照片/RAW/视频筛选、多选/全选）；**已下载项叠加半透明灰黑遮罩**并保留勾标，**已下载项屏蔽下载勾选**（隐藏选择圈、长按无动作、「全选」跳过，本地删除后恢复可勾选并重新下载）；缩略图方向取原图 EXIF（Z6II 机身 640px 大缩略图无 EXIF，App 读原图 32 KB 头解析 Orientation 并缓存到 `.ori`），竖拍照片正确旋转；**全屏查看器**支持左右滑动切换上一张/下一张（无箭头按钮）、双指 1–5× 缩放、双击 2.5×/复位、放大后平移。**快速清晰预览（不再转圈等整图）**：相机 JPEG 只读 256 KB 头解析 MPF 后按区间取机内 1620×1080 内嵌预览（约 0.7 MB，Z6II 约 0.4 s）；RAW 用 512 KB 预览头取 1620×1080 内嵌预览（旧 256 KB 头看不到 ~289 KB 处的 SubIFD，只拿到 640×424 导致模糊）；已下载项优先本地原图；随后当前页在后台以 1 MB 分块拉完整原图（滑动可在分块间即时取消，底部仅小胶囊提示进度、不遮暗画面；RAW 取 6048×4024 全尺寸内嵌 JPEG 约 3 MB），失败保留清晰预览。基础图解码 ≤1920 px（R33 起，原 2560）并按 EXIF 方向旋转；本地原图 R33 起用 `ImageDecoder` 直接解码到目标尺寸（无中间位图/缩放/旋转拷贝），打开时清晰图在 320 ms 共享边界过渡结束后才回写；**全分辨率位图**在堆预算内解码（Z6II 6048×4024），放大超过基础位图分辨率时自动启用，内存不足自动退回。底部概要面板上滑拉出的「照片信息」显示**完整 EXIF**（R29 起移除顶部右上角信息按钮，改为在底部概要信息/把手上向上滑动拉出明细，明细可滚动、返回键先收起）：文件名、类型、大小、分辨率（附 MP）、拍摄时间（含秒与时区）、相机/厂商、镜头、快门、光圈、ISO、曝光补偿、曝光程序、测光模式、闪光灯、白平衡、焦距、等效焦距、色彩空间、固件/软件、GPS（如有）、状态或位置。**R26**：相机/本地查看器的照片页右上角（顶栏下方）显示 112×60 dp 圆角半透明 RGB 直方图面板（96×96 采样、64 档、极值截断归一化、Screen 混合，视频页不显示）；「照片信息」弹层不再展示机身序列号与镜头序列号；双击缩放改为 250 ms 标准缓动动画。
- **遥控控制（新增，R23/ADR-017，R24/ADR-018 修正，R25/ADR-019 拨盘）**：「遥控」页签进入且已连接时自动开启实时取景（`0x9201` → 循环 `0x9203`，Nikon 帧头 + JPEG 取 SOI..EOI 解码；固定 3:2 取景框不跳动），离开/断开自动 `0x9202` 停止；点击取景先按 `ContentScale.Fit` 实际显示图像区域归一化（黑边点击忽略），再按帧头 display/JPEG 居中/whole 域换算 → `0x9205 ChangeAfArea` → 约 150 ms → `0x90C1 AfDrive`；帧头 AF 区块（43–46 与 48 起 4×u16 区域，v1/v2、角色优先级、whole→display 域换算）解析出相机真实活动 AF 区域并作为对焦框**优先**显示（跟随相机吸附/主体检测落点），无回显时回退点击点 44 dp 框；「对焦」按钮单独 `0x90C1`；快门默认先 `0x90C1` 等约 1.2 s 再 `0x9207 InitiateCaptureRecInMedia(0xFFFFFFFF, 0)`（`0x2006` 回退单参、`0x2005` 回退 `0x100E(0,0)`，忙重试），支持「快门自动对焦」开关与「自拍 关/2/5/10 s」客户端倒计时；成功后 Snackbar「已拍摄」，离开页签自动刷新相机相册；录像 best-effort（`0x9435(1)+0x920A` / `0x920B+0x9435(0)`，失败提示部分机型需切视频模式）；「拍摄参数」卡片经 `0x1014 GetDevicePropDesc` 读取相机实际支持的拍摄模式 `0x500E`、快门速度 `0x500D`+`0xD100`（双源下发 + 回读确认，1/125、1/800 等档位换算）、光圈 `0x5007`、ISO `0x500F`、曝光补偿 `0x5010`、白平衡 `0x5005`，**R25 起改为 Lumia 风格水平拨盘**：顶部一排 6 个圆形参数旋钮（图标 + 紧凑当前值 + 名称，选中主色高亮，只读带锁标，写入中显示进度，点选切换参数）+ 下方大号弧形刻度盘（当前档居中长刻度高亮、相邻/远处刻度渐隐、固定暖金指针、居中大号读数；横向拖动旋转并弹簧吸附、点刻度直接跳档；仅吸附到与相机当前值不同才经 `0x1016` data-out 写入——PTP/IP：OperationRequest DataPhase=Out + StartData/Data/EndData；PTP/USB：Command + Data 容器；写入期间禁用并显示「写入中…」，失败由整组重读回弹）；只读项加锁标「只读」不可拖动，只显示相机返回的属性，每次设置后整组重读；传输进行中不自动开启取景（提示先暂停/等待）；实时取景/录制期间保持屏幕常亮并持有 Wi‑Fi 低延迟锁（USB 不持锁）。**仅验证到模拟器 + 模拟相机（L3），真实 Z6II 遥控待 L4（P8/B7）**。
- **MD3 界面**：亮/暗双主题 + 设置内主题切换（跟随系统/浅色/深色，持久化）、单一暖金强调色、系统字体；R26 起集中设计令牌（`AppDimens`/`AppShapes`/`AppOverlays`/`AppMotion`/完整 Typography）与共享 `AppTopBar`/`SectionTitle`：所有页签标题 `titleLarge` 22 sp + `bodySmall` 副标题、标准按钮 48 dp + 18 dp 图标、快捷入口 54 dp + 20 dp 图标、弹层标题统一 `titleLarge`、图片网格直角（R34，原 12/14 dp 圆角）/8 dp 间隙/12 dp 边距、覆盖层透明色与录制红统一，并按 MD3 规范加入交互动效（页签 Shared Axis X、查看器开合淡入淡出 + 本地照片共享元素 Container Transform、连接状态卡 Fade Through、选择圈/遮罩/徽标/刷新/缩略图 Crossfade、筛选与任务列表 `animateItem`、查看器操作区淡入淡出、双击缩放 250 ms 动画、遥控参数切换/旋钮/倒计时动画、直方图淡入缩放；详见设计 §6.3）；连接 / 相机 / 遥控 / 传输 / 本地 五个页签（**图标互不相同**：连接=无线热点 `WifiTethering`、相机=相机机身 `PhotoCamera`、遥控=遥控器 `SettingsRemote`、传输=上下箭头 `SwapVert`、本地=图库叠片 `PhotoLibrary`）+ 全屏查看器 + 配对对话框 + 设置 ModalBottomSheet + 系统返回键语义。
- **精简设置（MD3）**：仅保留「外观」（主题分段按钮）、「存储」（下载文件路径 `内部存储/Pictures/NikonST`、缩略图缓存管理）、「关于」（Z 版本、开发者 seagazer、主页 github.com/seagazer、联系方式 lifeflowon@gmail.com、说明/免责声明）；移除不可改的本机名称、配对身份 GUID、连接方式、传输策略等说明项。
- **自适应图标**：背景（纯黑 `#070805` + 半径 48 的尼康黄径向渐变光晕 `#D0A71C → #6E580E → #070805`）、前景（唯一前景：白色单线原创 Z 描边，无描边 / 无对焦框，居中于安全区）、单色层（同一 Z 路径纯白，供 Material You 主题图标着色）三层；不复刻尼康双斜线 Z 标志与黄黑底色（R35/ADR-029）。
- **本地图库**：下载完成自动保存到系统图库 `Pictures/NikonST/`，应用内按日期浏览、查看、用系统应用打开、分享、删除；**R37 起本地页顶栏提供「时间线」开关**（默认开启，持久化）：开启保持按日期标题分块的 3 列网格，关闭则按连续列表（无日期标题）显示；**本地视频支持 App 内预览播放**（系统 `VideoView`，自动播放 + 播放/暂停/进度拖动/当前与总时长/中央重播/滑离页面自动暂停；失败可仍用「打开」交系统应用；**R27**：进度条 16 ms 锚点时钟外推平滑移动 + 250 ms 实际位置校准，12 dp 圆点滑块/3 dp 细轨道/36 dp 播放按钮/等宽时间标签，拖动时圆点放大 1.35×）；**本地查看器直接解码原文件**（修复边界探测 bug 后不再回退系统 ~160 px 缩略图）：JPEG 流式解码 1920 基础图（R33，原 2560）+ 堆预算内全分辨率位图放大，RAW 用 512 KB 头解析内嵌 6048×4024 预览并同样支持全分辨率放大；「照片信息」展示与相机端一致的完整 EXIF（R29 起由底部概要面板上滑展开）。**R26**：本地缩略图由源文件按 EXIF 方向采样解码（RAW 取内嵌 JPEG 预览，视频/失败回退 MediaStore）保持真实宽高比，网格以 `ContentScale.Crop` 铺满方形格子（修复部分设备缩略图黑边）；点开本地照片有共享元素放大动效（网格单元格→查看器实际图片矩形，关闭反向收回；**R28**：仅当前照片参与、邻页不连带，`RemeasureToBounds` 保证打开/返回画面裁切连续）。

| 相机相册（标准 PTP） | 查看器 | 传输中 | 本地（NEF 预览） |
|---|---|---|---|
| ![相册](doc/validation/screenshots/02-camera-gallery.png) | ![查看器](doc/validation/screenshots/03-camera-viewer.png) | ![传输](doc/validation/screenshots/05-transfer-progress.png) | ![本地](doc/validation/screenshots/09-local-nef-viewer.png) |

更多截图见 [`doc/validation/screenshots/`](doc/validation/screenshots/)（含兼容 STA 路径的 4 位配对码弹窗与直读进度截图；反馈 6 的页签图标、快预览、后台原图、全分辨率放大、完整 EXIF 与本地高清见 `27`–`37`；反馈第 9 轮的启动不自动扫描、本地网格铺满、共享元素中间帧、直方图、照片信息无序列号、深色主题统一 UI 见 `68`–`77`；反馈增量的精简视频进度条与拖动放大滑块见 `78`–`79`；共享元素修复后的打开/返回/滑动返回慢放帧见 `80`–`82`；查看器底部概要面板上滑展开详细信息的收起/半程拖动/本地展开/相机 EXIF 展开与滚动/视频展开见 `83`–`88`）。

## 构建与安装

环境：JDK 17、Android SDK Platform 36（36.1）、Gradle 9.4.1（wrapper 已包含；首次会使用/下载对应发行版）。minSdk 29（Android 10），target/compileSdk 36。

```bash
./gradlew :app:assembleDebug
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

运行单元/集成测试（105 项，纯 JVM，无需模拟器）：

```bash
./gradlew :app:testDebugUnitTest
```

> Debug APK 约 60 MB（含 material-icons-extended）。Release 未配置签名/混淆。

## 使用步骤（相机 Wi‑Fi 主流程）

1. **相机开启 Wi‑Fi 连接**：相机菜单 → **连接至智能设备** → **Wi‑Fi 连接** → **建立 Wi‑Fi 连接**（与智能设备建立 Wi‑Fi 连接）。相机屏幕会显示 SSID 与密码。
2. **手机连接相机 Wi‑Fi**：打开手机 设置 → WLAN/Wi‑Fi，选择相机显示的 SSID 并输入密码。若系统提示「无互联网连接 / 无法访问互联网」，请选择**保持连接**，不要切回移动数据（App 的探测与 PTP/IP socket 会绑定 Wi‑Fi 源地址，但系统自动切换仍可能影响连接）。
3. **打开 Z 并点击「搜索相机」**：App 打开后**不会自动扫描**；点击「搜索相机」后直接向相机 Wi‑Fi 网关（常见 `192.168.1.1:15740`）发起 PTP/IP 握手并连接（也可点「上次连接」快速连接；USB 方式则点「USB 连接相机」）。
4. **预览与下载**：点缩略图看大图（可缩放、左右切换）；点右上角圆圈或长按多选，或点「全选」；底部「下载 (N)」进入传输页查看本次传输数量/进度/速度；传输中可「暂停 / 继续」或「取消并清理」（取消会删除已下载的临时部分）；完成后在「本地」查看、分享或打开。
5. 传输期间保持手机连接相机 Wi‑Fi、相机开机；相机 Wi‑Fi 通常无互联网，属于正常现象。

> **兼容流程（手机热点 / 局域网 + 相机「连接到计算机 / 连接到 PC」STA 或「连接至智能设备」STA）**：按原方式让相机加入同一网络后点「搜索相机」；若弹出 4 位配对码，输入相机屏幕显示的验证码（相机未要求配对时不会弹窗）。该路径支持直读 opcode 与主机配对，详见协议说明与验证报告。

### USB 连接步骤（更快，适合 Z6II 等老机型）

1. **连接数据线**：用支持数据传输的 USB‑C 数据线直连相机与手机（手机需支持 USB Host/OTG；部分机型需要 USB‑C 转接）；相机保持开机。首次建议先关闭相机 Wi‑Fi 模式。
2. **确认相机 USB 设置**：若相机菜单中有「USB」或「USB 数据连接」（Z8/Z9/Z6III/Z5II 等网络菜单）请选择 **MTP/PTP**；Z6II 等机型插线开机即可。
3. **在 App 中连接**：打开 Z 连接页，检测到设备后可点「USB 相机」卡片（或直接点「USB 连接相机」），在系统弹窗中**允许访问 USB 设备**，随后自动进入相册。相册、预览/查看器、下载队列（暂停/继续/取消清理/续传）、本地图库与设置与 Wi‑Fi 连接完全一致。
4. 传输期间保持数据线连接、相机开机；若传输中断或拔线，App 会提示 USB 连接已断开并可重试续传。`adb logcat -s NikonSt:I` 可查看 `usb attached` / `usb permission` / `usb pipe opened` / `usb: OpenSession` 等诊断日志。

### 用模拟相机体验/验收（无需实体相机）

仓库自带协议级模拟尼康相机，**默认即模拟相机 Wi‑Fi AP 主路径**（标准 PTP、无需配对）：

```bash
# 终端 A：相机 AP 风格 mock（4 MB/s 限速，首个大读 2.5 MB 处注入一次断线）
python3 tools/mock_camera/mock_camera.py --throttle-bps 4000000 --fail-first-range-after 2500000 --verbose

# 终端 B：启动模拟器并安装 App；模拟器内通过 10.0.2.2 访问主机
./gradlew :app:assembleDebug
adb install -r app/build/outputs/apk/debug/app-debug.apk
adb shell monkey -p com.nikonst.app -c android.intent.category.LAUNCHER 1
```

在「连接」页点击「搜索相机」后，App 会发现 `10.0.2.2:15740`（列表优先：直接走标准 PTP 列表，无配对弹窗、不发送 `0x952B`）；勾选 `DSC_1001.JPG` / `DSC_1004.NEF` / `DSC_1006.JPG` 下载，可观察断线后从 `0x2625a0` 续传并全部完成。排查真机连接可在电脑执行 `adb logcat -s NikonSt:I` 查看扫描/握手/协议阶段日志。

兼容路径模拟（直读 + 4 位配对码 4821）：

```bash
python3 tools/mock_camera/mock_camera.py --mode direct --pairing digits --code 4821 --reset-pairing --throttle-bps 4000000 --verbose
```

详见 [`tools/mock_camera/README.md`](tools/mock_camera/README.md)。

## 项目结构

```text
app/src/main/java/com/nikonst/app/
├── protocol/       纯 JVM PTP：帧与事务（PTP/IP，含 data-out）、PIMA 15740 USB 容器（PtpUsbConnection/PtpUsbPipe，含 data-out）、PtpTransport 接口、数据集解析、直读/标准媒体操作、内嵌 JPEG/EXIF 解析、遥控协议（RemoteControl.kt：DevicePropDesc/LiveViewFrame/ShutterValues/RemoteControlClient）
├── usb/            Android USB Host：UsbCameraManager（尼康/PTP 设备枚举、系统授权、attach/detach）、AndroidUsbPtpPipe（16 KB 分块 bulkTransfer）
├── transfer/       队列/分块降级/续传/重连/速度统计（纯 Kotlin，可单测）
├── connection/     会话编排：连接（Wi‑Fi/USB 按 CameraLink 分支）、GUID 配对（两种形态）、断线重连、TransferCamera、遥控 API
├── remote/         RemoteControlManager（实时取景帧循环/状态机、参数读写、对焦/快门/自拍/录像、与传输互斥）
├── discovery/      WifiNetworks（相机 AP 网关直连候选 + Wi‑Fi Network SocketFactory 绑定）+ 子网扫描回退 + NsdManager mDNS
├── data/           SharedPreferences、MediaStore 发布/查询、缩略图缓存、直方图计算（Histogram.kt）
├── ui/             MD3 主题与设计令牌、共享元素/动效（SharedTransition.kt）、直方图面板（HistogramPanel.kt）、连接/相机/遥控/传输/本地/查看器/弹窗/设置
├── MainViewModel.kt / AppContainer.kt / NikonStApp.kt / MainActivity.kt
app/src/test/java/com/nikonst/app/
├── protocol/       数据集/EXIF 解析测试、进程内 Mock 相机集成测试、MockNikonCamera.kt、USB 模拟相机 MockUsbPtpCamera.kt 与 PtpUsbConnectionTest.kt、遥控协议单测/集成（RemoteControlTest.kt、RemoteControlIntegrationTest.kt）
├── transfer/       传输引擎故障注入测试
├── data/           HistogramTest（64 档 RGB 直方图归一化）
├── ui/             VideoPlaybackClockTest（视频进度锚点时钟）
└── discovery/      SubnetMath 测试
tools/mock_camera/  独立 Python 模拟相机（默认相机 AP 风格）、媒体准备脚本与样本
doc/                需求分析（含 nikon-usb-research.md）、设计、ADR/证据/假设/挂起项、验证报告、审阅与截图日志
```

## 协议与兼容性要点（实现依据）

- PTP/IP（CIPA DC-X005 / ISO 15740）：8 字节小端帧头，类型 1–14；命令 + 事件双 TCP；OpenSession 事务号 0；事件通道 Probe/Ping(13)↔Pong(14) 心跳。
- **主路径（相机 Wi‑Fi AP / 智能设备 STA 标准对象模式）**：`0x1004` 存储卡 → `0x1007` 句柄 → `0x9805` 批量属性（缺项 `0x1008` + 目录递归）→ `0x90C4`/`0x100A` 缩略图 → `0x101B` 分段（失败 `0x9431`→`0x1009`）→ 发布到 `Pictures/NikonST/`。**列表优先**：首次连接直接 `GetDeviceInfo` + 列表，不发送 `0x952B`；只有列表被拒或返回空的未知模式时，才重开全新会话把 `0x952B` 作为第一笔探测主机配对（相机 AP 通常无需配对）。**连接时序（ADR-012）**：相机 AP 直接向网关发起 `InitCommandRequest`（不做裸 TCP 扫描探测，避免占用尼康唯一的 PTP/IP 客户端槽位）；socket 优先由相机 Wi‑Fi `Network.getSocketFactory()` 创建；`InitCommandAck` 后固定等 650 ms 再建事件通道，`InitEventAck` 后立即 Probe 并最多等 1.5 s Pong，随后事件通道无限阻塞读。
- **兼容路径（尼康「连接到计算机 / 连接到 PC」STA 直读）**：需要配对时在新会话 OpenSession 后第一笔发 `0x952B`；`0x935A(0x2001)`；事件 `0x4008`；不发送 CloseSession 直接断开并用同一 GUID 重连；数字/文本两种响应均支持（ADR-008/ADR-011）。直读模式下 `0x1008/0x100A/0x101B/0x9805` 被固件锁成 `0x200F`，改用 `0x9434` 元数据、`0x9421` 大小、`0x9431` 分段读、`0x9530` 生成预览；占位文件名 `DSC_<handle 低16位>.<ext>`。
- **遥控控制（R23/ADR-017，新增）**：实时取景 `0x9201 StartLiveView` / `0x9203 GetLiveViewImage`（data-in 为 Nikon 大端帧头 + JPEG，取 SOI..EOI；帧头 16/18 whole、20..26 display 域）/ `0x9202 EndLiveView`；触摸对焦 `0x9205 ChangeAfArea(x,y)`（display/whole 域换算，缺头回退 4000×3000）→ `0x90C1 AfDrive`；快门 `0x9207 InitiateCaptureRecInMedia(0xFFFFFFFF, 0)`（`0x2006` 单参回退、`0x2005` `0x100E InitiateCapture(0,0)` 回退）；录像 `0x9435 ChangeApplicationMode` + `0x920A/0x920B`（best-effort）；属性 `0x1014 GetDevicePropDesc` / `0x1015 GetDevicePropValue` / `0x1016 SetDevicePropValue`（**data-out**：PTP/IP `OperationRequest DataPhase=2` + StartData(9)/Data(10)/EndData(12) + Response；PTP/USB Command + Data(type 2) 容器 + Response）；拍摄模式 `0x500E`、光圈 `0x5007`、ISO `0x500F`、曝光补偿 `0x5010`、白平衡 `0x5005`、快门 `0x500D`（1/10000 s 档位）+ 尼康 `0xD100`（高 16 分子/低 16 分母打包分数；Z 机身遥控下 `0x500D` 可能只读/被忽略，故双源下发并回读确认）。依据：libgphoto2 `ptp.h`/`library.c`/`usb.c`、N-link（MIT）遥控实现与协议笔记、ZENCHE 检查单、SnapBridge 官方功能说明（E14/E15，详见 `doc/context/snapbridge-control-research.md`）。
- **USB 连接（R22/ADR-016，新增）**：USB Still Image Capture 类（class 6/子类 1；尼康 VID `0x04B0`）批量 OUT/IN 端点；PIMA 15740 12 字节小端容器（`length/type/code/txId`，type 1 Command/2 Data/3 Response/4 Event）；`OpenSession` txid 0（`0x201E` 残留会话先 `CloseSession` 重试）→ 后续 txid 递增；数据阶段可被 error Response 直接代替（链路保持）；`length` 声明数据总长、流式读取；`bulkTransfer` 单次 ≤16 KB（Android 旧版超长截断）；`claimInterface(force=true)` 解除内核驱动；`requestPermission`（Android 12+ `FLAG_MUTABLE`）；USB 无 `0x952B` 主机配对；Z6II USB 不提供 `0x9805` → 复用现有 `0x1008` 逐条回退，`0x90C4`/`0x101B`/`0x9431`/`0x9434` 均复用。依据：libgphoto2 `ptp.h/usb.c`、gphoto-devel Z6II V1.50 USB 调试日志、尼康官方手册、Android USB Host 文档（E12/E13）。
- 落盘：`.part` 临时文件（`<cameraKey>_<handle>_<size>_<name>.part`）+ 发布到 `MediaStore.Images/Video`（`Pictures/NikonST/`）。Android 16/17 上向通用 `MediaStore.Files` 写入 `Pictures/` 会被拒，已由实测修正（ADR-006）。
- 依据来源：gphoto/libgphoto2 issue #1314 / #1135 与 `ptp2/usb.c`、N-link（MIT）协议文档与实机经验、ZENCHE PTP/IP 文档、mmattes/ptpip、CIPA DC-X005、PIMA 15740 / ISO 15740、尼康官方手册、Android USB Host 文档、SnapBridge 官方功能说明与 ZRelay 社区实践。详见 [`doc/registers/evidence.md`](doc/registers/evidence.md) 与 [`doc/context/nikon-usb-research.md`](doc/context/nikon-usb-research.md)。

## 验证与边界（务必阅读）

- **已验证（L2/L3）**：Debug 构建与 lint（0 errors / 14 warnings）；**105 项 JVM 测试全绿**（反馈第 11 轮新增 `GridScrollbarGeometryTest` 4 项、`RemoteControlTest` ExposureModeRules 1 项、模式锁定集成测试 1 项；反馈增量新增 `VideoPlaybackClockTest` 7 项；反馈第 9 轮新增 `HistogramTest` 6 项；USB 增量新增 9 项；遥控增量新增 9 项：`RemoteControlTest` 4、`RemoteControlIntegrationTest` 4、USB 遥控 1；反馈 7 增量新增 3 项：`RemoteControlTest` 帧头 AF 回显换算/角色优先级与越界槽位/JPEG 居中域回退，`RemoteControlIntegrationTest` 回显断言）；Android 模拟器 + 模拟相机：
  - **反馈 7 项（2026-12-22，R24/ADR-018）**：连接页已连接卡只显示访问模式（无 IP/端口），断开后发现卡片副标题仅「Wi‑Fi 扫描」、状态「已发现相机」、引导无地址（截图 54）；遥控页 6 项参数为行内左右滚轮，进入无写操作；慢滑快门 1/125→1/100（`0x500d→100` + `0xd100→65636`）、滑光圈 f/4→f/8（`0x5007→800`）、点选 ISO 1600（`0x500f→1600`）、滑白平衡→日光（`0x5005→4`）；黑边点击忽略，同一屏幕点在不同宽高比帧下按 fit 显示区域下线（`(3044/3046,1400)`、`(3376,1400)`），帧头回显 AF 区域后对焦框绘于相机回显位置（截图 55–58，`logs/feedback7-mock.log`、`logs/feedback7-logcat.txt`；验证报告 §4.15）。**真实 Z6II 对焦点对齐与滚轮手感待 L4 复测（P8）**。
  - **反馈第 8 轮（2026-12-22，R25/ADR-019）**：连接页三入口点击节点均 142 px（54 dp）且主文案 `titleMedium`、USB 已连接去 Wi‑Fi 文案仅代码/编译验证（截图 64）；已下载格隐藏选择圈/长按无动作/全选 5/6、本地删除后恢复可勾选并重下（截图 59–63）；遥控参数为 6 旋钮横排 + 弧形拨盘，模拟器拖动快门 1/125→1/100（`0x500d`+`0xd100` 单次写入）、ISO 800→1600（`0x500f`）、点击光圈相邻刻度 f/4→f/5.6（`0x5007`）（截图 65–66）；本地照片信息胶囊无「左右滑动切换」（截图 61）；本地视频 `VideoView` 自动播放/暂停/中央恢复/进度拖动/滑离暂停（临时 10 s H.264 样本，截图 67，`logs/feedback8-*`，验证报告 §4.16、证据 V20）；**真机拨盘手感/真实相机视频/真机 USB 已连接页待 L4**。
  - **反馈第 9 轮（2026-12-24，R26/ADR-020）**：76/76 JVM 测试（新增 `HistogramTest` 6 项）；最终构建 `app-debug.apk` 65,107,572 字节（SHA-256 `70668d71…`）、lint 0 errors；Pixel_10 模拟器 + Python mock：冷启动 4 s `NikonSt` logcat 0 行且 mock 日志行数不变（88→88，不自动扫描），点「搜索相机」后正常连接；下载 1400×2097 竖图与 2000×1336 横图后本地网格均铺满无黑边（截图 69）；`animator_duration_scale` 慢放截到共享元素过渡中间帧、关闭回到原位（截图 70）；本地/相机查看器右上角半透明 RGB 直方图（截图 71/72/77，深色主题显示）；照片信息 `uiautomator dump` 无「机身序列号」「镜头序列号」（截图 73）；各页标题 `titleLarge` + `bodySmall` 副标题、按钮 48/54 dp、弹层标题统一（截图 68/74/75/76）；详见 `doc/validation/validation-report.md` §4.17。**共享元素真实观感、直方图在真实 Z6II 照片上的可读性与统一视觉观感待用户真机（L4）确认**。
  - **反馈增量（2026-12-24，R27/ADR-021）**：83/83 JVM 测试（新增 `VideoPlaybackClockTest` 7 项）；最终构建 `app-debug.apk` 65,126,512 字节（SHA-256 `f333e461…`）、lint 0 errors；Pixel_10 模拟器 + 临时 mock 视频（10 s H.264 640×360）：本地页自动播放，截帧采样滑轨右缘 x=274→…→949 连续推进（~73 px/s ≈ 理论 76.8 px/s，`logs/feedback10-video-motion-sample.txt`）、拖动时圆点放大 1.35× 且时间跟随（截图 79）、结束态点轨道由 0:10→0:05 且按钮变「播放」（截图 78 为新滑块 UI）；确认 `VideoView.seekTo(int)` 为 `SEEK_PREVIOUS_SYNC`（样本仅 0/8.33 s 两个关键帧），时钟按实际位置重锚；详见 `doc/validation/validation-report.md` §4.18。**真实手机顺滑度与真实 Z6II 视频 seek 落点待用户真机（L4）确认**。
  - **缺陷修复（2026-12-24，R28/ADR-022）**：83/83 JVM 测试、lint 0 errors、最终构建 `app-debug.apk` 63,986,601 字节（SHA-256 `0fbd87b5…`）；Pixel_10 模拟器 `animator_duration_scale=10` 慢放逐帧对比：修复前 index1/index2 两格同时变空占位、邻图竖条从屏外邻页飞出、滑动后返回横图+竖图同时飞行；修复后打开仅当前照片放大、返回仅当前照片以完整横向场景收回格子（无中心放大裁切）、滑动到 DSC_1002 后返回仅竖图收回 index2 格（截图 80–82、`logs/feedback11-shared-element-trace.txt`）；常速回归正常；详见 `doc/validation/validation-report.md` §4.19。**真实手机共享元素观感待用户真机（L4）确认**。
  - **反馈增量（2026-12-25，R30/ADR-024）**：90/90 JVM 测试、lint 0 errors、最终构建 `app-debug.apk` 64,002,985 字节（SHA-256 `890c70a2…`）；模拟器无 USB PTP 设备，用临时本地注入假 `UsbCameraDevice` 的构建核对连接页 USB 检测态：「搜索相机」「上次连接」容器 `enabled=false` 并整卡置灰、点击无反应、副标题/引导 USB-only、`startScan` 守卫拦截空态「去连接相机」（截图 89、`logs/feedback13-ui-semantics.txt`，注入改动未入库）；还原后干净 APK 无 USB 设备时两入口 `enabled=true`、点搜索成功连接 mock 相机（截图 90、`logs/feedback13-mock.log`）；**真实 USB 相机插拔与恢复待 L4**。
  - **反馈第 11 轮（2026-12-25，R31/ADR-025）**：96/96 JVM 测试、lint 0 errors、最终干净构建 `app-debug.apk` 64,035,753 字节（SHA-256 `aff27f1e…`）；Pixel_10 模拟器 + 36 项扩展 mock（`/tmp` 未入库）：相机/本地网格 12/8/14 dp 间距与日期标题对齐、右侧 4 dp 滚动条滚动淡入/停止 2 s 后隐藏（PNG 像素扫描，截图 91/92/94/95）；相机滚至 DSC_1021 深位打开 DSC_1027 返回、本地滚至 DSC_1019 深位打开 DSC_1014 返回，全部可见项 bounds 逐项一致（应用内返回与系统返回各验一次，截图 93/96），最终 APK 复测一致（`logs/feedback14-final-scroll-check.txt`）；A 档（mock 默认）快门旋钮与拨盘显示「A 档自动控制」、拖动无写入，切 M 档（`0x500e→1`）后解锁调快门 `1/125→1/100`（`0x500d→100`、`0xd100→65636`，截图 97/99/100）；延迟写 mock（2.0 s，`/tmp` 副本未入库）写入窗口内「写入中…」且对焦/快门节点 `enabled=true`、截屏像素采样按钮填充色写入前后零变化（截图 98、`logs/feedback14-mock-delay.log`）；**真实 Z6II 各模式锁定/0x200F 行为、写入排队体验与真机网格/滚动条观感待 L4**。
  - **性能优化（2026-12-25，R32/ADR-026）**：105/105 JVM 测试（新增 `LocalCopyMatcherTest` 6 项、`UiFormatTest` 3 项）、lint 0 errors / 14 warnings、最终构建 `app-debug.apk` 64,117,673 字节（SHA-256 `4ca2669d…`）；Pixel_10（Android 17，1080×2424，host GPU Metal，271 文件本地图库/251 MB）冷启动快滑同脚本 A/B 两轮 + 终版：legacy janky 86.3–89.2%→12.5–26.3%，总帧中位 24.2–24.4→17.0–17.3 ms（p90 30.1–31.5→18.6–20.7），UI 线程中位 5.4→2.8–3.5 ms，RenderThread 11.4–12.0→0.9–1.0 ms，PSS 181.6–231.7→158.4–183.8 MB，Native Heap 73.2–98.1→52.0–61.3 MB，CPU ticks -9~-12%（`logs/perf-r32-*`）；模拟器回归：本地网格 271 缩略图（截图 101）、共享元素慢放中间帧（截图 102）、mock 相机 6 缩略图与查看器/直方图/动作区（截图 103）、遥控取景与 6 参数、设置清缓存 3.4 MB→0 B、本地视频 0:03/0:10 播放（截图 104），logcat 无 FATAL；**headless 默认 SwiftShader 会把帧钉在 ~48 ms，帧率须用 `-gpu host` 测；真实手机大图库与真实 Z6II 大 JPEG/NEF 场景的帧率/内存/手感待 L4 复测**；详见 `doc/validation/validation-report.md` §4.23。
  - **反馈第 12 轮（2026-12-25，R33/ADR-027）**：105/105 JVM 测试、lint 0 errors / 14 warnings、干净构建 `app-debug.apk` 64,117,633 字节（SHA-256 `e37ec714…`）；Pixel_10（host GPU Metal，`animator_duration_scale=1.0`，1 张本地照片）本地查看器打开 A/B：UI p90 15.3→4.9 ms、max 54.6→25.0 ms、UI>6 ms 帧 23→12、janky 27.7%→20.0%；冷启动立即快滑连接页 `am start -W` 521–604→504–545 ms、启动 trace 中 EmojiCompat ~70.9 ms 后台工作消失；mock 相机连接/相机查看器/下载/本地查看器开合/直方图/信息面板展开与慢放中间帧回归通过（`logs/perf-r33-*`）；**真实手机 120 Hz 首滑手感与真实 24 MP 照片过渡待 L4 复测**；详见 `doc/validation/validation-report.md` §4.24。
  - **反馈增量（2026-12-25，R34/ADR-028）**：105/105 JVM 测试、lint 0 errors / 14 warnings、`app-debug.apk` 64,117,633 字节（SHA-256 `ad85e11f…`）；图片组件（本地/相机网格格、传输缩略图、本地查看器、遥控取景）改为直角，直方图浮层/徽标等保持圆角；Pixel_10 截图核对四类画面直角且无布局/共享过渡回归；详见 `doc/validation/validation-report.md` §4.25。
  - **应用图标重设计（2026-12-25，R35/ADR-029）**：105/105 JVM 测试、lint 0 errors / 14 warnings、`app-debug.apk` 64,117,245 字节（SHA-256 `c17091bf…`）；Pixel_10 模拟器应用抽屉显示新图标（圆形遮罩：黑底 + 淡尼康黄光晕 + 白色单线 Z，`doc/validation/screenshots/103-launcher-new-icon.png`），预览 `102-icon-redesign-final-preview.png`；**真机桌面观感与主题图标着色待确认**；详见 `doc/validation/validation-report.md` §4.26。
  - **应用更名 NikonSpeed → ZSpeed（2026-12-25，R36/ADR-030）**：105/105 JVM 测试、lint 0 errors / 14 warnings、`app-debug.apk` 64,117,241 字节（SHA-256 `b0856cc5…`）；`aapt2` 标签 `ZSpeed`（包名仍 `com.nikonst.app`）；Pixel_10 模拟器应用抽屉显示 **ZSpeed** 与黑底黄晕白 Z 图标（`doc/validation/screenshots/104-launcher-zspeed.png`）、连接页引导文案（`105-connect-guide-zspeed.png`）与设置关于页「ZSpeed / 版本 1.0.0」（`106-settings-about-zspeed.png`）；**真机显示与主机名回显待确认**；详见 `doc/validation/validation-report.md` §4.27。
  - **遥控控制（2026-12-22，ADR-017）**：`RemoteControlTest`（DevicePropDesc 枚举/区间/只读与编码、live view 帧头/JPEG/坐标域、快门档位与 0xD100 打包、标签）、`RemoteControlIntegrationTest`（PTP/IP：实时取景/触摸对焦/6 项属性读写/快门双源回读/拍摄新增对象/录像、`0x9207` 单参与 `0x100E` 回退、不支持/只读报错、`0x500D` 只读经 `0xD100` 写入）、`PtpUsbConnectionTest` 新增 USB 遥控（`0x1016` data-out/属性/取景/触摸对焦/拍摄/录像）；全套 **67/67**；`assembleDebug` **64,519,668** 字节（SHA-256 `52730f40…`），`lintDebug` 0 errors/14 warnings/1 hint。Pixel_10 模拟器 + Python mock（15740，`--verbose`，遥控支持）最终构建 E2E：清除数据启动自动连接 → 点「遥控」→ `NikonStartLiveView` → 周期 `NikonGetLiveViewImage`（约 8–10 fps）显示真实预览 JPEG 帧与 6 项参数（A 光圈优先 / 1/125 / f/4 / ISO 800 / +0.0 EV / 自动）→ 点击取景 `NikonChangeAfArea (2240,1129)` + `NikonAfDrive` 对焦框 → 快门 `NikonAfDrive` + `NikonInitiateCaptureRecInMedia [0xffffffff,0]` → `DSC_1007.JPG` +「已拍摄」→ 光圈 f/5.6（`0x5007→560`）、快门 1/800（`0x500d→13` + `0xd100→66336` 回读确认）、白平衡 白炽灯（`0x5005→6`）→ 录制/停止（`0x9435(1)+0x920A` / `0x920B+0x9435(0)`）→ 自拍 2 s 倒计时后拍摄 `DSC_1008.JPG` → 切回相机页自动 `NikonEndLiveView` 并刷新为 8 个文件 20.6 MB（截图 `44`–`53`、`logs/remote-e2e-mock.log`、`logs/remote-e2e-logcat.txt`）。**真实 Z6II 遥控（Wi‑Fi AP / USB）未验证（L4 挂起 P8/B7）**。
  - **首页 UI 精简与关于页开发者信息（2026-12-22）**：连接页移除手动 IP 入口与相关文案/对话框，紧凑单头部消除双重状态栏留白，关于页新增开发者/主页/联系方式（模拟器截图 `screenshots/42`–`43`，验证报告 §4.13）。
  - **USB 连接（2026-12-22，ADR-016）**：`PtpUsbConnectionTest` 9 项（Z6II 风格 USB 模拟相机：无 `0x9805`、有 `0x90C4`/`0x101B`/`0x9431`/`0x9434`/`0x1008`/`0x1009`）覆盖 OpenSession txid 0/无 `0x952B`、`0x1008` 列表、1 KB 分片 bulk IN 下 0x101B 分块下载、0x9431 回退/区间读、0x1009 整文件、数据阶段 error Response、0x201E 残留会话重试、声明长度超限、数据中途断开仅一次 `onLinkLost`、外部拔出、cameraKey 派生；构建 63,710,117 字节（SHA-256 `f42b0799…`）；模拟器连接页展示「USB 连接相机」按钮、无设备 Snackbar 提示、「USB 有线连接（更快）」引导步骤与已连接提示（`screenshots/38`–`41`）；**Wi‑Fi mock 回归（最终构建）**（自动搜索连接 `10.0.2.2:15740` → `0x9805` 6 项列表 → 下载 `DSC_1005.JPG` 690 KB（`GetPartialObject 706520 字节`）完成并落盘，`logs/usb-wifi-regression-logcat.txt`）。**真实 Z6II USB 真机尚未验证（L4 挂起 P7/B6）**。
  - **主路径（相机 AP 风格：标准 PTP、列表优先、无需配对）**：空态引导 → 点搜索自动发现 `10.0.2.2:15740` → 直接 `GetDeviceInfo`/`0x9805` 列表 6 文件 19.7 MB（不发送 `0x952B`，`pairingProbe=false`，事件通道 `initPong=true`）→ 预览 → 多选 3 文件 18.4 MB → 注入 2.5 MB 断线 → 自动重连并从 `0x2625a0` 续传 → 全部完成落盘 `Pictures/NikonST/` → 本地图库/NEF 预览；手动断开不自动重连、已下载去重、手动 IP 对话框、设置、深色主题、返回键均验证（`logs/mock-ap-e2e.log`、`logs/final-apk-smoke-adr012.txt`）。
  - **反馈 5 项（方向/查看器/遮罩/本地查看器）**：38 项测试含 `ExifReader` 3 项；模拟器用**真实 Z6II 10.7 MB JPEG（EXIF Orientation=8）**经临时 mock 验证：网格缩略图按原图方向旋转、查看器竖拍正立全尺寸显示、照片信息显示 `4024 × 6048` / `NIKON Z 6_2` / `NIKKOR Z 24-70mm f/4 S` / `1/8 s` / `f/4` / `ISO 800` / `70 mm`、左右滑动切换、双击 2.5× 缩放、已下载灰黑遮罩、本地查看器高分辨率（`screenshots/14`–`19`，`validation-report.md` §4.9）。
  - **反馈 5 项（取消清理 / 暂停恢复 / 本次批次汇总 / 设置 MD3 + 主题 / 更名 NikonSpeed 与图标）**：43 项测试（`TransferEngineTest` 新增 5 项：暂停后从 `.part` 偏移续传、传输中取消删除任务与 `.part`、取消暂停任务清理文件、取消失败任务清理文件、批次汇总只含当前批次不累加历史）；lint 0 errors / 14 warnings / 1 hint；模拟器 + 限速 mock 实测：暂停→继续发布成功、取消→任务移除且 `files/pending` 清空、切换深色立即生效且重启保留、桌面显示 NikonSpeed 新图标（`logs/feedback5-*`、`validation-report.md` §4.10、`screenshots/20`–`26`）。
  - **反馈 6（页签图标 / 相机快预览·后台原图·全分辨率·RAW 512 KB 预览头 / 本地高清修复·完整 EXIF）**：**49 项**测试全绿（新增 6：完整 EXIF+GPS+`withFallback`、MPF 1620 预览选择、NEF SubIFD 512 KB 预览头、`jpegDimensions`、512 KB 预览头+带进度区间读集成测试）；lint 0 errors / 14 warnings / 1 hint。模拟器（Pixel_10）+ 2 MB/s 限速临时 mock（真实 Z6II 11 MB JPEG ×2 与按真机偏移组装的 Z6II NEF 36.99 MB）：点开后 1.2 s 内显示 1620 预览（仅 256 KB 头 + 658 KB 区间请求）、底部小胶囊提示原图进度、约 6 s 完成原图升级；双击 2.5× 启用全分辨率位图清晰显示；竖拍 Orientation=8 正立；NEF 先 1620 预览（~0.5 s）再 6048×4024 全尺寸预览（~1.5 s，旧 640×424 模糊修复）；滑动在下一 1 MB 分块边界取消原图下载且无多余请求；本地 JPEG/NEF 修复 ~160 px 回退 bug 后全分辨率解码与放大；照片信息显示完整 EXIF；页签图标已区分（`logs/feedback6-*`、`validation-report.md` §4.11、`screenshots/27`–`37`）。
  - **兼容路径（STA 直读 + 配对码）**：列表被拒（0x200F）→ 重开会话 → `0x952B` → 4 位配对码 4821 → `0x935A` → `0x4008` → 同 GUID 重连 → 直读 `0x9434/0x9431/0x9530` → 注入断线续传（`logs/mock-direct-e2e.log`、`logs/final-direct-e2e.log`、截图 `compat-sta-pairing-dialog.png` 等）。
  - **本地图库时间线开关与应用更名 Z（2026-12-28，R37/R38/ADR-031、ADR-032）**：105/105 JVM 测试、lint 0 errors / 14 warnings、`app-debug.apk` 65,380,416 字节（SHA-256 `3d786968…`）；`aapt2` 标签 `Z`（包名仍 `com.nikonst.app`）；Pixel_10 模拟器本地页时间线开关开/关（默认开启分块 / 关闭连续列表）及重启持久化、连接引导「在 Z 中点击…」与设置关于页「Z / 版本 1.0.0」核对通过（`doc/validation/screenshots/107-local-timeline-on.png`、`108-local-timeline-off.png`、`109-settings-about-z.png`、`110-connect-guide-z.png`）；**真机显示与主机名回显待确认**；详见 `doc/validation/validation-report.md` §4.28。
  - 详见 [`doc/validation/validation-report.md`](doc/validation/validation-report.md) 与 [`doc/validation/independent-review.md`](doc/validation/independent-review.md)。
- **真实 Z6II 相机 AP 已打通（L4）**：22:32 真机日志（`doc/validation/logs/real-z6ii-ap-success-2232.txt`）显示 `wifiNetworkBound=true` → `InitCommandAck camera=Z_6_2_8095782` → `initPong=true` → `OpenSession 0x2001` → `0x9805` 批量列表 **176 项** → `0x101B` 8 MB 分块下载成功（手机 `/sdcard/Pictures/NikonST/` 有 10–13 MB JPEG 与 281 MB MP4）。实测链路 2412 MHz / 54 Mbps、吞吐约 1.8–2.1 MB/s；`0x90C4` 大缩略图为 640×424 且无 EXIF（原图 Orientation 1/8）。
- **未验证 / 限制**：**缺陷修复（R28/ADR-022，2026-12-24）**：`app-debug.apk` 63,986,601 字节（SHA-256 `0fbd87b5…`）、83/83 测试、lint 0 errors、模拟器慢放截帧对比（截图 80–82）与常速回归通过；**真实手机上的共享元素动效观感/手感与快速连续操作待用户真机（L4）确认**；返回首帧为网格 512 px 缩略图放大，真实高像素照片首帧清晰度与滑到很远照片返回回落淡入待真机观察；**反馈增量（R27/ADR-021，2026-12-24）**：`app-debug.apk` 65,126,512 字节（SHA-256 `f333e461…`）、83/83 测试、lint 0 errors、模拟器截图 78–79 与截帧轨迹采样 `logs/feedback10-video-motion-sample.txt` 通过；**真实手机上的视频滑块顺滑度/拖动放大手感与真实 Z6II 视频（MP4/HEVC/关键帧密度）的 seek 落点/解码流畅度待用户真机（L4）确认**；`VideoView.seekTo(int)` 为 `SEEK_PREVIOUS_SYNC`（落到前一关键帧）为平台行为，若真机落点偏差明显再评估 Media3；**反馈第 9 轮构建**（2026-12-24，R26/ADR-020，`app-debug.apk` 65,107,572 字节，SHA-256 `70668d71…`、76/76 测试、lint 0 errors、模拟器截图 68–77 与 `logs/feedback9-*`）的共享元素观感/流畅度、直方图在真实 Z6II 照片上的可读性与统一 UI 规范后的整体视觉满意度待用户真机（L4）确认；本地缩略图黑边以源解码+Crop 结构性修复（未在带黑边 ROM 上复现对比）；页签切换动效未做逐帧录屏；**反馈 7 项构建**（2026-12-22，R24/ADR-018，`app-debug.apk` 64,818,632 字节，SHA-256 `bdca5023…`、70/70 测试、lint 0 errors、模拟器 + Python mock E2E，截图 54–58 与 `logs/feedback7-*`）的点击归一化与帧头 AF 回显换算、参数行内滚轮仅验证到自研 mock/模拟器，**真实 Z6II 上 `0x9205` 落点与机身 AF 框的重合度、实时取景帧头 AF 字段实际取值与版式、滚轮在真机写入耗时下的观感未实测（L4 挂起 P8）**；**遥控控制模块**（2026-12-22，R23/ADR-017）仅完成 L2/L3（67/67 测试、构建/lint、模拟器 + Python mock E2E、截图 44–53 与日志），**真实 Z6II 的相机 Wi‑Fi AP 与 USB 两种链路下 `0x9201/0x9203/0x9205/0x90C1/0x9207`、`0x1014/0x1015/0x1016` data-out、`0xD100` 是否可用、实时取景分辨率/帧率、触摸对焦坐标、录像前置条件与白平衡/模式标签映射均未实测（L4 挂起 P8/B7，见 `real-camera-checklist.md` §8）**；**USB 连接**（2026-12-22，R22/ADR-016）仅完成 L2/L3（58/58 测试、构建/lint、模拟器 UI 与 Wi‑Fi mock 回归），模拟器无法直通 USB PTP 相机，**真实 Z6II + 真机手机的 USB 枚举、系统授权、`claimInterface(force=true)`、`0x1008` 列表耗时、0x90C4/0x101B/0x9431 真机行为、USB 吞吐（P7 ≥10 MB/s 为建议目标）与拔出重连均未实测（L4 挂起 P7/B6，见 `real-camera-checklist.md` USB 章节）**；**反馈 6 构建**（63,603,365 字节，SHA-256 `7957e53f702dabce…`；E2E 验证于 `867fd70e…` 构建，仅差一处入口取消检查）的快预览/后台原图升级/全分辨率放大/滑动取消/RAW 512 KB 预览头/本地高清修复/完整 EXIF 目前仅在**模拟器 + 真实 Z6II JPEG 与真机布局 NEF 样本临时 mock** 验证（§4.11），真实 Z6II 相机 AP 上的耗时、内存与观感待用户真机确认（真实 NEF 用 raw.pixls.us 同型号样本验证结构）；反馈 5 项构建（23:18，63,363,898 字节，SHA-256 `52d6a6df…`）的取消清理/暂停恢复/本次批次汇总/主题切换/设置 MD3/新图标目前仅在**模拟器**验证（§4.10），真机实际体验待确认；上一构建（22:51，`648a6dcc…`，22:56 已安装真机）的方向/全尺寸查看器/滑动/缩放/信息弹层/遮罩/Wi‑Fi 锁同样只验证到模拟器（§4.9）；暂停与取消在分块边界生效（最多等待当前分块完成，真机 8 MB 分块约数秒）。其他尼康机型/固件、Z6II「连接到计算机 / 连接到 PC」+ 手机 5 GHz 热点兼容路径的真实配对与吞吐、真实 NEF 文件下载/内嵌预览、各厂商 ROM 在「无互联网 Wi‑Fi」下是否自动切移动数据均待按 [`doc/validation/real-camera-checklist.md`](doc/validation/real-camera-checklist.md) 验证。吞吐目标 ≥10 MB/s 未在 2.4 GHz 相机 AP 上达成，需 USB 或 5 GHz STA 路径再测；模拟器里的 3.8–5.8 MB/s 来自 mock 限速，不代表真机性能。**反馈第 11 轮（R31/ADR-025，2026-12-25）**：`app-debug.apk` 64,035,753 字节（SHA-256 `aff27f1e…`）、96/96 测试、lint 0 errors、模拟器 E2E 截图 91–100 与 `logs/feedback14-*` 通过；**真实 Z6II 各拍摄模式下 `ExposureModeRules` 是否与机身一致、是否对 EV/ISO/白平衡也报 0x200F、长写入下排队对焦/拍摄体验、真机滚动条/间距观感待用户真机（L4）确认**（见 `real-camera-checklist.md` §15）。 **性能优化（R32/ADR-026，2026-12-25）**：`app-debug.apk` 64,117,673 字节（SHA-256 `4ca2669d…`）、105/105 测试、lint 0 errors / 14 warnings、Pixel_10 host GPU 271 文件本地图库 A/B（legacy janky 86.3–89.2%→12.5–26.3%、总帧 24.2–24.4→17.0–17.3 ms、UI 5.4→2.8–3.5 ms、RT 11.4–12.0→0.9–1.0 ms、PSS 231.7→160.0–183.8 MB、Native 98.1→52.0–61.3 MB；`logs/perf-r32-*`）与 mock 相机/本地视频/共享元素慢放/清缓存回归（截图 101–104）通过；**真实手机（用户手机）大图库与真实 Z6II 大 JPEG/NEF 场景的帧率、内存峰值、首次快滑解码耗时与手感未实测（L4，见 `real-camera-checklist.md` §16）；模拟器绝对帧率不可外推为真机帧率，`-gpu auto`（SwiftShader）帧时间仅用于内存/CPU 参考**。
- 非目标（v1）：蓝牙 BLE、自动 2MP 回传、相机设置/时钟/GPS、云上传、多相机管理、iOS/桌面端；遥控方面的 B 门长曝光、间隔/延时摄影、取景实时直方图/对焦峰值等专业功能也不在本增量内（照片预览查看器的静态直方图已实现）（基础遥控已实现，见上）。
- 后台/息屏：v1 仅前台传输（传输时保持屏幕常亮）；切后台可能被系统冻结，重试可续传。未实现 ForegroundService。
- 其他挂起项：本地图库拍摄时间可能回退为发布时间；直读文件名占位规则；相机 AP 模式无互联网时系统自动切网需用户配合保持连接。见 [`doc/registers/parked.md`](doc/registers/parked.md)。

## 文档索引

- 产品/协议分析：[`doc/context/snapbridge-analysis.md`](doc/context/snapbridge-analysis.md) · **USB 方案调研**：[`doc/context/nikon-usb-research.md`](doc/context/nikon-usb-research.md) · **遥控功能调研**：[`doc/context/snapbridge-control-research.md`](doc/context/snapbridge-control-research.md)
- 项目章程：[`doc/context/charter.md`](doc/context/charter.md) · 需求基线：[`doc/context/requirements.md`](doc/context/requirements.md)
- 设计文档：[`doc/plan/design.md`](doc/plan/design.md)
- 决策/证据/假设/挂起：[`doc/registers/`](doc/registers/)
- 验证报告与独立审阅：[`doc/validation/validation-report.md`](doc/validation/validation-report.md) · [`doc/validation/independent-review.md`](doc/validation/independent-review.md) · 真机验收清单：[`doc/validation/real-camera-checklist.md`](doc/validation/real-camera-checklist.md)

## 致谢与声明

- 协议事实与实机经验参考了 gphoto/libgphoto2 社区、[N-link](https://github.com/cloud804d/fork_Wan-1230_N-link)（MIT）、[ZENCHE](https://github.com/Tauber01/ZENCHE)、[mmattes/ptpip](https://github.com/mmattes/ptpip) 等公开资料；本项目代码为独立实现。
- 模拟相机示例照片来自 Unsplash，署名与来源见 [`tools/mock_camera/media_src/SOURCES.md`](tools/mock_camera/media_src/SOURCES.md)。
- 本项目为独立第三方工具，与尼康公司无关；SnapBridge 是尼康公司的商标。使用相机连接模式时请遵守当地法规与设备保修条款。
