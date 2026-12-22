package org.ocaml4j.core.compiled;

/**
 * A compiled OCaml closure (M15). Closure-converted code (Clambda) addresses a closure's free
 * variables by their word offsets in ocamlopt's closure block, so the block keeps that layout:
 * {@code w} holds each function's {@link Code} at its offset, the words ocamlopt uses for code
 * pointers, closure info and infix headers as null, then the free variables. A closure value is
 * the block seen from one function's offset ({@code base}); {@code code} caches {@code w[base]}.
 */
public class Clo {
    public final Code code;
    public final Object[] w;
    public final int base;
    /**
     * The block seen from each offset, made once (Rt.offset) and shared by those views, as
     * ocamlopt's infix pointers are the same value each time. Races only make extra views.
     */
    Clo[] views;

    public Clo(Object[] w, int base) {
        this.w = w;
        this.base = base;
        this.code = (Code) w[base];
    }

    /**
     * A typed closure: a class ocamljc generates for a closure of one function,
     * whose free variables are fields of their Java types; {@code w} is null and the words below
     * are computed.
     */
    protected Clo(Code code) {
        this.w = null;
        this.base = 0;
        this.code = code;
    }

    /** Free variable at word offset n from this function's position. */
    public Object env(int n) {
        return word(base + n);
    }

    /** The number of words of the closure block (ocamlopt's layout). */
    public int words() {
        return w.length;
    }

    /** Word i of the closure block: a Code, null (closure info, infix header), or a free variable. */
    public Object word(int i) {
        return w[i];
    }

    public void setWord(int i, Object v) {
        w[i] = v;
    }

    /** The closure block's words: w itself, or a copy for a typed closure. */
    public Object[] toWords() {
        if (w != null) return w;
        Object[] a = new Object[words()];
        for (int i = 0; i < a.length; i++) a[i] = word(i);
        return a;
    }

    @Override
    public String toString() {
        return "<fun/" + code.arity + ">";
    }
}
