package com.stratum.event;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

/** {@code @KafkaListener} needs compile-time topic names; they must never drift from the catalogue. */
class EventTypeTest {

    @Test
    void listenerTopicConstantsMatchTheCatalogue() {
        assertThat(EventType.Topics.TRANSACTION_CREATED).isEqualTo(EventType.TRANSACTION_CREATED.topic());
        assertThat(EventType.Topics.TRANSACTION_COMPLETED).isEqualTo(EventType.TRANSACTION_COMPLETED.topic());
        assertThat(EventType.Topics.TRANSACTION_FAILED).isEqualTo(EventType.TRANSACTION_FAILED.topic());
        assertThat(EventType.Topics.TRANSACTION_COMPENSATED).isEqualTo(EventType.TRANSACTION_COMPENSATED.topic());
    }

    @Test
    void topicNamesCarryTheSchemaVersion() {
        for (EventType type : EventType.values()) {
            assertThat(type.topic()).isEqualTo("stratum." + type.eventName() + ".v" + type.version());
        }
    }
}
