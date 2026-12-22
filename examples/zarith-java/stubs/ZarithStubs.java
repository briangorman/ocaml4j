package stubs;

import java.math.BigInteger;
import java.nio.charset.StandardCharsets;

import org.ocaml4j.core.Custom;
import org.ocaml4j.core.MlError;
import org.ocaml4j.core.MlString;
import org.ocaml4j.core.Primitive;
import org.ocaml4j.core.Values;

/**
 * zarith's C primitives (caml_z.c) as Java stubs over java.math.BigInteger, for c-libs = "java".
 * As in zarith, an integer that fits in an OCaml int is an immediate (Long); larger ones are
 * custom blocks (Big, identifier "_z"). Only part of zarith is covered: `ocamlj build` lists the
 * primitives that have no stub, and calling one raises Failure. ml_z_probab_prime is left out on
 * purpose, to show that.
 */
public final class ZarithStubs {
    private ZarithStubs() {}

    /** A zarith integer too large for an OCaml int. */
    static final class Big extends Custom {
        final BigInteger v;

        Big(BigInteger v) {
            this.v = v;
        }

        @Override
        public String identifier() {
            return "_z";
        }

        @Override
        public int compareTo(Custom other, boolean total) {
            return Integer.signum(v.compareTo(((Big) other).v));
        }

        @Override
        public Integer compareExt(long immediate, boolean immediateFirst) {
            int c = Integer.signum(v.compareTo(BigInteger.valueOf(immediate)));
            return immediateFirst ? -c : c;
        }

        @Override
        public long hash() {
            return v.hashCode() & 0xFFFFFFFFL;
        }
    }

    private static final BigInteger MIN_INT = BigInteger.valueOf(-(1L << 62));
    private static final BigInteger MAX_INT = BigInteger.valueOf((1L << 62) - 1);

    static BigInteger big(Object z) {
        return z instanceof Long l ? BigInteger.valueOf(l) : ((Big) z).v;
    }

    /** Normalised representation: an immediate whenever the value fits. */
    static Object z(BigInteger v) {
        if (v.compareTo(MIN_INT) >= 0 && v.compareTo(MAX_INT) <= 0) return v.longValue();
        return new Big(v);
    }

    private static BigInteger nonZero(Object d) {
        BigInteger b = big(d);
        if (b.signum() == 0) throw MlError.divisionByZero();
        return b;
    }

    @Primitive("ml_z_init") public static Object init(Object unit) { return Values.UNIT; }

    @Primitive("ml_z_add") public static Object add(Object a, Object b) { return z(big(a).add(big(b))); }
    @Primitive("ml_z_sub") public static Object sub(Object a, Object b) { return z(big(a).subtract(big(b))); }
    @Primitive("ml_z_mul") public static Object mul(Object a, Object b) { return z(big(a).multiply(big(b))); }
    @Primitive("ml_z_div") public static Object div(Object a, Object b) { return z(big(a).divide(nonZero(b))); }
    @Primitive("ml_z_rem") public static Object rem(Object a, Object b) { return z(big(a).remainder(nonZero(b))); }
    @Primitive("ml_z_divexact") public static Object divexact(Object a, Object b) { return z(big(a).divide(nonZero(b))); }
    @Primitive("ml_z_neg") public static Object neg(Object a) { return z(big(a).negate()); }
    @Primitive("ml_z_abs") public static Object abs(Object a) { return z(big(a).abs()); }
    @Primitive("ml_z_succ") public static Object succ(Object a) { return z(big(a).add(BigInteger.ONE)); }
    @Primitive("ml_z_pred") public static Object pred(Object a) { return z(big(a).subtract(BigInteger.ONE)); }
    @Primitive("ml_z_gcd") public static Object gcd(Object a, Object b) { return z(big(a).gcd(big(b))); }
    @Primitive("ml_z_logand") public static Object logand(Object a, Object b) { return z(big(a).and(big(b))); }
    @Primitive("ml_z_logor") public static Object logor(Object a, Object b) { return z(big(a).or(big(b))); }
    @Primitive("ml_z_logxor") public static Object logxor(Object a, Object b) { return z(big(a).xor(big(b))); }
    @Primitive("ml_z_lognot") public static Object lognot(Object a) { return z(big(a).not()); }
    @Primitive("ml_z_shift_left") public static Object shl(Object a, Object n) { return z(big(a).shiftLeft((int) (long) (Long) n)); }
    @Primitive("ml_z_shift_right") public static Object shr(Object a, Object n) { return z(big(a).shiftRight((int) (long) (Long) n)); }

    @Primitive("ml_z_div_rem")
    public static Object divRem(Object a, Object b) {
        BigInteger[] qr = big(a).divideAndRemainder(nonZero(b));
        return org.ocaml4j.core.Block.of(0, z(qr[0]), z(qr[1]));
    }

