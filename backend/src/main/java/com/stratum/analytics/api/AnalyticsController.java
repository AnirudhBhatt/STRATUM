package com.stratum.analytics.api;

import java.time.Duration;
import java.util.List;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import com.stratum.analytics.AnalyticsQueries;
import com.stratum.common.error.ErrorCode;
import com.stratum.common.error.StratumException;
import com.stratum.common.web.TimeWindows;

@RestController
@RequestMapping("/api/v1/analytics")
@PreAuthorize("hasAuthority('ANALYTICS_READ')")
class AnalyticsController {

    /** A series may hold at most this many buckets, so a 7-day window cannot be asked for in 1-minute buckets. */
    private static final long MAX_BUCKETS = 500;

    private final AnalyticsQueries queries;
    private final ResultCache cache;

    AnalyticsController(AnalyticsQueries queries, @Value("${stratum.analytics.cache-ttl:10s}") Duration cacheTtl) {
        this.queries = queries;
        this.cache = new ResultCache(cacheTtl);
    }

    @GetMapping("/overview")
    AnalyticsQueries.Overview overview(@RequestParam(defaultValue = "24h") String window) {
        return queries.overview(TimeWindows.parse(window));
    }

    @GetMapping("/throughput")
    List<AnalyticsQueries.ThroughputPoint> throughput(@RequestParam(defaultValue = "24h") String window,
                                                      @RequestParam(defaultValue = "1h") String bucket) {
        Duration w = TimeWindows.parse(window);
        Duration b = bucket(w, bucket);
        return cache.get("throughput:" + w + ":" + b, () -> queries.throughput(w, b));
    }

    @GetMapping("/latency")
    AnalyticsQueries.Latency latency(@RequestParam(defaultValue = "24h") String window,
                                     @RequestParam(defaultValue = "1h") String bucket) {
        Duration w = TimeWindows.parse(window);
        Duration b = bucket(w, bucket);
        return cache.get("latency:" + w + ":" + b, () -> queries.latency(w, b));
    }

    @GetMapping("/failure-rates")
    AnalyticsQueries.FailureRates failureRates(@RequestParam(defaultValue = "24h") String window) {
        Duration w = TimeWindows.parse(window);
        return cache.get("failure-rates:" + w, () -> queries.failureRates(w));
    }

    @GetMapping("/recovery")
    AnalyticsQueries.Recovery recovery(@RequestParam(defaultValue = "24h") String window) {
        return queries.recovery(TimeWindows.parse(window));
    }

    private static Duration bucket(Duration window, String value) {
        Duration bucket = TimeWindows.parse(value, "bucket");
        if (bucket.compareTo(window) > 0 || window.toSeconds() / bucket.toSeconds() > MAX_BUCKETS) {
            throw new StratumException(ErrorCode.INVALID_REQUEST,
                    "bucket must be no longer than the window, and the window at most " + MAX_BUCKETS + " buckets");
        }
        return bucket;
    }
}
