/*
   Copyright 2022-2024 mkckr0 <https://github.com/mkckr0>

   Licensed under the Apache License, Version 2.0 (the "License");
   you may not use this file except in compliance with the License.
   You may obtain a copy of the License at

       http://www.apache.org/licenses/LICENSE-2.0

   Unless required by applicable law or agreed to in writing, software
   distributed under the License is distributed on an "AS IS" BASIS,
   WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
   See the License for the specific language governing permissions and
   limitations under the License.
*/

#include "network_manager.hpp"
#include "formatter.hpp"
#include "audio_manager.hpp"
#include "sound_meter.hpp"
#include <atomic>

#include <list>
#include <ranges>
#include <coroutine>
#include <cstring>
#include <stdexcept>

#ifdef _WINDOWS
#include <iphlpapi.h>
#include <winsock2.h>
#include <ws2tcpip.h>
#pragma comment(lib, "Ws2_32.lib")
#pragma comment(lib, "Iphlpapi.lib")
#endif // _WINDOWS

#ifdef linux
#include <sys/types.h>
#include <ifaddrs.h>
#endif

#include <spdlog/spdlog.h>
#include <fmt/ranges.h>

namespace ip = asio::ip;
using namespace std::chrono_literals;
using namespace audio_share;

namespace {

template <typename Socket>
asio::awaitable<bool> read_exact(Socket& s, asio::mutable_buffer buf)
{
    auto [ec, n] = co_await asio::async_read(s, buf, asio::as_tuple(asio::use_awaitable));
    co_return !ec;
}

// "captures+plays" style summary so a console reader does not have to decode hex.
std::string describe_caps(uint32_t caps)
{
    std::string s = (caps & cap_capture) ? "sends audio" : "cannot send";
    s += (caps & cap_play) ? ", plays audio" : ", cannot play";
    return s;
}

} // namespace

network_manager::network_manager(std::shared_ptr<audio_manager>& audio_manager)
    : _audio_manager(audio_manager)
{
}

std::vector<std::string> network_manager::get_address_list()
{
    std::vector<std::string> address_list;

#ifdef _WINDOWS
    ULONG family = AF_INET;
    ULONG flags = GAA_FLAG_INCLUDE_ALL_INTERFACES;

    ULONG size = 0;
    GetAdaptersAddresses(family, flags, nullptr, nullptr, &size);
    auto pAddresses = (PIP_ADAPTER_ADDRESSES)malloc(size);

    auto ret = GetAdaptersAddresses(family, flags, nullptr, pAddresses, &size);
    if (ret == ERROR_SUCCESS) {
        for (auto pCurrentAddress = pAddresses; pCurrentAddress; pCurrentAddress = pCurrentAddress->Next) {
            if (pCurrentAddress->OperStatus != IfOperStatusUp || pCurrentAddress->IfType == IF_TYPE_SOFTWARE_LOOPBACK) {
                continue;
            }

            for (auto pUnicast = pCurrentAddress->FirstUnicastAddress; pUnicast; pUnicast = pUnicast->Next) {
                auto sockaddr = (sockaddr_in*)pUnicast->Address.lpSockaddr;
                char buf[50];
                if (inet_ntop(AF_INET, &sockaddr->sin_addr, buf, sizeof(buf))) {
                    address_list.emplace_back(buf);
                }
            }
        }
    }

    free(pAddresses);
#endif

#ifdef linux
    struct ifaddrs* ifaddrs;
    if (getifaddrs(&ifaddrs) == -1) {
        return address_list;
    }

    for (auto ifa = ifaddrs; ifa; ifa = ifa->ifa_next) {
        if (!ifa->ifa_addr) {
            continue;
        }
        if (ifa->ifa_addr->sa_family != AF_INET) {
            continue;
        }
        if (ifa->ifa_flags & IFF_LOOPBACK) {
            continue;
        }
        auto sockaddr = (sockaddr_in*)ifa->ifa_addr;
        char buf[50];
        if (inet_ntop(AF_INET, &sockaddr->sin_addr, buf, sizeof(buf))) {
            address_list.emplace_back(buf);
        }
    }

    freeifaddrs(ifaddrs);
#endif

    return address_list;
}

std::string network_manager::get_default_address()
{
    return select_default_address(get_address_list());
}

