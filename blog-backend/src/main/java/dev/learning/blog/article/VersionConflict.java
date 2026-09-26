package dev.learning.blog.article;
public class VersionConflict extends RuntimeException {
    public VersionConflict() { super("Article has changed; fetch its current version and retry"); }
}
