package dev.learning.blog.auth;

import java.time.Duration;
import java.util.List;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.stereotype.Component;

@Component
@ConditionalOnProperty(name = "blog.features.social.enabled", havingValue = "true", matchIfMissing = true)
public class RedisRateLimiter {
    private static final DefaultRedisScript<Long> SCRIPT = new DefaultRedisScript<>("""
            local count = redis.call('INCR', KEYS[1])
            if count == 1 then redis.call('PEXPIRE', KEYS[1], ARGV[1]) end
            if count > tonumber(ARGV[2]) then return 0 end
            return 1
            """, Long.class);
    private final StringRedisTemplate redis;
    public RedisRateLimiter(StringRedisTemplate redis) { this.redis = redis; }
    public boolean allow(String scope, String identity, int limit, Duration window) {
        String safe = Integer.toUnsignedString(identity.hashCode(), 36);
        Long result = redis.execute(SCRIPT, List.of("blog:rate:" + scope + ":" + safe),
                Long.toString(window.toMillis()), Integer.toString(limit));
        return Long.valueOf(1).equals(result);
    }
}
