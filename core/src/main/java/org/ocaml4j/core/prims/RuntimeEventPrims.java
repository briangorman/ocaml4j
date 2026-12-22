package org.ocaml4j.core.prims;

import java.util.concurrent.atomic.AtomicInteger;

import org.ocaml4j.core.Block;
import org.ocaml4j.core.MlError;
import org.ocaml4j.core.MlString;
import org.ocaml4j.core.OCamlRuntime;
import org.ocaml4j.core.Primitive;
import org.ocaml4j.core.Values;

/** User event registration with the runtime-events recorder inactive. */
public final class RuntimeEventPrims {
    private RuntimeEventPrims() {}

    @Primitive("caml_ml_runtime_events_are_active")
    public static Object active(Object unit) {
        return Values.FALSE;
    }

    @Primitive("caml_ml_runtime_events_path")
    public static Object path(Object unit) {
        return Values.UNIT; // None: the recorder is never started
    }

    @Primitive({"caml_ml_runtime_current_timestamp", "caml_ml_runtime_current_timestamp_unboxed"})
    public static Object currentTimestamp(Object unit) {
        return new org.ocaml4j.core.Int64Box(System.nanoTime());
    }

    @Primitive("caml_runtime_events_user_register")
    public static Object register(OCamlRuntime rt, Object name, Object tag, Object type) {
        AtomicInteger nextId = (AtomicInteger) rt.namedValues.computeIfAbsent(
                "ocaml4j.runtime_events.next_id", key -> new AtomicInteger());
        int id = nextId.getAndIncrement();
        if (id > 8192) {
            throw MlError.invalidArgument("Runtime_events.User.register: maximum number of custom events exceeded");
        }
        byte[] bytes = ((MlString) name).bytes;
        if (bytes.length > 127) {
            throw MlError.invalidArgument("Runtime_events.User.register: maximum length for event name exceeded");
        }
        for (byte b : bytes) {
            if (b == 0) throw MlError.invalidArgument("Runtime_events.User.register: event name has null characters");
        }
        return Block.of(0, (long) id, name, type, tag);
    }

    @Primitive("caml_runtime_events_user_write")
    public static Object write(Object buffer, Object event, Object payload) {
        return Values.UNIT;
    }
}
