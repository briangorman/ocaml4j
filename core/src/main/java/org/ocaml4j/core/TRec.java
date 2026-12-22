package org.ocaml4j.core;

import org.ocaml4j.core.compiled.Rt;

/**
 * A typed record (ocamljc): a record of 2 to 12 fields whose int fields (those its type declares
 * int, char, bool, unit or another immediate type) are {@code long} fields and the others
 * {@code Object} fields, with no other slot. There is one class per layout: up to 8 fields
 * {@code R<n>_<mask>}, n fields, bit k of mask set when field k is a long ({@code l<k>}), clear
 * when it is an Object ({@code o<k>}). The classes are not part of the runtime: ocamljc writes
 * those a program uses into its output (backend/trec_layout.ml, which documents their names and
 * members), except {@link R2_1}, a list cell holding an int, which the runtime's helpers test for.
 * This class is their contract with the runtime. ocamljc computes the layout from the record's declaration, at the allocation
 * and at each access whose record type it knows from the typed tree, so the two agree unless a
 * field's type is abstract at one of them; an access tests for the exact class and falls back to
 * the general helper ({@code Rt.fi<k>}, {@code fm<k>}...) for any other value.
 *
 * <p>The uniform view ({@link Block#get}, {@link Block#set}: compare, hash, Marshal, Obj, the
 * interpreter) boxes and unboxes through {@link #slot} and {@link #setSlot}. Storing anything but
 * an int into a long field (possible only through Obj, and undefined in native OCaml too) raises
 * Invalid_argument and leaves the record unchanged. An Object field holds any value, an int too.
 *
 * <p>{@code go<k>} reads an Object field through a null test, although a field never holds null
 * (the fallback would return it all the same): the JIT then knows the value is not null, which
 * made AWFY Permute's array accesses through the field 15% faster on GraalVM.
 *
 * <p>An Object field can also hold an array without its {@link ArrayBlock}: a bare {@code Object[]},
 * which is not an OCaml value. ocamljc stores one ({@code sr<k>}) only straight from Array.make, and
 * reads one ({@code go<k>}) only to get, set or copy its elements or take its length
 * ({@code Rt.raw*}). Every other read ({@code ga<k>}, and {@link #slot}, so the uniform view) wraps
 * it, and keeps the wrapper in the field: the array is the same value each time. No other object
 * refers to the bare array, so it needs no identity before that.
 *
 * <p>A field declared as an option can likewise hold the {@code x} of {@code Some x} without its
 * block ({@code sp<k>}, {@code bare}): see {@link #opts}. {@code go<k>} reads it only to match it
 * ({@code Rt.some}); every other read makes the block and keeps it in the field, so that the option
 * is the same value each time.
 *
 * <p>Records of 9 to {@link #LARGE} fields: {@code L<p>_<l>} has p Object fields and l long ones, each
 * sort in the record's order, and keeps the layout's mask. Its accessors take the mask, which they
 * test, and the field's index, for the fallback. The digit in an accessor's name, and the bit in
 * opts, is the position among the fields of its sort.
 */
