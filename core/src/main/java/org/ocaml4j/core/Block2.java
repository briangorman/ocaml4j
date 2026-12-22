package org.ocaml4j.core;

/** A block of size 2, or the first 2 fields of a larger one (see Block). */
public sealed class Block2 extends Block1 permits Block3 {
    public Object f1;

    public Block2(int tag, Object f0, Object f1) {
        super(tag, f0);
        this.f1 = f1;
    }

    @Override
    public int size() {
        return 2;
    }

    @Override
    public Block copy() {
        return new Block2(tag, f0, f1);
    }
}
