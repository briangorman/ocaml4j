package org.ocaml4j.core.capi;

import java.lang.ref.Reference;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.ocaml4j.core.BigArray;
import org.ocaml4j.core.Block;
import org.ocaml4j.core.Closure;
import org.ocaml4j.core.FloatBlock;
import org.ocaml4j.core.Int32Box;
import org.ocaml4j.core.Int64Box;
import org.ocaml4j.core.Io;
import org.ocaml4j.core.MlError;
import org.ocaml4j.core.MlString;
import org.ocaml4j.core.NativeIntBox;
import org.ocaml4j.core.OCamlException;
import org.ocaml4j.core.OCamlFatalError;
import org.ocaml4j.core.OCamlRuntime;
import org.ocaml4j.core.Values;

/**
 * One call of a C stub: converts the OCaml arguments into native OCaml values
 * in the bridge's arena, calls the stub, converts the result back, copies
 * mutations of the arguments back into the Java values, and releases the arena.
 * Layouts follow the word size W (header at v - W, strings padded to W,
 * doubles 8/W words, custom data at v + W).
 *
 * <p>Identity: each Java object is copied at most once per call (sharing and
 * cycles preserved), and native addresses of copied objects map back to the
 * original Java objects, so a value that goes into C and comes back out is the
 * same Java object.
 */
public final class CCall {
    static final int STRING_TAG = 252, DOUBLE_TAG = 253, DOUBLE_ARRAY_TAG = 254, CUSTOM_TAG = 255,
            ABSTRACT_TAG = 251, CLOSURE_TAG = 247, INFIX_TAG = 249;
    private static final int EXN_VALUE = 1, EXN_FAILURE = 2, EXN_INVALID_ARGUMENT = 3, EXN_NOT_FOUND = 4,
            EXN_END_OF_FILE = 5, EXN_ZERO_DIVIDE = 6, EXN_OUT_OF_MEMORY = 7, EXN_SYS_ERROR = 8,
            EXN_STACK_OVERFLOW = 9, EXN_BOUND_ERROR = 10, EXN_JAVA = 11;

    private static final ThreadLocal<ArrayDeque<CCall>> STACK = ThreadLocal.withInitial(ArrayDeque::new);
    private static final ThreadLocal<Throwable> PENDING = new ThreadLocal<>();

    final Bridge b;
    private final int W;
    private final OCamlRuntime rt;
    private final boolean permanent;
    private final IdentityHashMap<Object, Long> toNative = new IdentityHashMap<>();
    private final HashMap<Long, Object> toJava = new HashMap<>();
    private final List<Object> mutables = new ArrayList<>();
    private final List<Long> handles = new ArrayList<>();

    private CCall(Bridge b, OCamlRuntime rt, boolean permanent) {
        this.b = b;
        this.W = b.wordSize;
        this.rt = rt;
        this.permanent = permanent;
    }

    /** The bridge and runtime of the latest stub call, for threads created by C. */
    private static volatile Bridge lastBridge;
    private static volatile OCamlRuntime lastRuntime;
    /** The arena mark of a C thread's callback context (see {@link #callbackContext}). */
    private static final ThreadLocal<Object> CALLBACK_MARK = new ThreadLocal<>();

    /** The innermost stub call on this thread (upcalls from C run in its context). */
    public static CCall current() {
        CCall call = STACK.get().peek();
        return call != null ? call : callbackContext();
    }

    /**
     * An upcall outside any stub call: a thread created by C calls OCaml (ctypes funptrs with
     * thread_registration, library callback threads). Values cross in that thread's arena,
     * released when the thread next leaves the runtime (caml_enter_blocking_section, i.e.
     * caml_release_runtime_system) or unregisters; until then C may use what the callbacks
     * returned, as it may in OCaml until the next allocation.
     */
    private static CCall callbackContext() {
        Bridge b = lastBridge;
        OCamlRuntime rt = lastRuntime;
        if (b == null || rt == null) throw new OCamlFatalError("capi: upcall outside a stub call");
        b.ensureThread();
        CCall call = new CCall(b, rt, false);
        CALLBACK_MARK.set(b.mark());
        STACK.get().push(call);
        return call;
    }

    /** Frees a C thread's callback context, unless a stub call is running above it. */
    private static void dropCallbackContext() {
        Object mark = CALLBACK_MARK.get();
        if (mark == null) return;
        ArrayDeque<CCall> stack = STACK.get();
        if (stack.size() != 1) return;
        CCall call = stack.pop();
        CALLBACK_MARK.remove();
        call.b.release(mark);
        call.releaseHandles();
    }

