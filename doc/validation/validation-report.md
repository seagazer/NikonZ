# 验证报告: NikonST 1.0

日期: 2026-12-21。范围: 本机 JVM 测试 + Android 模拟器端到端（模拟尼康相机）。**未包含真实相机/真机热点验证（L4 挂起）**。

## 1. 环境

| 项 | 值 |
|---|---|
| 主机 | macOS arm64（Apple M5，16 GB） |
| JDK / Gradle / AGP / Kotlin | OpenJDK 17.0.20 / Gradle 9.4.1 / AGP 9.2.1 / Kotlin 2.2.10（AGP 内置 Kotlin） |
| Android SDK | compileSdk 36（SDK 36.1, Android 16），build-tools 37.0.0 |
| 模拟器 | `Pixel_10` AVD：Android 17（API 37）Google APIs Play Store 镜像，1080×2424，arm64；headless `-no-window -gpu swiftshader_indirect` |
| 模拟相机 | `tools/mock_camera/mock_camera.py`（主机 `0.0.0.0:15740`，模拟器经 `10.0.2.2` 访问），媒体 6 个（5 JPEG + 1 NEF 结构 TIFF），共 19.7 MB 标称 / 18.4 MB 实传集合 |
| 应用 | `com.nikonst.app` 1.0.0 debug，`app/build/outputs/apk/debug/app-debug.apk`（63,322,427 字节 ≈ 60.4 MiB；最终 SHA-256 `341cdf704443846abb031ff430843badcf90799f431d4cdae757a5f682023583`，2026-12-21 20:59 构建）。截图 01–14 采集自 20:37 构建；之后加入 BackHandler、RAW 标签、独立审阅修复与权限收敛，最终代码在模拟器上重新验证（§4.6、`logs/final-apk-smoke.txt`） |

## 2. 构建（L2）

```text
$ ./gradlew :app:assembleDebug
BUILD SUCCESSFUL
$ ls -lh app/build/outputs/apk/debug/app-debug.apk
60M   (63,322,427 bytes)
```

说明：最终代码通过 `./gradlew :app:testDebugUnitTest :app:assembleDebug`（31/31 测试通过、APK 构建成功）。20:37 构建之后的变更包括：系统返回键 `BackHandler`、RAW 标签/提示、移除未使用的 `ACCESS_FINE_LOCATION`、独立审阅修复（`.part` 命名隔离、重连/断开竞态、取消竞态、已下载去重、手动断开不自动重连、MPF/EOI 解析、失败卡重新配对入口、死代码清理等，见 §5 与 `independent-review.md`）。最终 APK 已重新安装并冒烟启动（`logs/final-apk-smoke.txt`：直读 mock 自动连接、`topResumedActivity=MainActivity`、最近 300 行 logcat 无 FATAL）。

Lint：`./gradlew :app:lintDebug --rerun-tasks` 通过（0 errors / 14 warnings，均为版本更新提示、KTX 建议、Modifier 位置等非阻断项）。首次 lint 报 `CoarseFineLocation`（清单声明了 FINE 但无 COARSE）；代码未使用定位权限，已移除 `ACCESS_FINE_LOCATION`，重跑通过。

## 3. JVM 测试（L3）

命令：`./gradlew :app:testDebugUnitTest`；结果 XML 位于 `app/build/test-results/testDebugUnitTest/`。

| 测试类 | 数量 | 覆盖点 | 结果 |
|---|---|---|---|
| `protocol.PtpDatasetsTest` | 13 | PTP 字符串、DeviceInfo、ObjectInfo 固定字段偏移、0x9805 带/不带 count 前缀与截断回退、配对数字/文本解析、0x9434 元数据、PTP 日期、媒体类别/占位名、嵌入预览（EXIF IFD1、NEF MakerNote PreviewIFD 超出头部、封闭 JPEG 段选择、MPF Entry 表、独立 EOI 边界）、JPEG 截取 | 通过 |
| `protocol.ProtocolIntegrationTest` | 7 | 进程内 `MockNikonCamera`：标准模式 0x9805 批量 + 0x90C4/0x100A + 0x1009 流式 + 0x101B；无批量回退 0x1008 + 目录递归；直读模式锁标准命令 → 0x9434/0x9421/0x9431/0x9530 与 NEF 嵌入预览；数字配对 + 0x4008 + 同 GUID 重连 + 异 GUID `InitFail(1)`；文本配对；无配对入口；事件等待 | 通过 |
| `transfer.TransferEngineTest` | 6 | 直读 2 MB 上限拒绝 → 8→4→2 MB 降级完成（请求序列 `[6000000, 4MiB, 2MiB, 2MiB, 1805696]`）；直读 1.2 MB 处断链 → 重连续传完成；标准 0x101B；0x101B 被拒切 0x9431；全不支持回退 0x1009 整文件；已完成任务不重复入队 | 通过 |
| `discovery.SubnetMathTest` | 5 | IPv4 解析/格式化、/24 与 /28 候选主机、/16 截断、源地址匹配优先级、接口排序 | 通过 |
| **合计** | **31** | — | **31/31 通过** |

