package org.ocaml4j.core;

import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;

/** Port of the unmarshaller (runtime/intern.c) for the Marshal format. */
public final class Intern {
    private static final int MAGIC_SMALL = 0x8495A6BE;
    private static final int MAGIC_BIG = 0x8495A6BF;
    private static final int MAGIC_COMPRESSED = 0x8495A6BD;

    private static final int PREFIX_SMALL_BLOCK = 0x80;
    private static final int PREFIX_SMALL_INT = 0x40;
    private static final int PREFIX_SMALL_STRING = 0x20;
    private static final int CODE_INT8 = 0x0;
    private static final int CODE_INT16 = 0x1;
    private static final int CODE_INT32 = 0x2;
    private static final int CODE_INT64 = 0x3;
    private static final int CODE_SHARED8 = 0x4;
    private static final int CODE_SHARED16 = 0x5;
    private static final int CODE_SHARED32 = 0x6;
    private static final int CODE_SHARED64 = 0x14;
    private static final int CODE_BLOCK32 = 0x8;
    private static final int CODE_BLOCK64 = 0x13;
    private static final int CODE_STRING8 = 0x9;
    private static final int CODE_STRING32 = 0xA;
    private static final int CODE_STRING64 = 0x15;
    private static final int CODE_DOUBLE_BIG = 0xB;
    private static final int CODE_DOUBLE_LITTLE = 0xC;
    private static final int CODE_DOUBLE_ARRAY8_BIG = 0xD;
    private static final int CODE_DOUBLE_ARRAY8_LITTLE = 0xE;
    private static final int CODE_DOUBLE_ARRAY32_BIG = 0xF;
    private static final int CODE_DOUBLE_ARRAY32_LITTLE = 0x7;
    private static final int CODE_DOUBLE_ARRAY64_BIG = 0x16;
    private static final int CODE_DOUBLE_ARRAY64_LITTLE = 0x17;
    private static final int CODE_CODEPOINTER = 0x10;
    private static final int CODE_INFIXPOINTER = 0x11;
    private static final int CODE_CUSTOM_LEN = 0x18;
    private static final int CODE_CUSTOM_FIXED = 0x19;

    /** Result of reading one marshalled value. */
    public record Result(Object value, int bytesRead) {}

    private final byte[] src;
    private int pos;
    private Object[] objTable;
    /** The runtime whose code marshalled closures refer to, or null. */
    private OCamlRuntime rt;
    private int objCounter;
    /** Compressed format: shared references are absolute object numbers. */
    private boolean compressedFormat;

    private Intern(byte[] src, int pos) {
        this.src = src;
        this.pos = pos;
    }

    /** Size in bytes of the header plus data of the value starting at {@code ofs}. */
    public static long totalSize(byte[] src, int ofs) {
        Intern in = new Intern(src, ofs);
        Header h = in.header();
        return h.headerLen + h.dataLen;
    }

    public static Result read(byte[] src, int ofs) {
        return read(src, ofs, null);
    }

    /** Reads a value; marshalled closures must refer to rt's code. */
    public static Result read(byte[] src, int ofs, OCamlRuntime rt) {
        try {
            return readChecked(src, ofs, rt);
        } catch (ClassCastException | IndexOutOfBoundsException | NegativeArraySizeException
                | IllegalStateException | NullPointerException e) {
            // a corrupted message: intern.c checks offsets and shapes and fails cleanly, and
            // so does this (lib-marshal/fuzzy)
            throw MlError.failure("input_value: ill-formed message");
        }
    }