    public static final int BLOCK_RELEASE = 0, BLOCK_ACQUIRE = 1, BLOCK_THREAD_EXIT = 2;

    /**
     * caml_enter/leave_blocking_section and caml_c_thread_unregister from C (native mode): the
     * master lock of the thread's domain is released while C blocks, so other OCaml threads run.
     */
    public static long blocking(int op, long held) {
        CCall top = STACK.get().peek();
        OCamlRuntime rt = top != null ? top.rt : lastRuntime;
        if (rt == null) return 0;
        switch (op) {
            case BLOCK_RELEASE -> {
                dropCallbackContext();
                return org.ocaml4j.core.MasterLock.releaseForC(rt);
            }
            case BLOCK_ACQUIRE -> org.ocaml4j.core.MasterLock.acquireForC(rt, (int) held);
            case BLOCK_THREAD_EXIT -> {
                dropCallbackContext();
                if (held != 0) org.ocaml4j.core.MasterLock.releaseForC(rt);
            }
            default -> throw new IllegalArgumentException("capi blocking op " + op);
        }
        return 0;
    }

    public static void setPending(Throwable t) {
        PENDING.set(t);
    }

    static long makeHeader(long wosize, int tag) {
        return Bridge.makeHeader(wosize, tag);
    }

    // ------------------------------------------------------------------ calling

    /** -Docamlj.traceC=true: print every C primitive call (name, thread) to stderr, for debugging stubs. */
    private static final boolean TRACE = Boolean.getBoolean("ocamlj.traceC");

    /** Calls the native C function at fn with OCaml arguments (native mode). */
    public static Object invoke(OCamlRuntime rt, long fn, String name, Object[] args) {
        return invoke(rt, CApi.get(), fn, name, args);
    }

    /** Calls stub fn of bridge b with OCaml arguments; returns the OCaml result or throws its exception. */
    public static Object invoke(OCamlRuntime rt, Bridge b, long fn, String name, Object[] args) {
        if (TRACE) System.err.println("[ocamlj C] " + Thread.currentThread().getName() + " " + name);
        try {
            b.ensureThread();
            if (lastRuntime != rt) lastRuntime = rt;
            if (lastBridge != b) lastBridge = b;
            CCall call = new CCall(b, rt, false);
            ArrayDeque<CCall> stack = STACK.get();
            Object mark = b.mark();
            stack.push(call);
            try {
                long[] argv = new long[args.length];
                for (int i = 0; i < args.length; i++) argv[i] = call.toNative(args[i]);
                long[] result = new long[1];
                int status = b.call(fn, argv, result);
                call.copyBack();
                if (status == 0) return call.toJava(result[0]);
                throw call.exception();
            } finally {
                stack.pop();
                b.release(mark);
                call.releaseHandles();
                Reference.reachabilityFence(args);
            }
        } catch (RuntimeException | Error e) {
            throw e;
        } catch (Throwable t) {
            throw new OCamlFatalError("C primitive " + name + " failed", t);
        }
    }

    private RuntimeException exception() {
        int kind = b.exnKind();
        String msg = b.exnMessage();
        return switch (kind) {
            case EXN_VALUE -> new OCamlException(toJava(b.exnValue()));
            case EXN_FAILURE, EXN_INVALID_ARGUMENT, EXN_NOT_FOUND, EXN_END_OF_FILE, EXN_ZERO_DIVIDE,
                    EXN_OUT_OF_MEMORY, EXN_SYS_ERROR, EXN_STACK_OVERFLOW, EXN_BOUND_ERROR -> predefined(kind, msg);
            case EXN_JAVA -> {
                Throwable t = PENDING.get();
                PENDING.remove();
                if (t instanceof RuntimeException r) yield r;
                if (t instanceof Error e) throw e;
                yield new OCamlFatalError("C stub failed", t);
            }
            default -> new OCamlFatalError("capi: unknown exception kind " + kind);
        };
    }

    /** A predefined exception the shim names by kind (raise_kind), with its message if any. */
    private OCamlException predefined(int kind, String msg) {
        return switch (kind) {
            case EXN_FAILURE -> rt.toOCaml(MlError.failure(msg));
            case EXN_INVALID_ARGUMENT -> rt.toOCaml(MlError.invalidArgument(msg));
            case EXN_NOT_FOUND -> rt.toOCaml(MlError.notFound());
            case EXN_END_OF_FILE -> rt.toOCaml(MlError.endOfFile());
            case EXN_ZERO_DIVIDE -> rt.toOCaml(MlError.divisionByZero());
            case EXN_OUT_OF_MEMORY -> rt.toOCaml(MlError.outOfMemory());
            case EXN_SYS_ERROR -> rt.toOCaml(MlError.sysError(msg));
            case EXN_STACK_OVERFLOW -> rt.toOCaml(MlError.stackOverflow());
            case EXN_BOUND_ERROR -> rt.toOCaml(MlError.invalidArgument("index out of bounds"));
            default -> throw new OCamlFatalError("capi: unknown exception kind " + kind);
        };
    }

