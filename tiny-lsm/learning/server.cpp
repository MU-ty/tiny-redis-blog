#include <stdexcept>
#ifdef _WIN32
#define WIN32_LEAN_AND_MEAN
#define NOMINMAX
#include <winsock2.h>
#include <ws2tcpip.h>
using Socket = SOCKET;
constexpr Socket invalid_socket = INVALID_SOCKET;
static void close_socket(Socket s) { closesocket(s); }
static bool would_block() { return WSAGetLastError() == WSAEWOULDBLOCK; }
static void nonblocking(Socket s) { u_long one = 1; if (ioctlsocket(s, FIONBIO, &one)) throw std::runtime_error("nonblocking failed"); }
#else
#include <sys/socket.h>
#include <sys/select.h>
#include <netinet/in.h>
#include <arpa/inet.h>
#include <unistd.h>
#include <fcntl.h>
#include <cerrno>
using Socket = int;
constexpr Socket invalid_socket = -1;
static void close_socket(Socket s) { close(s); }
static bool would_block() { return errno == EWOULDBLOCK || errno == EAGAIN || errno == EINTR; }
static void nonblocking(Socket s) { if (fcntl(s, F_SETFL, O_NONBLOCK) < 0) throw std::runtime_error("nonblocking failed"); }
#endif
#include "storage.hpp"
#include <csignal>

using namespace tiny_redis;
static volatile std::sig_atomic_t running = 1;
static void stop(int) { running = 0; }
struct Client { Socket fd; std::string input, output; bool closing = false; };

int main(int argc, char** argv) {
  Socket listener = invalid_socket;
  std::vector<Client> clients;
  try {
    int port = 6379; std::filesystem::path data = "redis-data/appendonly.aof"; bool trace = false;
    for (int i = 1; i < argc; ++i) {
      std::string arg = argv[i];
      if (arg == "--trace") trace = true;
      else if (arg == "--port" && i + 1 < argc) { auto n = integer(argv[++i]); if (n < 1 || n > 65535) throw std::invalid_argument("invalid port"); port = static_cast<int>(n); }
      else if (arg == "--aof" && i + 1 < argc) data = argv[++i];
      else { std::cout << "tiny-redis [--port 6379] [--aof path] [--trace]\n"; return arg == "--help" ? 0 : 1; }
    }
#ifdef _WIN32
    WSADATA wsa{}; if (WSAStartup(MAKEWORD(2, 2), &wsa)) throw std::runtime_error("WSAStartup failed");
#else
    std::signal(SIGPIPE, SIG_IGN);
#endif
    Database db(data, trace);
    listener = socket(AF_INET, SOCK_STREAM, 0);
    if (listener == invalid_socket) throw std::runtime_error("socket failed");
#ifndef _WIN32
    if (listener >= FD_SETSIZE) throw std::runtime_error("listener exceeds select limit");
#endif
    sockaddr_in address{}; address.sin_family = AF_INET; address.sin_port = htons(static_cast<unsigned short>(port));
    address.sin_addr.s_addr = htonl(INADDR_LOOPBACK);
    if (bind(listener, reinterpret_cast<sockaddr*>(&address), sizeof(address)) != 0 || listen(listener, 32) != 0)
      throw std::runtime_error("cannot listen on loopback port (already in use?)");
    nonblocking(listener);
    std::signal(SIGINT, stop); std::signal(SIGTERM, stop);
    std::cout << "tiny-redis listening on 127.0.0.1:" << port << "; AOF always fsync; Ctrl+C to stop" << std::endl;
    while (running) {
      fd_set reads, writes; FD_ZERO(&reads); FD_ZERO(&writes); FD_SET(listener, &reads);
      Socket highest = listener;
      for (auto& c : clients) {
        if (!c.closing && c.output.size() < max_frame) FD_SET(c.fd, &reads);
        if (!c.output.empty()) FD_SET(c.fd, &writes);
        highest = std::max(highest, c.fd);
      }
      timeval timeout{0, 100000};
      int ready = select(static_cast<int>(highest + 1), &reads, &writes, nullptr, &timeout);
      if (ready < 0) { if (would_block() || !running) continue; throw std::runtime_error("select failed"); }
      if (FD_ISSET(listener, &reads)) {
        Socket fd = accept(listener, nullptr, nullptr);
        if (fd != invalid_socket) {
          bool full = clients.size() >= 32;
#ifndef _WIN32
          full = full || fd >= FD_SETSIZE;
#endif
          if (full) close_socket(fd);
          else { nonblocking(fd); clients.push_back({fd, {}, {}, false}); }
        }
      }
      for (auto& c : clients) {
        if (FD_ISSET(c.fd, &reads)) {
          char bytes[8192]; int n = recv(c.fd, bytes, sizeof(bytes), 0);
          if (n > 0) {
            c.input.append(bytes, static_cast<size_t>(n));
            if (trace) std::cerr << "[network] received " << n << " bytes; buffer until a complete RESP command\n";
          } else if (n == 0) c.closing = true;
          else if (!would_block()) { c.closing = true; c.input.clear(); c.output.clear(); }
        }
        // 即使本轮没有新的 recv，也继续处理上一轮因背压留下的 pipeline。
        size_t budget = 64;
        try {
          while (!c.input.empty() && c.output.size() < max_frame && budget--) {
            Args args; size_t consumed = 0;
            if (parse(c.input, args, consumed) == Parse::incomplete) break;
            c.input.erase(0, consumed);
            if (upper(args[0]) == "QUIT" && args.size() == 1) { c.output += "+OK\r\n"; c.closing = true; c.input.clear(); break; }
            c.output += db.execute(args);
            if (c.output.size() > 2 * max_frame) throw std::invalid_argument("response buffer limit exceeded");
          }
          if (c.input.size() > max_frame) throw std::invalid_argument("request buffer limit exceeded");
        } catch (const std::invalid_argument&) {
          c.output += "-ERR Protocol error or request limit exceeded\r\n"; c.input.clear(); c.closing = true;
        }
        if (FD_ISSET(c.fd, &writes) && !c.output.empty()) {
          int n = send(c.fd, c.output.data(), static_cast<int>(c.output.size()), 0);
          if (n > 0) c.output.erase(0, static_cast<size_t>(n));
          else if (n == 0 || !would_block()) { c.closing = true; c.input.clear(); c.output.clear(); }
        }
      }
      for (auto it = clients.begin(); it != clients.end();) {
        if (it->closing && it->output.empty()) { close_socket(it->fd); it = clients.erase(it); }
        else ++it;
      }
      db.expire_cycle();
    }
    for (auto& c : clients) close_socket(c.fd);
    close_socket(listener);
#ifdef _WIN32
    WSACleanup();
#endif
    return 0;
  } catch (const std::exception& e) {
    std::cerr << "fatal: " << e.what() << '\n';
    for (auto& c : clients) close_socket(c.fd);
    if (listener != invalid_socket) close_socket(listener);
    return 1;
  }
}
