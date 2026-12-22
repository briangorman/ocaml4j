package org.ocaml4j.core;

/**
 * A closure value: a view of a {@link ClosureBlock} starting at field
 * {@code base}. Field n of the closure (ENVACC n) is block field base+n.
 */
public final class Closure {
    public ClosureBlock block;
    public int base;
    /** Ephemeron data attached to this closure, or null (see Sidecar). */
    Sidecar sidecar;

    public Closure(ClosureBlock block, int base) {
        this.block = block;
        this.base = base;
    }

    /** Creates a closure for a single function: fields [code; closinfo; env...]. */
    public static Closure single(int pc, Object[] env) {
        Object[] f = new Object[2 + env.length];
        f[0] = new CodePointer(pc);
        f[1] = closinfo(0, 2);
        System.arraycopy(env, 0, f, 2, env.length);
        return new ClosureBlock(f, 1).closures[0];
    }

    public static Long closinfo(int arity, int startEnv) {
        return ((long) arity << 55) | startEnv;
    }

    public int codePc() {
        return ((CodePointer) block.get(base)).pc();
    }

    public Object field(int n) {
        return block.get(base + n);
    }

    public void setField(int n, Object v) {
        block.set(base + n, v);
    }

    /** The closure at relative offset {@code delta} fields (OFFSETCLOSURE). */
    public Closure offset(int delta) {
        return block.closures[(base + delta) / 3];
    }

    /** Number of fields visible from this closure (Wosize_val). */
    public int size() {
        return block.size() - base;
    }

    @Override
    public String toString() {
        return "<fun@" + codePc() + ">";
    }
}
