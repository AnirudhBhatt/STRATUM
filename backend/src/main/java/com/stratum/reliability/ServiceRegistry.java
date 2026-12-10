package com.stratum.reliability;

import java.sql.Timestamp;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.stratum.audit.AuditRecorder;
import com.stratum.common.error.ErrorCode;
import com.stratum.common.error.ResourceNotFoundException;
import com.stratum.common.error.StratumException;

/**
 * The logical services and their fault profiles. Fault profiles are read on every service call, so each
 * instance keeps them for a short time ({@code stratum.resilience.fault-profile-cache}); a change made on one
 * instance reaches the others within that time.
 */
@Service
public class ServiceRegistry {

    public record ServiceInfo(short id, String code, String name, String description, boolean simulated,
                              FaultProfile faultProfile, JsonNode layout, Instant updatedAt) {
    }

    public record Dependency(String from, String to, String interaction) {
    }

    private record Cached(FaultProfile profile, Instant readAt) {
    }

    private final JdbcTemplate jdbc;
    private final ObjectMapper json;
    private final AuditRecorder audit;
    private final Clock clock;
    private final Duration cacheFor;
    private final Map<String, Cached> profiles = new ConcurrentHashMap<>();

    ServiceRegistry(JdbcTemplate jdbc, ObjectMapper json, AuditRecorder audit, Clock clock,
                    @Value("${stratum.resilience.fault-profile-cache}") Duration cacheFor) {
        this.jdbc = jdbc;
        this.json = json;
        this.audit = audit;
        this.clock = clock;
        this.cacheFor = cacheFor;
    }

    public List<ServiceInfo> list() {
        return jdbc.query(SELECT + " order by id", (rs, i) -> map(rs));
    }

    public Optional<ServiceInfo> find(String code) {
        return jdbc.query(SELECT + " where code = ?", (rs, i) -> map(rs), code).stream().findFirst();
    }

    public ServiceInfo require(String code) {
        return find(code).orElseThrow(() -> new ResourceNotFoundException("Service", code));
    }

    public List<Dependency> dependencies() {
        return jdbc.query("""
                select s.code, d.code, x.interaction from service_dependencies x
                join service_registry s on s.id = x.service_id
                join service_registry d on d.id = x.depends_on_id
                order by s.id, d.id""", (rs, i) -> new Dependency(rs.getString(1), rs.getString(2), rs.getString(3)));
    }

    /** The profile to apply to a call. Services that are not simulated always behave normally. */
    public FaultProfile faultProfile(String code) {
        Instant now = clock.instant();
        Cached cached = profiles.get(code);
        if (cached != null && cached.readAt().plus(cacheFor).isAfter(now)) {
            return cached.profile();
        }
        FaultProfile profile = jdbc.query("select simulated, fault_profile::text from service_registry where code = ?",
                rs -> rs.next() && rs.getBoolean(1) ? parse(rs.getString(2)) : FaultProfile.NORMAL, code);
        profiles.put(code, new Cached(profile, now));
        return profile;
    }

    @Transactional
    public ServiceInfo updateFaultProfile(String code, FaultProfile requested, java.util.UUID actorId) {
        ServiceInfo service = require(code);
        if (!service.simulated()) {
            throw new StratumException(ErrorCode.SERVICE_NOT_SIMULATED,
                    service.name() + " is part of STRATUM itself and cannot be given a fault profile");
        }
        FaultProfile profile = requested.normalized();
        jdbc.update("update service_registry set fault_profile = ?::jsonb, updated_at = ?, version = version + 1 where code = ?",
                write(profile), Timestamp.from(clock.instant()), code);
        profiles.remove(code);
        audit.record(actorId, "FAULT_PROFILE_UPDATED", "SERVICE", code,
                Map.of("from", json.valueToTree(service.faultProfile()), "to", json.valueToTree(profile)));
        return require(code);
    }

    private static final String SELECT = """
            select id, code, name, description, simulated, fault_profile::text, layout::text, updated_at
            from service_registry""";

    private ServiceInfo map(java.sql.ResultSet rs) throws java.sql.SQLException {
        try {
            return new ServiceInfo(rs.getShort(1), rs.getString(2), rs.getString(3), rs.getString(4), rs.getBoolean(5),
                    parse(rs.getString(6)), json.readTree(rs.getString(7)), rs.getTimestamp(8).toInstant());
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("Corrupt service_registry row " + rs.getString(2), e);
        }
    }

    private FaultProfile parse(String value) {
        try {
            return json.readValue(value, FaultProfile.class).normalized();
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("Unreadable fault profile: " + value, e);
        }
    }

    private String write(FaultProfile profile) {
        try {
            return json.writeValueAsString(profile);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException(e);
        }
    }
}
