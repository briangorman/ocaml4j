package org.ocaml4j.core;

/**
 * An ordinary OCaml block: records, tuples, variants with arguments, arrays of non-floats,
 * exceptions, objects, lazy values. The tag is mutable because Lazy and Obj.with_tag-style
 * operations change it at runtime.
 *
 * <p>Layout: a block made with a known size of at most 8 is a {@link Block1} ...
 * {@link Block8}, which form a prefix chain: {@code Block2 extends Block1} and so on, field k
 * being declared in {@code Block{k+1}}. Reading field k of any such block is then a supertype
 * check and a field load ({@code x instanceof Block3 b ? b.f2 : ...}), with no array and no
 * virtual call. {@link BlockN} extends Block8 with the fields from 8 on in an array (large
 * records, modules). Arrays, and blocks made by size at run time, are {@link ArrayBlock}s.
 * Records with unboxed int fields made by ocamljc are {@link TRec}s, one class per layout (which
 * fields are longs), outside the prefix chain.
 *
 * <p>{@link #get} and {@link #set} work on every block; they are final, so that the interpreter
 * (which reads a field with a constant index) folds them to one cast.
 */
public abstract sealed class Block permits Block0, Block1, ArrayBlock, LongRef, TRec {
    public short tag; // a byte's range; short leaves TRec room for its opts
    /** Ephemeron data attached to this block, or null (see Sidecar). */
    Sidecar sidecar;

    private static final Block[] ATOMS = new Block[256];

    static {
        for (int i = 0; i < 256; i++) {
            ATOMS[i] = new Block0(i);
        }
    }

    Block(int tag) {
        this.tag = (short) tag;
        // Gc counters: size() is a constant of the class, except for the two below, which record
        // themselves once their arrays are set
        if (GuestAllocations.tracking && !(this instanceof ArrayBlock) && !(this instanceof BlockN)) {
            GuestAllocations.record(size());
        }
    }

    /** The shared zero-sized block for a tag (Atom(tag) in the C runtime). */
    public static Block atom(int tag) {
        return ATOMS[tag];
    }

    /** A block with these fields, of the class for its size (the array is not kept). */
    public static Block of(int tag, Object... f) {
        return switch (f.length) {
            case 0 -> new Block0(tag);
            case 1 -> new Block1(tag, f[0]);
            case 2 -> new Block2(tag, f[0], f[1]);
            case 3 -> new Block3(tag, f[0], f[1], f[2]);
            case 4 -> new Block4(tag, f[0], f[1], f[2], f[3]);
            case 5 -> new Block5(tag, f[0], f[1], f[2], f[3], f[4]);
            case 6 -> new Block6(tag, f[0], f[1], f[2], f[3], f[4], f[5]);
            case 7 -> new Block7(tag, f[0], f[1], f[2], f[3], f[4], f[5], f[6]);
            case 8 -> new Block8(tag, f[0], f[1], f[2], f[3], f[4], f[5], f[6], f[7]);
            default -> new BlockN(tag, f[0], f[1], f[2], f[3], f[4], f[5], f[6], f[7],
                    java.util.Arrays.copyOfRange(f, 8, f.length));
        };
    }

    /**
     * A block of that size whose kind is not known (unmarshalled, made by C code, a let rec dummy):
     * its fields null, to be filled. Up to 8 fields it is of the prefix chain (records and variants
     * are the usual small blocks), above that an ArrayBlock (arrays are the usual large ones).
     */
    public static Block sized(int tag, int size) {
        if (size == 0) return new Block0(tag);
        return size <= 8 ? of(tag, new Object[size]) : new ArrayBlock(tag, new Object[size]);
    }

    /** An array (or a block made by size at run time) over these fields (kept, not copied). */
    public static ArrayBlock array(int tag, Object[] fields) {
        return new ArrayBlock(tag, fields);
    }

    public abstract int size();

    // get and set are kept small, so that the JIT inlines them where a block's class is not known
    // (Obj.field, polymorphic arrays): a cast per field, whose failure (an index past the block's
    // size) is the array's own exception.

    public final Object get(int i) {
        if (this instanceof ArrayBlock a) return a.storage instanceof Object[] o ? o[i] : a.getAt(i);
        switch (i) {
            case 0: return this instanceof Block1 b ? b.f0 : other(0);
            case 1: return this instanceof Block2 b ? b.f1 : other(1);
            case 2: return this instanceof Block3 b ? b.f2 : other(2);
            case 3: return this instanceof Block4 b ? b.f3 : other(3);
            case 4: return this instanceof Block5 b ? b.f4 : other(4);
            case 5: return this instanceof Block6 b ? b.f5 : other(5);
            case 6: return this instanceof Block7 b ? b.f6 : other(6);
            case 7: return this instanceof Block8 b ? b.f7 : other(7);
            default: return this instanceof BlockN b ? b.rest[i - 8] : other(i);
        }
    }

    /** Field i of a block outside the prefix chain: a typed record's, a ref cell's, or none. */
    private Object other(int i) {
        if (this instanceof TRec t) return t.slot(i);
        if (i == 0 && this instanceof LongRef r) return r.getValue();
        throw new ArrayIndexOutOfBoundsException(i);
    }

    public final void set(int i, Object v) {
        if (this instanceof ArrayBlock a) {
            if (a.storage instanceof Object[] o) o[i] = v;
            else a.setAt(i, v);
            return;
        }
        switch (i) {
            case 0: if (this instanceof Block1 b) b.f0 = v; else setOther(0, v); return;
            case 1: if (this instanceof Block2 b) b.f1 = v; else setOther(1, v); return;
            case 2: if (this instanceof Block3 b) b.f2 = v; else setOther(2, v); return;
            case 3: if (this instanceof Block4 b) b.f3 = v; else setOther(3, v); return;
            case 4: if (this instanceof Block5 b) b.f4 = v; else setOther(4, v); return;
            case 5: if (this instanceof Block6 b) b.f5 = v; else setOther(5, v); return;
            case 6: if (this instanceof Block7 b) b.f6 = v; else setOther(6, v); return;
            case 7: if (this instanceof Block8 b) b.f7 = v; else setOther(7, v); return;
            default: if (this instanceof BlockN b) b.rest[i - 8] = v; else setOther(i, v);
        }
    }

    private void setOther(int i, Object v) {
        if (this instanceof TRec t) t.setSlot(i, v);
        else if (i == 0 && this instanceof LongRef r) r.setValue(v);
        else throw new ArrayIndexOutOfBoundsException(i);
    }

    /** The fields, as a new array. */
    public Object[] toArray() {
        Object[] a = new Object[size()];
        for (int i = 0; i < a.length; i++) a[i] = get(i);
        return a;
    }

    /** A copy: the same class, tag and fields (Obj.dup). */
    public abstract Block copy();

    /** A copy with another tag (Obj.with_tag). */
    public Block withTag(int newTag) {
        Block c = copy();
        c.tag = (short) newTag;
        return c;
    }

    /** Copies the fields of src (of the same size) into this block (caml_update_dummy). */
    public void copyFrom(Block src) {
        for (int i = 0, n = size(); i < n; i++) set(i, src.get(i));
    }

    @Override
    public String toString() {
        return Values.debugString(this);
    }
}
