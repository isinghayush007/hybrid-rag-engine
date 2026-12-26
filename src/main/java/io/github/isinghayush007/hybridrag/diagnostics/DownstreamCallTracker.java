package io.github.isinghayush007.hybridrag.diagnostics;

import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.LongSupplier;

/**
 * The lifecycle of one downstream call. The first failure wins so a response parsing error cannot
 * hide the transport failure that caused it.
 */
public class DownstreamCallTracker {

    private final String name;
    private final LongSupplier clock;
    private final AtomicLong startMillis = new AtomicLong();
    private final AtomicLong endMillis = new AtomicLong();
    private final AtomicReference<String> error = new AtomicReference<>();

    DownstreamCallTracker(String name) {
        this(name, System::currentTimeMillis);
    }

    DownstreamCallTracker(String name, LongSupplier clock) {
        this.name = sanitizeName(name);
        this.clock = clock;
    }

    public void start() {
        startMillis.compareAndSet(0, clock.getAsLong());
    }

    public void end() {
        endMillis.compareAndSet(0, clock.getAsLong());
    }

    public void fail(String failure) {
        if (failure != null) {
            error.compareAndSet(null, ErrorSanitizer.sanitize(failure));
        }
    }

    public String getName() {
        return name;
    }

    public String getError() {
        return error.get();
    }

    public boolean isStarted() {
        return startMillis.get() > 0;
    }

    public boolean isDone() {
        return endMillis.get() > 0;
    }

    public long getStartMillis() {
        return startMillis.get();
    }

    public long getLatencyMillis() {
        long start = startMillis.get();
        if (start == 0) {
            return 0;
        }
        long end = isDone() ? endMillis.get() : clock.getAsLong();
        return Math.max(0, end - start);
    }

    private static String sanitizeName(String name) {
        if (name == null || name.isBlank()) {
            return "unknown";
        }
        return name.replaceAll("[^a-zA-Z0-9_.-]", "_");
    }
}
