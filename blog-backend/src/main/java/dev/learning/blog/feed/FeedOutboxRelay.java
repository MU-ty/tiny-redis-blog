package dev.learning.blog.feed;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.concurrent.TimeUnit;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.amqp.core.MessageDeliveryMode;
import org.springframework.amqp.rabbit.connection.CorrelationData;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

public class FeedOutboxRelay {
    private static final Logger log = LoggerFactory.getLogger(FeedOutboxRelay.class);
    private final FeedOutbox outbox;
    private final RabbitTemplate rabbit;
    private final ObjectMapper json;
    private final TransactionTemplate transaction;

    public FeedOutboxRelay(FeedOutbox outbox, RabbitTemplate rabbit, ObjectMapper json,
                           PlatformTransactionManager transactions) {
        this.outbox = outbox;
        this.rabbit = rabbit;
        this.json = json;
        this.transaction = new TransactionTemplate(transactions);
    }

    @Scheduled(fixedDelayString = "${blog.feed.rabbitmq.poll-delay-ms:500}")
    public void relay() {
        for (int index = 0; index < 20; index++) {
            if (!Boolean.TRUE.equals(transaction.execute(status -> relayOne()))) {
                return;
            }
        }
    }

    private boolean relayOne() {
        var event = outbox.lockNext(System.currentTimeMillis());
        if (event == null) {
            return false;
        }

        try {
            var correlation = new CorrelationData();
            rabbit.convertAndSend(RabbitFeedConfiguration.EXCHANGE, RabbitFeedConfiguration.ROUTING_KEY,
                    json.writeValueAsString(event), message -> {
                        message.getMessageProperties().setDeliveryMode(MessageDeliveryMode.PERSISTENT);
                        message.getMessageProperties().setMessageId(Long.toString(event.articleId()));
                        return message;
                    }, correlation);
            var confirm = correlation.getFuture().get(2, TimeUnit.SECONDS);
            if (!confirm.isAck() || correlation.getReturned() != null) {
                throw new IllegalStateException("RabbitMQ did not confirm a routed message: " + confirm.getReason());
            }
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            return false;
        } catch (Exception failure) {
            outbox.defer(event.articleId(), System.currentTimeMillis() + 5_000);
            log.warn("Feed event for article {} will be retried: {}", event.articleId(), failure.toString());
            return false;
        }

        outbox.markSent(event.articleId());
        return true;
    }
}
