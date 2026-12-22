package org.ocaml4j.core.prims;

import java.util.concurrent.atomic.AtomicLong;

import org.ocaml4j.core.Custom;
import org.ocaml4j.core.MasterLock;
import org.ocaml4j.core.MlString;
import org.ocaml4j.core.OCamlException;
import org.ocaml4j.core.OCamlExit;
import org.ocaml4j.core.OCamlRuntime;
import org.ocaml4j.core.Primitive;
import org.ocaml4j.core.Printexc;
import org.ocaml4j.core.Values;

/**
 * The threads library (otherlibs/systhreads). OCaml threads are Java platform threads; as in
 * OCaml 5, the threads of a domain take turns under the domain's master lock
 * ({@link MasterLock}; -Docamlj.masterLock=false lets them run in parallel).
 */
public final class ThreadPrims {
    private ThreadPrims() {}

    /** Stack size of threads created by Thread.create. */
    static final long STACK_SIZE = Long.getLong("ocamlj.threadStackSize", 256L << 20);

    private static final AtomicLong NEXT_ID = new AtomicLong(1);
    private static final ThreadLocal<Handle> SELF = new ThreadLocal<>();

    /** Thread.t */
    static final class Handle extends Custom {
        final long id;
        volatile Thread thread;

        Handle(long id, Thread thread) {
            this.id = id;
            this.thread = thread;
        }

        @Override
        public String identifier() {
            return "_thread";
        }

        @Override
        public int compareTo(Custom other, boolean total) {
            return Long.compare(id, ((Handle) other).id);
        }

        @Override
        public long hash() {
            return id;
        }
    }

    static Handle self() {
        Handle h = SELF.get();
        if (h == null) {
            h = new Handle(NEXT_ID.getAndIncrement(), Thread.currentThread());
            SELF.set(h);
        }
        return h;
    }

    @Primitive("caml_thread_initialize")
    public static Object initialize(Object unit) {
        if (SELF.get() == null) SELF.set(new Handle(0, Thread.currentThread()));
        return Values.UNIT;
    }

    @Primitive("caml_thread_cleanup")
    public static Object cleanup(Object unit) {
        return Values.UNIT;
    }

    @Primitive("caml_thread_new")
    public static Object create(OCamlRuntime rt, Object closure) {
        Handle h = new Handle(NEXT_ID.getAndIncrement(), null);
        MasterLock lock = MiscPrims.domain(rt).lock;
        Thread t = new Thread(null, MiscPrims.inCurrentDomain(rt, () -> {
            SELF.set(h);
            lock.enter();
            try {
                rt.caller().prepareThread(STACK_SIZE);
                rt.callback(closure, Values.UNIT);
            } catch (OCamlExit e) {
                rt.flushAll();
                Runtime.getRuntime().halt(e.status);
            } catch (OCamlException e) {
                rt.io.writeStderr("Thread " + h.id + " killed on uncaught exception "
                        + Printexc.format(e.value) + "\n");
            } finally {
                lock.exit();
            }
        }), "ocaml-thread-" + h.id, STACK_SIZE);
        t.setDaemon(true);
        h.thread = t;
        lock.beforeStart(t);
        try {
            t.start();
        } catch (Throwable e) {
            lock.startFailed(t);
            throw e;
        }
        return h;
    }

    @Primitive("caml_thread_self")
    public static Object self(Object unit) {
        return self();
    }

    @Primitive("caml_thread_id")
    public static Object id(Object t) {
        return ((Handle) t).id;
    }

    @Primitive("caml_thread_join")
    public static Object join(Object t) {
        Thread th = ((Handle) t).thread;
        if (th != null) {
            while (true) {
                try {
                    th.join();
                    break;
                } catch (InterruptedException e) {
                    // keep waiting, as pthread_join does
                }
            }
        }
        return Values.UNIT;
    }

    @Primitive("caml_thread_yield")
    public static Object yield(OCamlRuntime rt, Object unit) {
        MasterLock.yield(rt);
        return Values.UNIT;
    }

