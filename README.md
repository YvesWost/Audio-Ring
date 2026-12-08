# Audio Ring
<p align="center">
    <img src="metadata/en-US/images/icon.png" width="20%" alt="Audio Ring icon">
</p>

[![GitHub release (latest SemVer)](https://img.shields.io/github/v/release/YvesWost/Audio-Ring?logo=github)](https://github.com/YvesWost/Audio-Ring/releases/latest)
[![GitHub license](https://img.shields.io/github/license/YvesWost/Audio-Ring)](https://github.com/YvesWost/Audio-Ring)
[![GitHub Release Date](https://img.shields.io/github/release-date/YvesWost/Audio-Ring)](https://github.com/YvesWost/Audio-Ring/releases)
[![GitHub last commit](https://img.shields.io/github/last-commit/YvesWost/Audio-Ring)](https://github.com/YvesWost/Audio-Ring/commits)
[![GitHub all releases](https://img.shields.io/github/downloads/YvesWost/Audio-Ring/total?logo=github)](https://github.com/YvesWost/Audio-Ring/releases)
[![GitHub issues](https://img.shields.io/github/issues/YvesWost/Audio-Ring)](https://github.com/YvesWost/Audio-Ring/issues)

<a href="https://github.com/YvesWost/Audio-Ring/releases/latest"><img src="https://raw.githubusercontent.com/Ehviewer-Overhauled/Art/master/get-it-on-github.svg" height="75"></a>

Audio Ring turns the devices you already own into each other's speakers and microphones. It is a **symmetric peer** app for Windows, Linux and Android: every end can **listen** for incoming connections, **connect** out to a peer, or run **both legs at once** toward different endpoints. Once a session is up, audio flows in both directions independently, so a phone can play the PC's sound, the PC can play the phone's sound, and two PCs or two phones can stream to each other. On Windows the received stream can also be fed into a [virtual audio cable](docs/virtual-mic.md) so that other applications see it as a microphone.

Every send and receive page, on the Windows GUI and in the Android app, carries a live **sound string chart**: the trace scrolls left as time passes, its height is the loudness in dB, and its colour is the pitch (blue for low, red for high, auto-scaled so the current pitch span fills the colour range). Silence is drawn in grey. You can see at a glance whether audio is really moving and what it sounds like, without listening.

**What's new in 0.5.3**

- New ring launcher icon, and the same artwork is now used for the notification glyph.
- The Android package is now `io.github.yveswost.audioring`, so the app installs beside an older audio-share install once; settings are not carried over to the new package.
- The in-app update check is removed from the F-Droid build, which gets its updates from F-Droid itself. GitHub builds keep the manual check.
- Windows and Linux sidecars and protocol v2 are unchanged; 0.4.x and 0.5.x are **not** wire-compatible, so upgrade both ends together.

Audio Ring is inherited from [mkckr0/audio-share](https://github.com/mkckr0/audio-share); the inheritance statement and upstream links are kept at the [bottom of this page](#inherited-project).


## Requirements

- A PC with Windows or Linux.
    - Windows 10+ x86_64 with the latest [Microsoft Visual C++ 2015-2022 Redistributable (x64)](https://learn.microsoft.com/en-us/cpp/windows/latest-supported-vc-redist) ([vc_redist.x64.exe](https://aka.ms/vs/17/release/vc_redist.x64.exe)).
    - Linux with PipeWire (capture/send only for now; the PipeWire playback sink is not implemented, so Linux cannot play received audio).
- A working playback endpoint on the PC. If no sound card is present, see [extra setups](#extra-setups-for-no-audio-endpoint).
- A phone with Android 6.0 (API 23)+.
- Plain IP reachability between the two ends (same Wi-Fi, USB tethering, or a VPN such as Tailscale). No NAT traversal is built in.


## Usage for Windows GUI

Download `AudioShareServer.exe` from the [latest release](https://github.com/YvesWost/Audio-Ring/releases/latest) and run it.

1. In the **Mode** group tick the legs you want: **Listen** waits for peers on the chosen host/port, **Connect** dials a peer and reconnects automatically. Both can be on at the same time toward different endpoints.
2. For Listen pick the **Host** address (`0.0.0.0` covers every interface, which is what you want for Wi-Fi plus VPN at once) and the **Port**. For Connect fill the peer's address and port.
3. Pick the send **Source** (system audio, microphone, virtual cable, or off) and tick **Receive audio** if this end should play what arrives.
4. Click **Start**. The status bar shows the listening port and the addresses a peer can dial.

The two sound string charts under the send and receive groups update about 30 times per second while a session runs:

<img src="docs/img/win_charts.jpg" width="60%" alt="Windows GUI with live capture and playback sound string charts">

The upper chart is what this end sends, the lower one what it plays. Height is loudness (dBFS, clamped to -80..0), colour is pitch, and the thin vertical lines are one-second marks. The dB/Hz readout at the top right of each chart shows the newest sample. A capture chart stays flat while no receiver is connected, because the core stops capturing when there is nobody to send to.

Settings, the firewall helper and the about dialog live on the second tab:

<img src="docs/img/win_about.jpg" width="45%" alt="About dialog showing version 0.5.2 and the inherited project link">

The about dialog lists the version, the home page of this repository and the inherited upstream project. The automatic update check is off by default on this tab; **Check update** still works on demand.


## Usage for Android

Install the APK from the [latest release](https://github.com/YvesWost/Audio-Ring/releases/latest). The Android package is `io.github.yveswost.audioring`, so this build installs beside an older audio-share install once; settings are not carried over to the new package.

Two channels exist and they cannot be mixed: the GitHub APK is signed with the project key, the F-Droid build is signed by F-Droid. Pick one, and uninstall the other before switching, otherwise the installer refuses the update because the signatures differ.

The app has three pages, reached from the bottom bar: **Listen**, **Receive** and **Settings**. Listen and Receive are independent switches and can both be on.

**Listen** serves receivers and sends this phone's microphone or device audio. Turning it on starts a foreground service, so the session survives screen-off; the microphone needs the RECORD_AUDIO permission, device audio uses MediaProjection (Android 10+, with the usual screen-capture consent).

<img src="docs/img/android_listen.jpg" width="30%" alt="Android listen page with a live microphone sound string chart">

**Receive** dials a listener and plays its audio. Fill the listener's host and port, turn the switch on, and the page shows the session state plus the playback sound string chart:

<img src="docs/img/android_receive.jpg" width="30%" alt="Android receive page playing a peer stream with a live sound string chart">

**Settings** holds the playback volume, buffer multiplier, loudness enhancer, the capture source, the update controls and the about entries (home page, issues, version, inherited project):

<img src="docs/img/android_settings.jpg" width="30%" alt="Android settings page showing version 0.5.2 and repository links">

Pairing rules of thumb: if the PC listens, turn on Receive on the phone and type the PC's address; if the PC connects to the phone, turn on Listen on the phone. The phone's listen port is shown on its Listen page.


## Usage for Windows/Linux CMD

- Download `audio-share-server-cmd-windows.zip` for Windows or `audio-share-server-cmd-linux.tar.gz` for Linux from the [latest release](https://github.com/YvesWost/Audio-Ring/releases/latest), and uncompress it.
- Run `as-cmd --listen` to wait for peers (first LAN address, port `65530`), or `as-cmd --connect=<peer ip>` to dial a peer and keep reconnecting. Both flags combine: `as-cmd --listen=0.0.0.0:65530 --connect=192.168.3.2:65530`. `--capture-source loopback|device|tone` picks what you send; `--no-send` / `--no-recv` make an end receive-only / send-only. `as-cmd -h` prints the full help.
- Windows offers to add firewall rules automatically; Linux does not, so configure your firewall manually if it is enabled (see below).
- On the phone pick the opposite leg and turn its switch on.

The CMD build has no charts; it prints session and format events to the console and to `server.log`.


## Duplex: both directions at once

After the handshake each end can send and receive on the same session:

- **What you send**: Windows GUI "Source" (system audio / microphone / off), CMD `--capture-source` plus `-e <endpoint>`; Android Settings → capture source → microphone or device audio.
    - The Android microphone runs in a foreground service and needs RECORD_AUDIO.
    - Device audio uses MediaProjection + AudioPlaybackCapture (Android 10+). Apps can opt out of being captured, and DRM / call audio is never captured.
    - The Android uplink is always PCM 16 bit, 48 kHz, stereo.
- **What you play**: Windows plays on the endpoint picked in the receive list (or `--playback-endpoint=<id>`) and accepts PCM16 only. Android plays float/8/16/24/32 bit PCM (24/32 need Android 12+). Linux playback is not implemented yet.
- **Multiple receivers**: one listener fans its audio out to every connected peer. In the reverse direction the playback device has a single owner: the first stream wins, the others are told BUSY while their downlink keeps working.
- **Parallel roles**: one device can listen on one endpoint and connect to another at the same time (GUI: tick both legs; CMD: pass both flags; Android: the two switches are independent). The dial leg shares the listener's UDP port.
- **Virtual microphone**: on Windows pick "Virtual microphone (audio cable)" in the playback list (or `--playback-endpoint virtual-mic`) to route received audio into an installed virtual cable; other apps then see it as a microphone input. See [docs/virtual-mic.md](docs/virtual-mic.md).
- **Avoid the feedback loop**: if both ends capture system audio while playing each other's audio, the sound circles forever. Use headphones, capture the microphone, or capture a virtual cable output instead of the speaker loopback. The desktop logs a warning when loopback capture and playback share the same render device, but nothing is blocked.


## Usage over a Virtual LAN (Tailscale / ZeroTier / WireGuard)

Audio Ring only needs plain IP reachability: no broadcast, no multicast, no discovery. Any L3 overlay works as long as both sides can route to each other and the listener binds an address the tunnel can reach.

1. **Bind the listener to all interfaces** (recommended) or to its tunnel address.
   - GUI: pick or type `0.0.0.0` in the Host field.
   - CMD: `as-cmd --listen=0.0.0.0`, or bind the tunnel address directly (`--listen=100.x.y.z` on Tailscale, `--listen=10.147.20.x` on ZeroTier).
   - Always use the `--listen=value` form: `--listen` takes an implicit value, so `--listen 0.0.0.0` silently keeps the default address.
   Binding only the LAN address is not enough, because packets arriving through the tunnel adapter are addressed to the tunnel IP and would be refused.
2. **Keep the MTU at the default `1280`.** Audio is split into UDP datagrams of `mtu - 44` bytes (IP + UDP + 16 byte stream header). Tunnel MTUs are smaller than Ethernet (WireGuard 1420, Tailscale 1280); oversized datagrams are dropped silently and the audio stutters. Raise it (up to 1500) only on plain Ethernet/Wi-Fi paths.
3. **Type the tunnel IP of the listener in the connecting end.** Nothing is discovered automatically.
4. **If the phone connects over LAN but not over the tunnel**, check Windows Firewall: "Repair Firewall" only covers the active non-public profiles, and tunnel adapters are often classified Public. Allow `AudioShareServer.exe` for all profiles manually, or mark the tunnel network Private.
5. The server binds IPv4 only; use the tunnel's IPv4 address.


## Configure Firewall Rules on Linux
### Add rules
```sh
address=192.168.3.2 # change it.
port=65530 # change it.
sudo firewall-cmd --add-rich-rule="rule family=ipv4 destination address=$address port port=$port protocol=tcp accept"
sudo firewall-cmd --add-rich-rule="rule family=ipv4 destination address=$address port port=$port protocol=udp accept"
sudo firewall-cmd --runtime-to-permanent
```
### Check rules
```sh
sudo firewall-cmd --list-rich-rules
```
### Remove rules
```sh
address=192.168.3.2 # change it.
port=65530 # change it.
sudo firewall-cmd --remove-rich-rule="rule family=ipv4 destination address=$address port port=$port protocol=tcp accept"
sudo firewall-cmd --remove-rich-rule="rule family=ipv4 destination address=$address port port=$port protocol=udp accept"
sudo firewall-cmd --runtime-to-permanent
```


## About Audio Format

There are two kinds of audio format: the capture format and the transfer format. The transfer format is uncompressed PCM and matches the capture format. `server.log` records it at session start:

```
[2024-10-26 14:52:48.967] [info] AudioFormat:
encoding: ENCODING_PCM_16BIT
channels: 2
sample_rate: 44100
```

On Android, AudioTrack supports `ENCODING_PCM_FLOAT`, `ENCODING_PCM_8BIT`, `ENCODING_PCM_16BIT`, `ENCODING_PCM_24BIT_PACKED` and `ENCODING_PCM_32BIT` ([reference](https://developer.android.com/reference/android/media/AudioFormat#encoding)); whether a given format is available depends on the endpoint.

On Windows the default capture encoding is 16 bit integer PCM at the endpoint's channel count and sample rate. Float PCM is offered as an option, but some phones reject float AudioTrack writes, so 16 bit stays the default. Channels and sample rate follow the endpoint's default format; change them in the Sound Panel (`mmsys.cpl`) → Playback → Properties → Advanced, or in your sound card's console. `as-cmd` accepts `--channels` / `--sample-rate` for Linux compatibility but falls back to a supported format on Windows when the endpoint cannot deliver the requested one ([device formats](https://learn.microsoft.com/en-us/windows/win32/coreaudio/device-formats)).

On Linux PipeWire may offer planar formats such as `SPA_AUDIO_FORMAT_F32P`, which Android cannot play, so the capture encoding is forced to `SPA_AUDIO_FORMAT_F32_LE`; channels and sample rate stay as PipeWire gives them.

Lowering the bit depth or sample rate saves bandwidth but adds quantisation noise.


## About Volume

The loudness you finally hear is the product of several independent gains:

- PC system volume and player volume.
- Android system media volume.
- "Audio volume" (linear gain) in the Android app.
- "Loudness enhancer" in the Android app.

If the PC and player are already maxed and it is still too quiet, raise the loudness enhancer instead of the Android system volume; it does not touch the system setting. The enhancer caps at `3000mB`. **Too much loudness hurts your ears**: beyond the cap, change the system volume deliberately.


## Extra Setups for "No Audio Endpoint"
### For Windows
#### Method 1: keep the endpoint available with no speaker plugged in
Realtek cards can keep the render endpoint alive without a plug: Realtek Audio Console → Device advanced settings → disable the front-panel popup dialog. Other vendors have similar options.
#### Method 2: install a third-party virtual audio device driver
Windows cannot create a virtual render endpoint without a signed driver, and signing one needs an EV certificate. Use an existing third-party virtual audio cable driver instead; install its INF by right-click → Install. Upstream keeps a list of known drivers in [its discussion](https://github.com/mkckr0/audio-share/discussions/59).
### For Linux
PipeWire creates a virtual sink without root. Copy this into `~/.config/pipewire/pipewire.conf.d/audio-ring-sink.conf`:
```
context.objects = [
    {   factory = adapter
        args = {
           factory.name     = support.null-audio-sink
           node.name        = "Audio Ring Sink"
           media.class      = Audio/Sink
           object.linger    = true
           audio.position   = [ FL FR ]
           priority.session = 1009
           priority.driver  = 1009
           monitor.channel-volumes = true
           monitor.passthrough = true
        }
    }
]
```
Restart with `systemctl --user restart pipewire`; the endpoint "Audio Ring Sink" then appears in `as-cmd -l`.


## Known Issues

### The quick settings tile can't start playback directly
[Restrictions on starting a foreground service from the background](https://developer.android.com/develop/background-work/services/foreground-services#bg-access-restrictions). Turning off battery optimization for the app lets it work.


## Compile from source

- **Android app**: JDK 17 (manually or via Android Studio); Android Studio imports the dependencies. `gradlew assembleDebug` produces `app/build/outputs/apk/debug/audio-ring-app-<version>-debug.apk`. Release builds sign with your own key, read from `keystore.properties` at the repository root.
- **Server MFC**: vcpkg with `vcpkg install asio protobuf spdlog[wchar] wil nlohmann-json`, triplet `x64-windows-static-md`; Visual Studio 2022 with the C++ desktop workload and the MFC component.
- **Server CMD**: CMake plus a C++20 compiler; Linux also needs `libpipewire-dev` / `pipewire-devel`. Install vcpkg and set `VCPKG_ROOT` (used by `CMakePresets.json`), then `vcpkg install asio protobuf cxxopts` (triplet `x64-windows-static-md` on Windows, `x64-linux` on Linux; Windows additionally `spdlog[wchar] wil`, Linux `spdlog`). Configure and build with `cmake --preset windows-Release` / `cmake --build --preset windows-Release` (or `linux-Release`); the binary lands in `out/install/<preset>/bin/as-cmd`. On Windows the repository root also ships `build-win.cmd` for an MSYS2 UCRT64 toolchain.


## Star History

[![Star History Chart](https://api.star-history.com/svg?repos=YvesWost/Audio-Ring&type=Date)](https://star-history.com/#YvesWost/Audio-Ring&Date)


## License
This project is licensed under the [Apache-2.0 license](https://opensource.org/license/apache-2-0).
```
   Copyright 2022-2024 mkckr0 <https://github.com/mkckr0>
   Copyright 2026 YvesWost <https://github.com/YvesWost>

   Licensed under the Apache License, Version 2.0 (the "License");
   you may not use this file except in compliance with the License.
   You may obtain a copy of the License at

       http://www.apache.org/licenses/LICENSE-2.0

   Unless required by applicable law or agreed to in writing, software
   distributed under the License is distributed on an "AS IS" BASIS,
   WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
   See the License for the specific language governing permissions and
   limitations under the License.
```


## Used Third-party Libraries

- [Asio](https://github.com/chriskohlhoff/asio) licensed under the [BSL-1.0 license](http://www.boost.org/LICENSE_1_0.txt)
- [nlohmann/json](https://github.com/nlohmann/json) licensed under the [MIT license](https://github.com/nlohmann/json/blob/develop/LICENSE.MIT)
- [WIL](https://github.com/microsoft/wil) licensed under the [MIT license](https://github.com/microsoft/wil/blob/master/LICENSE)
- [Protocol Buffers](https://github.com/protocolbuffers/protobuf) licensed under the [LICENSE](https://github.com/protocolbuffers/protobuf/blob/main/LICENSE)
- [spdlog](https://github.com/gabime/spdlog) licensed under the [MIT license](https://github.com/gabime/spdlog/blob/v1.x/LICENSE)
- [{fmt}](https://github.com/fmtlib/fmt) licensed under the [LICENSE](https://github.com/fmtlib/fmt/blob/master/LICENSE)
- [cxxopts](https://github.com/jarro2783/cxxopts) licensed under the [MIT license](https://github.com/jarro2783/cxxopts/blob/master/LICENSE)
- [PipeWire](https://gitlab.freedesktop.org/pipewire/pipewire) licensed under the [LICENSE](https://gitlab.freedesktop.org/pipewire/pipewire/-/blob/master/LICENSE)
- [Ktor](https://github.com/ktorio/ktor) licensed under the [Apache-2.0 license](http://www.apache.org/licenses/LICENSE-2.0)
- [MaterialKolor](https://github.com/jordond/MaterialKolor) licensed under the [MIT license](https://github.com/jordond/MaterialKolor/blob/main/LICENSE)


## Inherited project

Audio Ring is a fork of **[mkckr0/audio-share](https://github.com/mkckr0/audio-share)** by [mkckr0](https://github.com/mkckr0), from which it inherits the codebase and the Apache-2.0 license. The original project's distribution channels and community remain upstream:

- Upstream repository: <https://github.com/mkckr0/audio-share>
- Upstream F-Droid listing: <https://f-droid.org/packages/io.github.mkckr0.audio_share_app>
- Upstream SourceForge downloads: <https://sourceforge.net/projects/audio-share/files>

The Android package name is `io.github.yveswost.audioring`, deliberately different from the upstream `io.github.mkckr0.audio_share_app`: F-Droid requires a fork to carry its own application ID, and two builds of the same ID cannot coexist under different signing keys.