std::string network_manager::select_default_address(const std::vector<std::string>& address_list)
{
    if (address_list.empty()) {
        return {};
    }

    auto is_private_address = [](const std::string& address) {
        constexpr uint32_t private_addr_list[] = {
            0x0a000000,
            0xac100000,
            0xc0a80000,
        };

        uint32_t addr;
        inet_pton(AF_INET, address.c_str(), &addr);
        addr = ntohl(addr);
        for (auto&& private_addr : private_addr_list) {
            if ((addr & private_addr) == private_addr) {
                return true;
            }
        }

        return false;
    };

    for (auto&& address : address_list) {
        if (is_private_address(address)) {
            return address;
        }
    }
    return address_list.front();
}

uint32_t network_manager::local_caps() const
{
    uint32_t caps = 0;
    if (_config.send_enabled) {
        caps |= cap_capture | cap_enc_s16;
    }
    if (_config.recv_enabled && audio_manager::can_play()) {
        caps |= cap_play | cap_enc_s16;
    }
    return caps;
}

void network_manager::start_common(const run_config& config)
{
    // 576 is the minimum IPv4 MTU; 9000 is a safe upper bound for jumbo frames.
    // The default 1280 leaves room for WireGuard (1420) and Tailscale (1280) tunnels.
    if (config.mtu < 576 || config.mtu > 9000) {
        throw std::invalid_argument(fmt::format("invalid mtu {}, expected 576..9000", config.mtu));
    }
    _config = config;
    _ioc = std::make_shared<asio::io_context>();
    _running = true;
}

void network_manager::setup_listen(const std::string& host, uint16_t port)
{
    ip::tcp::endpoint endpoint { ip::make_address(host), port };

    ip::tcp::acceptor acceptor(*_ioc, endpoint.protocol());
    acceptor.set_option(ip::tcp::acceptor::reuse_address(true));
    acceptor.bind(endpoint);
    acceptor.listen();

    asio::co_spawn(*_ioc, accept_tcp_loop(std::move(acceptor)), asio::detached);
    spdlog::info("tcp listen success on {}", endpoint);
}

void network_manager::setup_udp_listen(const std::string& host, uint16_t port)
{
    ip::udp::endpoint endpoint { ip::make_address(host), port };
    _udp_socket = std::make_unique<udp_socket>(*_ioc, endpoint.protocol());
    _udp_socket->bind(endpoint);
    _local_udp_port = _udp_socket->local_endpoint().port();
    asio::co_spawn(*_ioc, udp_recv_loop(), asio::detached);
    spdlog::info("udp listen success on {}", endpoint);
}

void network_manager::setup_udp_ephemeral()
{
    // The dialer binds an ephemeral UDP port; the listener learns it from
    // STREAM_SETUP. No inbound firewall rule is needed on this side.
    _udp_socket = std::make_unique<udp_socket>(*_ioc, ip::udp::v4());
    _udp_socket->bind(ip::udp::endpoint(ip::udp::v4(), 0));
    _local_udp_port = _udp_socket->local_endpoint().port();
    asio::co_spawn(*_ioc, udp_recv_loop(), asio::detached);
    spdlog::info("udp bound on ephemeral port {}", _local_udp_port);
}

void network_manager::launch_thread()
{
    _net_thread = std::thread([self = shared_from_this()] {
        self->_ioc->run();
    });
    spdlog::info("udp mtu: {}, max audio payload: {} bytes", _config.mtu, _config.mtu - 20 - 8);
}

void network_manager::start_listen(const std::string& host, uint16_t port, const run_config& config)
{
    start_common(config);
    _dialer = false;
    _listening = true;

    setup_listen(host, port);
    setup_udp_listen(host, port);
    launch_thread();

    spdlog::info("peer listening started (capture starts when a receiver attaches)");
}

void network_manager::start_connect(const std::string& host, uint16_t port, const run_config& config)
{
    start_common(config);
    _dialer = true;
    _listening = false;

    setup_udp_ephemeral();
    asio::co_spawn(*_ioc, connect_loop(host, port), asio::detached);
    launch_thread();

    spdlog::info("peer dialing {}:{} (auto reconnect with backoff)", host, port);
}

void network_manager::start_dual(const std::string& listen_host, uint16_t listen_port,
                                 const std::string& connect_host, uint16_t connect_port,
                                 const run_config& config)
{
    start_common(config);
    _dialer = true;
    _listening = true;

    setup_listen(listen_host, listen_port);
    // Both legs share the UDP socket bound to the listen port; the dial leg
    // advertises it in STREAM_SETUP so the remote listener can reach us.
    setup_udp_listen(listen_host, listen_port);
    asio::co_spawn(*_ioc, connect_loop(connect_host, connect_port), asio::detached);
    launch_thread();

    spdlog::info("peer dual mode: listening on {}:{}, dialing {}:{} (auto reconnect)",
                 listen_host, listen_port, connect_host, connect_port);
}

