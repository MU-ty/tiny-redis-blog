package dev.learning.blog.cache;

import dev.learning.blog.article.ArticleChanged;
import dev.learning.blog.article.PopularityService;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;

@Component
public class ArticleCacheInvalidator {
    private final ArticleCache cache;
    private final ArticleBloomFilter bloom;
    private final PopularityService popularity;
    public ArticleCacheInvalidator(ArticleCache cache, ArticleBloomFilter bloom, PopularityService popularity) {
        this.cache = cache; this.bloom = bloom; this.popularity = popularity;
    }
    // Spring 的 MySQL 事务提交成功后再删缓存；事务回滚不会执行这里。
    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    public void afterCommit(ArticleChanged event) {
        cache.evict(event.id());
        if (event.deleted()) popularity.remove(event.id());
        else bloom.add(event.id());
    }
}
