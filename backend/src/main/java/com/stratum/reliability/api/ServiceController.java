package com.stratum.reliability.api;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;

import jakarta.validation.Valid;

import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import com.fasterxml.jackson.databind.JsonNode;
import com.stratum.auth.api.AuthenticatedUser;
import com.stratum.common.web.TimeWindows;
import com.stratum.reliability.FaultProfile;
import com.stratum.reliability.ServiceHealthQueries;
import com.stratum.reliability.ServiceHealthQueries.HealthPoint;
import com.stratum.reliability.ServiceMetrics;
import com.stratum.reliability.ServiceRegistry;

/** Logical services: status, health history, topology and fault profiles. */
@RestController
@RequestMapping("/api/v1/services")
class ServiceController {

    /** A status older than this is not shown as current. */
    private static final Duration STATUS_FRESHNESS = Duration.ofMinutes(5);

    record Service(String code, String name, String description, boolean simulated, String status, String circuitState,
                   FaultProfile faultProfile, Window lastWindow, Instant updatedAt) {
    }

    record Window(int requests, int errors, Double errorRate, Double p50Ms, Double p95Ms, Double p99Ms,
                  double throughputPerSecond, Instant start, Instant end, Instant lastSuccessAt) {

        static Window of(HealthPoint p) {
            return p == null ? null : new Window(p.requests(), p.errors(), p.errorRate(), p.p50Ms(), p.p95Ms(), p.p99Ms(),
                    p.throughputPerSecond(), p.windowStart(), p.windowEnd(), p.lastSuccessAt());
        }
    }

    record MetricPoint(Instant at, double throughputPerSecond, Double errorRate, Double p50Ms, Double p95Ms, Double p99Ms) {
    }

    record Topology(List<Node> nodes, List<ServiceRegistry.Dependency> edges) {
    }

    record Node(String code, String name, boolean simulated, String status, String circuitState, JsonNode layout,
                Window lastWindow) {
    }

    private final ServiceRegistry registry;
    private final ServiceHealthQueries health;
    private final ServiceMetrics metrics;

    ServiceController(ServiceRegistry registry, ServiceHealthQueries health, ServiceMetrics metrics) {
        this.registry = registry;
        this.health = health;
        this.metrics = metrics;
    }

    @GetMapping
    @PreAuthorize("hasAuthority('SERVICE_READ')")
    List<Service> list() {
        Map<String, HealthPoint> latest = health.latest();
        Map<String, String> known = health.lastKnownStatus(STATUS_FRESHNESS);
        return registry.list().stream().map(s -> view(s, latest.get(s.code()), known.get(s.code()))).toList();
    }

    @GetMapping("/{code}")
    @PreAuthorize("hasAuthority('SERVICE_READ')")
    Service detail(@PathVariable String code) {
        var service = registry.require(code);
        return view(service, health.latest().get(code), health.lastKnownStatus(STATUS_FRESHNESS).get(code));
    }

    @GetMapping("/{code}/health")
    @PreAuthorize("hasAuthority('SERVICE_READ')")
    List<HealthPoint> health(@PathVariable String code, @RequestParam(defaultValue = "1h") String window) {
        registry.require(code);
        return health.history(code, parseWindow(window));
    }

    @GetMapping("/{code}/metrics")
    @PreAuthorize("hasAuthority('SERVICE_READ')")
    List<MetricPoint> metrics(@PathVariable String code, @RequestParam(defaultValue = "1h") String window) {
        registry.require(code);
        return health.history(code, parseWindow(window)).stream()
                .map(p -> new MetricPoint(p.windowEnd(), p.throughputPerSecond(), p.errorRate(), p.p50Ms(), p.p95Ms(), p.p99Ms()))
                .toList();
    }

    @GetMapping("/topology")
    @PreAuthorize("hasAuthority('SERVICE_READ')")
    Topology topology() {
        Map<String, HealthPoint> latest = health.latest();
        Map<String, String> known = health.lastKnownStatus(STATUS_FRESHNESS);
        List<Node> nodes = registry.list().stream().map(s -> {
            Service v = view(s, latest.get(s.code()), known.get(s.code()));
            return new Node(s.code(), s.name(), s.simulated(), v.status(), v.circuitState(), s.layout(), v.lastWindow());
        }).toList();
        return new Topology(nodes, registry.dependencies());
    }

    @PutMapping("/{code}/fault-profile")
    @PreAuthorize("hasAuthority('SERVICE_CONFIGURE')")
    Service updateFaultProfile(@PathVariable String code, @Valid @RequestBody FaultProfile profile,
                               @AuthenticationPrincipal AuthenticatedUser user) {
        var updated = registry.updateFaultProfile(code, profile, user.id());
        return view(updated, health.latest().get(code), health.lastKnownStatus(STATUS_FRESHNESS).get(code));
    }

    private Service view(ServiceRegistry.ServiceInfo s, HealthPoint latest, String lastKnown) {
        String circuit = metrics.circuitState(s.code());
        String status = "OPEN".equals(circuit) ? "DOWN" : lastKnown != null ? lastKnown : "UNKNOWN";
        return new Service(s.code(), s.name(), s.description(), s.simulated(), status, circuit, s.faultProfile(),
                Window.of(latest), s.updatedAt());
    }

    static Duration parseWindow(String value) {
        return TimeWindows.parse(value);
    }
}
