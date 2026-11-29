package dev.learning.blog.social;

import dev.learning.blog.article.ArticleNotFound;
import dev.learning.blog.article.ArticleRepository;
import dev.learning.blog.article.ArticleSummary;
import dev.learning.blog.auth.AuthConflict;
import dev.learning.blog.auth.AuthRepository;
import dev.learning.blog.auth.CurrentUser;
import dev.learning.blog.auth.UserSummary;
import java.time.LocalDate;
import java.time.YearMonth;
import java.time.format.DateTimeFormatter;
import java.util.*;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.stereotype.Service;

@Service
@ConditionalOnProperty(name = "blog.features.social.enabled", havingValue = "true", matchIfMissing = true)
public class SocialRedisService {
    private static final DefaultRedisScript<Long> TOGGLE_LIKE = new DefaultRedisScript<>("""
            if redis.call('SISMEMBER',KEYS[1],ARGV[1]) == 1 then
              redis.call('SREM',KEYS[1],ARGV[1]); redis.call('ZREM',KEYS[2],ARGV[1]); return 0
            end
            redis.call('SADD',KEYS[1],ARGV[1]); redis.call('ZADD',KEYS[2],ARGV[2],ARGV[1]); return 1
            """, Long.class);
    private static final DefaultRedisScript<Long> TOGGLE_FOLLOW = new DefaultRedisScript<>("""
            if redis.call('SISMEMBER',KEYS[1],ARGV[1]) == 1 then
              redis.call('SREM',KEYS[1],ARGV[1]); redis.call('SREM',KEYS[2],ARGV[2]); return 0
            end
            redis.call('SADD',KEYS[1],ARGV[1]); redis.call('SADD',KEYS[2],ARGV[2]); return 1
            """, Long.class);
    private final StringRedisTemplate redis;
    private final ArticleRepository articles;
    private final AuthRepository users;
    public SocialRedisService(StringRedisTemplate redis, ArticleRepository articles, AuthRepository users) {
        this.redis = redis; this.articles = articles; this.users = users;
    }

    public LikeResult toggleLike(long articleId) {
        articles.summary(articleId).orElseThrow(() -> new ArticleNotFound(articleId));
        long userId = CurrentUser.require().id();
        Long value = redis.execute(TOGGLE_LIKE, List.of(likeKey(articleId), likeTimeKey(articleId)),
                Long.toString(userId), Long.toString(System.currentTimeMillis()));
        return likes(articleId, Long.valueOf(1).equals(value), 5);
    }
    public LikeResult likes(long articleId, int limit) {
        long userId = CurrentUser.get().map(UserSummary::id).orElse(-1L);
        boolean liked = userId > 0 && Boolean.TRUE.equals(redis.opsForSet().isMember(likeKey(articleId), Long.toString(userId)));
        return likes(articleId, liked, limit);
    }
    private LikeResult likes(long articleId, boolean liked, int limit) {
        Long count = redis.opsForSet().size(likeKey(articleId));
        Set<String> values = redis.opsForZSet().reverseRange(likeTimeKey(articleId), 0, limit - 1L);
        return new LikeResult(liked, count == null ? 0 : count, orderedUsers(values));
    }

    public FollowResult toggleFollow(long targetId) {
        long me = CurrentUser.require().id();
        if (me == targetId) throw new AuthConflict("Cannot follow yourself");
        users.find(targetId).orElseThrow(() -> new AuthConflict("User not found"));
        Long value = redis.execute(TOGGLE_FOLLOW, List.of(followingKey(me), followersKey(targetId)),
                Long.toString(targetId), Long.toString(me));
        return new FollowResult(Long.valueOf(1).equals(value), targetId);
    }
    public FollowResult followStatus(long targetId) {
        long me = CurrentUser.require().id();
        boolean following = Boolean.TRUE.equals(redis.opsForSet().isMember(followingKey(me), Long.toString(targetId)));
        return new FollowResult(following, targetId);
    }
    public List<UserSummary> following() {
        long me = CurrentUser.require().id();
        return orderedUsers(redis.opsForSet().members(followingKey(me)));
    }
    public List<UserSummary> commonFollows(long otherId) {
        long me = CurrentUser.require().id();
        Set<String> values = redis.opsForSet().intersect(followingKey(me), followingKey(otherId));
        return orderedUsers(values);
    }

