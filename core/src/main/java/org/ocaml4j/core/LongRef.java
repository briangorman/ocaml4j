package org.ocaml4j.core;

/** A one-field mutable block made by ocamljc with an immediate integer shape. */
public final class LongRef extends Block {
    private static final Object UNBOXED = new Object();
    private long value;
    // Obj (or polymorphic code) can store a non-int. After that this cell holds boxed values.
    private Object boxed = UNBOXED;

    public LongRef(int tag, long value) {
        super(tag);
        this.value = value;
    }

    @Override
    public int size() {
        return 1;
    }

    public long getLong() {
        Object current = boxed;
        return current == UNBOXED ? value : (Long) current;
    }

    public void setLong(long next) {
        if (boxed == UNBOXED) value = next;
        else boxed = next;
    }

    public void offset(long delta) {
        Object current = boxed;
        if (current == UNBOXED) {
            long next = value + delta;
            value = (next << 1) >> 1;
        } else {
            long next = (Long) current + delta;
            boxed = (next << 1) >> 1;
        }
    }

    Object getValue() {
        Object current = boxed;
        return current == UNBOXED ? Long.valueOf(value) : current;
    }

    void setValue(Object next) {
        if (next instanceof Long l && boxed == UNBOXED) value = l;
        else boxed = next;
    }

    @Override
    public Block copy() {
        Object current = boxed;
        LongRef result = new LongRef(tag, current == UNBOXED ? value : 0L);
        result.boxed = current;
        return result;
    }
}
