# 设计文档: Z 1.0（原 ZSpeed / NikonSpeed / NikonST）

日期: 2026-12-21（2026-12-22 增量：USB 连接方式 R22/ADR-016；遥控控制模块 R23/ADR-017；反馈修正 R24/ADR-018；反馈第 8 轮优化 R25/ADR-019；**2026-12-24 反馈第 9 轮：启动不自动扫描、UI 规范统一、本地网格铺满、共享元素、MD3 交互动效、去序列号、直方图 R26/ADR-020；2026-12-24 反馈增量：本地视频进度条顺滑与精简滑块 UI R27/ADR-021；2026-12-24 缺陷修复：本地照片共享元素仅当前页参与、返回动效修正 R28/ADR-022；**2026-12-24 交互优化：查看器底部概要面板上滑拉出详细信息、移除右上角信息按钮 R29/ADR-023；2026-12-25 反馈增量：检测到 USB 相机时禁用并置灰 Wi‑Fi 连接入口 R30/ADR-024；2026-12-25 反馈第 11 轮：列表返回保持滚动位置、遥控调参不闪动、按拍摄模式锁定参数、网格间距与自动隐藏滚动条 R31/ADR-025**；**2026-12-25 反馈第 12 轮：启动首滑与本地查看器共享元素过渡优化 R33/ADR-027**；**2026-12-25 反馈增量：图片组件去圆角（R34/ADR-028）**；**2026-12-25 应用图标重设计：黑底 + 淡尼康黄光晕 + 白色单线 Z（R35/ADR-029）**；**2026-12-25 应用更名：NikonSpeed → ZSpeed（R36/ADR-030）**；**2026-12-28 本地图库时间线开关（R37/ADR-031）**；**2026-12-28 应用更名 ZSpeed → Z（R38/ADR-032）**；**2026-12-28 未连接相机提示统一（R39/ADR-033）**）。关联: `requirements.md`（需求基线）、`registers/decisions.md`（ADR）、`registers/evidence.md`（证据）、`context/nikon-usb-research.md`（USB 调研）、`context/snapbridge-control-research.md`（遥控调研）。本文档描述**已实现**的设计；目标与实测严格区分。

---

## 1. 怎样证明达标（验收口径先行）

| 编号 | 验收项 | 测量/判定方法 | 级别 | 结果 |
|---|---|---|---|---|
| A1 | 工程可构建 | `./gradlew :app:assembleDebug` 退出码 0，生成 APK | L2 | 通过 |
| A2 | 协议编解码/解析正确 | JVM 单测：DeviceInfo、ObjectInfo、0x9805（带/不带 count 前缀）、0x9434、协议数字/文本、日期、JPEG 提取与 SOF 尺寸、嵌入预览（含 MPF 1620 预览选择、NEF SubIFD 512 KB 预览头）、EXIF Orientation/完整拍摄参数/GPS/SRATIONAL/withFallback 与截断容错 | L3 | 16/16 + ExifReader 5/5；全套 49/49（反馈 6 项后） |
| A3 | 标准（主路径）与直读（兼容）协议会话 | 进程内 Mock 相机集成测试：相机 AP 风格（`pairing=DISABLED`）下列表优先直接标准列表/缩略图；直读受限命令 → 0x9434/0x9421/0x9431/0x9530；标准 0x9805 批量与 0x1008 回退；数字/文本配对 + GUID 拒绝异主；事件 0x4008；注入 SocketFactory 验证命令/事件双通道与 InitEventAck 后 Probe/Pong（ADR-012）；查看器 512 KB 预览头与带进度区间读取 | L3 | 9/9 通过 |
| A4 | 传输正确性/续传/降级 | Mock 相机集成：2 MB 上限拒绝 → 6 MB 从 8→4→2 MB 降级完成；1.2 MB 处断链 → 重连续传完成；0x101B 正常/被拒切 0x9431/切 0x1009；已完成任务不重复入队 | L3 | 6/6 通过 |
| A5 | 发现算法与相机 AP 选择 | `SubnetMath` 单测：/24、/28、/16 截断、源地址匹配优先级、接口排序、相机 AP 网关选择、NIKON/未 validated 判定、同子网判断 | L3 | 8/8 通过 |
| A6 | 模拟器完整用户旅程（相机 Wi‑Fi AP 主路径） | Pixel_10 模拟器 + 默认 mock（标准 PTP、无需配对）：引导 → 搜索自动发现 `10.0.2.2:15740` → 列表优先直接 `0x9805` 标准相册 → 预览 → 多选 → `0x101B` 下载（注入 2.5 MB 断线）→ 自动续传 → 全部完成 → 本地图库/NEF 预览；MediaStore 查询核对；ADR-012 最终构建冒烟见 `logs/final-apk-smoke-adr012.txt` | L3 | 通过（`logs/mock-ap-e2e.log`、截图 01–13） |
| A7 | 标准模式实机流（模拟） | 默认 mock 即标准模式：标准模式标识、0x9805 批量、0x101B 下载落盘、0x90C4 缩略图 | L3 | 通过 |
| A7b | 兼容路径（手机热点/局域网 STA：直读 + 配对码） | mock `--mode direct --pairing digits`：4 位配对码 4821 → 事件 0x4008 → 同 GUID 重连 → 0x9434 直读列表 → 0x9431 注入断线续传 → 落盘；配对文本形态与降级由单测覆盖 | L3 | 通过（`logs/mock-direct-e2e.log`、`logs/final-direct-e2e.log`、`compat-sta-*.png`） |
| A8 | MD3 视觉与交互 | 13 张主路径截图 + 2 张兼容路径截图（亮/暗、引导、弹窗、底部面板、队列、本地 NEF） | L3（模拟器视觉） | 通过，非设计稿评审 |
| A9 | 真机相机 Wi‑Fi（相机 AP）吞吐与兼容性 | 真机执行 `real-camera-checklist.md`；记录 SSID/网关 IP、切网行为、字节/墙钟、成功率、日志 | L4 | **未验证（挂起 P1）** |
| A10 | 传输暂停/继续、取消清理与本次批次汇总 | JVM 单测：暂停后 `.part` 保留并从暂停偏移续传、传输中取消删除任务与 `.part`、取消暂停/失败任务删除 `.part`、批次快照只含当前批次；模拟器 + 限速 mock：暂停→继续发布、取消后 `files/pending` 空、汇总不累加历史（`validation-report.md` §4.10） | L3 | 通过（43/43 测试；`screenshots/22`–`24`） |
| A11 | 设置 MD3/主题切换、应用更名与图标 | 模拟器：设置面板亮/暗截图、切换深色立即生效且强杀重启保留；`aapt2` 标签 `NikonSpeed`；桌面抽屉显示新自适应图标与名称（图标旧/新对比经无头 Chrome 渲染复核，含单色层） | L3 | 通过（`screenshots/20`–`21`、`25`–`26`） |
| A12 | 反馈 6：页签图标、相机查看器快预览/RAW 全尺寸预览、本地高清与完整 EXIF | JVM 单测 49/49（ExifReader 新增完整拍摄参数/GPS/withFallback，PtpDatasets 新增 MPF 1620 预览选择、NEF SubIFD 512 KB 预览头、SOF 尺寸，集成测试新增 512 KB 预览头与带进度区间读）；Pixel_10 模拟器 + 15741 临时 mock（2 MB/s 限速；真实 Z6II 11 MB JPEG ×2 + 按真机布局组装的 Z6II NEF 36.99 MB）：点开后 1.2 s 内显示 1620 预览（仅 256 KB 头 + 658 KB 区间）且仅底部小胶囊提示原图进度，约 6 s 后台原图升级完成；双击 2.5× 触发全分辨率位图清晰显示；Orientation=8 竖拍正立；NEF 先 964 KB 1620 预览（~0.5 s）再 3.0 MB 6048×4024 预览（~1.5 s，旧 640×424 模糊修复）；滑动可在下一 1 MB 分块边界取消原图下载且无多余回退请求；本地 JPEG/NEF 修复 160 px 回退 bug 后全分辨率解码并放大清晰；「照片信息」显示完整 EXIF（分辨率+MP、含秒与时区、厂商、曝光补偿/程序/测光/闪光灯/白平衡/等效焦距/色彩空间/序列号/固件） | L3 | 通过（`logs/feedback6-*`、`screenshots/27`–`37`；真机待复测） |
| A13 | USB 连接（R22/ADR-016）：协议正确性、与现有模块一致、Wi‑Fi 无回归 | JVM：`PtpUsbConnectionTest` 9 项（`MockUsbPtpCamera` 按 Z6II USB 能力裁剪：不提供 0x9805；验证 OpenSession txid 0/无 0x952B、`0x1008` 列表、`0x90C4` 缩略图、1 KB 分片 bulk IN 下的 0x101B 分块下载与 0x9431/0x1009 回退、数据阶段错误响应、残留会话 0x201E 关闭重试、声明长度超限、数据中途断开仅一次 `onLinkLost`、外部拔出、cameraKey 派生）；全套 58/58；`assembleDebug` 63,710,117 字节（SHA-256 `f42b0799…`），`lintDebug` 0 errors/14 warnings/1 hint；Pixel_10 模拟器安装新 APK：连接页显示「USB 连接相机」按钮（无设备点击提示“未检测到 USB 相机…”）、USB 引导卡、已连接提示更新，Wi‑Fi mock 回归（搜索自动连接 → 6 项列表 → 下载 DSC_1005.JPG 690 KB 完成） | L2/L3 | 通过（`screenshots/38`–`41`、`logs/usb-wifi-regression-logcat.txt`）；**真实 Z6II USB 枚举/授权/吞吐/拔出为 L4 未验证（P7/B6）** |
| A14 | 遥控控制（R23/ADR-017）：协议编解码/帧头/快门换算/属性读写/拍摄回退/data-out、模拟器 UI 与现有模块无回归 | JVM：**67/67**（新增 9：`RemoteControlTest` 4——DevicePropDesc 枚举/区间/只读与编码、`parseLiveViewFrame` JPEG 提取 + display/whole/默认坐标域、`ShutterValues` 档位/打包/解析、`RemoteValues` 标签；`RemoteControlIntegrationTest` 4（PTP/IP）——实时取景/触摸对焦/6 项属性读写/快门双源回读/拍摄新增对象/录像、`0x9207` 单参与 `0x100E` 回退、不支持实时取景与只读属性报错、`0x500D` 只读经 `0xD100` 写入；`PtpUsbConnectionTest` 新增 USB 遥控 1 项——`0x1016` data-out 容器/属性/取景/触摸对焦/拍摄/录像）；`assembleDebug` **64,519,668** 字节（SHA-256 `52730f40…`）、`lintDebug` 0 errors/14 warnings/1 hint；Pixel_10 模拟器 + Python mock 最终构建 E2E：进入「遥控」自动 `0x9201` 实时取景（~8–10 fps）→ 点击画面 `0x9205 (2240,1129)` + `0x90C1`（对焦框）→ 快门 `0x90C1` + `0x9207 [0xffffffff,0]` 新增 `DSC_1007.JPG` + Snackbar「已拍摄」→ 光圈 f/5.6（`0x5007→560`）、快门 1/800（`0x500d→13` + `0xd100→66336` 回读确认）、白平衡 白炽灯（`0x5005→6`）→ 录制/停止（`0x9435(1)+0x920A` / `0x920B+0x9435(0)`）→ 自拍 2 s 倒计时后拍摄 `DSC_1008.JPG` → 切回相机页自动 `0x9202` 并刷新为 8 个文件 20.6 MB（截图 44–53，`logs/remote-e2e-*`） | L2/L3 | 通过（`screenshots/44`–`53`、`logs/remote-e2e-mock.log`、`logs/remote-e2e-logcat.txt`）；**真实 Z6II 遥控（Wi‑Fi AP / USB）为 L4 未验证（P8/B7）** |
| A15 | 反馈 R24（ADR-018）：连接页去 IP/VID 副标题、对焦框对齐相机回显与显示区域、参数行内滚轮 | JVM：**70/70**（`RemoteControlTest` 新增 3 项：display 域 AF 回显换算与 `afCoord` 互逆、角色优先级/越界槽位丢弃/计数校验、v1 无 display 的 JPEG 居中域回退；`RemoteControlIntegrationTest` 断言 `ChangeAfArea` 后下一帧帧头回显 `cameraAfArea` 中心）；`assembleDebug` 成功、`lintDebug` 0 errors；Pixel_10 + Python mock：连接页已连接卡仅「标准 PTP 模式」、发现卡片仅「Wi‑Fi 扫描」/「已发现相机」、引导无地址；遥控页 6 项参数为行内滚轮，进入无写操作，慢滑快门 1/125→1/100（`0x500d→100` + `0xd100→65636`）、滑/点光圈 f/4→f/8、点选 ISO 1600、滑白平衡→日光（`0x5005→4`）各单次写入并整组重读；取景黑边点击被忽略，同一屏幕点 `(800,620)` 在不同宽高比帧下依次下发 `(3044/3046,1400)`、`(3376,1400)`，与 fit 后图像区域换算一致；帧头回显 AF 区域后对焦框落在相机回显位置（截图 54–58，`logs/feedback7-*`） | L2/L3 | 通过（`screenshots/54`–`58`、`logs/feedback7-mock.log`、`logs/feedback7-logcat.txt`）；**真实 Z6II 对焦点对齐与滚轮手感待用户 L4 复测（P8）** |
| A16 | 反馈第 8 轮（R25/ADR-019）：USB 已连接去 Wi‑Fi 文案、快捷入口统一、已下载屏蔽勾选与本地删除重下、Lumia 风格参数拨盘、移除滑动提示、本地视频播放 | JVM：**70/70**（纯 UI/状态逻辑，无新增协议测试）；`assembleDebug` 成功：`app-debug.apk` **64,952,100** 字节（SHA-256 `e80fcbf1…`）；`lintDebug` 0 errors / 14 warnings / 1 hint；Pixel_10 + `mock_camera.py`：连接页三入口点击节点均 142 px（54 dp）、主文案 61 px（`titleMedium`，「上次连接：Z 8 (Mock)」卡含 `History` 图标/快速连接）；下载 DSC_1002 后网格该格仅「已下载」角标无选择圈、长按无动作、全选为 5/6（截图 59/60/64）；本地删除后该格恢复复选框与「下载原图」、重下后遮罩回归（截图 62/63）；本地照片信息胶囊无「左右滑动切换」（截图 61）；遥控页初始无写入，选快门旋钮拖动 1/125→1/100 单次 `0x500d`+`0xd100`，ISO 800→1600 单次 `0x500f`，光圈点选相邻刻度 f/4→f/5.6 单次 `0x5007`（截图 65/66）；临时 mock 视频经 App 下载后本地页自动播放 0:01/0:10，点击画面暂停、中央按钮恢复、底部按钮与进度拖动生效、滑离暂停（截图 67、`logs/feedback8-*`） | L2/L3 | 通过（`screenshots/59`–`67`、`logs/feedback8-*`）；**USB 已连接去 Wi‑Fi 文案仅代码/编译验证（模拟器无 USB PTP 设备）；拨盘真机手感/写入耗时与真实相机视频解码待 L4（P8/B7）** |

