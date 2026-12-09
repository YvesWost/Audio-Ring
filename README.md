# Audio Ring

<p align="center">
    <img src="metadata/en-US/images/icon.png" width="18%" alt="Audio Ring icon">
</p>

[![Release](https://img.shields.io/github/v/release/YvesWost/Audio-Ring)](https://github.com/YvesWost/Audio-Ring/releases/latest)
[![License](https://img.shields.io/github/license/YvesWost/Audio-Ring)](https://github.com/YvesWost/Audio-Ring)
[![Issues](https://img.shields.io/github/issues/YvesWost/Audio-Ring)](https://github.com/YvesWost/Audio-Ring/issues)

Audio Ring turns the devices you already own into each other's speakers and microphones. It runs on Windows, Linux and Android, and every end can **listen** for a peer, **connect** out to one, or do **both at once** toward different endpoints. Audio flows both ways on a single session, so a phone can play the PC's sound and the PC can play the phone's sound. On Windows the incoming stream can be routed into a virtual audio cable and appear to other programs as a microphone.

Every page shows a live **sound string chart**: it scrolls with time, its height is loudness in dB, its colour is pitch. You can tell at a glance whether audio is actually moving.

**What's new in 0.5.3** — new ring icon (launcher and notification), Android package renamed to `io.github.yveswost.audioring`, in-app update check removed from the F-Droid build. 0.4.x and 0.5.x are not wire-compatible, upgrade both ends together.

## Installation

| Where | How |
|---|---|
| Android | [GitHub release APK](https://github.com/YvesWost/Audio-Ring/releases/latest), or F-Droid once the listing is published |
| Windows | `AudioShareServer.exe` (GUI) or `audio-share-server-cmd-windows.zip` (console) from the release page |
| Linux | `audio-share-server-cmd-linux.tar.gz` from the release page; PipeWire, capture only |

The Android package is `io.github.yveswost.audioring`, deliberately different from the upstream `io.github.mkckr0.audio_share_app`: F-Droid requires a fork to carry its own application ID. Consequences worth knowing:

- Installing over an older audio-share build works once; the two packages then coexist, and settings do not move across.
- The GitHub APK is signed with the project key, the F-Droid build by F-Droid. Pick one channel, uninstall the other first, or the installer refuses the update.

## How the two ends pair

Plain IP reachability is enough; nothing is discovered automatically. If the PC listens, switch on **Receive** in the phone and type the PC's address. If the PC connects to the phone, switch on **Listen** in the phone and type the address the phone displays. Same Wi-Fi, USB tethering or a VPN all work, as long as the listener binds an address the other side can reach (`0.0.0.0` covers every interface).

## Android

Three pages on the bottom bar, and Listen/Receive are independent switches:

- **Listen** serves receivers with this phone's microphone or device audio. It runs in a foreground service, so the session survives screen-off. Microphone needs `RECORD_AUDIO`; device audio uses MediaProjection (Android 10+, with the system consent dialog).
- **Receive** dials a listener and plays it. Fill in host and port, switch on, and the page shows session state plus the playback chart.
- **Settings** holds volume, buffer multiplier, loudness enhancer, capture source, battery-optimisation and notification shortcuts, language and theme, plus the about entries.

The quick settings tile cannot start playback straight from the background; turn off battery optimisation for the app if you rely on it.

## Windows GUI

Run `AudioShareServer.exe`, then:

1. Tick the legs you want in **Mode**: Listen waits on the chosen host/port, Connect dials a peer and reconnects on its own. Both can run at once toward different endpoints.
2. Pick the send **Source** (system audio, microphone, virtual cable, or off) and tick **Receive audio** if this end should play what arrives.
3. Click **Start**. The status bar shows the listening port and the addresses a peer can dial.

The second tab carries settings, the firewall repair helper and the about dialog.

## Console

- `as-cmd --listen` waits for peers on the first LAN address, port `65530`; `as-cmd --connect=<peer ip>` dials a peer and keeps reconnecting. Flags combine: `as-cmd --listen=0.0.0.0:65530 --connect=192.168.3.2:65530`.
- `--capture-source loopback|device|tone` picks what you send; `--no-send` / `--no-recv` make an end receive-only or send-only; `as-cmd -h` prints the rest.
- Windows offers the firewall rules itself; on Linux with `firewalld` open TCP and UDP on the listen port for the peer address.

## One session, both directions

- **Send**: system audio, microphone, or a virtual cable output. The Android uplink is always PCM 16 bit, 48 kHz, stereo.
- **Play**: the Windows endpoint chosen in the receive list, or an Android AudioTrack that accepts float/8/16/24/32 bit PCM (24/32 need Android 12+). Linux playback is not implemented yet.
- **Several receivers**: one listener fans out to every connected peer. Playback has a single owner, so a second incoming stream is told BUSY while its downlink keeps running.
- **Avoid feedback**: if both ends capture the speaker loopback while playing each other, the sound circles forever. Use headphones, capture the microphone, or capture a virtual cable instead.

Details of the session model are in [docs/protocol.md](docs/protocol.md) and [docs/duplex-peer-design.md](docs/duplex-peer-design.md); the virtual microphone recipe is in [docs/virtual-mic.md](docs/virtual-mic.md).

## Build from source

- **Android**: JDK 17 and the Android SDK. `./gradlew assembleDebug` (inside `android-app`) writes `app/build/outputs/apk/debug/audio-ring-app-<version>-debug.apk`. `assembleRelease` signs with the key described by `android-app/keystore.properties` when that file exists, and produces an unsigned APK otherwise — which is what F-Droid builds.
- **Server MFC**: vcpkg with `asio protobuf spdlog[wchar] wil nlohmann-json`, triplet `x64-windows-static-md`, Visual Studio 2022 with the C++ desktop and MFC workloads.
- **Server CMD**: CMake and a C++20 compiler; Linux also needs PipeWire headers. `vcpkg install asio protobuf cxxopts`, then `cmake --preset windows-Release` (or `linux-Release`) and `cmake --build --preset windows-Release`. `build-win.cmd` drives an MSYS2 UCRT64 toolchain instead.

The protobuf compiler is fetched from Maven Central at build time; no prebuilt binary is stored in the repository.

## License

[Apache-2.0](LICENSE). Copyright 2022-2024 mkckr0, 2026 YvesWost.

## Third-party libraries

Asio (BSL-1.0) · nlohmann/json (MIT) · WIL (MIT) · Protocol Buffers · spdlog (MIT) · {fmt} · cxxopts (MIT) · PipeWire · Ktor (Apache-2.0) · MaterialKolor (MIT)

## Upstream project

Audio Ring is a fork of **[mkckr0/audio-share](https://github.com/mkckr0/audio-share)** by [mkckr0](https://github.com/mkckr0), from which it inherits the codebase and the Apache-2.0 license. That project keeps its own distribution channels and community:

- Repository: <https://github.com/mkckr0/audio-share>
- F-Droid listing: <https://f-droid.org/packages/io.github.mkckr0.audio_share_app>
- SourceForge downloads: <https://sourceforge.net/projects/audio-share/files>
