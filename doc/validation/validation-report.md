# 验证报告: NikonST 1.0

日期: 2026-12-21（含用户流程更正、真机 Z6II AP 联调成功与 5 项体验修复）。范围: 本机 JVM 测试 + Android 模拟器端到端（模拟尼康相机，默认相机 Wi‑Fi AP 风格；兼容路径为 STA 直读+配对）+ 真实手机/真实 Z6II 联调（§4.7 真机到 Mac mock 握手/OpenSession；§4.8 22:12 失败与 ADR-012 修复；**§4.9 真实 Z6II 相机 AP 端到端成功（L4）**与 ADR-013 反馈修复的 L3 验证）。新构建的 UI/EXIF 真机实际表现与 5 GHz STA 吞吐仍见 §6 挂起项。

> **流程更正说明 (user, 2026-12-21)**：主流程已由「手机开热点、相机加入」更正为「相机开启 Wi‑Fi 连接（显示 SSID/密码）→ 手机连接相机 Wi‑Fi → 打开 App」。本报告的 §4.1–§4.4 为更正后**主路径**（相机 AP 风格 mock：标准 PTP、无配对）的重新验证与截图；§4.5 保留原 STA 直读+配对兼容路径的验证记录；`independent-review.md` 是更正前快照的审阅记录，其发现均仍适用且已修复。

## 1. 环境

| 项 | 值 |
|---|---|
| 主机 | macOS arm64（Apple M5，16 GB） |
| JDK / Gradle / AGP / Kotlin | OpenJDK 17.0.20 / Gradle 9.4.1 / AGP 9.2.1 / Kotlin 2.2.10（AGP 内置 Kotlin） |
| Android SDK | compileSdk 36（SDK 36.1, Android 16），build-tools 37.0.0 |
| 模拟器 | `Pixel_10` AVD：Android 17（API 37）Google APIs Play Store 镜像，1080×2424，arm64；headless `-no-window -gpu swiftshader_indirect` |
| 模拟相机 | `tools/mock_camera/mock_camera.py`（主机 `0.0.0.0:15740`，模拟器经 `10.0.2.2` 访问）；**默认 `--mode standard --pairing off`（相机 AP 风格）**；媒体 6 个（5 JPEG + 1 NEF 结构 TIFF），共 19.7 MB 标称 / 18.4 MB 实传集合 |
| 应用 | `com.nikonst.app` 1.0.0 debug，`app/build/outputs/apk/debug/app-debug.apk`（63,346,000 字节 ≈ 60.3 MiB；最终 SHA-256 `648a6dcc6b0a88cae11401029bfab9e7fbca592d473d9cfe619f7b9c972ae63c`，2026-12-21 22:51 构建，含 ADR-011/012/013）。22:56 已安装到真机；主路径截图/日志 01–13 采集自 21:39 构建，新查看器/方向/遮罩截图 14–19 采集自本构建（§4.9）。**真实 Z6II 端到端成功**由 22:27 构建 `d2198d7b…`（63,265,695 字节）完成（§4.9，`logs/real-z6ii-ap-success-2232.txt`）；22:12 失败现象见 §4.8 |

## 2. 构建（L2）

```text
$ ./gradlew :app:assembleDebug
BUILD SUCCESSFUL
$ ls -lh app/build/outputs/apk/debug/app-debug.apk
60M   (63,346,000 bytes)
$ ./gradlew :app:testDebugUnitTest
BUILD SUCCESSFUL   (38/38)
$ ./gradlew :app:lintDebug
BUILD SUCCESSFUL   (0 errors / 14 warnings / 1 hint)
```

**反馈 5 项后（ADR-014，2026-12-21 23:18 构建）**：

```text
$ ./gradlew :app:testDebugUnitTest
BUILD SUCCESSFUL   (43/43；TransferEngineTest 由 6 项增至 11 项)
$ ./gradlew :app:assembleDebug :app:lintDebug
BUILD SUCCESSFUL   (lint 0 errors / 14 warnings)
$ ls -l app/build/outputs/apk/debug/app-debug.apk
63,363,898 bytes；SHA-256 52d6a6df33d65ebb236094a37b6ab449ed2faa8bea3cdea1008a7fc30a83c154
$ aapt2 dump badging app-debug.apk | grep application-label
application-label:'NikonSpeed'
```

说明：lint 14 项警告均为版本更新提示、KTX 建议、Modifier 参数顺序、`mipmap-anydpi-v26` 目录可合并、`NsdManager.resolveService`/`allNetworks` 弃用等非阻断项；首次 lint 的 `CoarseFineLocation` 错误已通过移除未使用的 `ACCESS_FINE_LOCATION` 修复（App 不申请定位权限；新增的 `CHANGE_WIFI_STATE` 为普通权限，仅用于传输期间 Wi‑Fi 低延迟锁）。最终 APK（22:51，含 ADR-013）已在模拟器验证方向/查看器/遮罩/本地查看器（§4.9）；前一版 `d2198d7b…`（22:27）已在本机冒烟（`logs/final-apk-smoke-adr012.txt`）并在真实 Z6II 上联调成功（§4.9）。

## 3. JVM 测试（L3）

命令：`./gradlew :app:testDebugUnitTest`；结果 XML 位于 `app/build/test-results/testDebugUnitTest/`。

| 测试类 | 数量 | 覆盖点 | 结果 |
|---|---|---|---|
| `protocol.PtpDatasetsTest` | 13 | PTP 字符串、DeviceInfo、ObjectInfo 固定字段偏移、0x9805 带/不带 count 前缀与截断回退、配对数字/文本解析、0x9434 元数据、PTP 日期、媒体类别/占位名、嵌入预览（EXIF IFD1、NEF MakerNote PreviewIFD 超出头部、封闭 JPEG 段选择、MPF Entry 表、独立 EOI 边界）、JPEG 截取 | 通过 |
| `protocol.ProtocolIntegrationTest` | 8 | 进程内 `MockNikonCamera`：标准模式 0x9805 批量 + 0x90C4/0x100A + 0x1009 流式 + 0x101B；无批量回退 0x1008 + 目录递归；直读模式锁标准命令 → 0x9434/0x9421/0x9431/0x9530 与 NEF 嵌入预览；**相机 AP 风格（pairing=DISABLED）：0x952B 返回 NotSupported 后无需配对直接标准列表/缩略图**；数字配对 + 0x4008 + 同 GUID 重连 + 异 GUID `InitFail(1)`；文本配对；事件等待；**注入 SocketFactory 验证命令/事件双通道均由其创建且 `initPong=true`（ADR-012）** | 通过 |
| `transfer.TransferEngineTest` | 11 | 原 6 项：直读 2 MB 上限拒绝 → 8→4→2 MB 降级完成（请求序列 `[6000000, 4MiB, 2MiB, 2MiB, 1805696]`）；直读 1.2 MB 处断链 → 重连续传完成；标准 0x101B；0x101B 被拒切 0x9431；全不支持回退 0x1009 整文件；已完成任务不重复入队。**反馈 5 项新增 5 项**：`pause_thenResume_keepsPartialAndContinuesFromOffset`、`cancel_duringTransfer_removesTaskAndDeletesPartialFile`、`cancel_pausedTask_removesTaskAndDeletesPartialFile`、`cancel_failedTask_deletesPartialFile`、`snapshot_batchProgress_coversOnlyCurrentBatch` | 通过 |
| `discovery.SubnetMathTest` | 8 | IPv4 解析/格式化、/24 与 /28 候选主机、/16 截断、**相机 AP `192.168.1.x/24` 时 `192.168.1.1` 为首个探测目标**、源地址匹配优先级、接口排序；**相机 AP 网关选择（子网内网关优先 / 无网关取 `192.168.1.1` / 拒绝非子网网关）、相机 AP 判定（NIKON SSID 或未 validated）、同子网判断（ADR-012）** | 通过 |
| `protocol.ExifReaderTest` | 3 | JPEG APP1 Exif 与 TIFF/NEF 头解析：Orientation（8/6）、Make/Model、LensModel、DateTimeOriginal、ExposureTime、FNumber、ISO、FocalLength、PixelX/Y；截断/非法输入安全回退 orientation=1（真实 Z6II JPEG 前 128 KB 另经临时脚本复核一致） | 通过 |
| **合计** | **43** | — | **43/43 通过**（2026-12-21 23:18 反馈 5 项后；此前 38/38） |

> 后续增量：反馈 6（ADR-015）后 **49/49**（新增 `ExifReaderTest` 2、`PtpDatasetsTest` 3、`ProtocolIntegrationTest` 1）；2026-12-22 USB 增量（ADR-016）后 **58/58**（`PtpUsbConnectionTest` 9 项、`PtpDatasetsTest` 共 16、`ProtocolIntegrationTest` 共 9、`ExifReaderTest` 共 5、`TransferEngineTest` 11、`SubnetMathTest` 8），构建 63,710,117 字节（SHA-256 `f42b0799…`），`lintDebug` 0 errors / 14 warnings / 1 hint，详见 §4.12 与 V17。

## 4. Android 模拟器端到端（L3）

> 全部为**模拟相机**与**模拟器回环网络**；用于验证实现逻辑、UI 流程与落盘，不代表真实相机 Wi‑Fi / 真机性能。原始日志见 `doc/validation/logs/`，截图见 `doc/validation/screenshots/`。

### 4.1 主路径：无相机引导 → 搜索自动连接（相机 AP 风格：标准 PTP、无配对）

1. 停止 mock、`adb install -r` 最终代码、`pm clear com.nikonst.app`、清理旧图库行与 `Pictures/NikonST/`；启动 App 6 秒后引导页显示「让手机连接相机 Wi‑Fi / 三步连接相机」与「未发现相机。请确认手机已连接相机 Wi‑Fi…」（截图 `01-connect-guide.png`）。
2. 启动默认 mock：`python3 tools/mock_camera/mock_camera.py --throttle-bps 4000000 --fail-first-range-after 2500000 --verbose`（默认 `--mode standard --pairing off`，模拟相机 Wi‑Fi AP 语义）。点「搜索相机」，App 扫描 `10.0.2.x` 自动命中 `10.0.2.2:15740`、自动连接并切到相机页。21:43 采集的 `logs/mock-ap-e2e.log`（当时首次连接会先发一次 `0x952B` 探测）：

```text
[21:43:42] InitCommand from 'NikonST-sdkgphone16k' guid=323d7a046b34… -> conn=101 paired=True
[21:43:42]   op OpenSession tx=0 …
[21:43:42]   op NikonHostPrepare tx=1 params=[] conn=101      ← 0x952B 探测返回不支持
[21:43:42]   op GetDeviceInfo tx=2 params=[] conn=101
[21:43:42]   op GetStorageIDs tx=3 params=[] conn=101
[21:43:42]   op GetObjectHandles tx=4 params=['0x10001', '0x0', '0x0'] conn=101
[21:43:42]   op GetObjectPropList tx=5 params=['0xffffffff', '0x0', '0xffffffff', '0x0', '0x0'] conn=101
[21:43:42]   op GetObjectHandles tx=6 params=['0x10001', '0x0', '0x11004000'] conn=101
[21:43:42]   op NikonGetLargeThumb tx=7 … (0x90C4 缩略图)
```

3. 结果：**没有配对弹窗**；相册页显示「Z 8 (Mock) · 标准 PTP 对象模式 · 6 个文件 · 19.7 MB」、日期分组与缩略图（截图 `02-camera-gallery.png`）；点开大图显示 `0x90C4` 预览（截图 `03-camera-viewer.png`）。
4. **ADR-011 后改为列表优先**：22:05 用最终 APK 复测（`logs/final-apk-smoke.txt`）日志为 `connect start 10.0.2.2:15740` → `InitCommandAck` →（约 0.66s）`事件通道已建立` → `OpenSession 0x2001` → `GetObjectPropList 0x2001` → `connect ok … mode=STANDARD items=6 pairingProbe=false`；**不再发送 `0x952B`**，Mac mock 日志中无 `NikonHostPrepare`。配对回退在模拟器上另测：`--mode direct --pairing digits` 未配对时列表先收到 0x200F → 重开会话 → `NikonHostPrepare` → 弹出 4 位配对码（logcat：`media access rejected (0x200F)` → 新 conn → `probing host pairing (0x952B) on fresh session`）。

### 4.2 主路径：勾选批量下载 + 注入断线续传（`0x101B`）+ 落盘

选择 `DSC_1001.JPG`（473 KB）、`DSC_1004.NEF`（12.0 MB）、`DSC_1006.JPG`（5.9 MB），共 18.4 MB（截图 `04-selection-download-bar.png`）。点击「下载 (3)」后 mock 在 NEF 首个 8 MB `0x101B` 读请求发出 2,500,000 字节后强制关闭命令与事件 socket：

```text
[21:43:58]   op GetPartialObject tx=13 params=['0x290003e9', '0x0', '0x76406'] conn=101
[21:43:59]   op GetPartialObject tx=14 params=['0x90003ec', '0x0', '0x800000'] conn=101
[21:43:59] !! injecting link drop after 2500000 bytes of a 8388608 byte payload (conn=101)
[21:43:59] !! dropping sockets conn=101 after 2500000 bytes
[21:43:59] InitCommand from 'NikonST-sdkgphone16k' guid=323d7a046b34… -> conn=103 paired=True
[21:43:59]   op GetPartialObject tx=2 params=['0x90003ec', '0x2625a0', '0x800000'] conn=103
[21:44:01]   op GetPartialObject tx=3 params=['0x90003ec', '0xa625a0', '0x1a1d20'] conn=103
[21:44:02]   op GetPartialObject tx=4 params=['0x290003ee', '0x0', '0x5e9ac0'] conn=103
```

- 续传偏移 `0x2625a0 = 2,500,000`，与注入字节数完全一致；NEF 尾部剩余 `0x1a1d20` 字节；随后单次请求下载 `DSC_1006.JPG` 5.9 MB。重连在同一秒内完成，UI 进度截图 `05-transfer-progress.png`（3.8 MB/s、NEF 37%）、`06-transfer-progress-resumed.png` 与 `07-transfer-all-done.png`（全部完成 3/3 · 18.4 MB / 18.4 MB）。
- `content query --uri content://media/external_primary/images/media`：

```text
Row: 0 _id=43, _display_name=DSC_1001.JPG, relative_path=Pictures/NikonST/, _size=484358
Row: 1 _id=44, _display_name=DSC_1004.NEF, relative_path=Pictures/NikonST/, _size=12600000
Row: 2 _id=45, _display_name=DSC_1006.JPG, relative_path=Pictures/NikonST/, _size=6200000
```

`files/pending` 在完成后为空；三个文件大小与相机侧一致。

### 4.3 主路径：本地图库与 NEF 预览

- 「本地」页显示 3 个文件 18.4 MB，NEF 缩略图由本地 NEF 文件头解析的内嵌 JPEG 生成（截图 `08-local-gallery.png`）。
- 打开本地 NEF 查看器：内嵌预览、12.0 MB、信息胶囊「RAW 原片」（截图 `09-local-nef-viewer.png`），提供 打开/分享/删除 按钮。

### 4.4 主路径：其他界面/路径验证（最终代码）

- 已连接页显示「Z 8 (Mock) · 标准 PTP 模式 · 10.0.2.2」与「存储卡内 6 个文件 · 共 19.7 MB」、提示保持连接相机 Wi‑Fi（截图 `10-connected-card.png`）。
- 设置底部面板：本机名称、GUID、连接方式（主路径相机 Wi‑Fi AP / 兼容 STA+直读+配对）、下载位置、传输策略、缓存清理、免责声明（截图 `11-settings.png`）。
- 手动 IP 对话框：说明相机自身 Wi‑Fi 常见 `192.168.1.1`；模拟器上次端点为 `10.0.2.2` 故预填该值（截图 `12-manual-ip-dialog.png`；未在最终构建重新点「连接」，手动 IP 连接在 §4.5 旧构建验证）。
- 深色主题：`cmd uimode night yes` 后传输页暗色渲染正常（截图 `13-dark-theme-transfer.png`）。
- **手动断开不自动重连**：连接后 mock 日志 `InitCommand` 计数=6；在「连接」页点「断开」等待 5.5 秒后仍为 6，界面停留在「连接相机」页（显示「搜索相机」「发现相机」卡片），未自动扫描/连接；随后显式点「搜索相机」恢复连接（`conn=107` 等）。
- **已下载去重**：筛选 RAW → 全选（`DSC_1004.NEF` 已下载）→ 点「下载 (1)」：mock 数据操作计数保持 5→5，未跳转传输页，Snackbar 显示「所选照片均已下载，无需重复下载」。
- **系统返回键**（同 `BackHandler` 代码，早前构建验证）：查看器按返回 → 回到网格；本地页再按返回 → 进入「连接」页且 Activity 仍在前台。

### 4.5 兼容路径（手机热点/局域网 STA：直读 + 4 位配对码，早前验证保留）

- 以 `--mode direct --pairing digits --code 4821 --reset-pairing` 启动 mock，新 GUID `1f3a987e…` 首次连接进入 4 位配对码弹窗（截图 `compat-sta-pairing-dialog.png`）；输入 4821 → `0x952B`/`0x935A` → 事件 `0x4008` → 不发送 CloseSession 断开并以同 GUID 重连（`paired=True`）→ `0x9434` 直读列表 6 文件 → `0x9431` 下载（注入 2.5 MB 断线后续传偏移 `0x2625a0`）→ 全部落盘；日志 `logs/mock-direct-e2e.log`、`logs/mock-auto-reconnect-first-run.log`、`logs/final-direct-e2e.log`、截图 `compat-sta-direct-progress.png`。
- 标准 mock 配对关闭的早前验证（`logs/mock-standard-e2e.log`）与最终 APK 冒烟日志已由 §4.1 主路径覆盖。
- 兼容路径的主要代码（配对/直读/降级/续传）此后仅做了审阅修复（`.part` 命名、重连/断开竞态、取消竞态）与文案更新，修复后由 `logs/final-direct-e2e.log` 再次验证直读重连续传。

### 4.7 真实手机联调记录（2026-12-21 22:00–22:05，未完成真实相机全流程）

- **设备**: Xiaomi 14 Pro（型号 23127PN0CC，`houji`，USB 调试连接 Mac），当前在 `HUAWEI-AP`（5 GHz，192.168.10.212/24，Mac 192.168.10.59）。锁屏状态下无法注入触摸。
- **关键发现（旧 APK）**:
  1. 手机上原安装包（`lastUpdateTime=21:34:49`，SHA-256 `2aca43dc…`）的 dex 中含「让相机加入手机热点」、不含「让手机连接相机」/「相机直连」——**是用户在 21:39 纠正版构建之前安装的旧 APK**，不是纠正后的 App。
  2. `dumpsys wifi` 显示手机在 21:35:38（1.86s）、21:39:00（1.40s）、21:56:57–21:57:07（约 10s）连接过真实相机 AP `NIKON_Z_6_2_95782`（BSSID 10:32:2c:07:da:42，2.4 GHz 信道 2412，RSSI -29 dBm，连接结果=1 正常），随后切回 `HUAWEI-AP`。说明手机与 Z6II 的 Wi-Fi 链路正常，失败发生在 App 连接/协议阶段。
  3. 旧 APK 不写 logcat 协议日志，且已被覆盖，无法从日志还原当时 FailedCard 的子错误文案；只能确定 prefs 仅有 `host_guid`（从未成功完成连接/列表）。
- **诊断与修复（ADR-011）**: 对照 #976（Z6II 智能设备 AP 模式不加访问锁）、N-link 真机记录（InitCommandAck 后 0ms 建事件通道会被相机复位，≥650ms 成功）与 Z6II 手册：改为**列表优先**（首次连接不发 `0x952B`）、**固定 650ms 事件通道等待**、**握手链路错误重试一次**，并给 App 增加 tag `NikonSt` 的 logcat 诊断日志（扫描网段/发现端点/握手每一步/失败异常）。新 APK 构建于 22:02（`b9ae909e…`），已通过 `adb install -r` 安装到该手机。
- **新 APK 真机实测（部分）**: 锁屏状态下用 `am start` 启动 Activity（App 在锁屏后运行），`logs/real-phone-logcat-2203.txt` 显示：扫描 `wlan0:192.168.10.212/24` → 发现同网段 Mac mock `192.168.10.59:15740`（`local=192.168.10.212` 绑定源地址）→ `InitCommandAck`（22:03:35.427）→ **约 0.70 秒后事件通道建立**（650ms 等待生效）→ `OpenSession 0x2001`；随后因锁屏 App 被系统冻结，未继续列表/下载。Mac mock 日志见 `logs/real-phone-mock-handshake.log`。这说明**真机 Wi-Fi 扫描、源地址绑定、PTP/IP 握手（含 650ms 等待）与 OpenSession 在 Xiaomi 14 Pro 上工作正常**。
- **待用户复测**: 解锁手机后，① 先在当前 `HUAWEI-AP` 下验证 App 自动连接 Mac 上的默认 mock（22:05 起 Mac 已运行 `mock_camera.py` 默认 AP 风格，监听 0.0.0.0:15740），完成完整 UI 连接/列目录；② 再切到相机 `NIKON_Z_6_2_95782`（相机进入「连接至智能设备 → Wi-Fi 连接 → 建立 Wi-Fi 连接」）打开 App 复测；若仍提示「连接未完成」，用 `adb logcat -d -s NikonSt:I` 抓取具体失败阶段（扫描不到 / 握手失败 / 0x952B 配对 / 列表被拒等）再定位。

### 4.8 真机 Z6II 相机 AP 二次失败分析与 ADR-012 修复（2026-12-21 22:12–22:28）

- **现象（22:02 构建 `b9ae909e…`，L4 失败证据）**: 用户复测：手机连 Z6II 相机 Wi‑Fi `NIKON_Z_6_2_95782` 后打开 App 仍无法连接，相机显示「无法连接」后退出并断开 Wi‑Fi。logcat（`logs/real-z6ii-ap-failure-2212.txt`）显示：手机 DHCP 得到 `192.168.1.2/24`、网关 `192.168.1.1`（`validation failed` 属相机 AP 无互联网的正常现象）；`22:12:23.104` 扫描发现 `192.168.1.1:15740`（命中前 `scanFirstSubnet` 先对同一地址做过一次只建 TCP、不发 PTP、立即 close 的裸探测）；`23.106` 发起真实连接，`23.127` 命令通道 TCP 连接成功，但此后 5 秒无 `InitCommandAck`；`27.928–28.150` 相机 AP 消失（`NO AP FOUND` → wlan0 interface down → `REASON_ABNORMAL_DISCONNECT`）；`28.222` App 报 `ECONNABORTED` 并重试，`28.575` 因 wlan0 无 IP 报 `EADDRNOTAVAIL`。
- **判读（最可能原因，待真机复测确认）**: ① 裸 TCP 探测占用了 Z6II 唯一的 PTP/IP 客户端槽位，导致 23 ms 后真实连接的 `InitCommandRequest` 未被处理，相机约 5 秒超时后显示「无法连接」并退出 Wi‑Fi（E11：N-link/ZENCHE 均记录尼康单 PTP/IP 客户端与探测污染槽位）；② App 只绑定了源 IP，未把 socket 绑定到相机 Wi‑Fi `Network`（无互联网相机 AP 下蜂窝可能仍是默认路由，E11 两项目均用 `Network.getSocketFactory()`）。已排除：初始化包字段（与 libgphoto2/ZENCHE/N-link 逐字节一致）、650 ms 等待（尚未到事件通道阶段）。
- **修复（ADR-012）**: 相机 AP 主路径直接对 Wi‑Fi 网关发起真实 PTP/IP 握手（无裸探测；仅网关 TCP 未建立时回退 mDNS/扫描）；命令/事件/扫描 socket 优先由匹配 Wi‑Fi `Network.getSocketFactory()` 创建；事件通道 InitEventAck 后立即 Probe 并等 Pong（≤1.5 s，容错），之后 `soTimeout=0`；增加 `[wifi …]`、`ap direct`、`wifiNetworkBound`、`发送 InitCommandRequest`、`initPong` 诊断日志与「相机可能已退出 Wi‑Fi 模式」提示。
- **修复后 L3 验证**: 35/35 单测（含注入 SocketFactory 的命令/事件双通道集成测试与 3 项相机 AP 选择单测）；lint 0 errors / 14 warnings / 1 hint；新 APK（22:27，63,265,695 字节，`d2198d7b…`）模拟器主路径冒烟成功（`logs/final-apk-smoke-adr012.txt`：`scan subnets=eth0:10.0.2.15/24` → `10.0.2.2:15740` → `wifiNetworkBound=false`（模拟器为 eth0/cellular）→ `InitCommandAck` → 650 ms → `事件通道已建立 (initPong=true)` → `OpenSession 0x2001` → 6 文件）。新 APK 22:28 已 `adb install -r` 到真机。
- **未验证（L4）**: 修复后的 AP 网关直连与 Wi‑Fi Network 绑定分支尚未在真实 Z6II 上复测（模拟器网络为 eth0/cellular，无法覆盖 Wi‑Fi 分支）；后续真机复测结果见 §4.9。

### 4.9 真实 Z6II 相机 AP 端到端成功（L4）与 5 项反馈修复的 L3 验证（2026-12-21 22:32–22:56）

