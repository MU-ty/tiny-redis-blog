# RabbitMQ 异步分发关注 Feed

启用 RabbitMQ 后，发布文章接口在同一个 MySQL 事务中写入文章和 `feed_outbox`。后台任务领取已提交的事件，发送到 RabbitMQ，等待发布确认并检查消息是否被退回。消费者使用原有的 Redis ZSet 写入作者和粉丝的 Feed。

## 正常发布与消费

```mermaid
sequenceDiagram
    actor Author as 作者
    participant API as 文章发布 API
    participant DB as MySQL
    participant Relay as Outbox 投递任务
    participant MQ as RabbitMQ
    participant Worker as Feed 消费者
    participant Redis as Redis ZSet

    Author->>API: POST /api/articles
    API->>DB: 同一事务写入文章和 Outbox
    DB-->>API: 事务提交
    API-->>Author: HTTP 201
    Relay->>DB: 领取到期的 Outbox 事件
    Relay->>MQ: 发布持久化事件到业务交换机
    par 发布确认
        MQ-->>Relay: ACK 且消息未被退回
        Relay->>DB: 删除待投递记录并提交
    and 消费
        MQ->>Worker: 投递文章发布事件
        Worker->>Redis: 以固定时间分数写入作者与粉丝 Feed
        Redis-->>Worker: 写入完成
        Worker-->>MQ: 确认消费
    end
```

## 失败、补投与死信

```mermaid
flowchart TD
    transaction{"文章与 Outbox 事务提交？"}
    transaction -->|否| rollback["文章和待投递记录一起回滚"]
    transaction -->|是| pending["Outbox 保留待投递事件"]
    pending --> relay["后台任务领取到期事件并发布"]
    relay --> confirm{"收到 ACK 且消息未被退回？"}
    confirm -->|否| defer["保留记录，五秒后可补投"]
    defer --> pending
    confirm -->|是| clear["删除 Outbox 记录"]

    queue["RabbitMQ 业务队列"] --> distribute["将文章写入作者和粉丝 Feed"]
    distribute --> success{"消费成功？"}
    success -->|是| ack["确认消息"]
    success -->|否| attempts{"三次尝试已用完？"}
    attempts -->|否| distribute
    attempts -->|是| reject["拒绝消息"]
    reject --> dlq["RabbitMQ 死信队列"]
```

## 启动与验证

在 `blog-backend` 目录执行。需要 Maven、Java 21 和运行中的 Docker Desktop。

```powershell
docker compose -f compose.yaml -f compose.rabbitmq.yaml up -d --wait
$env:FEED_RABBITMQ_ENABLED = 'true'
.\mvn-local.ps1 spring-boot:run
```

在另一终端运行以下命令，验证关注、文章发布和粉丝 Feed 最终可见，以及既有的点赞、签到和浏览统计。

```powershell
python scripts/advanced_smoke.py
```

本地 [RabbitMQ 管理台](http://127.0.0.1:15672) 默认用户名为 `blog`，密码为 `blog-local`。业务队列为 `blog.feed.article-published`，死信队列为 `blog.feed.article-published.dlq`。通过 `RABBITMQ_USER`、`RABBITMQ_PASSWORD`、`RABBITMQ_HOST` 和 `RABBITMQ_PORT` 可覆盖应用连接设置。

可用以下流程演示 RabbitMQ 短暂中断后的补投。在已关注作者的账户下，记录粉丝当前的 Feed，然后停止 RabbitMQ，使用作者账户发布一篇新文章。确认发布接口返回 201，并在 MySQL 查询该文章对应的待投递记录。

```powershell
docker compose -f compose.yaml -f compose.rabbitmq.yaml stop rabbitmq
docker compose exec mysql mysql -ublog -p blog -e "SELECT article_id, next_attempt_at_ms FROM feed_outbox"
docker compose -f compose.yaml -f compose.rabbitmq.yaml start rabbitmq
```

MySQL 命令会提示输入密码，默认是 `blog-local`。查询操作在发布后执行。RabbitMQ 恢复后，检查对应 Outbox 记录被删除，并轮询粉丝 Feed 直到文章出现。可运行 `.\mvn-local.ps1 test` 验证回滚、确认和退回逻辑。

## 投递与消费语义

- 后台任务用 `FOR UPDATE SKIP LOCKED` 领取待投递记录。每条独立事务，等待发布确认最多两秒。收到 ACK 且消息未被退回后删除待投递行，投递失败则保留记录，五秒后可重试。
- 消费成功后确认消息。普通消费异常最多尝试三次，耗尽后拒绝消息并由 RabbitMQ 路由至死信队列，排查后可按需重投。
- 这是至少一次投递设计。进程可能在收到 ACK 后、删除 Outbox 行的事务提交前退出，随后产生重复消息。Redis ZSet 使用文章 ID 作为成员、事件中的固定时间作为分数，重复写入同一 Feed 时，成员数量和排序保持一致，也可补写上次分发时尚未处理的 Feed。收件人按每次消费时的粉丝集合读取。
- RabbitMQ 模式默认关闭。普通 Redis 模式可继续同步分发，`tiny` 模式关闭社交功能。开启 RabbitMQ 后，Feed 接口采用最终一致性。滚动部署时，同一环境中的实例应使用相同配置。

## 验证结果

- Maven 共通过 17 项测试，其中 3 项检查 Outbox 随事务回滚、收到路由确认后删除记录，以及收到消息退回后保留记录。
- 在 MySQL 8.4、Redis 7.4 和 RabbitMQ 4.1 的隔离环境中通过高级冒烟测试。停止 RabbitMQ 时发布接口返回 201，Outbox 保留事件。恢复后文章出现在粉丝 Feed，待投递记录被清理。重复投递后 Feed 保持单条记录与原有排序，非法消息进入死信队列。

## 简历表述

> 在 Spring Boot 博客中接入 RabbitMQ，实现文章发布后向粉丝 Feed 异步分发。通过 MySQL Transactional Outbox 将文章与待投递事件同事务写入，结合发布确认、消息退回与定时补投保障投递。使用 Redis ZSet 的文章 ID 与固定发布时间实现重复消费幂等，并配置有限重试和死信队列处理持续失败。