    public void publishToFeed(long articleId, long authorId) {
        publishToFeed(articleId, authorId, System.currentTimeMillis());
    }

    public void publishToFeed(long articleId, long authorId, long timestamp) {
        redis.opsForZSet().add(feedKey(authorId), Long.toString(articleId), timestamp);
        Set<String> followers = redis.opsForSet().members(followersKey(authorId));
        if (followers == null) return;
        for (String follower : followers) redis.opsForZSet().add(feedKey(Long.parseLong(follower)), Long.toString(articleId), timestamp);
    }
    public FeedPage feed(long maxTimestamp, long offset, int limit) {
        long userId = CurrentUser.require().id();
        Set<org.springframework.data.redis.core.ZSetOperations.TypedTuple<String>> values =
                redis.opsForZSet().reverseRangeByScoreWithScores(feedKey(userId), 0, maxTimestamp, offset, limit);
        if (values == null || values.isEmpty()) return new FeedPage(List.of(), 0, 0);
        List<ArticleSummary> result = new ArrayList<>();
        long lastScore = 0; long sameScore = 0;
        for (var tuple : values) {
            long score = tuple.getScore().longValue();
            if (score == lastScore) sameScore++; else { lastScore = score; sameScore = 1; }
            try { articles.summary(Long.parseLong(tuple.getValue())).ifPresent(result::add); }
            catch (NumberFormatException ignored) {}
        }
        long nextOffset = lastScore == maxTimestamp ? offset + sameScore : sameScore;
        return new FeedPage(result, lastScore, nextOffset);
    }

    public CheckIn checkIn() {
        long userId = CurrentUser.require().id();
        LocalDate today = LocalDate.now();
        redis.opsForValue().setBit(checkInKey(userId, YearMonth.from(today)), today.getDayOfMonth() - 1L, true);
        return new CheckIn(today, streak(userId, today));
    }
    public CheckIn status() {
        LocalDate today = LocalDate.now();
        return new CheckIn(today, streak(CurrentUser.require().id(), today));
    }
    private int streak(long userId, LocalDate today) {
        String key = checkInKey(userId, YearMonth.from(today));
        int days = 0;
        for (int day = today.getDayOfMonth(); day >= 1; day--) {
            if (!Boolean.TRUE.equals(redis.opsForValue().getBit(key, day - 1L))) break;
            days++;
        }
        return days;
    }

    public void trackUv(String visitorId) {
        try { redis.opsForHyperLogLog().add(uvKey(LocalDate.now()), visitorId); }
        catch (RuntimeException ignored) {}
    }
    public long todayUv() {
        Long value = redis.opsForHyperLogLog().size(uvKey(LocalDate.now()));
        return value == null ? 0 : value;
    }

    private List<UserSummary> orderedUsers(Collection<String> values) {
        if (values == null || values.isEmpty()) return List.of();
        List<Long> ids = values.stream().map(Long::parseLong).toList();
        Map<Long, UserSummary> byId = new HashMap<>();
        users.findAll(ids).forEach(user -> byId.put(user.id(), user));
        return ids.stream().map(byId::get).filter(Objects::nonNull).toList();
    }
    private static String likeKey(long id) { return "blog:article:likes:" + id; }
    private static String likeTimeKey(long id) { return "blog:article:like-time:" + id; }
    private static String followingKey(long id) { return "blog:user:following:" + id; }
    private static String followersKey(long id) { return "blog:user:followers:" + id; }
    private static String feedKey(long id) { return "blog:feed:" + id; }
    private static String checkInKey(long id, YearMonth month) { return "blog:checkin:" + id + ":" + month.format(DateTimeFormatter.ofPattern("yyyyMM")); }
    private static String uvKey(LocalDate date) { return "blog:uv:" + date.format(DateTimeFormatter.BASIC_ISO_DATE); }
    public record LikeResult(boolean liked, long count, List<UserSummary> recentUsers) {}
    public record FollowResult(boolean following, long userId) {}
    public record FeedPage(List<ArticleSummary> items, long nextMaxTimestamp, long nextOffset) {}
    public record CheckIn(LocalDate date, int consecutiveDays) {}
}
