package com.martin.aleksandrov.configuration_management_service.service;

import com.martin.aleksandrov.configuration_management_service.model.ConfigurationEvent;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.retry.annotation.Backoff;
import org.springframework.retry.annotation.Recover;
import org.springframework.retry.annotation.Retryable;
import org.springframework.stereotype.Component;
import java.util.concurrent.ExecutionException;

@Component
public class ConfigurationPublisher {

    private static final Logger logger = LoggerFactory.getLogger(ConfigurationPublisher.class);

    private final KafkaTemplate<String, ConfigurationEvent> kafkaTemplate;
    private final String topic;

    public ConfigurationPublisher(
            KafkaTemplate<String, ConfigurationEvent> kafkaTemplate,
            @Value("${app.kafka.topic}") String topic
    ) {
        this.kafkaTemplate = kafkaTemplate;
        this.topic = topic;
    }

    @Retryable(
            retryFor = Exception.class,
            maxAttempts = 3,
            backoff = @Backoff(delay = 500, multiplier = 2)
    )
    public void publish(ConfigurationEvent event) {
        try {
            kafkaTemplate.send(topic, event.getConfigKey(), event).get();
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new RuntimeException(ex);
        } catch (ExecutionException ex) {
            throw new RuntimeException(ex.getCause());
        }
    }

    @Recover
    public void recover(Exception ex, ConfigurationEvent event) {
        logger.error("Failed to publish configuration event after retries: {}", event, ex);
    }
}
