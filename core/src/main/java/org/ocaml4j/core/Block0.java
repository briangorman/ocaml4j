package org.ocaml4j.core;

/** A block of size 0 (an atom; see Block). */
public final class Block0 extends Block {
    Block0(int tag) {
        super(tag);
    }

    @Override
    public int size() {
        return 0;
    }

    @Override
    public Block copy() {
        return new Block0(tag);
    }
}
