package com.stratum.analytics;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.stratum.audit.AuditRecorder;
import com.stratum.common.error.ErrorCode;
import com.stratum.common.error.StratumException;
import com.stratum.common.id.Ids;
import com.stratum.common.web.PageResponse;

/** Alert storage, the engine's raise / refresh / auto-resolve operations, and the operator status workflow. */
@Service
public class Alerts {

    public enum Status { OPEN, ACKNOWLEDGED, INVESTIGATING, RESOLVED }

    /** Allowed operator transitions; RESOLVED is terminal. */
    private static final Map<Status, Set<Status>> TRANSITIONS = Map.of(
            Status.OPEN, Set.of(Status.ACKNOWLEDGED, Status.INVESTIGATING, Status.RESOLVED),
            Status.ACKNOWLEDGED, Set.of(Status.INVESTIGATING, Status.RESOLVED),
            Status.INVESTIGATING, Set.of(Status.RESOLVED),
            Status.RESOLVED, Set.of());

    public record Alert(UUID id, String ruleCode, String severity, String category, String title, String description,
                        String investigation, String serviceCode, UUID transactionId, String transactionReference,
                        String status, JsonNode evidence, Instant firstSeenAt, Instant lastSeenAt, int occurrences,
                        Instant resolvedAt, UUID assigneeId, String assigneeName, long version) {
    }

    public record HistoryEntry(Instant at, String fromStatus, String toStatus, String note, UUID actorId, String actorName) {
    }

    public record Detail(Alert alert, List<HistoryEntry> history, List<Status> allowedTransitions) {
    }

    public record Filter(Set<String> status, String severity, String category, String serviceCode) {
    }

    private final JdbcTemplate jdbc;
    private final ObjectMapper json;
    private final Clock clock;
    private final AuditRecorder audit;

    Alerts(JdbcTemplate jdbc, ObjectMapper json, Clock clock, AuditRecorder audit) {
        this.jdbc = jdbc;
        this.json = json;
        this.clock = clock;
        this.audit = audit;
    }

    // ------------------------------------------------------------------ engine side

    /** Raises a new alert, or refreshes the active one with the same fingerprint. Returns true if it raised one. */
    @Transactional
    boolean raiseOrRefresh(AlertRules.Detection d) {
        Instant now = clock.instant();
        String evidence = write(d.evidence());
        int updated = jdbc.update("""
                        update alerts set last_seen_at = ?, occurrences = occurrences + 1, description = ?, title = ?,
                                          evidence = ?::jsonb, version = version + 1
                        where fingerprint = ? and status <> 'RESOLVED'""",
                Timestamp.from(now), d.description(), d.title(), evidence, d.fingerprint());
        if (updated > 0) {
            return false;
        }
        UUID id = Ids.uuidV7();
        try {
            jdbc.update("""
                            insert into alerts (id, rule_code, fingerprint, severity, category, title, description, investigation,
                                                service_id, transaction_id, status, evidence, first_seen_at, last_seen_at)
                            values (?, ?, ?, ?, ?, ?, ?, ?, (select id from service_registry where code = ?), ?, 'OPEN', ?::jsonb, ?, ?)""",
                    id, d.ruleCode(), d.fingerprint(), d.severity().name(), d.category().name(), d.title(), d.description(),
                    d.investigation(), d.serviceCode(), d.transactionId(), evidence, Timestamp.from(now), Timestamp.from(now));
        } catch (DuplicateKeyException raced) {
            return false;   // another instance raised it a moment ago
        }
        history(id, null, Status.OPEN, "Raised by rule " + d.ruleCode(), null, now);
        return true;
    }

    /** Fingerprints of alerts that are not resolved. */
    Map<String, UUID> activeFingerprints() {
        Map<String, UUID> active = new HashMap<>();
        jdbc.query("select fingerprint, id from alerts where status <> 'RESOLVED'",
                rs -> {
                    active.put(rs.getString(1), UUID.fromString(rs.getString(2)));
                });
        return active;
    }

    /** The condition is no longer detected: resolve the alert, recording that the system did it. */
    @Transactional
    void autoResolve(UUID id) {
        Instant now = clock.instant();
        String from = jdbc.query("select status from alerts where id = ? and status <> 'RESOLVED' for update",
                rs -> rs.next() ? rs.getString(1) : null, id);
        if (from == null) {
            return;
        }
        jdbc.update("update alerts set status = 'RESOLVED', resolved_at = ?, version = version + 1 where id = ?",
                Timestamp.from(now), id);
        history(id, Status.valueOf(from), Status.RESOLVED, "Condition no longer detected", null, now);
    }

    // ------------------------------------------------------------------ API side

