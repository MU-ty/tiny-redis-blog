package dev.learning.blog.auth;

import java.time.LocalDateTime;

public record UserAccount(long id, String username, String passwordHash, String nickname, LocalDateTime createdAt) {
    public UserSummary summary() { return new UserSummary(id, username, nickname); }
}