void network_manager::stop()
{
    _running = false;
    if (_ioc) {
        _ioc->stop();
    }
    if (_net_thread.joinable()) {
        _net_thread.join();
    }
    _audio_manager->stop();
    _capture_running = false;
    _playback_owner = nullptr;
    _sessions.clear();
    _session_count = 0;
    _dialer = false;
    _listening = false;
    _udp_socket = nullptr;
    _ioc = nullptr;
    spdlog::info("peer stopped");
}

void network_manager::wait()
{
    if (_net_thread.joinable()) {
        _net_thread.join();
    }
}

bool network_manager::is_running() const
{
    return _ioc != nullptr;
}

asio::awaitable<bool> network_manager::write_cmd(std::shared_ptr<tcp_socket> peer, cmd_t cmd)
{
    auto [ec, n] = co_await asio::async_write(*peer, asio::buffer(&cmd, sizeof(cmd)));
    co_return !ec;
}

asio::awaitable<bool> network_manager::write_bufs(std::shared_ptr<tcp_socket> peer, std::vector<asio::const_buffer> bufs)
{
    auto [ec, n] = co_await asio::async_write(*peer, bufs);
    co_return !ec;
}

asio::awaitable<void> network_manager::accept_tcp_loop(tcp_acceptor acceptor)
{
    while (_running) {
        auto peer = std::make_shared<tcp_socket>(acceptor.get_executor());
        auto [ec] = co_await acceptor.async_accept(*peer);
        if (ec) {
            spdlog::info("{} {}", __func__, ec);
            co_return;
        }

        spdlog::info("accept {}", peer->remote_endpoint());

        std::error_code ig;
        peer->set_option(ip::tcp::no_delay(true), ig);

        asio::co_spawn(acceptor.get_executor(), session_loop(peer, role_listener), asio::detached);
    }
}

asio::awaitable<void> network_manager::connect_loop(std::string host, uint16_t port)
{
    int backoff = 1;
    while (_running) {
        auto peer = std::make_shared<tcp_socket>(*_ioc);
        ip::tcp::endpoint endpoint { ip::make_address(host), port };

        steady_timer timeout(*_ioc);
        timeout.expires_after(3s);
        timeout.async_wait([peer](const asio::error_code& ec) {
            if (!ec) {
                std::error_code ig;
                peer->shutdown(ip::tcp::socket::shutdown_both, ig);
                peer->close(ig);
            }
        });

        auto began = std::chrono::steady_clock::now();
        auto [ec] = co_await peer->async_connect(endpoint);
        timeout.cancel();

        if (ec) {
            spdlog::info("connect {}:{} failed ({}), retry in {}s", host, port, ec.message(), backoff);
        } else {
            spdlog::info("connected to {}", peer->remote_endpoint());
            std::error_code ig;
            peer->set_option(ip::tcp::no_delay(true), ig);
            co_await session_loop(peer, role_dialer);
            if (std::chrono::steady_clock::now() - began > 30s) {
                backoff = 1; // stable session, reset backoff
            }
            if (!_running) {
                break;
            }
            spdlog::info("session ended, reconnect in {}s", backoff);
        }

        if (!_running) {
            break;
        }
        steady_timer retry(*_ioc);
        retry.expires_after(std::chrono::seconds(backoff));
        auto [tec] = co_await retry.async_wait();
        if (tec) {
            break;
        }
        backoff = std::min(backoff * 2, 15);
    }
    spdlog::trace("stop {}", __func__);
}

