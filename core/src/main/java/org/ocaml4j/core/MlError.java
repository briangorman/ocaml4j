package org.ocaml4j.core;

/**
 * A predefined OCaml exception raised from Java code that has no access to the
 * running program's exception constructors. The interpreter converts it into
 * the real OCaml exception value at the primitive call site
 * ({@link OCamlRuntime#toOCaml(MlError)}).
 */
public final class MlError extends RuntimeException {
    private static final long serialVersionUID = 1L;

    public enum Kind {
        OUT_OF_MEMORY(0), SYS_ERROR(1), FAILURE(2), INVALID_ARGUMENT(3), END_OF_FILE(4),
        DIVISION_BY_ZERO(5), NOT_FOUND(6), STACK_OVERFLOW(8), SYS_BLOCKED_IO(9);

        /** Index of the exception constructor in the global data. */
        public final int globalIndex;

        Kind(int globalIndex) {
            this.globalIndex = globalIndex;
        }
    }

    public final Kind kind;
    /** Argument for exceptions that carry a string, otherwise null. */
    public final String argument;

    private MlError(Kind kind, String argument) {
        // a Java stack trace only for compiled code recording backtraces (compiled/Backtraces)
        super(argument, null, false, OCamlException.captureJavaTraces);
        this.kind = kind;
        this.argument = argument;
    }

    public static MlError failure(String msg) {
        return new MlError(Kind.FAILURE, msg);
    }

    public static MlError invalidArgument(String msg) {
        return new MlError(Kind.INVALID_ARGUMENT, msg);
    }

    public static MlError sysError(String msg) {
        return new MlError(Kind.SYS_ERROR, msg);
    }

    public static MlError notFound() {
        return new MlError(Kind.NOT_FOUND, null);
    }

    public static MlError endOfFile() {
        return new MlError(Kind.END_OF_FILE, null);
    }

    public static MlError divisionByZero() {
        return new MlError(Kind.DIVISION_BY_ZERO, null);
    }

    public static MlError stackOverflow() {
        return new MlError(Kind.STACK_OVERFLOW, null);
    }

    public static MlError outOfMemory() {
        return new MlError(Kind.OUT_OF_MEMORY, null);
    }

    public static MlError sysBlockedIo() {
        return new MlError(Kind.SYS_BLOCKED_IO, null);
    }
}