## 4. Android 模拟器端到端（L3）

> 全部为**模拟相机**（直读/标准两套模式）与**模拟器回环网络**；用于验证实现逻辑、UI 流程与落盘，不代表真机 Wi-Fi 性能。原始日志见 `doc/validation/logs/`，截图见 `doc/validation/screenshots/`。

### 4.1 干净安装 → 自动发现 → 配对（直读 mock，GUID 新生成 `1f3a987e…`）

1. `adb install -r`、`pm clear com.nikonst.app`、移除旧图库文件；mock 以 `--reset-pairing --throttle-bps 4000000 --fail-first-range-after 2500000 --verbose` 启动。
2. 启动 App 后 5 秒内自动完成：扫描 `eth0 · 10.0.2.0/24` → 发现 `10.0.2.2:15740` → TCP 连接 → 弹出「输入相机配对码」对话框（截图 01）。
3. 输入 `4821` 后点「确认配对」。mock 日志（`mock-direct-e2e.log`）：

```text
[20:37:44] InitCommand from 'NikonST-sdkgphone16k' guid=1f3a987e2816… -> conn=101 paired=False
[20:37:44] Event channel established conn=101
[20:37:44]   op OpenSession tx=0 params=['0x6f5c4c41'] conn=101
[20:37:45]   op NikonHostPrepare tx=1 params=[] conn=101
[20:37:45]   pairing code requested; camera shows: 4821
[20:38:03]   pairing confirmed for GUID 1f3a987e2816…; camera now remembers this host
[20:38:03] InitCommand from 'NikonST-sdkgphone16k' guid=1f3a987e2816… -> conn=102 paired=True
[20:38:03]   op NikonGetObjectsMetaData tx=8 params=['0x10001', '0x0', '0x0'] conn=102
```

结果：0x952B 在 OpenSession 后第一笔发送；0x935A 后 mock 发事件 0x4008 并置 paired；App 以同一 GUID 自动重连；`0x9434` 一次取回全卡元数据；App 自动切到相机相册并显示「Z 8 (Mock) · 尼康直读 · 0x9431 · 6 个文件 · 19.7 MB」（截图 02）。随后打开大图预览（截图 03，1000 px 机身生成预览）。

### 4.2 勾选批量下载 + 注入断线续传

选择 `DSC_1001.JPG`（473 KB）、`DSC_1004.NEF`（12.0 MB）、`DSC_1006.JPG`（5.9 MB，含尾部填充的大 JPEG），共 18.4 MB（截图 04）。点击「下载 (3)」后 mock 在 NEF 首个 8 MB 读请求发出 2,500,000 字节后强制关闭命令与事件 socket：

```text
[20:38:19]   op NikonGetPartialObjectEx tx=60 params=['0x290003e9', '0x0', '0x0', '0x76406', '0x0'] conn=102
[20:38:19]   op NikonGetPartialObjectEx tx=61 params=['0x90003ec', '0x0', '0x0', '0x800000', '0x0'] conn=102
[20:38:19] !! injecting link drop after 2500000 bytes of a 8388608 byte payload (conn=102)
[20:38:19] !! dropping sockets conn=102 after 2500000 bytes
[20:38:19] InitCommand from 'NikonST-sdkgphone16k' guid=1f3a987e2816… -> conn=103 paired=True
[20:38:19]   op NikonGetPartialObjectEx tx=2 params=['0x90003ec', '0x2625a0', '0x0', '0x800000', '0x0'] conn=103
[20:38:21]   op NikonGetPartialObjectEx tx=3 params=['0x90003ec', '0xa625a0', '0x0', '0x1a1d20', '0x0'] conn=103
[20:38:22]   op NikonGetPartialObjectEx tx=4 params=['0x290003ee', '0x0', '0x0', '0x5e9ac0', '0x0'] conn=103
```

