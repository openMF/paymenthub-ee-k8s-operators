package com.paymenthub;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.paymenthub.customresource.PaymentHubDeployment;

import com.sun.net.httpserver.HttpServer;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/** PHEE-543, PHEE-575: the liveness endpoint fails once an informer stops watching, or CR changes stop arriving. */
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
                public String problem() {
                    return healthy ? null : "{PaymentHubDeploymentController={ControllerResourceEventSource=not watching}}";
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

    private static io.javaoperatorsdk.operator.RuntimeInfo runtimeInfo(boolean[] state) {
        return new io.javaoperatorsdk.operator.RuntimeInfo(new io.javaoperatorsdk.operator.Operator()) {

            @Override
            public boolean isStarted() {
                return state[0];
            }

            @Override
            public boolean allEventSourcesAreHealthy() {
                return state[1];
            }

            @Override
            public java.util.Map<String, java.util.Map<String, io.javaoperatorsdk.operator.health.EventSourceHealthIndicator>> unhealthyEventSources() {
                return java.util.Map.of("PaymentHubDeploymentController", java.util.Map.of());
            }
        };
    }

    private static PaymentHubDeployment cr(String uid, long generation) {
        PaymentHubDeployment cr = new PaymentHubDeployment();
        cr.setMetadata(new io.fabric8.kubernetes.api.model.ObjectMetaBuilder()
                .withNamespace("paymenthub").withName("paymenthub-ee-" + uid).withUid(uid).withGeneration(generation).build());
        return cr;
    }

    /** The binding to the SDK: started and every event source healthy, or not. */
    @Test
    void theSdksRuntimeInfoDecides() {
        boolean[] state = {true, true};
        HealthServer.Health health = HealthServer.of(runtimeInfo(state), new GenerationTracker(Duration.ofMinutes(2)),
                List::of, Clock.systemUTC());

        assertTrue(health.started());
        assertNull(health.problem());
        state[1] = false;
        assertTrue(health.problem().contains("PaymentHubDeploymentController"));
        state[0] = false;
        assertFalse(health.started());
    }

    /** PHEE-575: the informers say healthy, but a CR's change hasn't reached the reconciler for too long. */
    @Test
    void aChangeTheReconcilerIsNeverGivenFailsTheProbe() {
        GenerationTracker generations = new GenerationTracker(Duration.ofMinutes(2));
        generations.seen(cr("channel", 3));
        List<PaymentHubDeployment> onServer = List.of(cr("channel", 4));
        Instant start = Instant.parse("2026-12-19T06:00:00Z");
        Instant[] now = {start};
        Clock clock = new Clock() {
            @Override
            public java.time.ZoneId getZone() {
                return java.time.ZoneOffset.UTC;
            }

            @Override
            public Clock withZone(java.time.ZoneId zone) {
                return this;
            }

            @Override
            public Instant instant() {
                return now[0];
            }
        };
        HealthServer.Health health = HealthServer.of(runtimeInfo(new boolean[] {true, true}), generations,
                () -> onServer, clock);

        assertNull(health.problem(), "a change just made is not yet stale");
        now[0] = start.plusSeconds(119);
        assertNull(health.problem());
        now[0] = start.plusSeconds(120);
        assertEquals("CR changes not reconciled: paymenthub/paymenthub-ee-channel (generation 4, given 3)", health.problem());

        generations.seen(cr("channel", 4));
        assertNull(health.problem(), "healthy again once the reconciler is given the change");
    }

    /** If the CRs can't be listed, the API server is the problem: a restart wouldn't help. */
    @Test
    void aFailedListLeavesTheInformersToDecide() {
        HealthServer.Health health = HealthServer.of(runtimeInfo(new boolean[] {true, true}),
                new GenerationTracker(Duration.ZERO), () -> {
                    throw new io.fabric8.kubernetes.client.KubernetesClientException("connection refused");
                }, Clock.systemUTC());

        assertNull(health.problem());
    }
}
