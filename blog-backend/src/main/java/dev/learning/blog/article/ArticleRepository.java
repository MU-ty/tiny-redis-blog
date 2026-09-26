package dev.learning.blog.article;

import java.sql.PreparedStatement;
import java.util.List;
import java.util.Optional;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.stereotype.Repository;

@Repository
public class ArticleRepository {
    private final JdbcTemplate jdbc;
    private static final RowMapper<Article> ROW = (rs, row) -> new Article(
            rs.getLong("id"), rs.getString("title"), rs.getString("content"), rs.getString("author"),
            rs.getObject("author_user_id", Long.class),
            rs.getLong("version"), rs.getTimestamp("created_at").toLocalDateTime(), rs.getTimestamp("updated_at").toLocalDateTime());
    private static final RowMapper<ArticleSummary> SUMMARY = (rs, row) -> new ArticleSummary(
            rs.getLong("id"), rs.getString("title"), rs.getString("author"), rs.getLong("version"), rs.getTimestamp("updated_at").toLocalDateTime());

    public ArticleRepository(JdbcTemplate jdbc) { this.jdbc = jdbc; }
    public Optional<Article> find(long id) {
        return jdbc.query("SELECT * FROM articles WHERE id = ?", ROW, id).stream().findFirst();
    }
    public Optional<ArticleSummary> summary(long id) {
        return jdbc.query("SELECT id,title,author,version,updated_at FROM articles WHERE id = ?", SUMMARY, id).stream().findFirst();
    }
    public List<ArticleSummary> list(int page, int size) {
        return jdbc.query("SELECT id,title,author,version,updated_at FROM articles ORDER BY updated_at DESC,id DESC LIMIT ? OFFSET ?", SUMMARY, size, (long) page * size);
    }
    public long count() { return jdbc.queryForObject("SELECT COUNT(*) FROM articles", Long.class); }
    public List<Long> ids() { return jdbc.queryForList("SELECT id FROM articles", Long.class); }
    public long insert(ArticleInput input, Long authorUserId) {
        var keys = new GeneratedKeyHolder();
        jdbc.update(connection -> {
            PreparedStatement statement = connection.prepareStatement(
                    "INSERT INTO articles(title,content,author,author_user_id) VALUES (?,?,?,?)", new String[]{"id"});
            statement.setString(1, input.title()); statement.setString(2, input.content()); statement.setString(3, input.author());
            if (authorUserId == null) statement.setNull(4, java.sql.Types.BIGINT); else statement.setLong(4, authorUserId);
            return statement;
        }, keys);
        if (keys.getKey() == null) throw new IllegalStateException("MySQL did not return an article id");
        return keys.getKey().longValue();
    }
    public int update(long id, long version, ArticleInput input) {
        return jdbc.update("UPDATE articles SET title=?,content=?,author=?,version=version+1,updated_at=CURRENT_TIMESTAMP(6) WHERE id=? AND version=?",
                input.title(), input.content(), input.author(), id, version);
    }
    public int delete(long id) { return jdbc.update("DELETE FROM articles WHERE id=?", id); }
}
