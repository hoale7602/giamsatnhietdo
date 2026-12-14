package vn.iot.thermo;

import jakarta.servlet.*;
import jakarta.servlet.http.*;
import java.io.IOException;
import java.util.*;
import java.util.concurrent.TimeUnit;
import org.slf4j.LoggerFactory;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

/** Metadata only: never log bodies, authorization, query strings or exception messages. */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE + 10)
public class IngestDiagnostics extends OncePerRequestFilter {
    static final String HEADER = "X-Request-Id";
    private static final ThreadLocal<Trace> CURRENT = new ThreadLocal<>();
    static final class Trace {
        final String id;
        final long started = System.nanoTime();
        final Map<String, Long> times = new LinkedHashMap<>();
        String phase = "READ_BODY_OR_DISPATCH", failure = "none", cause = "none", sampleId = "unverified";
        long changed = started;
        Trace(String id) { this.id = id; }
        void stage(String next) {
            long now = System.nanoTime();
            times.merge(phase, now - changed, Long::sum); changed = now; phase = next;
        }
        Map<String, Long> milliseconds() {
            Map<String, Long> result = new LinkedHashMap<>();
            times.forEach((k, v) -> result.put(k, TimeUnit.NANOSECONDS.toMillis(v)));
            return result;
        }
    }
    static void stage(String phase) { Trace t = CURRENT.get(); if (t != null) t.stage(phase); }
    static void sample(String sampleId) {
        Trace trace = CURRENT.get();
        if (trace != null && sampleId != null && sampleId.matches("[a-zA-Z0-9-]{1,80}")) trace.sampleId = sampleId;
    }
    static void failure(String category, Throwable error) {
        Trace t = CURRENT.get(); if (t == null) return;
        if (!"none".equals(t.failure)) return;
        t.failure = category;
        Throwable cause = error;
        for (int i = 0; i < 10 && cause.getCause() != null && cause.getCause() != cause; i++) cause = cause.getCause();
        t.cause = cause.getClass().getSimpleName();
    }
    @Override protected boolean shouldNotFilter(HttpServletRequest request) {
        return !request.getRequestURI().startsWith("/api/ingest/");
    }
    @Override protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws IOException, ServletException {
        String supplied = request.getHeader(HEADER);
        String id = supplied != null && supplied.matches("[A-Za-z0-9-]{8,48}") ? supplied : UUID.randomUUID().toString();
        String device = request.getHeader("X-Device-Id");
        device = device != null && device.matches("[a-fA-F0-9-]{36}") ? device : "unverified";
        String path = switch (request.getRequestURI()) {
            case "/api/ingest/temperature" -> "temperature";
            case "/api/ingest/status" -> "status";
            case "/api/ingest/registrations" -> "registrations";
            default -> "other";
        };
        var log = LoggerFactory.getLogger(IngestDiagnostics.class);
        Trace trace = new Trace(id); CURRENT.set(trace); response.setHeader(HEADER, id);
        log.debug("ingest start rid={} endpoint={} claimedDevice={} contentLength={}", id, path, device, request.getContentLengthLong());
        try { chain.doFilter(request, response); }
        catch (IOException | ServletException | RuntimeException ex) { failure("UNHANDLED", ex); throw ex; }
        finally {
            String lastPhase = trace.phase; trace.stage("FINISHED");
            long total = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - trace.started);
            String message = "ingest end rid={} endpoint={} claimedDevice={} sample={} status={} httpResponseCommitted={} totalMs={} lastPhase={} failure={} cause={} phasesMs={}";
            Object[] args = {id, path, device, trace.sampleId, response.getStatus(), response.isCommitted(), total, lastPhase, trace.failure, trace.cause, trace.milliseconds()};
            try {
                if (response.getStatus() >= 400 || !"none".equals(trace.failure) || total >= 2000) log.warn(message, args);
                else log.debug(message, args);
            } finally { CURRENT.remove(); }
        }
    }
}
