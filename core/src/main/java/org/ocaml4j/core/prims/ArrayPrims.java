package org.ocaml4j.core.prims;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import org.ocaml4j.core.ArrayBlock;
import org.ocaml4j.core.Block;
import org.ocaml4j.core.FloatBlock;
import org.ocaml4j.core.MlError;
import org.ocaml4j.core.Primitive;
import org.ocaml4j.core.Values;

/** Array primitives (runtime/array.c). Empty arrays are Atom(0). */
public final class ArrayPrims {
    private ArrayPrims() {}

    static int i(Object v) {
        return (int) (long) (Long) v;
    }

    private static MlError bound() {
        return MlError.invalidArgument("index out of bounds");
    }

    static int length(Object a) {
        if (a instanceof FloatBlock f) return f.size();
        return ((Block) a).size();
    }

    @Primitive({"caml_array_get", "caml_array_get_addr", "caml_array_get_float", "caml_floatarray_get"})
    public static Object get(Object a, Object idx) {
        long n = (Long) idx;
        if (a instanceof FloatBlock f) {
            if (n < 0 || n >= f.size()) throw bound();
            return f.get((int) n);
        }
        Block b = (Block) a; // usually an ArrayBlock, but any block (Obj, array literals of bytecode)
        if (n < 0 || n >= b.size()) throw bound();
        return b.get((int) n);
    }

    @Primitive({"caml_array_unsafe_get", "caml_floatarray_unsafe_get", "caml_array_unsafe_get_float"})
    public static Object unsafeGet(Object a, Object idx) {
        return get(a, idx);
    }

    @Primitive({"caml_array_set", "caml_array_set_addr", "caml_array_set_float", "caml_floatarray_set"})
    public static Object set(Object a, Object idx, Object v) {
        long n = (Long) idx;
        if (a instanceof FloatBlock f) {
            if (n < 0 || n >= f.size()) throw bound();
            f.set((int) n, (Double) v);
            return Values.UNIT;
        }
        Block b = (Block) a;
        if (n < 0 || n >= b.size()) throw bound();
        b.set((int) n, v);
        return Values.UNIT;
    }

    @Primitive({"caml_array_unsafe_set", "caml_floatarray_unsafe_set", "caml_array_unsafe_set_float"})
    public static Object unsafeSet(Object a, Object idx, Object v) {
        return set(a, idx, v);
    }

    @Primitive({"caml_make_vect", "caml_array_make"})
    public static Object makeVect(Object len, Object init) {
        long n = (Long) len;
        if (n < 0 || n > Integer.MAX_VALUE - 8) throw MlError.invalidArgument("Array.make");
        if (n == 0) return Block.atom(0);
        if (init instanceof Double d) {
            double[] a = new double[(int) n];
            Arrays.fill(a, d);
            return new FloatBlock(a);
        }
        if (init instanceof Long x) { // an int array, or one whose elements will be (see ArrayBlock)
            long[] a = new long[(int) n];
            if (x != 0) Arrays.fill(a, x);
            return new ArrayBlock(0, a);
        }
        return Block.array(0, ArrayBlock.filled((int) n, init));
    }

    /** Array.make for arrays that are never flat float arrays (OCaml 5.4+ uniform arrays). */
    @Primitive("caml_uniform_array_make")
    public static Object uniformMake(Object len, Object init) {
        if (!(init instanceof Double)) return makeVect(len, init);
        long n = (Long) len;
        if (n < 0 || n > Integer.MAX_VALUE - 8) throw MlError.invalidArgument("Array.make");
        if (n == 0) return Block.atom(0);
        return Block.array(0, ArrayBlock.filled((int) n, init));
    }

    @Primitive({"caml_floatarray_make", "caml_floatarray_make_unboxed"})
    public static Object floatarrayMake(Object len, Object init) {
        long n = (Long) len;
        if (n < 0 || n > Integer.MAX_VALUE - 8) throw MlError.invalidArgument("Array.make");
        if (n == 0) return Block.atom(0);
        double[] a = new double[(int) n];
        Arrays.fill(a, (Double) init);
        return new FloatBlock(a);
    }

    @Primitive({"caml_make_float_vect", "caml_floatarray_create", "caml_array_create_float"})
    public static Object makeFloatVect(Object len) {
        long n = (Long) len;
        if (n < 0 || n > Integer.MAX_VALUE - 8) throw MlError.invalidArgument("Array.make");
        if (n == 0) return Block.atom(0);
        return new FloatBlock((int) n);
    }

    @Primitive({"caml_make_array", "caml_array_of_uniform_array"})
    public static Object makeArray(Object a) {
        if (a instanceof Block b && b.size() > 0 && b.get(0) instanceof Double) {
            double[] d = new double[b.size()];
            for (int k = 0; k < d.length; k++) d[k] = (Double) b.get(k);
            return new FloatBlock(d);
        }
        // bytecode builds the literal with MAKEBLOCK: made an array here
        return a instanceof Block b && !(a instanceof ArrayBlock) && b.size() > 0 ? ArrayBlock.of(b.tag, b.toArray()) : a;
    }

    /** The underlying storage of an ArrayBlock, otherwise a boxed copy. */
    private static Object storageOf(Block b) {
        return b instanceof ArrayBlock a ? a.storage : b.toArray();
    }

    private static ArrayBlock withStorage(Object s) {
        return s instanceof long[] l ? new ArrayBlock(0, l) : new ArrayBlock(0, (Object[]) s);
    }

