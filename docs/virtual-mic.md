# 虚拟麦克风：把对端声音变成 Windows 的输入流

接收端 Windows 可以把对端传来的音频不放进扬声器，而是写进一块“虚拟声卡”，
让微信、腾讯会议、OBS、录音机等软件把它当成一个麦克风来选。

## 原理

Windows 没有用户态 API 能凭空创建音频设备，虚拟声卡必须由驱动提供。
虚拟声卡驱动（如 VB-CABLE）会成对注册两个端点：

| 端点 | 类型 | 作用 |
|---|---|---|
| CABLE Input (VB-Audio Virtual Cable) | 播放设备 | Audio Share 把收到的 PCM 写到这里 |
| CABLE Output (VB-Audio Virtual Cable) | 录音设备 | 其他软件在麦克风列表里选它，读到的就是对端声音 |

Audio Share 不附带驱动，只负责检测已安装的虚拟声卡并把收到的音频渲染进去。
装好驱动后，`CABLE Input` 会出现在本软件配置页的播放设备列表里，与扬声器并列；
`CABLE Output` 会出现在其他软件的输入设备列表里，与麦克风并列。

## 安装驱动（任选其一）

- VB-CABLE（免费，推荐）：<https://vb-audio.com/cable/>，下载后以管理员身份运行安装，重启。
- VoiceMeeter（同厂混音器，自带虚拟输入）：<https://vb-audio.com/Voicemeeter/>。
- Virtual Audio Cable（VAC，共享软件）：<https://vac.muzychenko.net/>。

## 使用

- GUI：服务器页 “接收（播放）” 下拉框选 **虚拟麦克风（虚拟声卡）**，启动。
  也可以直接选列表里的 `CABLE Input` 具体设备，效果相同。
- CMD：`as-cmd --connect=<对端IP> --no-send --playback-endpoint virtual-mic`
  （`virtual-mic` 会自动匹配第一块已安装的虚拟声卡；也可用 `-l` 查出具体端点 id 后直接填）。
- 在目标软件（会议、录音、直播）里把麦克风选为 `CABLE Output`。

未安装任何虚拟声卡时选择“虚拟麦克风”会在启动时提示安装指引；
用 `virtual-mic` 启动后第一条流到达时也会报错并拒绝该流，不会静默失败。

## 注意

- 写进虚拟声卡的声音不会从本机扬声器出来。想同时监听，可在
  声音控制面板 → 录制 → CABLE Output → 属性 → 侦听 里勾选“侦听此设备”。
- 采样率建议在声音控制面板里把 CABLE Input/Output 都设为 48000 Hz，
  与发送端一致，避免重采样带来的杂音。
- 该功能仅 Windows 提供；Linux 下可用 PipeWire 手动建 null sink 达到类似效果。