    private void releaseHandles() {
        if (handles.isEmpty()) return;
        Set<Long> pinned = new HashSet<>();
        for (long h : b.takePinnedHandles()) pinned.add(h);
        for (long h : handles) if (!pinned.contains(h)) Handles.release(h);
    }

    // ------------------------------------------------------------------ Java → native

    private long alloc(long wosize, int tag) {
        return permanent ? b.allocPerm(wosize, tag) : b.alloc(wosize, tag);
    }

    private long handle(Object o, boolean channel) {
        long id = Handles.add(o);
        if (!permanent) handles.add(id);
        long v = b.allocHandle(id, channel, permanent);
        record(o, v);
        return v;
    }

    private void record(Object o, long v) {
        toNative.put(o, v);
        toJava.put(v, o);
    }

    /** An OCaml int as a native value. */
    private long intValue(long l) {
        return (l << 1) | 1;
    }

    long toNative(Object o) {
        if (o instanceof Long l) return intValue(l);
        Long done = toNative.get(o);
        if (done != null) return done;
        switch (o) {
            case MlString s -> {
                int len = s.bytes.length;
                long wosize = (len + W) / W;
                long v = alloc(wosize, STRING_TAG);
                b.setWord(v + (wosize - 1) * W, 0L);
                b.write(s.bytes, 0, v, len);
                b.setByte(v + wosize * W - 1, (byte) (wosize * W - 1 - len));
                record(o, v);
                mutables.add(o);
                return v;
            }
            case Double d -> {
                long v = alloc(8 / W, DOUBLE_TAG);
                b.setDouble(v, d);
                record(o, v);
                return v;
            }
            case FloatBlock f -> {
                double[] fv = f.toArray();
                if (fv.length == 0) return b.atom(0);
                long v = alloc((long) fv.length * 8 / W, DOUBLE_ARRAY_TAG);
                for (int i = 0; i < fv.length; i++) b.setDouble(v + 8L * i, fv[i]);
                record(o, v);
                mutables.add(o);
                return v;
            }
            case Block blk -> {
                if (blk.size() == 0) return b.atom(blk.tag);
                long v = alloc(blk.size(), blk.tag);
                record(o, v);
                if (blk.tag == ABSTRACT_TAG) {
                    for (int i = 0; i < blk.size(); i++) b.setWord(v + (long) W * i, (Long) blk.get(i));
                } else {
                    for (int i = 0; i < blk.size(); i++) b.setWord(v + (long) W * i, 1L); // valid while filling
                    for (int i = 0; i < blk.size(); i++) b.setWord(v + (long) W * i, toNative(blk.get(i)));
                }
                mutables.add(o);
                return v;
            }
            case Int64Box x -> {
                long v = alloc(1 + 8 / W, CUSTOM_TAG);
                b.setWord(v, b.int64Ops);
                b.setLong(v + W, x.value);
                record(o, v);
                return v;
            }
            case NativeIntBox x -> {
                long v = alloc(2, CUSTOM_TAG);
                b.setWord(v, b.nativeintOps);
                b.setWord(v + W, x.value);
                record(o, v);
                return v;
            }
            case Int32Box x -> {
                long v = alloc(2, CUSTOM_TAG); // ops, then the int32 in one word
                b.setWord(v, b.int32Ops);
                b.setInt(v + W, x.value);
                record(o, v);
                return v;
            }
            case NativeCustom n -> {
                if (n.bridge != b) throw MlError.invalidArgument("a C value of one stub library mode passed to another");
                toJava.put(n.address, n);
                return n.address;
            }
            case BigArray ba -> {
                long v = b.allocBigarray(ba);
                record(ba, v);
                return v;
            }
            case Closure cl -> {
                long id = Handles.add(cl);
                if (!permanent) handles.add(id);
                long v = b.allocClosureHandle(id, permanent);
                record(o, v);
                return v;
            }
            case Io.Channel ch -> {
                return handle(ch, true);
            }
            case org.ocaml4j.core.Abstract ab when ab.payload instanceof java.lang.foreign.MemorySegment seg -> {
                // a native pointer the runtime keeps (Unix.opendir's DIR*): an Abstract_tag block, as in OCaml
                long v = alloc(1, ABSTRACT_TAG);
                b.setWord(v, seg.address());
                record(o, v);
                return v;
            }
            default -> {
                return handle(o, false);
            }
        }
    }