asio::awaitable<void> network_manager::session_loop(std::shared_ptr<tcp_socket> peer, uint16_t role)
{
    auto session = std::make_shared<peer_session>();
    session->tcp = peer;
    session->last_rx = std::chrono::steady_clock::now();
    _sessions[peer] = session;

    // Close the socket if the handshake does not finish in time (port scans,
    // wrong protocol peers, ...).
    steady_timer watchdog(*_ioc);
    watchdog.expires_after(5s);
    watchdog.async_wait([peer](const asio::error_code& ec) {
        if (!ec) {
            spdlog::info("handshake timeout {}", peer->remote_endpoint());
            std::error_code ig;
            peer->shutdown(ip::tcp::socket::shutdown_both, ig);
            peer->close(ig);
        }
    });

    bool ok = false;
    do {
        // HELLO: both ends write first, then read; TCP is full duplex so this
        // cannot deadlock.
        cmd_t cmd = cmd_t::cmd_hello;
        hello_body hello { proto_magic, proto_version, role, local_caps(), (uint32_t)_config.mtu };
        if (!co_await write_bufs(peer, { asio::buffer(&cmd, sizeof(cmd)), asio::buffer(&hello, sizeof(hello)) })) {
            break;
        }

        cmd_t rcv = cmd_t::cmd_hello;
        if (!co_await read_exact(*peer, asio::buffer(&rcv, sizeof(rcv))) || rcv != cmd_t::cmd_hello) {
            spdlog::error("bad hello cmd from {}", peer->remote_endpoint());
            break;
        }
        hello_body peer_hello {};
        if (!co_await read_exact(*peer, asio::buffer(&peer_hello, sizeof(peer_hello)))) {
            break;
        }
        if (peer_hello.magic != proto_magic || peer_hello.version != proto_version) {
            spdlog::error("protocol mismatch from {}: magic=0x{:08x} version={}", peer->remote_endpoint(), peer_hello.magic, peer_hello.version);
            cmd_t bye = cmd_t::cmd_bye;
            bye_body body { reject_version };
            co_await write_bufs(peer, { asio::buffer(&bye, sizeof(bye)), asio::buffer(&body, sizeof(body)) });
            break;
        }
        session->peer_caps = peer_hello.caps;

        cmd_t ack = cmd_t::cmd_hello_ack;
        hello_ack_body ack_body { proto_version, 0, local_caps() };
        if (!co_await write_bufs(peer, { asio::buffer(&ack, sizeof(ack)), asio::buffer(&ack_body, sizeof(ack_body)) })) {
            break;
        }
        cmd_t rack = cmd_t::cmd_hello_ack;
        if (!co_await read_exact(*peer, asio::buffer(&rack, sizeof(rack))) || rack != cmd_t::cmd_hello_ack) {
            break;
        }
        hello_ack_body peer_ack {};
        if (!co_await read_exact(*peer, asio::buffer(&peer_ack, sizeof(peer_ack)))) {
            break;
        }
        ok = true;
    } while (false);

    watchdog.cancel();

    if (!ok) {
        close_session(session);
        co_return;
    }

    spdlog::info("session ready with {} ({} caps=0x{:08x})", peer->remote_endpoint(), describe_caps(session->peer_caps), session->peer_caps);
    session->ready = true;
    ++_session_count;
    spdlog::info("sessions  {} active", (int)_session_count);

    asio::co_spawn(*_ioc, heartbeat_loop(session), asio::detached);

    // Ask the peer to send us audio, if both sides can.
    if (_config.recv_enabled && audio_manager::can_play() && (session->peer_caps & cap_capture)) {
        session->recv_id = ++_next_recv_id;
        audio_manager::AudioFormat desired;
        desired.set_encoding(audio_manager::AudioFormat::ENCODING_PCM_16BIT);
        desired.set_channels(2);
        desired.set_sample_rate(48000);
        auto holder = std::make_shared<std::string>(desired.SerializeAsString());
        uint32_t size = (uint32_t)holder->size();

        cmd_t cmd = cmd_t::cmd_stream_setup;
        asio::ip::tcp::endpoint local = peer->local_endpoint();
        uint32_t client_ip = 0;
        if (local.address().is_v4()) {
            client_ip = local.address().to_v4().to_uint();
        }
        stream_setup_body body { session->recv_id, _local_udp_port, 0, (uint32_t)_config.mtu, client_ip };
        auto [ec, n] = co_await asio::async_write(*peer, std::array<asio::const_buffer, 4> {
            asio::buffer(&cmd, sizeof(cmd)),
            asio::buffer(&body, sizeof(body)),
            asio::buffer(&size, sizeof(size)),
            asio::buffer(*holder),
        });
        if (!ec) {
            spdlog::info("requested inbound stream {} from {}", session->recv_id, peer->remote_endpoint());
            // NAT punch: an empty datagram tells the listener the endpoint we
            // are actually reachable at, which also covers local proxies that
            // terminate the TCP connection on loopback. Runs detached so the
            // sub-second repeat never stalls this session's read loop.
            asio::ip::udp::endpoint target(
                peer->remote_endpoint().address(),
                peer->remote_endpoint().port());
            asio::co_spawn(*_ioc, udp_punch(target, session->recv_id), asio::detached);
        }
    }

    co_await read_loop(session);
    close_session(session);
}

