package dev.learning.blog.social;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.Cookie;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.Arrays;
import java.util.UUID;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

@Component
@Order(Ordered.HIGHEST_PRECEDENCE + 30)
@ConditionalOnProperty(name = "blog.features.social.enabled", havingValue = "true", matchIfMissing = true)
public class VisitorTrackingFilter extends OncePerRequestFilter {
    private final SocialRedisService social;
    public VisitorTrackingFilter(SocialRedisService social) { this.social = social; }
    @Override protected boolean shouldNotFilter(HttpServletRequest request) {
        return !"GET".equals(request.getMethod()) || !request.getRequestURI().startsWith("/api/");
    }
    @Override protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        String visitor = request.getCookies() == null ? null : Arrays.stream(request.getCookies())
                .filter(cookie -> "blog_vid".equals(cookie.getName())).map(Cookie::getValue).findFirst().orElse(null);
        if (visitor == null) {
            visitor = UUID.randomUUID().toString();
            Cookie cookie = new Cookie("blog_vid", visitor); cookie.setHttpOnly(true); cookie.setPath("/");
            cookie.setMaxAge(365 * 24 * 60 * 60); cookie.setSecure(request.isSecure()); response.addCookie(cookie);
        }
        social.trackUv(visitor);
        chain.doFilter(request, response);
    }
}
