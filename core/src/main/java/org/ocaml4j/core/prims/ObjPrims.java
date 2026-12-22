package org.ocaml4j.core.prims;

import java.util.Arrays;
import java.util.concurrent.atomic.AtomicLong;

import org.ocaml4j.core.Block;
import org.ocaml4j.core.Closure;
import org.ocaml4j.core.ClosureBlock;
import org.ocaml4j.core.CodePointer;
import org.ocaml4j.core.FloatBlock;
import org.ocaml4j.core.MlString;
import org.ocaml4j.core.NativeIntBox;
import org.ocaml4j.core.Primitive;
import org.ocaml4j.core.Tags;
import org.ocaml4j.core.Values;

/** Obj, Lazy, object-id and recursive-definition primitives (runtime/obj.c, alloc.c). */
public final class ObjPrims {
    private ObjPrims() {}

    private static final AtomicLong OO_ID = new AtomicLong(0); // obj.c: the first id is 0

    /**
     * Object ids are taken from OO_ID in chunks of ID_CHUNK per thread, as obj.c takes them per
     * domain: a shared atomic increment for every object was most of the cost of creating one.
     * Element 0 is the thread's next id, element 1 the end of its chunk.
     */
    private static final int ID_CHUNK = 1024;
    private static final ThreadLocal<long[]> LOCAL_IDS = ThreadLocal.withInitial(() -> new long[2]);

    /**
     * The first thread to take ids keeps its chunk in plain static fields, found with
     * Thread.currentThread() (an intrinsic) instead of ThreadLocal.get() (a hash lookup per
     * object); only that thread reads or writes them. Other threads use LOCAL_IDS.
     */
    private static volatile Thread idOwner;
    private static long ownerNext, ownerEnd;

    private static long nextOoId() {
        Thread t = Thread.currentThread();
        Thread o = idOwner;
        if (o == t || (o == null && claimIds(t))) {
            if (ownerNext == ownerEnd) {
                ownerNext = OO_ID.getAndAdd(ID_CHUNK);
                ownerEnd = ownerNext + ID_CHUNK;
            }
            return ownerNext++;
        }
        long[] ids = LOCAL_IDS.get();
        if (ids[0] == ids[1]) {
            ids[0] = OO_ID.getAndAdd(ID_CHUNK);
            ids[1] = ids[0] + ID_CHUNK;
        }
        return ids[0]++;
    }

    private static synchronized boolean claimIds(Thread t) {
        if (idOwner == null) idOwner = t;
        return idOwner == t;
    }

    @Primitive("caml_obj_tag")
    public static Object objTag(Object v) {
        if (v instanceof Long) return 1000L;
        return (long) Values.tagOf(v);
    }

    @Primitive("caml_obj_block")
    public static Object objBlock(Object tag, Object size) {
        int t = (int) (long) (Long) tag;
        int n = (int) (long) (Long) size;
        if (t == Tags.CUSTOM || (t == Tags.STRING && n == 0)) {
            throw org.ocaml4j.core.MlError.invalidArgument("Obj.new_block");
        }
        if (t == Tags.DOUBLE_ARRAY) return new FloatBlock(n);
        if (t == Tags.STRING) return new MlString(n * 8);
        if (t == Tags.DOUBLE) return 0.0;
        if (n == 0) return Block.atom(t);
        if (t == Tags.OBJECT && n <= 8) {
            // an object (CamlinternalOO.create_object): a fixed-size block, as records are
            Block o = Block.sized(t, n);
            for (int i = 0; i < n; i++) o.set(i, Values.UNIT);
            return o;
        }
        Object[] f = new Object[n];
        Arrays.fill(f, Values.UNIT);
        return Block.array(t, f);
    }

    @Primitive("caml_obj_with_tag")
    public static Object withTag(Object tag, Object v) {
        int t = (int) (long) (Long) tag;
        Block b = (Block) v;
        return b.withTag(t);
    }

    @Primitive("caml_obj_dup")
    public static Object dup(Object v) {
        if (v instanceof Block b) {
            if (b.size() == 0) return b;
            return b.copy();
        }
        if (v instanceof FloatBlock f) return f.copy();
        if (v instanceof MlString s) return new MlString(s.bytes.clone());
        if (v instanceof org.ocaml4j.core.compiled.Clo c) return new org.ocaml4j.core.compiled.Clo(c.w != null ? c.w.clone() : c.toWords(), c.base);
        if (v instanceof Closure c) {
            ClosureBlock nb = new ClosureBlock(c.block.fields.clone(), c.block.closures.length);
            return nb.closures[c.base / 3];
        }
        return v;
    }

