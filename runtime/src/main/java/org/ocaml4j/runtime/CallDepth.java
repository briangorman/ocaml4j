package org.ocaml4j.runtime;

/**
 * Per-thread count of active OCaml calls (and of the stack words they use, below). When it exceeds the
 * limit, OCaml's Stack_overflow is raised before the JVM stack is exhausted: a real JVM
 * StackOverflowError is expensive to unwind (compiled frames deoptimise on a
 * nearly full stack; memory use grew to ~40 GB with a 1 GB stack) and can
 * permanently break classes whose initialisation it interrupts.
 */
final class CallDepth {
    int depth;
    /** Active stack on this thread. The thread's own stack is the default. */
    CallDepth current = this;
    /** Maximum depth for this thread; Integer.MAX_VALUE when unknown (stack size not managed by ocamlj). */
    int limit = Integer.MAX_VALUE;
    /**
     * Stack words in use by calls with large frames (FunctionRootNode.frameWords), counted as ocamlrun
     * counts its stack: the frame's slots and 3 words. Bounded by OCAMLRUNPARAM's l, OCaml's default 128M words (1 GiB) when unset: deep recursion
     * through large frames then raises Stack_overflow as on ocamlrun instead of taking the memory of
     * millions of them (misc/pr7168: 300 locals a frame).
     */
    long words;
    long wordLimit = MAX_WORDS;

    static final long MAX_WORDS = org.ocaml4j.core.OCamlRuntime.runParam('l', 128L << 20);

    /**
     * Direct tail calls (FunctionRootNode, APPTERM) still available on this stack: each one keeps
     * its caller's JVM frame until the callee returns, so their number is bounded; past it, tail
     * calls go back to the trampoline, which then runs with the whole budget again.
     */
    int tailBudget = DIRECT_TAIL_CALLS;
    /**
     * Set by a call from the uncompiled loop (ApplyNode.executeInterpreted) for the function it
     * enters, which clears it on entry: that function may return an exception it does not handle
     * as its result instead of throwing it. False everywhere else.
     */
    boolean raiseByValue;

    /**
     * -Docamlj.directTailCalls=N (default 0: off). Measured (tests/bench/suite/README.md): mutual
     * recursion about 10% faster with 64, but the compiler 20% and boyer 40% slower: every APPTERM
     * becomes a call site that compilations inline, and exceptions unwind through more frames.
     */
    static final int DIRECT_TAIL_CALLS = Integer.getInteger("ocamlj.directTailCalls", 0);
}
