# 从 tiny-lsm 学 Redis 存储流程

这里新增了一个可运行的 **C++20 Redis 存储教学版**：内存是数据的主要存放位置，AOF 用于重启恢复。保留原来的 LSM 引擎，可以对照两种模型。它实现 Redis 命令子集，不是完整 Redis，也不直接读取原项目的 SST/WAL 文件。

## 先运行，再读代码

在本目录打开 PowerShell。已提供本机编译的 Windows x64 `tiny-redis.exe`：

```powershell
.\tiny-redis.exe --trace
```

默认监听 `127.0.0.1:6379`，AOF 保存在启动目录下的 `redis-data/appendonly.aof`。按 Ctrl+C 停止。可用 `--port 6380 --aof demo-data/appendonly.aof` 改端口和数据文件；重启必须指向同一个 AOF。

在另一个终端、同一目录执行（Python 3，无需安装包）：

```powershell
python client.py SET user:1 Alice
python client.py GET user:1
python client.py INCR visits
python client.py HSET profile:1 name Alice age 20
python client.py HGETALL profile:1
python client.py SET ticket valid PX 10000
python client.py PTTL ticket
```

如果有 redis-cli，直接使用 `redis-cli -2 -h 127.0.0.1 -p 6379`。这是 RESP2 服务，未实现 RESP3 的 HELLO；部分自动探测高级能力的客户端会收到 unsupported 错误。附带客户端输出 Python `repr`，例如 `b'Alice'` 是字节字符串，`None` 表示不存在。

## 一次 SET 到底发生什么

```mermaid
sequenceDiagram
    participant C as 客户端
    participant N as server.cpp 事件循环
    participant P as resp.hpp 解析器
    participant D as storage.hpp 内存键空间
    participant A as appendonly.aof
    C->>N: RESP2 字节流 SET user:1 Alice
    N->>P: 累积接收缓冲区
    P-->>N: 完整参数数组和已消费字节数
    N->>D: execute → dispatch
    D->>D: 校验参数、检查过期、更新内存
    D->>A: 编码命令、追加、fflush、fsync/_commit
    A-->>D: 同步成功
    D-->>N: +OK
    N-->>C: 发送响应，处理部分发送
```

开 `--trace` 后，字符串写入会依次打印 validate、update memory、append AOF、fsync completed。网络日志只打印字节数量，不打印 key/value。这个模式为了观察顺序牺牲性能，不用于压测。

1. **TCP 是字节流。** 一条命令可能分成多次到达，也可能多条同时到达。`parse()` 在数据不足时返回 incomplete，不丢弃缓冲区。字符串按照 `$长度` 读取，因此值里出现换行和 NUL 也能工作。
2. **内存是查询的主要数据源。** `db_` 是 `unordered_map<key, Entry>`；Entry 包含类型、值和绝对过期时间。Hash 示例用 `std::map` 存字段，便于观察；它不是 Redis 内部 listpack/dict 编码的复刻。
3. **写完内存再追加命令日志。** `persist()` 把成功写操作编码为 RESP 数组。这里每个写命令都会 fflush 并 fsync（Windows 用 `_commit`），同步成功后才生成成功响应。写日志失败会让服务退出，避免内存已改却继续返回成功。
4. **GET 不从 AOF 查询。** 普通 GET 直接查内存。若发现键已过期，会删除键并记一条 DEL，因此“读命令”触发过期删除时仍可能写 AOF。

