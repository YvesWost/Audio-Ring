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

void network_manager::start_server(const std::string& host, uint16_t port, const audio_manager::capture_config& capture_config, int mtu)
{
    // 576 is the minimum IPv4 MTU; 9000 is a safe upper bound for jumbo frames.
    // The default 1280 leaves room for WireGuard (1420) and Tailscale (1280) tunnels.
    if (mtu < 576 || mtu > 9000) {
        throw std::invalid_argument(fmt::format("invalid mtu {}, expected 576..9000", mtu));
    }
    _mtu = mtu;

    _ioc = std::make_shared<asio::io_context>();
    {
        ip::tcp::endpoint endpoint { ip::make_address(host), port };

        ip::tcp::acceptor acceptor(*_ioc, endpoint.protocol());
        acceptor.set_option(ip::tcp::acceptor::reuse_address(true));
        acceptor.bind(endpoint);
        acceptor.listen();

        _audio_manager->start_loopback_recording(shared_from_this(), capture_config);
        asio::co_spawn(*_ioc, accept_tcp_loop(std::move(acceptor)), asio::detached);

        // start tcp success
        spdlog::info("tcp listen success on {}", endpoint);
    }

    {
        ip::udp::endpoint endpoint { ip::make_address(host), port };
        _udp_server = std::make_unique<udp_socket>(*_ioc, endpoint.protocol());
        _udp_server->bind(endpoint);
        asio::co_spawn(*_ioc, accept_udp_loop(), asio::detached);

        // start udp success
        spdlog::info("udp listen success on {}", endpoint);
    }

    _net_thread = std::thread([self = shared_from_this()] {
        self->_ioc->run();
    });

    spdlog::info("udp mtu: {}, max audio payload: {} bytes", _mtu, _mtu - 20 - 8);
    spdlog::info("server started");
}

void network_manager::stop_server()
{
    if (_ioc) {
        _ioc->stop();
    }
    _net_thread.join();
    _audio_manager->stop();
    _capture_up_id = 0;
    _playing_peer_list.clear();
    _udp_server = nullptr;
    _ioc = nullptr;
    spdlog::info("server stopped");
}

void network_manager::wait_server()
{
    _net_thread.join();
}

bool network_manager::is_running() const
{
    return _ioc != nullptr;
}

asio::awaitable<void> network_manager::read_loop(std::shared_ptr<tcp_socket> peer)
{
    while (true) {
        cmd_t cmd = cmd_t::cmd_none;
        auto [ec, _] = co_await asio::async_read(*peer, asio::buffer(&cmd, sizeof(cmd)));
        if (ec) {
            close_session(peer);
            spdlog::trace("{} {}", __func__, ec);
            break;
        }

        spdlog::trace("cmd {}", (uint32_t)cmd);

        if (cmd == cmd_t::cmd_get_format) {
            auto format = _audio_manager->get_format_binary();
            auto size = (uint32_t)format.size();
            std::array<asio::const_buffer, 3> buffers = {
                asio::buffer(&cmd, sizeof(cmd)),
                asio::buffer(&size, sizeof(size)),
                asio::buffer(format),
            };
            auto [ec, _] = co_await asio::async_write(*peer, buffers);
            if (ec) {
                close_session(peer);
                spdlog::trace("{} {}", __func__, ec);
                break;
            }
        } else if (cmd == cmd_t::cmd_start_play) {
            int id = add_playing_peer(peer);
            if (id <= 0) {
                spdlog::error("{} id error", __func__);
                close_session(peer);
                spdlog::trace("{} {}", __func__, ec);
                break;
            }
            std::array<asio::const_buffer, 2> buffers = {
                asio::buffer(&cmd, sizeof(cmd)),
                asio::buffer(&id, sizeof(id)),
            };
            auto [ec, _] = co_await asio::async_write(*peer, buffers);
            if (ec) {
                spdlog::trace("{} {}", __func__, ec);
                close_session(peer);
                break;
            }
            asio::co_spawn(*_ioc, heartbeat_loop(peer), asio::detached);
        } else if (cmd == cmd_t::cmd_start_capture) {
            uint32_t size = 0;
            auto [ec, _] = co_await asio::async_read(*peer, asio::buffer(&size, sizeof(size)));
            if (ec || size == 0 || size > 4096) {
                close_session(peer);
                break;
            }
            std::string buf(size, '\0');
            std::tie(ec, _) = co_await asio::async_read(*peer, asio::buffer(buf));
            if (ec) {
                close_session(peer);
                break;
            }
            audio_manager::AudioFormat format;
            int id = 0;
            if (format.ParseFromString(buf)) {
                id = add_capture_peer(peer, format.sample_rate(), format.channels(), format.encoding());
            } else {
                spdlog::error("{} invalid audio format", __func__);
            }
            std::array<asio::const_buffer, 2> buffers = {
                asio::buffer(&cmd, sizeof(cmd)),
                asio::buffer(&id, sizeof(id)),
            };
            std::tie(ec, _) = co_await asio::async_write(*peer, buffers);
            if (ec) {
                close_session(peer);
                break;
            }
        } else if (cmd == cmd_t::cmd_stop_capture) {
            auto it = _playing_peer_list.find(peer);
            if (it != _playing_peer_list.end() && it->second->up_id != 0) {
                remove_capture_peer(it->second->up_id);
                it->second->up_id = 0;
            }
        } else if (cmd == cmd_t::cmd_heartbeat) {
            auto it = _playing_peer_list.find(peer);
            if (it != _playing_peer_list.end()) {
                it->second->last_tick = std::chrono::steady_clock::now();
            }
        } else {
            spdlog::error("{} error cmd", __func__);
            close_session(peer);
            break;
        }
    }
    spdlog::trace("stop {}", __func__);
}