asio::awaitable<void> network_manager::udp_punch(asio::ip::udp::endpoint target, int32_t stream_id)
{
    if (!_udp_socket) {
        co_return;
    }
    udp_header hdr {};
    hdr.stream_id = stream_id;
    hdr.seq = 0;
    hdr.timestamp_ns = 0;
    // The listener only learns this endpoint after it accepted the stream, so
    // repeat a few times; 250 ms spacing keeps the total under one second.
    for (int i = 0; i < 4; ++i) {
        if (i > 0) {
            asio::steady_timer timer(*_ioc);
            timer.expires_after(std::chrono::milliseconds(250));
            asio::error_code tec;
            co_await timer.async_wait(asio::redirect_error(asio::use_awaitable, tec));
            if (tec) {
                co_return;
            }
        }
        asio::error_code pec;
        co_await _udp_socket->async_send_to(
            asio::buffer(&hdr, sizeof(hdr)), target,
            asio::redirect_error(asio::use_awaitable, pec));
        if (pec) {
            spdlog::warn("udp punch to {} failed: {}", target, pec.message());
        }
    }
    spdlog::info("udp punch sent to {}", target);
}

asio::awaitable<void> network_manager::read_loop(std::shared_ptr<peer_session> session)
{
    auto peer = session->tcp;
    while (true) {
        cmd_t cmd = cmd_t::cmd_hello;
        if (!co_await read_exact(*peer, asio::buffer(&cmd, sizeof(cmd)))) {
            break;
        }
        session->last_rx = std::chrono::steady_clock::now();

        if (cmd == cmd_t::cmd_heartbeat) {
            continue;
        } else if (cmd == cmd_t::cmd_bye) {
            bye_body body {};
            co_await read_exact(*peer, asio::buffer(&body, sizeof(body)));
            spdlog::info("peer {} said bye (reason={})", peer->remote_endpoint(), body.reason);
            break;
        } else if (cmd == cmd_t::cmd_stream_setup) {
            stream_setup_body body {};
            if (!co_await read_exact(*peer, asio::buffer(&body, sizeof(body)))) {
                break;
            }
            uint32_t size = 0;
            if (!co_await read_exact(*peer, asio::buffer(&size, sizeof(size))) || size > 4096) {
                break;
            }
            std::string blob(size, '\0');
            if (!co_await read_exact(*peer, asio::buffer(blob))) {
                break;
            }
            audio_manager::AudioFormat desired;

            auto reject = [&](uint32_t reason) -> asio::awaitable<void> {
                cmd_t rc = cmd_t::cmd_stream_reject;
                stream_reject_body rb { body.recv_id, reason };
                co_await write_bufs(peer, { asio::buffer(&rc, sizeof(rc)), asio::buffer(&rb, sizeof(rb)) });
            };

            if (!desired.ParseFromString(blob)) {
                spdlog::warn("bad stream format from {}", peer->remote_endpoint());
                co_await reject(reject_unsupported_format);
                continue;
            }

            if (!_config.send_enabled) {
                co_await reject(reject_no_capture);
                continue;
            }

            // The peer receives on its TCP source IP at the UDP port it told us.
            // Some tunnels (Tailscale userspace on Android) terminate the TCP
            // connection on a local proxy, so the source IP is loopback: in that
            // case trust the address the peer advertised in the setup body.
            asio::ip::address peer_addr = peer->remote_endpoint().address();
            if (peer_addr.is_loopback() && body.client_ip != 0) {
                peer_addr = asio::ip::make_address_v4(body.client_ip);
            }
            session->send_id = body.recv_id;
            session->peer_udp = ip::udp::endpoint(peer_addr, body.udp_port);
            session->has_peer_udp = true;

            cmd_t ac = cmd_t::cmd_stream_accept;
            stream_id_body ab { body.recv_id };
            if (!co_await write_bufs(peer, { asio::buffer(&ac, sizeof(ac)), asio::buffer(&ab, sizeof(ab)) })) {
                break;
            }
            spdlog::info("outbound stream {} accepted by {} udp://{}", session->send_id, peer->remote_endpoint(), session->peer_udp);

            if (!_capture_running) {
                _capture_running = true;
                _audio_manager->start_capture(shared_from_this(), _config.capture);
            }
            asio::co_spawn(*_ioc, send_stream_when_ready(session), asio::detached);
        } else if (cmd == cmd_t::cmd_stream_accept) {
            stream_id_body body {};
            if (!co_await read_exact(*peer, asio::buffer(&body, sizeof(body)))) {
                break;
            }
            spdlog::info("peer {} accepted our inbound request {}", peer->remote_endpoint(), body.stream_id);
        } else if (cmd == cmd_t::cmd_stream_reject) {
            stream_reject_body body {};
            if (!co_await read_exact(*peer, asio::buffer(&body, sizeof(body)))) {
                break;
            }
            spdlog::warn("peer {} rejected stream {} (reason={})", peer->remote_endpoint(), body.stream_id, body.reason);
            if (body.stream_id == session->recv_id) {
                session->recv_id = 0;
            }
        } else if (cmd == cmd_t::cmd_stream_start) {
            stream_id_body body {};
            if (!co_await read_exact(*peer, asio::buffer(&body, sizeof(body)))) {
                break;
            }
            uint32_t size = 0;
            if (!co_await read_exact(*peer, asio::buffer(&size, sizeof(size))) || size > 4096) {
                break;
            }
            std::string blob(size, '\0');
            if (!co_await read_exact(*peer, asio::buffer(blob))) {
                break;
            }
            audio_manager::AudioFormat format;
            if (!format.ParseFromString(blob)) {
                spdlog::error("invalid stream format from {}", peer->remote_endpoint());
                break;
            }

            auto reject_and_stop = [&](uint32_t reason) -> asio::awaitable<void> {
                cmd_t rc = cmd_t::cmd_stream_reject;
                stream_reject_body rb { body.stream_id, reason };
                co_await write_bufs(peer, { asio::buffer(&rc, sizeof(rc)), asio::buffer(&rb, sizeof(rb)) });
                cmd_t sc = cmd_t::cmd_stream_stop;
                stream_id_body sb { body.stream_id };
                co_await write_bufs(peer, { asio::buffer(&sc, sizeof(sc)), asio::buffer(&sb, sizeof(sb)) });
            };

            if (body.stream_id != session->recv_id) {
                spdlog::warn("unexpected stream start id {} (want {})", body.stream_id, session->recv_id);
                co_await reject_and_stop(reject_unspecified);
                continue;
            }
            if (_playback_owner && _playback_owner != session) {
                spdlog::warn("playback busy, rejecting stream {} from {}", body.stream_id, peer->remote_endpoint());
                co_await reject_and_stop(reject_busy);
                continue;
            }
            // The Windows sink renders PCM16 only; refuse anything else
            // instead of feeding it garbage.
            if (format.encoding() != audio_manager::AudioFormat::ENCODING_PCM_16BIT
                || format.channels() < 1 || format.channels() > 8
                || format.sample_rate() < 8000 || format.sample_rate() > 192000) {
                spdlog::warn("unsupported inbound format: enc={} ch={} rate={}", (int)format.encoding(), format.channels(), format.sample_rate());
                co_await reject_and_stop(reject_unsupported_format);
                continue;
            }
            bool playback_failed = false;
            try {
                _audio_manager->start_playback(format.sample_rate(), format.channels());
            } catch (const std::exception& e) {
                spdlog::error("start playback failed: {}", e.what());
                playback_failed = true;
            }
            if (playback_failed) {
                co_await reject_and_stop(reject_internal);
                continue;
            }
            _playback_owner = session;
            session->recv_active = true;
            // Best-effort feedback hint: capturing system audio while playing
            // received audio into the same render device forms a loop. Only a
            // warning; the user decides whether to mute one side.
            if (_capture_running && _config.capture.source == audio_manager::source_t::loopback) {
                auto play_id = _audio_manager->playback_endpoint_id();
                bool same_device = play_id.empty() || play_id == "default"
                    || play_id == _config.capture.endpoint_id;
                if (same_device) {
                    spdlog::warn("loopback capture and playback share the render device; "
                                 "a feedback loop (howling) is possible, mute one side if it happens");
                }
            }
            spdlog::info("inbound stream {} started: {} Hz, {} ch, from {}", body.stream_id, format.sample_rate(), format.channels(), peer->remote_endpoint());
        } else if (cmd == cmd_t::cmd_stream_stop) {
            stream_id_body body {};
            if (!co_await read_exact(*peer, asio::buffer(&body, sizeof(body)))) {
                break;
            }
            if (body.stream_id == session->recv_id && session->recv_active) {
                release_playback(session);
                spdlog::info("inbound stream {} stopped by peer", body.stream_id);
            }
        } else {
            spdlog::error("{} unknown cmd {}", __func__, (uint32_t)cmd);
            break;
        }
    }
    spdlog::trace("stop {}", __func__);
}

