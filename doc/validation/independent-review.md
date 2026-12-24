# 独立审阅记录

日期: 2026-12-21。审阅方式: 只读视角（独立子代理，仅阅读/检索/只读命令，不修改文件），对代码与文档做交叉核对。审阅快照: 提交 `b7aac0b` 之后（审阅过程中作者继续提交了少量文档/权限修复）；审阅完成后作者逐项修复并回归。

> **拓扑更正说明 (user, 2026-12-21)**：本次独立审阅发生在用户纠正主流程之前，审阅时文档以「手机热点 + 相机 STA」为主路径。随后用户明确正确流程为「相机开启 Wi‑Fi 连接（显示 SSID/密码）→ 手机连接相机 Wi‑Fi → 打开 App」，已按 ADR-010 更新引导、发现/默认 mock、验证与全部文档，并在模拟器上以默认相机 AP 风格 mock 重新跑通主路径（`validation-report.md` §4.1–4.4）。本文件保留审阅快照；其中 15 项代码/文档发现不因拓扑变化而失效，均已修复或降级记录。拓扑更正后的最终 APK 为 63,182,140 字节 / SHA-256 `336e2ff8…`（见 `validation-report.md` §1）；文中提到的 30 项测试、`341cdf70…` 等均为审阅当时值。

## 1. 审阅范围

- 文档：`README.md`、`doc/context/*`、`doc/plan/design.md`、`doc/registers/*`、`doc/validation/validation-report.md`、`tools/mock_camera/README.md`。
- 代码：`protocol/`、`connection/CameraSessionManager.kt`、`transfer/TransferEngine.kt`、`discovery/CameraDiscovery.kt`、`data/*`、`MainViewModel.kt`、`ui/*`。
- 构建产物与日志/截图：APK 指纹、审阅时的 30 项测试结果、mock 日志与截图内容一致性。

## 2. 审阅发现与处置

