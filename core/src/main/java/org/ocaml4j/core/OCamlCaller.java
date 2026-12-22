package org.ocaml4j.core;

/**
 * Calls OCaml closures from Java. Implemented by the execution engine
 * (the Truffle interpreter in runtime/), used by primitives and interop code
 * in core/ that need to call back into OCaml.
 */
public interface OCamlCaller {
    Object apply(Object closure, Object... args);

    /** {@link #apply} with one argument; engines can avoid the array. */
    default Object apply1(Object closure, Object arg) {
        return apply(closure, arg);
    }

    /** {@link #apply} with two arguments; engines can avoid the array. */
    default Object apply2(Object closure, Object arg0, Object arg1) {
        return apply(closure, arg0, arg1);
    }

    /** A raw OCaml backtrace of the current guest frames. */
    default Object currentCallstack(long maxFrames) {
        return Block.atom(0);
    }

    /**
     * Called on a thread created by the runtime (Thread.create) before it runs OCaml code,
     * with the thread's Java stack size, so the engine can bound OCaml call depth on it.
     */
    default void prepareThread(long stackBytes) {
    }

    /**
     * An exception that left the OCaml code of a thread the runtime started (a domain's body),
     * caught there by Java: records its frames in the backtrace buffer, as unwinding to the
     * thread's outermost handler does in OCaml (caml_stash_backtrace). Engines that record
     * backtraces while unwinding need nothing.
     */
    default void uncaught(OCamlException e) {
    }
}
