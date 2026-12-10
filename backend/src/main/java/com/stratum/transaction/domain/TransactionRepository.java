package com.stratum.transaction.domain;

import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.JpaSpecificationExecutor;
import org.springframework.data.jpa.repository.Query;

public interface TransactionRepository extends JpaRepository<Transaction, UUID>, JpaSpecificationExecutor<Transaction> {

    @EntityGraph(attributePaths = "steps")
    @Query("select t from Transaction t where t.id = :id")
    Optional<Transaction> findWithSteps(UUID id);

    /** Step counts for one page of results in a single grouped query (avoids N+1 on the explorer). */
    @Query("select s.transaction.id as transactionId, count(s) as total from TransactionStep s "
            + "where s.transaction.id in :ids group by s.transaction.id")
    List<StepCount> countSteps(Collection<UUID> ids);

    interface StepCount {
        UUID getTransactionId();

        long getTotal();
    }
}