    private static Result readChecked(byte[] src, int ofs, OCamlRuntime rt) {
        Intern in = new Intern(src, ofs);
        in.rt = rt;
        Header h = in.header();
        if (h.compressed) {
            // as intern.c: only once the runtime enabled zstd (caml_zstd_initialize)
            if (rt == null || !rt.zstdEnabled) throw MlError.failure("input_value: compressed object, cannot decompress");
            byte[] data = Zstd.decompress(src, ofs + h.headerLen, (int) h.dataLen, h.uncompressedLen);
            Intern inner = new Intern(data, 0);
            inner.rt = rt;
            inner.compressedFormat = true;
            inner.objTable = new Object[(int) Math.max(h.numObjects, 0)];
            return new Result(inner.readValue(), h.headerLen + (int) h.dataLen);
        }
        in.objTable = new Object[(int) Math.max(h.numObjects, 0)];
        Object v = in.readValue();
        return new Result(v, h.headerLen + (int) h.dataLen);
    }

    private record Header(int headerLen, long dataLen, long numObjects, boolean compressed, int uncompressedLen) {
        Header(int headerLen, long dataLen, long numObjects, boolean compressed) {
            this(headerLen, dataLen, numObjects, compressed, 0);
        }
    }

    private Header header() {
        int magic = read32s();
        switch (magic) {
            case MAGIC_SMALL -> {
                long dataLen = read32u();
                long numObjects = read32u();
                read32u();
                read32u();
                return new Header(20, dataLen, numObjects, false);
            }
            case MAGIC_BIG -> {
                read32u();
                long dataLen = read64();
                long numObjects = read64();
                read64();
                return new Header(32, dataLen, numObjects, false);
            }
            case MAGIC_COMPRESSED -> {
                int headerLen = read8u() & 0x3F;
                long dataLen = readVlq();
                long uncompressedLen = readVlq();
                long numObjects = readVlq();
                readVlq(); // size_32
                readVlq(); // size_64
                if (uncompressedLen > Integer.MAX_VALUE - 16) throw MlError.failure("input_value: object too large");
                return new Header(headerLen, dataLen, numObjects, true, (int) uncompressedLen);
            }
            default -> throw MlError.failure("input_value: bad object");
        }
    }

    /** One pending field assignment: dest.get(index) for count items. */
    private static final class Item {
        final Object dest;
        int index;
        int remaining;

        Item(Object dest, int index, int remaining) {
            this.dest = dest;
            this.index = index;
            this.remaining = remaining;
        }
    }

    /** Object_tag blocks read by readValue, in order. */
    private final java.util.List<Block> objects = new java.util.ArrayList<>();

    private Object readValue() {
        Object[] root = new Object[1];
        Block rootHolder = Block.array(0, root);
        ArrayDeque<Item> stack = new ArrayDeque<>();
        stack.push(new Item(rootHolder, 0, 1));
        while (!stack.isEmpty()) {
            Item item = stack.peek();
            int index = item.index++;
            if (--item.remaining == 0) {
                stack.pop();
            }
            Object v = readItem(stack);
            store(item.dest, index, v);
        }
        // as intern.c: each object read gets a fresh id (Oo.id), in the order read, except
        // predefined exception slots (negative ids, as in a bytecode file's DATA section)
        for (Block o : objects) {
            if (o.get(1) instanceof Long id && id < 0) continue;
            o.set(1, org.ocaml4j.core.prims.ObjPrims.freshOoId(Values.UNIT));
        }
        objects.clear();
        return root[0];
    }

    private static void store(Object dest, int index, Object v) {
        if (dest instanceof Block b) {
            b.set(index, v);
        } else if (dest instanceof ClosureBlock cb) {
            cb.set(index, v);
        } else if (dest instanceof Object[] w) {
            w[index] = v;
        } else {
            throw new IllegalStateException();
        }
    }

