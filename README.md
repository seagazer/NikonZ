<p align="center">
  <img src="doc/readme/icon.png" width="104" alt="NikonZ 图标" />
</p>

<h1 align="center">NikonZ</h1>

<p align="center"><b>为尼康相机而生的 Android 无线 / 有线快传与遥控工具</b><br/>
原生 Kotlin · Jetpack Compose · Material 3 · PTP/IP 与 PTP/USB 直连 · 无云端、无登录、无第三方 SDK</p>

<p align="center">
  <img src="https://img.shields.io/badge/Platform-Android%2010%2B-D0A71C?style=flat-square&labelColor=070805" alt="Platform: Android 10+" />
  <img src="https://img.shields.io/badge/Kotlin-2.2.10-D0A71C?style=flat-square&labelColor=070805" alt="Kotlin 2.2.10" />
  <img src="https://img.shields.io/badge/UI-Jetpack%20Compose%20%C2%B7%20Material%203-D0A71C?style=flat-square&labelColor=070805" alt="Jetpack Compose · Material 3" />
  <img src="https://img.shields.io/badge/Version-1.0.0-D0A71C?style=flat-square&labelColor=070805" alt="Version 1.0.0" />
  <a href="LICENSE"><img src="https://img.shields.io/badge/License-Apache--2.0-D0A71C?style=flat-square&labelColor=070805" alt="License: Apache-2.0" /></a>
</p>

<p align="center"><a href="README.en.md">English</a> · <b>简体中文</b></p>

---

**NikonZ**（应用显示名：**Z**）是一个第三方开源的尼康相机照片快传 Android 应用，把导出照片这件事压缩成三步：**相机开启 Wi‑Fi（或插上 USB 数据线）→ 手机连接相机 → 在 App 里搜索、预览并下载原图**。照片只在手机与相机之间点对点传输，不经过云端。

除相机 Wi‑Fi 直传外，还支持 **USB 数据线直连（PTP/USB）**，以及 **遥控拍摄**——实时取景、触摸对焦、快门/录像与拍摄参数拨盘。**所有功能均已在尼康 Z6II 真机验证。**

## 界面截图

<table>
  <tr>
    <td align="center" width="25%"><img src="doc/readme/connect.png" width="210" alt="连接相机" /><br/><sub><b>连接相机</b><br/>Wi‑Fi 与 USB 引导</sub></td>
    <td align="center" width="25%"><img src="doc/readme/camera-gallery.png" width="210" alt="相机相册" /><br/><sub><b>相机相册</b><br/>3 列日期网格 · 多选</sub></td>
    <td align="center" width="25%"><img src="doc/readme/camera-viewer.png" width="210" alt="相机查看器" /><br/><sub><b>全屏查看器</b><br/>直方图 · EXIF 面板</sub></td>
    <td align="center" width="25%"><img src="doc/readme/transfer.png" width="210" alt="传输" /><br/><sub><b>传输队列</b><br/>续传 · 暂停/取消</sub></td>
  </tr>
  <tr>
    <td align="center" width="25%"><img src="doc/readme/remote.png" width="210" alt="遥控拍摄" /><br/><sub><b>遥控拍摄</b><br/>实时取景 · 触摸对焦</sub></td>
    <td align="center" width="25%"><img src="doc/readme/remote-dial.png" width="210" alt="拍摄参数拨盘" /><br/><sub><b>拍摄参数拨盘</b><br/>模式 · 快门 · 光圈 · ISO</sub></td>
    <td align="center" width="25%"><img src="doc/readme/local.png" width="210" alt="本地图库" /><br/><sub><b>本地图库</b><br/>时间线 · 3 列网格</sub></td>
    <td align="center" width="25%"><img src="doc/readme/local-viewer.png" width="210" alt="本地查看器" /><br/><sub><b>本地查看器</b><br/>原图解码 · 照片信息</sub></td>
  </tr>
  <tr>
    <td align="center" width="25%"><img src="doc/readme/settings.png" width="210" alt="设置" /><br/><sub><b>设置</b><br/>主题 · 存储 · 关于</sub></td>
    <td align="center" width="25%"><img src="doc/readme/dark-connect.png" width="210" alt="深色主题" /><br/><sub><b>深色主题</b><br/>跟随系统 · 浅色 · 深色</sub></td>
    <td align="center" width="25%"></td>
    <td align="center" width="25%"></td>
  </tr>
