# 调研: 尼康相机遥控拍摄协议

日期: 2026-12-22

## 协议操作码（实现所用）

| 能力 | 操作码 |
|---|---|
| 开始实时取景 | `0x9201 StartLiveView` |
| 结束实时取景 | `0x9202 EndLiveView` |
| 获取实时取景帧 | `0x9203 GetLiveViewImage`（Nikon 帧头 + JPEG） |
| 移动对焦区域 | `0x9205 ChangeAfArea` |
| 驱动自动对焦 | `0x90C1 AfDrive` |
| 释放快门 | `0x9207 InitiateCaptureRecInMedia`，回退 `0x100E InitiateCapture` |
| 录像控制 | `0x9435 ChangeApplicationMode` + `0x920A` / `0x920B` |
| 属性读取/写入 | `0x1014 GetDevicePropDesc` / `0x1015 GetDevicePropValue` / `0x1016 SetDevicePropValue`（data-out） |

## 拍摄参数

| 参数 | 属性码 |
|---|---|
| 拍摄模式 | `0x500E` |
| 快门速度 | `0x500D`（1/10000 s 单位）+ 尼康 `0xD100`（打包分数） |
| 光圈 | `0x5007` |
| ISO | `0x500F` |
| 曝光补偿 | `0x5010` |
| 白平衡 | `0x5005` |

## 实现要点

- 属性枚举与可写标记以相机 `0x1014` 返回为准。
- 快门写入采用 `0x500D` + `0xD100` 双源下发并回读确认。
- 曝光模式控制下不可调的槽位在客户端直接拦截并显示锁标（A 锁快门、S 锁光圈、P/AUTO 锁快门+光圈、M 全开）。
- 实时取景帧头包含显示域/全图域信息与可选 AF 区域回显；点击坐标按 `ContentScale.Fit` 的实际显示图像区域归一化后换算下发。

## 参考资料

- libgphoto2 `camlibs/ptp2/ptp.h` / `library.c` / `usb.c`
- N-link（MIT）遥控实现与协议笔记
- ZENCHE CAMERA_TEST_CHECKLIST
- 尼康官方 SnapBridge 功能说明