| 编号 | 级别 | 发现 | 处置 | 状态/证据 |
|---|---|---|---|---|
| R-01 | Critical | `.part` 文件名为 `<handle>_<name>.part`，不含相机标识/大小；`TransferEngine` 信任 `existingBytes` 并在 `existing >= size` 时直接发布。另一台相机/另一张卡复用相同句柄与文件名时可能把旧数据当作已完成或追加错位 | 临时文件名改为 `<cameraKey>_<handle>_<size>_<safeName>.part`；`DownloadSinkFactory.open(cameraKey, media)` 传递相机 key；启动清理超过 14 天的 `.part` | 已修复（`LocalGalleryRepository.kt`、`TransferModels.kt`、`TransferEngine.kt`）；单测通过；最终直读 E2E 下载/发布/断点续传正常（`logs/final-direct-e2e.log`） |
| R-02 | High | 重连期间新 transport 若在 `loadDeviceInfo/listMedia` 时掉线，`onLinkLost` 触发 `handleLinkLost` 取消正在运行的 `autoReconnectJob`（自身），并把 `activeTransport` 置空，导致新 job 直接退出、状态卡在 `Reconnecting` | 重连循环改用局部 transport/client，只有 `finishConnected` 成功后才发布为 `activeTransport`；`handleLinkLost` 不再取消运行中的重连 job；重连中的掉线由循环内 catch 关闭临时 transport 并重试；新 job 取得锁后复核 `activeTransport !== lost` | 已修复（`CameraSessionManager.kt`）；代码审阅 + 全套测试 + 最终 E2E 重连续传通过（§4.6）。真机弱网下长链路重连仍属 L4 |
| R-03 | High | `disconnect()` 不进 `connectMutex` 且是主线程阻塞关闭；`finishConnected` 会把 `manualDisconnect` 复位；在途握手/重连可能在断开后把状态改回 `Connected`；`CloseSession` 可阻塞 UI 约 950 ms | `manualDisconnect` 不再在 `finishConnected` 清零；`connectLocked`/`reconnectInternalLocked`/`confirmPairing` 在挂起点后检查并静默中止；`disconnect()`/`cancelPairing()` 立即置状态与清引用，socket 关闭放到 IO 协程 | 已修复（`CameraSessionManager.kt`）；模拟器验证手动断开 5 秒无新 `InitCommand`（4→4）且停留连接页（§4.6） |
| R-04 | High | 缺少 `doc/validation/independent-review.md`，但 README/requirements/charter 已链接/列为交付物 | 新增本文件，记录全部发现与处置 | 已补齐 |
| R-05 | High | 验证报告自相矛盾：声称 lint 通过但 §6 写「未执行正式 lint」；最终哈希/冒烟声明缺少对应证据文件；截图均来自 20:37 旧构建 | 修正 §6；新增 `logs/final-apk-smoke.txt` 与 `logs/final-direct-e2e.log`；更新最终 APK 大小/哈希（63,322,427 字节，`341cdf70…`，20:59）；文档明确截图 01–14 来自 20:37 构建、最终代码由 §4.6 复测覆盖 | 已修复（验证报告/证据登记/README） |
| R-06 | High | 证据 V5 把「打开/分享/删除确认」写成 L3 已验证（截图 08–09 只显示网格/查看器按钮），并引用了不存在的「P7」；验证报告把自动重连写成「~0 秒」而日志有一次 6 秒间隔 | V5 降级为「渲染/按钮存在，系统分享面板、外部打开、删除确认未逐一验证」，改引 P6；§4.4 按日志如实描述（20:34:40/20:35:06 自动重连；20:35:29→35 的 6 秒间隔未单独归因，不做强计时声明） | 已修复（evidence.md、validation-report.md §4.4/§6） |
| R-07 | Medium | 文档声称 MPF 解析有单测但实际没有；`findMainJpegEnd` 在独立 EOI 分支返回 `p-2`（指向 0xFF，少 1 字节）；审阅怀疑 MPF 基准偏移 | 修正为 `p-1`；新增 MPF Entry 表与独立 EOI 单测。MPF Entry 偏移以 TIFF 头（`MPF\0` 之后）为基准，经单测验证与实现一致，无需改动 | 已修复并补测（`DirectPreviewParser.kt`、`PtpDatasetsTest` 13 项；总数 31） |
| R-08 | Medium | 手动断开后切回「连接」页（非手动 IP 时 `found` 为空）会触发自动扫描并重连，违反 R3「手动断开不自动重连」 | 移除 `switchTab(CONNECT)` 中的自动扫描；初始启动仍自动扫描；手动断开后需点「搜索相机」或发现卡片/上次连接 | 已修复（`MainViewModel.kt`）；模拟器验证（§4.6） |
| R-09 | Medium | 已下载照片在「清除已结束」或重启后可被再次入队并生成 `name (1).ext` | `enqueueAndOpen` / `downloadSingle` 先按 `isDownloaded` 过滤；全部已下载时提示且不跳转；部分跳过时提示跳过数量 | 已修复（`MainViewModel.kt`）；模拟器验证 RAW 全选去重（数据操作 1→1、提示「所选照片均已下载，无需重复下载」） |
| R-10 | Medium | 配对语义与文档不一致（代码在重连前即记录配对）；`cancelPairing()` 不在互斥锁内，确认/重连中取消可能被覆盖；12 次重连退避约 20.7 秒但每次握手超时未计入，「约 20 秒预算」不准确；确认中界面无取消按钮 | 文档改为「0x935A 成功即记录配对，与相机状态一致」；取消通过 `pairingPrompt` 身份校验 + `manualDisconnect` 中止，并补「取消配对」按钮；重连改为总预算裁剪（配对后 30 / 自动 20 / 传输 25 秒），单次 connect ≤2.5 秒、handshake ≤8 秒，按剩余预算截断 | 已修复（`CameraSessionManager.kt`、`Dialogs.kt`、requirements/design/ADR-008）；编译/单测通过；取消按钮未在模拟器逐步点击 |
| R-11 | Medium | 失败卡提示「请点击重新配对」但该卡片没有该按钮，`needsReset` 未使用 | `FailedCard` 增加「重新配对」按钮，调用 `rePairFailed()`（对上次端点以 manualPairing=true 重开会话先探测 0x952B）；无端点时只显示重新搜索 | 已修复（`MainViewModel.kt`、`ConnectScreen.kt`）；编译通过，未在模拟器逐步点击 |
| R-12 | Medium | ADR-007 仍写「系统返回会退出 Activity」并引用不存在的挂起项 | 更新 ADR-007 影响描述为 `BackHandler` 行为（已在模拟器验证） | 已修复（decisions.md） |
| R-13 | Low | 取消与任务启动/发布竞态：worker 已取到 QUEUED 任务后取消会被覆盖；PUBLISHING 中取消被忽略 | `processTask` 开头与 PREPARING 后检查取消；`publishTask` 发布前检查取消 | 已修复（`TransferEngine.kt`）；单测通过 |
| R-14 | Low | `disconnect()`/`cancelPairing()` 可能在主线程阻塞关闭（CloseSession 最长约 950 ms） | 改为主线程只置标志/状态，socket 关闭派发到 IO 协程 | 已修复（R-03 同一改动） |
| R-15 | Low | 文案/清理：空态仍写「下载所选」；UNKNOWN 模式显示「标准 PTP 模式」；设置文案硬编码 0x9431；清理缩略图缓存未清 `_localThumbs` 且不触发重载；`.part` 无 TTL；若干死代码 | 文案改为「下载 (N)」/三态模式/自动识别文案；缓存清理清空本地 map 并引入 `thumbEpoch` 让网格重载；14 天 `.part` 清理；删除未使用的 `RangeReadResult/RangeOutcome/putPreview/AppPreferences 冗余方法/decodePtpUtf16/isBusy/forgetCurrentPairing/emitMessage`；`.gitignore` 忽略 `__pycache__` | 已修复（UI/ViewModel/ThumbnailStore/Models 等）；编译/单测通过；清理按钮未在模拟器点击复测 |

