# 后端学习文档

这份文档沿着 Tiny Redis Blog Lab 的实际调用链讲解 Java Web、MySQL、Redis、RabbitMQ 和自研 Redis。可以边运行项目边按文件路径下断点，观察一次请求和一条消息分别经过哪些组件。

## 1. 先建立整体认识

```mermaid
flowchart LR
    Browser[浏览器前端] -->|HTTP + Bearer Token| Web[Spring MVC]
    Web --> Service[业务服务]
    Service --> MySQL[(MySQL)]
    Service --> Redis[(Redis)]
    Service -. tiny profile .-> Tiny[C++ Tiny Redis]
    Redis --> Stream[Stream 消费组]
    Stream --> Consumer[后台消费者]
    Consumer --> MySQL
    MySQL -->|"读取 Feed Outbox"| Relay["投递任务"]
    Relay -->|"启用 RabbitMQ 时发布"| Rabbit["RabbitMQ"]
    Rabbit --> FeedWorker["Feed 消费者"]
    FeedWorker -->|"ZADD"| Redis
```

- **Spring Boot** 负责启动应用、装配对象和管理配置。
- **Spring MVC** 把 HTTP 请求映射到 Controller，并完成 JSON 转换和参数校验。
- **Service** 编排事务、缓存、权限、热点和社交逻辑。
- **Repository** 使用 Spring JDBC 执行 SQL。
- **MySQL** 保存不能丢失的业务数据，是文章和用户的权威数据源。
- **Redis** 保存可重建的缓存、会话和业务计算数据。
- **RabbitMQ** 在启用时承载文章发布事件，由后台消费者更新作者和粉丝的 Feed。
- **C++ Tiny Redis** 用于观察 RESP2、TCP、TTL 和 AOF，不是生产级 Redis。

## 2. 推荐阅读顺序

| 阶段 | 文件 | 要理解的问题 |
|---|---|---|
| 1 | `ArticleController` | URL 如何进入 Java 方法，校验何时执行？ |
| 2 | `ArticleService` | 业务逻辑为何不直接写在 Controller？ |
| 3 | `ArticleRepository` | Java 对象如何与 MySQL 行互相转换？ |
| 4 | `ArticleCache` | 缓存命中、回源、互斥锁和降级如何协作？ |
| 5 | `ArticleCacheInvalidator` | 为什么必须等数据库事务提交后再删缓存？ |
| 6 | `SessionFilter`、`AuthService` | Token 如何恢复登录用户？ThreadLocal 为什么必须清理？ |
| 7 | `SocialRedisService` | Redis 数据结构如何对应点赞、关注、Feed 和签到？ |
| 8 | `ViewEventStream` | 浏览事件如何异步写入 MySQL？ |
| 9 | `FeedOutbox`、`FeedOutboxRelay`、`RabbitFeedConsumer` | 怎样提交事件、补投消息并处理重复消费？ |
| 10 | `RespConnection`、`RespBlogRedis` | Java 如何直接使用 RESP2 访问自研服务？ |
| 11 | `tiny-lsm/learning` | Redis 命令如何从 TCP 字节流走到内存与 AOF？ |

## 3. Spring 分层和一次请求的生命周期

以 `GET /api/articles/{id}` 为例：

1. 浏览器发出 HTTP 请求。
2. `VisitorTrackingFilter` 记录匿名访客标识，用于 UV。
3. `SessionFilter` 读取 `Authorization: Bearer <token>`。
4. `AuthService` 从 Redis Hash 读取会话并续期。
5. 用户摘要写入 `CurrentUser` 的 ThreadLocal。
6. `ArticleController.detail` 接收并校验文章 ID。
7. `ArticleService.detail` 执行缓存读取和数据库回源。
8. `PopularityService` 使用 Sorted Set 增加文章热度。
9. `ViewEventStream` 把浏览事件追加到 Redis Stream。
10. Spring MVC 把 `Article` 序列化为 JSON。
11. Filter 的 `finally` 块清理 ThreadLocal。

Controller 应保持轻量。它处理协议层问题，例如请求参数、状态码和响应头；Service 决定业务规则；Repository 只关心数据访问。这样缓存实现、数据库实现和接口层可以分别测试和替换。

