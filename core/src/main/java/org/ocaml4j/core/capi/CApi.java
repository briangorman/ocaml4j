package org.ocaml4j.core.capi;

import static java.lang.foreign.ValueLayout.ADDRESS;
import static java.lang.foreign.ValueLayout.JAVA_INT;
import static java.lang.foreign.ValueLayout.JAVA_LONG;

import java.io.IOException;
import java.io.InputStream;
import java.lang.foreign.Arena;
import java.lang.foreign.FunctionDescriptor;
import java.lang.foreign.Linker;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.SymbolLookup;
import java.lang.foreign.ValueLayout;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.util.HexFormat;

import org.ocaml4j.core.MlError;
import org.ocaml4j.core.OCamlFatalError;

/**
 * The C API bridge: loads libocaml4j_capi (which provides
 * the caml_* functions that opam packages' C stubs import) with RTLD_GLOBAL,
 * then the stub libraries themselves; holds the downcall handles into the shim
 * and the upcalls C uses to call back into Java.
 */
public final class CApi extends Bridge {
    static final Linker LINKER = Linker.nativeLinker();
    /** All of native memory, for reading and writing OCaml values by address. */
    static final MemorySegment MEM = MemorySegment.NULL.reinterpret(Long.MAX_VALUE);
    static final ValueLayout.OfLong WORD = ValueLayout.JAVA_LONG_UNALIGNED;

    private static final int RTLD_NOW = org.ocaml4j.core.Platform.RTLD_NOW, RTLD_GLOBAL = org.ocaml4j.core.Platform.RTLD_GLOBAL;
    private static volatile CApi instance;

    final MethodHandle customCompareExt;
    final MethodHandle threadInit, mark, release, alloc, allocPerm, allocHandle, allocClosureHandle, handleOf,
            call, exnKind, exnValue, exnMessage, adopt, takePinned, finalizeCustom, customCompare, customHash,
            customIdentifier, allocBigarray, serialize, findCustomOps, deserialize;
    private final MethodHandle dlopen, dlsym, dlerror;
    private final ThreadLocal<Boolean> threadReady = new ThreadLocal<>();
    final MemorySegment shim;
    private volatile MethodHandle atomFn;