</table>

## 功能亮点

### 连接：Wi‑Fi 与 USB 双路径

- **Wi‑Fi 直连（主路径）**：相机进入「连接至智能设备 → Wi‑Fi 连接 → 建立 Wi‑Fi 连接」并显示 SSID/密码，手机连接该热点后在 App 中点击「搜索相机」。App **不自动扫描**，直接向相机 Wi‑Fi 网关（常见 `192.168.1.1:15740`）发起 PTP/IP 握手；相机 AP 的标准对象模式下无需主机配对即可浏览与下载。网关没有可用的 PTP 服务时，回退到 mDNS（`_ptp._tcp` / `_nikon._tcp`）与绑定源地址的子网扫描。
- **USB 有线直连**：用支持数据传输的 USB‑C 数据线连接相机与手机（Android USB Host / OTG），走 PIMA 15740 PTP/USB 容器协议。连接后相册、查看器、传输与本地图库功能与 Wi‑Fi 一致；检测到 USB 相机时连接页自动进入 USB 优先模式。
- **连接页引导**：内置 Wi‑Fi 与 USB 分步图文说明；支持「上次连接」快速重连；IP、端口与 USB VID:PID 等调试信息只写入日志，不在界面展示。

### 传输：稳、可控、可续传

- **断点续传与自动重连**：链路异常时保留已写入字节，自动用同一 GUID 重连并从 `.part` 当前偏移续传；协议错乱回滚当前分块；不完整文件不会发布到图库。
- **分段读取与回退**：标准模式以 8 MB 为初始分块调用 `0x101B`，按相机实际返回长度自适应分块；被拒时依次回退 `0x9431` 与整文件 `0x1009`。
- **暂停 / 继续 / 取消清理 / 失败重试**：暂停保留 `.part` 可恢复；取消立即移除任务并删除临时文件；失败任务可重试续传或清理，也可一键重试全部失败或清除已结束记录。
- **批次汇总**：传输页顶部只统计本次批次的数量、进度、实时速度与剩余时间；支持全部 / 进行中 / 未完成 / 已完成筛选，单任务显示进度、速度与暂停/取消。
- **已下载去重**：已保存到本地的照片会在相机相册中显示遮罩、屏蔽重复勾选，「全选」自动跳过；本地删除后可重新下载。
- **前台传输保障**：传输期间保持屏幕常亮并持有 Wi‑Fi 低延迟锁（USB 传输不持有），缩略图/预览加载为传输让路。

### 相册与查看器

- **相机相册**：3 列日期分组网格，支持全部 / 照片 / RAW / 视频筛选、多选与全选、刷新；缩略图按原图 EXIF 方向正确旋转（机身缩略图无 EXIF 时读取原图头部方向并缓存）。
- **快速预览与原图升级**：点开照片先取机内嵌预览（JPEG 读取 256 KB 文件头并解析 MPF 取最大内嵌预览；RAW 读取 512 KB 预览头取内嵌预览），随后后台按 1 MB 分块拉取全尺寸原图（RAW 取最大内嵌 JPEG）；滑走可在分块边界即时取消，底部小胶囊提示原图进度。
- **全屏查看器**：左右滑动切换、双指 1–5× 缩放、双击 2.5×/复位、放大后平移；放大超过基础分辨率时按堆预算启用全分辨率位图；右上角半透明 RGB 直方图（仅照片）；底部概要面板上滑拉出完整 EXIF「照片信息」（单页嵌套滑动，返回键先收起）。
- **本地查看器**：直接解码本地 JPEG/RAW 源文件，支持全分辨率放大；打开/关闭带共享元素过渡；提供打开（系统应用）、分享、删除与完整 EXIF 信息。

### 遥控拍摄