| A17 | 反馈第 9 轮（R26/ADR-020）：启动不自动扫描、UI 规范统一、本地网格铺满、本地共享元素、MD3 交互动效、照片详情去序列号、预览页直方图 | JVM：**76/76**（新增 `HistogramTest` 6 项：空/全透明返回 null、中灰落中心档、三通道分离、截断极值不压扁内部归一化、全白按极值归一、透明像素忽略）；`./gradlew :app:assembleDebug` 成功（`app-debug.apk` **65,107,572** 字节，SHA-256 `70668d716b7d22df779aaf84acbe6e12ed38cafbd5a979881d615b1c6733a2fd`，最终构建）；`lintDebug` 0 errors / 14 warnings / 1 hint；Pixel_10 模拟器（Android 17，1080×2424，headless）+ `tools/mock_camera/mock_camera.py`（15740，`--verbose --reset-pairing`）：**冷启动 4 s 后 `NikonSt` logcat 0 行、mock 日志行数不变（88→88）→ 打开 App 不自动扫描**；点「搜索相机」后正常发现并连接（连接页引导第 3 步文案为点击「搜索相机」）；连接后下载 DSC_1002（1400×2097 竖图）与 DSC_1001（2000×1336 横图），本地页网格两格均由照片铺满、无黑边（截图 69）；`animator_duration_scale` 慢放截到共享元素过渡中间帧：照片从网格格子放大、网格顶栏/底部导航仍在淡出（截图 70），关闭后回到网格（滚动位置保留）；本地竖图查看器右上角出现 112×60 dp 半透明直方图面板（截图 71）、相机查看器同样显示（截图 72）、深色主题查看器显示（截图 77）；照片信息弹层 `uiautomator dump` 文本无「序列号」两行（截图 73）；双击 2.5× 缩放动画生效、直方图保留；连接页（浅色 + 深色）与相机/遥控/传输/本地各页标题均 22 sp `titleLarge` + `bodySmall` 副标题、按钮 48/54 dp、弹层标题统一（截图 68/74/75/76）；页签切换/返回/遥控离开自动 `EndLiveView` 无崩溃（mock 日志确认） | L2/L3 | 通过（`screenshots/68`–`77`、`logs/feedback9-*`）；**真实手机上共享元素过渡观感、直方图在真实 Z6II 照片上的可读性、以及整体视觉规范满意度的 L4 确认待用户** |

| A18 | 反馈增量（R27/ADR-021）：本地视频进度条顺滑移动与精简滑块 UI | JVM：**83/83**（新增 `VideoPlaybackClockTest` 7 项：线性外推、≤8 ms 漂移修正不跳变、大偏差重锚、暂停恢复重锚、负值钳制、seek 重置、250 ms 轮询节流）；`./gradlew :app:assembleDebug` 成功（`app-debug.apk` **65,126,512** 字节，SHA-256 `f333e4614c5a09805b425e38eda7ac3252b211fcd34d3d0657b97fd6aa7daadf`）；`lintDebug` 0 errors / 14 warnings / 1 hint；Pixel_10 模拟器（Android 17，1080×2424，headless）+ 临时 mock 视频（10 s H.264 640×360 MP4，与上轮样本相同，经 App 下载落盘）：本地页打开 `BUNNY_TEST (1).MP4` 自动播放，播放中滑块为 12 dp 主色圆点 + 3 dp 细轨道，时间标签 0:0x / 0:10 等宽显示（截图 78）；`adb exec-out screencap` 原始帧 10 次采样滑轨主色右缘 x=274→334→403→477→565→640→715→797→872→949（约 8.8 s，平均 ~73 px/s ≈ 10 s/768 px 轨道的 76.8 px/s，连续无停滞，`logs/feedback10-video-motion-sample.txt`）；`input motionevent` 按住拖动截到圆点放大状态（1.35×）且时间标签跟随为 0:05（截图 79）；播放结束后点按轨道中点由 0:10 变为 0:05 且按钮由「重新播放」变「播放」（修复旧闭包值），再点播放从该处续播；诊断日志确认 `VideoView.seekTo(int)` 在 Android 上等价 `SEEK_PREVIOUS_SYNC`：测试样本仅 2 个关键帧（0 s / 8.33 s），点按 6.4 s 实际落点为 0 s、8.8 s 实际落点为 8.33 s，平滑时钟按实际播放位置重锚（预期行为，非缺陷）；全程 `AndroidRuntime:E` 无崩溃 | L2/L3 | 通过（`screenshots/78`–`79`、`logs/feedback10-video-motion-sample.txt`）；**真实手机上的滑块顺滑度/手感、真实 Z6II 视频（关键帧密度/HEVC/高码率）拖动落点与流畅度待用户 L4 确认** |

| A19 | 缺陷修复（R28/ADR-022）：本地照片共享元素仅当前照片参与、返回缩略图动效修正 | JVM：**83/83**（纯 UI/动效修复，无新增单测）；`./gradlew :app:assembleDebug` 成功（`app-debug.apk` **63,986,601** 字节，SHA-256 `0fbd87b52d88ce791272c40fd5bdda40cb08ab951765b362251e72ee73342c3e`）；`lintDebug` 0 errors / 14 warnings / 1 hint；Pixel_10 模拟器（Android 17，1080×2424，headless，深色主题，本地 3 项：视频 + DSC_1001 横图 + DSC_1002 竖图）`animator_duration_scale=10` 慢放逐步截帧对比（`logs/feedback11-shared-element-trace.txt`）：**修复前** `open_1` 网格 index1/index2 两格同时变空占位、`open_2` 出现右侧邻图竖条从屏外邻页飞出；打开 index1 后左滑到 index2 再返回的 `close_swipe_1` 中横图（邻页）与竖图（当前页）同时在画面飞行；**修复后** `screenshots/80` 打开仅 index1 一张照片放大（index0 视频格与 index2 竖图格保持不动随网格淡出）；`screenshots/81` 返回仅 DSC_1001 从查看器矩形收缩（横向完整场景无中心放大裁切）落到 index1 格子；`screenshots/82` 滑到 DSC_1002 后返回仅竖图收回 index2 格子、index1 横图留在网格不动；最终网格三格 bounds 与初始一致（11..359 / 367..714 / 722..1069）；常速（scale=1）打开 DSC_1001→`DSC_1001 (2).JPG 2/3`→返回网格正常，`AndroidRuntime:E` 无输出 | L2/L3 | 通过（`screenshots/80`–`82`、`logs/feedback11-shared-element-trace.txt`）；**真实手机上的共享元素手感/观感待用户 L4 确认**；返回过渡源为网格缩略图（512 px 采样）在首帧被放大，真实高像素照片的瞬时清晰度待真机观察 |

| A20 | 交互优化（R29/ADR-023）：查看器底部概要面板上滑展开详细信息、移除右上角信息按钮 | JVM：**90/90**（新增 `ViewerInfoPanelMotionTest` 7 项：上拖按位移线性展开、下拖线性收起、进度 0/1 钳制、零行程安全、慢速松手 50% 吸附阈值、快速上甩从小进度展开、快速下甩从大进度收起）；`./gradlew :app:assembleDebug` 成功（`app-debug.apk` **64,002,985** 字节，SHA-256 `1cf901cc3b44186ec0324de6e883495fe09136f8fc27bec8e0a7e5c4a7366250`）；`lintDebug` 0 errors / 14 warnings / 1 hint；Pixel_10 模拟器（Android 17，1080×2424，headless，深色；本地 3 项 + 临时 mock 7 项含 EXIF 齐全的 `DSC_9001.JPG`，媒体放 `/tmp` 未入库）E2E（`logs/feedback12-info-panel-e2e.txt`、截图 `83`–`88`）：收起态顶栏无信息按钮（`content-desc="照片信息"` 不存在）、底部面板含居中拖拽把手 + 文件名/大小/胶囊/操作区（截图 83）；`input motionevent` 慢速上拖按住半程截到明细区随手指拉出、概要区与操作区固定在底部不动（截图 84）；拖到底松手展开，`uiautomator` 出现「照片信息」标题与全部明细行，概要标题 bounds `[53,2024][888,2073]` 与收起态完全一致（截图 85）；概要区快速下甩收起、上甩展开；展开时返回键先收起（查看器不关闭），再按返回才回到网格；本地视频播放中上甩展开后明细可见（截图 88），展开 2.5 s 后经把手下滑收起仍暂停在 ~0:03（`T_before=0:02`，若继续播放应 ~+4 s）、点中央播放续播推进到 0:05；展开时顶部画面区横向滑动不翻页（仍 2/3），收起后同位置横滑翻到 3/3；相机查看器（EXIF 齐全测试图）展开显示相机/厂商/镜头/快门/光圈/ISO/曝光补偿/曝光程序等行（截图 86），明细区上下滑动可滚到测光模式/白平衡/焦距/等效焦距/色彩空间/固件软件/状态等后续行且概要区与「下载原图」按钮保持固定（截图 87）；本地照片「删除」按钮在拖动容器内仍正常弹出确认对话框；全程 `FATAL EXCEPTION` 0 | L2/L3 | 通过（`screenshots/83`–`88`、`logs/feedback12-info-panel-e2e.txt`）；**真实手机上的上滑/甩动手感、50% 吸附阈值与展开留白观感待用户 L4 确认**；小屏/横屏下 360 dp 留白与 600 dp 上限未做多机型验证；明细区向下拖动收起未实现（需拖把手/概要区，见 ADR-023 重访） |
| A21 | 检测到 USB 相机时锁定 Wi‑Fi 连接入口（R30/ADR-024） | JVM：**90/90**（无协议变更，未新增单测）；`assembleDebug` 64,002,985 字节（SHA-256 `890c70a2…`）；`lintDebug` 0 errors / 14 warnings / 1 hint；Pixel_10 模拟器（1080×2424 dark）：临时本地注入 1 个假 `UsbCameraDevice`（改动未入库、验证后已还原并 clean 重建）后，`uiautomator` 实测「搜索相机」容器 `clickable=true enabled=false`、「上次连接」容器 `clickable=true enabled=false`，「USB 连接相机」/「USB 相机」卡片保持 `enabled=true`，副标题为「USB 高速传输 · 原图快传 · 断点续传」，引导卡仅剩 USB 三步（截图 89、`logs/feedback13-ui-semantics.txt`）；点击两处置灰控件无任何扫描/连接反应；从「相机」空态点「去连接相机」触发 `startScan` 被守卫拦下（无扫描进度/状态）；还原后最终干净 APK（64,002,985 字节，SHA-256 `890c70a2…`）无 USB 设备时「搜索相机」「上次连接」节点均 `enabled=true`，点「搜索相机」成功连接模拟相机（6 文件，`logs/feedback13-mock.log`，截图 90） | L2/L3 | 通过（截图 89–90、`logs/feedback13-*`）；**真实 USB 相机接入时的检测/置灰/拔出恢复为 L4 未实测（模拟器无 USB PTP 设备，视觉态由临时 stub 构建核对）** |

> “吞吐快”的用户要求在本设计中被拆成可检查的机制指标（P2–P4：批量元数据 1 RTT、8 MB 分段、断线可恢复），真机绝对吞吐仍待 L4。

## 2. 架构总览

```
┌──────────────────────────── Compose UI (MD3) ────────────────────────────┐
│ ConnectScreen  CameraGalleryScreen  TransferScreen  LocalScreen  Viewer │
│ Dialogs: PairingDialog / SettingsSheet                                   │
└───────────────▲───────────────────────────────▲────────────────────────┘
                │ StateFlow / 事件               │ StateFlow
        ┌───────┴─────────┐             ┌───────┴─────────┐
        │  MainViewModel  │────────────▶│  TransferEngine │  (纯 Kotlin，可单测)
        │ 发现/选择/查看器 │  入队/重试   │ 队列/分块/续传   │
        └───┬──────┬──────┘             └───────▲─────────┘
            │      │                            │ TransferCamera
            │      ▼                            │
            │  ┌───────────────┐   ┌────────────┴─────────────┐
            │  │ ThumbnailStore│   │  CameraSessionManager    │
            │  │ 内存LRU+磁盘   │◀──│  连接/配对/重连/列表/取图  │
            │  └───────────────┘   └──────┬───────────────────┘
            │  ┌───────────────┐          │ NikonCameraClient
            │  │ CameraDiscovery│         │ PtpTransport（接口）
            │  └───────────────┘          │  ├─ PtpIpConnection（Wi‑Fi 双 TCP、事务、心跳）
            ▼                             │  └─ PtpUsbConnection（USB 容器、OpenSession）
   ┌──────────────────┐                   │        ▲ UsbPtpPipe ← usb/UsbCameraManager（授权/枚举/claim）
   │ LocalGalleryRepo │                   ▼
   │ MediaStore 发布   │           ┌──────────────────┐
   └──────────────────┘           │  protocol/ 纯 JVM │
                                  │ 帧/数据集/解析器   │
                                  └──────────────────┘
```

### 2.1 模块清单

| 模块 | 关键文件 | 职责 |
|---|---|---|
| 协议层（无 Android 依赖） | `protocol/PtpConstants.kt`、`PtpDatasets.kt`、`PtpTransport.kt`、`PtpIpConnection.kt`、`PtpUsbPipe.kt`、`PtpUsbConnection.kt`、`NikonCameraClient.kt`、`RemoteControl.kt`、`DirectPreviewParser.kt`、`ExifReader.kt`、`Models.kt` | `PtpTransport` 统一命令通道（`open/command/dataIn/dataOut/close`、`cameraGuid/cameraName/isOpen`）；PTP/IP 帧与事务（含 data-out）；PTP/USB 12 字节容器与 data-out 容器、数据阶段流式读取；设备/对象/属性/0x9434 解析、内嵌 JPEG 解析、EXIF 解析、直读/标准媒体与按需读取操作；遥控协议：`DevicePropDesc`、`LiveViewFrame`、`ShutterValues`、`RemoteValues`、`RemoteControlClient` |
| 连接编排 | `connection/CameraSessionManager.kt`、`CameraState.kt` | 单会话所有权、GUID 主机注册、两种配对形态、重连、TransferCamera 实现、遥控 API（属性读写/实时取景/对焦/拍摄/录像，IO 线程）；`CameraEndpoint.link`（WIFI/USB）与 USB 临时设备字段；`openTransport` 按 link 构造 `PtpIpConnection` 或 `PtpUsbConnection`（USB 跳过配对探测、不持久化上次端点、拔出通知 `onUsbDeviceDetached`） |
| 遥控控制 | `remote/RemoteControlManager.kt`、`ui/RemoteControlScreen.kt` | 实时取景帧循环与状态机（IDLE/STARTING/LIVE/ERROR）、6 项参数读取/写入/刷新、点击对焦与 AF、相机帧头 AF 回显、快门（自动对焦/自拍倒计时/保护窗口）、录像、离开停止与相册刷新、代际计数；Compose「遥控」页（固定 3:2 取景框、fit 显示区域点击归一化、相机回显/点击对焦框、快门/对焦/录制、Chip、参数卡片与 Lumia 风格水平拨盘（R25）） |
| USB 宿主 | `usb/UsbCameraManager.kt`、`AndroidUsbPtpPipe.kt` | `UsbManager` 枚举（尼康 VID 0x04B0 优先；Still Image 类 0x06/子类 1/协议 1 且含批量 IN/OUT 端点；尼康设备仅回退 class 6 或 vendor-specific 接口）、系统授权 PendingIntent/广播接收（60 秒超时与拔出兜底）、attach/detach 事件、`openDevice`+`claimInterface(force=true)`、16 KB 分块 `bulkTransfer`、`cameraKey` 派生输入（序列号/相机显示名） |
| 发现 | `discovery/CameraDiscovery.kt`、`WifiNetworks.kt` | 本机 IPv4 子网枚举/源地址匹配、相机 AP 网关直连候选、Wi‑Fi `Network` 的 SocketFactory 绑定、15740 并发探测（仅回退）、NsdManager mDNS、MulticastLock |
| 传输 | `transfer/TransferEngine.kt`、`TransferModels.kt`、（测试）`MockNikonCamera.kt` | 队列、分块降级、方法回退、`.part` 续传、重连预算、速度/ETA、状态快照 |
| 数据/存储 | `data/AppPreferences.kt`、`LocalGalleryRepository.kt`、`ThumbnailStore.kt`、`WifiPerfLock.kt` | GUID/配对/上次端点；MediaStore 发布/查询/删除/分享、本地全尺寸解码；缩略图方向旁文件+内存 LRU+磁盘；传输期间 Wi‑Fi 低延迟锁 |
| 应用/状态 | `NikonStApp.kt`、`AppContainer.kt`、`MainViewModel.kt` | 轻量手工依赖容器；UI 状态、发现流程、缩略图调度、选择、查看器、设置 |
| UI | `ui/Theme.kt`、`NikonStRoot.kt`、`ConnectScreen.kt`、`CameraGalleryScreen.kt`、`TransferScreen.kt`、`LocalScreen.kt`、`ViewerScreen.kt`、`Dialogs.kt`、`Components.kt` | MD3 主题与全部界面 |
| 模拟相机工具 | `tools/mock_camera/mock_camera.py`、`prepare_media.py`、`media/` | 独立 Python PTP/IP 相机：默认模拟相机 Wi‑Fi AP（标准 PTP、无配对），可选直读+配对兼容、限速、断线注入、媒体样本 |

### 2.2 并发与线程模型

