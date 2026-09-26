package dev.learning.blog.auth;

public class AuthRequired extends RuntimeException {
    public AuthRequired() { super("Login required"); }
}
