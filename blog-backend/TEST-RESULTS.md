# 验证结果

验证日期：2026-09-26；环境：Windows、JDK 25.0.3，源码目标 Java 21。

| 验证 | 结果 |
|---|---|
| Maven `package` | 成功，36 个业务源文件编译，生成可执行 jar |
| Spring 集成测试 | 14 项通过、0 失败、0 跳过；H2 MySQL 模式 + Redis mock |
| 真实 MySQL 8.4 + 官方 Redis 7.4 | HTTP 冒烟测试通过 |
| 官方 Redis 高级功能 | Hash Session、Lua、Set、ZSet Feed、Bitmap、HLL、Stream 消费组与幂等落库通过 |
| 真实 MySQL 8.4 + C++ 教学版 Redis | 相同 HTTP 冒烟测试通过 |
| C++ 存储/协议检查 | 90 项通过，含有序集合、互斥锁 token 校验与 AOF 重放 |
| C++ TCP/恢复测试 | 拆包、二进制、pipeline、并发、kill/restart、损坏 AOF 检查通过 |

HTTP 冒烟测试覆盖：发布文章、中文 UTF-8、首次 MISS、再次 HIT、热度分数顺序、文章更新失效、旧版本更新 409、非法分页 400、删除后 404。测试文章通过 DELETE 清理；数据库自增 id 不回退。

高级冒烟测试覆盖：PBKDF2 注册登录、Redis Hash Session 与续期、关注状态查询和 Lua 原子切换、文章所有权与 403 越权拦截、Set 关注关系、Sorted Set Feed、BitMap 签到、HyperLogLog UV、Stream 消费组、重启后继续消费、Stream ID 幂等落库。

Spring 测试还覆盖事务回滚不触发缓存失效、布隆过滤拒绝、布隆假阳性的空值缓存、120～150 秒随机 TTL、8 个并发 MISS 只查询一次数据库、损坏缓存回源和 Redis 故障降级。真实依赖通过 Docker Compose 启动；由于 Docker Hub TLS 握手超时，本次使用 `compose.mirror.yaml` 中的镜像站。MySQL 镜像 digest：`sha256:0744ee5ef89ce6ccfa13de3e579fe6b9e27f93dd70da9c06d2c908b1b193fb8d`；Redis 镜像 digest：`sha256:c6eabf748fc7a61dbb5a705c78bcf3d6377b1127a97d0ce965c11c44ba46896f`。

真实 HTTP 测试时 Java 使用 18080/18081 临时端口。测试 Java 和 C++ 进程已退出；项目 MySQL/Redis 容器保留运行，可以直接执行 `run.ps1` 启动默认 8080 后端。停止依赖使用 `docker compose stop`，不会删除数据卷。

未进行公网部署、压力测试、主从/集群测试或分布式缓存强一致性验证。Spring Boot 管理的 Flyway 11.7.2 对 MySQL 8.4 输出版本范围提示，实际迁移和上述业务路径已验证通过。