- **实时取景**：连接后进入「遥控」页签自动开启，约 10 fps 显示 3:2 取景画面；离开页签或断开自动停止，拍摄/对焦/调参期间暂停取景刷新。
- **触摸对焦**：点击取景画面移动对焦点并自动对焦（黑边点击忽略，坐标按实际显示区域归一化）；对焦框优先跟随相机帧头回显的真实 AF 区域。
- **快门与录像**：「对焦」按钮、遥控快门（可选快门自动对焦与关 / 2 / 5 / 10 s 自拍倒计时）、录像启停（best-effort，部分机型需切视频模式）；拍摄成功后提示「已拍摄」，离开遥控页后自动刷新相机相册。
- **拍摄参数拨盘**：顶部 6 个参数旋钮——拍摄模式、快门速度、光圈、ISO、曝光补偿、白平衡；下方水平弧形拨盘支持横向拖动旋转吸附、点刻度跳档、停止后单次写入、失败回弹；按曝光模式锁定不可调参数（A 档锁快门、S 档锁光圈、P/AUTO 锁快门+光圈、M 档全开），只读/锁定项带锁标。
- **互斥与资源**：传输进行中不自动开启取景；调参写入与对焦/快门/录像排队执行，写入期间按钮保持可用不闪烁；取景/录制期间保持屏幕常亮并持有 Wi‑Fi 低延迟锁（USB 不持锁）。

### 本地图库

- 下载完成自动保存到系统图库 `Pictures/NikonST/`，应用内直接浏览；支持**时间线开关**（日期分块 / 连续网格，持久化）、**下拉刷新**、**双击标题栏平滑回顶**、右侧自动隐藏滚动条。
- **本地视频**：App 内直接播放（自动播放、播放/暂停、进度拖动、当前/总时长、中央重播、滑离自动暂停），锚点时钟外推让进度条平滑移动。
- **本地照片**：JPEG/RAW 直接解码预览、全分辨率放大、共享元素开合动效、直方图、完整 EXIF；支持用系统应用打开、分享与删除。

### 设计与隐私

- **Material 3**：亮色 / 深色 / 跟随系统主题；单一暖金强调色；五个页签（连接 / 相机 / 遥控 / 传输 / 本地）+ 全屏查看器 + 设置底部弹层；统一设计令牌、页头与动效。
- **自适应图标**：纯黑底 + 淡尼康黄径向光晕 + 白色单线 Z，提供单色层供 Material You 主题图标着色。
- **隐私优先**：无云端、无账号、无广告、无统计 SDK；不申请存储权限（通过 MediaStore 写入公共图库）；所有协议通信仅在手机与相机之间本地直连。

## 安装与构建

### 环境要求

| 项目 | 版本 |
|---|---|
| JDK | 17 |
| Android SDK | Platform 36（36.1） |
| 构建工具 | Gradle Wrapper 9.4.1（仓库已包含） |
| AGP / Kotlin | 9.2.1 / 2.2.10 |
| 最低系统 | Android 10（API 29），target/compileSdk 36 |

确保 `local.properties` 指向本地 Android SDK（或设置 `ANDROID_HOME` 环境变量）。

### 构建并安装 Debug APK

```bash
./gradlew :app:assembleDebug
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

### 运行测试与 Lint

```bash
# 112 项 JVM 单元/集成测试（纯 JVM，无需模拟器或真机）
./gradlew :app:testDebugUnitTest

