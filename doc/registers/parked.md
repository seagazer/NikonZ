# 挂起项登记

日期: 2026-12-21。格式：现象 / 已排除 / 影响 / 下一步。

## P1 真实尼康相机吞吐未达 ≥10 MB/s（L4 兼容性已通，性能目标未达）

- **现象**: Z6II 相机 AP 真实端到端已通过（V13：握手/176 项列表/缩略图/0x101B 下载），但实测吞吐约 1.8–2.1 MB/s；手机 Wi‑Fi 侧记录 `2412 MHz / legacy / 54 Mbps`，与 SnapBridge 体验接近。
- **已排除**: App 分块/协议开销（8 MB `0x101B` 连续请求、块间无空闲等待、日志显示每块 ~4 s 均匀传输，请求开销 <1%）；增大分块无实证收益。
- **影响**: 相机 AP 主路径受 Z6II 机身 2.4 GHz 无线硬件上限约束，软件侧无法显著突破；目标 ≥10 MB/s 仅可能在相机走 5 GHz STA（「连接到计算机 / 连接到 PC」接入手机 5 GHz 热点，兼容直读+配对路径）时达成。
- **下一步**: 在 Z6II 上用「连接到计算机 / 连接到 PC → 创建配置文件 → 搜索 Wi‑Fi 网络」加入手机 5 GHz 热点，按兼容路径（首次配对码/相机确认）连接并记录吞吐；新构建已加入传输期间 Wi‑Fi 低延迟锁（`WIFI_MODE_FULL_LOW_LATENCY`）与 App 内速度提示。**2026-12-22 起新增 USB 连接方式（R22/ADR-016）绕过该上限，见 P7。**

## P2 后台/息屏持续下载（Foreground Service）

- **现象**: 传输在应用进程存活期间进行；v1 仅用 `FLAG_KEEP_SCREEN_ON` 防止息屏，用户切后台/锁屏后系统仍可能冻结或杀进程。
- **已排除**: 不是 `.part` 丢失：被杀后重新入队同一文件可复用已有 `.part`（若长度完整则直接发布）。
- **影响**: 大文件传输途中切后台可能失败，需要回应用重试（可续传）。
- **下一步**: 引入前台服务（`FOREGROUND_SERVICE_DATA_SYNC` + 通知渠道 + 进度通知），把 `TransferEngine` 移到应用级服务宿主；持久化任务队列（DataStore/Room）。

## P3 非目标功能（v1 明确不做）

- BLE 配对/常连、自动 2MP 回传、相机参数与时间地点同步、云上传、多相机管理。**2026-12-22 起「遥控拍摄/实时取景」已按用户需求单独立项实现（R23/ADR-017：实时取景、触摸对焦、快门/自拍、曝光参数、录像 best-effort）；真机 L4 见 P8。**
- **下一步**: 如需要另立增量需求与 ADR。

## P4 无互联网相机 Wi‑Fi 下 Android 自动切移动数据 / 厂商 ROM 差异（真机）

- **现象**: 相机 Wi‑Fi 通常无互联网；部分 Android ROM 会弹“无互联网”提示、自动把默认路由留在蜂窝，甚至在信号弱时自动切回移动数据。App 已把扫描探测与 PTP/IP socket 绑定到匹配的相机 Wi‑Fi `Network.getSocketFactory()`（无则退回源地址绑定），Z6II 真机 22:32–22:37 大文件下载期间保持连接；但无法阻止系统主动切网。
- **已排除**: 代码未申请定位权限；NSD 失败不影响子网扫描；Z6II 真机 AP 会话（Xiaomi 14 Pro）在下载期间未发生切网。
- **影响**: 其他厂商 ROM 若强行切回移动数据，可能表现为连接超时/传输中断；需要用户关闭“自动切换移动数据/WLAN 助理”或进一步适配 `bindProcessToNetwork`。
- **下一步**: 在其他真机/ROM 按 `real-camera-checklist.md` 记录提示与切网行为；若普遍发生，再评估申请 Wi‑Fi `Network` 并 `bindProcessToNetwork` 及厂商设置路径。

## P5 直读文件名为占位规则

