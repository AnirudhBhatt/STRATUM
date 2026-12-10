package com.stratum.orchestration;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;

import org.junit.jupiter.api.Test;

import com.stratum.reliability.RetryPolicy;

class RetryPolicyTest {

    @Test
    void backoffGrowsExponentiallyAndIsCapped() {
        var policy = new RetryPolicy("PAYMENT", 5, Duration.ofMillis(200), 2.0, Duration.ofMillis(1000), Duration.ofSeconds(2));

        assertThat(policy.backoffBeforeRetry(1)).isEqualTo(Duration.ofMillis(200));
        assertThat(policy.backoffBeforeRetry(2)).isEqualTo(Duration.ofMillis(400));
        assertThat(policy.backoffBeforeRetry(3)).isEqualTo(Duration.ofMillis(800));
        assertThat(policy.backoffBeforeRetry(4)).isEqualTo(Duration.ofMillis(1000));
        assertThat(policy.backoffBeforeRetry(10)).isEqualTo(Duration.ofMillis(1000));
    }
}
