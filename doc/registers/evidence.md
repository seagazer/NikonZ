# 证据登记

日期: 2026-12-28
级别约定：**L1** 设计推导；**L2** 构建通过；**L3** 本机测试/mock 验证；**L4** 真机 + 真实相机验证。

## 1. 代码证据

| 能力 | 代码位置 |
|---|---|
| PTP/IP 帧与事务 | `app/src/main/java/com/seagazer/nikz/protocol/PtpIpConnection.kt`、`PtpConstants.kt` |
| PTP/USB 容器 | `app/src/main/java/com/seagazer/nikz/protocol/PtpUsbConnection.kt`、`PtpUsbPipe.kt`、`usb/AndroidUsbPtpPipe.kt` |
| USB 枚举与授权 | `app/src/main/java/com/seagazer/nikz/usb/UsbCameraManager.kt` |
| 标准对象模式/元数据/缩略图/预览 | `app/src/main/java/com/seagazer/nikz/protocol/NikonCameraClient.kt`、`PtpDatasets.kt`、`DirectPreviewParser.kt`、`ExifReader.kt` |
| 相机发现与 Wi‑Fi 绑定 | `app/src/main/java/com/seagazer/nikz/discovery/CameraDiscovery.kt`、`WifiNetworks.kt` |
| 会话、重连与传输接口 | `app/src/main/java/com/seagazer/nikz/connection/CameraSessionManager.kt` |
| 传输队列与续传 | `app/src/main/java/com/seagazer/nikz/transfer/TransferEngine.kt` |
| 遥控协议与状态机 | `app/src/main/java/com/seagazer/nikz/protocol/RemoteControl.kt`、`remote/RemoteControlManager.kt` |
| 落盘与本地图库 | `app/src/main/java/com/seagazer/nikz/data/LocalGalleryRepository.kt` |
| 界面 | `app/src/main/java/com/seagazer/nikz/ui/` |
| 模拟相机 | `tools/mock_camera/mock_camera.py` |

## 2. 构建与测试证据

2026-12-28 在本机执行：

```text
./gradlew :app:testDebugUnitTest :app:lintDebug :app:assembleDebug
BUILD SUCCESSFUL
```

- JVM 测试：112 项通过（`app/build/test-results/testDebugUnitTest/`）。
- `lintDebug`：0 errors。
- `assembleDebug`：构建通过。

## 3. 真机证据

所有功能均已在**尼康 Z6II 真机**验证：

- 相机 Wi‑Fi AP 连接、相册列表、缩略图/预览、原图下载与断线续传
- USB 数据线连接、授权与 PTP/USB 传输
- 遥控拍摄：实时取景、触摸对焦、快门/录像与拍摄参数读写
- 本地图库、本地查看器、本地视频播放与分享/删除

## 4. 外部参考

- PTP/IP：CIPA DC-X005 / ISO 15740
- PTP/USB：PIMA 15740 / ISO 15740
- libgphoto2：`camlibs/ptp2/ptp.h`、`library.c`、`usb.c`
- 社区项目：[N-link](https://github.com/cloud804d/fork_Wan-1230_N-link)（MIT）、[ZENCHE](https://github.com/Tauber01/ZENCHE)、[mmattes/ptpip](https://github.com/mmattes/ptpip)
- Android USB Host API 官方文档
- 尼康官方 SnapBridge 功能说明