- **现象**: 直读模式用 `DSC_<handle 低 16 位>.<ext>` 命名（E4 Z30 实测规则）；未从文件头/相机读取真实文件名或 AdobeRGB 下划线前缀、视频扩展名细节。
- **已排除**: 下载内容与大小不受影响；本地重名会加 ` (1)`。
- **影响**: 个别机型/自定义命名下显示名可能不准确；`_DSC` 前缀与 MP4/MOV 区分可能不符。
- **下一步**: 解析文件头 EXIF MakerNote 的 FileInfo/卡内编号与色彩空间，或引入 MTP 文件名（直读模式下常被锁）。

## P6 本地图库拍摄时间显示

- **现象**: 模拟器 Android 16/17 上，下载后 MediaStore 查询到的 `DATE_TAKEN` 为 0 或回退为发布时间，本地图库网格/日期分组仍按发布时间；新查看器的「照片信息」已优先解析文件内 EXIF `DateTimeOriginal`（Z6II 真机 JPEG 实测正确显示 2026-12-06 17:33）。
- **已排除**: 不影响文件正确性/大小/名称；查看器详情已不受影响。
- **影响**: 本地网格按“下载日期”分组而非“拍摄日期”；仅观感问题。
- **下一步**: 为 JPEG 发布时写入/修正 MediaStore `DATE_TAKEN`（或写入 EXIF DateTimeOriginal），使本地网格分组也使用拍摄时间。

## P7 USB 连接真机 L4 未验证（枚举/授权/协议行为/吞吐）

- **现象**: USB 连接方式（R22/ADR-016）已完成代码、JVM 测试（`PtpUsbConnectionTest` 9 项 + 全套 58/58）、构建/lint 与模拟器 UI 验证（截图 38–41，V17），但本机无实体 Z6II 与 USB Host 真机可用，模拟器也无法直通 USB PTP 相机；真实 USB 枚举、系统授权弹窗、`claimInterface(force=true)`、`0x1008` 列表耗时、`0x90C4`/`0x101B` 真机行为、USB 吞吐（P7）与拔出重连均未实测。
- **已排除**: 协议编解码/错误响应/残留会话/分片流式读取/断链一旦回调已由内存模拟相机（Z6II 能力裁剪）覆盖（L3）；`bulkTransfer` 16 KB 分块与 `FLAG_MUTABLE`/`RECEIVER_NOT_EXPORTED` 按平台文档与 AOSP 约定实现（L1/L2）；Wi‑Fi 主路径在新构建回归通过（V17）。
- **影响**: 若真机 `claimInterface` 被 ROM 拒绝、固件接口类/端点与假设不符、或 `0x1008` 逐条列表在大卡上偏慢，用户可能看到连接失败/列表慢；真实吞吐未知（设计预期数十 MB/s）。
- **补充（2026-12-22 反馈第 8 轮）**: 「USB 已连接时连接页隐藏 Wi‑Fi 副标题与提示」（R25/ADR-019）无法在无 USB PTP 的模拟器上实拍，仅代码/编译验证；真机连接后按 `real-camera-checklist.md` §9 F8-R1 核对。
- **补充（2026-12-25 反馈增量 R30/ADR-024）**: 「检测到 USB 相机时锁定并置灰 Wi‑Fi 入口」已在模拟器用临时 stub 注入条目核对视觉/语义/`startScan` 守卫（L3），真实 USB 相机插入/拔出的检测与恢复、失败卡 Wi‑Fi 按钮禁用按 `real-camera-checklist.md` §14 F13-R1..R5 核对。
- **下一步**: 用真实 Z6II + Xiaomi 14 Pro（USB-C OTG 数据线）按 `doc/validation/real-camera-checklist.md` USB 章节执行：记录 `adb logcat -s NikonSt:I` 中 `usb attached`、`usb permission requested/granted`、`usb pipe opened … iface/out/in`、`usb: OpenSession 成功`、`GetObjectInfo`/`GetObjectPropList` 行为、`0x101B` 分块耗时与速度；测试拔出/重插/传输中拔线/拒绝授权/屏幕锁定；回填 §4.12 与 V17/P7。

## P8 遥控控制模块真机 L4 未验证（实时取景/对焦/快门/参数/录像）

