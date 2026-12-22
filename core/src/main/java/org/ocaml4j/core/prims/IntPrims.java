package org.ocaml4j.core.prims;

import org.ocaml4j.core.CFormat;
import org.ocaml4j.core.Int32Box;
import org.ocaml4j.core.Int64Box;
import org.ocaml4j.core.MlError;
import org.ocaml4j.core.MlString;
import org.ocaml4j.core.NativeIntBox;
import org.ocaml4j.core.Primitive;
import org.ocaml4j.core.Values;

/** Integer primitives (runtime/ints.c). */
public final class IntPrims {
    private IntPrims() {}

    private static int digit(byte c) {
        if (c >= '0' && c <= '9') return c - '0';
        if (c >= 'A' && c <= 'F') return c - 'A' + 10;
        if (c >= 'a' && c <= 'f') return c - 'a' + 10;
        return -1;
    }

    /** Port of parse_intnat; returns the 64-bit result before tagging. */
    static long parseIntnat(byte[] s, int nbits, String errmsg) {
        int p = 0;
        int sign = 1;
        if (p < s.length && s[p] == '-') {
            sign = -1;
            p++;
        } else if (p < s.length && s[p] == '+') {
            p++;
        }
        int base = 10;
        boolean signed = true;
        if (p + 1 < s.length && s[p] == '0') {
            switch (s[p + 1]) {
                case 'x', 'X' -> {
                    base = 16;
                    signed = false;
                    p += 2;
                }
                case 'o', 'O' -> {
                    base = 8;
                    signed = false;
                    p += 2;
                }
                case 'b', 'B' -> {
                    base = 2;
                    signed = false;
                    p += 2;
                }
                case 'u', 'U' -> {
                    signed = false;
                    p += 2;
                }
                default -> { }
            }
        }
        long threshold = Long.divideUnsigned(-1L, base);
        if (p >= s.length) throw MlError.failure(errmsg);
        int d = digit(s[p]);
        if (d < 0 || d >= base) throw MlError.failure(errmsg);
        long res = d;
        for (p++; p < s.length; p++) {
            byte c = s[p];
            if (c == '_') continue;
            d = digit(c);
            if (d < 0 || d >= base) break;
            if (Long.compareUnsigned(res, threshold) > 0) throw MlError.failure(errmsg);
            res = base * res + d;
            if (Long.compareUnsigned(res, d) < 0) throw MlError.failure(errmsg);
        }
        if (p != s.length) throw MlError.failure(errmsg);
        if (signed) {
            long lim = 1L << (nbits - 1);
            if (sign >= 0) {
                if (Long.compareUnsigned(res, lim) >= 0) throw MlError.failure(errmsg);
            } else {
                if (Long.compareUnsigned(res, lim) > 0) throw MlError.failure(errmsg);
            }
        } else {
            if (nbits < 64 && Long.compareUnsigned(res, 1L << nbits) >= 0) throw MlError.failure(errmsg);
        }
        return sign < 0 ? -res : res;
    }

    /** v in decimal, as "%d" formats it (straight into bytes). */
    static MlString decimal(long v) {
        if (v == 0) return new MlString(new byte[] {'0'});
        boolean neg = v < 0;
        byte[] buf = new byte[20];
        int i = buf.length;
        if (!neg) v = -v; // digits from the negative value: Long.MIN_VALUE has no positive
        while (v != 0) {
            buf[--i] = (byte) ('0' - (v % 10));
            v /= 10;
        }
        if (neg) buf[--i] = '-';
        return new MlString(java.util.Arrays.copyOfRange(buf, i, buf.length));
    }

    private static String fmt(Object f) {
        return ((MlString) f).toJavaString();
    }

    @Primitive("caml_int_of_string")
    public static Object intOfString(Object s) {
        return Values.wrap(parseIntnat(((MlString) s).bytes, 63, "int_of_string"));
    }

