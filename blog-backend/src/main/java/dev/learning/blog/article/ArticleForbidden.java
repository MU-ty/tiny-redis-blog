package dev.learning.blog.article;

public class ArticleForbidden extends RuntimeException {
    public ArticleForbidden() { super("Only the article owner can modify or delete it"); }
}