## 3. 保留的已知边界（不作为缺陷修复，转入挂起/限制）

- **真机 L4 缺口**（P1）：审阅确认所有验证止于模拟器 + 模拟相机；真实机身/固件/热点吞吐、配对码实际形态、AP 接口源地址绑定、真实 NEF 结构仍待真机验证。README、证据与验证报告均已明确，不得越级声称。
- **后台下载**（P2）：仍无 ForegroundService；传输中切后台/锁屏可能被系统冻结，依赖 `.part` 重试续传。
- **本地查看器的打开/分享/删除确认**：按钮与布局已存在并有截图，但系统分享面板、外部应用跳转、删除确认未在模拟器逐项点击（V5 已降级）。
- **失败卡重新配对、配对确认中取消、缓存清理重载**：由代码/编译/单测覆盖，未在模拟器逐步点击；后续真机验收清单已列入相关观察点。
- **非目标**：BLE、自动 2MP、遥控/实时取景、云、多相机、相机 AP 专用引导（P3/P4）。
- 其余非阻断 lint 警告（版本更新、KTX 建议、Modifier 参数顺序、`mipmap-anydpi-v26` 目录可合并等 14 项）保留，不阻断交付。

## 4. 审阅结论

- 审阅发现的 1 项 Critical、5 项 High、6 项 Medium、3 项 Low 均已完成修复或明确降级/转挂起；修复后重新执行 31 项 JVM 测试（全绿）、lint（0 errors）、Debug 构建、模拟器直读重连续传/手动断开/已下载去重/最终 APK 冒烟。
- 在**模拟器 + 模拟相机**范围内，文档与实现一致、证据级别标注诚实；**真机与真实性能仍未验证（L4 挂起）**，交付说明已保持该边界。

---

## 5. 2026-12-22 USB 连接增量独立审阅（R22 / ADR-016）

审阅方式：对 USB 增量（PtpTransport 抽取、`PtpUsbConnection`/`PtpUsbPipe`、`usb/UsbCameraManager`+`AndroidUsbPtpPipe`、`CameraState`/`CameraSessionManager`/`MainViewModel`/`ConnectScreen` 改动、测试 `MockUsbPtpCamera`/`PtpUsbConnectionTest`）做只读独立审阅，重点检查 PTP/USB 容器帧、会话生命周期、并发与 Android USB Host 用法、对既有 Wi‑Fi 路径的回归风险；随后逐项核实并修复。审阅确认：12 字节小端容器、OpenSession txid 0、txid 校验、0x201E 重试、错误响应无数据阶段、分片 bulk IN 缓冲、声明长度/maxBytes 校验、单次 `onLinkLost`、16 KB 分块、`FLAG_MUTABLE`/`RECEIVER_NOT_EXPORTED` 授权、Wi‑Fi 配对跳过逻辑均正确；文档与实现一致、证据级别未越级。

| 编号 | 级别 | 发现 | 处置 | 状态 |
|---|---|---|---|---|
| UR-1 | High | `AndroidUsbPtpPipe.close()` 持有 `ioLock` 等待在途 `bulkTransfer`（超时 10–30 s）；`PtpUsbConnection.failLink` 同步 `pipe.close()`，而 `MainViewModel` 拔出广播收集器在主线程调用 `session.onUsbDeviceDetached`，`session.connect` 也在主线程调用 `closeActiveTransport(graceful=true)`（USB `rePair` 等价重连时）→ 主线程可能被阻塞（ANR 风险） | 拔出事件收集切到 `Dispatchers.IO`；`CameraSessionManager.connect()` 整体在 `Dispatchers.IO` 执行（关闭旧传输/CloseSession 不再在主线程）；显式拔出时 `handleLinkLost` 直接置 Failed（不再启动自动重连接触管道）；`PtpUsbConnection.open()` 置于 `commandLock` 内避免与并发 `close()` 交错 | 已修复（`MainViewModel.kt`、`CameraSessionManager.kt`、`PtpUsbConnection.kt`） |
| UR-2 | Medium | 接口识别只看 class 6/subclass 1，未校验 protocol=PTP，且尼康 VID 回退接受任意带批量端点的接口（可能误选 mass storage 等）；`connectUsb(null)` 取列表首个设备 | Still Image 需 `class 6 & subclass 1 & protocol 1 (PIMA 15740)`；尼康回退仅允许 class 6 或 vendor-specific (0xFF) 且带批量 IN/OUT 的接口；`UsbCameraManager` 排序与 `connectUsb(null)` 均优先尼康设备 | 已修复（`UsbCameraManager.kt`、`MainViewModel.kt`） |
| UR-3 | Medium | 序列号不可得时 `cameraKey` 回退到设备路径 `/dev/bus/usb/BBB/DDD`，重新插拔/换口后 key 变化 → 缩略图缓存、已完成去重、`.part` 续传孤立 | 回退改为稳定材料：`usbSerial ?: displayName ?: usbDeviceName`（`UsbCameraIdentity.guid(vid, pid, …)` SHA‑256 截 16 字节）；同步更新设计/ADR/需求/README | 已修复（`CameraSessionManager.kt` + 文档） |
| UR-4 | Medium | USB 授权结果广播若丢失/设备拔出，`pendingPermissions` 与 `_usbPendingDeviceId` 不会清理，UI 永久停在「等待 USB 授权…」 | `ACTION_USB_DEVICE_DETACHED` 时取出挂起回调并回调 `false`；`requestPermission` 加 60 秒超时（按回调对象身份 `remove(key, callback)` 防误删新请求）；拒绝/超时/断开统一提示「未获得 USB 访问授权或设备已断开」 | 已修复（`UsbCameraManager.kt`、`MainViewModel.kt`） |
| UR-5 | Low | `WiFiPerfLock` 采集器以 `Connected` 状态判断是否 Wi‑Fi；链路丢失进入 `Reconnecting` 时下一次传输快照（RETRYING）会提前释放 Wi‑Fi 低延迟锁 | 改为按当前会话端点判定（`session.lastEndpoint?.isUsb == true` 不获取，否则传输中保持） | 已修复（`MainViewModel.kt`） |
| UR-6 | Low | `writeTimeoutMs` 构造参数未使用；`open()` 未持命令锁；显式拔出触发必然失败的 4 次重连（约 9.5 s）延迟错误卡 | `sendCommand` 使用 `min(timeout, writeTimeoutMs)`；`open()` 纳入 `commandLock`；显式拔出（消息含「已断开」）在 `handleLinkLost` 直接 Failed 并保留 USB 提示（传输 I/O 异常仍走自动重连） | 已修复（`PtpUsbConnection.kt`、`CameraSessionManager.kt`） |

