package org.ocaml4j.runtime;

import java.util.Arrays;
import java.util.HashMap;
import java.util.Map;

import static org.ocaml4j.core.GuestAllocations.floatResult;

import org.ocaml4j.core.Block;
import org.ocaml4j.core.MlString;
import org.ocaml4j.core.OCamlFatalError;
import org.ocaml4j.core.PrimitiveFn;
import org.ocaml4j.core.Values;
import org.ocaml4j.core.prims.ArrayPrims;
import org.ocaml4j.core.prims.ComparePrims;
import org.ocaml4j.core.prims.FloatPrims;
import org.ocaml4j.core.prims.HashPrims;
import org.ocaml4j.core.prims.IntPrims;

import com.oracle.truffle.api.CompilerDirectives;
import com.oracle.truffle.api.CompilerDirectives.CompilationFinal;
import com.oracle.truffle.api.CompilerDirectives.TruffleBoundary;
import com.oracle.truffle.api.nodes.Node;

/**
 * A C_CALL site: the primitive is bound on first execution and then constant.
 *
 * <p>Most primitives are called through a {@link TruffleBoundary} (a method handle on an argument
 * array). Small, pure, hot ones are intrinsics: a {@link Direct} function, constant at the site,
 * that the compiler inlines, so it sees through them (floats stay unboxed between operations,
 * string comparisons become array intrinsics). A partial intrinsic handles only the common case and
 * returns null for the rest, which then takes the boundary call (polymorphic comparison of two
 * ints, strings or floats; hashing an int or a string; the tag of a block).
 */
final class PrimitiveNode extends Node {
    /** An intrinsic: the primitive's result, or null to call the primitive itself. */
    @FunctionalInterface
    interface Direct {
        Object call(Object[] a);
    }

    private static final Map<String, Direct> INTRINSICS = new HashMap<>();
    private static final Map<String, Direct> PARTIAL = new HashMap<>();

    /** An intrinsic that always returns the result. */
    private static void def(Direct d, String... names) {
        for (String n : names) INTRINSICS.put(n, d);
    }

    /**
     * An intrinsic for the common case only: null calls the primitive. Kept apart from total ones,
     * whose call has no fallback path: a fallback keeps the argument array alive for the boundary
     * call, which cost an array-heavy program (fannkuch) 25%.
     */
    private static void defPartial(Direct d, String... names) {
        for (String n : names) PARTIAL.put(n, d);
    }

