package dev.learning.blog.article;
public class ArticleNotFound extends RuntimeException {
    public ArticleNotFound(long id) { super("Article " + id + " does not exist"); }
}