    @Primitive("caml_obj_raw_field")
    public static Object rawField(Object v, Object i) {
        Object f = Values.field(v, (int) (long) (Long) i);
        if (f instanceof Long l) return new NativeIntBox((l << 1) | 1);
        return new NativeIntBox(System.identityHashCode(f));
    }

    @Primitive("caml_obj_set_raw_field")
    public static Object setRawField(Object v, Object i, Object raw) {
        long w = ((NativeIntBox) raw).value;
        Values.setField(v, (int) (long) (Long) i, w >> 1);
        return Values.UNIT;
    }

    @Primitive("caml_obj_compare_and_swap")
    public static Object compareAndSwap(Object v, Object i, Object oldv, Object newv) {
        synchronized (v) {
            int idx = (int) (long) (Long) i;
            if (Values.physEq(Values.field(v, idx), oldv)) {
                Values.setField(v, idx, newv);
                return Values.TRUE;
            }
            return Values.FALSE;
        }
    }

    @Primitive("caml_obj_is_shared")
    public static Object isShared(Object v) {
        return Values.TRUE;
    }

    @Primitive("caml_obj_add_offset")
    public static Object addOffset(Object v, Object ofs) {
        if (v instanceof Closure c) {
            int delta = (int) (((org.ocaml4j.core.Int32Box) ofs).value / 8);
            return c.offset(delta);
        }
        return v;
    }

    /**
     * Obj.reachable_words: words (headers included) of the distinct heap blocks reachable from v,
     * as in the C runtime's 64-bit layout. Atoms are static data and not counted.
     */
    @Primitive("caml_obj_reachable_words")
    public static Object reachableWords(Object v) {
        java.util.IdentityHashMap<Object, Boolean> seen = new java.util.IdentityHashMap<>();
        java.util.ArrayDeque<Object> todo = new java.util.ArrayDeque<>();
        long words = 0;
        todo.push(v);
        while (!todo.isEmpty()) {
            Object x = todo.pop();
            if (x instanceof Long || x == null) continue;
            if (x instanceof Closure c) x = c.block;
            if (x instanceof org.ocaml4j.core.compiled.Clo c) x = c.w != null ? c.w : c.toWords();
            if (seen.put(x, Boolean.TRUE) != null) continue;
            if (x instanceof Block b) {
                if (b.size() == 0) continue;
                words += 1 + b.size();
                for (int i = 0; i < b.size(); i++) todo.push(b.get(i));
            } else if (x instanceof Object[] w) {
                words += 1 + w.length;
                for (Object f : w) {
                    if (f != null && !(f instanceof org.ocaml4j.core.compiled.Code)) todo.push(f);
                }
            } else if (x instanceof ClosureBlock cb) {
                words += 1 + cb.size();
                for (Object f : cb.fields) {
                    if (!(f instanceof CodePointer)) todo.push(f);
                }
            } else if (x instanceof MlString str) {
                words += 1 + (str.bytes.length + 8) / 8;
            } else if (x instanceof Double) {
                words += 2;
            } else if (x instanceof FloatBlock fb) {
                words += 1 + fb.size();
            } else if (x instanceof org.ocaml4j.core.BigArray ba) {
                words += 1 + 1 + 4 + ba.dims.length;
            } else if (x instanceof org.ocaml4j.core.Custom) {
                words += 3; // header, custom operations, one data word
            }
        }
        return words;
    }

    @Primitive("caml_lazy_make_forward")
    public static Object lazyMakeForward(Object v) {
        return Block.of(Tags.FORWARD, v);
    }

    /** Block.tag, for the lazy primitives' compare-and-swap (as obj.c's atomic_compare_exchange). */
    private static final java.lang.invoke.VarHandle TAG;

    static {
        try {
            TAG = java.lang.invoke.MethodHandles.privateLookupIn(Block.class, java.lang.invoke.MethodHandles.lookup())
                    .findVarHandle(Block.class, "tag", short.class);
        } catch (ReflectiveOperationException e) {
            throw new ExceptionInInitializerError(e);
        }
    }

    private static boolean updateTag(Object v, int oldTag, int newTag) {
        return v instanceof Block b && TAG.compareAndSet(b, (short) oldTag, (short) newTag);
    }

