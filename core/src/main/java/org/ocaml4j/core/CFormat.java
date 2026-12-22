package org.ocaml4j.core;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.math.MathContext;
import java.math.RoundingMode;

/**
 * Emulation of C printf for the single-conversion formats that OCaml's runtime
 * passes to sprintf (caml_format_int, caml_format_float, caml_int64_format, ...).
 * Output must match glibc exactly.
 */
public final class CFormat {
    private CFormat() {}

    /** A parsed format: %[flags][width][.precision][length]conv. */
    public static final class Spec {
        boolean left, plus, space, alt, zero;
        int width = -1;
        int precision = -1;
        char conv;
    }

    public static Spec parse(String fmt) {
        Spec s = new Spec();
        int i = fmt.indexOf('%');
        if (i < 0) throw MlError.invalidArgument("format: bad format");
        i++;
        loop:
        while (i < fmt.length()) {
            switch (fmt.charAt(i)) {
                case '-' -> s.left = true;
                case '+' -> s.plus = true;
                case ' ' -> s.space = true;
                case '#' -> s.alt = true;
                case '0' -> s.zero = true;
                default -> {
                    break loop;
                }
            }
            i++;
        }
        int w = 0;
        boolean hasW = false;
        while (i < fmt.length() && Character.isDigit(fmt.charAt(i))) {
            w = w * 10 + (fmt.charAt(i++) - '0');
            hasW = true;
        }
        if (hasW) s.width = w;
        if (i < fmt.length() && fmt.charAt(i) == '.') {
            i++;
            int p = 0;
            while (i < fmt.length() && Character.isDigit(fmt.charAt(i))) {
                p = p * 10 + (fmt.charAt(i++) - '0');
            }
            s.precision = p;
        }
        while (i < fmt.length() && "lLnhqjzt".indexOf(fmt.charAt(i)) >= 0) i++;
        if (i >= fmt.length()) throw MlError.invalidArgument("format: bad format");
        s.conv = fmt.charAt(i);
        return s;
    }

    // ------------------------------------------------------------------ integers

    /**
     * Formats an integer. For unsigned conversions (u, x, X, o) {@code value} is
     * interpreted as an unsigned 64-bit number.
     */
    public static String formatInt(String fmt, long value) {
        Spec s = parse(fmt);
        String digits;
        String sign = "";
        String prefix = "";
        switch (s.conv) {
            case 'd', 'i' -> {
                if (value < 0) {
                    sign = "-";
                    digits = value == Long.MIN_VALUE ? "9223372036854775808" : Long.toString(-value);
                } else {
                    digits = Long.toString(value);
                    if (s.plus) sign = "+";
                    else if (s.space) sign = " ";
                }
            }
            case 'u' -> digits = Long.toUnsignedString(value);
            case 'x' -> {
                digits = Long.toHexString(value);
                if (s.alt && value != 0) prefix = "0x";
            }
            case 'X' -> {
                digits = Long.toHexString(value).toUpperCase();
                if (s.alt && value != 0) prefix = "0X";
            }
            case 'o' -> {
                digits = Long.toOctalString(value);
                if (s.alt && !digits.startsWith("0")) digits = "0" + digits;
            }
            default -> throw MlError.invalidArgument("format_int: bad conversion");
        }
        if (s.precision >= 0) {
            if (s.precision == 0 && value == 0) {
                digits = "";
            }
            if (digits.length() < s.precision) {
                digits = "0".repeat(s.precision - digits.length()) + digits;
            }
        }
        boolean zeroPad = s.zero && !s.left && s.precision < 0;
        return pad(s, sign + prefix, digits, zeroPad);
    }

    private static String pad(Spec s, String prefix, String body, boolean zeroPad) {
        int len = prefix.length() + body.length();
        if (s.width <= len) return prefix + body;
        int n = s.width - len;
        if (s.left) return prefix + body + " ".repeat(n);
        if (zeroPad) return prefix + "0".repeat(n) + body;
        return " ".repeat(n) + prefix + body;
    }

    // ------------------------------------------------------------------ floats