- **现象**: 「遥控」控制模块（R23/ADR-017）已完成代码、协议封装与模拟验证：JVM 测试 67/67（新增 9 项覆盖 DevicePropDesc、live view 帧头/JPEG、快门打包分数、`0x1016` data-out（PTP/IP 与 USB）、拍摄回退、录像）、lint 0 errors、Pixel_10 模拟器 + Python mock 最终构建 E2E（进入取景 ~8–10 fps、点击对焦 `0x9205`+`0x90C1`、快门 `0x90C1`+`0x9207` 新增相册对象、光圈/快门/白平衡修改并回读、录像启停、2 s 自拍与相册刷新；截图 44–53、`logs/remote-e2e-*`）。用户 2026-12-22 真机反馈「遥控对焦时，对焦框和相机实际的对焦点不一致」，ADR-018 已修正点击归一化（仅 `ContentScale.Fit` 实际图像区、黑边忽略）并解析帧头 AF 区块按相机回显画框（L3：70/70 测试、模拟器 E2E 截图 54–58、`logs/feedback7-*`）；**真实 Z6II 上 `0x9205` 落点与机身 AF 框是否一致、帧头 AF 字段实际取值/版式、行内滚轮手感仍未复测**。但本机无实体 Z6II，无法验证真实机身在**相机 Wi‑Fi AP（连接至智能设备）**与 **USB** 两种链路下的遥控行为。
- **已排除**: 协议编解码/回退/data-out 时序/状态机/UI 与传输互斥/离开停止与相册刷新已由内存 mock 与模拟器 + Python mock 覆盖（L3）；调研依据 libgphoto2/N-link/ZENCHE 的公开实现与真机日志（E15）；显示域/JPEG 居中域 AF 换算与 `afCoord` 互逆、角色优先级、越界槽位丢弃已由 JVM 单测覆盖（V19）。
- **影响**: 若 Z6II 固件在 AP 模式拒绝部分遥控操作（如 `0x9203`、`0x9207`、`0x1016` 或 `0xD100`），用户会看到对应中文错误提示、属性被隐藏或参数只读；实时取景分辨率/帧率、触摸对焦落点精度、录像是否需手动切视频模式、白平衡/拍摄模式枚举标签均可能与 mock 不同。
- **补充（2026-12-22 反馈第 8 轮）**: 参数 UI 已由行内滚轮重做为 Lumia 风格「参数旋钮横排 + 水平弧形拨盘」（R25/ADR-019，模拟器 + Python mock 验证拖动吸附/点刻度/单次写入/回弹，L3）；真实 Z6II 的 PTP 写入耗时下禁用/回弹/点刻度手感与拒绝回滚按 `real-camera-checklist.md` §9 F8-R4 复测。
- **补充（2026-12-25 反馈第 11 轮 R31/ADR-025）**: 新增按拍摄模式锁定不可调参数（`ExposureModeRules`：A 锁快门、S 锁光圈、P/AUTO 锁快门+光圈；写入前拦截返回 0x200F 提示）、`opLock` 写入/对焦/拍摄/录像排队、调参期间对焦/快门按钮不禁用不闪灰；仅在 MockNikonCamera/MockUsbPtpCamera/Python mock 与模拟器验证（L3）。真实 Z6II 各模式的实际可写槽位、是否对 EV/ISO/白平衡也报 0x200F、长写入下排队操作体验按 `real-camera-checklist.md` §15 F14-R3/R4/R5 复测并回填 A22/V26。
- **下一步**: 用真实 Z6II + Xiaomi 14 Pro 按 `doc/validation/real-camera-checklist.md` §8（RC-R1..R9）分别执行 Wi‑Fi AP 与 USB 遥控验收：记录 `adb logcat -s NikonSt:I` 中 `NikonStartLiveView`/`NikonGetDevicePropDesc`/`SetDevicePropValue`/`NikonInitiateCaptureRecInMedia`/`NikonStartMovieRecInCard` 等响应码与耗时、首帧时间与 10 s 帧数、触摸对焦后机身 AF 框位置（重点核对 ADR-018 后 App 对焦框是否与相机帧头回显 AF 区域及机身 AF 框重合；若不重合记录实时取景帧头前 64 字节与下发坐标）、曝光参数滚轮写入/回读一致性、录像是否成功；回填 §4.15、V19 与 P8/B7，并按真机结果调整等待时间/标签映射/录像前置步骤。

