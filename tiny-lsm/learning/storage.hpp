#pragma once
#include "resp.hpp"
#include <algorithm>
#include <chrono>
#include <cmath>
#include <cstdio>
#include <filesystem>
#include <functional>
#include <iostream>
#include <limits>
#include <map>
#include <unordered_map>
#ifdef _WIN32
#include <io.h>
#include <share.h>
#else
#include <sys/file.h>
#include <unistd.h>
#endif

namespace tiny_redis {
inline int64_t now_ms() {
  return std::chrono::duration_cast<std::chrono::milliseconds>(
      std::chrono::system_clock::now().time_since_epoch()).count();
}
inline std::string upper(std::string s) {
  for (auto& c : s) if (c >= 'a' && c <= 'z') c -= 'a' - 'A';
  return s;
}
struct StorageError : std::runtime_error { using std::runtime_error::runtime_error; };
struct Entry {
  enum Kind { string, hash, zset } kind = string;
  std::string value;
  std::map<std::string, std::string> fields;
  std::map<std::string, double> scores;
  int64_t deadline = -1;
};

class Database {
 public:
  // 单线程拥有键空间；注入时钟让过期测试无需 sleep。
  explicit Database(const std::filesystem::path& path, bool trace = false,
                    std::function<int64_t()> clock = now_ms)
      : trace_(trace), clock_(std::move(clock)) {
    if (path.has_parent_path()) std::filesystem::create_directories(path.parent_path());
#ifdef _WIN32
    file_ = _wfsopen(path.c_str(), L"a+b", _SH_DENYRW);
#else
    file_ = std::fopen(path.c_str(), "a+b");
#endif
    if (!file_) throw StorageError("cannot open/lock AOF");
    try {
#ifndef _WIN32
      if (flock(fileno(file_), LOCK_EX | LOCK_NB) != 0) throw StorageError("AOF already in use");
#endif
      replay();
      if (std::fseek(file_, 0, SEEK_END) != 0) throw StorageError("cannot seek AOF");
    } catch (...) { std::fclose(file_); file_ = nullptr; throw; }
  }
  ~Database() { if (file_) std::fclose(file_); }
  Database(const Database&) = delete;
  Database& operator=(const Database&) = delete;

  std::string execute(const Args& a) {
    if (failed_) throw StorageError("AOF failed; restart required");
    try {
      // 为相对 TTL 转绝对 TTL 后稍长的 AOF 记录预留空间。
      if (!replaying_ && encode(a).size() > max_frame - 512)
        throw std::invalid_argument("command size limit exceeded");
      return dispatch(a);
    }
    catch (const std::invalid_argument& e) { return "-ERR " + std::string(e.what()) + "\r\n"; }
  }
  // 每轮只检查固定数量的 key，游标跨轮推进，避免空闲键永远不被清理。
  void expire_cycle() {
    if (keys_.empty()) { cursor_ = 0; return; }
    for (size_t i = 0; i < 20 && !keys_.empty(); ++i) {
      cursor_ %= keys_.size();
      std::string key = keys_[cursor_];
      if (!expire(key)) ++cursor_;
    }
  }