    public static String formatFloat(String fmt, double x) {
        Spec s = parse(fmt);
        boolean upper = Character.isUpperCase(s.conv);
        char conv = Character.toLowerCase(s.conv);
        boolean neg = (Double.doubleToRawLongBits(x) < 0);
        String sign = neg ? "-" : (s.plus ? "+" : (s.space ? " " : ""));
        if (Double.isNaN(x) || Double.isInfinite(x)) {
            String body = Double.isNaN(x) ? "nan" : "inf";
            if (upper) body = body.toUpperCase();
            return pad(s, sign, body, false);
        }
        double ax = Math.abs(x);
        int prec = s.precision < 0 ? 6 : s.precision;
        String body = switch (conv) {
            case 'f' -> fixed(ax, prec, s.alt);
            case 'e' -> exponent(ax, prec, s.alt, upper);
            case 'g' -> general(ax, prec, s.alt, upper);
            case 'a' -> hex(ax, s.precision, s.alt, upper);
            default -> throw MlError.invalidArgument("format_float: bad conversion");
        };
        return pad(s, sign, body, s.zero && !s.left);
    }

    // Fast paths. BigDecimal(ax) is exact and was most of the cost of printing a float; for the
    // usual sizes ax * 10^e can be rounded to an integer with one double operation instead:
    // 10^|e| is exact for |e| <= 22, the multiplication or division is correctly rounded, so
    // below 2^40 its error is at most 2^-13, and the rounded integer is certain when the
    // product's fraction is not within 2^-11 of one half. Otherwise the BigDecimal path decides.

    private static final double[] POW10 = new double[23];

    static {
        double p = 1;
        for (int i = 0; i < POW10.length; i++) {
            POW10[i] = p;
            p *= 10;
        }
    }

    /** ax * 10^e rounded to the nearest integer (ties are never decided here), or -1 if unsure. */
    private static long roundScaled(double ax, int e) {
        if (e > 22 || e < -22) return -1;
        double v = e >= 0 ? ax * POW10[e] : ax / POW10[-e];
        if (!(v < 0x1p40)) return -1;
        double fl = Math.floor(v), frac = v - fl;
        if (Math.abs(frac - 0.5) <= 0x1p-11) return -1;
        return (long) fl + (frac > 0.5 ? 1 : 0);
    }

    /** n / 10^prec in plain notation with prec decimals. */
    private static String plain(long n, int prec) {
        String d = Long.toString(n);
        if (prec == 0) return d;
        if (d.length() <= prec) d = "0".repeat(prec + 1 - d.length()) + d;
        int point = d.length() - prec;
        return d.substring(0, point) + "." + d.substring(point);
    }

    /**
     * ax (> 0) rounded to p significant digits: {digits, decimal exponent of the first}, digits
     * having exactly p digits; or null if unsure.
     */
    private static long[] significant(double ax, int p) {
        if (p > 17) return null;
        int x = (int) Math.floor(Math.log10(ax));
        long n = roundScaled(ax, p - 1 - x);
        if (n < 0) return null;
        long lo = (long) POW10[p - 1], hi = (long) POW10[p];
        if (n == hi) return new long[] {lo, x + 1}; // rounded up to the next power of 10
        if (n < lo || n > hi) return null; // log10 was off by one
        return new long[] {n, x};
    }

    private static String fixed(double ax, int prec, boolean alt) {
        long n = roundScaled(ax, prec);
        if (n >= 0) return prec == 0 && alt ? plain(n, 0) + "." : plain(n, prec);
        BigDecimal bd = new BigDecimal(ax).setScale(prec, RoundingMode.HALF_EVEN);
        String r = bd.toPlainString();
        if (prec == 0 && alt) r = r + ".";
        return r;
    }

