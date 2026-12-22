package org.ocaml4j.core.prims;

import java.util.ArrayDeque;
import java.util.Arrays;

import org.ocaml4j.core.Block;
import org.ocaml4j.core.Closure;
import org.ocaml4j.core.Custom;
import org.ocaml4j.core.FloatBlock;
import org.ocaml4j.core.MlError;
import org.ocaml4j.core.MlString;
import org.ocaml4j.core.Primitive;
import org.ocaml4j.core.Tags;
import org.ocaml4j.core.Values;

/** Polymorphic comparison (port of runtime/compare.c). */
public final class ComparePrims {
    private ComparePrims() {}

    static final long UNORDERED = Long.MIN_VALUE;
    private static final long LESS = -1;
    private static final long GREATER = 1;

    private static final class Item {
        final Object v1;
        final Object v2;
        final int size;
        int offset;

        Item(Object v1, Object v2, int size) {
            this.v1 = v1;
            this.v2 = v2;
            this.size = size;
            this.offset = 1;
        }
    }

    private static Object forward(Object v) {
        return ((Block) v).get(0);
    }

    public static long compareVal(Object v1, Object v2, boolean total) {
        // Compare common scalar values without allocating a stack. C2 does not reliably
        // eliminate the allocation in compareBlocks.
        if (v1 instanceof Long l1 && v2 instanceof Long l2) return l1 - l2;
        if (v1 instanceof MlString s1 && v2 instanceof MlString s2) return compareStrings(s1, s2);
        return compareBlocks(v1, v2, total);
    }

    private static long compareStrings(MlString s1, MlString s2) {
        if (s1 == s2) return 0;
        byte[] a = s1.bytes;
        byte[] b = s2.bytes;
        int sharedLength = Math.min(a.length, b.length);
        int result = Arrays.compareUnsigned(a, 0, sharedLength, b, 0, sharedLength);
        if (result < 0) return LESS;
        if (result > 0) return GREATER;
        return (long) a.length - b.length;
    }

    private static long compareBlocks(Object v1, Object v2, boolean total) {
        ArrayDeque<Item> stack = new ArrayDeque<>();
        while (true) {
            long r = compareItem(stack, v1, v2, total);
            if (r != 0) return r;
            // next item
            while (true) {
                Item last = stack.peek();
                if (last == null) return 0;
                if (last.offset >= last.size) {
                    stack.pop();
                    continue;
                }
                v1 = Values.field(last.v1, last.offset);
                v2 = Values.field(last.v2, last.offset);
                last.offset++;
                if (last.offset >= last.size) stack.pop();
                break;
            }
        }
    }

    /** Compares v1 and v2 shallowly; pushes pending fields; returns 0 when equal so far. */
    private static long compareItem(ArrayDeque<Item> stack, Object v1, Object v2, boolean total) {
        while (true) {
            if (v1 == v2 && total) return 0;
            if (v1 instanceof Long l1) {
                if (v2 instanceof Long l2) {
                    return l1 - l2;
                }
                if (v2 instanceof Block b2 && b2.tag == Tags.FORWARD) {
                    v2 = forward(v2);
                    continue;
                }
                if (v2 instanceof Custom c2) {
                    Integer r = c2.compareExt(l1, true);
                    if (r != null) return r;
                }
                return LESS;
            }
            if (v2 instanceof Long) {
                if (v1 instanceof Block b1 && b1.tag == Tags.FORWARD) {
                    v1 = forward(v1);
                    continue;
                }
                if (v1 instanceof Custom c1) {
                    Integer r = c1.compareExt((Long) v2, false);
                    if (r != null) return r;
                }
                return GREATER;
            }
            int t1 = Values.tagOf(v1);
            int t2 = Values.tagOf(v2);
            if (t1 != t2) {
                if (t1 == Tags.FORWARD) {
                    v1 = forward(v1);
                    continue;
                }
                if (t2 == Tags.FORWARD) {
                    v2 = forward(v2);
                    continue;
                }
                if (t1 == Tags.INFIX) t1 = Tags.CLOSURE;
                if (t2 == Tags.INFIX) t2 = Tags.CLOSURE;
                if (t1 != t2) return (long) t1 - t2;
            }
            switch (t1) {
                case Tags.FORWARD:
                    v1 = forward(v1);
                    v2 = forward(v2);
                    continue;
                case Tags.STRING:
                    return compareStrings((MlString) v1, (MlString) v2);
                case Tags.DOUBLE:
                    return compareDoubles((Double) v1, (Double) v2, total);
                case Tags.DOUBLE_ARRAY: {
                    double[] a = ((FloatBlock) v1).toArray();
                    double[] b = ((FloatBlock) v2).toArray();
                    if (a.length != b.length) return (long) a.length - b.length;
                    for (int i = 0; i < a.length; i++) {
                        long r = compareDoubles(a[i], b[i], total);
                        if (r != 0) return r;
                    }
                    return 0;
                }
                case Tags.ABSTRACT:
                    throw MlError.invalidArgument("compare: abstract value");
                case Tags.CLOSURE:
                case Tags.INFIX:
                    throw MlError.invalidArgument("compare: functional value");
                case Tags.CONT:
                    throw MlError.invalidArgument("compare: continuation value");
                case Tags.OBJECT: {
                    long oid1 = (Long) ((Block) v1).get(1);
                    long oid2 = (Long) ((Block) v2).get(1);
                    return oid1 - oid2;
                }
                case Tags.CUSTOM: {
                    Custom c1 = (Custom) v1;
                    Custom c2 = (Custom) v2;
                    if (!c1.identifier().equals(c2.identifier())) {
                        return c1.identifier().compareTo(c2.identifier()) < 0 ? LESS : GREATER;
                    }
                    try {
                        int r = c1.compareTo(c2, total);
                        if (r == org.ocaml4j.core.BigArray.UNORDERED) return UNORDERED;
                        if (r != 0) return r;
                        return 0;
                    } catch (UnsupportedOperationException e) {
                        throw MlError.invalidArgument("compare: abstract value");
                    }
                }
                default: {
                    if (v1 instanceof Closure || v2 instanceof Closure
                            || v1 instanceof org.ocaml4j.core.compiled.Clo || v2 instanceof org.ocaml4j.core.compiled.Clo) {
                        throw MlError.invalidArgument("compare: functional value");
                    }
                    Block b1 = (Block) v1, b2 = (Block) v2;
                    int n1 = b1.size(), n2 = b2.size();
                    if (n1 != n2) return (long) n1 - n2;
                    if (n1 == 0) return 0;
                    if (n1 > 1) stack.push(new Item(v1, v2, n1));
                    v1 = b1.get(0);
                    v2 = b2.get(0);
                    continue;
                }
            }
        }
    }