    @Primitive("caml_thread_uncaught_exception")
    public static Object uncaughtException(OCamlRuntime rt, Object exn) {
        rt.flushAll();
        StringBuilder msg = new StringBuilder("Thread " + self().id + " killed on uncaught exception "
                + Printexc.format(exn) + "\n");
        if (rt.backtraceActive) msg.append(MiscPrims.formatCurrentBacktrace(rt));
        rt.io.writeStderr(msg.toString());
        return Values.UNIT;
    }

    @Primitive("caml_thread_sigmask")
    public static Object sigmask(OCamlRuntime rt, Object cmd, Object sigs) {
        Object previous = rt.signals.mask(cmd, sigs);
        rt.signals.deliver(rt);
        return previous;
    }

    /** Signals delivered to Thread.wait_signal callers, as OCaml signal numbers. */
    private static final java.util.concurrent.LinkedBlockingQueue<Long> WAITED = new java.util.concurrent.LinkedBlockingQueue<>();
    private static final java.util.Set<Integer> WAIT_HANDLERS = java.util.concurrent.ConcurrentHashMap.newKeySet();
    private static final long SIGCHLD = -14; // Sys.sigchld
    /** How often a waiter on SIGCHLD is woken: the JVM does not deliver SIGCHLD to Java code. */
    private static final long SIGCHLD_POLL_MS = 20;

    /**
     * Thread.wait_signal: waits for one of the given signals and returns it. Real signals arrive
     * through JDK signal handlers. SIGCHLD cannot (the JVM keeps it), so a waiter that asks for it
     * is woken with SIGCHLD every SIGCHLD_POLL_MS: SIGCHLD only means "a child may have changed
     * state", and programs that wait for it (dune's scheduler) then check their children.
     */
    @Primitive({"caml_wait_signal", "caml_unix_sigwait"})
    public static Object waitSignal(Object sigs) throws InterruptedException {
        java.util.List<Long> wanted = new java.util.ArrayList<>();
        for (Object l = sigs; l instanceof org.ocaml4j.core.Block cell; l = cell.get(1)) wanted.add((Long) cell.get(0));
        boolean chld = wanted.contains(SIGCHLD);
        if (org.ocaml4j.core.RuntimeSignals.waiters == null) {
            org.ocaml4j.core.RuntimeSignals.waiters = sig -> WAITED.offer((long) sig);
        }
        for (long s : wanted) {
            if (s == SIGCHLD) continue;
            int sys = org.ocaml4j.core.RuntimeSignals.systemSignal((int) s);
            if (sys <= 0 || !WAIT_HANDLERS.add(sys)) continue;
            try {
                String name = signalName(sys);
                if (name != null) sun.misc.Signal.handle(new sun.misc.Signal(name), sig -> WAITED.offer(s));
            } catch (IllegalArgumentException e) {
                // reserved by the JVM: cannot be waited for
            }
        }
        while (true) {
            Long got = chld ? WAITED.poll(SIGCHLD_POLL_MS, java.util.concurrent.TimeUnit.MILLISECONDS) : WAITED.take();
            if (got == null) return SIGCHLD;
            if (wanted.contains(got)) return got;
        }
    }

    private static String signalName(int sys) {
        return switch (sys) {
            case 1 -> "HUP";
            case 2 -> "INT";
            case 3 -> "QUIT";
            case 15 -> "TERM";
            case 10 -> org.ocaml4j.core.Platform.MACOS ? "BUS" : "USR1";
            case 12 -> org.ocaml4j.core.Platform.MACOS ? "SYS" : "USR2";
            case 30 -> org.ocaml4j.core.Platform.MACOS ? "USR1" : null;
            case 31 -> org.ocaml4j.core.Platform.MACOS ? "USR2" : null;
            default -> null;
        };
    }

    static MlString name(Handle h) {
        return MlString.of("thread " + h.id);
    }

    /** Thread.set_current_thread_name (OCaml 5.4+): names the JVM thread, as ocamlrun names the OS thread. */
    @Primitive("caml_set_current_thread_name")
    public static Object setCurrentThreadName(Object name) {
        Thread.currentThread().setName(((org.ocaml4j.core.MlString) name).toJavaString());
        return Values.UNIT;
    }
}
