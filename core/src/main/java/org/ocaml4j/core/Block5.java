package org.ocaml4j.core;

/** A block of size 5, or the first 5 fields of a larger one (see Block). */
public sealed class Block5 extends Block4 permits Block6 {
    public Object f4;

    public Block5(int tag, Object f0, Object f1, Object f2, Object f3, Object f4) {
        super(tag, f0, f1, f2, f3);
        this.f4 = f4;
    }

    @Override
    public int size() {
        return 5;
    }

    @Override
    public Block copy() {
        return new Block5(tag, f0, f1, f2, f3, f4);
    }
}