    private static long compareDoubles(double d1, double d2, boolean total) {
        if (d1 < d2) return LESS;
        if (d1 > d2) return GREATER;
        if (d1 != d2) {
            if (!total) return UNORDERED;
            if (d1 == d1) return GREATER;
            if (d2 == d2) return LESS;
        }
        return 0;
    }

    @Primitive("caml_compare")
    public static Object compare(Object a, Object b) {
        long r = compareVal(a, b, true);
        return r < 0 ? -1L : (r > 0 ? 1L : 0L);
    }

    /** Equivalent to compare(a, b) = 0, including the total ordering of NaNs. */
    public static boolean sameTotal(Object a, Object b) {
        return compareVal(a, b, true) == 0;
    }

    @Primitive("caml_equal")
    public static Object equal(Object a, Object b) {
        return Values.bool(compareVal(a, b, false) == 0);
    }

    @Primitive("caml_notequal")
    public static Object notequal(Object a, Object b) {
        return Values.bool(compareVal(a, b, false) != 0);
    }

    @Primitive("caml_lessthan")
    public static Object lessthan(Object a, Object b) {
        long r = compareVal(a, b, false);
        return Values.bool(r < 0 && r != UNORDERED);
    }

    @Primitive("caml_lessequal")
    public static Object lessequal(Object a, Object b) {
        long r = compareVal(a, b, false);
        return Values.bool(r <= 0 && r != UNORDERED);
    }

    @Primitive("caml_greaterthan")
    public static Object greaterthan(Object a, Object b) {
        return Values.bool(compareVal(a, b, false) > 0);
    }

    @Primitive("caml_greaterequal")
    public static Object greaterequal(Object a, Object b) {
        return Values.bool(compareVal(a, b, false) >= 0);
    }

    @Primitive("caml_int_compare")
    public static Object intCompare(Object a, Object b) {
        return (long) Long.compare((Long) a, (Long) b);
    }

    @Primitive({"caml_string_compare", "caml_bytes_compare"})
    public static Object stringCompare(Object a, Object b) {
        byte[] x = ((MlString) a).bytes;
        byte[] y = ((MlString) b).bytes;
        return (long) Integer.signum(Arrays.compareUnsigned(x, y));
    }

    @Primitive({"caml_string_equal", "caml_bytes_equal"})
    public static Object stringEqual(Object a, Object b) {
        return Values.bool(Arrays.equals(((MlString) a).bytes, ((MlString) b).bytes));
    }

    @Primitive({"caml_string_notequal", "caml_bytes_notequal"})
    public static Object stringNotEqual(Object a, Object b) {
        return Values.bool(!Arrays.equals(((MlString) a).bytes, ((MlString) b).bytes));
    }

    @Primitive({"caml_string_lessthan", "caml_bytes_lessthan"})
    public static Object stringLt(Object a, Object b) {
        return Values.bool(Arrays.compareUnsigned(((MlString) a).bytes, ((MlString) b).bytes) < 0);
    }

    @Primitive({"caml_string_lessequal", "caml_bytes_lessequal"})
    public static Object stringLe(Object a, Object b) {
        return Values.bool(Arrays.compareUnsigned(((MlString) a).bytes, ((MlString) b).bytes) <= 0);
    }

    @Primitive({"caml_string_greaterthan", "caml_bytes_greaterthan"})
    public static Object stringGt(Object a, Object b) {
        return Values.bool(Arrays.compareUnsigned(((MlString) a).bytes, ((MlString) b).bytes) > 0);
    }

    @Primitive({"caml_string_greaterequal", "caml_bytes_greaterequal"})
    public static Object stringGe(Object a, Object b) {
        return Values.bool(Arrays.compareUnsigned(((MlString) a).bytes, ((MlString) b).bytes) >= 0);
    }
}