- **L4 端到端成功（ADR-012 确认）**: 用户手机（Xiaomi 14 Pro）连接真实 Z6II 相机 AP `NIKON_Z_6_2_95782` 后打开 NikonST（22:27 构建 `d2198d7b…`）。日志 `logs/real-z6ii-ap-success-2232.txt`：
  - `scan subnets=wlan0:192.168.1.2/24 [wifi local=192.168.1.2/24 gw=192.168.1.1 validated=false]` → `ap direct 192.168.1.1:15740 local=192.168.1.2`（无裸 TCP 扫描）。
  - `命令通道已连接 … (wifiNetworkBound=true)` → `发送 InitCommandRequest 主机名=NikonST-23127PN0CC` → `InitCommandAck connection=1 camera=Z_6_2_8095782`（23 ms）→ 650 ms → `事件通道已建立 (initPong=true)` → `OpenSession 0x2001` → `GetDeviceInfo 535 字节` → `GetObjectPropList 207390 字节` → `connect ok mode=STANDARD items=176 pairingProbe=false`。
  - `NikonGetLargeThumb` 返回 50–163 KB / 640×424 / **无 EXIF** 的 JPEG；`0x101B GetPartialObject` 以 8 MB 分块下载（日志含 50 次调用，如 `22:35:10.095 / 15.419 / 19.634 / 23.502 / 27.384 / 31.470`，每块约 3.9–4.6 s，约 1.8–2.1 MB/s）；手机 `/sdcard/Pictures/NikonST/` 见 `DSC_3823.JPG` 11,251,969 字节、`DSC_3834.JPG` 10,925,866 字节、…、`DSC_3856.MP4` 281,199,528 字节（用户确认连接成功并反馈下载/查看问题）。
  - 实测环境：`dumpsys wifi` 记录 `Frequency: 2412 MHz, Wi‑Fi standard: legacy, Link speed: 54 Mbps`；从手机拉取原图 EXIF：6048×4024、Orientation 8（`DSC_3823`）/ 1（`DSC_3841`）、`NIKON Z 6_2`、`NIKKOR Z 24-70mm f/4 S`、f/4、1/8 s（或 1/60 s）、ISO 800、70 mm；拉取的 40 个 `0x90C4` 缓存缩略图均为 640×424/640×360 且无 Exif APP1。
- **修复（ADR-013）**: `ExifReader` + 32 KB 原图前缀解析方向/EXIF（`.ori` 旁文件缓存）并作用于缩略图与查看器解码；查看器 `HorizontalPager` 左右滑动（移除箭头按钮）+ 双指 1–5×/双击 2.5× 缩放与放大后平移 + 缩略图占位与进度徽标；相机查看器按需取完整 JPEG（8 MB 分块 `0x101B`，失败切 `0x9431`）/RAW 最大内嵌 JPEG/已下载本地副本；照片信息底部弹层（文件名/类型/大小/分辨率/拍摄时间/相机/镜头/快门/光圈/ISO/焦距/状态或位置）；已下载网格灰黑遮罩；传输期间 Wi‑Fi 低延迟锁；App 内 2.4 GHz 速度提示与 5 GHz STA 兼容路径说明。
- **L3 验证（新 APK `648a6dcc…`，22:51 构建）**: 38/38 单测（含 `ExifReaderTest` 3 项，并用真实 Z6II JPEG 前 128 KB 复核）；lint 0 errors / 14 warnings / 1 hint；模拟器：
  - 标准 mock 6 文件连接/列表；点图后查看器按需取完整图（日志 `GetPartialObject 193703` / `484358` 等）并预取下一张；
  - 把真实 Z6II 11,251,969 字节、EXIF Orientation=8 的 JPEG 经 `/tmp` 临时 mock 副本作为 DSC_1003 提供（未改仓库 `tools/mock_camera`，测试后已删除并恢复原 mock）：网格缩略图按方向旋转（对照原 `0x90C4` 横向预览）；查看器竖拍正立全图；照片信息显示 `4024 × 6048`、`2026-12-06 17:33`、`NIKON Z 6_2`、`NIKKOR Z 24-70mm f/4 S`、`1/8 s`、`f/4`、`ISO 800`、`70 mm`（截图 15–16）；
  - 左右滑动切到下一张（索引 2/6，截图 17）；双击 2.5× 放大（截图 18）；下载后网格单元出现灰黑遮罩且勾标/选择圈保留（截图 14）；本地查看器高分辨率正立显示 1400×2097 并带详情（截图 19）。
- **待真机复测（新构建）**: `648a6dcc…` 已于 22:56 安装到 Xiaomi 14 Pro；上述方向/查看器/遮罩与 10–13 MB 原图加载耗时、Wi‑Fi 锁在真实 Z6II 上的表现待用户复测。速度预期：Z6II AP 仍受 2412 MHz/54 Mbps 上限约束约 2 MB/s（与 SnapBridge 同级）；更高吞吐需验证「连接到计算机 / 连接到 PC」+ 手机 5 GHz 热点的兼容路径（本轮未测）。

### 4.10 反馈 5 项（取消清理 / 暂停恢复 / 本次批次汇总 / 设置 MD3 + 主题 / 更名 NikonSpeed 与图标）L3 验证（2026-12-21 23:18–23:26）

- **构建与测试（L2/L3）**：`./gradlew :app:testDebugUnitTest` **43/43**（`TransferEngineTest` 新增 5 项，见 §3）；`./gradlew :app:assembleDebug :app:lintDebug` BUILD SUCCESSFUL，lint 0 errors / 14 warnings；APK 63,363,898 字节（SHA-256 `52d6a6df…`）；`aapt2 dump badging` 显示 `application-label:'NikonSpeed'`。
- **环境**：Pixel_10 模拟器（Android 17，1080×2424，headless）；mock `15741`（`--throttle-bps 1200000`）与 `15742`（`--throttle-bps 150000`）；15740 上的既有 mock（无节流）仅用于首屏连接/设置截图。模拟器装新 APK、`pm clear` 后启动自动连接并进入相机页。
- **设置 MD3 与主题**：连接页齿轮打开设置底部面板（截图 `20-settings-md3-light.png`）：`SingleChoiceSegmentedButtonRow` 主题（跟随系统/浅色/深色，选中带勾）、`ListItem` 下载文件路径（等宽 `内部存储/Pictures/NikonST`）、缓存管理（缩略图缓存 582 KB + 清理）、关于（NikonSpeed 1.0.0 + 说明/声明）；已无本机名称/GUID/连接方式/热点速度/传输策略。点「深色」后设置面板与背景立即切换为暗色（截图 `21-settings-md3-dark.png`），关闭面板后连接页/状态栏为暗色主题；`am force-stop` 后重启仍为深色（`SharedPreferences.theme_mode` 持久化）且自动重连上次手动端点。
- **传输暂停/继续（15741，1.2 MB/s）**：手动 IP `10.0.2.2:15741` 连接 → 勾选 `DSC_1004.NEF`（12.6 MB）+`DSC_1006.JPG`（6.2 MB）→ 传输页顶部显示「本次传输 0 / 2 项」，汇总卡显示 1.1 MB/s、`已完成 0 / 2 项 · 2.9 MB / 17.9 MB`、16%，任务卡带暂停/取消按钮（截图 `22-transfer-active-pause-cancel.png`）。对正在下载的 `DSC_1006.JPG` 点暂停：在当前 6.2 MB 分块结束时生效，任务变为「已暂停 · 100%」，`files/pending` 保留 `…_DSC_1006.JPG.part` 6,200,000 字节且未发布（截图 `23-transfer-paused.png`）；点继续后从 `.part` 直接发布，`files/pending` 清空，汇总「全部完成 2/2 · 17.9 MB / 17.9 MB」。
- **本次批次汇总 + 取消清理（15742，150 KB/s）**：手动 IP 改端口 `15742` 连接 → 勾选 `DSC_1005.JPG`（706 KB）→ 传输页顶部显示「本次传输 0 / 1 项」、汇总卡 `320 KB / 690 KB · 46%`（不累加此前已完成的 17.9 MB 历史），任务列表仍显示两条历史已完成记录。点取消后：分块结束（约 4.7 s）时任务被移除，`files/pending` 由 393,216 字节增长至块尾后**清空**（`.part` 被删除、无本地副本/已下载角标），汇总卡随批次清空隐藏，列表仅剩 2 条历史已完成（截图 `24-transfer-cancel-cleaned.png`）。
- **更名与图标**：桌面抽屉显示应用名 `NikonSpeed` 与新的圆形自适应图标（暗底金相机 + 镜头闪电，截图 `25-launcher-nikonspeed.png` 及其裁剪）；旧/新图标在圆/方遮罩下的无头 Chrome 渲染对比见 `26-launcher-icon-old-vs-new.png`（旧版金环与金色相机粘成黄色大团，新版层次清晰）；单色层 `evenOdd` 镂空另用无头 Chrome 验证为相机剪影 + 透明镜头环/闪电。
- **局限（L3，不越级）**：全部为模拟器 + 限速 mock + 无头 Chrome 渲染，**未在真机验证**；暂停/取消在分块边界生效（8 MB 块在 Z6II ~2 MB/s 下最坏约数秒延迟），真机延迟/观感待用户复测；15740 既有 mock 进程未被修改或终止。原始日志：`logs/feedback5-e2e-logcat.txt`、`logs/feedback5-mock-15741.log`、`logs/feedback5-mock-15742.log`。

### 4.11 反馈 6（页签图标 / 相机快预览·后台原图·全分辨率·RAW 512 KB 预览头 / 本地高清修复·完整 EXIF）L3 验证（2026-12-21 23:54–2026-12-22 00:07）

- **背景与根因分析（真机样本）**：从真机 Xiaomi 14 Pro 的 `Pictures/NikonST` 拉取真实 Z6II JPEG（`DSC_3841.JPG` 11,062,816 字节 Orientation=1、`DSC_3823.JPG` 11,251,969 字节 Orientation=8，仅 `/tmp` 分析用）：
  - JPEG 文件尾部由 APP2 MPF 挂两档内嵌预览：640×424（164–190 KB，与 `0x90C4` 大缩略图一致）与 **1620×1080（658–754 KB，自带仅含 PixelX/Y 的 EXIF）**；主 APP1 EXIF 含 Software/DateTimeOriginal/OffsetTimeOriginal/ExposureBias/ExposureProgram/MeteringMode/Flash/WhiteBalance/ColorSpace/FocalLength35mm/BodySerialNumber/LensSerialNumber 等完整字段。
  - 下载 raw.pixls.us Z6II NEF 样本（CZP_0299.NEF，36,988,625 字节）实测：内嵌 640×424（MakerNote 0x0011 PreviewIFD）、1620×1080（964,295 字节，SubIFD@290028）、**6048×4024（3,039,956 字节，SubIFD@289208）**；指向后两档的 SubIFD 位于 **~289 KB**，超出旧 256 KB 头 → 旧 `rawEmbeddedPreview` 只找到 640×424 预览（模糊根因）。
  - 本地查看器模糊根因：`ThumbnailStore.decodeSampled(open)` 的边界探测 `open()?.use { BitmapFactory.decodeStream(it, null, bounds) } ?: return null` 在 `inJustDecodeBounds=true` 时 `decodeStream` 恒返回 null → 函数恒返回 null → `loadFullImage` 总是回退 `MediaStore.loadThumbnail`，对 11 MB 原图仅得到约 160 px 缩略图（截图复现清晰可见）。
- **修复（ADR-015）**：页签图标 相机=`PhotoCamera`、本地=`PhotoLibrary`；相机查看器 `fetchViewerPreview`（JPEG 256 KB 头 + MPF 区间读 1620 预览；RAW 512 KB 预览头 + `pickRawFastPreview` 1620 预览）+ `fetchViewerFull`（JPEG 1 MB 分块 0x101B，`shouldContinue` 每块检查；RAW 最大内嵌 JPEG 6048×4024 带进度）后台升级（停留 400 ms、底部小胶囊不遮暗、失败保留快预览）；`ThumbnailStore.decodeHighRes` 堆预算内全分辨率位图（仅放大超过基础位图时切换，当前页独有）；修复 `decodeSampled(open)`/`decodeHighRes(open)` 边界探测；`PhotoExif` 扩展完整 EXIF + GPS；NEF 分辨率用 `jpegDimensions` 从全尺寸内嵌预览 SOF 补齐；`DirectPreviewParser.PREVIEW_HEAD_BYTES=512 KB`；`NikonCameraClient.readPreviewHead/readRangeWithProgress`。
- **构建与单测（L2/L3）**：`./gradlew :app:testDebugUnitTest` **49/49** 通过（新增 6：`ExifReaderTest.richExif_parsesCompleteShootingDetailsAndGps`、`withFallback_fillsMissingFieldsAndKeepsOrientation`；`PtpDatasetsTest.embeddedPreview_nikonJpegMpf_picks1620PreviewAnd640Grid`、`embeddedPreview_nefSubIfdsBeyond256Kb_requirePreviewHead`、`jpegDimensions_readsSofMarker`；`ProtocolIntegrationTest.standardMode_previewHeadAndRangedEmbeddedPreviewReads`）；`assembleDebug` 63,603,365 字节（SHA-256 `7957e53f702dabce…`，00:09 最终构建；下述模拟器 E2E 跑在 00:05 构建 `867fd70e7bb06920…` 上，两者仅差 `fetchViewerFull` 入口的一处提前取消检查）；`lintDebug` 0 errors / 14 warnings / 1 hint。另以临时 JUnit 探针（已删除）在真实 Z6II JPEG 前 256 KB 与 NEF 前 1 MB 上验证 `ExifReader`/`DirectPreviewParser` 输出与上述结构一致。
- **模拟器 E2E（L3）**：Pixel_10（Android 17，1080×2424，headless，192 MB 堆增长上限）；临时 mock 15741（`--throttle-bps 2000000` 模拟 Z6II 真机 ~2 MB/s）媒体：真实 `DSC_3841.JPG`、`DSC_3823.JPG`、`DSC_1001.JPG`（无 MPF 回退）与按真机偏移组装的 36.99 MB `DSC_1004.NEF`（未改仓库 `tools/mock_camera`，全部在 `/tmp`）：
  - **相机 JPEG**：点开 `DSC_3841` 后 mock 记录 `GetPartialObject ['0x290003e9','0x0','0x40000']`（256 KB 头）+ `['0x290003e9','0x9ec200','0xa0c20']`（10404352, 658,464 字节 = 1620 预览），**1.2 s 截图**已清晰显示整图（截图 28），仅底部小胶囊「正在加载原图 N%」，无居中转圈/遮暗；随后 23:57:04–10 以 1 MB×11 分块（`0x100000` ×10 + `0x8ce20`）完成原图升级（约 5.6 s，≈1.9 MB/s），升级期间预取下一张 `DSC_3823` 头 + 754,433 字节预览（tx=16/17）。双击 2.5× 后全分辨率位图启用，细节清晰（截图 29，Native Heap ~140 MB）。左滑到 `DSC_3823` 即显且 Orientation=8 竖拍正立（截图 30）；再左滑 NEF 立即显示（该 NEF 已下载 → 本地副本路径，无网络请求，截图 31）。打开「照片信息」显示 6048 × 4024 · 24.3 MP、`2026-12-19 22:52:04 (+08:00)`、厂商/相机/镜头/1/60 s/f4/ISO 800/0 EV/光圈优先（A）/矩阵测光/未闪光/自动/70 mm/等效 70 mm/sRGB 等（截图 32）。
  - **相机 NEF（未下载时）**：23:58 滑动到 NEF 前已预取其 512 KB 头 + 964,295 字节（1620 预览，tx=29/30），显示即清晰；随后 `['0x90003ec','0x132600','0x2e62d4']`（1,254,912, 3,039,956 字节 = 6048×4024 全尺寸内嵌预览）约 1.5 s 取回并解码（截图 31 为本地副本视图；当次相机路径日志见 `logs/feedback6-mock-15741.log` 23:58:31/44）；信息弹层显示 `6048 × 4024 · 24.3 MP`、`NIKKOR Z 24-200mm f/4-6.3 VR`、1/40 s、f/6、ISO 100、白平衡 手动、机身序列号 3003171（截图 33）。
  - **无 MPF 小 JPEG 回退**：`DSC_1001`（484,358 字节）点开后 256 KB 头无可用内嵌预览 → 单次 `GetPartialObject 0/484358` 取整图显示（tx=43/44），无回归。
  - **滑动取消**：点开未下载的 `DSC_3823` 待其原图升级进行 3 个 1 MB 分块后左滑到下一张：旧句柄分块在下一块前停止，且不再发出旧版回退的 `NikonGetLargeThumb + 64 KB` 多余请求（`logs/feedback6-mock-15741.log` 00:06:56–58）。
  - **本地图库高清与完整 EXIF**：经 mock 下载真实 `DSC_3841.JPG`（10.6 MB）与 36.99 MB NEF（`本次传输 2/2` 全部完成落盘 `Pictures/NikonST`）后，本地查看器直接解码原文件：修复前本地 JPEG 仅显示 ~160 px 模糊图（修复前截图已核对），修复后 2560 基础图 + 全分辨率位图（Native Heap ~147 MB），双击 2.5× 细节清晰（截图 34），信息弹层与相机端一致显示完整 EXIF（截图 35）；本地 NEF 显示 6048×4024 全尺寸内嵌预览（截图 36）并附完整 EXIF（截图 37）。
  - **页签图标**：底部导航相机（相机机身）与本地（图库叠片）图标明显不同（截图 27）。
- **局限（L3，不越级）**：以上为模拟器 + 限速 mock + 真实 Z6II JPEG/按真机布局组装 NEF，**未在真实 Z6II 相机 AP 上复测**；模拟器堆增长上限 192 MB 下全分辨率位图已可解码（Native Heap 峰值 ~147 MB），真机（Xiaomi 14 Pro heap 512 MB）余量更大但实际观感/耗时待用户确认；真实 NEF 的 512 KB 预览头经 raw.pixls.us 同型号样本验证，未用用户自拍 NEF 实测。

### 4.12 USB 连接方式（R22 / ADR-016）L2/L3 验证（2026-12-22 10:20–10:40）

- **背景**：用户 2026-12-22 提出 Z6II 等老机型 Wi‑Fi 传输上限低，新增 USB 连接方式并保持其他模块功能一致，先调研尼康 USB 方案再基于现有实现扩展。调研见 `doc/context/nikon-usb-research.md`（E12/E13）。
- **实现概要（ADR-016）**：抽取 `PtpTransport` 接口（`PtpIpConnection` 与新增 `PtpUsbConnection` 共用），`NikonCameraClient`/`CameraSessionManager`/`TransferEngine`/查看器/本地图库复用；`PtpUsbConnection` 实现 PIMA 15740 12 字节容器协议（OpenSession txid 0、残留会话 0x201E 先 CloseSession 再重试、Data 流式读取、error Response 无数据阶段、16 KB 缓冲拼接分片 bulk IN、断链仅一次 `onLinkLost`、CloseSession 收尾，无 0x952B 配对/事件通道/心跳）；`usb/UsbCameraManager` 枚举尼康 VID `0x04B0` 优先 / Still Image 类（0x06/子类 1/协议 1）PTP 接口（尼康设备仅回退 class 6/vendor-specific 批量接口）、尼康设备优先排序、系统授权（`FLAG_MUTABLE`+`RECEIVER_NOT_EXPORTED`，60 秒超时/设备拔出兜底）、attach/detach 广播、`openDevice`+`claimInterface(force=true)`、16 KB 分块 `bulkTransfer`（`AndroidUsbPtpPipe`）；`connect()` 在 `Dispatchers.IO` 执行、拔出事件在 IO 处理且显式拔出立即 Failed；`CameraEndpoint` 增加 `CameraLink.USB` 与临时 USB 字段、`cameraKey` 由 VID/PID+serial/deviceName 派生、USB 跳过配对/不写「上次连接」/不持 Wi‑Fi 锁、拔出触发断链与自动重连；连接页新增「USB 连接相机」按钮、检测到的「USB 相机」卡片、USB 引导步骤与 USB 已连接提示，失败卡对 USB 隐藏「重新配对」。
- **构建与单测（L2/L3）**：`./gradlew :app:testDebugUnitTest` **58/58** 通过（新增 `PtpUsbConnectionTest` 9 项，`MockUsbPtpCamera` 按 Z6II USB 能力裁剪：不提供 `0x9805`，提供 `0x90C4`/`0x101B`/`0x9431`/`0x9434`/`0x1008`/`0x1009`）：
  1. `z6IILikeUsbSession_listsWithObjectInfo_readsLargeThumbPreviewAndPartialDownloads`：OpenSession txid 0、首笔非 0x952B、DeviceInfo（Z 6_2 V1.50、无 0x9805 声明）、`0x1008` 逐条列表 3 项、`0x90C4` 大缩略图、512 B/4 KB 头读取、1 KB 分片 bulk IN 下 64 KB×N 0x101B 下载逐字节一致、0x9431 区间读、0x1009 整文件、关闭发送 CloseSession。
  2. `errorResponseWithoutDataPhase_isReturnedAndLinkRemainsUsable`：无效句柄错误响应无数据阶段、0x952B 返回不支持且链路保持可用、txid 递增不重复。
  3. `partiallyReadRange_fallsBackToNikonExWhenStandardPartialIsRejected`：0x101B 被拒 → 0x9431 回退。
  4. `propListCapableFirmware_usesBulkMetadataOverUsb`：0x9805 可用时走批量。
  5. `dropMidData_throwsLinkExceptionAndNotifiesLinkLostOnce`：数据中途断开（声明 180 KB、仅发 50 KB）得 `PtpLinkException`、已收回调 50,000 字节、`onLinkLost` 1 次、后续快速失败。
  6. `declaredLengthOverMaxBytes_failsProtocolTransactionAndReportsLinkLost`：声明长度超 `maxBytes` 得 `PtpProtocolException` + 断链。
  7. `staleCameraSession_closesThenRetriesOpenSession`：0x201E → CloseSession → OpenSession。
  8. `externalDetach_mapsToLinkLost`：拔出通知只触发一次。
  9. `usbCameraIdentity_isStable16BytesAndDistinctPerCamera`。
  - 原有 49 项（Exif 5、PtpDatasets 16、ProtocolIntegration 9、TransferEngine 11、SubnetMath 8）全部通过，Wi‑Fi/配对/传输引擎无回归。
  - `./gradlew :app:assembleDebug` 成功：`app-debug.apk` 63,710,117 字节，SHA-256 `f42b0799367719ca1b91b220a485d4a0106d767283ffe34300f675743dcb5a5c`；`lintDebug` 0 errors / 14 warnings / 1 hint。
- **模拟器 UI 与日志（L3）**：Pixel_10（Android 17，1080×2424，headless）安装新 APK：
  - 连接页显示标题「连接尼康相机」、副标题「Wi‑Fi 无线直连 · USB 高速传输 · 原图快传 · 断点续传」、按钮「搜索相机 / 手动输入相机 IP / USB 连接相机」；无 USB 设备时点击「USB 连接相机」弹出 Snackbar「未检测到 USB 相机：请用支持数据传输的 USB 数据线连接相机与手机，并打开相机电源」（截图 38、40）。
  - 引导卡含 Wi‑Fi 三步 + 分隔线 + 「USB 有线连接（更快）」三步（连接数据线 / 打开相机电源（如有 USB 菜单选 MTP/PTP）/ 在 App 中授权连接）（截图 39）。
  - 已连接卡底部提示更新为 USB 相关提示（截图 41）。
  - **Wi‑Fi 回归（最终构建）**：与宿主 mock `10.0.2.2:15740`（Z 8 Mock，标准 PTP）自动搜索连接：`GetDeviceInfo`、`GetStorageIDs`、`GetObjectHandles`、`GetObjectPropList 908 字节` → `mode=STANDARD items=6`；相册勾选 `DSC_1005.JPG` → `GetPartialObject -> 0x2001 (706520 字节)` → 传输页「已完成 1 / 1 项 · 690 KB / 690 KB」并落盘（`logs/usb-wifi-regression-logcat.txt`）；随后「断开」回到连接页、点击「USB 连接相机」弹无设备提示、滚动查看 USB 引导（截图 38–41 为最终构建重拍）。
- **局限（L3，不越级）**：模拟器无 USB PTP 相机直通，**真实 USB 枚举/系统授权弹窗/`claimInterface(force=true)`/`0x1008` 列表耗时/`0x90C4`/`0x101B` 真机行为/吞吐（P7 ≥10 MB/s 建议目标）/拔出重连均未实测**；USB 协议层仅由内存模拟管道（按 Z6II 能力裁剪）+ 公开文档验证；`UsbCameraManager` 的设备识别/授权/打开逻辑只有编译与代码走查证据（L1/L2）。真机 Z6II + Xiaomi 14 Pro 的 USB L4 待执行（`real-camera-checklist.md` USB 章节、`parked.md` P7）。

### 4.13 首页 UI 精简与关于页开发者信息（2026-12-22 11:10–11:20）

- **背景**：用户 2026-12-22 要求：调整首页内容，删除手动输入相机 IP 相关内容；顶部留白较多，优化 UI 设计；应用信息补充开发者（作者 seagazer、主页 github.com/seagazer、联系方式 lifeflowon@gmail.com）。
- **实现概要**：
  - 删除手动 IP 全链路：连接页「手动输入相机 IP」按钮、`Dialogs.kt` 的 `ManualIpDialog`、`MainViewModel` 的 `showManualIp`/`manualIpError`/`openManualIpDialog`/`closeManualIpDialog`/`submitManualIp`、`NikonStRoot` 的弹窗挂载、`sourceLabel` 的 `manual` 分支、扫描状态与引导卡中的手动 IP 文案。
  - 顶部留白优化：`Scaffold` 设置 `contentWindowInsets = WindowInsets(0, 0, 0, 0)`（原默认 systemBars padding 与各页 `TopAppBar` 自带的状态栏 inset 叠加，形成双重顶部留白）；连接页取消 TopAppBar + 大标题两层标题，改为 `statusBarsPadding` 后的紧凑头部（标题「连接相机」+ 右侧设置按钮、下一行副标题）。
  - 关于页：`SettingsSheet` 在 NikonSpeed/版本行下新增 `ListItem`：开发者 seagazer、主页 github.com/seagazer（点击打开系统浏览器）、联系方式 lifeflowon@gmail.com（点击打开邮件），后两项带 `OpenInNew` 图标；`runCatching` 包裹避免无浏览器/邮件应用时崩溃。
