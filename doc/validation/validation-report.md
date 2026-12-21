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
| 应用 | `com.nikonst.app` 1.0.0 debug，`app/build/outputs/apk/debug/app-debug.apk`（约 61 MB；最终 SHA-256 `0a7f495da68c87a74b7f2a0b58627c7e719fa1c7883b0341b05d17d0bde7442f`，2026-12-21 20:52 构建）。截图/日志采集自 20:37 构建；之后仅加入 BackHandler、RAW 标签/提示、移除未使用定位权限与文档，并重新安装冒烟启动/复测返回键 |

## 2. 构建（L2）

```text
$ ./gradlew :app:assembleDebug
BUILD SUCCESSFUL
$ ls -lh app/build/outputs/apk/debug/app-debug.apk
61M
```

说明：最终代码通过 `./gradlew :app:testDebugUnitTest :app:assembleDebug`（30/30 测试通过、APK 构建成功）。20:37 构建之后仅加入 BackHandler、RAW 标签/提示、移除未使用的 `ACCESS_FINE_LOCATION` 权限与文档；协议/传输核心未变。返回键在加入 BackHandler 后的构建上复测（§4.4），最终 APK 已重新安装并冒烟启动（无崩溃）。

Lint：`./gradlew :app:lintDebug --rerun-tasks` 通过（0 errors / 16 warnings）。首次 lint 报 `CoarseFineLocation`（清单声明了 FINE 但无 COARSE）；代码未使用定位权限，已直接移除 `ACCESS_FINE_LOCATION`（无需旧版权限，NSD/组播与定位无关），重跑通过。

## 3. JVM 测试（L3）

命令：`./gradlew :app:testDebugUnitTest`；结果 XML 位于 `app/build/test-results/testDebugUnitTest/`。

| 测试类 | 数量 | 覆盖点 | 结果 |
|---|---|---|---|
| `protocol.PtpDatasetsTest` | 12 | PTP 字符串、DeviceInfo、ObjectInfo 固定字段偏移、0x9805 带/不带 count 前缀与截断回退、配对数字/文本解析、0x9434 元数据、PTP 日期、媒体类别/占位名、嵌入预览（EXIF IFD1、NEF MakerNote PreviewIFD 超出头部、封闭 JPEG 段选择）、JPEG 截取 | 通过 |
| `protocol.ProtocolIntegrationTest` | 7 | 进程内 `MockNikonCamera`：标准模式 0x9805 批量 + 0x90C4/0x100A + 0x1009 流式 + 0x101B；无批量回退 0x1008 + 目录递归；直读模式锁标准命令 → 0x9434/0x9421/0x9431/0x9530 与 NEF 嵌入预览；数字配对 + 0x4008 + 同 GUID 重连 + 异 GUID `InitFail(1)`；文本配对；无配对入口；事件等待 | 通过 |
| `transfer.TransferEngineTest` | 6 | 直读 2 MB 上限拒绝 → 8→4→2 MB 降级完成（请求序列 `[6000000, 4MiB, 2MiB, 2MiB, 1805696]`）；直读 1.2 MB 处断链 → 重连续传完成；标准 0x101B；0x101B 被拒切 0x9431；全不支持回退 0x1009 整文件；已完成任务不重复入队 | 通过 |
| `discovery.SubnetMathTest` | 5 | IPv4 解析/格式化、/24 与 /28 候选主机、/16 截断、源地址匹配优先级、接口排序 | 通过 |
| **合计** | **30** | — | **30/30 通过** |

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
- 自动重连（第一轮验证）：杀掉并重启 mock（保留配对状态文件、开启断线注入），App 在 ~0 秒内以同 GUID 自动重连并恢复相册；日志见 `logs/mock-auto-reconnect-first-run.log` 与第二轮 `conn=102/103`。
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

## 5. L3 过程中发现并修复的问题

| 问题 | 现象/证据 | 根因 | 修复 | 复测 |
|---|---|---|---|---|
| MediaStore Files 集合拒写 `Pictures/` | 首轮下载 3 个文件在“保存到系统图库”失败：`Primary directory Pictures not allowed for content://media/external_primary/file…`；`.part` 完整保留 | Android 16/17 对通用 Files 集合不允许 `Pictures/NikonST/` 相对路径直接插入图片 | 按 MIME 改插 `MediaStore.Images.Media` / `MediaStore.Video.Media`（ADR-006） | 重试后 3 项全部发布成功；干净 E2E 再次验证（§4.2） |
| 本地 NEF 缩略图/预览为占位 | 本地网格 NEF 显示占位图标 | 系统不解析 NEF/Mock TIFF | `loadThumbnail` 失败时用 `DirectPreviewParser` 从文件头提取内嵌 JPEG 解码 | 重装后本地 NEF 网格与查看器均显示山景预览（§4.3） |
| 已完成任务 NEF 缩略图为占位 | 传输页 NEF 行显示占位图 | 只取本地缩略图、未回退相机缓存 | 已完成项回退 `cameraThumb` | 截图 07 正常 |
| 配对手动输入对话框坐标误点 | 自动化首轮点空导致对话框被点外关闭 | 测试脚本坐标估算错误，非应用缺陷 | 用 uiautomator bounds 精确点击 | 手动 IP 连接成功（conn 104） |
| 系统返回键直接退出 | 查看器/其他页签按返回退出 Activity | 未加返回拦截 | 根界面加 `BackHandler`（查看器→关闭；选择→清除；其他页签→连接） | 模拟器验证（§4.4） |
| Lint `CoarseFineLocation` 错误 | `lintDebug` 报 FINE 定位权限缺少 COARSE | 清单保留了未使用的 `ACCESS_FINE_LOCATION` | 移除该权限（App 不使用定位） | `lintDebug --rerun-tasks` 通过（0 errors） |

## 6. 未验证 / 限制（不得越级声称）

- **L4 未做**：未连接任何真实尼康相机；未在真实 Android 手机 5 GHz 热点上测试；真实吞吐、配对码实际形态、AP 接口可见性/源地址绑定、相机重启 Wi-Fi 时长、真实 NEF 文件头差异均待真机确认（见 `parked.md` P1/P4/P5、`assumptions.md`）。
- 性能数字（3.8–5.8 MB/s、约 5 秒完成 18.4 MB）来自 mock 限速与模拟器回环，只证明实现逻辑与恢复机制，不代表真机速度。
- 本地图库拍摄时间在模拟器上回退为发布时间（P6）。
- 仅亮/暗两套浅色与深色截图各若干；未做不同字体缩放/横屏/平板布局专项测试（竖屏手机布局）。
- 未执行正式 lint / release 签名构建；APK 为 debug 构建。
