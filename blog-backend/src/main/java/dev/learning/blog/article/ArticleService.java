package dev.learning.blog.article;

import dev.learning.blog.cache.ArticleCache;
import dev.learning.blog.cache.ArticleBloomFilter;
import dev.learning.blog.auth.UserSummary;
import dev.learning.blog.feed.FeedOutbox;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class ArticleService {
    private static final Logger log = LoggerFactory.getLogger(ArticleService.class);
    private final ArticleRepository repository;
    private final ArticleCache cache;
    private final ArticleBloomFilter bloom;
    private final PopularityService popularity;
    private final ApplicationEventPublisher events;
    private final ObjectProvider<FeedOutbox> feedOutbox;
    public ArticleService(ArticleRepository repository, ArticleCache cache, ArticleBloomFilter bloom,
                          PopularityService popularity, ApplicationEventPublisher events,
                          ObjectProvider<FeedOutbox> feedOutbox) {
        this.repository = repository; this.cache = cache; this.bloom = bloom;
        this.popularity = popularity; this.events = events;
        this.feedOutbox = feedOutbox;
    }
    public record Detail(Article article, String cache) {}
    public record Page(List<ArticleSummary> items, int page, int size, long total) {}
    public Detail detail(long id) {
        var lookup = cache.lookup(id);
        if (lookup.state() == ArticleCache.State.NEGATIVE_HIT) throw new ArticleNotFound(id);
        if (lookup.article() != null) return result(id, lookup.article(), lookup.state());

        if (lookup.state() == ArticleCache.State.MISS && !bloom.mightContain(id)) {
            log.info("article={} rejected by Bloom filter", id);
            cache.putMissing(id);
            throw new ArticleNotFound(id);
        }

        if (lookup.state() == ArticleCache.State.MISS) {
            var lock = cache.tryLock(id);
            if (lock.state() == ArticleCache.LockState.BUSY) {
                var filled = cache.awaitFill(id);
                if (filled.state() == ArticleCache.State.NEGATIVE_HIT) throw new ArticleNotFound(id);
                if (filled.article() != null) return result(id, filled.article(), filled.state());
                return loadDatabase(id, false, ArticleCache.State.BYPASS);
            }
            if (lock.state() == ArticleCache.LockState.ACQUIRED) {
                try {
                    var second = cache.lookup(id);
                    if (second.state() == ArticleCache.State.NEGATIVE_HIT) throw new ArticleNotFound(id);
                    if (second.article() != null) return result(id, second.article(), second.state());
                    boolean cacheable = second.state() != ArticleCache.State.BYPASS;
                    return loadDatabase(id, cacheable, cacheable ? ArticleCache.State.MISS : ArticleCache.State.BYPASS);
                } finally { cache.unlock(id, lock.token()); }
            }
        }
        return loadDatabase(id, false, ArticleCache.State.BYPASS);
    }
    private Detail loadDatabase(long id, boolean cacheable, ArticleCache.State state) {
        log.info("article={} cache={} -> SELECT MySQL", id, state);
        Article article = repository.find(id).orElse(null);
        if (article == null) {
            if (cacheable) cache.putMissing(id);
            throw new ArticleNotFound(id);
        }
        if (cacheable) cache.put(article);
        return result(id, article, state);
    }
    private Detail result(long id, Article article, ArticleCache.State state) {
        if (state != ArticleCache.State.BYPASS) popularity.viewed(id);
        return new Detail(article, state.name());
    }
    @Transactional(readOnly = true)
    public Page list(int page, int size) { return new Page(repository.list(page, size), page, size, repository.count()); }
    @Transactional
    public Article publish(ArticleInput input, UserSummary owner) {
        ArticleInput ownedInput = new ArticleInput(input.title(), input.content(), owner.nickname());
        long id = repository.insert(ownedInput, owner.id());
        Article article = repository.find(id).orElseThrow(() -> new ArticleNotFound(id));
        feedOutbox.ifAvailable(outbox -> outbox.enqueue(article));
        events.publishEvent(new ArticleChanged(id, false));
        return article;
    }
    @Transactional
    public Article update(long id, long version, ArticleInput input, UserSummary owner) {
        Article existing = requireOwner(id, owner.id());
        ArticleInput ownedInput = new ArticleInput(input.title(), input.content(), existing.author());
        if (repository.update(id, version, ownedInput) == 0) {
            if (repository.find(id).isEmpty()) throw new ArticleNotFound(id);
            throw new VersionConflict();
        }
        events.publishEvent(new ArticleChanged(id, false));
        return repository.find(id).orElseThrow(() -> new ArticleNotFound(id));
    }
    @Transactional
    public void delete(long id, UserSummary owner) {
        requireOwner(id, owner.id());
        if (repository.delete(id) == 0) throw new ArticleNotFound(id);
        events.publishEvent(new ArticleChanged(id, true));
    }
    private Article requireOwner(long id, long userId) {
        Article article = repository.find(id).orElseThrow(() -> new ArticleNotFound(id));
        if (article.authorUserId() == null || article.authorUserId() != userId) throw new ArticleForbidden();
        return article;
    }
}
