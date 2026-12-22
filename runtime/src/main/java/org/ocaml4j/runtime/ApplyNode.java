package org.ocaml4j.runtime;

import org.ocaml4j.core.Closure;
import org.ocaml4j.core.OCamlException;
import org.ocaml4j.core.OCamlFatalError;
import org.ocaml4j.core.Values;

import com.oracle.truffle.api.CallTarget;
import com.oracle.truffle.api.CompilerDirectives.TruffleBoundary;
import com.oracle.truffle.api.dsl.Cached;
import com.oracle.truffle.api.dsl.Fallback;
import com.oracle.truffle.api.dsl.Specialization;
import com.oracle.truffle.api.nodes.DirectCallNode;
import com.oracle.truffle.api.nodes.IndirectCallNode;
import com.oracle.truffle.api.nodes.Node;

/**
 * A non-tail call site: calls a closure and runs any tail calls it returns
 * (the trampoline). The first call and the trampoline have separate inline
 * caches, so both can become direct, inlinable calls.
 */
final class ApplyNode extends Node {
    @Child private DispatchNode first = ApplyNodeFactory.DispatchNodeGen.create();
    @Child private DispatchNode trampoline = ApplyNodeFactory.DispatchNodeGen.create();

    /** Calls {@code call[0]} with {@code call[1..]} (the calling convention, see TailCall). */
    Object execute(Object[] call) {
        Object r = first.execute(call[0], call);
        while (r instanceof TailCall tc) {
            r = trampoline.execute(tc.call[0], tc.call);
        }
        if (r instanceof FiberResume || r instanceof FiberReperform) return finishFiberTransfer(r);
        // Only a call from the uncompiled loop accepts a raise as a result (CallDepth.raiseByValue).
        if (r instanceof OCamlException e) throw e;
        return r;
    }

    /**
     * A call from FunctionRootNode's uncompiled loop: an exception that a callee in that loop does
     * not handle comes back as the result (an {@link OCamlException}) instead of being thrown,
     * which costs several JVM throws per frame it crosses.
     */
    Object executeInterpreted(Object[] call, CallDepth d) {
        d.raiseByValue = true;
        Object r = first.execute(call[0], call);
        while (r instanceof TailCall tc) {
            d.raiseByValue = true;
            r = trampoline.execute(tc.call[0], tc.call);
        }
        d.raiseByValue = false;
        if (r instanceof FiberResume || r instanceof FiberReperform) return finishFiberTransfer(r);
        return r;
    }

    @TruffleBoundary
    private Object finishFiberTransfer(Object transfer) {
        return program(this).finish(transfer);
    }

    static Program program(Node node) {
        return ((OCamlRoot) node.getRootNode()).program();
    }

    abstract static class DispatchNode extends Node {
        /** Calls f; {@code arguments} is {@code [f, arg1, ..., argN]}. */
        abstract Object execute(Object f, Object[] arguments);

        @Specialization(guards = "f.codePc() == cachedPc", limit = "3")
        static Object direct(Closure f, Object[] arguments,
                             @Cached("f.codePc()") int cachedPc,
                             @Cached("create(lookup($node, cachedPc))") DirectCallNode call) {
            return call.call(arguments);
        }

        @Specialization(replaces = "direct")
        static Object indirect(Closure f, Object[] arguments, @Cached IndirectCallNode call) {
            return call.call(lookupBoundary(call, f.codePc()), arguments);
        }

        @Fallback
        static Object notAFunction(Object f, Object[] args) {
            throw notAFunctionError(f);
        }

        static CallTarget lookup(Node node, int pc) {
            return program(node).target(pc);
        }

        @TruffleBoundary
        static CallTarget lookupBoundary(Node node, int pc) {
            return program(node).target(pc);
        }

        @TruffleBoundary
        static RuntimeException notAFunctionError(Object f) {
            return new OCamlFatalError("apply: not a function: " + Values.debugString(f));
        }
    }
}
