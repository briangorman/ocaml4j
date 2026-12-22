package org.ocaml4j.core;

import java.util.concurrent.atomic.AtomicLong;

import sun.misc.Signal;
import sun.misc.SignalHandler;

/** SIGINT, SIGTERM, SIGHUP and user signal delivery at OCaml signal checkpoints. */
public final class RuntimeSignals {
    /** OCaml signal numbers (Sys.sigabrt = -1 ...) to system ones, per platform. */
    private static final int[] OCAML_SIGNALS = Platform.SIGNALS;
    private static final Registration[] REGISTRATIONS = new Registration[65];

    private record Registration(RuntimeSignals owner, Object behavior,
                                Signal signal, SignalHandler previous, Object token) {}

    private final AtomicLong pending = new AtomicLong();
    private final ThreadLocal<Long> blocked = ThreadLocal.withInitial(() -> 0L);
    private volatile long handled;
    private volatile Object brokenPipeBehavior = Values.UNIT;

    /** Notified of signals a process sends itself (OCaml signal numbers): Thread.wait_signal. */
    public static volatile java.util.function.IntConsumer waiters;

    public static int systemSignal(int signal) {
        int index = -signal - 1;
        if (signal >= 0 || index >= OCAML_SIGNALS.length) return signal;
        return OCAML_SIGNALS[index] == 0 ? signal : OCAML_SIGNALS[index]; // 0: no such signal here
    }

    public static int ocamlSignal(int signal) {
        for (int i = 0; i < OCAML_SIGNALS.length; i++) {
            if (OCAML_SIGNALS[i] == signal && signal != 0) return -i - 1;
        }
        return signal;
    }

    private static long bit(int signal) {
        return 1L << (signal - 1);
    }

    public Object install(int signo, Object behavior) {
        int signal = systemSignal(signo);
        // SIGTERM and SIGHUP too: an OCaml handler replaces the JVM's (run shutdown hooks and
        // exit) until it is removed. SIGQUIT stays the JVM's (thread dumps).
        // The user signals are 10 and 12 on Linux, 30 and 31 on macOS (where 10 and 12 are SIGBUS
        // and SIGSYS, which stay the JVM's).
        String name = switch (signal) {
            case 1 -> "HUP";
            case 2 -> "INT";
            case 10 -> Platform.MACOS ? null : "USR1";
            case 12 -> Platform.MACOS ? null : "USR2";
            case 30 -> Platform.MACOS ? "USR1" : null;
            case 31 -> Platform.MACOS ? "USR2" : null;
            case 15 -> "TERM";
            default -> null;
        };
        if (signal == Posix.SIGPIPE) return installBrokenPipe(behavior);
        if (name == null) return Values.UNIT;

        synchronized (REGISTRATIONS) {
            Registration current = REGISTRATIONS[signal];
            if (current != null && current.owner != this) {
                throw MlError.invalidArgument("another OCaml runtime owns SIG" + name);
            }
            Object previous = current == null ? Values.UNIT : current.behavior;
            if (Values.UNIT.equals(behavior)) {
                clear(signal, current);
            } else if (current != null) {
                REGISTRATIONS[signal] = new Registration(this, behavior, current.signal, current.previous, current.token);
            } else {
                Signal nativeSignal = new Signal(name);
                SignalHandler old = null;
                Object token = new Object();
                try {
                    old = Signal.handle(nativeSignal, ignored -> enqueueNative(signal, token));
                } catch (IllegalArgumentException e) {
                    // HotSpot can reserve a user signal, leaving it available only to OCaml self-signals.
                    if (signal == 2) throw MlError.invalidArgument("cannot install SIGINT handler");
                }
                REGISTRATIONS[signal] = new Registration(this, behavior, nativeSignal, old, token);
            }
            if (behavior instanceof Block) handled |= bit(signal);
            else {
                handled &= ~bit(signal);
                pending.getAndUpdate(mask -> mask & ~bit(signal));
            }
            return previous;
        }
    }

    /**
     * SIGPIPE: the JVM ignores it, so writes fail with EPIPE and {@link #brokenPipe} applies the
     * disposition recorded here. No JVM handler is installed.
     */
    private Object installBrokenPipe(Object behavior) {
        int signal = Posix.SIGPIPE;
        synchronized (REGISTRATIONS) {
            Object previous = brokenPipeBehavior;
            brokenPipeBehavior = behavior;
            if (behavior instanceof Block) handled |= bit(signal);
            else {
                handled &= ~bit(signal);
                pending.getAndUpdate(mask -> mask & ~bit(signal));
            }
            return previous;
        }
    }

    /**
     * A write failed with EPIPE: on ocamlrun the kernel also sent SIGPIPE. Default action:
     * the process dies by the signal; an OCaml handler runs at the next poll; ignored: only
     * the error remains.
     */
    public void brokenPipe() {
        int signal = Posix.SIGPIPE;
        if ((blocked.get() & bit(signal)) != 0) return;
        Object behavior = brokenPipeBehavior;
        if (behavior instanceof Block) enqueue(signal);
        else if (Values.UNIT.equals(behavior)) Posix.dieBySignal(signal);
    }