    private Object readItem(ArrayDeque<Item> stack) {
        int code = read8u();
        if (code >= PREFIX_SMALL_INT) {
            if (code >= PREFIX_SMALL_BLOCK) {
                return readBlock(stack, code & 0xF, (code >> 4) & 0x7);
            }
            return (long) (code & 0x3F);
        }
        if (code >= PREFIX_SMALL_STRING) {
            return readString(code & 0x1F);
        }
        switch (code) {
            case CODE_INT8:
                return (long) (byte) read8u();
            case CODE_INT16:
                return (long) (short) read16u();
            case CODE_INT32:
                return (long) read32s();
            case CODE_INT64:
                return Values.wrap(read64());
            case CODE_SHARED8:
                return shared(read8u());
            case CODE_SHARED16:
                return shared(read16u());
            case CODE_SHARED32:
                return shared(read32u());
            case CODE_SHARED64:
                return shared(read64());
            case CODE_BLOCK32: {
                long header = read32u();
                return readBlock(stack, (int) (header & 0xFF), (int) (header >>> 10));
            }
            case CODE_BLOCK64: {
                long header = read64();
                return readBlock(stack, (int) (header & 0xFF), (int) (header >>> 10));
            }
            case CODE_STRING8:
                return readString(read8u());
            case CODE_STRING32:
                return readString(read32u());
            case CODE_STRING64:
                return readString(read64());
            case CODE_DOUBLE_LITTLE:
            case CODE_DOUBLE_BIG: {
                Double d = readDouble(code == CODE_DOUBLE_LITTLE);
                record(d);
                return d;
            }
            case CODE_DOUBLE_ARRAY8_LITTLE:
            case CODE_DOUBLE_ARRAY8_BIG:
                return readDoubleArray(read8u(), code == CODE_DOUBLE_ARRAY8_LITTLE);
            case CODE_DOUBLE_ARRAY32_LITTLE:
            case CODE_DOUBLE_ARRAY32_BIG:
                return readDoubleArray(read32u(), code == CODE_DOUBLE_ARRAY32_LITTLE);
            case CODE_DOUBLE_ARRAY64_LITTLE:
            case CODE_DOUBLE_ARRAY64_BIG:
                return readDoubleArray(read64(), code == CODE_DOUBLE_ARRAY64_LITTLE);
            case CODE_CUSTOM_LEN:
            case CODE_CUSTOM_FIXED:
                return readCustom(code == CODE_CUSTOM_FIXED);
            case CODE_CODEPOINTER: {
                long ofs = read32u();
                byte[] digest = java.util.Arrays.copyOfRange(src, pos, pos + 16);
                pos += 16;
                org.ocaml4j.core.compiled.Code compiled = org.ocaml4j.core.compiled.CodeTable.find(digest);
                if (compiled != null) return compiled;
                if (rt == null || !java.util.Arrays.equals(digest, rt.codeDigest())) {
                    throw unknownCodeModule(digest);
                }
                return new CodePointer((int) (ofs / 4));
            }
            case CODE_INFIXPOINTER: {
                long ofs = read32u();
                Object clos = readItem(stack);
                if (clos instanceof org.ocaml4j.core.compiled.Clo c) {
                    return new org.ocaml4j.core.compiled.Clo(c.w, (int) (ofs / 8));
                }
                if (!(clos instanceof Closure c) || ofs % 8 != 0 || ofs / 8 % 3 != 0
                        || ofs / 8 / 3 >= c.block.closures.length) {
                    throw MlError.failure("input_value: ill-formed message");
                }
                return c.block.closures[(int) (ofs / 8 / 3)];
            }
            default:
                throw MlError.failure("input_value: ill-formed message");
        }
    }

    private long readVlq() {
        int c = read8u();
        long n = c & 0x7F;
        while ((c & 0x80) != 0) {
            c = read8u();
            n = (n << 7) | (c & 0x7F);
        }
        return n;
    }

    private Object shared(long ofs) {
        return objTable[(int) (compressedFormat ? ofs : objCounter - ofs)];
    }

    private void record(Object v) {
        if (objCounter < objTable.length) {
            objTable[objCounter] = v;
        }
        objCounter++;
    }

    private static MlError unknownCodeModule(byte[] digest) {
        return MlError.failure("input_value: unknown code module " + java.util.HexFormat.of().formatHex(digest));
    }

