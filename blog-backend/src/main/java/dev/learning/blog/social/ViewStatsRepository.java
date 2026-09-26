package dev.learning.blog.social;

import java.time.LocalDate;
import java.util.List;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

@Repository
public class ViewStatsRepository {
    private final JdbcTemplate jdbc;
    public ViewStatsRepository(JdbcTemplate jdbc) { this.jdbc = jdbc; }
    @Transactional
    public void increment(String eventId, long articleId, LocalDate date) {
        Long processed = jdbc.queryForObject("SELECT COUNT(*) FROM processed_view_events WHERE event_id=?", Long.class, eventId);
        if (processed != null && processed > 0) return;
        jdbc.update("INSERT INTO processed_view_events(event_id) VALUES (?)", eventId);
        if (jdbc.update("UPDATE article_view_daily SET views=views+1 WHERE article_id=? AND view_date=?", articleId, date) != 0) return;
        try { jdbc.update("INSERT INTO article_view_daily(article_id,view_date,views) VALUES (?,?,1)", articleId, date); }
        catch (DuplicateKeyException race) {
            jdbc.update("UPDATE article_view_daily SET views=views+1 WHERE article_id=? AND view_date=?", articleId, date);
        }
    }
    public List<DailyViews> recent(long articleId, int days) {
        return jdbc.query("SELECT view_date,views FROM article_view_daily WHERE article_id=? ORDER BY view_date DESC LIMIT ?",
                (rs, n) -> new DailyViews(rs.getDate("view_date").toLocalDate(), rs.getLong("views")), articleId, days);
    }
    public record DailyViews(LocalDate date, long views) {}
}
