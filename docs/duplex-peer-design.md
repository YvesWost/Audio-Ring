# v2 对等架构改造说明（0.5.0）

本文记录 0.4.x → 0.5.0 的架构改造：从"Windows 固定服务端 + 手机主动连接"
改为**每端可选监听/连接、连上后双向对等传输**。不兼容旧版协议。

## 1. 改造动机

旧版把"服务端"语义写死在协议和代码里：

- 命令表（GET_FORMAT / START_PLAY / START_CAPTURE）默认 Windows 采集、手机播放；
- 上行（手机 → PC）要另开一条 TCP，用 CMD_START_CAPTURE 单独协商；
- 4 字节 UDP 绑定包兼作 NAT 保活，方向单一；
- MFC 只有"启动服务器"，Android 只能填对端地址主动连。

两台同系统设备（PC↔PC、手机↔手机）无法互为音源。v2 把角色降级为
"谁绑端口、谁拨号"，握手之后完全对称。

## 2. 协议要点（详见 protocol.md）

- HELLO/HELLO_ACK 握手：magic "ASHR"、version=2、role、caps、mtu；
  双方先写后读，5 秒看门狗。
- 流由**接收方**发起：STREAM_SETUP（携带自己分配的 recv_id 和 UDP 端口）→
  ACCEPT → 采集格式就绪后 STREAM_START（实际格式）→ UDP 推流。
- 一条 TCP 会话可同时承载两个方向的流，全双工。
- 心跳双方各 3 秒一发，任何入站消息刷新活性，6 秒无流量判断开。
- UDP 头 16 字节不变；纯头包 = PING（每 6 秒），取代 4 字节绑定包。
- 拨号端指数退避重连 1/2/4/8/15 秒，会话稳定超过 30 秒重置。
- 一个监听端可接多个对端：下行扇出；上行播放设备单占，
  先到先占用，其余 REJECT_BUSY，不影响各自下行。

## 3. server-core（as-cmd）

- `protocol.hpp`：v2 命令表与 wire 结构全量重写。
- `network_manager`：`start_server` 拆为 `start_listen` / `start_connect`；
  `peer_session` 结构管理每对端的双向流；`session_count()` / `is_dialer()`
  供 GUI 状态栏使用。
- `audio_manager`：
  - 采集源显式枚举 `source_t{loopback, device, tone}`（`capture:` 前缀端点
    仍兼容并自动覆盖为 device）；
  - `start_capture` / `stop_capture` 可随流生命周期重启；
  - 格式就绪机制 `publish_capture_format` / `get_capture_format`，
    避免 S_FALSE 静默换格式后把错误格式发给对端；
  - `tone` 测试源（PCM16 48k 立体声递增计数器），无头自测用；
  - `--recv-dump` 落盘收到的裸 PCM；`can_play()`（Windows true / Linux false）。
- Win32 采集循环改用 `sleep_until`（不再依赖 asio timer，避免 ioc 线程
  join 采集线程死锁）；采集失败从 `exit(-1)` 改为抛异常，进程可恢复。
- 播放端新增 `"null"` 虚拟输出（测试静默丢弃）。
- CLI：`--listen` / `--connect` 互斥；`--capture-source`、`--no-send`、
  `--no-recv`、`--recv-dump` 新增；`--bind` 移除。

## 4. MFC（audio-share-server）

- 主面板新增：模式单选（监听/连接）、对端 Host/Port、来源下拉
  （系统音频/麦克风/关闭仅接收）、接收复选框、状态文本（1 秒定时刷新：
  空闲/监听中/连接中/已连接(n)）。
- 配置键：`Network/mode|peer_host|peer_port`、`Capture/source`、
  `Playback/enabled` 新增，旧键沿用。
- 连接模式下自动启动走自动重连，不弹失败框。
- 多语言：新词条已进 `i18n/strings.csv`，`generate_rc.py` 机制不变。

## 5. Android

