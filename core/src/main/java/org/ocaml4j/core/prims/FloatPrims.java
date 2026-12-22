package org.ocaml4j.core.prims;

import static org.ocaml4j.core.GuestAllocations.floatResult;

import java.util.regex.Pattern;

import org.ocaml4j.core.Block;
import org.ocaml4j.core.CFormat;
import org.ocaml4j.core.MlError;
import org.ocaml4j.core.MlString;
import org.ocaml4j.core.Primitive;
import org.ocaml4j.core.Values;

/** Float primitives (runtime/floats.c). */
public final class FloatPrims {
    private FloatPrims() {}

    static double d(Object v) {
        return (Double) v;
    }

    /** C conversion double -> int64 (truncation; out-of-range gives min_int64 like x86). */
    static long toLongC(double x) {
        if (Double.isNaN(x) || x >= 0x1p63 || x < -0x1p63) return Long.MIN_VALUE;
        return (long) x;
    }

    @Primitive("caml_format_float")
    public static Object formatFloat(Object fmt, Object x) {
        return MlString.of(CFormat.formatFloat(((MlString) fmt).toJavaString(), d(x)));
    }

    /** Exact port of caml_hexstring_of_float (runtime/floats.c), used by %h and %#F. */
    @Primitive("caml_hexstring_of_float")
    public static Object hexstring(Object x, Object vprec, Object vstyle) {
        long bits = Double.doubleToRawLongBits(d(x));
        long prec = (Long) vprec;
        int style = (int) (long) (Long) vstyle;
        boolean sign = bits < 0;
        int exp = (int) ((bits >>> 52) & 0x7FF);
        long m = bits & ((1L << 52) - 1);
        StringBuilder sb = new StringBuilder();
        if (sign) sb.append('-');
        else if (style == '+') sb.append('+');
        else if (style == ' ') sb.append(' ');
        if (exp == 0x7FF) {
            sb.append(m == 0 ? "infinity" : "nan");
            return MlString.of(sb.toString());
        }
        sb.append("0x");
        if (exp == 0) {
            if (m != 0) exp = -1022;
        } else {
            exp -= 1023;
            m |= 1L << 52;
        }
        if (prec >= 0 && prec < 13) {
            int i = 52 - (int) prec * 4;
            long unit = 1L << i;
            long half = unit >>> 1;
            long mask = unit - 1;
            long frac = m & mask;
            m &= ~mask;
            if (Long.compareUnsigned(frac, half) > 0 || (frac == half && (m & unit) != 0)) m += unit;
        }
        int dgt = (int) (m >>> 52);
        sb.append(Character.forDigit(dgt, 16));
        m = (m << 4) & ((1L << 56) - 1);
        if (prec >= 0 ? prec > 0 : m != 0) {
            sb.append('.');
            while (prec >= 0 ? prec > 0 : m != 0) {
                dgt = (int) (m >>> 52);
                sb.append(Character.forDigit(dgt, 16));
                m = (m << 4) & ((1L << 56) - 1);
                prec--;
            }
        }
        sb.append('p').append(exp >= 0 ? "+" : "").append(exp);
        return MlString.of(sb.toString());
    }

    private static final Pattern DEC = Pattern.compile(
            "[+-]?(\\d+(\\.\\d*)?|\\.\\d+)([eE][+-]?\\d+)?");
    private static final Pattern HEX = Pattern.compile(
            "[+-]?0[xX]([0-9a-fA-F]+(\\.[0-9a-fA-F]*)?|\\.[0-9a-fA-F]+)([pP][+-]?\\d+)?");

