package org.ocaml4j.core;

/** A block of size 3, or the first 3 fields of a larger one (see Block). */
public sealed class Block3 extends Block2 permits Block4 {
    public Object f2;

    public Block3(int tag, Object f0, Object f1, Object f2) {
        super(tag, f0, f1);
        this.f2 = f2;
    }

    @Override
    public int size() {
        return 3;
    }

    @Override
    public Block copy() {
        return new Block3(tag, f0, f1, f2);
    }
}