本教学版只实现类似 `appendfsync always` 的逐命令同步策略。官方 Redis 还支持每秒同步、不主动同步，以及批量同步等策略；AOF 是恢复日志，RDB 是时点快照。参见 [Redis 持久化文档](https://redis.io/docs/latest/operate/oss_and_stack/management/persistence/)。

## 重启怎样恢复

`Database` 构造 → 独占打开 AOF → `replay()` 逐条解析 → 调用同一套命令处理 → 重建 `db_` → 开始接受客户端。

恢复时 `replaying_` 会禁止重复追加日志，并暂时关闭运行时过期检查，按原来的命令顺序重建数据。重放结束以后才恢复按当前时间判断过期。这样不会把历史上某次 INCR 错当成“对不存在的 key 自增”。运行时实际发生的过期删除有 DEL 记录，能重现过期后从字符串变成 Hash 的场景。

`SET ticket valid PX 10000` 写入 AOF 时变成 `SET ticket valid PXAT <绝对毫秒时间>`；EXPIRE/PEXPIRE 则变成 PEXPIREAT。停机时间算入有效期，重启不会延长 TTL。

同一个 AOF 只允许一个本教学版进程打开。AOF 尾部如果只有半条命令，服务明确报错并拒绝启动，保留原文件；不会静默截断。语法合法的内容被篡改不一定能检测出来，这里没有校验和，也没有实现自动修复工具。

## 按这个顺序阅读和下断点

| 顺序 | 文件与函数 | 要回答的问题 |
|---|---|---|
| 1 | [resp.hpp](resp.hpp)：`parse`、`encode` | 长度为什么按字节计算？拆包为什么不能直接报错？ |
| 2 | [server.cpp](server.cpp)：`main` 的事件循环 | 多个连接如何共享一个串行命令执行线程？输出没发完怎么办？ |
| 3 | [storage.hpp](storage.hpp)：`execute`、`dispatch` 的 SET/GET 分支 | key 存在哪里？类型、空串、不存在如何区分？ |
| 4 | [storage.hpp](storage.hpp)：`persist` | 修改内存、追加文件、刷盘、返回成功分别是什么时刻？ |
| 5 | [storage.hpp](storage.hpp)：`expire`、`expire_cycle` | 惰性删除与主动删除分别解决什么问题？ |
| 6 | [storage.hpp](storage.hpp)：`replay` | 为什么恢复必须复用命令逻辑，又不能再次写 AOF？ |
| 7 | [test_storage.cpp](test_storage.cpp)、[test_network.py](test_network.py) | 如何验证断电式退出、错误输入和 TTL 的边界？ |

`select` 管网络，所有命令在同一个线程执行。慢磁盘同步会阻塞这个线程，这是本版有意保留、容易观察的性能代价。主动过期每轮最多检查 20 个键，游标跨轮推进。空闲事件循环约每 100ms 醒来一次；这是教学策略，不等同于 Redis 的主动过期算法。

## 与原 tiny-lsm 对照

| 观察项 | 原仓库 LSM 后端 | 本教学版 |
|---|---|---|
| Redis 协议入口 | `server/src/server.cpp`、`server/src/handler.cpp` | `learning/server.cpp`、`resp.hpp` |
| 命令到数据模型 | `src/redis_wrapper/redis_wrapper.cpp` | `storage.hpp::dispatch` |
| 核心数据布局 | MemTable、SST、多层合并；可选 VLog | 内存 key → 带类型 Entry |
| 读取 | `LSMEngine::get` 从 MemTable 查到 SST | 查询内存，不按请求搜索 AOF |
| 持久化研究入口 | `src/lsm/transation.cpp`、`src/wal/wal.cpp` | `persist`、`replay` |
| 后台工作 | flush、compaction 等 | 有界主动过期；未做 AOF 重写 |

特别注意源码中的路径差异：`src/lsm/engine.cpp` 的普通 `LSM::put` 直接调用 `engine->put`，随后进入 MemTable；`src/lsm/transation.cpp` 的事务提交路径则调用 `write_to_wal`，成功后再应用暂存数据。**不能仅因为项目有 WAL 模块，就认为每一种 API 的普通写入都经过 WAL。** 本次没有改变这些原 LSM 路径，也没有验证原 LSM 服务的持久化保证。

原 `xmake run server` 启动的仍是 LSM 版本；新增 `xmake build tiny-redis` / `xmake run tiny-redis` 目标启动内存教学版。两者不要同时占用 6379。新增目标无需链接 LSM，但根 xmake 配置仍可能解析其全局第三方依赖，因此推荐独立编译方式。

## 四个动手实验

**实验一：观察日志和内存。** 启动 `--trace`，执行 SET/GET，观察只有 SET 产生正常 AOF 写入。停止服务后再查看 AOF；Windows 下本版独占文件，运行时可能无法直接打开它。

**实验二：重启恢复。** SET 一个没有 TTL 的键，用任务管理器结束本次 tiny-redis 进程，再用同一 AOF 启动并 GET。成功应答过的写入在进程被杀后可以恢复。测试的是进程崩溃恢复，不是物理断电保证；磁盘、操作系统及新文件目录元数据持久化仍会影响断电行为。

**实验三：过期不会续命。** `SET ticket valid PX 10000` 后停止服务，等待超过 10 秒，重启 GET 应为空。再试 `INCR` 保留 TTL、普通 `SET` 清除旧 TTL。

**实验四：一个 key 只能有一种类型。** `HSET user name Alice` 后 `GET user` 返回 WRONGTYPE；随后 `SET user text` 会把整个 Hash 覆盖成 String。

## 已实现的命令与边界

- 基础：PING、ECHO、QUIT、SELECT 0；COMMAND 返回空数组，不提供完整命令元数据。
- 字符串：SET（NX/XX、EX/PX/PXAT）、GET、INCR、DECR。
- 键管理：DEL、EXISTS、TYPE、EXPIRE、PEXPIRE、PEXPIREAT、TTL、PTTL、PERSIST、FLUSHALL，以及教学客户端用于安全释放互斥锁的原子 `CADDEL key token`。
- Hash：HSET、HGET、HGETALL、HDEL。
- 博客热点榜单子集：ZINCRBY、ZREVRANGE（可选 WITHSCORES）、ZREM。用于 Java 后端联调，成员保存在 map 中，排名查询时排序；未复刻 Redis 的跳表实现。
- RESP2 数组请求，最多 1024 个参数，单命令编码尺寸不超过 8MiB−512 字节；网络帧上限 8MiB。最多 32 个客户端，输出积压时暂停读入。

这是聚焦存储路径的独立教学目标，**没有实现** List/Set、完整 ZSet 命令、事务 MULTI/EXEC、Lua/Functions、RDB、SAVE/BGSAVE、AOF 重写、多段 AOF manifest、主从复制、集群、ACL、内存淘汰和生产级资源治理。支持的命令选项以本页为准。未知命令明确返回错误。数据总量和集合大小仍可增长，AOF 也会不断增长，仅用于本地实验。

## 编译与测试

Windows（安装 Visual Studio 的 C++ 工具链）：

```powershell
.\build-windows.cmd
python test_network.py .\tiny-redis.exe
```

脚本会自动定位 Visual Studio，编译服务和测试，并运行 90 项存储/协议检查。网络测试使用临时目录和空闲端口，验证真实 TCP、拆包、二进制、200 条 pipeline、80 次并发自增、`SET NX PX` 互斥锁及 token 校验删除、异常客户端、进程 kill/restart、TTL 和损坏 AOF，结束后关闭测试进程。

支持 CMake 的 C++20 环境也可构建：

```text
cmake -S . -B build
cmake --build build --config Debug
ctest --test-dir build -C Debug --output-on-failure
```

Windows 建议从 x64 Native Tools Command Prompt 使用 Ninja：`cmake -S . -B build -G Ninja`。可执行文件位置随生成器不同：Ninja 通常在 `build/`，Visual Studio 通常在 `build/Debug/`。Linux 的网络代码使用 POSIX socket；本次只实际验证 Windows/MSVC，未声称通过 Linux 测试。原项目需要 xmake/asio/spdlog/toml11 等依赖，本次未编译原 LSM 测试套件。

## 下载来源与后续 Git 操作

上游：[Vanilla-Beauty/tiny-lsm](https://github.com/Vanilla-Beauty/tiny-lsm)，提交 `838b53b6e989c1a5efa36e2a136b0e3a775b517a`，保留原 MIT License。

本机配置的 `127.0.0.1:7890` Git 代理未运行，直连 GitHub 也失败。因此通过 GitHub 连接器按 blob 下载 89 个源码/文本文件，并逐个校验 Git SHA。未下载 12 个文档图片与上游 Git 历史；完整来源清单是根目录的 `UPSTREAM.json`。当前本地 Git 库的首次提交是明确标注的源码导入，分支 `learning/redis-memory-aof`，不是伪造的上游提交。

网络恢复后，如需完整克隆，应在**另一个空目录**运行 `git clone https://github.com/Vanilla-Beauty/tiny-lsm.git`，再复制这里的 `learning/` 和构建/文档修改；不要把本地导入提交当成上游共同祖先进行盲目合并。本次没有推送远程仓库。

协议细节参见 [Redis RESP 规范](https://redis.io/docs/latest/develop/reference/protocol-spec/)。