## 4. 文章读取与 Cache Aside

文章详情缓存采用 Cache Aside：应用自己控制缓存与数据库之间的读取顺序。

```mermaid
flowchart TD
    A[读取文章] --> B{Redis 有缓存?}
    B -->|有文章| C[返回缓存]
    B -->|空值标记| D[返回 404]
    B -->|未命中| E{Bloom 可能存在?}
    E -->|否| F[写空值缓存并返回 404]
    E -->|是| G{获得互斥锁?}
    G -->|是| H[双重检查]
    H --> I[查询 MySQL]
    I --> J[随机 TTL 回填]
    G -->|否| K[短暂等待其他请求回填]
    K -->|仍未得到| L[降级直查 MySQL]
```

关键参数位于 `ArticleCache`：

- 正常文章 TTL：120～150 秒随机值。
- 空值缓存 TTL：15 秒。
- 互斥锁 TTL：5 秒。
- 等待其他请求回填：最多约 800 毫秒。

### 4.1 缓存穿透

穿透指大量请求查询数据库中不存在的数据。项目使用两层保护：

1. 本地布隆过滤器快速判断文章 ID 是否可能存在。
2. 对确认不存在的 ID 写入短 TTL 空值缓存。

布隆过滤器可能误判“存在”，因此数据库仍是最终判断者；它不应误判“绝对不存在”。删除文章时不清除布隆位，避免共享位被清除后产生假阴性。

### 4.2 缓存击穿

热点文章恰好过期时，大量并发请求可能同时回源。项目使用 `SET key token NX PX 5000` 获取互斥锁：

- 获得锁的请求再次检查缓存，防止锁竞争期间已有请求完成回填。
- 未获得锁的请求短暂轮询缓存。
- 解锁时必须比较 token，不能直接 `DEL`，否则可能误删后来者的锁。
- 官方 Redis 使用 Lua 原子比较并删除；Tiny Redis 使用教学命令 `CADDEL`。

### 4.3 缓存雪崩

大量 Key 同时过期会让数据库压力瞬间升高。项目给正常缓存添加 0～30 秒随机抖动，使失效时间分散。生产环境还会配合限流、熔断、多级缓存和容量预估。

### 4.4 Redis 故障降级

Redis 连接异常时，文章读取不会直接失败，而是绕过缓存查询 MySQL，并在响应头返回 `X-Cache: BYPASS`。降级保证可用性，但失去缓存保护，因此生产系统还必须限制回源并发。

## 5. 写操作、事务和缓存一致性

文章发布、修改和删除由 MySQL 事务保护。更新流程不是“先删缓存再更新数据库”，而是：

1. 开启事务。
2. 校验登录用户和文章所有权。
3. 更新 MySQL。
4. 发布 `ArticleChanged` 领域事件。
5. 提交事务。
6. `@TransactionalEventListener(AFTER_COMMIT)` 删除文章缓存。

如果事务回滚，AFTER_COMMIT 监听器不会执行，因此仍然有效的旧缓存不会被错误删除。

这套方案仍存在“数据库提交成功，但删缓存失败”的短暂不一致窗口。生产级改进方式包括：

- 事务消息或 Outbox 表。
- Binlog CDC 监听。
- 删除失败重试与告警。
- 对缓存设置合理 TTL 作为最终收敛手段。

## 6. 乐观锁与文章所有权

`articles.version` 用于乐观锁。更新 SQL 带上旧版本：

```sql
UPDATE articles
SET title = ?, content = ?, version = version + 1
WHERE id = ? AND version = ?;
```

受影响行数为 0 时，需要继续区分：文章不存在返回 404，文章存在但版本不一致返回 409。

`author_user_id` 保存发布者用户 ID。后端更新和删除前都会比较当前登录用户 ID：

- 未登录：401。
- 已登录但不是所有者：403。
- 版本冲突：409。
- 文章不存在：404。

前端隐藏无权操作的按钮只是用户体验；真正的安全边界必须在后端。

## 7. 登录、密码和 ThreadLocal

### 7.1 注册与登录