    /**
     * Fails unless {@code bytes} more bytes of input remain (intern.c intern_check_read). Each
     * field of a block takes at least one byte, so this also bounds what a corrupted size can
     * allocate, as intern.c's check against the header's total size does.
     */
    private void need(long bytes) {
        if (bytes < 0 || bytes > src.length - pos) throw MlError.failure("input_value: invalid read");
    }

    private Object readBlock(ArrayDeque<Item> stack, int tag, int size) {
        if (size == 0) {
            return Block.atom(tag);
        }
        need(size);
        if (tag == Tags.CLOSURE) {
            // the closure info (field 1, after the code pointer) gives the number of functions
            int save = pos;
            if (read8u() != CODE_CODEPOINTER) throw MlError.failure("input_value: ill-formed closure");
            byte[] digest = java.util.Arrays.copyOfRange(src, pos + 4, pos + 20);
            org.ocaml4j.core.compiled.Code compiled = org.ocaml4j.core.compiled.CodeTable.find(digest);
            if (compiled != null) {
                pos = save;
                // the function slots (code pointers and 0s, before the free variables) now, so
                // that an infix pointer to this block finds its function's code
                Object[] w = new Object[size];
                int i = 0;
                while (i < size) {
                    int b = src[pos] & 0xFF;
                    if (b == CODE_CODEPOINTER) {
                        Object f = org.ocaml4j.core.compiled.CodeTable.find(
                                java.util.Arrays.copyOfRange(src, pos + 5, pos + 21));
                        if (f == null) throw MlError.failure("input_value: unknown code module");
                        w[i++] = f;
                        pos += 21;
                    } else if (b == PREFIX_SMALL_INT) {
                        w[i++] = 0L;
                        pos++;
                    } else {
                        break;
                    }
                }
                org.ocaml4j.core.compiled.Clo c = new org.ocaml4j.core.compiled.Clo(w, 0);
                record(c);
                if (i < size) stack.push(new Item(w, i, size - i));
                return c;
            }
            // Check the code identity before interpreting the next word as bytecode closure info.
            if (rt == null || !java.util.Arrays.equals(digest, rt.codeDigest())) throw unknownCodeModule(digest);
            pos += 4 + 16;
            long closinfo = (Long) readItem(stack);
            pos = save;
            long startEnv = closinfo & ((1L << 55) - 1);
            ClosureBlock cb = new ClosureBlock(new Object[size], (int) ((startEnv + 1) / 3));
            Closure c = cb.closures[0];
            record(c);
            stack.push(new Item(cb, 0, size));
            return c;
        }
        Block b = Block.sized(tag, size);
        record(b);
        stack.push(new Item(b, 0, size));
        if (tag == Tags.OBJECT && size >= 2) objects.add(b);
        return b;
    }

    private MlString readString(long len) {
        need(len);
        byte[] bytes = new byte[(int) len];
        System.arraycopy(src, pos, bytes, 0, (int) len);
        pos += (int) len;
        MlString s = new MlString(bytes);
        record(s);
        return s;
    }

    private Double readDouble(boolean little) {
        long bits = 0;
        if (little) {
            for (int i = 0; i < 8; i++) bits |= (long) (src[pos + i] & 0xFF) << (8 * i);
        } else {
            for (int i = 0; i < 8; i++) bits = (bits << 8) | (src[pos + i] & 0xFF);
        }
        pos += 8;
        return Double.longBitsToDouble(bits);
    }

    private FloatBlock readDoubleArray(long len, boolean little) {
        if (len > Integer.MAX_VALUE) throw MlError.failure("input_value: invalid read");
        need(len * 8);
        double[] d = new double[(int) len];
        for (int i = 0; i < len; i++) d[i] = readDouble(little);
        FloatBlock fb = new FloatBlock(d);
        record(fb);
        return fb;
    }

