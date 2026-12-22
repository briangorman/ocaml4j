package org.ocaml4j.core.prims;

import org.ocaml4j.core.Block;
import org.ocaml4j.core.Ephemeron;
import org.ocaml4j.core.FloatBlock;
import org.ocaml4j.core.MlError;
import org.ocaml4j.core.MlString;
import org.ocaml4j.core.Primitive;
import org.ocaml4j.core.Values;

/** Weak arrays and ephemerons (runtime/weak.c). */
public final class WeakPrims {
    private WeakPrims() {}

    static Ephemeron e(Object v) {
        return (Ephemeron) v;
    }

    static int index(Ephemeron e, Object n, String what) {
        long i = (Long) n;
        if (i < 0 || i >= e.length()) throw MlError.invalidArgument(what);
        return (int) i;
    }

    static Object some(Object v) {
        return v == null ? Values.UNIT : Block.of(0, v);
    }

    /** A shallow copy, so that the result does not keep the weakly held value alive. */
    static Object copy(Object v) {
        if (v instanceof Block b && b.size() > 0) return b.copy();
        if (v instanceof FloatBlock f) return f.copy();
        if (v instanceof MlString s) return new MlString(s.bytes.clone());
        if (v instanceof Double d) return Double.valueOf(d);
        return v;
    }

    @Primitive({"caml_ephe_create", "caml_weak_create"})
    public static Object create(Object len) {
        long n = (Long) len;
        if (n < 0 || n > Integer.MAX_VALUE - 16) throw MlError.invalidArgument("Weak.create");
        return new Ephemeron((int) n);
    }

    @Primitive("caml_ephe_set_key")
    public static Object setKey(Object eph, Object n, Object v) {
        e(eph).setKey(index(e(eph), n, "Weak.set"), v);
        return Values.UNIT;
    }

    @Primitive("caml_ephe_unset_key")
    public static Object unsetKey(Object eph, Object n) {
        e(eph).unsetKey(index(e(eph), n, "Weak.set"));
        return Values.UNIT;
    }

    @Primitive({"caml_ephe_get_key", "caml_weak_get"})
    public static Object getKey(Object eph, Object n) {
        return some(e(eph).getKey(index(e(eph), n, "Weak.get")));
    }

    @Primitive({"caml_ephe_get_key_copy", "caml_weak_get_copy"})
    public static Object getKeyCopy(Object eph, Object n) {
        Object v = e(eph).getKey(index(e(eph), n, "Weak.get_copy"));
        return some(v == null ? null : copy(v));
    }

    @Primitive({"caml_ephe_check_key", "caml_weak_check"})
    public static Object checkKey(Object eph, Object n) {
        return Values.bool(e(eph).getKey(index(e(eph), n, "Weak.check")) != null);
    }

    @Primitive({"caml_ephe_blit_key", "caml_weak_blit"})
    public static Object blitKey(Object src, Object sofs, Object dst, Object dofs, Object len) {
        int so = (int) (long) (Long) sofs;
        int dO = (int) (long) (Long) dofs;
        int l = (int) (long) (Long) len;
        if (l < 0 || so < 0 || so > e(src).length() - l || dO < 0 || dO > e(dst).length() - l) {
            throw MlError.invalidArgument("Weak.blit");
        }
        e(src).blitKeys(so, e(dst), dO, l);
        return Values.UNIT;
    }

    @Primitive("caml_ephe_set_data")
    public static Object setData(Object eph, Object v) {
        e(eph).setData(v);
        return Values.UNIT;
    }

    @Primitive("caml_ephe_unset_data")
    public static Object unsetData(Object eph) {
        e(eph).unsetData();
        return Values.UNIT;
    }

    @Primitive("caml_ephe_get_data")
    public static Object getData(Object eph) {
        return some(e(eph).getData());
    }

    @Primitive("caml_ephe_get_data_copy")
    public static Object getDataCopy(Object eph) {
        Object v = e(eph).getData();
        return some(v == null ? null : copy(v));
    }

    @Primitive("caml_ephe_check_data")
    public static Object checkData(Object eph) {
        return Values.bool(e(eph).getData() != null);
    }

    @Primitive("caml_ephe_blit_data")
    public static Object blitData(Object src, Object dst) {
        e(src).blitData(e(dst));
        return Values.UNIT;
    }
}