- 密码使用 PBKDF2 加盐哈希后保存到 MySQL。
- 登录成功后生成随机 UUID Token。
- Redis 使用 Hash 保存用户 ID、用户名和昵称。
- Session TTL 为 30 分钟，每次认证成功后滑动续期。
- 客户端把 Token 放在 Authorization 请求头中。

密码不能明文保存，也不能使用可逆加密代替密码哈希。生产系统还应考虑 HTTPS、Token 撤销、设备管理、CSRF/XSS 和密钥轮换。

### 7.2 Filter 与 ThreadLocal

`SessionFilter` 在 Controller 之前执行。它解析 Token，把用户放进 ThreadLocal，使 Service 可以通过 `CurrentUser.require()` 获取当前用户。

Servlet 线程会被线程池重复使用，所以必须在 `finally` 中执行 `CurrentUser.clear()`。如果漏清理，下一个请求可能错误继承前一个请求的身份。

## 8. Redis 数据结构与异步业务

### 8.1 String

- 文章详情 JSON。
- 不存在文章的空值标记。
- 缓存互斥锁。

### 8.2 Hash

登录 Session 使用 `blog:session:<token>`，字段保存用户摘要。Hash 适合保存结构化对象的多个字段。

### 8.3 Set

- `blog:article:likes:<articleId>`：点赞用户 ID。
- `blog:user:following:<userId>`：该用户关注的人。
- `blog:user:followers:<userId>`：该用户的粉丝。
- `SINTER`：共同关注。

Set 的成员唯一性天然适合关注关系。关注切换同时修改 following 与 followers，项目使用 Lua 保证两个操作的原子性。

### 8.4 Sorted Set

- 热点榜：member 是文章 ID，score 是访问次数。
- 点赞时间榜：member 是用户 ID，score 是点赞时间。
- Feed：member 是文章 ID，score 是发布时间戳。

热点累计使用 `ZINCRBY`，倒序排行使用 `ZREVRANGE WITHSCORES`。Feed 使用 score + offset 实现滚动分页，避免传统页码在新数据插入时产生大量重复或遗漏。

### 8.5 BitMap

每个用户每月一个签到 Key，一天对应一位。签到使用 `SETBIT`，连续签到从今天向前读取。它的优势是空间紧凑，适合大量二值状态。

### 8.6 HyperLogLog

按天统计 UV。它只保存概率结构，空间固定且很小，但不能列出具体访客，也不适合要求精确值的计费场景。

### 8.7 Stream

浏览请求只负责 `XADD`，后台消费者组异步更新 MySQL 的每日浏览统计。处理顺序是：

1. 消费消息。
2. 在 MySQL 事务中检查 Stream ID 是否处理过。
3. 更新每日统计。
4. 保存幂等记录。
5. 提交事务。
6. `XACK`。

消费者崩溃后，未确认消息位于 PEL。重启时需要先恢复 pending 消息，再读取新消息。Stream 提供的是至少一次投递，因此消费者必须幂等。

### 8.8 RabbitMQ 与关注 Feed

启用 RabbitMQ 后，发文请求完成文章和事件的持久化就可以返回 201。粉丝的时间线由消费者随后写入，所以 `GET /api/feed` 可能需要等一个投递和消费周期。两条异步链路各自有明确的输入和输出。Redis Stream 把浏览事件汇总到 MySQL，RabbitMQ 把文章发布事件分发到 Redis Feed。

```mermaid
flowchart TD
    Request["POST /api/articles"] --> Tx["ArticleService.publish 在同一事务写入文章与 Feed Outbox"]
    Tx --> Commit{"MySQL 事务提交？"}
    Commit -->|否| Rollback["一起回滚"]
    Commit -->|是| Response["返回 HTTP 201"]
    Commit -->|是| Relay["FeedOutboxRelay 领取已提交事件"]
    Relay --> Routed{"RabbitMQ ACK 且消息已路由？"}
    Routed -->|否| Retry["保留 Outbox，五秒后可补投"]
    Retry --> Relay
    Routed -->|是| Clear["清理 Outbox"]
    Relay -->|"消息进入业务队列"| Worker["RabbitFeedConsumer"]
    Worker --> RedisFeed["按固定时间分数写入作者和粉丝的 Redis ZSet"]
```

