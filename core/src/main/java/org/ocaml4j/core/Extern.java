package org.ocaml4j.core;

import java.io.ByteArrayOutputStream;
import java.util.ArrayDeque;
import java.util.IdentityHashMap;

/** Port of the marshaller (runtime/extern.c): produces the same bytes as ocamlrun. */
public final class Extern {
    public static final int NO_SHARING = 1;
    public static final int CLOSURES = 2;
    public static final int COMPAT_32 = 4;
    /** Marshal.Compression (compiler-libs' Compression module): zstd, once caml_zstd_initialize ran. */
    public static final int COMPRESSED = 8;

    private static final int PREFIX_SMALL_BLOCK = 0x80;
    private static final int PREFIX_SMALL_INT = 0x40;
    private static final int PREFIX_SMALL_STRING = 0x20;
    private static final int CODE_INT8 = 0x0, CODE_INT16 = 0x1, CODE_INT32 = 0x2, CODE_INT64 = 0x3;
    private static final int CODE_SHARED8 = 0x4, CODE_SHARED16 = 0x5, CODE_SHARED32 = 0x6, CODE_SHARED64 = 0x14;
    private static final int CODE_BLOCK32 = 0x8, CODE_BLOCK64 = 0x13;
    private static final int CODE_STRING8 = 0x9, CODE_STRING32 = 0xA, CODE_STRING64 = 0x15;
    private static final int CODE_DOUBLE_LITTLE = 0xC;
    private static final int CODE_DOUBLE_ARRAY8_LITTLE = 0xE, CODE_DOUBLE_ARRAY32_LITTLE = 0x7,
            CODE_DOUBLE_ARRAY64_LITTLE = 0x17;
    private static final int CODE_CUSTOM_LEN = 0x18, CODE_CUSTOM_FIXED = 0x19;
    private static final long NOT_MARKABLE = 3L << 8;
    private static final int CODE_CODEPOINTER = 0x10, CODE_INFIXPOINTER = 0x11;

    private final int flags;
    private final ByteArrayOutputStream out = new ByteArrayOutputStream();
    private final IdentityHashMap<Object, Long> positions = new IdentityHashMap<>();
    private long objCounter;
    private long size32;
    private long size64;

    /** The runtime whose code the closures run, for Marshal.Closures; null if not available. */
    private final OCamlRuntime rt;

    private Extern(int flags, OCamlRuntime rt) {
        this.flags = flags;
        this.rt = rt;
    }

    /** Converts an OCaml list of Marshal.extern_flags into a bit set. */
    public static int flagsOf(Object list) {
        int[] values = {NO_SHARING, CLOSURES, COMPAT_32, 8};
        int f = 0;
        for (Object l = list; l instanceof Block cell; l = cell.get(1)) {
            f |= values[(int) (long) (Long) cell.get(0)];
        }
        return f;
    }

    /** Header followed by data. */
    public static byte[] marshal(Object v, int flags) {
        return marshal(v, flags, null);
    }

    /** Header followed by data; closures (with Marshal.Closures) refer to rt's code. */
    public static byte[] marshal(Object v, int flags, OCamlRuntime rt) {
        // as extern.c: compression only once the runtime enabled zstd (caml_zstd_initialize)
        if (rt == null || !rt.zstdEnabled) flags &= ~COMPRESSED;
        Extern e = new Extern(flags, rt);
        e.extern(v);
        byte[] data = e.out.toByteArray();
        long len = data.length;
        if ((flags & COMPRESSED) != 0) return compressed(e, data, flags);
        ByteArrayOutputStream all = new ByteArrayOutputStream(data.length + 32);
        if (len >= (1L << 32) || e.size32 >= (1L << 32) || e.size64 >= (1L << 32)) {
            if ((flags & COMPAT_32) != 0) {
                throw MlError.failure("output_value: object too big to be read back on 32-bit platform");
            }
            write32(all, 0x8495A6BF);
            write32(all, 0);
            write64(all, len);
            write64(all, e.objCounter);
            write64(all, e.size64);
        } else {
            write32(all, 0x8495A6BE);
            write32(all, (int) len);
            write32(all, (int) e.objCounter);
            write32(all, (int) e.size32);
            write32(all, (int) e.size64);
        }
        all.writeBytes(data);
        return all.toByteArray();
    }

