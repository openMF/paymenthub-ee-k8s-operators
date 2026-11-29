package com.paymenthub;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.sun.net.httpserver.HttpServer;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

/** PHEE-543: the liveness endpoint fails once an informer stops watching. */
class HealthServerTest {

    private HttpServer server;
    private volatile boolean started = true;
    private volatile boolean healthy = true;

    @AfterEach
    void stop() {
        server.stop(0);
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
}
