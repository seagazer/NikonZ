# NikonST 模拟尼康相机（开发/测试用）

`mock_camera.py` 是一个独立的 Python PTP/IP 相机模拟器，用于在没有实体尼康相机时联调 NikonST、复现协议细节和做端到端验证。它不连接真实相机、不依赖 Pillow（Pillow 只在重新生成媒体时需要）。

## 快速开始

```bash
# 终端 A：启动模拟相机（直读模式，默认 0.0.0.0:15740，配对码 4821）
python3 tools/mock_camera/mock_camera.py --reset-pairing --verbose

# 终端 B：构建并安装 App（模拟器或真机；真机需与电脑同一局域网/或把端口暴露到手机可达地址）
./gradlew :app:assembleDebug
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

- **Android 模拟器**：模拟器内访问主机回环用 `10.0.2.2`。App 首次启动会自动扫描 `10.0.2.x` 并发现 `10.0.2.2:15740`，弹出配对码输入框；输入 **4821** 即可。也可在「手动输入相机 IP」里填 `10.0.2.2`、端口 `15740`。
- **真机**：手机与运行 mock 的电脑处于同一 Wi-Fi 时，用电脑的局域网 IP 手动输入连接（mDNS 未实现于 mock）；或按真实相机流程在手机上开热点、让电脑/树莓派连入热点后用其热点内 IP。mock 仅用于开发验证。
- 配对状态默认保存在 `/tmp/nikonst_mock_state.json`（记录已配对主机 GUID）。换主机/清空 App 数据后需加 `--reset-pairing` 重新开始。

## 模拟的行为

| 模式 | 说明 |
|---|---|
| `--mode direct`（默认） | 模拟尼康「连接到计算机 / 连接到 PC」STA 固件：`0x1008/0x100A/0x101B/0x9805/0x1009/0x90C4` 返回 `AccessDenied(0x200F)`；开放 `0x1007`、`0x9434`（一次全卡元数据）、`0x9421`、`0x9431`（64 位区间读）、`0x9530`（机身生成预览，10 KB 分块）。 |
| `--mode standard` | 模拟标准 PTP 对象模型：`0x1007`、`0x1008`、`0x9805`（批量属性，默认无 count 前缀）、`0x100A`、`0x90C4`、`0x101B`、`0x1009`。 |
| `--pairing digits --code 4821`（默认） | 未配对时仅允许 OpenSession/GetDeviceInfo/`0x952B`/`0x935A`：`0x952B` 返回 `u32 4 + 数字值`，`0x935A(0x2001)` 后记住 GUID 并发送 `0x4008` 事件；其他 GUID 收到 `InitFail(1)`。 |
| `--pairing text` | `0x952B` 返回 8 字节头 + UTF-16LE `"Confirm on camera"`，验证 App 的相机确认形态（App 会等待约 9 秒后发 `0x935A`）。 |
| `--pairing off` | 不要求配对，OpenSession 后直接放行（App 的 `0x952B` 探测会收到 NotSupported 后继续列表）。 |

媒体数据来自 `media/` 与 `manifest.json`（6 个文件共 19.7 MB：4 个普通 JPEG、1 个 6.2 MB 填充大 JPEG、1 个 12.6 MB 的 NEF 结构 TIFF，含内嵌预览）。`media_src/` 为 Unsplash 源图，来源与署名见 `media_src/SOURCES.md`。

## 常用选项

| 选项 | 作用 |
|---|---|
| `--port 15740` / `--host 0.0.0.0` | 监听地址 |
| `--mode direct|standard` | 直读 / 标准对象模式 |
| `--pairing digits|text|off`、`--code 4821` | 配对形态与验证码 |
| `--reset-pairing` | 忽略并删除旧状态文件，重新开始配对 |
| `--state-file PATH` | 配对状态文件（默认 `/tmp/nikonst_mock_state.json`） |
| `--throttle-bps 4000000` | 对 ≥512 KB 的数据载荷限速（字节/秒），便于观察进度/速度 UI；0 为不限速 |
| `--fail-first-range-after N` | 在第一次 ≥512 KB 的数据读中发送 N 字节后强制关闭 socket，用来验证**断线自动重连 + 断点续传**（N=2500000 时下次请求应从偏移 `0x2625a0` 继续） |
| `--verbose` | 打印每次操作（含大分块请求与注入日志） |

## 重新生成媒体（可选）

```bash
python3 -m venv /tmp/nikonst-venv && /tmp/nikonst-venv/bin/pip install pillow
/tmp/nikonst-venv/bin/python tools/mock_camera/prepare_media.py
```

`prepare_media.py` 读取 `media_src/*.jpg`，生成 `media/` 下的基文件、预览/缩略图、NEF 头部与 `manifest.json`。拍摄时间按运行当天动态生成（今天/昨天/前天三组），方便展示日期分组。

## 与真实相机的差异（重要）

- 这是**协议级模拟器**，不宣称与任何具体型号固件完全一致；直读 opcode/格式依据公开资料与 N-link 社区经验（见 `doc/registers/evidence.md`）。
- 不模拟真实相机 Wi-Fi 重启延迟（配对确认后仅 120 ms 事件即继续）、射频吞吐、相机休眠、存储卡错误等。
- NEF 是合成的 TIFF 演示文件，JPEG 内含预览与缩略图来自 `prepare_media.py` 的缩放结果；大 JPEG 的尾部零填充不代表真实照片数据。
- 未实现 mDNS 广播（App 的 mDNS 发现不会在 mock 上触发）；也不模拟 BLE、遥控、实时取景等非目标能力。