- **构建与单测（L2/L3）**：`./gradlew :app:compileDebugKotlin :app:testDebugUnitTest`、`./gradlew :app:assembleDebug` 通过；**58/58** JVM 测试全部通过（未改动协议/传输逻辑）；`app-debug.apk` 63,708,549 字节，SHA-256 `96dd62a7e708a4546eaf364d63b946630af6a735e036e4308c24e74a55346660`。
- **模拟器 UI（L3）**：Pixel_10（Android 17，1080×2424，headless）安装新 APK（宿主既有 Z 8 Mock 自动连接）：
  - 连接页断开态：状态栏下紧接「连接相机」+ 设置按钮与副标题，随后为「搜索相机」「USB 连接相机」两个按钮，无「手动输入相机 IP」按钮；引导卡第 3 步与底部说明已移除手动 IP 文案（截图 `42-connect-home-compact.png`）。
  - 已连接态：紧凑头部 + 已连接卡正常；相机页/连接页顶部不再出现双重状态栏留白。
  - 设置面板：「关于」区依次显示 NikonSpeed 1.0.0、开发者 seagazer、主页 github.com/seagazer、联系方式 lifeflowon@gmail.com 与免责声明（截图 `43-settings-about-developer.png`）。
- **局限（L3，不越级）**：仅模拟器深色主题验证；浅色主题、横屏/字体缩放未专项验证；主页/邮箱点击外链跳转未逐一验证目标应用（系统无浏览器/邮件应用时静默忽略）。真实手机外观待用户确认。

### 4.14 遥控控制模块（R23 / ADR-017）L2/L3 验证（2026-12-22 15:57–15:58）

- **背景**：用户 2026-12-22 要求「调研一下 snapbridge 控制相机的功能，在当前 app 中新增一个控制模块，可以实现 app 可以远程操控相机功能」。调研见 `doc/context/snapbridge-control-research.md`（E14 官方功能说明；E15 libgphoto2/N-link/ZENCHE 协议依据）。
- **实现概要（ADR-017）**：
  - 传输层：`PtpTransport` 新增 `dataOut(opcode, params, data, timeoutMs)`；`PtpIpConnection` 发送 `OperationRequest(DataPhase=2)` + `StartData(9: txId+u64 长度)` + `Data(10)/EndData(12: txId+分片 ≤64 KB)` 后读响应（兼容 Probe/Event）；`PtpUsbConnection` 发送 `Command` + `Data(type 2、同 opcode/txId)` 容器后读 `Response`；`NikonCameraClient.setDevicePropValue(0x1016)` 使用。
  - 协议封装（`protocol/RemoteControl.kt`）：`DevicePropDesc`（`0x1014` 解析/`encode`，GetSet=1 可写，枚举/区间 ≤512 选项）；`LiveViewFrame`/`parseLiveViewFrame`（`extractJpeg` SOI..EOI；大端帧头 major/whole/display 域，缺头回退 4000×3000）；`ShutterValues`（0x500D 1/10000 s 档位表 + `0xD100` 高低 16 位分数打包/解析/格式化）；`RemoteValues` 标签；`RemoteControlClient`（6 项属性读写，快门 `0x500D`+`0xD100` 双源下发 + 回读 5% 容差确认；`0x9201/0x9203/0x9202` 实时取景；`0x9205`→150 ms→`0x90C1` 触摸对焦；`0x90C1`→1.2 s→`0x9207 [0xFFFFFFFF,0]`，`0x2006` 单参回退、`0x2005` `0x100E` 回退、忙重试；录像 `0x9435`+`0x920A/0x920B`）。
  - Android：`remote/RemoteControlManager.kt` 状态机（IDLE/STARTING/LIVE/ERROR，帧循环 ~90 ms 间隔、操作优先、拍摄保护窗口、代际计数、离开/断开清理与相册刷新、自拍倒计时）；`ui/RemoteControlScreen.kt`（底部第 3 个「遥控」页签：固定 3:2 取景框/对焦框/状态 Chip/倒计时、对焦+快门+录制按钮、自动对焦与自拍 Chip、6 项参数卡片与选择 BottomSheet）；`MainViewModel`/`NikonStRoot`：5 页签、切页/断线/重连联动、`isTransferring || liveViewActive || recording` 屏幕常亮、`isTransferring || liveViewActive` 且非 USB 时持有 Wi‑Fi 低延迟锁（`distinctUntilChanged`）。
  - 模拟相机：`MockNikonCamera`/`MockUsbPtpCamera` 支持 data-out、属性表（`0x500D`↔`0xD100` 联动）、实时取景帧（512 B 大端头 + JPEG）、AF/ChangeAfArea/拍摄新增对象/录像/应用模式与能力开关（`liveViewSupported`、`captureMediaSupported`、`captureSingleParamOnly`、`movieSupported`）；`tools/mock_camera/mock_camera.py` 同能力（实时取景循环 `media/prev_*.jpg` 真实 JPEG，拍摄在内存追加新 `DSC_nnnn.JPG` 并发送 `0x400D`，`GetDeviceInfo` 声明遥控操作/事件/属性）。
- **构建与单测（L2/L3）**：`./gradlew :app:testDebugUnitTest` **67/67** 通过（新增 9 项：`RemoteControlTest` 4 项——DevicePropDesc 枚举/区间/只读解析与编码、`parseLiveViewFrame` JPEG/display/whole/默认域与 `afCoord`、`ShutterValues` 档位/`formatStd`/打包分数往返、`RemoteValues` 标签；`RemoteControlIntegrationTest` 4 项（PTP/IP）——实时取景/触摸对焦/6 项属性/快门双源/拍摄/录像、`0x9207` 单参与 `0x100E` 回退、不支持实时取景与只读属性报错、`0x500D` 只读时经 `0xD100` 写入成功；`PtpUsbConnectionTest` 新增 USB 遥控 1 项——`0x1016` data-out 容器/属性/取景/触摸对焦/拍摄/录像）；原有 58 项全部通过；`./gradlew :app:assembleDebug` 成功：`app-debug.apk` **64,519,668** 字节，SHA-256 `52730f40f846ac97e36fd77458bc6ab4c55f0fdb14e4b8e8ef3c4f4e71b5a628`；`lintDebug` 0 errors / 14 warnings / 1 hint（无新增）。
- **模拟器 E2E（L3，最终构建）**：Pixel_10（Android 17，1080×2424，headless）+ `python3 tools/mock_camera/mock_camera.py --port 15740 --verbose`（标准模式，无节流）；`pm clear` 后启动自动连接 `10.0.2.2:15740`：
  - 底部 5 个页签（连接/相机/遥控/传输/本地），点「遥控」→ 日志 `NikonStartLiveView`、周期 `NikonGetLiveViewImage`（15:57:58–15:58:37 约 8–10 fps，无节流回环）→ 取景框显示 mock 循环的真实预览帧（截图 44），「拍摄参数」显示 6 项：拍摄模式 A 光圈优先、快门速度 1/125、光圈 f/4、ISO 800、曝光补偿 +0.0 EV、白平衡 自动（`GetDevicePropDesc 0x500e/0x500d/0x5007/0x500f/0x5010/0x5005` + `GetDevicePropValue 0xd100`）。
  - 点击取景画面 `(600,560)` → `NikonChangeAfArea (2240,1129)` + `NikonAfDrive`，画面叠加暖金对焦框（截图 45）；点击快门（自动对焦开）→ `NikonAfDrive`（15:58:02）→ `NikonInitiateCaptureRecInMedia [0xffffffff,0]`（15:58:03）→ mock `remote capture #1 -> DSC_1007.JPG handle=0x290003ef`，Snackbar「已拍摄」（截图 46），取景在保护窗口后恢复。
  - 滚动到「拍摄参数」→ 点「光圈」打开选择面板（f/1.4…f/16，当前 f/4 高亮；截图 47）→ 选 f/5.6：`SetDevicePropValue 0x5007 -> 560` + 整组重读；点「快门速度」→ 选 1/800：`SetDevicePropValue 0x500d -> 13`、`SetDevicePropValue 0xd100 -> 66336`（0x00010320 = 1/800）并回读确认；UI 显示 1/800 与 f/5.6（截图 48）。白平衡 白炽灯（`SetDevicePropValue 0x5005 -> 6`）在 15:54 的同代码构建（仅取景框宽高比策略不同）验证，最终构建未重复该步骤，但同一 `0x1016`/枚举 desc 路径已由光圈与快门覆盖。
  - 点「录制」：`NikonChangeApplicationMode [1]` + `NikonStartMovieRecInCard`，按钮变粉色 Stop 图标、标签「停止」、Snackbar「开始录制」（截图 49）；再点停止：`NikonEndMovieRec` + `NikonChangeApplicationMode [0]`。
  - 点「自拍: 关」→「自拍: 2s」，点快门：取景框中央倒计时「2」与「自拍倒计时」标签（截图 50），约 2 s 后自动 `NikonAfDrive` → `NikonInitiateCaptureRecInMedia` → `remote capture #2 -> DSC_1008.JPG handle=0x290003f0`。
  - 点「相机」页签：自动 `NikonEndLiveView`（`remote live view OFF`）+ `GetObjectPropList` 重新列表，相册从 6 文件 19.7 MB 变为 **8 个文件 · 20.6 MB**（截图 51，含两张新拍的 `DSC_1007/1008.JPG`）。
  - 原始日志：`logs/remote-e2e-mock.log`（mock 全量，含 482 次 `NikonGetLiveViewImage`）与 `logs/remote-e2e-logcat.txt`（App `NikonSt` logcat，已过滤逐帧 `GetLiveViewImage` 行，保留连接/属性/对焦/快门/data-out 响应）。日志与截图 44–53 均来自最终 APK（SHA-256 `52730f40…`，15:57 安装）。
- **发现并修复（E2E 过程中）**：初始实现让取景框宽高比跟随每帧 JPEG（mock 循环播放不同宽高比的预览图），点击「录制」时取景框高度随帧变化导致按钮位置上下跳动、点击落空；改为**固定 3:2 取景框 + `ContentScale.Fit`**（真实相机实时取景帧宽高比固定，不依赖 mock 行为），并重新跑通最终构建全流程（截图 44 起为固定 3:2 取景框）。
- **局限（L3，不越级）**：仅模拟器 + Python mock（实时取景帧为 mock 循环的真实预览 JPEG，非 Z6II 实时取景输出；`0x1016` 写入仅验证到自研 mock）；**未在真实 Z6II 上实测**遥控指令是否全部开放、实时取景帧率/分辨率、AF 框落点、快门双源接受度、录像前置条件与白平衡/模式标签（L4 挂起 P8/B7）。

### 4.15 反馈第 7 轮（R24 / ADR-018）L2/L3 验证（2026-12-22 22:44–22:52）

- **背景**：用户 2026-12-22 反馈 3 项：① 连接页 USB 相机卡片不显示 `USB 04...` / 尼康相机 / 高速传输，Wi‑Fi 连接不显示 IP/端口；② 遥控对焦时对焦框与相机实际对焦点不一致；③ 拍摄参数需点进二级菜单，改为可直接左右滚轮滑动调整。
- **实现概要（ADR-018）**：
  - 连接页：`UsbCameraCard` 移除副标题；`FoundCameraCard` 副标题仅保留来源标签；上次连接卡移除 `host:port` 行；`ConnectedCard` Wi‑Fi 不显示 host；`CameraSessionManager`/`MainViewModel`/`ConnectScreen` 文案去除 IP/端口（「正在连接相机…」「检测到相机 Wi‑Fi，正在直接连接相机…」「已发现相机」、失败提示与三步引导）。
  - 对焦：`protocol/RemoteControl.kt` 新增 `NormalizedRect`、`LiveViewFrame.jpegWidth/jpegHeight/cameraAfArea`；`parseLiveViewFrame` 按 v1/v2 帧头解析 display/JPEG 域与 AF 区块（43–46 + 48 起 4×u16，上限 42/64，whole 域越界槽位丢弃，角色优先级 跟踪 > 选中主体 > 主体 > 主控制 > 次控制），显示域不可用回退 JPEG 居中域 → whole 域 → 默认 4000×3000；`RemoteControlManager` 每帧回显 `cameraAfArea`，点击先清空回显并画点击点；`RemoteControlScreen` 用 `fitRect` 将点击仅在 `ContentScale.Fit` 实际显示图像区归一化（黑边忽略），优先用 `AfBoxOverlay` 绘制相机回显区域（最小 36 dp），无回显回退 44 dp 点击框。
  - 参数：删除 `PropertyRow`/`PropertyPickerSheet`，改为 `PropertyWheelRow` + `ParameterWheel`（`LazyRow` 104 dp 固定选项、对称 `contentPadding` 居中、`rememberSnapFlingBehavior` 按中心吸附、居中项胶囊高亮/相邻淡显、仅在滚动停止且值不同于当前值时写入、busy 禁用+行尾 16 dp 进度、`currentIndex/busy` 变化回中、合成首项兼容枚举外的相机当前值）。
  - 模拟相机：`MockNikonCamera`/`MockUsbPtpCamera`/`tools/mock_camera/mock_camera.py` 在 `ChangeAfArea` 后于帧头回显活动 AF 区域。
- **构建与单测（L2/L3）**：`./gradlew :app:testDebugUnitTest` **70/70** 通过（新增 3 项：display 域 AF 回显换算与 `afCoord` 互逆、角色优先级/越界槽位/计数校验、v1 无 display 的 JPEG 居中域回退；`RemoteControlIntegrationTest` 断言 `touchFocus` 后下一帧 `cameraAfArea` 中心）；`assembleDebug` 成功：`app-debug.apk` **64,818,632** 字节，SHA-256 `bdca5023da90300ace6ac204f9234269ef3c7374a3fc1c589ad01d0c981911c9`；`lintDebug` 0 errors / 14 warnings / 1 hint。
- **模拟器 E2E（L3）**：Pixel_10（Android 17，1080×2424，headless）+ `python3 tools/mock_camera/mock_camera.py --port 15740 --verbose --reset-pairing`；`pm clear` 后启动自动连接 `10.0.2.2:15740`：
  - 连接页已连接卡仅「Z 8 (Mock) / 标准 PTP 模式 / 已连接」；断开后发现的设备卡副标题仅「Wi‑Fi 扫描」、状态「已发现相机」、引导卡不再出现 `192.168.1.1:15740`（截图 54 `screenshots/54-connect-no-ip-port.png`）。
  - 重连后进入「遥控」：实时取景约 10 fps；6 项参数全部为行内滚轮（拍摄模式 A 光圈优先、快门 1/125、光圈 f/4、ISO 800、+0.0 EV、自动 居中胶囊高亮，左右相邻项淡显；进入页面期间 mock 无任何 `SetDevicePropValue`）；慢速左滑快门速度轮 1/125→1/100：`0x500d -> 100` + `0xd100 -> 65636` 单次写入并整组重读；左滑光圈轮 f/4→f/8：`0x5007 -> 800`；点选 ISO 右侧项 ISO 800→ISO 1600：`0x500f -> 1600`；左滑白平衡 自动→日光：`0x5005 -> 4`（截图 55/57/58）。
  - 对焦：点击取景黑边 `(120,600)` 无 `NikonChangeAfArea`；点击 `(540,620)` 下发 `(2000,1400)`；同一屏幕点 `(800,620)` 跨不同宽高比帧多次点击依次下发 `(3044,1400)`、`(3376,1400)`、`(3046,1400)`，与按 fit 显示矩形预测值一致（旧实现统一按整框算成 3044）；mock 帧头回显活动 AF 区域后对焦框绘于回显位置（中心与点击一致，最小 36 dp，截图 56 `screenshots/56-remote-focus-camera-echo.png`）。
- **发现并修复（E2E 过程中）**：首版 `ParameterWheel` 用 `viewportWidthPx/2` 对比 `LazyListItemInfo.offset` 判居中，但 LazyList 的 item offset 相对内容起点（content padding 之后），导致初始状态误判后一项居中并立即误写 `0x500E -> 4` 且高亮错位；改为按内容坐标 `itemWidthPx/2`（居中项 offset≈0）判定后复测初始无写、高亮居中正确。
- **局限（L3，不越级）**：真实 Z6II 上 `0x9205` 落点与机身 AF 框是否重合、帧头 AF 区块实际版式/取值（若不匹配会自动回退点击点框，需记录真实帧头调整）、行内滚轮在真机 PTP 写入耗时下的禁用/回弹观感均未实测（L4 挂起 P8）；USB 相机卡片无 VID/PID 副标题仅编译/代码评审验证（模拟器无 USB PTP 相机）；仅浅色主题与模拟器字体验证滚轮视觉。

### 4.16 反馈第 8 轮（R25 / ADR-019）L2/L3 验证（2026-12-22 23:16–23:30）

- **背景**：用户 2026-12-22 反馈 6 项：① 连接页 USB 已连接时不再显示 Wi‑Fi 相关信息；② 「上次连接」条目与「搜索相机」「USB 连接相机」字体/高度统一并优化视觉；③ 相机列表已下载照片屏蔽下载勾选，本地删除后可重新下载；④ 拍摄参数界面重做为 Lumia 风格水平拨盘；⑤ 本地点击照片不显示「左右滑动切换」提示；⑥ 本地视频支持 App 内预览播放与简单操作。
- **实现概要（ADR-019）**：
  - 连接页：`usbConnected` 为真时副标题「USB 高速传输 · 原图快传 · 断点续传」、底部提示不再提 Wi‑Fi；「搜索相机」「USB 连接相机」「上次连接」统一 54 dp 高、`titleMedium` 主文案、20 dp 图标、10 dp 间距，上次连接卡加 `History` 图标与「快速连接」。
  - 已下载屏蔽：`isDownloaded = 本地同名同大小副本 || 已完成任务记录`；已下载格隐藏选择圈、长按为空操作、全选/底部全选/`toggleSelect`/`selectAll`/下载入队均跳过；`deleteLocal` 移除对应完成记录；`refreshLocal` 在查询前快照已完成任务、查询后清理本地缺失的完成记录（避免发布/查询竞态）；连接成功与切换相机/本地页刷新本地列表；`_localMedia` 更新时从选择集剔除已下载项；`CameraViewer` 同源判定。
  - 遥控拨盘：`ExposurePanel` 改为 6 个圆形参数旋钮横排（图标 + 紧凑值 + 名称，选中主色高亮、只读锁标、写入中进度）+ 下方 `ParameterDial` 浅弧刻度盘（108 dp 半径、14° 步进、60° 半扫掠、居中长刻度高亮 + 细分刻度、固定暖金指针与圆点、居中大号读数；拖动 26 dp/档、松手弹簧吸附、点刻度按角度跳档；仅吸附到与相机当前值不同才 `0x1016` 写入；busy/非 LIVE/拍摄中禁用并显示「写入中…」，失败由整组重读回弹；只读项显示锁与「只读」；合成首项兼容枚举外当前值）。
  - 查看器/视频：相机与本地查看器信息胶囊移除「左右滑动切换」；本地视频页 `LocalVideoPage` 用 `AndroidView` + 系统 `VideoView` 按视频宽高比适配，自动播放，底部播放/暂停按钮 + 当前/总时长 + Material3 `Slider` 拖动 seek，中央暂停/重播 `Surface(onClick)` 大按钮与全画面点击切换，滑离/打开信息/删除弹窗暂停，`DisposableEffect` 释放，错误提示「无法播放该视频」；不新增依赖/权限。
- **构建与单测（L2/L3）**：`./gradlew :app:testDebugUnitTest` **70/70** 通过（纯 UI/状态逻辑变更，无新增协议测试）；`assembleDebug` 成功：`app-debug.apk` **64,952,100** 字节，SHA-256 `e80fcbf1018f6c1da7e07ecac649d728a0c1aef07d55a5e29cdbd5ee68d30c07`；`lintDebug` 0 errors / 14 warnings / 1 hint（无新增）。
- **模拟器 E2E（L3，最终构建）**：Pixel_10（Android 17，1080×2424，headless）+ `tools/mock_camera/mock_camera.py`（15740，标准模式，`--verbose --reset-pairing`），`pm clear` 后自动连接：
  - **连接页（截图 64）**：停止 mock 后重启 App 得到空闲态，`uiautomator dump` 实测三个可点击节点「搜索相机」`[42,420][1038,562]`、「USB 连接相机」`[42,588][1038,730]`、「上次连接：Z 8 (Mock)」`[42,756][1038,898]` 均为 142 px 高（54 dp，间距 28 px = 10.7 dp）；三处主文案节点高度均 61 px（`titleMedium`）；截图确认填充/描边/描边卡片视觉统一。
  - **已下载屏蔽与删除重下（截图 59/60/62/63）**：下载 `DSC_1002.JPG`（mock `GetPartialObject 0x290003e9` 193,703 字节）完成后相机网格该格仅「已下载」角标、无「选择 DSC_1002.JPG」复选框，长按 800 ms 停留在网格、无选择栏/未打开查看器；点「全选」显示「已选 5 项」（6 项中排除 1 个已下载）；进入「本地」打开 DSC_1002 查看器，信息胶囊为「照片 / 2026-12-22 23:19 / 1400 × 2097」无「左右滑动切换」（截图 61），点删除并确认后返回相机页，该格恢复复选框与「已下载」角标消失；点查看器恢复「下载原图 (189 KB)」，下载后变回「已保存到本地图库」并再次出现灰黑遮罩/「已下载」角标（第二次 `GetPartialObject 0x290003ea`）；最终构建重做删除→重下流程：重新下载 `DSC_1002.JPG` 后相机网格立即显示「已下载」且无复选框（`logs/feedback8-mock.log`、`logs/feedback8-logcat.txt`）。
  - **遥控拨盘（截图 65/66）**：进入遥控页约 10 fps 实时取景，6 个参数旋钮显示 `A / 1/125 / f/4 / ISO 800 / +0.0 EV / 自动`，期间 mock 无任何 `SetDevicePropValue`；点选「快门速度」旋钮（高亮切换，无写入）后向左慢拖 90 px（约 1.3 档）吸附至下一档，单次写入 `0x500d -> 100` + `0xd100 -> 65636` 并整组重读，旋钮值与拨盘读数更新为 1/100；点选「ISO」后左拖 90 px：`0x500f -> 1600` 单次写入；点选「光圈」后点击右侧相邻刻度（角度换算）：`0x5007 -> 800`（f/4→f/5.6）单次写入；最终构建复测初始 0 次写入、快门拖动单次 `0x500d`+`0xd100` 写入（`logs/feedback8-final-mock.log`）。
  - **本地视频播放（截图 67）**：先以 `screenrecord` 生成的 0 时长 MP4 验证 VideoView 可出帧与控件（时长 0 → 立即完成显示重播图标，据此改用有效样本）；随后使用 10 s Big Buck Bunny 640×360 H.264 样本经 `/tmp` 临时 mock 副本（未入库，7 项清单含 `BUNNY_TEST.MP4`，`logs/feedback8-video-mock.log`）由 App 勾选下载（`GetPartialObject 0x61000400 991,017 字节`）落盘 `Pictures/NikonST/`；本地页打开视频 1.2 s 后显示 `0:01 / 0:10` 且底部为暂停按钮（自动播放），点击画面暂停（`0:03` 冻结，中央与底部均显示播放图标），点击中央播放按钮恢复（`0:05`）；底部按钮播放/暂停、进度条拖动（暂停态拖至约 0:04 后从该处继续播放）均生效；滑到下一张照片再滑回时视频保持暂停；最终构建复测自动播放→点击暂停→中央按钮恢复通过（`logs/feedback8-logcat.txt`）。
- **过程中发现并修复**：① 暂停态中央播放按钮为非点击 `Surface` 时，点击画面中央无法恢复播放（只有底部按钮可用）→ 给中央 `Surface` 增加 `onClick = { togglePlayback() }`，最终构建复测通过；② 已下载格 `onLongClick = null` 时 Android 将长按回落为点击会直接打开查看器 → 改为空操作 lambda，复测长按停留在网格；③ 下载刚完成的极短窗口内 `localMedia` 尚未刷新，`downloaded` 可能误显示为未下载并允许重复入队 → `isDownloaded` 同时认可当前 COMPLETED 任务记录，`refreshLocal` 清理本地已缺失的完成记录（查询前快照避免竞态），`deleteLocal` 即时移除记录；最终构建复测全选 5/6 与删除重下。
- **局限（L3/L2，不越级）**：模拟器无 USB PTP 设备，「USB 已连接时隐藏 Wi‑Fi 副标题/提示」仅代码/编译走查（L2），未做 UI 实拍；拨盘仅模拟器 + Python mock 验证读数/单次写包/相邻刻度点击，**真实 Z6II 在 PTP 写入耗时下的禁用/回弹手感、相机拒绝回滚与触摸精度未实测（L4 并入 P8/B7）**；视频仅模拟器 H.264 640×360 样本（软件解码），**真实 Z6II 录制的 MP4/HEVC/高码率/带音频在 `VideoView` 的解码与拖动定位未实测**；临时视频 mock 与样本不在仓库内；仅浅色主题、竖屏 1080×2424 验证。

### 4.17 反馈第 9 轮（R26 / ADR-020）L2/L3 验证（2026-12-24 15:47–15:55）

