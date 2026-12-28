# 独立审阅结论

日期: 2026-12-28

## 审阅范围

- 连接与会话：`connection/CameraSessionManager.kt`、`discovery/CameraDiscovery.kt`、`discovery/WifiNetworks.kt`
- 协议：`protocol/`（PTP/IP、PTP/USB、数据集、遥控）
- 传输与落盘：`transfer/TransferEngine.kt`、`data/LocalGalleryRepository.kt`
- USB：`usb/UsbCameraManager.kt`、`usb/AndroidUsbPtpPipe.kt`
- 界面与遥控：`ui/`、`remote/RemoteControlManager.kt`

## 检查项

| 检查项 | 结论 |
|---|---|
| 启动时不自动扫描/连接 | 通过：连接由「搜索相机」/「上次连接」/USB 卡片触发 |
| 相机 Wi‑Fi 无互联网时流量走 Wi‑Fi | 通过：socket 优先由匹配 Wi‑Fi `Network.socketFactory` 创建，扫描绑定源地址 |
| PTP 事务串行化 | 通过：命令锁保护事务；传输单 worker 顺序执行 |
| 主线程不做磁盘/网络/MediaStore IO | 通过：会话与传输在 IO 调度器；缩略图与缓存访问在协程/IO |
| 落盘安全 | 通过：`.part` 文件名隔离相机/句柄/大小；`IS_PENDING` 发布后置 0；取消/失败清理临时文件 |
| 权限最小化 | 通过：无存储/定位权限；仅网络、Wi‑Fi 状态与附近 Wi‑Fi 设备权限 |
| 隐私 | 通过：无云端/账号/广告/统计 SDK；协议流量仅本地 |
| 返回键与页面状态 | 通过：查看器返回先收起信息面板；页签返回连接页；已选多选可取消 |
| 遥控互斥 | 通过：传输期间不自动开启取景；调参/对焦/快门/录像串行排队 |
| 包名与工程配置 | 通过：namespace/applicationId 为 `com.seagazer.nikz`，构建与 112 项测试通过 |
