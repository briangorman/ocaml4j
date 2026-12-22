package org.ocaml4j.core;

/** A block of size 6, or the first 6 fields of a larger one (see Block). */
public sealed class Block6 extends Block5 permits Block7 {
    public Object f5;

    public Block6(int tag, Object f0, Object f1, Object f2, Object f3, Object f4, Object f5) {
        super(tag, f0, f1, f2, f3, f4);
        this.f5 = f5;
    }

    @Override
    public int size() {
        return 6;
    }

    @Override
    public Block copy() {
        return new Block6(tag, f0, f1, f2, f3, f4, f5);
    }
}
