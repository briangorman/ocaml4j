package org.ocaml4j.core.prims;

import java.util.Arrays;

import org.ocaml4j.core.MlError;
import org.ocaml4j.core.MlString;
import org.ocaml4j.core.Primitive;
import org.ocaml4j.core.Values;

/** String and bytes primitives (runtime/str.c). */
public final class StringPrims {
    private StringPrims() {}

    static byte[] b(Object s) {
        return ((MlString) s).bytes;
    }

    static int i(Object v) {
        return (int) (long) (Long) v;
    }

    @Primitive({"caml_ml_string_length", "caml_ml_bytes_length"})
    public static Object length(Object s) {
        return (long) b(s).length;
    }

    @Primitive({"caml_create_bytes", "caml_create_string"})
    public static Object create(Object len) {
        long n = (Long) len;
        if (n < 0 || n > Integer.MAX_VALUE - 8) throw MlError.invalidArgument("Bytes.create");
        return new MlString((int) n);
    }

    private static void checkIndex(byte[] s, long idx, int width) {
        if (idx < 0 || idx + width > s.length) throw MlError.invalidArgument("index out of bounds");
    }

    @Primitive({"caml_string_get", "caml_bytes_get"})
    public static Object get(Object s, Object idx) {
        byte[] a = b(s);
        long n = (Long) idx;
        checkIndex(a, n, 1);
        return (long) (a[(int) n] & 0xFF);
    }

    @Primitive({"caml_bytes_set", "caml_string_set"})
    public static Object set(Object s, Object idx, Object c) {
        byte[] a = b(s);
        long n = (Long) idx;
        checkIndex(a, n, 1);
        a[(int) n] = (byte) (long) (Long) c;
        return Values.UNIT;
    }

    private static long getLE(byte[] a, int off, int width) {
        long v = 0;
        for (int k = width - 1; k >= 0; k--) v = (v << 8) | (a[off + k] & 0xFF);
        return v;
    }

    private static void setLE(byte[] a, int off, int width, long v) {
        for (int k = 0; k < width; k++) {
            a[off + k] = (byte) v;
            v >>>= 8;
        }
    }

    @Primitive({"caml_string_get16", "caml_bytes_get16"})
    public static Object get16(Object s, Object idx) {
        byte[] a = b(s);
        long n = (Long) idx;
        checkIndex(a, n, 2);
        return getLE(a, (int) n, 2);
    }

    @Primitive({"caml_string_get32", "caml_bytes_get32"})
    public static Object get32(Object s, Object idx) {
        byte[] a = b(s);
        long n = (Long) idx;
        checkIndex(a, n, 4);
        return new org.ocaml4j.core.Int32Box((int) getLE(a, (int) n, 4));
    }

    @Primitive({"caml_string_get64", "caml_bytes_get64"})
    public static Object get64(Object s, Object idx) {
        byte[] a = b(s);
        long n = (Long) idx;
        checkIndex(a, n, 8);
        return new org.ocaml4j.core.Int64Box(getLE(a, (int) n, 8));
    }

    @Primitive("caml_bytes_set16")
    public static Object set16(Object s, Object idx, Object v) {
        byte[] a = b(s);
        long n = (Long) idx;
        checkIndex(a, n, 2);
        setLE(a, (int) n, 2, (Long) v);
        return Values.UNIT;
    }

    @Primitive("caml_bytes_set32")
    public static Object set32(Object s, Object idx, Object v) {
        byte[] a = b(s);
        long n = (Long) idx;
        checkIndex(a, n, 4);
        setLE(a, (int) n, 4, ((org.ocaml4j.core.Int32Box) v).value);
        return Values.UNIT;
    }

    @Primitive("caml_bytes_set64")
    public static Object set64(Object s, Object idx, Object v) {
        byte[] a = b(s);
        long n = (Long) idx;
        checkIndex(a, n, 8);
        setLE(a, (int) n, 8, ((org.ocaml4j.core.Int64Box) v).value);
        return Values.UNIT;
    }

    @Primitive({"caml_blit_bytes", "caml_blit_string"})
    public static Object blit(Object src, Object srcOff, Object dst, Object dstOff, Object len) {
        int count = i(len);
        if (count != 0) {
            System.arraycopy(b(src), i(srcOff), b(dst), i(dstOff), count);
        }
        return Values.UNIT;
    }

    @Primitive({"caml_fill_bytes", "caml_fill_string"})
    public static Object fill(Object s, Object off, Object len, Object c) {
        int o = i(off);
        Arrays.fill(b(s), o, o + i(len), (byte) (long) (Long) c);
        return Values.UNIT;
    }

    @Primitive({"caml_string_of_bytes", "caml_bytes_of_string"})
    public static Object identity(Object s) {
        return s;
    }

    @Primitive("caml_bswap16")
    public static Object bswap16(Object v) {
        long x = (Long) v;
        return ((x & 0xFF) << 8) | ((x >> 8) & 0xFF);
    }

    @Primitive("caml_string_concat")
    public static Object concat(Object a, Object c) {
        byte[] x = b(a);
        byte[] y = b(c);
        byte[] r = Arrays.copyOf(x, x.length + y.length);
        System.arraycopy(y, 0, r, x.length, y.length);
        return new MlString(r);
    }
}
