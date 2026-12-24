# NikonST 模拟尼康相机（开发/测试用）

`mock_camera.py` 是一个独立的 Python PTP/IP 相机模拟器，用于在没有实体尼康相机时联调 NikonST、复现协议细节和做端到端验证。它不连接真实相机、不依赖 Pillow（Pillow 只在重新生成媒体时需要）。

> **主路径（默认）**：模拟相机自身发出 Wi‑Fi（相机 AP）——即相机上「连接至智能设备 → Wi‑Fi 连接 → 建立 Wi‑Fi 连接」后由手机连接相机 Wi‑Fi 的场景。默认使用**标准 PTP 对象模式、无需主机配对**。
>
> 兼容模式下可模拟「连接到计算机 / 连接到 PC」STA 直读（`--mode direct --pairing digits`），用于验证手机热点/局域网拓扑与 `0x9434/0x9431/0x9530` 直读路径。

## 快速开始

```bash
# 终端 A：启动模拟相机（默认：标准 PTP + 无需配对，模拟相机 Wi-Fi AP；4 MB/s 限速 + 首次大读 2.5 MB 处注入断线）
python3 tools/mock_camera/mock_camera.py --throttle-bps 4000000 --fail-first-range-after 2500000 --verbose

# 终端 B：构建并安装 App（模拟器或真机；真机需与电脑在同一 Wi-Fi，手动输入电脑 IP）
./gradlew :app:assembleDebug
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

- **Android 模拟器**：模拟器内访问主机回环用 `10.0.2.2`。App 打开后**不会自动扫描**（R26 起）；在「连接」页点击「搜索相机」后扫描 `10.0.2.x` 并发现 `10.0.2.2:15740`，直接连接并进入相机相册（列表优先：直接走标准对象模式，不发送 `0x952B`，无需输入配对码）。也可清除 App 数据来重新观察首次流程。
- **真机**：按真实流程让手机连接相机 Wi-Fi，在 App 连接页点击「搜索相机」后扫描相机网段（常见 `192.168.1.1:15740`）。用 mock 联调时，让手机与运行 mock 的电脑处于同一 Wi-Fi/热点，在 App「手动输入相机 IP」填电脑局域网 IP；mock 仅用于开发验证。
- 兼容模式（手机热点/相机 STA + 直读 + 配对码）：
  ```bash
  python3 tools/mock_camera/mock_camera.py --mode direct --pairing digits --code 4821 --reset-pairing --throttle-bps 4000000 --fail-first-range-after 2500000 --verbose
  ```
  此时首次连接 App 会弹出 4 位配对码输入框，输入 **4821**；配对状态默认保存在 `/tmp/nikonst_mock_state.json`。换主机/清空 App 数据后需加 `--reset-pairing` 重新开始。

## 模拟的行为

| 模式 | 说明 |
|---|---|
| `--mode standard`（默认） | 标准 PTP 对象模型：`0x1007`、`0x1008`、`0x9805`（批量属性，默认无 count 前缀）、`0x100A`、`0x90C4`、`0x101B`、`0x1009`。对应相机 Wi-Fi AP（智能设备）模式。 |
| `--mode direct` | 模拟尼康「连接到计算机 / 连接到 PC」STA 固件：`0x1008/0x100A/0x101B/0x9805/0x1009/0x90C4` 返回 `AccessDenied(0x200F)`；开放 `0x1007`、`0x9434`（一次全卡元数据）、`0x9421`、`0x9431`（64 位区间读）、`0x9530`（机身生成预览，10 KB 分块）。 |
| `--pairing off`（默认） | 不要求主机配对；`0x952B` 返回 NotSupported（或已配对时 TransactionCancelled），App 继续标准列表。对应相机 Wi-Fi AP 主路径。 |
| `--pairing digits --code 4821` | 未配对时仅允许 OpenSession/GetDeviceInfo/`0x952B`/`0x935A`：`0x952B` 返回 `u32 4 + 数字值`，`0x935A(0x2001)` 后记住 GUID 并发送 `0x4008` 事件；其他 GUID 收到 `InitFail(1)`。用于 STA/PC 兼容路径。 |
| `--pairing text` | `0x952B` 返回 8 字节头 + UTF-16LE `"Confirm on camera"`，验证 App 的相机确认形态（App 会等待约 9 秒后发 `0x935A`）。 |
| 遥控控制（默认开启，两种模式均支持） | 属性表 `0x500E/0x500D/0x5007/0x500F/0x5010/0x5005/0xD100`：`0x1014 GetDevicePropDesc`、`0x1015 GetDevicePropValue`、`0x1016 SetDevicePropValue`（PTP/IP data-out：请求 DataPhase=2 → StartData→Data/EndData → 响应；校验枚举/只读/非法值），`0x500D` 与 `0xD100` 打包分数联动；`0x9201/0x9202` 实时取景开关 + `0x9203` 返回 512 字节 Nikon 大端帧头（whole 4000×3000 / display 4000×3000）+ 循环播放的 `media/prev_*.jpg` 真实 JPEG（模拟画面变化）；`0x90C1` AF、`0x9205` 移动 AF 区（记录坐标）；`0x9207`/`0x100E` 拍摄：在内存中追加一张新 `DSC_nnnn.JPG`（沿用首张样本字节）并发事件 `0x400D`；`0x9435`/`0x920A`/`0x920B` 录像状态；`GetDeviceInfo` 声明对应操作/事件/属性。 |

媒体数据来自 `media/` 与 `manifest.json`（6 个文件共 19.7 MB：4 个普通 JPEG、1 个 6.2 MB 填充大 JPEG、1 个 12.6 MB 的 NEF 结构 TIFF，含内嵌预览）。`media_src/` 为 Unsplash 源图，来源与署名见 `media_src/SOURCES.md`。

## 常用选项

| 选项 | 作用 |
|---|---|
| `--port 15740` / `--host 0.0.0.0` | 监听地址 |
| `--mode standard|direct` | 标准对象模式（默认，相机 AP）/ 尼康直读（PC STA 兼容） |
| `--pairing off|digits|text`、`--code 4821` | 配对形态（默认 off）与验证码 |
| `--reset-pairing` | 忽略并删除旧状态文件，重新开始配对 |
| `--state-file PATH` | 配对状态文件（默认 `/tmp/nikonst_mock_state.json`） |
| `--throttle-bps 4000000` | 对 ≥512 KB 的数据载荷限速（字节/秒），便于观察进度/速度 UI；0 为不限速 |
| `--fail-first-range-after N` | 在第一次 ≥512 KB 数据读中发送 N 字节后强制关闭 socket，用来验证**断线自动重连 + 断点续传**（N=2500000 时下次请求应从偏移 `0x2625a0` 继续；标准模式作用于 `0x101B`/`0x1009`，直读模式作用于 `0x9431`） |
| `--verbose` | 打印每次操作（含大分块请求与注入日志） |

## 重新生成媒体（可选）

```bash
python3 -m venv /tmp/nikonst-venv && /tmp/nikonst-venv/bin/pip install pillow
/tmp/nikonst-venv/bin/python tools/mock_camera/prepare_media.py
```

`prepare_media.py` 读取 `media_src/*.jpg`，生成 `media/` 下的基文件、预览/缩略图、NEF 头部与 `manifest.json`。拍摄时间按运行当天动态生成（今天/昨天/前天三组），方便展示日期分组。

## 与真实相机的差异（重要）

- 这是**协议级模拟器**，不宣称与任何具体型号固件完全一致；opcode/格式依据公开资料与 N-link 社区经验（见 `doc/registers/evidence.md`）。
- mock 本身监听的地址由 `--host/--port` 决定（默认 `0.0.0.0:15740`），不模拟真实相机热点 SSID/密码/网关；模拟器里 App 通过 `10.0.2.2` 访问 mock，而真实相机 AP 常见为 `192.168.1.1`，由同一套「本机子网扫描 + 绑定源地址」发现逻辑覆盖。
- 不模拟真实相机 Wi-Fi 建链/断开延迟、射频吞吐、相机休眠、存储卡错误等；Wi-Fi 无互联网时 Android 的默认路由/自动切移动数据行为也需真机验证。
- NEF 是合成的 TIFF 演示文件，JPEG 内含预览与缩略图来自 `prepare_media.py` 的缩放结果；大 JPEG 的尾部零填充不代表真实照片数据。
- mock 不实现 mDNS 广播（App 的 mDNS 发现不会在 mock 上触发）；不模拟 BLE。
- 遥控模拟为协议级近似：实时取景帧是 `media/prev_*.jpg` 真实预览 JPEG 循环播放（宽高比不固定，App 固定 3:2 取景框内 `Fit` 显示可能出现黑边），不代表真实相机实时取景分辨率/帧率与黑帧行为；拍摄只在内存追加对象（不写磁盘、不改 `manifest.json`，重启 mock 即恢复）；属性枚举/标签仅用于联调（真实机身以 `GetDevicePropDesc` 返回为准）；无真实曝光/对焦延迟与录像文件。
