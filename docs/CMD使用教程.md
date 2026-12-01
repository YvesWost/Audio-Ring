# Audio Share CMD 版（as-cmd）完整教程

> 适用于本机编译的 0.4.0 版本，所有路径均按当前部署位置书写。

## 0. 文件在哪里

| 用途 | 绝对路径 |
|---|---|
| 主程序 | `E:\Claw\Code\audio-share\dist\bin\as-cmd.exe` |
| 运行时 DLL（52 个，必须与 exe 同目录） | `E:\Claw\Code\audio-share\dist\bin\` |
| 源码 | `E:\Claw\Code\audio-share\server-core\src\` |
| 重新编译脚本 | `E:\Claw\Code\audio-share\build-win.cmd` |
| 编译中间产物 | `E:\Claw\Code\audio-share\server-core\out\build\win-ucrt\` |
| 兼容层（MinGW 垫片，勿删） | `E:\Claw\Code\audio-share\dist\deps\` |
| 本教程 | `E:\Claw\Code\audio-share\docs\CMD使用教程.md` |

整个 `dist\bin` 目录可以直接拷到别的电脑用（Windows 10+ x64），不需要装 MSYS2。

日志只输出到控制台，不写文件。要留存就重定向：

```bat
as-cmd.exe -b -V > server.log 2>&1
```

## 1. 三步跑起来

### 第 1 步：查本机局域网 IP

```bat
ipconfig
```

找 Wi-Fi 或以太网那块，IPv4 地址，例如 `192.168.1.23`。

### 第 2 步：启动服务

```bat
cd /d E:\Claw\Code\audio-share\dist\bin
as-cmd.exe -b
```

看到下面几行就是成功了：

```
[info] tcp listen success on 192.168.1.23:65530
[info] udp listen success on 192.168.1.23:65530
[info] server started
[info] select audio endpoint: 扬声器 (Realtek(R) Audio)
```

窗口不要关，关掉就等于停止服务。停止服务按 `Ctrl+C`。

### 第 3 步：手机连接

手机装 Audio Share App，在 Host 填 `192.168.1.23`（端口默认 65530，不用写），点 ▶。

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
| `-b`, `--bind [host][:port]` | 监听地址和端口 | 第一个局域网地址 + 65530 |
| `-e`, `--endpoint <id>` | 指定采集的音频端点 | `default` |
| `--encoding <enc>` | 采集编码：`default`/`f32`/`s8`/`s16`/`s24`/`s32` | `default`（16 bit PCM） |
| `--channels <n>` | 声道数，0 = 跟随设备 | `0` |
| `--sample-rate <hz>` | 采样率，0 = 跟随设备 | `0` |
| `--playback-endpoint <id>` | 手机推流到 PC 时用的播放设备，空 = 默认 | 空 |
| `--mtu <bytes>` | 网络路径 MTU，决定 UDP 分包大小 | `1280` |
| `-V`, `--verbose` | 日志级别开到 trace | 关 |

### 两个坑

1. **`--bind` 必须用等号形式**。写成 `-b 0.0.0.0` 时后面的值会被当成多余参数忽略，程序仍用默认地址。正确写法：`--bind=0.0.0.0`。
2. **Windows 下 `--channels`/`--sample-rate` 会被回退**。声卡格式由"声音设置 → 属性 → 高级 → 默认格式"决定，命令行只在 Linux 上生效。

## 3. 常用场景

### 场景 A：手机当电脑音箱（最常用）

```bat
cd /d E:\Claw\Code\audio-share\dist\bin
as-cmd.exe -b
```

手机 Host 填电脑局域网 IP。

### 场景 B：只共享某个设备（耳机 / 虚拟声卡）

先查 ID：

```bat
as-cmd.exe -l
```

输出形如：

```
endpoint list:
 * id: {0.0.0.00000000}.{c19f2cc9-b639-4a31-abab-b11484015382}  name: [Loopback] 扬声器 (Realtek(R) Audio)
   id: capture:{0.0.1.00000000}.{e9aa5a83-2476-404e-af29-d3714a4af35c}  name: [Capture] 麦克风 (Realtek(R) Audio)
