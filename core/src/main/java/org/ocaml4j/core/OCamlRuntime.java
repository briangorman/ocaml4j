package org.ocaml4j.core;

import java.io.InputStream;
import java.io.OutputStream;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * The state of one running OCaml program: global data, named values, the
 * primitive table, I/O channels and the hooks into the execution engine.
 * Independent of Truffle.
 */
public final class OCamlRuntime {
    public final BytecodeFile file;
    /** The program's code; Dynlink appends code fragments, replacing the array (see appendCode). */
    public volatile int[] code;
    public final ArrayBlock globals;
    /** Primitive names by C_CALL index; Dynlink extends it (see extendPrimitiveTable, addPrimitive). */
    public final List<String> primitiveNames;
    private volatile PrimitiveFn[] primitives;
    /** Extra global slots beyond the program's, so Dynlink rarely has to grow the table (realloc_global). */
    private static final int GLOBAL_SPARE = 4096;
    /** Notified when the global data array is replaced (Program refreshes its view). */
    public volatile Runnable onGlobalsResized;
    public final InteropProfile interopProfile = Boolean.getBoolean("ocamlj.profileInterop")
            ? new InteropProfile() : null;
    /** Gc.full_major / Gc.major calls (counted in Gc.stat's major_collections). */
    public final java.util.concurrent.atomic.AtomicLong majorCollections = new java.util.concurrent.atomic.AtomicLong();
    public final java.util.concurrent.atomic.AtomicLong gcCompactions = new java.util.concurrent.atomic.AtomicLong();
    public final RuntimeSignals signals = new RuntimeSignals();
    public final Finalisers finalisers = new Finalisers(this);
    /** The master lock of domain 0 (the main domain's threads; see MasterLock). */
    public final MasterLock domain0Lock = new MasterLock();
    public final Map<String, Object> namedValues = new ConcurrentHashMap<>();
    /** caml_zstd_initialize ran (compiler-libs' Compression): Marshal may compress and decompress. */
    public volatile boolean zstdEnabled;
    public final Io io;
    public final String executableName;
    public final String[] argv;
    private volatile OCamlCaller caller;
    /** Whether exception backtraces are recorded (Printexc.record_backtrace, OCAMLRUNPARAM=b). */
    public volatile boolean backtraceActive;

    /** Per-thread exception backtrace buffer (Caml_state->backtrace_buffer and friends). */
    public static final class BacktraceState {
        public final int[] buffer = new int[BACKTRACE_BUFFER_SIZE];
        public int pos;
        public Object lastExn;
    }

    public static final int BACKTRACE_BUFFER_SIZE = 1024;
    private final ThreadLocal<BacktraceState> backtrace = ThreadLocal.withInitial(BacktraceState::new);
    private final boolean hasDebugInfo;
    private volatile DebugInfo debugInfo;

    /**
     * The runtime most recently created on this thread: lets an embedder (launcher OCamlLibrary)
     * reach a program's named values after its top-level code has run.
     */
    public static final ThreadLocal<OCamlRuntime> CREATED = new ThreadLocal<>();

    public OCamlRuntime(BytecodeFile file, String executableName, String[] argv,
                        InputStream in, OutputStream out, OutputStream err) {
        CREATED.set(this);
        this.file = file;
        this.code = file.code();
        ArrayBlock g = file.globalData();
        g.storage = java.util.Arrays.copyOf(g.objects(), g.size() + GLOBAL_SPARE);
        for (int i = g.size() - GLOBAL_SPARE; i < g.size(); i++) g.set(i, 0L);
        this.globals = g;
        this.primitiveNames = new java.util.concurrent.CopyOnWriteArrayList<>(file.primitives());
        this.primitives = new PrimitiveFn[primitiveNames.size()];
        this.executableName = executableName;
        this.argv = argv;
        this.io = new Io(in, out, err, signals);
        this.hasDebugInfo = file.section("DBUG") != null;
        this.backtraceActive = runParamFlag('b');
    }

    /**
     * A size from OCAMLRUNPARAM (or CAMLRUNPARAM), as ocamlrun scans it: "l=100000", with an optional
     * k, M or G multiplier; {@code dflt} when it is absent or cannot be scanned.
     */
    public static long runParam(char key, long dflt) {
        String p = System.getenv("OCAMLRUNPARAM");
        if (p == null) p = System.getenv("CAMLRUNPARAM");
        if (p == null) return dflt;
        long value = dflt;
        for (String item : p.split(",")) {
            if (item.length() < 3 || item.charAt(0) != key || item.charAt(1) != '=') continue;
            String v = item.substring(2);
            long mult = 1;
            if (v.endsWith("k")) mult = 1L << 10;
            else if (v.endsWith("M")) mult = 1L << 20;
            else if (v.endsWith("G")) mult = 1L << 30;
            if (mult != 1) v = v.substring(0, v.length() - 1);
            try {
                value = Long.parseLong(v) * mult;
            } catch (NumberFormatException e) {
                // ocamlrun ignores what it cannot scan
            }
        }
        return value;
    }