    private CApi(Path lib) {
        super(8);
        SymbolLookup libc = LINKER.defaultLookup();
        dlopen = LINKER.downcallHandle(libc.find("dlopen").orElseThrow(), FunctionDescriptor.of(ADDRESS, ADDRESS, JAVA_INT));
        dlsym = LINKER.downcallHandle(libc.find("dlsym").orElseThrow(), FunctionDescriptor.of(ADDRESS, ADDRESS, ADDRESS));
        dlerror = LINKER.downcallHandle(libc.find("dlerror").orElseThrow(), FunctionDescriptor.of(ADDRESS));
        MemorySegment h = open(lib.toString());
        shim = h;
        threadInit = fn(h, "capi_thread_init", FunctionDescriptor.ofVoid());
        mark = fn(h, "capi_mark", FunctionDescriptor.of(JAVA_LONG, ADDRESS));
        release = fn(h, "capi_release", FunctionDescriptor.ofVoid(ADDRESS));
        alloc = fn(h, "capi_alloc", FunctionDescriptor.of(JAVA_LONG, JAVA_LONG, JAVA_INT));
        allocPerm = fn(h, "capi_alloc_perm", FunctionDescriptor.of(JAVA_LONG, JAVA_LONG, JAVA_INT));
        allocHandle = fn(h, "capi_alloc_handle", FunctionDescriptor.of(JAVA_LONG, JAVA_LONG, JAVA_INT, JAVA_INT));
        allocClosureHandle = fn(h, "capi_alloc_closure_handle", FunctionDescriptor.of(JAVA_LONG, JAVA_LONG, JAVA_INT));
        handleOf = fn(h, "capi_handle_of", FunctionDescriptor.of(JAVA_LONG, JAVA_LONG));
        call = fn(h, "capi_call", FunctionDescriptor.of(JAVA_INT, ADDRESS, JAVA_LONG, ADDRESS, ADDRESS));
        exnKind = fn(h, "capi_exn_kind", FunctionDescriptor.of(JAVA_INT));
        exnValue = fn(h, "capi_exn_value", FunctionDescriptor.of(JAVA_LONG));
        exnMessage = fn(h, "capi_exn_message", FunctionDescriptor.of(ADDRESS));
        adopt = fn(h, "capi_adopt", FunctionDescriptor.ofVoid(JAVA_LONG));
        takePinned = fn(h, "capi_take_pinned_handles", FunctionDescriptor.of(JAVA_LONG, ADDRESS, JAVA_LONG));
        finalizeCustom = fn(h, "capi_finalize_custom", FunctionDescriptor.ofVoid(JAVA_LONG));
        customCompare = fn(h, "capi_custom_compare", FunctionDescriptor.of(JAVA_INT, JAVA_LONG, JAVA_LONG, ADDRESS));
        customHash = fn(h, "capi_custom_hash", FunctionDescriptor.of(JAVA_LONG, JAVA_LONG));
        customCompareExt = fn(h, "capi_custom_compare_ext", FunctionDescriptor.of(JAVA_INT, JAVA_LONG, JAVA_LONG, ADDRESS));
        customIdentifier = fn(h, "capi_custom_identifier", FunctionDescriptor.of(ADDRESS, JAVA_LONG));
        allocBigarray = fn(h, "capi_alloc_bigarray", FunctionDescriptor.of(JAVA_LONG, JAVA_INT, JAVA_INT, ADDRESS, ADDRESS));
        serialize = fn(h, "capi_serialize", FunctionDescriptor.of(ADDRESS, JAVA_LONG, ADDRESS, ADDRESS, ADDRESS, ADDRESS));
        findCustomOps = fn(h, "capi_find_custom_ops", FunctionDescriptor.of(ADDRESS, ADDRESS));
        deserialize = fn(h, "capi_deserialize",
                FunctionDescriptor.of(JAVA_LONG, ADDRESS, ADDRESS, JAVA_LONG, JAVA_LONG, ADDRESS, ADDRESS));
        setOps(sym(h, "caml_int32_ops"), sym(h, "caml_int64_ops"), sym(h, "caml_nativeint_ops"), sym(h, "caml_ba_ops"));
        checkAbi(h);
        installUpcalls(h);
        startSignalWaiter(h);
        if (check) {
            try {
                fn(h, "capi_set_check", FunctionDescriptor.ofVoid(JAVA_INT)).invokeExact(1);
            } catch (Throwable t) {
                throw new OCamlFatalError("capi_set_check", t);
            }
        }
    }

    /** The bridge, loaded on first use. */
    public static CApi get() {
        CApi c = instance;
        if (c != null) return c;
        synchronized (CApi.class) {
            if (instance == null) {
                instance = new CApi(locateLibrary());
                register(instance);
            }
            return instance;
        }
    }

    // ------------------------------------------------------------------ loading