    static {
        // Floats.
        // Float results count as allocations (Gc.minor_words), as the primitives count them.
        def(a -> floatResult(d(a[0]) + d(a[1])), "caml_add_float");
        def(a -> floatResult(d(a[0]) - d(a[1])), "caml_sub_float");
        def(a -> floatResult(d(a[0]) * d(a[1])), "caml_mul_float");
        def(a -> floatResult(d(a[0]) / d(a[1])), "caml_div_float");
        def(a -> floatResult(-d(a[0])), "caml_neg_float");
        def(a -> floatResult(Math.abs(d(a[0]))), "caml_abs_float");
        def(a -> floatResult(Math.sqrt(d(a[0]))), "caml_sqrt_float");
        def(a -> floatResult((double) (long) (Long) a[0]), "caml_float_of_int");
        def(a -> FloatPrims.intOfFloat(a[0]), "caml_int_of_float");
        def(a -> Values.bool(d(a[0]) == d(a[1])), "caml_eq_float");
        def(a -> Values.bool(d(a[0]) != d(a[1])), "caml_neq_float");
        def(a -> Values.bool(d(a[0]) < d(a[1])), "caml_lt_float");
        def(a -> Values.bool(d(a[0]) <= d(a[1])), "caml_le_float");
        def(a -> Values.bool(d(a[0]) > d(a[1])), "caml_gt_float");
        def(a -> Values.bool(d(a[0]) >= d(a[1])), "caml_ge_float");
        // Arrays.
        def(a -> ArrayPrims.get(a[0], a[1]), "caml_array_get", "caml_array_get_addr", "caml_array_get_float",
                "caml_floatarray_get", "caml_array_unsafe_get", "caml_floatarray_unsafe_get",
                "caml_array_unsafe_get_float");
        def(a -> ArrayPrims.set(a[0], a[1], a[2]), "caml_array_set", "caml_array_set_addr", "caml_array_set_float",
                "caml_floatarray_set", "caml_array_unsafe_set", "caml_floatarray_unsafe_set",
                "caml_array_unsafe_set_float");
        // Strings and bytes (Arrays.equals and compareUnsigned are JDK intrinsics).
        def(a -> ComparePrims.stringEqual(a[0], a[1]), "caml_string_equal", "caml_bytes_equal");
        def(a -> ComparePrims.stringNotEqual(a[0], a[1]), "caml_string_notequal", "caml_bytes_notequal");
        def(a -> ComparePrims.stringCompare(a[0], a[1]), "caml_string_compare", "caml_bytes_compare");
        def(a -> Values.bool(cmpStr(a) < 0), "caml_string_lessthan", "caml_bytes_lessthan");
        def(a -> Values.bool(cmpStr(a) <= 0), "caml_string_lessequal", "caml_bytes_lessequal");
        def(a -> Values.bool(cmpStr(a) > 0), "caml_string_greaterthan", "caml_bytes_greaterthan");
        def(a -> Values.bool(cmpStr(a) >= 0), "caml_string_greaterequal", "caml_bytes_greaterequal");
        // Polymorphic comparison: ints, strings and floats inline, anything else generic. On floats
        // the IEEE operators are OCaml's (=, <, ... are false on nan); compare is total (nan = nan,
        // -0. = 0.), unlike Double.compare, so it only takes ints and strings.
        defPartial(a -> {
            if (a[0] instanceof Long x && a[1] instanceof Long y) return Values.bool(x.longValue() == y.longValue());
            if (a[0] instanceof MlString x && a[1] instanceof MlString y) return Values.bool(Arrays.equals(x.bytes, y.bytes));
            if (a[0] instanceof Double x && a[1] instanceof Double y) return Values.bool(x.doubleValue() == y.doubleValue());
            return null;
        }, "caml_equal");
        defPartial(a -> {
            if (a[0] instanceof Long x && a[1] instanceof Long y) return Values.bool(x.longValue() != y.longValue());
            if (a[0] instanceof MlString x && a[1] instanceof MlString y) return Values.bool(!Arrays.equals(x.bytes, y.bytes));
            if (a[0] instanceof Double x && a[1] instanceof Double y) return Values.bool(x.doubleValue() != y.doubleValue());
            return null;
        }, "caml_notequal");
        defPartial(a -> {
            if (a[0] instanceof Long x && a[1] instanceof Long y) return Values.bool(x < y);
            if (a[0] instanceof MlString && a[1] instanceof MlString) return Values.bool(cmpStr(a) < 0);
            if (a[0] instanceof Double x && a[1] instanceof Double y) return Values.bool(x.doubleValue() < y.doubleValue());
            return null;
        }, "caml_lessthan");
        defPartial(a -> {
            if (a[0] instanceof Long x && a[1] instanceof Long y) return Values.bool(x <= y);
            if (a[0] instanceof MlString && a[1] instanceof MlString) return Values.bool(cmpStr(a) <= 0);
            if (a[0] instanceof Double x && a[1] instanceof Double y) return Values.bool(x.doubleValue() <= y.doubleValue());
            return null;
        }, "caml_lessequal");
        defPartial(a -> {
            if (a[0] instanceof Long x && a[1] instanceof Long y) return Values.bool(x > y);
            if (a[0] instanceof MlString && a[1] instanceof MlString) return Values.bool(cmpStr(a) > 0);
            if (a[0] instanceof Double x && a[1] instanceof Double y) return Values.bool(x.doubleValue() > y.doubleValue());
            return null;
        }, "caml_greaterthan");
        defPartial(a -> {
            if (a[0] instanceof Long x && a[1] instanceof Long y) return Values.bool(x >= y);
            if (a[0] instanceof MlString && a[1] instanceof MlString) return Values.bool(cmpStr(a) >= 0);
            if (a[0] instanceof Double x && a[1] instanceof Double y) return Values.bool(x.doubleValue() >= y.doubleValue());
            return null;
        }, "caml_greaterequal");
        defPartial(a -> {
            if (a[0] instanceof Long x && a[1] instanceof Long y) return (long) Long.compare(x, y);
            if (a[0] instanceof MlString && a[1] instanceof MlString) return (long) Integer.signum(cmpStr(a));
            return null;
        }, "caml_compare");
        def(a -> (long) Long.compare((Long) a[0], (Long) a[1]), "caml_int_compare");
        // Hashtbl.hash of an int or a string.
        defPartial(a -> HashPrims.hashScalar(a[0], a[2], a[3]), "caml_hash");
        // Obj.tag (Lazy.force).
        defPartial(a -> {
            if (a[0] instanceof Long) return 1000L;
            if (a[0] instanceof Block b) return (long) b.tag;
            return null;
        }, "caml_obj_tag");
        // Int64 arithmetic (boxes the compiler can then remove).
        def(a -> IntPrims.i64add(a[0], a[1]), "caml_int64_add");
        def(a -> IntPrims.i64sub(a[0], a[1]), "caml_int64_sub");
        def(a -> IntPrims.i64mul(a[0], a[1]), "caml_int64_mul");
        def(a -> IntPrims.i64neg(a[0]), "caml_int64_neg");
        def(a -> IntPrims.i64and(a[0], a[1]), "caml_int64_and");
        def(a -> IntPrims.i64or(a[0], a[1]), "caml_int64_or");
        def(a -> IntPrims.i64xor(a[0], a[1]), "caml_int64_xor");
        def(a -> IntPrims.i64shl(a[0], a[1]), "caml_int64_shift_left");
        def(a -> IntPrims.i64shr(a[0], a[1]), "caml_int64_shift_right");
        def(a -> IntPrims.i64shru(a[0], a[1]), "caml_int64_shift_right_unsigned");
        def(a -> IntPrims.i64ofInt(a[0]), "caml_int64_of_int");
        def(a -> IntPrims.i64toInt(a[0]), "caml_int64_to_int");
        def(a -> IntPrims.i64compare(a[0], a[1]), "caml_int64_compare");
    }

