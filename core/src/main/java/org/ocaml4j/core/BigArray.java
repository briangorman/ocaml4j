package org.ocaml4j.core;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;

import org.ocaml4j.core.prims.HashPrims;

/**
 * A Bigarray (custom block "_bigarr02", runtime/bigarray.c). Elements live in a
 * little-endian {@link ByteBuffer}; views (sub, slice, reshape, change_layout)
 * share the buffer.
 */
public final class BigArray extends Custom {
    public static final int FLOAT32 = 0, FLOAT64 = 1, SINT8 = 2, UINT8 = 3, SINT16 = 4, UINT16 = 5,
            INT32 = 6, INT64 = 7, CAML_INT = 8, NATIVE_INT = 9, COMPLEX32 = 10, COMPLEX64 = 11, CHAR = 12,
            FLOAT16 = 13;
    public static final int C_LAYOUT = 0, FORTRAN_LAYOUT = 1;

    private static final int[] ELEMENT_SIZE = {4, 8, 1, 1, 2, 2, 4, 8, 8, 8, 8, 16, 1, 2};

    public final int kind;
    public final int layout;
    public final long[] dims;
    public final ByteBuffer data;
    /** Keeps native memory owned by C alive (a bigarray created by a C stub). */
    public Object owner;

    /** The CAML_BA_MANAGED_MASK values: who owns the data. */
    public static final int EXTERNAL = 0, MANAGED = 0x200, MAPPED_FILE = 0x400;
    /** CAML_BA_MANAGED_MASK bits of the C flags. Destroying an array (Core) makes it EXTERNAL. */
    public int managed = MANAGED;
    /** caml_ba_array.proxy: shared by an array and the views taken of it (sub, slice, reshape). */
    public Object proxy;

    public BigArray(int kind, int layout, long[] dims, ByteBuffer data) {
        this.kind = kind;
        this.layout = layout;
        this.dims = dims;
        this.data = data.order(ByteOrder.LITTLE_ENDIAN);
    }

    public static BigArray create(int kind, int layout, long[] dims) {
        long n = 1;
        for (long d : dims) {
            if (d < 0) throw MlError.invalidArgument("Bigarray.create: negative dimension");
            n = Math.multiplyExact(n, d);
        }
        long bytes = Math.multiplyExact(n, ELEMENT_SIZE[kind]);
        if (bytes > Integer.MAX_VALUE - 16) throw MlError.outOfMemory();
        // direct (native) memory, so C stubs can use the data in place (C API bridge)
        return new BigArray(kind, layout, dims, ByteBuffer.allocateDirect((int) bytes));
    }

    public static int elementSize(int kind) {
        return ELEMENT_SIZE[kind];
    }

    public long numElements() {
        long n = 1;
        for (long d : dims) n *= d;
        return n;
    }

    @Override
    public String identifier() {
        return "_bigarr02";
    }

    /** Linear element index of an index vector, with bounds checks (caml_ba_offset). */
    public long offset(long[] index) {
        long ofs = 0;
        if (layout == C_LAYOUT) {
            for (int i = 0; i < dims.length; i++) {
                if (index[i] < 0 || index[i] >= dims[i]) throw MlError.invalidArgument("index out of bounds");
                ofs = ofs * dims[i] + index[i];
            }
        } else {
            for (int i = dims.length - 1; i >= 0; i--) {
                if (index[i] < 1 || index[i] > dims[i]) throw MlError.invalidArgument("index out of bounds");
                ofs = ofs * dims[i] + (index[i] - 1);
            }
        }
        return ofs;
    }

