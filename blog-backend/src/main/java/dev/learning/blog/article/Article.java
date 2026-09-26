package dev.learning.blog.article;

import java.time.LocalDateTime;

public record Article(long id, String title, String content, String author, Long authorUserId,
                      long version, LocalDateTime createdAt, LocalDateTime updatedAt) {}
