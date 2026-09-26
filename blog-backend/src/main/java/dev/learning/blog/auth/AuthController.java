package dev.learning.blog.auth;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/auth")
@ConditionalOnProperty(name = "blog.features.social.enabled", havingValue = "true", matchIfMissing = true)
public class AuthController {
    private final AuthService auth;
    public AuthController(AuthService auth) { this.auth = auth; }
    public record Credentials(
            @NotBlank @Pattern(regexp = "[A-Za-z0-9_]{3,32}") String username,
            @NotBlank @Size(min = 8, max = 72) String password) {}
    public record Registration(
            @NotBlank @Pattern(regexp = "[A-Za-z0-9_]{3,32}") String username,
            @NotBlank @Size(min = 8, max = 72) String password,
            @NotBlank @Size(max = 60) String nickname) {}
    @PostMapping("/register") public AuthService.Session register(@Valid @RequestBody Registration input) {
        return auth.register(input.username(), input.password(), input.nickname());
    }
    @PostMapping("/login") public AuthService.Session login(@Valid @RequestBody Credentials input) {
        return auth.login(input.username(), input.password());
    }
    @GetMapping("/me") public UserSummary me() { return CurrentUser.require(); }
    @DeleteMapping("/session") public ResponseEntity<Void> logout(HttpServletRequest request) {
        auth.logout(SessionFilter.token(request)); return ResponseEntity.noContent().build();
    }
}
