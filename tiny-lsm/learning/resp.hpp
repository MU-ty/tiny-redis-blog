#pragma once
#include <charconv>
#include <cstdint>
#include <stdexcept>
#include <string>
#include <string_view>
#include <vector>

namespace tiny_redis {
using Args = std::vector<std::string>;
constexpr size_t max_frame = 8 * 1024 * 1024;
inline int64_t integer(std::string_view s) {
  int64_t n{};
  auto [p, ec] = std::from_chars(s.data(), s.data() + s.size(), n);
  if (s.empty() || ec != std::errc{} || p != s.data() + s.size())
    throw std::invalid_argument("value is not an integer or out of range");
  return n;
}
inline std::string bulk(const std::string& s) {
  return "$" + std::to_string(s.size()) + "\r\n" + s + "\r\n";
}
inline std::string number(int64_t n) { return ":" + std::to_string(n) + "\r\n"; }
inline std::string encode(const Args& a) {
  std::string out = "*" + std::to_string(a.size()) + "\r\n";
  for (auto& s : a) out += bulk(s);
  return out;
}
enum class Parse { complete, incomplete };
// 不完整的 TCP 数据保留在调用方缓冲区；bulk 按字节长度读取，允许 NUL/CRLF。
inline Parse parse(std::string_view input, Args& args, size_t& consumed) {
  args.clear(); consumed = 0;
  size_t pos = 0;
  auto line = [&](std::string_view& out) {
    auto end = input.find("\r\n", pos);
    if (end == input.npos) {
      if (input.size() - pos > 64) throw std::invalid_argument("protocol header too long");
      return false;
    }
    out = input.substr(pos, end - pos); pos = end + 2; return true;
  };
  std::string_view header;
  if (!line(header)) return Parse::incomplete;
  if (header.empty() || header[0] != '*') throw std::invalid_argument("expected RESP array");
  auto count = integer(header.substr(1));
  if (count < 1 || count > 1024) throw std::invalid_argument("invalid argument count");
  for (int64_t i = 0; i < count; ++i) {
    if (!line(header)) return Parse::incomplete;
    if (header.empty() || header[0] != '$') throw std::invalid_argument("expected bulk string");
    auto len = integer(header.substr(1));
    if (len < 0 || static_cast<uint64_t>(len) > max_frame || pos + static_cast<size_t>(len) + 2 > max_frame)
      throw std::invalid_argument("request too large");
    size_t end = pos + static_cast<size_t>(len);
    if (input.size() < end + 2) return Parse::incomplete;
    if (input.substr(end, 2) != "\r\n") throw std::invalid_argument("invalid bulk terminator");
    args.emplace_back(input.substr(pos, static_cast<size_t>(len))); pos = end + 2;
  }
  consumed = pos; return Parse::complete;
}
}