    @Primitive("caml_format_int")
    public static Object formatInt(Object f, Object arg) {
        byte[] fb = ((MlString) f).bytes;
        if (fb.length == 2 && fb[0] == '%' && fb[1] == 'd') return decimal((Long) arg); // string_of_int
        String spec = fmt(f);
        char conv = spec.charAt(spec.length() - 1);
        long v = (Long) arg;
        if (conv == 'u' || conv == 'x' || conv == 'X' || conv == 'o') {
            v = v & Long.MAX_VALUE;
        }
        return MlString.of(CFormat.formatInt(spec, v));
    }

    // ---------------------------------------------------------------- int64

    static long l64(Object v) {
        return ((Int64Box) v).value;
    }

    static Int64Box i64(long v) {
        return new Int64Box(v);
    }

    @Primitive("caml_int64_neg") public static Object i64neg(Object a) { return i64(-l64(a)); }
    @Primitive("caml_int64_add") public static Object i64add(Object a, Object b) { return i64(l64(a) + l64(b)); }
    @Primitive("caml_int64_sub") public static Object i64sub(Object a, Object b) { return i64(l64(a) - l64(b)); }
    @Primitive("caml_int64_mul") public static Object i64mul(Object a, Object b) { return i64(l64(a) * l64(b)); }

    @Primitive("caml_int64_div")
    public static Object i64div(Object a, Object b) {
        long d = l64(b);
        if (d == 0) throw MlError.divisionByZero();
        long n = l64(a);
        if (d == -1) return i64(-n);
        return i64(n / d);
    }

    @Primitive("caml_int64_mod")
    public static Object i64mod(Object a, Object b) {
        long d = l64(b);
        if (d == 0) throw MlError.divisionByZero();
        if (d == -1) return i64(0);
        return i64(l64(a) % d);
    }

    @Primitive("caml_int64_and") public static Object i64and(Object a, Object b) { return i64(l64(a) & l64(b)); }
    @Primitive("caml_int64_or") public static Object i64or(Object a, Object b) { return i64(l64(a) | l64(b)); }
    @Primitive("caml_int64_xor") public static Object i64xor(Object a, Object b) { return i64(l64(a) ^ l64(b)); }
    @Primitive("caml_int64_shift_left") public static Object i64shl(Object a, Object b) { return i64(l64(a) << (Long) b); }
    @Primitive("caml_int64_shift_right") public static Object i64shr(Object a, Object b) { return i64(l64(a) >> (Long) b); }
    @Primitive("caml_int64_shift_right_unsigned") public static Object i64shru(Object a, Object b) { return i64(l64(a) >>> (Long) b); }
    @Primitive("caml_int64_bswap") public static Object i64bswap(Object a) { return i64(Long.reverseBytes(l64(a))); }
    @Primitive("caml_int64_of_int") public static Object i64ofInt(Object a) { return i64((Long) a); }
    @Primitive("caml_int64_to_int") public static Object i64toInt(Object a) { return Values.wrap(l64(a)); }
    @Primitive("caml_int64_of_float") public static Object i64ofFloat(Object a) { return i64(FloatPrims.toLongC((Double) a)); }
    @Primitive("caml_int64_to_float") public static Object i64toFloat(Object a) { return (double) l64(a); }
    @Primitive("caml_int64_of_int32") public static Object i64ofInt32(Object a) { return i64(((Int32Box) a).value); }
    @Primitive("caml_int64_to_int32") public static Object i64toInt32(Object a) { return new Int32Box((int) l64(a)); }
    @Primitive("caml_int64_of_nativeint") public static Object i64ofNat(Object a) { return i64(((NativeIntBox) a).value); }
    @Primitive("caml_int64_to_nativeint") public static Object i64toNat(Object a) { return new NativeIntBox(l64(a)); }
    @Primitive("caml_int64_compare") public static Object i64compare(Object a, Object b) { return (long) Long.compare(l64(a), l64(b)); }
    @Primitive("caml_int64_bits_of_float") public static Object i64bits(Object a) { return i64(Double.doubleToRawLongBits((Double) a)); }
    @Primitive("caml_int64_float_of_bits") public static Object i64float(Object a) { return Double.longBitsToDouble(l64(a)); }
    @Primitive("caml_int64_format") public static Object i64format(Object f, Object a) { return MlString.of(CFormat.formatInt(fmt(f), l64(a))); }

