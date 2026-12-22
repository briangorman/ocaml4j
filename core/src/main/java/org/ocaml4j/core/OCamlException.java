package org.ocaml4j.core;

/**
 * An OCaml exception in flight. The payload is the OCaml exception value.
 * No Java stack trace is captured (OCaml exceptions are used for control flow), except for
 * compiled code recording backtraces, which reads them (compiled/Backtraces).
 */
public final class OCamlException extends RuntimeException {
    private static final long serialVersionUID = 1L;
    public final transient Object value;
    public final boolean recordBacktrace;
    /** Raised by a re-raise (Raise_reraise): continues the backtrace being recorded. */
    public boolean reraise;
    /** Whether exceptions capture Java stack traces: compiled code with backtraces recorded. */
    public static volatile boolean captureJavaTraces;

    public OCamlException(Object value) {
        this(value, true);
    }

    public OCamlException(Object value, boolean recordBacktrace) {
        super(null, null, false, recordBacktrace && captureJavaTraces);
        this.value = value;
        this.recordBacktrace = recordBacktrace;
    }

    @Override
    public String getMessage() {
        return Printexc.format(value);
    }
}
