"""Idempotently add realistic demo articles and varied popularity scores."""
import json
import urllib.error
import urllib.request

BASE = "http://127.0.0.1:8080"
ARTICLES = [
    ("Redis 为什么快：从事件循环到内存模型", "Redis 将主要数据保存在内存中，并使用事件循环处理网络请求。\n\n单线程命令执行避免了大量锁竞争，而 I/O 多路复用让一个线程可以管理许多连接。真正的性能分析还要观察慢查询、大 Key、网络延迟和持久化策略。", "林墨", 12),
    ("Cache Aside 实战：缓存与 MySQL 如何协作", "读取文章时先查询 Redis，未命中再查询 MySQL，并将结果回填缓存。\n\n更新数据时先提交数据库事务，再删除旧缓存。TTL 是最后一道兜底，但高并发场景仍要考虑并发回填和可靠失效消息。", "Redis Alice", 10),
    ("缓存穿透、击穿与雪崩的治理方案", "缓存穿透可以通过布隆过滤器和空值缓存缓解；热点 Key 击穿可以使用 SET NX PX 互斥锁和双重检查；缓存雪崩则通过随机 TTL 分散过期时间。\n\n任何保护机制都必须保留故障降级路径。", "Redis Bob", 9),
    ("用 Sorted Set 实现热点文章排行榜", "每次文章详情读取完成后执行 ZINCRBY，将文章 ID 作为 member、访问次数作为 score。\n\n查询榜单使用 ZREVRANGE WITHSCORES。相同分数的顺序、删除文章后的成员清理以及统计周期，都需要业务层明确处理。", "周栩", 8),
    ("Redis Stream：把浏览事件异步写入 MySQL", "HTTP 请求只负责把浏览事件追加到 Stream，消费者组在后台批量读取并更新每日统计。\n\n消息确认前需要完成数据库事务，重试时再通过 Stream ID 做幂等判断，避免一次事件被重复计数。", "许一", 7),
    ("从 Token 到 ThreadLocal：分布式登录流程", "登录成功后将用户摘要以 Hash 保存到 Redis，并返回随机 Token。过滤器读取 Authorization 请求头，校验 Session 后把用户放入 ThreadLocal，请求完成必须清理，防止线程池复用造成身份泄漏。", "Redis Alice", 6),
    ("Bitmap 签到：一个月只需要几个字节", "将每月签到记录保存为一个 Bitmap，每一天对应一个 bit。签到使用 SETBIT，查询连续天数时从今天开始向前读取。\n\n这种结构空间占用很小，适合只有是或否两种状态的连续数据。", "林墨", 5),
    ("HyperLogLog 如何用 12KB 统计 UV", "HyperLogLog 保存的是概率统计结构，而不是完整访客集合。它无法列出具体用户，但能够以固定的小空间估算独立访客数量。\n\n因此适合趋势分析，不适合计费、审计等要求精确结果的场景。", "周栩", 4),
    ("AOF 重放：为什么过期时间必须转成绝对值", "如果把相对 TTL 原样写入 AOF，服务重启后会重新获得完整生命周期。\n\n教学版 Redis 在追加命令时将 PX 转换为 PXAT 绝对时间，重放结束后再执行过期检查，确保停机时间也计入键的生命周期。", "许一", 3),
    ("Lua 原子操作：点赞与限流为什么不会串行出错", "点赞需要同时维护 Set 成员关系和 Sorted Set 时间排行。Lua 脚本让判断、增加或删除在 Redis 内一次完成。\n\n固定窗口限流同样可以把 INCR 和首次设置过期时间组合成一个原子操作。", "Redis Bob", 2),
]


def call(method, path, data=None, token=None):
    raw = None if data is None else json.dumps(data, ensure_ascii=False).encode()
    headers = {"Content-Type": "application/json"}
    if token:
        headers["Authorization"] = "Bearer " + token
    request = urllib.request.Request(BASE + path, data=raw, method=method, headers=headers)
    with urllib.request.urlopen(request, timeout=15) as response:
        body = response.read()
        return json.loads(body) if body else None


def main():
    def session(username, nickname):
        try:
            return call("POST", "/api/auth/register", {"username": username, "password": "RedisDemo123!", "nickname": nickname})["token"]
        except urllib.error.HTTPError as error:
            if error.code != 409:
                raise
            return call("POST", "/api/auth/login", {"username": username, "password": "RedisDemo123!"})["token"]

    alice_token = session("redis_alice", "Redis Alice")
    bob_token = session("redis_bob", "Redis Bob")
    existing = call("GET", "/api/articles?page=0&size=50")
    by_title = {item["title"]: item["id"] for item in existing["items"]}
    created = 0
    for title, content, author, views in ARTICLES:
        article_id = by_title.get(title)
        if article_id is None:
            token = bob_token if author == "Redis Bob" else alice_token
            article = call("POST", "/api/articles", {"title": title, "content": content, "author": author}, token)
            article_id = article["id"]
            created += 1
        for _ in range(views):
            call("GET", f"/api/articles/{article_id}")
    print(f"PASS: {created} articles created, {len(ARTICLES)} demo articles present with popularity data")


if __name__ == "__main__":
    main()
