# 挂起项登记

日期: 2026-12-21。格式：现象 / 已排除 / 影响 / 下一步。

## P1 真实尼康相机 Wi‑Fi（相机 AP）+ 真机未验证（L4 缺口）

- **现象**: 已有真机（Xiaomi 14 Pro）与真实相机 `NIKON_Z_6_2_95782`（Z6II）的连接尝试及一次真机→Mac mock 的握手/OpenSession 验证（§4.7），但尚无真实相机 AP 上完成的列目录/下载记录；模拟器仍为主要全流程证据。
- **已排除**: 非协议逻辑缺失——标准（主路径）与直读（兼容）双路径、条件配对两形态、断线续传、分块降级均已由 L3 测试覆盖；相机 AP 风格 mock（标准 PTP、无配对）主路径已在模拟器完整跑通。
- **影响**: 真机可能因固件差异、相机 AP 网关 IP 非 `192.168.1.1`、Android 无互联网 Wi‑Fi 自动切回移动数据、AP 模式下 `0x952B` 返回值异常、配对/直读格式不同而首次连接失败；实际吞吐未知（P1 目标 ≥10 MB/s 仅为建议目标）。
- **下一步**: 用尼康 Z 机身按真实流程（相机 连接至智能设备 → Wi‑Fi 连接 → 建立 Wi‑Fi 连接 → 手机连 SSID → 打开 App）执行 `doc/validation/real-camera-checklist.md`；记录 SSID/手机 IP/相机 IP/系统切网行为/`0x952B` 响应/吞吐；若失败，对照日志与 E1/E4 修正。

## P2 后台/息屏持续下载（Foreground Service）

- **现象**: 传输在应用进程存活期间进行；v1 仅用 `FLAG_KEEP_SCREEN_ON` 防止息屏，用户切后台/锁屏后系统仍可能冻结或杀进程。
- **已排除**: 不是 `.part` 丢失：被杀后重新入队同一文件可复用已有 `.part`（若长度完整则直接发布）。
- **影响**: 大文件传输途中切后台可能失败，需要回应用重试（可续传）。
- **下一步**: 引入前台服务（`FOREGROUND_SERVICE_DATA_SYNC` + 通知渠道 + 进度通知），把 `TransferEngine` 移到应用级服务宿主；持久化任务队列（DataStore/Room）。

## P3 非目标功能（v1 明确不做）

- BLE 配对/常连、自动 2MP 回传、遥控拍摄/实时取景/录像、相机参数与时间地点同步、云上传、多相机管理。
- **下一步**: 如需要另立增量需求与 ADR。

## P4 无互联网相机 Wi‑Fi 下 Android 自动切移动数据 / 厂商 ROM 差异（真机）

- **现象**: 相机 Wi‑Fi 通常无互联网；部分 Android ROM 会弹“无互联网”提示、自动把默认路由留在蜂窝，甚至在信号弱时自动切回移动数据。App 已把扫描探测与 PTP/IP socket 绑定 Wi‑Fi 源地址并提示用户保持连接，但无法阻止系统自动切网。
- **已排除**: 代码未申请定位权限；NSD 失败不影响子网扫描；模拟器上通过绑定源地址已能连接主机 mock。
- **影响**: 真机若系统强行切回移动数据，可能表现为连接超时/传输中断；需要用户关闭“自动切换移动数据/WLAN 助理”或真机适配（如 `ConnectivityManager.bindProcessToNetwork` / 申请 Wi‑Fi 网络）。
- **下一步**: ADR-012 已把命令/事件/扫描 socket 改为优先由相机 Wi‑Fi `Network.getSocketFactory()` 创建（仅无 Wi‑Fi 网络工厂时退回源地址绑定）；在真机按 `real-camera-checklist.md` 记录提示与切网行为；若仍出现系统切网，再评估申请 Wi‑Fi `Network` 并 `bindProcessToNetwork` 及厂商设置路径。

## P5 直读文件名为占位规则

- **现象**: 直读模式用 `DSC_<handle 低 16 位>.<ext>` 命名（E4 Z30 实测规则）；未从文件头/相机读取真实文件名或 AdobeRGB 下划线前缀、视频扩展名细节。
- **已排除**: 下载内容与大小不受影响；本地重名会加 ` (1)`。
- **影响**: 个别机型/自定义命名下显示名可能不准确；`_DSC` 前缀与 MP4/MOV 区分可能不符。
- **下一步**: 解析文件头 EXIF MakerNote 的 FileInfo/卡内编号与色彩空间，或引入 MTP 文件名（直读模式下常被锁）。

## P6 本地图库拍摄时间显示

