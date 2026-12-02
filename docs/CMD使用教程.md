# Audio Share CMD 版（as-cmd）完整教程

> 适用于 0.5.0 对等架构版，所有路径均按当前部署位置书写。
> 0.5.0 起每端都可以选择"监听"或"连接"，连上之后双向对等传输，不再有固定的服务端/客户端。协议与 0.4.x 不兼容，两端必须都用新版。

## 0. 文件在哪里

| 用途 | 绝对路径 |
|---|---|
| 主程序 | `E:\Claw\Code\audio-share\dist\bin\as-cmd.exe` |
| 运行时 DLL（必须与 exe 同目录） | `E:\Claw\Code\audio-share\dist\bin\` |
| 源码 | `E:\Claw\Code\audio-share\server-core\src\` |
| 重新编译脚本 | `E:\Claw\Code\audio-share\build-win.cmd` |
| 编译中间产物 | `E:\Claw\Code\audio-share\server-core\out\build\win-ucrt\` |
| 兼容层（MinGW 垫片，勿删） | `E:\Claw\Code\audio-share\dist\deps\` |
| 协议说明 | `E:\Claw\Code\audio-share\docs\protocol.md` |
| 改造说明 | `E:\Claw\Code\audio-share\docs\duplex-peer-design.md` |
| 本教程 | `E:\Claw\Code\audio-share\docs\CMD使用教程.md` |

整个 `dist\bin` 目录可以直接拷到别的电脑用（Windows 10+ x64），不需要装 MSYS2。

日志只输出到控制台，不写文件。要留存就重定向：

```bat
as-cmd.exe --listen -V > peer.log 2>&1
```

## 1. 三步跑起来（电脑放音、手机听）

### 第 1 步：查本机局域网 IP

```bat
ipconfig
```

找 Wi-Fi 或以太网那块，IPv4 地址，例如 `192.168.1.23`。

### 第 2 步：电脑端监听

```bat
cd /d E:\Claw\Code\audio-share\dist\bin
as-cmd.exe --listen
```

看到下面几行就是成功了：

```
[info] tcp listen success on 192.168.1.23:65530
[info] udp listen success on 192.168.1.23:65530
```

窗口不要关，关掉就等于停止。停止按 `Ctrl+C`。
注意：连接建立前不会启动采集，有对端连上才开始采声音。

### 第 3 步：手机连接

手机装 0.5.0 App，首页选"连接"，Host 填 `192.168.1.23`（端口默认 65530），点 ▶。
连上后电脑声音到手机；手机在 设置 → 发送音频 里开麦克风/设备音频，声音也会回到电脑。

## 2. 全部参数

```
as-cmd [选项]
```

| 参数 | 作用 | 默认值 |
|---|---|---|
| `-h`, `--help` | 打印帮助 | — |
| `-v`, `--version` | 打印版本 | — |
| `-l`, `--list-endpoint` | 列出所有音频端点及其 ID | — |
| `--list-encoding` | 列出可用编码 | — |
| `-b`, `--listen [host][:port]` | 监听模式：绑定地址和端口 | 第一个局域网地址 + 65530 |
| `-c`, `--connect <host>[:port]` | 连接模式：拨号对端，断线自动重连（1/2/4/8/15 秒退避） | — |
| `--capture-source <src>` | 发送源：`loopback`（系统音频）/ `device`（麦克风等录制设备）/ `tone`（测试音） | `loopback` |
| `--no-send` | 不采集不发送，只接收 | 关 |
| `--no-recv` | 不播放收到的音频，只发送 | 关 |
| `-e`, `--endpoint <id>` | 指定采集端点 ID | `default` |
| `--encoding <enc>` | 采集编码：`default`/`f32`/`s8`/`s16`/`s24`/`s32` | `default`（16 bit PCM） |
| `--channels <n>` | 声道数，0 = 跟随设备 | `0` |
| `--sample-rate <hz>` | 采样率，0 = 跟随设备 | `0` |
| `--playback-endpoint <id>` | 播放收到音频用的输出设备，空 = 默认；`virtual-mic` = 自动匹配已安装的虚拟声卡（VB-CABLE 等），把收到的声音变成其他软件可见的麦克风输入 | 空 |
| `--recv-dump <path>` | 诊断：把收到的裸 PCM 追加写入文件 | 空 |
| `--mtu <bytes>` | 网络路径 MTU，决定 UDP 分包大小 | `1280` |
| `-V`, `--verbose` | 日志级别开到 trace | 关 |

`--listen` 与 `--connect` 可以单独用，也可以同时用：同时给出时本端在一个端口监听、又主动连接另一个对端，两条腿共享采集与播放配置（拨出腿复用监听 UDP 端口）。例：`as-cmd --listen=0.0.0.0:65530 --connect=192.168.3.2:65530`。

### 三个坑

1. **带值的 `--listen` 必须用等号形式**。写成 `--listen 0.0.0.0` 时后面的值会被当成多余参数忽略，程序仍用默认地址。正确写法：`--listen=0.0.0.0`。`--connect` 没有这个问题，但建议统一用等号。
2. **Windows 下 `--channels`/`--sample-rate` 会被回退**。声卡格式由"声音设置 → 属性 → 高级 → 默认格式"决定，命令行只在 Linux 上生效。
3. **Windows 播放只支持 PCM16**。对端发来的其他编码会被拒绝（日志有 unsupported inbound format）。让对端用默认编码即可。

## 3. 常用场景

### 场景 A：手机当电脑音箱（最常用）

```bat
cd /d E:\Claw\Code\audio-share\dist\bin
as-cmd.exe --listen
```

手机选"连接"，Host 填电脑局域网 IP。

### 场景 B：反过来，电脑当手机音箱

手机 App 首页选"监听"，填端口（默认 65530），点 ▶，并在设置里开"发送音频 → 设备音频"。
电脑端：

```bat
as-cmd.exe --connect=192.168.1.50 --no-send
```

`192.168.1.50` 是手机 IP。`--no-send` 表示电脑只收不发。去掉它则电脑系统声音也会推给手机（注意回声）。

### 场景 C：两台电脑互传

甲机（放音方）：

```bat
as-cmd.exe --listen=0.0.0.0
```

乙机（听音方）：

```bat
as-cmd.exe --connect=192.168.1.23 --no-send
```

双向都要就两边都去掉 `--no-send`，用耳机避免循环回声。

### 场景 D：只共享某个设备（耳机 / 虚拟声卡 / 麦克风）

先查 ID：

```bat
as-cmd.exe -l
```

输出形如：

```
endpoint list:
 * id: {0.0.0.00000000}.{c19f2cc9-...}  name: [Loopback] 扬声器 (Realtek(R) Audio)
   id: capture:{0.0.1.00000000}.{e9aa5a83-...}  name: [Capture] 麦克风 (Realtek(R) Audio)
