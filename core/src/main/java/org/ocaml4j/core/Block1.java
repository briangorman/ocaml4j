package org.ocaml4j.core;

/** A block of size 1, or the first 1 fields of a larger one (see Block). */
public sealed class Block1 extends Block permits Block2 {
    public Object f0;

    public Block1(int tag, Object f0) {
        super(tag);
        this.f0 = f0;
    }

    @Override
    public int size() {
        return 1;
    }

    @Override
    public Block copy() {
        return new Block1(tag, f0);
    }
}
