# Spring Boot 博客：把 Java、MySQL、Redis 串起来

这是一个可以运行的全栈博客项目。功能包括文章 CRUD、分页、热点排行、Token 登录、点赞、关注、Feed 流、签到、UV 统计和异步浏览统计。使用 Spring Boot 3.5.16、Java 21+、Spring MVC、Spring JDBC、Spring 事务、MySQL 8.4、Spring Data Redis，Flyway 自动创建数据库表。

**Spring 不需要单独启动。** Spring Boot 帮你配置和启动应用；Spring MVC 处理 HTTP；Spring 的依赖注入把 Controller、Service、Repository 连接起来；Spring 事务负责 MySQL 写入的提交/回滚。MySQL 和 Redis 是两个单独运行的服务。

## 先理解三者的分工

```mermaid
flowchart TD
    Client[浏览器 / IDEA HTTP Client] -->|HTTP| Controller[Spring MVC: ArticleController]
    Controller --> Service[ArticleService: 业务逻辑]
    Service -->|文章详情 GET / SET| Cache[Redis 缓存]
    Service -->|缓存未命中 / 发布更新删除| Repo[Spring JDBC: ArticleRepository]
    Repo --> MySQL[(MySQL: articles 表)]
    Service -->|每次成功读取 ZINCRBY| Hot[Redis 有序集合: 热点榜单]
    MySQL -->|事务提交成功| Event[AFTER_COMMIT 事件]
    Event -->|DEL 旧缓存| Cache
```

- **MySQL 是文章的权威数据源。** 标题、正文、作者、版本号和时间都保存在 MySQL。
- **Redis 保存可以重建的缓存和访问热度。** 删除文章缓存后，下次查询会从 MySQL 重建它。热度计数是教学用访问次数，并不是财务或审计数据。
- **Java 后端负责协调。** Redis 不会自动同步 MySQL；“查缓存、查库、回填、删除缓存”的代码都在 Java 中。

## Redis 在博客中的完整用途

| Redis 能力 | 博客业务 | 实现 |
|---|---|---|
| Hash + TTL | 分布式登录 Session | Token 作为 key，用户摘要保存 30 分钟，每次认证续期，Filter + ThreadLocal 传递当前用户 |
| String | 文章详情缓存 | Cache Aside、空值缓存、布隆过滤器、互斥锁、随机 TTL、故障降级 |
| Lua | 原子操作 | 登录/注册固定窗口限流；点赞与关注的多命令切换 |
| Set | 社交关系 | 点赞用户、关注集合、粉丝集合、共同关注 `SINTER` |
| Sorted Set | 排行与 Feed | 文章热度、点赞时间排行、关注文章时间线和游标分页 |
| BitMap | 用户签到 | 每月一个 key、每天一位，倒序统计连续签到天数 |
| HyperLogLog | UV | 按天统计独立浏览器访客，Cookie 作为匿名访客标识 |
| Stream | 异步浏览事件 | 消费组异步落库到每日统计表，pending 重试并用 Stream ID 幂等去重 |

秒杀库存和 GEO 附近商户没有硬塞进博客。对应的技术点由博客里的 Lua 原子点赞/限流、Stream 异步统计和 Feed 时间线覆盖，业务语义更合理。

## 立即运行：官方 Redis 模式

本次已经编译了 `target/blog-backend-0.0.1-SNAPSHOT.jar`，可直接使用。先在本项目目录打开 PowerShell：

```powershell
# 启动 MySQL 和 Redis（Docker Desktop 需要运行）
docker compose up -d --wait

# 启动 Java 后端，无需再次下载 Maven 依赖
.\run.ps1
```

如果 Docker Hub 超时，可使用附带的镜像站配置（本机此次验证使用这一方式）：

```powershell
docker compose -f compose.yaml -f compose.mirror.yaml up -d --wait
.\run.ps1
```

浏览器访问 `http://127.0.0.1:8080/` 即可使用博客前端，支持文章列表、分页、热点榜、详情、发布、编辑、删除、注册登录、作者关注、关注 Feed、点赞和签到；前端由 Spring Boot 静态资源目录直接提供，不需要启动 Node.js。发布文章需要登录，编辑和删除按钮只对文章所有者显示，后端也会独立校验所有权。也可以在 IDEA 中打开 [requests.http](requests.http)，直接调试 REST API。

需要快速恢复简历演示数据时，运行 `python scripts/seed_demo.py`。脚本会幂等补充 10 篇 Redis 主题文章，并通过详情访问生成不同热度，用来展示列表分页和热门排行；重复执行不会重复创建文章。

默认本机端口和连接信息：

