ALTER TABLE articles ADD COLUMN author_user_id BIGINT NULL;
CREATE INDEX idx_articles_author_user ON articles (author_user_id, updated_at);
ALTER TABLE articles ADD CONSTRAINT fk_articles_author_user
    FOREIGN KEY (author_user_id) REFERENCES users(id) ON DELETE SET NULL;

UPDATE articles
SET author_user_id = (SELECT id FROM users WHERE username = 'redis_alice')
WHERE author = 'Redis Alice' AND author_user_id IS NULL
  AND EXISTS (SELECT 1 FROM users WHERE username = 'redis_alice');

UPDATE articles
SET author_user_id = (SELECT id FROM users WHERE username = 'redis_bob')
WHERE author = 'Redis Bob' AND author_user_id IS NULL
  AND EXISTS (SELECT 1 FROM users WHERE username = 'redis_bob');
