package com.paymenthub;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.paymenthub.customresource.PaymentHubDeployment;
import io.fabric8.kubernetes.api.model.ObjectMetaBuilder;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/** PHEE-575: a CR change that never reaches the reconciler is reported once it is older than the limit. */
@Tag("unit")
class GenerationTrackerTest {

    private static final Instant T0 = Instant.parse("2026-12-19T06:00:00Z");

    private final GenerationTracker tracker = new GenerationTracker(Duration.ofMinutes(2));

    private static PaymentHubDeployment cr(String uid, Long generation) {
        PaymentHubDeployment cr = new PaymentHubDeployment();
        cr.setMetadata(new ObjectMetaBuilder().withNamespace("paymenthub").withName(uid).withUid(uid)
                .withGeneration(generation).build());
        return cr;
    }

    @Test
    void aCrTheReconcilerHasSeenIsNotStale() {
        tracker.seen(cr("a", 2L));

        assertTrue(tracker.stale(List.of(cr("a", 2L)), T0.plusSeconds(600)).isEmpty());
    }

    @Test
    void aChangeNotSeenWithinTheLimitIsStale() {
        tracker.seen(cr("a", 2L));
        List<PaymentHubDeployment> onServer = List.of(cr("a", 3L));

        assertTrue(tracker.stale(onServer, T0).isEmpty());
        assertTrue(tracker.stale(onServer, T0.plusSeconds(119)).isEmpty());
        assertEquals(List.of("paymenthub/a (generation 3, given 2)"), tracker.stale(onServer, T0.plusSeconds(120)));
    }

    @Test
    void aCrNeverGivenToTheReconcilerCountsFromWhenItWasFirstSeenBehind() {
        List<PaymentHubDeployment> onServer = List.of(cr("new", 1L));

        assertTrue(tracker.stale(onServer, T0).isEmpty());
        assertEquals(List.of("paymenthub/new (generation 1, given 0)"), tracker.stale(onServer, T0.plusSeconds(180)));
    }

    @Test
    void aChangeSeenInTimeResetsTheClock() {
        tracker.seen(cr("a", 1L));
        tracker.stale(List.of(cr("a", 2L)), T0);
        tracker.seen(cr("a", 2L));
        tracker.stale(List.of(cr("a", 2L)), T0.plusSeconds(60));

        // a later change starts its own clock
        assertTrue(tracker.stale(List.of(cr("a", 3L)), T0.plusSeconds(150)).isEmpty());
        assertEquals(1, tracker.stale(List.of(cr("a", 3L)), T0.plusSeconds(270)).size());
    }

    @Test
    void anOlderGenerationGivenLaterDoesNotLowerWhatWasSeen() {
        tracker.seen(cr("a", 4L));
        tracker.seen(cr("a", 3L));

        assertTrue(tracker.stale(List.of(cr("a", 4L)), T0.plusSeconds(600)).isEmpty());
    }

    @Test
    void aDeletedAndRecreatedCrIsTrackedByItsUid() {
        tracker.seen(cr("old-uid", 7L));
        tracker.stale(List.of(cr("old-uid", 7L)), T0);
        List<PaymentHubDeployment> recreated = List.of(cr("new-uid", 1L));

        tracker.stale(recreated, T0);
        assertEquals(1, tracker.stale(recreated, T0.plusSeconds(120)).size());
    }

    @Test
    void aCrWithoutAGenerationIsIgnored() {
        assertTrue(tracker.stale(List.of(cr("a", null)), T0.plusSeconds(600)).isEmpty());
    }
}
