package org.ocaml4j.core;

/** Thrown by {@code exit}: unwinds to the top level, which ends the program. */
public final class OCamlExit extends RuntimeException {
    private static final long serialVersionUID = 1L;
    public final int status;

    public OCamlExit(int status) {
        super(null, null, false, false);
        this.status = status;
    }
}
