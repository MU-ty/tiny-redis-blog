## Redis 内存存储教学版（本地新增）

从 [learning/README.zh-CN.md](learning/README.zh-CN.md) 开始：C++20 内存键空间、RESP2、过期删除、AOF 同步写入和重启恢复，可用 redis-cli 或附带 Python 客户端操作。

Windows 可直接运行 `learning/tiny-redis.exe --trace`；重新编译运行 `learning/build-windows.cmd`。原有 `xmake run server` 仍是 LSM 后端，用于对照。教学目标为 `tiny-redis`。

源码通过 GitHub 连接器导入，上游提交为 `838b53b6e989c1a5efa36e2a136b0e3a775b517a`；本机 Git 网络不通，**不是完整 clone**，未下载历史和文档图片。89 个上游文本文件导入时均通过 Git blob SHA 校验，来源见 `UPSTREAM.json`。

<div style="text-align: center">
  <img src="./doc/logo1-compact.png">
</div>
<br>

[![C++20](https://img.shields.io/badge/dialect-C%2B%2B20-blue)](https://en.cppreference.com/w/cpp/20)[![MIT license](https://img.shields.io/github/license/max0x7ba/atomic_queue)](./License)![platform Linux x86_64](https://img.shields.io/badge/platform-Linux%20x86_64--bit-yellow)![Version Badge](https://img.shields.io/badge/version-v0%2E1-red)[![Ask DeepWiki](https://deepwiki.com/badge.svg)](https://deepwiki.com/Vanilla-Beauty/tiny-lsm)

`Tiny-LSM` is a educational project to implement a simple kv database from scratch, using lsm-tree as the storage engine. The project manager uses [xmake](https://xmake.io/). The project is inspired by [mini-lsm](https://github.com/skyzh/mini-lsm), [tinykv](https://github.com/talent-plan/tinykv) and [leveldb](https://github.com/google/leveldb). The project is partly compatible with the [Redis Resp protocol](https://redis.io/docs/latest/develop/reference/protocol-spec/), so it can be used as a redis backend and relpace `redis-server`(Just for fun 🎮).

The developing posts can be found in my [blog](https://tinyxwd.github.io/categories/%E9%A1%B9%E7%9B%AE/) or [zhihu](https://www.zhihu.com/column/c_1867534978344161280). The is also a recorded video [Course](https://avo6166ew2u.feishu.cn/docx/LXmVdezdsoTBRaxC97WcHwGunOc).

## 📚 New: Lab Course Released!
> We now offer a complete hands-on **step-by-step Lab course** designed for learners interested in building LSM-based storage engines from scratch.
> 
> Project production is not easy, please click star ⭐ to support us ❤️
> 
> 👉 [**Tiny-LSM Lab Course**](https://vanilla-beauty.github.io/tiny-lsm/book/)

You can also join the QQ group 💬 for discussion: 

<img src="./doc/qrcode.jpg" height="300">


## 📦 Build Configuration

The project uses xmake as the build system. Below is the xmake configuration for building the project and running tests:

1. Compile the project
```bash
xmake
```

2. Run the example program or test
```bash
xmake run example
xmake run test_lsm
```

1. Generate compile_commands.json for clangd
```bash
xmake project -k compile_commands
```

1. Install the shared library
```bash
xmake install --root lsm_shared
```

# 🗂️ WiscKey: Value Separation

Tiny-LSM supports **WiscKey-style key-value separation** to reduce write amplification for large values. When enabled, values exceeding a configurable threshold are written to a separate append-only **Value Log (VLog)** file instead of being inlined in SST blocks. SST blocks only store a compact 12-byte reference `[vlog_offset: uint64][value_size: uint32]`, keeping the sorted index small and compaction cheap.

```
put(key, value)
  │
  ├─ value.size() < threshold ──→ inline in SST (classic LSM)
  │
  └─ value.size() >= threshold ─→ append to vlog.data → store (offset, size) in SST
```

Each VLog record is CRC32-checksummed for integrity:
```
[key_len : uint16][key : N bytes][val_len : uint32][value : M bytes][crc32 : uint32]
```

**Enable via `config.toml`:**
```toml
[lsm.wisckey]
# Values >= this threshold (bytes) are separated into VLog.
# Set to 0 to disable WiscKey (default).
WISCKEY_VALUE_THRESHOLD = 1024
```

Setting `WISCKEY_VALUE_THRESHOLD = 0` disables value separation and falls back to standard LSM behavior.

# 🛠️ Usage

## Use as a library

Here is a simple example demonstrating how to use the LSM Tree for basic key-value operations:

```cpp
#include "lsm/engine.h"
#include "lsm/level_iterator.h"
#include <iostream>
#include <string>

using namespace ::tiny_lsm;

int main() {
  // create lsm instance, data_dir is the directory to store data
  LSM lsm("example_data");

  // put data
  lsm.put("key1", "value1");
  lsm.put("key2", "value2");
  lsm.put("key3", "value3");

  // Query data
  auto value1 = lsm.get("key1");
  if (value1.has_value()) {
    std::cout << "key1: " << value1.value() << std::endl;
  } else {
    std::cout << "key1 not found" << std::endl;
  }

  // Update data
  lsm.put("key1", "new_value1");
  auto new_value1 = lsm.get("key1");
  if (new_value1.has_value()) {
    std::cout << "key1: " << new_value1.value() << std::endl;
  } else {
    std::cout << "key1 not found" << std::endl;
  }

  // delete data
  lsm.remove("key2");
  auto value2 = lsm.get("key2");
  if (value2.has_value()) {
    std::cout << "key2: " << value2.value() << std::endl;
  } else {
    std::cout << "key2 not found" << std::endl;
  }

  // iterator
  std::cout << "All key-value pairs:" << std::endl;
  // begin(id): id means transaction id, 0 means disable mvcc
  for (auto it = lsm.begin(0); it != lsm.end(); ++it) {
    std::cout << it->first << ": " << it->second << std::endl;
  }

  // transaction
  auto tranc_hanlder = lsm.begin_tran(IsolationLevel::REPEATABLE_READ);
  tranc_hanlder->put("xxx", "yyy");
  tranc_hanlder->put("yyy", "xxx");
  tranc_hanlder->commit();

  auto res = lsm.get("xxx");
  std::cout << "xxx: " << res.value() << std::endl;

  lsm.clear();

  return 0;
}
```

## Use to replace redis-server
⚠️ Now the project only partly compatible with the Redis Resp protocol, you can check `TODO` for the supported Redis commands.
```bash
xmake run server
```
Then you can use redis-cli to connect to the server:

![redis-example](./doc/redis-example.png)

**The project is under development, and the current version is not stable.**

# 📈 Benchmark
We use the official tool `redis-benchmark` to test the performance of the wrapper redis server. The QPS of commonly used commands are relatively high, considering its IO between memroy and disk.
> 🔍 The testing environment is: Win11 WSL Ubuntu 22.04, 32GB 6000 RAM, Intel 12600K. 

```bash
(base) ➜  ~ redis-benchmark -h 127.0.0.1 -p 6379 -c 100 -n 100000 -q -t SET,GET,INCR,SADD,HSET,ZADD
WARNING: Could not fetch server CONFIG
SET: 142653.36 requests per second, p50=0.527 msec
GET: 134589.50 requests per second, p50=0.503 msec
INCR: 132802.12 requests per second, p50=0.503 msec
SADD: 131233.59 requests per second, p50=0.519 msec
HSET: 123456.79 requests per second, p50=0.583 msec
ZADD: 126422.25 requests per second, p50=0.615 msec
```
> 🔍 Besides, the QPS of `lpush/rpush` is so slow that its design needs to be optimized.

The performance of the wrapper redis server is not very good, but it is still fast enough for most use cases. Howerver, the redis server is built based on the LSM Tree KV engine, so it consists of some redundancy locks. If you use the LSM Tree KV engine directly, you can get much better performance. The reason why we use `redis-benchmark` to test the compatible redis api but not the actual KV engine API is that writing a sophisticated testing tool costs much time so we choose to use the existed `redis-benchmark`.


# ✅ Features && TODO
- [x] SkipList
  - [x] get/put/remove
  - [x] iterator
  - [x] Range Query
- [x] MemTable
  - [x] Iterator
  - [x] Range Query
  - [x] flush to sst
- [x] SST
  - [x] Encode/Decode
  - [x] Iterator
  - [x] Query
  - [x] Range Query
  - [x] Compact
- [x] WiscKey (Value Separation)
  - [x] VLog append-only file
  - [x] Value threshold configuration
  - [x] CRC32 integrity check
  - [x] Transparent read/write via SST reference
- [x] Wal
  - [x] Sync Wal
  - [ ] Async Wal
  - [x] Recover
- [x] Transaction
  - [x] MVCC
  - [x] Isolation Level
    - [x] Read Uncommitted
    - [x] Read Committed
    - [x] Repeatable Read (Default)
    - [ ] Serializable
- [x] Config
  - [x] Toml Config
- [x] Redis
  - [x] Fundamental KV Operations
    - [x] set/get
    - [x] ttl/expire
  - [x] Hash Operations
    - [x] hset/hget/hdel
    - [x] hkeys
  - [x] List Operations
    - [x] lpush/rpush/lpop/rpop
    - [x] llen
    - [x] lrange
  - [x] ZSet
    - [x] ZADD/ZREM/ZINCRBY
    - [x] ZCARD
    - [x] ZRANGE
    - [x] ZSCORE
    - [x] ZRANK
  - [x] Set
    - [x] SADD/SREM
    - [x] SMEMBERS/SISMEMBER
    - [x] SCARD
  - [x] IO Operations
    - [x] FLUSHALL
    - [x] SAVE
  - [x] SDK
    - [x] Python

> 🔍 Only commonly used redis commands are supported. The other implementations can refer to `src/redis_wrapper/redis_wrapper.cpp`. If you need more commands, please submit a pull request. 

## Redis Resp
Currently, the project only supports a subset of the Redis Resp protocol. The supported commands are listed above. You can add more commands by following the existing implementations in `src/redis_wrapper/redis_wrapper.cpp`.



## 🧪 SDK Development
If you want to develop a new SDK for the project, please refer to the existing SDKs in `src/sdk/`. Curently, we only have a Python SDK. You can use build the python sdk as following:
```bash
cd sdk
./build_python_sdk.sh
```
Then you can use the SDK in your Python code:
```python
import tinylsm

db = tinylsm.LSM("test2_db")
db.put(b"tomxx", b"catxx")
db.get("tomxx")

t = db.begin_tran()
t.get('tomxx')
t.put('tomxx','1')
t.get('tomxx')
t.commit()

db.get("tomxx")
```
We welcome contributions for developing SDKs in other programming languages.

# 🤝 Contribute
If you want to contribute to the project, please check the [issues](https://github.com/Vanilla-Beauty/tiny-lsm/issues). Also, you can concat me by [email📧](mailto:xwdtiny@126.com)

## Lab Construction
I have a plan to make this project a step-to-step Lab like `CMU15445` or `MIT 6.824`. If you are interested in this project, please feel free to contact me by [email📧](mailto:xwdtiny@126.com)

Besides, the branch `lab-dev` is a development branch for the lab construction.

# Tools
You can use the scripts or binaries in the `scripts` directory to help you debug or understand the project. For example, you can use `scripts/sst_visualize.py` to see the layout of the sst file.

# 📜 License

This project is licensed under the MIT License.
