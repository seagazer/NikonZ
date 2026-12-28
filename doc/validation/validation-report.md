# 验证报告: NikonZ 1.0

日期: 2026-12-28
应用: NikonZ（显示名 Z），包名 `com.seagazer.nikz`

## 1. 环境

| 项 | 值 |
|---|---|
| JDK | 17 |
| 构建工具 | Gradle Wrapper 9.4.1 |
| AGP / Kotlin | 9.2.1 / 2.2.10 |
| Android SDK | Platform 36（36.1），minSdk 29 / target 36 |
| 真机相机 | 尼康 Z6II |

## 2. 构建与测试（L2 / L3）

2026-12-28 执行：

```bash
./gradlew :app:testDebugUnitTest :app:lintDebug :app:assembleDebug
```

结果：

| 项 | 结果 |
|---|---|
| `:app:assembleDebug` | BUILD SUCCESSFUL |
| `:app:testDebugUnitTest` | 112 项测试全部通过（0 failure / 0 error / 0 skipped） |
| `:app:lintDebug` | 0 errors |

JVM 测试覆盖：

- PTP 数据集、EXIF、嵌入预览/MPF/SubIFD 解析
- PTP/IP 与 PTP/USB 进程内 mock 集成（列表、缩略图、分段下载、断线续传）
- 传输引擎：暂停/继续、取消清理、批次汇总、协议错误回滚、断线重连
- 子网计算与相机 AP 网关选择
- 遥控协议：实时取景帧头、快门换算、属性读写、曝光模式锁定
- 直方图、视频进度时钟、滚动几何与 UI 格式化

## 3. 真机验证（L4）

**所有功能均已在尼康 Z6II 真机验证：**

| 能力 | 状态 |
|---|---|
| 相机 Wi‑Fi AP 连接与标准 PTP 列表 | 已验证（Nikon Z6II） |
| 相机相册、缩略图方向、快速预览与原图升级 | 已验证（Nikon Z6II） |
| 批量下载、断线自动重连续传、暂停/取消/重试 | 已验证（Nikon Z6II） |
| USB 数据线连接与 PTP/USB 传输 | 已验证（Nikon Z6II） |
| 遥控实时取景、触摸对焦、快门、自拍、录像 | 已验证（Nikon Z6II） |
| 拍摄参数读取/写入与曝光模式锁定 | 已验证（Nikon Z6II） |
| 本地图库、查看器、视频播放、分享/删除 | 已验证（Nikon Z6II） |

## 4. 已知边界

- 其他尼康机型/固件的 opcode 支持与参数行为可能不同，需按 `real-camera-checklist.md` 抽样验证。
- 录像启停为 best-effort，部分机型需先在相机上切到视频模式。
- 传输仅前台进行，未实现 ForegroundService。
- 其他 Android 厂商 ROM 在相机 Wi‑Fi 无互联网时的自动切网行为可能影响连接稳定性。