1. 从 [ArticleService.publish](../blog-backend/src/main/java/dev/learning/blog/article/ArticleService.java) 跟到 [FeedOutbox.enqueue](../blog-backend/src/main/java/dev/learning/blog/feed/FeedOutbox.java)。两个写入使用同一个数据库事务，回滚时都撤销。
2. 阅读 [FeedOutboxRelay](../blog-backend/src/main/java/dev/learning/blog/feed/FeedOutboxRelay.java)。它用 `FOR UPDATE SKIP LOCKED` 领取到期记录，单条事务内等待发布确认，确认等待上限为两秒。失败后保留记录供重试。数据库行锁会持有到本条投递事务结束。
3. 阅读 [RabbitFeedConsumer](../blog-backend/src/main/java/dev/learning/blog/feed/RabbitFeedConsumer.java)。Redis ZSet 用文章 ID 作成员，事件中的发布时间作分数。即使发布确认后应用在清理记录前崩溃，重复投递也会写回同一个成员和分数。
4. 对照 [RabbitMQ 配置](../blog-backend/src/main/resources/application.yml)。发布 ACK 表示 Broker 确认发布，消费 ACK 表示处理完成。普通消费异常最多尝试三次，耗尽后由 RabbitMQ 路由到死信队列。

运行停机补投演示时，依次观察发布接口的 201、MySQL 中保留的事件、RabbitMQ 恢复后清理的 Outbox 行，以及粉丝 Feed 最终出现的文章。[RabbitMQ 启动和故障演示](RABBITMQ-FEED.md)

## 9. Lua 为什么重要

Redis 单条命令是原子的，但“先判断、再修改多个 Key”不是一个命令。项目把以下逻辑放进 Lua：

- 点赞：判断 Set 成员，同时更新 Set 和 Sorted Set。
- 关注：同时维护 following 和 followers。
- 固定窗口限流：计数并在首次计数时设置 TTL。
- 安全解锁：比较 token 后删除锁。

Lua 在 Redis 事件循环中连续执行，中间不会插入其他命令。脚本不能执行耗时任务，否则会阻塞整个 Redis 实例。

## 10. MySQL 与 Flyway

Flyway 按版本执行 `db/migration` 中的 SQL：

- V1：文章表。
- V2：用户和每日浏览统计。
- V3：浏览事件幂等记录。
- V4：文章所有者与外键。
- V5：Feed Outbox 与待投递时间索引。

已经在共享环境执行过的迁移文件不应修改；结构变化应新增更高版本迁移。否则 Flyway 校验和会不一致。

当前文章列表使用 `updated_at, id` 索引排序。数据量很大时，`LIMIT ... OFFSET ...` 越往后越慢，可以改为基于 `(updated_at, id)` 的游标分页。

## 11. 官方 Redis 与自研 Redis 的切换

`BlogRedis` 是项目定义的最小能力接口：

- `SpringDataBlogRedis` 使用 Spring Data Redis 访问官方 Redis。
- `RespBlogRedis` 使用 `RespConnection` 直接编码 RESP2 并访问 Tiny Redis。

这种设计体现依赖倒置：业务依赖抽象，不直接依赖具体客户端。`tiny` profile 只启用自研服务支持的能力，并关闭 Session、社交、BitMap、HLL 和 Stream。

## 12. C++ Tiny Redis 存储过程

一次 SET 的过程：

```mermaid
sequenceDiagram
    participant C as Java/Python Client
    participant N as TCP Event Loop
    participant P as RESP Parser
    participant M as In-memory DB
    participant A as AOF
    C->>N: RESP2 bytes
    N->>P: append receive buffer
    P-->>N: command arguments
    N->>M: validate and mutate
    M->>A: append command
    A->>A: flush + fsync
    M-->>N: result
    N-->>C: RESP2 response
```

重点理解：

- TCP 是字节流，一条命令可能被拆开，多条命令也可能一起到达。
- RESP Bulk String 按字节长度读取，不能按换行随意切割。
- 查询从内存读取，AOF 用于恢复，不是查询索引。
- 相对 TTL 写入 AOF 时转换为绝对时间，重启不会延长生命周期。
- 重放期间复用命令逻辑，但禁止再次追加 AOF。
- 尾部半条 AOF 命令会明确报错，不能静默当作完整数据。

