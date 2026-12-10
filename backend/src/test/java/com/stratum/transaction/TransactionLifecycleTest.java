package com.stratum.transaction;

import static com.stratum.transaction.domain.TransactionStatus.*;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.EnumSet;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Stream;

import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.MethodSource;

import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.stratum.transaction.domain.IllegalStateTransitionException;
import com.stratum.transaction.domain.StepStatus;
import com.stratum.transaction.domain.StepType;
import com.stratum.transaction.domain.Transaction;
import com.stratum.transaction.domain.TransactionStatus;
import com.stratum.transaction.domain.TransactionType;

class TransactionLifecycleTest {

    private static final Instant T0 = Instant.parse("2026-12-09T10:00:00Z");

    /** The documented state machine (docs/03-saga-and-consistency.md), restated independently of the enum. */
    static Stream<Arguments> allowedTransitions() {
        return Stream.of(
                Arguments.of(CREATED, Set.of(VALIDATING)),
                Arguments.of(VALIDATING, Set.of(PROCESSING, FAILED, PENDING_RECOVERY)),
                Arguments.of(PROCESSING, Set.of(COMPLETED, COMPENSATING, PENDING_RECOVERY)),
                Arguments.of(COMPENSATING, Set.of(COMPENSATED, PENDING_RECOVERY)),
                Arguments.of(PENDING_RECOVERY, Set.of(VALIDATING, PROCESSING, COMPENSATING)),
                Arguments.of(COMPLETED, Set.of()),
                Arguments.of(FAILED, Set.of()),
                Arguments.of(COMPENSATED, Set.of()));
    }

    @ParameterizedTest(name = "{0} → {1}")
    @MethodSource("allowedTransitions")
    void stateMachineMatchesSpecification(TransactionStatus from, Set<TransactionStatus> expected) {
        for (TransactionStatus target : TransactionStatus.values()) {
            assertThat(from.canTransitionTo(target))
                    .as("%s → %s", from, target)
                    .isEqualTo(expected.contains(target));
        }
    }

    @ParameterizedTest
    @EnumSource(value = TransactionStatus.class, names = {"COMPLETED", "FAILED", "COMPENSATED"})
    void terminalStatesAcceptNoTransition(TransactionStatus terminal) {
        assertThat(terminal.isTerminal()).isTrue();
        assertThat(terminal.allowedTargets()).isEmpty();
    }

    @Test
    void noStateCanReturnToCreated() {
        assertThat(EnumSet.allOf(TransactionStatus.class)).noneMatch(s -> s.canTransitionTo(CREATED));
    }

    @Nested
    class Aggregate {

        @Test
        void orderFulfilmentPlansFiveStepsInOrder() {
            Transaction tx = newTransaction(TransactionType.ORDER_FULFILLMENT);

            assertThat(tx.getStatus()).isEqualTo(CREATED);
            assertThat(tx.getSteps()).extracting(s -> s.getStepType()).containsExactly(
                    StepType.CUSTOMER_VALIDATION, StepType.ORDER_CREATION, StepType.PAYMENT_AUTHORIZATION,
                    StepType.INVENTORY_RESERVATION, StepType.NOTIFICATION);
            assertThat(tx.getSteps()).extracting(s -> (int) s.getSequence()).containsExactly(1, 2, 3, 4, 5);
            assertThat(tx.getSteps()).allMatch(s -> s.getStatus() == StepStatus.PENDING);
        }

        @Test
        void digitalOrderSkipsInventoryAndCannotCompensateIt() {
            Transaction tx = newTransaction(TransactionType.DIGITAL_ORDER);

            var inventory = tx.getSteps().stream()
                    .filter(s -> s.getStepType() == StepType.INVENTORY_RESERVATION).findFirst().orElseThrow();
            assertThat(inventory.getStatus()).isEqualTo(StepStatus.SKIPPED);
            assertThat(inventory.isCompensable()).isFalse();
        }

        @Test
        void happyPathSetsTimestampsConsistentlyWithStatus() {
            Transaction tx = newTransaction(TransactionType.ORDER_FULFILLMENT);

            tx.transitionTo(VALIDATING, T0.plusSeconds(1));
            assertThat(tx.getStartedAt()).isEqualTo(T0.plusSeconds(1));
            assertThat(tx.getHeartbeatAt()).isEqualTo(T0.plusSeconds(1));

            tx.transitionTo(PROCESSING, T0.plusSeconds(2));
            tx.transitionTo(COMPLETED, T0.plusSeconds(5));

            assertThat(tx.getCompletedAt()).isEqualTo(T0.plusSeconds(5));
            assertThat(tx.getHeartbeatAt()).as("terminal transactions carry no heartbeat").isNull();
            assertThat(tx.duration(T0.plusSeconds(100)).toMillis()).isEqualTo(4000);
        }

        @Test
        void illegalTransitionIsRejectedAndStateUnchanged() {
            Transaction tx = newTransaction(TransactionType.ORDER_FULFILLMENT);

            assertThatThrownBy(() -> tx.transitionTo(COMPLETED, T0))
                    .isInstanceOf(IllegalStateTransitionException.class)
                    .hasMessageContaining("CREATED").hasMessageContaining("COMPLETED");
            assertThat(tx.getStatus()).isEqualTo(CREATED);
            assertThat(tx.getStartedAt()).isNull();
        }

        @Test
        void finishedTransactionCannotBeRestarted() {
            Transaction tx = newTransaction(TransactionType.ORDER_FULFILLMENT);
            tx.transitionTo(VALIDATING, T0);
            tx.transitionTo(FAILED, T0.plusSeconds(1));

            assertThatThrownBy(() -> tx.transitionTo(PROCESSING, T0.plusSeconds(2)))
                    .isInstanceOf(IllegalStateTransitionException.class)
                    .hasMessageContaining("final");
        }

        private Transaction newTransaction(TransactionType type) {
            return Transaction.create(type, UUID.randomUUID(), new BigDecimal("10.00"), "USD", UUID.randomUUID(),
                    UUID.randomUUID(), null, JsonNodeFactory.instance.objectNode(), T0);
        }
    }
}
