package org.ocaml4j.core;

/** A block of size 8, or the first 8 fields of a larger one (see Block). */
public sealed class Block8 extends Block7 permits BlockN {
    public Object f7;

    public Block8(int tag, Object f0, Object f1, Object f2, Object f3, Object f4, Object f5, Object f6, Object f7) {
        super(tag, f0, f1, f2, f3, f4, f5, f6);
        this.f7 = f7;
    }

    @Override
    public int size() {
        return 8;
    }

    @Override
    public Block copy() {
        return new Block8(tag, f0, f1, f2, f3, f4, f5, f6, f7);
    }
}