- **传输层**：`PtpIpConnection` 同步阻塞 IO，命令通道由 `ReentrantLock` 串行化，事件通道独立线程阻塞读取；心跳线程每 5 秒发 Probe。上层（`CameraSessionManager`）把所有调用放到 `Dispatchers.IO`。
- **USB 传输层**：`PtpUsbConnection` 同样以 `ReentrantLock` 串行化事务、在 `Dispatchers.IO` 上阻塞调用 `PtpUsbPipe.bulkOut/bulkIn`；`AndroidUsbPtpPipe` 用 `ioLock` 保护 `close()` 与在途 `bulkTransfer`；无事件通道/心跳线程（不读中断端点），链路丢失由读写错误/超时、`ACTION_USB_DEVICE_DETACHED` 通知或事务异常判定并只回调一次 `onLinkLost`。
- **会话**：`connectMutex` 串行化 connect / confirmPairing / autoReconnect / reconnectForTransfer；旧 transport 通过身份比较（`activeTransport === lost`）避免旧回调影响新会话。
- **传输引擎**：`TransferEngine` 在应用级 `CoroutineScope` 中用 `workerMutex` 保证单 worker；UI 状态 `StateFlow<TransferSnapshot>` 80 ms 节流刷新。
- **缩略图（R32）**：格子 `LaunchedEffect` 内 suspend 请求（`MainViewModel.requestThumb/requestLocalThumb`），`Semaphore(2)`（本地为 3）；滚动离屏即取消排队，占用信号量后的解码或相机取景头+缩略图请求在 `NonCancellable` 完成并写入缓存；传输进行时本地/相机请求在信号量内等待空闲，不与下载抢相机命令通道。相机缩略图磁盘/方向读写与本地解码都在 `Dispatchers.IO`/`Default`，主线程只接收结果。
- **UI 状态粒度（R32）**：`NikonStRoot` 只收集导航级状态（session/tab/viewer/selection/settings）；缩略图/完成集合/查看器图片/任务进度/取景帧在叶子组合内按 key `derivedStateOf` 读取；根状态实时值（传输进度、遥控帧、发现状态、USB 列表）由 `KeepScreenOnEffect`/`AppBottomBar`/`ConnectScreen` 等小组合各自收集。
- **启动与首帧（R33）**：`MainViewModel.init` 不做本地图库扫描（进入本地/相机页签、新建连接、传输完成时刷新）；`Application.onCreate` 不执行磁盘/目录/清理工作——`AndroidDownloadSinkFactory` 首次 `open()` 时才在传输 worker 创建 `filesDir/pending` 并清理 14 天前 `.part`，`ThumbnailStore` 目录在 IO 写路径按需 `mkdirs`；`UsbCameraManager` init 只注册广播接收器，初始设备枚举由 `AppContainer` 在 `appScope`（`Dispatchers.IO`）执行；Manifest 移除 `EmojiCompatInitializer`（minSdk 29 用系统 emoji 字体），避免首帧后 ~650 ms 的后台字体查询/元数据构建与首个手势重叠。
- **查看器打开过渡门控（R33）**：本地查看器打开时 `MainViewModel` 记录过渡门控（`VIEWER_TRANSITION_SETTLE_MS=360 ms`，按系统 `ValueAnimator.getDurationScale()`/`ANIMATOR_DURATION_SCALE` 缩放；预取门控 700 ms，至少 1× 缩放）：主预览解码立即在 `Dispatchers.IO` 启动，但 `ViewerImage` 回写等待门控结束；邻居页预览与当前页 HD 升级在预取门控内不启动（`drainViewerQueue` 每 100 ms 轮询，便于关闭/滑页立即解除）；用户真实翻页（`setViewerIndex` 索引变化）、`retryViewerImage`、`closeViewer` 立即清零两个门控。`closeViewer` 的 450 ms 位图释放延迟也随系统动画时长（≥1×）缩放。
- **发现**：独立 `scanJob`；相机 AP 主路径在 `scanJob` 内直接对网关做真实 PTP/IP 握手（无扫描）；回退扫描线程池 48，每地址 connect 超时 250 ms；取消时 `isActive` 阻断新探测。`WifiNetworks` 同步枚举 `ConnectivityManager.getAllNetworks()`（主线程外的快照调用，结果随端点传给会话）。
- **遥控**：`RemoteControlManager` 运行在 `viewModelScope`（主线程状态机），相机 I/O 经 `CameraSessionManager` 切到 `Dispatchers.IO` 并沿用传输 `commandLock`；帧 JPEG 在 `Dispatchers.Default` 用 `ThumbnailStore.decodeLiveFrame` 仅二次幂采样解码（≤2048 px，不做二次缩放拷贝，R32）；帧循环在存在对焦/拍摄/参数写入/录像操作或拍摄保护窗口时暂停拉帧（操作优先）；`generation` 计数使离开/重连前的旧协程失效；取景帧通过独立 `_frame` StateFlow 发布，`RemoteUiState` 不再携带位图（R32），相机 AF 区块仅变化时更新；`MainViewModel` 用 `combine(transfer.snapshot, remoteState)` 驱动 Wi‑Fi 低延迟锁，`KeepScreenOnEffect` 用 `derivedStateOf` 驱动屏幕常亮（不随进度/帧 tick 重组合根界面）。

## 3. 连接与主机配对

### 3.1 发现（主路径：手机连接相机 Wi‑Fi / 相机 AP）

1. 枚举 `NetworkInterface`：跳过 loopback、`rmnet/ccmni/pdp/clat/dummy/tun/ppp/sit/ip6tnl/v4-*`、link-local；支持 `/24`–`/30`，前缀 `<24` 截为 `/24`，每网段最多 254 地址。接口优先级：`ap*/softap*/swlan*` → `wlan*/wifi*` → `eth*/usb*/rndis*` → 其他（`SubnetMath`，单测覆盖）。
2. **相机 AP 主路径（ADR-012，优先）**：`WifiNetworks.cameraApEndpoint` 通过 `ConnectivityManager.getAllNetworks()` 枚举 `TRANSPORT_WIFI` 网络（`LinkProperties` 取 IPv4/前缀与默认网关），对未 `NET_CAPABILITY_VALIDATED`（相机 AP 无互联网）或 SSID 以 `NIKON` 开头的链路，直接得到 `CameraEndpoint(host=网关, 15740, localAddress=本机 IPv4, source="ap-gateway")`；网关不在子网或无网关但本机为 `192.168.1.x` 时取 `192.168.1.1`（`SubnetMath.cameraApGateway`）。`MainViewModel.startScan` 对该端点**直接调用真实 PTP/IP 握手**（不扫描、不做裸 TCP 探测），成功后进入相册；只有网关 TCP 未建立（`ECONNREFUSED`/连接超时/`failed to connect to`）才回退 mDNS + 子网扫描；TCP 已建立但握手失败时不扫描（避免裸探测占用相机唯一 PTP/IP 客户端槽位，ADR-012）。
3. 回退：并行启动 NSD `_ptp._tcp.` 与 `_nikon._tcp.`（过滤 link-local/本机地址、获取 MulticastLock；解析端点用 `SubnetMath.localAddressForHost` 取匹配 Wi‑Fi 源地址）；并对每个候选地址用 `Socket.connect(host, 15740, timeout=250ms)` 探测（48 并发；socket 优先由 `WifiNetworks.socketFactoryForLocalAddress` 返回的 Wi‑Fi Network SocketFactory 创建，无则绑定 `localIp` 源地址）；命中首个开放端口即返回 `CameraEndpoint(source="scan")`。回退扫描只用于有互联网的路由器/STA 兼容场景或网关无 PTP 服务时。
4. 连接触发（R26）：**App 打开/冷启动不自动扫描、不自动连接**（`MainViewModel.init` 只刷新本地图库）；用户点击「搜索相机」后走上述相机 AP 直连网关或回退发现（发现到首个端点即自动连接）；也可点「上次连接」/发现的设备卡/USB 相机卡/空态「去连接相机」入口显式触发；失败后保底手动点卡片/「上次连接」/「搜索相机」（2026-12-22 起不再提供手动输入 IP 入口）。手动断开后回到连接页不自动扫描/重连。

### 3.2 连接与握手（`PtpIpConnection.open`）

1. 命令 socket：若 `CameraSessionManager` 通过 `WifiNetworks.socketFactoryForHost` 找到匹配的 Wi‑Fi `Network`（优先 `localAddress` 所属网络，其次同子网），由 `Network.getSocketFactory()` 创建（已绑定该网络，`wifiNetworkBound=true`）；否则退回 `Socket()` 并 `bind(localAddress)`。设置 TCP_NODELAY、KeepAlive、收发缓冲 1–2 MB → `InitCommandRequest(GUID 16B, 主机名 UTF-16LE+NUL, 0x00010000)` → 期望 `InitCommandAck(connectionId, cameraGuid, cameraName)`；`InitFail` 抛 `PtpInitFailException(reason)`。
2. **固定 650 ms 稳定等待**（ADR-011：部分尼康机身在 InitCommandAck 后立即建事件通道会复位连接）；事件 socket 用同一绑定方式 → `InitEventRequest(connectionId)` → `InitEventAck`；随后**立即在事件通道发 Probe(type 13) 并最多等 1.5 s Pong(type 14)**（无 Pong 也继续，ADR-012），事件 socket 设 `soTimeout=0` 无限阻塞读（避免无 Pong 相机空闲 12 s 被误判断线），再启动事件读线程与心跳（每 5 秒一次 Probe；事件通道任意包重置 `lastEventRxAt`，16 秒完全静默判心跳超时）。握手遇链路/超时错误自动重试一次（InitFail 不重试；SessionAlreadyOpen 换 session id 重试）。
3. `OpenSession` 使用 transaction id 0、随机 31 位 session id；若响应 `0x201E` 换 id 重试一次；随后 `nextTxId=1`。
4. 数据阶段：`dataIn(op, params, maxBytes)` 支持 `StartData(u64)` → `Data/EndData` 流式回调（64 KB 缓冲），校验 txId、声明长度、`EndData` 后才接受 OK；`GetObject` 单文件上限 8 GB；控制包最大 64 MB；单帧最大 2 GB。命令通道上的 Ping/事件在等待期间被应答/分发。
5. 错误语义：PTP 错误码作为返回值（非异常），传输/协议/超时异常关闭 socket 并通过 `onLinkLost` 通知一次；`close(closeSession=true)` 尽力发 CloseSession（150 ms 抢锁 + 800 ms 超时），配对/重连前用 `closeSession=false`。

### 3.3 配对状态与两种形态（ADR-008；仅当相机要求时触发）

- 主路径（相机 Wi‑Fi AP / 智能设备模式）通常**无需主机配对**，且列表优先（ADR-011）：首次连接直接 `GetDeviceInfo` + `listMedia`，不发送 `0x952B`；只有列表被拒（`CameraAccessException`）或返回空且模式 UNKNOWN 时，才关闭并重开全新会话，把 `0x952B` 作为 OpenSession 后第一笔发送探测主机配对；只有返回有效配对提示时才进入配对弹窗（兼容「连接到计算机 / 连接到 PC」STA 模式）。手动「重新配对」直接在新会话先发 `0x952B`。
- 已配对判定：`prefs.isCameraPaired(cameraGuidHex)`；`0x935A` 确认成功后即写入（此时相机已记住本机 GUID，即使相机重启网络导致重连稍慢，下次连接也应跳过配对探测），之后成功重连并列出媒体时会再次写入；未探测配对而直接列表成功时也写入。设置中已移除身份重置入口（ADR-014：`AppPreferences.resetHostIdentity` 与对应界面删除）。
- 需要探测配对/手动重新配对时，在**新会话 OpenSession 后第一笔**发 `0x952B`：
  - 返回 `u32 n + n 个 0..9 字节` → `PairingPrompt.EnterCode(code)`；UI 要求输入相机屏幕显示的 n 位数字，本地比对一致才发 `0x935A(param=0x2001)`；成功后等待事件 `0x4008`（最长 8 秒），随后不 CloseSession 直接断开。
  - 非数字 → `decodePairingText` 解析 UTF-16（优先从偏移 8）→ `PairingPrompt.CameraConfirm(text)`；用户点「我已在相机确认」后等待 8.5 秒、发 `0x935A`，非 OK 重试 2 次（1.5 秒间隔）后断开。
- 重连循环：最多 12 次、间隔列表 1.2–2.5 秒、**总预算 30 秒**（每次尝试 connect 超时 ≤2.5 秒、handshake 超时 ≤8 秒，均按剩余预算截断）；每次全新 transport + OpenSession + `GetDeviceInfo` + `listMedia`；成功即 `Connected` 并自动切到「相机」页。失败进入 `Failed`，保留端点供重试。确认中界面提供「取消配对」，取消会原子地中止确认/重连并回到 `Idle`。
- `InitFail(1)` → 提示“这台相机已绑定其他设备”并指导在相机上重建配置文件（`needsReset=true`）。
- 列表访问失败或空未知列表且本次会话尚未探测配对（例如相机处于「连接到计算机」配对向导、或 App 有配对记录但相机配置被重置）→ 关闭并重新 OpenSession、强制先探测配对；仍无入口则报错/接受空列表。

### 3.4 断线自愈

- **重连不变量**：重连过程中新建的 transport 只有在 `GetDeviceInfo`（及所需列表）完成后才通过 `finishConnected` 发布为 `activeTransport`。因此重连期间的再次掉线不会被 `handleLinkLost` 当作“当前活动连接中断”而取消重连协程，而是由重连循环自身的异常分支关闭该临时 transport 并重试。`handleLinkLost` 也不取消已在运行的自动重连 job；新 job 取得 `connectMutex` 后以 `activeTransport !== lost` 判断是否仍需处理。
- 非手动断开时 `handleLinkLost` 启动自动重连（最多 4 次，退避 0.6/1.2/2/3 秒，总预算 20 秒），沿用原相册列表与模式（由 `restoreMode` 恢复），成功则 `Connected`；失败 `Failed`。
- `TransferEngine` 断链时调用 `reconnectForTransfer()`（最多 4 次，0.5/1/1.8/2.5 秒，总预算 25 秒），与自动重连由 `connectMutex` 串行化，先到者完成，后到者看到已连接直接返回。
- **手动断开/取消配对**：`disconnect()`/`cancelPairing()` 在主线程只置位 `manualDisconnect`、清空活动引用与状态（`Idle`）并把 socket 关闭放到 IO 协程（最多约 950 ms 的 CloseSession 不阻塞 UI）；所有进行中的连接/配对/重连步骤在挂起点之后检查 `manualDisconnect`，不会再把状态改回 `Connected` 或 `Failed`。手动断开后返回「连接」页不会触发自动扫描/自动重连，需用户显式点「搜索相机」或发现卡片。

### 3.5 USB 连接（PTP over USB，ADR-016）

**调研依据**：见 `doc/context/nikon-usb-research.md`（E12/E13）。Z6II USB 为 Still Image 类 PTP 设备（VID `0x04B0`，VID+PID+class 6 识别），USB 上支持 `0x1001–0x100b`、`0x101b`、`0x90c4`、`0x9421`、`0x9431`、`0x9434`、`0x9530`，**不提供 `0x9805`**；无 `0x952B/0x935A` 主机配对。