 private:
  std::unordered_map<std::string, Entry> db_;
  std::vector<std::string> keys_;
  std::unordered_map<std::string, size_t> slots_;
  size_t cursor_ = 0;
  FILE* file_ = nullptr;
  bool trace_ = false, replaying_ = false, failed_ = false;
  std::function<int64_t()> clock_;
  void trace(const char* stage) {
    if (trace_) std::cerr << (replaying_ ? "[replay] " : "[command] ") << stage << '\n';
  }
  Entry& create(const std::string& key) {
    if (!db_.contains(key)) { slots_[key] = keys_.size(); keys_.push_back(key); }
    return db_[key];
  }
  void erase(const std::string& key) {
    auto it = slots_.find(key);
    if (it == slots_.end()) return;
    size_t slot = it->second;
    keys_[slot] = keys_.back(); slots_[keys_[slot]] = slot;
    keys_.pop_back(); slots_.erase(key); db_.erase(key);
  }
  void persist(const Args& a) {
    if (replaying_) return;
    trace("3. append RESP command to AOF");
    auto data = encode(a);
    bool ok = std::fwrite(data.data(), 1, data.size(), file_) == data.size();
    ok = ok && std::fflush(file_) == 0;
#ifdef _WIN32
    ok = ok && _commit(_fileno(file_)) == 0;
#else
    ok = ok && fsync(fileno(file_)) == 0;
#endif
    if (!ok) { failed_ = true; throw StorageError("AOF write/fsync failed; stopping to avoid acknowledging lost writes"); }
    trace("4. fsync completed; response may now be sent");
  }
  bool expire(const std::string& key) {
    auto it = db_.find(key);
    if (!replaying_ && it != db_.end() && it->second.deadline >= 0 && it->second.deadline <= clock_()) {
      erase(key); trace("expired key removed; persist DEL"); persist({"DEL", key}); return true;
    }
    return false;
  }
  static void require(bool value, const char* error = "wrong number of arguments") {
    if (!value) throw std::invalid_argument(error);
  }
  static int64_t add(int64_t a, int64_t b) {
    if ((b > 0 && a > INT64_MAX - b) || (b < 0 && a < INT64_MIN - b))
      throw std::invalid_argument("integer overflow");
    return a + b;
  }
  static double score(const std::string& value) {
    double n = 0;
    auto [p, ec] = std::from_chars(value.data(), value.data() + value.size(), n);
    require(!value.empty() && ec == std::errc{} && p == value.data() + value.size() && std::isfinite(n), "invalid finite score");
    return n;
  }
  static std::string score_text(double value) {
    char buffer[64];
    auto [p, ec] = std::to_chars(buffer, buffer + sizeof(buffer), value);
    if (ec != std::errc{}) throw StorageError("cannot encode score");
    return std::string(buffer, p);
  }
  std::string dispatch(const Args& a) {
    require(!a.empty());
    auto cmd = upper(a[0]);
    trace("1. validate and dispatch command");
    if (cmd == "PING") { require(a.size() == 1 || a.size() == 2); return a.size() == 1 ? "+PONG\r\n" : bulk(a[1]); }
    if (cmd == "ECHO") { require(a.size() == 2); return bulk(a[1]); }
    if (cmd == "COMMAND") { require(a.size() == 1); return "*0\r\n"; }
    if (cmd == "SELECT") { require(a.size() == 2 && a[1] == "0", "only database 0 is supported"); return "+OK\r\n"; }
    if (cmd == "FLUSHALL") {
      require(a.size() == 1); db_.clear(); keys_.clear(); slots_.clear();
      trace("2. clear memory"); persist({cmd}); return "+OK\r\n";
    }
    // 教学客户端用它原子释放互斥锁：只有 token 仍属于调用方时才删除。
    if (cmd == "CADDEL") {
      require(a.size() == 3); expire(a[1]); auto it = db_.find(a[1]);
      if (it == db_.end() || it->second.kind != Entry::string || it->second.value != a[2]) return number(0);
      erase(a[1]); trace("2. compare token and delete lock"); persist({"DEL", a[1]}); return number(1);
    }
    if (cmd == "DEL" || cmd == "EXISTS") {
      require(a.size() >= 2); int64_t n = 0;
      for (size_t i = 1; i < a.size(); ++i) { expire(a[i]); if (db_.contains(a[i])) { ++n; if (cmd == "DEL") erase(a[i]); } }
      if (cmd == "DEL" && n) { trace("2. delete memory entries"); persist(a); }
      return number(n);
    }
    if (cmd == "SET") {
      require(a.size() >= 3);
      bool nx = false, xx = false; int64_t deadline = -1;
      for (size_t i = 3; i < a.size(); ++i) {
        auto opt = upper(a[i]);
        if (opt == "NX") { require(!nx && !xx, "syntax error"); nx = true; }
        else if (opt == "XX") { require(!nx && !xx, "syntax error"); xx = true; }
        else if (opt == "EX" || opt == "PX" || opt == "PXAT") {
          require(deadline == -1 && i + 1 < a.size(), "syntax error");
          auto n = integer(a[++i]); require(n > 0, "invalid expire time");
          if (opt == "EX") { require(n <= INT64_MAX / 1000, "invalid expire time"); n *= 1000; }
          deadline = opt == "PXAT" ? n : add(clock_(), n);
        } else throw std::invalid_argument("unsupported SET option");
      }
      expire(a[1]); bool exists = db_.contains(a[1]);
      if ((nx && exists) || (xx && !exists)) return "$-1\r\n";
      auto& e = create(a[1]); e = Entry{}; e.value = a[2]; e.deadline = deadline;
      Args record{"SET", a[1], a[2]};
      if (deadline >= 0) { record.push_back("PXAT"); record.push_back(std::to_string(deadline)); }
      trace("2. update in-memory string; SET clears old TTL"); persist(record); return "+OK\r\n";
    }
    // 博客排行榜使用的最小有序集合：成员->分数，查询时排序。
    // 用来观察 ZINCRBY -> AOF；实际 Redis 的内部结构更高效。
    if (cmd == "ZINCRBY" || cmd == "ZREVRANGE" || cmd == "ZREM") {
      double delta = 0; int64_t start = 0, stop = 0;
      if (cmd == "ZINCRBY") { require(a.size() == 4); delta = score(a[2]); }
      else if (cmd == "ZREVRANGE") {
        require(a.size() == 4 || (a.size() == 5 && upper(a[4]) == "WITHSCORES"));
        start = integer(a[2]); stop = integer(a[3]);
      } else require(a.size() >= 3);
      expire(a[1]); auto it = db_.find(a[1]);
      if (it != db_.end() && it->second.kind != Entry::zset)
        return "-WRONGTYPE Operation against a key holding the wrong kind of value\r\n";
      if (cmd == "ZINCRBY") {
        double old = 0;
        if (it != db_.end() && it->second.scores.contains(a[3])) old = it->second.scores.at(a[3]);
        double next = old + delta; require(std::isfinite(next), "score overflow");
        auto& e = create(a[1]); e.kind = Entry::zset; e.scores[a[3]] = next;
        trace("2. increment sorted-set member score in memory"); persist(a); return bulk(score_text(next));
      }
      if (cmd == "ZREM") {
        int64_t removed = 0;
        if (it != db_.end()) {
          for (size_t i = 2; i < a.size(); ++i) removed += it->second.scores.erase(a[i]);
          if (it->second.scores.empty()) erase(a[1]);
        }
        if (removed) persist(a);
        return number(removed);
      }
      Args result;
      if (it == db_.end()) return encode(result);
      std::vector<std::pair<std::string, double>> ranked(it->second.scores.begin(), it->second.scores.end());
      std::sort(ranked.begin(), ranked.end(), [](const auto& left, const auto& right) {
        return left.second != right.second ? left.second > right.second : left.first > right.first;
      });
      int64_t n = static_cast<int64_t>(ranked.size());
      if (start < 0) start += n;
      if (stop < 0) stop += n;
      start = std::max<int64_t>(0, start); stop = std::min<int64_t>(n - 1, stop);
      for (int64_t i = start; i <= stop; ++i) {
        result.push_back(ranked[static_cast<size_t>(i)].first);
        if (a.size() == 5) result.push_back(score_text(ranked[static_cast<size_t>(i)].second));
      }
      return encode(result);
    }
    const bool simple = cmd == "GET" || cmd == "TYPE" || cmd == "TTL" || cmd == "PTTL" || cmd == "PERSIST" || cmd == "INCR" || cmd == "DECR" || cmd == "HGETALL";
    const bool expiry = cmd == "EXPIRE" || cmd == "PEXPIRE" || cmd == "PEXPIREAT";
    if (simple) require(a.size() == 2);
    else if (expiry || cmd == "HGET") require(a.size() == 3);
    else if (cmd == "HSET") require(a.size() >= 4 && a.size() % 2 == 0);
    else if (cmd == "HDEL") require(a.size() >= 3);
    else return "-ERR unknown or unsupported command\r\n";
    // 参数验证先于修改；错误命令不产生业务写入。
    int64_t deadline = -1;
    if (expiry) {
      auto n = integer(a[2]);
      if (cmd == "EXPIRE") { require(n <= INT64_MAX / 1000 && n >= INT64_MIN / 1000, "invalid expire time"); n *= 1000; }
      deadline = cmd == "PEXPIREAT" ? n : add(clock_(), n);
    }
    expire(a[1]); auto it = db_.find(a[1]); bool found = it != db_.end();
    if (cmd == "TYPE") return found ? (it->second.kind == Entry::string ? "+string\r\n" : it->second.kind == Entry::hash ? "+hash\r\n" : "+zset\r\n") : "+none\r\n";
    if (cmd == "TTL" || cmd == "PTTL") {
      if (!found) return number(-2);
      auto d = it->second.deadline; if (d < 0) return number(-1);
      auto remaining = std::max<int64_t>(0, d - clock_());
      return number(cmd == "TTL" ? remaining / 1000 + (remaining % 1000 >= 500) : remaining);
    }
    if (expiry) {
      if (!found) return number(0);
      if (!replaying_ && deadline <= clock_()) { erase(a[1]); persist({"DEL", a[1]}); }
      else { it->second.deadline = deadline; persist({"PEXPIREAT", a[1], std::to_string(deadline)}); }
      return number(1);
    }
    if (cmd == "PERSIST") {
      if (!found || it->second.deadline < 0) return number(0);
      it->second.deadline = -1; persist(a); return number(1);
    }
    bool hash = cmd[0] == 'H';
    if (found && it->second.kind != (hash ? Entry::hash : Entry::string))
      return "-WRONGTYPE Operation against a key holding the wrong kind of value\r\n";
    if (cmd == "GET") { trace("2. read memory only"); return found ? bulk(it->second.value) : "$-1\r\n"; }
    if (cmd == "INCR" || cmd == "DECR") {
      int64_t old = found ? integer(it->second.value) : 0;
      if (found && std::to_string(old) != it->second.value)
        throw std::invalid_argument("value is not an integer or out of range");
      auto value = add(old, cmd == "INCR" ? 1 : -1);
      create(a[1]).value = std::to_string(value);
      trace("2. update integer string in memory, preserve TTL"); persist(a); return number(value);
    }
    if (cmd == "HSET") {
      auto& e = create(a[1]); e.kind = Entry::hash; int64_t n = 0;
      for (size_t i = 2; i < a.size(); i += 2) { if (!e.fields.contains(a[i])) ++n; e.fields[a[i]] = a[i + 1]; }
      trace("2. update hash fields in memory"); persist(a); return number(n);
    }
    if (cmd == "HGET") {
      if (!found || !it->second.fields.contains(a[2])) return "$-1\r\n";
      return bulk(it->second.fields.at(a[2]));
    }
    if (cmd == "HGETALL") {
      Args out; if (found) for (auto& [k, v] : it->second.fields) { out.push_back(k); out.push_back(v); }
      return encode(out);
    }
    int64_t n = 0;
    if (found) { for (size_t i = 2; i < a.size(); ++i) n += it->second.fields.erase(a[i]); if (it->second.fields.empty()) erase(a[1]); }
    if (n) persist(a);
    return number(n);
  }
  void replay() {
    std::rewind(file_); replaying_ = true;
    std::string buffer; char bytes[8192]; size_t offset = 0;
    for (;;) {
      size_t n = std::fread(bytes, 1, sizeof(bytes), file_); buffer.append(bytes, n);
      try {
        Args args; size_t consumed = 0;
        while (!buffer.empty() && parse(buffer, args, consumed) == Parse::complete) {
          auto cmd = upper(args[0]);
          if (cmd != "SET" && cmd != "DEL" && cmd != "INCR" && cmd != "DECR" && cmd != "HSET" && cmd != "HDEL" && cmd != "ZINCRBY" && cmd != "ZREM" && cmd != "PEXPIREAT" && cmd != "PERSIST" && cmd != "FLUSHALL")
            throw StorageError("non-write command in AOF");
          auto reply = execute(args);
          if (reply[0] == '-') throw StorageError("invalid command in AOF");
          offset += consumed; buffer.erase(0, consumed);
        }
      } catch (const std::exception& e) { throw StorageError("AOF corruption near byte " + std::to_string(offset) + ": " + e.what()); }
      if (buffer.size() > max_frame) throw StorageError("AOF record too large");
      if (n < sizeof(bytes)) {
        if (std::ferror(file_)) throw StorageError("AOF read failed");
        break;
      }
    }
    if (!buffer.empty()) throw StorageError("truncated AOF tail at byte " + std::to_string(offset) + "; preserve file and repair explicitly");
    replaying_ = false; trace("AOF replay completed; expiry checks now enabled");
  }
};
}