    /** -Docamlj.intrinsics=false calls every primitive through the boundary (for measurements). */
    private static final boolean ENABLED = !"false".equals(System.getProperty("ocamlj.intrinsics"));

    private final int index;
    @CompilationFinal private PrimitiveFn fn;
    @CompilationFinal private Direct direct;
    @CompilationFinal private boolean partial;
    @CompilationFinal private JavaCall java;

    PrimitiveNode(int index) {
        this.index = index;
    }

    Object call(Program program, Object[] args) {
        PrimitiveFn f = fn;
        if (f == null) {
            CompilerDirectives.transferToInterpreterAndInvalidate();
            f = bind(program, args.length);
            Direct total = ENABLED ? INTRINSICS.get(f.name) : null;
            Direct some = ENABLED ? PARTIAL.get(f.name) : null;
            direct = total != null ? total : some;
            partial = total == null && some != null;
            if (ENABLED) java = JavaCall.of(program.rt, f.javaMember);
            fn = f;
        }
        JavaCall j = java;
        if (j != null) return j.call(args);
        Direct d = direct;
        if (d != null) {
            if (!partial) return d.call(args);
            Object r = d.call(args);
            if (r != null) return r;
        }
        return invoke(f, args);
    }

    private static double d(Object v) {
        return (Double) v;
    }

    private static int cmpStr(Object[] a) {
        return Arrays.compareUnsigned(((MlString) a[0]).bytes, ((MlString) a[1]).bytes);
    }

    @TruffleBoundary
    private PrimitiveFn bind(Program program, int nargs) {
        PrimitiveFn f = program.rt.primitive(index);
        if (f.arity >= 0 && f.arity != nargs) {
            throw new OCamlFatalError("primitive " + f.name + " expects " + f.arity
                    + " arguments but was called with " + nargs);
        }
        return f;
    }

    @TruffleBoundary
    private static Object invoke(PrimitiveFn f, Object[] args) {
        return f.call(args);
    }
}
