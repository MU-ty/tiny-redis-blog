package dev.learning.blog.cache;

import dev.learning.blog.article.ArticleRepository;
import jakarta.annotation.PostConstruct;
import java.util.concurrent.atomic.AtomicLongArray;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * 进程内布隆过滤器：只承诺“可能存在”或“一定不存在”。
 * 删除时不清位，避免共享位导致假阴性；发布成功后追加新 id。
 */
@Component
public class ArticleBloomFilter {
    private static final Logger log = LoggerFactory.getLogger(ArticleBloomFilter.class);
    private final ArticleRepository repository;
    private final int bitSize;
    private final int hashCount;
    private final AtomicLongArray words;

    public ArticleBloomFilter(ArticleRepository repository,
                              @Value("${blog.cache.bloom.expected-insertions}") long expectedInsertions,
                              @Value("${blog.cache.bloom.false-positive-rate}") double falsePositiveRate) {
        if (expectedInsertions < 1 || falsePositiveRate <= 0 || falsePositiveRate >= 1)
            throw new IllegalArgumentException("Invalid Bloom filter configuration");
        double denominator = Math.log(2) * Math.log(2);
        long calculatedBits = (long) Math.ceil(-expectedInsertions * Math.log(falsePositiveRate) / denominator);
        if (calculatedBits > Integer.MAX_VALUE - 64L) throw new IllegalArgumentException("Bloom filter is too large");
        this.bitSize = (int) Math.max(64, calculatedBits);
        this.hashCount = Math.max(1, (int) Math.round((double) bitSize / expectedInsertions * Math.log(2)));
        this.words = new AtomicLongArray((bitSize + 63) / 64);
        this.repository = repository;
    }

    @PostConstruct
    void warmUp() {
        var ids = repository.ids();
        ids.forEach(this::add);
        log.info("article Bloom filter ready: articles={}, bits={}, hashes={}", ids.size(), bitSize, hashCount);
    }

    public void add(long id) {
        long first = mix(id);
        long second = mix(id ^ 0x9e3779b97f4a7c15L);
        for (int i = 0; i < hashCount; i++) setBit(index(first + i * second));
    }

    public boolean mightContain(long id) {
        long first = mix(id);
        long second = mix(id ^ 0x9e3779b97f4a7c15L);
        for (int i = 0; i < hashCount; i++) if (!getBit(index(first + i * second))) return false;
        return true;
    }

    private int index(long hash) { return (int) Long.remainderUnsigned(hash, bitSize); }
    private boolean getBit(int index) {
        long mask = 1L << (index & 63);
        return (words.get(index >>> 6) & mask) != 0;
    }
    private void setBit(int index) {
        int word = index >>> 6;
        long mask = 1L << (index & 63);
        long current;
        do {
            current = words.get(word);
            if ((current & mask) != 0) return;
        } while (!words.compareAndSet(word, current, current | mask));
    }
    private static long mix(long value) {
        value = (value ^ (value >>> 30)) * 0xbf58476d1ce4e5b9L;
        value = (value ^ (value >>> 27)) * 0x94d049bb133111ebL;
        return value ^ (value >>> 31);
    }
}
