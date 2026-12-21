# NikonST

> 为「相机开启 Wi‑Fi 连接（显示 SSID/密码）→ 手机连接相机 Wi‑Fi → 打开 App 预览相机照片 → 勾选下载原图」重做的尼康无线快传 Android App。原生 Kotlin + Jetpack Compose，Material 3 设计，PTP/IP 直连，无云端、无登录、无第三方 SDK。

![连接引导](doc/validation/screenshots/01-connect-guide.png)

## 功能亮点

- **相机 Wi‑Fi 直连（主路径）**：相机进入「连接至智能设备 → Wi‑Fi 连接 → 建立 Wi‑Fi 连接」并显示 SSID/密码；手机在系统 WLAN 设置中连接该相机 Wi‑Fi 后打开 NikonST，App 直接向相机 Wi‑Fi 网关（常见 `192.168.1.1:15740`）发起真实 PTP/IP 握手（**不再先做 TCP 扫描探测**，避免占用尼康机身唯一的 PTP/IP 客户端槽位；命令/事件 socket 优先由相机 Wi‑Fi `Network.getSocketFactory()` 创建，避免无互联网时误走蜂窝），仅网关无 PTP 服务时回退 mDNS `_ptp._tcp.` / `_nikon._tcp.` 与绑定源地址的子网扫描，并支持手动 IP 兜底。相机 AP 模式下走**标准 PTP 对象模式**，无需主机配对即可浏览下载。
- **兼容「连接到计算机 / 连接到 PC」STA 模式**：手机热点或同一局域网下，支持尼康直读指令（`0x9434` 一次全卡大小/拍摄时间、`0x9421`、`0x9431` 分段下载、`0x9530` 机身预览）以及主机配对（`0x952B`/`0x935A`，兼容 4 位数字配对码与相机端确认两种形态；GUID 持久化）。
- **传输快**：单事务流式写盘；初始 8 MB 分段（标准模式 `0x101B` 与直读 `0x9431` 相同）；元数据尽量 1 次往返（`0x9805` 批量属性 / `0x9434`）；传输期间缩略图/预览加载让路，不抢相机单命令通道。
- **传输稳**：分块失败自动降级 8→4→2→1→0.5 MB；相机忙退避；链路异常保留已写字节、自动重连（同 GUID）并从 `.part` 当前偏移续传（标准模式 `0x101B` → `0x9431` → `0x1009` 回退）；协议错乱回滚本块再试；取消/失败可续传重试；传输期间屏幕常亮；`.part` 文件名含相机 key + 句柄 + 大小，避免跨相机误续传。
- **预览与相册**：3 列日期分组网格（全部/照片/RAW/视频筛选、已下载角标、多选/全选）；全屏查看器支持双指缩放与左右切换；NEF/JPEG 优先用内嵌 JPEG 预览（IFD1 / MakerNote PreviewIFD / MPF），标准模式用 `0x90C4` 大缩略图/`0x100A`，本地 NEF 也有内嵌预览兜底。
- **MD3 界面**：亮/暗双主题、单一暖金强调色、系统字体；连接 / 相机 / 传输 / 本地 四个页签 + 全屏查看器 + 配对/手动 IP 对话框 + 设置 ModalBottomSheet + 系统返回键语义。
- **本地图库**：下载完成自动保存到系统图库 `Pictures/NikonST/`，应用内按日期浏览、查看、用系统应用打开、分享、删除。

| 相机相册（标准 PTP） | 查看器 | 传输中 | 本地（NEF 预览） |
|---|---|---|---|
| ![相册](doc/validation/screenshots/02-camera-gallery.png) | ![查看器](doc/validation/screenshots/03-camera-viewer.png) | ![传输](doc/validation/screenshots/05-transfer-progress.png) | ![本地](doc/validation/screenshots/09-local-nef-viewer.png) |

更多截图见 [`doc/validation/screenshots/`](doc/validation/screenshots/)（含兼容 STA 路径的 4 位配对码弹窗与直读进度截图）。

## 构建与安装