    private static String exponent(double ax, int prec, boolean alt, boolean upper) {
        String mant;
        int exp;
        long[] sd = ax == 0 ? null : significant(ax, prec + 1);
        if (ax == 0) {
            mant = prec == 0 ? "0" : "0." + "0".repeat(prec);
            exp = 0;
        } else if (sd != null) {
            String digits = Long.toString(sd[0]);
            exp = (int) sd[1];
            mant = prec == 0 ? digits : digits.charAt(0) + "." + digits.substring(1);
        } else {
            BigDecimal bd = new BigDecimal(ax).round(new MathContext(prec + 1, RoundingMode.HALF_EVEN));
            BigInteger unscaled = bd.unscaledValue();
            String digits = unscaled.toString();
            // value = unscaled * 10^-scale ; normalise to digits.length() == prec+1
            exp = digits.length() - 1 - bd.scale();
            if (digits.length() < prec + 1) {
                digits = digits + "0".repeat(prec + 1 - digits.length());
            } else if (digits.length() > prec + 1) {
                digits = digits.substring(0, prec + 1);
            }
            mant = prec == 0 ? digits : digits.charAt(0) + "." + digits.substring(1);
        }
        if (prec == 0 && alt) mant = mant + ".";
        String es = Integer.toString(Math.abs(exp));
        if (es.length() < 2) es = "0" + es;
        return mant + (upper ? "E" : "e") + (exp < 0 ? "-" : "+") + es;
    }

    private static String general(double ax, int prec, boolean alt, boolean upper) {
        int p = prec == 0 ? 1 : prec;
        int x;
        long[] sd = ax == 0 || alt ? null : significant(ax, p); // %#g: BigDecimal path
        if (ax == 0) {
            x = 0;
        } else if (sd != null) {
            x = (int) sd[1];
            String r;
            if (p > x && x >= -4) {
                r = plain(sd[0], p - 1 - x); // the p digits with the point placed
            } else {
                String digits = Long.toString(sd[0]);
                String es = Integer.toString(Math.abs(x));
                if (es.length() < 2) es = "0" + es;
                r = (p == 1 ? digits : digits.charAt(0) + "." + digits.substring(1))
                        + (upper ? "E" : "e") + (x < 0 ? "-" : "+") + es;
            }
            return stripZeros(r);
        } else {
            BigDecimal bd = new BigDecimal(ax).round(new MathContext(p, RoundingMode.HALF_EVEN));
            x = bd.precision() - 1 - bd.scale();
        }
        String r;
        if (p > x && x >= -4) {
            r = fixed(ax, p - 1 - x, alt);
        } else {
            r = exponent(ax, p - 1, alt, upper);
        }
        if (!alt) r = stripZeros(r);
        return r;
    }

    private static String stripZeros(String r) {
        int e = r.indexOf('e');
        if (e < 0) e = r.indexOf('E');
        String mant = e < 0 ? r : r.substring(0, e);
        String rest = e < 0 ? "" : r.substring(e);
        if (mant.indexOf('.') >= 0) {
            int end = mant.length();
            while (mant.charAt(end - 1) == '0') end--;
            if (mant.charAt(end - 1) == '.') end--;
            mant = mant.substring(0, end);
        }
        return mant + rest;
    }

    private static String hex(double ax, int prec, boolean alt, boolean upper) {
        String r;
        if (ax == 0) {
            r = "0x0" + (prec > 0 ? "." + "0".repeat(prec) : "") + "p+0";
        } else {
            long bits = Double.doubleToRawLongBits(ax);
            int e = (int) ((bits >>> 52) & 0x7FF);
            long m = bits & ((1L << 52) - 1);
            int lead = 1;
            if (e == 0) {
                lead = 0;
                e = -1022;
            } else {
                e -= 1023;
            }
            String frac = String.format("%013x", m);
            if (prec >= 0 && prec < 13) {
                // round mantissa to prec hex digits, half to even
                long full = ((long) lead << 52) | m;
                int drop = (13 - prec) * 4;
                long q = full >>> drop;
                long rem = full & ((1L << drop) - 1);
                long half = 1L << (drop - 1);
                if (rem > half || (rem == half && (q & 1) == 1)) q++;
                lead = (int) (q >>> (prec * 4));
                long fr = q & ((1L << (prec * 4)) - 1);
                frac = prec == 0 ? "" : String.format("%0" + prec + "x", fr);
            } else {
                frac = frac.replaceAll("0+$", "");
                if (prec > 13) frac = frac + "0".repeat(prec - frac.length());
            }
            r = "0x" + lead + (frac.isEmpty() ? (alt ? "." : "") : "." + frac) + "p" + (e >= 0 ? "+" : "") + e;
        }
        return upper ? r.toUpperCase() : r;
    }
}
