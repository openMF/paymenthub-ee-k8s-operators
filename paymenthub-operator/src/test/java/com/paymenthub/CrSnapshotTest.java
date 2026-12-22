package com.paymenthub;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.paymenthub.customresource.PaymentHubDeployment;
import io.fabric8.kubernetes.api.model.HasMetadata;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/** PHEE-575: the probe reads the CRs listed in the background, so it never waits for the API server. */
@Tag("unit")
class CrSnapshotTest {

    private static final Instant T0 = Instant.parse("2026-12-19T06:00:00Z");

    private final Instant[] now = {T0};
    private final Clock clock = new Clock() {
        @Override
        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return now[0];
        }
    };

    private final List<PaymentHubDeployment> crs = List.of(new PaymentHubDeployment());

    @Test
    void nothingListedYetIsUnknown() {
        assertNull(new CrSnapshot(() -> crs, clock, Duration.ofSeconds(90)).current());
    }

    @Test
    void aRecentListIsUsedAndAnOldOneIsUnknown() {
        CrSnapshot snapshot = new CrSnapshot(() -> crs, clock, Duration.ofSeconds(90));
        snapshot.refresh();

        assertEquals(crs, snapshot.current());
        now[0] = T0.plusSeconds(91);
        assertNull(snapshot.current());
    }

    @Test
    void aFailedListKeepsTheLastOneUntilItAgesOut() {
        boolean[] fail = {false};
        CrSnapshot snapshot = new CrSnapshot(() -> {
            if (fail[0]) {
                throw new io.fabric8.kubernetes.client.KubernetesClientException("connection refused");
            }
            return crs;
        }, clock, Duration.ofSeconds(90));
        snapshot.refresh();
        fail[0] = true;
        now[0] = T0.plusSeconds(30);
        snapshot.refresh();

        assertEquals(crs, snapshot.current());
        now[0] = T0.plusSeconds(91);
        assertNull(snapshot.current());
    }

    /** The API server restarting: the list hangs, and the probe still answers at once. */
    @Test
    void aHungListDoesNotBlockTheProbe() throws Exception {
        CountDownLatch release = new CountDownLatch(1);
        Supplier<List<? extends HasMetadata>> hangs = () -> {
            try {
                release.await();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            return crs;
        };
        CrSnapshot snapshot = new CrSnapshot(hangs, Clock.systemUTC(), Duration.ofSeconds(90))
                .startRefreshing(Duration.ofSeconds(30));
        HealthServer.Health health = HealthServer.of(new io.javaoperatorsdk.operator.RuntimeInfo(
                new io.javaoperatorsdk.operator.Operator()) {
            @Override
            public boolean isStarted() {
                return true;
            }

            @Override
            public boolean allEventSourcesAreHealthy() {
                return true;
            }
        }, new GenerationTracker(Duration.ofSeconds(30)), snapshot::current, Clock.systemUTC());

        assertTimeoutPreemptively(Duration.ofSeconds(1), () -> assertNull(health.problem()));
        release.countDown();
    }

    /** An Error from the list would cancel scheduleWithFixedDelay; the schedule keeps running instead. */
    @Test
    void anErrorFromTheListDoesNotStopTheRefreshes() throws Exception {
        AtomicInteger calls = new AtomicInteger();
        CountDownLatch listedAfterTheError = new CountDownLatch(1);
        CrSnapshot snapshot = new CrSnapshot(() -> {
            if (calls.incrementAndGet() == 1) {
                throw new StackOverflowError("simulated");
            }
            listedAfterTheError.countDown();
            return crs;
        }, Clock.systemUTC(), Duration.ofSeconds(90)).startRefreshing(Duration.ofMillis(10));

        assertTrue(listedAfterTheError.await(5, TimeUnit.SECONDS), "the refresh after the Error ran");
        assertEquals(crs, snapshot.current());
    }

    @Test
    void anAgedOutListStaysUnknownWhenAskedAgainAndAFreshListResumesTheCheck() {
        CrSnapshot snapshot = new CrSnapshot(() -> crs, clock, Duration.ofSeconds(90));
        snapshot.refresh();
        now[0] = T0.plusSeconds(91);

        assertNull(snapshot.current());
        assertNull(snapshot.current(), "asked again while still aged out");
        snapshot.refresh();
        assertEquals(crs, snapshot.current());
    }
}
