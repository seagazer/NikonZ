# 调研: 尼康相机 USB 传输方案

日期: 2026-12-22

## 结论

1. 尼康 Z6II 通过 USB‑C 数据线连接主机后，机身作为 **USB Still Image Capture（PTP）设备**工作（USB 接口类 0x06 / 子类 0x01 / 协议 0x01，尼康 VID `0x04B0`），走标准 **PIMA 15740 / ISO 15740 PTP over USB** 容器协议：12 字节小端容器（length/type/code/txId）+ bulk IN/OUT 端点。
2. PTP/USB 没有 PTP/IP 的 `InitCommand`/事件通道与主机配对流程；`OpenSession` 使用事务号 0，后续事务号递增。
3. Android 侧通过 USB Host API 枚举设备并请求系统授权，`UsbDeviceConnection.bulkTransfer` 单次传输大小有限制，本项目将单次 bulk 调用限制为 16 KB 分块。
4. 协议层复用现有 `NikonCameraClient`、`TransferEngine` 与 UI：USB 连接后相册、查看器、传输与本地图库功能与 Wi‑Fi 一致。

## 实现位置

- `app/src/main/java/com/seagazer/nikz/usb/UsbCameraManager.kt`：尼康/PTP 设备枚举、USB 授权、attach/detach、端点选择
- `app/src/main/java/com/seagazer/nikz/usb/AndroidUsbPtpPipe.kt`：基于 `bulkTransfer` 的 16 KB 分块管道
- `app/src/main/java/com/seagazer/nikz/protocol/PtpUsbConnection.kt`：PIMA 15740 容器与 PTP 事务
- `app/src/main/java/com/seagazer/nikz/protocol/PtpUsbPipe.kt`：管道接口

## 验证

USB 枚举、授权、列表、缩略图、下载、续传与本地图库均已在尼康 Z6II 真机验证。

## 参考资料

- libgphoto2 `camlibs/ptp2/ptp.h` / `usb.c`
- PIMA 15740 / ISO 15740 PTP 规范
- Android USB Host 开发文档