## 13. 本地运行和调试

```powershell
cd blog-backend
docker compose up -d --wait
./run.ps1
python scripts/seed_demo.py
```

建议断点：

1. `ArticleController.detail`：观察请求参数和响应头。
2. `ArticleService.detail`：观察缓存状态机。
3. `ArticleCache.tryLock`：观察 NX 锁结果和 token。
4. `ArticleRepository.find`：确认什么时候真正查库。
5. `ArticleCacheInvalidator.afterCommit`：确认提交后才失效。
6. `SessionFilter.doFilterInternal`：观察 ThreadLocal 生命周期。
7. `SocialRedisService.toggleFollow`：观察 Lua 输入和返回值。
8. `ViewEventStream` 消费方法：观察消息、事务和 ACK 顺序。
9. RabbitMQ 模式下，在 `FeedOutboxRelay.relayOne` 和 `RabbitFeedConsumer.distribute` 设断点，分别观察发布确认与消费写入。[启用 RabbitMQ](RABBITMQ-FEED.md#启动与验证)

Redis 观察命令：

```text
SCAN 0 MATCH blog:*
TYPE <key>
TTL <key>
HGETALL <session-key>
SMEMBERS <following-key>
ZRANGE blog:article:hot 0 -1 WITHSCORES
XINFO GROUPS <stream-key>
XPENDING <stream-key> <group-name>
```

生产环境不应直接对超大 Key 使用 `KEYS`、`SMEMBERS` 或无边界范围查询。

## 14. 七天学习计划

| 天数 | 内容 | 输出 |
|---|---|---|
| 第 1 天 | 跑通项目、阅读 Controller/Service/Repository | 手画一次请求调用图 |
| 第 2 天 | MySQL 表、索引、事务、乐观锁 | 写出更新 SQL 与冲突场景 |
| 第 3 天 | Cache Aside、穿透、击穿、雪崩 | 用日志演示 MISS → HIT |
| 第 4 天 | Session、Filter、ThreadLocal、权限 | 解释 401/403/409 区别 |
| 第 5 天 | Set、ZSet、Lua、Feed | 手写关注 Lua 的伪代码 |
| 第 6 天 | Redis Stream、RabbitMQ、Bitmap、HLL | 演示 RabbitMQ 停机补投，说明两条异步链路如何处理重复消息 |
| 第 7 天 | RESP2、TCP、TTL、AOF | 从 SET 讲到重启恢复 |

## 15. 建议练习

### 基础

- 给文章列表增加作者筛选。
- 给接口增加统一请求 ID，并写入日志 MDC。
- 为 401、403、404、409 增加前端友好提示。

### 进阶

- 将列表改为游标分页。
- 增加缓存命中率、回源次数和锁等待指标。
- 给缓存删除失败增加重试队列。
- 为 Feed 增加拉模式补偿，解决关注前历史内容不可见的问题。

### 深入

- 使用 Outbox + CDC 可靠驱动缓存失效。
- 给 Stream 消费者增加死信处理和监控。
- 为 Tiny Redis 增加 RDB 快照或 AOF Rewrite。
- 对比单线程事件循环与多线程网络 I/O 的吞吐和延迟。

## 16. 学完后应能回答

1. 为什么 MySQL 是权威数据源，Redis 数据可以重建？
2. Cache Aside 在并发读写下有哪些短暂不一致窗口？
3. 为什么互斥锁需要随机 token 和原子解锁？
4. 布隆过滤器为什么允许假阳性但不能接受假阴性？
5. AFTER_COMMIT 能解决什么，不能解决什么？
6. ThreadLocal 为什么必须在 finally 清理？
7. Set 与 Sorted Set 分别适合哪些业务？
8. Stream 为什么仍然需要业务幂等？
9. 乐观锁与数据库事务分别解决什么问题？
10. TCP 拆包、RESP2 解析、内存更新和 AOF 落盘的先后关系是什么？
11. 发文返回 201 后，为什么粉丝可能暂时看不到文章？Outbox、发布确认和消费确认分别解决什么问题？