    @Primitive("ml_z_fdiv")
    public static Object fdiv(Object a, Object b) {
        BigInteger[] qr = big(a).divideAndRemainder(nonZero(b));
        BigInteger q = qr[0];
        if (qr[1].signum() != 0 && qr[1].signum() != big(b).signum()) q = q.subtract(BigInteger.ONE);
        return z(q);
    }

    @Primitive("ml_z_cdiv")
    public static Object cdiv(Object a, Object b) {
        BigInteger[] qr = big(a).divideAndRemainder(nonZero(b));
        BigInteger q = qr[0];
        if (qr[1].signum() != 0 && qr[1].signum() == big(b).signum()) q = q.add(BigInteger.ONE);
        return z(q);
    }

    @Primitive("ml_z_pow")
    public static Object pow(Object a, Object e) {
        long n = (Long) e;
        if (n < 0) throw MlError.invalidArgument("Z.pow: exponent must be nonnegative");
        return z(big(a).pow((int) n));
    }

    @Primitive("ml_z_compare") public static Object compare(Object a, Object b) { return (long) Integer.signum(big(a).compareTo(big(b))); }
    @Primitive("ml_z_equal") public static Object equal(Object a, Object b) { return Values.bool(big(a).equals(big(b))); }
    @Primitive("ml_z_sign") public static Object sign(Object a) { return (long) big(a).signum(); }
    @Primitive("ml_z_numbits") public static Object numbits(Object a) { return (long) big(a).abs().bitLength(); }
    @Primitive("ml_z_divisible") public static Object divisible(Object a, Object b) { return Values.bool(big(a).mod(nonZero(b).abs()).signum() == 0); }

    /** Whether the product of two OCaml ints overflows an OCaml int (zarith's fast path for mul). */
    @Primitive("ml_z_mul_overflows")
    public static Object mulOverflows(Object a, Object b) {
        BigInteger p = BigInteger.valueOf((Long) a).multiply(BigInteger.valueOf((Long) b));
        return Values.bool(p.compareTo(MIN_INT) < 0 || p.compareTo(MAX_INT) > 0);
    }

    @Primitive("ml_z_to_int")
    public static Object toInt(Object a) {
        if (a instanceof Long) return a;
        throw org.ocaml4j.core.MlError.failure("Z.Overflow");
    }

    @Primitive("ml_z_of_int64") public static Object ofInt64(Object a) { return z(BigInteger.valueOf(((org.ocaml4j.core.Int64Box) a).value)); }
    @Primitive("ml_z_of_int32") public static Object ofInt32(Object a) { return z(BigInteger.valueOf(((org.ocaml4j.core.Int32Box) a).value)); }
    @Primitive("ml_z_of_nativeint") public static Object ofNativeint(Object a) { return z(BigInteger.valueOf(((org.ocaml4j.core.NativeIntBox) a).value)); }

    /** Z.of_substring_base base s pos len: base 0 detects 0x/0o/0b prefixes; '_' separators allowed. */
    @Primitive("ml_z_of_substring_base")
    public static Object ofSubstringBase(Object base, Object s, Object pos, Object len) {
        String str = new String(((MlString) s).bytes, (int) (long) (Long) pos, (int) (long) (Long) len,
                StandardCharsets.ISO_8859_1).replace("_", "");
        int b = (int) (long) (Long) base;
        boolean negative = false;
        if (str.startsWith("-") || str.startsWith("+")) {
            negative = str.charAt(0) == '-';
            str = str.substring(1);
        }
        if (b == 0) {
            b = 10;
            String lower = str.toLowerCase();
            if (lower.startsWith("0x")) { b = 16; str = str.substring(2); }
            else if (lower.startsWith("0o")) { b = 8; str = str.substring(2); }
            else if (lower.startsWith("0b")) { b = 2; str = str.substring(2); }
        }
        try {
            BigInteger v = new BigInteger(str, b);
            return z(negative ? v.negate() : v);
        } catch (NumberFormatException e) {
            throw MlError.invalidArgument("Z.of_substring_base: invalid digit");
        }
    }

    /** Z.format with printf-style %d %i %u %x %X %o %b (flags and width are ignored). */
    @Primitive("ml_z_format")
    public static Object format(Object fmt, Object a) {
        String f = ((MlString) fmt).toJavaString();
        char conv = f.charAt(f.length() - 1);
        BigInteger v = big(a);
        String out = switch (conv) {
            case 'x' -> v.toString(16);
            case 'X' -> v.toString(16).toUpperCase();
            case 'o' -> v.toString(8);
            case 'b' -> v.toString(2);
            default -> v.toString();
        };
        return MlString.of(out);
    }
}