    // ------------------------------------------------------------------ native → Java

    /** ocaml.CApiCheck: reject misaligned pointers and corrupt (e.g. poisoned) headers. */
    private void validate(long v) {
        if (!b.check) return;
        if (v == 0 || (v & (W - 1)) != 0) {
            throw new OCamlFatalError("C API check: invalid OCaml value pointer 0x" + Long.toHexString(v));
        }
        long hd = b.header(v);
        int tag = (int) (hd & 0xFF);
        long wosize = hd >>> 10;
        if (wosize > (1L << 22)) {
            throw new OCamlFatalError("C API check: corrupt block header at 0x" + Long.toHexString(v) + " (wosize "
                    + wosize + ", tag " + tag + "): a C stub read a pointer to released OCaml memory "
                    + "(register a global root or copy the value)");
        }
    }

    Object toJava(long v) {
        if ((v & 1) != 0) return Values.wrap(v >> 1);
        validate(v);
        Object known = toJava.get(v);
        if (known != null) return known;
        Object perm = PERMANENT.get(new PermKey(b, v));
        if (perm != null) return perm;
        long hd = b.header(v);
        int tag = (int) (hd & 0xFF);
        int wosize = (int) (hd >>> 10);
        switch (tag) {
            case STRING_TAG -> {
                long bosize = (long) wosize * W;
                int len = (int) (bosize - 1 - (b.getByte(v + bosize - 1) & 0xFF));
                byte[] bytes = new byte[len];
                b.read(v, bytes, 0, len);
                MlString s = new MlString(bytes);
                toJava.put(v, s);
                return s;
            }
            case DOUBLE_TAG -> {
                return b.getDouble(v);
            }
            case DOUBLE_ARRAY_TAG -> {
                int n = wosize * W / 8;
                double[] d = new double[n];
                for (int i = 0; i < n; i++) d[i] = b.getDouble(v + 8L * i);
                FloatBlock f = new FloatBlock(d);
                toJava.put(v, f);
                return f;
            }
            case CUSTOM_TAG -> {
                return customToJava(v);
            }
            case CLOSURE_TAG -> {
                long h = b.handleOf(v);
                if (h < 0) throw new OCamlFatalError("capi: a closure created by C cannot be used from OCaml");
                return Handles.get(h);
            }
            case ABSTRACT_TAG -> {
                Block blk = Block.sized(tag, wosize);
                for (int i = 0; i < wosize; i++) blk.set(i, b.word(v + (long) W * i));
                toJava.put(v, blk);
                return blk;
            }
            default -> {
                if (wosize == 0) return Block.atom(tag);
                Block blk = Block.sized(tag, wosize);
                toJava.put(v, blk);
                for (int i = 0; i < wosize; i++) blk.set(i, toJava(b.word(v + (long) W * i)));
                return blk;
            }
        }
    }

    private Object customToJava(long v) {
        long ops = b.word(v);
        if (ops == b.int64Ops) return new Int64Box(b.getLong(v + W));
        if (ops == b.nativeintOps) return new NativeIntBox(b.word(v + W));
        if (ops == b.int32Ops) return new Int32Box(b.getInt(v + W));
        long h = b.handleOf(v);
        if (h >= 0) return Handles.get(h);
        if (ops == b.baOps) {
            BigArray ba = b.bigarrayToJava(v);
            if (ba == null) throw new OCamlFatalError("capi: a bigarray created by C cannot be used in this mode");
            toJava.put(v, ba);
            return ba;
        }
        b.adopt(v);
        NativeCustom n = NativeCustom.of(b, v);
        toJava.put(v, n);
        return n;
    }

    /** Copies changes C made to the arguments (Store_field, Bytes_val writes) back into the Java values. */
    private void copyBack() {
        for (Object o : mutables) {
            long v = toNative.get(o);
            validate(v);
            switch (o) {
                case MlString s -> b.read(v, s.bytes, 0, s.bytes.length);
                case FloatBlock f -> {
                    for (int i = 0, n = f.size(); i < n; i++) f.set(i, b.getDouble(v + 8L * i));
                }
                case Block blk -> {
                    int tag = (int) (b.header(v) & 0xFF);
                    for (int i = 0; i < blk.size(); i++) {
                        long w = b.word(v + (long) W * i);
                        if (tag == ABSTRACT_TAG) {
                            blk.set(i, w);
                            continue;
                        }
                        Object prev = blk.get(i);
                        Long prevNative = prev instanceof Long ? null : toNative.get(prev);
                        if (prevNative != null && prevNative == w) continue;
                        if (prev instanceof Long l && w == intValue(l)) continue;
                        blk.set(i, toJava(w));
                    }
                    blk.tag = (short) tag;
                }
                default -> { }
            }
        }
    }