修复后回归：`./gradlew :app:testDebugUnitTest` 58/58 通过、`assembleDebug` 与 `lintDebug`（0 errors / 14 warnings / 1 hint）通过（最终 APK 数值见 `validation-report.md` §4.12 / `evidence.md` V17）。保留边界：USB 真机 L4 未验证（P7/B6），模拟器无法直通 USB PTP 相机；`UsbCameraManager` 的 Android USB Host 真机路径仍只有编译与走查证据。

---

## 6. 2026-12-22 遥控控制增量独立审阅（R23 / ADR-017）

审阅方式：对遥控增量（`PtpTransport.dataOut` 与 PTP/IP、PTP/USB 两处实现；`PtpConstants` 新操作码/属性码/错误码；`protocol/RemoteControl.kt` 的 DevicePropDesc / LiveViewFrame / ShutterValues / RemoteValues / RemoteControlClient；`NikonCameraClient` 与 `CameraSessionManager` 遥控 API；`remote/RemoteControlManager.kt` 状态机；`ui/RemoteControlScreen.kt` 与 `NikonStRoot`/`MainViewModel` 接线；`MockNikonCamera`/`MockUsbPtpCamera`/`tools/mock_camera/mock_camera.py` 与测试/文档）做只读走查，并核对「假设 vs 结论」「证据级别」「文档与实现一致性」「作废/过期表述」。审阅确认：data-out 两种传输的线格式与公开依据（E15）一致；快门双源写入 + 回读确认逻辑成立；拍摄 `0x2006`/`0x2005` 回退链路与忙重试正确；帧循环操作优先、拍摄保护窗口、世代计数与离开/断开/重连清理无状态回写竞态；传输互斥、Wi‑Fi 锁与屏幕常亮条件一致；UI 只读/忙碌/空态与错误映射符合 R23；文档均标注 L3 与真实 Z6II L4 未验证（P8/B7），未越级。

