package dev.learning.blog.web;

import dev.learning.blog.article.*;
import dev.learning.blog.auth.CurrentUser;
import dev.learning.blog.feed.FeedOutbox;
import dev.learning.blog.social.SocialRedisService;
import dev.learning.blog.social.ViewEventStream;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import java.net.URI;
import org.springframework.http.ResponseEntity;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/articles")
public class ArticleController {
    private final ArticleService service;
    private final PopularityService popularity;
    private final ObjectProvider<SocialRedisService> social;
    private final ObjectProvider<ViewEventStream> viewEvents;
    private final ObjectProvider<FeedOutbox> feedOutbox;
    public ArticleController(ArticleService service, PopularityService popularity, ObjectProvider<SocialRedisService> social,
                             ObjectProvider<ViewEventStream> viewEvents, ObjectProvider<FeedOutbox> feedOutbox) {
        this.service = service; this.popularity = popularity; this.social = social; this.viewEvents = viewEvents;
        this.feedOutbox = feedOutbox;
    }
    @PostMapping
    public ResponseEntity<Article> publish(@Valid @RequestBody ArticleInput input) {
        var owner = CurrentUser.require();
        Article article = service.publish(input, owner);
        if (feedOutbox.getIfAvailable() == null) {
            social.ifAvailable(value -> value.publishToFeed(article.id(), owner.id()));
        }
        return ResponseEntity.created(URI.create("/api/articles/" + article.id())).body(article);
    }
    @GetMapping("/{id}")
    public ResponseEntity<Article> detail(@PathVariable @Positive long id) {
        var detail = service.detail(id);
        viewEvents.ifAvailable(events -> events.publish(id, CurrentUser.get().map(user -> user.id()).orElse(0L)));
        return ResponseEntity.ok().header("X-Cache", detail.cache()).body(detail.article());
    }
    @GetMapping
    public ArticleService.Page list(@RequestParam(defaultValue = "0") @Min(0) @Max(100000) int page,
                                    @RequestParam(defaultValue = "10") @Min(1) @Max(50) int size) { return service.list(page, size); }
    @GetMapping("/hot")
    public PopularityService.HotResponse hot(@RequestParam(defaultValue = "10") @Min(1) @Max(50) int limit) { return popularity.top(limit); }
    public record UpdateInput(@NotBlank @Size(max = 200) String title,
                              @NotBlank @Size(max = 12000) String content,
                              @NotBlank @Size(max = 60) String author,
                              @NotNull @Min(0) Long version) {}
    @PutMapping("/{id}")
    public Article update(@PathVariable @Positive long id, @Valid @RequestBody UpdateInput input) {
        return service.update(id, input.version(), new ArticleInput(input.title(), input.content(), input.author()), CurrentUser.require());
    }
    @DeleteMapping("/{id}")
    public ResponseEntity<Void> delete(@PathVariable @Positive long id) { service.delete(id, CurrentUser.require()); return ResponseEntity.noContent().build(); }
}
