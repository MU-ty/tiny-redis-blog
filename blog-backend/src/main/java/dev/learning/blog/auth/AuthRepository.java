package dev.learning.blog.auth;

import java.sql.PreparedStatement;
import java.util.List;
import java.util.Optional;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.stereotype.Repository;

@Repository
public class AuthRepository {
    private static final RowMapper<UserAccount> ROW = (rs, n) -> new UserAccount(
            rs.getLong("id"), rs.getString("username"), rs.getString("password_hash"),
            rs.getString("nickname"), rs.getTimestamp("created_at").toLocalDateTime());
    private final JdbcTemplate jdbc;
    public AuthRepository(JdbcTemplate jdbc) { this.jdbc = jdbc; }

    public Optional<UserAccount> findByUsername(String username) {
        return jdbc.query("SELECT * FROM users WHERE username=?", ROW, username).stream().findFirst();
    }
    public Optional<UserAccount> find(long id) {
        return jdbc.query("SELECT * FROM users WHERE id=?", ROW, id).stream().findFirst();
    }
    public List<UserSummary> findAll(List<Long> ids) {
        if (ids.isEmpty()) return List.of();
        String placeholders = String.join(",", java.util.Collections.nCopies(ids.size(), "?"));
        return jdbc.query("SELECT id,username,nickname FROM users WHERE id IN (" + placeholders + ")",
                (rs, n) -> new UserSummary(rs.getLong("id"), rs.getString("username"), rs.getString("nickname")), ids.toArray());
    }
    public List<UserSummary> search(String query, int limit) {
        String value = "%" + query + "%";
        return jdbc.query("SELECT id,username,nickname FROM users WHERE username LIKE ? OR nickname LIKE ? ORDER BY id LIMIT ?",
                (rs, n) -> new UserSummary(rs.getLong("id"), rs.getString("username"), rs.getString("nickname")), value, value, limit);
    }
    public UserAccount insert(String username, String passwordHash, String nickname) {
        var keys = new GeneratedKeyHolder();
        jdbc.update(connection -> {
            PreparedStatement statement = connection.prepareStatement(
                    "INSERT INTO users(username,password_hash,nickname) VALUES (?,?,?)", new String[]{"id"});
            statement.setString(1, username); statement.setString(2, passwordHash); statement.setString(3, nickname);
            return statement;
        }, keys);
        if (keys.getKey() == null) throw new IllegalStateException("MySQL did not return a user id");
        return find(keys.getKey().longValue()).orElseThrow();
    }
}