1. **设备发现与授权（`usb/UsbCameraManager.kt`）**：`UsbManager.deviceList` 过滤：优先接口 `class 6 (STILL_IMAGE) & subclass 1 & protocol 1 (PIMA 15740)` 且含批量 OUT+IN 端点；尼康 VID 设备若无此接口则仅回退 `class 6` 或 `vendor-specific (0xFF)` 且含批量 IN/OUT 的接口（排除 mass storage/audio/HID 等）；列表按尼康设备优先排序，`connectUsb(null)` 也优先选尼康设备。向 `MainViewModel.usbCameras` 发布 `UsbCameraDevice(deviceId, vendorId, productId, deviceName, productName, displayName, hasPermission, isNikon)`；动态注册（`RECEIVER_NOT_EXPORTED`）`ACTION_USB_DEVICE_ATTACHED/DETACHED` 与自有授权 action 广播；授权用 `UsbManager.requestPermission(device, PendingIntent.getBroadcast(... FLAG_UPDATE_CURRENT | (SDK>=31 ? FLAG_MUTABLE : 0), requestCode=deviceId, Intent(action).setPackage(pkg)))`，授权结果回调主线程；**60 秒未收到结果或设备拔出时自动结束挂起授权并回调 false**，弹出/拒绝/无设备/超时均给中文提示（不卡在「等待 USB 授权…」）。
2. **打开管道**：`openPipe(endpoint)` 按 `deviceId` 重新取 `UsbDevice`（缺失=已拔出；未授权=提示重新授权）→ `openDevice` → `claimInterface(intf, force=true)` 解除内核驱动占用 → 返回 `AndroidUsbPtpPipe`（`bulkTransfer` 调用的 OUT 完整写出、IN 单次最多 `PtpUsb.MAX_TRANSFER=16384` 字节；IN 返回 0 时重试一次以容忍空包；`close()` 释放接口并关闭连接）。
3. **PTP/USB 传输（`protocol/PtpUsbConnection.kt`）**：
   - 容器：12 字节小端头 `length(u32, 含头)|type(u16: 1 Command/2 Data/3 Response)|code(u16)|txId(u32)`；Command ≤ 5 参数（12+4n）；Data 容器 `length-12` 为载荷；Response 最多 5 参数。
   - `open()`（持有 `commandLock`，避免与并发 `close()` 交错）：`OpenSession(sessionId)` txid=0；若返回 `0x201E SessionAlreadyOpen` → 用当前 txid 发送 `CloseSession` 后重新 `OpenSession`（再失败则抛 `PtpSessionOpenException`，由 `CameraSessionManager` 按既有 `SESSION_ALREADY_OPEN` 重试分支新建管道再试）；成功后 `nextTxId=1`。命令容器发送使用 `min(timeout, writeTimeoutMs=10 s)`。无 InitCommand/事件通道/650 ms 等待/心跳。
   - `command(opcode, params)`：发 Command；循环读容器：`Response` 解析返回（校验 txid），意外 `Data` 则按 length 丢弃后继续等待。
   - `dataIn(opcode, params, maxBytes, onData)`：发 Command；读到 `Data`（校验 txid、`declared <= maxBytes`）则从内部 16 KB 缓冲循环 `onData` 流式吐出（`onData` 抛 `IOException` 映射 `PtpSinkException`）；随后读 `Response` 返回 `PtpDataResult(code, txId, params, received, hadDataPhase)`；**数据阶段收到 error Response（相机拒绝对话不发 Data）直接返回错误码**，链路保持可用。`length` 超过 `0x7FFF_FFFF`、txid 不匹配、重复 Data、非预期类型均判 `PtpProtocolException` 并断开链路。
   - 缓冲：`inBuf(16 KB)` 承接 `bulkIn` 返回的任意分片（短包/多容器粘连），`readExact` 读满 12 字节头/响应体；载荷直接从缓冲回调 `onData` 不二次拷贝。
   - `close(closeSession)`：尽力（150 ms 抢锁、800 ms 超时）发 `CloseSession` 后关闭管道；`failLink` 保证 `onLinkLost` 只回调一次；`notifyExternalLinkLost(reason)` 供拔出广播调用。
4. **会话编排（`CameraSessionManager`）**：`PtpTransport` 抽象取代 `PtpIpConnection` 字段；`connect()` 整体在 `Dispatchers.IO` 上执行（关闭旧传输/在途 `bulkTransfer` 绝不阻塞主线程；USB 拔出事件收集也切到 IO）。`createTransport` 按 `endpoint.isUsb` 构造 `PtpUsbConnection(pipe, guid=UsbCameraIdentity.guid(vid,pid,serial ?: displayName ?: deviceName), cameraName=displayName, host=deviceName, onLinkLost=handleLinkLost)` 或原 `PtpIpConnection`；`openTransport` 统一重试一次（InitFail 不重试、SESSION_ALREADY_OPEN 换新管道重试）。USB 连接跳过 `0x952B` 配对探测/配对重开会话分支、不写配对记录与「上次连接」、`rePair`/`rePairFailed` 等价重连；`currentEndpoint` 在连接开始即记录，失败卡「重试连接」对 USB 重新打开同一端点；`handleLinkLost`/`refresh`/`reconnectForTransfer` 失败提示按 `endpoint.isUsb` 切换为 USB 排查文案；`onUsbDeviceDetached(deviceId)` 匹配当前 USB 端点时通知传输层断链，**显式拔出立即置 Failed（USB 提示，不空转 4 次重连）**，传输 I/O 中断仍走既有自动重连（设备仍在可恢复）。`WiFiPerfLock` 仅在当前会话端点非 USB 时持有（传输/重连期间按 `session.lastEndpoint` 判定，断线重连不提前释放）。
5. **媒体与传输复用**：`NikonCameraClient(val transport: PtpTransport)` 的列表/缩略图/方向/查看器/下载逻辑零改动即适用于 USB：标准优先（`0x9805` → `0x1008` + 目录递归）→ 直读兜底（`0x9434/0x9421/0x9431`）；`0x90C4`→`0x100A`→`0x9530`；`0x101B`（8 MB）→`0x9431`→`0x1009`；查看器 256 KB/512 KB 头 + 区间读 + 1 MB 分块升级；`TransferEngine` 队列/暂停/取消/续传/批次汇总完全复用。
6. **连接页（`ConnectScreen`）**：紧凑头部（`statusBarsPadding` 后单行标题「连接相机」+ 右侧设置按钮，下一行副标题：默认「Wi‑Fi 无线直连 · USB 高速传输 · 原图快传 · 断点续传」，USB 已连接时只显示「USB 高速传输 · 原图快传 · 断点续传」（R25）；不再叠放 TopAppBar 与大标题）；三项快捷入口「搜索相机」（Wi‑Fi）/ **USB 连接相机**（等待授权时显示进度与「等待 USB 授权…」）/「上次连接」（`History` 图标 + 相机名 + 右侧 `labelLarge` primary「快速连接」）统一 54 dp 高、`large` 圆角、`titleMedium` 主文案与 20 dp 图标，间距 10 dp（R25）；检测到 USB 相机时在「USB 相机」分区显示卡片（USB 图标、设备名、右侧「USB 连接」/等待授权），点击按 deviceId 连接；无设备点击按钮弹 Snackbar「未检测到 USB 相机：…」；R30 起检测到 USB 相机（`usbCameras` 非空）时 Wi‑Fi 入口锁定：副标题只留 USB-only 文案，「搜索相机」按钮与「上次连接」卡禁用置灰（图标/「快速连接」文字用 onSurface 38%），「发现的设备」卡禁用置灰，引导卡只保留「USB 有线连接（更快）」说明与 USB 三步（隐藏 Wi‑Fi 三步与兼容脚注）；`MainViewModel` 在 USB 相机列表由空变非空时取消进行中的 Wi‑Fi 扫描并清空 `DiscoveryUiState`，`startScan` 在 `_usbCameras` 非空时直接返回；失败卡对 Wi‑Fi 端点禁用置灰「重试连接 / 重新配对 / 重新搜索」（USB 端点仍可重试）；未检测到 USB 时引导卡保留 Wi‑Fi 三步并在分隔线下显示「USB 有线连接（更快）」说明与三步；已连接卡对 USB 显示「标准 PTP 模式 · USB 连接」，底部提示改为「传输期间请保持 USB 数据线连接，并让相机保持开机。」（不再提 Wi‑Fi，R25）；失败卡对 USB 隐藏「重新配对」与「重新搜索」。
7. **模拟器/测试**：`MockUsbPtpCamera` 实现 `PtpUsbPipe` 与 Z6II 风格操作集（可配 `propListSupported`、`standardPartialEnabled`、`inChunkSize`、`failNextDataAfter`、`forceNextSessionAlreadyOpen`）；`PtpUsbConnectionTest` 9 项覆盖第 3/4/5 条的主要路径与错误分支（见验收 A13）；另加 1 项 USB 遥控（`0x1016` data-out + 取景/对焦/拍摄/录像，见 §3.6）。

### 3.6 遥控控制模块（R23 / ADR-017；调研见 `doc/context/snapbridge-control-research.md`）

**协议层（纯 JVM）**

1. **data-out**：`PtpTransport.dataOut(opcode, params, data, timeoutMs): PtpResponse`。
   - `PtpIpConnection`：锁内 `nextTxId++` → `OperationRequest(DataPhase=2 Out)` → `StartData(type 9, txId + u64 总长)` → `Data(10)/EndData(12, txId + 分片 ≤64 KB)` → 读取 `OperationResponse`（期间处理 Probe/Event，错误码原样返回）；异常经 `failTransaction` 断开并按链路失败处理。
   - `PtpUsbConnection`：`Command` 容器 → `Data` 容器（12 字节头 type=2、code=opcode、同 txId、length=12+len、载荷）→ 读取 `Response`；`writeContainer` 循环 `pipe.bulkOut`（`AndroidUsbPtpPipe` 内部分块 16 KB）。
2. **`protocol/RemoteControl.kt`**：
   - `DevicePropDesc.parse(code, data)`：解析 `code(u16) type(u16) getSet(u8) factory current form(...)`；GetSet=1 可写；支持 INT8/UINT8/INT16/UINT16/INT32/UINT32；form 0/1（min/max/step）/2（u16 count + 值列表，上限 1024）；`choices()` 枚举或展开 ≤512 的区间；`encode(value)` 校验可写、取值合法后输出小端标量。
   - `LiveViewFrame` / `parseLiveViewFrame`（R24 更新）：`extractJpeg` 取 SOI..EOI；若帧头 major∈1..2 且 whole 合理，读 big-endian `whole(16/18) display 宽高(20/22) display 中心(24/26) JPEG 宽高(28/30)`；显示域有效（display 宽高在 whole 内且中心推导的原点在 whole 内）时取 display 域，否则按 N-link 实测口径回退「JPEG 居中放在 whole 中」域，再否则 whole 域或默认 4000×3000；`afCoord(nx, ny)` 映射 `left + nx*width` 并限幅到 whole-1；解析 AF 区块（43 模式、44 计数、45 选中、46 跟踪；48 起每项 4×u16 宽高与中心，v1 上限 42 / v2 上限 64，越出 whole 域的槽位视为残留丢弃；角色：跟踪 > 选中主体 > 主体 > 主控制 > 次控制 > 首个），以 `NormalizedRect` 相对显示图像域输出 `cameraAfArea = ((center ± w/2 − left)/width, (center ± h/2 − top)/height)`。
   - `ShutterValues`：0x500D 档位表（1/4000..1/2.5 + 0.5s..30s，1/3 档两位有效数字）、`formatStd`（B门/T门/自动/分数/秒）、`matchStd(seconds)`（对数最近档）、`parseNikonPacked`/`packNikon`（0xD100 高 16 分子/低 16 分母，按档位标称秒数还原最简分数）。
   - `RemoteValues`：光圈 f/x、ISO（自动/Lo）、曝光补偿 ±x.x EV、拍摄模式（M/P/A/S/AUTO）、白平衡（标准 1–7 + 尼康 0x8010–0x8013 标签）；`remoteErrorText` 错误码中文说明。
   - `ExposureModeRules`（R31）：`isModeGated(code)` 标记快门槽位（`0x500D`/`0xD100`）与光圈（`0x5007`）；`lockReason(code, programMode)`：M(1) 不锁；A(3) 锁快门；S(4) 锁光圈；P(2) 与 AUTO(0x8010) 锁快门+光圈；未知/缺失模式不锁（仅听相机 GetSet）；锁定返回中文原因「P/A/S/AUTO 档自动控制」，否则 null。`RemotePropertyState` 新增可选 `lockReason: String?`（默认 null）承载该原因。
   - `RemoteControlClient`：`loadProperties()`（顺序：拍摄模式、快门[0x500D desc + 0x1015 0xD100]、光圈、ISO、曝光补偿、白平衡；不支持的属性不返回）、`setProperty()`（重读 desc 校验后 `0x1016`；快门双写 `0x500D`+`0xD100` 并回读 5% 容差确认，不符给拨盘提示）、`startLiveView()`（OK/DeviceBusy 接受）、`endLiveView()`、`fetchLiveView()`（解析帧或返回错误码/文案）、`afDrive()`、`touchFocus(nx, ny, frame)`（`0x9205` → 150 ms → `0x90C1`）、`capture(autofocus)`（`0x90C1` → 1.2 s → `0x9207 [0xFFFFFFFF,0]` → `0x2006` 单参 → `0x2005` `0x100E [0,0]`，忙重试 ≤5×350 ms）、`startMovie()/stopMovie()`（best-effort `0x9435` + `0x920A/0x920B`）。等待时间与模拟测试可注入（`afSettleMs`、`afAreaSettleMs`）。（R31 更新）`loadProperties()` 先读 `0x500E` 拍摄模式，对模式控制槽位按 `ExposureModeRules` 置 `writable = desc.writable && lockReason == null` 并附 `lockReason`；`setProperty()`/`setShutter()` 在 `ExposureModeRules.lockReason(code, 当前模式) != null` 时直接返回 `AccessDenied (0x200F)` 中文提示（如「当前拍摄模式下不可调整：A 档自动控制」），不下发 `0x1016`/`0xD100` 写入。
3. **`NikonCameraClient` / `CameraSessionManager`**：新增 `getDevicePropDesc/getDevicePropValue/setDevicePropValue/startLiveView/endLiveView/getLiveViewImage/afDrive/afDriveCancel/changeAfArea/capture/startMovieRecording/endMovieRecording/changeApplicationMode`；会话层在 `Dispatchers.IO` 调用 `RemoteControlClient`，把异常映射为 `RemoteOpResult(false, message)`（不抛出到 UI），链路异常仍由传输层触发自动重连。

**Android 控制层（`remote/RemoteControlManager.kt`）**

- `RemoteUiState(phase: IDLE/STARTING/LIVE/ERROR, message, frame: ImageBitmap?, properties, propertiesLoading/Loaded, capturing, focusing, movieBusy, recording, busyProperty, shutterAutoFocus, selfTimerSeconds, countdown, focusPoint, cameraAfArea: NormalizedRect?)`。
- `enter()`：已连接且非传输中 → `generation++`、STARTING、启动 `runLiveView(gen)`；若 `isTransferring` 只显示「传输进行中：请先在『传输』页暂停或等待完成后再使用遥控拍摄」。`leave()`：`entered=false`、`generation++`、取消取景/属性/自拍任务、重置状态（保留自动对焦开关与自拍档位），异步 `join` 后停止录制（如有）、`0x9202`、若本次有拍摄则刷新相册。`abort()`：会话非 Connected 时仅本地清空（不做 I/O），重连成功且仍在遥控页则 `enter()`。
- `runLiveView`：先 `join` 上一次 shutdown → `0x9201` → LIVE → 并发加载属性 → 逐帧循环：若 `capturing/focusing/movieBusy/busyProperty != null` 或处于拍摄保护窗口则 60 ms 后跳过；否则 `remoteLiveViewFrame()` → 成功则解码（上限 1280 px）并更新 `frame`（**固定 3:2 取景框，不随帧尺寸变化**），同时把帧头 `cameraAfArea`（非空时）写入状态作为相机回显对焦框 → 失败：`OK` 空帧 120 ms 重试；`0x2019/0xA004/0xA00B/通用` 分类重试（NotLiveView 6 次、其余 25 次，180 ms 间隔）超限进入 ERROR 并尽力 `0x9202`；硬错误立即 ERROR。
- `setProperty(code, value)`：`busyProperty=code`（暂停拉帧）→ 在 `opLock` 内执行 `remoteSetProperty` + 整组重读（无论成败）→ 失败 Toast → 清除 busy。`tapFocus(nx, ny)` / `afDrive()`：`focusing=true`，`tapFocus` 记点击点 `focusPoint` 并清空 `cameraAfArea`（等待相机新回显），完成后恢复并 Toast 失败原因；`tapFocus` 不再因 `busyProperty != null` 直接返回。**`opLock`（`Mutex`，R31）**：串行化「写入 + 整组重读」、`remoteTouchFocus`、`remoteAfDrive`、`remoteCapture`、`remoteStartMovie/remoteStopMovie` 与属性刷新；参数写入进行中触发的对焦/触摸对焦/拍摄/录像协程排队等待写入完成后再执行（不丢弃、不与重读交错），`runLiveView` 仍按既有 `capturing/focusing/movieBusy/busyProperty` 条件暂停拉帧。`capture()`：自拍档位>0 时先倒计时（每秒更新 `countdown`，离开取消），然后 `doCapture`（`capturing=true`、保护窗口 4 s、完成 Toast「已拍摄」、0.7 s 后释放、保留 1.2 s 保护）；离开后完成的拍摄 1.5 s 后补一次相册刷新。`toggleRecording()`：`movieBusy` → 开始/停止 → 状态与 Toast（失败附视频模式提示）。`toggleAutoFocus()` / `cycleSelfTimer()`（0→2→5→10→0）。
- **资源协调**：根界面在 `isTransferring || liveViewActive || recording` 时 `FLAG_KEEP_SCREEN_ON`；`MainViewModel` 在 `isTransferring || liveViewActive` 且非 USB 时持有 `WiFiPerfLock`（`distinctUntilChanged` 避免帧更新重复触发）。