    @Primitive("caml_float_of_string")
    public static Object floatOfString(Object s) {
        String str = ((MlString) s).toJavaString().replace("_", "");
        String t = str.stripLeading();
        String lower = t.toLowerCase();
        String unsigned = lower.startsWith("-") || lower.startsWith("+") ? lower.substring(1) : lower;
        boolean neg = lower.startsWith("-");
        if (unsigned.equals("nan")) return Double.NaN;
        if (unsigned.equals("inf") || unsigned.equals("infinity")) {
            return neg ? Double.NEGATIVE_INFINITY : Double.POSITIVE_INFINITY;
        }
        if (DEC.matcher(t).matches()) return Double.parseDouble(t);
        if (HEX.matcher(t).matches()) {
            String h = t;
            if (!h.contains("p") && !h.contains("P")) h = h + "p0";
            if (h.matches("[+-]?0[xX]\\..*")) h = h.replaceFirst("0([xX])\\.", "0$10.");
            return Double.parseDouble(h);
        }
        throw MlError.failure("float_of_string");
    }

    @Primitive("caml_int_of_float") public static Object intOfFloat(Object x) { return Values.wrap(toLongC(d(x))); }
    @Primitive("caml_float_of_int") public static Object floatOfInt(Object x) { return floatResult((double) (Long) x); }
    @Primitive("caml_neg_float") public static Object neg(Object x) { return floatResult(-d(x)); }
    @Primitive("caml_abs_float") public static Object abs(Object x) { return floatResult(Math.abs(d(x))); }
    @Primitive("caml_add_float") public static Object add(Object x, Object y) { return floatResult(d(x) + d(y)); }
    @Primitive("caml_sub_float") public static Object sub(Object x, Object y) { return floatResult(d(x) - d(y)); }
    @Primitive("caml_mul_float") public static Object mul(Object x, Object y) { return floatResult(d(x) * d(y)); }
    @Primitive("caml_div_float") public static Object div(Object x, Object y) { return floatResult(d(x) / d(y)); }
    @Primitive("caml_exp_float") public static Object exp(Object x) { return floatResult(Math.exp(d(x))); }
    @Primitive("caml_exp2_float") public static Object exp2(Object x) { return floatResult(Math.pow(2.0, d(x))); }
    @Primitive("caml_trunc_float") public static Object trunc(Object x) { double v = d(x); return floatResult(v < 0 ? Math.ceil(v) : Math.floor(v)); }

    @Primitive("caml_round_float")
    public static Object round(Object x) {
        double v = d(x);
        if (Double.isNaN(v) || Double.isInfinite(v)) return v;
        double a = Math.abs(v);
        double t = Math.floor(a);
        if (a - t >= 0.5) t += 1.0;
        return Math.copySign(t, v);
    }

    @Primitive("caml_floor_float") public static Object floor(Object x) { return floatResult(Math.floor(d(x))); }
    @Primitive("caml_ceil_float") public static Object ceil(Object x) { return floatResult(Math.ceil(d(x))); }
    @Primitive("caml_nextafter_float") public static Object nextafter(Object x, Object y) { return floatResult(Math.nextAfter(d(x), d(y))); }
    @Primitive("caml_fma_float") public static Object fma(Object x, Object y, Object z) { return floatResult(Math.fma(d(x), d(y), d(z))); }
    @Primitive("caml_fmod_float") public static Object fmod(Object x, Object y) { return floatResult(d(x) % d(y)); }

    @Primitive("caml_frexp_float")
    public static Object frexp(Object x) {
        double v = d(x);
        if (v == 0 || Double.isNaN(v) || Double.isInfinite(v)) {
            return Block.of(0, v, 0L);
        }
        int e = Math.getExponent(v);
        double m;
        if (e == Double.MIN_EXPONENT - 1) {
            // subnormal
            double scaled = v * 0x1p54;
            e = Math.getExponent(scaled) - 54;
            m = Math.scalb(v, -(e + 1));
        } else {
            m = Math.scalb(v, -(e + 1));
        }
        return Block.of(0, m, (long) (e + 1));
    }

    @Primitive("caml_ldexp_float") public static Object ldexp(Object x, Object n) { return floatResult(Math.scalb(d(x), (int) Math.max(Math.min((Long) n, 10000), -10000))); }
    @Primitive("caml_log_float") public static Object log(Object x) { return floatResult(Math.log(d(x))); }
    @Primitive("caml_log10_float")
    public static Object log10(Object x) {
        double v = d(x);
        if (LibM.LOG10 != null) return LibM.call(LibM.LOG10, v);
        return floatResult(Math.log10(v));
    }