    @Primitive({"caml_array_sub", "caml_floatarray_sub", "caml_uniform_array_sub"})
    public static Object sub(Object a, Object ofs, Object len) {
        int o = i(ofs);
        int l = i(len);
        if (o < 0 || l < 0 || o + l > length(a)) throw MlError.invalidArgument("Array.sub");
        if (l == 0) return Block.atom(0);
        if (a instanceof FloatBlock f) return new FloatBlock(Arrays.copyOfRange(f.toArray(), o, o + l));
        Object s = storageOf((Block) a);
        if (s instanceof boolean[] flags) return new ArrayBlock(0, Arrays.copyOfRange(flags, o, o + l));
        return withStorage(s instanceof long[] li ? Arrays.copyOfRange(li, o, o + l) : Arrays.copyOfRange((Object[]) s, o, o + l));
    }

    private static Object concatList(List<Object> arrays) {
        int total = 0;
        boolean isFloat = false;
        for (Object a : arrays) {
            total += length(a);
            if (a instanceof FloatBlock) isFloat = true;
        }
        if (total == 0) return Block.atom(0);
        if (isFloat) {
            double[] d = new double[total];
            int p = 0;
            for (Object a : arrays) {
                if (a instanceof FloatBlock f) {
                    double[] fv = f.toArray();
                    System.arraycopy(fv, 0, d, p, fv.length);
                    p += fv.length;
                }
            }
            return new FloatBlock(d);
        }
        boolean ints = true, flags = true;
        for (Object a : arrays) {
            if (length(a) == 0) continue;
            ints &= a instanceof ArrayBlock b && b.storage instanceof long[];
            flags &= a instanceof ArrayBlock b && b.storage instanceof boolean[];
        }
        int p = 0;
        if (ints || flags) {
            ArrayBlock result = ints ? new ArrayBlock(0, new long[total]) : new ArrayBlock(0, new boolean[total]);
            for (Object a : arrays) {
                int n = length(a);
                if (n == 0) continue;
                System.arraycopy(storageOf((Block) a), 0, result.storage, p, n);
                p += n;
            }
            return result;
        }
        Object[] r = new Object[total];
        for (Object a : arrays) {
            Block b = (Block) a;
            for (int k = 0, n = b.size(); k < n; k++) r[p++] = b.get(k);
        }
        return Block.array(0, r);
    }

    @Primitive({"caml_array_append", "caml_floatarray_append", "caml_uniform_array_append"})
    public static Object append(Object a, Object b) {
        return concatList(List.of(a, b));
    }

    @Primitive({"caml_array_concat", "caml_floatarray_concat", "caml_uniform_array_concat"})
    public static Object concat(Object list) {
        List<Object> arrays = new ArrayList<>();
        Object l = list;
        while (l instanceof Block cell && cell.size() == 2) {
            arrays.add(cell.get(0));
            l = cell.get(1);
        }
        return concatList(arrays);
    }

    @Primitive({"caml_array_blit", "caml_floatarray_blit", "caml_uniform_array_blit"})
    public static Object blit(Object src, Object sofs, Object dst, Object dofs, Object len) {
        if (i(len) == 0) return Values.UNIT;
        // first, with the arrays' type known to the JIT: growing a buffer of references
        if (src instanceof ArrayBlock s && s.storage instanceof Object[] from
                && dst instanceof ArrayBlock d && d.storage instanceof Object[] to && i(len) > 0) {
            System.arraycopy(from, i(sofs), to, i(dofs), i(len));
            return Values.UNIT;
        }
        if (src instanceof FloatBlock s) {
            FloatBlock d = (FloatBlock) dst;
            if (s.values != null && d.values != null) System.arraycopy(s.values, i(sofs), d.values, i(dofs), i(len));
            else { // a float record (FRec, through Obj): through a copy, as arraycopy
                double[] from = Arrays.copyOfRange(s.toArray(), i(sofs), i(sofs) + i(len));
                for (int k = 0; k < from.length; k++) d.set(i(dofs) + k, from[k]);
            }
        } else if (i(len) > 0) {
            if (src instanceof ArrayBlock s && dst instanceof ArrayBlock d && s.storage.getClass() == d.storage.getClass()) {
                System.arraycopy(s.storage, i(sofs), d.storage, i(dofs), i(len)); // matching storage types
            } else if (src instanceof ArrayBlock s && dst instanceof ArrayBlock d && s.storage instanceof long[] && d.storage instanceof Object[]) {
                System.arraycopy(s.toArray(), i(sofs), d.objects(), i(dofs), i(len)); // ints into an Object[]
            } else { // not both arrays over arrays (see Block): through a copy, as arraycopy
                Object[] from = Arrays.copyOfRange(((Block) src).toArray(), i(sofs), i(sofs) + i(len));
                Block d = (Block) dst;
                for (int k = 0; k < from.length; k++) d.set(i(dofs) + k, from[k]);
            }
        }
        return Values.UNIT;
    }

    @Primitive({"caml_array_fill", "caml_floatarray_fill", "caml_floatarray_fill_unboxed", "caml_uniform_array_fill"})
    public static Object fill(Object a, Object ofs, Object len, Object v) {
        int o = i(ofs);
        int l = i(len);
        if (a instanceof FloatBlock f) {
            if (f.values != null) Arrays.fill(f.values, o, o + l, (Double) v);
            else for (int k = o; k < o + l; k++) f.set(k, (Double) v);
        } else if (l > 0) {
            if (a instanceof ArrayBlock ab && ab.storage instanceof long[] li && v instanceof Long x) Arrays.fill(li, o, o + l, x);
            else if (a instanceof ArrayBlock ab && ab.storage instanceof boolean[] flags && v instanceof Long x && (x & ~1L) == 0)
                Arrays.fill(flags, o, o + l, x != 0);
            else if (a instanceof ArrayBlock ab) Arrays.fill(ab.objects(), o, o + l, v);
            else for (int k = o; k < o + l; k++) ((Block) a).set(k, v);
        }
        return Values.UNIT;
    }
}