- 续传偏移 `0x2625a0 = 2,500,000`，与注入字节数完全一致；NEF 尾部 `0xa625a0..` 剩余 `0x1a1d20` 字节；随后下载 `DSC_1006.JPG` 单次 5.9 MB 请求。
- 期间 UI：0.45 s 截图显示速度 5.8 MB/s、NEF 15%（截图 05）；2.5 s 左右显示 NEF 60%、3.8 MB/s（截图 06）；约 5 秒后显示「全部完成 · 已完成 3/3 项 · 18.4 MB / 18.4 MB」（截图 07）。重连耗时不足 1 秒，未在截图中捕捉到 RETRYING 文案，但日志证明重连与续传发生。
- `content query --uri content://media/external_primary/images/media` 结果：

```text
Row: 0 _id=24, _display_name=DSC_1001.JPG, relative_path=Pictures/NikonST/, _size=484358
Row: 1 _id=25, _display_name=DSC_1004.NEF, relative_path=Pictures/NikonST/, _size=12600000
Row: 2 _id=26, _display_name=DSC_1006.JPG, relative_path=Pictures/NikonST/, _size=6200000
```

`files/pending` 在完成后为空；三个文件大小与相机侧一致。

### 4.3 本地图库与 NEF 预览

- 「本地」页显示 3 个文件 18.4 MB（截图 08），中间 NEF 缩略图由从本地 NEF 文件头解析的内嵌 JPEG 生成（初版为占位图，随后新增 RAW 兜底并复测）。
- 打开本地 NEF 查看器显示内嵌预览、12.0 MB、RAW 信息（截图 09；在加入 `RAW 原片` 标签前拍摄，截图显示“照片”）。

### 4.4 其他界面/路径验证

- 已连接页（截图 10）、设置 ModalBottomSheet（截图 11，GUID/缓存 730 KB/重置确认入口）、手动 IP 对话框（截图 12）。
- 手动 IP：断开后重新打开对话框（预填上次 `10.0.2.2`）→ 连接 → mock `conn=104 paired=True`，自动进入相册。
- 自动重连（第一轮验证）：杀掉并重启 mock（保留配对状态文件、开启断线注入），日志显示 App 以同 GUID 重新握手（`logs/mock-auto-reconnect-first-run.log`：20:34:40 新 mock 启动即有 `InitCommand paired=True`；20:35:06 旧连接关闭后同秒重连；另一次 20:35:29→20:35:35 间隔约 6 秒，未单独归因，自动重连耗时未作严格计时）。更强证据见 §4.2 的传输中断注入（200 ms 内重连，偏移续传）。
- 深色主题：`cmd uimode night yes` 后 Activity 重建，传输页暗色渲染正常（截图 14）。
- 系统返回键：查看器按返回 → 回到本地网格；再按返回 → 进入「连接」页且 Activity 仍在前台（`topResumedActivity=com.nikonst.app/.MainActivity`）。

### 4.5 标准 PTP 模式实机流（mock）

- 停止直读 mock，启动 `--mode standard --pairing off --throttle-bps 6000000`；强制停止并重启 App → 自动扫描并连接（已配对 GUID 被 mock 接受；`mock-standard-e2e.log`）：

```text
[20:40:22] InitCommand from 'NikonST-sdkgphone16k' guid=1f3a987e2816… -> conn=101 paired=True
[20:40:22]   op GetDeviceInfo tx=1 params=[] conn=101
[20:40:22]   op GetObjectHandles tx=3 params=['0x10001', '0x0', '0x0'] conn=101
[20:40:22]   op GetObjectPropList tx=4 params=['0xffffffff', '0x0', '0xffffffff', '0x0', '0x0'] conn=101
[20:40:22]   op GetObjectHandles tx=5 params=['0x10001', '0x0', '0x11004000'] conn=101
[20:40:41]   op GetPartialObject tx=6 params=['0x290003ed', '0x0', '0xac7d8'] conn=101
```

