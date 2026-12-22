package org.ocaml4j.core.compiled;

import java.nio.charset.StandardCharsets;
import java.util.Arrays;

import org.ocaml4j.core.ArrayBlock;
import org.ocaml4j.core.Block;
import org.ocaml4j.core.Block1;
import org.ocaml4j.core.Block2;
import org.ocaml4j.core.Block3;
import org.ocaml4j.core.Block4;
import org.ocaml4j.core.Block5;
import org.ocaml4j.core.Block6;
import org.ocaml4j.core.Block7;
import org.ocaml4j.core.Block8;
import org.ocaml4j.core.BlockN;
import org.ocaml4j.core.TRec;
import org.ocaml4j.core.BytecodeFile;
import org.ocaml4j.core.FloatBlock;
import org.ocaml4j.core.FRec1;
import org.ocaml4j.core.FRec2;
import org.ocaml4j.core.FRec3;
import org.ocaml4j.core.FRec4;
import org.ocaml4j.core.FRec5;
import org.ocaml4j.core.FRec6;
import org.ocaml4j.core.FRec7;
import org.ocaml4j.core.FRec8;
import org.ocaml4j.core.LongRef;
import org.ocaml4j.core.MasterLock;
import org.ocaml4j.core.MlError;
import org.ocaml4j.core.MlString;
import org.ocaml4j.core.OCamlException;
import org.ocaml4j.core.OCamlExit;
import org.ocaml4j.core.OCamlFatalError;
import org.ocaml4j.core.OCamlRuntime;
import org.ocaml4j.core.PrimitiveFn;
import org.ocaml4j.core.Primitives;
import org.ocaml4j.core.Printexc;
import org.ocaml4j.core.Values;

/**
 * Support for OCaml code compiled to JVM classes by ocamljc (M15): startup, generic application,
 * primitives, exceptions. Values are the runtime's own (Long, Double, MlString, Block,
 * FloatBlock), except closures ({@link Clo}).
 */
public final class Rt {
    private Rt() {}

    public static OCamlRuntime rt;

    /** ocamlopt's predefined exceptions (caml_exn_*), in the runtime's global-data order. */
    private static final String[] PREDEF = {
        "Out_of_memory", "Sys_error", "Failure", "Invalid_argument", "End_of_file",
        "Division_by_zero", "Not_found", "Match_failure", "Stack_overflow", "Sys_blocked_io",
        "Assert_failure", "Undefined_recursive_module",
    };

    private static Block globals;

    /** Creates the runtime; called by the generated main before any module is initialised. */
    public static void start(String executable, String[] args) {
        Object[] g = new Object[PREDEF.length];
        for (int i = 0; i < PREDEF.length; i++) g[i] = Block.of(248, MlString.of(PREDEF[i]), (long) (-1 - i));
        globals = Block.array(0, g);
        // settings the project tool puts next to Main: the runtime properties a
        // jar's JarMain reads (-D options override them), and the program's C stub libraries
        java.util.Properties runtime = resource("ocaml/runtime.properties");
        for (String k : runtime.stringPropertyNames()) {
            if (System.getProperty(k) == null) System.setProperty(k, runtime.getProperty(k));
        }
        java.util.Properties compiled = resource("ocaml/compiled.properties");
        java.util.List<String> dlls = list(compiled.getProperty("dlls", ""), ",");
        java.util.List<String> dlpt = list(compiled.getProperty("dllpath", ""), java.io.File.pathSeparator);
        // the arguments after the program name (the runtime puts the executable first)
        rt = new OCamlRuntime(BytecodeFile.synthetic(globals, dlls, dlpt), executable, args, System.in, System.out,
                System.err);
        Backtraces.active = true;
        org.ocaml4j.core.GuestAllocations.unboxedFloats = true;
        startPoller();
        OCamlException.captureJavaTraces = rt.backtraceActive;
        rt.setCaller(new org.ocaml4j.core.OCamlCaller() {
            @Override
            public Object apply(Object closure, Object... args) {
                return raising(trampolined(() -> switch (args.length) {
                    case 1 -> apply1(closure, args[0]);
                    case 2 -> apply2(closure, args[0], args[1]);
                    case 3 -> apply3(closure, args[0], args[1], args[2]);
                    default -> applyN(closure, args);
                }));
            }

            @Override
            public Object apply1(Object closure, Object arg) {
                try {
                    return raising(Rt.apply1(closure, arg));
                } catch (TailCall t) {
                    return raising(trampoline(t));
                }
            }

            @Override
            public Object apply2(Object closure, Object arg0, Object arg1) {
                try {
                    return raising(Rt.apply2(closure, arg0, arg1));
                } catch (TailCall t) {
                    return raising(trampoline(t));
                }
            }

            @Override
            public Object currentCallstack(long maxFrames) {
                return Backtraces.callstack(maxFrames);
            }

            @Override
            public void prepareThread(long stackBytes) {
            }

            @Override
            public void uncaught(OCamlException e) {
                if (rt.backtraceActive) Backtraces.stash(rt, e, e.value);
            }
        });
    }

    /**
     * Finalisers become due when the GC enqueues their values, which nothing announces: a daemon
     * thread looks every 10 ms (and for signals, which also set the flag when they arrive).
     */
    private static java.util.Properties resource(String name) {
        java.util.Properties p = new java.util.Properties();
        try (java.io.InputStream in = Rt.class.getClassLoader().getResourceAsStream(name)) {
            if (in != null) p.load(in);
        } catch (java.io.IOException e) {
            throw new OCamlFatalError("cannot read " + name, e);
        }
        return p;
    }

    private static java.util.List<String> list(String s, String sep) {
        if (s.isEmpty()) return java.util.List.of();
        return java.util.List.of(s.split(java.util.regex.Pattern.quote(sep)));
    }

    private static void startPoller() {
        Thread t = new Thread(() -> {
            while (true) {
                try {
                    Thread.sleep(10);
                } catch (InterruptedException e) {
                    return;
                }
                if (rt.finalisers.mayBeDue() || rt.signals.pending()) org.ocaml4j.core.Poll.request();
            }
        }, "ocamlj-poll");
        t.setDaemon(true);
        t.start();
    }

    /** The predefined exception named by an ocamlopt symbol caml_exn_NAME. */
    public static Object predef(String name) {
        for (int i = 0; i < PREDEF.length; i++) if (PREDEF[i].equals(name)) return globals.get(i);
        throw new OCamlFatalError("unknown predefined exception " + name);
    }