    @Primitive("caml_int64_of_string")
    public static Object i64ofString(Object s) {
        return i64(parseIntnat(((MlString) s).bytes, 64, "Int64.of_string"));
    }

    // ---------------------------------------------------------------- int32

    static int l32(Object v) {
        return ((Int32Box) v).value;
    }

    static Int32Box i32(int v) {
        return new Int32Box(v);
    }

    @Primitive("caml_int32_neg") public static Object i32neg(Object a) { return i32(-l32(a)); }
    @Primitive("caml_int32_add") public static Object i32add(Object a, Object b) { return i32(l32(a) + l32(b)); }
    @Primitive("caml_int32_sub") public static Object i32sub(Object a, Object b) { return i32(l32(a) - l32(b)); }
    @Primitive("caml_int32_mul") public static Object i32mul(Object a, Object b) { return i32(l32(a) * l32(b)); }

    @Primitive("caml_int32_div")
    public static Object i32div(Object a, Object b) {
        int d = l32(b);
        if (d == 0) throw MlError.divisionByZero();
        if (d == -1) return i32(-l32(a));
        return i32(l32(a) / d);
    }

    @Primitive("caml_int32_mod")
    public static Object i32mod(Object a, Object b) {
        int d = l32(b);
        if (d == 0) throw MlError.divisionByZero();
        if (d == -1) return i32(0);
        return i32(l32(a) % d);
    }

    @Primitive("caml_int32_and") public static Object i32and(Object a, Object b) { return i32(l32(a) & l32(b)); }
    @Primitive("caml_int32_or") public static Object i32or(Object a, Object b) { return i32(l32(a) | l32(b)); }
    @Primitive("caml_int32_xor") public static Object i32xor(Object a, Object b) { return i32(l32(a) ^ l32(b)); }
    @Primitive("caml_int32_shift_left") public static Object i32shl(Object a, Object b) { return i32(l32(a) << (Long) b); }
    @Primitive("caml_int32_shift_right") public static Object i32shr(Object a, Object b) { return i32(l32(a) >> (Long) b); }
    @Primitive("caml_int32_shift_right_unsigned") public static Object i32shru(Object a, Object b) { return i32(l32(a) >>> (Long) b); }
    @Primitive("caml_int32_bswap") public static Object i32bswap(Object a) { return i32(Integer.reverseBytes(l32(a))); }
    @Primitive("caml_int32_of_int") public static Object i32ofInt(Object a) { return i32((int) (long) (Long) a); }
    @Primitive("caml_int32_to_int") public static Object i32toInt(Object a) { return (long) l32(a); }
    @Primitive("caml_int32_of_float") public static Object i32ofFloat(Object a) { return i32((int) FloatPrims.toLongC((Double) a)); }
    @Primitive("caml_int32_to_float") public static Object i32toFloat(Object a) { return (double) l32(a); }
    @Primitive("caml_int32_compare") public static Object i32compare(Object a, Object b) { return (long) Integer.compare(l32(a), l32(b)); }
    @Primitive("caml_int32_bits_of_float") public static Object i32bits(Object a) { return i32(Float.floatToRawIntBits((float) (double) (Double) a)); }
    @Primitive("caml_int32_float_of_bits") public static Object i32float(Object a) { return (double) Float.intBitsToFloat(l32(a)); }

