package org.ocaml4j.core;

import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.lang.ref.PhantomReference;
import java.lang.ref.ReferenceQueue;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Gc.finalise_last (runtime/finalise.c) on the JVM heap, through phantom references.
 *
 * <p>Gc.finalise f v passes v to f after v becomes unreachable, which needs the GC to bring v
 * back. The JVM can do that only through Object.finalize, which is deprecated for removal
 * (JEP 421), so Gc.finalise is accepted but never runs. Gc.create_alarm
 * is built on it, so alarms never fire either.
 *
 * <p>Due finalisers run on an OCaml thread: at the next CHECK_SIGNALS poll (as OCaml runs them
 * at allocation points), and at the end of Gc.full_major / Gc.major / Gc.minor, which first wait
 * until the JVM has finished processing references, so that the finalisers of values unreachable
 * before the call run before it returns. Within one batch they run in the reverse order of
 * registration.
 */
public final class Finalisers {
    private final OCamlRuntime rt;
    private final AtomicLong seq = new AtomicLong();
    private final ReferenceQueue<Object> queue = new ReferenceQueue<>();
    private final Map<PhantomReference<Object>, Entry> registered = new ConcurrentHashMap<>();
    private final ThreadLocal<Boolean> running = new ThreadLocal<>();
    /** Set at the first registration: until then the poll does nothing else. */
    private volatile boolean used;

    Finalisers(OCamlRuntime rt) {
        this.rt = rt;
    }

    private record Entry(long seq, Object fn) {}

    /** Gc.finalise (last = false: accepted, never runs) or Gc.finalise_last (last = true). */
    public void register(Object fn, Object v, boolean last) {
        if (v instanceof Long) throw MlError.invalidArgument("Gc.finalise");
        if (!last) return;
        used = true;
        registered.put(new PhantomReference<>(v, queue), new Entry(seq.incrementAndGet(), fn));
    }

    /** Whether some finalisers are registered and not yet run. */
    public boolean anyRegistered() {
        return !registered.isEmpty();
    }

    /** Whether finalisers may be due (cheap; polled at CHECK_SIGNALS). */
    public boolean mayBeDue() {
        return used && (!polled.isEmpty() || queueNonEmpty());
    }

    private boolean queueNonEmpty() {
        // ReferenceQueue has no peek: poll and put back through the pending list below
        java.lang.ref.Reference<?> r = queue.poll();
        if (r == null) return false;
        polled.add(r);
        return true;
    }

    /** References taken off the queue by mayBeDue, not yet run. */
    private final java.util.concurrent.ConcurrentLinkedQueue<java.lang.ref.Reference<?>> polled =
            new java.util.concurrent.ConcurrentLinkedQueue<>();

    /** Runs the finalisers that are due on this thread (not reentrantly). */
    public void runDue() {
        run(false);
    }

    /**
     * Runs the finalisers of every value the collection just made found dead. It looks at the
     * references themselves, not the queue: another thread in mayBeDue (compiled programs'
     * ocamlj-poll) may have taken one off the queue and not yet added it to the polled list.
     */
    public void runDueAfterCollection() {
        run(true);
    }

    private void run(boolean afterCollection) {
        if (running.get() != null) return;
        running.set(Boolean.TRUE);
        try {
            while (true) {
                List<Entry> batch = new ArrayList<>();
                // removing the entry claims it: a reference still queued then finds none
                if (afterCollection) {
                    for (PhantomReference<Object> ref : registered.keySet()) {
                        if (!ref.refersTo(null)) continue;
                        Entry e = registered.remove(ref);
                        if (e != null) batch.add(e);
                    }
                }
                for (java.lang.ref.Reference<?> r; (r = polled.poll()) != null || (r = queue.poll()) != null; ) {
                    Entry e = registered.remove(r);
                    if (e != null) batch.add(e);
                }
                if (batch.isEmpty()) return;
                batch.sort((a, b) -> Long.compare(b.seq, a.seq)); // reverse order of registration
                for (Entry e : batch) rt.callback(e.fn, Values.UNIT);
            }
        } finally {
            running.remove();
        }
    }

    // ------------------------------------------------------------------ collections

    /**
     * A collection that Gc.full_major can rely on: a full JVM GC, then waiting until weak and
     * phantom references are enqueued. Ephemerons whose keys died then release their data, and
     * another round collects what that data held.
     */
    public static void fullCollection() {
        // ephemerons whose keys died release their data, which may be the key of other ephemerons
        for (int round = 0; round < 16; round++) {
            System.gc();
            awaitReferenceProcessing();
            if (!Ephemeron.releaseDeadData()) break; // nothing more became unreachable
        }
    }

    private static final MethodHandle WAIT = waitForReferenceProcessing();

    /** jdk.internal.access.JavaLangRefAccess.waitForReferenceProcessing, when java.base exports it. */
    private static MethodHandle waitForReferenceProcessing() {
        try {
            Class<?> secrets = Class.forName("jdk.internal.access.SharedSecrets");
            if (!secrets.getModule().isExported("jdk.internal.access", Finalisers.class.getModule())) return null;
            Object access = secrets.getMethod("getJavaLangRefAccess").invoke(null);
            Class<?> type = Class.forName("jdk.internal.access.JavaLangRefAccess");
            return MethodHandles.lookup().findVirtual(type, "waitForReferenceProcessing",
                    MethodType.methodType(boolean.class)).bindTo(access);
        } catch (ReflectiveOperationException | RuntimeException e) {
            return null;
        }
    }

    private static void awaitReferenceProcessing() {
        try {
            if (WAIT != null) {
                while ((boolean) WAIT.invokeExact()) { /* until the pending list is empty */ }
                return;
            }
        } catch (Throwable t) {
            // fall back to the sentinel
        }
        // without the internal hook (embedded use): a sentinel unreachable at the collection
        // just made; the reference handler enqueues it with the others found by that collection
        ReferenceQueue<Object> q = new ReferenceQueue<>();
        PhantomReference<Object> sentinel = new PhantomReference<>(new Object(), q);
        System.gc();
        try {
            q.remove(TimeUnit.SECONDS.toMillis(5));
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        java.lang.ref.Reference.reachabilityFence(sentinel);
    }
}
