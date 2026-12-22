package org.ocaml4j.core.prims;

import org.ocaml4j.core.Block;
import org.ocaml4j.core.Closure;
import org.ocaml4j.core.CodePointer;
import org.ocaml4j.core.Custom;
import org.ocaml4j.core.FloatBlock;
import org.ocaml4j.core.MlString;
import org.ocaml4j.core.Primitive;
import org.ocaml4j.core.Tags;
import org.ocaml4j.core.Values;
import org.ocaml4j.core.compiled.Rt;

/** Generic hashing (exact port of runtime/hash.c, MurmurHash3-based). */
public final class HashPrims {
    private HashPrims() {}

    private static final int HASH_QUEUE_SIZE = 256;
    private static final int MAX_FORWARD_DEREFERENCE = 1000;

    public static int mix(int h, int d) {
        d *= 0xcc9e2d51;
        d = Integer.rotateLeft(d, 15);
        d *= 0x1b873593;
        h ^= d;
        h = Integer.rotateLeft(h, 13);
        h = h * 5 + 0xe6546b64;
        return h;
    }

    public static int finalMix(int h) {
        h ^= h >>> 16;
        h *= 0x85ebca6b;
        h ^= h >>> 13;
        h *= 0xc2b2ae35;
        h ^= h >>> 16;
        return h;
    }

    /** caml_hash_mix_intnat on a raw (tagged) machine word. */
    public static int mixIntnat(int h, long d) {
        int n = (int) ((d >> 32) ^ (d >> 63) ^ d);
        return mix(h, n);
    }

    public static int mixInt64(int h, long d) {
        h = mix(h, (int) d);
        return mix(h, (int) (d >>> 32));
    }

    public static int mixDouble(int hash, double d) {
        long bits = Double.doubleToRawLongBits(d);
        int h = (int) (bits >>> 32);
        int l = (int) bits;
        if ((h & 0x7FF00000) == 0x7FF00000 && (l | (h & 0xFFFFF)) != 0) {
            h = 0x7FF00000;
            l = 0x00000001;
        } else if (h == 0x80000000 && l == 0) {
            h = 0;
        }
        hash = mix(hash, l);
        hash = mix(hash, h);
        return hash;
    }

    public static int mixFloat(int hash, float f) {
        int n = Float.floatToRawIntBits(f);
        if ((n & 0x7F800000) == 0x7F800000 && (n & 0x007FFFFF) != 0) {
            n = 0x7F800001;
        } else if (n == 0x80000000) {
            n = 0;
        }
        return mix(hash, n);
    }

    public static int mixString(int h, byte[] s) {
        int len = s.length;
        int end = len & ~3;
        for (int i = 0; i < end; i += 4) {
            h = mix(h, Rt.load32(s, i));
        }
        return switch (len - end) {
            case 1 -> mix(h, s[end] & 0xFF) ^ len;
            case 2 -> mix(h, (int) Rt.load16(s, end)) ^ len;
            case 3 -> mix(h, (int) Rt.load16(s, end) | ((s[end + 2] & 0xFF) << 16)) ^ len;
            default -> h ^ len;
        };
    }

    /** The tagged representation of an OCaml int. */
    private static long tagged(long n) {
        return (n << 1) | 1;
    }

    private static long header(int wosize, int tag) {
        return ((long) wosize << 10) | tag;
    }

    /**
     * caml_hash of an int or a string, which needs no traversal: the same result as {@link #hash},
     * or null for any other value. Small enough to compile inline at a call site.
     */
    public static Object hashScalar(Object count, Object seed, Object obj) {
        if ((Long) count <= 0) return null;
        int h = (int) (long) (Long) seed;
        if (obj instanceof Long l) h = mixIntnat(h, tagged(l));
        else if (obj instanceof MlString s) h = mixString(h, s.bytes);
        else return null;
        return (long) (finalMix(h) & 0x3FFFFFFF);
    }

    @Primitive("caml_hash")
    public static Object hash(Object count, Object limit, Object seed, Object obj) {
        return hashLong((Long) count, (Long) limit, (Long) seed, obj);
    }

    /** Keep the integer-key path small enough to inline into compiled lookups. */
    public static long hashLong(long count, long limit, long seed, Object obj) {
        int h = (int) seed;
        if (count <= 0) return finalMix(h) & 0x3FFFFFFF;
        if (obj instanceof Long l) return finalMix(mixIntnat(h, tagged(l))) & 0x3FFFFFFF;
        return hashNonInt(count, limit, h, obj);
    }

