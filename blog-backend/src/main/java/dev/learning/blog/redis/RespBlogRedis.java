package dev.learning.blog.redis;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

@Component
@ConditionalOnProperty(name = "blog.redis.mode", havingValue = "resp")
public class RespBlogRedis implements BlogRedis {
    private final RespConnection redis;
    public RespBlogRedis(@Value("${spring.data.redis.host}") String host,
                         @Value("${spring.data.redis.port}") int port) { redis = new RespConnection(host, port, 800); }
    public String get(String key) { return (String) redis.execute("GET", key); }
    public void set(String key, String value, Duration ttl) { redis.execute("SET", key, value, "PX", Long.toString(ttl.toMillis())); }
    public boolean setIfAbsent(String key, String value, Duration ttl) {
        return "OK".equals(redis.execute("SET", key, value, "NX", "PX", Long.toString(ttl.toMillis())));
    }
    public void delete(String key) { redis.execute("DEL", key); }
    public boolean deleteIfValue(String key, String expectedValue) {
        return Long.valueOf(1).equals(redis.execute("CADDEL", key, expectedValue));
    }
    public void incrementScore(String key, String member) { redis.execute("ZINCRBY", key, "1", member); }
    public List<ScoredMember> top(String key, int limit) {
        List<?> values = (List<?>) redis.execute("ZREVRANGE", key, "0", Integer.toString(limit - 1), "WITHSCORES");
        if (values.size() % 2 != 0) throw new IllegalStateException("Invalid sorted set reply");
        List<ScoredMember> result = new ArrayList<>();
        for (int i = 0; i < values.size(); i += 2) result.add(new ScoredMember((String) values.get(i), Double.parseDouble((String) values.get(i + 1))));
        return result;
    }
    public void removeMember(String key, String member) { redis.execute("ZREM", key, member); }
}
