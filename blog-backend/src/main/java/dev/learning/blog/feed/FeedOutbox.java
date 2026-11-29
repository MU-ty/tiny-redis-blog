package dev.learning.blog.feed;

import dev.learning.blog.article.Article;
import org.springframework.jdbc.core.JdbcTemplate;

public class FeedOutbox {
    private final JdbcTemplate jdbc;

    public FeedOutbox(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public void enqueue(Article article) {
        jdbc.update("""
                INSERT INTO feed_outbox (article_id, author_id, published_at_ms, next_attempt_at_ms)
                VALUES (?, ?, ?, 0)
                """, article.id(), article.authorUserId(), System.currentTimeMillis());
    }

    FeedPublished lockNext(long now) {
        return jdbc.query("""
                SELECT article_id, author_id, published_at_ms
                FROM feed_outbox
                WHERE next_attempt_at_ms <= ?
                ORDER BY next_attempt_at_ms, article_id
                LIMIT 1 FOR UPDATE SKIP LOCKED
                """, (rs, row) -> new FeedPublished(rs.getLong(1), rs.getLong(2), rs.getLong(3)), now)
                .stream().findFirst().orElse(null);
    }

    void markSent(long articleId) {
        jdbc.update("DELETE FROM feed_outbox WHERE article_id = ?", articleId);
    }

    void defer(long articleId, long nextAttemptAt) {
        jdbc.update("UPDATE feed_outbox SET next_attempt_at_ms = ? WHERE article_id = ?", nextAttemptAt, articleId);
    }
}