asio::awaitable<void> network_manager::send_stream_when_ready(std::shared_ptr<peer_session> session)
{
    auto peer = session->tcp;
    audio_manager::AudioFormat format;
    bool ready = false;

    for (int i = 0; i < 200; ++i) { // up to 10 s
        if (!_sessions.contains(peer) || session->send_id == 0) {
            co_return;
        }
        if (_audio_manager->get_capture_format(format)) {
            ready = true;
            break;
        }
        steady_timer timer(*_ioc);
        timer.expires_after(50ms);
        auto [ec] = co_await timer.async_wait();
        if (ec) {
            co_return;
        }
    }

    if (!_sessions.contains(peer) || session->send_id == 0) {
        co_return;
    }

    if (!ready) {
        spdlog::error("capture did not become ready, rejecting outbound stream {}", session->send_id);
        cmd_t rc = cmd_t::cmd_stream_reject;
        stream_reject_body rb { session->send_id, reject_internal };
        co_await write_bufs(peer, { asio::buffer(&rc, sizeof(rc)), asio::buffer(&rb, sizeof(rb)) });
        session->send_id = 0;
        maybe_stop_capture();
        co_return;
    }

    auto blob = std::make_shared<std::string>(format.SerializeAsString());
    uint32_t size = (uint32_t)blob->size();
    cmd_t cmd = cmd_t::cmd_stream_start;
    stream_id_body body { session->send_id };
    auto [ec, n] = co_await asio::async_write(*peer, std::array<asio::const_buffer, 4> {
        asio::buffer(&cmd, sizeof(cmd)),
        asio::buffer(&body, sizeof(body)),
        asio::buffer(&size, sizeof(size)),
        asio::buffer(*blob),
    });
    if (!ec) {
        session->send_active = true;
        spdlog::info("outbound stream {} started: {} Hz, {} ch, enc={}", session->send_id, format.sample_rate(), format.channels(), (int)format.encoding());
    }
}

