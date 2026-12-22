package org.ocaml4j.launcher;

import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.ConcurrentHashMap;

import org.graalvm.polyglot.Context;
import org.graalvm.polyglot.Source;
import org.graalvm.polyglot.io.ByteSequence;
import org.ocaml4j.core.Block;
import org.ocaml4j.core.FloatBlock;
import org.ocaml4j.core.JavaRef;
import org.ocaml4j.core.MlString;
import org.ocaml4j.core.OCamlException;
import org.ocaml4j.core.OCamlRuntime;
import org.ocaml4j.core.Printexc;
import org.ocaml4j.core.Values;

/**
 * OCaml used from Java: a program packaged as a class-path resource, whose top-level
 * code registers functions with Callback.register, loaded once and kept running so that Java code
 * can call those functions from any thread. Generated Java facades (ocamlj lib with [java]) call
 * this class; it can also be used directly.
 *
 * <p>Each library is its own program with its own runtime and Stdlib: two libraries in one JVM do not share OCaml values.
 *
 * <p>Threads: calls may come from any Java thread, and are serialised by a per-library lock,
 * which plays the role of OCaml's master lock (OCaml code in one domain does not expect two
 * threads to run it at once: Str, for example, keeps its last match in domain-local state). A
 * library whose code is safe for parallel calls can turn the lock off with
 * {@link #setConcurrent}. The lock is reentrant, so OCaml calling Java calling back into OCaml on
 * the same thread does not deadlock.
 *
 * <p>Conversions: Java Long/Integer/Short/Byte to OCaml int, Double/Float to float, String to
 * string, Boolean to bool, null to unit, anything else to a Jvm.obj; results the other way round
 * (an OCaml int is returned as a Long, a float as a Double, a string as a String, a Jvm.obj as the
 * Java object, unit as null; other OCaml values are returned as opaque objects that can be passed
 * back).
 */
public final class OCamlLibrary {
    private static final ConcurrentHashMap<String, OCamlLibrary> LOADED = new ConcurrentHashMap<>();

    private final OCamlRuntime rt;
    private final java.util.concurrent.locks.ReentrantLock lock = new java.util.concurrent.locks.ReentrantLock();
    private volatile boolean concurrent;
    @SuppressWarnings("unused") // kept open for the program's lifetime
    private final Context context;

    private OCamlLibrary(OCamlRuntime rt, Context context) {
        this.rt = rt;
        this.context = context;
    }

    /** Loads (once per JVM) the program stored as a class-path resource, running its top-level code. */
    public static OCamlLibrary load(String resource) {
        return LOADED.computeIfAbsent(resource, OCamlLibrary::start);
    }

    private static OCamlLibrary start(String resource) {
        byte[] program;
        try (InputStream in = OCamlLibrary.class.getClassLoader().getResourceAsStream(resource)) {
            if (in == null) throw new IllegalStateException("OCaml library resource not found: " + resource);
            program = in.readAllBytes();
        } catch (java.io.IOException e) {
            throw new IllegalStateException("cannot read " + resource, e);
        }
        return start(program, resource, new String[0]);
    }

    /**
     * Starts a new, separate instance of the program in file (not shared with other loads), with
     * the given Sys.argv tail: for example several isolated workers running the same program.
     */
    public static OCamlLibrary instance(String file, String... argv) {
        try {
            return start(java.nio.file.Files.readAllBytes(java.nio.file.Path.of(file)), file, argv);
        } catch (java.io.IOException e) {
            throw new IllegalStateException("cannot read " + file, e);
        }
    }

    private static OCamlLibrary start(byte[] program, String resource, String[] argv) {
        OCamlLibrary[] result = new OCamlLibrary[1];
        Throwable[] failure = new Throwable[1];
        // the top level runs on a thread with a large stack, like ocamlj programs
        Thread t = new Thread(null, () -> {
            Context c = null;
            try {
                c = Context.newBuilder("ocaml").allowAllAccess(true).arguments("ocaml", argv)
                        .option("ocaml.Library", "true")
                        .option("ocaml.MaxCallDepth", Long.toString(Main.maxCallDepth())).options(Main.engineDefaults()).build();
                Source s = Source.newBuilder("ocaml", ByteSequence.create(program), resource)
                        .mimeType("application/x-ocaml-bytecode").buildLiteral();
                c.eval(s);
                result[0] = new OCamlLibrary(OCamlRuntime.CREATED.get(), c);
            } catch (Throwable e) {
                failure[0] = e;
                if (c != null) {
                    try {
                        c.close();
                    } catch (Throwable closeError) {
                        e.addSuppressed(closeError);
                    }
                }
            } finally {
                OCamlRuntime.CREATED.remove();
            }
        }, "ocaml-library-init", Main.stackSize());
        t.start();
        try {
            t.join();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("interrupted while loading " + resource);
        }
        if (failure[0] != null) throw new IllegalStateException("loading OCaml library " + resource + " failed", failure[0]);
        return result[0];
    }