./gradlew :app:lintDebug
```

## 使用指南

### Wi‑Fi 连接（主流程）

1. **相机开启 Wi‑Fi 连接**：相机菜单 →「连接至智能设备」→「Wi‑Fi 连接」→「建立 Wi‑Fi 连接」。相机屏幕会显示 SSID 与密码。
2. **手机连接相机 Wi‑Fi**：手机 设置 → WLAN/Wi‑Fi，选择相机显示的 SSID 并输入密码。若系统提示「无互联网连接 / 无法访问互联网」，请选择**保持连接**，不要切回移动数据。
3. **打开 Z 并点击「搜索相机」**：App 打开后不会自动扫描；点击「搜索相机」后会直接向相机 Wi‑Fi 网关发起 PTP/IP 握手并连接（也可点「上次连接」快速连接；USB 方式点「USB 连接相机」）。
4. **预览与下载**：点缩略图看大图（可缩放、左右切换）；点选择圈或长按多选，或点「全选」；底部「下载 (N)」进入传输页查看本批次进度/速度；传输中可暂停/继续或取消并清理；完成后在「本地」查看、打开、分享或删除。

> 传输期间请保持手机连接相机 Wi‑Fi、相机开机；相机 Wi‑Fi 通常没有互联网访问，属于正常现象。

### USB 连接

1. **连接数据线**：用支持数据传输的 USB‑C 数据线直连相机与手机（手机需支持 USB Host/OTG，部分机型需要转接）；相机保持开机，首次建议先关闭相机 Wi‑Fi 模式。
2. **确认相机 USB 设置**：若相机菜单中有「USB」或「USB 数据连接」选项，选择 **MTP/PTP**。
3. **在 App 中连接**：打开 Z 的连接页，检测到设备后点「USB 相机」卡片（或直接点「USB 连接相机」），在系统弹窗中**允许访问 USB 设备**，随后自动进入相册。
4. **传输与诊断**：传输期间保持数据线连接与相机开机；拔线或中断时 App 会提示并支持重试续传。可通过 `adb logcat -s NikonSt:I` 查看 USB 枚举、授权与协议阶段日志。

### 遥控拍摄

1. 连接相机后切到「遥控」页签，自动开启实时取景。
2. 点击取景画面移动对焦点并自动对焦；使用「对焦」「快门」「录制」按钮完成拍摄。
3. 在「拍摄参数」中选择参数旋钮，在下方弧形拨盘上拖动或点刻度调整；只读/当前模式不可调项会显示锁标。
4. 离开「遥控」页签或断开连接时自动停止实时取景。

### 用模拟相机体验（无需实体相机）

仓库自带一个协议级 Python 模拟尼康相机，默认模拟**相机 Wi‑Fi AP 主路径**（标准 PTP、无需配对），支持下载限速、断线注入与遥控指令：

```bash
# 终端 A：启动模拟相机（4 MB/s 限速；首个大读 2.5 MB 处注入一次断线）
python3 tools/mock_camera/mock_camera.py --throttle-bps 4000000 --fail-first-range-after 2500000 --verbose