环境：JDK 17、Android SDK Platform 36（36.1）、Gradle 9.4.1（wrapper 已包含；首次会使用/下载对应发行版）。minSdk 29（Android 10），target/compileSdk 36。

```bash
./gradlew :app:assembleDebug
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

运行单元/集成测试（35 项，纯 JVM，无需模拟器）：

```bash
./gradlew :app:testDebugUnitTest
```

> Debug APK 约 60 MB（含 material-icons-extended）。Release 未配置签名/混淆。

## 使用步骤（相机 Wi‑Fi 主流程）

1. **相机开启 Wi‑Fi 连接**：相机菜单 → **连接至智能设备** → **Wi‑Fi 连接** → **建立 Wi‑Fi 连接**（与智能设备建立 Wi‑Fi 连接）。相机屏幕会显示 SSID 与密码。
2. **手机连接相机 Wi‑Fi**：打开手机 设置 → WLAN/Wi‑Fi，选择相机显示的 SSID 并输入密码。若系统提示「无互联网连接 / 无法访问互联网」，请选择**保持连接**，不要切回移动数据（App 的探测与 PTP/IP socket 会绑定 Wi‑Fi 源地址，但系统自动切换仍可能影响连接）。
3. **打开 NikonST**：App 自动发现并连接相机（相机 AP 常见 `192.168.1.1:15740`）。若未自动发现，点「搜索相机」或「手动输入相机 IP」（默认预填 `192.168.1.1`）。
4. **预览与下载**：点缩略图看大图（可缩放、左右切换）；点右上角圆圈或长按多选，或点「全选」；底部「下载 (N)」进入传输页查看速度/进度/续传；完成后在「本地」查看、分享或打开。
5. 传输期间保持手机连接相机 Wi‑Fi、相机开机；相机 Wi‑Fi 通常无互联网，属于正常现象。

> **兼容流程（手机热点 / 局域网 + 相机「连接到计算机 / 连接到 PC」STA 或「连接至智能设备」STA）**：按原方式让相机加入同一网络后点「搜索相机」；若弹出 4 位配对码，输入相机屏幕显示的验证码（相机未要求配对时不会弹窗）。该路径支持直读 opcode 与主机配对，详见协议说明与验证报告。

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

App 会自动发现 `10.0.2.2:15740`（列表优先：直接走标准 PTP 列表，无配对弹窗、不发送 `0x952B`）；勾选 `DSC_1001.JPG` / `DSC_1004.NEF` / `DSC_1006.JPG` 下载，可观察断线后从 `0x2625a0` 续传并全部完成。排查真机连接可在电脑执行 `adb logcat -s NikonSt:I` 查看扫描/握手/协议阶段日志。

兼容路径模拟（直读 + 4 位配对码 4821）：

```bash
python3 tools/mock_camera/mock_camera.py --mode direct --pairing digits --code 4821 --reset-pairing --throttle-bps 4000000 --verbose
```

详见 [`tools/mock_camera/README.md`](tools/mock_camera/README.md)。

## 项目结构

```text
app/src/main/java/com/nikonst/app/
├── protocol/       纯 JVM PTP/IP：帧与事务、数据集解析、直读/标准媒体操作、内嵌 JPEG 解析
├── transfer/       队列/分块降级/续传/重连/速度统计（纯 Kotlin，可单测）
├── connection/     会话编排：连接、GUID 配对（两种形态）、断线重连、TransferCamera
├── discovery/      WifiNetworks（相机 AP 网关直连候选 + Wi‑Fi Network SocketFactory 绑定）+ 子网扫描回退 + NsdManager mDNS
├── data/           SharedPreferences、MediaStore 发布/查询、缩略图缓存
├── ui/             MD3 主题、连接/相机/传输/本地/查看器/弹窗/设置
├── MainViewModel.kt / AppContainer.kt / NikonStApp.kt / MainActivity.kt
app/src/test/java/com/nikonst/app/
├── protocol/       数据集与解析测试、进程内 Mock 相机集成测试、MockNikonCamera.kt
├── transfer/       传输引擎故障注入测试
└── discovery/      SubnetMath 测试
tools/mock_camera/  独立 Python 模拟相机（默认相机 AP 风格）、媒体准备脚本与样本
doc/                需求分析、设计、ADR/证据/假设/挂起项、验证报告、审阅与截图日志
```

## 协议与兼容性要点（实现依据）

- PTP/IP（CIPA DC-X005 / ISO 15740）：8 字节小端帧头，类型 1–14；命令 + 事件双 TCP；OpenSession 事务号 0；事件通道 Probe/Ping(13)↔Pong(14) 心跳。
- **主路径（相机 Wi‑Fi AP / 智能设备 STA 标准对象模式）**：`0x1004` 存储卡 → `0x1007` 句柄 → `0x9805` 批量属性（缺项 `0x1008` + 目录递归）→ `0x90C4`/`0x100A` 缩略图 → `0x101B` 分段（失败 `0x9431`→`0x1009`）→ 发布到 `Pictures/NikonST/`。**列表优先**：首次连接直接 `GetDeviceInfo` + 列表，不发送 `0x952B`；只有列表被拒或返回空的未知模式时，才重开全新会话把 `0x952B` 作为第一笔探测主机配对（相机 AP 通常无需配对）。**连接时序（ADR-012）**：相机 AP 直接向网关发起 `InitCommandRequest`（不做裸 TCP 扫描探测，避免占用尼康唯一的 PTP/IP 客户端槽位）；socket 优先由相机 Wi‑Fi `Network.getSocketFactory()` 创建；`InitCommandAck` 后固定等 650 ms 再建事件通道，`InitEventAck` 后立即 Probe 并最多等 1.5 s Pong，随后事件通道无限阻塞读。
- **兼容路径（尼康「连接到计算机 / 连接到 PC」STA 直读）**：需要配对时在新会话 OpenSession 后第一笔发 `0x952B`；`0x935A(0x2001)`；事件 `0x4008`；不发送 CloseSession 直接断开并用同一 GUID 重连；数字/文本两种响应均支持（ADR-008/ADR-011）。直读模式下 `0x1008/0x100A/0x101B/0x9805` 被固件锁成 `0x200F`，改用 `0x9434` 元数据、`0x9421` 大小、`0x9431` 分段读、`0x9530` 生成预览；占位文件名 `DSC_<handle 低16位>.<ext>`。
- 落盘：`.part` 临时文件（`<cameraKey>_<handle>_<size>_<name>.part`）+ 发布到 `MediaStore.Images/Video`（`Pictures/NikonST/`）。Android 16/17 上向通用 `MediaStore.Files` 写入 `Pictures/` 会被拒，已由实测修正（ADR-006）。
- 依据来源：gphoto/libgphoto2 issue #1314 / #1135、N-link（MIT）协议文档与实机经验、ZENCHE PTP/IP 文档、mmattes/ptpip、CIPA DC-X005 摘要、SnapBridge 官方功能说明与 ZRelay 社区实践。详见 [`doc/registers/evidence.md`](doc/registers/evidence.md)。

## 验证与边界（务必阅读）

- **已验证（L2/L3）**：Debug 构建与 lint（0 errors / 14 warnings / 1 hint）；**35 项 JVM 测试全绿**；Android 模拟器 + 模拟相机：
  - **主路径（相机 AP 风格：标准 PTP、列表优先、无需配对）**：空态引导 → 点搜索自动发现 `10.0.2.2:15740` → 直接 `GetDeviceInfo`/`0x9805` 列表 6 文件 19.7 MB（不发送 `0x952B`，`pairingProbe=false`，事件通道 `initPong=true`）→ 预览 → 多选 3 文件 18.4 MB → 注入 2.5 MB 断线 → 自动重连并从 `0x2625a0` 续传 → 全部完成落盘 `Pictures/NikonST/` → 本地图库/NEF 预览；手动断开不自动重连、已下载去重、手动 IP 对话框、设置、深色主题、返回键均验证（`logs/mock-ap-e2e.log`、`logs/final-apk-smoke-adr012.txt`）。
  - **兼容路径（STA 直读 + 配对码）**：列表被拒（0x200F）→ 重开会话 → `0x952B` → 4 位配对码 4821 → `0x935A` → `0x4008` → 同 GUID 重连 → 直读 `0x9434/0x9431/0x9530` → 注入断线续传（`logs/mock-direct-e2e.log`、`logs/final-direct-e2e.log`、截图 `compat-sta-pairing-dialog.png` 等）。
  - 详见 [`doc/validation/validation-report.md`](doc/validation/validation-report.md) 与 [`doc/validation/independent-review.md`](doc/validation/independent-review.md)。
- **未验证（L4，挂起）**：**尚无在真实尼康相机上完成握手/列目录/下载的 L4 记录**。真机（Xiaomi 14 Pro）仅有：到 Mac mock 的发现/握手/OpenSession 部分验证（`doc/validation/validation-report.md` §4.7），以及连接真实 Z6II 相机 AP `NIKON_Z_6_2_95782` 时「TCP 已连但 5 秒无 `InitCommandAck`、相机随后退出 Wi‑Fi」的失败现象（§4.8、`logs/real-z6ii-ap-failure-2212.txt`）。ADR-012 已修复最可能原因（裸 TCP 扫描探测占用相机唯一 PTP/IP 客户端槽位 + 未绑定 Wi‑Fi Network），新 APK（22:27，`d2198d7b…`）已安装到真机，待按 [`doc/validation/real-camera-checklist.md`](doc/validation/real-camera-checklist.md) 复测。相机实际显示的 SSID/密码与网关 IP、Android 各厂商 ROM 在「无互联网 Wi‑Fi」下的路由/自动切移动数据行为、相机 AP 对 `0x952B` 的实际响应、真实 NEF 结构、真实固件分块限制与吞吐（目标 ≥10 MB/s 只是建议目标）均需真机实测；模拟器里的 3.8–5.8 MB/s 来自 mock 限速，不代表真机性能。
- 非目标（v1）：蓝牙 BLE、自动 2MP 回传、遥控拍摄/实时取景、相机设置/时钟/GPS、云上传、多相机管理、iOS/桌面端。
- 后台/息屏：v1 仅前台传输（传输时保持屏幕常亮）；切后台可能被系统冻结，重试可续传。未实现 ForegroundService。
- 其他挂起项：本地图库拍摄时间可能回退为发布时间；直读文件名占位规则；相机 AP 模式无互联网时系统自动切网需用户配合保持连接。见 [`doc/registers/parked.md`](doc/registers/parked.md)。

## 文档索引

- 产品/协议分析：[`doc/context/snapbridge-analysis.md`](doc/context/snapbridge-analysis.md)
- 项目章程：[`doc/context/charter.md`](doc/context/charter.md) · 需求基线：[`doc/context/requirements.md`](doc/context/requirements.md)
- 设计文档：[`doc/plan/design.md`](doc/plan/design.md)
- 决策/证据/假设/挂起：[`doc/registers/`](doc/registers/)
- 验证报告与独立审阅：[`doc/validation/validation-report.md`](doc/validation/validation-report.md) · [`doc/validation/independent-review.md`](doc/validation/independent-review.md) · 真机验收清单：[`doc/validation/real-camera-checklist.md`](doc/validation/real-camera-checklist.md)

## 致谢与声明

- 协议事实与实机经验参考了 gphoto/libgphoto2 社区、[N-link](https://github.com/cloud804d/fork_Wan-1230_N-link)（MIT）、[ZENCHE](https://github.com/Tauber01/ZENCHE)、[mmattes/ptpip](https://github.com/mmattes/ptpip) 等公开资料；本项目代码为独立实现。
- 模拟相机示例照片来自 Unsplash，署名与来源见 [`tools/mock_camera/media_src/SOURCES.md`](tools/mock_camera/media_src/SOURCES.md)。
- 本项目为独立第三方工具，与尼康公司无关；SnapBridge 是尼康公司的商标。使用相机连接模式时请遵守当地法规与设备保修条款。