| 编号 | 级别 | 发现 | 处置 | 状态 |
|---|---|---|---|---|
| RR-1 | Medium | E2E 中发现：初始实现让取景框宽高比跟随每帧 JPEG（`frameAspect`），mock 循环播放不同宽高比预览帧时取景框高度与下方按钮位置持续变化，点击「录制」多次落空（mock 日志无 `NikonStartMovieRecInCard`） | 取景框改为固定 3:2 + `ContentScale.Fit`，`RemoteUiState` 移除动态 `frameAspect`，仅更新帧位图；重新构建后在模拟器完成全流程 E2E（截图 44–53） | 已修复并复测（§4.14、`screenshots/44`–`53`） |
| RR-2 | Low | 若拍摄请求在离开遥控页后才完成，`capturedSinceOpen` 未清理，后续进入/离开遥控页可能多触发一次相册刷新 | `doCapture` 在代际不匹配的成功分支中先复位 `capturedSinceOpen=false` 再延时 1.5 s 触发一次 `onCaptured()` | 已修复（代码走查 + 编译/67 项测试） |
| RR-3 | Low | `MainViewModel` 用 `combine(transfer.snapshot, remoteControl.state)` 驱动 Wi‑Fi 低延迟锁，而实时取景每帧都会更新 `remoteState`（~8–10 次/秒），导致每帧都调用 acquire/release（虽幂等但多余同步调用） | 组合流增加 `distinctUntilChanged()`（按 `isTransferring || liveViewActive` 布尔值去重） | 已修复（编译/测试通过） |
| RR-4 | Low | `RemoteControlManager.runLiveView` 在 `0x9201` 启动失败进入 ERROR 时未复位 `entered`；走查确认 `enter()` 仅在 `entered && (STARTING || LIVE)` 时早退，ERROR 下重试可正常重新进入，`leave()` 的 `wasActive`/停止调用也无害——无功能影响 | 保留现状并记录；若后续增加「自动重连后自动恢复」再统一清理状态标志 | 保留（已核实无缺陷） |
| RR-5 | Info | 真实 Z 机身遥控下 `0x500D` 可能只读/被忽略（E15），若只依赖标准属性会静默失败 | 已实现 `0x500D` + `0xD100` 双源下发与 5% 容差回读确认；`MockNikonCamera` 增加 `0x500D` 只读时经 `0xD100` 写入成功的集成测试；`RemoteControlTest` 覆盖 1/125、1/800、1/2.5、30s 等打包往返 | 已覆盖（L3；L4 待真机） |
| RR-6 | Info | DeviceInfo 操作列表在 PTP/IP 可能受限（E2），若据此拦截会误隐藏功能 | 遥控不依赖 `supportsOp` 预判：属性经 `0x1014` 失败自动隐藏，操作按错误码提示（`0x2005/0x200F/0x200A/0x201C/0x2019/0xA002/0xA004/0xA00B` 中文映射） | 已覆盖（单测/集成测试） |
| RR-7 | Info | Python mock 的实时取景帧为循环播放的 `media/prev_*.jpg`（真实 JPEG 但宽高比不固定、非 Z6II 实时取景分辨率/帧率），仅用于联调 | 文档（`tools/mock_camera/README.md`、调研、验证报告）明确标注；App 固定 3:2 + Fit 允许黑边；不据此声称真机帧率/画质 | 已记录边界 |

保留边界：真实 Z6II 的相机 Wi‑Fi AP / USB 遥控行为、帧率/分辨率、触摸坐标精度、录像前置条件与属性标签映射未实测（L4 挂起 P8/B7，`real-camera-checklist.md` §8）；未对 SnapBridge 抓包；B 门长曝光、间隔/延时摄影、对焦峰值等未在本增量范围。审阅结论：在**模拟器 + 模拟相机 + 单元/集成测试**范围内，遥控增量的实现与文档一致、证据级别标注诚实；真机行为保持「未验证」。

---

## 7. 2026-12-22 反馈第 7 轮独立审阅（R24 / ADR-018）

审阅方式：对照 `requirements.md` R24、`design.md` §3.6/§6.2、ADR-018 与代码走查 `protocol/RemoteControl.kt`（`NormalizedRect`、`parseLiveViewFrame`/`parseActiveAfArea`）、`remote/RemoteControlManager.kt`、`ui/RemoteControlScreen.kt`（`fitRect`/`normalizeTap`/`AfBoxOverlay`/`PropertyWheelRow`/`ParameterWheel`/`centeredIndex`）、`ui/ConnectScreen.kt`、`MainViewModel.kt`、`CameraSessionManager.kt` 与单元测试/模拟器 E2E 结果（§4.15、V19）。

