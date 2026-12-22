package org.ocaml4j.runtime;

import java.util.function.Function;
import java.util.function.Supplier;

import jdk.internal.vm.Continuation;
import jdk.internal.vm.ContinuationScope;

final class ContinuationFiberBackend implements FiberBackend {
    private static final ContinuationScope SCOPE = new ContinuationScope("OCaml fiber");

    private Supplier<Object> action;
    private Object result;
    private final Continuation continuation = new Continuation(SCOPE, () -> result = action.get());

    @Override
    public Object run(Supplier<Object> next) {
        action = next;
        try {
            continuation.run();
            return result;
        } finally {
            action = null;
            result = null;
        }
    }

    @Override
    public Object suspend(Fibers.Suspension suspension, Function<Supplier<Object>, Object> resume) {
        result = suspension;
        Continuation.yield(SCOPE);
        return resume.apply(action);
    }
}
