# 模拟尼康相机（开发/测试用）

`mock_camera.py` 是一个独立的 Python PTP/IP 相机模拟器，用于在没有实体尼康相机时联调 NikonZ、复现协议细节和做端到端验证。它不连接真实相机、不依赖 Pillow（Pillow 只在重新生成媒体时需要）。

默认模拟**相机 Wi‑Fi AP 主路径**（标准 PTP 对象模式、无需主机配对）。

## 快速开始

```bash
# 终端 A：启动模拟相机（4 MB/s 限速 + 首次大读 2.5 MB 处注入断线）
python3 tools/mock_camera/mock_camera.py --throttle-bps 4000000 --fail-first-range-after 2500000 --verbose

# 终端 B：构建并安装 App
./gradlew :app:assembleDebug
adb install -r app/build/outputs/apk/debug/app-debug.apk
adb shell monkey -p com.seagazer.nikz -c android.intent.category.LAUNCHER 1
```

- **Android 模拟器**：模拟器内访问主机回环用 `10.0.2.2`。App 打开后不会自动扫描；在「连接」页点击「搜索相机」后扫描 `10.0.2.x` 并发现 `10.0.2.2:15740`，直接连接并进入相机相册。
- **真机**：按真实流程让手机连接相机 Wi‑Fi，在 App 连接页点击「搜索相机」扫描相机网段。用 mock 联调时让手机与运行 mock 的电脑处于同一 Wi‑Fi/热点，mock 监听在电脑局域网地址的 15740 端口。

## 模拟的行为

| 能力 | 说明 |
|---|---|
| 标准 PTP 对象模型 | `0x1004`、`0x1007`、`0x1008`、`0x9805`（批量属性）、`0x100A`、`0x90C4`、`0x101B`、`0x1009` |
| 媒体列表 | 读取 `manifest.json` 与 `media/`（4 个普通 JPEG、1 个大 JPEG、1 个 NEF 结构 TIFF） |
| 下载故障注入 | `--throttle-bps` 限速；`--fail-first-range-after N` 在首次大读 N 字节后关闭 socket，用于验证自动重连与断点续传 |
| 遥控控制 | 属性表 `0x500E/0x500D/0x5007/0x500F/0x5010/0x5005/0xD100` 的 `0x1014/0x1015/0x1016`；`0x9201/0x9202/0x9203` 实时取景（Nikon 大端帧头 + `media/prev_*.jpg` 预览 JPEG）；`0x90C1` AF、`0x9205` 移动 AF 区；`0x9207`/`0x100E` 拍摄；`0x9435`/`0x920A`/`0x920B` 录像状态 |

## 常用选项

| 选项 | 作用 |
|---|---|
| `--port 15740` / `--host 0.0.0.0` | 监听地址 |
| `--throttle-bps 4000000` | 对 ≥512 KB 的数据载荷限速（字节/秒）；0 为不限速 |
| `--fail-first-range-after N` | 在第一次 ≥512 KB 数据读中发送 N 字节后强制关闭 socket |
| `--verbose` | 打印每次操作（含大分块请求与注入日志） |
| `--reset-pairing` / `--state-file PATH` | 配对状态（内部协议使用） |

## 重新生成媒体（可选）

```bash
python3 -m venv /tmp/nikonst-venv && /tmp/nikonst-venv/bin/pip install pillow
/tmp/nikonst-venv/bin/python tools/mock_camera/prepare_media.py
```

`prepare_media.py` 读取 `media_src/*.jpg`，生成 `media/` 下的基文件、预览/缩略图、NEF 头部与 `manifest.json`；拍摄时间按运行当天动态生成。

## 与真实相机的差异

- 这是协议级模拟器，不宣称与任何具体型号固件完全一致；opcode/格式依据公开资料与社区经验。
- mock 不模拟真实相机热点 SSID/密码/网关、Wi‑Fi 建链延迟、射频吞吐、休眠与存储卡错误。
- 遥控模拟为协议级近似：实时取景帧为 `media/prev_*.jpg` 循环播放，不代表真实相机分辨率/帧率；拍摄只在内存追加对象。
- mock 不实现 mDNS 广播，不模拟 BLE。
