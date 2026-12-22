package org.ocaml4j.core;

import java.util.ArrayDeque;
import java.util.function.Supplier;

/**
 * The master lock of a domain (otherlibs/systhreads/st_posix.h): the threads of one domain
 * (Thread.create) run OCaml code one at a time, as in OCaml 5, while domains run in parallel.
 * Programs written for OCaml rely on it: unsynchronised updates to shared state between threads,
 * and the order in which threads run.
 *
 * <p>The lock of a domain is taken when the domain creates its first thread; until then its only
 * thread runs freely. A thread lets others run:
 * <ul>
 *   <li>in blocking primitives (Unix, Mutex.lock, Condition.wait, Thread.join, sleeping,
 *       signals, Java calls) and while channels read or write their descriptor (not while they
 *       only fill or drain their buffer), like caml_enter_blocking_section;
 *   <li>in Thread.yield, which hands the lock to the next waiting thread;
 *   <li>when the tick (every 50ms, as OCaml's tick thread) asks the running thread to yield at
 *       its next poll point (CHECK_SIGNALS).
 * </ul>
 * Waiting threads get the lock in FIFO order; Thread.create queues the new thread before starting
 * it, so threads first run in creation order.
 *
 * <p>On by default; {@code -Docamlj.masterLock=false} (or {@code OCAMLJ_MASTER_LOCK=0}) lets the
 * threads of a domain run in parallel, as earlier ocamlj versions did.
 */
public final class MasterLock {
    /** Whether threads are serialised (ocamlj.masterLock, OCAMLJ_MASTER_LOCK). */
    public static final boolean ENABLED = enabled();

    private static boolean enabled() {
        String p = System.getProperty("ocamlj.masterLock");
        if (p == null) p = System.getenv("OCAMLJ_MASTER_LOCK");
        return p == null || !(p.equals("false") || p.equals("0") || p.equals("off"));
    }

    /** Set once any domain has taken its lock (fast path for everything else). */
    private static volatile boolean anyActive;
    /** Set by the tick: the running threads should yield at their next poll point. */
    private static volatile boolean tick;
    private record Binding(OCamlRuntime runtime, MasterLock lock, boolean entered, Binding previous) {}
    private static final ThreadLocal<Binding> CURRENT = new ThreadLocal<>();
    private static Thread ticker;

    private volatile boolean active;
    private Thread owner;
    private int holds;
    private final ArrayDeque<Thread> queue = new ArrayDeque<>();

    /** Makes lock the master lock of the current thread's domain. */
    public static void setCurrent(OCamlRuntime rt, MasterLock lock) {
        CURRENT.set(new Binding(rt, lock, false, null));
    }

    /** The master lock of the current thread's domain in this runtime. */
    private static MasterLock current(OCamlRuntime rt) {
        Binding binding = bindingFor(rt, CURRENT.get());
        return binding == null ? rt.domain0Lock : binding.lock;
    }

    private static Binding bindingFor(OCamlRuntime rt, Binding binding) {
        for (Binding b = binding; b != null; b = b.previous) {
            if (b.runtime == rt) return b;
        }
        return null;
    }

    // ------------------------------------------------------------------ threads

    /**
     * Thread.create, before starting the thread t: activates the lock (the caller takes it) and
     * queues t, which then calls {@link #enter} first thing.
     */
    public void beforeStart(Thread t) {
        if (!ENABLED) return;
        synchronized (this) {
            if (!active) {
                active = true;
                anyActive = true;
                startTicker();
            }
        }
        synchronized (this) {
            if (owner != Thread.currentThread()) acquire(); // the creator holds it from now on
            queue.addLast(t);
        }
    }

    /** Thread.create failed to start t. */
    public synchronized void startFailed(Thread t) {
        queue.remove(t);
        notifyAll();
    }

    /** First thing a new thread does: waits for its turn. */
    public void enter() {
        if (ENABLED) acquire();
    }

    /** Last thing a thread does. */
    public synchronized void exit() {
        if (owner == Thread.currentThread()) {
            owner = null;
            holds = 0;
            notifyAll();
        }
    }

    private synchronized void acquire() {
        Thread me = Thread.currentThread();
        if (owner == me) {
            holds++;
            return;
        }
        if (!queue.contains(me)) queue.addLast(me);
        boolean interrupted = false;
        while (owner != null || queue.peekFirst() != me) {
            try {
                wait();
            } catch (InterruptedException e) {
                interrupted = true;
            }
        }
        queue.removeFirst();
        owner = me;
        holds = 1;
        if (interrupted) me.interrupt();
    }

    /** Releases the lock entirely; returns the hold count to restore, or 0 if not held. */
    private synchronized int releaseAll() {
        if (owner != Thread.currentThread()) return 0;
        int h = holds;
        owner = null;
        holds = 0;
        notifyAll();
        return h;
    }

    private void reacquire(int h) {
        if (h == 0) return;
        acquire();
        synchronized (this) {
            holds = h;
        }
    }