- **背景**：用户 2026-12-24 反馈 7 项：① 打开 App 后不要自动扫描；② 整个 App 内 UI 设计统一规范（字体大小、颜色、样式、尺寸等）；③ 本地照片列表图片缩放模式填充满 item（目前部分照片留黑边）；④ 本地照片点击查看大图添加共享元素动效；⑤ 分析其他适合交互动效的位置并按 MD3 规范适当添加；⑥ 照片详情删除相机/镜头序列号；⑦ 照片预览页右上角添加半透明直方图区域。
- **实现概要（ADR-020）**：
  - 启动不自动扫描：`MainViewModel.init` 删除 `startScan(autoConnect = true)`，只 `refreshLocal()`；连接页引导第 3 步文案改为「在 NikonSpeed 中点击「搜索相机」」。
  - UI 统一：`Theme.kt` 新增 `AppDimens`/`AppShapes`/`AppOverlays`/`AppMotion` 与 `labelSmall`；`Components.kt` 新增 `AppTopBar`（全页签 `titleLarge` 22 sp 标题 + `bodySmall` 副标题）与 `SectionTitle`；连接页标题 28→22 sp、相机页标题 16→22 sp、设置弹层标题 24→22 sp；标准按钮 46/48/52→48 dp + 18 dp 图标，快捷入口保持 54 dp/20 dp；弹层圆角 28 dp；网格 4/3/12 dp；进度条默认轨道；覆盖层黑色透明值/录制红改引 `AppOverlays`。
  - 本地缩略图铺满：`LocalGalleryRepository.loadThumbnail` 改为源文件解码（图片按 EXIF 方向采样 ≤512 px、RAW 取 512 KB 头内嵌 JPEG，视频/失败回退 MediaStore）；`LocalCell` `ContentScale.Crop` + 圆角裁切铺满方形 item。
  - 共享元素：`NikonStRoot` 包 `SharedTransitionLayout` + `AnimatedContent(activeViewer, contentKey = viewer/main)`；`ui/SharedTransition.kt` 提供 `SharedPhotoHost` / `Modifier.sharedPhotoBounds`（`sharedBounds` + `ResizeMode.scaleToBounds(ContentScale.Crop, Center)`，320 ms emphasized-decelerate）；本地网格格图与查看器 fit 后真实图片 Box 共用 key `local-photo-<id>`；`ZoomableImage` 改为外层手势 Box + 居中 fit 图片 Box（`graphicsLayer` 缩放/平移），关闭反向收回，滚动位置保留。
  - MD3 动效：页签 Shared Axis X；查看器开合淡入淡出；底部选择栏竖向滑入滑出；连接状态卡 Fade Through；相机选择圈颜色过渡、勾选/已下载徽标缩放淡入、遮罩过渡、刷新图标/进度条淡入淡出；缩略图 Crossfade；网格/任务列表 `animateItem()`；查看器操作区 5 态交叉淡入淡出；双击缩放 250 ms 动画；遥控拨盘切换横向滑动淡入淡出、旋钮选中色过渡、倒计时数字缩放淡入；直方图淡入缩放。
  - 去序列号：`appendExifRows` 删除「机身序列号」「镜头序列号」两行（解析保留不展示）。
  - 直方图：`data/Histogram.kt`（64 档 RGB 归一化，忽略透明像素，峰值跳过 0/255 极值箱）+ `ui/HistogramPanel.kt`（96×96 采样、112×60 dp `AppOverlays.panel` 圆角面板、`BlendMode.Screen` 三通道曲线、淡入缩放）；相机/本地查看器照片页顶栏下方右上角显示，视频页隐藏。
- **构建与单测（L2/L3）**：`./gradlew :app:testDebugUnitTest` **76/76** 通过（新增 `HistogramTest` 6 项）；`assembleDebug` 成功：`app-debug.apk` **65,107,572** 字节，SHA-256 `70668d716b7d22df779aaf84acbe6e12ed38cafbd5a979881d615b1c6733a2fd`；`lintDebug` 0 errors / 14 warnings / 1 hint。
- **模拟器 E2E（L3）**：Pixel_10（Android 17，1080×2424，headless）+ `tools/mock_camera/mock_camera.py --port 15740 --verbose --reset-pairing`：
  - **启动不自动扫描（日志 `logs/feedback9-no-autoscan-launch.log`）**：`am force-stop` 后 `adb logcat -c` 冷启动 App 并等 4 s：`NikonSt` logcat 0 行、mock 日志行数 88→88（无发现/连接）；首次 `pm clear` 后启动 4 s 同样 logcat 0 行、mock 首条 `InitCommand` 出现在 15:49:46（点击「搜索相机」之后）；连接页空闲态截图 68，引导第 3 步为「在 NikonSpeed 中点击「搜索相机」」；点击「搜索相机」后正常发现 `10.0.2.2:15740` 并连接进入相机相册。
  - **本地网格铺满（截图 69/77）**：下载 `DSC_1002.JPG`（1400×2097 竖图）与 `DSC_1001.JPG`（2000×1336 横图）后，本地页两格均由照片铺满（纵向/横向原图均按 1:1 居中裁切，无黑边），标题为 `AppTopBar` 统一 22 sp。
  - **共享元素（截图 70）**：`animator_duration_scale=5` 慢放下点开本地照片，截到过渡中间帧：照片已从网格格子放大至接近查看器位置，网格顶栏「本地照片」与底部导航/查看器底部面板仍在交叉淡出；过渡结束照片按 fit 居中显示（`screenshots/71`）；按返回后回到本地网格、照片仍在原位（滚动未重置）。
  - **直方图（截图 71/72/77）**：本地竖图查看器右上角显示 112×60 dp 半透明圆角面板与 RGB 直方图曲线；相机查看器竖图同样显示；深色主题下本地查看器显示正常；双击 2.5× 后照片放大且直方图保留（临时截图 `/tmp/s79-zoom.png`）。
  - **照片详情去序列号（截图 73）**：本地查看器「照片信息」`uiautomator dump` 文本为 `照片信息 / 文件名 / DSC_1002 (1).JPG / 类型 / 照片 / 大小 / 189 KB / 分辨率 / 1400 × 2097 · 2.9 MP / 拍摄时间 / 2026-12-24 15:50 / 位置 / Pictures/NikonST`；相机查看器信息文本为 `照片信息 / 文件名 / DSC_1002.JPG / 类型 / JPEG 照片 / 大小 / 189 KB / 拍摄时间 / 2026-12-21 10:05 / 状态 / 已下载到本机图库`；两处均无「机身序列号」「镜头序列号」。
  - **统一 UI 走查**：连接页已连接卡（截图 75，深色）、相机相册（截图 76，深色）、遥控页（截图 74）、传输页、本地页的标题均为 22 sp `titleLarge` + `bodySmall` 副标题；设置与照片信息弹层标题均为 `titleLarge`；连接页三入口 54 dp、卡内/查看器按钮 48 dp；遥控页离开触发 `EndLiveView`（mock 日志 `remote live view OFF`），全程 `AndroidRuntime:E` 无崩溃。
- **过程中发现并修复**：① `ZoomableImage` 重构为外层手势 Box + 居中 fit 图片 Box 后，初版内层手势 Box 未设 `contentAlignment = Center`，竖图/横图在查看器内顶部对齐而非垂直居中（首轮 E2E 截图发现）→ 增加居中后复测截图 71/72 恢复正常居中；② 查看器进入时曾对整个页面加 `scaleIn(0.94)`，慢放截图显示 HorizontalPager 相邻页在右侧露出（截图 70 初版）→ 移除整页缩放，仅保留共享照片的容器变换与背景淡入淡出；③ 首版 `HistogramTest.channelsAreSeparatedPerColor` 期望值错误（无内部档位时峰值取全局最大，极值档为 0.5 而非 1.0）→ 修正断言后 76/76 通过。
- **局限（L3/L2，不越级）**：仅在 Pixel_10 模拟器（浅色 + 深色、竖屏 1080×2424）验证；**真实手机上的共享元素观感/流畅度、直方图在真实 Z6II 照片上的可读性、统一 UI 规范的实际观感未在真机确认（L4 待用户）**；共享元素中间帧以 `animator_duration_scale` 慢放截图取证，未做常速逐帧分析；页签切换 Shared Axis X 仅代码/编译与操作走查（无中间帧截图）；本地缩略图修复结构性改为源解码+`Crop`（AOSP 模拟器 thumbnail 本不带黑边，未在带黑边 ROM 上复现对比）；视频缩略图仍走 MediaStore（若真机视频帧也带黑边需另补）。

### 4.18 反馈增量（R27 / ADR-021）L2/L3 验证（2026-12-24 16:00–16:17）

- **背景**：用户 2026-12-24 反馈「本地照片中的视频进度条滑块移动不顺滑，一跳一跳的，滑块也不需要这么大，优化一下ui设计」。
- **实现概要（ADR-021）**：
  - `ui/VideoPlaybackClock.kt`（纯 Kotlin）：锚点位置 + 单调时钟外推 `predictedMs(now)`；`sync(actual, now)` 偏差 >150 ms 立即 `reset` 重锚，否则每次 ≤8 ms 修正；`shouldPoll`/`markPolled` 节流 250 ms。
  - `ViewerScreen.LocalVideoPage`：`LaunchedEffect(playing, prepared)` 每 16 ms 外推更新 `positionMs`（`seeking` 时跳过），每 250 ms 读 `VideoView.currentPosition` 校准；`onPrepared`/`onCompletion`/重播重置时钟；拖动/点按松手从 state 读最新 `positionMs` 作为目标 `seekTo` 并重置时钟（修复旧闭包 `positionMs` 导致 `ended` 未清零）；`onSeekFinished` 签名改为无参，避免捕获 composition 期旧值。
  - UI：`VideoPlaybackControls`（36 dp 播放/暂停/重播按钮、`labelMedium` 等宽数字时间标签最小宽 34 dp 分列两侧）+ `VideoProgressSlider`（Material3 `Slider` 自定义 `thumb`：12 dp 主色圆点，`SliderState.isDragging` 时 1.35× 150 ms 动画；`track`：Canvas 3 dp 圆头细轨道，主色已播放 + 白色 24% 未播放，无停止点）；Slider 保留 48 dp 最小触控热区与语义。
- **构建与单测（L2/L3）**：`./gradlew :app:testDebugUnitTest` **83/83** 通过（新增 `VideoPlaybackClockTest` 7 项）；`assembleDebug` 成功：`app-debug.apk` **65,126,512** 字节，SHA-256 `f333e4614c5a09805b425e38eda7ac3252b211fcd34d3d0657b97fd6aa7daadf`；`lintDebug` 0 errors / 14 warnings / 1 hint。
- **模拟器 E2E（L3）**：Pixel_10（Android 17，1080×2424，headless，深色主题）+ `/tmp/nikonst-mock-video` 临时 mock 副本（`tools/mock_camera` 复制 + 上轮 10 s H.264 640×360 `BUNNY_TEST.MP4` 作为第 7 个媒体项，未入库；15740 端口，`--verbose --reset-pairing`）：App 打开不自动扫描 → 点「搜索相机」连接（7 个文件 20.6 MB）→ 相机网格勾选 `BUNNY_TEST.MP4` 下载（`GetPartialObject 0x61000400` 991,017 字节）→ 本地页出现「共 3 个文件」与 `BUNNY_TEST (1).MP4`：
  - **新滑块 UI（截图 78）**：本地页打开视频自动播放，控制条显示 22 dp 暂停图标（36 dp 按钮）、`0:02`/`0:10` 等宽时间、12 dp 主色圆点（约 31 px）与 3 dp 轨道；`uiautomator dump` 文本 `['0:03','0:10', 'BUNNY_TEST (1).MP4', '1 / 3', ...]`、`content-desc` 含「暂停」。
  - **连续位移采样（`logs/feedback10-video-motion-sample.txt`）**：播放中循环 `adb exec-out screencap` 解析原始 RGBA，在滑轨行（y≈1352）取主色像素最右缘作为滑块右缘：10 次采样 `x=274→334→403→477→565→640→715→797→872→949`（约 8.8 s，平均 ~73 px/s；10 s / 768 px 轨道理论 76.8 px/s），相邻采样速度 63.5–86.8 px/s（截屏耗时抖动所致），轨迹连续无停滞。
  - **拖动（截图 79）**：`input motionevent DOWN 500 1352` + `MOVE 560` + `MOVE 640` 后截屏：圆点放大（1.35×，约 42 px）且轨道跟随至 0:05、时间标签显示 `0:05`；`UP` 后落点由 `VideoView.seekTo` 决定。
  - **点按/结束态（修复验证）**：等待播放到 `0:10`（`content-desc` 为「重新播放」）后点按轨道 x=600：`uiautomator` 显示 `0:05`/`0:10`、`content-desc` 变「播放」（旧闭包 bug 修复）；点按 x=880（8.8 s）诊断日志显示 `seekTo target=8867` 后实际位置 ~8553（=8.33 s 关键帧 + 播放 0.22 s）；再点播放从 0:05 续播。
  - **关键帧落点调查**：临时诊断日志（已删除）确认 `VideoView.seekTo(int)` 为 `SEEK_PREVIOUS_SYNC`；解析 `BUNNY_TEST.MP4` 的 `stss` 仅 2 个关键帧（第 1 帧 0 s、第 251 帧 8.33 s），故 6.4 s 目标落回 0 s 是平台 API 落点行为；平滑时钟在 ≤250 ms 内 `sync` 重锚到实际位置，不产生额外跳变。诊断同时确认 `VideoView` 实例未被重建（同一 identityHashCode）、`VideoView` 断点/重播/暂停恢复逻辑正常。
- **过程中发现并修复**：① 点按轨道时 `Slider` 的 `onValueChangeFinished` 立即触发，早于 recomposition，旧实现从参数捕获的 `positionMs` 为旧值（结束态 10000），导致 `ended` 未清零、按钮仍显示「重新播放」→ 改为回调不传值，在 `LocalVideoPage` 闭包内直接读 state 的 `positionMs`（验证：结束态点轨道后变 0:05 + 「播放」）；② `VideoPlaybackClockTest.smallDriftIsNudgedNotJumped` 首版期望值写错（二次校准后应为 2010 而非 2016）→ 修正断言；③ `VideoProgressSlider` 轨道 `fraction>0` 时以 `stroke/2` 保底，避免极小进度圆头不可见。
- **局限（L3，不越级）**：仅在 Pixel_10 模拟器（深色主题、竖屏 1080×2424）验证；**真实手机上的滑块顺滑度、拖动放大手感与整体视觉未在真机确认（L4 待用户）**；连续性证据为 ~1 s 间隔截帧轨迹 + 7 项时钟单测，未做 60 fps 逐帧录屏分析；测试视频仅 10 s H.264 640×360 且关键帧稀疏（0 / 8.33 s），**真实 Z6II 视频（MP4/HEVC/高码率/关键帧密度）在 `VideoView` 的 seek 落点与解码流畅度未实测**；`seekTo` 落点为前一关键帧受限于系统 `VideoView` API（未引入 Media3）。

### 4.19 缺陷修复（R28 / ADR-022）L2/L3 验证（2026-12-24 23:14–23:22）

- **背景**：用户 2026-12-24 反馈「缩略图跳转到大图的共享元素动画有bug，会连带周边的图片组件一起执行动画，并且返回缩略图页面的动效也不对，分析修复一下」。
- **根因（慢放逐帧取证，`logs/feedback11-shared-element-trace.txt`）**：
  1. **周边照片连带动画**：`LocalViewer` 的 `HorizontalPager(beyondViewportPageCount = 1)` 会组合左右邻页，而 `ZoomableImage` 对每一页都传了 `sharedHost/sharedKey`；邻页 key 与网格相邻格子 key 相同，过渡时同时存在 2–3 组 sharedBounds 匹配。修复前慢放截帧：打开 index1 时网格 index1 与 index2 两格同时变成空占位，index2 竖图从屏外邻页飞入画面右侧；打开 index1 → 左滑到 index2 → 返回时横图（邻页）与竖图（当前页）同时在画面中飞行（`close_swipe_1.png`）。
  2. **返回缩略图动效不对**：`ResizeMode.scaleToBounds(ContentScale.Crop, Center)` 以“进入侧内容”为过渡源——返回时是网格格子的方形裁切缩略图（含 12 dp 圆角 `clip`），再按动画矩形（查看器横向 3:2 矩形）Crop 放大 → 画面先变成约 2× 放大的中心裁切、圆角同步放大，再缩回格子；`ZoomableImage` 内层 `Image` 使用 `ContentScale.Fit`，在非等比动画矩形中会留白。
- **修复（ADR-022）**：
  - `ViewerScreen.LocalViewer`：`sharedHost = if (page == currentIndex) photoHost else null`（邻页保持预加载，不参与匹配）。
  - `SharedTransition.kt`：`resizeMode = ResizeMode.RemeasureToBounds`；`ViewerScreen.ZoomableImage`：fit 图片 Box 内 `Image(contentScale = ContentScale.Crop)`（静止时 Box 宽高比=照片宽高比，Crop=Fit）。过渡每帧按动画矩形重测量两侧同构的完整照片 `Image(Crop)`：打开方形→完整照片平滑展开，返回完整照片→方形平滑收回，无中心放大裁切/无留白/无拉伸；网格侧 `clip(AppShapes.cell)` 在 sharedBounds 之后，圆角全程恒 12 dp。
- **构建与单测（L2/L3）**：`./gradlew :app:testDebugUnitTest` **83/83** 通过（纯 UI/动效修复，无新增单测）；`assembleDebug` 成功：`app-debug.apk` **63,986,601** 字节，SHA-256 `0fbd87b52d88ce791272c40fd5bdda40cb08ab951765b362251e72ee73342c3e`；`lintDebug` 0 errors / 14 warnings / 1 hint。
- **模拟器慢放对比（L3，Pixel_10 Android 17，1080×2424，深色主题，本地 3 项：视频 + DSC_1001 横图 + DSC_1002 竖图，`animator_duration_scale=10`，`logs/feedback11-shared-element-trace.txt`）**：
  - **修复前**：`open_1` 网格 index1/index2 两格同时变空占位；`open_2` 右侧出现邻图竖条；打开 index1 左滑到 index2 返回的 `close_swipe_1` 横图与竖图同时飞行。
  - **修复后打开（截图 80）**：仅 index1 横图一个共享元素从格子放大，保持完整横向画面（无黑边/无拉伸）；index0 视频格与 index2 竖图格内容保持不动并随网格淡出；随后查看器上下栏/直方图淡入。
  - **修复后返回（截图 81）**：仅 DSC_1001 从查看器矩形以完整横向场景平滑收缩（无中心放大裁切、无放大圆角），网格淡入，最终落入 index1 格子；网格三格 bounds 与初始一致（11..359 / 367..714 / 722..1069）。
  - **修复后滑动-返回（截图 82）**：打开 index1 → 左滑到 DSC_1002（3/3）→ 返回：仅竖图从查看器收缩回 index2 格子，index1 横图留在网格中不动，最终网格正常（uiautomator 文本「本地照片 / 共 3 个文件 / 今天 / 视频」）。
  - **常速回归（scale=1）**：点开 DSC_1001 → `DSC_1001 (2).JPG`/`2 / 3`；返回 → 本地网格；`AndroidRuntime:E` 无输出。
- **局限（L3，不越级）**：仅在 Pixel_10 模拟器（深色主题、1080×2424）以慢放截帧 + 常速回归验证；**真实手机上的动效观感/手感、快速连续点开-返回未实测（L4 待用户）**；返回过渡首帧以网格 512 px 缩略图为源放大，真实高像素照片的瞬时清晰度待真机观察；滑动到很远的照片（目标格子不在网格恢复视口内）时无共享匹配会回落为淡入淡出。

### 4.20 交互优化（R29 / ADR-023）L2/L3 验证（2026-12-24 23:45–00:00）

- **背景**：用户 2026-12-24 反馈「目前图片详情底部显示概要信息，要查看详细信息需要点击右上角的详情图标。优化下交互，底部显示概要信息，把概要信息向上滑动，可以拉出详细信息，而不需要进行右上角点击操作」。
- **实现（ADR-023）**：移除相机/本地查看器顶栏右上角 `Icons.Rounded.Info` 信息按钮与 `PhotoInfoSheet`（`ModalBottomSheet`）；新增共用 `ViewerInfoSheet`/`ViewerInfoSheetState`/`InfoDetailsReveal`/`PhotoInfoRows`/`InfoSheetScrim` 与纯 Kotlin `ViewerInfoPanelMotion`：收起态为把手（32×4 dp）+ 原概要内容，把手/概要区/操作区竖直 `draggable` 上滑时明细区 `height = detailHeight × progress` 裁切跟随（`progress > 0` 才组合明细，概要与操作区固定在底部）；松手按「速度 ≥125 dp/s 优先、否则进度 ≥50%」吸附，展开 300 ms emphasized-decelerate、收起 250 ms standard；`detailHeight = (maxHeight − 360 dp).coerceIn(180, 600)`；`36% × progress` 遮罩；展开时 `BackHandler` 先收起、`HorizontalPager` 禁止横滑、`LocalVideoPage` 暂停；收起/切页复位明细滚动。行数据与文案不变（R26 去序列号口径保持）。
- **构建与单测（L2/L3）**：`./gradlew :app:testDebugUnitTest` **90/90** 通过（新增 `ViewerInfoPanelMotionTest` 7 项）；`assembleDebug` 成功：`app-debug.apk` **64,002,985** 字节，SHA-256 `1cf901cc3b44186ec0324de6e883495fe09136f8fc27bec8e0a7e5c4a7366250`；`lintDebug` 0 errors / 14 warnings / 1 hint。
- **模拟器 E2E（L3，Pixel_10 Android 17，1080×2424，headless，深色；本地 3 项 + 临时 mock 7 项含 `/tmp` 注入完整 EXIF 的 `DSC_9001.JPG`，`logs/feedback12-info-panel-e2e.txt`，截图 83–88）**：
  - **收起态（截图 83）**：顶栏只剩返回/文件名/序号，无 `content-desc="照片信息"` 信息按钮；底部面板为居中把手 + 文件名/大小 + 胶囊 + 打开/分享/删除，概要标题 bounds `[53,2024][888,2073]`。
  - **拖动跟随（截图 84）**：`input motionevent` 按住慢拖到屏幕半程截屏，明细区已拉出约一半（「照片信息」标题 + 文件名/类型/大小/分辨率/拍摄时间等行），概要区与操作区 bounds 不变；继续拖到底松手展开（`uiautomator` 出现全部明细行，标题 bounds `[63,540][291,622]`，概要标题 bounds 仍 `[53,2024][888,2073]`，截图 85）。
  - **吸附与返回**：概要区快速下甩（`input swipe 540 2070→540 2350 120 ms`）收起；快速上甩（`540 2070→540 1200 150 ms`）展开；展开时按返回键仅收起（`page=2/3` 保持、查看器仍打开），再按返回才回本地网格。
  - **视频联动与翻页锁**：本地视频播放中（`T_before=0:02`、控件「暂停」）上甩展开，明细可见（截图 88）；等待 2.5 s 后经把手下滑收起仍为「播放」态且 `T_after=0:03`（若继续播放应约 +4 s），点中央播放按钮推进到 0:05 且变「暂停」；展开时在顶部画面区横滑页面保持 2/3，收起后同位置横滑到 3/3。
  - **相机 EXIF 滚动（截图 86/87）**：临时 mock 的 EXIF 齐全测试图展开后显示相机/厂商/镜头/快门/光圈/ISO/曝光补偿/曝光程序等行；在明细区上滑滚动后显示测光模式/白平衡/焦距/等效焦距/色彩空间/固件/软件/状态等后续行，概要区（`[53,2024][888,2073]`）与「下载原图」按钮保持固定；本地照片拖动容器内「删除」按钮仍正常弹出确认对话框；全程 `AndroidRuntime` `FATAL EXCEPTION` 0。
- **局限（L3，不越级）**：仅 Pixel_10 模拟器（深色、竖屏 1080×2424）验证；**真实手机上的上滑/甩动手感、50% 阈值与展开留白观感、小屏/横屏下 360 dp 预留与 600 dp 上限未实测（L4 待用户）**；明细区向下拖动收起未实现（需拖把手或概要区）；已测本地短内容（7 行）展开时明细底部有留白（固定展开高度）；EXIF 丰富场景用临时注入完整 EXIF 的测试图（未入库）而非真实 Z6II 文件。

### 4.21 反馈增量（R30 / ADR-024）L2/L3 验证（2026-12-25 00:08–00:12）

- **背景**：用户 2026-12-25 反馈「当检测到usb连接时，就不能操控wifi连接相关的信息，搜索相机和上次连接就可以置灰」。R25 只在 USB 已连接时隐藏 Wi‑Fi 文案，空闲连接页在 `usbCameras` 非空时仍可点「搜索相机」「上次连接」并触发 Wi‑Fi 扫描。
- **实现概要（ADR-024）**：连接页 `usbDetected = usbCameras.isNotEmpty()`、`usbOnly = usbConnected || usbDetected`；USB 检测时副标题切 USB-only、搜索相机 Button 禁用、上次连接 OutlinedCard 禁用（图标/「快速连接」文字随 `onSurface 38%` 置灰）、发现的设备卡禁用、引导卡只保留 USB 段；`FailedCard` 对 Wi‑Fi 端点/无端点禁用「重试连接/重新配对/重新搜索」（USB 端点仍可重试）；`MainViewModel` 在 `usbCamera.cameras` 由空变非空时取消 `scanJob`/关闭 mDNS/清空 `autoConnectKey` 并重置 `_discovery = DiscoveryUiState()`，`startScan` 在 `_usbCameras` 非空时直接返回。拔出 USB 后自动恢复（不自动扫描）。
- **构建与单测（L2/L3）**：`./gradlew :app:clean :app:testDebugUnitTest :app:assembleDebug :app:lintDebug` **90/90** 通过；`app-debug.apk` **64,002,985** 字节，SHA-256 `890c70a23acb50ada34c1cfd359b02efe78560fb365d459096f37614275184fc`；`lintDebug` 0 errors / 14 warnings / 1 hint。
- **模拟器视觉/语义核对（L3，临时 stub）**：模拟器无 USB PTP 设备；临时在 `UsbCameraManager.refresh()` 注入 1 个假 `UsbCameraDevice` 条目构建安装（改动未入库，验证后还原并 `clean` 重建，最终 APK 的 dex 中无 stub 字符串）。Pixel_10（Android 17，1080×2424，dark）：
  - 截图 89：副标题「USB 高速传输 · 原图快传 · 断点续传」；「搜索相机」按钮整体变暗置灰；「上次连接：Z 8 (Mock)」「快速连接」与历史图标一并置灰；「USB 连接相机」描边按钮与「USB 相机」卡片（假设备 `Z 6_2 (USB 检测验证)` → 「USB 连接」）正常可点；引导卡仅显示「USB 有线连接（更快）」+ 三步，无 Wi‑Fi 三步/兼容脚注/扫描状态。
  - `uiautomator`：搜索相机容器 `clickable=true enabled=false`、上次连接容器 `clickable=true enabled=false`、USB 连接相机 `enabled=true`、USB 相机卡片 `enabled=true`；点击 `(540,485)`（搜索相机）与 `(540,1135)`（上次连接）后页面无任何变化（未开始扫描、未进入连接中）。
  - 守卫：切到「相机」空态点「去连接相机」（内部调用 `switchTab(CONNECT)` + `startScan(autoConnect=true)`）返回连接页后无扫描进度/状态文本，证明 `startScan` 守卫生效。
  - 原始节点节选：`logs/feedback13-ui-semantics.txt`。
