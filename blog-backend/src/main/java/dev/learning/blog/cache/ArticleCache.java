package dev.learning.blog.cache;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import dev.learning.blog.article.Article;
import dev.learning.blog.redis.BlogRedis;
import java.time.Duration;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

@Component
public class ArticleCache {
    private static final Logger log = LoggerFactory.getLogger(ArticleCache.class);
    private static final String MISSING = "!NOT_FOUND";
    private final BlogRedis redis;
    private final ObjectMapper json;
    private final Duration ttl, missingTtl, lockTtl;
    private final long ttlJitterSeconds, lockWaitMillis;
    public ArticleCache(BlogRedis redis, ObjectMapper json,
                        @Value("${blog.cache.ttl-seconds}") long ttl,
                        @Value("${blog.cache.ttl-jitter-seconds}") long ttlJitterSeconds,
                        @Value("${blog.cache.missing-ttl-seconds}") long missingTtl,
                        @Value("${blog.cache.lock-ttl-millis}") long lockTtlMillis,
                        @Value("${blog.cache.lock-wait-millis}") long lockWaitMillis) {
        if (ttl < 1 || ttlJitterSeconds < 0 || missingTtl < 1 || lockTtlMillis < 1 || lockWaitMillis < 1)
            throw new IllegalArgumentException("Cache durations must be valid");
        this.redis = redis; this.json = json;
        this.ttl = Duration.ofSeconds(ttl); this.missingTtl = Duration.ofSeconds(missingTtl);
        this.ttlJitterSeconds = ttlJitterSeconds;
        this.lockTtl = Duration.ofMillis(lockTtlMillis); this.lockWaitMillis = lockWaitMillis;
    }
    public enum State { HIT, MISS, NEGATIVE_HIT, BYPASS }
    public enum LockState { ACQUIRED, BUSY, BYPASS }
    public record Lookup(State state, Article article) {}
    public record LockAttempt(LockState state, String token) {}
    public static String key(long id) { return "blog:article:" + id; }
    public static String lockKey(long id) { return "blog:lock:article:" + id; }
    public Lookup lookup(long id) {
        try {
            String value = redis.get(key(id));
            if (value == null) return new Lookup(State.MISS, null);
            if (MISSING.equals(value)) return new Lookup(State.NEGATIVE_HIT, null);
            Article article = json.readValue(value, Article.class);
            if (article == null || article.id() != id || article.title() == null || article.content() == null)
                throw new IllegalArgumentException("Invalid cached article");
            log.info("article={} cache=HIT", id);
            return new Lookup(State.HIT, article);
        } catch (JsonProcessingException | IllegalArgumentException e) {
            log.warn("article={} invalid cache entry; reload MySQL", id); evict(id);
            return new Lookup(State.MISS, null);
        } catch (RuntimeException e) {
            log.warn("article={} Redis unavailable; read MySQL", id);
            return new Lookup(State.BYPASS, null);
        }
    }
    public void put(Article article) {
        long jitter = ttlJitterSeconds == 0 ? 0 : ThreadLocalRandom.current().nextLong(ttlJitterSeconds + 1);
        try { redis.set(key(article.id()), json.writeValueAsString(article), ttl.plusSeconds(jitter)); }
        catch (JsonProcessingException | RuntimeException e) { log.warn("article={} cache fill failed", article.id()); }
    }
    public void putMissing(long id) {
        try { redis.set(key(id), MISSING, missingTtl); }
        catch (RuntimeException e) { log.warn("article={} negative cache fill failed", id); }
    }
    public void evict(long id) {
        try { redis.delete(key(id)); log.info("article={} cache evicted", id); }
        catch (RuntimeException e) { log.warn("article={} cache invalidation failed; TTL bounds stale data", id); }
    }
    public LockAttempt tryLock(long id) {
        String token = UUID.randomUUID().toString();
        try {
            return redis.setIfAbsent(lockKey(id), token, lockTtl)
                    ? new LockAttempt(LockState.ACQUIRED, token)
                    : new LockAttempt(LockState.BUSY, null);
        } catch (RuntimeException e) {
            log.warn("article={} cache lock unavailable; read MySQL", id);
            return new LockAttempt(LockState.BYPASS, null);
        }
    }
    public void unlock(long id, String token) {
        if (token == null) return;
        try { redis.deleteIfValue(lockKey(id), token); }
        catch (RuntimeException e) { log.warn("article={} cache lock release failed; TTL will release it", id); }
    }
    public Lookup awaitFill(long id) {
        long deadline = System.nanoTime() + Duration.ofMillis(lockWaitMillis).toNanos();
        while (System.nanoTime() < deadline) {
            try { Thread.sleep(20); }
            catch (InterruptedException e) { Thread.currentThread().interrupt(); return new Lookup(State.BYPASS, null); }
            Lookup lookup = lookup(id);
            if (lookup.state() != State.MISS) return lookup;
        }
        log.warn("article={} cache lock wait timed out; read MySQL", id);
        return new Lookup(State.BYPASS, null);
    }
}