# 终端 B：构建并安装 App；在模拟器中通过 10.0.2.2 访问主机
./gradlew :app:assembleDebug
adb install -r app/build/outputs/apk/debug/app-debug.apk
adb shell monkey -p com.seagazer.nikz -c android.intent.category.LAUNCHER 1
```

在「连接」页点击「搜索相机」即可发现 `10.0.2.2:15740`；勾选 `DSC_1001.JPG`、`DSC_1004.NEF` 等文件可观察断线后自动重连续传；切到「遥控」页可体验实时取景与拨盘。

更多选项与模拟行为见 [`tools/mock_camera/README.md`](tools/mock_camera/README.md)。

## 验证状态

所有功能均已在**尼康 Z6II 真机**验证：

| 能力 | 状态 |
|---|---|
| 相机 Wi‑Fi AP · 标准 PTP 对象模式 | 真机已验证（尼康 Z6II） |
| USB 有线 · PTP/USB | 真机已验证（尼康 Z6II） |
| 遥控拍摄：实时取景 / 触摸对焦 / 快门 / 录像 / 参数拨盘 | 真机已验证（尼康 Z6II） |
| 相册 / 查看器 / 传输续传 / 本地图库与视频 | 真机已验证（尼康 Z6II） |

- 当前构建：**112 项 JVM 测试通过**，`lintDebug` 0 errors。
- 功能面向支持 PTP/IP 与 PTP/USB 的尼康相机；不同机型与固件的支持程度可能不同，部分遥控与录像操作码为 best-effort。

## 协议与实现要点

- **PTP/IP（CIPA DC-X005 / ISO 15740）**：8 字节小端帧头 + 命令/事件双 TCP 通道；`OpenSession` 事务号 0；事件通道 Probe/Ping ↔ Pong 心跳。
- **标准对象模式（相机 Wi‑Fi AP 主路径）**：`0x1004` 存储卡 → `0x1007` 句柄 → `0x9805` 批量属性（缺项回退 `0x1008`，目录递归）→ `0x90C4` / `0x100A` 缩略图 → `0x101B` 分块下载（失败回退 `0x9431` → `0x1009`）→ 发布到 `Pictures/NikonST/`。标准对象模式下无需主机配对，直接 `GetDeviceInfo` + 列表。
- **PTP/USB（PIMA 15740）**：12 字节小端容器（Command / Data / Response / Event）经 bulk 端点传输，`bulkTransfer` 单次 ≤ 16 KB；按尼康 VID `0x04B0` 与 Still Image 类识别设备，`OpenSession` txid 0。
- **遥控**：`0x9201` / `0x9202` / `0x9203` 实时取景；`0x9205` 移动 AF 区 + `0x90C1` 自动对焦；`0x9207` 快门（回退 `0x100E`）；`0x9435` + `0x920A` / `0x920B` 录像；`0x1014` / `0x1015` / `0x1016` 读写拍摄属性（`0x500E`、`0x500D` + 尼康 `0xD100`、`0x5007`、`0x500F`、`0x5010`、`0x5005`）。
- **落盘**：先写 `.part` 临时文件（名含相机 key + 句柄 + 大小 + 文件名，避免跨相机误续传），完成后经 MediaStore 发布到 `Pictures/NikonST/`；取消/失败清理临时文件。

协议依据与实现证据见 [`doc/registers/evidence.md`](doc/registers/evidence.md) 与 [`doc/context/nikon-usb-research.md`](doc/context/nikon-usb-research.md)。

## 项目结构

```text
app/src/main/java/com/seagazer/nikz/
├── protocol/    纯 JVM 的 PTP/IP 与 PTP/USB 协议、数据集/EXIF/直方图解析、遥控协议
├── usb/         Android USB Host：相机枚举、系统授权、attach/detach 与 bulk 管道
├── discovery/   相机 Wi‑Fi 网关直连候选、子网扫描回退、mDNS
├── connection/  会话编排、GUID、断线重连、USB / Wi‑Fi 分支
├── transfer/    传输队列、分块读取、续传、速度统计
├── remote/      实时取景循环、参数读写、对焦/快门/自拍/录像
├── data/        SharedPreferences、MediaStore 发布与查询、缩略图缓存、直方图
└── ui/          Material 3 界面：连接 / 相机 / 遥控 / 传输 / 本地 / 查看器 / 设置
app/src/test/    JVM 单测与进程内 mock 相机集成测试（112 项）
tools/mock_camera/  Python PTP/IP 模拟相机、媒体样本与准备脚本
doc/             需求、调研、设计、决策/证据、验证报告与 README 资源
```

## 文档索引

- 项目章程与需求：[`doc/context/charter.md`](doc/context/charter.md) · [`doc/context/requirements.md`](doc/context/requirements.md)
- 调研分析：[`doc/context/snapbridge-analysis.md`](doc/context/snapbridge-analysis.md) · [`doc/context/nikon-usb-research.md`](doc/context/nikon-usb-research.md) · [`doc/context/snapbridge-control-research.md`](doc/context/snapbridge-control-research.md)
- 设计文档：[`doc/plan/design.md`](doc/plan/design.md)
- 决策 / 证据 / 假设 / 挂起项：[`doc/registers/decisions.md`](doc/registers/decisions.md) · [`doc/registers/evidence.md`](doc/registers/evidence.md) · [`doc/registers/assumptions.md`](doc/registers/assumptions.md) · [`doc/registers/parked.md`](doc/registers/parked.md)
- 验证与审阅：[`doc/validation/validation-report.md`](doc/validation/validation-report.md) · [`doc/validation/independent-review.md`](doc/validation/independent-review.md) · [`doc/validation/real-camera-checklist.md`](doc/validation/real-camera-checklist.md)
- Mock 相机说明：[`tools/mock_camera/README.md`](tools/mock_camera/README.md)

## 致谢与声明

- 协议事实与实机经验参考了 gphoto/libgphoto2 社区、[N-link](https://github.com/cloud804d/fork_Wan-1230_N-link)（MIT）、[ZENCHE](https://github.com/Tauber01/ZENCHE)、[mmattes/ptpip](https://github.com/mmattes/ptpip) 等公开资料；本项目代码为独立实现。
- 模拟相机示例照片来自 Unsplash，署名与来源见 [`tools/mock_camera/media_src/SOURCES.md`](tools/mock_camera/media_src/SOURCES.md)。
- 本项目为独立第三方工具，与尼康公司无关；SnapBridge 是尼康公司的商标。使用相机连接模式时请遵守当地法规与设备保修条款。
- 问题反馈与建议：欢迎在 GitHub 提交 Issue / PR；开发者 seagazer（[github.com/seagazer](https://github.com/seagazer) · lifeflowon@gmail.com）。

## 许可证

本项目基于 [Apache License 2.0](LICENSE) 开源，Copyright © 2026 seagazer。第三方说明见 [`NOTICE`](NOTICE)。