- **最终干净 APK 回归（L3）**：卸载/覆盖安装还原后构建（无 stub）：连接页副标题含「Wi-Fi 无线直连 · USB 高速传输 · 原图快传 · 断点续传」、搜索相机/上次连接节点 `clickable=true enabled=true`、Wi‑Fi 三步引导存在（截图 90）；启动仓库 `tools/mock_camera/mock_camera.py --port 15740 --verbose --reset-pairing` 后点「搜索相机」成功连接并进入 6 文件相册（`logs/feedback13-mock.log`）。
- **局限（L2/L3，不越级）**：模拟器不能接入 USB PTP 相机，置灰视觉与守卫的验证依赖临时本地注入条目（代码未入库）；**真实 USB 相机插入/拔出时的检测时序、置灰/恢复、失败卡 Wi‑Fi 按钮禁用、以及仅充电数据线是否会被 `UsbCameraManager` 误识别为 PTP 设备均未在真机实测（L4）**；失败卡 Wi‑Fi 按钮禁用为代码/编译走查项，未构造截图。

### 4.22 反馈第 11 轮（R31 / ADR-025）L2/L3 验证（2026-12-25 00:22–00:34）

- **背景**：用户 2026-12-25 反馈 4 项：「1.连接相机后，点击相机图片列表查看大图，再返回，列表会自动滑动回顶部 2.遥控拍摄，每次调整参数后，上面的对焦，快门会闪一下 3.模式和参数可设置不匹配，例如A档是不可以调整快门的，需要给快门加锁，否则调整后一直报错0x200F 4.相机和本地图片列表的item间距稍微调大点，优化下UI的设计，让界面更加美观一点，列表右侧加上自动隐藏的滑动条」。
- **实现概要（ADR-025）**：① `NikonStRoot` 顶层持有相机/本地两个 `rememberLazyGridState()` 并传入 `CameraGalleryScreen`/`LocalScreen`，查看器开合或页签切换不再丢失滚动位置；② `RemoteShutterRow` 忙态去掉 `busyProperty`（对焦/快门/录制在调参期间保持原色可用），`RemoteControlManager` 新增 `opLock`（`Mutex`）把「写参数 + 整组重读」、对焦/触摸对焦、拍摄、录像与属性刷新串行化，写入期间触发的操作排队执行；③ 新增 `ExposureModeRules` + `RemotePropertyState.lockReason`：M 不锁、A 锁快门、S 锁光圈、P/AUTO 锁快门+光圈（ISO/EV/白平衡仍听相机 GetSet），`loadProperties()` 计算 `writable`/`lockReason`，`setProperty()`/`setShutter()` 对锁定项直接返回 0x200F 中文提示而不下发 `0x1016`，切模式后整组重读即时解锁/上锁，UI 旋钮锁标与拨盘标题显示锁定原因（如「A 档自动控制」）；④ `AppDimens` 网格令牌 4/3/16/12 dp → 12/8/24/14 dp、日期标题内边距调整，新增 `GridScrollbarGeometry` + `AutoHideScrollbar`（4 dp 宽、最小 28 dp、滚动淡入 200 ms、停止 900 ms 后淡出 200 ms、纯绘制不拦截触摸、不足一屏不显示、首帧/恢复位置不闪现）。
- **构建与单测（L2/L3）**：`./gradlew :app:clean :app:testDebugUnitTest :app:assembleDebug :app:lintDebug` **96/96** 通过（90→96：新增 `RemoteControlTest.exposureModeRules_lockAutoControlledParameters`、`RemoteControlIntegrationTest.exposureModeLocks_followProgramModeAndRejectLockedWrites`、`GridScrollbarGeometryTest` 4 项；更新既有遥控测试 A 档预期与 `MockNikonCamera`/`MockUsbPtpCamera`/Python mock 模式拒绝）；`app-debug.apk` **64,035,753** 字节，SHA-256 `aff27f1e8dc5076e59e4f23c941ecf33adc5333af4e1d6c3028e272abec4fc66`；`lintDebug` 0 errors / 14 warnings / 1 hint。
- **模拟器 E2E（L3，Pixel_10 Android 17，1080×2424，420 dpi，light，headless；仓库 mock + `/tmp/feedback14-mock` 36 项扩展 manifest，未入库；`logs/feedback14-mock.log`、`logs/feedback14-mock-delay.log`、`logs/feedback14-ui-semantics.txt`、`logs/feedback14-final-scroll-check.txt`，截图 91–100）**：
  - **网格 UI 与自动隐藏滚动条**：相机/本地网格格子 325 px≈124 dp、间距 21 px=8 dp、边距 32 px≈12 dp、圆角 14 dp，日期标题文字左缘 x=43 px≈16 dp（截图 91/94）；滚动后立即截屏右侧出现 4 dp 宽缩略条（PNG 像素扫描：相机 x=1059–1072 / y=786–1441，本地 x=1059–1070 / y=816–1665），滚动停止 +0.4 s 仍可见、+2 s 无滚动条像素（截图 92/95）。
  - **查看大图返回保持滚动位置**：相机 36 项滚至深位（首项 DSC_1021.JPG `[32,454][357,779]`、标题「12月20日 星期日」`[43,837][1048,889]`）打开 DSC_1027 返回后全部可见项 bounds 逐项一致（应用内返回与系统返回各一次，截图 93）；本地 36 项滚至 DSC_1019 深位打开 DSC_1014 返回后 bounds 一致（截图 96）；最终干净 APK 复测两份网格 BEFORE/AFTER 首项与末项 bounds 完全一致（`logs/feedback14-final-scroll-check.txt`）。
  - **按模式锁定参数（A 档快门）**：默认 A 档下快门旋钮显示锁标（content-desc「A 档自动控制」），选中快门速度后拨盘标题「A 档自动控制」、横向拖动仍为 1/125 且 mock 无 `remote prop` 写入（0 次）；切 M 档后 mock 记录 `remote prop 0x500e -> 1`，快门解锁可调 1/125→1/100（`0x500d -> 100`、`0xd100 -> 65636`）（截图 97/99，最终干净 APK 复测锁标文案一致，截图 100）；新增集成单测覆盖 P/A/S/M/AUTO 的锁定表与 mock 原始写入 0x200F 拒绝。
  - **调参期间对焦/快门不闪动**：临时 `/tmp` 延迟写 mock（`SET_DEVICE_PROP_VALUE` sleep 2.0 s，未入库）在光圈写入窗口内抓取：uiautomator 显示「写入中…」且「对焦」「快门」节点 `enabled=true`；写入前/中截屏像素采样快门填充均为 (106,91,0) primary、对焦均为 (237,228,191) secondaryContainer、录制均为 (235,232,223)，颜色零变化；写入完成 `remote prop 0x5007 -> 560`、界面 `光圈 当前 f/5.6`（截图 98）。
- **局限（L2/L3，不越级）**：模拟器 + mock 验证；**真实 Z6II 各拍摄模式下哪些槽位实际可写/是否对 EV/ISO/白平衡也报 0x200F、长写入下排队对焦/拍摄的实际等待与手感、真机网格间距/圆角与滚动条明显度（900 ms 隐藏时长）均未在真机验证（L4，见 `real-camera-checklist.md` §15 与 A22/P8 补充）**；`opLock` 无超时，依赖相机响应或链路断开取消；本地图库 `layoutInfo.totalItemsCount` 在大图库下的滚动条比例精度未做千项级专项测试；滚动条为指示型，不支持拖动。

### 4.23 性能优化（R32 / ADR-026）L2/L3 验证（2026-12-25 11:00–11:22）

- **背景**：用户 2026-12-25 反馈「页面上下滑动明显卡顿，尤其图库列表。对整个应用代码进行深入分析，尤其是性能方面，对帧率，内存，稳定性进行优化」。走查全应用（UI 组合/绘制层、`MainViewModel`、缩略图与本地图库、查看器、遥控、传输、协议分配、设置页）后定位并修复根因（详见 ADR-026；需求 §3.5/R32/P9、设计 §2.2/§4.2/§6.3/§8）。
- **实现概要（ADR-026）**：本地网格逐格 `Modifier.sharedBounds`（`SharedBoundsNode` 每帧 `layer.record` GraphicsLayer）与逐格 `Crossfade`（常驻 `graphicsLayer`）移除——仅本地查看器过渡期间当前格启用共享边界（`localSharedCellId`，关闭后 450 ms 收起），缩略图改用 `FadeInThumbnail`（Canvas `drawImage(alpha)`，动画值只在绘制阶段读取）；列表 `animateItem` 只保留 placement 弹簧（`AppMotion.ItemPlacementSpec`，禁用滚动触发的入场/退场淡入）；页面只收集 `State<Map>`、格子/查看器按 key `derivedStateOf`；根 `NikonStRoot` 只收集导航级状态（`KeepScreenOnEffect`/`AppBottomBar`/`ConnectScreen` 各自收集实时状态），遥控新增独立 `remoteFrame` 流且 `ViewfinderCard` 用 `frameSize` 派生、`LiveFrameImage` 单独读帧；缩略图请求改为 `LaunchedEffect` 内 suspend（离屏取消排队，占用信号量后 `NonCancellable` 完成并缓存）；本地缩略图复用 `LocalMedia.mimeType` + 头部 bounds 单次打开流按预计算 sample 解码、RAW 直读 512 KB 预览头；相机缩略图方向先取并缓存、磁盘/方向 IO 全部下 IO 线程；LRU（相机 16 MB/本地 24 MB）通过 `entryRemoved` 同步 UI map，关闭查看器 450 ms 后释放 `viewerImages`，HD 解码余量 `max(16 MB, maxHeap/8)`，清缓存 suspend+IO+`NonCancellable`、设置页缓存占用异步；`LocalCopyMatcher` 索引（消除 `localCopyOf`/`match` O(N×M)）、`refreshLocal` 串行最新优先且列表未变不更新、连接状态仅在新建/换机时刷新本地、本地列表按有效日期排序 + 唯一分组 key；`DateLabeler`/ThreadLocal 格式化；`NikonCameraClient` 预分配缓冲、`extractJpeg` 零拷贝、`decodeLiveFrame` 无二次缩放；本地视频进度状态下沉到 `PositionTimeLabel`/`VideoProgressSlider`；直方图按行 `getPixels`；滚动条仅监听 `isScrollInProgress`；相机查看器动作区包 `Column` 修复多子节点在 `AnimatedContent` 中重叠（顺带发现并修复的既有 UI 缺陷）。
- **构建与单测（L2/L3）**：`./gradlew :app:testDebugUnitTest :app:assembleDebug :app:lintDebug` 通过；**105/105** JVM 测试（96→105：新增 `data.LocalCopyMatcherTest` 6 项、`ui.UiFormatTest` 3 项）；`app-debug.apk` **64,117,673** 字节（SHA-256 `4ca2669d31836c0c7da2af1a3a68b93977c4218053dab61179ed93b2a86aae96`）；`lintDebug` 0 errors / 14 warnings；未新增权限/依赖，无协议格式变更。
- **模拟器性能 A/B（L3，Pixel_10 Android 17，1080×2424，420 dpi，host GPU Metal `-gpu host`，模拟器内本地图库 271 项/251 MB）**：冷启动 App → 点「本地」等 3.5 s → 同一脚本 14 次 120 ms 上滑 + 8 次 120 ms 下滑（`/proc/pid/stat` CPU ticks、`dumpsys gfxinfo framestats`、`meminfo`，原始日志 `logs/perf-r32-*.txt`）：
  - **帧率/帧时间**：基线两轮 legacy janky **290/325（89.2%）、283/328（86.3%）**，中位总帧 **24.4 / 24.2 ms**，p90 **31.5 / 30.1 ms**；UI 线程中位 **5.3 / 5.4 ms**（p90 10.5/10.6），RenderThread 中位 **12.0 / 11.4 ms**（p90 16.1/16.4）。优化后两轮 + 终版干净构建 legacy janky **78/297（26.3%）、37/296（12.5%）、76/298（25.5%）**，中位总帧 **17.3 / 17.0 / 17.3 ms**（p90 20.7/18.8/20.4），UI 中位 **3.4 / 3.4 / 2.8 ms**（p90 7.4/7.4/8.2），RenderThread 中位 **0.9 / 0.9 / 1.0 ms**（p90 1.4/1.4/5.0）。
  - **内存/CPU**：基线 PSS **181.6 / 231.7 MB**、Native Heap **73.2 / 98.1 MB**、Java Heap 19.2–18.4 MB；优化后 PSS **158.4 / 160.0 / 181.3 MB**、Native Heap **58.4 / 52.0 / 53.0 MB**、Java Heap 16.4–12.6 MB；同脚本进程 CPU ticks（100 Hz）**958 / 924 → 841 / 844 / 854**（-9%～-12%）。
  - **结论**：RenderThread 中位 11.4–12.0→0.9 ms 对应移除逐格 `sharedBounds`/`Crossfade` 图形层的收益，UI 线程 5.4→3.4 ms 对应按 key 派生、可取消缩略图与主线程减负；说明：headless 默认 `-gpu auto` 为 SwiftShader 软渲染，会把帧时间钉在 ~48 ms，仅适合内存/CPU 对比（Native Heap 98→60 MB）；**帧率 A/B 必须在 `-gpu host`（Metal）下进行**。
- **模拟器功能回归（L3，Pixel_10 host GPU，mock 相机 `tools/mock_camera/mock_camera.py`）**：① 本地网格 271 项缩略图铺满/圆角正常（截图 101）；`animator_duration_scale=10` 慢放截到本地照片打开共享元素中间帧（照片由网格格向查看器放大），返回正常（截图 102）；② 相机页连接 mock（6 文件）后 6 张缩略图全部加载（每项请求顺序为 32 KB 原图方向前缀→`0x90C4` 大缩略图），查看器显示照片、直方图与「已保存到本地图库 / 查看本地原图」垂直正确排列（截图 103；修复前两者重叠仅露图标一角）；③ 遥控页取景显示 mock 循环帧、6 项参数与快门/对焦按钮正常，`meminfo` PSS 172 MB / Native Heap 45 MB；④ 设置页缓存占用异步显示「3.4 MB」，点「清理」后变「0 B」且无崩溃；⑤ 本地视频 `BUNNY_TEST (1).MP4`（临时把 MediaStore owner 改为 app 以在模拟器可见，未入库）打开自动播放，uiautomator 显示「暂停」与 `0:03 / 0:10`，截屏进度条圆点随播放推进（截图 104）；⑥ `adb logcat` 全程无 FATAL/EXCEPTION。
- **局限（L2/L3，不越级）**：性能数字来自 Pixel_10 模拟器（host GPU/Metal，Apple M5 宿主），**不代表真实手机绝对帧率**；真机（用户手机）上的 500–2000 项本地图库/相机相册（尤其真实 Z6II 20–40 MB JPEG 与 30 MB NEF 缩略图）滑动帧率、首次快滑缩略图解码耗时、查看器开合观感与内存峰值待 L4 复测（真机清单 §16）；测试中为让模拟器 MediaStore 可见大量图片，使用 adb 推送并在测试设备上修改 MediaStore 行 `owner_package_name`（仅模拟器操作，未改仓库代码/工具）。

### 4.24 反馈第 12 轮（R33 / ADR-027）L2/L3 验证（2026-12-25 19:30–20:20）

- **背景**：用户 2026-12-25 反馈「1.刚打开app，立即在首页（连接）页面上下滑动会卡顿，2.本地图片点击查看大图，元素共享动画过程也会卡顿一下，分析并优化一下」。走查启动路径、连接页/查看器组合与本地解码/过渡时序后定位根因并修复（详见 ADR-027；需求 R33/§3.5/P10、设计 §2.2/§4.2/§6.3）。
- **构建与测试（L2）**：`./gradlew :app:clean :app:testDebugUnitTest :app:assembleDebug :app:lintDebug` 通过：**105/105** JVM 测试；`app-debug.apk` **64,117,633** 字节（SHA-256 `e37ec714834702dadfc5c4f9f245e80a853af2ce4e0669dae2d9ec654c636a5c`）；`lintDebug` 0 errors / 14 warnings；未新增依赖/权限。合并清单确认 `EmojiCompatInitializer` 已移除（保留 `ProfileInstallerInitializer`）。
- **模拟器 A/B（L3，Pixel_10 Android 17，1080×2424，host GPU Metal，`animator_duration_scale=1.0`）**：
  - **本地查看器打开共享元素过渡**（1 张 app-owned 本地照片 DSC_1002.JPG 189 KB；6 次打开/关闭，每次 reset `gfxinfo` 后取 framestats；`logs/perf-r33-ab-summary.txt`、`logs/perf-r33-baseline-viewer-open-gfx.txt`、`logs/perf-r33-final-viewer-open-gfx.txt`）：基线 `cc00c6b` 打开 137 帧、janky(>1.5×vsync) 38（27.7%）、UI p50 1.3 / p90 15.3 / max 54.6 ms、RT p90 1.0 / max 17.8 ms、total p50 21.2 / p90 38.4 / max 101.1 ms、UI>6 ms 23 帧；最终 150 帧、janky 30（20.0%）、UI p50 1.5 / p90 4.9 / max 25.0 ms、RT p90 1.5 / max 7.1 ms、total p50 20.6 / p90 33.9 ms、UI>6 ms 12 帧（同代码早一轮 149 帧 janky 16.1%、UI p90 4.1 / max 21.2 ms；模拟器逐轮存在 ±5% 噪声）。逐帧对照：基线每轮在首帧（UI 20–70 ms）、过渡中段清晰图回写（UI 8–17 ms + RT 上传）与网格销毁处掉帧；最终首帧 UI 降至 12–21 ms，过渡期间 UI 恒 ~1–2.5 ms，清晰图在门控 360 ms 后的帧一次性显示（RT 3–9 ms），网格销毁移到 360 ms 之后。关闭过渡基线/最终 UI p90 1.7→1.5 ms、janky 9.5%→11.3%（噪声内，未声称改善）。
  - **冷启动立即滑动连接页**（271 文件本地库，10×120 ms 上滑×6+下滑×4，4 轮；`logs/perf-r33-baseline-connect-gfx.txt`、`logs/perf-r33-final-connect-gfx.txt`）：`am start -W` TotalTime 521–604→504–545 ms；滚动帧 n=342/337、janky 4.4%→3.9%、UI p50 0.5→0.4 ms、p90 1.0→1.1 ms（两端稳态均已由 `verticalScroll` 缓存层平移，模拟器上无显著差别，仅首帧 270–300 ms 为主）。启动 atrace：基线首帧后 ~650 ms 存在 EmojiCompat 后台初始化（tid 9504：FontProvider query 4 ms、buildTypeface 37.5 ms、MetadataRepo.create 33.4 ms ≈ 70.9 ms 后台 CPU）；最终仅 18 条主线程类校验标记，无元数据/字体查询；启动不再发起 MediaStore 本地查询，`Application.onCreate` 不再做目录/清理/USB 枚举。
  - **真机解码基准（Xiaomi 14 Pro，临时 dex 经 `app_process` 在 `/data/local/tmp` 运行，测试后已删除）**：6048×4024 13.1 MB JPEG → 1920×1277：BitmapFactory 183–208 ms（sample=2 3024×2012 24 MB → 缩放 9.4 MB → 方向），ImageDecoder 197–213 ms（单次目标尺寸 9.4 MB，无中间位图/缩放/旋转拷贝）；方向=8 的 4024×6048 两种路径输出均为 1277×1920。
  - **功能回归（mock 相机）**：连接 mock（Z 8 (Mock)，6 文件）→ 相机查看器（图片 fit、直方图、信息面板、下载 DSC_1002.JPG 189 KB）→ 本地页显示 1 文件 → 本地查看器打开（共享边界过渡、直方图、上滑展开信息面板显示「照片信息 / 文件名 / 分辨率」等行）→ `animator_duration_scale=5` 截取过渡中间帧（`/tmp`，未入库）→ 返回网格/页签正常，logcat 无 FATAL/EXCEPTION。
- **局限（L4 待真机）**：模拟器 60 Hz 无法复现真实小米 14 Pro 120 Hz/HyperOS 启动后立即滑动的手感与帧率；真实 24 MP JPEG/NEF 打开/返回共享元素观感、翻页与双击缩放手感待按 `real-camera-checklist.md` §17 复测。连接页稳态滚动在模拟器上与基线持平，首滑改善主要来自移除启动期后台工作，效果需真机确认。

### 4.25 反馈增量（R34 / ADR-028）图片组件去圆角 L2/L3 验证（2026-12-25 20:22–20:26）

- **背景**：用户 2026-12-25 反馈「所有图片组件设计改成不需要圆角，提升性能」。设计变更记录见 ADR-028（需求 R34/§3.5、设计 §6.1/§6.2）。
- **构建与测试（L2）**：`./gradlew :app:testDebugUnitTest :app:assembleDebug :app:lintDebug` 通过：**105/105** JVM 测试；`app-debug.apk` **64,117,633** 字节（SHA-256 `ad85e11f1099c3fef2de0ce33ed26b0d366869e5b4badbd97561246c93f524b8`）；`lintDebug` 0 errors / 14 warnings；无逻辑/权限/依赖变更。
- **模拟器视觉核对（L3，Pixel_10 Android 17，1080×2424，host GPU Metal）**：本地网格 272 文件可见格全部为直角方格；本地查看器图片四角直角（直方图浮层保持 14 dp 圆角）；mock 相机连接后相机相册 6 格直角（选择圈保持圆形、RAW 徽标保持圆角胶囊）；遥控页实时取景画面四角直角（「实时取景」状态胶囊保持圆角）；本地查看器开合/页面切换正常，logcat 无 FATAL/EXCEPTION。
- **范围说明**：移除 `LocalScreen.LocalCell`/`CameraGalleryScreen.CameraCell`/`TransferScreen.TaskCard` 缩略图的 `.clip(AppShapes.cell)` 与 `RemoteControlScreen.ViewfinderCard` 的 `Surface` 圆角（改 `RectangleShape`）；`ViewerScreen.ZoomableImage` 原本无圆角，共享元素过渡随网格格去 clip 全程直角；直方图浮层、徽标、按钮、卡片、底部面板等非图片组件保留圆角。
- **局限（L4）**：真机上的视觉观感未单独截图验证（仅 UI 形状调整，风险低）；列表滚动/共享元素过渡的绝对帧率提升未单独做 A/B（移除圆角 clip 为结构性减少遮罩，L3 截图确认无回归）。

### 4.26 应用图标重设计（R35 / ADR-029）L2/L3 验证（2026-12-25 20:50–20:59）

- **背景**：用户 2026-12-25 要求「重新设计一个应用图标，要求凸出尼康标志性的 Z，先给我看效果，我确认后再替换」。先按尼康 Z 系列双斜线 Z 产出 3 套预览，用户询问是否侵权后改做原创 Z 方向（不复刻尼康双斜线 Z 标志与黄黑底色）；经「闪电 Z / 光圈 Z / 对焦 Z」三套原创预览与两轮调整（亮黄光晕 + 描边白 Z → 淡光晕 + 无描边白 Z），最终定稿：**纯黑底 + 淡尼康黄径向光晕 + 唯一前景白色单线 Z**，无对焦框、无描边。设计变更记录见 ADR-029（需求 R35、设计 §6.1）。
- **改动范围**：仅替换 `res/drawable/ic_launcher_background.xml`（纯黑 `#070805` + 径向渐变 `#D0A71C → #6E580E → #070805`，r=48）、`ic_launcher_foreground.xml`（白色单线 Z 描边 `M34.5,40.6 H73.5 L34.5,67.4 H73.5`，strokeWidth 5.9，圆头圆角，无描边 / 无对焦框）、`ic_launcher_monochrome.xml`（同一 Z 路径纯白）；`mipmap-anydpi-v26/ic_launcher(.xml/_round.xml)` 不变；无 Kotlin / Manifest / 依赖改动。
- **构建与测试（L2）**：`./gradlew :app:assembleDebug` 通过：`app-debug.apk` **64,117,245** 字节（SHA-256 `c17091bfab522d2cc8b87ef89c31eee34643b73f13d8c1684daa2aa50879b15e`）；`./gradlew :app:testDebugUnitTest :app:lintDebug` 通过（BUILD SUCCESSFUL）：**105/105** JVM 测试、lint 0 errors / 14 warnings。
- **渲染核对（L2/L3，无头 Chrome，2x 输出）**：最终设计 `screenshots/102-icon-redesign-final-preview.png`：圆形 / 超椭圆 / 圆角方形遮罩与 80 / 48 / 36 px 下 Z 完整无裁切（Z 最外点距中心约 26.6 < 33 安全半径）；主题图标单色层只保留 Z 轮廓，模拟亮 / 暗着色清晰；浅 / 深壁纸 52 px 桌面条可辨。原创方案探索对比（闪电 Z / 光圈 Z / 对焦 Z）见 `screenshots/100-icon-redesign-original-options.png`；方案 1 细节 `screenshots/101-icon-redesign-original-hero-z1.png`。
- **模拟器核对（L3，Pixel_10 Android 17，1080×2424，host GPU Metal）**：`adb -s emulator-5554 install -r app-debug.apk` 成功；主屏上滑进入应用抽屉，NikonSpeed 条目显示新图标（圆形遮罩下为黑底 + 暖黄光晕 + 白色单线 Z，名称正确），无崩溃 / 资源异常；截图 `screenshots/103-launcher-new-icon.png`。
- **范围说明**：未在已连接真机（23127PN0CC）上安装，避免改动用户真机；主题图标（Material You 着色）未在模拟器系统设置中开启，仅以 Chrome 模拟与单色层资源核对；公开上架 / 商用前的商标检索与非官方声明不在本次改动范围。
- **局限（L4）**：真机桌面观感、不同厂商桌面的超椭圆 / 圆角方形 / 水滴遮罩、Android 13+ 主题图标实际着色效果待用户真机确认；公开上架 / 商用前建议做商标检索。