    @Primitive("caml_int32_format")
    public static Object i32format(Object f, Object a) {
        String spec = fmt(f);
        char conv = spec.charAt(spec.length() - 1);
        long v = l32(a);
        if (conv == 'u' || conv == 'x' || conv == 'X' || conv == 'o') v &= 0xFFFFFFFFL;
        return MlString.of(CFormat.formatInt(spec, v));
    }

    @Primitive("caml_int32_of_string")
    public static Object i32ofString(Object s) {
        return i32((int) parseIntnat(((MlString) s).bytes, 32, "Int32.of_string"));
    }

    // ---------------------------------------------------------------- nativeint

    static long ln(Object v) {
        return ((NativeIntBox) v).value;
    }

    static NativeIntBox nat(long v) {
        return new NativeIntBox(v);
    }

    @Primitive("caml_nativeint_neg") public static Object nneg(Object a) { return nat(-ln(a)); }
    @Primitive("caml_nativeint_add") public static Object nadd(Object a, Object b) { return nat(ln(a) + ln(b)); }
    @Primitive("caml_nativeint_sub") public static Object nsub(Object a, Object b) { return nat(ln(a) - ln(b)); }
    @Primitive("caml_nativeint_mul") public static Object nmul(Object a, Object b) { return nat(ln(a) * ln(b)); }

    @Primitive("caml_nativeint_div")
    public static Object ndiv(Object a, Object b) {
        long d = ln(b);
        if (d == 0) throw MlError.divisionByZero();
        if (d == -1) return nat(-ln(a));
        return nat(ln(a) / d);
    }

    @Primitive("caml_nativeint_mod")
    public static Object nmod(Object a, Object b) {
        long d = ln(b);
        if (d == 0) throw MlError.divisionByZero();
        if (d == -1) return nat(0);
        return nat(ln(a) % d);
    }

    @Primitive("caml_nativeint_and") public static Object nand(Object a, Object b) { return nat(ln(a) & ln(b)); }
    @Primitive("caml_nativeint_or") public static Object nor(Object a, Object b) { return nat(ln(a) | ln(b)); }
    @Primitive("caml_nativeint_xor") public static Object nxor(Object a, Object b) { return nat(ln(a) ^ ln(b)); }
    @Primitive("caml_nativeint_shift_left") public static Object nshl(Object a, Object b) { return nat(ln(a) << (Long) b); }
    @Primitive("caml_nativeint_shift_right") public static Object nshr(Object a, Object b) { return nat(ln(a) >> (Long) b); }
    @Primitive("caml_nativeint_shift_right_unsigned") public static Object nshru(Object a, Object b) { return nat(ln(a) >>> (Long) b); }
    @Primitive("caml_nativeint_bswap") public static Object nbswap(Object a) { return nat(Long.reverseBytes(ln(a))); }
    @Primitive("caml_nativeint_of_int") public static Object nofInt(Object a) { return nat((Long) a); }
    @Primitive("caml_nativeint_to_int") public static Object ntoInt(Object a) { return Values.wrap(ln(a)); }
    @Primitive("caml_nativeint_of_float") public static Object nofFloat(Object a) { return nat(FloatPrims.toLongC((Double) a)); }
    @Primitive("caml_nativeint_to_float") public static Object ntoFloat(Object a) { return (double) ln(a); }
    @Primitive("caml_nativeint_of_int32") public static Object nofInt32(Object a) { return nat(((Int32Box) a).value); }
    @Primitive("caml_nativeint_to_int32") public static Object ntoInt32(Object a) { return new Int32Box((int) ln(a)); }
    @Primitive("caml_nativeint_compare") public static Object ncompare(Object a, Object b) { return (long) Long.compare(ln(a), ln(b)); }
    @Primitive("caml_nativeint_format") public static Object nformat(Object f, Object a) { return MlString.of(CFormat.formatInt(fmt(f), ln(a))); }

    @Primitive("caml_nativeint_of_string")
    public static Object nofString(Object s) {
        return nat(parseIntnat(((MlString) s).bytes, 64, "Nativeint.of_string"));
    }
}
