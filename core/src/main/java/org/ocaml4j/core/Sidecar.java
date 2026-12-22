package org.ocaml4j.core;

import java.util.WeakHashMap;

/**
 * What the GC-related runtime attaches to a heap value ({@link Block}, {@link Closure} or
 * {@link Custom}, such as boxed Int64 values): it is
 * reachable only through the value, so it lives exactly as long as the value.
 * It holds the data of ephemerons that have this value as a key. Holding the data from the key
 * gives OCaml's ephemeron semantics on the JVM: the data is alive while the key is, and data that
 * refers to its own key does not keep it alive.
 */
final class Sidecar {
    /** Ephemeron to data; the ephemerons are held weakly. Guarded by this sidecar. */
    WeakHashMap<Ephemeron, Object> ephemeronData;

    /** Whether v can carry a sidecar. */
    static boolean supports(Object v) {
        return (v instanceof Block b && b.size() > 0) || v instanceof Closure || v instanceof Custom;
    }

    /** v's sidecar, created if needed; v must be supported. */
    static Sidecar of(Object v) {
        if (v instanceof Block b) {
            synchronized (b) {
                if (b.sidecar == null) b.sidecar = new Sidecar();
                return b.sidecar;
            }
        }
        if (v instanceof Closure c) {
            synchronized (c) {
                if (c.sidecar == null) c.sidecar = new Sidecar();
                return c.sidecar;
            }
        }
        Custom c = (Custom) v;
        synchronized (c) {
            if (c.sidecar == null) c.sidecar = new Sidecar();
            return c.sidecar;
        }
    }

    static Sidecar peek(Object v) {
        if (v instanceof Block b) return b.sidecar;
        if (v instanceof Closure c) return c.sidecar;
        if (v instanceof Custom c) return c.sidecar;
        return null;
    }
}
