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

#ifndef NETWORK_MANAGER_HPP
#define NETWORK_MANAGER_HPP

#include <memory>
#include <vector>
#include <string>
#include <map>
#include <atomic>

#include "pre_asio.hpp"
#include <asio.hpp>
#include <asio/use_awaitable.hpp>

#include "audio_manager.hpp"
#include "protocol.hpp"

// Symmetric peer network manager (protocol v2).
//
// start_listen(): bind TCP+UDP on host:port, accept any number of peers.
// start_connect(): dial host:port with exponential backoff, one session.
// start_dual(): both legs at once, one listener socket plus one dialer
// session toward a different endpoint, sharing a single UDP socket.
// After the HELLO handshake both roles run the same session state machine:
// each end may capture+send and receive+play, independently per direction.
class network_manager : public std::enable_shared_from_this<network_manager>
{
    using default_token = asio::as_tuple_t<asio::use_awaitable_t<>>;
    using tcp_acceptor = default_token::as_default_on_t<asio::ip::tcp::acceptor>;
    using tcp_socket = default_token::as_default_on_t<asio::ip::tcp::socket>;
    using udp_socket = default_token::as_default_on_t<asio::ip::udp::socket>;
    using steady_timer = default_token::as_default_on_t<asio::steady_timer>;

    using cmd_t = audio_share::cmd_t;

    struct peer_session {
        std::shared_ptr<tcp_socket> tcp;
        uint32_t peer_caps = 0;
        bool ready = false; // handshake finished

        // send direction: we capture, the peer receives
        int32_t send_id = 0;        // id allocated by the peer
        bool send_active = false;   // STREAM_START has been sent
        uint32_t out_seq = 0;
        asio::ip::udp::endpoint peer_udp;
        bool has_peer_udp = false;

        // receive direction: the peer captures, we play
        int32_t recv_id = 0;        // id allocated by us
        bool recv_active = false;   // STREAM_START received, playback running

        std::chrono::steady_clock::time_point last_rx;
    };

    using session_list_t = std::map<std::shared_ptr<tcp_socket>, std::shared_ptr<peer_session>>;

public:
    struct run_config {
        audio_manager::capture_config capture;
        bool send_enabled = true;
        bool recv_enabled = true;
        int mtu = 1280;
    };

    explicit network_manager(std::shared_ptr<audio_manager>& audio_manager);

    static std::vector<std::string> get_address_list();
    static std::string get_default_address();
private:
    static std::string select_default_address(const std::vector<std::string>& address_list);

public:
    void start_listen(const std::string& host, uint16_t port, const run_config& config);
    void start_connect(const std::string& host, uint16_t port, const run_config& config);
    // Listen on one endpoint and dial another at the same time. The dial leg
    // reuses the listener's UDP socket (bound to the listen port), so peers on
    // both legs learn a reachable UDP endpoint from STREAM_SETUP.
    void start_dual(const std::string& listen_host, uint16_t listen_port,
                    const std::string& connect_host, uint16_t connect_port,
                    const run_config& config);
    void stop();
    void wait();
    bool is_running() const;

    // UI helpers: number of ready sessions, and which legs are active.
    int session_count() const { return _session_count; }
    bool is_dialer() const { return _dialer; }
    bool is_listener() const { return _listening; }

    uint32_t local_caps() const;

private:
    void start_common(const run_config& config);
    void setup_listen(const std::string& host, uint16_t port);
    void setup_udp_listen(const std::string& host, uint16_t port);
    void setup_udp_ephemeral();
    void launch_thread();
    asio::awaitable<void> accept_tcp_loop(tcp_acceptor acceptor);
    asio::awaitable<void> connect_loop(std::string host, uint16_t port);
    asio::awaitable<void> session_loop(std::shared_ptr<tcp_socket> peer, uint16_t role);
    asio::awaitable<void> read_loop(std::shared_ptr<peer_session> session);
    asio::awaitable<void> heartbeat_loop(std::shared_ptr<peer_session> session);
    asio::awaitable<void> send_stream_when_ready(std::shared_ptr<peer_session> session);
    asio::awaitable<void> udp_recv_loop();
    // Fire-and-forget NAT punch: repeated empty datagrams toward the peer so a
    // listener behind a local proxy learns our real UDP endpoint.
    asio::awaitable<void> udp_punch(asio::ip::udp::endpoint target, int32_t stream_id);

    void close_session(std::shared_ptr<peer_session> session);
    void maybe_stop_capture();
    void release_playback(const std::shared_ptr<peer_session>& session);
    std::shared_ptr<peer_session> find_session_by_recv_id(int32_t id);

    asio::awaitable<bool> write_cmd(std::shared_ptr<tcp_socket> peer, cmd_t cmd);
    asio::awaitable<bool> write_bufs(std::shared_ptr<tcp_socket> peer, std::vector<asio::const_buffer> bufs);

public:
    // Called from the capture thread; fans one PCM block out to every session
    // with an active send stream, stamped with that session's send_id.
    void send_audio_to_peers(const char* data, size_t count, int block_align);

    std::shared_ptr<asio::io_context> _ioc;

private:
    std::shared_ptr<audio_manager> _audio_manager;
    std::thread _net_thread;
    std::unique_ptr<udp_socket> _udp_socket;
    uint16_t _local_udp_port = 0;
    session_list_t _sessions;
    std::shared_ptr<peer_session> _playback_owner; // single playback device, first stream wins
    bool _capture_running = false;
    std::atomic_bool _running { false };
    std::atomic_int _session_count { 0 };
    bool _dialer = false;
    bool _listening = false;
    run_config _config;
    int32_t _next_recv_id = 0; // unique across sessions on this UDP socket
    constexpr static auto _heartbeat_timeout = std::chrono::seconds(6);
};

#endif // !NETWORK_MANAGER_HPP