    private static long hashNonInt(long count, long limit, int h, Object obj) {
        if (obj instanceof MlString s) return finalMix(mixString(h, s.bytes)) & 0x3FFFFFFF;
        long sz = limit;
        if (sz < 0 || sz > HASH_QUEUE_SIZE) sz = HASH_QUEUE_SIZE;
        long num = count;
        Object[] queue = new Object[HASH_QUEUE_SIZE];
        int rd = 0;
        int wr = 1;
        queue[0] = obj;
        while (rd < wr && num > 0) {
            Object v = queue[rd++];
            again:
            while (true) {
                if (v instanceof Long l) {
                    h = mixIntnat(h, tagged(l));
                    num--;
                    break;
                }
                if (v instanceof MlString s) {
                    h = mixString(h, s.bytes);
                    num--;
                    break;
                }
                if (v instanceof Double d) {
                    h = mixDouble(h, d);
                    num--;
                    break;
                }
                if (v instanceof FloatBlock fb) {
                    for (double d : fb.toArray()) {
                        h = mixDouble(h, d);
                        num--;
                        if (num <= 0) break;
                    }
                    break;
                }
                if (v instanceof Custom c) {
                    try {
                        long n = c.hash();
                        h = mix(h, (int) n);
                        num--;
                    } catch (UnsupportedOperationException ignored) {
                        // no hash function: do nothing
                    }
                    break;
                }
                if (v instanceof org.ocaml4j.core.compiled.Clo c) {
                    // a compiled closure: its offset and header, then its free variables
                    if (c.base != 0) h = mix(h, c.base * 8);
                    h = mix(h, (int) header(c.words(), Tags.CLOSURE));
                    for (Object f : c.toWords()) {
                        if (f == null || f instanceof org.ocaml4j.core.compiled.Code) continue;
                        if (wr >= sz) break;
                        queue[wr++] = f;
                    }
                    break;
                }
                if (v instanceof Closure c) {
                    if (c.base != 0) {
                        // Infix closure: mix the offset (in bytes) and continue with the whole block
                        h = mix(h, c.base * 8);
                        v = c.block.closures[0];
                        continue again;
                    }
                    Object[] fields = c.block.fields;
                    int startenv = startEnv(c);
                    h = mix(h, (int) header(fields.length, Tags.CLOSURE));
                    int i;
                    for (i = 0; i < startenv; i++) {
                        h = mixIntnat(h, closureWord(fields, i));
                        num--;
                    }
                    for (; i < fields.length; i++) {
                        if (wr >= sz) break;
                        queue[wr++] = fields[i];
                    }
                    break;
                }
                if (v instanceof Block b) {
                    switch (b.tag) {
                        case Tags.ABSTRACT:
                            break again;
                        case Tags.FORWARD: {
                            Object x = v;
                            for (int i = MAX_FORWARD_DEREFERENCE; i > 0; i--) {
                                x = ((Block) x).get(0);
                                if (!(x instanceof Block xb) || xb.tag != Tags.FORWARD) {
                                    v = x;
                                    continue again;
                                }
                            }
                            break again;
                        }
                        case Tags.OBJECT:
                            h = mixIntnat(h, tagged((Long) b.get(1)));
                            num--;
                            break again;
                        case Tags.CONT:
                            break again;
                        default:
                            h = mix(h, (int) header(b.size(), b.tag));
                            for (int i = 0; i < b.size(); i++) {
                                if (wr >= sz) break;
                                queue[wr++] = b.get(i);
                            }
                            break again;
                    }
                }
                // Abstract payloads and other runtime objects: contents unknown.
                break;
            }
        }
        h = finalMix(h);
        return (long) (h & 0x3FFFFFFF);
    }

    private static int startEnv(Closure c) {
        Object info = c.block.get(1);
        if (info instanceof Long l) {
            return (int) (l & ((1L << 55) - 1));
        }
        return 2;
    }

    /** A pseudo machine word for code pointers and closure info, stable within a run. */
    private static long closureWord(Object[] fields, int i) {
        Object f = fields[i];
        if (f instanceof CodePointer cp) return (long) cp.pc() * 4;
        if (f instanceof Long l) return tagged(l);
        return 0;
    }

    @Primitive("caml_string_hash")
    public static Object stringHash(Object seed, Object s) {
        int h = (int) (long) (Long) seed;
        h = mixString(h, ((MlString) s).bytes);
        h = finalMix(h);
        return (long) (h & 0x3FFFFFFF);
    }

    static boolean isBlock(Object v) {
        return !(v instanceof Long);
    }

    static Block unused() {
        return null;
    }
}