asio::awaitable<void> network_manager::heartbeat_loop(std::shared_ptr<tcp_socket> peer)
{
    std::error_code ec;
    size_t _;

    steady_timer timer(*_ioc);
    while (true) {
        timer.expires_after(3s);
        std::tie(ec) = co_await timer.async_wait();
        if (ec) {
            break;
        }

        if (!peer->is_open()) {
            break;
        }

        auto it = _playing_peer_list.find(peer);
        if (it == _playing_peer_list.end()) {
            spdlog::trace("{} it == _playing_peer_list.end()", __func__);
            close_session(peer);
            break;
        }
        if (std::chrono::steady_clock::now() - it->second->last_tick > _heartbeat_timeout) {
            spdlog::info("{} timeout", it->first->remote_endpoint());
            close_session(peer);
            break;
        }

        auto cmd = cmd_t::cmd_heartbeat;
        std::tie(ec, _) = co_await asio::async_write(*peer, asio::buffer(&cmd, sizeof(cmd)));
        if (ec) {
            spdlog::trace("{} {}", __func__, ec);
            close_session(peer);
            break;
        }
    }
    spdlog::trace("stop {}", __func__);
}

asio::awaitable<void> network_manager::accept_tcp_loop(tcp_acceptor acceptor)
{
    while (true) {
        auto peer = std::make_shared<tcp_socket>(acceptor.get_executor());
        auto [ec] = co_await acceptor.async_accept(*peer);
        if (ec) {
            spdlog::error("{} {}", __func__, ec);
            co_return;
        }

        spdlog::info("accept {}", peer->remote_endpoint());

        // No-Delay
        peer->set_option(ip::tcp::no_delay(true), ec);
        if (ec) {
            spdlog::info("{} {}", __func__, ec);
        }

        asio::co_spawn(acceptor.get_executor(), read_loop(peer), asio::detached);
    }
}

asio::awaitable<void> network_manager::accept_udp_loop()
{
    std::array<uint8_t, 65536> buffer{};
    while (true) {
        ip::udp::endpoint udp_peer;
        auto [ec, size] = co_await _udp_server->async_receive_from(asio::buffer(buffer), udp_peer);
        if (ec) {
            spdlog::info("{} {}", __func__, ec);
            co_return;
        }

        // A 4 byte datagram is the legacy "bind downlink" message: it only
        // carries the stream id so the server learns the return address.
        if (size == sizeof(int)) {
            int id = 0;
            std::memcpy(&id, buffer.data(), sizeof(id));
            fill_udp_peer(id, udp_peer);
            continue;
        }

        // Everything else is an uplink audio datagram: header + PCM.
        if (size <= sizeof(audio_share::udp_header)) {
            continue;
        }
        audio_share::udp_header header{};
        std::memcpy(&header, buffer.data(), sizeof(header));
        if (header.stream_id <= 0) {
            continue;
        }
        if (find_capture_peer(header.stream_id)) {
            // One line on the first uplink datagram makes it obvious that the
            // phone-to-PC direction really started, without spamming the log.
            static std::atomic<bool> uplink_logged{false};
            if (!uplink_logged.exchange(true)) {
                spdlog::info("uplink audio from {}", udp_peer);
            }
            _audio_manager->push_playback_audio(buffer.data() + sizeof(header), size - sizeof(header));
        }
    }
}

auto network_manager::close_session(std::shared_ptr<tcp_socket>& peer) -> playing_peer_list_t::iterator
{
    spdlog::info("close {}", peer->remote_endpoint());
    auto found = _playing_peer_list.find(peer);
    if (found != _playing_peer_list.end() && found->second->up_id != 0) {
        remove_capture_peer(found->second->up_id);
    }
    auto it = remove_playing_peer(peer);
    peer->shutdown(ip::tcp::socket::shutdown_both);
    peer->close();
    return it;
}

int network_manager::add_playing_peer(std::shared_ptr<tcp_socket>& peer)
{
    if (_playing_peer_list.contains(peer)) {
        spdlog::error("{} repeat add tcp://{}", __func__, peer->remote_endpoint());
        return 0;
    }

    auto info = _playing_peer_list[peer] = std::make_shared<peer_info_t>();
    static int g_id = 0;
    info->id = ++g_id;
    info->last_tick = std::chrono::steady_clock::now();

    spdlog::trace("{} add id:{} tcp://{}", __func__, info->id, peer->remote_endpoint());
    return info->id;
}