- App 顶部显示「标准 PTP 对象模式 · 6 个文件 · 19.7 MB」，已下载的 3 项带勾角标（截图 13）。
- 选择未下载的 `DSC_1005.JPG` 下载：走 `0x101B GetPartialObject`（706,520 字节），落盘 `DSC_1005.JPG`（MediaStore 第 4 行），UI 显示「全部完成 1/1 · 690 KB / 690 KB」。

### 4.6 独立审阅修复后的回归（最终代码，2026-12-21 20:58–20:59）

- **直读重连续传复测**（最终代码 + `logs/final-direct-e2e.log`）：手动删除本地 4 个旧媒体行后，App 自动连接直读 mock，勾选同一 3 文件开始下载。20:58:31 mock 在首个 8 MB 读请求发送 2,500,000 字节后注入断线；20:58:32 App 以同 GUID 重连（`conn=102`）并从 `0x2625a0` 续传，随后完成 NEF 尾部与 `DSC_1006.JPG`（`0x5e9ac0`）。最终 UI 显示「全部完成 · 已完成 3 / 3 项 · 18.4 MB / 18.4 MB」；`MediaStore` 新增 3 行（`_id=28/29/30`，`Pictures/NikonST/`，大小 484,358 / 12,600,000 / 6,200,000）；`files/pending` 为空。
- **手动断开不自动重连**：在标准 mock 上连接后，记录 mock 日志 `InitCommand` 次数=4；在「连接」页点「断开」，等待 5 秒后次数仍为 4，界面停留在「连接相机」页（显示「搜索相机」「发现相机」卡片），未自动扫描/连接。随后显式点「搜索相机」恢复连接。
- **已下载去重**：标准模式下筛选 RAW → 全选（`DSC_1004.NEF` 已下载）→ 点「下载 (1)」：mock 数据操作计数保持 1→1，界面未跳转传输页，Snackbar 显示「所选照片均已下载，无需重复下载」。
- **最终 APK 冒烟**（`logs/final-apk-smoke.txt`）：安装最终哈希 APK、强制停止后启动 → 自动连接直读 mock，界面文本含 `Z 8 (Mock)`、`尼康直读 · 0x9431 · 6 个文件 · 19.7 MB`、`全部 6`；`topResumedActivity` 为 `.MainActivity`；最近 300 行 logcat 中 `FATAL EXCEPTION` 次数为 0。
- 说明：截图 01–14 与 `mock-direct-e2e.log` / `mock-standard-e2e.log` 仍来自 20:37 构建；修复后界面文案/行为差异已在文中注明，核心流程由本节复测补齐。

## 5. L3 过程中发现并修复的问题

| 问题 | 现象/证据 | 根因 | 修复 | 复测 |
|---|---|---|---|---|
| MediaStore Files 集合拒写 `Pictures/` | 首轮下载 3 个文件在“保存到系统图库”失败：`Primary directory Pictures not allowed for content://media/external_primary/file…`；`.part` 完整保留 | Android 16/17 对通用 Files 集合不允许 `Pictures/NikonST/` 相对路径直接插入图片 | 按 MIME 改插 `MediaStore.Images.Media` / `MediaStore.Video.Media`（ADR-006） | 重试后 3 项全部发布成功；干净 E2E 再次验证（§4.2） |
| 本地 NEF 缩略图/预览为占位 | 本地网格 NEF 显示占位图标 | 系统不解析 NEF/Mock TIFF | `loadThumbnail` 失败时用 `DirectPreviewParser` 从文件头提取内嵌 JPEG 解码 | 重装后本地 NEF 网格与查看器均显示山景预览（§4.3） |
| 已完成任务 NEF 缩略图为占位 | 传输页 NEF 行显示占位图 | 只取本地缩略图、未回退相机缓存 | 已完成项回退 `cameraThumb` | 截图 07 正常 |
| 配对手动输入对话框坐标误点 | 自动化首轮点空导致对话框被点外关闭 | 测试脚本坐标估算错误，非应用缺陷 | 用 uiautomator bounds 精确点击 | 手动 IP 连接成功（conn 104） |
| 系统返回键直接退出 | 查看器/其他页签按返回退出 Activity | 未加返回拦截 | 根界面加 `BackHandler`（查看器→关闭；选择→清除；其他页签→连接） | 模拟器验证（§4.4） |
| Lint `CoarseFineLocation` 错误 | `lintDebug` 报 FINE 定位权限缺少 COARSE | 清单保留了未使用的 `ACCESS_FINE_LOCATION` | 移除该权限（App 不使用定位） | `lintDebug --rerun-tasks` 通过（0 errors） |