    /** The element at a linear index, as an OCaml value. */
    public Object get(long i) {
        int p = (int) (i * ELEMENT_SIZE[kind]);
        return switch (kind) {
            case FLOAT32 -> (double) data.getFloat(p);
            case FLOAT64 -> data.getDouble(p);
            case FLOAT16 -> (double) Float.float16ToFloat(data.getShort(p));
            case SINT8 -> (long) data.get(p);
            case UINT8, CHAR -> (long) (data.get(p) & 0xFF);
            case SINT16 -> (long) data.getShort(p);
            case UINT16 -> (long) (data.getShort(p) & 0xFFFF);
            case INT32 -> new Int32Box(data.getInt(p));
            case INT64 -> new Int64Box(data.getLong(p));
            case CAML_INT -> Values.wrap(data.getLong(p));
            case NATIVE_INT -> new NativeIntBox(data.getLong(p));
            case COMPLEX32 -> new FloatBlock(new double[] {data.getFloat(p), data.getFloat(p + 4)});
            case COMPLEX64 -> new FloatBlock(new double[] {data.getDouble(p), data.getDouble(p + 8)});
            default -> throw new OCamlFatalError("bad bigarray kind " + kind);
        };
    }

    /** Stores an OCaml value at a linear index. */
    public void set(long i, Object v) {
        int p = (int) (i * ELEMENT_SIZE[kind]);
        switch (kind) {
            case FLOAT32 -> data.putFloat(p, (float) (double) (Double) v);
            case FLOAT64 -> data.putDouble(p, (Double) v);
            case FLOAT16 -> data.putShort(p, Float.floatToFloat16((float) (double) (Double) v));
            case SINT8, UINT8, CHAR -> data.put(p, (byte) (long) (Long) v);
            case SINT16, UINT16 -> data.putShort(p, (short) (long) (Long) v);
            case INT32 -> data.putInt(p, ((Int32Box) v).value);
            case INT64 -> data.putLong(p, ((Int64Box) v).value);
            case CAML_INT -> data.putLong(p, (Long) v);
            case NATIVE_INT -> data.putLong(p, ((NativeIntBox) v).value);
            case COMPLEX32 -> {
                double[] c = ((FloatBlock) v).toArray();
                data.putFloat(p, (float) c[0]);
                data.putFloat(p + 4, (float) c[1]);
            }
            case COMPLEX64 -> {
                double[] c = ((FloatBlock) v).toArray();
                data.putDouble(p, c[0]);
                data.putDouble(p + 8, c[1]);
            }
            default -> throw new OCamlFatalError("bad bigarray kind " + kind);
        }
    }

    /** A view of elements [first, first+count) with the given dimensions, sharing the data. */
    public BigArray view(long first, long count, int newLayout, long[] newDims) {
        int es = ELEMENT_SIZE[kind];
        ByteBuffer slice = data.slice((int) (first * es), (int) (count * es));
        BigArray b = new BigArray(kind, newLayout, newDims, slice);
        b.owner = owner;
        if (proxy == null) proxy = new Object();
        b.proxy = proxy;
        b.managed = managed;
        return b;
    }

    // ------------------------------------------------------------------ compare and hash (bigarray.c)

    private int flags() {
        return kind | (layout << 8);
    }

    @Override
    public int compareTo(Custom other, boolean total) {
        BigArray b = (BigArray) other;
        if (flags() != b.flags()) return b.flags() - flags();
        if (dims.length != b.dims.length) return b.dims.length - dims.length;
        for (int i = 0; i < dims.length; i++) {
            if (dims[i] != b.dims[i]) return dims[i] < b.dims[i] ? -1 : 1;
        }
        long n = numElements();
        boolean floats = kind == FLOAT32 || kind == FLOAT64 || kind == FLOAT16 || kind == COMPLEX32
                || kind == COMPLEX64;
        if (floats) {
            int parts = (kind == COMPLEX32 || kind == COMPLEX64) ? 2 : 1;
            for (long i = 0; i < n * parts; i++) {
                double e1 = floatPart(this, i);
                double e2 = floatPart(b, i);
                if (e1 < e2) return -1;
                if (e1 > e2) return 1;
                if (e1 != e2) {
                    if (!total) return UNORDERED;
                    if (e1 == e1) return 1;
                    if (e2 == e2) return -1;
                }
            }
            return 0;
        }
        for (long i = 0; i < n; i++) {
            long e1 = integerElement(this, i);
            long e2 = integerElement(b, i);
            if (e1 < e2) return -1;
            if (e1 > e2) return 1;
        }
        return 0;
    }

