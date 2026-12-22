package com.paymenthub;

import io.fabric8.kubernetes.api.model.HasMetadata;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Tells whether the reconciler is still being given the CRs' spec changes (PHEE-575).
 *
 * <p>
 * After the API server restarted, the operator's CR watch could loop on "too old resource version" and stop
 * delivering changes, while the SDK still reported every informer healthy, so PHEE-543's liveness probe passed and
 * nothing restarted the pod. This doesn't depend on why the watch stalled. The reconciler records the generation of
 * each CR it is given; the probe lists the CRs from the API server, and a CR whose generation has stayed ahead of the
 * recorded one for longer than {@code staleAfter} means changes aren't arriving.
 * </p>
 */
public final class GenerationTracker {

    /** {@link #staleAfter(String)}'s value for {@code 0} or {@code off}: {@link #stale} reports nothing. */
    public static final Duration OFF = Duration.ZERO;

    static final long MIN_SECONDS = 30;
    /** A day: longer adds nothing, and a huge value would overflow {@code Instant.plus} in {@link #stale}. */
    static final long MAX_SECONDS = 86_400;

    private final Duration staleAfter;
    private final Map<String, Long> seen = new ConcurrentHashMap<>();
    private final Map<String, Instant> behindSince = new ConcurrentHashMap<>();
    private Set<String> missingLastTime = Set.of();
    private List<? extends HasMetadata> lastList;

    public GenerationTracker(Duration staleAfter) {
        this.staleAfter = staleAfter;
    }

    /**
     * The limit from {@code OPERATOR_STALE_AFTER_SECONDS} (whole seconds, 30 to 86400); 120 s when unset, and
     * {@link #OFF} for {@code 0} or {@code off}.
     *
     * @throws IllegalArgumentException naming the variable, when the value is neither off nor whole seconds in range
     */
    public static Duration staleAfter(String seconds) {
        if (seconds == null || seconds.isBlank()) {
            return Duration.ofSeconds(120);
        }
        if (seconds.trim().equalsIgnoreCase("off")) {
            return OFF;
        }
        long value;
        try {
            value = Long.parseLong(seconds.trim());
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException("OPERATOR_STALE_AFTER_SECONDS must be whole seconds, not '" + seconds + "'", e);
        }
        if (value == 0) {
            return OFF;
        }
        if (value < MIN_SECONDS || value > MAX_SECONDS) {
            throw new IllegalArgumentException("OPERATOR_STALE_AFTER_SECONDS must be from " + MIN_SECONDS + " to "
                    + MAX_SECONDS + " seconds, or 0 or off to turn the check off, not " + value);
        }
        return Duration.ofSeconds(value);
    }

    /** The reconciler (or its cleanup) was given this CR. */
    public void seen(HasMetadata resource) {
        if (staleAfter.equals(OFF)) {
            return;
        }
        Long generation = resource.getMetadata().getGeneration();
        if (generation != null) {
            seen.merge(resource.getMetadata().getUid(), generation, Math::max);
        }
    }

    /**
     * The CRs on the API server whose newer generation hasn't reached the reconciler for at least
     * {@code staleAfter}, as {@code namespace/name (generation n, given m)}; empty when changes are arriving, and
     * always empty when the check is {@link #OFF}.
     */
    public synchronized List<String> stale(List<? extends HasMetadata> onServer, Instant now) {
        if (staleAfter.equals(OFF)) {
            return List.of();
        }
        List<String> stale = new ArrayList<>();
        Set<String> present = new HashSet<>();
        for (HasMetadata resource : onServer) {
            String uid = resource.getMetadata().getUid();
            Long generation = resource.getMetadata().getGeneration();
            present.add(uid);
            long given = seen.getOrDefault(uid, 0L);
            if (generation == null || given >= generation) {
                behindSince.remove(uid);
                continue;
            }
            Instant since = behindSince.computeIfAbsent(uid, u -> now);
            if (!since.plus(staleAfter).isAfter(now)) {
                stale.add(resource.getMetadata().getNamespace() + "/" + resource.getMetadata().getName()
                        + " (generation " + generation + ", given " + given + ")");
            }
        }
        behindSince.keySet().retainAll(present);
        // A CR the reconciler records just after the list was taken is missing from that list. Forget a UID only
        // once two different lists in a row lack it (the probe may be asked twice about the same list), so a CR
        // created in that gap keeps what the reconciler was given.
        if (onServer == lastList) {
            return stale;
        }
        lastList = onServer;
        Set<String> missing = new HashSet<>(seen.keySet());
        missing.removeAll(present);
        Set<String> gone = new HashSet<>(missing);
        gone.retainAll(missingLastTime);
        seen.keySet().removeAll(gone);
        missingLastTime = missing;
        return stale;
    }
}