| 服务 | 地址/配置 |
|---|---|
| Java HTTP | `127.0.0.1:8080` |
| MySQL | `127.0.0.1:3307`，数据库 `blog`，用户 `blog`，密码 `blog-local` |
| 官方 Redis | `127.0.0.1:16379` |
| 教学版 Redis | `127.0.0.1:16380` |

这是本机学习配置，服务端口只绑定 127.0.0.1。发布、更新、删除及社交接口都需要 Token；文章通过 `author_user_id` 绑定发布者，其他用户直接调用更新或删除接口会收到 403。MySQL 的本地密码可通过 `DB_PASSWORD` 修改；如果已有数据库卷，修改环境变量不会自动修改数据库中已有用户的密码。

停止 Java：Ctrl+C。停止本项目容器：`docker compose stop`。MySQL/Redis 数据在专属 named volumes 中保留。

## 跑通一次发布和缓存

另一个 PowerShell 终端：

```powershell
$body = @{ title='学习 Redis'; content='从 Java 请求追踪到存储'; author='小明' } | ConvertTo-Json
$article = Invoke-RestMethod -Method Post -Uri http://127.0.0.1:8080/api/articles -ContentType 'application/json; charset=utf-8' -Body ([Text.Encoding]::UTF8.GetBytes($body))
$id = $article.id

# 第一次应看到 X-Cache: MISS，第二次应看到 HIT
curl.exe -i "http://127.0.0.1:8080/api/articles/$id"
curl.exe -i "http://127.0.0.1:8080/api/articles/$id"

# 查看热点榜单
curl.exe "http://127.0.0.1:8080/api/articles/hot?limit=5"
```

一次 `GET /api/articles/123` 的调用顺序：

1. `ArticleController.detail(123)` 进入 Service。
2. `ArticleCache.lookup(123)` 发出 `GET blog:article:123`。
3. 未命中则 `ArticleRepository.find(123)` 执行带参数的 SELECT。
4. 使用 `SET NX PX` 获取短时互斥锁，双重检查后仅由一个请求查询 MySQL。
5. 把文章 JSON 写入 `blog:article:123`，TTL 为 120～150 秒随机值。
6. `ZINCRBY blog:hot:all 1 123` 累计访问热度。
7. 返回文章 JSON，并在响应头给出 `X-Cache: MISS` 或 `HIT`。

可以直接观察 Redis：

```powershell
docker compose exec redis redis-cli GET blog:article:123
docker compose exec redis redis-cli TTL blog:article:123
docker compose exec redis redis-cli ZREVRANGE blog:hot:all 0 9 WITHSCORES
```

把 123 换成实际返回的文章 id。日志也会显示 `cache=MISS -> SELECT MySQL` 和 `cache=HIT`。

## 接上你前面的 C++ 教学版

前一项目和当前项目是并列目录：

```text
outputs/
  tiny-lsm/learning/      C++ 教学 Redis
  blog-backend/           Java Spring Boot 博客
```

先停掉正在运行的 Java 进程。保留 MySQL 运行，在第一个终端，从当前项目目录执行：

```powershell
..\tiny-lsm\learning\tiny-redis.exe --port 16380 --aof ..\tiny-lsm\learning\redis-data\blog.aof --trace
```

第二个终端运行：

```powershell
.\run.ps1 -Tiny
```

再运行相同的文章发布和查询请求。这样就形成：

```text
HTTP 请求
  → Java Controller / Service
  → RespBlogRedis / RespConnection 把命令编码成 RESP2
  → TCP 16380
  → C++ resp.hpp 解析
  → storage.hpp 更新内存
  → AOF 追加并同步
  → 响应回到 Java
```

默认模式使用 `StringRedisTemplate` 和 Lettuce；`tiny` profile 使用短小的 Java Socket RESP2 适配器。教学版不完整支持 Lettuce 的握手/客户端管理命令，因此没有直接把 Spring Data 的端口改过去就声称兼容。

为了运行同样的热点榜单和缓存互斥锁，本次给 C++ 教学版新增了 `ZINCRBY`、`ZREVRANGE WITHSCORES`、`ZREM`、`SET NX PX`、原子 token 校验删除 `CADDEL` 和 AOF 恢复测试。它用 map 保存成员和分数、查询时排序，适合看流程；不是 Redis 跳表/压缩编码的实现。官方 Redis 模式使用 Lua 脚本原子释放锁，教学版用 `CADDEL` 展示相同的 compare-and-delete 语义。

**两种模式请交替运行。** 如果两个应用共用 MySQL 却连接不同 Redis，它们的缓存失效通知不会互通，另一个缓存可能保留旧值直到 TTL 到期。