    /** Returned by compareTo for an unordered (NaN) comparison when total is false. */
    public static final int UNORDERED = Integer.MIN_VALUE;

    private static double floatPart(BigArray a, long i) {
        return switch (a.kind) {
            case FLOAT32, COMPLEX32 -> a.data.getFloat((int) (i * 4));
            case FLOAT16 -> Float.float16ToFloat(a.data.getShort((int) (i * 2)));
            default -> a.data.getDouble((int) (i * 8));
        };
    }

    private static long integerElement(BigArray a, long i) {
        int p = (int) (i * ELEMENT_SIZE[a.kind]);
        return switch (a.kind) {
            case SINT8 -> a.data.get(p);
            case UINT8, CHAR -> a.data.get(p) & 0xFF;
            case SINT16 -> a.data.getShort(p);
            case UINT16 -> a.data.getShort(p) & 0xFFFF;
            case INT32 -> a.data.getInt(p);
            default -> a.data.getLong(p);
        };
    }

    @Override
    public long hash() {
        long n = numElements();
        int h = 0;
        switch (kind) {
            case CHAR, SINT8, UINT8 -> {
                if (n > 256) n = 256;
                int k;
                for (k = 0; k + 4 <= n; k += 4) {
                    int w = (data.get(k) & 0xFF) | ((data.get(k + 1) & 0xFF) << 8)
                            | ((data.get(k + 2) & 0xFF) << 16) | ((data.get(k + 3) & 0xFF) << 24);
                    h = HashPrims.mix(h, w);
                }
                int w = 0;
                switch ((int) (n & 3)) {
                    case 3:
                        w = (data.get(k + 2) & 0xFF) << 16;
                        // fallthrough
                    case 2:
                        w |= (data.get(k + 1) & 0xFF) << 8;
                        // fallthrough
                    case 1:
                        w |= data.get(k) & 0xFF;
                        h = HashPrims.mix(h, w);
                        break;
                    default:
                        break;
                }
            }
            case SINT16, UINT16 -> {
                if (n > 128) n = 128;
                int k;
                for (k = 0; k + 2 <= n; k += 2) {
                    int w = (data.getShort(k * 2) & 0xFFFF) | ((data.getShort(k * 2 + 2) & 0xFFFF) << 16);
                    h = HashPrims.mix(h, w);
                }
                if ((n & 1) != 0) h = HashPrims.mix(h, data.getShort(k * 2) & 0xFFFF);
            }
            case INT32 -> {
                if (n > 64) n = 64;
                for (int k = 0; k < n; k++) h = HashPrims.mix(h, data.getInt(k * 4));
            }
            case CAML_INT, NATIVE_INT -> {
                if (n > 64) n = 64;
                for (int k = 0; k < n; k++) h = HashPrims.mixIntnat(h, data.getLong(k * 8));
            }
            case INT64 -> {
                if (n > 32) n = 32;
                for (int k = 0; k < n; k++) h = HashPrims.mixInt64(h, data.getLong(k * 8));
            }
            case FLOAT16 -> {
                if (n > 128) n = 128;
                for (int k = 0; k < n; k++) h = HashPrims.mixFloat(h, Float.float16ToFloat(data.getShort(k * 2)));
            }
            case COMPLEX32, FLOAT32 -> {
                if (kind == COMPLEX32) n *= 2;
                if (n > 64) n = 64;
                for (int k = 0; k < n; k++) h = HashPrims.mixFloat(h, data.getFloat(k * 4));
            }
            case COMPLEX64, FLOAT64 -> {
                if (kind == COMPLEX64) n *= 2;
                if (n > 32) n = 32;
                for (int k = 0; k < n; k++) h = HashPrims.mixDouble(h, data.getDouble(k * 8));
            }
            default -> { }
        }
        return h & 0xFFFFFFFFL;
    }
}
