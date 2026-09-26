package dev.learning.blog;

import dev.learning.blog.article.*;
import dev.learning.blog.cache.ArticleCache;
import dev.learning.blog.redis.BlogRedis;
import dev.learning.blog.auth.UserSummary;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.support.TransactionTemplate;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class BlogIntegrationTest {
    @Autowired MockMvc mvc;
    @Autowired JdbcTemplate jdbc;
    @Autowired ArticleService service;
    @Autowired TransactionTemplate transaction;
    @MockitoBean BlogRedis redis;
    @MockitoSpyBean ArticleRepository repository;
    final ConcurrentHashMap<String, String> cache = new ConcurrentHashMap<>();
    UserSummary owner;
    private final String body = """
            {"title":"学习 Redis 缓存", "content":"文章正文：从 Java 到 RESP", "author":"小明"}
            """;

    @BeforeEach void setup() {
        jdbc.update("DELETE FROM articles"); jdbc.update("DELETE FROM users");
        jdbc.update("INSERT INTO users(username,password_hash,nickname) VALUES ('owner','test','小明')");
        long ownerId = jdbc.queryForObject("SELECT id FROM users WHERE username='owner'", Long.class);
        owner = new UserSummary(ownerId, "owner", "小明");
        cache.clear(); reset(redis); clearInvocations(repository);
        when(redis.get(anyString())).thenAnswer(i -> cache.get(i.getArgument(0)));
        doAnswer(i -> { cache.put(i.getArgument(0), i.getArgument(1)); return null; }).when(redis).set(anyString(), anyString(), any());
        when(redis.setIfAbsent(anyString(), anyString(), any())).thenAnswer(i ->
                cache.putIfAbsent(i.getArgument(0), i.getArgument(1)) == null);
        doAnswer(i -> { cache.remove(i.getArgument(0)); return null; }).when(redis).delete(anyString());
        when(redis.deleteIfValue(anyString(), anyString())).thenAnswer(i ->
                cache.remove(i.getArgument(0), i.getArgument(1)));
        when(redis.top(anyString(), anyInt())).thenReturn(List.of());
    }
    long publish() throws Exception {
        return service.publish(new ArticleInput("学习 Redis 缓存", "文章正文：从 Java 到 RESP", "ignored"), owner).id();
    }
    @Test void publishThenCacheMissAndHit() throws Exception {
        long id = publish(); clearInvocations(repository);
        mvc.perform(get("/api/articles/" + id)).andExpect(status().isOk()).andExpect(header().string("X-Cache", "MISS"));
        mvc.perform(get("/api/articles/" + id)).andExpect(status().isOk()).andExpect(header().string("X-Cache", "HIT"))
                .andExpect(jsonPath("$.title").value("学习 Redis 缓存"));
        verify(repository, times(1)).find(id);
        verify(redis, times(2)).incrementScore(PopularityService.KEY, Long.toString(id));
        mvc.perform(get("/api/articles?page=0&size=10")).andExpect(status().isOk()).andExpect(jsonPath("$.total").value(1));
    }
    @Test void updatesEvictAndStaleVersionIsRejected() throws Exception {
        long id = publish(); mvc.perform(get("/api/articles/" + id)).andExpect(status().isOk());
        assertThat(service.update(id, 0, new ArticleInput("New title", "New text", "Alice"), owner).version()).isEqualTo(1);
        assertThat(cache).doesNotContainKey(ArticleCache.key(id));
        mvc.perform(get("/api/articles/" + id)).andExpect(header().string("X-Cache", "MISS")).andExpect(jsonPath("$.title").value("New title"));
        assertThatThrownBy(() -> service.update(id, 0, new ArticleInput("New title", "New text", "Alice"), owner))
                .isInstanceOf(VersionConflict.class);
        assertThat(cache).containsKey(ArticleCache.key(id));
    }
    @Test void rollbackDoesNotInvalidateCache() {
        transaction.executeWithoutResult(status -> {
            service.publish(new ArticleInput("rolled back", "text", "Alice"), owner);
            status.setRollbackOnly();
        });
        assertThat(repository.count()).isZero();
        verify(redis, never()).delete(anyString());
    }
    @Test void unknownArticleIsRejectedByBloomFilter() throws Exception {
        mvc.perform(get("/api/articles/999999")).andExpect(status().isNotFound());
        mvc.perform(get("/api/articles/999999")).andExpect(status().isNotFound());
        verify(repository, never()).find(999999L);
        assertThat(cache.get(ArticleCache.key(999999L))).isEqualTo("!NOT_FOUND");
    }
    @Test void bloomFalsePositiveIsNegativelyCached() throws Exception {
        long id = publish();
        jdbc.update("DELETE FROM articles WHERE id=?", id);
        cache.remove(ArticleCache.key(id)); clearInvocations(repository);
        mvc.perform(get("/api/articles/" + id)).andExpect(status().isNotFound());
        mvc.perform(get("/api/articles/" + id)).andExpect(status().isNotFound());
        verify(repository, times(1)).find(id);
    }
    @Test void cacheTtlIncludesRandomJitter() throws Exception {
        long id = publish(); clearInvocations(redis);
        mvc.perform(get("/api/articles/" + id)).andExpect(status().isOk());
        var duration = org.mockito.ArgumentCaptor.forClass(Duration.class);
        verify(redis).set(eq(ArticleCache.key(id)), anyString(), duration.capture());
        assertThat(duration.getValue()).isBetween(Duration.ofSeconds(120), Duration.ofSeconds(150));
    }
    @Test void concurrentMissesUseOneDatabaseQuery() throws Exception {
        long id = publish(); cache.remove(ArticleCache.key(id)); clearInvocations(repository);
        doAnswer(invocation -> { Thread.sleep(120); return invocation.callRealMethod(); }).when(repository).find(id);
        var start = new CountDownLatch(1);
        try (var workers = Executors.newFixedThreadPool(8)) {
            var futures = new ArrayList<java.util.concurrent.Future<ArticleService.Detail>>();
            for (int i = 0; i < 8; i++) futures.add(workers.submit(() -> { start.await(); return service.detail(id); }));
            start.countDown();
            for (var future : futures) assertThat(future.get(3, TimeUnit.SECONDS).article().id()).isEqualTo(id);
        }
        verify(repository, times(1)).find(id);
    }
    @Test void redisFailureStillAllowsDatabaseReads() throws Exception {
        long id = publish(); when(redis.get(anyString())).thenThrow(new IllegalStateException("offline"));
        mvc.perform(get("/api/articles/" + id)).andExpect(status().isOk()).andExpect(header().string("X-Cache", "BYPASS"));
        when(redis.top(anyString(), anyInt())).thenThrow(new IllegalStateException("offline"));
        mvc.perform(get("/api/articles/hot")).andExpect(status().isOk()).andExpect(jsonPath("$.available").value(false));
    }
    @Test void corruptCacheIsReloaded() throws Exception {
        long id = publish(); cache.put(ArticleCache.key(id), "broken json");
        mvc.perform(get("/api/articles/" + id)).andExpect(status().isOk()).andExpect(header().string("X-Cache", "MISS"));
        assertThat(cache.get(ArticleCache.key(id))).startsWith("{");
    }
    @Test void deleteEvictsDetailAndHotRanking() throws Exception {
        long id = publish(); mvc.perform(get("/api/articles/" + id));
        service.delete(id, owner);
        assertThat(cache).doesNotContainKey(ArticleCache.key(id));
        verify(redis).removeMember(PopularityService.KEY, Long.toString(id));
        mvc.perform(get("/api/articles/" + id)).andExpect(status().isNotFound());
    }
    @Test void hotListUsesSortedSetOrderWithoutCountingItsOwnReads() throws Exception {
        long id = publish(); when(redis.top(PopularityService.KEY, 10)).thenReturn(List.of(new BlogRedis.ScoredMember(Long.toString(id), 9)));
        mvc.perform(get("/api/articles/hot")).andExpect(status().isOk()).andExpect(jsonPath("$.items[0].article.id").value(id))
                .andExpect(jsonPath("$.items[0].views").value(9));
        verify(redis, never()).incrementScore(anyString(), anyString());
    }
    @Test void validationRejectsMalformedWritesAndPagination() throws Exception {
        mvc.perform(post("/api/articles").contentType("application/json").content("{\"title\":\" \"}")).andExpect(status().isBadRequest());
        mvc.perform(get("/api/articles?size=1000")).andExpect(status().isBadRequest());
        mvc.perform(get("/api/articles/-1")).andExpect(status().isBadRequest());
        mvc.perform(get("/api/articles/hot?limit=0")).andExpect(status().isBadRequest());
        mvc.perform(put("/api/articles/1").contentType("application/json").content(body)).andExpect(status().isBadRequest());
        assertThat(repository.count()).isZero();
    }
    @Test void writesRequireLoginAndOnlyOwnerCanMutate() throws Exception {
        mvc.perform(post("/api/articles").contentType("application/json").content(body)).andExpect(status().isUnauthorized());
        long id = publish();
        var other = new UserSummary(owner.id() + 1000, "other", "其他用户");
        assertThatThrownBy(() -> service.update(id, 0, new ArticleInput("越权修改", "text", "其他用户"), other))
                .isInstanceOf(ArticleForbidden.class);
        assertThatThrownBy(() -> service.delete(id, other)).isInstanceOf(ArticleForbidden.class);
        assertThat(repository.find(id)).isPresent();
    }
    @Test void frontendIsServedBySpringBoot() throws Exception {
        mvc.perform(get("/"))
                .andExpect(status().isOk())
                .andExpect(forwardedUrl("index.html"));
        mvc.perform(get("/index.html"))
                .andExpect(status().isOk())
                .andExpect(content().contentTypeCompatibleWith("text/html"))
                .andExpect(content().string(org.hamcrest.Matchers.containsString("article-grid")));
        mvc.perform(get("/app.js")).andExpect(status().isOk());
        mvc.perform(get("/styles.css")).andExpect(status().isOk());
    }
}
