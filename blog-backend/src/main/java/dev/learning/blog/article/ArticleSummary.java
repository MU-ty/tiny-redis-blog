package dev.learning.blog.article;

import java.time.LocalDateTime;

public record ArticleSummary(long id, String title, String author, long version, LocalDateTime updatedAt) {}