    @Primitive("caml_lazy_reset_to_lazy")
    public static Object lazyResetToLazy(Object v) {
        updateTag(v, Tags.FORCING, Tags.LAZY);
        return Values.UNIT;
    }

    @Primitive("caml_lazy_update_to_forward")
    public static Object lazyUpdateToForward(Object v) {
        updateTag(v, Tags.FORCING, Tags.FORWARD);
        return Values.UNIT;
    }

    @Primitive("caml_lazy_read_result")
    public static Object lazyReadResult(Object v) {
        if (v instanceof Block b && b.tag == Tags.FORWARD) return b.get(0);
        return v;
    }

    @Primitive("caml_lazy_update_to_forcing")
    public static Object lazyUpdateToForcing(Object v) {
        return updateTag(v, Tags.LAZY, Tags.FORCING) ? 0L : 1L;
    }

    @Primitive("caml_get_public_method")
    public static Object getPublicMethod(Object obj, Object tag) {
        Block meths = (Block) ((Block) obj).get(0);
        long t = (Long) tag;
        int li = 3;
        int hi = (int) (2 * (Long) meths.get(0) + 1); // C uses the tagged word
        while (li < hi) {
            int mi = ((li + hi) >> 1) | 1;
            if (t < (Long) meths.get(mi)) hi = mi - 2;
            else li = mi;
        }
        // Return 0 if the tag is not found (C returns Val_unit)
        if ((Long) meths.get(li) == t) return meths.get(li - 1);
        return Values.UNIT;
    }

    @Primitive("caml_fresh_oo_id")
    public static Object freshOoId(Object unit) {
        return nextOoId();
    }

    @Primitive("caml_set_oo_id")
    public static Object setOoId(Object obj) {
        ((Block) obj).set(1, nextOoId());
        return obj;
    }

    @Primitive("caml_int_as_pointer")
    public static Object intAsPointer(Object v) {
        return v;
    }

    // ---- recursive definitions (let rec) ----

    @Primitive("caml_alloc_dummy")
    public static Object allocDummy(Object size) {
        int n = (int) (long) (Long) size;
        Block d = Block.sized(0, n);
        for (int i = 0; i < n; i++) d.set(i, Values.UNIT);
        return d;
    }

    @Primitive("caml_alloc_dummy_float")
    public static Object allocDummyFloat(Object size) {
        return new FloatBlock((int) (long) (Long) size);
    }

    /** A placeholder for a recursively defined lazy value (let rec x = lazy ...), OCaml 5.4+. */
    @Primitive("caml_alloc_dummy_lazy")
    public static Object allocDummyLazy(Object unit) {
        return Block.of(0, Values.UNIT);
    }

    @Primitive("caml_update_dummy")
    public static Object updateDummy(Object dummy, Object newval) {
        if ((dummy instanceof Block || dummy instanceof FloatBlock) && Values.sizeOf(dummy) == 0) {
            return Values.UNIT; // a recursive atom: nothing to copy
        }
        if (dummy instanceof FloatBlock d && newval instanceof FloatBlock n) {
            for (int i = 0, k = n.size(); i < k; i++) d.set(i, n.get(i));
        } else if (dummy instanceof Closure d && newval instanceof Closure n) {
            d.block = n.block;
            d.base = n.base;
        } else if (dummy instanceof Block d && newval instanceof Block n) {
            d.tag = n.tag;
            if (d.size() != n.size()) {
                throw new org.ocaml4j.core.OCamlFatalError("caml_update_dummy: size " + d.size() + " for " + n.size());
            }
            d.copyFrom(n);
        } else {
            throw new org.ocaml4j.core.OCamlFatalError("caml_update_dummy: unsupported values "
                    + Values.debugString(dummy) + " / " + Values.debugString(newval));
        }
        return Values.UNIT;
    }

    /**
     * Fills a dummy from caml_alloc_dummy_lazy (obj.c): a lazy, forcing or forward block is
     * copied; any other value is what a forward block was shortcut to, so the dummy becomes a
     * forward block to it.
     */
    @Primitive("caml_update_dummy_lazy")
    public static Object updateDummyLazy(Object dummy, Object newval) {
        if (newval instanceof Block n
                && (n.tag == Tags.LAZY || n.tag == Tags.FORCING || n.tag == Tags.FORWARD)) {
            return updateDummy(dummy, newval);
        }
        Block d = (Block) dummy;
        d.set(0, newval);
        d.tag = Tags.FORWARD;
        return Values.UNIT;
    }
}