    /** Lets calls run in parallel instead of one at a time (for libraries known to be thread-safe). */
    public OCamlLibrary setConcurrent(boolean concurrent) {
        this.concurrent = concurrent;
        return this;
    }

    /** Calls a function registered with Callback.register under name. */
    public Object call(String name, Object... args) {
        Object f = rt.namedValues.get(name);
        if (f == null) throw new IllegalArgumentException("no OCaml function registered as " + name);
        Object[] a = new Object[args.length == 0 ? 1 : args.length];
        if (args.length == 0) a[0] = Values.UNIT;
        for (int i = 0; i < args.length; i++) a[i] = toOCaml(args[i]);
        boolean locked = !concurrent;
        if (locked) lock.lock();
        try {
            return toJava(rt.callback(f, a));
        } catch (OCamlException e) {
            throw new RuntimeException("OCaml exception: " + Printexc.format(e.value), e);
        } finally {
            if (locked) lock.unlock();
        }
    }

    /**
     * Calls a function registered with Callback.register under name, with OCaml values as
     * arguments and result, unconverted (for generated facades, which convert by type).
     */
    public Object callRaw(String name, Object... args) {
        Object f = rt.namedValues.get(name);
        if (f == null) throw new IllegalArgumentException("no OCaml function registered as " + name);
        return applyRaw(f, args);
    }

    /** Applies an OCaml closure to OCaml values (all at once, as for a curried application). */
    public Object applyRaw(Object closure, Object... args) {
        Object[] a = args.length == 0 ? new Object[] {Values.UNIT} : args;
        boolean locked = !concurrent;
        if (locked) lock.lock();
        try {
            return rt.callback(closure, a);
        } catch (OCamlException e) {
            throw new OCamlError(Printexc.format(e.value), e.value, e);
        } finally {
            if (locked) lock.unlock();
        }
    }

    /**
     * An OCaml closure of the given arity that calls a Java function on its (OCaml) arguments:
     * made by the facade program's registered "ocamlj.closure" helper.
     */
    public Object closure(java.util.function.Function<Object[], Object> fn, int arity) {
        return callRaw("ocamlj.closure", new JavaRef(fn), (long) arity);
    }

    /** An OCaml exception that reached Java through a typed facade (the interpreter's: an org.ocaml4j.api.OCamlError). */
    public static final class OCamlError extends org.ocaml4j.api.OCamlError {
        OCamlError(String message, Object value, Throwable cause) {
            super(message, value, cause);
        }
    }

    /** {@link #call} on an executor thread (one call at a time per instance unless concurrent). */
    public java.util.concurrent.CompletableFuture<Object> callAsync(java.util.concurrent.Executor executor,
                                                                   String name, Object... args) {
        return java.util.concurrent.CompletableFuture.supplyAsync(() -> call(name, args), executor);
    }

    static Object toOCaml(Object v) {
        if (v == null) return Values.UNIT;
        if (v instanceof Long || v instanceof Integer || v instanceof Short || v instanceof Byte) {
            return ((Number) v).longValue();
        }
        if (v instanceof Double || v instanceof Float) return ((Number) v).doubleValue();
        if (v instanceof String s) return new MlString(s.getBytes(StandardCharsets.UTF_8));
        if (v instanceof Boolean b) return Values.bool(b);
        if (v instanceof Opaque o) return o.value;
        return new JavaRef(v);
    }

    static Object toJava(Object v) {
        if (v instanceof Long || v instanceof Double) return v;
        if (v instanceof MlString s) return new String(s.bytes, StandardCharsets.UTF_8);
        if (v instanceof JavaRef r) return r.target;
        return new Opaque(v);
    }

    /** An OCaml value with no Java counterpart; it can be passed back to OCaml functions. */
    public static final class Opaque {
        final Object value;

        Opaque(Object value) {
            this.value = value;
        }

        /** Whether the value is OCaml's unit (or another constant constructor with this number). */
        public boolean isConstant(long n) {
            return value instanceof Long l && l == n;
        }

        @Override
        public String toString() {
            return value instanceof Block b ? "<OCaml block, tag " + b.tag + ">"
                    : value instanceof FloatBlock ? "<OCaml float array>" : "<OCaml value>";
        }
    }
}