| 编号 | 级别 | 发现 | 处置 | 状态 |
|---|---|---|---|---|
| R24-1 | High（已修复） | 首版 `ParameterWheel.centeredIndex` 用 `viewportWidthPx/2` 对比 `LazyListItemInfo.offset`；实测 LazyList 的 item offset 相对内容起点（content padding 之后），导致初始状态判后一项居中并立即误写 `0x500E -> 4`、高亮落在相邻项 | 改为内容坐标 `itemWidthPx/2`（居中项 offset≈0）判定；模拟器复测进入遥控页无 `SetDevicePropValue`，居中高亮与当前值一致（§4.15） | 已关闭 |
| R24-2 | Medium（已修复/缓解） | 帧头 AF 区块版式来自 N-link 对官方 App 的逆向与公开测试样例（v1 512 B/42 槽、v2 1024 B/64 槽、43–46/48+ 字段）；若某固件字段不同，可能解析出异常框 | 解析侧校验 count/selected/tracking 与区域是否越出 whole 域，失真槽位丢弃；解析不到回退本地点击点框（不阻塞对焦）；真机复测项已写入 `parked.md` P8 与 `real-camera-checklist.md` RC-R2（记录帧头前 64 字节） | 已缓解，待 L4 核对 |
| R24-3 | Medium（已确认） | 点击归一化依赖帧位图宽高；`pointerInput` 若捕获陈旧 frame 会在帧比例变化时偏差 | `pointerInput` 以 `frame.width/frame.height` 为 key，帧尺寸固定时重启一次，实际测试跨 4 种宽高比帧坐标与 fit 预测一致；模拟器 E2E 验证黑边点击忽略 | 已关闭 |
| R24-4 | Low（已确认） | 滚轮提交以 `choice.value != currentValue` 判重；相机当前值不在选项列表时若直接显示首项会导致用户无意写入 | 引入合成首项（value=当前 raw，label=当前文本），回选合成项不触发写入；写入失败由整组重读 + `busy` 变化使滚轮回弹 | 已关闭 |
| R24-5 | Low（注意） | `busy` 期间禁用滚轮但保留其状态；相机写入完成后 `currentIndex` 更新，若用户在上一次写入后反方向滑动，`snapshotFlow` 的停止事件只在滚动结束时触发 | 走查 `setProperty` 在 `busyProperty != null` 时直接 return，UI 在 `busy` 时 `userScrollEnabled=false`，不会并发写；成功后新值居中已在 E2E 验证 | 已关闭 |
| R24-6 | Info | 连接页去除 IP/端口/VID:PID 仅改了展示；发现/连接/日志逻辑依赖的 host/port 与 USB 端点保持不变 | 检查 `CameraEndpoint`/发现/会话均未改动地址使用；调试日志（`NikonSt`）仍输出 host:port 便于真机排查 | 已关闭 |
| R24-7 | Info | USB 相机卡片副标题移除仅能通过编译/走查验证（模拟器无 USB PTP 设备） | 文档与局限中明确标注「仅代码/编译验证」，未声称真机/模拟器截图验证 | 已记录 |

保留边界：真实 Z6II 上 `0x9205` 落点与机身 AF 框是否重合、实时取景帧头 AF 区块实际取值（若与公开版式不同自动回退点击点框，需按真机日志调整）、行内滚轮在真机 PTP 写入耗时下的禁用/回弹观感均未实测（L4 挂起 P8）；USB 卡片副标题移除仅代码/编译验证；仅浅色主题验证滚轮视觉。审阅结论：本轮在**单元/集成测试 + 模拟器 + 自研 mock** 范围内实现与文档一致、证据分级诚实；真机对焦对齐与手感保持「未验证」。

## 8. 2026-12-22 反馈第 8 轮独立审阅（R25 / ADR-019）

审阅方式：对照 `requirements.md` R7/R8/R15/R25、`design.md` §3.5/§3.6/§4.2/§6.2、ADR-019 与代码走查 `ui/ConnectScreen.kt`、`ui/CameraGalleryScreen.kt`、`ui/NikonStRoot.kt`、`ui/ViewerScreen.kt`（`LocalVideoPage`）、`ui/RemoteControlScreen.kt`（`ParameterDialRow`/`ParameterDial`）、`ui/UiFormat.kt`（`formatVideoTime`）、`MainViewModel.kt`（`isDownloaded`/`deleteLocal`/`refreshLocal`/选择清理），以及模拟器最终构建 E2E 结果（§4.16、V20、截图 59–67）。

| 编号 | 级别 | 发现 | 处置 | 状态 |
|---|---|---|---|---|
| R25-1 | Medium（已修复） | 暂停态中央播放按钮为非点击 `Surface` 时，命中测试拦截画面点击，导致点击画面中央无法恢复播放（仅底部按钮有效）；E2E 中复现 | 中央 `Surface` 改为 `Surface(onClick = { togglePlayback() })`；最终构建复测点击中央播放按钮恢复（0:03→0:05） | 已关闭（L3） |
| R25-2 | Medium（已修复） | 已下载格 `combinedClickable(onLongClick = null)` 时，长按会被 Android 回落成点击并直接打开查看器（不满足"长按无动作"预期，且误触打开） | 已下载格 `onLongClick = ({})` 空操作并去除长按标签；E2E 复测长按停留在网格、无选择栏、未打开查看器 | 已关闭（L3） |
| R25-3 | Medium（已修复） | 仅以 `localMedia` 判定已下载时，下载完成→本地列表刷新之间的窗口会把已保存项短暂显示为可下载，`downloadSingle`/`enqueueAndOpen` 可能移除刚完成的记录并重复入队（唯一文件名会生成 ` (1)` 副本） | `isDownloaded` 改为「本地副本或当前 COMPLETED 任务记录」；`refreshLocal` 在查询前快照已完成任务、查询后清理本地缺失的完成记录（避免发布/查询竞态误删）；`deleteLocal` 即时移除对应记录；最终构建复测全选 5/7、删除本地后恢复可勾选并重下成功 | 已关闭（L3） |
| R25-4 | Info | 「USB 已连接时隐藏 Wi‑Fi 副标题/提示」依赖 `CameraState.Connected.endpoint.isUsb`，模拟器无 USB PTP 设备无法做 UI 实拍 | 仅代码/编译走查验证（L2），文档与证据中显式标为未实测，真机核对项写入 `real-camera-checklist.md` §9 与 `parked.md` P7 | 已记录 |
| R25-5 | Info | 拨盘几何常量（108 dp 半径、14° 步进、26 dp/档）与点击刻度角度换算仅在模拟器 + mock 上验证；真实相机 PTP 写入耗时、拒绝回滚与手感未知 | 设计/证据/报告均标注 L3 与 L4 待测（P8），未声称真机手感；`LaunchedEffect(currentIndex,busy)` 回弹路径在代码走查中覆盖 | 已记录 |
| R25-6 | Info | 本地视频 E2E 使用 `/tmp` 临时 mock 副本（追加 `BUNNY_TEST.MP4` 条目 + 10 s Big Buck Bunny H.264 样本）与 `screenrecord` 0 时长样本验证；仓库 `tools/mock_camera` 未改动；真实 Z6II 视频编码（MP4/HEVC/高码率/音频）未测 | 临时 mock 不入库；日志 `logs/feedback8-video-mock.log` 保留；限制写入 §4.16/§6/V20 | 已记录 |
| R25-7 | Info | 已下载判定不再读取 `completedIds` Flow；`NikonStRoot` 底部栏与 `CameraGalleryScreen` 需同时收集 `localMedia` 与 `transferSnapshot` 才能实时重组 | 走查两处均收集两路状态并作为 `remember` key；`MainViewModel` 删除未使用的 `completedIds` 属性与相关 import；编译/lint 通过 | 已关闭 |