**独立审阅发现并修复（详见 `doc/validation/independent-review.md`）**

| 问题 | 修复 | 验证 |
|---|---|---|
| `.part` 临时文件未含相机 key/大小，跨相机复用句柄可能误续传 | 文件名改为 `<cameraKey>_<handle>_<size>_<name>.part`；启动清理 >14 天残留 | 引擎编译/单测通过；最终直读 E2E 落盘正常 |
| 重连期间新 transport 掉线会被 `handleLinkLost` 取消自身 job，卡在 `Reconnecting` | 重连中的 transport 仅在 `finishConnected` 才发布为 `activeTransport`；`handleLinkLost` 不再取消运行中的重连；重连循环自行处理异常重试 | 代码审阅 + 全套测试 + 最终 E2E 重连续传 |
| `disconnect()` 与在途连接/重连竞态，断开后可能被改回 `Connected` | `manualDisconnect` 不再在 `finishConnected` 清零；所有挂起点后检查并静默中止；`disconnect()/cancelPairing()` 非阻塞（IO 线程关 socket） | 手动断开 5 秒回归（§4.6） |
| 手动断开后切回「连接」页会触发自动扫描/重连 | 移除 `switchTab` 中的自动扫描；需显式点搜索/发现卡片 | 手动断开 5 秒回归（§4.6） |
| 已下载文件在清空任务或重启后可被重复入队 | 批量/单张下载前按 `isDownloaded` 过滤并提示跳过 | RAW 全选去重回归（§4.6） |
| `findMainJpegEnd` 对独立 EOI 返回 `p-2` 少 1 字节；MPF 缺测试 | 修正为 `p-1`；新增 MPF Entry 表与独立 EOI 单测（MPF 基准实测正确） | PtpDatasetsTest 13/13（31/31） |
| 失败卡提示「重新配对」但无该按钮；配对确认中不可取消 | 失败卡新增「重新配对」；配对确认对话框新增「取消配对」，以 `pairingPrompt` 身份校验 + `manualDisconnect` 中止 | 编译/单测；未在模拟器逐步点击该按钮 |
| 取消与任务启动/发布竞态、配对重连无限等待、设置文案、未知模式文案、缓存清理后缩略图不重载 | 取消检查前移并覆盖发布前；重连按总预算截断（30/20/25 秒）；修正文案；缓存清理引入 `thumbEpoch` 触发重载 | 单测/编译；缓存清理按钮未在模拟器点击验证 |

## 6. 未验证 / 限制（不得越级声称）

- **L4 未做**：未连接任何真实尼康相机；未在真实 Android 手机 5 GHz 热点上测试；真实吞吐、配对码实际形态、AP 接口可见性/源地址绑定、相机重启 Wi-Fi 时长、真实 NEF 文件头差异均待真机确认（见 `parked.md` P1/P4/P5、`assumptions.md`）。
- 性能数字（3.8–5.8 MB/s、约 5 秒完成 18.4 MB）来自 mock 限速与模拟器回环，只证明实现逻辑与恢复机制，不代表真机速度。
- 本地图库拍摄时间在模拟器上回退为发布时间（P6）。
- 仅亮/暗两套浅色与深色截图各若干；未做不同字体缩放/横屏/平板布局专项测试（竖屏手机布局）。
- 本地查看器的「打开（系统应用）」「分享（系统分享面板）」「删除确认对话框」按钮存在且布局已截图，但未在模拟器逐一实际点击验证其外部跳转/系统面板行为。
- 审阅修复中的失败卡「重新配对」、配对确认中「取消配对」、清理缓存后的缩略图重载、`.part` 跨相机隔离等路径由代码/单测/编译覆盖，未逐项在模拟器点击复测；真机行为仍属 L4 缺口。
- Lint 已执行（0 errors / 14 warnings）；**release 签名构建未执行**，APK 为 debug 构建。
