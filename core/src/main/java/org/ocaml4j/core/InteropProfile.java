package org.ocaml4j.core;

import java.util.Locale;
import java.util.concurrent.atomic.LongAdder;

/** Timings for calls through generated Java bindings, enabled with -Docamlj.profileInterop=true. */
public final class InteropProfile {
    private final LongAdder count = new LongAdder();
    private final LongAdder totalNanos = new LongAdder();
    private final LongAdder javaNanos = new LongAdder();

    public void record(long total, long java) {
        totalNanos.add(total);
        javaNanos.add(java);
        count.increment();
    }

    public String summary() {
        long calls = count.sum();
        if (calls == 0) return "";
        long java = javaNanos.sum();
        return String.format(Locale.ROOT,
                "interop profile: %,d typed calls, %.0f ns/call binding overhead, %.0f ns/call Java invocation%n",
                calls, (double) (totalNanos.sum() - java) / calls, (double) java / calls);
    }
}