- **现象**: 模拟器 Android 16/17 上，下载后 MediaStore 查询到的 `DATE_TAKEN` 为 0 或回退为发布时间，本地查看器/日期分组使用发布时间；相机拍摄时间仍正确保存在任务与相机相册中（exif 未写入下载文件）。
- **已排除**: 不影响文件正确性/大小/名称。
- **影响**: 本地图库按“下载日期”分组而非“拍摄日期”；仅观感问题。
- **下一步**: 为 JPEG 写入/修正 EXIF DateTimeOriginal，或应用内保存 `displayName+size → captureTime` 映射用于展示（NEF 可解析 IFD）。

## P7 Nikon Z6II 相机 Wi‑Fi AP 真机全流程复测未完成

- **现象**: 22:02 构建（`b9ae909e…`）在 Xiaomi 14 Pro 上连接真实 Z6II 相机 AP `NIKON_Z_6_2_95782` 仍失败：手机已获 `192.168.1.2/24`（网关 `192.168.1.1`），App 扫描命中后真实命令 socket TCP 已连到 `192.168.1.1:15740`，但相机约 5 秒内未回复 `InitCommandAck`，随后相机显示「无法连接」并退出 Wi‑Fi（AP 消失 → socket `ECONNABORTED` → 重试 `bind failed: EADDRNOTAVAIL`）。记录见 `doc/validation/logs/real-z6ii-ap-failure-2212.txt`。
- **已排除**: 手机 Wi‑Fi 建链/DHCP（192.168.1.2/24、gw 192.168.1.1，validation failed 属相机 AP 无互联网的正常现象）；`InitCommandRequest` 字段（GUID 16B + UTF-16LE 主机名 + NUL + `0x00010000`，与 libgphoto2/ZENCHE/N-link 一致）；650 ms 事件通道等待（尚未到事件通道阶段）。
- **最可能原因（ADR-012 已修，待真机确认）**: 扫描 `scanFirstSubnet` 命中前先对 `192.168.1.1:15740` 做了一次**裸 TCP 探测**（建链后立即关闭），占用 Z6II 同时只允许一个的 PTP/IP 客户端槽位，导致 23 ms 后真实连接的 `InitCommandRequest` 未被处理；同时 App 只绑定了源 IP `192.168.1.2`，未把 socket 绑定到相机 Wi‑Fi `Network`（无互联网相机 AP 下蜂窝可能仍是默认路由）。
- **已修复（待真机确认）**: ADR-012——相机 AP 主路径改为直接对 Wi‑Fi 网关发起真实 PTP/IP 握手（不再裸探测；仅网关 TCP 未建立时回退 mDNS/扫描）；命令/事件/扫描 socket 优先由匹配 Wi‑Fi `Network.getSocketFactory()` 创建；事件通道 InitEventAck 后立即 Probe 并等 Pong（≤1.5 s，容错），之后 `soTimeout=0`；新增 `[wifi …]` / `ap direct` / `wifiNetworkBound` / `发送 InitCommandRequest` / `initPong` 日志。新 APK 22:27 构建（`d2198d7b…`，63,265,695 字节），22:28 已通过 adb 安装到手机；35/35 单测、lint 0 errors、模拟器主路径冒烟通过（`logs/final-apk-smoke-adr012.txt`）。
- **影响**: 尚未在真实 Z6II 上验证完整「连接→列表→缩略图→下载」；若新构建生效，应能看到 `InitCommandAck` 及后续列表；若仍无 Ack，需考虑 Z6II AP 对主机名/初始化的额外要求，或改用 Z6II「连接到 PC」+ 手机热点兼容路径（本 App 已实现直读 + 4 位/确认配对）。
- **下一步**: ① 解锁手机，相机进入 连接至智能设备 → Wi‑Fi 连接 → 建立 Wi‑Fi 连接（保持显示 SSID 的画面）；② 手机连 `NIKON_Z_6_2_95782` 后打开/回到 NikonST；③ `adb logcat -d -s NikonSt:I` 应依次出现 `scan subnets=wlan0:192.168.1.2/24 [wifi … gw=192.168.1.1 validated=false]` → `ap direct 192.168.1.1:15740 local=192.168.1.2` → `命令通道已连接 … (wifiNetworkBound=true)` → `发送 InitCommandRequest 主机名=…` → `InitCommandAck …` → `事件通道已建立 (initPong=…)` → `OpenSession -> 0x2001` → `GetObjectPropList`；若仍失败，据新日志行定位并抓取 SnapBridge AP 模式初始化包对照；④ 成功后关闭本项并在 `real-camera-checklist.md` 记录吞吐。
