package org.ocaml4j.core;

/**
 * A block over an array: OCaml arrays (of non-floats) and blocks made by size at run time
 * (Obj.new_block, objects), whose fields are read by computed index (see Block).
 *
 * <p>Storage strategy: the elements are in {@link #storage}, a
 * {@code boolean[]} for known flags, a {@code long[]} for ints, else an {@code Object[]}. An array made from an
 * int ({@code Array.make n 0}, an int array literal) starts as {@code long[]}; storing anything
 * else turns it into {@code Object[]} for good ({@code Array.make n None} then {@code Some x}).
 * The change is one write of the field, so a racing reader sees one array or the other, each
 * with the elements written before the change. (A write that races with the change itself can
 * be lost, as OCaml's memory model allows for a data race on one location.)
 *
 * <p>Code that knows an array holds ints (ocamljc's Pintarray accesses) reads the long[]
 * directly; other code goes through {@link #getAt}/{@link #setAt}, which box and unbox.
 */
public final class ArrayBlock extends Block {
    /** boolean[], long[] or Object[]. Incompatible writes widen the storage to Object[]. */
    public Object storage;

    public ArrayBlock(int tag, Object[] fields) {
        super(tag);
        this.storage = fields;
        if (GuestAllocations.tracking) GuestAllocations.record(fields.length);
    }

    public ArrayBlock(int tag, long[] ints) {
        super(tag);
        this.storage = ints;
        if (GuestAllocations.tracking) GuestAllocations.record(ints.length);
    }

    public ArrayBlock(int tag, boolean[] flags) {
        super(tag);
        this.storage = flags;
        if (GuestAllocations.tracking) GuestAllocations.record(flags.length);
    }

    private ArrayBlock(Object[] fields) {
        super(0);
        this.storage = fields;
    }

    /** A new array without its ArrayBlock (see TRec), n > 0. */
    public static Object[] bare(int n, Object init) {
        if (GuestAllocations.tracking) GuestAllocations.record(n);
        return filled(n, init);
    }

    /** The array over a bare one of a typed record (TRec), counted when that was made. */
    static ArrayBlock wrap(Object[] fields) {
        return new ArrayBlock(fields);
    }

    /** A value that may be a bare array (TRec), as an OCaml value. */
    public static Object boxed(Object v) {
        return v instanceof Object[] a ? wrap(a) : v;
    }

    @Override
    public int size() {
        Object s = storage;
        if (s instanceof long[] l) return l.length;
        if (s instanceof boolean[] flags) return flags.length;
        return s == null ? 0 : ((Object[]) s).length; // null in Block's constructor
    }

    public Object getAt(int i) {
        Object s = storage;
        if (s instanceof long[] l) return l[i];
        if (s instanceof boolean[] flags) return flags[i] ? 1L : 0L;
        return ((Object[]) s)[i];
    }

    public void setAt(int i, Object v) {
        Object s = storage;
        if (s instanceof Object[] o) {
            o[i] = v;
        } else if (s instanceof long[] l && v instanceof Long x) {
            l[i] = x;
        } else if (s instanceof boolean[] flags && v instanceof Long x && (x & ~1L) == 0) {
            flags[i] = x != 0;
        } else {
            objects()[i] = v;
        }
    }

    /** The elements as the Object[] that holds them (an array of ints is turned into one). */
    public Object[] objects() {
        Object s = storage;
        if (s instanceof Object[] o) return o;
        synchronized (this) {
            s = storage;
            if (s instanceof Object[] o) return o;
            Object[] o = toArray();
            storage = o;
            return o;
        }
    }

    @Override
    public Object[] toArray() {
        Object s = storage;
        if (s instanceof long[] l) {
            Object[] o = new Object[l.length];
            for (int i = 0; i < l.length; i++) o[i] = l[i];
            return o;
        }
        if (s instanceof boolean[] flags) {
            Object[] o = new Object[flags.length];
            for (int i = 0; i < flags.length; i++) o[i] = flags[i] ? 1L : 0L;
            return o;
        }
        return ((Object[]) s).clone();
    }

    @Override
    public Block copy() {
        Object s = storage;
        if (s instanceof boolean[] flags) return new ArrayBlock(tag, flags.clone());
        return s instanceof long[] l ? new ArrayBlock(tag, l.clone()) : new ArrayBlock(tag, ((Object[]) s).clone());
    }

    /**
     * A new array of n references to x. The usual sizes of small buffers are literals: the JIT then
     * sees stores that initialise a new object, which need no GC barrier, where a loop has one per
     * element.
     */
    public static Object[] filled(int n, Object x) {
        switch (n) {
            case 1: return new Object[] {x};
            case 2: return new Object[] {x, x};
            case 3: return new Object[] {x, x, x};
            case 4: return new Object[] {x, x, x, x};
            case 5: return new Object[] {x, x, x, x, x};
            case 6: return new Object[] {x, x, x, x, x, x};
            case 7: return new Object[] {x, x, x, x, x, x, x};
            case 8: return new Object[] {x, x, x, x, x, x, x, x};
            case 9: return new Object[] {x, x, x, x, x, x, x, x, x};
            case 10: return new Object[] {x, x, x, x, x, x, x, x, x, x};
            case 11: return new Object[] {x, x, x, x, x, x, x, x, x, x, x};
            case 12: return new Object[] {x, x, x, x, x, x, x, x, x, x, x, x};
            case 13: return new Object[] {x, x, x, x, x, x, x, x, x, x, x, x, x};
            case 14: return new Object[] {x, x, x, x, x, x, x, x, x, x, x, x, x, x};
            case 15: return new Object[] {x, x, x, x, x, x, x, x, x, x, x, x, x, x, x};
            case 16: return new Object[] {x, x, x, x, x, x, x, x, x, x, x, x, x, x, x, x};
            case 20: return new Object[] {x, x, x, x, x, x, x, x, x, x, x, x, x, x, x, x, x, x, x, x};
            default:
                Object[] a = new Object[n];
                java.util.Arrays.fill(a, x);
                return a;
        }
    }

    /** An array of these elements: over a long[] if they are all ints. */
    public static ArrayBlock of(int tag, Object[] elems) {
        for (Object e : elems) {
            if (!(e instanceof Long)) return new ArrayBlock(tag, elems);
        }
        long[] l = new long[elems.length];
        for (int i = 0; i < l.length; i++) l[i] = (Long) elems[i];
        return new ArrayBlock(tag, l);
    }
}
