#include "config.h"
#include "audio_manager.hpp"
#include "network_manager.hpp"

#include <cxxopts.hpp>
#include <iostream>
#include <spdlog/spdlog.h>

using string = std::string;

namespace {

// "[host][:port]" for listen, "host:port" for connect. Default port 65530.
std::pair<string, uint16_t> parse_endpoint(const string& s, bool host_required)
{
    size_t pos = s.find(':');
    string host = s.substr(0, pos);
    uint16_t port = 65530;
    if (pos != string::npos) {
        // Parse as int first: casting straight to uint16_t silently turned
        // 65540 into 4, so an out-of-range port must be rejected instead.
        int parsed = 0;
        try {
            parsed = std::stoi(s.substr(pos + 1));
        } catch (const std::exception&) {
            throw std::invalid_argument("invalid port in \"" + s + "\"");
        }
        if (parsed < 1 || parsed > 65535) {
            throw std::invalid_argument("port out of range in \"" + s + "\" (1-65535)");
        }
        port = static_cast<uint16_t>(parsed);
    }
    if (host.empty()) {
        if (host_required) {
            throw std::invalid_argument("connect needs a host, e.g. 192.168.1.2:65530");
        }
        host = "0.0.0.0";
    }
    return { host, port };
}

const char* source_name(audio_manager::source_t source)
{
    switch (source) {
    case audio_manager::source_t::loopback:
        return "system audio (loopback)";
    case audio_manager::source_t::device:
        return "microphone / recording device";
    case audio_manager::source_t::tone:
        return "test tone";
    }
    return "unknown";
}

// One compact block a user can read before any stream starts: what this end
// does, where peers should aim at, and which directions carry audio.
void print_run_banner(bool listening, const string& host, uint16_t port, const network_manager::run_config& config,
                      const string& playback_endpoint, const string& recv_dump)
{
    spdlog::info("audio-share {} | {}", AUDIO_SHARE_VERSION, listening ? "listen: accept any number of peers" : "connect: dial one peer");

    if (listening) {
        spdlog::info("bind      {}:{}", host, port);
        std::vector<std::string> reachable;
        for (auto&& address : network_manager::get_address_list()) {
            if (address.rfind("127.", 0) == 0 || address.rfind("169.254.", 0) == 0) {
                continue; // not reachable from another machine
            }
            reachable.push_back(fmt::format("{}:{}", address, port));
        }
        if (reachable.empty()) {
            spdlog::info("peers     no local address detected, check the adapter");
        } else {
            std::string list = reachable[0];
            for (size_t i = 1; i < reachable.size() && i < 3; ++i) {
                list += ", " + reachable[i];
            }
            if (reachable.size() > 3) {
                list += fmt::format(" (+{} more)", reachable.size() - 3);
            }
            spdlog::info("peers     dial in from: {}", list);
        }
    } else {
        spdlog::info("dial      {}:{}", host, port);
    }

    if (config.send_enabled) {
        std::string format = "default format";
        if (config.capture.sample_rate || config.capture.channels) {
            format = fmt::format("{} Hz {} ch", config.capture.sample_rate ? std::to_string(config.capture.sample_rate) : "auto",
                                 config.capture.channels ? std::to_string(config.capture.channels) : "auto");
        }
        spdlog::info("send      {} | {} | mtu {} = {} B/packet", source_name(config.capture.source), format, config.mtu,
                     config.mtu - 20 - 8);
    } else {
        spdlog::info("send      disabled (--no-send), receive only");
    }

    if (config.recv_enabled) {
        std::string line = fmt::format("recv      play on {}", playback_endpoint.empty() ? "the default device" : playback_endpoint);
        if (!recv_dump.empty()) {
            line += fmt::format(" | dump {}", recv_dump);
        }
        spdlog::info("{}", line);
    } else {
        spdlog::info("recv      disabled (--no-recv), send only");
    }
}

} // namespace

