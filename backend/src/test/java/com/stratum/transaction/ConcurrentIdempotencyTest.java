package com.stratum.transaction;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.stream.Collectors;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.stratum.support.IntegrationTest;
import com.stratum.support.TestUsers;

/**
 * Fifty identical requests released at the same instant. The database unique constraint must let exactly one
 * create a transaction; every other request must receive that same transaction, never an error or a second row.
 */
@IntegrationTest
class ConcurrentIdempotencyTest {

    private static final int REQUESTS = 50;

    @Autowired MockMvc mvc;
    @Autowired TestUsers users;
    @Autowired JdbcTemplate jdbc;
    @Autowired ObjectMapper json;

    @Test
    void concurrentDuplicatesCreateExactlyOneTransaction() throws Exception {
        var ops = users.signIn(mvc, "OPERATIONS_ENGINEER");
        String key = TransactionApiTest.newKey();
        long transactionsBefore = jdbc.queryForObject("select count(*) from transactions", Long.class);

        record Result(int status, String id) {
        }
        CountDownLatch start = new CountDownLatch(1);
        List<Future<Result>> futures = new ArrayList<>();
        try (ExecutorService pool = Executors.newFixedThreadPool(REQUESTS)) {
            for (int i = 0; i < REQUESTS; i++) {
                Callable<Result> call = () -> {
                    start.await();
                    var response = mvc.perform(post("/api/v1/transactions")
                                    .header("Authorization", ops.bearer())
                                    .header("Idempotency-Key", key)
                                    .contentType(MediaType.APPLICATION_JSON)
                                    .content(TransactionApiTest.VALID_ORDER))
                            .andReturn().getResponse();
                    return new Result(response.getStatus(), json.readTree(response.getContentAsString()).path("id").asText());
                };
                futures.add(pool.submit(call));
            }
            start.countDown();
            List<Result> results = new ArrayList<>();
            for (Future<Result> f : futures) {
                results.add(f.get());
            }

            Map<Integer, Long> byStatus = results.stream().collect(Collectors.groupingBy(Result::status, Collectors.counting()));
            assertThat(byStatus).containsEntry(202, 1L).containsEntry(200, (long) REQUESTS - 1).hasSize(2);
            assertThat(results).extracting(Result::id).containsOnly(results.getFirst().id());
        }

        assertThat(jdbc.queryForObject("select count(*) from transactions", Long.class)).isEqualTo(transactionsBefore + 1);
        assertThat(jdbc.queryForObject("select count(*) from idempotency_records where idempotency_key = ?", Long.class, key))
                .isEqualTo(1);
        assertThat(jdbc.queryForObject(
                "select count(*) from outbox_events o join idempotency_records i on o.aggregate_id = i.transaction_id where i.idempotency_key = ?",
                Long.class, key)).as("losers' outbox rows were rolled back").isEqualTo(1);
    }
}
