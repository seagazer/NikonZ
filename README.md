# NikonST

> 为「手机开热点 → 相机连热点 → 预览相机照片 → 勾选下载原图」重做的尼康无线快传 Android App。原生 Kotlin + Jetpack Compose，Material 3 设计，PTP/IP 直连，无云端、无登录、无第三方 SDK。

![相机相册](doc/validation/screenshots/02-camera-gallery.png)

## 功能亮点

- **热点内直连**：自动枚举本机 IPv4 网段并绑定本地源地址扫描 TCP 15740（避开手机热点下默认路由走蜂窝的坑），同时尝试 mDNS `_ptp._tcp.` / `_nikon._tcp.`；支持手动输入相机 IP。
- **首次主机配对**：兼容两种尼康 `0x952B/0x935A` 形态——4 位数字配对码（本地校验后发送 `0x935A`、等待 `0x4008`、断开同 GUID 重连）与相机端确认（约 9 秒应用配置）；GUID 持久化，下次自动直连。
- **双协议路径**：
  - **尼康直读（PC/STA 模式）**：`0x9434` 一次取全卡大小/拍摄时间、`0x9421` 补大小、`0x9431` 64 位区间分段下载、`0x9530` 机身生成预览；NEF/JPEG 优先解析内嵌 JPEG 预览（EXIF IFD1 / MakerNote PreviewIFD / MPF / 封闭 JPEG 段）。
  - **标准 PTP 对象模式**：`0x9805` 批量属性 + `0x1008` 逐条兜底 + 目录递归；`0x90C4` 大缩略图 → `0x100A`；`0x101B` 分段，失败依次回退 `0x9431`、`0x1009` 整文件。
- **传输快**：单事务流式写盘；初始 8 MB 分段（标准模式 0x101B 同样 8 MB）；元数据尽量 1 次往返；传输期间缩略图/预览加载让路，不抢相机单命令通道。
- **传输稳**：分块失败自动降级 8→4→2→1→0.5 MB；相机忙退避；链路异常保留已写字节、自动重连（同 GUID）并从 `.part` 当前偏移续传；协议错乱回滚本块再试；手动取消/失败可续传重试；传输期间保持屏幕常亮。
- **MD3 界面**：亮/暗双主题、单一暖金强调色、系统字体；连接 / 相机 / 传输 / 本地 四个页签 + 全屏查看器（双指缩放、上一张/下一张）+ 配对/手动 IP 对话框 + 设置 ModalBottomSheet。
- **本地图库**：下载完成自动保存到系统图库 `Pictures/NikonST/`，应用内按日期浏览、查看、用系统应用打开、分享、删除；NEF 本地预览用内嵌 JPEG 兜底。

| 配对 | 查看器 | 传输中 | 本地（NEF 预览） |
|---|---|---|---|
| ![配对](doc/validation/screenshots/01-pairing-code.png) | ![查看器](doc/validation/screenshots/03-camera-viewer.png) | ![传输](doc/validation/screenshots/05-transfer-progress.png) | ![本地](doc/validation/screenshots/09-local-nef-viewer.png) |

更多截图见 [`doc/validation/screenshots/`](doc/validation/screenshots/)。

## 构建与安装

环境：JDK 17、Android SDK Platform 36（36.1）、Gradle 9.4.1（wrapper 已包含；首次会使用/下载对应发行版）。minSdk 29（Android 10），target/compileSdk 36。

```bash
./gradlew :app:assembleDebug
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

运行单元/集成测试（31 项，纯 JVM，无需模拟器）：

```bash
./gradlew :app:testDebugUnitTest
```

> Debug APK 约 61 MB（含 material-icons-extended）。Release 未配置签名/混淆。

## 使用步骤

### 连接真实相机（按你的热点流程）

1. **打开手机热点**：系统设置 → 个人热点。建议 5 GHz 频段，热点名称用英文/数字（如 `NIKONST`），密码尽量简单以便相机输入。
2. **相机加入热点**：相机进入 网络菜单 → **连接到计算机（连接到 PC）** → 创建/选择配置文件 → 搜索 Wi-Fi → 选择手机热点 → IP 地址选「自动获得」。部分机型菜单为「连接至智能设备 → Wi-Fi（STA 模式）」或名称略有差异。
3. **打开 NikonST**：会自动扫描热点网段并尝试连接；也可点「搜索相机」或「手动输入相机 IP」（IP 可在相机的网络信息页查看，常见 `192.168.43.x` / `192.168.137.x`）。
4. **首次配对**：按弹窗输入相机屏幕显示的 4 位配对码（或按提示在相机上确认）。配对成功后会自动重连并进入「相机」页。
5. **预览与下载**：点缩略图看大图（可缩放、左右切换）；点右上角圆圈或长按多选，或点「全选」；底部「下载 (N)」进入传输页查看速度/进度/续传；完成后在「本地」查看、分享或打开。

若相机提示已绑定其他设备：在相机上删除旧的主机/网络配置文件并重新创建，让相机重新加入热点后再试。

### 用模拟相机体验/验收（无需实体相机）

仓库自带协议级模拟尼康相机（直读 + 标准 + 配对 + 限速 + 断线注入）：

```bash
# 终端 A：直读模式 mock（配对码 4821）；限速 4 MB/s 并在首个大读 2.5 MB 处注入一次断线
python3 tools/mock_camera/mock_camera.py --reset-pairing --throttle-bps 4000000 --fail-first-range-after 2500000 --verbose

