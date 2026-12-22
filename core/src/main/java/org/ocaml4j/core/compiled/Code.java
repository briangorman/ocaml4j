package org.ocaml4j.core.compiled;

/**
 * The code of a compiled OCaml function (M15): what a closure's code pointer points to. Generated
 * classes override the entry point for their arity (call1 to call4, or callN above that); the
 * others are never called, since application checks the arity first ({@link Rt#apply2}).
 */
public abstract class Code {
    /** Number of arguments; a tupled function is called with one (the tuple). */
    public final int arity;

    /** If the function is just an equality of its two arguments: of ints, or physical; else 0 (EqualityCode). */
    public final int equality;
    static final int INT_EQUALITY = 1, PHYSICAL_EQUALITY = 2;

    protected Code(int arity) {
        this(arity, 0);
    }

    Code(int arity, int equality) {
        this.arity = arity;
        this.equality = equality;
        CodeTable.register(this);
    }

    /** A Code made at run time (Pap): not a function of the program, not registered. */
    Code(int arity, boolean unregistered) {
        this.arity = arity;
        this.equality = 0;
    }

    private Clo closed;

    /**
     * This function's closure when it has no free variables, made once, as ocamlopt allocates such
     * closures statically. {@code words} is the size of its block (see {@link Clo}).
     */
    public final Clo closed(int words) {
        Clo c = closed; // Clo's fields are final, so a racing reader sees a complete closure
        return c != null ? c : makeClosed(words);
    }

    private synchronized Clo makeClosed(int words) {
        if (closed == null) {
            Object[] w = new Object[words];
            w[0] = this;
            closed = new Clo(w, 0);
        }
        return closed;
    }

    public Object call1(Object a, Clo env) {
        return callN(new Object[] {a}, env);
    }

    public Object call2(Object a, Object b, Clo env) {
        return callN(new Object[] {a, b}, env);
    }

    public Object call3(Object a, Object b, Object c, Clo env) {
        return callN(new Object[] {a, b, c}, env);
    }

    public Object call4(Object a, Object b, Object c, Object d, Clo env) {
        return callN(new Object[] {a, b, c, d}, env);
    }

    /** All arguments at once (args.length == arity). */
    /**
     * The code of a partial application of this function with that many arguments given, or null
     * for the shared Pap. ocamljc overrides it for the functions that make objects.
     */
    public Pap partial(int given) {
        return null;
    }

    public Object callN(Object[] args, Clo env) {
        return switch (args.length) {
            case 1 -> call1(args[0], env);
            case 2 -> call2(args[0], args[1], env);
            case 3 -> call3(args[0], args[1], args[2], env);
            case 4 -> call4(args[0], args[1], args[2], args[3], env);
            default -> throw new IllegalStateException("callN not implemented for arity " + arity);
        };
    }
}