**UI（`ui/RemoteControlScreen.kt`）**

- 未连接：TopAppBar「遥控拍摄」+ 空态「尚未连接相机」+「通过 Wi-Fi 或 USB 数据线连接相机后，可在这里实时取景、遥控快门并调整曝光参数。」+「去连接相机」（与相机页未连接空态同句式，R39）。
- 已连接：TopAppBar（标题 + 「相机名 · 实时取景中/遥控相机」+ 刷新参数按钮）；固定 3:2 取景框（R34 起直角，原 `large` 圆角）（黑底、`ContentScale.Fit`；按帧位图宽高计算 fit 后实际显示图像矩形：点击只在矩形内归一化、黑边忽略 → `tapRemoteFocus`；对焦框优先画相机帧头回显的 `cameraAfArea`（按显示矩形定位，最小 36 dp），无回显时画点击点 44 dp 暖金描边框；左上状态 Chip：实时取景/自拍倒计时/拍摄中…/REC 录制中；左下「正在对焦…」；中央倒计时大数字；非 LIVE 时半透明覆盖层：STARTING 转圈+文案 / IDLE+ERROR 原因与「开启实时取景」或「重试」按钮）；提示行「点击实时取景画面可移动对焦点并自动对焦」；操作行「对焦」56 dp tonal 圆形按钮、「快门」88 dp 主色圆形按钮（拍摄中显示转圈）、「录制/停止」56 dp 圆形按钮（录制中 errorContainer + Stop 图标）；Chip 行「快门自动对焦」「自拍: 关/2s/5s/10s」；「拍摄参数」卡片（标题+刷新；加载中转圈；未取景提示先开启实时取景；空列表提示相机不支持；R25 起为 Lumia 风格水平拨盘：顶部 `ParameterDialRow` 一排 6 个圆形参数旋钮（按属性码映射 `PhotoCamera/ShutterSpeed/CameraAlt/Iso/Exposure/WbSunny` 图标 + 紧凑当前值（模式取首字母 A/P/S/M/AUTO）+ 名称；选中项 `primaryContainer` + 2 dp primary 描边/主色文字；只读项右下 16 dp 锁标；写入中旋钮内转圈；点选切换当前参数）；下方 `ParameterDial` 大号水平弧形拨盘（`DIAL_RADIUS=108 dp`、`DIAL_HEIGHT=156 dp`、步进 14°、半扫掠 60°：浅弧轨道、居中档长刻度 `primary` 高亮、相邻/远处刻度按距离渐隐并含 1/3 细分刻度、弧顶固定暖金三角指针与圆点、底部居中 `headlineSmall` 读数；横向拖动 26 dp/档让刻度随手指旋转、松手弹簧吸附最近档位，点击刻度按 `atan2` 角度直接跳到该档；`LaunchedEffect(currentIndex,busy)` 在相机值外部变化/失败回弹时动画回中；仅当吸附档位与相机当前值不同才经 `0x1016` 写入，写入期间禁用并显示「写入中…」，不可调项显示锁与锁定原因（`lockReason ?: "只读"`，如「A 档自动控制」，旋钮锁标 contentDescription 同步为锁定原因）不可拖动，无候选值只读显示当前值，相机当前值不在枚举内时前置合成首项且回选不写；R31 起「对焦/快门/录制」忙态仅含 `capturing/focusing/movieBusy/countdown`，参数写入 `busyProperty` 不再禁用或置灰这些按钮（避免每次调参时闪灰），写入期间触发的对焦/拍摄由 `opLock` 排队执行）。

## 4. 媒体路径设计（`NikonCameraClient`）

### 4.1 句柄获取与模式探测

- `0x1004 GetStorageIDs`（失败不致命）。
- `0x1007 GetObjectHandles` 候选参数依次尝试：每张卡 `(sid,0,0)`、`(sid,0,0xFFFFFFFF)`，全局 `(-1,0,0)`、`(-1,0,0xFFFFFFFF)`、`(0,0,0)`；去重；`0x2013 StoreNotAvailable` 立即上抛为「存储卡不可用」。
- **标准优先**：先试 `0x9805 GetObjectPropList(0xFFFFFFFF,0,0xFFFFFFFF,0,0)` 批量属性；有命中则构建对象，仅对缺项调用 `0x1008 GetObjectInfo`；`0x1008` 返回的目录（format 0x3001/0x3000 或 associationType≠0）用 `0x1007(storageId,0,dirHandle)` 递归展开（最多 128 个目录/20000 对象）。若批量无命中且前两个 `0x1008` 被拒（AccessDenied/NotSupported），判定「标准被锁」。
- **直读探测**：过滤媒体句柄前缀（`0x09/0x0A→RAW`、`0x29/0x2A→JPEG`、`0x59/0x5A/0x61/0x62/0x65/0x75→视频`）；取前 2 个媒体句柄用 `0x9431(h,0,0,4096,0)` 探测有数据；`0x9434(storageId,0,0)` 批量大小/时间，缺失用 `0x9421` 补；名称为 `DSC_<h&0xFFFF>.<ext>` 占位；大小必须 >0 才收录。
- 两条路径均失败：按错误码给出访问被拒/模式不支持/存储不可用提示。
- 排序：拍摄时间降序、再按 handle 降序；`captureTime` 优先拍摄日期，其次修改日期；解析 `yyyyMMdd'T'HHmmss` 与 `yyyy:MM:dd HH:mm:ss`。

### 4.2 缩略图、查看器高清图与照片信息

| 场景 | 数据来源 |
|---|---|
| 网格缩略图（标准） | `0x90C4` 大缩略图（Z6II 实测 640×424、无 EXIF）→ `0x100A GetThumb`；方向由 `NikonCameraClient.getOrientation` 读原图 32 KB 前缀（标准 `0x101B` / 直读 `0x9431`）解析 EXIF Orientation，再用 `ThumbnailStore` 按 1–8 旋转/翻转；`.ori` 旁文件缓存，已有旧缩略图缺旁文件时补取一次 |
| 网格缩略图（直读兼容） | 读文件头（`0x9431`，≤256 KB）→ `DirectPreviewParser` 找内嵌 JPEG 区间 → 选 8–400 KB 最大者 → 区间超头再 `0x9431` 读取；无内嵌且整文件在头部则用主图；方向同取原图 EXIF |
| 相机查看器（未下载）· 快速预览 | `CameraSessionManager.fetchViewerPreview`：JPEG 读 256 KB 头 → `DirectPreviewParser` 解析 MPF APP2 → 只按区间读取最大内嵌预览（Z6II 1620×1080、658–754 KB）；RAW 读 **512 KB 预览头**（`PREVIEW_HEAD_BYTES`，覆盖 Z6II 约 289 KB 处的 SubIFD）→ `pickRawFastPreview` 取中间档内嵌预览（Z6II 1620×1080、964 KB）；小文件整图即预览时记为 `fullResolution=true`；返回字节 + 主文件头 EXIF（`withFallback` 合并内嵌预览 EXIF） |
| 相机查看器（未下载）· 后台原图升级 | `CameraSessionManager.fetchViewerFull`：当前页停留约 400 ms 后调用，JPEG 以 **1 MB 分块**（`VIEWER_CHUNK_BYTES`）`0x101B` 拉完整原图（失败切 `0x9431`；`shouldContinue` 在每块前检查，滑动即弃且不回退请求）；RAW 取最大内嵌 JPEG（Z6II 6048×4024、3.0 MB，`readRangeWithProgress` 进度）；视频/其它回退 `0x90C4`（若只返回小图则**不覆盖**已有清晰预览）；失败保留快速预览 |
| 相机查看器（已下载）/本地查看器 | `LocalGalleryRepository.loadFullImage`：R33 起非 RAW 图片优先 `ImageDecoder` 按目标尺寸直接解码（长边 ≤1920 px，`info.size` 已按 EXIF 方向，`setTargetSize` 保持比例，`ALLOCATOR_SOFTWARE`，`setOnPartialImageListener { false }` 截断文件回退），单次解码应用方向且无中间位图/缩放/旋转拷贝；失败回退 `ThumbnailStore.decodeSampled(open, 1920, orientation)`（原幂等采样 + 方向）与 MediaStore 帧；RAW 用 **512 KB 头**提取最大内嵌 JPEG（Z6II 6048×4024）并按 EXIF 方向解码；视频用 MediaStore 帧；EXIF 详情一并解析；NEF 缺失 PixelX/Y 时用 `jpegDimensions` 从全尺寸内嵌预览 SOF 补齐。随后 `loadHdImage` 解码全分辨率位图 |

- 本地视频播放（R25 引入，R27 优化）：`LocalViewer` 的视频页使用 `LocalVideoPage`——`AndroidView` 包裹系统 `VideoView`（不新增依赖；按 `LocalMedia` 宽高比适配，宽高未知回退 16:9）；`onPrepared` 后页面处于当前页且无弹窗时自动 `start()`。**平滑进度（R27）**：`VideoPlaybackClock`（`ui/VideoPlaybackClock.kt`，纯 Kotlin）以「锚点位置 + 单调时钟流逝」外推——播放中每 16 ms 更新 `positionState`（R32 改为 `MutableIntState` 仅在 `PositionTimeLabel` 与 `VideoProgressSlider` 内读取，不再重组合 `LocalVideoPage` 的 `BoxWithConstraints`/`AndroidView`/覆盖层）驱动滑块（`LaunchedEffect(playing, prepared)` 内循环），每 250 ms 读取 `VideoView.currentPosition` 校准：`|偏差| ≤ 150 ms` 时每次只修正 ≤ 8 ms（不跳变），`> 150 ms` 立即 `reset` 重锚（seek/恢复/缓冲）；`onPrepared`、完成、重播重置时钟，拖动/点按（`seeking=true`）期间跳过外推，松手从 state 读取最新 `positionMs` 作为目标 `seekTo` 并重置时钟；`onCompletion` 将位置置为 `durationMs`、`ended=true`。**精简控制条（R27）**：`VideoPlaybackControls`（`Row`，宽度=视频框宽）——36 dp 播放/暂停/重播 `IconButton`（图标 22 dp，白）；当前/总时长 `labelMedium` 等宽数字（`fontFeatureSettings="tnum"`，最小宽 34 dp）分列滑轨两侧；`VideoProgressSlider` 用 Material3 `Slider` 的 `thumb`/`track` 插槽：12 dp 主色圆点（`SliderState.isDragging` 时 `animateFloatAsState` 缩放 1.35×，150 ms 标准缓动）、3 dp 圆头细轨道（主色已播放 + 白色 24% 未播放，无停止点/刻度），Slider 自带 48 dp 最小触控热区与无障碍语义。`VideoView.seekTo(int)` 在 Android 上等价 `SEEK_PREVIOUS_SYNC`（落点为前一个关键帧；`BUNNY_TEST.MP4` 仅 0 s / 8.33 s 两个关键帧时早期目标会落到 0 s，属平台 API 行为；时钟会在下一次校准重锚到实际位置）；画面中央暂停/重播 `Surface(onClick)` 大按钮与全画面 `detectTapGestures` 切换播放/暂停；播放完成显示重播；滑离该页/打开照片信息/删除确认时暂停；`DisposableEffect` 停止并释放；`onError` 显示「无法播放该视频」，底部「打开/分享/删除」保留。
- 查看器解码：`ThumbnailStore.decodeSampled` 以长边决定 2 的幂 `inSampleSize`（6048×4024 → sample 2 → 3024×2012 → 缩放 ≤目标长边；查看器基础图 R33 起 1920 px，原 2560）再应用 EXIF 方向，作为基础位图；**全分辨率位图** `ThumbnailStore.decodeHighRes(bytes|open, orientation, minLongSide)` 仅选取能真正超过基础长边的 2 的幂 `inSampleSize`（Z6II 24.3 MP 为 sample 1 = 6048×4024），并按 `Runtime.maxMemory()` 剩余堆估算（含方向旋转临时副本 + `max(16 MB, maxHeap/8)` 余量（R32），必要时先 `System.gc()`）决定是否允许，放不下自动退到更小档或放弃；`ViewerImage.hdBitmap` 仅保留给当前页（切页/关闭查看器即丢弃），`ZoomableImage` 仅在 `基础长边 × 适配比例 × 缩放 > 基础长边`（即继续放大就会拉伸基础位图）时切换到 `hdBitmap`，适配视图始终使用干净降采样的基础位图；最多保留 3 个条目（当前 + 相邻）；预取只取相邻页的快速预览、不拉原图，且传输进行时不预取。R32 起 `LocalViewer`/`CameraViewer` 的当前页 `ViewerImage` 与各 pager 页图片用 `derivedStateOf` 按 key 订阅，邻页预取/升级进度不重组合当前页；`closeViewer` 取消 viewer worker、清除 `hdBitmap` 并在 450 ms（关闭动效 320 ms 共享边界 + 150 ms 淡出之后）释放 `_viewerImages` 全部位图，避免关闭后常驻数十 MB。
- 查看器加载状态机（`MainViewModel`）：`ViewerImage(bitmap, hdBitmap, thumb, loading, progress, error, exif, fullResolution, upgrading, upgradeProgress, settled)`；`drainViewerQueue` 按「已请求页的快速预览优先 → 当前页升级」挑选工作；`focusViewer` 给新页塞入网格缩略图占位、清掉旧错误并剥离非当前页 `hdBitmap`；预览阶段失败/解码失败给出重试；后台升级若被滑动取消保持 `settled=false`（滑回重试），若失败则置 `settled=true` 保留清晰预览不再重拉。
- 查看器打开过渡与订阅粒度（R33）：`LocalViewer`/`CameraViewer` 用 `Box(fillMaxSize)` + `LocalWindowInfo.current.containerSize`（`LocalDensity` 转 dp）计算 `detailHeight`，不再用 `BoxWithConstraints`（避免子组合把整页内容推到 measure/draw 阶段二次组合）；`HorizontalPager` 去掉 `beyondViewportPageCount = 1`，首帧只组合当前页（邻页数据仍由 `focusCameraViewer`/`focusLocalViewer` 在 ViewModel 预取，翻页时组合即用已就绪数据）；分页 `LaunchedEffect` 用 `drop(1)` 忽略初始 `currentPage`，不再重复 `setViewerIndex`/`focusViewer`。`ViewerInfoSheet.rows` 改为 `() -> List<Pair<String,String>>`，`InfoDetailsReveal` 只在 `progress > 0`（展开）时读取 `viewerImages`；直方图下沉为 `ViewerHistogram` 叶子（按 `imageKey` `derivedStateOf` 取 `bitmap ?: hdBitmap ?: thumb` 再交给 `PhotoHistogramPanel`）；`rememberHistogram` 同 key 升级时保留旧 `HistogramData` 直到新值计算完成（换图才重置），避免过渡中直方图淡出重入。本地打开时主预览结果受 360 ms 过渡门控（按系统动画时长缩放）约束；邻居预览与 HD 升级 700 ms 后开始；本地 JPEG 用 `ImageDecoder` 单次目标尺寸解码（1920 px）。
- 查看器 UI：占位/首图阶段在底部显示小胶囊「正在加载预览… / 正在加载原图 N%」（不遮暗、不居中挡图）；后台升级显示「正在加载原图 N%」小胶囊；错误时底部显示重试。
- 查看器底部信息面板（R29）：相机与本地查看器共用的 `ViewerInfoSheet` 取代原「顶栏右上角信息按钮 + `ModalBottomSheet`」——顶部居中 32×4 dp 把手（`onSurfaceVariant` 40%），随后是可裁切的明细区、概要区（文件名 `titleMedium`/大小 `labelLarge` 主色/`InfoPills`）与操作区；概要区与操作区固定在屏幕底部。明细区由 `InfoDetailsReveal` 按 `progress`（0 收起…1 展开）设置 `height = detailHeight * progress` + `clipToBounds` 渲染，`progress > 0` 时才组合 `PhotoInfoRows`（`titleLarge`「照片信息」+ 原 `PhotoInfoSheet` 全部行，`verticalScroll` 可滚动），收起时无障碍树无隐藏明细节点。`ViewerInfoPanelMotion`（纯 Kotlin）提供 `progressAfterDrag`（像素位移按明细高度 1:1 映射并钳制 0–1）与 `settleTarget`（甩动速度 ≥125 dp/s 按方向吸附，否则 ≥0.5 展开）；`ViewerInfoSheetState` 用 `Modifier.draggable(Vertical)` 施加于把手与概要/操作区（不拦截按钮点击），松手以 `animate` 吸附：展开 300 ms emphasized-decelerate、收起 250 ms standard。`detailHeight = (maxHeight - 360.dp).coerceIn(180.dp, 600.dp)`（`BoxWithConstraints` 取屏幕可用高度，预留状态栏/顶栏/概要/操作区/导航栏），展开时 `InfoSheetScrim` 以 `36% × progress` 黑色遮罩压暗画面与直方图（顶栏保持在前）。展开期间 `BackHandler(enabled = expanded)` 先 `collapse()`（注册在根查看器返回处理之后生效）；`HorizontalPager` 的 `userScrollEnabled = !zoomed && !expanded`；`LocalVideoPage` 的 `active = 当前页 && !expanded && !confirmDelete`（沿用展开暂停语义）；切页/收起时 `scrollState.scrollTo(0)` 复位明细滚动、`sheetState.reset()` 收起。所有 `PhotoInfoSheet`/`rememberModalBottomSheetState`/信息按钮与 `Icons.Rounded.Info` 引用移除，行数据（`cameraInfoRows`/`localInfoRows`）不变。
- `ExifReader`：支持 JPEG APP1 Exif 与 TIFF/NEF 头；IFD0（Orientation/Make/Model/Software/ExifIFD/GPS IFD 指针）、ExifIFD（DateTimeOriginal、OffsetTimeOriginal、ExposureTime、FNumber、ISO、FocalLength、FocalLength35mm、ExposureBias(SRATIONAL)、ExposureProgram、MeteringMode、Flash、WhiteBalance、ColorSpace、LensModel、Body/LensSerial、PixelX/Y）与 GPS IFD（纬度/经度度分秒 + S/W 符号、海拔 + ref）；`PhotoExif.withFallback` 合并主文件头与内嵌预览 EXIF（主字段优先、方向取主图）；所有偏移越界安全，截断前缀只取可解析字段。
- `DirectPreviewParser`：TIFF/EXIF IFD 遍历（SubIFDs、ExifIFD、JPEGInterchangeFormat/Length、MakerNote `Nikon\0`+4 字节+TIFF 头、`0x0011 PreviewIFD`）、MPF（`MPF\0` TIFF，`0xB002` MPEntry 表）、JPEG 主图按段走到 SOS 后在熵数据中找 EOI、以及嵌套封闭 JPEG 段扫描；限制区间 ≤6 MB；`PREVIEW_HEAD_BYTES=512 KB` 供查看器/本地 NEF 预览解析（网格缩略图仍用 256 KB `HEAD_BYTES`）；`pickRawFastPreview` 选「明显小于最大内嵌预览且大于网格档」的中间预览。Z6II 实测：JPEG 内嵌 640×424 + 1620×1080（MPF），NEF 内嵌 640×424（MakerNote PreviewIFD）+ 1620×1080 + 6048×4024（IFD0 SubIFD，IFD 位于 ~289 KB）。
- `0x9530`：type 0 失败才试 type 1；偏移 0 起每块 10,240 字节，首次响应的第 2 个参数为预览总长（≤32 MB）；成功后粘滞可用，失败粘滞不可用（作为旧回退保留在 `NikonCameraClient`）。
- 缓存（R32 更新）：`ThumbnailStore` 磁盘缩略图（SHA-1 文件名 + `.ori` 方向旁文件，`cacheDir/camera_thumbs_v1`）+ 内存 LRU（相机 16 MB、本地 24 MB）；`LruCache.entryRemoved` 驱逐回调 `onCameraEvicted/onLocalEvicted` 同步从 UI 缩略图 map 移除对应键（不再维护第二份 60 项 map），`clearMemory`/`clearDisk` 与设置页缓存大小都在 IO 上执行（`clearThumbCache` 为 suspend + `NonCancellable`）；查看器图由 `ViewerImage` map 管理（上限 3 个条目，含缩略图占位/基础位图/当前页全分辨率位图/进度/错误/EXIF/是否原图/升级状态），关闭查看器 450 ms 后清空。
- 本地缩略图（R26 引入，R32 优化）：`LocalGalleryRepository.loadThumbnail(uri, sizePx, mimeType, isRaw)` 对图片/RAW 不再直接用系统 `MediaStore.loadThumbnail`——优先复用 `LocalMedia.mimeType`（空白才回退 `resolver.getType`），JPEG/HEIF 读文件头 128 KB 解析 bounds 与 EXIF Orientation 后按预计算 `sampleSize` 单次打开源流 `ThumbnailStore.decodeSampled(open, maxOf(sizePx, 512), orientation, sample)` 解码（失败再回退两次打开的标准路径）；RAW（NEF/TIFF）直接读 512 KB 预览头，用 `DirectPreviewParser` 取最大内嵌 JPEG 并按 EXIF 方向解码（缩略图与查看器同一来源、保持真实宽高比）；视频或源解码失败才回退 `resolver.loadThumbnail`。网格侧 `FadeInThumbnail` 按 `ContentScale.Crop` 等价的源矩形直接 `drawImage(bitmap, alpha)` 铺满方形单元格并淡入（不再用 `Crossfade` 常驻层）；`LocalScreen`/`CameraGalleryScreen` 在 `LaunchedEffect(id, epoch)` 内 suspend 请求缩略图，失败 id 记入 `localThumbsFailed`/`cameraThumbsFailed`，刷新按钮/清缓存/epoch 变化时重试。

