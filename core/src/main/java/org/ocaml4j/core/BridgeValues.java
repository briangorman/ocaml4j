package org.ocaml4j.core;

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

import org.ocaml4j.api.OCamlBridge;
import org.ocaml4j.api.Opaque;

/**
 * The conversions of an {@link OCamlBridge} (generated Java facades), on this
 * runtime's representation: int as Long, float as Double, blocks as {@code Block}, float records
 * and float arrays flat. The interpreter's bridge (the launcher's) and compiled code's
 * (compiled.CompiledBridge) add the calls.
 */
public abstract class BridgeValues implements OCamlBridge {


    @Override
    public Object unit() { return Values.UNIT; }

    @Override public Object ofLong(long v) { return v; }
    @Override public long toLong(Object v) { return (Long) v; }
    @Override public Object ofDouble(double v) { return v; }
    @Override public double toDouble(Object v) { return (Double) v; }
    @Override public Object ofBoolean(boolean v) { return Values.bool(v); }
    @Override public boolean toBoolean(Object v) { return Values.isTrue(v); }
    @Override public Object ofChar(char v) {
        if (v > 255) throw new IllegalArgumentException("OCaml char out of range: " + (int) v);
        return (long) v;
    }
    @Override public char toChar(Object v) { return (char) (long) (Long) v; }
    @Override public Object ofString(String s) { return new MlString(s.getBytes(StandardCharsets.UTF_8)); }
    @Override public String toString(Object v) { return new String(((MlString) v).bytes, StandardCharsets.UTF_8); }
    @Override public Object ofBytes(byte[] b) { return new MlString(b.clone()); }
    @Override public byte[] toBytes(Object v) { return ((MlString) v).bytes.clone(); }
    @Override public Object ofInt32(int v) { return new Int32Box(v); }
    @Override public int toInt32(Object v) { return ((Int32Box) v).value; }
    @Override public Object ofInt64(long v) { return new Int64Box(v); }
    @Override public long toInt64(Object v) { return ((Int64Box) v).value; }
    @Override public Object ofNativeint(long v) { return new NativeIntBox(v); }
    @Override public long toNativeint(Object v) { return ((NativeIntBox) v).value; }

    /** A Java object as a Jvm.obj (null stays the null object). */
    @Override public Object ofJava(Object o) { return new JavaRef(o); }
    @Override public Object toJava(Object v) { return ((JavaRef) v).target; }

    // blocks

    @Override public Object block(int tag, Object... fields) { return Block.of(tag, fields); }
    @Override public Object floats(double... fields) { return new FloatBlock(fields.clone()); }
    @Override public boolean isBlock(Object v) { return !(v instanceof Long); }
    /** Constructor number of a constant constructor (an immediate). */
    @Override public int constant(Object v) { return (int) (long) (Long) v; }
    @Override public int tag(Object v) { return Values.tagOf(v); }
    @Override public Object field(Object v, int i) { return ((Block) v).get(i); }
    @Override public double floatField(Object v, int i) { return ((FloatBlock) v).get(i); }

    // options and lists

    @Override public <A> Object ofOptional(Optional<A> o, Function<A, Object> conv) {
        return o.isPresent() ? Block.of(0, conv.apply(o.get())) : Values.UNIT;
    }

    @Override public <A> Optional<A> toOptional(Object v, Function<Object, A> conv) {
        return v instanceof Block b ? Optional.ofNullable(conv.apply(b.get(0))) : Optional.empty();
    }

    @Override public <A> Object ofList(List<A> l, Function<A, Object> conv) {
        Object r = Values.UNIT;
        for (int i = l.size() - 1; i >= 0; i--) r = Block.of(0, conv.apply(l.get(i)), r);
        return r;
    }

    @Override public <A> List<A> toList(Object v, Function<Object, A> conv) {
        List<A> out = new ArrayList<>();
        for (Object l = v; l instanceof Block cell; l = cell.get(1)) out.add(conv.apply(cell.get(0)));
        return Collections.unmodifiableList(out);
    }

    /** An array; float arrays are flat (FloatBlock), as OCaml requires. */
    @Override public <A> Object ofArray(List<A> l, Function<A, Object> conv, boolean floats) {
        if (floats) {
            double[] d = new double[l.size()];
            for (int i = 0; i < d.length; i++) d[i] = (Double) conv.apply(l.get(i));
            return d.length == 0 ? Block.atom(0) : new FloatBlock(d);
        }
        Object[] f = new Object[l.size()];
        for (int i = 0; i < f.length; i++) f[i] = conv.apply(l.get(i));
        return f.length == 0 ? Block.atom(0) : Block.array(0, f);
    }

    @Override public <A> List<A> toArrayList(Object v, Function<Object, A> conv) {
        List<A> out = new ArrayList<>();
        if (v instanceof FloatBlock fb) {
            for (double d : fb.toArray()) out.add(conv.apply(d));
        } else {
            for (Object x : ((Block) v).toArray()) out.add(conv.apply(x));
        }
        return Collections.unmodifiableList(out);
    }

    // type variables: dynamic conversions

    /** A value of a type variable from Java: Long, Double, String, Boolean, an opaque handle or any object. */
    @Override public Object ofAny(Object v) { return dynamicToOCaml(v); }

    /** A value of a type variable to Java: int, float, string, a Java object, or an opaque handle. */
    @Override public Object toAny(Object v) { return dynamicToJava(v); }

    /** A Java value as OCaml, dynamically: Long, Double, String, Boolean, an Opaque handle, or any object. */
    public static Object dynamicToOCaml(Object v) {
        if (v == null) return Values.UNIT;
        if (v instanceof Long || v instanceof Integer || v instanceof Short || v instanceof Byte) {
            return ((Number) v).longValue();
        }
        if (v instanceof Double || v instanceof Float) return ((Number) v).doubleValue();
        if (v instanceof String s) return new MlString(s.getBytes(StandardCharsets.UTF_8));
        if (v instanceof Boolean b) return Values.bool(b);
        if (v instanceof Opaque o) return o.value();
        return new JavaRef(v);
    }

    /** An OCaml value as Java, dynamically: int, float, string, a Java object, or an Opaque handle. */
    public static Object dynamicToJava(Object v) {
        if (v instanceof Long || v instanceof Double) return v;
        if (v instanceof MlString s) return new String(s.bytes, StandardCharsets.UTF_8);
        if (v instanceof JavaRef r) return r.target;
        return new Opaque(v);
    }
}