# 终端 B：启动模拟器并安装 App；模拟器内通过 10.0.2.2 访问主机
./gradlew :app:assembleDebug
adb install -r app/build/outputs/apk/debug/app-debug.apk
adb shell monkey -p com.nikonst.app -c android.intent.category.LAUNCHER 1
```

App 会自动发现 `10.0.2.2:15740`；输入配对码 **4821**；勾选 `DSC_1001.JPG` / `DSC_1004.NEF` / `DSC_1006.JPG` 下载，可观察断线后从 `0x2625a0` 续传并全部完成。详见 [`tools/mock_camera/README.md`](tools/mock_camera/README.md)。

## 项目结构

```text
app/src/main/java/com/nikonst/app/
├── protocol/       纯 JVM PTP/IP：帧与事务、数据集解析、直读/标准媒体操作、内嵌 JPEG 解析
├── transfer/       队列/分块降级/续传/重连/速度统计（纯 Kotlin，可单测）
├── connection/     会话编排：连接、GUID 配对（两种形态）、断线重连、TransferCamera
├── discovery/      热点/局域网子网扫描（绑定源地址）+ Nsdp mDNS
├── data/           SharedPreferences、MediaStore 发布/查询、缩略图缓存
├── ui/             MD3 主题、连接/相机/传输/本地/查看器/弹窗/设置
├── MainViewModel.kt / AppContainer.kt / NikonStApp.kt / MainActivity.kt
app/src/test/java/com/nikonst/app/
├── protocol/       数据集与解析测试、进程内 Mock 相机集成测试、MockNikonCamera.kt
├── transfer/       传输引擎故障注入测试
└── discovery/      SubnetMath 测试
tools/mock_camera/  独立 Python 模拟相机、媒体准备脚本与样本
doc/                需求分析、设计、ADR/证据/假设/挂起项、验证报告与截图日志
```

## 协议与兼容性要点（实现依据）

- PTP/IP（CIPA DC-X005 / ISO 15740）：8 字节小端帧头，类型 1–14；命令 + 事件双 TCP；OpenSession 事务号 0；事件通道 Probe/Ping(13)↔Pong(14) 心跳。
- 主机配对：OpenSession 后第一笔 `0x952B`；`0x935A(0x2001)`；事件 `0x4008`；不发送 CloseSession 直接断开并用同一 GUID 重连。数字/文本两种响应均支持（见 `doc/registers/decisions.md` ADR-008）。
- 直读模式（Z 机身「连接到计算机 / 连接到 PC」STA）：`0x9434` 元数据、`0x9421` 大小、`0x9431` 分段读、`0x9530` 生成预览；占位文件名 `DSC_<handle 低16位>.<ext>`。
- 标准模式：`0x9805` 批量属性、`0x1008`/`0x100A`/`0x90C4`、`0x101B`、`0x1009`。
- 落盘：`.part` 临时文件 + 发布到 `MediaStore.Images/Video`（`Pictures/NikonST/`）。Android 16/17 上向通用 `MediaStore.Files` 写入 `Pictures/` 会被拒，已由实测修正（ADR-006）。
- 依据来源：gphoto/libgphoto2 issue #1314 / #1135、N-link（MIT）协议文档与实机经验、ZENCHE PTP/IP 文档、mmattes/ptpip、CIPA DC-X005 摘要、SnapBridge 官方功能说明与 ZRelay 社区实践。详见 [`doc/registers/evidence.md`](doc/registers/evidence.md)。

## 验证与边界（务必阅读）

- **已验证（L2/L3）**：Debug 构建与 lint（0 errors）；31 项 JVM 测试全绿；Android 模拟器 + 模拟相机完成「自动发现 → 4 位码配对 → 直读相册/预览 → 多选下载 → 注入 2.5 MB 处断线自动重连续传 → 3 个文件 18.4 MB 全部落盘 → 本地图库/NEF 预览/分享入口」以及标准 PTP 模式列表与下载；亮/暗主题、设置、手动 IP、返回键等。详见 [`doc/validation/validation-report.md`](doc/validation/validation-report.md)。
- **未验证（L4，挂起）**：**没有在真实尼康相机、真实 5 GHz 手机热点或真实 Android 手机上运行过**。真实固件对直读指令/配对格式/文件名/AP 接口源地址绑定/重启 Wi-Fi 时长的差异、以及真实吞吐（目标 ≥10 MB/s 只是建议目标）均需真机实测；模拟器里的 3.8–5.8 MB/s 来自 mock 限速，不代表真机性能。
- 非目标（v1）：蓝牙 BLE、自动 2MP 回传、遥控拍摄/实时取景、相机设置/时钟/GPS、云上传、多相机管理、iOS/桌面端。
- 后台/息屏：v1 仅前台传输（传输时保持屏幕常亮）；切后台可能被系统冻结，重试可续传。未实现 ForegroundService。
- 其他挂起项：本地图库拍摄时间可能回退为发布时间；直读文件名占位规则；相机 AP 模式未专门引导。见 [`doc/registers/parked.md`](doc/registers/parked.md)。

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