`tiny` profile 用于学习自研 RESP2、缓存、互斥锁、TTL、AOF 和 Sorted Set，因此会关闭登录、社交、Bitmap、HLL 与 Stream 接口。这些高级功能需要官方 Redis 模式；没有把教学版服务虚构成完整 Redis 兼容实现。

## API 一览

| 方法 | 路径 | 功能 |
|---|---|---|
| POST | `/api/articles` | 发布文章，返回 201 和 Location |
| GET | `/api/articles/{id}` | 文章详情，带 X-Cache 响应头 |
| GET | `/api/articles?page=0&size=10` | 分页列表，size 最大 50 |
| GET | `/api/articles/hot?limit=10` | Redis 热点榜，limit 最大 50 |
| PUT | `/api/articles/{id}` | 更新，需要当前 version |
| DELETE | `/api/articles/{id}` | 删除，成功返回 204 |
| POST | `/api/auth/register`、`/api/auth/login` | 注册或登录，返回 Redis Session Token |
| GET | `/api/auth/me` | 读取当前登录用户并续期 Session |
| PUT | `/api/articles/{id}/likes` | Lua 原子切换点赞状态 |
| PUT | `/api/users/{id}/following` | Lua 原子关注/取关 |
| GET | `/api/users/{id}/following` | 查询当前用户是否关注目标作者 |
| GET | `/api/users/following` | 查询当前用户已关注的作者 |
| GET | `/api/users/{id}/common-follows` | Set 交集查询共同关注 |
| GET | `/api/feed` | Sorted Set 关注 Feed 游标分页 |
| POST | `/api/check-ins` | BitMap 每日签到 |
| GET | `/api/check-ins/streak` | 连续签到天数 |
| GET | `/api/metrics/uv/today` | HyperLogLog 当日 UV |
| GET | `/api/articles/{id}/views/daily` | Stream 消费后写入的每日浏览统计 |

发布请求包含 `title`、`content`、`author`。更新请求额外包含 `version`；新文章 version=0，每次成功更新加 1。旧版本更新返回 409，避免两次编辑无意覆盖。

标题最多 200 字符，正文最多 12000 字符，作者最多 60 字符。缺失或非法参数返回 400，不存在返回 404。列表仅返回摘要，详情返回正文。

## 缓存与数据库一致性

更新路径是 **MySQL 事务提交 → AFTER_COMMIT 事件 → DEL 文章缓存**。不是先更新缓存再写 MySQL。事务回滚时不删缓存；这里使用 Spring 的 `@TransactionalEventListener`。

这个方案是有 TTL 兜底的最终一致性示例，不承诺强一致。进程可能在 MySQL 提交后、删除缓存前退出。普通缓存使用 120 秒基础 TTL 加 0～30 秒随机抖动，空值缓存为 15 秒；TTL 从实际写入缓存的时间开始计算。高并发生产项目还需进一步设计可靠失效消息或 outbox/CDC。

### 缓存穿透、击穿和雪崩

- **穿透：布隆过滤器 + 空值缓存。** 应用启动时从 MySQL 加载已有文章 id，按 1% 目标误判率建立进程内布隆过滤器；发布事务提交后追加新 id。明确不存在的 id 不查询 MySQL，并写入 15 秒空值缓存。布隆过滤器删除时不清位，因此只会产生可接受的假阳性，不会因为共享位被清除而产生假阴性。
- **击穿：互斥锁 + 双重检查。** 热点详情缓存未命中时，通过 `SET lock token NX PX 5000` 竞争锁。获得锁的请求再次检查缓存后查询 MySQL并回填；其他请求最多等待 800ms 读取回填结果。释放锁时校验随机 token，避免误删后来请求持有的锁；等待超时或 Redis 故障时降级查询 MySQL，优先保证接口可用。
- **雪崩：随机 TTL。** 详情缓存的过期时间随机分布在 120～150 秒，减少一批键在同一时刻集中失效。随机 TTL 只能分散过期时间，不替代 Redis 高可用、限流和数据库容量保护。

当前布隆过滤器是单应用实例的教学实现。多实例部署时，各实例需要通过消息同步新增 id，或改用共享 Redis Bitmap/RedisBloom；否则其他实例发布的新文章可能在本实例重建过滤器前被误判为不存在。

Redis 不可用时，文章详情退回 MySQL，响应头为 `BYPASS`，不阻止发布文章。热点接口返回 `available=false` 和空列表，不伪装成有效排行榜。Redis 恢复后缓存可重新填充；故障期间的访问热度不补计。

