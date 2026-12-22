package org.ocaml4j.core.compiled;

import java.util.function.Supplier;

/**
 * A tail call deferred to the nearest non-tail call site (bounded trampolining, after Schinz and
 * Odersky, "Tail call elimination on the Java Virtual Machine"). Compiled tail calls are plain
 * JVM calls, but every {@link Rt#TAIL_LIMIT}th one is thrown instead: the frames it unwinds are
 * all waiting to return the result of a tail call, and the non-tail call site that catches it
 * makes the call ({@link Rt#trampoline}). So unbounded tail recursion (mutual recursion, CPS,
 * effect handlers that resume in tail position) runs in bounded stack, as OCaml guarantees.
 */
public final class TailCall extends RuntimeException {
    private static final long serialVersionUID = 1L;
    final transient Supplier<Object> call;

    public TailCall(Supplier<Object> call) {
        super(null, null, false, false);
        this.call = call;
    }
}
