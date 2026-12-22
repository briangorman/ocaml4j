package org.ocaml4j.core.prims;

import java.util.Arrays;

import org.ocaml4j.core.BigArray;
import org.ocaml4j.core.Block;
import org.ocaml4j.core.Int32Box;
import org.ocaml4j.core.Int64Box;
import org.ocaml4j.core.MlError;
import org.ocaml4j.core.MlString;
import org.ocaml4j.core.Primitive;
import org.ocaml4j.core.Values;

/** Bigarray primitives (runtime/bigarray.c) and the LXM generator used by Random (runtime/prng.c). */
public final class BigarrayPrims {
    private BigarrayPrims() {}

    static BigArray ba(Object v) {
        return (BigArray) v;
    }

    static long l(Object v) {
        return (Long) v;
    }

    private static long[] dimsOf(Object arr) {
        Object[] f = ((Block) arr).toArray();
        long[] d = new long[f.length];
        for (int i = 0; i < f.length; i++) d[i] = l(f[i]);
        return d;
    }

    @Primitive("caml_ba_create")
    public static Object create(Object kind, Object layout, Object dims) {
        long[] d = dimsOf(dims);
        if (d.length > 16) throw MlError.invalidArgument("Bigarray.create: bad number of dimensions");
        return BigArray.create((int) l(kind), (int) l(layout), d);
    }

    // ---- element access

    private static void checkDims(BigArray b, int n) {
        if (b.dims.length != n) throw MlError.invalidArgument("Bigarray.get: wrong number of indices");
    }

    @Primitive("caml_ba_get_1")
    public static Object get1(Object b, Object i) {
        BigArray a = ba(b);
        checkDims(a, 1);
        return a.get(a.offset(new long[] {l(i)}));
    }

    @Primitive("caml_ba_get_2")
    public static Object get2(Object b, Object i, Object j) {
        BigArray a = ba(b);
        checkDims(a, 2);
        return a.get(a.offset(new long[] {l(i), l(j)}));
    }

    @Primitive("caml_ba_get_3")
    public static Object get3(Object b, Object i, Object j, Object k) {
        BigArray a = ba(b);
        checkDims(a, 3);
        return a.get(a.offset(new long[] {l(i), l(j), l(k)}));
    }

    @Primitive("caml_ba_get_generic")
    public static Object getGeneric(Object b, Object index) {
        BigArray a = ba(b);
        long[] idx = dimsOf(index);
        if (idx.length != a.dims.length) throw MlError.invalidArgument("Bigarray.get: wrong number of indices");
        return a.get(a.offset(idx));
    }

    @Primitive("caml_ba_set_1")
    public static Object set1(Object b, Object i, Object v) {
        BigArray a = ba(b);
        checkDims(a, 1);
        a.set(a.offset(new long[] {l(i)}), v);
        return Values.UNIT;
    }

    @Primitive("caml_ba_set_2")
    public static Object set2(Object b, Object i, Object j, Object v) {
        BigArray a = ba(b);
        checkDims(a, 2);
        a.set(a.offset(new long[] {l(i), l(j)}), v);
        return Values.UNIT;
    }

    @Primitive("caml_ba_set_3")
    public static Object set3(Object b, Object i, Object j, Object k, Object v) {
        BigArray a = ba(b);
        checkDims(a, 3);
        a.set(a.offset(new long[] {l(i), l(j), l(k)}), v);
        return Values.UNIT;
    }

    @Primitive("caml_ba_set_generic")
    public static Object setGeneric(Object b, Object index, Object v) {
        BigArray a = ba(b);
        long[] idx = dimsOf(index);
        if (idx.length != a.dims.length) throw MlError.invalidArgument("Bigarray.set: wrong number of indices");
        a.set(a.offset(idx), v);
        return Values.UNIT;
    }

    // ---- shape

    @Primitive("caml_ba_num_dims")
    public static Object numDims(Object b) {
        return (long) ba(b).dims.length;
    }