    private void clear(int signal, Registration current) {
        if (current == null) return;
        if (current.previous != null) Signal.handle(current.signal, current.previous);
        REGISTRATIONS[signal] = null;
        handled &= ~bit(signal);
        pending.getAndUpdate(mask -> mask & ~bit(signal));
    }

    public void close() {
        synchronized (REGISTRATIONS) {
            installBrokenPipe(Values.UNIT);
            for (int sig = 1; sig < REGISTRATIONS.length; sig++) {
                Registration r = REGISTRATIONS[sig];
                if (r != null && r.owner == this) clear(sig, r);
            }
        }
    }

    public Runnable inheritMask(Runnable task) {
        long mask = blocked.get();
        return () -> {
            blocked.set(mask);
            try {
                task.run();
            } finally {
                blocked.remove();
            }
        };
    }

    public Object mask(Object command, Object signals) {
        long previous = blocked.get();
        long requested = 0;
        for (Object tail = signals; tail instanceof Block cons; tail = cons.get(1)) {
            int signal = systemSignal(((Long) cons.get(0)).intValue());
            if (signal > 0 && signal < REGISTRATIONS.length) requested |= bit(signal);
        }
        long next = switch (((Long) command).intValue()) {
            case 0 -> requested;
            case 1 -> previous | requested;
            case 2 -> previous & ~requested;
            default -> throw MlError.invalidArgument("invalid signal mask operation");
        };
        blocked.set(next);
        Object result = Values.UNIT;
        for (int sig = 64; sig > 0; sig--) {
            if ((previous & bit(sig)) != 0) result = Block.of(0, (long) ocamlSignal(sig), result);
        }
        return result;
    }

    private void enqueue(int signal) {
        pending.getAndUpdate(mask -> mask | bit(signal));
        Poll.request();
    }

    private void enqueueNative(int signal, Object token) {
        synchronized (REGISTRATIONS) {
            Registration r = REGISTRATIONS[signal];
            if (r != null && r.token == token && r.behavior instanceof Block) enqueue(signal);
        }
    }

    /**
     * A signal recorded by C code (caml_record_signal, from a handler a stub library installed
     * with sigaction, which replaces the JVM's): pending for the runtime whose OCaml handler is
     * registered for it, as if the JVM had caught it. Without an OCaml handler it is dropped.
     */
    public static void recordedByC(int signal) {
        if (signal <= 0 || signal >= REGISTRATIONS.length) return;
        java.util.function.IntConsumer w = waiters;
        if (w != null) w.accept(ocamlSignal(signal));
        RuntimeSignals owner = null;
        if (signal == Posix.SIGPIPE) return; // SIGPIPE: see brokenPipe; the JVM ignores it
        synchronized (REGISTRATIONS) {
            Registration r = REGISTRATIONS[signal];
            if (r != null && r.behavior instanceof Block) owner = r.owner;
        }
        if (owner != null) owner.enqueue(signal);
    }

    /** Self-signals become pending before kill returns. */
    public boolean raiseInProcess(int signal) {
        if (signal <= 0 || signal >= REGISTRATIONS.length) return false;
        // Thread.wait_signal waiters (prims ThreadPrims) see signals a process sends itself too
        java.util.function.IntConsumer w = waiters;
        if (w != null) w.accept(ocamlSignal(signal));
        if (signal == Posix.SIGPIPE) {
            Object behavior = brokenPipeBehavior;
            if (behavior instanceof Block) enqueue(signal);
            return !Values.UNIT.equals(behavior);
        }
        synchronized (REGISTRATIONS) {
            Registration r = REGISTRATIONS[signal];
            if (r == null || r.owner != this) return false;
            if (r.behavior instanceof Block) enqueue(signal);
            return true;
        }
    }

    public boolean pending() {
        long mask = handled;
        return mask != 0 && (pending.get() & mask) != 0;
    }

    public boolean handlesInterruptsOnCurrentThread() {
        return (handled & ~blocked.get()) != 0;
    }

    public boolean deliver(OCamlRuntime runtime) {
        long eligible = handled & ~blocked.get();
        while (true) {
            long seen = pending.get();
            long candidates = seen & eligible;
            if (candidates == 0) return false;
            long selected = Long.lowestOneBit(candidates);
            if (!pending.compareAndSet(seen, seen & ~selected)) continue;
            int signal = Long.numberOfTrailingZeros(selected) + 1;
            Object behavior;
            synchronized (REGISTRATIONS) {
                Registration r = REGISTRATIONS[signal];
                behavior = signal == Posix.SIGPIPE ? brokenPipeBehavior
                        : r != null && r.owner == this ? r.behavior : Values.UNIT;
            }
            if (behavior instanceof Block handler) {
                runtime.callback(handler.get(0), (long) ocamlSignal(signal));
                return true;
            }
        }
    }
}
