package dev.learning.blog.redis;

import java.time.Duration;
import java.util.List;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.stereotype.Component;

@Component
@ConditionalOnProperty(name = "blog.redis.mode", havingValue = "spring", matchIfMissing = true)
public class SpringDataBlogRedis implements BlogRedis {
    private static final DefaultRedisScript<Long> UNLOCK = new DefaultRedisScript<>(
            "if redis.call('get',KEYS[1]) == ARGV[1] then return redis.call('del',KEYS[1]) else return 0 end",
            Long.class);
    private final StringRedisTemplate redis;
    public SpringDataBlogRedis(StringRedisTemplate redis) { this.redis = redis; }
    public String get(String key) { return redis.opsForValue().get(key); }
    public void set(String key, String value, Duration ttl) { redis.opsForValue().set(key, value, ttl); }
    public boolean setIfAbsent(String key, String value, Duration ttl) {
        return Boolean.TRUE.equals(redis.opsForValue().setIfAbsent(key, value, ttl));
    }
    public void delete(String key) { redis.delete(key); }
    public boolean deleteIfValue(String key, String expectedValue) {
        return Long.valueOf(1).equals(redis.execute(UNLOCK, List.of(key), expectedValue));
    }
    public void incrementScore(String key, String member) { redis.opsForZSet().incrementScore(key, member, 1); }
    public List<ScoredMember> top(String key, int limit) {
        var tuples = redis.opsForZSet().reverseRangeWithScores(key, 0, limit - 1);
        if (tuples == null) return List.of();
        return tuples.stream().map(t -> new ScoredMember(t.getValue(), t.getScore())).toList();
    }
    public void removeMember(String key, String member) { redis.opsForZSet().remove(key, member); }
}