### 4.27 应用更名 NikonSpeed → ZSpeed（R36 / ADR-030）L2/L3 验证（2026-12-25 21:10–21:20）

- **背景**：用户 2026-12-25 要求「重新设计一个应用名，不带nikon字眼，但是要有凸出z系列和app功能有关联」。在 ZBeam / ZSpeed / ZFetch / ZSync 4 个候选中由用户选定 **ZSpeed**（Z 指向 Z 系列 + Speed 快传速度；延续原 NikonSpeed 认知）。设计变更记录见 ADR-030（需求 R36；图标沿用 R35）。
- **改动范围**：`res/values/strings.xml` `app_name` → `ZSpeed`；`ui/Dialogs.kt` 设置「关于」标题 → `"ZSpeed"`；`data/AppPreferences.kt` 默认主机名 → `"ZSpeed-<型号>"`；`ui/ConnectScreen.kt` Wi‑Fi / USB 引导第 3 步文案与 `connection/CameraSessionManager.kt` USB 授权失败提示 → `ZSpeed`；关于页免责声明（与尼康公司无关 / SnapBridge 商标）保留；`applicationId`（`com.nikonst.app`）、图库目录（`Pictures/NikonST/`）、日志 tag（`NikonSt`）与内部类名不变。
- **构建与测试（L2）**：`./gradlew :app:assembleDebug :app:testDebugUnitTest :app:lintDebug` 通过（BUILD SUCCESSFUL）：`app-debug.apk` **64,117,241** 字节（SHA-256 `b0856cc57e976b305bcfa8ac526fd947e81b89865bb0ea9c8238e27469c06130`）；**105/105** JVM 测试、lint 0 errors / 14 warnings；`aapt2 dump badging` 显示 `application-label:'ZSpeed'`、`package: name='com.nikonst.app'` 不变。
- **模拟器核对（L3，Pixel_10 Android 17，1080×2424，host GPU Metal）**：`adb -s emulator-5554 install -r app-debug.apk` 成功：应用抽屉按字母排序至末尾显示 **ZSpeed** 与黑底黄晕白 Z 图标（`screenshots/104-launcher-zspeed.png`）；启动后连接页 Wi‑Fi 引导第 3 步显示「在 ZSpeed 中点击「搜索相机」」（`screenshots/105-connect-guide-zspeed.png`）；打开设置底部面板「关于」区显示「ZSpeed / 版本 1.0.0」，下载文件路径仍为「内部存储/Pictures/NikonST」，免责声明保留（`screenshots/106-settings-about-zspeed.png`）；图标预览 `screenshots/102-icon-redesign-final-preview.png` 已用 ZSpeed 标签重渲染。
- **未改动说明**：包名 `com.nikonst.app`、系统图库目录 `Pictures/NikonST/`、诊断日志 tag `NikonSt`、内部类名（`NikonStRoot` 等）与配对 GUID 存储保持不变，避免升级后丢失已下载照片、配对记录与设置；历史文档 / 截图（如 `103-launcher-new-icon.png` 中旧名 NikonSpeed）作为历史快照保留不回改。
- **局限（L4）**：真机上的桌面名称 / 关于页显示与更名后 PTP/IP 主机名（`ZSpeed-<型号>`）在相机端的回显未实机验证；ZSPEED 在 SSD / 触控笔等硬件上已有同名品牌，正式上架 / 商用前建议做商标检索。

### 4.28 本地图库时间线开关与应用更名 Z（R37/R38 / ADR-031、ADR-032）L2/L3 验证（2026-12-28 16:40–16:47）

- **背景**：用户 2026-12-28 要求「本地图库当前显示是时间线分块列表，增加一个时间线开关，打开保持当前显示，关闭则按连续列表显示。此外，把应用名改成Z。」
- **改动范围**：`ui/LocalScreen.kt` 顶栏刷新按钮左侧新增「时间线」`Switch`（整行 `toggleable` + `Role.Switch`，高 48 dp），`entries` 按 `timeline` 状态决定是否插入日期标题 `LocalEntry.Header`（开启保留日期分块，关闭仅连续单元格；空态不显示开关）；`data/AppPreferences.kt` 新增 `localTimeline`（`local_timeline`，默认 `true`）；`MainViewModel.kt` 新增 `localTimeline` StateFlow 与 `setLocalTimeline`；应用名 `app_name` → `Z`，`Dialogs.kt` 关于标题 → `"Z"`，`AppPreferences.defaultHostName()` → `"Z-<型号>"`，`ConnectScreen.kt` Wi‑Fi/USB 引导文案与 `CameraSessionManager.kt` USB 授权提示中的 `ZSpeed` → `Z`。
- **构建与测试（L2）**：`./gradlew :app:assembleDebug :app:testDebugUnitTest :app:lintDebug` 通过（BUILD SUCCESSFUL）：`app-debug.apk` **65,380,416** 字节（SHA-256 `3d786968336d8ae52f8193f84160921435e6f242565ad49a3e275a9e0b9addb5`）；**105/105** JVM 测试、lint 0 errors / 14 warnings；`aapt2 dump badging` 显示 `application-label:'Z'`、`package: name='com.nikonst.app'` 不变。
- **模拟器核对（L3，Pixel_10 Android 17，1080×2424）**：`adb install -r app-debug.apk` 成功；本地页（272 个文件 / 252 MB）顶栏显示「时间线」开关，默认开启显示日期标题「12月25日 星期五」+ 3 列分块（`screenshots/107-local-timeline-on.png`）；点开关关闭后日期标题消失、全部照片连续 3 列网格（`108-local-timeline-off.png`，`SharedPreferences` 写入 `local_timeline=false`）；再次打开写回 `true`，`am force-stop` 重启后保持开启与日期分块；设置关于页显示「Z / 版本 1.0.0」（`109-settings-about-z.png`）；连接页引导第 3 步显示「在 Z 中点击「搜索相机」」（`110-connect-guide-z.png`）。
- **局限（L4）**：真机桌面应用名显示、关于页观感与更名后 PTP/IP 主机名（`Z-<型号>`）在相机端回显未实机验证；时间线开关在真机上的开关位置与手感待用户确认；公开上架 / 商用前建议做商标检索。

### 4.29 未连接相机提示统一（R39 / ADR-033）L2/L3 验证（2026-12-28 21:38–21:40）

- **背景**：用户 2026-12-28 反馈「当未连接相机时候，相机和遥控的提示不统一，相机提示是只有建议wifi连接，遥控是有wifi或usb。全面检查一下这种场景，要求提示统一，不要出现遗漏或者不合理的文案」。
- **改动范围**：`ui/CameraGalleryScreen.kt` 相机空态文案与 `ui/RemoteControlScreen.kt` 遥控空态文案统一为「通过 Wi‑Fi 或 USB 数据线连接相机后，…」；`MainViewModel.kt` 无可用 Wi‑Fi 网络 / 未发现相机状态与 USB 未检测到设备 / 未授权 Toast 补充另一连接方式；`discovery/CameraDiscovery.kt` 空网络进度同步补充「或改用 USB 数据线连接相机」。连接页双入口/双引导、本地/传输空态经核对无单方式限定，保持不变。
- **构建与测试（L2）**：`./gradlew :app:testDebugUnitTest :app:assembleDebug :app:lintDebug` 通过（BUILD SUCCESSFUL）：`app-debug.apk` **65,423,468** 字节（SHA-256 `45f3738ef46e8ee7d88d1c4faafdd2ba32225fce8521d207f213967abe73c592`）；**105/105** JVM 测试、lint 0 errors / 14 warnings。
- **模拟器核对（L3，Pixel_10 Android 17，1080×2424）**：`adb install -r` + `pm clear com.nikonst.app` 后依次切到相机/遥控/传输/本地/连接页签：相机页空态 uiautomator 文本「尚未连接相机 / 通过 Wi‑Fi 或 USB 数据线连接相机后，即可在这里预览相机中的照片并勾选下载。 / 去连接相机」（`screenshots/111-unconnected-camera.png`）；遥控页空态「尚未连接相机 / 通过 Wi‑Fi 或 USB 数据线连接相机后，可在这里实时取景、遥控快门并调整曝光参数。 / 去连接相机」（`screenshots/112-unconnected-remote.png`）；传输/本地空态分别为「暂无传输任务… / 去连接相机」与「还没有本地照片… / 去连接相机」，不限定连接方式；连接页显示「Wi-Fi 无线直连 · USB 高速传输 · 原图快传 · 断点续传」与「搜索相机」「USB 连接相机」及 Wi‑Fi/USB 双引导。源码 grep 核对所有未连接提示均含两种方式，无残留只提 Wi‑Fi 的空态或扫描失败提示。
- **局限（L4）**：真机字体排版换行观感待用户确认（纯文案改动，无逻辑/协议变更）。

### 4.30 本地图库下拉刷新/双击标题回顶与全局页头统一（R40 / ADR-034）L2/L3 验证（2026-12-28 21:43–21:47）

- **背景**：用户 2026-12-28 反馈「1.本地照片刷新按钮去掉，改成下拉刷新，双击本地照片自动滑回顶部。 2.本地照片这个标题和其他4个tab距离顶部的边距不一致，风格设计不统一，全局再扫描一下，统一设计语言设计规范。」；交互确认选定双击触发区为「双击顶部标题栏（推荐）」。
- **改动范围**：`ui/LocalScreen.kt` 移除刷新按钮与网格顶部线性进度条，包裹 MD3 `PullToRefreshBox`（空态 `LazyColumn` 同样可下拉），`AppTopBar.onTitleDoubleTap` 双击标题区域 `animateScrollToItem(0)`；`ui/Components.kt` `AppTopBar` 恒定占用副标题行（透明占位字符）并支持标题双击，`EmptyState` 主按钮 48 dp；`ui/ConnectScreen.kt` 改用共享 `AppTopBar`、扫描进度条默认轨道、内容边距令牌；`ui/CameraGalleryScreen.kt`/`ui/TransferScreen.kt` 筛选行与列表边距令牌、遮罩取 `AppOverlays.scrim`；`ui/RemoteControlScreen.kt` 覆盖层按钮 48 dp 与内容边距令牌；`ui/Theme.kt` 新增 `ContentTop`/`PageBottom`；`MainViewModel.kt` 手动刷新最短 400 ms 指示。
- **构建与测试（L2）**：`./gradlew :app:testDebugUnitTest :app:lintDebug :app:assembleDebug` BUILD SUCCESSFUL；**105/105** JVM 测试、lint **0 errors / 14 warnings**（与基线一致，无新增）；`app-debug.apk` **65,422,424** 字节（SHA-256 `4c154ebda45a4fc53a21ab841de2159f71f54ea3b78c421e6359f8db8d2fb1e2`）。
- **模拟器核对（L3，Pixel_10 Android 17，1080×2424，密度 420）**：`adb install -r` 后 uiautomator 实测 5 个页签标题 bounds：连接「连接相机」[43,162][271,244]、相机「相机相册」[43,162][271,244]、遥控「遥控拍摄」[43,162][271,244]、传输「传输」[43,162][157,244]、本地「本地照片」[43,162][271,244]（顶栏容器 [0,142][1080,310] 高 64 dp）；连接页设置图标作为 `AppTopBar` action 与其他页 action 同右缘。本地顶栏刷新按钮消失、时间线开关保留（bounds [811,163][1069,289]）；下拉手势显示 MD3 主色下拉指示（`screenshots/114-local-pull-to-refresh.png`）；数据闭环：临时将 `BUNNY_TEST.MP4` 的 MediaStore `owner_package_name` 改为 `com.android.shell` 后下拉刷新，副标题 274→273 文件，恢复 owner 后下拉刷新回到 274；空态（全部行 owner 临时改 shell）恢复 owner 后下拉刷新从「还没有本地照片」恢复 274 文件；6 次上滑后双击标题（间隔 120 ms）1.2 s 内回到顶部（日期标题「12月25日 星期五」[43,358][1048,410]、首屏照片恢复，`screenshots/115-local-double-tap-top.png`）；连接页标题/设置按钮统一（`screenshots/113-connect-header-unified.png`）；时间线开关点按仍可开关。详见 `logs/feedback15-pull-refresh-and-header-bounds.txt`。
- **局限（L4）**：真机上的下拉手势/指示动画手感、最短 400 ms 刷新指示观感、双击标题回顶滚动动画、5 个页签标题观感与 `EmptyState`/遥控覆盖层 48 dp 按钮观感待用户真机确认；`gradle.properties` 中已有的 `org.gradle.tooling.parallel=true` 未纳入本次改动。

### 4.31 连接页副标题移除与设置弹层固定高度（R41 / ADR-035）L2/L3 验证（2026-12-28 22:00–22:06）

- **背景**：用户 2026-12-28 要求删除连接页标题下「Wi‑Fi 无线直连 · USB 高速传输 · 原图快传 · 断点续传」小字，并反馈设置弹层从下往上弹出后顶部会慢慢移动撑满全屏；补充说明「模拟器上是点设置打开后，触摸页面向上滑才会出现这个问题。小米真机上是自动回出现这个问题」。
- **复现（修复前）**：模拟器设为 1200×2670 / density 480（小米真机同尺寸）打开设置弹层后 `设置` 标题在 `y=269`，向上滑动内容后弹层顶部像素从 `y=56` 上移到 `y=0` 并覆盖状态栏，对应「顶部慢慢移动撑满全屏」。
- **改动范围**：`ui/ConnectScreen.kt` 移除 `AppTopBar` 的 `subtitle` 与 `usbOnly` 变量（透明占位副标题行保留，标题顶部与其他页签一致）；`ui/Dialogs.kt` `SettingsSheet` 内容列增加 `fillMaxHeight(0.9f)` 固定高度（保留内部 `verticalScroll` 与默认 `ModalBottomSheet` 手势）。
- **构建与测试（L2）**：`./gradlew :app:testDebugUnitTest :app:assembleDebug :app:lintDebug` 通过（BUILD SUCCESSFUL）：`app-debug.apk` **65,405,828** 字节（SHA-256 `9f056884250f4c802450ef8788d1499bf6b7897bf32e47a507ef8e8fc5f5db73`）；**105/105** JVM 测试、lint 0 errors / 14 warnings。
- **模拟器核对（L3，Pixel_10）**：默认 1080×2424 下连接页 `uiautomator` 文本仅「连接相机」无副标题小字（`screenshots/116-connect-header-no-subtitle.png`）；点击设置打开弹层（`screenshots/117-settings-sheet-fixed.png`）后向上滑动内容，`screenshots/118-settings-sheet-scroll-top-stable.png` 显示顶部像素 y=223 与打开前一致、内容已滚动（「设置」标题滚出、外观/存储/关于仍可见），不再上移撑满全屏；小米尺寸 1200×2670@480 下同样上滑前后顶部 y=245 不变；从弹层向下滑动可正常关闭回到连接页。
- **局限（L4）**：adb `shell input` 在小米真机上被 `SecurityException: INJECT_EVENTS` 拒绝，无法自动注入复测；纯 UI 排版/弹层高度改动，无协议与数据变更。
- **真机复测与二次修复（2026-12-28 22:30–22:39）**：用户反馈上述保留手势的版本在真机上从内容区上滑时设置页面上下持续抖动（`ModalBottomSheet` 的拖拽/嵌套滚动与内部 `verticalScroll` 争抢）；`SettingsSheet` 最终设置 `sheetGesturesEnabled = false`，仅保留内容列内部滚动与固定 90% 高度，关闭改由遮罩/返回键/点击把手。最终构建（含并行合入的 R42）`./gradlew :app:testDebugUnitTest :app:assembleDebug :app:lintDebug` 通过：`app-debug.apk` **64,150,005** 字节（SHA-256 `37e10d3b04103643fbd6b9cd5b61075be39962f7156f05bae801adeded6cb6a2`），**107/107** JVM 测试、lint 0 errors / 14 warnings；`sheetGesturesEnabled = false + fillMaxHeight(0.9f)` 组合已在 1200×2670@480 模拟器核对内容正常滚动、顶部固定，待用户在小米真机复测确认不再抖动。

### 4.32 查看器底部信息面板嵌套滑动整体化（R42 / ADR-036）L2/L3 验证（2026-12-28 22:08–22:25）

- **背景**：用户 2026-12-28 反馈「本地照片详情，底部上拉参数详情页面，明显让人感觉2层页面叠加，简介和3底部个按钮盖在这层上滑页面之上。设计优化下，改成嵌套滑动那种交互，让上滑感觉详情和简介按钮是同一个整体」。
- **改动范围**：`ui/ViewerScreen.kt` 重构 `ViewerInfoSheet` 为单一 `Surface` + 单个 `verticalScroll(overscrollEffect = null)` 列（概要/操作在上、照片信息在下），整张面板经 `graphicsLayer.translationY = rangePx × (1 − progress)` 随拖动位移；`Surface` 挂 `nestedScroll`（`onPreScroll`/`onPostScroll` 消费面板行程、`onPreFling` 吸附，展开后交由列表滚动）；新增 `ViewerInfoSheetMetrics`（`onSizeChanged` 采集表面/把手/概要高度）、`viewerMaxSheetHeight`（`min(窗口高 − 152 dp, 800 dp)`，下限 `min(360 dp, 窗口高 − 56 dp)`）、`ViewerInfoSheetState.consumeDrag`；删除 `InfoDetailsReveal` 裁切层与固定底部概要列，`PhotoInfoRows` 改为叶子内取 `rows()`；`LocalViewer`/`CameraViewer` 改为传 `maxSheetHeight`。`ui/ViewerInfoPanelMotion.kt` 新增纯函数 `consumeDragDelta`（按剩余行程钳制消费）；`ViewerInfoPanelMotionTest` 新增 2 项。
- **构建与测试（L2）**：`./gradlew :app:testDebugUnitTest :app:assembleDebug :app:lintDebug` 通过（BUILD SUCCESSFUL）：`app-debug.apk` **65,436,592** 字节（SHA-256 `9f21ac07d8c845de310d83c8ee6c0ef2421824b730775b9615369c814d3f76f9`）；**107/107** JVM 测试（新增 `dragConsumptionIsClampedToRemainingTravel`、`dragConsumptionIsEmptyWithoutTravel`）；lint 0 errors / 14 warnings。
- **模拟器核对（L3，Pixel_10 Android 17，1080×2424，密度 420，亮色主题；`tools/mock_camera/mock_camera.py` 标准模式 + 下载 `DSC_1001.JPG` 生成 app-owned 本地条目）**：
  - **收起态**：把手 + 文件名/大小/3 胶囊 + 操作按钮与 R29 一致（`screenshots/119-info-sheet-collapsed.png`）。
  - **整体拖动**：`input motionevent` 慢速上拖并按住半程，整张面板（含概要标题/胶囊/3 个操作按钮）随手指一起上移，`照片信息` 标题与首行从按钮下方同一表面连续露出，不再出现「明细被按钮条截断」的叠层（`screenshots/120-info-sheet-drag-half.png`，物理 y 2000→1580）。
  - **展开态**：松手吸附展开，短内容按内容高度贴合（无 R29 底部大空白；本地 6 行 `screenshots/121-info-sheet-expanded-local.png`、相机 `screenshots/122-info-sheet-expanded-camera.png`）；展开态点击「删除」正常弹出确认对话框，返回仅关闭对话框且面板保持展开；展开态顶部画面横向滑动不翻页（2/6 不变），收起后横滑翻到 3/6。
  - **吸附/收起**：快速上滑（80 ms swipe）展开、快速下滑收起；慢速下拉不足 50% 回弹到展开；把手向下拖过中位收起；展开态按返回键先收起面板（查看器保留），再按关闭；切页 `reset()` 后保持收起。
  - **溢出嵌套滚动**：临时将模拟器设为 1080×1300（稍早另以 `font_scale=1.6/2.0` 验证 2.0 下内容仍贴合、无溢出）使内容超过 `maxSheetHeight`，展开后继续上滑：明细列滚动到底（概要/按钮随内容滚出顶部、把手固定在面板顶部，`screenshots/123-info-sheet-overflow-scrolled.png`）；向下拖动先滚回明细顶部，继续下拉收起并复位滚动；验证后已恢复 `wm size`/`font_scale` 默认值并停止 mock。
  - 全程 `AndroidRuntime:FATAL EXCEPTION` 0；模拟器安装的 `DSC_1001 (4).JPG` 为验证时下载产生，未改动仓库数据。
- **局限（L4）**：真实手机上的整面上滑跟手感、概要/按钮随面板一体位移的观感、展开后连续滚动/先回滚再收起的节奏、展开态操作按钮下方导航栏底距（16 dp + 系统导航栏 inset）以及小屏/横屏/大字体下的自适应高度与 800 dp 上限均待用户真机确认；mock 测试图未含完整 20 行 EXIF，溢出滚动以缩小窗口强制内容溢出验证。

### 4.33 查看器打开/关闭卡顿修复（R43 / ADR-037）L2/L3 验证（2026-12-28 22:50–22:58）

- **背景**：用户反馈「这样改了之后，点击照片打开关闭照片详情会很卡顿」。
- **根因分析**：R42 收起态仍始终组合 `PhotoInfoRows` 并在叶子读取 `viewerImages`（本地预览/EXIF 到达触发重组合与整表重测量）；`Surface` 以内容全高（上限 800 dp）常驻、通过 `graphicsLayer.translationY` 整体下移离屏，并叠圆角裁切层。点击照片打开/关闭查看器时首帧组合/布局与 320 ms 共享元素过渡每帧都要处理整块高面板与全部信息行，破坏了 R29/R33 收起态轻量约束。
- **改动范围**：`ui/ViewerScreen.kt` 的 `ViewerInfoSheetMetrics`（采集 `handleHeightPx`/`summaryHeightPx`/`contentHeightPx`，提供 `expandedHeightPx` 与带明细可见性/最大高度参数的 `rangePx`）、`ViewerInfoSheet`（`Modifier.layout` 在布局阶段读取 `progress` 计算高度、`expanded` 为假时不组合 `PhotoInfoRows` 及明细底部占位、移除 `heightIn` 与离屏 `graphicsLayer` 位移层）、`InfoSheetScrim`（`drawBehind` 绘制阶段读取进度）；`ViewerInfoPanelMotion`/JVM 测试不变。
- **构建与测试（L2）**：`./gradlew :app:testDebugUnitTest :app:assembleDebug :app:lintDebug` 通过（BUILD SUCCESSFUL）：`app-debug.apk` **65,443,392** 字节（SHA-256 `85974876e5d0dc53c7c47c31f4ce1edbcf85ab0f4acf4228d023cf81e07d8cb5`）；**107/107** JVM 测试、lint 0 errors / 14 warnings。
- **模拟器对比（L3，Pixel_10 Android 17，1080×2424，`animator_duration_scale=1.0`，本地 1 张 app-owned 照片，6 次开合 `dumpsys gfxinfo framestats`，同一模拟器会话）**：
  - 基线 `0f3b990`：打开 UI 中位 1.1–1.5 ms / p90 4.2–4.6 ms，关闭 UI 中位 1.1–1.7 ms / p90 1.3–1.9 ms。
  - 旧 R42 实现：打开 UI 中位 1.0–1.1 ms / p90 4.2 ms（max 10–16 ms），关闭 UI 中位 1.0–1.2 ms / p90 1.4–1.5 ms。
  - 修复后：打开 UI 中位 1.1–1.6 ms / p90 4.2–4.6 ms，关闭 UI 中位 1.1–1.8 ms / p90 1.5–1.9 ms。三者 RT 均约 14–17 ms（当前无头模拟器 host GPU 环境主导，不具真机区分度）。模拟器未能复现真机 GPU/层开销差异，修复依据为结构回归：收起态 `expanded=false` 不再组合 `PhotoInfoRows`、不读取 `viewerImages`、Surface 高度等于把手+概要+操作（与基线收起态同形）、无全高离屏层与 `graphicsLayer` 位移层；拖动进度改由布局阶段读取且遮罩改绘制阶段读取，减少逐帧重组。
- **交互回归（L3，Pixel_10）**：本地查看器收起/`input motionevent` 半程拖动（概要/按钮随顶边上移、明细从下方露出）/展开、快甩收起与展开、展开态返回键先收起、展开态删除确认弹窗、缩小窗口 1080×1300 强制溢出后连续滚动与下拉先回滚再收起均通过；验证后恢复 `wm size`/`font_scale`/`animator_duration_scale`；`FATAL EXCEPTION` 0。详见 `logs/feedback17-info-sheet-lazy-compose-perf.txt`。
- **局限（L4）**：真机打开/关闭查看器是否恢复顺滑、首次拖动瞬间组合明细与高度收敛是否有可感知跳动、展开态滚动跟手感需用户真机确认；模拟器帧指标无法替代真机 GPU/层开销测量。

