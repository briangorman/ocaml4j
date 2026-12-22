package org.ocaml4j.runtime;

import java.util.function.Function;
import java.util.function.Supplier;

interface FiberBackend {
    Object run(Supplier<Object> action);

    Object suspend(Fibers.Suspension suspension, Function<Supplier<Object>, Object> resume);
}
