package org.ocaml4j.core;

/**
 * Approximate OCaml word counts for values allocated by Java primitives and the interpreter
 * (Gc.minor_words and friends).
 *
 * <p>{@link #record} runs in every value constructor, so it is inlined into every compiled
 * allocation site. It must stay tiny: core cannot use {@code @TruffleBoundary}, so anything it
 * calls (a ThreadLocal lookup, an atomic adder) is compiled inline at each site. An earlier
 * per-thread version made compiled OCaml functions up to 50 times larger. The counters are
 * therefore plain static fields: process-wide, not per domain, and updated without
 * synchronization (concurrent updates can be lost). Counting starts when a program first asks
 * for allocation statistics.
 */
public final class GuestAllocations {
    private static final int MAX_MINOR_FIELDS = 256;
    // Not volatile: a thread may start counting slightly late, which the approximation allows.
    static boolean tracking;
    private static long minorWords;
    private static long majorWords;

    private GuestAllocations() {}

    static void record(int fields) {
        if (tracking) {
            if (fields <= MAX_MINOR_FIELDS) minorWords += 1L + fields;
            else majorWords += 1L + fields;
        }
    }

    public static long minorWords() {
        tracking = true;
        return minorWords;
    }

    public static long majorWords() {
        tracking = true;
        return majorWords;
    }

    /** Compiled code (Sys.backend_type = Native): float results of primitives are not boxed. */
    public static boolean unboxedFloats;

    /** Allocates a boxed floating-point result in the bytecode value model. */
    public static double floatResult(double value) {
        if (!unboxedFloats) record(1);
        return value;
    }
}
