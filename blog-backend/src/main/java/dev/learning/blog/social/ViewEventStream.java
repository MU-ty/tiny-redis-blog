package dev.learning.blog.social;

import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.data.redis.connection.stream.Consumer;
import org.springframework.data.redis.connection.stream.ReadOffset;
import org.springframework.data.redis.connection.stream.StreamOffset;
import org.springframework.data.redis.connection.stream.StreamReadOptions;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.scheduling.annotation.Async;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
@ConditionalOnProperty(name = "blog.features.social.enabled", havingValue = "true", matchIfMissing = true)
public class ViewEventStream {
    public static final String KEY = "blog:stream:article-views";
    private static final String GROUP = "blog-view-writers";
    private static final Logger log = LoggerFactory.getLogger(ViewEventStream.class);
    private final String consumer = "blog-app-single-instance";
    private final AtomicBoolean ready = new AtomicBoolean();
    private final StringRedisTemplate redis;
    private final ViewStatsRepository stats;
    public ViewEventStream(StringRedisTemplate redis, ViewStatsRepository stats) { this.redis = redis; this.stats = stats; }

    @EventListener(ApplicationReadyEvent.class)
    public void initializeGroup() {
        try {
            boolean exists;
            try { exists = redis.opsForStream().groups(KEY).stream().anyMatch(group -> GROUP.equals(group.groupName())); }
            catch (RuntimeException missingStream) { exists = false; }
            if (!exists) {
                redis.opsForStream().add(KEY, Map.of("type", "bootstrap", "createdAt", Long.toString(System.currentTimeMillis())));
                try { redis.opsForStream().createGroup(KEY, ReadOffset.from("0-0"), GROUP); }
                catch (RuntimeException race) {
                    boolean createdByOtherInstance = redis.opsForStream().groups(KEY).stream()
                            .anyMatch(group -> GROUP.equals(group.groupName()));
                    if (!createdByOtherInstance) throw race;
                }
            }
            ready.set(true);
        } catch (RuntimeException e) { log.warn("View stream unavailable; MySQL view aggregation paused", e); }
    }

    @Async
    public void publish(long articleId, long userId) {
        try {
            redis.opsForStream().add(KEY, Map.of("type", "view", "articleId", Long.toString(articleId),
                    "userId", Long.toString(userId), "viewedAt", Long.toString(System.currentTimeMillis())));
            redis.opsForStream().trim(KEY, 10_000, true);
        } catch (RuntimeException e) { log.warn("article={} view stream publish skipped", articleId); }
    }

    @Scheduled(fixedDelay = 500)
    public void consume() {
        if (!ready.get()) return;
        try {
            var client = Consumer.from(GROUP, consumer);
            var records = redis.opsForStream().read(client, StreamReadOptions.empty().count(50),
                    StreamOffset.create(KEY, ReadOffset.from("0")));
            if (records == null || records.isEmpty()) records = redis.opsForStream().read(client, StreamReadOptions.empty().count(50),
                    StreamOffset.create(KEY, ReadOffset.lastConsumed()));
            if (records == null) return;
            for (var record : records) {
                Object type = record.getValue().get("type");
                if ("view".equals(type)) {
                    long articleId = Long.parseLong(record.getValue().get("articleId").toString());
                    long viewedAt = Long.parseLong(record.getValue().get("viewedAt").toString());
                    stats.increment(record.getId().getValue(), articleId,
                            Instant.ofEpochMilli(viewedAt).atZone(ZoneOffset.UTC).toLocalDate());
                }
                redis.opsForStream().acknowledge(KEY, GROUP, record.getId());
            }
        } catch (RuntimeException e) { log.warn("View stream consume failed; pending event will be retried after recovery"); }
    }
}
