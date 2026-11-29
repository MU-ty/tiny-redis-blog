package dev.learning.blog.feed;

import com.fasterxml.jackson.databind.ObjectMapper;
import dev.learning.blog.article.Article;
import java.time.LocalDateTime;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.core.MessagePostProcessor;
import org.springframework.amqp.core.MessageProperties;
import org.springframework.amqp.core.ReturnedMessage;
import org.springframework.amqp.rabbit.connection.CorrelationData;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;
import org.springframework.transaction.support.TransactionTemplate;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;

class FeedOutboxRelayTest {
    private JdbcTemplate jdbc;
    private FeedOutbox outbox;
    private RabbitTemplate rabbit;
    private TransactionTemplate transaction;
    private FeedOutboxRelay relay;

    @BeforeEach
    void setUp() {
        var dataSource = new DriverManagerDataSource(
                "jdbc:h2:mem:" + UUID.randomUUID() + ";MODE=MySQL;DB_CLOSE_DELAY=-1", "sa", "");
        new ResourceDatabasePopulator(new ClassPathResource("db/migration/V5__create_feed_outbox.sql"))
                .execute(dataSource);
        jdbc = new JdbcTemplate(dataSource);
        outbox = new FeedOutbox(jdbc);
        rabbit = mock(RabbitTemplate.class);
        var manager = new DataSourceTransactionManager(dataSource);
        transaction = new TransactionTemplate(manager);
        relay = new FeedOutboxRelay(outbox, rabbit, new ObjectMapper(), manager);
    }

    @Test
    void outboxEntryParticipatesInArticleTransaction() {
        transaction.executeWithoutResult(status -> {
            outbox.enqueue(article());
            status.setRollbackOnly();
        });
        assertThat(pending()).isZero();
    }

    @Test
    void routedAckRemovesPendingEvent() {
        outbox.enqueue(article());
        simulateBroker(true, false);
        relay.relay();
        assertThat(pending()).isZero();
    }

    @Test
    void returnedMessageRemainsPendingEvenWithAck() {
        outbox.enqueue(article());
        simulateBroker(true, true);
        relay.relay();
        assertThat(pending()).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT next_attempt_at_ms FROM feed_outbox", Long.class))
                .isGreaterThan(System.currentTimeMillis());
    }

    private void simulateBroker(boolean ack, boolean returned) {
        doAnswer(invocation -> {
            CorrelationData correlation = invocation.getArgument(4);
            if (returned) {
                correlation.setReturned(new ReturnedMessage(new Message(new byte[0], new MessageProperties()),
                        312, "NO_ROUTE", RabbitFeedConfiguration.EXCHANGE, RabbitFeedConfiguration.ROUTING_KEY));
            }
            correlation.getFuture().complete(new CorrelationData.Confirm(ack, null));
            return null;
        }).when(rabbit).convertAndSend(eq(RabbitFeedConfiguration.EXCHANGE), eq(RabbitFeedConfiguration.ROUTING_KEY),
                any(String.class), any(MessagePostProcessor.class), any(CorrelationData.class));
    }

    private static Article article() {
        LocalDateTime now = LocalDateTime.now();
        return new Article(7L, "Title", "Content", "Author", 3L, 0L, now, now);
    }

    private int pending() {
        return jdbc.queryForObject("SELECT COUNT(*) FROM feed_outbox", Integer.class);
    }
}
