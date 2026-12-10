package com.stratum.orchestration;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;

/** Threads that continue Sagas after a recovery. Kept separate from the Kafka listeners and the web threads. */
@Configuration
class RecoveryExecutorConfig {

    @Bean
    ThreadPoolTaskExecutor recoveryExecutor(@Value("${stratum.recovery.executor-threads}") int threads) {
        var executor = new ThreadPoolTaskExecutor();
        executor.setThreadNamePrefix("recovery-");
        executor.setCorePoolSize(threads);
        executor.setMaxPoolSize(threads);
        // A queued recovery whose worker never runs is caught by stall detection, which closes the attempt.
        executor.setQueueCapacity(1_000);
        executor.setWaitForTasksToCompleteOnShutdown(true);
        executor.setAwaitTerminationSeconds(30);
        executor.initialize();
        return executor;
    }
}
