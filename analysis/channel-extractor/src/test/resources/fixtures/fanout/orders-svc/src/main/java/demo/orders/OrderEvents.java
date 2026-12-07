package demo.orders;

import org.springframework.amqp.core.*;
import org.springframework.amqp.rabbit.core.RabbitTemplate;

@SpringBootApplication
public class OrderEvents {
    static final String EVENTS = "order.events";
    private final RabbitTemplate rabbitTemplate;

    @Bean
    FanoutExchange events() {
        return new FanoutExchange(EVENTS);
    }

    @Bean
    Exchange notifications() {
        return ExchangeBuilder.fanoutExchange("order.notify").build();
    }

    @Bean
    DirectExchange direct() {
        return new DirectExchange("order.direct");
    }

    public void created(OrderCreated event) {
        rabbitTemplate.convertAndSend(EVENTS, "", event);
    }

    public void notifyUser(OrderCreated event) {
        rabbitTemplate.convertAndSend("order.notify", "user.created", event);
    }

    public void direct(OrderCreated event) {
        rabbitTemplate.convertAndSend("order.direct", "other", event);
    }
}
