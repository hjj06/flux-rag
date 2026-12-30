package com.fluxrag.queue;

import com.fluxrag.service.IngestTaskWorker;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.amqp.core.*;
import org.springframework.amqp.rabbit.annotation.RabbitListener;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Lazy;
import org.springframework.stereotype.Component;

/**
 * Enterprise RabbitMQ adapter with dead-letter exchange (DLX) topology.
 * Activated in `prod` profile (`fluxrag.queue.type=rabbitmq`).
 */
@Component
@ConditionalOnProperty(name = "fluxrag.queue.type", havingValue = "rabbitmq")
public class RabbitMqTaskQueue implements TaskQueue {

    private static final Logger log = LoggerFactory.getLogger(RabbitMqTaskQueue.class);

    public static final String EXCHANGE = "fluxrag.ingest.exchange";
    public static final String QUEUE = "fluxrag.ingest.queue";
    public static final String ROUTING_KEY = "fluxrag.ingest.task";
    public static final String DLX_EXCHANGE = "fluxrag.ingest.dlx";
    public static final String DLQ = "fluxrag.ingest.dlq";
    public static final String DLQ_ROUTING_KEY = "fluxrag.ingest.dead";

    private final RabbitTemplate rabbitTemplate;
    private final IngestTaskWorker worker;

    public RabbitMqTaskQueue(RabbitTemplate rabbitTemplate, @Lazy IngestTaskWorker worker) {
        this.rabbitTemplate = rabbitTemplate;
        this.worker = worker;
    }

    @Bean
    public DirectExchange ingestExchange() {
        return new DirectExchange(EXCHANGE, true, false);
    }

    @Bean
    public DirectExchange ingestDeadLetterExchange() {
        return new DirectExchange(DLX_EXCHANGE, true, false);
    }

    @Bean
    public Queue ingestQueue() {
        return QueueBuilder.durable(QUEUE)
                .withArgument("x-dead-letter-exchange", DLX_EXCHANGE)
                .withArgument("x-dead-letter-routing-key", DLQ_ROUTING_KEY)
                .build();
    }

    @Bean
    public Queue ingestDeadLetterQueue() {
        return QueueBuilder.durable(DLQ).build();
    }

    @Bean
    public Binding ingestBinding(Queue ingestQueue, DirectExchange ingestExchange) {
        return BindingBuilder.bind(ingestQueue).to(ingestExchange).with(ROUTING_KEY);
    }

    @Bean
    public Binding dlqBinding(Queue ingestDeadLetterQueue, DirectExchange ingestDeadLetterExchange) {
        return BindingBuilder.bind(ingestDeadLetterQueue).to(ingestDeadLetterExchange).with(DLQ_ROUTING_KEY);
    }

    @Override
    public void enqueue(String taskId) {
        log.info("Publishing task {} to RabbitMQ exchange {}", taskId, EXCHANGE);
        rabbitTemplate.convertAndSend(EXCHANGE, ROUTING_KEY, taskId);
    }

    @RabbitListener(queues = QUEUE)
    public void onMessage(String taskId) {
        log.info("Received task {} from RabbitMQ queue {}", taskId, QUEUE);
        worker.processTask(taskId);
    }
}
