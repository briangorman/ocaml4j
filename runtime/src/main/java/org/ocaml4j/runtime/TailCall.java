package org.ocaml4j.runtime;

import org.ocaml4j.core.Closure;

/**
 * A pending tail call, returned by a function instead of a result. It holds
 * the call's Truffle arguments, {@code [closure, arg1, ..., argN]}, the calling convention of
 * every OCaml function ({@link FunctionRootNode}): one array per call, built by the caller.
 */
final class TailCall {
    final Object[] call;

    TailCall(Object[] call) {
        this.call = call;
    }

    TailCall(Closure closure, Object[] args) {
        this(arguments(closure, args));
    }

    Closure closure() {
        return (Closure) call[0];
    }

    /** The Truffle arguments for calling f with args. */
    static Object[] arguments(Object f, Object[] args) {
        Object[] call = new Object[args.length + 1];
        call[0] = f;
        System.arraycopy(args, 0, call, 1, args.length);
        return call;
    }
}