    /** Thread.yield in the current thread's domain. */
    public static void yield(OCamlRuntime rt) {
        current(rt).yieldNow();
    }

    /** Thread.yield: lets the threads waiting for the lock run first, if any. */
    void yieldNow() {
        int h;
        synchronized (this) {
            if (owner != Thread.currentThread() || queue.isEmpty()) {
                if (!active) Thread.yield();
                return;
            }
            // queue up behind the waiting threads before letting them go, in one step, so that
            // this thread cannot get the lock back before them
            h = releaseAll();
            queue.addLast(Thread.currentThread());
        }
        reacquire(h);
    }

    // ------------------------------------------------------------------ blocking sections

    /** A primitive that can block, run without the lock (caml_enter/leave_blocking_section). */
    static Object blocking(OCamlRuntime rt, PrimitiveFn fn, Object[] args) {
        MasterLock l = current(rt);
        int h = l.releaseAll();
        try {
            return fn.invoke(args);
        } finally {
            l.reacquire(h);
        }
    }

    /**
     * Whether a primitive can block (or run for long without polling), so that it runs without
     * the lock: I/O, Unix, waiting for other threads, sleeping, signals, and Java calls.
     */
    static boolean isBlocking(String name) {
        if (name.startsWith("caml_unix_") || name.startsWith("unix_")) return true;
        return switch (name) {
            case "caml_sys_open", "caml_sys_system_command", "caml_sys_read_directory",
                    "caml_ml_condition_wait", "caml_thread_join", "caml_wait_signal",
                    "caml_jvm_new", "caml_jvm_call", "caml_jvm_call_static", "caml_jvm_invoke" -> true;
            default -> false;
        };
    }

    /**
     * caml_enter_blocking_section for code below the primitives (channel I/O): releases the
     * current thread's master lock if it holds it; returns what {@link #leaveBlocking} restores.
     */
    public static int enterBlocking() {
        if (!anyActive) return 0;
        Binding binding = CURRENT.get();
        return binding == null ? 0 : binding.lock.releaseAll();
    }

    public static void leaveBlocking(int held) {
        if (held != 0) CURRENT.get().lock.reacquire(held);
    }

    /**
     * caml_enter_blocking_section called by a C stub: releases the lock of the thread's domain if
     * the thread holds it; returns the holds that {@link #acquireForC} restores.
     */
    public static int releaseForC(OCamlRuntime rt) {
        return current(rt).releaseAll();
    }

    /**
     * caml_leave_blocking_section called by a C stub: takes the lock back with the given holds.
     * A thread created by C (caml_c_thread_register) passes 1: it takes domain 0's lock to run
     * OCaml, even if no OCaml thread was created yet (it then waits only for other C threads).
     */
    public static void acquireForC(OCamlRuntime rt, int held) {
        if (ENABLED) current(rt).reacquire(held);
    }

    /** Whether any domain has activated its lock. */
    public static boolean anyActive() {
        return anyActive;
    }

    private synchronized boolean heldByCurrentThread() {
        return owner == Thread.currentThread();
    }

    /**
     * Enters guest code on a host thread. Even if the lock starts out inactive, the
     * guest may acquire it on the first Thread.create, so the outermost entry owns
     * the release. A callback into a different runtime uses that runtime's domain 0.
     */
    public static <T> T run(OCamlRuntime rt, Supplier<T> guest) {
        Binding previous = CURRENT.get();
        Binding existing = bindingFor(rt, previous);
        MasterLock lock = existing == null ? rt.domain0Lock : existing.lock;
        boolean active = lock.active;
        boolean outerOwnsRelease = active ? lock.heldByCurrentThread() : existing != null && existing.entered;
        if (existing != null && existing == previous && outerOwnsRelease) return guest.get();

        CURRENT.set(new Binding(rt, lock, true, previous));
        try {
            if (!outerOwnsRelease && lock.active) lock.acquire();
            return guest.get();
        } finally {
            if (!outerOwnsRelease && lock.active) lock.releaseAll();
            if (previous == null) CURRENT.remove();
            else CURRENT.set(previous);
        }
    }

    // ------------------------------------------------------------------ preemption

    /** Whether the tick asked running threads to yield (cheap; polled at CHECK_SIGNALS). */
    public static boolean yieldRequested() {
        return tick;
    }

    /** At a poll point after a tick: yields if other threads of the domain are waiting. */
    public static void onTick(OCamlRuntime rt) {
        tick = false;
        current(rt).yieldNow();
    }

    private static synchronized void startTicker() {
        if (ticker != null) return;
        ticker = new Thread(() -> {
            while (true) {
                try {
                    Thread.sleep(50);
                } catch (InterruptedException e) {
                    return;
                }
                tick = true;
                Poll.request();
            }
        }, "ocamlj-tick");
        ticker.setDaemon(true);
        ticker.start();
    }
}