    /** The compressed format: magic, header length, then five base-128 numbers, then a zstd frame. */
    private static byte[] compressed(Extern e, byte[] data, int flags) {
        byte[] packed = Zstd.compress(data);
        if ((flags & COMPAT_32) != 0 && (data.length >= (1L << 32) || e.size32 >= (1L << 32) || e.size64 >= (1L << 32))) {
            throw MlError.failure("output_value: object too big to be read back on 32-bit platform");
        }
        ByteArrayOutputStream h = new ByteArrayOutputStream(48);
        write32(h, 0x8495A6BD);
        h.write(0); // header length, set below
        writeVlq(h, packed.length);
        writeVlq(h, data.length);
        writeVlq(h, e.objCounter);
        writeVlq(h, e.size32);
        writeVlq(h, e.size64);
        byte[] header = h.toByteArray();
        header[4] = (byte) header.length;
        byte[] all = new byte[header.length + packed.length];
        System.arraycopy(header, 0, all, 0, header.length);
        System.arraycopy(packed, 0, all, header.length, packed.length);
        return all;
    }

    /** storevlq: big-endian base-128 digits, the high bit set on all but the last. */
    private static void writeVlq(ByteArrayOutputStream o, long n) {
        int digits = 1;
        for (long m = n >>> 7; m != 0; m >>>= 7) digits++;
        for (int i = digits - 1; i >= 0; i--) {
            int d = (int) ((n >>> (7 * i)) & 0x7F);
            o.write(i == 0 ? d : 0x80 | d);
        }
    }

    private static void write32(ByteArrayOutputStream o, int v) {
        o.write(v >>> 24);
        o.write(v >>> 16);
        o.write(v >>> 8);
        o.write(v);
    }

    private static void write64(ByteArrayOutputStream o, long v) {
        write32(o, (int) (v >>> 32));
        write32(o, (int) v);
    }

    private void byte1(int b) {
        out.write(b);
    }

    private void code8(int code, long v) {
        out.write(code);
        out.write((int) v);
    }

    private void code16(int code, long v) {
        out.write(code);
        out.write((int) (v >>> 8));
        out.write((int) v);
    }

    private void code32(int code, long v) {
        out.write(code);
        write32(out, (int) v);
    }

    private void code64(int code, long v) {
        out.write(code);
        write64(out, v);
    }

    private void externInt(long n) {
        if (n >= 0 && n < 0x40) {
            byte1(PREFIX_SMALL_INT + (int) n);
        } else if (n >= -(1 << 7) && n < (1 << 7)) {
            code8(CODE_INT8, n);
        } else if (n >= -(1 << 15) && n < (1 << 15)) {
            code16(CODE_INT16, n);
        } else if (n < -(1L << 30) || n >= (1L << 30)) {
            if ((flags & COMPAT_32) != 0) {
                throw MlError.failure("output_value: integer cannot be read back on 32-bit platform");
            }
            code64(CODE_INT64, n);
        } else {
            code32(CODE_INT32, n);
        }
    }

    private void sharedReference(long d) {
        if (d < 0x100) code8(CODE_SHARED8, d);
        else if (d < 0x10000) code16(CODE_SHARED16, d);
        else if (d >= (1L << 32)) code64(CODE_SHARED64, d);
        else code32(CODE_SHARED32, d);
    }

    private void header(long sz, int tag) {
        if (tag < 16 && sz < 8) {
            byte1(PREFIX_SMALL_BLOCK + tag + (int) (sz << 4));
        } else {
            long hd = (sz << 10) | NOT_MARKABLE | tag;
            if (sz > 0x3FFFFF && (flags & COMPAT_32) != 0) {
                throw MlError.failure("output_value: array cannot be read back on 32-bit platform");
            }
            if (hd < (1L << 32)) code32(CODE_BLOCK32, hd);
            else code64(CODE_BLOCK64, hd);
        }
    }

    private void record(Object v) {
        if ((flags & NO_SHARING) != 0) return;
        positions.put(v, objCounter);
        objCounter++;
    }

    private void doubleBits(double d) {
        long bits = Double.doubleToRawLongBits(d);
        for (int i = 0; i < 8; i++) out.write((int) (bits >>> (8 * i)));
    }

    /** A pending sequence of fields still to be marshalled. */
    private static final class Item {
        final Object[] fields;
        int next;

        Item(Object[] fields, int next) {
            this.fields = fields;
            this.next = next;
        }
    }

    private void extern(Object root) {
        ArrayDeque<Item> stack = new ArrayDeque<>();
        Object v = root;
        while (true) {
            boolean pushedChild = externOne(v, stack);
            if (pushedChild) {
                Item top = stack.peek();
                v = top.fields[top.next++];
                if (top.next >= top.fields.length) stack.pop();
                continue;
            }
            Item top = stack.peek();
            if (top == null) return;
            v = top.fields[top.next++];
            if (top.next >= top.fields.length) stack.pop();
        }
    }

