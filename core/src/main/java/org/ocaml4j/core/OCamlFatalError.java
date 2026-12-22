package org.ocaml4j.core;

/** A runtime failure that OCaml code cannot catch (unimplemented primitive, bad bytecode, ...). */
public final class OCamlFatalError extends RuntimeException {
    private static final long serialVersionUID = 1L;

    public OCamlFatalError(String message) {
        super(message);
    }

    public OCamlFatalError(String message, Throwable cause) {
        super(message, cause);
    }
}