## 5. 传输引擎（`TransferEngine`）

### 5.1 任务与状态

`QUEUED → PREPARING → DOWNLOADING → (RETRYING ⇄ DOWNLOADING) → PUBLISHING → COMPLETED`；旁路 `PAUSED`（从 QUEUED 或进行中分块边界进入，可 `resume` 回 QUEUED）与 `FAILED`。**取消不再产生任务状态**：`cancel` 直接移除任务并删除 `.part`（ADR-014）。任务 ID = `cameraKey|handle|size|fileName`；已完成不重复入队；失败可重试（保留 `.part`）、暂停可继续（保留 `.part`）、两者再次入队等价于重新排队。

**本次传输批次（`batchIds`）**：引擎用 `LinkedHashSet` 维护当前批次；`enqueue/retry/retryAllFailed/resume` 加入任务前，若当前批次已无「进行中/排队/已暂停」任务则清空旧批次再新建，否则并入。`cancel/remove/clearFinished` 把移除的任务移出批次。`emit` 产出 `TransferSnapshot(batchTaskIds, batchBytesDone, batchTotalBytes, batchProgress)`，UI 顶部与汇总卡只统计批次内任务，不累加历史（ADR-014）。

### 5.2 下载算法

```
open sink(.part) → existing = sink.length
if size>0 && existing>=size → PUBLISHING
elif size<=0 → downloadWhole
elif mode==DIRECT → chunked(NIKON_EX)
else → chunked(PARTIAL_101B) → NeedWhole? → downloadWhole

chunked(method):
  chunk=8MB, reconnectLeft=4
  loop until existing==size:
    cancelRequested → Cancelled；pauseRequested → Paused
    requested = min(chunk, size-existing)
    try fetch(method, offset=existing, requested, timeout=30s) → sink.append + progress
      OK:
        if wrote==0 → FAILED
        existing += wrote
        if wrote < requested → chunk = max(512KB, wrote)
      PTP error:
        rollback partial chunk
        DEVICE_BUSY → 退避 0.4s×n，最多 6 次
        INVALID_OBJECT_HANDLE → FAILED
        PARTIAL_101B → 切 NIKON_EX 继续同偏移
        NIKON_EX + DIRECT → chunk>512KB ? chunk/=2 重试 : FAILED
        NIKON_EX + STANDARD → NeedWhole
    catch sink write error → FAILED（不重试）
    catch protocol/link error → cancel/pause 检查优先；否则回滚/保留字节后重连续传；耗尽则 FAILED
```

- **整文件回退** `0x1009 GetObject`：每次从头写；失败重试 2 次（可重连）；OK 时校验写入长度（已知大小必须相等）；不支持 >2 GB 续传但可整文件下载；暂停后继续会从头重下。
- **暂停**：`pause(taskId)` 对 QUEUED 立即置 PAUSED；对进行中置 `pauseRequests`，在分块边界（或异常分支/发布前）返回 `Outcome.Paused`，任务转 PAUSED，`bytesDone = sink.length()`，保持 `.part`；`resume` 将 PAUSED 改回 QUEUED 并 `kick()`，重新打开同一 `.part` 续传；PAUSED 不占 `activeCount`、`isTransferring=false`（释放屏幕常亮与 Wi‑Fi 锁），`hasActiveOrQueued()=false`。
- **取消（清理）**：`cancel(taskId)` 对 QUEUED/PAUSED/FAILED 立即移除任务、移出批次并调用 `sinkFactory.deletePartial()` 删除 `.part`；对 PREPARING/DOWNLOADING/RETRYING/PUBLISHING 置 `cancelRequests`（并清除 pause 请求），worker 在分块边界/异常分支/发布前检查到后调用 `sink.discard()`（关闭并删除 `.part`）、移除任务与批次项；COMPLETED 忽略（用 `remove` 移除记录）。不保留「已取消」任务与续传入口。
- **清理**：`clearFinished` 移除 COMPLETED/FAILED 记录并移出批次，`FAILED` 任务的 `.part` 一并删除。
- **进度/速度**：`onBytes` 单调更新 `bytesDone`；2 秒滑动窗口用 `nanoTime` 采样计算速度；80 ms 节流 emit；重连/切换任务时清空窗口；`TransferSnapshot` 汇总当前活动数与批次字节/进度。
- **UI 协作**：`snapshot.isTransferring` 为真时根界面加 `FLAG_KEEP_SCREEN_ON`；缩略图与查看器预览在传输期间等待（每 300/250 ms 轮询）避免抢占单命令通道。

### 5.3 落盘与发布

- 临时文件：`filesDir/pending/<cameraKey>_<handle>_<size>_<安全文件名>.part`（`AndroidDownloadSink`，`RandomAccessFile`，支持 append/truncate/discard）；文件名带相机 key、句柄与大小，避免不同相机复用句柄/文件名时误续传旧数据；启动时清理超过 14 天的 `.part`。进度回调直接 `append`，失败时按语义保留或截断；`AndroidDownloadSink.discard()` 关闭句柄并删除 `.part`；`AndroidDownloadSinkFactory.deletePartial()` 按同一命名规则删除未打开的 `.part`。
- 发布：`publish()` fsync 后复制到 `MediaStore.Images.Media`（图片/RAW）或 `MediaStore.Video.Media`（视频）的 `VOLUME_EXTERNAL_PRIMARY`，`RELATIVE_PATH=Pictures/NikonST/`，`IS_PENDING=1→0`；重名 `name (n).ext`；失败删除刚插入行并保留 `.part`；成功后删除 `.part`。
- 查询：`MediaStore.Files` 过滤 `RELATIVE_PATH LIKE 'Pictures/NikonST/%'` 且 MIME 为 image/video，`DATE_TAKEN` 优先、否则 `DATE_MODIFIED`。

## 6. UI 设计（Material 3）

### 6.1 设计 token

- 单一强调色：暖金（暗色 primary `#F2D24B` / 亮色 primary `#6A5B00`，容器 `#554700`/`#F7E36A` 等），中性面为暖调炭黑/暖纸白（`surfaceContainerLowest..Highest` 完整 MD3 角色）。语义色仅 error 系用于失败。无外部字体（系统默认），无动态取色（品牌一致）。
- 应用图标（`res/drawable/ic_launcher_*`，108dp 自适应图标）：背景层为纯黑底（`#070805`）+ 以 (54,54) 为中心、半径 48 的尼康黄径向渐变光晕（`#D0A71C` → `#6E580E` → `#070805`，对应 `startColor/centerColor/endColor`）；前景层为唯一前景——白色单线 Z 描边（`M34.5,40.6 H73.5 L34.5,67.4 H73.5`，`strokeWidth 5.9`、圆头圆角，视觉宽约 45 / 高约 33，最外点距中心约 26.6 < 33 安全半径，无描边、无对焦框）；单色层为同一 Z 路径纯白（无光晕，供 Material You 主题图标着色）。通用单线 Z 造型，不复刻尼康双斜线 Z 标志、不使用大面积黄底（R35 / ADR-029，替代 ADR-014 的旧相机图标视觉）。
- 形状（`MaterialTheme.shapes`）：extraSmall 6 dp / small 10 / medium 14 / large 20 / extraLarge 28 dp；卡片 `large` 20 dp、弹窗 `extraLarge` 28 dp、查看器底部面板顶部 28 dp（`AppShapes.viewerSheet`）；网格单元与缩略图 `AppShapes.cell` 12 dp、照片角标/信息胶囊 `AppShapes.badge` 8 dp、Chip/状态胶囊 `AppShapes.pill` 50。
- 字号（`AppTypography`，R26 补全 `labelSmall`）：`headlineMedium` 28 Bold（仅传输速度/自拍倒计时等 hero 数字）、`headlineSmall` 24 Bold（遥控拨盘读数）、`titleLarge` 22 SemiBold（**全应用页面标题**/卡片主标题）、`titleMedium` 16 SemiBold（卡片标题/快捷入口/查看器文件名）、`titleSmall` 14 SemiBold（任务名/分节标题/列表强调）、`bodyLarge` 16、`bodyMedium` 14、`bodySmall` 12（页面副标题/说明）、`labelLarge` 14（按钮/胶囊数值）、`labelMedium` 12（控件标签）、`labelSmall` 11 Medium（角标/信息胶囊/时间）。
- 尺寸与间距令牌（`AppDimens`，R26）：页面水平 16 dp（`PageHorizontal`）、卡片内边距 18 dp（`CardPadding`）、区块间距 16 dp（`SectionGap`）、条目间距 10 dp（`ItemGap`）、三个快捷连接入口高 54 dp（`QuickActionHeight`）、标准按钮高 48 dp（`ButtonHeight`）、图标 16 dp（`IconSmall`：Chip/行内）、18 dp（`ButtonIcon`：标准按钮前导）、20 dp（`QuickActionIcon`：54 dp 入口/前导）、网格边距 12 dp / 间隙 8 dp / 底部 24 dp（`GridEdge`/`GridGap`/`GridBottom`，R31 由 4/3/16 调大）、直方图浮层圆角 14 dp（`CellCorner`/`AppShapes.cell`，R31 由 12 调大；R34 起仅用于直方图浮层，网格格/缩略图/查看器/取景画面等图片组件均为直角）、网格自动隐藏滚动条 4 dp 宽 / 最小 thumb 28 dp / 滚动停止后 900 ms 隐藏（`GridScrollbarWidth` 与 `AutoHideScrollbar`，R31）、直方图面板 112×60 dp（`HistogramWidth`/`HistogramHeight`）。
- 覆盖层固定色（`AppOverlays`，R26；图片/取景框上不随主题的四组透明黑 + 白字 + 唯一语义红）：`badge` 黑 64%（RAW/视频/文件角标）、`scrim` 黑 46%（已下载遮罩）、`chip` 黑 55%（取景 Chip/视频播放按钮）、`panel` 黑 60%（直方图/倒计时/状态胶囊/视频控制）、`viewport` 黑 72%（取景未开启遮罩）、`unselectedFill` 黑 35%（未选选择圈）、`focusRing` 白 90%（选择圈描边）、`onOverlay` 白 / `onOverlayMuted` 白 72%、`recording` `#E53935`（REC 与录制状态）。
- 动效令牌（`AppMotion`，R26）：时长 `Short2=100`/`Short3=150`/`Short4=200`/`Medium1=250`/`Medium2=300` ms；缓动 `StandardEasing` = cubic-bezier(0.2,0,0,1)、`StandardDecelerateEasing` = (0,0,0,1)、`StandardAccelerateEasing` = (0.3,0,1,1)、`EmphasizedDecelerateEasing` = (0.05,0.7,0.1,1)、`EmphasizedAccelerateEasing` = (0.3,0,0.8,0.15)。
- 共享组件（`ui/Components.kt`，R26）：`AppTopBar`（所有页签 `TopAppBar`：`titleLarge` 标题 + `bodySmall` onSurfaceVariant 副标题 + 统一操作区；相机页用 `titleContent` 传入状态点 + 相机名）、`SectionTitle`（`titleSmall` 主色分节标题：设置分组与连接页「USB 相机 / 发现的设备」）、`EmptyState`（76 dp 圆形图标底 + `titleLarge` 标题 + `bodyMedium` 说明 + 主按钮）。连接页因紧凑单头部不使用 `TopAppBar`，但标题/副标题/间距沿用同一 typography 与 `AppDimens` 令牌。
- 组件使用：`TopAppBar`（统一经 `AppTopBar`）、`NavigationBar/NavigationBarItem`、`BadgedBox/Badge`、`Card/ElevatedCard/OutlinedCard`、`FilterChip`、`AssistChip`、`Filled/Outlined/TextButton`、`FilledTonalButton`、`OutlinedTextField`、`AlertDialog`、自定义 MD3 `Dialog`、`ModalBottomSheet`（设置/照片信息标题统一 `titleLarge`）、`LinearProgressIndicator(progress lambda)`（轨道用 MD3 默认 `surfaceContainerHighest`）、`CircularProgressIndicator`、`SnackbarHost`、`HorizontalDivider`、`DropdownMenu`。
- R26 统一前的偏差修正记录：连接页标题 28 sp → 22 sp、副标题 `bodyMedium` → `bodySmall`；相机页标题 16 sp → 22 sp；设置弹层标题 24 sp → 22 sp；标准按钮高度 46/48/52 → 48 dp、快捷入口 54 dp 保持；按钮前导图标 17/18/20 → 18 dp（快捷入口 20 dp 保持）；相机/本地/传输网格与缩略图圆角 12 dp、间隙 3 dp、边距 4 dp 统一；进度条轨道 `surfaceVariant` → 默认 `surfaceContainerHighest`；硬编码 `Color.Black.copy(alpha…)`/`Color(0xFFE53935)` → `AppOverlays`。

