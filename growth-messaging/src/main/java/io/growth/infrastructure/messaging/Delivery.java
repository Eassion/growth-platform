package io.growth.infrastructure.messaging;

import io.growth.shared.event.Event;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.amqp.core.*;
import org.springframework.amqp.AmqpRejectAndDontRequeueException;
import org.springframework.amqp.rabbit.annotation.RabbitListener;
import org.springframework.amqp.rabbit.connection.CorrelationData;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.*;

import java.util.concurrent.CompletableFuture;

@Configuration
public class Delivery {
    @Bean
    @ConditionalOnProperty(name = "growth.external", havingValue = "false")
    Event.Publisher local(EventLog events) {
        return event -> {
            events.consume(event.user(), event);
            return CompletableFuture.completedFuture(true);
        };
    }

    @Configuration
    @ConditionalOnProperty(name = "growth.external", havingValue = "true")
    static class Broker {
        private final EventLog events;
        private final ObjectMapper mapper;
        private final String prefix;

        Broker(EventLog events, ObjectMapper mapper, @Value("${growth.namespace}") String name) {
            this.events = events;
            this.mapper = mapper;
            this.prefix = name + ".";
        }

        @Bean
        Declarables channels() {
            return new Declarables(
                    new Queue(prefix + "QUOTA"),
                    new Queue(prefix + "REBATE"),
                    new Queue(prefix + "AWARD"));
        }

        @Bean
        Event.Publisher publisher(RabbitTemplate template) {
            return event -> {
                var confirm = new CorrelationData();
                var message =
                        MessageBuilder.withBody(mapper.writeValueAsBytes(event))
                                .setMessageId(event.id())
                                .setDeliveryMode(MessageDeliveryMode.PERSISTENT)
                                .build();
                template.send("", prefix + event.kind(), message, confirm);
                return confirm.getFuture().thenApply(ack -> ack.isAck() && confirm.getReturned() == null);
            };
        }

        @RabbitListener(
                queues = {
                    "${growth.namespace}.QUOTA",
                    "${growth.namespace}.REBATE",
                    "${growth.namespace}.AWARD"
                })
        public void receive(Message message) throws Exception {
            try {
                Event event = mapper.readValue(message.getBody(), Event.class);
                events.consume(event.user(), event);
            } catch (Exception failure) {
                // Only the durable outbox controls retries. Avoid an unlimited broker requeue loop.
                throw new AmqpRejectAndDontRequeueException("Delivery failed: "
                        + message.getMessageProperties().getMessageId(), failure);
            }
        }
    }
}