    /** Reads a flag from OCAMLRUNPARAM (or CAMLRUNPARAM): "b" or "b=1" is on, "b=0" off. */
    private static boolean runParamFlag(char flag) {
        String p = System.getenv("OCAMLRUNPARAM");
        if (p == null) p = System.getenv("CAMLRUNPARAM");
        if (p == null) return false;
        boolean on = false;
        for (String item : p.split(",")) {
            if (item.isEmpty() || item.charAt(0) != flag) continue;
            String rest = item.substring(1);
            on = rest.isEmpty() || !rest.startsWith("=0");
        }
        return on;
    }

    /**
     * caml_debug_info_available: the main program's code always has a debug-info entry on
     * ocamlrun, with or without -g (without, its slots convert to unknown locations).
     */
    public boolean debugInfoAvailable() {
        return true;
    }

    /** caml_debug_info_status: 0 until the debug information is first looked up, then 1. */
    public int debugInfoStatus() {
        return debugInfoRead ? 1 : 0;
    }

    private volatile boolean debugInfoRead;

    /** The program's debug events, read on first use (null without -g). */
    public DebugInfo debugInfo() {
        debugInfoRead = true;
        DebugInfo d = debugInfo;
        if (d == null && hasDebugInfo) {
            synchronized (this) {
                if (debugInfo == null) debugInfo = DebugInfo.read(file);
                d = debugInfo;
            }
        }
        return d;
    }

    public BacktraceState backtraceState() {
        return backtrace.get();
    }

    /**
     * caml_stash_backtrace for the raising frame: starts a new backtrace (unless
     * re-raising the exception whose backtrace is being recorded) and records pc.
     */
    public void stashBacktrace(Object exn, int pc, boolean reraise) {
        BacktraceState st = backtrace.get();
        if (exn != st.lastExn || !reraise) {
            st.pos = 0;
            st.lastExn = exn;
        }
        if (st.pos < BACKTRACE_BUFFER_SIZE) st.buffer[st.pos++] = pc;
    }

    /** Records the return address of a frame the exception being recorded passes through. */
    public void appendBacktrace(Object exn, int pc) {
        BacktraceState st = backtrace.get();
        if (exn == st.lastExn && st.pos < BACKTRACE_BUFFER_SIZE) st.buffer[st.pos++] = pc;
    }

    public void setCaller(OCamlCaller caller) {
        this.caller = caller;
    }

    public OCamlCaller caller() {
        return caller;
    }

    /** Calls an OCaml closure from Java. */
    /** {@link #callback} with one argument, without an argument array. */
    public Object callback1(Object closure, Object arg) {
        return MasterLock.run(this, () -> caller.apply1(closure, arg));
    }

    /** {@link #callback} with two arguments, without an argument array. */
    public Object callback2(Object closure, Object arg0, Object arg1) {
        return MasterLock.run(this, () -> caller.apply2(closure, arg0, arg1));
    }

    public Object callback(Object closure, Object... args) {
        return MasterLock.run(this, () -> caller.apply(closure, args));
    }

    // ------------------------------------------------------------------ Dynlink support

    private volatile byte[] codeDigest;
    private volatile int digestedLength = -1;

    /**
     * MD5 of the program's code as loaded (before Dynlink fragments), identifying it in
     * marshalled closures (Marshal.Closures), as caml_register_code_fragment's digest does.
     */
    public byte[] codeDigest() {
        byte[] d = codeDigest;
        if (d == null) {
            synchronized (this) {
                if (codeDigest == null) {
                    int[] c = code;
                    int n = digestedLength < 0 ? c.length : digestedLength;
                    java.nio.ByteBuffer b = java.nio.ByteBuffer.allocate(n * 4).order(java.nio.ByteOrder.LITTLE_ENDIAN);
                    for (int i = 0; i < n; i++) b.putInt(c[i]);
                    try {
                        codeDigest = java.security.MessageDigest.getInstance("MD5").digest(b.array());
                    } catch (java.security.NoSuchAlgorithmException e) {
                        throw new IllegalStateException(e);
                    }
                    digestedLength = n;
                }
                d = codeDigest;
            }
        }
        return d;
    }

    /** The length of the code that codeDigest covers (code pointers past it cannot be marshalled). */
    public int digestedCodeLength() {
        codeDigest();
        return digestedLength;
    }

    /** Appends a code fragment; returns the pc of its first instruction. */
    public synchronized int appendCode(int[] fragment) {
        if (digestedLength < 0) digestedLength = code.length; // the main program's code
        int[] old = code;
        int[] grown = java.util.Arrays.copyOf(old, old.length + fragment.length);
        System.arraycopy(fragment, 0, grown, old.length, fragment.length);
        code = grown;
        return old.length;
    }

    /** caml_realloc_global: makes room for size globals. */
    public synchronized void ensureGlobals(int size) {
        if (size < globals.size()) return;
        int n = (size + 0x100) & 0xFFFFFF00;
        Object[] grown = java.util.Arrays.copyOf(globals.objects(), n);
        for (int i = globals.size(); i < n; i++) grown[i] = 0L;
        globals.storage = grown;
        Runnable r = onGlobalsResized;
        if (r != null) r.run();
    }

