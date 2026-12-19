package com.paymenthub;

import io.fabric8.kubernetes.api.model.HasMetadata;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * The CRs as last listed from the API server, refreshed in the background (PHEE-575).
 *
 * <p>
 * The liveness probe reads this instead of calling the API server itself: a call that hangs while the API server
 * restarts would outlast the probe's timeout and restart the operator for nothing. A list older than
 * {@code maxAge}, or none yet, counts as unknown.
 * </p>
 */
public final class CrSnapshot {

    private static final Logger log = LoggerFactory.getLogger(CrSnapshot.class);

    private record Listed(List<? extends HasMetadata> crs, Instant at) {}

    private final Supplier<List<? extends HasMetadata>> lister;
    private final Clock clock;
    private final Duration maxAge;
    private final AtomicReference<Listed> last = new AtomicReference<>();
    private final AtomicBoolean agedOutReported = new AtomicBoolean();

    public CrSnapshot(Supplier<List<? extends HasMetadata>> lister, Clock clock, Duration maxAge) {
        this.lister = lister;
        this.clock = clock;
        this.maxAge = maxAge;
    }

    /** Lists the CRs now; a failure keeps the last list, which ages out. */
    public void refresh() {
        try {
            last.set(new Listed(lister.get(), clock.instant()));
            agedOutReported.set(false);
        } catch (RuntimeException e) {
            log.warn("Couldn't list the CRs for the liveness check: {}", e.getMessage());
        }
    }

    /**
     * The last list if it's recent enough, else null (unknown). The first time a list ages out, a WARN says the check
     * is suspended; the next successful list resumes it.
     */
    public List<? extends HasMetadata> current() {
        Listed listed = last.get();
        if (listed == null) {
            return null;
        }
        if (listed.at().plus(maxAge).isBefore(clock.instant())) {
            if (agedOutReported.compareAndSet(false, true)) {
                log.warn("The CRs were last listed at {}, more than {} ago; the liveness check of CR changes is "
                        + "suspended until a list succeeds", listed.at(), maxAge);
            }
            return null;
        }
        return listed.crs();
    }

    /**
     * {@link #refresh()} for the schedule: anything thrown, an {@link Error} included, is logged here, because a task
     * that throws cancels {@code scheduleWithFixedDelay} and would switch the liveness check off for good.
     */
    void refreshAndKeepScheduled() {
        try {
            refresh();
        } catch (Throwable t) {
            log.error("Listing the CRs for the liveness check failed; trying again at the next refresh", t);
        }
    }

    /** Refreshes every {@code period} on a daemon thread of its own; a hung call delays only the next refresh. */
    public CrSnapshot startRefreshing(Duration period) {
        ScheduledExecutorService executor = Executors.newSingleThreadScheduledExecutor(r -> {
            Thread thread = new Thread(r, "liveness-cr-list");
            thread.setDaemon(true);
            return thread;
        });
        executor.scheduleWithFixedDelay(this::refreshAndKeepScheduled, 0, period.toMillis(), TimeUnit.MILLISECONDS);
        return this;
    }
}
