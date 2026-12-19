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

    private final Duration staleAfter;
    private final Map<String, Long> seen = new ConcurrentHashMap<>();
    private final Map<String, Instant> behindSince = new ConcurrentHashMap<>();

    public GenerationTracker(Duration staleAfter) {
        this.staleAfter = staleAfter;
    }

    /** The reconciler (or its cleanup) was given this CR. */
    public void seen(HasMetadata resource) {
        Long generation = resource.getMetadata().getGeneration();
        if (generation != null) {
            seen.merge(resource.getMetadata().getUid(), generation, Math::max);
        }
    }

    /**
     * The CRs on the API server whose newer generation hasn't reached the reconciler for at least
     * {@code staleAfter}, as {@code namespace/name (generation n, given m)}; empty when changes are arriving.
     */
    public List<String> stale(List<? extends HasMetadata> onServer, Instant now) {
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
        seen.keySet().retainAll(present);
        return stale;
    }
}