public abstract non-sealed class TRec extends Block {
    /** The largest record with a typed class. */
    public static final int LARGE = 12;

    /**
     * The Object fields that may hold a bare option (bit k for {@code o<k>}): fixed when the record is
     * made, where its type is known. Such a field holds a Long (None), a Block1 (the option itself), or
     * anything else: the x of {@code Some x}, which is therefore never one of these two.
     */
    protected final short opts;

    protected TRec(int tag, int opts) {
        super(tag);
        this.opts = (short) opts;
    }

    /** [Some x] as a field in opts holds it. */
    public static Object bare(Object x) {
        return x instanceof Long || x == null || x.getClass() == Block1.class ? new Block1(0, x) : x;
    }

    /** The option that Object field i, in opts, holds as o: made now, and kept, if o is bare. */
    protected final Object option(int i, Object o) {
        java.lang.invoke.VarHandle field = null;
        while (true) {
            if (o instanceof Long || o == null || o.getClass() == Block1.class) return o;
            if (field == null) field = FIELDS.get(getClass())[i];
            Block1 some = new Block1(0, o);
            Object now = field.compareAndExchange(this, o, (Object) some);
            if (now == o) return some;
            o = now;
        }
    }

    /** Field i as a value: an Object field, or a long field boxed. */
    public abstract Object slot(int i);

    /** Stores v in field i (an int if field i is a long field). */
    public abstract void setSlot(int i, Object v);

    /** The layout's mask: bit k set when field k is a long field. */
    public abstract int mask();

    /** The wrapper of the bare array field i held, now in the field; or what replaced it since. */
    protected final Object wrapped(int i, Object[] raw) {
        java.lang.invoke.VarHandle field = FIELDS.get(getClass())[i];
        while (true) {
            ArrayBlock a = ArrayBlock.wrap(raw);
            // a plain write could undo another thread's store to the field
            Object now = field.compareAndExchange(this, (Object) raw, (Object) a);
            if (now == raw) return a;
            if (!(now instanceof Object[] other)) return now;
            raw = other;
        }
    }

    private static final ClassValue<java.lang.invoke.VarHandle[]> FIELDS = new ClassValue<>() {
        @Override protected java.lang.invoke.VarHandle[] computeValue(Class<?> c) {
            var handles = new java.lang.invoke.VarHandle[LARGE];
            try {
                for (var f : c.getDeclaredFields()) {
                    if (f.getType() == Object.class)
                        handles[Integer.parseInt(f.getName().substring(1))] = java.lang.invoke.MethodHandles.lookup().unreflectVarHandle(f);
                }
            } catch (IllegalAccessException e) {
                throw new ExceptionInInitializerError(e);
            }
            return handles;
        }
    };

    protected static RuntimeException notInt(int i, Object v) {
        return MlError.invalidArgument("a typed record's int field " + i + " cannot hold a non-integer value ("
                + (v == null ? "null" : v.getClass().getSimpleName()) + ")");
    }

    /**
     * A record of 9 fields or more, in the record's order: its Object fields into o and its long
     * ones into n, each in order. False if a value for a long field is not an int, or if the mask
     * does not have as many fields of each sort.
     */
    protected static boolean split(int mask, Object[] f, Object[] o, long[] n) {
        if (Integer.bitCount(mask) != n.length || f.length != o.length + n.length || mask >>> f.length != 0) return false;
        int i = 0, j = 0;
        for (int k = 0; k < f.length; k++) {
            if ((mask >> k & 1) == 0) o[i++] = f[k];
            else if (f[k] instanceof Long x) n[j++] = x;
            else return false;
        }
        return true;
    }

    /** An ordinary block of these fields, bare arrays wrapped (when split fails). */
    protected static Block boxed(int tag, Object[] f) {
        for (int m = 0; m < f.length; m++) f[m] = ArrayBlock.boxed(f[m]);
        return Block.of(tag, f);
    }

    /** A list cell holding an int (2 fields; long fields: 0). */
    public static final class R2_1 extends TRec {
        public long l0; public Object o1;
        public R2_1(int tag, long l0, Object o1) {
            super(tag, 0); this.l0 = l0; this.o1 = o1;
        }
        public R2_1(int tag, int opts, long l0, Object o1) {
            super(tag, opts); this.l0 = l0; this.o1 = o1;
        }
        public static Block of(int tag, Object v0, Object v1) {
            return v0 instanceof Long ? new R2_1(tag, (Long) v0, v1) : Block.of(tag, v0, ArrayBlock.boxed(v1));
        }
        @Override public int size() { return 2; }
        @Override public int mask() { return 1; }
        @Override public Block copy() { return new R2_1(tag, l0, v1()); }
        @Override public Object slot(int i) {
            switch (i) {
                case 0: return Long.valueOf(l0);
                case 1: return v1();
                default: throw new ArrayIndexOutOfBoundsException(i);
            }
        }
        @Override public void setSlot(int i, Object v) {
            switch (i) {
                case 0: if (v instanceof Long x) l0 = x; else throw notInt(i, v); return;
                case 1: o1 = v; return;
                default: throw new ArrayIndexOutOfBoundsException(i);
            }
        }
        public static long gl0(Object x) { return x instanceof R2_1 t ? t.l0 : Rt.fi0(x); }
        public static void sl0(Object x, long v) { if (x instanceof R2_1 t) t.l0 = v; else Rt.seti0(x, v); }
        public static Object go1(Object x) { return x instanceof R2_1 t && t.o1 != null ? t.o1 : Rt.fm1(x); }
        public static void so1(Object x, Object v) { if (x instanceof R2_1 t) t.o1 = v; else Rt.setm1(x, v); }
        public Object v1() { Object o = o1; return o instanceof Object[] a ? wrapped(1, a) : (opts & 2) != 0 ? option(1, o) : o; }
        public static Object ga1(Object x) { return x instanceof R2_1 t && t.o1 != null ? t.v1() : Rt.fm1(x); }
        public static void sp1(Object x, Object v) { if (x instanceof R2_1 t && (t.opts & 2) != 0) t.o1 = bare(v); else so1(x, new Block1(0, v)); }
        public static void sr1(Object x, Object v) { if (x instanceof R2_1 t) t.o1 = v; else Rt.setm1(x, ArrayBlock.boxed(v)); }
    }
}