auto network_manager::remove_playing_peer(std::shared_ptr<tcp_socket>& peer) -> playing_peer_list_t::iterator
{
    auto it = _playing_peer_list.find(peer);
    if (it == _playing_peer_list.end()) {
        spdlog::error("{} repeat remove tcp://{}", __func__, peer->remote_endpoint());
        return it;
    }

    it = _playing_peer_list.erase(it);
    spdlog::trace("{} remove tcp://{}", __func__, peer->remote_endpoint());
    return it;
}

void network_manager::fill_udp_peer(int id, asio::ip::udp::endpoint udp_peer)
{
    auto it = std::find_if(_playing_peer_list.begin(), _playing_peer_list.end(), [id](const playing_peer_list_t::value_type& e) {
        return e.second->id == id;
    });

    if (it == _playing_peer_list.cend()) {
        spdlog::error("{} no tcp peer id:{} udp://{}", __func__, id, udp_peer);
        return;
    }

    if (it->second->has_udp_peer && it->second->udp_peer == udp_peer) {
        return; // periodic keepalive from the client, nothing to update
    }

    it->second->udp_peer = udp_peer;
    it->second->has_udp_peer = true;
    spdlog::info("{} fill udp peer id:{} tcp://{} udp://{}", __func__, id, it->first->remote_endpoint(), udp_peer);
}

int network_manager::add_capture_peer(std::shared_ptr<tcp_socket>& peer, int sample_rate, int channels, int encoding)
{
    auto it = _playing_peer_list.find(peer);
    if (it == _playing_peer_list.end()) {
        // The phone opens a second TCP connection just for the uplink. Register
        // it here; the downlink broadcast skips peers that never sent a UDP
        // address, so it will not receive audio it did not ask for.
        if (add_playing_peer(peer) <= 0) {
            return 0;
        }
        it = _playing_peer_list.find(peer);
    }

    if (encoding != audio_manager::AudioFormat::ENCODING_PCM_16BIT || channels != 2 || sample_rate < 8000 || sample_rate > 192000) {
        spdlog::error("{} unsupported uplink format: encoding={} channels={} sample_rate={}", __func__, encoding, channels, sample_rate);
        return 0;
    }

    if (_capture_up_id != 0) {
        auto owner = find_capture_peer(_capture_up_id);
        if (owner && owner.get() != it->second.get()) {
            spdlog::error("{} another client is already sending audio", __func__);
            return 0;
        }
        remove_capture_peer(_capture_up_id);
    }

    try {
        _audio_manager->start_playback(sample_rate, channels);
    } catch (const std::exception& e) {
        spdlog::error("{} start playback failed: {}", __func__, e.what());
        return 0;
    }

    static int g_up_id = 0;
    int id = ++g_up_id;
    it->second->up_id = id;
    _capture_up_id = id;
    spdlog::info("capture stream {} started: {} Hz, {} ch, from {}", id, sample_rate, channels, peer->remote_endpoint());
    return id;
}

void network_manager::remove_capture_peer(int up_id)
{
    if (up_id == 0 || up_id != _capture_up_id) {
        return;
    }

    _audio_manager->stop_playback();
    for (auto& [peer, info] : _playing_peer_list) {
        if (info->up_id == up_id) {
            info->up_id = 0;
        }
    }
    _capture_up_id = 0;
    spdlog::info("capture stream {} stopped", up_id);
}

std::shared_ptr<network_manager::peer_info_t> network_manager::find_capture_peer(int up_id)
{
    if (up_id == 0) {
        return nullptr;
    }
    for (auto& [peer, info] : _playing_peer_list) {
        if (info->up_id == up_id) {
            return info;
        }
    }
    return nullptr;
}

void network_manager::broadcast_audio_data(const char* data, size_t count, int block_align)
{
    if (count <= 0) {
        return;
    }
    // spdlog::trace("broadcast_audio_data count: {}", count);

    // divide udp frame
    constexpr int ip_header_size = 20;
    constexpr int udp_header_size = 8;
    int max_seg_size = _mtu - ip_header_size - udp_header_size;
    max_seg_size -= max_seg_size % block_align; // one single sample can't be divided
    if (max_seg_size <= 0) {
        return;
    }

    std::list<std::shared_ptr<std::vector<uint8_t>>> seg_list;

    for (int begin_pos = 0; begin_pos < count;) {
        const int real_seg_size = std::min((int)count - begin_pos, max_seg_size);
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
            for (auto& [peer, info] : self->_playing_peer_list) {
                if (!info->has_udp_peer) {
                    continue;
                }
                auto header = std::make_shared<audio_share::udp_header>();
                header->stream_id = info->id;
                header->seq = info->down_seq++;
                header->timestamp_ns = timestamp_ns;
                std::array<asio::const_buffer, 2> buffers = {
                    asio::buffer(header.get(), sizeof(*header)),
                    asio::buffer(*seg),
                };
                self->_udp_server->async_send_to(buffers, info->udp_peer, [seg, header](const asio::error_code&, std::size_t) { });
            }
        }
    });
}