    /** Writes v; if v is a block with fields, pushes them and returns true. */
    private boolean externOne(Object v, ArrayDeque<Item> stack) {
        while (true) {
            if (v instanceof Long n) {
                externInt(n);
                return false;
            }
            if (v instanceof Block b && b.tag == Tags.FORWARD && b.size() == 1) {
                Object f = b.get(0);
                boolean keep = f instanceof Double
                        || (f instanceof Block fb && (fb.tag == Tags.FORWARD || fb.tag == Tags.LAZY
                        || fb.tag == Tags.FORCING));
                if (!keep) {
                    v = f;
                    continue;
                }
            }
            if (v instanceof Block b && b.size() == 0) {
                header(0, b.tag);
                return false;
            }
            if (v instanceof org.ocaml4j.core.compiled.Clo c) {
                // compiled closure: its block w (shared by the views of a set of closures) as a
                // Closure block; code pointers by function name (compiled/CodeTable), the words
                // ocamlopt keeps for closure info and infix headers as 0
                if ((flags & CLOSURES) == 0) {
                    throw MlError.invalidArgument("output_value: functional value");
                }
                if (c.base != 0) {
                    code32(CODE_INFIXPOINTER, (long) c.base * 8);
                }
                if ((flags & NO_SHARING) == 0) {
                    Long pos = positions.get(c.w != null ? c.w : c);
                    if (pos != null) {
                        sharedReference((flags & COMPRESSED) != 0 ? pos : objCounter - pos);
                        return false;
                    }
                }
                Object[] words = c.toWords();
                int sz = words.length;
                header(sz, Tags.CLOSURE);
                size32 += 1 + sz;
                size64 += 1 + sz;
                record(c.w != null ? c.w : c);
                Object[] fields = new Object[sz];
                for (int i = 0; i < sz; i++) fields[i] = words[i] == null ? (Object) 0L : words[i];
                stack.push(new Item(fields, 0));
                return true;
            }
            if (v instanceof org.ocaml4j.core.compiled.Code code) {
                code32(CODE_CODEPOINTER, 0);
                out.writeBytes(org.ocaml4j.core.compiled.CodeTable.digest(code));
                return false;
            }
            if ((flags & NO_SHARING) == 0) {
                Long pos = positions.get(v);
                if (pos != null) {
                    // #4056: absolute references in the compressed format compress better
                    sharedReference((flags & COMPRESSED) != 0 ? pos : objCounter - pos);
                    return false;
                }
            }
            if (v instanceof MlString s) {
                long len = s.bytes.length;
                if (len < 0x20) byte1(PREFIX_SMALL_STRING + (int) len);
                else if (len < 0x100) code8(CODE_STRING8, len);
                else {
                    if (len > 0xFFFFFB && (flags & COMPAT_32) != 0) {
                        throw MlError.failure("output_value: string cannot be read back on 32-bit platform");
                    }
                    code32(CODE_STRING32, len);
                }
                out.writeBytes(s.bytes);
                size32 += 1 + (len + 4) / 4;
                size64 += 1 + (len + 8) / 8;
                record(v);
                return false;
            }
            if (v instanceof Double d) {
                byte1(CODE_DOUBLE_LITTLE);
                doubleBits(d);
                size32 += 3;
                size64 += 2;
                record(v);
                return false;
            }
            if (v instanceof FloatBlock fb) {
                double[] fv = fb.toArray();
                long n = fv.length;
                if (n < 0x100) code8(CODE_DOUBLE_ARRAY8_LITTLE, n);
                else code32(CODE_DOUBLE_ARRAY32_LITTLE, n);
                for (double d : fv) doubleBits(d);
                size32 += 1 + n * 2;
                size64 += 1 + n;
                record(v);
                return false;
            }
            if (v instanceof Custom c) {
                externCustom(c);
                record(v);
                return false;
            }
            if (v instanceof Closure c) {
                if ((flags & CLOSURES) == 0 || rt == null) {
                    throw MlError.invalidArgument("output_value: functional value");
                }
                if (c.base != 0) { // an infix pointer: its offset, then the whole closure block
                    code32(CODE_INFIXPOINTER, (long) c.base * 8);
                    v = c.block.closures[0];
                    continue;
                }
                int sz = c.block.size();
                header(sz, Tags.CLOSURE);
                size32 += 1 + sz;
                size64 += 1 + sz;
                record(v);
                stack.push(new Item(c.block.fields, 0));
                return true;
            }
            if (v instanceof CodePointer cp && (flags & CLOSURES) != 0 && rt != null) {
                if (cp.pc() >= rt.digestedCodeLength()) {
                    throw MlError.invalidArgument("output_value: functional value (code loaded by Dynlink)");
                }
                code32(CODE_CODEPOINTER, (long) cp.pc() * 4);
                out.writeBytes(rt.codeDigest());
                return false;
            }
            if (v instanceof Abstract || v instanceof Ephemeron || v instanceof CodePointer) {
                throw MlError.invalidArgument("output_value: abstract value (Abstract)");
            }
            Block b = (Block) v;
            if (b.tag == Tags.CONT) throw MlError.invalidArgument("output_value: continuation value");
            int sz = b.size();
            header(sz, b.tag);
            size32 += 1 + sz;
            size64 += 1 + sz;
            record(v);
            stack.push(new Item(b.toArray(), 0));
            return true;
        }
    }

