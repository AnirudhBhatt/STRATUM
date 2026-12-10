package com.stratum.analytics;

import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Evaluates the alert rules on a fixed delay. One instance evaluates at a time (a session-level PostgreSQL advisory
 * lock taken for the run), so two instances never raise the same alert twice.
 */
@Component
class AlertEngine {

    private static final Logger log = LoggerFactory.getLogger(AlertEngine.class);
    private static final long LOCK_KEY = 0x5354_524154_414CL;   // "STRATAL"

    private final AlertRules rules;
    private final Alerts alerts;
    private final JdbcTemplate jdbc;
    private final TransactionTemplate tx;
    private final AlertProperties props;

    AlertEngine(AlertRules rules, Alerts alerts, JdbcTemplate jdbc, TransactionTemplate tx, AlertProperties props) {
        this.props = props;
        this.rules = rules;
        this.alerts = alerts;
        this.jdbc = jdbc;
        this.tx = tx;
    }

    @Scheduled(fixedDelayString = "${stratum.alerts.evaluation-interval}", initialDelayString = "${stratum.alerts.evaluation-interval}")
    void scheduled() {
        if (!props.enabled()) {
            return;
        }
        try {
            Boolean leader = tx.execute(s -> jdbc.queryForObject("select pg_try_advisory_xact_lock(?)", Boolean.class, LOCK_KEY)
                    ? Boolean.TRUE : Boolean.FALSE);
            if (Boolean.TRUE.equals(leader)) {
                evaluate();
            }
        } catch (RuntimeException e) {
            log.error("Alert evaluation failed", e);
        }
    }

    /** One evaluation: raise or refresh what is detected, resolve what no longer is. Returns the number raised. */
    int evaluate() {
        Set<String> detected = new HashSet<>();
        int raised = 0;
        for (AlertRules.Detection d : rules.evaluate()) {
            detected.add(d.fingerprint());
            if (alerts.raiseOrRefresh(d)) {
                raised++;
                log.warn("Alert raised: {} [{}] {}", d.severity(), d.ruleCode(), d.title());
            }
        }
        for (Map.Entry<String, UUID> active : alerts.activeFingerprints().entrySet()) {
            if (!detected.contains(active.getKey())) {
                alerts.autoResolve(active.getValue());
                log.info("Alert resolved, condition cleared: {}", active.getKey());
            }
        }
        return raised;
    }
}
