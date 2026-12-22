package org.ocaml4j.launcher;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Optional;
import java.util.function.Function;

import org.ocaml4j.core.Block;
import org.ocaml4j.core.FloatBlock;
import org.ocaml4j.core.Int32Box;
import org.ocaml4j.core.Int64Box;
import org.ocaml4j.core.JavaRef;
import org.ocaml4j.core.MlString;
import org.ocaml4j.core.NativeIntBox;
import org.ocaml4j.core.Values;

/**
 * Conversions between Java values and OCaml values, used by the code that `ocamlj` generates for
 * typed Java facades ([java] module). Each conversion follows the OCaml
 * type, which the generator knows: the representation is that of the ocaml4j runtime (int as
 * Long, float as Double, blocks as {@code Block}, float records and float arrays flat).
 */
public final class OCamlValues {
    private OCamlValues() {}

    public static final Object UNIT = Values.UNIT;

    public static Object ofLong(long v) { return v; }
    public static long toLong(Object v) { return (Long) v; }
    public static Object ofDouble(double v) { return v; }
    public static double toDouble(Object v) { return (Double) v; }
    public static Object ofBoolean(boolean v) { return Values.bool(v); }
    public static boolean toBoolean(Object v) { return Values.isTrue(v); }
    public static Object ofChar(char v) {
        if (v > 255) throw new IllegalArgumentException("OCaml char out of range: " + (int) v);
        return (long) v;
    }
    public static char toChar(Object v) { return (char) (long) (Long) v; }
    public static Object ofString(String s) { return new MlString(s.getBytes(StandardCharsets.UTF_8)); }
    public static String toString(Object v) { return new String(((MlString) v).bytes, StandardCharsets.UTF_8); }
    public static Object ofBytes(byte[] b) { return new MlString(b.clone()); }
    public static byte[] toBytes(Object v) { return ((MlString) v).bytes.clone(); }
    public static Object ofInt32(int v) { return new Int32Box(v); }
    public static int toInt32(Object v) { return ((Int32Box) v).value; }
    public static Object ofInt64(long v) { return new Int64Box(v); }
    public static long toInt64(Object v) { return ((Int64Box) v).value; }
    public static Object ofNativeint(long v) { return new NativeIntBox(v); }
    public static long toNativeint(Object v) { return ((NativeIntBox) v).value; }

    /** A Java object as a Jvm.obj (null stays the null object). */
    public static Object ofJava(Object o) { return new JavaRef(o); }
    public static Object toJava(Object v) { return ((JavaRef) v).target; }

    // blocks

    public static Object block(int tag, Object... fields) { return Block.of(tag, fields); }
    public static Object floats(double... fields) { return new FloatBlock(fields.clone()); }
    public static boolean isBlock(Object v) { return !(v instanceof Long); }
    /** Constructor number of a constant constructor (an immediate). */
    public static int constant(Object v) { return (int) (long) (Long) v; }
    public static int tag(Object v) { return Values.tagOf(v); }
    public static Object field(Object v, int i) { return ((Block) v).get(i); }
    public static double floatField(Object v, int i) { return ((FloatBlock) v).get(i); }

    // options and lists

    public static <A> Object ofOptional(Optional<A> o, Function<A, Object> conv) {
        return o.isPresent() ? Block.of(0, conv.apply(o.get())) : Values.UNIT;
    }

    public static <A> Optional<A> toOptional(Object v, Function<Object, A> conv) {
        return v instanceof Block b ? Optional.ofNullable(conv.apply(b.get(0))) : Optional.empty();
    }

    public static <A> Object ofList(List<A> l, Function<A, Object> conv) {
        Object r = Values.UNIT;
        for (int i = l.size() - 1; i >= 0; i--) r = Block.of(0, conv.apply(l.get(i)), r);
        return r;
    }

    public static <A> List<A> toList(Object v, Function<Object, A> conv) {
        List<A> out = new ArrayList<>();
        for (Object l = v; l instanceof Block cell; l = cell.get(1)) out.add(conv.apply(cell.get(0)));
        return Collections.unmodifiableList(out);
    }

    /** An array; float arrays are flat (FloatBlock), as OCaml requires. */
    public static <A> Object ofArray(List<A> l, Function<A, Object> conv, boolean floats) {
        if (floats) {
            double[] d = new double[l.size()];
            for (int i = 0; i < d.length; i++) d[i] = (Double) conv.apply(l.get(i));
            return d.length == 0 ? Block.atom(0) : new FloatBlock(d);
        }
        Object[] f = new Object[l.size()];
        for (int i = 0; i < f.length; i++) f[i] = conv.apply(l.get(i));
        return f.length == 0 ? Block.atom(0) : Block.array(0, f);
    }

    public static <A> List<A> toArrayList(Object v, Function<Object, A> conv) {
        List<A> out = new ArrayList<>();
        if (v instanceof FloatBlock fb) {
            for (double d : fb.toArray()) out.add(conv.apply(d));
        } else {
            for (Object x : ((Block) v).toArray()) out.add(conv.apply(x));
        }
        return Collections.unmodifiableList(out);
    }

    // type variables: the dynamic conversions of OCamlLibrary.call

    /** A value of a type variable from Java: Long, Double, String, Boolean, an opaque handle or any object. */
    public static Object ofAny(Object v) { return OCamlLibrary.toOCaml(v); }

    /** A value of a type variable to Java: int, float, string, a Java object, or an opaque handle. */
    public static Object toAny(Object v) { return OCamlLibrary.toJava(v); }
}
