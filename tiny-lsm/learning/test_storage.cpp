#include "storage.hpp"
#include <fstream>
using namespace tiny_redis;
static int checks = 0;
static void check(bool condition, const char* label) {
  ++checks; if (!condition) throw std::runtime_error(label);
}
int main() {
  auto dir = std::filesystem::temp_directory_path() / ("tiny-redis-test-" + std::to_string(std::chrono::steady_clock::now().time_since_epoch().count()));
  std::filesystem::create_directory(dir);
  try {
    Args a; size_t used = 0;
    std::string binary("a\0b\r\nc", 6);
    auto frame = encode({"SET", "bin", binary});
    for (size_t i = 0; i < frame.size(); ++i) check(parse(std::string_view(frame).substr(0, i), a, used) == Parse::incomplete, "fragment must wait");
    check(parse(frame + encode({"PING"}), a, used) == Parse::complete && used == frame.size() && a[2] == binary, "binary pipeline");
    for (auto bad : {"*0\r\n", "*-1\r\n", "*1\r\n$-1\r\n", "*1\r\n$1\r\naXX", "*99999\r\n"}) {
      bool threw = false; try { parse(bad, a, used); } catch (const std::invalid_argument&) { threw = true; }
      check(threw, "reject malformed RESP");
    }
    int64_t clock = 100000;
    auto path = dir / "appendonly.aof";
    {
      Database db(path, false, [&] { return clock; });
      bool locked = false; try { Database second(path); } catch (const StorageError&) { locked = true; }
      check(locked, "exclusive AOF lock");
      check(db.execute({"set", "k", "v"}) == "+OK\r\n", "SET");
      check(db.execute({"GET", "k"}) == bulk("v"), "GET");
      check(db.execute({"SET", "k", "x", "NX"}) == "$-1\r\n", "NX");
      check(db.execute({"SET", "absent", "x", "XX"}) == "$-1\r\n", "XX");
      check(db.execute({"SET", "lock", "owner", "NX", "PX", "5000"}) == "+OK\r\n", "lock SET NX PX");
      check(db.execute({"CADDEL", "lock", "other"}) == ":0\r\n", "lock token mismatch");
      check(db.execute({"CADDEL", "lock", "owner"}) == ":1\r\n", "lock compare and delete");
      check(db.execute({"SET", "bin", binary}) == "+OK\r\n", "binary SET");
      check(db.execute({"SET", "empty", ""}) == "+OK\r\n", "empty SET");
      check(db.execute({"GET", "empty"}) == "$0\r\n\r\n", "empty != null");
      check(db.execute({"INCR", "counter"}) == ":1\r\n", "INCR missing");
      check(db.execute({"DECR", "counter"}) == ":0\r\n", "DECR");
      db.execute({"SET", "max", "9223372036854775807"});
      check(db.execute({"INCR", "max"})[0] == '-', "overflow");
      check(db.execute({"GET", "max"}) == bulk("9223372036854775807"), "overflow unchanged");
      db.execute({"SET", "not-integer", "01"});
      check(db.execute({"INCR", "not-integer"})[0] == '-', "noncanonical integer rejected");
      check(db.execute({"SET", "too-large", std::string(max_frame, 'x')})[0] == '-', "size rejected before write");
      check(db.execute({"GET", "too-large"}) == "$-1\r\n", "size rejection does not mutate");
      check(db.execute({"HSET", "h", "a", "1", "b", "2"}) == ":2\r\n", "HSET count");
      check(db.execute({"HSET", "h", "a", "3"}) == ":0\r\n", "HSET overwrite");
      check(db.execute({"HGET", "h", "a"}) == bulk("3"), "HGET");
      check(db.execute({"GET", "h"}).starts_with("-WRONGTYPE"), "type error");
      check(db.execute({"HSET", "h", "a"})[0] == '-', "arity");
      check(db.execute({"ZINCRBY", "hot", "1", "article:1"}) == bulk("1"), "ZINCRBY create");
      check(db.execute({"ZINCRBY", "hot", "2", "article:1"}) == bulk("3"), "ZINCRBY existing");
      db.execute({"ZINCRBY", "hot", "1", "article:2"});
      check(db.execute({"ZREVRANGE", "hot", "0", "-1", "WITHSCORES"}) == encode({"article:1", "3", "article:2", "1"}), "hot order");
      check(db.execute({"ZREVRANGE", "hot", "-1", "-1"}) == encode({"article:2"}), "negative rank");
      check(db.execute({"GET", "hot"}).starts_with("-WRONGTYPE"), "ZSET is not string");
      check(db.execute({"HGET", "hot", "field"}).starts_with("-WRONGTYPE"), "ZSET is not hash");
      check(db.execute({"ZINCRBY", "hot", "nan", "bad"})[0] == '-', "reject NaN");
      check(db.execute({"ZREM", "hot", "article:2"}) == number(1), "ZREM");
      check(db.execute({"TYPE", "hot"}) == "+zset\r\n", "ZSET type");
      db.execute({"SET", "ttl", "1", "PX", "3000"});
      check(db.execute({"PTTL", "ttl"}) == ":3000\r\n", "PTTL");
      db.execute({"INCR", "ttl"});
      check(db.execute({"PTTL", "ttl"}) == ":3000\r\n", "INCR preserves expiry");
      db.execute({"SET", "ttl", "2"});
      check(db.execute({"TTL", "ttl"}) == ":-1\r\n", "SET clears expiry");
      db.execute({"SET", "expires", "old", "PX", "10"});
      clock += 11;
      check(db.execute({"HSET", "expires", "field", "new"}) == ":1\r\n", "expired string changes to hash");
      db.execute({"SET", "expired-at-restart", "old", "PX", "10"});
      db.execute({"SET", "future", "yes", "PX", "100000"});
      db.execute({"SET", "delete", "yes"});
      check(db.execute({"DEL", "delete", "delete"}) == ":1\r\n", "DEL duplicates");
      db.execute({"HSET", "last-field", "f", "v"});
      check(db.execute({"HDEL", "last-field", "f"}) == ":1\r\n", "HDEL");
      check(db.execute({"TYPE", "last-field"}) == "+none\r\n", "empty hash removed");
      db.execute({"SET", "active", "v", "PX", "1"}); clock += 2; db.expire_cycle();
      check(db.execute({"TTL", "active"}) == ":-2\r\n", "active expiry");
      auto before = std::filesystem::file_size(path);
      db.execute({"GET", "bin"}); db.execute({"SET", "k", "x", "NX"}); db.execute({"GET"});
      check(before == std::filesystem::file_size(path), "reads and rejected writes not logged");
    }
    clock += 20;
    {
      Database db(path, false, [&] { return clock; });
      check(db.execute({"GET", "bin"}) == bulk(binary), "replay binary");
      check(db.execute({"ZREVRANGE", "hot", "0", "-1", "WITHSCORES"}) == encode({"article:1", "3"}), "ZSET AOF replay");
      check(db.execute({"HGET", "expires", "field"}) == bulk("new"), "replay expiry transition");
      check(db.execute({"GET", "expired-at-restart"}) == "$-1\r\n", "absolute expiry after restart");
      check(db.execute({"GET", "future"}) == bulk("yes"), "future TTL survives");
      check(db.execute({"GET", "delete"}) == "$-1\r\n", "delete survives");
      check(db.execute({"HGETALL", "h"}) == encode({"a", "3", "b", "2"}), "hash survives");
      db.execute({"FLUSHALL"});
    }
    { Database db(path); check(db.execute({"GET", "bin"}) == "$-1\r\n", "FLUSHALL replays"); }
    { std::ofstream f(path, std::ios::app | std::ios::binary); f << "*2\r\n$3\r\nSET\r\n$"; }
    bool rejected = false; try { Database db(path); } catch (const StorageError&) { rejected = true; }
    check(rejected, "truncated AOF refused");
    std::filesystem::remove_all(dir);
    std::cout << checks << " checks passed\n";
    return 0;
  } catch (const std::exception& e) { std::cerr << e.what() << " (artifacts: " << dir << ")\n"; return 1; }
}
