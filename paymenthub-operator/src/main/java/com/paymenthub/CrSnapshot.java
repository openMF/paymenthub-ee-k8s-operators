package com.paymenthub;

import io.fabric8.kubernetes.api.model.HasMetadata;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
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

    public CrSnapshot(Supplier<List<? extends HasMetadata>> lister, Clock clock, Duration maxAge) {
        this.lister = lister;
        this.clock = clock;
        this.maxAge = maxAge;
    }

    /** Lists the CRs now; a failure keeps the last list, which ages out. */
    public void refresh() {
        try {
            last.set(new Listed(lister.get(), clock.instant()));
        } catch (RuntimeException e) {
            log.warn("Couldn't list the CRs for the liveness check: {}", e.getMessage());
        }
    }

    /** The last list if it's recent enough, else null (unknown). */
    public List<? extends HasMetadata> current() {
        Listed listed = last.get();
        if (listed == null || listed.at().plus(maxAge).isBefore(clock.instant())) {
            return null;
        }
        return listed.crs();
    }

    /** Refreshes every {@code period} on a daemon thread of its own; a hung call delays only the next refresh. */
    public CrSnapshot startRefreshing(Duration period) {
        ScheduledExecutorService executor = Executors.newSingleThreadScheduledExecutor(r -> {
            Thread thread = new Thread(r, "liveness-cr-list");
            thread.setDaemon(true);
            return thread;
        });
        executor.scheduleWithFixedDelay(this::refresh, 0, period.toMillis(), TimeUnit.MILLISECONDS);
        return this;
    }
}
