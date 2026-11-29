package dev.learning.blog.feed;

import com.fasterxml.jackson.databind.ObjectMapper;
import dev.learning.blog.social.SocialRedisService;
import org.springframework.amqp.core.BindingBuilder;
import org.springframework.amqp.core.Declarables;
import org.springframework.amqp.core.DirectExchange;
import org.springframework.amqp.core.QueueBuilder;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;

@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(name = {"blog.features.social.enabled", "blog.feed.rabbitmq.enabled"}, havingValue = "true")
public class RabbitFeedConfiguration {
    static final String EXCHANGE = "blog.feed";
    static final String ROUTING_KEY = "article.published";
    static final String QUEUE = "blog.feed.article-published";
    static final String DEAD_LETTER_QUEUE = QUEUE + ".dlq";

    @Bean
    Declarables feedTopology() {
        var exchange = new DirectExchange(EXCHANGE);
        var queue = QueueBuilder.durable(QUEUE)
                .deadLetterExchange("")
                .deadLetterRoutingKey(DEAD_LETTER_QUEUE)
                .build();
        return new Declarables(exchange, queue, QueueBuilder.durable(DEAD_LETTER_QUEUE).build(),
                BindingBuilder.bind(queue).to(exchange).with(ROUTING_KEY));
    }

    @Bean
    FeedOutbox feedOutbox(JdbcTemplate jdbc) {
        return new FeedOutbox(jdbc);
    }

    @Bean
    FeedOutboxRelay feedOutboxRelay(FeedOutbox outbox, RabbitTemplate rabbit, ObjectMapper json,
                                  PlatformTransactionManager transactions) {
        return new FeedOutboxRelay(outbox, rabbit, json, transactions);
    }

    @Bean
    RabbitFeedConsumer rabbitFeedConsumer(ObjectMapper json, SocialRedisService social) {
        return new RabbitFeedConsumer(json, social);
    }
}
