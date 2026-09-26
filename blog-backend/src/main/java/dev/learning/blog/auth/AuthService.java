package dev.learning.blog.auth;

import java.time.Duration;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;

@Service
@ConditionalOnProperty(name = "blog.features.social.enabled", havingValue = "true", matchIfMissing = true)
public class AuthService {
    private final AuthRepository users;
    private final PasswordHasher passwords;
    private final RedisRateLimiter rateLimiter;
    private final StringRedisTemplate redis;
    private final Duration sessionTtl;
    public AuthService(AuthRepository users, PasswordHasher passwords, RedisRateLimiter rateLimiter,
                       StringRedisTemplate redis, @Value("${blog.session.ttl-minutes}") long ttlMinutes) {
        this.users = users; this.passwords = passwords; this.rateLimiter = rateLimiter;
        this.redis = redis; this.sessionTtl = Duration.ofMinutes(ttlMinutes);
    }
    public Session register(String username, String password, String nickname) {
        if (!rateLimiter.allow("register", username, 3, Duration.ofMinutes(10)))
            throw new TooManyRequests("Too many registration attempts");
        try { return createSession(users.insert(username, passwords.hash(password), nickname)); }
        catch (DuplicateKeyException e) { throw new AuthConflict("Username already exists"); }
    }
    public Session login(String username, String password) {
        if (!rateLimiter.allow("login", username, 5, Duration.ofMinutes(1)))
            throw new TooManyRequests("Too many login attempts");
        UserAccount user = users.findByUsername(username).orElseThrow(AuthRequired::new);
        if (!passwords.matches(password, user.passwordHash())) throw new AuthRequired();
        return createSession(user);
    }
    public Optional<UserSummary> resolve(String token) {
        if (token == null || token.length() != 36) return Optional.empty();
        try {
            Map<Object, Object> values = redis.opsForHash().entries(key(token));
            if (values.isEmpty()) return Optional.empty();
            var user = new UserSummary(Long.parseLong(values.get("id").toString()),
                    values.get("username").toString(), values.get("nickname").toString());
            redis.expire(key(token), sessionTtl);
            return Optional.of(user);
        } catch (RuntimeException e) { return Optional.empty(); }
    }
    public void logout(String token) { if (token != null) redis.delete(key(token)); }
    public long expiresInSeconds() { return sessionTtl.toSeconds(); }
    private Session createSession(UserAccount user) {
        String token = UUID.randomUUID().toString();
        String key = key(token);
        redis.opsForHash().putAll(key, Map.of("id", Long.toString(user.id()), "username", user.username(), "nickname", user.nickname()));
        redis.expire(key, sessionTtl);
        return new Session(token, user.summary(), sessionTtl.toSeconds());
    }
    private static String key(String token) { return "blog:session:" + token; }
    public record Session(String token, UserSummary user, long expiresInSeconds) {}
}