int main(int argc, char* argv[])
{
    auto default_address = network_manager::get_default_address();

    std::string help_string = "Symmetric peer audio sharing. Either end can listen or connect,\n"
                              "or do both at once toward different endpoints;\n"
                              "after the handshake both directions stream independently.\n"
                              "Example:\n";
    help_string += fmt::format("  {} --listen\n", AUDIO_SHARE_BIN_NAME);
    help_string += fmt::format("  {} --listen=0.0.0.0:65530 --capture-source loopback\n", AUDIO_SHARE_BIN_NAME);
    help_string += fmt::format("  {} --connect={}:65530\n", AUDIO_SHARE_BIN_NAME, default_address.empty() ? "192.168.3.2" : default_address);
    help_string += fmt::format("  {} --connect=192.168.3.2 --capture-source device -e \"capture:<id>\"\n", AUDIO_SHARE_BIN_NAME);
    help_string += fmt::format("  {} --listen=0.0.0.0:65530 --connect=192.168.3.2:65530\n", AUDIO_SHARE_BIN_NAME);
    help_string += fmt::format("  {} --connect=192.168.3.2 --no-send --playback-endpoint virtual-mic\n", AUDIO_SHARE_BIN_NAME);
    help_string += fmt::format("  {} -l\n", AUDIO_SHARE_BIN_NAME);
    cxxopts::Options options(AUDIO_SHARE_BIN_NAME, help_string);

    // clang-format off
    options.add_options()
        ("h,help", "Print usage")
        ("l,list-endpoint", "List available endpoints")
        ("b,listen", "Listen address. If not set, will use default. Can be combined with --connect.", cxxopts::value<string>()->implicit_value(default_address), "[host][:<port>]")
        ("c,connect", "Dial this peer and keep reconnecting with backoff. Can be combined with --listen.", cxxopts::value<string>(), "<host>[:<port>]")
        ("capture-source", "Audio source to send: loopback (system audio), device (microphone etc., see -l), tone (test pattern)", cxxopts::value<string>()->default_value("loopback"), "[source]")
        ("no-send", "Do not capture or send audio, receive only")
        ("no-recv", "Do not play received audio, send only")
        ("e,endpoint", "Specify the endpoint id. If not set or set \"default\", will use default", cxxopts::value<string>()->default_value("default"), "[endpoint]")
        ("encoding", "Specify the capture encoding. If not set or set \"default\", will use default", cxxopts::value<audio_manager::encoding_t>()->default_value("default"), "[encoding]")
        ("list-encoding", "List available encoding")
        ("channels", "Specify the capture channels. If not set or set \"0\", will use default", cxxopts::value<int>()->default_value("0"), "[channels]")
        ("sample-rate", "Specify the capture sample rate(Hz). If not set or set \"0\", will use default. The common values are 44100, 48000, etc.", cxxopts::value<int>()->default_value("0"), "[sample_rate]")
        ("playback-endpoint", "Render endpoint used to play received audio. Empty means the default device. \"virtual-mic\" routes audio into an installed virtual audio cable (VB-CABLE etc.) so other apps see it as a microphone.", cxxopts::value<string>()->default_value(""), "[endpoint]")
        ("recv-dump", "Diagnostics: append received raw PCM to this file", cxxopts::value<string>()->default_value(""), "[path]")
        ("mtu", "Specify the MTU of the network path, it decides the UDP audio segment size. Default 1280 works on LAN and VPN tunnels (WireGuard 1420, Tailscale 1280).", cxxopts::value<int>()->default_value("1280"), "bytes")
        ("V,verbose", "Set log level to \"trace\"")
        ("v,version", "Show version")
        ;
    // clang-format on

    try {
        auto result = options.parse(argc, argv);
        if (result.count("help")) {
            std::cout << options.help();
            return EXIT_SUCCESS;
        }

        if (result.count("version")) {
            fmt::println("{}\nversion: {}\nurl: {}\n", AUDIO_SHARE_BIN_NAME, AUDIO_SHARE_VERSION, AUDIO_SHARE_HOMEPAGE);
            return EXIT_SUCCESS;
        }

        if (result.count("verbose")) {
            spdlog::set_level(spdlog::level::trace);
        }

        if (result.count("list-endpoint")) {
            auto audio_manager = std::make_shared<class audio_manager>();
            auto endpoint_list = audio_manager->get_endpoint_list();
            auto default_endpoint = audio_manager->get_default_endpoint();
            auto s = fmt::format("endpoint list:\n");
            for (auto&& [id, name] : endpoint_list) {
                s += fmt::format("\t{} id: {:4} name: {}\n", (id == default_endpoint ? '*' : ' '), id, name);
            }
            s += fmt::format("total: {}\n", endpoint_list.size());
            std::cout << s;
            return EXIT_SUCCESS;
        }

        if (result.count("list-encoding")) {
            std::vector<std::pair<string, string>> array = {
                { "default", "Default encoding (16 bit integer PCM)" },
                { "f32", "32 bit floating-point PCM" },
                { "s8", "8 bit integer PCM" },
                { "s16", "16 bit integer PCM" },
                { "s24", "24 bit integer PCM" },
                { "s32", "32 bit integer PCM" },
            };
            fmt::println("encoding list:");
            for(auto&& e : array) {
                fmt::println("\t{}\t\t{}", e.first, e.second);
            }
            return EXIT_SUCCESS;
        }

        if (result.count("listen") || result.count("connect")) {
            auto audio_manager = std::make_shared<class audio_manager>();

            network_manager::run_config config;
            config.capture.endpoint_id = result["endpoint"].as<string>();
            config.capture.encoding = result["encoding"].as<audio_manager::encoding_t>();
            config.capture.channels = result["channels"].as<int>();
            config.capture.sample_rate = result["sample-rate"].as<int>();
            config.mtu = result["mtu"].as<int>();
            config.send_enabled = !result.count("no-send");
            config.recv_enabled = !result.count("no-recv");

            auto source = result["capture-source"].as<string>();
            if (source == "loopback") {
                config.capture.source = audio_manager::source_t::loopback;
            } else if (source == "device" || source == "mic") {
                config.capture.source = audio_manager::source_t::device;
            } else if (source == "tone") {
                config.capture.source = audio_manager::source_t::tone;
            } else {
                throw std::invalid_argument(fmt::format("unknown capture source \"{}\", expected loopback|device|tone", source));
            }
            // A "capture:<id>" endpoint always means a recording device.
            if (config.capture.source != audio_manager::source_t::tone
                && audio_manager::source_from_endpoint_id(config.capture.endpoint_id) == audio_manager::source_t::device) {
                config.capture.source = audio_manager::source_t::device;
            }

            audio_manager::playback_config playback_config;
            playback_config.endpoint_id = result["playback-endpoint"].as<string>();
            audio_manager->set_playback_config(playback_config);
            audio_manager->set_recv_dump_path(result["recv-dump"].as<string>());

            auto network_manager = std::make_shared<class network_manager>(audio_manager);

            if (result.count("listen") && result.count("connect")) {
                // Dual mode: serve receivers on one endpoint while dialing
                // another; both legs share the capture and playback paths.
                auto [lhost, lport] = parse_endpoint(result["listen"].as<string>(), false);
                auto [chost, cport] = parse_endpoint(result["connect"].as<string>(), true);
                print_run_banner(true, lhost, lport, config, playback_config.endpoint_id, result["recv-dump"].as<string>());
                print_run_banner(false, chost, cport, config, playback_config.endpoint_id, result["recv-dump"].as<string>());
                network_manager->start_dual(lhost, lport, chost, cport, config);
            } else if (result.count("listen")) {
                auto [host, port] = parse_endpoint(result["listen"].as<string>(), false);
                print_run_banner(true, host, port, config, playback_config.endpoint_id, result["recv-dump"].as<string>());
                network_manager->start_listen(host, port, config);
            } else {
                auto [host, port] = parse_endpoint(result["connect"].as<string>(), true);
                print_run_banner(false, host, port, config, playback_config.endpoint_id, result["recv-dump"].as<string>());
                network_manager->start_connect(host, port, config);
            }
            network_manager->wait();

            return EXIT_SUCCESS;
        }

        // no arg
        std::cerr << options.help();
    } catch (const cxxopts::exceptions::exception& e) {
        std::cerr << e.what() << '\n'
                  << options.help();
        return EXIT_FAILURE;
    } catch (const std::exception& ec) {
        std::cerr << ec.what() << '\n';
        return EXIT_FAILURE;
    }
}