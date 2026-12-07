package ru.itmo.vkr.channels;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import ru.itmo.vkr.channels.model.ChannelModel;
import ru.itmo.vkr.channels.model.QueueBinding;

import java.io.IOException;
import java.net.URISyntaxException;
import java.nio.file.Path;
import java.util.Objects;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;

/**
 * A fanout exchange routes every message to every bound queue, whatever the routing and binding keys
 * (fixture {@code fixtures/fanout}): declared by {@code new FanoutExchange}, {@code
 * ExchangeBuilder.fanoutExchange} or {@code @Exchange(type = FANOUT)}, in this or another service.
 */
class FanoutExtractorTest {

    static ChannelModel model;

    @BeforeAll
    static void extract() throws IOException, URISyntaxException {
        Path root = Path.of(Objects.requireNonNull(
                FanoutExtractorTest.class.getResource("/fixtures/fanout")).toURI());
        model = new ChannelExtractor(root, null).extract();
    }

    @Test
    void bindingsToAFanoutExchangeMatchEveryKey() {
        assertThat(model.bindings())
                .extracting(QueueBinding::queue, QueueBinding::exchange, QueueBinding::routingKey)
                .containsExactlyInAnyOrder(
                        tuple("audit.q", "order.events", "#"),
                        tuple("direct.q", "order.direct", ""),
                        tuple("mail.q", "mail.events", "#"),
                        tuple("notify.q", "order.notify", "#"));
    }

    @Test
    void messagesReachTheQueuesOfTheFanoutExchange() {
        assertThat(model.channels())
                .extracting(c -> c.attributes().get("queue"), c -> c.attributes().get("routingKey"))
                .containsExactlyInAnyOrder(
                        tuple("audit.q", ""),
                        tuple("notify.q", "user.created"),
                        tuple("mail.q", "anything"));
    }
}