    /** Adds every primitive this runtime implements to the table, so dynlinked code can use them. */
    public synchronized List<String> extendPrimitiveTable() {
        java.util.Set<String> have = new java.util.HashSet<>(primitiveNames);
        List<String> add = new java.util.ArrayList<>();
        for (String n : Primitives.advertisedNames()) if (have.add(n)) add.add(n);
        primitiveNames.addAll(add);
        primitives = java.util.Arrays.copyOf(primitives, primitiveNames.size());
        return primitiveNames;
    }

    /** Adds a primitive from a C library opened by Dynlink (caml_dynlink_add_primitive); returns its index. */
    public synchronized int addCPrimitive(String name, long address) {
        primitiveNames.add(name);
        int index = primitiveNames.size() - 1;
        PrimitiveFn[] grown = java.util.Arrays.copyOf(primitives, primitiveNames.size());
        grown[index] = cPrimitiveAt(name, org.ocaml4j.core.capi.CApi.get(), address);
        primitives = grown;
        return index;
    }

    /**
     * The primitive called name: a Java primitive (releasing the master lock if it can block),
     * else a C stub; null if neither exists.
     */
    public PrimitiveFn bindPrimitive(String name) {
        PrimitiveFn fn = Primitives.bind(name, this);
        if (fn != null) return fn.blockingIn(this);
        return cPrimitive(name);
    }

    /** The primitive for a C_CALL operand, bound on first use. */
    public PrimitiveFn primitive(int index) {
        PrimitiveFn fn = primitives[index];
        if (fn == null) {
            String name = primitiveNames.get(index);
            fn = bindPrimitive(name);
            if (fn == null && CLibs.javaStubsUsed()) fn = Primitives.missing(name);
            if (fn == null) {
                throw new OCamlFatalError("primitive " + name + " is not implemented by ocaml4j");
            }
            primitives[index] = fn;
        }
        return fn;
    }

    private volatile org.ocaml4j.core.capi.StubLibraries stubLibraries;

    /**
     * A primitive implemented by one of the program's C stub libraries (the DLLS section), run
     * through the C API bridge, or null.
     */
    private PrimitiveFn cPrimitive(String name) {
        if (file.sharedLibraries().isEmpty() || CLibs.allJava()) return null;
        if (stubLibraries == null) {
            synchronized (this) {
                if (stubLibraries == null) {
                    java.util.List<String> native_ = new java.util.ArrayList<>(file.sharedLibraries());
                    native_.removeIf(CLibs::replacedByJava);
                    stubLibraries = org.ocaml4j.core.capi.StubLibraries.open(native_, file.sharedLibraryPaths());
                }
            }
        }
        var fn = stubLibraries.find(name);
        if (fn == null) return null;
        return cPrimitiveAt(name, fn.bridge(), fn.fn());
    }

    private PrimitiveFn cPrimitiveAt(String name, org.ocaml4j.core.capi.Bridge bridge, long fn) {
        try {
            java.lang.invoke.MethodHandle invoke = java.lang.invoke.MethodHandles.lookup().findStatic(
                    org.ocaml4j.core.capi.CCall.class, "invoke", java.lang.invoke.MethodType.methodType(
                            Object.class, OCamlRuntime.class, org.ocaml4j.core.capi.Bridge.class, long.class,
                            String.class, Object[].class));
            return new PrimitiveFn(name, -1,
                    java.lang.invoke.MethodHandles.insertArguments(invoke, 0, this, bridge, fn, name));
        } catch (ReflectiveOperationException e) {
            throw new OCamlFatalError("cannot bind C primitive " + name, e);
        }
    }

    /** Converts a predefined-exception request into the program's exception value. */
    public OCamlException toOCaml(MlError e) {
        Object ctor = globals.get(e.kind.globalIndex);
        if (e.argument == null) {
            return new OCamlException(ctor);
        }
        return new OCamlException(Block.of(0, ctor, MlString.of(e.argument)));
    }

    public Object predefinedException(MlError.Kind kind) {
        return globals.get(kind.globalIndex);
    }

    /** Converts any Java throwable escaping a primitive into an OCaml-level exception. */
    public RuntimeException translate(Throwable t) {
        if (t instanceof OCamlException || t instanceof OCamlExit || t instanceof OCamlFatalError) {
            return (RuntimeException) t;
        }
        if (t instanceof MlError e) {
            return toOCaml(e);
        }
        if (t instanceof StackOverflowError) {
            return toOCaml(MlError.stackOverflow());
        }
        if (t instanceof OutOfMemoryError) {
            return toOCaml(MlError.outOfMemory());
        }
        if (t instanceof ArrayIndexOutOfBoundsException || t instanceof StringIndexOutOfBoundsException) {
            return toOCaml(MlError.invalidArgument("index out of bounds"));
        }
        if (t instanceof RuntimeException re) {
            return re;
        }
        if (t instanceof Error err) {
            throw err;
        }
        return new OCamlFatalError("unexpected exception", t);
    }

    /** Flushes all open output channels (at exit). */
    public void flushAll() {
        io.flushAll();
    }
}