    private static Path locateLibrary() {
        String explicit = System.getProperty("ocamlj.capi.lib");
        if (explicit != null) return Path.of(explicit);
        String file = org.ocaml4j.core.Platform.sharedLibrary("ocaml4j_capi");
        String resource = "/org/ocaml4j/capi/" + org.ocaml4j.core.Platform.id() + "/" + file;
        try (InputStream in = CApi.class.getResourceAsStream(resource)) {
            if (in == null) throw new OCamlFatalError("C API bridge not available on this platform (" + resource + ")");
            byte[] bytes = in.readAllBytes();
            String hash = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes)).substring(0, 16);
            Path dir = Path.of(System.getProperty("user.home"), ".cache", "ocaml4j", "capi", hash);
            Path lib = dir.resolve(file);
            if (!Files.exists(lib)) {
                Files.createDirectories(dir);
                Path tmp = Files.createTempFile(dir, "lib", ".so");
                Files.write(tmp, bytes);
                Files.move(tmp, lib, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            }
            return lib;
        } catch (IOException | java.security.NoSuchAlgorithmException e) {
            throw new OCamlFatalError("cannot extract the C API bridge library: " + e);
        }
    }

    /** dlopen with RTLD_NOW | RTLD_GLOBAL, so later libraries resolve caml_* against the shim. */
    MemorySegment open(String path) {
        try (Arena a = Arena.ofConfined()) {
            MemorySegment h = (MemorySegment) dlopen.invokeExact(a.allocateFrom(path), RTLD_NOW | RTLD_GLOBAL);
            if (h.address() == 0) {
                MemorySegment err = (MemorySegment) dlerror.invokeExact();
                throw new OCamlFatalError("cannot load " + path + ": " + cString(err));
            }
            return h;
        } catch (OCamlFatalError e) {
            throw e;
        } catch (Throwable t) {
            throw new OCamlFatalError("dlopen " + path, t);
        }
    }

    /** Address of a symbol in an opened library, or 0. */
    long lookup(MemorySegment handle, String name) {
        try (Arena a = Arena.ofConfined()) {
            return ((MemorySegment) dlsym.invokeExact(handle, a.allocateFrom(name))).address();
        } catch (Throwable t) {
            throw new OCamlFatalError("dlsym " + name, t);
        }
    }

    private long sym(MemorySegment h, String name) {
        long a = lookup(h, name);
        if (a == 0) throw new OCamlFatalError("C API bridge: missing symbol " + name);
        return a;
    }

    private MethodHandle fn(MemorySegment h, String name, FunctionDescriptor d) {
        return LINKER.downcallHandle(MemorySegment.ofAddress(sym(h, name)), d);
    }

    static String cString(MemorySegment p) {
        if (p.address() == 0) return null;
        return p.reinterpret(Long.MAX_VALUE).getString(0, StandardCharsets.UTF_8);
    }

    private void checkAbi(MemorySegment h) {
        MethodHandle abi = fn(h, "capi_abi", FunctionDescriptor.of(JAVA_LONG, JAVA_INT));
        try {
            long version = (long) abi.invokeExact(0);
            long header = (long) abi.invokeExact(2);
            if (version != 50502 || header != CCall.makeHeader(3, 7)) {
                throw new OCamlFatalError("C API bridge built for an unexpected OCaml ABI (" + version + ")");
            }
        } catch (OCamlFatalError e) {
            throw e;
        } catch (Throwable t) {
            throw new OCamlFatalError("capi_abi", t);
        }
    }

    /** Sets up the calling thread's caml_state and arena (once per thread). */
    @Override
    protected void ensureThread() {
        if (threadReady.get() != null) return;
        try {
            threadInit.invokeExact();
        } catch (Throwable t) {
            throw new OCamlFatalError("capi_thread_init", t);
        }
        threadReady.set(Boolean.TRUE);
    }

    /**
     * Signals that stub libraries' own handlers record (caml_record_signal) reach the runtime
     * through this daemon thread: C cannot call into the JVM from a signal handler.
     */
    private void startSignalWaiter(MemorySegment h) {
        MethodHandle wait = fn(h, "capi_wait_signals", FunctionDescriptor.of(JAVA_LONG));
        Thread t = Thread.ofPlatform().daemon().name("ocamlj-c-signals").unstarted(() -> {
            while (true) {
                long mask;
                try {
                    mask = (long) wait.invokeExact();
                } catch (Throwable e) {
                    return;
                }
                if (mask == 0) return; // the pipe failed: C-recorded signals are no longer seen
                for (int sig = 1; sig <= 64; sig++) {
                    if ((mask & (1L << (sig - 1))) != 0) org.ocaml4j.core.RuntimeSignals.recordedByC(sig);
                }
            }
        });
        t.start();
    }

    // ------------------------------------------------------------------ upcalls

    private void installUpcalls(MemorySegment h) {
        try {
            MethodHandles.Lookup l = MethodHandles.lookup();
            MemorySegment apply = LINKER.upcallStub(
                    l.findStatic(CApi.class, "upApply", MethodType.methodType(int.class, long.class, long.class,
                            MemorySegment.class, MemorySegment.class)),
                    FunctionDescriptor.of(JAVA_INT, JAVA_LONG, JAVA_LONG, ADDRESS, ADDRESS), Arena.global());
            MemorySegment named = LINKER.upcallStub(
                    l.findStatic(CApi.class, "upNamedValue", MethodType.methodType(long.class, MemorySegment.class)),
                    FunctionDescriptor.of(JAVA_LONG, ADDRESS), Arena.global());
            MemorySegment chanFd = LINKER.upcallStub(
                    l.findStatic(CApi.class, "upChannelFd", MethodType.methodType(long.class, long.class)),
                    FunctionDescriptor.of(JAVA_LONG, JAVA_LONG), Arena.global());
            MemorySegment unixError = LINKER.upcallStub(
                    l.findStatic(CApi.class, "upUnixError", MethodType.methodType(void.class, long.class,
                            MemorySegment.class, long.class)),
                    FunctionDescriptor.ofVoid(JAVA_LONG, ADDRESS, JAVA_LONG), Arena.global());
            MethodHandle set = fn(h, "capi_set_upcalls", FunctionDescriptor.ofVoid(ADDRESS, ADDRESS, ADDRESS, ADDRESS));
            set.invokeExact(apply, named, chanFd, unixError);
            MemorySegment blocking = LINKER.upcallStub(
                    l.findStatic(CApi.class, "upBlocking", MethodType.methodType(long.class, long.class, long.class)),
                    FunctionDescriptor.of(JAVA_LONG, JAVA_LONG, JAVA_LONG), Arena.global());
            MethodHandle setBlocking = fn(h, "capi_set_blocking_upcall", FunctionDescriptor.ofVoid(ADDRESS));
            setBlocking.invokeExact(blocking);
            MemorySegment primitive = LINKER.upcallStub(
                    l.findStatic(CApi.class, "upPrimitive", MethodType.methodType(int.class, MemorySegment.class,
                            long.class, MemorySegment.class, MemorySegment.class)),
                    FunctionDescriptor.of(JAVA_INT, ADDRESS, JAVA_LONG, ADDRESS, ADDRESS), Arena.global());
            MethodHandle setPrimitive = fn(h, "capi_set_primitive_upcall", FunctionDescriptor.ofVoid(ADDRESS));
            setPrimitive.invokeExact(primitive);
        } catch (Throwable t) {
            throw new OCamlFatalError("C API bridge: cannot install upcalls", t);
        }
    }

    /** A runtime primitive by name: 0 = result written, 1 = OCaml exception written, 2 = Java failure. */
    static int upPrimitive(MemorySegment name, long argc, MemorySegment args, MemorySegment result) {
        try {
            return CCall.current().upPrimitive(cString(name), (int) argc, args.address(), result.address());
        } catch (Throwable t) {
            CCall.setPending(t);
            return 2;
        }
    }

    /** caml_enter/leave_blocking_section, caml_c_thread_unregister (upcalls must not throw). */
    static long upBlocking(long op, long held) {
        try {
            if (op == CCall.BLOCK_THREAD_EXIT) {
                CApi api = instance;
                if (api != null) api.threadReady.remove(); // C freed the thread's state
            }
            return CCall.blocking((int) op, held);
        } catch (Throwable t) {
            return 0;
        }
    }

    /** caml_callbackN_exn: 0 = result written, 1 = OCaml exception written, 2 = Java failure (pending). */
    static int upApply(long closure, long argc, MemorySegment args, MemorySegment result) {
        try {
            return CCall.current().upApply(closure, (int) argc, args.address(), result.address());
        } catch (Throwable t) {
            CCall.setPending(t);
            return 2;
        }
    }

    static long upNamedValue(MemorySegment name) {
        try {
            return CCall.current().namedValue(cString(name));
        } catch (Throwable t) {
            return 0;
        }
    }

    static long upChannelFd(long handle) {
        try {
            return ((org.ocaml4j.core.Io.Channel) Handles.get(handle)).fd.number;
        } catch (Throwable t) {
            return -1;
        }
    }

    static void upUnixError(long errno, MemorySegment cmd, long arg) {
        try {
            CCall.current().unixError((int) errno, cString(cmd), arg);
        } catch (Throwable t) {
            CCall.setPending(t);
        }
    }

    // ------------------------------------------------------------------ custom blocks

    @Override
    protected String customIdentifier(long v) {
        try {
            return cString((MemorySegment) customIdentifier.invokeExact(v));
        } catch (Throwable t) {
            throw new OCamlFatalError("capi_custom_identifier", t);
        }
    }

    @Override
    protected int customCompare(long a, long b, boolean total) {
        ensureThread();
        try (Arena arena = Arena.ofConfined()) {
            MemorySegment out = arena.allocate(JAVA_INT);
            int status = (int) customCompare.invokeExact(a, b, out);
            if (status == 3 && !total) return org.ocaml4j.core.BigArray.UNORDERED;
            if (status != 0 && status != 3) throw MlError.failure("compare: custom block comparison failed");
            return out.get(JAVA_INT, 0);
        } catch (MlError e) {
            throw e;
        } catch (Throwable t) {
            throw new OCamlFatalError("capi_custom_compare", t);
        }
    }

    @Override
    protected Integer customCompareExt(long custom, long immediate, boolean immediateFirst) {
        ensureThread();
        try (Arena arena = Arena.ofConfined()) {
            MemorySegment out = arena.allocate(JAVA_INT);
            int status = immediateFirst ? (int) customCompareExt.invokeExact(immediate, custom, out)
                    : (int) customCompareExt.invokeExact(custom, immediate, out);
            if (status == 2) return null;
            if (status != 0) throw MlError.failure("compare: custom block comparison failed");
            return out.get(JAVA_INT, 0);
        } catch (MlError e) {
            throw e;
        } catch (Throwable t) {
            throw new OCamlFatalError("capi_custom_compare_ext", t);
        }
    }

    @Override
    protected long customHash(long v) {
        ensureThread();
        try {
            return (long) customHash.invokeExact(v);
        } catch (Throwable t) {
            throw new OCamlFatalError("capi_custom_hash", t);
        }
    }

    @Override
    protected void finalizeCustom(long v) {
        ensureThread();
        try {
            finalizeCustom.invokeExact(v);
        } catch (Throwable t) {
            // a finalizer must not throw
        }
    }

    @Override
    protected NativeCustom.Serialized serialize(long v) {
        ensureThread();
        try (Arena a = Arena.ofConfined()) {
            MemorySegment len = a.allocate(JAVA_LONG), sz32 = a.allocate(JAVA_LONG), sz64 = a.allocate(JAVA_LONG);
            MemorySegment status = a.allocate(JAVA_INT);
            MemorySegment data = (MemorySegment) serialize.invokeExact(v, len, sz32, sz64, status);
            if (status.get(JAVA_INT, 0) != 0) {
                throw MlError.invalidArgument("output_value: custom block serialization failed");
            }
            long n = len.get(JAVA_LONG, 0);
            byte[] bytes = data.reinterpret(n).toArray(ValueLayout.JAVA_BYTE);
            return new NativeCustom.Serialized(bytes, sz32.get(JAVA_LONG, 0), sz64.get(JAVA_LONG, 0));
        } catch (MlError e) {
            throw e;
        } catch (Throwable t) {
            throw new OCamlFatalError("capi_serialize", t);
        }
    }

    /** Result of unmarshalling a custom block with C operations. */
    public record Deserialized(Object value, int consumed) {}

    /** Unmarshals a custom block whose operations a stub registered (in any bridge), or null if none did. */
    public static Deserialized deserializeAny(String identifier, byte[] src, int pos, long size64) {
        for (Bridge b : Bridge.loaded()) {
            Deserialized d = b.deserialize(identifier, src, pos, size64);
            if (d != null) return d;
        }
        return null;
    }

    @Override
    protected Deserialized deserialize(String identifier, byte[] src, int pos, long size64) {
        CApi c = this;
        c.ensureThread();
        try (Arena a = Arena.ofConfined()) {
            MemorySegment ops = (MemorySegment) c.findCustomOps.invokeExact(a.allocateFrom(identifier));
            if (ops.address() == 0) return null;
            MemorySegment data = a.allocate(src.length - pos + 1L);
            MemorySegment.copy(src, pos, data, ValueLayout.JAVA_BYTE, 0, src.length - pos);
            MemorySegment consumed = a.allocate(JAVA_LONG), status = a.allocate(JAVA_INT);
            MemorySegment mark = a.allocate(24);
            long ignored = (long) c.mark.invokeExact(mark);
            try {
                long v = (long) c.deserialize.invokeExact(ops, data, (long) (src.length - pos), size64, consumed, status);
                if (status.get(JAVA_INT, 0) != 0) throw MlError.failure("input_value: custom block deserialization failed");
                c.adopt.invokeExact(v);
                return new Deserialized(NativeCustom.of(this, v), (int) consumed.get(JAVA_LONG, 0));
            } finally {
                c.release.invokeExact(mark);
            }
        } catch (MlError e) {
            throw e;
        } catch (Throwable t) {
            throw new OCamlFatalError("capi_deserialize", t);
        }
    }

    // ------------------------------------------------------------------ Bridge: memory

    @Override
    protected long word(long a) {
        return MEM.get(WORD, a);
    }

    @Override
    protected void setWord(long a, long v) {
        MEM.set(WORD, a, v);
    }

    @Override
    protected byte getByte(long a) {
        return MEM.get(ValueLayout.JAVA_BYTE, a);
    }

    @Override
    protected void setByte(long a, byte v) {
        MEM.set(ValueLayout.JAVA_BYTE, a, v);
    }

    @Override
    protected int getInt(long a) {
        return MEM.get(ValueLayout.JAVA_INT_UNALIGNED, a);
    }

    @Override
    protected void setInt(long a, int v) {
        MEM.set(ValueLayout.JAVA_INT_UNALIGNED, a, v);
    }

    @Override
    protected long getLong(long a) {
        return MEM.get(WORD, a);
    }

    @Override
    protected void setLong(long a, long v) {
        MEM.set(WORD, a, v);
    }

    @Override
    protected double getDouble(long a) {
        return MEM.get(ValueLayout.JAVA_DOUBLE_UNALIGNED, a);
    }

    @Override
    protected void setDouble(long a, double v) {
        MEM.set(ValueLayout.JAVA_DOUBLE_UNALIGNED, a, v);
    }

    @Override
    protected void read(long a, byte[] dst, int off, int len) {
        MemorySegment.copy(MEM, ValueLayout.JAVA_BYTE, a, dst, off, len);
    }

    @Override
    protected void write(byte[] src, int off, long a, int len) {
        MemorySegment.copy(src, off, MEM, ValueLayout.JAVA_BYTE, a, len);
    }

    @Override
    protected String cString(long a) {
        return a == 0 ? null : cString(MemorySegment.ofAddress(a));
    }

    // ------------------------------------------------------------------ Bridge: shim calls

    private static OCamlFatalError fatal(String what, Throwable t) {
        return new OCamlFatalError("C API bridge: " + what + " failed", t);
    }

    @Override
    protected Object mark() {
        MemorySegment m = Arena.ofAuto().allocate(24);
        try {
            long ignored = (long) mark.invokeExact(m);
        } catch (Throwable t) {
            throw fatal("capi_mark", t);
        }
        return m;
    }

    @Override
    protected void release(Object m) {
        try {
            release.invokeExact((MemorySegment) m);
        } catch (Throwable t) {
            throw fatal("capi_release", t);
        }
    }

    @Override
    protected long alloc(long wosize, int tag) {
        try {
            return (long) alloc.invokeExact(wosize, tag);
        } catch (Throwable t) {
            throw fatal("capi_alloc", t);
        }
    }

    @Override
    protected long allocPerm(long wosize, int tag) {
        try {
            return (long) allocPerm.invokeExact(wosize, tag);
        } catch (Throwable t) {
            throw fatal("capi_alloc_perm", t);
        }
    }

    @Override
    protected long allocHandle(long id, boolean channel, boolean permanent) {
        try {
            return (long) allocHandle.invokeExact(id, channel ? 1 : 0, permanent ? 1 : 0);
        } catch (Throwable t) {
            throw fatal("capi_alloc_handle", t);
        }
    }

    @Override
    protected long allocClosureHandle(long id, boolean permanent) {
        try {
            return (long) allocClosureHandle.invokeExact(id, permanent ? 1 : 0);
        } catch (Throwable t) {
            throw fatal("capi_alloc_closure_handle", t);
        }
    }

    @Override
    protected long handleOf(long v) {
        try {
            return (long) handleOf.invokeExact(v);
        } catch (Throwable t) {
            throw fatal("capi_handle_of", t);
        }
    }

    @Override
    protected void adopt(long v) {
        try {
            adopt.invokeExact(v);
        } catch (Throwable t) {
            throw fatal("capi_adopt", t);
        }
    }

    @Override
    protected long atom(int tag) {
        try {
            if (atomFn == null) {
                atomFn = LINKER.downcallHandle(MemorySegment.ofAddress(sym(shim, "caml_atom")),
                        FunctionDescriptor.of(JAVA_LONG, JAVA_INT));
            }
            return (long) atomFn.invokeExact(tag);
        } catch (Throwable t) {
            throw fatal("caml_atom", t);
        }
    }

    @Override
    protected long[] takePinnedHandles() {
        java.util.List<Long> out = new java.util.ArrayList<>();
        try (Arena a = Arena.ofConfined()) {
            MemorySegment buf = a.allocate(8L * 256);
            long n;
            while ((n = (long) takePinned.invokeExact(buf, 256L)) > 0) {
                for (int i = 0; i < n; i++) out.add(buf.getAtIndex(JAVA_LONG, i));
            }
        } catch (Throwable t) {
            throw fatal("capi_take_pinned_handles", t);
        }
        return out.stream().mapToLong(Long::longValue).toArray();
    }

    @Override
    protected int call(long fn, long[] args, long[] result) {
        try (Arena arena = Arena.ofConfined()) {
            MemorySegment argv = arena.allocate(8L * Math.max(1, args.length));
            for (int i = 0; i < args.length; i++) argv.setAtIndex(JAVA_LONG, i, args[i]);
            MemorySegment res = arena.allocate(JAVA_LONG);
            int status = (int) call.invokeExact(MemorySegment.ofAddress(fn), (long) args.length, argv, res);
            result[0] = res.get(JAVA_LONG, 0);
            return status;
        } catch (RuntimeException | Error e) {
            throw e;
        } catch (Throwable t) {
            throw fatal("capi_call", t);
        }
    }

    @Override
    protected int exnKind() {
        try {
            return (int) exnKind.invokeExact();
        } catch (Throwable t) {
            throw fatal("capi_exn_kind", t);
        }
    }

    @Override
    protected long exnValue() {
        try {
            return (long) exnValue.invokeExact();
        } catch (Throwable t) {
            throw fatal("capi_exn_value", t);
        }
    }

    @Override
    protected String exnMessage() {
        try {
            return cString((MemorySegment) exnMessage.invokeExact());
        } catch (Throwable t) {
            throw fatal("capi_exn_message", t);
        }
    }

    @Override
    protected long allocBigarray(org.ocaml4j.core.BigArray ba) {
        if (!ba.data.isDirect()) {
            throw MlError.invalidArgument("Bigarray passed to C must use native memory (BigArray is heap-backed)");
        }
        long address = MemorySegment.ofBuffer(ba.data).address();
        try (Arena a = Arena.ofConfined()) {
            MemorySegment dims = a.allocate(8L * Math.max(1, ba.dims.length));
            for (int i = 0; i < ba.dims.length; i++) dims.setAtIndex(JAVA_LONG, i, ba.dims[i]);
            int flags = ba.kind | (ba.layout << 8);
            return (long) allocBigarray.invokeExact(flags, ba.dims.length, MemorySegment.ofAddress(address), dims);
        } catch (RuntimeException | Error e) {
            throw e;
        } catch (Throwable t) {
            throw fatal("capi_alloc_bigarray", t);
        }
    }

    /** A bigarray created by C: its data stays in native memory; the custom block keeps it alive. */
    @Override
    protected org.ocaml4j.core.BigArray bigarrayToJava(long v) {
        long data = MEM.get(WORD, v + 8);
        long ndims = MEM.get(WORD, v + 16);
        long flags = MEM.get(WORD, v + 24);
        long[] dims = new long[(int) ndims];
        long n = 1;
        for (int i = 0; i < ndims; i++) {
            dims[i] = MEM.get(WORD, v + 40 + 8L * i);
            n *= dims[i];
        }
        int kind = (int) (flags & 0xFF);
        long bytes = n * org.ocaml4j.core.BigArray.elementSize(kind);
        java.nio.ByteBuffer buf = MemorySegment.ofAddress(data).reinterpret(bytes).asByteBuffer();
        adopt(v);
        NativeCustom owner = NativeCustom.of(this, v); // finalizes (frees managed data) when the BigArray is gone
        org.ocaml4j.core.BigArray ba = new org.ocaml4j.core.BigArray(kind, (int) ((flags >> 8) & 1), dims, buf);
        ba.owner = owner;
        ba.managed = (int) (flags & 0x600);
        return ba;
    }
}