### 6.2 页面结构

| 页签 | 关键内容 | 关键交互 |
|---|---|---|
| 连接 | 底部页签图标（5 个）：连接 `WifiTethering`、相机 `PhotoCamera`（相机机身造型）、**遥控 `SettingsRemote`（遥控器造型）**、传输 `SwapVert`、本地 `PhotoLibrary`（图库叠片造型，与相机图标区分）。紧凑头部「连接相机」（`titleLarge` 22 sp，R26）+ 设置按钮 / 副标题（`bodySmall`；默认「Wi‑Fi 无线直连 · USB 高速传输 · 原图快传 · 断点续传」；USB 已连接时「USB 高速传输 · 原图快传 · 断点续传」，R25）（[`NikonStRoot`](NikonStRoot) 的 Scaffold `contentWindowInsets=0`，状态栏 inset 仅由各页 TopAppBar / 连接页 `statusBarsPadding` 处理一次）；状态卡（Connected/Busy/Failed；Wi‑Fi 连接只显示访问模式「尼康直读模式/标准 PTP 模式」，USB 追加「· USB 连接」，不展示 IP/端口）；搜索相机 / **USB 连接相机**（等待授权时进度）/ 上次连接卡（名称或「相机」，无 host:port 行，`History` 图标 + 右侧「快速连接」）三入口统一 54 dp 高、`titleMedium` 主文案与 20 dp 图标（R25）；检测到 USB 相机时「搜索相机」「上次连接」（及「发现的设备」卡）禁用置灰、副标题只显示 USB-only、引导卡仅 USB 部分、触发扫描被守卫拦下（R30）；USB 相机卡片（检测到 PTP USB 设备时；仅相机名 + 连接操作，无 VID/PID/「高速传输」副标题）；发现设备卡（Wi‑Fi；副标题仅来源如「Wi‑Fi 扫描」）；扫描进度（「检测到相机 Wi‑Fi，正在直接连接相机…」「已发现相机」等，无地址）+网段 Chip；引导卡（Wi‑Fi 三步无地址，第 3 步 R26 改为「在 Z 中点击「搜索相机」」+「USB 有线连接（更快）」说明与三步）；状态卡切换用 MD3 Fade Through（R26） | **打开 App 不自动扫描/连接（R26）**；点「搜索相机」才发起发现/直连；点卡片/「上次连接」/发现的设备连接；USB 授权弹窗后连接；失败重试/重搜（USB 不显示重新配对；失败提示无 IP/端口）；设置齿轮 |
| 相机 | `AppTopBar`（主色状态点 + 相机名 `titleLarge`、模式·文件数·总大小 `bodySmall`、刷新、更多）；筛选 Chip+全选；日期分组 3 列网格（R31：12 dp 边距 / 8 dp 间隙；R34 起图片格直角，原 14 dp 圆角；日期标题内边距 start 4 / top 14 / bottom 6 dp，文字左缘对齐 16 dp 页面边距；网格右侧 4 dp 自动隐藏滚动条，滚动或位置变化时淡入 200 ms、滚动停止 900 ms 后淡出 200 ms，内容不足一屏或首帧/恢复位置时不显示；`LazyGridState` 由 `NikonStRoot` 持有，打开查看器返回/切页签返回保持滚动位置）；选择圈/已下载角标/RAW·视频角标（`AppOverlays.badge`）；已下载项覆盖半透明灰黑遮罩（`AppOverlays.scrim`）与「已下载」勾标、RAW/视频角标，并隐藏选择圈/复选框；未下载项显示选择圈；R26 动效：缩略图 Crossfade、选择圈底色/描边颜色过渡、勾选/已下载徽标缩放淡入、遮罩淡入、刷新图标与进度条淡入淡出、筛选变化条目 `animateItem()` | 点图→查看器；点未下载项选择圈/长按→选择；已下载项长按无动作、「全选」与底部全选跳过已下载；本地删除（App 内删除或刷新本地发现缺失）后该格恢复可勾选/可重下（R25）；多选后底部栏（R26 滑入/滑出 + 淡入淡出）→下载 |
| 遥控 | `AppTopBar`「遥控拍摄」（`titleLarge` 22 sp）+「相机名 · 实时取景中/遥控相机」+ 刷新参数；3:2 实时取景框（状态 Chip/相机回显或点击对焦框/倒计时/非 LIVE 覆盖层）；对焦/快门/录制按钮（R31：忙态不含 `busyProperty`，调参期间保持原色可用不闪动）；「快门自动对焦」「自拍」Chip；「拍摄参数」卡片（`CardPadding` 18 dp；顶部一排 6 个圆形参数旋钮 + 下方 Lumia 风格水平弧形刻度拨盘，选中主色高亮/只读或模式锁定锁标（`lockReason`，如「A 档自动控制」）/写入中进度，R25；R26 旋钮选中底色/描边/图标颜色 200 ms 过渡、切换参数横向滑动淡入淡出、倒计时数字缩放淡入；Chip/遮罩/录制红取 `AppOverlays`） | 进入自动开启实时取景、离开自动停止；点击画面（仅在 fit 后图像区域内）移动对焦点并自动对焦，对焦框跟随帧头相机回显 AF 区域；快门（支持自拍倒计时；拍摄中禁用并保留上一帧）；对焦按钮；录制/停止；点选旋钮切换参数、拖动拨盘旋转吸附或点击刻度跳档（吸附到不同值才写入并整组重读，忙时禁用显示「写入中…」，失败回弹；R31：A 档快门/S 档光圈/P 与 AUTO 的快门+光圈按 `ExposureModeRules` 锁定不可拖动、标题行显示锁定原因，切换拍摄模式后整组重读即时解锁/上锁）；写入期间触发对焦/快门/触摸对焦由 `opLock` 排队执行；错误覆盖层「重试」 |
| 传输 | `AppTopBar`（标题 + 「本次传输 x / y 项」）；任务列表项 `animateItem()`（R26）；进度条默认轨道色；本次批次汇总卡（速度/状态/批次进度条/完成计数/正在下载或已暂停文件）；筛选 Chip（全部/进行中/未完成/已完成）；任务卡（缩略图、状态行、进度条、字节，进行中/排队显示暂停+取消，已暂停显示继续+取消，失败显示清除+重试，已完成显示移除记录） | 暂停/继续/取消并清理/重试/移除记录；重试全部失败；清除已结束；点已完成→本地查看器 |
| 本地 | `AppTopBar`（计数/总大小/路径 + R37 时间线开关：刷新按钮左侧「时间线」`Switch`，整行 `toggleable` + `Role.Switch`、高 48 dp、默认开启，`AppPreferences.local_timeline` 持久化，无照片时不显示；开启时按日期分块显示——日期标题 `LocalEntry.Header` + 3 列网格，关闭时无日期标题、全部照片按时间顺序连续 3 列网格，照片格 key 均为 `lc:<id>`）；日期分组 3 列网格（R31：12 dp 边距 / 8 dp 间隙；R34 起图片格直角，原 14 dp 圆角、日期标题内边距与相机页一致、右侧 4 dp 自动隐藏滚动条、`LazyGridState` 由 `NikonStRoot` 持有使查看器返回保持滚动位置；缩略图 Crossfade、条目 `animateItem()`；**R26：源文件按 EXIF 方向解码的真实宽高比缩略图 + `ContentScale.Crop` 铺满方形单元格，无黑边**；视频角标 `AppOverlays.badge`） | 点图/视频→本地查看器（照片有共享元素放大/收回动效（R26；R28 仅当前页参与、`RemeasureToBounds` 保证打开/返回裁切连续）；视频页内置 `VideoView` 播放：自动播放、播放/暂停、可拖动进度条、当前/总时长、中央暂停/重播按钮、滑离暂停，R25；R27 进度条 16 ms 外推平滑移动 + 12 dp 圆点/3 dp 细轨道/36 dp 按钮，拖动圆点放大 1.35×）；查看器内打开/分享/删除 |

- 查看器（相机/本地）：黑底 + 顶栏（返回/文件名/序号，颜色取 `AppOverlays.onOverlay/onOverlayMuted`；**R29 起移除右上角信息按钮**，不再有 `Icons.Rounded.Info`）+ **R26 照片页右上角半透明直方图面板**（`PhotoHistogramPanel`：`AppDimens.HistogramWidth×HistogramHeight` 112×60 dp、`AppShapes.cell` 圆角、`AppOverlays.panel` 黑 60% 底，位于顶栏下方 `statusBarsPadding + top 60 dp + end 12 dp`；对当前位图 96×96 采样、`computeHistogram` 64 档 RGB 归一化（忽略透明像素，峰值跳过 0/255 极值箱）、Canvas `BlendMode.Screen` 绘制 R/G/B 面积与基线；位图变化重算、淡入缩放 200 ms；视频页不显示）+ `HorizontalPager` 左右滑动切换上一张/下一张（**无左右箭头按钮**）+ 每页 `ZoomableImage`（占位缩略图不遮暗，底部小胶囊提示「正在加载预览…/正在加载原图 N%」或后台升级进度；双指缩放 1–5×、双击 2.5×/复位（**R26 以 250 ms 标准缓动动画**）、放大后单指平移；未放大时单指滑动交给 Pager；放大超过基础位图分辨率时切换全分辨率位图；照片按 fit 后真实图片矩形布局在居中 Box 内，手势层仍覆盖整页；**本地照片页仅当前页（`page == currentIndex`）的图片挂 `sharedBounds`（key `local-photo-<id>`，`ResizeMode.RemeasureToBounds`，320 ms emphasized-decelerate）与网格单元格共享元素**——`HorizontalPager` 的 `beyondViewportPageCount = 1` 仍会预加载邻页，但邻页不挂共享 key，避免邻图连带动画（R28）；查看器 fit 图片 Box 内 `Image` 使用 `ContentScale.Crop`（静止时 Box 宽高比=照片宽高比，Crop=Fit；过渡中按动画矩形逐帧重测量，打开从方形格子裁切平滑展开、返回完整照片平滑收回，无中心放大裁切跳变与留白，R28）；关闭时反向收回；R34 起网格与查看器图片均直角（共享边界全程无圆角 clip）；相机页无共享元素仅淡入淡出）+ 底部面板（`AppShapes.viewerSheet` 顶部 28 dp；文件名 `titleMedium`、大小 `labelLarge` 主色、信息胶囊（R25 起不含「左右滑动切换」提示）、操作区；R26 相机下载操作区 5 态 AnimatedContent 淡入淡出、标准按钮 48 dp/18 dp 图标；**R29：底部面板改为可上滑展开的信息面板**——顶部 32×4 dp 把手 + 明细区（`height = detailHeight × progress` 裁切跟随，展开后 `verticalScroll` 可滚动）+ 固定底部概要区与操作区；`detailHeight = (maxHeight − 360 dp).coerceIn(180 dp, 600 dp)`；把手与概要/操作区竖直 `draggable`（50% 进度或 125 dp/s 甩动吸附，展开 300 ms emphasized-decelerate / 收起 250 ms standard）；展开时 36% 遮罩、明细覆盖画面、顶栏与直方图留在上方；展开期间返回键先收起、`HorizontalPager` 禁止横滑、视频页暂停；收起时明细不组合）。相机查看器操作区随任务状态变化：下载原图 / 进行中（进度 + 暂停 + 取消下载 + 传输队列）/ 已暂停（进度 + 继续下载 + 取消 + 队列）/ 失败（继续下载 + 传输队列）/ 已保存（查看本地原图）。本地查看器：照片页 `ZoomableImage`，视频页 `LocalVideoPage`（系统 `VideoView` 播放控制见 §4.2，R25）；打开/分享/删除（确认弹窗）。
- 照片信息明细（R29 起由底部概要面板上滑展开，不再使用 `ModalBottomSheet`；标题 `titleLarge`）：文件名、类型、大小、分辨率（按 EXIF 方向，附 MP）、拍摄时间（优先 EXIF DateTimeOriginal，含秒与时区偏移）、相机/厂商/镜头、快门、光圈、ISO、曝光补偿、曝光程序、测光模式、闪光灯、白平衡、焦距、等效焦距、色彩空间、固件/软件、GPS（如有）、状态或位置（**R26 起不展示机身序列号与镜头序列号**）；数据来自当前查看器图的 `PhotoExif`（加载完成后实时出现）；本地/相机查看器共用。展开/收起状态由 `ViewerInfoSheetState` 持有（`progress` 驱动明细高度与遮罩，`expanded` 驱动返回键/翻页锁定/视频暂停）。
- 配对弹窗：数字形态（标题、相机名、说明、4 位数字输入、错误提示、取消/确认配对）；确认中显示 spinner + 阶段文案 + 「取消配对」；相机形态显示相机文本（等宽字体卡片）+ 「我已在相机确认」。
- 连接失败卡：`needsReset` 提示重建相机配置；有上次端点时提供「重试连接」「重新配对」「重新搜索」，无端点时提供「重新搜索」。
- 去重与手动断开：已下载（完成任务或本地同名同大小副本）的照片在批量/单张下载时自动跳过并提示；手动断开后不自动扫描/重连，回到连接页仅显示搜索/上次连接/发现卡片。
- 设置底部面板（MD3，ADR-014）：标题「设置」+ 分区小标题（titleSmall / primary）+ `ListItem` 列表。**外观**：`SingleChoiceSegmentedButtonRow` + `SegmentedButton`（跟随系统 / 浅色 / 深色，选中带勾选图标；选择立即生效并写入 `SharedPreferences.theme_mode`，`NikonStRoot` 据此切换 `NikonStTheme` 与状态栏明暗）。**存储**：`ListItem`「下载文件路径」副标题等宽 `内部存储/Pictures/NikonST`；`ListItem`「缓存管理」副标题「缩略图缓存已占用 X」+ `FilledTonalButton`「清理」。**关于**：`ListItem` Z / 版本（`BuildConfig.VERSION_NAME`）+ `ListItem` 开发者 seagazer / 主页 github.com/seagazer（点击用系统浏览器打开）/ 联系方式 lifeflowon@gmail.com（点击打开邮件）+ 说明与第三方声明正文。已删除：本机名称编辑、GUID 展示/重置、连接方式、相机热点速度、传输策略。
- 系统返回（`BackHandler`）：查看器→关闭查看器；相机页有选择→清空选择；其他页签→回到连接页签；连接页再按退出应用。
- 文案：简体中文；主引导按相机 Wi‑Fi 流程（「连接至智能设备 → Wi‑Fi 连接 → 建立 Wi‑Fi 连接」→ 手机 WLAN 连 SSID/密码 → 打开 App）；兼容说明保留「连接到计算机（连接到 PC）」双写法；错误提示围绕相机 Wi‑Fi 保持连接、勿自动切移动数据与相机等待画面给出下一步。未连接相机时各页（相机相册/遥控空态）统一使用「通过 Wi‑Fi 或 USB 数据线连接相机后，…」说明两种连接方式（R39）；Wi‑Fi 扫描无网络/未发现相机状态与 USB 连接失败提示补充另一方式（「或改用 USB 数据线连接相机」/「或改用 Wi‑Fi 连接」）；本地/传输空态只描述页面内容并提供「去连接相机」入口，不限定连接方式。

