package org.ocaml4j.api;

/** An OCaml value with no Java counterpart (from OCamlBridge.toAny); it can be passed back to OCaml. */
public final class Opaque {
    private final Object value;

    public Opaque(Object value) {
        this.value = value;
    }

    /** The OCaml value (of the runtime that made it). */
    public Object value() {
        return value;
    }

    /** Whether the value is OCaml's unit (or another constant constructor with this number). */
    public boolean isConstant(long n) {
        return value instanceof Long l && l == n;
    }

    @Override
    public String toString() {
        return value instanceof Long ? "<OCaml constant " + value + ">" : "<OCaml value>";
    }
}