    @Transactional(readOnly = true)
    public PageResponse<Alert> search(Filter f, int page, int size) {
        StringBuilder where = new StringBuilder(" where 1 = 1");
        List<Object> args = new ArrayList<>();
        if (f.status() != null && !f.status().isEmpty()) {
            where.append(" and a.status in (").append(String.join(",", f.status().stream().map(s -> "?").toList())).append(")");
            args.addAll(f.status());
        }
        if (f.severity() != null) {
            where.append(" and a.severity = ?");
            args.add(f.severity());
        }
        if (f.category() != null) {
            where.append(" and a.category = ?");
            args.add(f.category());
        }
        if (f.serviceCode() != null) {
            where.append(" and s.code = ?");
            args.add(f.serviceCode());
        }
        Long total = jdbc.queryForObject("select count(*) from alerts a left join service_registry s on s.id = a.service_id"
                + where, Long.class, args.toArray());
        List<Object> pageArgs = new ArrayList<>(args);
        pageArgs.add(size);
        pageArgs.add((long) page * size);
        List<Alert> items = jdbc.query(SELECT + where + "\n" + """
                         order by case a.status when 'RESOLVED' then 1 else 0 end,
                                  case a.severity when 'CRITICAL' then 0 when 'HIGH' then 1 when 'MEDIUM' then 2 else 3 end,
                                  a.last_seen_at desc
                         limit ? offset ?""", (rs, i) -> map(rs), pageArgs.toArray());
        long totalItems = total == null ? 0 : total;
        return new PageResponse<>(items, new PageResponse.PageMetadata(page, size, totalItems,
                (int) Math.ceil(totalItems / (double) size)));
    }

    @Transactional(readOnly = true)
    public Detail detail(UUID id) {
        Alert alert = jdbc.query(SELECT + " where a.id = ?", rs -> rs.next() ? map(rs) : null, id);
        if (alert == null) {
            throw new StratumException(ErrorCode.RESOURCE_NOT_FOUND, "No alert " + id);
        }
        List<HistoryEntry> history = jdbc.query("""
                        select e.created_at, e.from_status, e.to_status, e.note, e.actor_id, u.display_name
                        from alert_events e left join users u on u.id = e.actor_id
                        where e.alert_id = ? order by e.created_at, e.id""",
                (rs, i) -> new HistoryEntry(rs.getTimestamp(1).toInstant(), rs.getString(2), rs.getString(3), rs.getString(4),
                        rs.getString(5) == null ? null : UUID.fromString(rs.getString(5)), rs.getString(6)), id);
        return new Detail(alert, history, List.copyOf(TRANSITIONS.get(Status.valueOf(alert.status())).stream().sorted().toList()));
    }

    @Transactional
    public Detail changeStatus(UUID id, Status target, String note, UUID actorId, Long expectedVersion) {
        Instant now = clock.instant();
        var current = jdbc.query("select status, version from alerts where id = ? for update",
                rs -> rs.next() ? Map.entry(rs.getString(1), rs.getLong(2)) : null, id);
        if (current == null) {
            throw new StratumException(ErrorCode.RESOURCE_NOT_FOUND, "No alert " + id);
        }
        if (expectedVersion != null && expectedVersion != current.getValue()) {
            throw new StratumException(ErrorCode.CONCURRENT_MODIFICATION,
                    "The alert was changed by someone else. Reload and try again.");
        }
        Status from = Status.valueOf(current.getKey());
        if (!TRANSITIONS.get(from).contains(target)) {
            throw new StratumException(ErrorCode.ILLEGAL_STATE_TRANSITION, "An alert cannot go from " + from + " to " + target);
        }
        jdbc.update("""
                        update alerts set status = ?, resolved_at = ?, version = version + 1,
                                          assignee_id = case when ? in ('ACKNOWLEDGED', 'INVESTIGATING') then ? else assignee_id end
                        where id = ?""",
                target.name(), target == Status.RESOLVED ? Timestamp.from(now) : null, target.name(), actorId, id);
        history(id, from, target, note, actorId, now);
        audit.record(actorId, "ALERT_STATUS_CHANGED", "ALERT", id.toString(),
                Map.of("from", from.name(), "to", target.name(), "note", note == null ? "" : note));
        return detail(id);
    }

    private void history(UUID alertId, Status from, Status to, String note, UUID actorId, Instant at) {
        jdbc.update("insert into alert_events (id, alert_id, from_status, to_status, note, actor_id, created_at) values (?, ?, ?, ?, ?, ?, ?)",
                Ids.uuidV7(), alertId, from == null ? null : from.name(), to.name(), note, actorId, Timestamp.from(at));
    }

    private static final String SELECT = """
            select a.id, a.rule_code, a.severity, a.category, a.title, a.description, a.investigation, s.code,
                   a.transaction_id, t.reference, a.status, a.evidence::text, a.first_seen_at, a.last_seen_at, a.occurrences,
                   a.resolved_at, a.assignee_id, u.display_name, a.version
            from alerts a
            left join service_registry s on s.id = a.service_id
            left join transactions t on t.id = a.transaction_id
            left join users u on u.id = a.assignee_id""";

    private Alert map(ResultSet rs) throws SQLException {
        return new Alert(UUID.fromString(rs.getString(1)), rs.getString(2), rs.getString(3), rs.getString(4), rs.getString(5),
                rs.getString(6), rs.getString(7), rs.getString(8),
                rs.getString(9) == null ? null : UUID.fromString(rs.getString(9)), rs.getString(10), rs.getString(11),
                read(rs.getString(12)), rs.getTimestamp(13).toInstant(), rs.getTimestamp(14).toInstant(), rs.getInt(15),
                rs.getTimestamp(16) == null ? null : rs.getTimestamp(16).toInstant(),
                rs.getString(17) == null ? null : UUID.fromString(rs.getString(17)), rs.getString(18), rs.getLong(19));
    }

    private String write(Map<String, Object> value) {
        try {
            return json.writeValueAsString(value);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException(e);
        }
    }

    private JsonNode read(String value) {
        try {
            return json.readTree(value);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException(e);
        }
    }
}
