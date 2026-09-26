package dev.learning.blog.auth;

public class AuthConflict extends RuntimeException {
    public AuthConflict(String message) { super(message); }
}
