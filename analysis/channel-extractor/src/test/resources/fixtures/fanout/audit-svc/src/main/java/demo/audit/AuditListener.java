package demo.audit;

import org.springframework.amqp.core.*;

@SpringBootApplication
public class AuditListener {

    // the exchange is declared fanout by orders-svc
    @Bean
    Binding auditBinding() {
        return new Binding("audit.q", Binding.DestinationType.QUEUE, "order.events", "", null);
    }

    // the binding key of a direct exchange still has to match
    @Bean
    Binding directBinding() {
        return new Binding("direct.q", Binding.DestinationType.QUEUE, "order.direct", "", null);
    }

    @RabbitListener(queues = "audit.q")
    public void onAudit(OrderCreated event) { }

    @RabbitListener(queues = "direct.q")
    public void onDirect(OrderCreated event) { }

    @RabbitListener(bindings = @QueueBinding(value = @Queue("mail.q"),
            exchange = @Exchange(name = "mail.events", type = ExchangeTypes.FANOUT), key = "ignored"))
    public void onMail(OrderCreated event) { }

    @RabbitListener(bindings = @QueueBinding(value = @Queue("notify.q"), exchange = @Exchange("order.notify"),
            key = "order.*"))
    public void onNotify(OrderCreated event) { }

    public void mail(org.springframework.amqp.rabbit.core.RabbitTemplate rabbitTemplate, OrderCreated event) {
        rabbitTemplate.convertAndSend("mail.events", "anything", event);
    }
}
