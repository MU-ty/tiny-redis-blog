package dev.learning.blog.feed;

public record FeedPublished(long articleId, long authorId, long publishedAtMillis) {
    public FeedPublished {
        if (articleId <= 0 || authorId <= 0 || publishedAtMillis <= 0) {
            throw new IllegalArgumentException("Invalid article publication event");
        }
    }
}
