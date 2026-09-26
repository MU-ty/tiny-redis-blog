package dev.learning.blog.auth;

import java.util.Optional;

public final class CurrentUser {
    private static final ThreadLocal<UserSummary> HOLDER = new ThreadLocal<>();
    private CurrentUser() {}
    public static Optional<UserSummary> get() { return Optional.ofNullable(HOLDER.get()); }
    public static UserSummary require() { return get().orElseThrow(AuthRequired::new); }
    static void set(UserSummary user) { HOLDER.set(user); }
    static void clear() { HOLDER.remove(); }
}
