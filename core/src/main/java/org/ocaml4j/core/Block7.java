package org.ocaml4j.core;

/** A block of size 7, or the first 7 fields of a larger one (see Block). */
public sealed class Block7 extends Block6 permits Block8 {
    public Object f6;

    public Block7(int tag, Object f0, Object f1, Object f2, Object f3, Object f4, Object f5, Object f6) {
        super(tag, f0, f1, f2, f3, f4, f5);
        this.f6 = f6;
    }

    @Override
    public int size() {
        return 7;
    }

    @Override
    public Block copy() {
        return new Block7(tag, f0, f1, f2, f3, f4, f5, f6);
    }
}
