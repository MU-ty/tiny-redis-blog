package dev.learning.blog.redis;

import java.time.Duration;
import java.util.List;

/** 同一组业务所需的 Redis 操作；可切换 Spring Data 或教学 RESP 连接。 */
public interface BlogRedis {
    String get(String key);
    void set(String key, String value, Duration ttl);
    boolean setIfAbsent(String key, String value, Duration ttl);
    void delete(String key);
    boolean deleteIfValue(String key, String expectedValue);
    void incrementScore(String key, String member);
    List<ScoredMember> top(String key, int limit);
    void removeMember(String key, String member);
    record ScoredMember(String member, double score) {}
}