    @Primitive("caml_ba_dim")
    public static Object dim(Object b, Object i) {
        BigArray a = ba(b);
        long n = l(i);
        if (n < 0 || n >= a.dims.length) throw MlError.invalidArgument("Bigarray.dim");
        return a.dims[(int) n];
    }

    @Primitive("caml_ba_dim_1")
    public static Object dim1(Object b) {
        return dim(b, 0L);
    }

    @Primitive("caml_ba_dim_2")
    public static Object dim2(Object b) {
        return dim(b, 1L);
    }

    @Primitive("caml_ba_dim_3")
    public static Object dim3(Object b) {
        return dim(b, 2L);
    }

    @Primitive("caml_ba_kind")
    public static Object kind(Object b) {
        return (long) ba(b).kind;
    }

    @Primitive("caml_ba_layout")
    public static Object layout(Object b) {
        return (long) ba(b).layout;
    }

    @Primitive("caml_ba_change_layout")
    public static Object changeLayout(Object b, Object layout) {
        BigArray a = ba(b);
        int nl = (int) l(layout);
        if (nl == a.layout) return a;
        long[] d = a.dims.clone();
        for (int i = 0; i < d.length / 2; i++) {
            long t = d[i];
            d[i] = d[d.length - 1 - i];
            d[d.length - 1 - i] = t;
        }
        return a.view(0, a.numElements(), nl, d);
    }

    /** Sub-array along the first dimension (C layout) or the last (Fortran layout). */
    @Primitive("caml_ba_sub")
    public static Object sub(Object b, Object vofs, Object vlen) {
        BigArray a = ba(b);
        long ofs = l(vofs);
        long len = l(vlen);
        int nd = a.dims.length;
        long mul = 1;
        int changed;
        if (a.layout == BigArray.C_LAYOUT) {
            for (int i = 1; i < nd; i++) mul *= a.dims[i];
            changed = 0;
        } else {
            for (int i = 0; i < nd - 1; i++) mul *= a.dims[i];
            changed = nd - 1;
            ofs--;
        }
        if (ofs < 0 || len < 0 || ofs + len > a.dims[changed]) throw MlError.invalidArgument("Bigarray.sub: bad sub-array");
        long[] d = a.dims.clone();
        d[changed] = len;
        return a.view(ofs * mul, len * mul, a.layout, d);
    }

    /** Fixes the leading (C) or trailing (Fortran) indices. */
    @Primitive("caml_ba_slice")
    public static Object slice(Object b, Object vind) {
        BigArray a = ba(b);
        long[] idx = dimsOf(vind);
        int nd = a.dims.length;
        int ni = idx.length;
        if (ni > nd) throw MlError.invalidArgument("Bigarray.slice: too many indices");
        long[] full = new long[nd];
        long[] d;
        if (a.layout == BigArray.C_LAYOUT) {
            for (int i = 0; i < ni; i++) full[i] = idx[i];
            for (int i = ni; i < nd; i++) full[i] = 0;
            d = Arrays.copyOfRange(a.dims, ni, nd);
        } else {
            for (int i = 0; i < nd - ni; i++) full[i] = 1;
            for (int i = 0; i < ni; i++) full[nd - ni + i] = idx[i];
            d = Arrays.copyOfRange(a.dims, 0, nd - ni);
        }
        long ofs = a.offset(full);
        long n = 1;
        for (long x : d) n *= x;
        return a.view(ofs, n, a.layout, d);
    }

    @Primitive("caml_ba_reshape")
    public static Object reshape(Object b, Object vdim) {
        BigArray a = ba(b);
        long[] d = dimsOf(vdim);
        if (d.length > 16) throw MlError.invalidArgument("Bigarray.reshape: bad number of dimensions");
        long n = 1;
        for (long x : d) {
            if (x < 0) throw MlError.invalidArgument("Bigarray.reshape: negative dimension");
            // the old dimensions did not overflow, so an overflow is a mismatch (bigarray.c)
            if (Math.unsignedMultiplyHigh(n, x) != 0) throw MlError.invalidArgument("Bigarray.reshape: size mismatch");
            n *= x;
        }
        if (n != a.numElements()) throw MlError.invalidArgument("Bigarray.reshape: size mismatch");
        return a.view(0, n, a.layout, d);
    }