## P9 真实手机图库滑动帧率/内存（R32 性能优化）L4 未验证

- **现象**: 用户反馈页面上下滑动明显卡顿（尤其图库列表）；已在模拟器（Pixel_10，host GPU Metal，271 文件本地图库）复现并完成根因修复与 A/B 验证（legacy janky 86.3–89.2%→12.5–26.3%、总帧中位 24.2–24.4→17.0–17.3 ms、UI 5.4→2.8–3.5 ms、RT 11.4–12.0→0.9–1.0 ms、PSS 231.7→160.0–183.8 MB、Native 98.1→52.0–61.3 MB，V27），但尚未在用户真实手机与真实 Z6II 大图（20–40 MB JPEG / 30 MB NEF）上实测帧率、内存峰值与首次快滑解码耗时。
- **已排除**: 逐格 `sharedBounds` GraphicsLayer、逐格 `Crossfade` 图层、`animateItem` 滚动淡入淡出、整屏重组合、不可取消缩略图队列、主线程 O(N×M)/同步 IO/格式化、关闭查看器位图常驻等根因已定位并修复（ADR-026）；模拟器软件渲染（SwiftShader）会掩盖帧率差异，已用 `-gpu host`（Metal）验证。
- **影响**: 若真实手机（中低端）或真实大图场景下首次快滑仍卡，可能需本地缩略图磁盘缓存、`ImageDecoder` 原生缩放解码、缩略图 RGB_565（需用户确认画质）或列表预取窗口调优；真机绝对帧率/内存不可由模拟器外推。
- **下一步**: 用用户手机与真实 Z6II 按 `doc/validation/real-camera-checklist.md` §16（F15-R1..R6）执行：本地图库 ≥500 张（含大 JPEG/NEF）快滑并抓 `adb shell dumpsys gfxinfo com.nikonst.app framestats`、`dumpsys meminfo`；相机相册 50+ 项快滑；本地查看器连续开合 10 次观察 PSS/Native/Graphics 回落；视频/遥控/清缓存回归并回填模板。

## P10 真实手机启动首滑与本地查看器共享元素过渡（R33 性能优化）L4 未验证

- **现象**: 用户 2026-12-25 反馈「刚打开app，立即在首页（连接）页面上下滑动会卡顿」「本地图片点击查看大图，元素共享动画过程也会卡顿一下」；已完成 R33/ADR-027 修复并在 Pixel_10（host GPU Metal，`animator_duration_scale=1.0`，1 张本地照片）做 A/B：本地查看器打开 UI p90 15.3→4.9 ms、max 54.6→25.0 ms、UI>6 ms 帧 23→12、janky(>1.5×vsync) 27.7%→20.0%；冷启动 `am start -W` 521–604→504–545 ms；启动 trace 中 EmojiCompat ~70.9 ms 后台初始化消失；105/105 测试、lint 0 errors / 14 warnings（V28）。
- **已排除**: 模拟器稳态连接页滚动两端均已是缓存层平移（UI p50 0.4–0.5 ms、p90 1.0–1.1 ms），启动首滑差异不在页面自身滚动开销；查看器首帧二次组合/邻页预组合/中途回写/网格中段销毁等根因已在模拟器 trace 与 A/B 定位修复；关闭过渡在噪声内未声称改善。
- **影响**: 模拟器 60 Hz 与 host CPU 无法代表用户真实手机（Xiaomi 14 Pro 120 Hz/HyperOS）的启动首滑手感与真实 24 MP JPEG/NEF 打开/返回观感；若真机仍有卡顿，需按重访项继续排查首帧整页 CJK 文本布局/系统刷新率切换、常驻主页面消除销毁帧或进一步降低基础预览尺寸。
- **下一步**: 用用户手机按 `doc/validation/real-camera-checklist.md` §17（F16-R1..R5）执行：冷启动立即快滑连接页（记录主观+`dumpsys gfxinfo framestats` 前 2 s）、本地 10–15 MB JPEG/NEF 打开/返回慢放与常速观感、翻页与双击放大、动画缩放 0× 兼容；回填 §17 与 P10/V28。