保留边界：真实 Z6II 上拨盘写入耗时/禁用/回弹与点刻度手感、真实相机视频在 `VideoView` 的解码与拖动定位、USB 已连接时连接页文案均为 L4 未实测；视频播放器基于系统 `VideoView`（不新增依赖），仅验证模拟器 H.264 640×360 样本。审阅结论：本轮在**单元测试 + 模拟器 + 自研 mock** 范围内实现与文档一致、证据分级诚实；真机体验项保持「未验证」。

## 9. 2026-12-25 反馈增量独立审阅（R30 / ADR-024）

审阅方式：对照 `requirements.md` R30、`design.md` §3.5/§6.2/A21、ADR-024 与代码走查 `MainViewModel.kt`（USB 相机列表 collector、`startScan` 守卫）、`ui/ConnectScreen.kt`（`usbDetected`/`usbOnly`、搜索相机/上次连接/发现设备/引导卡/失败卡门控与置灰）及模拟器证据（§4.21、V25、截图 89–90、`logs/feedback13-*`）。

| 编号 | 级别 | 发现 | 处置 | 状态 |
|---|---|---|---|---|
| R30-1 | Medium（已确认/缓解） | 仅靠 UI 禁用「搜索相机」仍可从其他页签空态「去连接相机」调用 `startScan(autoConnect=true)` 触发 Wi‑Fi 扫描；若扫描在 USB 插入时已在进行，还可能 `onDiscovered` 自动连上 Wi‑Fi | `MainViewModel` 在 `usbCamera.cameras` 空→非空时取消 `scanJob`/mDNS/`autoConnectKey` 并重置 `_discovery`；`startScan` 在 `_usbCameras` 非空时直接返回；E2E 从相机空态点「去连接相机」复测无扫描状态 | 已关闭（L3） |
| R30-2 | Medium（已确认） | 上次连接 OutlinedCard/发现设备卡禁用后，内部显式 `primary` 色的 History 图标与「快速连接」/「连接」文字不会自动置灰 | 显式颜色按 `enabled` 切换为 `onSurface.copy(alpha = 0.38f)`；临时 stub 构建截图 89 与 uiautomator 节点核对整卡视觉与 `enabled=false` | 已关闭（L3 stub） |
| R30-3 | Info | 模拟器无法接入 USB PTP 相机，视觉态通过临时本地注入假 `UsbCameraDevice` 的构建核对，代码改动未入库；最终 APK 已 clean 重建且 dex 内无 stub 字符串 | 文档/证据/报告中将截图 89 明确标注为临时 stub 构建、截图 90 为还原后的最终干净 APK；真机核验项写入 `real-camera-checklist.md` §14 与 `parked.md` P7 | 已记录 |
| R30-4 | Info | 未在 `connectTo` 一刀切拦截 Wi‑Fi，以免影响已建立 Wi‑Fi 会话的自动重连/重新配对；USB 插入时正在进行的 Wi‑Fi 连接尝试会被 `scanJob.cancel()` 终止，但已建立会话保持 | 符合「锁定连接入口、不打断现有会话」的边界；重访条件已写入 ADR-024 | 已记录 |
| R30-5 | Info | 失败卡 Wi‑Fi 操作的禁用（`FailedCard(..., usbDetected)`）仅走查/编译覆盖，未在模拟器构造失败态 + USB 检测组合截图 | 文档与 §4.21 局限中明确标注，未声称已实测 | 已记录 |

