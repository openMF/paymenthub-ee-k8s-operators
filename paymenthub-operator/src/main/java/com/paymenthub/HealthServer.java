package com.paymenthub;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import io.fabric8.kubernetes.api.model.HasMetadata;
import io.javaoperatorsdk.operator.RuntimeInfo;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.util.List;
import java.util.function.Supplier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * {@code GET /healthz} for the operator's liveness probe: 200 while the operator is started and every informer is
 * watching, 503 otherwise.
 *
 * <p>
 * After its CR watch got "410 too old resource version", the operator logged "will retry" for ever and ignored every
 * CR change until the pod was restarted by hand (PHEE-543). The SDK knows when an informer has stopped
 * watching; this reports it, so Kubernetes restarts the pod.
 * </p>
 *
 * <p>
 * The SDK didn't notice every stall: the watch was seen looping again while it still reported every informer
 * healthy (PHEE-575). So the probe also fails when a CR's spec change hasn't reached the reconciler in time
 * ({@link GenerationTracker}).
 * </p>
 */
public final class HealthServer {

    private static final Logger log = LoggerFactory.getLogger(HealthServer.class);

    /** What the probe asks. */
    interface Health {

        boolean started();

        /** What isn't healthy, for the response body and the log; null when healthy. */
        String problem();
    }

    private HealthServer() {}

    static HttpServer start(int port, Health health) throws IOException {
        HttpServer server = HttpServer.create(new InetSocketAddress(port), 0);
        server.createContext("/healthz", exchange -> answer(exchange, health));
        server.start();
        log.info("Health endpoint on port {}: GET /healthz", server.getAddress().getPort());
        return server;
    }

    private static void answer(HttpExchange exchange, Health health) throws IOException {
        int status;
        String body;
        if (!health.started()) {
            status = 503;
            body = "operator not started";
        } else {
            String problem = health.problem();
            if (problem != null) {
                status = 503;
                body = "unhealthy: " + problem;
                log.warn("Liveness check failed, {}", body);
            } else {
                status = 200;
                body = "ok";
            }
        }
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        exchange.sendResponseHeaders(status, bytes.length);
        try (OutputStream out = exchange.getResponseBody()) {
            out.write(bytes);
        }
    }

    /**
     * The SDK's view (started, and every event source watching), then the CRs' generations: a spec change on the
     * API server that the reconciler hasn't been given within the tracker's limit. If the CRs can't be listed, only
     * the SDK's view counts: a restart wouldn't help while the API server is unreachable.
     */
    static Health of(RuntimeInfo runtimeInfo, GenerationTracker generations,
            Supplier<List<? extends HasMetadata>> crsOnServer, Clock clock) {
        return new Health() {

            @Override
            public boolean started() {
                return runtimeInfo.isStarted();
            }

            @Override
            public String problem() {
                if (!runtimeInfo.allEventSourcesAreHealthy()) {
                    return runtimeInfo.unhealthyEventSources().toString();
                }
                List<? extends HasMetadata> crs;
                try {
                    crs = crsOnServer.get();
                } catch (RuntimeException e) {
                    log.warn("Liveness check couldn't list the CRs, so it checks only the informers: {}", e.getMessage());
                    return null;
                }
                List<String> stale = generations.stale(crs, clock.instant());
                return stale.isEmpty() ? null : "CR changes not reconciled: " + String.join(", ", stale);
            }
        };
    }
}