    /**
     * Runs a program: the units' initialisers in link order, on a thread with a large stack (deep
     * non-tail recursion uses the JVM stack), with OCaml's handling of uncaught exceptions.
     * Sys.argv.(0) is the system property ocamljc.argv0 when set (a launcher script's path).
     */
    public static void main(String executable, String[] args, Runnable program) {
        start(System.getProperty("ocamljc.argv0", executable), args);
        int[] status = {0};
        Thread t = new Thread(null, () -> {
            try {
                MasterLock.run(rt, () -> trampolined(() -> {
                    program.run();
                    return null;
                }));
            } catch (OCamlExit e) {
                status[0] = e.status;
            } catch (Throwable e) {
                Object v;
                try {
                    v = exn(e);
                } catch (Throwable fatal) {
                    fatal.printStackTrace();
                    status[0] = 2;
                    return;
                }
                try {
                    uncaught(v);
                } catch (OCamlExit exit) {
                    status[0] = exit.status; // e.g. an uncaught-exception handler calling exit
                    return;
                }
                status[0] = 2;
            }
        }, "main", stackSize());
        t.start();
        try {
            t.join();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        System.out.flush();
        System.exit(status[0]);
    }

    /**
     * Starts a compiled library (a Java facade's program): the runtime, then the
     * units' initialisers on a thread with a large stack; an exception they raise is thrown.
     * The program stays loaded for its functions (Callback.register) to be called.
     */
    public static void library(String name, Runnable program) {
        library(name, new String[0], program);
    }

    /** As {@link #library(String, Runnable)}, with Sys.argv's tail (Sys.argv.(0) is name). */
    public static void library(String name, String[] args, Runnable program) {
        start(name, args);
        Throwable[] failure = new Throwable[1];
        Thread t = new Thread(null, () -> {
            try {
                MasterLock.run(rt, () -> trampolined(() -> {
                    program.run();
                    return null;
                }));
            } catch (Throwable e) {
                failure[0] = e;
            }
        }, "ocaml-library-init", stackSize());
        t.start();
        try {
            t.join();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("interrupted while loading " + name);
        }
        if (failure[0] instanceof OCamlException e) {
            throw new org.ocaml4j.api.OCamlError(Printexc.format(e.value), e.value, e);
        }
        if (failure[0] != null) throw new IllegalStateException("loading OCaml library " + name + " failed", failure[0]);
    }

    /** caml_fatal_uncaught_exception: Printexc's handler if linked, else the runtime's message. */
    private static void uncaught(Object exn) {
        Object handler = rt.namedValues.get("Printexc.handle_uncaught_exception");
        if (handler != null) {
            try {
                raising(trampolined(() -> apply2(handler, exn, Values.FALSE)));
            } catch (OCamlException ignored) {
                // handle_uncaught_exception does not raise
            }
            rt.flushAll();
            return;
        }
        String trace = rt.backtraceActive && rt.backtraceState().pos > 0
                ? org.ocaml4j.core.prims.MiscPrims.formatCurrentBacktrace(rt) : "";
        String msg = Printexc.format(exn);
        Object atExit = rt.namedValues.get("Pervasives.do_at_exit");
        if (atExit != null) {
            try {
                raising(trampolined(() -> apply1(atExit, Values.UNIT)));
            } catch (OCamlExit | OCamlException ignored) {
                // ignore exceptions raised during at_exit processing
            }
        }
        rt.flushAll();
        rt.io.writeStderr("Fatal error: exception " + msg + "\n" + trace);
    }

    /**
     * The main thread's stack: 256 MB (a million frames of ordinary recursion), or
     * OCAMLJ_STACK_MB. Code that recurses until Stack_overflow touches all of it.
     */
    private static long stackSize() {
        String mb = System.getenv("OCAMLJ_STACK_MB");
        return (mb != null ? Long.parseLong(mb) : 256) << 20;
    }

    // ------------------------------------------------------------------ polling

    /**
     * A poll point (loop back edges, as ocamlopt's Ipoll and ocamlc's CHECK_SIGNALS): delivers
     * pending signals, runs due finalisers, and yields to other threads after a tick.
     */
    public static void poll() {
        if (org.ocaml4j.core.Poll.requested()) pollSlow();
    }

    private static void pollSlow() {
        org.ocaml4j.core.Poll.clear();
        rt.signals.deliver(rt);
        rt.finalisers.runDue();
        if (MasterLock.yieldRequested()) MasterLock.onTick(rt);
    }

    // ------------------------------------------------------------------ primitives

    /**
     * A typed binding's Java member (a jvm: primitive) as a handle on OCaml values, for compiled
     * call sites (JavaMember.ocamlHandle). Bound on first call, as the interpreter binds it: a
     * member whose class is missing fails when called, not when its unit is initialised. The
     * call site's target is then the member's handle, which the JIT inlines into the caller.
     */
    public static java.lang.invoke.MethodHandle javaMember(String name, int arity) {
        java.lang.invoke.MethodType type = java.lang.invoke.MethodType.genericMethodType(arity);
        java.lang.invoke.MutableCallSite site = new java.lang.invoke.MutableCallSite(type);
        LinkJavaMember link = new LinkJavaMember(site, name);
        try {
            java.lang.invoke.MethodHandle linker = java.lang.invoke.MethodHandles.lookup()
                    .findVirtual(LinkJavaMember.class, "link", java.lang.invoke.MethodType.methodType(Object.class, Object[].class))
                    .bindTo(link).asCollector(Object[].class, arity);
            site.setTarget(linker);
        } catch (ReflectiveOperationException e) {
            throw new OCamlFatalError("cannot link " + name, e);
        }
        return site.dynamicInvoker();
    }

    private static final class LinkJavaMember {
        private final java.lang.invoke.MutableCallSite site;
        private final String name;

        LinkJavaMember(java.lang.invoke.MutableCallSite site, String name) {
            this.site = site;
            this.name = name;
        }

        Object link(Object[] args) throws Throwable {
            java.lang.invoke.MethodHandle h = org.ocaml4j.core.JavaMember.ofPrimitiveName(name).ocamlHandle(rt);
            site.setTarget(h);
            return h.invokeWithArguments(args);
        }
    }

    /** Throws t, checked or not (the helpers that call a Java member's handle declare no exceptions). */
    @SuppressWarnings("unchecked")
    public static <T extends Throwable> RuntimeException sneaky(Throwable t) throws T {
        throw (T) t;
    }

    public static PrimitiveFn prim(String name) {
        PrimitiveFn f = rt.bindPrimitive(name);
        return f != null ? f : Primitives.missing(name);
    }

    // ------------------------------------------------------------------ exceptions

    /** An OCaml exception to throw, without a Java stack trace. */
    public static OCamlException raise(Object v) {
        return new OCamlException(v, true);
    }

    /** raise_notrace: no backtrace. */
    public static OCamlException raiseNotrace(Object v) {
        return new OCamlException(v, false);
    }

    /** A re-raise (Printexc.raise_with_backtrace, raise in a handler): continues the backtrace. */
    public static OCamlException reraise(Object v) {
        OCamlException e = new OCamlException(v, true);
        e.reraise = true;
        return e;
    }

    /** The index of a bounds-checked access (out of bounds if it does not fit an int). */
    public static int ai(long i) {
        if ((int) i != i) throw new ArrayIndexOutOfBoundsException();
        return (int) i;
    }

    /** Integer division and remainder checking for zero (Division_by_zero). */
    public static long div(long a, long b) {
        return a / b;
    }

    public static long mod(long a, long b) {
        return a % b;
    }

    /** The OCaml exception value of a Java throwable caught by a handler; rethrows exit and fatal errors. */
    public static Object exn(Throwable t) {
        Object v = exnValue(t);
        if (rt.backtraceActive) Backtraces.stash(rt, t, v);
        return v;
    }

    private static Object exnValue(Throwable t) {
        if (t instanceof TailCall tc) throw tc; // never an OCaml exception
        if (t instanceof OCamlException e) return e.value;
        if (t instanceof ArithmeticException) return globals.get(MlError.Kind.DIVISION_BY_ZERO.globalIndex);
        if (t instanceof ClassCastException || t instanceof NullPointerException) {
            throw new OCamlFatalError("compiled code: " + t, t);
        }
        RuntimeException r = rt.translate(t);
        if (r instanceof OCamlException e) return e.value;
        throw r;
    }

    public static RuntimeException unsupported(String what) {
        return new OCamlFatalError("ocamljc: not supported yet: " + what);
    }

    // ------------------------------------------------------------------ application

    /** Field n of a closure, from its function's position (Pfield on a closure value). */
    public static Object cloField(Object c, int n) {
        return ((Clo) c).env(n);
    }

    // ------------------------------------------------------------------ fields (Block's layout)
    //
    // Field k of a block made with its size known is declared in Block{k+1}: f0..f7
    // read it with a supertype check and a load. Otherwise they call typedFm0..7: a typed record's
    // field (TRec.slot, virtual), then Block.get for the other blocks (arrays, blocks made by size
    // at run time) and the closure's slot for a compiled closure, which inlined code can read as a
    // block. The typed test stays out of line: inline in f0..f7, which every tuple, list and
    // variant read inlines, it slowed unrelated code (AWFY CD by about 15% on GraalVM). Accesses
    // whose record type ocamljc knows test the record's exact class first (TRec.R<n>_<mask>.go<k>
    // and friends) and reach these only for other values.

    public static Object f0(Object x) {
        return x instanceof Block1 b ? b.f0 : typedFm0(x);
    }

    public static Object f1(Object x) {
        return x instanceof Block2 b ? b.f1 : typedFm1(x);
    }

    public static Object f2(Object x) {
        return x instanceof Block3 b ? b.f2 : typedFm2(x);
    }

    public static Object f3(Object x) {
        return x instanceof Block4 b ? b.f3 : typedFm3(x);
    }

    public static Object f4(Object x) {
        return x instanceof Block5 b ? b.f4 : typedFm4(x);
    }

    public static Object f5(Object x) {
        return x instanceof Block6 b ? b.f5 : typedFm5(x);
    }

    public static Object f6(Object x) {
        return x instanceof Block7 b ? b.f6 : typedFm6(x);
    }

    public static Object f7(Object x) {
        return x instanceof Block8 b ? b.f7 : typedFm7(x);
    }

    /** Field n (8 or more) of a block made with its size known, or of any block or closure. */
    public static Object fN(Object x, int n) {
        return x instanceof BlockN b ? b.rest[n - 8] : field(x, n);
    }

    /** Field i of any block (computed index: objects' instance variables), or of a closure. */
    public static Object field(Object x, int i) {
        if (x instanceof ArrayBlock a) return a.storage instanceof Object[] o ? o[i] : a.getAt(i);
        if (x instanceof Block b) return b.get(i);
        return cloField(x, i);
    }

    public static void set0(Object x, Object v) {
        if (x instanceof Block1 b) b.f0 = v;
        else ((Block) x).set(0, v);
    }

    public static void set1(Object x, Object v) {
        if (x instanceof Block2 b) b.f1 = v;
        else ((Block) x).set(1, v);
    }

    public static void set2(Object x, Object v) {
        if (x instanceof Block3 b) b.f2 = v;
        else ((Block) x).set(2, v);
    }

    public static void set3(Object x, Object v) {
        if (x instanceof Block4 b) b.f3 = v;
        else ((Block) x).set(3, v);
    }

    public static void set4(Object x, Object v) {
        if (x instanceof Block5 b) b.f4 = v;
        else ((Block) x).set(4, v);
    }

    public static void set5(Object x, Object v) {
        if (x instanceof Block6 b) b.f5 = v;
        else ((Block) x).set(5, v);
    }

    public static void set6(Object x, Object v) {
        if (x instanceof Block7 b) b.f6 = v;
        else ((Block) x).set(6, v);
    }

    public static void set7(Object x, Object v) {
        if (x instanceof Block8 b) b.f7 = v;
        else ((Block) x).set(7, v);
    }

    // A mutable field's reads and writes (Pfield/Psetfield of a field declared mutable): f0..f7
    // and set0..set7 with the typed record (TRec) tested out of line. fm0..fm7 are the same as
    // f0..f7; ocamljc emits them for mutable fields.

    public static Object fm0(Object x) {
        return x instanceof Block1 b ? b.f0 : typedFm0(x);
    }

    private static Object typedFm0(Object x) {
        if (x instanceof TRec.R2_1 b) return b.l0;
        return x instanceof TRec t ? t.slot(0) : field(x, 0);
    }

    public static void setm0(Object x, Object v) {
        if (x instanceof Block1 b) b.f0 = v;
        else typedSetm0(x, v);
    }

    private static void typedSetm0(Object x, Object v) {
        if (x instanceof TRec t) t.setSlot(0, v);
        else ((Block) x).set(0, v);
    }

    public static Object fm1(Object x) {
        return x instanceof Block2 b ? b.f1 : typedFm1(x);
    }

    private static Object typedFm1(Object x) {
        if (x instanceof TRec.R2_1 b) return b.v1();   // a list cell with an int in it
        return x instanceof TRec t ? t.slot(1) : field(x, 1);
    }

    public static void setm1(Object x, Object v) {
        if (x instanceof Block2 b) b.f1 = v;
        else typedSetm1(x, v);
    }

    private static void typedSetm1(Object x, Object v) {
        if (x instanceof TRec t) t.setSlot(1, v);
        else ((Block) x).set(1, v);
    }

    public static Object fm2(Object x) {
        return x instanceof Block3 b ? b.f2 : typedFm2(x);
    }

    private static Object typedFm2(Object x) {
        return x instanceof TRec t ? t.slot(2) : field(x, 2);
    }

    public static void setm2(Object x, Object v) {
        if (x instanceof Block3 b) b.f2 = v;
        else typedSetm2(x, v);
    }

    private static void typedSetm2(Object x, Object v) {
        if (x instanceof TRec t) t.setSlot(2, v);
        else ((Block) x).set(2, v);
    }

    public static Object fm3(Object x) {
        return x instanceof Block4 b ? b.f3 : typedFm3(x);
    }

    private static Object typedFm3(Object x) {
        return x instanceof TRec t ? t.slot(3) : field(x, 3);
    }

    public static void setm3(Object x, Object v) {
        if (x instanceof Block4 b) b.f3 = v;
        else typedSetm3(x, v);
    }

    private static void typedSetm3(Object x, Object v) {
        if (x instanceof TRec t) t.setSlot(3, v);
        else ((Block) x).set(3, v);
    }

    public static Object fm4(Object x) {
        return x instanceof Block5 b ? b.f4 : typedFm4(x);
    }

    private static Object typedFm4(Object x) {
        return x instanceof TRec t ? t.slot(4) : field(x, 4);
    }

    public static void setm4(Object x, Object v) {
        if (x instanceof Block5 b) b.f4 = v;
        else typedSetm4(x, v);
    }

    private static void typedSetm4(Object x, Object v) {
        if (x instanceof TRec t) t.setSlot(4, v);
        else ((Block) x).set(4, v);
    }

    public static Object fm5(Object x) {
        return x instanceof Block6 b ? b.f5 : typedFm5(x);
    }

    private static Object typedFm5(Object x) {
        return x instanceof TRec t ? t.slot(5) : field(x, 5);
    }

    public static void setm5(Object x, Object v) {
        if (x instanceof Block6 b) b.f5 = v;
        else typedSetm5(x, v);
    }

    private static void typedSetm5(Object x, Object v) {
        if (x instanceof TRec t) t.setSlot(5, v);
        else ((Block) x).set(5, v);
    }

    public static Object fm6(Object x) {
        return x instanceof Block7 b ? b.f6 : typedFm6(x);
    }

    private static Object typedFm6(Object x) {
        return x instanceof TRec t ? t.slot(6) : field(x, 6);
    }

    public static void setm6(Object x, Object v) {
        if (x instanceof Block7 b) b.f6 = v;
        else typedSetm6(x, v);
    }

    private static void typedSetm6(Object x, Object v) {
        if (x instanceof TRec t) t.setSlot(6, v);
        else ((Block) x).set(6, v);
    }

    public static Object fm7(Object x) {
        return x instanceof Block8 b ? b.f7 : typedFm7(x);
    }

    private static Object typedFm7(Object x) {
        return x instanceof TRec t ? t.slot(7) : field(x, 7);
    }

    public static void setm7(Object x, Object v) {
        if (x instanceof Block8 b) b.f7 = v;
        else typedSetm7(x, v);
    }

    private static void typedSetm7(Object x, Object v) {
        if (x instanceof TRec t) t.setSlot(7, v);
        else ((Block) x).set(7, v);
    }

    public static void setN(Object x, int n, Object v) {
        if (x instanceof BlockN b) b.rest[n - 8] = v;
        else ((Block) x).set(n, v);
    }

    /**
     * A store into a destination-passing-style result (OCaml 5's tail-recursion-modulo-cons:
     * List.map, filter, append...): field 1 of a list cell, whose head can be an unboxed int.
     */
    public static void setTail(Object x, Object v) {
        if (x instanceof Block2 b) b.f1 = v;
        else if (x instanceof TRec.R2_1 b) b.o1 = v;
        else setField(x, 1, v);
    }

    public static void setField(Object x, int i, Object v) {
        if (x instanceof ArrayBlock a) {
            if (a.storage instanceof Object[] o) o[i] = v;
            else a.setAt(i, v);
        }
        else ((Block) x).set(i, v);
    }

    // Fields known to hold an int (Pfield/Psetfield with Immediate): the boxed field of a block of
    // the prefix chain, or a typed record's field (TRec, through its uniform view), or a ref cell's.
    // The prefix chain is tested first and the typed record out of line: with the typed test first,
    // or inline, the reads of ordinary records' int fields made AWFY CD about 8% slower on GraalVM.

    public static long fi0(Object x) {
        return x instanceof Block1 b ? (Long) b.f0 : typedFi0(x);
    }

    private static long typedFi0(Object x) {
        return x instanceof TRec t ? (Long) t.slot(0) : getRefInt(x);
    }

    public static void seti0(Object x, long v) {
        if (x instanceof Block1 b) b.f0 = v;
        else typedSeti0(x, v);
    }

    private static void typedSeti0(Object x, long v) {
        if (x instanceof TRec t) t.setSlot(0, Long.valueOf(v));
        else setRefInt(x, v);
    }

    public static long fi1(Object x) {
        return x instanceof Block2 b ? (Long) b.f1 : typedFi1(x);
    }

    private static long typedFi1(Object x) {
        return x instanceof TRec t ? (Long) t.slot(1) : (Long) field(x, 1);
    }

    public static void seti1(Object x, long v) {
        if (x instanceof Block2 b) b.f1 = v;
        else typedSeti1(x, v);
    }

    private static void typedSeti1(Object x, long v) {
        if (x instanceof TRec t) t.setSlot(1, Long.valueOf(v));
        else ((Block) x).set(1, v);
    }

    public static long fi2(Object x) {
        return x instanceof Block3 b ? (Long) b.f2 : typedFi2(x);
    }

    private static long typedFi2(Object x) {
        return x instanceof TRec t ? (Long) t.slot(2) : (Long) field(x, 2);
    }

    public static void seti2(Object x, long v) {
        if (x instanceof Block3 b) b.f2 = v;
        else typedSeti2(x, v);
    }

    private static void typedSeti2(Object x, long v) {
        if (x instanceof TRec t) t.setSlot(2, Long.valueOf(v));
        else ((Block) x).set(2, v);
    }

    public static long fi3(Object x) {
        return x instanceof Block4 b ? (Long) b.f3 : typedFi3(x);
    }

    private static long typedFi3(Object x) {
        return x instanceof TRec t ? (Long) t.slot(3) : (Long) field(x, 3);
    }

    public static void seti3(Object x, long v) {
        if (x instanceof Block4 b) b.f3 = v;
        else typedSeti3(x, v);
    }

    private static void typedSeti3(Object x, long v) {
        if (x instanceof TRec t) t.setSlot(3, Long.valueOf(v));
        else ((Block) x).set(3, v);
    }

    public static long fi4(Object x) {
        return x instanceof Block5 b ? (Long) b.f4 : typedFi4(x);
    }

    private static long typedFi4(Object x) {
        return x instanceof TRec t ? (Long) t.slot(4) : (Long) field(x, 4);
    }

    public static void seti4(Object x, long v) {
        if (x instanceof Block5 b) b.f4 = v;
        else typedSeti4(x, v);
    }

    private static void typedSeti4(Object x, long v) {
        if (x instanceof TRec t) t.setSlot(4, Long.valueOf(v));
        else ((Block) x).set(4, v);
    }

    public static long fi5(Object x) {
        return x instanceof Block6 b ? (Long) b.f5 : typedFi5(x);
    }

    private static long typedFi5(Object x) {
        return x instanceof TRec t ? (Long) t.slot(5) : (Long) field(x, 5);
    }

    public static void seti5(Object x, long v) {
        if (x instanceof Block6 b) b.f5 = v;
        else typedSeti5(x, v);
    }

    private static void typedSeti5(Object x, long v) {
        if (x instanceof TRec t) t.setSlot(5, Long.valueOf(v));
        else ((Block) x).set(5, v);
    }

    public static long fi6(Object x) {
        return x instanceof Block7 b ? (Long) b.f6 : typedFi6(x);
    }

    private static long typedFi6(Object x) {
        return x instanceof TRec t ? (Long) t.slot(6) : (Long) field(x, 6);
    }

    public static void seti6(Object x, long v) {
        if (x instanceof Block7 b) b.f6 = v;
        else typedSeti6(x, v);
    }

    private static void typedSeti6(Object x, long v) {
        if (x instanceof TRec t) t.setSlot(6, Long.valueOf(v));
        else ((Block) x).set(6, v);
    }

    public static long fi7(Object x) {
        return x instanceof Block8 b ? (Long) b.f7 : typedFi7(x);
    }

    private static long typedFi7(Object x) {
        return x instanceof TRec t ? (Long) t.slot(7) : (Long) field(x, 7);
    }

    public static void seti7(Object x, long v) {
        if (x instanceof Block8 b) b.f7 = v;
        else typedSeti7(x, v);
    }

    private static void typedSeti7(Object x, long v) {
        if (x instanceof TRec t) t.setSlot(7, Long.valueOf(v));
        else ((Block) x).set(7, v);
    }

    /** Typed reads and writes of a cell whose allocation uses an integer shape. */
    public static long getRefInt(Object x) {
        return x instanceof LongRef r ? r.getLong() : (Long) f0(x);
    }

    public static void setRefInt(Object x, long v) {
        if (x instanceof LongRef r) r.setLong(v);
        else set0(x, v);
    }

    /** incr/decr of a ref (Poffsetref). */
    public static void offsetRef(Object x, long n) {
        if (x instanceof Block1 b) b.f0 = Long.valueOf(((((Long) b.f0).longValue() + n) << 1) >> 1);
        else if (x instanceof LongRef r) r.offset(n);
        else ((Block) x).set(0, Long.valueOf(((((Long) ((Block) x).get(0)).longValue() + n) << 1) >> 1));
    }

    // Arrays of non-floats known to be such (Paddrarray, Pintarray): usually ArrayBlocks; any
    // block when made otherwise (Obj, an unmarshalled array of up to 8 elements).

    /**
     * The block an array primitive works on. ocamljc passes a record's field to these as it is, so a
     * bare array (TRec) is accepted, although it only puts those in fields declared 'a array, which
     * are read by raw*.
     */
    private static Block block(Object a) {
        return (Block) ArrayBlock.boxed(a);
    }

    public static Object aget(Object a, int i) {
        if (a instanceof ArrayBlock b && b.storage instanceof Object[] o) return o[i];
        return block(a).get(i);
    }

    // Typed sites can still receive ordinary arrays through generic code or Marshal.
    public static Object makeFlags(Object length, Object init) {
        long n = (Long) length;
        if (n <= 0 || n > Integer.MAX_VALUE - 8 || !(init instanceof Long x) || (x & ~1L) != 0)
            return org.ocaml4j.core.prims.ArrayPrims.makeVect(length, init);
        boolean[] flags = new boolean[(int) n];
        if (x != 0) Arrays.fill(flags, true);
        return new ArrayBlock(0, flags);
    }

    // Array.make of a type with constants and blocks, as lists and options: most get blocks, and an
    // Object[] from the start keeps the code around them to one kind of storage. Short arrays keep
    // the long[]: filling an Object[] costs a GC barrier per element.
    public static Object makePointers(long n, Object init) {
        if (n > 0 && n < 16 && init instanceof Long x) {
            long[] a = new long[(int) n];
            if (x != 0) Arrays.fill(a, x);
            return new ArrayBlock(0, a);
        }
        return makeLongPointers(n, init);
    }

    // A polymorphic producer already has boxed elements. Small buffers can share
    // the initial box and use compressed references instead of a long per slot.
    // Keep large integer arrays unboxed and preserve flat floats and empty atoms.
    public static Object makeGeneric(long n, Object init) {
        if (n > 0 && n <= 32 && !(init instanceof Double)) {
            return new ArrayBlock(0, ArrayBlock.filled((int) n, init));
        }
        return org.ocaml4j.core.prims.ArrayPrims.makeVect(n, init);
    }

    // Arrays without their ArrayBlock, in typed records' fields and locals (see TRec): arrayGet,
    // arraySet and arrayLength take them first.

    /** Array.make for a typed record's field or a local: bare if its elements are references. */
    public static Object rawMake(long n, Object init) {
        if (n > 0 && n <= 32 && !(init instanceof Double)) return ArrayBlock.bare((int) n, init);
        return n > 32 && n <= Integer.MAX_VALUE - 8 && !(init instanceof Double) && !(init instanceof Long)
                ? ArrayBlock.bare((int) n, init) : makeGeneric(n, init);
    }

    /** Array.blit, if within bounds and between arrays of references; else false: nothing is done. */
    public static boolean rawBlit(Object a, long from, Object b, long to, long n) {
        Object[] s = references(a);
        Object[] d = references(b);
        if (s == null || d == null || n < 0 || from < 0 || from > s.length - n || to < 0 || to > d.length - n) return false;
        System.arraycopy(s, (int) from, d, (int) to, (int) n);
        return true;
    }

    private static Object[] references(Object a) {
        if (a instanceof Object[] o) return o;
        return a instanceof ArrayBlock b && b.storage instanceof Object[] o ? o : null;
    }

    private static Object makeLongPointers(long n, Object init) {
        if (n <= 0 || n > Integer.MAX_VALUE - 8 || !(init instanceof Long))
            return org.ocaml4j.core.prims.ArrayPrims.makeVect(n, init);
        return new ArrayBlock(0, ArrayBlock.filled((int) n, init));
    }

    public static long getFlag(Object a, int i) {
        if (a instanceof ArrayBlock b && b.storage instanceof boolean[] flags) return flags[i] ? 1L : 0L;
        return ageti(a, i);
    }

    public static void setFlag(Object a, int i, long v) {
        if (a instanceof ArrayBlock b && b.storage instanceof boolean[] flags && (v & ~1L) == 0)
            flags[i] = v != 0;
        else aseti(a, i, v);
    }

    /** An element of an array known to hold ints (Pintarray): straight from its long[]. */
    public static long ageti(Object a, int i) {
        if (a instanceof ArrayBlock b) {
            if (b.storage instanceof long[] l) return l[i];
            if (b.storage instanceof boolean[] flags) return flags[i] ? 1L : 0L;
        }
        return (Long) block(a).get(i);
    }

    public static void aseti(Object a, int i, long v) {
        if (a instanceof ArrayBlock b && b.storage instanceof long[] l) l[i] = v;
        else if (a instanceof ArrayBlock b && b.storage instanceof boolean[] flags && (v & ~1L) == 0)
            flags[i] = v != 0;
        else block(a).set(i, v);
    }

    public static void aset(Object a, int i, Object v) {
        if (a instanceof ArrayBlock b && b.storage instanceof Object[] o) o[i] = v;
        else block(a).set(i, v);
    }

    public static long alen(Object a) {
        return a instanceof Block b ? b.size() : block(a).size();
    }

    /** A block of known size > 8 (Pmakeblock): see BlockN. */
    public static Block blockN(int tag, Object... f) {
        return Block.of(tag, f);
    }

    public static Clo offset(Object c, int delta) {
        Clo k = (Clo) c;
        if (delta == 0) return k;
        // a set of closures (typed closures have one function): a call between its functions
        // passes the callee's view, so each is made once
        int b = k.base + delta;
        Clo[] vs = k.views;
        if (vs == null) {
            vs = new Clo[k.w.length];
            vs[k.base] = k;
            k.views = vs;
        }
        Clo v = vs[b];
        if (v == null) {
            v = new Clo(k.w, b);
            v.views = vs;
            vs[b] = v;
        }
        return v;
    }

    // ------------------------------------------------------------------ tail calls

    /** Tail calls between two thrown ones (TailCall); the stack holds at most this many. */
    static final int TAIL_LIMIT = 1000;

    private static int tailCount; // racy across threads: it only decides when to throw

    /** At a tail call: whether to throw it (TailCall) instead of making it. */
    public static boolean tailDue() {
        if (++tailCount < TAIL_LIMIT) return false;
        tailCount = 0;
        return true;
    }

    /**
     * A send's method lookup (caml_get_public_method) with the call site's cache, as ocamlopt's
     * caml_send: the position of the method found last, used when the object's method table has
     * the same tag there (objects of one class share a table; subclasses keep the positions of
     * the methods they inherit). The cache is an int, so racing threads cannot tear it.
     */
    public static Object method(Object obj, long tag, int[] cache) {
        Object mt = ((Block) obj).get(0);
        Object[] m = mt instanceof ArrayBlock a ? a.objects() : ((Block) mt).toArray(); // made by Array.make
        int p = cache[0];
        if (p > 0 && p < m.length && m[p] instanceof Long t && t.longValue() == tag) return m[p - 1];
        int li = 3;
        int hi = (int) (2 * (Long) m[0] + 1);
        while (li < hi) {
            int mi = ((li + hi) >> 1) | 1;
            if (tag < (Long) m[mi]) hi = mi - 2;
            else li = mi;
        }
        if ((Long) m[li] != tag) return Values.UNIT; // as C: not found
        cache[0] = li;
        return m[li - 1];
    }

    // ------------------------------------------------------------------ unboxed results
    //
    // A function with an int result has a variant returning long (ocamljc's f$u). It cannot
    // return the exception it raises: it stores it here and returns RAISED, which no OCaml int
    // is (ints have 63 bits); the caller takes it back and passes it on.

    /** The long an int-returning function returns when it raised (see takeRaised). */
    public static final long RAISED = Long.MIN_VALUE;

    private static final ThreadLocal<OCamlException> PENDING = new ThreadLocal<>();

    /** Raises from a long-returning method: e is an OCamlException. */
    public static long raiseLong(Object e) {
        PENDING.set((OCamlException) e);
        return RAISED;
    }

    /** After a long result equal to RAISED: the exception raised, or null (a plain value). */
    public static Object takeRaised() {
        OCamlException e = PENDING.get();
        if (e != null) PENDING.remove();
        return e;
    }

    /** An Object result (a value or a returned exception) as a long-returning method's result. */
    public static long retLong(Object r) {
        if (r instanceof OCamlException) return raiseLong(r);
        return ((Long) r).longValue();
    }

    /**
     * The double a float-returning method (ocamljc's f$u) returns when it raised: a quiet NaN with
     * an unusual payload. A computed NaN with the same bits only costs a takeRaised() that finds
     * nothing pending.
     */
    public static final long RAISED_D = 0x7ffc0ca1dead0001L;

    public static boolean raisedD(double r) {
        return Double.doubleToRawLongBits(r) == RAISED_D;
    }

    public static double raiseDbl(Object e) {
        PENDING.set((OCamlException) e);
        return Double.longBitsToDouble(RAISED_D);
    }

    public static double retDbl(Object r) {
        if (r instanceof OCamlException) return raiseDbl(r);
        return ((Double) r).doubleValue();
    }

    public static Object boxDbl(double r) {
        if (raisedD(r)) {
            Object e = takeRaised();
            if (e != null) return e;
        }
        return Double.valueOf(r);
    }

    /** A long-returning method's result as an Object: the value boxed, or the exception. */
    public static Object boxLong(long r) {
        if (r == RAISED) {
            Object e = takeRaised();
            if (e != null) return e;
        }
        return Long.valueOf(r);
    }

    /**
     * Where Java gets the result of OCaml code: compiled code returns the exceptions it raises
     * (ocamljc's nontail_call), which Java callers get thrown.
     */
    public static Object raising(Object result) {
        if (result instanceof OCamlException e) throw e;
        return result;
    }

    /** At a non-tail call site that caught t: makes the deferred tail calls. */
    public static Object trampoline(TailCall t) {
        while (true) {
            try {
                return t.call.get();
            } catch (TailCall next) {
                t = next;
            }
        }
    }

    /** Runs OCaml code from Java, completing the tail calls it defers. */
    public static Object trampolined(java.util.function.Supplier<Object> code) {
        try {
            return code.get();
        } catch (TailCall t) {
            return trampoline(t);
        }
    }

    public static Object apply1(Object f, Object a) {
        Clo c = (Clo) f;
        if (c.code.arity == 1) return c.code.call1(a, c);
        return applyN(f, new Object[] {a});
    }

    public static Object apply2(Object f, Object a, Object b) {
        Clo c = (Clo) f;
        if (c.code.arity == 2) return c.code.call2(a, b, c);
        return applyN(f, new Object[] {a, b});
    }

    public static Object apply3(Object f, Object a, Object b, Object d) {
        Clo c = (Clo) f;
        if (c.code.arity == 3) return c.code.call3(a, b, d, c);
        return applyN(f, new Object[] {a, b, d});
    }

    public static Object apply4(Object f, Object a, Object b, Object d, Object e) {
        Clo c = (Clo) f;
        if (c.code.arity == 4) return c.code.call4(a, b, d, e, c);
        return applyN(f, new Object[] {a, b, d, e});
    }

    public static Object applyN(Object f, Object[] args) {
        while (true) {
            Clo c = (Clo) f;
            int ar = c.code.arity;
            if (args.length == ar) return c.code.callN(args, c);
            if (args.length < ar) {
                Object[] w = new Object[2 + args.length];
                Pap p = c.code.partial(args.length);
                w[0] = p != null ? p : Pap.of(ar - args.length);
                w[1] = f;
                System.arraycopy(args, 0, w, 2, args.length);
                return new Clo(w, 0);
            }
            Object[] first = Arrays.copyOf(args, ar);
            f = trampolined(() -> c.code.callN(first, c)); // not a tail call
            if (f instanceof OCamlException) return f; // raised: passed on (nontail_call)
            args = Arrays.copyOfRange(args, ar, args.length);
        }
    }

    // ------------------------------------------------------------------ values

    public static MlString str(String latin1) {
        return new MlString(latin1.getBytes(StandardCharsets.ISO_8859_1));
    }

    /** A long string constant, from pieces (class-file string constants are limited to 64 KB). */
    public static MlString strs(String... parts) {
        return str(String.join("", parts));
    }

    /** String equality with a Latin-1 literal (Ustringswitch). */
    public static boolean strEq(Object s, String lit) {
        byte[] b = ((MlString) s).bytes;
        if (b.length != lit.length()) return false;
        for (int i = 0; i < b.length; i++) if ((b[i] & 0xFF) != lit.charAt(i)) return false;
        return true;
    }

    public static void ignore(Object v) {}

    public static void ignore(long v) {}

    public static void ignore(double v) {}

    public static void ignore(boolean v) {}

    /** OCaml's compare on floats: nan equal to itself and below everything else. */
    public static long compareFloats(double a, double b) {
        if (a < b) return -1;
        if (a > b) return 1;
        if (a == b) return 0;
        boolean na = Double.isNaN(a), nb = Double.isNaN(b);
        return na == nb ? 0 : na ? -1 : 1;
    }

    /** A value as a condition: false only for the int 0 (as native code tests the word). */
    /** The x of an option as a record's field holds it (TRec.opts), not None. */
    public static Object some(Object o) {
        return o.getClass() == Block1.class ? ((Block1) o).f0 : o;
    }

    // Equality functions passed as arguments, ( == ) and Int.equal and their like, are recognised at
    // the call (Code.equality) and done there.

    public static boolean isEquality(Object f) {
        return f instanceof Clo c && c.code.equality != 0;
    }

    /** The result of an equality function (isEquality). */
    public static boolean equality(Object f, Object a, Object b) {
        if (((Clo) f).code.equality == Code.INT_EQUALITY) return ((Long) a).longValue() == ((Long) b).longValue();
        return eq(a, b);
    }

    public static boolean truthy(Object v) {
        return !(v instanceof Long l) || l.longValue() != 0L;
    }

    private static final java.lang.invoke.VarHandle LE16 =
            java.lang.invoke.MethodHandles.byteArrayViewVarHandle(short[].class, java.nio.ByteOrder.LITTLE_ENDIAN);
    private static final java.lang.invoke.VarHandle LE32 =
            java.lang.invoke.MethodHandles.byteArrayViewVarHandle(int[].class, java.nio.ByteOrder.LITTLE_ENDIAN);
    private static final java.lang.invoke.VarHandle LE64 =
            java.lang.invoke.MethodHandles.byteArrayViewVarHandle(long[].class, java.nio.ByteOrder.LITTLE_ENDIAN);

    public static long load16(byte[] b, int i) {
        return ((short) LE16.get(b, i)) & 0xFFFFL;
    }

    public static int load32(byte[] b, int i) {
        return (int) LE32.get(b, i);
    }

    public static long load64(byte[] b, int i) {
        return (long) LE64.get(b, i);
    }

    public static void store16(byte[] b, int i, long v) {
        LE16.set(b, i, (short) v);
    }

    public static void store32(byte[] b, int i, int v) {
        LE32.set(b, i, v);
    }

    public static void store64(byte[] b, int i, long v) {
        LE64.set(b, i, v);
    }

    public static boolean isout(long limit, long x) {
        return Long.compareUnsigned(limit, x) < 0;
    }

    /** lsr on a 63-bit int: the bits as an unsigned 63-bit number, shifted, wrapped back. */
    public static long lsr(long a, long n) {
        return (((a & Long.MAX_VALUE) >>> n) << 1) >> 1;
    }

    /** The parts of a large literal (built by methods of 256 elements each), concatenated. */
    public static Object[] catObj(Object[]... parts) {
        int n = 0;
        for (Object[] p : parts) n += p.length;
        Object[] r = new Object[n];
        int i = 0;
        for (Object[] p : parts) {
            System.arraycopy(p, 0, r, i, p.length);
            i += p.length;
        }
        return r;
    }

    public static long[] catLong(long[]... parts) {
        int n = 0;
        for (long[] p : parts) n += p.length;
        long[] r = new long[n];
        int i = 0;
        for (long[] p : parts) {
            System.arraycopy(p, 0, r, i, p.length);
            i += p.length;
        }
        return r;
    }

    public static double[] catDbl(double[]... parts) {
        int n = 0;
        for (double[] p : parts) n += p.length;
        double[] r = new double[n];
        int i = 0;
        for (double[] p : parts) {
            System.arraycopy(p, 0, r, i, p.length);
            i += p.length;
        }
        return r;
    }

    public static Object makeArray(Object[] elems) {
        if (elems.length > 0 && elems[0] instanceof Double) {
            double[] d = new double[elems.length];
            for (int i = 0; i < d.length; i++) d[i] = (Double) elems[i];
            return new FloatBlock(d);
        }
        return ArrayBlock.of(0, elems);
    }

    // Fields of a float record (Pfloatfield/Psetfloatfield): an FRec's double field, made by
    // ocamljc, or the array of any other FloatBlock (a constant record, an unmarshalled one, one
    // made by the interpreter).

    // Float array elements (Parrayref/Parrayset Pfloatarray). A float record made by ocamljc
    // (FRec1..8) is a FloatBlock without an array: (Obj.magic r : float array).(i) reads its fields.

    public static double faget(FloatBlock b, int i) {
        double[] v = b.values;
        return v != null ? v[i] : b.get(i);
    }

    public static void faset(FloatBlock b, int i, double x) {
        double[] v = b.values;
        if (v != null) v[i] = x;
        else b.set(i, x);
    }

    public static double ff0(Object x) {
        return x instanceof FRec1 r ? r.d0 : ((FloatBlock) x).values[0];
    }

    public static void setff0(Object x, double v) {
        if (x instanceof FRec1 r) r.d0 = v;
        else ((FloatBlock) x).values[0] = v;
    }

    public static double ff1(Object x) {
        return x instanceof FRec2 r ? r.d1 : ((FloatBlock) x).values[1];
    }

    public static void setff1(Object x, double v) {
        if (x instanceof FRec2 r) r.d1 = v;
        else ((FloatBlock) x).values[1] = v;
    }

    public static double ff2(Object x) {
        return x instanceof FRec3 r ? r.d2 : ((FloatBlock) x).values[2];
    }

    public static void setff2(Object x, double v) {
        if (x instanceof FRec3 r) r.d2 = v;
        else ((FloatBlock) x).values[2] = v;
    }

    public static double ff3(Object x) {
        return x instanceof FRec4 r ? r.d3 : ((FloatBlock) x).values[3];
    }

    public static void setff3(Object x, double v) {
        if (x instanceof FRec4 r) r.d3 = v;
        else ((FloatBlock) x).values[3] = v;
    }

    public static double ff4(Object x) {
        return x instanceof FRec5 r ? r.d4 : ((FloatBlock) x).values[4];
    }

    public static void setff4(Object x, double v) {
        if (x instanceof FRec5 r) r.d4 = v;
        else ((FloatBlock) x).values[4] = v;
    }

    public static double ff5(Object x) {
        return x instanceof FRec6 r ? r.d5 : ((FloatBlock) x).values[5];
    }

    public static void setff5(Object x, double v) {
        if (x instanceof FRec6 r) r.d5 = v;
        else ((FloatBlock) x).values[5] = v;
    }

    public static double ff6(Object x) {
        return x instanceof FRec7 r ? r.d6 : ((FloatBlock) x).values[6];
    }

    public static void setff6(Object x, double v) {
        if (x instanceof FRec7 r) r.d6 = v;
        else ((FloatBlock) x).values[6] = v;
    }

    public static double ff7(Object x) {
        return x instanceof FRec8 r ? r.d7 : ((FloatBlock) x).values[7];
    }

    public static void setff7(Object x, double v) {
        if (x instanceof FRec8 r) r.d7 = v;
        else ((FloatBlock) x).values[7] = v;
    }

    // Polymorphic arrays (Pgenarray: the stdlib's Array functions, and the bare arrays of typed
    // records and buffers): an ArrayBlock's storages first, then a bare array, without going
    // through Block. (The bare array first cost sorting 3% on C2: its arrays are long[].)

    public static long arrayLength(Object a) {
        if (a instanceof ArrayBlock b) return b.size();
        if (a instanceof Object[] o) return o.length;
        if (a instanceof Block b) return b.size();
        if (a instanceof FloatBlock f) return f.size();
        return org.ocaml4j.core.Values.sizeOf(a); // Obj.size of any value
    }

    public static Object arrayGet(Object a, long i) {
        if (a instanceof ArrayBlock b) {
            Object s = b.storage;
            return s instanceof Object[] o ? o[(int) i] : b.getAt((int) i);
        }
        if (a instanceof Object[] o) return o[(int) i];
        if (a instanceof Block b) return b.get((int) i);
        if (a instanceof FloatBlock f) return f.values != null ? f.values[(int) i] : f.get((int) i);
        return org.ocaml4j.core.Values.field(a, (int) i); // Obj.field of any value
    }

    public static void arraySet(Object a, long i, Object v) {
        if (a instanceof ArrayBlock b) {
            Object s = b.storage;
            if (s instanceof Object[] o) o[(int) i] = v;
            else b.setAt((int) i, v);
        } else if (a instanceof Object[] o) o[(int) i] = v;
        else if (a instanceof Block b) b.set((int) i, v);
        else if (a instanceof FloatBlock f) f.set((int) i, (Double) v);
        else org.ocaml4j.core.Values.setField(a, (int) i, v);
    }

    public static Object dupArray(Object a) {
        if (a instanceof FloatBlock f) return f.copy();
        Block b = (Block) a;
        return b.copy();
    }

    public static Object dupRecord(Object a) {
        return dupArray(a);
    }

    /** Volatile access to an atomic's field: the writes below happen-before atomicLoad's reads. */
    private static final java.lang.invoke.VarHandle FIELD;

    static {
        try {
            FIELD = java.lang.invoke.MethodHandles.lookup().findVarHandle(Block1.class, "f0", Object.class);
        } catch (ReflectiveOperationException e) {
            throw new ExceptionInInitializerError(e);
        }
    }

    /**
     * The standard library location a program was linked with (%standard_library_default, read
     * as ocamlopt's caml_standard_library_nat): ocamljc puts its own in Main. Otherwise, and for
     * the interpreter's programs without an OSLD section, -Docamlj.standardLibraryDefault or
     * OCaml's default prefix.
     */
    private static volatile String standardLibraryDefault;

    public static void setStandardLibraryDefault(String dir) {
        standardLibraryDefault = dir;
    }

    public static String standardLibraryDefault() {
        String d = standardLibraryDefault;
        return d != null ? d : System.getProperty("ocamlj.standardLibraryDefault", "/usr/local/lib/ocaml");
    }

    /** caml_standard_library_nat, the symbol compiled code reads %standard_library_default from. */
    public static Object standardLibraryNat() {
        return org.ocaml4j.core.MlString.of(standardLibraryDefault());
    }

    // Atomics: Atomic.t is a block of one field; OCaml 5.4+ also has atomic record fields, reached
    // as (block, field index). Both engines use these (the interpreter's caml_atomic_* primitives).

    /** Atomic.get: a volatile read (a plain one can be hoisted out of a loop that waits). */
    public static Object atomicLoad(Object r, long field) {
        if (field == 0 && r instanceof Block1 b) return FIELD.getVolatile(b);
        synchronized (r) { // other blocks: their monitor orders the accesses
            return ((Block) r).get((int) field);
        }
    }

    private static void atomicStore(Block b, int field, Object v) {
        if (field == 0 && b instanceof Block1 b1) FIELD.setVolatile(b1, v);
        else b.set(field, v); // under b's monitor
    }

    public static Object atomicExchange(Object r, long field, Object v) {
        Block b = (Block) r;
        synchronized (b) {
            Object old = b.get((int) field);
            atomicStore(b, (int) field, v);
            return old;
        }
    }

    public static boolean atomicCas(Object r, long field, Object seen, Object v) {
        Block b = (Block) r;
        synchronized (b) {
            Object cur = b.get((int) field);
            boolean same = cur == seen || (cur instanceof Long x && seen instanceof Long y && x.longValue() == y.longValue());
            if (same) atomicStore(b, (int) field, v);
            return same;
        }
    }

    public static long atomicFetchAdd(Object r, long field, long n) {
        Block b = (Block) r;
        synchronized (b) {
            long old = (Long) b.get((int) field);
            atomicStore(b, (int) field, Long.valueOf(((old + n) << 1) >> 1));
            return old;
        }
    }

    /**
     * Physical equality (==): ints and floats compare by value, since compiled code boxes them
     * where ocamlopt would keep one box (a float held unboxed is boxed at each use).
     */
    public static boolean eq(Object a, Object b) {
        if (a == b) return true;
        if (a instanceof Long x) return b instanceof Long y && x.longValue() == y.longValue();
        return a instanceof Double x && b instanceof Double y
                && Double.doubleToRawLongBits(x) == Double.doubleToRawLongBits(y);
    }
}