    private Object readCustom(boolean fixed) {
        int start = pos;
        while (src[pos] != 0) pos++;
        String id = new String(src, start, pos - start, StandardCharsets.ISO_8859_1);
        pos++;
        long size64 = 0;
        if (!fixed) {
            read32u();
            size64 = read64();
        }
        if (!id.equals("_j") && !id.equals("_i") && !id.equals("_n") && !id.equals("_bigarr02")) {
            // operations registered by a C stub (caml_register_custom_operations)
            var d = org.ocaml4j.core.capi.CApi.deserializeAny(id, src, pos, size64);
            if (d == null) throw MlError.failure("input_value: unknown custom block identifier");
            pos += d.consumed();
            record(d.value());
            return d.value();
        }
        Object v = switch (id) {
            case "_j" -> new Int64Box(read64());
            case "_i" -> new Int32Box(read32s());
            case "_n" -> {
                int kind = read8u();
                yield new NativeIntBox(kind == 1 ? read32s() : read64());
            }
            case "_bigarr02" -> readBigArray();
            default -> throw MlError.failure("input_value: unknown custom block identifier");
        };
        record(v);
        return v;
    }

    private BigArray readBigArray() {
        int nd = read32s();
        int fl = read32s();
        if (nd < 0 || nd > 16) throw MlError.failure("input_value: wrong number of bigarray dimensions");
        long[] dims = new long[nd];
        long elems = 1;
        for (int i = 0; i < nd; i++) {
            long d = read16u();
            if (d == 0xffff) d = read64();
            dims[i] = d;
            if (d < 0 || Math.unsignedMultiplyHigh(elems, d) != 0) throw MlError.failure("input_value: invalid read");
            elems *= d;
        }
        need(elems); // every element takes at least one byte
        BigArray b = BigArray.create(fl & 0xFF, (fl >> 8) & 1, dims);
        long n = b.numElements();
        switch (b.kind) {
            case BigArray.CHAR, BigArray.SINT8, BigArray.UINT8 -> {
                for (int i = 0; i < n; i++) b.data.put(i, (byte) read8u());
            }
            case BigArray.SINT16, BigArray.UINT16, BigArray.FLOAT16 -> {
                for (int i = 0; i < n; i++) b.data.putShort(i * 2, (short) read16u());
            }
            case BigArray.FLOAT32, BigArray.INT32, BigArray.COMPLEX32 -> {
                long m = b.kind == BigArray.COMPLEX32 ? 2 * n : n;
                for (int i = 0; i < m; i++) b.data.putInt(i * 4, read32s());
            }
            case BigArray.FLOAT64, BigArray.INT64, BigArray.COMPLEX64 -> {
                long m = b.kind == BigArray.COMPLEX64 ? 2 * n : n;
                for (int i = 0; i < m; i++) b.data.putLong(i * 8, read64());
            }
            case BigArray.CAML_INT, BigArray.NATIVE_INT -> {
                boolean wide = read8u() == 1;
                for (int i = 0; i < n; i++) b.data.putLong(i * 8, wide ? read64() : read32s());
            }
            default -> throw MlError.failure("input_value: bad bigarray kind");
        }
        return b;
    }

    private int read8u() {
        return src[pos++] & 0xFF;
    }

    private int read16u() {
        int v = ((src[pos] & 0xFF) << 8) | (src[pos + 1] & 0xFF);
        pos += 2;
        return v;
    }

    private int read32s() {
        int v = ((src[pos] & 0xFF) << 24) | ((src[pos + 1] & 0xFF) << 16)
                | ((src[pos + 2] & 0xFF) << 8) | (src[pos + 3] & 0xFF);
        pos += 4;
        return v;
    }

    private long read32u() {
        return read32s() & 0xFFFFFFFFL;
    }

    private long read64() {
        long hi = read32u();
        long lo = read32u();
        return (hi << 32) | lo;
    }
}
