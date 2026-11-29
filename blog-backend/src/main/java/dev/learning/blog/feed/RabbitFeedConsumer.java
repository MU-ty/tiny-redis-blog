package dev.learning.blog.feed;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import dev.learning.blog.social.SocialRedisService;
import org.springframework.amqp.rabbit.annotation.RabbitListener;

public class RabbitFeedConsumer {
    private final ObjectMapper json;
    private final SocialRedisService social;

    public RabbitFeedConsumer(ObjectMapper json, SocialRedisService social) {
        this.json = json;
        this.social = social;
    }

    @RabbitListener(queues = RabbitFeedConfiguration.QUEUE)
    public void distribute(String body) throws JsonProcessingException {
        var event = json.readValue(body, FeedPublished.class);
        social.publishToFeed(event.articleId(), event.authorId(), event.publishedAtMillis());
    }
}
