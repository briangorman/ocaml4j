package org.ocaml4j.core.compiled;


/**
 * Code of a partial application: w = [this, f, a1 .. ak]; the remaining arguments complete it.
 * ocamljc subclasses it for the functions that make objects (Code.partial), whose subclass calls
 * the function directly.
 */
public class Pap extends Code {
    private static final Pap[] SHARED = new Pap[16];

    static {
        for (int i = 1; i < SHARED.length; i++) SHARED[i] = new Pap(i);
    }

    protected Pap(int remaining) {
        super(remaining, true);
    }

    /** The code of a partial application with that many arguments left (stateless: shared). */
    static Pap of(int remaining) {
        return remaining < SHARED.length ? SHARED[remaining] : new Pap(remaining);
    }

    // A partial application of an arity-2..4 function completed by its remaining arguments calls
    // the function's callK directly, without an argument array (new for objects: a class's
    // constructor is its init function applied to its environment). Otherwise callN.

    @Override
    public Object call1(Object a, Clo env) {
        Object[] w = env.w;
        if (w[1] instanceof Clo f && f.code.arity == w.length - 1) {
            switch (w.length) {
                case 3: return f.code.call2(w[2], a, f);
                case 4: return f.code.call3(w[2], w[3], a, f);
                case 5: return f.code.call4(w[2], w[3], w[4], a, f);
                default: break;
            }
        }
        return callN(new Object[] {a}, env);
    }

    @Override
    public Object call2(Object a, Object b, Clo env) {
        Object[] w = env.w;
        if (w[1] instanceof Clo f && f.code.arity == w.length) {
            switch (w.length) {
                case 3: return f.code.call3(w[2], a, b, f);
                case 4: return f.code.call4(w[2], w[3], a, b, f);
                default: break;
            }
        }
        return callN(new Object[] {a, b}, env);
    }

    @Override
    public Object call3(Object a, Object b, Object c, Clo env) {
        Object[] w = env.w;
        if (w.length == 3 && w[1] instanceof Clo f && f.code.arity == 4) return f.code.call4(w[2], a, b, c, f);
        return callN(new Object[] {a, b, c}, env);
    }

    @Override
    public Object call4(Object a, Object b, Object c, Object d, Clo env) {
        return callN(new Object[] {a, b, c, d}, env);
    }

    @Override
    public Object callN(Object[] args, Clo env) {
        Object[] w = env.w;
        int k = w.length - 2;
        Object[] all = new Object[k + args.length];
        System.arraycopy(w, 2, all, 0, k);
        System.arraycopy(args, 0, all, k, args.length);
        return Rt.applyN(w[1], all);
    }
}