### 4.34 本地图库标题副标题间距与时间线开关排版（R44 / ADR-038）L2/L3 验证（2026-12-28 22:58–23:06）

- **背景**：用户 2026-12-28 反馈「本地照片和下面小字的间距改大点，时间线开关重新设计排版一下，目前给人感觉很紧凑」。
- **改动范围**：`ui/Theme.kt` 新增 `TopBarHeight = 68 dp` / `TitleSubtitleGap = 4 dp`；`ui/Components.kt` `AppTopBar` 使用 `expandedHeight = TopBarHeight` 并在标题与副标题间插入 `TitleSubtitleGap`（无副标题仍以透明占位字符保持块高一致）；`ui/LocalScreen.kt` 顶栏 actions 移除时间线开关，改为顶栏下方整行控制条（`fillMaxWidth`、高 48 dp、`toggleable(Role.Switch)`、水平 16 dp，左「时间线」`labelLarge` onSurface + `weight(1f)`，右 `Switch`，仅非空显示）。
- **构建与测试（L2）**：`./gradlew :app:testDebugUnitTest :app:lintDebug :app:assembleDebug` BUILD SUCCESSFUL；**107/107** JVM 测试、lint **0 errors / 14 warnings**；`app-debug.apk` **64,166,389** 字节（SHA-256 `b84b42849846cd3454e98ea0946e0a91bf65dfa6dbc7eb2746ecf4c98c16bd11`）。
- **模拟器核对（L3，Pixel_10 AVD 副本，Android 17，1080×2424，密度 420）**：`adb install -r` 后推入 6 张示例图并标记 owner；uiautomator 实测连接/相机/遥控/传输/本地 5 页标题 bounds 顶部仍均为 y=162 px（标题位置不变）；本地副标题「共 6 个文件 · 2.6 MB · 图库/Pictures/NikonST」bounds `[43,255][684,300]`（原 top 244 → +11 px ≈ 4 dp 间距）；时间线控制条 checkable bounds `[0,321][1080,447]`（高 126 px = 48 dp），文本「时间线」左缘 x=42 px ≈ 16 dp，Switch 位于右侧且右缘 16 dp；点按控制条关闭时间线后日期标题「12月21日 星期一」消失、再打开恢复；`screenshots/124-local-timeline-row.png`；`logs/feedback18-local-timeline-row.txt`。下拉刷新、双击标题回顶、空态布局未改（R40 回归项由既有实现保持）。
- **局限（L4）**：真机上 4 dp 标题/副标题间距、68 dp 顶栏高度与独立时间线控制条的视觉比例/手感待用户确认。

### 4.35 时间线模式双击标题回顶分段修复（R45 / ADR-039）L2/L3 验证（2026-12-28 23:08–23:15）

- **背景**：用户 2026-12-28 反馈「本地照片选择时间线模式时，先滑到底部，再双击顶部标题区域，会一段一段的滑动到顶部」。
- **根因**：`LazyGridState.animateScrollToItem(0)`（Foundation 1.10.3）按 2500 dp/1500 dp 分段 spring 并用可见行平均高度估算屏外行；时间线日期标题行（约 40 dp 全跨度）与方形照片行（约 124 dp）高度差异导致行高/行数估算失真，回顶呈多段起停。
- **改动范围**：新增 `ui/LocalGalleryScroll.kt`（`distanceToTopPx` 精确行距离、`durationMs`、`animateScrollToTop` 单段 `animateScrollBy` tween 260–700 ms + 2 dp 过冲；兜底 `scrollToItem(0)`）；`ui/LocalScreen.kt` 用 `TextMeasurer` 测标题行高、从可见宫格取单元格高度并接入新回顶逻辑；新增 `LocalGalleryScrollTest` 5 项。
- **构建与测试（L2）**：`./gradlew :app:testDebugUnitTest :app:lintDebug :app:assembleDebug` BUILD SUCCESSFUL；**112/112** JVM 测试、lint **0 errors / 14 warnings**；`app-debug.apk` **64,166,389** 字节（SHA-256 `10c0b04856785c45bd65391f08084987aed2ce93528e46a37da1768413848f3b`）。
- **模拟器核对（L3，Pixel_10 AVD 副本，Android 17，1080×2424，密度 420）**：推入 150 张示例图并标记 owner；时间线开启（150 项 + 1 个日期标题「未知日期」）；15 次上滑到底后首屏 `PIC_013/PIC_007`、日期标题离屏；双击标题 `(250,200)`（间隔 120 ms）并连续截屏：首帧位于滚动中途（无日期标题），下一帧已到顶部「未知日期」[43,495][1048,547]、首屏恢复 `PIC_025/PIC_031`；落点 top=495 px 与首次进入本地顶部一致（控制条底 447 + grid top 4 dp 10 px + 标题上 padding 14 dp 37 px ≈ 494–495），验证精确距离直达顶部且为单段连续位移（`screenshots/125-local-scroll-top-after-doubletap.png`、`logs/feedback19-local-scroll-top.txt`）。
- **局限（L4）**：真机 120 Hz 下的滚动时长/缓动手感与大量多日期标题行的实际观感待用户确认；测试媒体只有一个日期标题，多标题行的距离计算由单测覆盖（标题整行、部分行、连续网格）。

### 4.36 连接页引导卡文案与 Wi‑Fi 图标调整（R46 / ADR-040）L2/L3 验证（2026-12-28 23:16–23:22）

- **背景**：用户 2026-12-28 反馈「连接相机页面，三步连接相机这个文案改一下，改成WIFI无线连接，并且把手机图标改成wifi图标，下面的USB有线连接后面不要显示“（更快）”」。
- **改动范围**：`ui/ConnectScreen.kt` `GuideCard` Wi‑Fi 段标题「三步连接相机」→「Wi-Fi 无线连接」、图标 `Icons.Rounded.PhoneAndroid` → `Icons.Rounded.Wifi`；USB 段标题「USB 有线连接（更快）」→「USB 有线连接」；其余步骤文案、容器尺寸、USB-only 逻辑不变。
- **构建与测试（L2）**：`./gradlew :app:testDebugUnitTest :app:lintDebug :app:assembleDebug` BUILD SUCCESSFUL；112/112 JVM 测试、lint 0 errors / 14 warnings；`app-debug.apk` 64,166,389 字节（SHA-256 `484aa45bf062738ebf3c7cfc088c31f361136292eca81a6cd359bc1628e8cdec`）。
- **模拟器核对（L3，Pixel_10 AVD 副本，Android 17，1080×2424）**：安装后连接页 uiautomator 文本「Wi-Fi 无线连接」bounds `[204,792][483,853]`、「USB 有线连接」bounds `[204,1597][466,1658]`，无「三步连接相机」与「（更快）」；截图 `screenshots/126-connect-wifi-guide.png` 确认左侧圆形底内为 Wi‑Fi 图标，卡片布局/分隔线/步骤正文无变化；`logs/feedback20-connect-guide-copy.txt`。
- **局限（L4）**：真机字体排版与图标观感待用户确认（纯文案与图标替换）。

## 5. 验证过程中发现并修复的问题

| 问题 | 现象/证据 | 根因 | 修复 | 复测 |
|---|---|---|---|---|
| **主流程拓扑误判** | 初版引导/mock 默认/文档按「手机开热点、相机加入」编写 | 未先向用户确认拓扑；用户 2026-12-21 明确纠正为相机 Wi‑Fi（AP） | ADR-010：主引导/发现/默认 mock/文档改为相机 Wi‑Fi AP 标准 PTP 主路径；STA/直读/配对保留兼容；重新跑主路径 E2E | 主路径模拟器 E2E 通过（§4.1–4.4，截图 01–13 更新） |
| MediaStore Files 集合拒写 `Pictures/` | 首轮下载在“保存到系统图库”失败：`Primary directory Pictures not allowed`；`.part` 完整保留 | Android 16/17 通用 Files 集合不允许 `Pictures/NikonST/` 直接插入图片 | 按 MIME 改插 `MediaStore.Images.Media` / `Video.Media`（ADR-006） | 重试与最终主路径 E2E 均发布成功（§4.2） |
| 本地 NEF 缩略图/预览为占位 | 本地网格 NEF 显示占位图标 | 系统不解析 NEF/合成 TIFF | `loadThumbnail` 失败时用 `DirectPreviewParser` 提取内嵌 JPEG 解码 | 截图 08–09（含「RAW 原片」标签） |
| 系统返回键直接退出 | 查看器/其他页签按返回退出 Activity | 未加返回拦截 | 根界面加 `BackHandler`（查看器→关闭；选择→清除；其他页签→连接） | 模拟器验证（§4.4） |
| Lint `CoarseFineLocation` 错误 | `lintDebug` 报 FINE 定位权限缺少 COARSE | 清单保留了未使用的 `ACCESS_FINE_LOCATION` | 移除该权限（App 不使用定位；NSD/组播不需要） | `lintDebug --rerun-tasks` 0 errors |
| **真机 Z6II 提示「连接未完成」** | 用户反馈：手机连相机 Wi‑Fi `NIKON_Z_6_2_95782` 后打开 App 连接失败；手机旧 APK 为 21:34 旧构建；无诊断日志 | ① 手机装的是纠正前旧 APK；② 旧版首次连接先发 `0x952B` 且 0ms 建事件通道、握手不重试（部分尼康机身在 0ms 时会复位事件通道，E10）；③ 缺日志无法确认具体子错误 | ADR-011：列表优先（仅列表被拒/空未知时重开会话先发 0x952B）；固定 650ms 事件通道等待；握手链路错误重试 1 次；App 写入 `NikonSt` logcat；模拟器回归主路径（pairingProbe=false）与配对回退（0x200F→重开→0x952B）均通过；新 APK 安装到真机并验证扫描/握手/OpenSession | 模拟器 L3 通过；真机到 Mac mock 验证到 OpenSession（锁屏冻结，§4.7）；真实 Z6II 全流程后续于 §4.9 通过（ADR-012） |
| 独立审阅 15 项（Critical 1 / High 5 / Medium 6 / Low 3） | 见 `independent-review.md`：`.part` 跨相机误续传、重连自我取消、断开竞态、手动断开自动扫描、已下载重复入队、MPF/EOI、配对语义/取消、失败卡重新配对、文档口径等 | 设计/实现缺陷与文档漂移 | 逐项修复（`.part` 加 cameraKey+size；重连临时 transport 仅成功后发布；非阻塞断开与挂起检查；去重；总预算重连；`BackHandler`；取消检查前移等） | 31/31 测试、lint 0 errors、模拟器回归（§4.1–4.4 与 `final-direct-e2e.log`） |
| **真机 Z6II 相机 AP 二次失败（显示「无法连接」后退 Wi‑Fi）** | 22:02 构建 `b9ae909e…`：真实命令 socket TCP 已连到 `192.168.1.1:15740`，5 秒无 `InitCommandAck`，相机 AP 消失 → `ECONNABORTED` → 重试 `EADDRNOTAVAIL`（§4.8，`logs/real-z6ii-ap-failure-2212.txt`） | 扫描先对相机做了裸 TCP 探测并关闭，占用其唯一 PTP/IP 客户端槽位，真实握手未被处理；且 socket 仅绑源 IP、未绑相机 Wi‑Fi `Network`（E11） | ADR-012：相机 AP 网关直连真实握手（不扫描）、Wi‑Fi `Network.getSocketFactory()` 绑定、InitEventAck 后 Probe/Pong、事件通道 `soTimeout=0`、新诊断日志；APK 22:27 构建并 22:28 安装真机 | L4 通过：22:32 真实 Z6II 连接/176 项列表/下载成功（§4.9，`real-z6ii-ap-success-2232.txt`） |
| **真机反馈 5 项：缩略图方向 / 速度 / 已下载遮罩 / 查看器模糊不可缩放 / 详情与滑动** | Z6II AP 成功后用户反馈；`0x90C4` 缩略图 640×424 无 EXIF；原图 6048×4024 Orientation 1/8；旧查看器仅显示 640px 且有左右箭头；Wi‑Fi 链路 2412 MHz/54 Mbps，0x101B 实测 ~2 MB/s（§4.9） | ① 缩略图未按原图 EXIF 旋转；② 查看器只取 `0x90C4`，Pager 与箭头并存，无 EXIF 详情；③ 网格无遮罩；④ 速度受 Z6II 2.4 GHz 硬件上限 | ADR-013：原图 32 KB 前缀 EXIF + `.ori` 旁文件；查看器按需完整原图/内嵌预览 + 2560 解码 + Pager 滑动/双指/双击缩放 + 照片信息弹层；已下载遮罩；Wi‑Fi 低延迟锁 + 速度/5 GHz STA 提示；APK 22:51 构建并 22:56 安装真机 | L3：38/38 测试、lint 0 errors、模拟器用真实 Z6II JPEG 验证方向/全尺寸/详情/滑动/缩放/遮罩/本地查看器（截图 14–19）；真机复测待用户确认 |
| **反馈 5 项：取消不删已下载部分 / 无暂停 / 顶部累加历史 / 设置冗余无主题 / 桌面图标异常** | 用户 2026-12-21 反馈；旧图标无头渲染显示金环与金色相机叠加成黄色色块、单色层无镂空；旧设置面板含本机名称/GUID/连接方式/热点速度/传输策略且仅跟随系统主题 | ① `cancel` 仅置 `CANCELLED` 保留 `.part`，无暂停状态；② 快照/顶部按全部任务累加；③ 设置未精简、无主题持久化；④ 图标前景/背景同色叠加且单色层复用彩色前景 | ADR-014：`PAUSED` + pause/resume（`.part` 保留续传）；取消删除任务与 `.part`（`sink.discard()` + `deletePartial()`）；`batchIds` 批次快照；设置 MD3 重写（主题 SegmentedButton / 下载路径 / 缓存 / 关于）；更名 NikonSpeed + 新三层自适应图标（含 evenOdd 单色层） | L3：43/43 测试、lint 0 errors；模拟器暂停→继续发布、取消→`files/pending` 清空、本次批次不累加历史、主题切换与重启保留、桌面新图标（§4.10，截图 20–26）；真机待复测 |
| **反馈 6：页签图标相同 / 相机查看器转圈且部分模糊 / 本地查看器模糊缺高清与完整 EXIF** | 用户 2026-12-21 深夜反馈；真机样本分析见 §4.11 | ① 相机 `PhotoLibrary` 与本地 `Collections` 字形相同；② 旧查看器必须整张下载 10–13 MB 才清晰，且 RAW 只用 256 KB 头看不到 ~289 KB 处 SubIFD 而取 640×424 预览；③ `decodeSampled(open)` 边界探测恒返回 null → 本地查看器回退 ~160 px 缩略图，NEF 同样 640 预览，EXIF 仅 11 字段 | ADR-015：图标区分；MPF/内嵌 1620 快预览 + 后台 1 MB 分块原图升级（可取消、不遮暗）+ 堆预算内全分辨率位图放大；RAW/本地 NEF 改用 512 KB 预览头；修复边界探测 bug；完整 EXIF 解析与展示 | L3：49/49 测试、lint 0 errors、模拟器 + 2 MB/s mock + 真实 Z6II JPEG/NEF 样本验证（§4.11，截图 27–37，`logs/feedback6-*`）；真机待复测 |
| **Z6II 等老机型 Wi‑Fi 上限低，缺 USB 连接方式** | 用户 2026-12-22 提出；Z6II 相机 AP 实测 2412 MHz / 54 Mbps、0x101B 约 1.8–2.1 MB/s（V13/P1）；调研确认 Z6II USB 为标准 PTP USB 设备、无 0x9805 但 0x101B/0x9431/0x90C4 可用（E12/E13） | 仅有 PTP/IP 传输，`CameraSessionManager`/`NikonCameraClient` 直接依赖 `PtpIpConnection`，无法接入 USB | ADR-016：抽取 `PtpTransport`；新增 `PtpUsbConnection`（PIMA 15740 容器/OpenSession/流式 Data/错误响应/断链一次回调）、`UsbCameraManager`+`AndroidUsbPtpPipe`（枚举/授权/claim/16 KB 分块/attach-detach）、`CameraEndpoint` USB 字段与会话分支（跳过配对、不持久化上次端点、USB 错误提示、拔出重连）、连接页 USB 按钮/卡片/引导/提示；其他模块复用不变 | L2/L3：58/58 测试（新增 9 项）、assembleDebug/lint、模拟器截图 38–41、Wi‑Fi mock 回归（§4.12、`logs/usb-wifi-regression-logcat.txt`）；**真实 Z6II USB 真机 L4 待测（P7/B6）** |

| **首页顶部留白过多 / 手动 IP 入口冗余 / 关于页缺开发者信息** | 用户 2026-12-22 反馈；截图 38 显示状态栏与「连接相机」间大段空白且「连接尼康相机」大标题重复；连接页存在「手动输入相机 IP」按钮与对话框 | `Scaffold` 默认 systemBars padding 与 `TopAppBar` 自带状态栏 inset 叠加形成双重顶部留白；连接页叠放 TopAppBar 与大标题；关于区仅应用名/版本 | 连接页紧凑单头部（`statusBarsPadding` + 标题/设置按钮 + 副标题）；`Scaffold` `contentWindowInsets=0`；删除手动 IP 按钮/Dialog/VM 方法与全部相关文案；关于区新增开发者 seagazer/主页 github.com/seagazer/联系方式 lifeflowon@gmail.com（可点击） | L2/L3：编译、58/58 测试、模拟器断开态/设置面板截图 42–43（§4.13）；真机外观待确认 |
| **遥控取景框随帧尺寸跳动导致按钮点击错位** | 模拟器 + Python mock 验证遥控时，点击「录制」多次未触发（mock 日志无 `NikonStartMovieRecInCard`），截图显示取景框高度与按钮位置随 mock 循环的不同宽高比预览帧变化 | 初始实现每帧更新 `frameAspect` 并让取景框 `aspectRatio(frameAspect)`；真实相机实时取景比例固定但 mock 循环多比例预览图，暴露了布局不稳定 | `RemoteUiState` 移除动态 `frameAspect`，取景框固定 3:2 + `ContentScale.Fit`（`RemoteControlScreen`），`RemoteControlManager` 只更新帧位图；重新构建后录制/自拍/快门点击全部命中（截图 44–53，最终构建） | L2/L3：67/67 测试、lint 0 errors、模拟器最终构建 E2E 通过（§4.14）；真实 Z6II 待 L4（P8） |
| **反馈 7 项：连接页信息冗余 / 遥控对焦框与相机实际对焦点不一致 / 拍摄参数需进二级菜单** | 用户 2026-12-22 反馈；连接页发现卡/已连接卡显示 IP·端口，USB 卡显示 `USB VVVV:PPPP · 尼康相机 · 高速传输`；遥控点击把 `ContentScale.Fit` 黑边计入归一化且只画点击点、不反映相机帧头 AF 回显；参数需点开 BottomSheet | ① 工程信息（IP/端口/VID:PID）直接展示在用户界面；② 帧头 AF 区块与相机实际对焦区域未读取；③ 二级选择面板路径长 | ADR-018：连接页卡片/状态/引导/失败提示去除 IP、端口与 USB 副标题；`fitRect` 仅在显示图像区归一化（黑边忽略）；帧头解析 AF 区块（v1/v2、角色优先级、whole→display 换算）并优先按相机回显画框（最小 36 dp），无回显回退点击点；参数改行内 `LazyRow` 滚轮（居中吸附、停止后写入、忙时禁用+进度、失败回弹） | L2/L3：70/70 测试、lint 0 errors、模拟器 + mock E2E（截图 54–58，`logs/feedback7-*`，§4.15）；真实 Z6II 对焦框对齐/滚轮手感待 L4（P8） |

| | **反馈 8 项：USB 已连接显示 Wi‑Fi 信息 / 上次连接样式不统一 / 已下载仍可勾选重复下载 / 参数滚轮不够 Lumia / 本地滑动提示多余 / 本地视频无法 App 内播放** | 用户 2026-12-22 反馈 6 项；连接页副标题/提示提 Wi‑Fi、两按钮 54/48 dp 与字号不一、上次连接卡 titleSmall；已下载格选择圈与长按可选且 `isDownloaded` 依赖完成记录导致删本地文件后不能重下；参数为六行行内滚轮；信息胶囊含「左右滑动切换」；本地视频只有「打开」 | `ConnectScreen` USB 已连接文案分支与三入口统一 54 dp/`titleMedium`/20 dp 图标；`isDownloaded` 改为本地副本或当前完成记录、`deleteLocal`/`refreshLocal` 清理失效完成记录、已下载格隐藏选择圈/长按空操作/全选与入队跳过；`RemoteControlScreen` 参数区重做 Lumia 风格旋钮横排 + 弧形拨盘（拖动吸附/点刻度跳档/停止后单次写入/忙禁回弹/只读锁）；`ViewerScreen` 移除滑动提示、本地视频页增加 `VideoView` 播放器与播放/暂停/进度/时间/重播控制；E2E 中修复中央播放按钮拦截点击与已下载长按回落点击 | L2/L3：70/70 测试、lint 0 errors、最终构建 `64,952,100` 字节（SHA-256 `e80fcbf1…`）、模拟器 + mock E2E（截图 59–67、`logs/feedback8-*`，§4.16）；真实 Z6II 拨盘手感/真实相机视频/真机 USB 已连接页待 L4 |
| | **反馈 9 项：打开自动扫描 / UI 不统一 / 本地网格黑边 / 无共享元素 / 动效缺失 / 显示序列号 / 无直方图** | 用户 2026-12-24 反馈 7 项；`MainViewModel.init` 启动即 `startScan`；连接页标题 28 sp、相机页 16 sp、设置弹层 24 sp、按钮高度 46/48/52 dp、图标 17/18/20 dp、网格参数与覆盖层色散落硬编码；本地缩略图依赖 `MediaStore.loadThumbnail` 在部分 ROM 返回带黑边方形图；本地网格→查看器无过渡；查看器照片信息含机身/镜头序列号；无直方图 | 启动仅 `refreshLocal()`、连接改为显式触发；`Theme.kt` 新增 `AppDimens`/`AppShapes`/`AppOverlays`/`AppMotion` + 完整 Typography，共享 `AppTopBar`/`SectionTitle` 全页统一；本地缩略图源解码（EXIF 方向 + RAW 内嵌预览）+ `ContentScale.Crop` 铺满；`SharedTransitionLayout` + `sharedBounds/scaleToBounds(Crop)` 共享元素（网格↔查看器 fit 图片矩形）；MD3 动效表（页签 Shared Axis X、状态卡 Fade Through、选择/遮罩/缩略图/列表/操作区/双击缩放/遥控/直方图等）；删除两行序列号；`Histogram.kt` + `HistogramPanel.kt` 半透明 RGB 直方图（96×96 采样/64 档/极值截断归一化/Screen 混合） | L2/L3：76/76 测试（新增 HistogramTest 6）、lint 0 errors、最终构建 65,107,572 字节（SHA-256 `70668d71…`）、模拟器 + mock E2E（截图 68–77、`logs/feedback9-*`，§4.17）；**真实手机共享元素观感/直方图可读性/整体视觉待 L4** |
| | **反馈增量：本地视频进度条滑块一跳一跳、滑块过大** | 用户 2026-12-24 反馈；`LocalVideoPage` 每 200 ms 轮询 `currentPosition` 直接赋值，滑块阶跃；M3 1.4 默认 Slider 为 4×44 dp 竖条大滑块 + 16 dp 轨道；验证中点按轨道发现 `ended` 未清零（旧闭包值）；`VideoView.seekTo(int)` 为 `SEEK_PREVIOUS_SYNC` | 新增 `VideoPlaybackClock`（16 ms 外推 + 250 ms 校准、≤8 ms 漂移修正、>150 ms 重锚）；控制条改 36 dp 按钮 + 等宽数字时间 + 自定义 12 dp 圆点（拖动 1.35×）/3 dp 轨道；`onSeekFinished` 改读 state 最新值；记录 `seekTo` 平台落点行为 | L2/L3：83/83 测试（新增 `VideoPlaybackClockTest` 7 项）、lint 0 errors、最终构建 65,126,512 字节（SHA-256 `f333e461…`）、模拟器 + 临时 mock 视频 E2E（截图 78–79、`logs/feedback10-video-motion-sample.txt`，§4.18）；**真机顺滑度/真实 Z6II 视频 seek 落点待 L4** |
| | **共享元素动画连带周边照片、返回动效不对** | 用户 2026-12-24 反馈；`LocalViewer` 每页都挂 sharedHost，`beyondViewportPageCount=1` 的邻页与网格邻格同 key 匹配 → 打开/返回同时 2–3 个元素动画（慢放宽屏截帧：邻格变空、邻图飞入/飞出）；返回时 `scaleToBounds(Crop)` 以网格方形裁切缩略图 + 12dp 圆角 clip 为进入侧内容再按动画矩形 Crop 缩放 → 中心放大裁切跳变 + 圆角放大；内层 Image `Fit` 非等比矩形留白 | 仅当前页 `page == currentIndex` 传 sharedHost；`sharedBounds` 改 `ResizeMode.RemeasureToBounds`，两侧统一 `Image(ContentScale.Crop)` 完整照片逐帧重测量；网格圆角 clip 保持 12 dp | L2/L3：83/83 测试、lint 0 errors、最终构建 63,986,601 字节（SHA-256 `0fbd87b5…`）、模拟器慢放截帧对比修复前后（截图 80–82、`logs/feedback11-shared-element-trace.txt`，§4.19）；**真实手机观感待 L4** |
| | **查看器概要信息需点右上角图标查看明细，交互入口分离** | 用户 2026-12-24 反馈「底部显示概要信息，要查看详细信息需要点击右上角的详情图标……可以把概要信息向上滑动拉出详细信息」；原实现底部概要面板 + 顶栏 `Icons.Rounded.Info` 按钮打开独立 `ModalBottomSheet` | 「底部概要 + 右上角入口 + 模态弹层」路径长，弹层无法从底部概要连续形变、概要/操作区无法固定 | ADR-023：新增可展开 `ViewerInfoSheet`（把手/概要/操作区竖直 `draggable`，明细区按进度裁切拉出并可滚，50%/125 dp/s 吸附，展开 300 ms emphasized-decelerate / 收起 250 ms standard，36% 遮罩，展开时返回先收起/锁翻页/暂停视频），移除信息按钮与 `PhotoInfoSheet`；新增 `ViewerInfoPanelMotion` 与 7 项单测 | L2/L3：90/90 测试、lint 0 errors / 14 warnings / 1 hint、最终构建 64,002,985 字节（SHA-256 `1cf901cc…`）、模拟器 E2E（截图 83–88、`logs/feedback12-info-panel-e2e.txt`，§4.20）；**真机手感/观感待 L4** |