- `NetClient` + `CaptureClient` 删除，合并为：
  - `PeerProtocol.kt`：与 protocol.hpp 对齐的常量与数据类；
  - `NetworkIO.kt`：v2 线格式读写（命令为纯 int，未知值不会崩）；
  - `SessionManager.kt`：单例，持有全部会话。连接模式单会话 + 退避重连；
    监听模式 accept 循环 + 多会话下行扇出；UDP 单 socket 按 recv_id 分发，
    跟随 NAT rebind；播放/上行各自单占仲裁。
- `AudioPlayer`（media3）改为 SessionManager 的回调宿主：
  STREAM_START 时建 AudioTrack，会话断开自动回收，重连由管理器负责。
- `CaptureService` 不再自建网络连接：FGS 采集 → `SessionManager.sendPcm`；
  会话不在时通过 MediaController 拉起 PlaybackService。
  开关采集通过 `setCaptureActive` 触发重新握手或 STREAM_STOP。
- 首页新增 连接/监听 模式切换；监听模式只填本地端口。
- 权限前置：FOREGROUND_SERVICE_CONNECTED_DEVICE、CHANGE_NETWORK_STATE、
  WAKE_LOCK、ACCESS_WIFI_STATE；PlaybackService 类型
  `mediaPlayback|connectedDevice`。会话期间持 partial WakeLock + WifiLock，
  锁屏继续监听/收发。
- 快捷设置磁贴、开机自启沿用 MediaController 通道，自动跟随新模式。

## 6. 已知边界

- 不做 NAT 穿透，只保证同网段 / VPN（Tailscale、ZeroTier、WireGuard）可达。
- Windows 播放仅 PCM16；Linux 播放仍是 stub（`can_play()=false`，
  只能作为发送端）。
- 基线格式 PCM16 / 48 kHz / 立体声；Android 上行固定此格式。
- 回声：两端互采系统音频会形成循环，用耳机或改采麦克风避免。

## 7. 自测记录（server-core，Windows 无头）

日志与 PCM 在 `server-core/out/selftest/`：

1. listen+connect 双向 tone：两端 recv-dump 各 1512276 字节完全一致，
   378069 帧零丢包、计数器连续。
2. 杀监听端 4 秒后重启：拨号端 1→2→4 秒退避后自动恢复收流。
3. 1 监听 + 2 连接：两拨号端都收到下行；第二路上行被 reason=2(BUSY)
   拒绝且不影响其下行。
4. 最后一个接收端断开后监听端自动停采集；连接建立前不采集。

## 8. 增补：角色并行与虚拟麦克风（0.5.0 后续）

- 角色不再互斥。一个设备可以同时在角色层监听一个端点、连接另一个端点：
  - server-core：`network_manager::start_dual(listen_host, listen_port,
    connect_host, connect_port, config)`，拨出腿复用监听 UDP 端口，
    STREAM_SETUP 里通告的即该端口；`is_listener()` / `is_dialer()` 可同时为真。
  - CLI：`--listen` 与 `--connect` 可同时给出，去掉互斥校验。
  - MFC：模式单选改为两个独立复选框，`Network\listen|connect` 取代
    `Network\mode`（旧键自动迁移）；状态栏合并显示两条腿。
  - Android：`SessionManager` 拆成 listenLeg / connectLeg 两个独立实例
    （各自 scope、socket、会话表），页面拆为 监听 / 接收 / 设置 三页，
    两个开关互不影响；媒体会话只驱动接收腿，采集服务只喂监听腿。
- 防啸叫不强制拦截：监听腿依旧只发不播、接收腿只播不发（结构性防回环）；
  server-core 在 loopback 采集与播放共用同一渲染设备时仅打 warning。
- 虚拟麦克风：Windows 接收端可把收到的音频渲染进已安装的虚拟声卡
  （VB-CABLE / VoiceMeeter / VAC），其他软件在其录音端点（如 CABLE Output）
  上以麦克风形式读到对端声音。播放端点特殊值 `virtual-mic` 自动匹配第一块
  虚拟声卡；GUI 播放列表新增“虚拟麦克风（虚拟声卡）”项，未装驱动时启动即
  提示安装指引。详见 `docs/virtual-mic.md`。