“热点”是累计成功详情请求次数，不是独立访客数，也没有按天窗口或防刷机制。热度有序集合本身就是缓存化的排序索引；文章详情另有 JSON 缓存。排行榜读取文章摘要时查 MySQL，以免显示已删除或过时标题。

## 推荐源码阅读顺序

1. [ArticleController.java](src/main/java/dev/learning/blog/web/ArticleController.java)：HTTP 参数、JSON、状态码。
2. [ArticleService.java](src/main/java/dev/learning/blog/article/ArticleService.java)：缓存查询顺序、业务逻辑和事务。
3. [ArticleRepository.java](src/main/java/dev/learning/blog/article/ArticleRepository.java)：SQL、参数绑定、乐观锁。
4. [ArticleCache.java](src/main/java/dev/learning/blog/cache/ArticleCache.java)：JSON 缓存、TTL、空值缓存、故障降级。
5. [ArticleBloomFilter.java](src/main/java/dev/learning/blog/cache/ArticleBloomFilter.java)：布隆过滤器容量、哈希和并发位写入。
6. [ArticleCacheInvalidator.java](src/main/java/dev/learning/blog/cache/ArticleCacheInvalidator.java)：事务成功后执行缓存删除并更新布隆过滤器。
7. [SpringDataBlogRedis.java](src/main/java/dev/learning/blog/redis/SpringDataBlogRedis.java)：标准 Spring Data Redis 用法与 Lua 原子解锁。
8. [RespConnection.java](src/main/java/dev/learning/blog/redis/RespConnection.java)：把 Java 字符串按 UTF-8 字节长度编码到网络。
9. [数据库迁移 SQL](src/main/resources/db/migration/V1__create_articles.sql)：Flyway 创建表和索引。
10. [AuthService.java](src/main/java/dev/learning/blog/auth/AuthService.java)：Redis Hash Session、续期和 PBKDF2 密码验证。
11. [SocialRedisService.java](src/main/java/dev/learning/blog/social/SocialRedisService.java)：Lua、Set、Sorted Set、Bitmap 与 HyperLogLog。
12. [ViewEventStream.java](src/main/java/dev/learning/blog/social/ViewEventStream.java)：Stream 消费组、pending 重试和幂等落库。

在 IDEA 选择打开 `pom.xml` 所在目录，项目 SDK 设为 Java 21 或 25，运行 `BlogApplication`。教学模式在 Run Configuration 的 Program arguments 填 `--spring.profiles.active=tiny`。不要把教学版网络协议实现放到 MySQL Repository 中：两种存储通过业务层协作。

## 构建与验证

安装 Maven 3.6.3+，或使用本机 IDEA 附带 Maven：

```powershell
.\mvn-local.ps1 test
.\mvn-local.ps1 package
```

通用命令是 `mvn test`、`mvn package`。本机 Java 25 已验证可运行，源码目标为 Java 21。Spring Boot 3.5 的版本范围参见 [官方环境要求](https://docs.spring.io/spring-boot/3.5/system-requirements.html)。

`mvn test` 运行 14 项 Spring 集成测试，数据库用 H2 的 MySQL 模式、Redis 使用测试替身，并检查布隆过滤、空值缓存、TTL 抖动、8 并发请求只回源一次、文章所有权、前端入口及静态资源。这些测试验证事务与缓存行为，不能单独代表真实 MySQL/Redis 兼容性。

启动真实依赖和后端后，再运行：

```powershell
python scripts/smoke.py
python scripts/advanced_smoke.py
```

基础脚本创建/删除自己的文章，验证真实 HTTP、UTF-8、缓存 MISS/HIT、热点榜单、更新失效、409、400 和删除；高级脚本验证 Redis Hash Session、Lua、Set、Sorted Set Feed、Bitmap、HyperLogLog 和 Stream 消费落库。本次基础链路已分别通过 **MySQL 8.4 + 官方 Redis 7.4**、**MySQL 8.4 + C++ 教学版**，高级链路通过官方 Redis 7.4。测试脚本适合空的学习环境；若已有超过 50 篇更热的文章，基础测试文章可能不在榜单前 50，榜单断言会失败。

本次完整验证结果见 [TEST-RESULTS.md](TEST-RESULTS.md)。容器运行后，Flyway 11.7.2 会对 MySQL 8.4 打印版本支持范围提醒；实际建表、CRUD、事务和两种缓存模式已通过本次测试。

进阶阅读：[Spring 事务事件](https://docs.spring.io/spring-framework/reference/data-access/transaction/event.html)、[Redis 有序集合](https://redis.io/docs/latest/develop/data-types/sorted-sets/)。