asio::awaitable<void> network_manager::heartbeat_loop(std::shared_ptr<peer_session> session)
{
    auto peer = session->tcp;
    uint32_t tick = 0;
    while (true) {
        steady_timer timer(*_ioc);
        timer.expires_after(3s);
        auto [ec] = co_await timer.async_wait();
        if (ec) {
            break;
        }
        if (!_sessions.contains(peer)) {
            break;
        }
        if (std::chrono::steady_clock::now() - session->last_rx > _heartbeat_timeout) {
            spdlog::info("heartbeat timeout {}", peer->remote_endpoint());
            close_session(session);
            break;
        }
        if (!co_await write_cmd(peer, cmd_t::cmd_heartbeat)) {
            close_session(session);
            break;
        }

        // UDP PING every 6 s keeps NAT / VPN mappings alive in both directions.
        // Header-only datagram; the receiver ignores its seq.
        if (++tick % 2 == 0 && session->has_peer_udp && session->send_id != 0 && _udp_socket) {
            auto header = std::make_shared<udp_header>();
            header->stream_id = session->send_id;
            header->seq = 0xFFFFFFFFu;
            header->timestamp_ns = (uint64_t)std::chrono::duration_cast<std::chrono::nanoseconds>(
                std::chrono::steady_clock::now().time_since_epoch()).count();
            _udp_socket->async_send_to(asio::buffer(header.get(), sizeof(*header)), session->peer_udp,
                [header](const asio::error_code&, std::size_t) { });
        }
    }
    spdlog::trace("stop {}", __func__);
}

asio::awaitable<void> network_manager::udp_recv_loop()
{
    std::array<uint8_t, 65536> buffer {};
    bool first_audio_logged = false;
    int recv_errors = 0;
    while (true) {
        ip::udp::endpoint from;
        auto [ec, size] = co_await _udp_socket->async_receive_from(asio::buffer(buffer), from);
        if (ec) {
            if (ec == asio::error::operation_aborted) {
                co_return; // socket closed by stop()
            }
            // A peer that just went away can bounce ICMP port unreachable back
            // into this receive call (Windows reports it as ECONNREFUSED, or a
            // reset it inherits from the last send). One dead target in dual
            // mode must not kill the shared socket, but a stale endpoint can
            // repeat this many times per second, so only spot-log it.
            if (++recv_errors == 1 || recv_errors % 60 == 0) {
                spdlog::warn("{} {} ({} so far)", __func__, ec.message(), recv_errors);
            }
            continue;
        }
        recv_errors = 0;
        if (size < sizeof(udp_header)) {
            continue; // no legacy 4 byte bind packet exists in v2
        }

        udp_header header {};
        std::memcpy(&header, buffer.data(), sizeof(header));
        auto session = find_session_by_recv_id(header.stream_id);
        if (!session) {
            continue;
        }
        session->last_rx = std::chrono::steady_clock::now();
        // Follow NAT rebinds: the peer's audio source address is authoritative.
        if (!session->has_peer_udp || session->peer_udp != from) {
            session->peer_udp = from;
            session->has_peer_udp = true;
        }
        if (size == sizeof(udp_header)) {
            continue; // PING
        }
        if (!session->recv_active) {
            continue;
        }
        if (!first_audio_logged) {
            first_audio_logged = true;
            spdlog::info("inbound audio from {}", from);
        }
        _audio_manager->push_playback_audio(buffer.data() + sizeof(header), size - sizeof(header));
    }
}