total: 2
```

`*` 是当前默认设备。带 `capture:` 前缀的是录制端点，不带的是回环（播放）端点。

```bat
as-cmd.exe -b -e "{0.0.0.00000000}.{c19f2cc9-b639-4a31-abab-b11484015382}"
```

### 场景 C：共享麦克风而不是系统声音

```bat
as-cmd.exe -b -e "capture:{0.0.1.00000000}.{e9aa5a83-2476-404e-af29-d3714a4af35c}"
```

### 场景 D：手机把声音推回电脑（对讲/反向播放）

```bat
as-cmd.exe -b --playback-endpoint=
```

空值 = 用系统默认输出设备。要指定别的音箱就填它的回环端点 ID：

```bat
as-cmd.exe -b --playback-endpoint="{0.0.0.00000000}.{c19f2cc9-b639-4a31-abab-b11484015382}"
```

手机端在 设置 → "Send audio to the PC" 里选 麦克风 或 设备音频。

注意回声：如果电脑正在把系统声音推给手机、同时手机又把电脑的声音推回来，会形成循环。用耳机、或改采麦克风可以避免。

### 场景 E：跨网络（Tailscale / ZeroTier / WireGuard）

```bat
as-cmd.exe --bind=0.0.0.0 --mtu 1280
```

手机 Host 填电脑的隧道 IP（Tailscale 是 `100.x.y.z`）。

- 必须绑 `0.0.0.0` 或隧道地址，绑普通局域网 IP 收不到隧道流量；
- MTU 保持 1280，调大容易丢包、声音断续；
- 服务端只支持 IPv4。

### 场景 F：换个端口

```bat
as-cmd.exe --bind=192.168.1.23:6600
```

手机 Host 要写成 `192.168.1.23:6600`。

### 场景 G：弱网省带宽

```bat
as-cmd.exe -b --encoding=s16
as-cmd.exe -b --encoding=s8
```

s8 带宽最小，但底噪明显；s16 是默认值，通常够用。

## 4. 手机端对应设置

| App 里的项 | 填什么 |
|---|---|
| Host | 电脑 IP，改过端口就写 `IP:端口` |
| ▶ 播放 | 开始接收电脑声音 |
| Settings → Send audio to the PC | 反向推流（麦克风 / 设备音频） |
| Audio Volume | 只调 App 音量，不动系统音量 |
| Loudness Enhancer | 增益补偿，上限 3000mB |

## 5. 防火墙

首次运行会弹 Windows 防火墙提示，**专用网络和公用网络都要勾选允许**，否则手机连不上。

命令行放行（管理员 CMD）：

```bat
netsh advfirewall firewall add rule name="AudioShare" dir=in action=allow program="E:\Claw\Code\audio-share\dist\bin\as-cmd.exe" enable=yes profile=any
netsh advfirewall firewall add rule name="AudioShare UDP" dir=in action=allow protocol=UDP localport=65530 profile=any
```

## 6. 排障对照

| 现象 | 原因 | 处理 |
|---|---|---|
| 手机点 ▶ 一直转圈 | IP 填错 / 防火墙 | 用 `ping` 验证，检查防火墙 |
| 提示连接被拒绝 | 服务端没启动或端口不对 | 看服务端窗口是否有 `server started` |
| 有连接但没声音 | 选错了端点 | `as-cmd -l` 换一个，别选成 `capture:` 麦克风 |
| 声音断断续续、咔嗒声 | MTU 太大 | 加 `--mtu 1280` |
| 只有一边喇叭有声 | 声道不匹配 | 用默认配置，让服务端跟随设备格式 |
| 启动报错找不到 DLL | 单独拷了 exe | 整个 `dist\bin` 目录一起拷 |
| 日志里设备名是方框 | 控制台代码页问题 | `chcp 65001` 后再运行，不影响功能 |

## 7. 后台常驻 / 开机自启

最简单：建一个快捷方式，目标填

```
C:\Windows\System32\cmd.exe /c "cd /d E:\Claw\Code\audio-share\dist\bin && as-cmd.exe -b"
```

放进启动目录 `shell:startup`，开机自动跑，窗口最小化不关就行。

## 8. 改完代码怎么重新编译

```bat
cd /d E:\Claw\Code\audio-share
build-win.cmd
```

脚本做的事：调用 `D:\Compiler\MSYS2\ucrt64` 里的 GCC 16 + CMake 配置并编译，最后把新的 `as-cmd.exe` 覆盖到 `dist\bin`。依赖 DLL 不变，不用重新拷。

编译参数里的三个补丁说明（都在 `dist\deps`，不影响源码）：

- `-D_WINDOWS`：源码用 MSVC 专有宏判断平台，GCC 需要手动给；
- `mingw-compat\wil\`：上游 WIL 只能用 MSVC 编，这里用 WRL 重写了实际用到的 6 个符号；
- `mingw-compat\ks_guids.h`：MinGW 缺 `KSDATAFORMAT_SUBTYPE_PCM` 等 GUID 定义。

## 9. 版本与端点速查

```bat
as-cmd.exe -v            REM 版本 0.4.0
as-cmd.exe -l            REM 端点列表
as-cmd.exe --list-encoding   REM 编码列表
```
