package dev.learning.blog.article;

import dev.learning.blog.redis.BlogRedis;
import java.util.ArrayList;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

@Service
public class PopularityService {
    public static final String KEY = "blog:hot:all";
    private static final Logger log = LoggerFactory.getLogger(PopularityService.class);
    private final BlogRedis redis;
    private final ArticleRepository articles;
    public PopularityService(BlogRedis redis, ArticleRepository articles) { this.redis = redis; this.articles = articles; }
    public void viewed(long id) {
        try { redis.incrementScore(KEY, Long.toString(id)); }
        catch (RuntimeException e) { log.warn("article={} popularity increment skipped: Redis unavailable", id); }
    }
    public void remove(long id) {
        try { redis.removeMember(KEY, Long.toString(id)); }
        catch (RuntimeException e) { log.warn("article={} popularity removal skipped", id); }
    }
    public record HotArticle(ArticleSummary article, double views) {}
    public record HotResponse(boolean available, List<HotArticle> items) {}
    public HotResponse top(int limit) {
        final List<BlogRedis.ScoredMember> ranked;
        try { ranked = redis.top(KEY, limit); }
        catch (RuntimeException e) { return new HotResponse(false, List.of()); }
        List<HotArticle> result = new ArrayList<>();
        for (var item : ranked) {
            try {
                long id = Long.parseLong(item.member());
                articles.summary(id).ifPresentOrElse(article -> result.add(new HotArticle(article, item.score())), () -> remove(id));
            } catch (NumberFormatException e) { log.warn("Ignoring invalid member in popularity set"); }
        }
        return new HotResponse(true, result);
    }
}