    // ------------------------------------------------------------------ upcalls

    /** caml_callbackN_exn: 0 = result written, 1 = OCaml exception written (args, result: addresses). */
    public int upApply(long closure, int argc, long args, long result) {
        Object f = toJava(closure);
        Object[] a = new Object[argc];
        for (int i = 0; i < argc; i++) a[i] = toJava(b.word(args + (long) W * i));
        Object r;
        try {
            r = rt.callback(f, a);
        } catch (OCamlException e) {
            b.setWord(result, toNative(e.value));
            return 1;
        } catch (MlError e) {
            b.setWord(result, toNative(rt.toOCaml(e).value));
            return 1;
        }
        b.setWord(result, toNative(r));
        return 0;
    }

    /** Runtime primitives that C API functions call by name, bound once per runtime. */
    private static final Map<OCamlRuntime, Map<String, org.ocaml4j.core.PrimitiveFn>> UP_PRIMITIVES =
            java.util.Collections.synchronizedMap(new java.util.WeakHashMap<>());

    /**
     * A runtime primitive called by name from the C API shim (caml_output_value_to_malloc,
     * caml_get_public_method, ...): same protocol as {@link #upApply}. ocamlj_capi_named_value_names
     * returns the names given to Callback.register, NUL-separated; ocamlj_capi_exception (kind,
     * message) a predefined exception's value, without raising it.
     */
    public int upPrimitive(String name, int argc, long args, long result) {
        Object[] a = new Object[argc];
        for (int i = 0; i < argc; i++) a[i] = toJava(b.word(args + (long) W * i));
        Object r;
        try {
            if (name.equals("ocamlj_capi_named_value_names")) {
                r = new MlString(String.join("\0", rt.namedValues.keySet()).getBytes(java.nio.charset.StandardCharsets.UTF_8));
            } else if (name.equals("ocamlj_capi_exception")) {
                // the caml_exception_* functions of fail.h (OCaml 5.3+): (kind, message or ())
                r = predefined((int) (long) (Long) a[0], a[1] instanceof MlString m ? m.toString() : null).value;
            } else {
                org.ocaml4j.core.PrimitiveFn fn = UP_PRIMITIVES.computeIfAbsent(rt, k -> new java.util.concurrent.ConcurrentHashMap<>())
                        .computeIfAbsent(name, n -> {
                            org.ocaml4j.core.PrimitiveFn p = org.ocaml4j.core.Primitives.bind(n, rt);
                            if (p == null) throw new OCamlFatalError("capi: no runtime primitive " + n);
                            return p;
                        });
                r = fn.call(a);
            }
        } catch (OCamlException e) {
            b.setWord(result, toNative(e.value));
            return 1;
        } catch (MlError e) {
            b.setWord(result, toNative(rt.toOCaml(e).value));
            return 1;
        }
        b.setWord(result, toNative(r));
        return 0;
    }

    /** caml_named_value: a permanent copy, since C keeps the pointer for the program's lifetime. */
    public long namedValue(String name) {
        Object v = rt.namedValues.get(name);
        if (v == null) return 0;
        CCall perm = new CCall(b, rt, true);
        long n = perm.toNative(v);
        for (var e : perm.toJava.entrySet()) PERMANENT.put(new PermKey(b, e.getKey()), e.getValue());
        return n;
    }

    private record PermKey(Bridge bridge, long address) {}

    /** Native addresses of permanent copies (named values) and the Java objects they stand for. */
    private static final Map<PermKey, Object> PERMANENT = new java.util.concurrent.ConcurrentHashMap<>();

    /** caml_channel_descriptor: the file descriptor of a channel handle, or -1. */
    public static long channelFd(long handle) {
        try {
            return ((Io.Channel) Handles.get(handle)).fd.number;
        } catch (RuntimeException e) {
            return -1;
        }
    }

    public void unixError(int errno, String cmd, long arg) {
        Object a = arg == 0 ? null : toJava(arg); // OCaml Unix's Nothing sentinel.
        String argument = a instanceof MlString s ? s.toJavaString() : "";
        PENDING.set(org.ocaml4j.core.prims.UnixPrims.unixError(rt, errno, cmd, argument));
    }
}
