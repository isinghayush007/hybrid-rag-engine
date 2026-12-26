package io.github.isinghayush007.hybridrag.diagnostics;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Queue;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.LongSupplier;
import java.util.stream.Collectors;

/**
 * Request-scoped diagnostic data, kept separate from business state. Values are flat strings; a
 * snapshot is weakly consistent and safe to build while calls are still finishing.
 */
public class DiagnosticContext {

    public static final String SUCCESS = "Success";
    public static final String PARTIAL_SUCCESS = "Partial Success";
    public static final String FAILURE = "Failure";

    private static final String DOWNSTREAM_PREFIX = "downstream-";
    private static final String CALLS_SUFFIX = "-calls";
    private static final String FAILURES_SUFFIX = "-failures";
    private static final String MAX_MS_SUFFIX = "-max-ms";
    private static final String TOTAL_MS_SUFFIX = "-total-ms";
    private static final String ERRORS_SUFFIX = "-errors";

    private final LongSupplier clock;
    private final long operationStartMillis;
    private final String traceId = UUID.randomUUID().toString();
    private final Map<String, String> diagnosticData = new ConcurrentHashMap<>();
    private final Queue<DownstreamCallTracker> downstreamCalls = new ConcurrentLinkedQueue<>();
    private final AtomicReference<String> status = new AtomicReference<>();
    private final AtomicReference<String> error = new AtomicReference<>();

    public DiagnosticContext() {
        this(System::currentTimeMillis);
    }

    DiagnosticContext(LongSupplier clock) {
        this.clock = clock;
        this.operationStartMillis = clock.getAsLong();
    }

    public void add(String key, Object value) {
        if (value != null) {
            diagnosticData.put(key, value.toString());
        }
    }

    public void status(String value) {
        status.set(value);
    }

    public void statusIfAbsent(String value) {
        status.compareAndSet(null, value);
    }

    public boolean hasStatus() {
        return status.get() != null;
    }

    public void error(String value) {
        if (value != null) {
            error.compareAndSet(null, ErrorSanitizer.sanitize(value));
        }
    }

    public String getTraceId() {
        return traceId;
    }

    public DownstreamCallTracker downstreamCall(String name) {
        DownstreamCallTracker tracker = new DownstreamCallTracker(name, clock);
        downstreamCalls.add(tracker);
        return tracker;
    }

    public List<DownstreamCallTracker> getStartedDownstreamCalls() {
        return downstreamCalls.stream()
                .filter(DownstreamCallTracker::isStarted)
                .collect(Collectors.toList());
    }

    public <T> T record(String name, Callable<T> call) throws Exception {
        DownstreamCallTracker tracker = downstreamCall(name);
        tracker.start();
        try {
            return call.call();
        } catch (Exception exception) {
            tracker.fail(ErrorSanitizer.rootCauseMessage(exception));
            throw exception;
        } finally {
            tracker.end();
        }
    }

    public Map<String, String> snapshot() {
        return snapshot(clock.getAsLong());
    }

    Map<String, String> snapshot(long nowMillis) {
        List<DownstreamCallTracker> startedCalls = getStartedDownstreamCalls();

        Map<String, String> snapshot = new LinkedHashMap<>(diagnosticData);
        snapshot.put("trace-id", traceId);
        snapshot.put("status", status.get() == null ? derivedStatus(startedCalls) : status.get());
        if (error.get() != null) {
            snapshot.put("error", error.get());
        }

        long totalLatency = Math.max(0, nowMillis - operationStartMillis);
        long downstreamLatency = downstreamWallClockMillis(startedCalls, nowMillis);
        snapshot.put("total-latency-ms", Long.toString(totalLatency));
        snapshot.put("downstream-latency-ms", Long.toString(downstreamLatency));
        snapshot.put("service-overhead-ms", Long.toString(Math.max(0, totalLatency - downstreamLatency)));

        startedCalls.stream()
                .collect(Collectors.groupingBy(DownstreamCallTracker::getName))
                .entrySet().stream()
                .sorted(Map.Entry.comparingByKey())
                .forEach(entry -> addDownstreamMetadata(snapshot, entry.getKey(), entry.getValue()));

        return Map.copyOf(snapshot);
    }

    private static String derivedStatus(List<DownstreamCallTracker> calls) {
        long failures = failures(calls);
        if (failures == 0) {
            return SUCCESS;
        }
        return failures == calls.size() ? FAILURE : PARTIAL_SUCCESS;
    }

    private static void addDownstreamMetadata(
            Map<String, String> snapshot, String name, List<DownstreamCallTracker> calls) {
        String prefix = DOWNSTREAM_PREFIX + name;
        snapshot.put(prefix + CALLS_SUFFIX, Integer.toString(calls.size()));
        snapshot.put(prefix + FAILURES_SUFFIX, Long.toString(failures(calls)));
        snapshot.put(prefix + MAX_MS_SUFFIX,
                Long.toString(calls.stream().mapToLong(DownstreamCallTracker::getLatencyMillis).max().orElse(0)));
        snapshot.put(prefix + TOTAL_MS_SUFFIX,
                Long.toString(calls.stream().mapToLong(DownstreamCallTracker::getLatencyMillis).sum()));
        String errors = calls.stream()
                .map(DownstreamCallTracker::getError)
                .filter(Objects::nonNull)
                .distinct()
                .collect(Collectors.joining("; "));
        if (!errors.isEmpty()) {
            snapshot.put(prefix + ERRORS_SUFFIX, errors);
        }
    }

    private static long failures(List<DownstreamCallTracker> calls) {
        return calls.stream().filter(call -> call.getError() != null).count();
    }

    private static long downstreamWallClockMillis(List<DownstreamCallTracker> calls, long nowMillis) {
        List<DownstreamCallTracker> byStart = new ArrayList<>(calls);
        byStart.sort(Comparator.comparingLong(DownstreamCallTracker::getStartMillis));
        long total = 0;
        long coveredUntil = Long.MIN_VALUE;
        for (DownstreamCallTracker call : byStart) {
            long start = call.getStartMillis();
            long end = call.isDone() ? start + call.getLatencyMillis() : nowMillis;
            if (end > coveredUntil) {
                total += end - Math.max(start, coveredUntil);
                coveredUntil = end;
            }
        }
        return total;
    }
}
