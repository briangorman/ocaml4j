package org.ocaml4j.core;

/** A block of more than 8 fields made with its size known: fields 8 and up in rest (see Block). */
public final class BlockN extends Block8 {
    public final Object[] rest;

    public BlockN(int tag, Object f0, Object f1, Object f2, Object f3, Object f4, Object f5, Object f6, Object f7,
            Object[] rest) {
        super(tag, f0, f1, f2, f3, f4, f5, f6, f7);
        this.rest = rest;
        if (GuestAllocations.tracking) GuestAllocations.record(8 + rest.length);
    }

    @Override
    public int size() {
        return rest == null ? 8 : 8 + rest.length; // null in Block's constructor
    }

    @Override
    public Block copy() {
        return new BlockN(tag, f0, f1, f2, f3, f4, f5, f6, f7, rest.clone());
    }
}
