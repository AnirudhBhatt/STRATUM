package com.stratum.event;

/** Event catalogue. The schema version is part of the topic name; additive changes keep the version. */
public enum EventType {

    TRANSACTION_CREATED("transaction.created", 1),
    TRANSACTION_VALIDATED("transaction.validated", 1),
    PAYMENT_AUTHORIZED("payment.authorized", 1),
    INVENTORY_RESERVED("inventory.reserved", 1),
    TRANSACTION_COMPLETED("transaction.completed", 1),
    TRANSACTION_FAILED("transaction.failed", 1),
    TRANSACTION_COMPENSATED("transaction.compensated", 1);

    private final String name;
    private final int version;

    EventType(String name, int version) {
        this.name = name;
        this.version = version;
    }

    public String eventName() {
        return name;
    }

    public int version() {
        return version;
    }

    public String topic() {
        return "stratum." + name + ".v" + version;
    }

    /** Topic constants for {@code @KafkaListener}, which needs compile-time values. */
    public static final class Topics {
        public static final String TRANSACTION_CREATED = "stratum.transaction.created.v1";
        public static final String TRANSACTION_COMPLETED = "stratum.transaction.completed.v1";
        public static final String TRANSACTION_FAILED = "stratum.transaction.failed.v1";
        public static final String TRANSACTION_COMPENSATED = "stratum.transaction.compensated.v1";

        private Topics() {
        }
    }
}