    private void externCustom(Custom c) {
        ByteArrayOutputStream data = new ByteArrayOutputStream();
        long sz32;
        long sz64;
        boolean fixed;
        switch (c.identifier()) {
            case "_j" -> {
                write64(data, ((Int64Box) c).value);
                sz32 = 8;
                sz64 = 8;
                fixed = true;
            }
            case "_i" -> {
                write32(data, ((Int32Box) c).value);
                sz32 = 4;
                sz64 = 4;
                fixed = true;
            }
            case "_n" -> {
                long l = ((NativeIntBox) c).value;
                if (l >= -(1L << 31) && l < (1L << 31)) {
                    data.write(1);
                    write32(data, (int) l);
                } else {
                    data.write(2);
                    write64(data, l);
                }
                sz32 = 4;
                sz64 = 8;
                fixed = true; // nativeint has fixed_length {4, 8} (runtime/ints.c)
            }
            case "_bigarr02" -> {
                BigArray ba = (BigArray) c;
                serializeBigArray(ba, data);
                sz32 = (4L + ba.dims.length) * 4;
                sz64 = (4L + ba.dims.length) * 8;
                fixed = false;
            }
            default -> {
                if (!(c instanceof org.ocaml4j.core.capi.NativeCustom n)) {
                    throw MlError.invalidArgument("output_value: abstract value (Custom)");
                }
                // a custom block created by a C stub: its own serialize operation
                var s = n.serialize();
                data.writeBytes(s.data());
                sz32 = s.size32();
                sz64 = s.size64();
                fixed = false;
            }
        }
        byte[] ident = c.identifier().getBytes(java.nio.charset.StandardCharsets.ISO_8859_1);
        if (fixed) {
            byte1(CODE_CUSTOM_FIXED);
            out.writeBytes(ident);
            out.write(0);
        } else {
            byte1(CODE_CUSTOM_LEN);
            out.writeBytes(ident);
            out.write(0);
            write32(out, (int) sz32);
            write64(out, sz64);
        }
        out.writeBytes(data.toByteArray());
        size32 += 2 + ((sz32 + 3) >> 2);
        size64 += 2 + ((sz64 + 7) >> 3);
    }

    private static void serializeBigArray(BigArray b, ByteArrayOutputStream o) {
        write32(o, b.dims.length);
        write32(o, b.kind | (b.layout << 8));
        for (long d : b.dims) {
            if (d < 0xffff) {
                o.write((int) (d >>> 8));
                o.write((int) d);
            } else {
                o.write(0xff);
                o.write(0xff);
                write64(o, d);
            }
        }
        long n = b.numElements();
        switch (b.kind) {
            case BigArray.CHAR, BigArray.SINT8, BigArray.UINT8 -> {
                for (int i = 0; i < n; i++) o.write(b.data.get(i));
            }
            case BigArray.SINT16, BigArray.UINT16, BigArray.FLOAT16 -> {
                for (int i = 0; i < n; i++) {
                    short s = b.data.getShort(i * 2);
                    o.write(s >>> 8);
                    o.write(s);
                }
            }
            case BigArray.FLOAT32, BigArray.INT32, BigArray.COMPLEX32 -> {
                long m = b.kind == BigArray.COMPLEX32 ? 2 * n : n;
                for (int i = 0; i < m; i++) write32(o, b.data.getInt(i * 4));
            }
            case BigArray.FLOAT64, BigArray.INT64, BigArray.COMPLEX64 -> {
                long m = b.kind == BigArray.COMPLEX64 ? 2 * n : n;
                for (int i = 0; i < m; i++) write64(o, b.data.getLong(i * 8));
            }
            case BigArray.CAML_INT, BigArray.NATIVE_INT -> {
                long min = b.kind == BigArray.CAML_INT ? -0x40000000L : -0x80000000L;
                long max = b.kind == BigArray.CAML_INT ? 0x3FFFFFFFL : 0x7FFFFFFFL;
                boolean overflow = false;
                for (int i = 0; i < n; i++) {
                    long x = b.data.getLong(i * 8);
                    if (x < min || x > max) {
                        overflow = true;
                        break;
                    }
                }
                o.write(overflow ? 1 : 0);
                for (int i = 0; i < n; i++) {
                    long x = b.data.getLong(i * 8);
                    if (overflow) write64(o, x);
                    else write32(o, (int) x);
                }
            }
            default -> throw MlError.invalidArgument("output_value: bad bigarray kind");
        }
    }
}
