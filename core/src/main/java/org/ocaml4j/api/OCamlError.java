package org.ocaml4j.api;

/** An OCaml exception that reached Java through a facade (either backend). */
public class OCamlError extends RuntimeException {
    private final transient Object value;

    /** message: the exception as Printexc prints it; value: the exception (of the program's runtime). */
    public OCamlError(String message, Object value, Throwable cause) {
        super("OCaml exception: " + message, cause);
        this.value = value;
    }

    /** Preserve the original diagnostic and runtime value in a generated subtype. */
    protected OCamlError(OCamlError original) {
        super(original.getMessage(), original);
        value = original.value;
    }

    /** The exception's name, as Printexc prints it without arguments (Not_found, M.Error). */
    public String exceptionName() {
        String m = getMessage().substring("OCaml exception: ".length());
        int paren = m.indexOf('(');
        return (paren < 0 ? m : m.substring(0, paren)).strip();
    }

    /** The OCaml exception value. */
    public Object value() {
        return value;
    }
}