    @Primitive("caml_ba_blit")
    public static Object blit(Object src, Object dst) {
        BigArray s = ba(src);
        BigArray d = ba(dst);
        if (s.kind != d.kind || !Arrays.equals(s.dims, d.dims)) {
            throw MlError.invalidArgument("Bigarray.blit: dimension mismatch");
        }
        int bytes = (int) (s.numElements() * BigArray.elementSize(s.kind));
        d.data.put(0, s.data, 0, bytes);
        return Values.UNIT;
    }

    @Primitive("caml_ba_fill")
    public static Object fill(Object b, Object v) {
        BigArray a = ba(b);
        long n = a.numElements();
        for (long i = 0; i < n; i++) a.set(i, v);
        return Values.UNIT;
    }

    // ---- unaligned access to char/uint8 bigarrays (bigstrings)

    private static int u8index(BigArray a, Object idx, int width) {
        long i = l(idx);
        if (i < 0 || i + width > a.numElements()) throw MlError.invalidArgument("index out of bounds");
        return (int) i;
    }

    @Primitive("caml_ba_uint8_get16")
    public static Object u8get16(Object b, Object i) {
        BigArray a = ba(b);
        return (long) (a.data.getShort(u8index(a, i, 2)) & 0xFFFF);
    }

    @Primitive("caml_ba_uint8_get32")
    public static Object u8get32(Object b, Object i) {
        BigArray a = ba(b);
        return new Int32Box(a.data.getInt(u8index(a, i, 4)));
    }

    @Primitive("caml_ba_uint8_get64")
    public static Object u8get64(Object b, Object i) {
        BigArray a = ba(b);
        return new Int64Box(a.data.getLong(u8index(a, i, 8)));
    }

    @Primitive("caml_ba_uint8_set16")
    public static Object u8set16(Object b, Object i, Object v) {
        BigArray a = ba(b);
        a.data.putShort(u8index(a, i, 2), (short) l(v));
        return Values.UNIT;
    }

    @Primitive("caml_ba_uint8_set32")
    public static Object u8set32(Object b, Object i, Object v) {
        BigArray a = ba(b);
        a.data.putInt(u8index(a, i, 4), ((Int32Box) v).value);
        return Values.UNIT;
    }

    @Primitive("caml_ba_uint8_set64")
    public static Object u8set64(Object b, Object i, Object v) {
        BigArray a = ba(b);
        a.data.putLong(u8index(a, i, 8), ((Int64Box) v).value);
        return Values.UNIT;
    }

    @Primitive("caml_ba_to_string_unsafe")
    public static Object toStringUnsafe(Object b) {
        BigArray a = ba(b);
        byte[] out = new byte[(int) a.numElements()];
        a.data.get(0, out);
        return new MlString(out);
    }

    // ---- Random: the L64X128 member of the LXM family (runtime/prng.c)

    private static final long M = 0xd1342543de82ef95L;

    @Primitive({"caml_lxm_next", "caml_lxm_next_unboxed"})
    public static Object lxmNext(Object v) {
        BigArray st = ba(v);
        long a = st.data.getLong(0);
        long s = st.data.getLong(8);
        long x0 = st.data.getLong(16);
        long x1 = st.data.getLong(24);
        long z = s + x0;
        z = (z ^ (z >>> 32)) * 0xdaba0b6eb09322e3L;
        z = (z ^ (z >>> 32)) * 0xdaba0b6eb09322e3L;
        z = z ^ (z >>> 32);
        st.data.putLong(8, s * M + a);
        long q0 = x0;
        long q1 = x1;
        q1 ^= q0;
        q0 = Long.rotateLeft(q0, 24);
        q0 = q0 ^ q1 ^ (q1 << 16);
        q1 = Long.rotateLeft(q1, 37);
        st.data.putLong(16, q0);
        st.data.putLong(24, q1);
        return new Int64Box(z);
    }
}
