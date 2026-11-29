package com.paymenthub;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import io.javaoperatorsdk.operator.RuntimeInfo;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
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
 */
public final class HealthServer {

    private static final Logger log = LoggerFactory.getLogger(HealthServer.class);

    /** What the probe asks. */
    interface Health {

        boolean started();

        boolean healthy();

        /** What isn't healthy, for the response body and the log. */
        String unhealthy();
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
        } else if (!health.healthy()) {
            status = 503;
            body = "unhealthy: " + health.unhealthy();
            log.warn("Liveness check failed, {}", body);
        } else {
            status = 200;
            body = "ok";
        }
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        exchange.sendResponseHeaders(status, bytes.length);
        try (OutputStream out = exchange.getResponseBody()) {
            out.write(bytes);
        }
    }

    /** The SDK's view: started, and every event source (the CR informer and the secondary ones) watching. */
    static Health of(RuntimeInfo runtimeInfo) {
        return new Health() {

            @Override
            public boolean started() {
                return runtimeInfo.isStarted();
            }

            @Override
            public boolean healthy() {
                return runtimeInfo.allEventSourcesAreHealthy();
            }

            @Override
            public String unhealthy() {
                return runtimeInfo.unhealthyEventSources().toString();
            }
        };
    }
}