void network_manager::close_session(std::shared_ptr<peer_session> session)
{
    auto peer = session->tcp;
    auto it = _sessions.find(peer);
    if (it == _sessions.end()) {
        return; // already closed by the other loop
    }
    spdlog::info("close {}", peer->remote_endpoint());
    _sessions.erase(it);
    if (session->ready) {
        --_session_count;
        spdlog::info("sessions  {} active", (int)_session_count);
    }

    release_playback(session);
    session->send_id = 0;
    session->send_active = false;
    maybe_stop_capture();

    std::error_code ig;
    peer->shutdown(ip::tcp::socket::shutdown_both, ig);
    peer->close(ig);
}

void network_manager::release_playback(const std::shared_ptr<peer_session>& session)
{
    if (_playback_owner == session) {
        _audio_manager->stop_playback();
        _playback_owner = nullptr;
    }
    session->recv_active = false;
}

void network_manager::maybe_stop_capture()
{
    if (!_capture_running) {
        return;
    }
    for (auto& [tcp, s] : _sessions) {
        if (s->send_id != 0) {
            return;
        }
    }
    _capture_running = false;
    _audio_manager->stop_capture();
    spdlog::info("no outbound streams left, capture stopped");
}

std::shared_ptr<network_manager::peer_session> network_manager::find_session_by_recv_id(int32_t id)
{
    if (id <= 0) {
        return nullptr;
    }
    for (auto& [tcp, s] : _sessions) {
        if (s->recv_id == id) {
            return s;
        }
    }
    return nullptr;
}

void network_manager::send_audio_to_peers(const char* data, size_t count, int block_align)
{
    if (count == 0 || block_align <= 0 || !_ioc) {
        return;
    }

    // Visualizer tap: one capture feeds every send stream, so this is the
    // single place where the outgoing PCM is complete and format-stable.
    if (sound_meter::instance().enabled() && _audio_manager) {
        audio_manager::AudioFormat format;
        if (_audio_manager->get_capture_format(format)) {
            sound_meter::instance().capture().feed(data, count, format.encoding(), format.channels(), format.sample_rate());
        }
    }

    constexpr int ip_header_size = 20;
    constexpr int udp_header_size = 8;
    int max_seg_size = _config.mtu - ip_header_size - udp_header_size - (int)sizeof(udp_header);
    max_seg_size -= max_seg_size % block_align; // one single sample can't be divided
    if (max_seg_size <= 0) {
        return;
    }

    std::list<std::shared_ptr<std::vector<uint8_t>>> seg_list;
    for (size_t begin_pos = 0; begin_pos < count;) {
        const size_t real_seg_size = std::min(count - begin_pos, (size_t)max_seg_size);
        auto seg = std::make_shared<std::vector<uint8_t>>(real_seg_size);
        std::copy((const uint8_t*)data + begin_pos, (const uint8_t*)data + begin_pos + real_seg_size, seg->begin());
        seg_list.push_back(seg);
        begin_pos += real_seg_size;
    }

    auto timestamp_ns = (uint64_t)std::chrono::duration_cast<std::chrono::nanoseconds>(
                            std::chrono::steady_clock::now().time_since_epoch())
                            .count();

    asio::post(*_ioc, [seg_list = std::move(seg_list), self = shared_from_this(), timestamp_ns] {
        for (const auto& seg : seg_list) {
            for (auto& [tcp, session] : self->_sessions) {
                if (!session->send_active || !session->has_peer_udp) {
                    continue;
                }
                auto header = std::make_shared<udp_header>();
                header->stream_id = session->send_id;
                header->seq = session->out_seq++;
                header->timestamp_ns = timestamp_ns;
                std::array<asio::const_buffer, 2> buffers = {
                    asio::buffer(header.get(), sizeof(*header)),
                    asio::buffer(*seg),
                };
                self->_udp_socket->async_send_to(buffers, session->peer_udp, [seg, header](const asio::error_code&, std::size_t) { });
            }
        }
    });
}