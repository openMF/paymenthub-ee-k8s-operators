package com.paymenthub;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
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
        return cr(uid, uid, generation);
    }

    private static PaymentHubDeployment cr(String name, String uid, Long generation) {
        PaymentHubDeployment cr = new PaymentHubDeployment();
        cr.setMetadata(new ObjectMetaBuilder().withNamespace("paymenthub").withName(name).withUid(uid)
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
        tracker.seen(cr("paymenthub-ee-x", "old-uid", 7L));
        tracker.stale(List.of(cr("paymenthub-ee-x", "old-uid", 7L)), T0);

        // the same name, a new UID, and a lower generation: it is behind until the reconciler is given it
        tracker.stale(List.of(cr("paymenthub-ee-x", "new-uid", 1L)), T0);
        assertEquals(List.of("paymenthub/paymenthub-ee-x (generation 1, given 0)"),
                tracker.stale(List.of(cr("paymenthub-ee-x", "new-uid", 1L)), T0.plusSeconds(120)));
    }

    /** A CR created and reconciled after the list was taken must keep what the reconciler was given. */
    @Test
    void aCrReconciledAfterTheListWasTakenIsNotForgotten() {
        List<PaymentHubDeployment> before = List.of(cr("a", 1L));
        tracker.seen(cr("a", 1L));
        tracker.seen(cr("x", 1L)); // created and reconciled after `before` was listed

        assertTrue(tracker.stale(before, T0).isEmpty());
        assertTrue(tracker.stale(before, T0.plusSeconds(30)).isEmpty(), "the same list asked about twice");
        List<PaymentHubDeployment> after = List.of(cr("a", 1L), cr("x", 1L));
        assertTrue(tracker.stale(after, T0.plusSeconds(60)).isEmpty());
        assertTrue(tracker.stale(List.of(cr("a", 1L), cr("x", 1L)), T0.plusSeconds(600)).isEmpty());
    }

    @Test
    void aDeletedCrIsForgottenAfterTwoListsWithoutIt() {
        tracker.seen(cr("gone", 5L));
        tracker.stale(new java.util.ArrayList<PaymentHubDeployment>(), T0);
        tracker.stale(new java.util.ArrayList<PaymentHubDeployment>(), T0.plusSeconds(30));

        // if a CR with that UID came back, nothing would be remembered for it
        tracker.stale(List.of(cr("gone", 5L)), T0.plusSeconds(60));
        assertEquals(1, tracker.stale(List.of(cr("gone", 5L)), T0.plusSeconds(180)).size());
    }

    @Test
    void theLimitComesFromOperatorStaleAfterSeconds() {
        assertEquals(Duration.ofSeconds(120), GenerationTracker.staleAfter(null));
        assertEquals(Duration.ofSeconds(120), GenerationTracker.staleAfter(" "));
        assertEquals(Duration.ofSeconds(300), GenerationTracker.staleAfter("300"));
        IllegalArgumentException notANumber = assertThrows(IllegalArgumentException.class,
                () -> GenerationTracker.staleAfter("2m"));
        assertTrue(notANumber.getMessage().contains("OPERATOR_STALE_AFTER_SECONDS"));
        assertThrows(IllegalArgumentException.class, () -> GenerationTracker.staleAfter("29"));
    }

    /** A huge value would overflow Instant.plus in stale() and break /healthz, so it is refused at startup. */
    @Test
    void theLimitIsAtMostADay() {
        assertEquals(Duration.ofSeconds(86_400), GenerationTracker.staleAfter("86400"));
        IllegalArgumentException tooLong = assertThrows(IllegalArgumentException.class,
                () -> GenerationTracker.staleAfter("86401"));
        assertTrue(tooLong.getMessage().contains("OPERATOR_STALE_AFTER_SECONDS"));
        IllegalArgumentException huge = assertThrows(IllegalArgumentException.class,
                () -> GenerationTracker.staleAfter(String.valueOf(Long.MAX_VALUE)));
        assertTrue(huge.getMessage().contains("OPERATOR_STALE_AFTER_SECONDS"));
    }

    @Test
    void zeroOrOffTurnsTheCheckOff() {
        assertEquals(GenerationTracker.OFF, GenerationTracker.staleAfter("0"));
        assertEquals(GenerationTracker.OFF, GenerationTracker.staleAfter("off"));
        assertEquals(GenerationTracker.OFF, GenerationTracker.staleAfter(" OFF "));

        GenerationTracker off = new GenerationTracker(GenerationTracker.OFF);
        off.seen(cr("a", 1L));
        List<PaymentHubDeployment> behind = List.of(cr("a", 9L), cr("never-given", 1L));
        assertTrue(off.stale(behind, T0).isEmpty());
        assertTrue(off.stale(behind, T0.plus(Duration.ofDays(365))).isEmpty());
    }

    @Test
    void aCrWithoutAGenerationIsIgnored() {
        assertTrue(tracker.stale(List.of(cr("a", null)), T0.plusSeconds(600)).isEmpty());
    }
}