total: 2
```

`*` 是当前默认设备。带 `capture:` 前缀的是录制端点，不带的是回环（播放）端点。

```bat
REM 共享指定播放设备的系统声音
as-cmd.exe --listen -e "{0.0.0.00000000}.{c19f2cc9-...}"

REM 共享麦克风（capture: 前缀会自动切到 device 源，也可显式写）
as-cmd.exe --listen --capture-source device -e "capture:{0.0.1.00000000}.{e9aa5a83-...}"
```

### 场景 E：一个监听端接多个接收端

```bat
as-cmd.exe --listen=0.0.0.0
```

多台手机/电脑同时 `--connect` 或 App 连接即可，全部都能听到声音。
反向（多个对端往监听端推流）只有第一路被接受，其余提示 BUSY，但不影响它们各自听声音。

### 场景 F：跨网络（Tailscale / ZeroTier / WireGuard）

```bat
as-cmd.exe --listen=0.0.0.0 --mtu 1280
```

对端 Host 填监听端的隧道 IP（Tailscale 是 `100.x.y.z`）。

- 必须绑 `0.0.0.0` 或隧道地址，绑普通局域网 IP 收不到隧道流量；
- MTU 保持 1280，调大容易丢包、声音断续；
- 只支持 IPv4；不做 NAT 穿透，两端必须路由可达。

### 场景 G：换个端口

```bat
as-cmd.exe --listen=192.168.1.23:6600
```

对端要写成 `192.168.1.23:6600`。

### 场景 H：弱网省带宽

```bat
as-cmd.exe --listen --encoding=s16
as-cmd.exe --listen --encoding=s8
```

s8 带宽最小，但底噪明显；s16 是默认值，通常够用。注意 Windows 接收端只认 s16。

### 场景 I：无头自测 / 诊断

```bat
REM 测试音源 + 收到的 PCM 落盘
as-cmd.exe --listen=127.0.0.1:65530 --capture-source tone --recv-dump=A.pcm
as-cmd.exe --connect=127.0.0.1:65530 --capture-source tone --recv-dump=B.pcm
```

tone 是递增计数器，两份 dump 应逐字节一致（允许开头少量差异）。

## 4. 手机端对应设置（0.5.0 App）

| App 里的项 | 填什么 |
|---|---|
| 首页 连接/监听 | 连接 = 拨号对端；监听 = 等别人连进来 |
| Host / Port | 连接模式填对端地址；监听模式只填本地端口 |
| ▶ | 启动会话（两个方向都随之建立） |
| 设置 → 发送音频（采集） | 本端发送源：关闭 / 麦克风 / 设备音频 |
| Audio Volume | 只调 App 音量，不动系统音量 |
| Loudness Enhancer | 增益补偿，上限 3000mB |

锁屏后监听/传输继续（前台服务 + WakeLock/WifiLock）；建议把 App 加入电池优化白名单。

## 5. 防火墙

监听端首次运行会弹 Windows 防火墙提示，**专用网络和公用网络都要勾选允许**，否则对端连不上。

命令行放行（管理员 CMD）：

```bat
netsh advfirewall firewall add rule name="AudioShare" dir=in action=allow program="E:\Claw\Code\audio-share\dist\bin\as-cmd.exe" enable=yes profile=any
netsh advfirewall firewall add rule name="AudioShare UDP" dir=in action=allow protocol=UDP localport=65530 profile=any
```

## 6. 排障对照

| 现象 | 原因 | 处理 |
|---|---|---|
| 一直"正在连接" | IP 填错 / 防火墙 / 监听端没起 | 用 `ping` 验证，看监听端日志 |
| 提示 protocol mismatch | 一端还是 0.4.x 旧版 | 两端都升级到 0.5.0 |
| 有连接但没声音 | 选错端点 / 对端没开发送 | `-l` 换端点；看日志有无 rejected |
| 日志 rejected reason=2 | 播放设备被另一路占用（BUSY） | 正常仲裁，先到的那路在响 |
| 日志 rejected reason=5 | 对端没开采集 | 对端开"发送音频"或去掉 `--no-send` |
| 声音断断续续、咔嗒声 | MTU 太大 | 加 `--mtu 1280` |
| 启动报错找不到 DLL | 单独拷了 exe | 整个 `dist\bin` 目录一起拷 |
| 日志里设备名是方框 | 控制台代码页问题 | `chcp 65001` 后再运行，不影响功能 |

## 7. 后台常驻 / 开机自启

最简单：建一个快捷方式，目标填

```
C:\Windows\System32\cmd.exe /c "cd /d E:\Claw\Code\audio-share\dist\bin && as-cmd.exe --listen"
```

放进启动目录 `shell:startup`，开机自动跑，窗口最小化不关就行。
连接模式（`--connect=...`）断线会自己重连，更适合常驻。

## 8. 改完代码怎么重新编译

```bat
cd /d E:\Claw\Code\audio-share
build-win.cmd
```

脚本做的事：调用 `D:\Compiler\MSYS2\ucrt64` 里的 GCC + CMake 配置并编译，最后把新的 `as-cmd.exe` 覆盖到 `dist\bin`。依赖 DLL 不变，不用重新拷。

编译参数里的三个补丁说明（都在 `dist\deps`，不影响源码）：

- `-D_WINDOWS`：源码用 MSVC 专有宏判断平台，GCC 需要手动给；
- `mingw-compat\wil\`：上游 WIL 只能用 MSVC 编，这里用 WRL 重写了实际用到的 6 个符号；
- `mingw-compat\ks_guids.h`：MinGW 缺 `KSDATAFORMAT_SUBTYPE_PCM` 等 GUID 定义。

## 9. 版本与端点速查

```bat
as-cmd.exe -v            REM 版本 0.5.0
as-cmd.exe -l            REM 端点列表
as-cmd.exe --list-encoding   REM 编码列表
```