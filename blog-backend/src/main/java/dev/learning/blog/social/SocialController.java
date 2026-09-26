package dev.learning.blog.social;

import dev.learning.blog.auth.AuthRepository;
import dev.learning.blog.auth.UserSummary;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.Positive;
import java.util.List;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.web.bind.annotation.*;

@RestController
@ConditionalOnProperty(name = "blog.features.social.enabled", havingValue = "true", matchIfMissing = true)
public class SocialController {
    private final SocialRedisService social;
    private final AuthRepository users;
    private final ViewStatsRepository views;
    public SocialController(SocialRedisService social, AuthRepository users, ViewStatsRepository views) {
        this.social = social; this.users = users; this.views = views;
    }
    @PutMapping("/api/articles/{id}/likes")
    public SocialRedisService.LikeResult toggleLike(@PathVariable @Positive long id) { return social.toggleLike(id); }
    @GetMapping("/api/articles/{id}/likes")
    public SocialRedisService.LikeResult likes(@PathVariable @Positive long id,
            @RequestParam(defaultValue = "5") @Min(1) @Max(20) int limit) { return social.likes(id, limit); }
    @PutMapping("/api/users/{id}/following")
    public SocialRedisService.FollowResult toggleFollow(@PathVariable @Positive long id) { return social.toggleFollow(id); }
    @GetMapping("/api/users/{id}/following")
    public SocialRedisService.FollowResult followStatus(@PathVariable @Positive long id) { return social.followStatus(id); }
    @GetMapping("/api/users/following")
    public List<UserSummary> following() { return social.following(); }
    @GetMapping("/api/users/{id}/common-follows")
    public List<UserSummary> common(@PathVariable @Positive long id) { return social.commonFollows(id); }
    @GetMapping("/api/users")
    public List<UserSummary> users(@RequestParam(defaultValue = "") String query,
                                   @RequestParam(defaultValue = "20") @Min(1) @Max(50) int limit) {
        return users.search(query, limit);
    }
    @GetMapping("/api/feed")
    public SocialRedisService.FeedPage feed(@RequestParam(defaultValue = "9223372036854775807") long max,
                                            @RequestParam(defaultValue = "0") @Min(0) long offset,
                                            @RequestParam(defaultValue = "10") @Min(1) @Max(30) int limit) {
        return social.feed(max, offset, limit);
    }
    @PostMapping("/api/check-ins") public SocialRedisService.CheckIn checkIn() { return social.checkIn(); }
    @GetMapping("/api/check-ins/streak") public SocialRedisService.CheckIn streak() { return social.status(); }
    @GetMapping("/api/metrics/uv/today") public java.util.Map<String, Long> uv() { return java.util.Map.of("uv", social.todayUv()); }
    @GetMapping("/api/articles/{id}/views/daily")
    public List<ViewStatsRepository.DailyViews> dailyViews(@PathVariable @Positive long id,
            @RequestParam(defaultValue = "30") @Min(1) @Max(90) int days) { return views.recent(id, days); }
}