### 6.3 交互动效设计（Material 3，R26）

动效目标：用运动表达层级与空间关系（哪一页、哪个元素变成了什么），默认克制、无装饰性动效；全部沿用 M3 motion tokens（`AppMotion`）。下表为「场景 → 动效 → 参数/规范依据 → 代码位置」的分析结论（✅ 本轮新增，➖ 既有保持）：

| 场景 | 动效 | 参数 / MD3 依据 | 位置 |
|---|---|---|---|
| ✅ 底部页签切换（连接/相机/遥控/传输/本地） | Shared Axis X：内容随方向横移短距离 + 交叉淡入淡出 | 位移 8% 宽度；进入 fadeIn 210 ms 延迟 90 ms（emphasized-decelerate 滑入 300 ms）；退出 fadeOut 90 ms + emphasized-accelerate 滑出 300 ms | `NikonStRoot` tab `AnimatedContent` |
| ✅ 本地照片 网格→全屏查看器 | Container transform：仅当前照片用共享元素放大到查看器实际图片矩形 / 收回格子；背景/其余 UI 淡入淡出；其他网格照片与邻页不参与（R28）；R32 起仅当前过渡格（`localSharedCellId`，关闭后保留 450 ms）挂 `sharedBounds`，普通滚动不再为每个格子录制 GraphicsLayer | `SharedTransitionLayout` + `sharedBounds`，`ResizeMode.RemeasureToBounds` + 两侧 `Crop` 绘制（每帧按动画矩形重测量，裁切连续），320 ms emphasized-decelerate；进入 200 ms 延迟 60 ms / 退出 120/150 ms；R33 起退出 fade 用 keyframes 在 120/150 ms 到达全透明后保持到 360 ms（`VIEWER_SWITCH_DISPOSE_HOLD_MS`）再销毁页面，避免网格/查看器在 320 ms 共享变形中段被销毁造成丢帧；关闭反向收回 | `SharedTransition.kt`、`NikonStRoot`、`LocalScreen`（`FadeInThumbnail` 承载）、`ViewerScreen.ZoomableImage` |
| ✅ 相机查看器 / 视频页打开关闭 | 仅淡入淡出（无共享元素） | 同 `viewerSwitch` 过渡 | `NikonStRoot` |
| ✅ 相机多选 ↔ 普通底部栏 | 竖向滑入/滑出 + 淡入淡出 | 进入 fadeIn 200 ms + slideIn 260 ms emphasized-decelerate（1/3 高度）；退出 fadeOut 100 ms + slideOut 180 ms emphasized-accelerate | `NikonStRoot` bottomBar `AnimatedContent` |
| ✅ 连接页状态卡（Idle/Connecting/Connected/Failed/Pairing） | Fade Through | 退出 fadeOut 90 ms + scaleOut 0.92；进入延迟 90 ms fadeIn 200 ms + scaleIn 0.92→1 emphasized-decelerate；`contentKey = state::class`，进度消息更新不重放 | `ConnectScreen` |
| ✅ 相机网格选择圈、已下载遮罩/徽标 | 状态变化颜色过渡 + 图标缩放 | 选择圈底色/描边 `animateColorAsState` 150 ms；勾选/已下载徽标 fadeIn 150 ms + scaleIn 0.5→1（200 ms emphasized-decelerate）/ 退出 100 ms；遮罩透明度 200 ms | `CameraGalleryScreen.CameraCell` |
| ✅ 缩略图加载 / 直方图出现（R32 调整） | 缩略图 alpha 淡入（`FadeInThumbnail`：Canvas `drawImage(alpha)`，不建层、动画只在绘制阶段读取）/ 直方图淡入缩放 | 缩略图 200 ms 标准缓动；直方图面板 fadeIn 200 ms + scaleIn 0.92→1 200 ms | `Components.FadeInThumbnail`、`LocalScreen`、`CameraGalleryScreen`、`HistogramPanel` |
| ✅ 刷新中 / 加载指示 | 图标与进度条淡入淡出 | 刷新图标 AnimatedContent 150 ms；LinearProgressIndicator AnimatedVisibility 150 ms | `CameraGalleryScreen`、`LocalScreen` |
| ✅ 列表条目增删/筛选重排（R32 调整） | `Modifier.animateItem()` 仅保留 placement 位置 spring（`fadeInSpec=null`/`fadeOutSpec=null`） | `AppMotion.ItemPlacementSpec`：spring(stiffness=StiffnessMediumLow, visibilityThreshold=IntOffset.VisibilityThreshold)。禁用默认入场/退场淡入，因为 Compose 会对每个滚动进入/离开视口的 item 触发动效（逐格淡入淡出与层动画）；数据筛选/重排仍有位置动画 | `CameraGalleryScreen`、`LocalScreen`、`TransferScreen` |
| ✅ 查看器下载操作区状态变化（可下载/下载中/暂停/失败/已保存） | 交叉淡入淡出 | 进入 200 ms 延迟 60 ms；退出 120 ms 标准缓动 | `ViewerScreen.CameraViewerActions` |
| ✅ 双击放大/复位 | 缩放与平移补间 | 250 ms 标准缓动（`AppMotion.StandardEasing`），双指缩放立即取消动画 | `ViewerScreen.ZoomableImage` |
| ✅ 遥控拍摄参数切换 / 旋钮选中 / 自拍倒计时 | Shared Axis X（拨盘切换）+ 颜色过渡 + 数字缩放淡入 | 拨盘横移 1/10 宽度 + 200/150 ms 淡入淡出；旋钮底色/描边/图标 200 ms；倒计时数字 fadeIn 150 ms + scaleIn 0.8→1（200 ms）/ 退出 100 ms | `RemoteControlScreen` |
| ✅ 本地视频进度条拖动 | 圆点滑块拖动态缩放 | `SliderState.isDragging` 时 `animateFloatAsState` 1→1.35×，150 ms 标准缓动；进度滑动由 16 ms 时钟外推驱动（不逐帧做额外动画） | `ViewerScreen.VideoPlaybackControls/VideoProgressSlider` |
| ✅ 查看器底部概要面板上滑展开/收起（R29） | 明细区高度随拖动 1:1 裁切拉出 + 遮罩随进度压暗 + 松手吸附补间 | 把手/概要区/操作区竖直 `draggable`；明细区 `height = detailHeight × progress` + `clipToBounds`（`progress > 0` 才组合明细，无隐藏语义节点）；展开 300 ms `EmphasizedDecelerateEasing`（`Medium2`）、收起 250 ms `StandardEasing`（`Medium1`）；展开时 36% 遮罩随进度淡入；内容超出时明细区 `verticalScroll` | `ViewerScreen.ViewerInfoSheet/InfoDetailsReveal/InfoSheetScrim`、`ViewerInfoPanelMotion` |
| ✅ 照片网格自动隐藏滚动条（R31，R32 简化驱动） | 滚动时淡入，滚动停止后自动淡出；缩略条随内容位置移动 | `snapshotFlow { state.isScrollInProgress }` 仅在开始/停止滚动时置 `active`（不再每个偏移 tick 创建/取消协程），停止后停留 900 ms 再淡出 200 ms；`Canvas` 在绘制阶段读取 `layoutInfo`/`firstVisibleItemIndex`/`firstVisibleItemScrollOffset`（只触发重绘不重组），几何由纯函数 `GridScrollbarGeometry.thumb` 计算（可见项/总项占比，最小 8% 且 ≥28 dp；位置 = `(firstVisibleIndex + offset/itemSize) / (total - visible)`）；初始/恢复位置不闪现 | `ui/GridScrollbar.kt`、`GridScrollbarGeometry.kt`、`Theme.kt` |
| ➖ 底部弹层（设置）、Dialog、FilterChip、NavigationBar 指示器、进度条进度、遥控拨盘吸附/弹簧、查看器滑动/双指缩放、Snackbar | 保持 Material 3 组件默认动效或既有 spring | MD3 默认 | Material3 / 既有代码 |
| ⛔ 不添加动效 | 传输速度/进度数字逐帧跳动、实时取景帧刷新、直方图采样/计算、数字计数滚动、页面级 3D/视差/粒子等装饰效果 | 高频实时数据动画会带来阅读抖动/性能开销；偏离 MD3「功能性动效」原则 | 有意省略 |

## 7. 安全、隐私与兼容性边界

- 仅申请网络相关权限（INTERNET / ACCESS_NETWORK_STATE / ACCESS_WIFI_STATE / CHANGE_WIFI_STATE / CHANGE_WIFI_MULTICAST_STATE / NEARBY_WIFI_DEVICES）；其中 `CHANGE_WIFI_STATE` 仅用于传输期间持有 `WIFI_MODE_FULL_LOW_LATENCY` Wi‑Fi 锁；无定位权限、无存储写权限（MediaStore 自持文件）、无账号、无第三方 SDK 遥测。
- USB 连接使用 Android USB Host API，清单声明 `<uses-feature android:name="android.hardware.usb.host" android:required="false" />`（不新增普通权限）；逐个 USB 设备由系统弹窗授权（`UsbManager.requestPermission`），仅在用户点击 USB 连接/卡片时请求；`claimInterface(force=true)` 独占 PTP 接口，断开/关闭时 `releaseInterface` + `close`；应用不读取/上传任何 USB 设备数据以外的内容。
- 所有照片仅在手机与相机之间传输；不上传云端；EXIF 仅本地解析用于方向显示与「照片信息」弹层；模拟器/主机 mock 仅用于开发测试。
- 无 BLE、无云端账号、无遥测；调试日志只写 logcat（默认 `log` 为空 lambda，不落盘敏感信息）。
- 兼容边界：未验证的其他机型/固件、相机 AP 的 SSID/网关 IP 与 `0x952B` 实际响应、无互联网 Wi‑Fi 下各厂商 ROM 的路由/自动切移动数据行为、后台进程存活、>2 GB 标准模式续传（会回退整文件）、STA 5 GHz 真实吞吐等见 `parked.md` 与 `assumptions.md`。

## 8. 风险与后续

1. **性能目标与真机差异**：Z6II 相机 AP 真机已跑通（L4）但实测约 1.8–2.1 MB/s（2412 MHz/54 Mbps 硬件上限），未达 ≥10 MB/s 建议目标；新增 USB 连接（ADR-016）用于绕过该无线上限：协议/列表/分段下载/失败恢复已有 L3 验证（A13），**真实 Z6II USB 枚举、授权、吞吐（P7）与拔出重连仍待 L4 真机实测（B6）**；另保留「连接到 PC」+ 手机 5 GHz 热点兼容路径待测。
2. 后台下载：按 B2 增补 ForegroundService 与任务持久化。
3. 其他体验项：本地图库按拍摄日期分组（EXIF/MediaStore DATE_TAKEN）按真机反馈增量改进（查看器内视频播放已于 R25 实现本地视频预览播放；R27 进度条改为 16 ms 锚点时钟外推 + 自定义 12 dp 圆点/3 dp 细轨道）。`VideoView.seekTo(int)` 等价 `SEEK_PREVIOUS_SYNC`，关键帧稀疏视频的拖动落点会退到前一关键帧（L3 用 10 s 样本仅 0/8.33 s 两个关键帧复现）；真实相机视频关键帧较密时落点误差预计 ≤ GOP 长度，若用户反馈落点偏差明显，可改引入 Media3/ExoPlayer（见 ADR-021 重访条件）。
4. 包体：`material-icons-extended` 可替换为少量自绘/按需图标以缩小 debug APK。
5. USB 兼容性：部分 ROM 可能自动弹系统导入/占用 PTP 接口（`claimInterface(force=true)` 失败时给出提示）；>4 GB 文件的标准 `0x101B` 32 位偏移在 USB 下同样会回退 `0x9431`（既有逻辑）；USB 相机插入后不自动弹授权，需用户点击入口。R25 的连接页「USB 已连接隐藏 Wi‑Fi 文案」仅经代码/编译验证（模拟器无 USB PTP 设备），需真机核对。R30 的「检测到 USB 相机时锁定并置灰 Wi‑Fi 入口」在模拟器上用临时 stub 注入条目核对视觉/语义与 `startScan` 守卫（代码改动未入库），真实 USB 相机接入/拔出恢复仍需真机核验。
6. **性能优化（R32 / ADR-026）**：用户反馈「页面上下滑动明显卡顿，尤其图库列表」；根因与修复见 ADR-026（逐格 `sharedBounds` GraphicsLayer、`Crossfade` 常驻层、`animateItem` 滚动淡入、整屏重组合、不可取消缩略图队列、主线程 O(N×M)/格式化/IO、关闭查看器位图常驻等）。Pixel_10（host GPU Metal）271 文件本地图库快滑 A/B：legacy janky 86.5–89.2%→12.5–26.3%，总帧中位 24.2–24.4→17.0–17.3 ms，UI 5.4→2.8–3.5 ms，RT 11.4–12.0→0.9–1.0 ms，PSS 181.6–231.7→158.4–183.8 MB，Native 73.2–98.1→52.0–61.3 MB（L3；headless 默认 SwiftShader 会把帧钉在 ~48 ms，须用 `-gpu host` 测帧率；软渲染轮次仅验证内存下降）。**真实手机（尤其大图库/真实 Z6II NEF 与 20–40 MB JPEG）上的帧率、内存峰值与 NEF 缩略图解码耗时待 L4 复测**；若仍不足，重访项：本地缩略图磁盘缓存、`ImageDecoder` 原生缩放、缩略图 RGB_565 试验（需确认画质）、列表预取窗口调优。
7. 遥控模块真机差异：真实 Z6II 的相机 AP 模式与 USB 模式是否开放 `0x9201/0x9203/0x9207/0x1016` 与 `0xD100`、取景帧率/分辨率、触摸对焦坐标、录像前置条件（视频模式/`0xD1A6`）与白平衡/拍摄模式标签映射均待 L4 真机验证（挂起 P8/B7）；若某属性/操作被固件拒绝，现有 UI 会隐藏属性或显示错误提示，必要时按真机日志调整等待时间或补充 `0x90C2`/`0x9436` 等前置序列。ADR-018 已针对用户反馈修正点击归一化（仅 fit 后图像区域）、帧头 AF 区域回显（whole→display 域、角色优先级）与参数行内滚轮，协议换算由 JVM 单测与模拟器验证（L3）；真实 Z6II 的 AF 框对齐、回显字段实际取值与滚轮手感需用户复测后回填 §4.15/P8。ADR-019（R25）进一步将参数 UI 重做为 Lumia 风格水平拨盘并在模拟器 + mock 验证拖动吸附/点刻度/单次写入（L3）；真机 PTP 写入耗时下的禁用/回弹手感与真实相机视频（MP4/HEVC/高码率）在 `VideoView` 的播放/拖动定位仍待用户复测。
