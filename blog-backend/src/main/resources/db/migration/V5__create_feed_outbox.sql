CREATE TABLE feed_outbox (
    article_id BIGINT NOT NULL PRIMARY KEY,
    author_id BIGINT NOT NULL,
    published_at_ms BIGINT NOT NULL,
    next_attempt_at_ms BIGINT NOT NULL
);
CREATE INDEX idx_feed_outbox_next_attempt ON feed_outbox (next_attempt_at_ms, article_id);