保留边界：真实 USB 相机插入/拔出的检测时序、置灰/恢复、失败卡 Wi‑Fi 按钮禁用与仅充电线是否被误识别为 PTP 设备均未在真机验证（L4，见 `real-camera-checklist.md` §14）。审阅结论：本轮在**编译/90 项测试 + 模拟器（临时 stub 构建与干净 APK 回归）**范围内实现与文档一致、证据分级诚实；真机 USB 检测锁定保持「未验证」。

## 10. 2026-12-25 反馈第 11 轮独立审阅（R31 / ADR-025）

审阅方式：对照 `requirements.md` R31 与 §3.4、`design.md` §3.6/§6.1/§6.2/§6.3、ADR-025 与代码走查 `ui/NikonStRoot.kt`、`ui/CameraGalleryScreen.kt`、`ui/LocalScreen.kt`、`ui/GridScrollbar.kt`、`ui/GridScrollbarGeometry.kt`、`ui/Theme.kt`、`protocol/RemoteControl.kt`（`ExposureModeRules`/`loadProperties`/`setStandard`/`setShutter`）、`remote/RemoteControlManager.kt`（`opLock`/`setProperty`/`tapFocus`/`afDrive`/`doCapture`/`toggleRecording`）、`ui/RemoteControlScreen.kt` 及模拟器证据（§4.22、V26、截图 91–100、`logs/feedback14-*`）。

| 编号 | 级别 | 发现 | 处置 | 状态 |
|---|---|---|---|---|
| R31-1 | Medium（已确认/已缓解） | 只用客户端模式表锁定快门/光圈；若某固件在 A/S/P/AUTO 下实际允许写自动槽位，客户端会「过度锁定」；反之若对 ISO/EV/白平衡也返回 0x200F，本轮未纳入模式规则 | 规则限定为摄影语义确定的快门/光圈槽位，ISO/EV/白平衡继续听相机 GetSet；过度锁定可点「刷新」或切模式后恢复；其余固件差异写入 A22、P8 补充与 checklist §15 F14-R4 待真机核对 | 已记录（L4 待测） |
| R31-2 | Medium（已确认） | `opLock` 无超时：若相机对某次写入长时间不返回，排队在后的对焦/拍摄会等待；取消依赖传输层超时/链路断开触发 `leave()`/`abort()` 取消协程 | 与既有 `PtpTransport` 锁与超时机制一致，未在应用层重复计时；`capturing/focusing/movieBusy` 状态立即置位、UI 有明确反馈；限制与重访条件写入 ADR-025 与 §4.22 | 已记录 |
| R31-3 | Info | 滚动条几何按 `layoutInfo.totalItemsCount`/`visibleItemsInfo.size` 估算，日期标题（占满整行）与格子按同一权重计数，比例是近似值；未做数千项图库测试 | 36 项相机/本地图库实测 thumb 位置/长度合理且滚动停止淡出；纯函数单测覆盖边界；大图库近似精度写入 §4.22 局限与 ADR-025 重访 | 已记录 |
| R31-4 | Info | `AutoHideScrollbar` 在 `Canvas` 绘制阶段读取 `layoutInfo`/`firstVisibleItemIndex`/`firstVisibleItemScrollOffset`，避免组合期读高频状态（lint 未新增 `FrequentlyChangingValue` 警告）；滚动条不挂手势、不可拖动，仅作位置指示 | 设计即指示型（用户要求「自动隐藏的滑动条」）；已用像素扫描确认显隐与位置；如需可拖动可后续迭代（ADR-025 备选 e） | 已记录 |
| R31-5 | Info | 截图 91–99 采集自最终一处无障碍文案调整前的构建（`RemoteControlScreen` 旋钮锁标 `contentDescription` 由固定「只读」改为 `lockReason ?: "只读"`）；最终干净构建（SHA-256 `aff27f1e…`）补测了 A 档锁标文案（截图 100）与两份网格返回位置（`feedback14-final-scroll-check.txt`） | 最终 APK 已实测覆盖本轮四项改动的关键路径，其余网格/滚动条代码在最终构建中未改动；文档如实标注截图 91–99 与最终构建的差异仅该一行语义文案 | 已关闭（L3） |
| R31-6 | Info | 模拟器 E2E 仅在浅色主题验证；深色主题下滚动条 `onSurfaceVariant` 55% 对比度与网格间距未另截屏；写入延迟用 `/tmp` mock 副本实现（未入库） | 主题颜色取自 MaterialTheme 令牌，深浅主题同源；延迟写仅用于放大写入窗口，仓库 mock 已同步模式拒绝逻辑；限制写入 §4.22 与 V26 | 已记录 |

保留边界：真实 Z6II 各拍摄模式与 `ExposureModeRules` 的一致性、真实 0x200F/0xA004 行为、长写入后排队的对焦/拍摄体验、真机滚动条与间距观感均未在真机验证（L4，见 `real-camera-checklist.md` §15）。审阅结论：本轮在**96 项单测 + 模拟器（浅色、36 项扩展 mock、延迟写 mock）**范围内实现与文档一致、证据分级诚实；真机行为与手感保持「未验证」。
