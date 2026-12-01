package com.paymenthub;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.sun.net.httpserver.HttpServer;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/** PHEE-543: the liveness endpoint fails once an informer stops watching. */
@Tag("unit")
class HealthServerTest {

    private HttpServer server;
    private volatile boolean started = true;
    private volatile boolean healthy = true;

    @AfterEach
    void stop() {
        if (server != null) {
            server.stop(0);
        }
    }

    private HttpResponse<String> probe() throws Exception {
        if (server == null) {
            server = HealthServer.start(0, new HealthServer.Health() {

                @Override
                public boolean started() {
                    return started;
                }

                @Override
                public boolean healthy() {
                    return healthy;
                }

                @Override
                public String unhealthy() {
                    return "{PaymentHubDeploymentController={ControllerResourceEventSource=not watching}}";
                }
            });
        }
        return HttpClient.newHttpClient().send(
                HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + server.getAddress().getPort() + "/healthz")).build(),
                HttpResponse.BodyHandlers.ofString());
    }

    @Test
    void aStartedOperatorWithEveryInformerWatchingIsLive() throws Exception {
        assertEquals(200, probe().statusCode());
    }

    @Test
    void anInformerThatStoppedWatchingFailsTheProbe() throws Exception {
        healthy = false;

        HttpResponse<String> response = probe();

        assertEquals(503, response.statusCode());
        assertTrue(response.body().contains("not watching"));
    }

    @Test
    void anOperatorNotYetStartedFailsTheProbe() throws Exception {
        started = false;

        assertEquals(503, probe().statusCode());
    }

    /** The binding to the SDK: started and every event source healthy, or not. */
    @Test
    void theSdksRuntimeInfoDecides() {
        HealthServer.Health health = HealthServer.of(new io.javaoperatorsdk.operator.RuntimeInfo(new io.javaoperatorsdk.operator.Operator()) {

            @Override
            public boolean isStarted() {
                return started;
            }

            @Override
            public boolean allEventSourcesAreHealthy() {
                return healthy;
            }

            @Override
            public java.util.Map<String, java.util.Map<String, io.javaoperatorsdk.operator.health.EventSourceHealthIndicator>> unhealthyEventSources() {
                return java.util.Map.of("PaymentHubDeploymentController", java.util.Map.of());
            }
        });
        server = null;

        assertTrue(health.started() && health.healthy());
        healthy = false;
        assertTrue(!health.healthy() && health.unhealthy().contains("PaymentHubDeploymentController"));
        started = false;
        assertTrue(!health.started());
    }
}
