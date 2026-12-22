package org.ocaml4j.core;

/**
 * Helpers for the value representation:
 * <ul>
 *   <li>OCaml int, char, bool, unit and constant constructors: {@link Long},
 *       always kept within 63 bits ({@link #wrap});</li>
 *   <li>boxed float: {@link Double};</li>
 *   <li>blocks: {@link Block}, {@link FloatBlock}, {@link MlString},
 *       {@link Closure}, {@link Custom}, {@link Abstract}.</li>
 * </ul>
 */
public final class Values {
    private Values() {}

    public static final Long UNIT = 0L;
    public static final Long FALSE = 0L;
    public static final Long TRUE = 1L;
    public static final long MAX_INT = (1L << 62) - 1;
    public static final long MIN_INT = -(1L << 62);

    /** Wraps a 64-bit result to OCaml's 63-bit int range. */
    public static long wrap(long v) {
        return (v << 1) >> 1;
    }

    public static Long bool(boolean b) {
        return b ? TRUE : FALSE;
    }

    public static boolean isTrue(Object v) {
        return !(v instanceof Long l) || l != 0;
    }

    public static boolean isInt(Object v) {
        return v instanceof Long;
    }

    public static long toLong(Object v) {
        return (Long) v;
    }

    public static int toInt(Object v) {
        return (int) (long) (Long) v;
    }

    public static double toDouble(Object v) {
        return (Double) v;
    }

    /** Physical equality (==) as the C runtime would compute it. */
    public static boolean physEq(Object a, Object b) {
        if (a instanceof Long la && b instanceof Long lb) {
            return la.longValue() == lb.longValue();
        }
        return a == b;
    }

    /** Tag_val for a block value. Must not be called on immediates. */
    public static int tagOf(Object v) {
        if (v instanceof Block b) return b.tag;
        if (v instanceof MlString) return Tags.STRING;
        if (v instanceof Double) return Tags.DOUBLE;
        if (v instanceof FloatBlock) return Tags.DOUBLE_ARRAY;
        if (v instanceof Closure c) return c.base == 0 ? Tags.CLOSURE : Tags.INFIX;
        if (v instanceof org.ocaml4j.core.compiled.Clo c) return c.base == 0 ? Tags.CLOSURE : Tags.INFIX;
        if (v instanceof Custom) return Tags.CUSTOM;
        if (v instanceof Abstract) return Tags.ABSTRACT;
        if (v instanceof Ephemeron) return Tags.ABSTRACT;
        if (v instanceof CodePointer) return Tags.ABSTRACT;
        throw new IllegalArgumentException("tagOf: not a block: " + v);
    }

    /** Wosize_val, in OCaml words (floats count as one word on 64-bit). */
    public static int sizeOf(Object v) {
        if (v instanceof Block b) return b.size();
        if (v instanceof MlString s) return s.bytes.length / 8 + 1;
        if (v instanceof Double) return 1;
        if (v instanceof FloatBlock f) return f.size();
        if (v instanceof Closure c) return c.size();
        if (v instanceof org.ocaml4j.core.compiled.Clo c) return c.words() - c.base;
        if (v instanceof Int64Box || v instanceof NativeIntBox || v instanceof Int32Box) return 2;
        if (v instanceof Ephemeron e) return e.length() + 2;
        return 1;
    }

    /** Generic Field(v, i) for Obj.field and GETFIELD on any block. */
    public static Object field(Object v, int i) {
        if (v instanceof Block b) return b.get(i);
        if (v instanceof FloatBlock f) return f.get(i);
        if (v instanceof Closure c) return c.field(i);
        if (v instanceof org.ocaml4j.core.compiled.Clo c) return c.word(c.base + i);
        throw new IllegalArgumentException("field: unsupported value " + debugString(v));
    }

    public static void setField(Object v, int i, Object x) {
        if (v instanceof Block b) {
            b.set(i, x);
        } else if (v instanceof FloatBlock f) {
            f.set(i, (Double) x);
        } else if (v instanceof Closure c) {
            c.setField(i, x);
        } else if (v instanceof org.ocaml4j.core.compiled.Clo c) {
            c.setWord(c.base + i, x);
        } else {
            throw new IllegalArgumentException("set_field: unsupported value " + debugString(v));
        }
    }

    public static String debugString(Object v) {
        StringBuilder sb = new StringBuilder();
        debug(sb, v, 4);
        return sb.toString();
    }

    private static void debug(StringBuilder sb, Object v, int depth) {
        if (v instanceof Long l) {
            sb.append(l);
        } else if (v instanceof Double d) {
            sb.append(d);
        } else if (v instanceof MlString s) {
            sb.append('"').append(s.toJavaString()).append('"');
        } else if (v instanceof Block b) {
            if (depth == 0) {
                sb.append("<block>");
                return;
            }
            sb.append("Block(").append(b.tag).append(")[");
            for (int i = 0; i < b.size(); i++) {
                if (i > 0) sb.append("; ");
                if (i >= 8) {
                    sb.append("...");
                    break;
                }
                debug(sb, b.get(i), depth - 1);
            }
            sb.append(']');
        } else if (v instanceof FloatBlock f) {
            sb.append("[|");
            for (int i = 0; i < f.size() && i < 8; i++) {
                if (i > 0) sb.append("; ");
                sb.append(f.get(i));
            }
            sb.append("|]");
        } else {
            sb.append(v);
        }
    }
}