    /**
     * log2 and log10 from the platform's libm, as ocamlrun computes them, where native access
     * is available: log(x)/log(2) is off by an ulp for some x, and Math.log10 of a negative
     * number gives a NaN with the sign bit set where glibc's has it clear.
     */
    private static final class LibM {
        static final java.lang.invoke.MethodHandle LOG2 = find("log2");
        static final java.lang.invoke.MethodHandle LOG10 = find("log10");

        private static java.lang.invoke.MethodHandle find(String name) {
            if (!org.ocaml4j.core.Platform.SUPPORTED) return null;
            try {
                java.lang.foreign.Linker linker = java.lang.foreign.Linker.nativeLinker();
                return linker.defaultLookup().find(name)
                        .map(sym -> linker.downcallHandle(sym, java.lang.foreign.FunctionDescriptor.of(
                                java.lang.foreign.ValueLayout.JAVA_DOUBLE, java.lang.foreign.ValueLayout.JAVA_DOUBLE),
                                java.lang.foreign.Linker.Option.critical(false)))
                        .orElse(null);
            } catch (RuntimeException | Error e) {
                return null; // no native access (e.g. --enable-native-access refused): use Java
            }
        }

        static double call(java.lang.invoke.MethodHandle h, double v) {
            try {
                return (double) h.invokeExact(v);
            } catch (Throwable t) {
                throw new IllegalStateException(t);
            }
        }
    }

    @Primitive("caml_log2_float")
    public static Object log2(Object x) {
        double v = d(x);
        if (LibM.LOG2 != null) return LibM.call(LibM.LOG2, v);
        if (v > 0 && !Double.isInfinite(v)) {
            int e = Math.getExponent(v);
            if (e > Double.MIN_EXPONENT - 1 && Math.scalb(1.0, e) == v) return (double) e;
        }
        return Math.log(v) / Math.log(2.0);
    }

    @Primitive("caml_modf_float")
    public static Object modf(Object x) {
        double v = d(x);
        double ip = v < 0 ? Math.ceil(v) : Math.floor(v);
        double fp = Double.isInfinite(v) ? Math.copySign(0.0, v) : v - ip;
        return Block.of(0, Math.copySign(fp, v), ip);
    }

    @Primitive("caml_sqrt_float") public static Object sqrt(Object x) { return floatResult(Math.sqrt(d(x))); }
    @Primitive("caml_cbrt_float") public static Object cbrt(Object x) { return floatResult(Math.cbrt(d(x))); }
    @Primitive("caml_power_float") public static Object pow(Object x, Object y) { return floatResult(Math.pow(d(x), d(y))); }
    @Primitive("caml_sin_float") public static Object sin(Object x) { return floatResult(Math.sin(d(x))); }
    @Primitive("caml_sinh_float") public static Object sinh(Object x) { return floatResult(Math.sinh(d(x))); }
    @Primitive("caml_cos_float") public static Object cos(Object x) { return floatResult(Math.cos(d(x))); }
    @Primitive("caml_cosh_float") public static Object cosh(Object x) { return floatResult(Math.cosh(d(x))); }
    @Primitive("caml_tan_float") public static Object tan(Object x) { return floatResult(Math.tan(d(x))); }
    @Primitive("caml_tanh_float") public static Object tanh(Object x) { return floatResult(Math.tanh(d(x))); }
    @Primitive("caml_asin_float") public static Object asin(Object x) { return floatResult(Math.asin(d(x))); }
    @Primitive("caml_acos_float") public static Object acos(Object x) { return floatResult(Math.acos(d(x))); }
    @Primitive("caml_atan_float") public static Object atan(Object x) { return floatResult(Math.atan(d(x))); }
    @Primitive("caml_atan2_float") public static Object atan2(Object x, Object y) { return floatResult(Math.atan2(d(x), d(y))); }
    @Primitive("caml_hypot_float") public static Object hypot(Object x, Object y) { return floatResult(Math.hypot(d(x), d(y))); }
    @Primitive("caml_expm1_float") public static Object expm1(Object x) { return floatResult(Math.expm1(d(x))); }
    @Primitive("caml_log1p_float") public static Object log1p(Object x) { return floatResult(Math.log1p(d(x))); }
    @Primitive("caml_copysign_float") public static Object copysign(Object x, Object y) { return floatResult(Math.copySign(d(x), d(y))); }