| | **检测到 USB 相机时仍可操作 Wi‑Fi 连接入口** | 用户 2026-12-25 反馈「当检测到usb连接时，就不能操控wifi连接相关的信息，搜索相机和上次连接就可以置灰」；空闲连接页在 `usbCameras` 非空时「搜索相机」「上次连接」仍可点，空态「去连接相机」仍会触发 `startScan` | `ConnectScreen` 增加 `usbDetected`/`usbOnly`：副标题 USB-only、搜索相机/上次连接/发现设备禁用置灰（显式主色文字条件化）、引导卡仅 USB 段、失败卡 Wi‑Fi 操作禁用；`MainViewModel` USB 列表空→非空时取消扫描并清空发现状态、`startScan` 守卫；临时 stub 构建 + uiautomator 核对 enabled/clickable 与点击无效，干净 APK 回归 Wi‑Fi 搜索连接 | L2/L3：90/90 测试、lint 0 errors、最终构建 `64,002,985` 字节（SHA-256 `890c70a2…`）、模拟器截图 89–90、`logs/feedback13-*`（§4.21）；真实 USB 相机接入/拔出与失败卡禁用待 L4 |

| | **图库滑动明显卡顿（R32）** | 用户 2026-12-25 反馈「页面上下滑动明显卡顿，尤其图库列表」；Pixel_10 host GPU 271 图冷启动快滑基线 legacy janky 86.3–89.2%、总帧中位 24.2–24.4 ms、PSS 181.6–231.7 MB | 本地网格逐格 `sharedBounds` 每帧录制 GraphicsLayer + 逐格 `Crossfade` 常驻层 + 列表 `animateItem` 滚动触发逐格淡入淡出 + 缩略图 map 整屏重组合 + 根状态 80 ms/10 fps 重组合 + 不可取消缩略图队列 + O(N×M) 已下载扫描 + 主线程/同步 IO + 查看器关闭不释放位图 + 视频整页 16 ms 重组合等（详见 ADR-026） | ADR-026 全部修复：仅过渡格共享边界 + `FadeInThumbnail`、placement-only `animateItem`、按 key `derivedStateOf`/根状态下移、可取消请求 + 已开始缓存、单流预计算 sample/RAW 512 KB、LRU 回调同步 + 关闭查看器释放、`LocalCopyMatcher` + `refreshLocal` 串行、日期有效排序唯一 key、遥控帧独立流/`decodeLiveFrame`、视频局部重组合、直方图按行采样、相机查看器动作区 `Column` | 105/105 测试、lint 0 errors / 14 warnings；Pixel_10 host GPU A/B：legacy janky 12.5–26.3%、总帧中位 17.0–17.3 ms、RT 0.9–1.0 ms、PSS 158.4–183.8 MB；本地/相机/遥控/视频/清缓存回归通过（§4.23、截图 101–104、`logs/perf-r32-*`）；真机待 L4 |
| | **启动首滑与查看器共享元素过渡卡顿（R33）** | 用户 2026-12-25 反馈「刚打开app立即在首页上下滑动会卡顿」「本地图片点击查看大图，元素共享动画过程也会卡顿一下」；模拟器 `animator_duration_scale=1.0` A/B：本地查看器打开 UI p90 15.3 ms / max 54.6 ms、janky 27.7%，启动首帧后 ~650 ms 仍有 EmojiCompat 后台初始化 ~70.9 ms + init 时 MediaStore 查询 | ① 启动期后台工作与首滑重叠（EmojiCompat Startup、init `refreshLocal`、`Application.onCreate` 目录/清理/USB 枚举）；② 查看器首帧二次组合（`BoxWithConstraints` + `beyondViewportPageCount=1` + 根读 `currentImage`）；③ 本地打开立即解码 24 MP→2560 px 并中途回写（重组合 + 17 MB 纹理上传 + 直方图淡出重入），邻页/HD 解码紧跟；④ `AnimatedContent` 120 ms 即销毁网格，恰在 320 ms 共享变形中段；⑤ `localSharedCellId` 值传递导致整屏/全部可见格重组合 | ADR-027 全部修复：移除 `EmojiCompatInitializer`、`refreshLocal` 改为本地/相机页签+连接+传输完成触发、目录/清理/USB 枚举移出主线程；查看器去掉 `BoxWithConstraints`/邻页预组合/初始 `setViewerIndex`，行与直方图下沉按需订阅、同图保留旧直方图；`ImageDecoder` 目标 1920 px 单次解码；本地打开过渡门控（解码立即、主图 360 ms 回写、邻页/HD 700 ms、按系统动画时长缩放）；退出页透明保持到 360 ms 再销毁；`localSharedCellId` 改 `State` 按格 `derivedStateOf` | 105/105 测试、lint 0 errors / 14 warnings；Pixel_10 host GPU A/B：打开 UI p90 15.3→4.9 ms、max 54.6→25.0 ms、UI>6 ms 帧 23→12、janky 27.7%→20.0%；启动 `am start -W` 521–604→504–545 ms、EmojiCompat ~70.9 ms 后台初始化消失；mock 相机/查看器/下载/本地查看器/直方图/信息面板回归通过（§4.24、`logs/perf-r33-*`）；真机 120 Hz 首滑与 24 MP 照片过渡待 L4 |
| | **图片组件圆角增加渲染开销（R34）** | 用户 2026-12-25 反馈「所有图片组件设计改成不需要圆角，提升性能」；网格格/缩略图/取景画面均带 `clip(RoundedCornerShape)`，每个可见格子与共享元素过渡每帧执行圆角裁切 | 图片组件统一直角可去掉逐格/逐帧 clip 遮罩成本 | 移除 `LocalScreen`/`CameraGalleryScreen` 网格格与 `TransferScreen` 缩略图 `.clip(AppShapes.cell)`，`RemoteControlScreen` 取景 `Surface` 改 `RectangleShape`；查看器本就无圆角；直方图浮层/徽标/按钮/卡片保留圆角（`AppShapes.cell` 仅用于直方图浮层） | 105/105 测试、lint 0 errors / 14 warnings；`app-debug.apk` 64,117,633 字节（SHA-256 `ad85e11f…`）；Pixel_10 截图核对本地网格/本地查看器/相机相册/遥控取景直角且无回归（§4.25、V29）；真机视觉观感待 L4 |
| | **应用图标按尼康 Z 风格设计存在商标风险（R35）** | 用户 2026-12-25 询问「这几个方案涉及侵权吗」；初版 3 套方案均照搬尼康双斜线 Z 标志与（或）黄黑配色，即使自行重绘仍指向尼康，公开分发 / 上架存在混淆性近似与商店审核风险 | 切换为原创 Z 方向：不复刻双斜线 Z、不用大面积黄底、不出现 NIKON 字样，沿用炭黑 + 暖金与通用单线 Z；最终用户定稿黑底 + 淡尼康黄光晕 + 白色单线 Z、无对焦框 | 预览 `screenshots/100` / `102` 与模拟器抽屉截图 `103`（§4.26）；真机观感待 L4 |
| | **应用名仍含 Nikon 字眼（R36）** | 用户 2026-12-25 要求「重新设计一个应用名，不带nikon字眼，但是要有凸出z系列和app功能有关联」；图标已改用原创 Z，但显示名 `NikonSpeed`、主机名 `NikonSpeed-<型号>`、引导 / 关于文案仍含 Nikon | 更名为 **ZSpeed**（Z + Speed）：`app_name`、关于标题、默认主机名、引导与 USB 授权提示统一替换；关于页免责声明保留；包名 / 图库目录 / 日志 tag 不变 | `aapt2` 标签 `ZSpeed`、模拟器应用抽屉 / 连接页 / 关于页截图 `104`–`106`（§4.27）；真机待 L4 |

## 6. 未验证 / 限制（不得越级声称）

- **反馈增量（R30/ADR-024，2026-12-25）仅有 L2/L3 证据**：`assembleDebug` 64,002,985 字节（SHA-256 `890c70a23acb50ada34c1cfd359b02efe78560fb365d459096f37614275184fc`）、90/90 JVM 测试、lint 0 errors；模拟器无 USB PTP 设备，置灰/守卫通过临时注入假 `UsbCameraDevice` 的本地构建核对（注入改动未入库，截图 89 为临时构建、截图 90 与 `logs/feedback13-mock.log` 为还原后的干净 APK）；**真实 USB 相机插拔检测、置灰/恢复时序、失败卡 Wi‑Fi 操作禁用未实测（L4）**。
- **交互优化（R29/ADR-023，2026-12-24）仅有 L2/L3 证据**：`assembleDebug` 64,002,985 字节（SHA-256 `1cf901cc3b44186ec0324de6e883495fe09136f8fc27bec8e0a7e5c4a7366250`）、90/90 JVM 测试（新增 `ViewerInfoPanelMotionTest` 7 项）、lint 0 errors / 14 warnings / 1 hint、Pixel_10 模拟器 E2E 与截图 83–88（`logs/feedback12-info-panel-e2e.txt`，§4.20）通过；**真实手机上的上滑/甩动手感、50% 吸附阈值与展开留白观感（含本地短内容底部留白）、小屏/横屏下 360 dp 预留与 600 dp 高度上限未经 L4 确认**；明细区向下拖动收起未实现（需拖把手或概要区）；EXIF 丰富场景使用临时注入完整 EXIF 的测试图而非真实 Z6II 文件。

- **缺陷修复（R28/ADR-022，2026-12-24）仅有 L2/L3 证据**：`assembleDebug` 63,986,601 字节（SHA-256 `0fbd87b52d88ce791272c40fd5bdda40cb08ab951765b362251e72ee73342c3e`）、83/83 JVM 测试、lint 0 errors / 14 warnings / 1 hint、Pixel_10 模拟器慢放截帧对比（截图 80–82、`logs/feedback11-shared-element-trace.txt`，§4.19）通过；**真实手机上的共享元素动效观感/手感与快速连续操作未经 L4 确认**；返回过渡首帧为 512 px 网格缩略图放大，真实高像素照片首帧清晰度与「滑到很远照片返回」无匹配回落待真机观察。
- **反馈增量（R27/ADR-021，2026-12-24）仅有 L2/L3 证据**：`assembleDebug` 65,126,512 字节（SHA-256 `f333e4614c5a09805b425e38eda7ac3252b211fcd34d3d0657b97fd6aa7daadf`）、83/83 JVM 测试（新增 `VideoPlaybackClockTest` 7 项）、lint 0 errors / 14 warnings / 1 hint、Pixel_10 模拟器 E2E（截图 78–79、`logs/feedback10-video-motion-sample.txt`，§4.18）通过；**真实手机上的滑块顺滑度/拖动手感与真实 Z6II 视频（MP4/HEVC/关键帧密度）的 seek 落点/流畅度未经 L4 确认**；连续性以 ~1 s 间隔截帧轨迹 + 时钟单测证明，未做 60 fps 录屏；`VideoView.seekTo(int)` 等价 `SEEK_PREVIOUS_SYNC`（落点为前一关键帧）为平台行为，未引入 Media3。
- **反馈第 9 轮构建（R26/ADR-020，2026-12-24）仅有 L2/L3 证据**：`assembleDebug` 65,107,572 字节（SHA-256 `70668d716b7d22df779aaf84acbe6e12ed38cafbd5a979881d615b1c6733a2fd`）、76/76 JVM 测试（新增 `HistogramTest` 6 项）、lint 0 errors / 14 warnings / 1 hint、Pixel_10 模拟器 + Python mock E2E（截图 68–77、`logs/feedback9-*`，§4.17）通过；**真实手机上的共享元素过渡观感/流畅度、直方图在真实 Z6II 照片上的可读性、统一 UI 规范后的整体视觉满意度均未经 L4 确认**；带黑边 ROM 的本地缩略图以「源解码 + `ContentScale.Crop`」结构性修复，未在对应 ROM 上复现对比；共享元素中间帧用 `animator_duration_scale` 慢放截图验证，常速手感与页签切换动效未做逐帧录屏；仅浅色 + 深色竖屏 1080×2424 模拟器验证。
- **反馈第 8 轮构建（R25/ADR-019，2026-12-22）仅有 L2/L3 证据**：`assembleDebug` 64,952,100 字节（SHA-256 `e80fcbf1018f6c1da7e07ecac649d728a0c1aef07d55a5e29cdbd5ee68d30c07`）、70/70 JVM 测试、lint 0 errors、Pixel_10 模拟器 + Python mock E2E（截图 59–67、`logs/feedback8-*`，§4.16）通过；**连接页「USB 已连接时不再显示 Wi‑Fi 信息」仅代码/编译验证（模拟器无 USB PTP 设备）；遥控拨盘在真实 Z6II PTP 写入耗时下的禁用/回弹/点刻度手感与相机拒绝行为未实测（L4 并入 P8/B7）；本地视频仅在模拟器验证 H.264 640×360 样本（10 s Big Buck Bunny 临时 mock），真实 Z6II 视频（MP4/HEVC/高码率/音频）在 `VideoView` 的播放/拖动定位未实测**；仅浅色主题与竖屏验证。
- **反馈 7 项构建（R24/ADR-018，2026-12-22）仅有 L2/L3 证据**：`assembleDebug` 64,818,632 字节（SHA-256 `bdca5023…`）、70/70 JVM 测试、lint 0 errors、Pixel_10 模拟器 + Python mock E2E（截图 54–58、`logs/feedback7-*`，§4.15）通过；**真实 Z6II 上点击落点与机身 AF 框是否重合、实时取景帧头 AF 区块实际版式/取值、行内滚轮在真机写入耗时下的观感均未实测（L4 挂起 P8）**；USB 卡片去副标题仅代码/编译验证。
- **遥控控制模块（R23/ADR-017，2026-12-22）仅有 L2/L3 证据**：`assembleDebug` 64,519,668 字节（SHA-256 `52730f40f846ac97e36fd77458bc6ab4c55f0fdb14e4b8e8ef3c4f4e71b5a628`）、67/67 JVM 测试、lint 0 errors、Pixel_10 模拟器 + Python mock 最终构建 E2E（截图 44–53、`logs/remote-e2e-*`，§4.14）通过；**真实 Z6II 相机 Wi‑Fi AP / USB 下实时取景（`0x9201/0x9203/0x9202`）、触摸对焦（`0x9205`+`0x90C1`）、快门（`0x9207`/`0x100E`）、属性读写（`0x1014/0x1015/0x1016` data-out）与 `0xD100` 双源快门、录像（`0x9435`+`0x920A/0x920B`）是否可用、帧率/分辨率、坐标精度与标签映射均未实测（L4 挂起 P8/B7，见 `real-camera-checklist.md` §8）**；调研依据 E14/E15 为官方说明与社区公开实现，未对 SnapBridge 抓包。
- **USB 连接（R22/ADR-016，2026-12-22）仅有 L2/L3 证据**：`assembleDebug` 63,710,117 字节（SHA-256 `f42b0799…`）、58/58 JVM 测试、lint 0 errors、模拟器连接页 USB 入口/提示/引导（截图 38–41）与 Wi‑Fi mock 回归通过（§4.12）；**真实 Z6II + 真机手机的 USB 枚举、系统授权、`claimInterface(force=true)`、0x1008 列表耗时、0x90C4/0x101B/0x9431 真机行为、USB 吞吐（P7）、拔出/传输中断线重连均未实测（L4 挂起 P7/B6）**；模拟器无法直通 USB PTP 相机，`UsbCameraManager` 真机路径仅 L1/L2。
- **反馈 6 构建（反馈 3 项）待真机复测**：ADR-015 构建（63,603,365 字节，SHA-256 `7957e53f702dabce…`；E2E 用 `867fd70e…` 构建，差异仅一处入口取消检查）的快预览/后台原图升级/全分辨率放大/滑动取消/本地高清/完整 EXIF 仅在模拟器（Pixel_10 + 2 MB/s 临时 mock + 真实 Z6II JPEG 与真机布局 NEF 样本）验证（§4.11，L3）；真实 Z6II 相机 AP 上的预览返回耗时、内存与观感待用户在真机确认；真机 NEF 未用用户自拍文件实测（用 raw.pixls.us 同型号样本验证结构）。
- **Z6II 真机（新构建 UI）复测未完成**：ADR-012 的 22:27 构建已在真实 Z6II AP 完成「连接→176 项列表→缩略图→0x101B 分块下载」（§4.9，L4）；但 ADR-013 的新构建（`648a6dcc…`，22:51 构建、22:56 安装真机）的缩略图方向、全尺寸查看器与加载进度、左右滑动/缩放、照片信息弹层、已下载遮罩、Wi‑Fi 低延迟锁只在模拟器（含真实 Z6II JPEG 临时 mock）验证（L3），待用户在真机上确认。
- **反馈 5 项构建待真机确认**：ADR-014 构建（`52d6a6df…`，23:18）的暂停/继续、取消清理、本次批次汇总、设置 MD3 与主题切换、NikonSpeed 名称与新图标仅在模拟器（Pixel_10 + 限速 mock）与无头 Chrome 图标渲染验证（§4.10，L3），尚未安装到真机；暂停/取消在分块边界生效，真机 8 MB 分块下可能等待约数秒。
- **L4 覆盖边界**：真实 Z6II 相机 AP 已实测：网关 `192.168.1.1`、标准对象命令与 `0x101B` 可用、无需配对、`0x90C4` 为 640px 无 EXIF、链路 2412 MHz / 54 Mbps、吞吐约 1.8–2.1 MB/s（未达 ≥10 MB/s 建议目标，受 2.4 GHz 硬件上限约束）；**未测试**：其他尼康机型/固件、Z6II「连接到计算机 / 连接到 PC」+ 手机 5 GHz 热点的兼容路径真实吞吐与配对、真实 NEF 文件下载与内嵌预览、相机重启/休眠、其他厂商 ROM 在无互联网 Wi‑Fi 下是否自动切回移动数据（`parked.md` P1/P4、`assumptions.md` A3/A9/A10、`real-camera-checklist.md`）。
- 性能数字：模拟器 3.8–5.8 MB/s 来自 mock 限速（4 MB/s）与回环；真实 Z6II AP 实测约 1.8–2.1 MB/s（V13，与 SnapBridge 受同一 54 Mbps 2.4 GHz 上限约束）；P1「≥10 MB/s」仍为建议目标、未达成。
- 本地图库网格的拍摄时间分组在模拟器上仍回退为发布时间（P6；新查看器「照片信息」已用 EXIF DateTimeOriginal 显示真实拍摄时间）；本地查看器的「打开（系统应用）」「分享（系统分享面板）」「删除确认对话框」按钮存在并已截图，但未逐一实际点击验证。
- 审阅修复中的失败卡「重新配对」、配对确认中「取消配对」、清理缓存后的缩略图重载、`.part` 跨相机隔离等路径由代码/单测/编译覆盖，未逐项在模拟器点击复测；真机行为仍属 L4 缺口。
- 模拟器主路径 E2E 日志 `logs/mock-ap-e2e.log` 已剔除同一主机上并行运行的其他进程（非 NikonST）连接行；其余日志为原始 mock 输出。
- 仅亮/暗两套截图各若干；未做不同字体缩放/横屏/平板布局专项测试（竖屏手机布局）。Lint 已执行（0 errors / 14 warnings）；**release 签名构建未执行**，APK 为 debug 构建。
- **反馈第 11 轮（R31/ADR-025，2026-12-25）仅有 L2/L3 证据**：`app-debug.apk` 64,035,753 字节（SHA-256 `aff27f1e…`）、96/96 JVM 测试（新增 `ExposureModeRules` 单测、模式锁定集成测试、`GridScrollbarGeometryTest` 4 项）、lint 0 errors / 14 warnings / 1 hint、Pixel_10 模拟器 E2E 截图 91–100 与 `logs/feedback14-*`（滚动位置保持、网格间距与滚动条显隐、A 档快门锁定/切 M 解锁、延迟写 mock 下对焦/快门按钮零颜色变化且 enabled）通过；**真实 Z6II 各模式下模式锁定与 0x200F 行为、写入排队体验、真机滚动条/间距观感未经 L4 确认**。

- **性能优化（R32/ADR-026，2026-12-25）仅有 L2/L3 证据**：`app-debug.apk` 64,117,673 字节（SHA-256 `4ca2669d…`）、105/105 JVM 测试（新增 `LocalCopyMatcherTest` 6 项、`UiFormatTest` 3 项）、lint 0 errors / 14 warnings、Pixel_10（host GPU Metal）271 文件本地图库 A/B（legacy janky 86.3–89.2%→12.5–26.3%，总帧 24.2–24.4→17.0–17.3 ms，UI 5.4→2.8–3.5 ms，RT 11.4–12.0→0.9–1.0 ms，PSS 231.7→160.0–183.8 MB，Native 98.1→52.0–61.3 MB；`logs/perf-r32-*`）与 mock 相机/本地视频/共享元素慢放/设置清缓存回归（截图 101–104）通过；**真实手机（用户手机）大图库与真实 Z6II 大 JPEG/NEF 场景的帧率、内存峰值、首次快滑解码耗时与手感未实测（L4），模拟器绝对帧率不可外推为真机帧率**；`-gpu auto`（SwiftShader）帧时间仅用于内存/CPU 参考，不可用于帧率结论。
- **反馈第 12 轮（R33/ADR-027，2026-12-25）仅有 L2/L3 证据**：`app-debug.apk` 64,117,633 字节（SHA-256 `e37ec714…`）、105/105 JVM 测试、lint 0 errors / 14 warnings；Pixel_10（host GPU Metal，`animator_duration_scale=1.0`，1 张本地照片）本地查看器打开 UI p90 15.3→4.9 ms / max 54.6→25.0 ms / janky 27.7%→20.0%（§4.24），冷启动 `am start -W` 521–604→504–545 ms、启动 trace 中 EmojiCompat ~70.9 ms 后台初始化消失，mock 相机/查看器/下载/本地查看器回归通过；**真实手机 120 Hz 启动首滑手感与真实 24 MP JPEG/NEF 共享元素过渡观感未实测（L4，P10 / `real-camera-checklist.md` §17）；关闭过渡未声称改善；连接页稳态滚动在模拟器上与基线持平**。
- **反馈增量（R34/ADR-028，2026-12-25）仅有 L2/L3 证据**：`app-debug.apk` 64,117,633 字节（SHA-256 `ad85e11f…`）、105/105 JVM 测试、lint 0 errors / 14 warnings；Pixel_10 模拟器截图核对本地/相机网格、本地查看器、遥控实时取景画面直角，直方图浮层/徽标等保持原圆角，无崩溃/布局回归（§4.25）；**真机视觉观感未单独截图验证；未对滚动/过渡帧率做单独 A/B**。
- **应用图标重设计（R35/ADR-029，2026-12-25）仅有 L2/L3 证据**：`app-debug.apk` 64,117,245 字节（SHA-256 `c17091bf…`）、105/105 JVM 测试、lint 0 errors / 14 warnings；Pixel_10 模拟器应用抽屉截图核对圆形遮罩下的新图标（`screenshots/103-launcher-new-icon.png`），Chrome 模拟覆盖超椭圆 / 圆角方形 / 小尺寸 / 主题单色（`screenshots/102-icon-redesign-final-preview.png`）；**真机桌面观感、非圆形桌面遮罩与 Material You 主题图标实际着色未实机验证；公开上架 / 商用前建议做商标检索**。
- **应用更名 ZSpeed（R36/ADR-030，2026-12-25）仅有 L2/L3 证据**：`app-debug.apk` 64,117,241 字节（SHA-256 `b0856cc5…`）、105/105 JVM 测试、lint 0 errors / 14 warnings；`aapt2` 确认 `application-label:'ZSpeed'` 且包名仍 `com.nikonst.app`；Pixel_10 模拟器应用抽屉、连接页引导、设置关于页截图核对（`screenshots/104-launcher-zspeed.png`、`105-connect-guide-zspeed.png`、`106-settings-about-zspeed.png`）；**真机桌面 / 关于页显示与真机 PTP/IP 主机名（`ZSpeed-<型号>`）回显未实机验证；正式公开上架 / 商用前建议做商标检索**。

- **本地图库时间线开关与应用更名 Z（R37/R38，ADR-031/032，2026-12-28）仅有 L2/L3 证据**：`app-debug.apk` 65,380,416 字节（SHA-256 `3d786968…`）、105/105 JVM 测试、lint 0 errors / 14 warnings；`aapt2` 确认 `application-label:'Z'` 且包名仍 `com.nikonst.app`；Pixel_10 模拟器核对时间线开关开/关显示与持久化、设置关于页「Z」与连接页引导「在 Z 中点击…」（`screenshots/107`–`110`）；**真机桌面 / 关于页显示与真机 PTP/IP 主机名（`Z-<型号>`）回显未实机验证；正式公开上架 / 商用前建议做商标检索**。
