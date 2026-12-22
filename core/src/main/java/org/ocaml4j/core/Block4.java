package org.ocaml4j.core;

/** A block of size 4, or the first 4 fields of a larger one (see Block). */
public sealed class Block4 extends Block3 permits Block5 {
    public Object f3;

    public Block4(int tag, Object f0, Object f1, Object f2, Object f3) {
        super(tag, f0, f1, f2);
        this.f3 = f3;
    }

    @Override
    public int size() {
        return 4;
    }

    @Override
    public Block copy() {
        return new Block4(tag, f0, f1, f2, f3);
    }
}