    @Primitive("caml_asinh_float")
    public static Object asinh(Object x) {
        double v = d(x);
        double a = Math.abs(v);
        double r = Math.log1p(a + a * a / (1 + Math.sqrt(1 + a * a)));
        if (a > 1e8) r = Math.log(a) + Math.log(2);
        return Math.copySign(r, v);
    }

    @Primitive("caml_acosh_float")
    public static Object acosh(Object x) {
        double v = d(x);
        if (v > 1e8) return Math.log(v) + Math.log(2);
        return Math.log(v + Math.sqrt(v * v - 1));
    }

    @Primitive("caml_atanh_float")
    public static Object atanh(Object x) {
        double v = d(x);
        return 0.5 * Math.log1p(2 * v / (1 - v));
    }

    @Primitive("caml_erf_float") public static Object erf(Object x) { return floatResult(erf(d(x))); }
    @Primitive("caml_erfc_float") public static Object erfc(Object x) { return floatResult(1.0 - erf(d(x))); }

    /** erf via the Abramowitz-Stegun 7.1.26-style high precision series/continued fraction. */
    static double erf(double x) {
        if (Double.isNaN(x)) return x;
        double ax = Math.abs(x);
        double r;
        if (ax < 2.5) {
            // Maclaurin series
            double sum = ax;
            double term = ax;
            double x2 = ax * ax;
            for (int n = 1; n < 100; n++) {
                term *= -x2 / n;
                double add = term / (2 * n + 1);
                sum += add;
                if (Math.abs(add) < 1e-17 * Math.abs(sum)) break;
            }
            r = 2 / Math.sqrt(Math.PI) * sum;
        } else if (ax < 6) {
            // continued fraction for erfc
            double f = 0;
            for (int n = 60; n >= 1; n--) f = n / 2.0 / (ax + f);
            r = 1 - Math.exp(-ax * ax) / Math.sqrt(Math.PI) / (ax + f);
        } else {
            r = 1;
        }
        return Math.copySign(r, x);
    }

    @Primitive({"caml_signbit", "caml_signbit_float"})
    public static Object signbit(Object x) {
        return Values.bool(Double.doubleToRawLongBits(d(x)) < 0);
    }

    @Primitive("caml_eq_float") public static Object eq(Object x, Object y) { return Values.bool(d(x) == d(y)); }
    @Primitive("caml_neq_float") public static Object neq(Object x, Object y) { return Values.bool(d(x) != d(y)); }
    @Primitive("caml_le_float") public static Object le(Object x, Object y) { return Values.bool(d(x) <= d(y)); }
    @Primitive("caml_lt_float") public static Object lt(Object x, Object y) { return Values.bool(d(x) < d(y)); }
    @Primitive("caml_ge_float") public static Object ge(Object x, Object y) { return Values.bool(d(x) >= d(y)); }
    @Primitive("caml_gt_float") public static Object gt(Object x, Object y) { return Values.bool(d(x) > d(y)); }

    @Primitive("caml_float_compare")
    public static Object compare(Object x, Object y) {
        double f = d(x);
        double g = d(y);
        long r = (f > g ? 1 : 0) - (f < g ? 1 : 0) + (f == f ? 1 : 0) - (g == g ? 1 : 0);
        return r;
    }

    @Primitive("caml_classify_float")
    public static Object classify(Object x) {
        double v = d(x);
        if (Double.isNaN(v)) return 4L;
        if (Double.isInfinite(v)) return 3L;
        if (v == 0) return 2L;
        if (Math.abs(v) < Double.MIN_NORMAL) return 1L;
        return 0L;
    }
}
