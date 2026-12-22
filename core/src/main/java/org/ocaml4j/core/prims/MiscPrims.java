package org.ocaml4j.core.prims;

import java.lang.ref.Cleaner;
import java.lang.management.ManagementFactory;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.ReentrantLock;

import org.ocaml4j.core.Block;
import org.ocaml4j.core.Finalisers;
import org.ocaml4j.core.MasterLock;
import org.ocaml4j.core.Custom;
import org.ocaml4j.core.GuestAllocations;
import org.ocaml4j.core.MlError;
import org.ocaml4j.core.MlString;
import org.ocaml4j.core.OCamlRuntime;
import org.ocaml4j.core.Primitive;
import org.ocaml4j.core.Values;
import org.ocaml4j.core.compiled.Rt;

/** Named values, atomics, domains, mutexes, GC, backtraces and other runtime services. */
public final class MiscPrims {
    private MiscPrims() {}

    private static final Cleaner CLEANER = Cleaner.create();

    @Primitive("caml_register_named_value")
    public static Object registerNamedValue(OCamlRuntime rt, Object name, Object v) {
        rt.namedValues.put(((MlString) name).toJavaString(), v);
        return Values.UNIT;
    }

    // ---------------------------------------------------------------- atomics

    @Primitive("caml_atomic_make_contended")
    public static Object atomicMakeContended(Object v) {
        return Block.of(0, v);
    }

    // Atomic.t is a block of one field; OCaml 5.4+ also has atomic record fields, which the
    // *_field primitives reach as (block, field index). Shared with compiled code (Rt).

    @Primitive("caml_atomic_load")
    public static Object atomicLoad(Object ref) {
        return Rt.atomicLoad(ref, 0);
    }

    @Primitive("caml_atomic_load_field")
    public static Object atomicLoadField(Object obj, Object field) {
        return Rt.atomicLoad(obj, (Long) field);
    }

    @Primitive("caml_atomic_exchange")
    public static Object atomicExchange(Object ref, Object v) {
        return Rt.atomicExchange(ref, 0, v);
    }

    @Primitive("caml_atomic_exchange_field")
    public static Object atomicExchangeField(Object obj, Object field, Object v) {
        return Rt.atomicExchange(obj, (Long) field, v);
    }

    @Primitive("caml_atomic_cas")
    public static Object atomicCas(Object ref, Object oldv, Object newv) {
        return Values.bool(Rt.atomicCas(ref, 0, oldv, newv));
    }

    @Primitive("caml_atomic_cas_field")
    public static Object atomicCasField(Object obj, Object field, Object oldv, Object newv) {
        return Values.bool(Rt.atomicCas(obj, (Long) field, oldv, newv));
    }

    @Primitive("caml_atomic_fetch_add")
    public static Object atomicFetchAdd(Object ref, Object incr) {
        return Rt.atomicFetchAdd(ref, 0, (Long) incr);
    }

    @Primitive("caml_atomic_fetch_add_field")
    public static Object atomicFetchAddField(Object obj, Object field, Object incr) {
        return Rt.atomicFetchAdd(obj, (Long) field, (Long) incr);
    }

    // ---------------------------------------------------------------- domains

    /** State of a domain: its id and its domain-local storage. Shared by the domain's systhreads. */
    static final class DomainState {
        final OCamlRuntime runtime;
        final long id;
        /** The domain's slot (Domain.self_index): the smallest free one, reused after the domain ends. */
        final int index;
        volatile Object dlsRoot = Values.UNIT;
        /** Serialises the domain's systhreads. */
        final MasterLock lock;

        DomainState(OCamlRuntime runtime, long id, MasterLock lock) {
            this.runtime = runtime;
            this.id = id;
            this.lock = lock;
            this.index = slots(runtime).take();
        }
    }

    /** The domain slots in use in one runtime (domain.c all_domains); slot 0 is the main domain's. */
    static final class DomainSlots {
        private final java.util.BitSet used = new java.util.BitSet();
        /** OCAMLRUNPARAM's d (max_domains), 128 by default as on 64-bit ocamlrun. */
        private final long max = maxDomains();

        synchronized int take() {
            int i = used.nextClearBit(0);
            // domain.c domain_create: no free slot fails the spawn (the main domain's always exists)
            if (i > 0 && i >= max) throw MlError.failure("failed to allocate domain: domain_create");
            used.set(i);
            return i;
        }

        private static long maxDomains() {
            return org.ocaml4j.core.OCamlRuntime.runParam('d', 128);
        }

        synchronized void release(int i) {
            used.clear(i);
        }

        synchronized int count() {
            return used.cardinality();
        }
    }

    static DomainSlots slots(OCamlRuntime rt) {
        return (DomainSlots) rt.namedValues.computeIfAbsent("ocaml4j.domainSlots", key -> new DomainSlots());
    }

    private static final java.util.concurrent.atomic.AtomicLong NEXT_DOMAIN = new java.util.concurrent.atomic.AtomicLong(1);
    private static final ThreadLocal<DomainState> DOMAIN = new ThreadLocal<>();

    /** The domain of the current thread; threads that never set one belong to domain 0 of their runtime. */
    static DomainState domain(OCamlRuntime rt) {
        DomainState d = DOMAIN.get();
        if (d != null && d.runtime == rt) return d;
        return (DomainState) rt.namedValues.computeIfAbsent("ocaml4j.domain0",
                key -> new DomainState(rt, 0, rt.domain0Lock));
    }

    /** Makes a new thread (Thread.create) belong to the creating thread's domain. */
    static Runnable inCurrentDomain(OCamlRuntime rt, Runnable r) {
        DomainState d = domain(rt);
        return rt.signals.inheritMask(() -> {
            DOMAIN.set(d);
            MasterLock.setCurrent(rt, d.lock);
            r.run();
        });
    }

    @Primitive("caml_ml_domain_id")
    public static Object domainId(OCamlRuntime rt, Object unit) {
        return domain(rt).id;
    }

    @Primitive("caml_ml_domain_index")
    public static Object domainIndex(OCamlRuntime rt, Object unit) {
        return (long) domain(rt).index;
    }

    @Primitive("caml_domain_count")
    public static Object domainCount(OCamlRuntime rt, Object unit) {
        domain(rt); // the main domain holds slot 0 once it exists
        return (long) slots(rt).count();
    }

    @Primitive("caml_ml_domain_cpu_relax")
    public static Object cpuRelax(Object unit) {
        Thread.onSpinWait();
        return Values.UNIT;
    }

    @Primitive("caml_recommended_domain_count")
    public static Object recommendedDomainCount(Object unit) {
        return (long) Runtime.getRuntime().availableProcessors();
    }

    @Primitive("caml_domain_dls_get")
    public static Object dlsGet(OCamlRuntime rt, Object unit) {
        return domain(rt).dlsRoot;
    }

    @Primitive("caml_domain_dls_set")
    public static Object dlsSet(OCamlRuntime rt, Object v) {
        domain(rt).dlsRoot = v;
        return Values.UNIT;
    }

    @Primitive("caml_domain_dls_compare_and_set")
    public static Object dlsCompareAndSet(OCamlRuntime rt, Object oldv, Object newv) {
        DomainState d = domain(rt);
        synchronized (d) {
            if (Values.physEq(d.dlsRoot, oldv)) {
                d.dlsRoot = newv;
                return Values.TRUE;
            }
            return Values.FALSE;
        }
    }

    /**
     * Domain.spawn: runs f on a new platform thread (in parallel) with its own domain-local
     * storage. On termination, publishes [Finished (Ok v | Error (exn, raw_backtrace))] in term_sync
     * ({state; mut; cond}) under its mutex and broadcasts its condition (domain.c sync_result).
     */
    @Primitive("caml_domain_spawn")
    public static Object domainSpawn(OCamlRuntime rt, Object f, Object termSync) {
        domain(rt); // the spawning domain takes its slot first (slot 0 for the main domain)
        DomainState d = new DomainState(rt, NEXT_DOMAIN.getAndIncrement(), new MasterLock());
        Block sync = (Block) termSync;
        Thread t = new Thread(null, rt.signals.inheritMask(() -> {
            DOMAIN.set(d);
            MasterLock.setCurrent(rt, d.lock);
            Object result;
            try {
                rt.caller().prepareThread(ThreadPrims.STACK_SIZE);
                result = Block.of(0, rt.callback(f, Values.UNIT)); // Ok v
            } catch (org.ocaml4j.core.OCamlException e) {
                rt.caller().uncaught(e); // the frames from its last raise up to here
                result = Block.of(1, Block.of(0, e.value, rawBacktrace(rt, Values.UNIT))); // Error (exn, bt)
            } catch (org.ocaml4j.core.OCamlExit e) {
                rt.flushAll();
                Runtime.getRuntime().halt(e.status);
                return;
            }
            d.lock.exit(); // the domain's other threads go on without this one
            slots(rt).release(d.index);
            Mutex mu = (Mutex) sync.get(1);
            mu.take();
            try {
                sync.set(0, Block.of(0, result)); // Finished result
                conditionBroadcast(sync.get(2));
            } finally {
                mu.release();
            }
        }), "ocaml-domain-" + d.id, ThreadPrims.STACK_SIZE);
        t.setDaemon(true);
        t.start();
        return d.id;
    }

    // ---------------------------------------------------------------- mutexes and conditions

    /**
     * Mutex.t: an owner and a FIFO queue of waiters. A contended lock joins the queue while its
     * thread still holds the master lock, so waiters are served in the order OCaml ran them (the
     * order programs and the testsuite rely on, lib-threads/tls.ml); then it waits without the
     * master lock. A free mutex can be taken by a running thread ahead of woken waiters, as with
     * pthread mutexes, so that a thread locking in a loop does not hand over at every unlock.
     */
    static final class Mutex extends Custom {
        private Thread owner;
        private final java.util.ArrayDeque<Thread> queue = new java.util.ArrayDeque<>();

        synchronized boolean heldByCurrentThread() {
            return owner == Thread.currentThread();
        }

        synchronized boolean tryTake() {
            if (owner != null) return false;
            owner = Thread.currentThread();
            return true;
        }

        synchronized void enqueue() {
            queue.addLast(Thread.currentThread());
        }

        /** After enqueue: waits until this thread is first in the queue and the mutex is free. */
        synchronized void awaitTurn() {
            Thread me = Thread.currentThread();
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
            if (interrupted) me.interrupt();
        }

        /** Takes the mutex, waiting in the queue if it is held (no master lock held). */
        void take() {
            if (tryTake()) return;
            enqueue();
            awaitTurn();
        }

        synchronized void release() {
            owner = null;
            notifyAll();
        }

        @Override
        public String identifier() {
            return "_mutex";
        }

        @Override
        public int compareTo(Custom other, boolean total) {
            return Integer.compare(System.identityHashCode(this), System.identityHashCode(other));
        }
    }

    static final class Condition extends Custom {
        final ReentrantLock lock = new ReentrantLock();
        final java.util.concurrent.locks.Condition waiters = lock.newCondition();

        @Override
        public String identifier() {
            return "_condition";
        }

        @Override
        public int compareTo(Custom other, boolean total) {
            return Integer.compare(System.identityHashCode(this), System.identityHashCode(other));
        }
    }

    @Primitive("caml_ml_mutex_new")
    public static Object mutexNew(Object unit) {
        return new Mutex();
    }

    /**
     * As st_posix.h: an uncontended lock is taken without releasing the master lock (other
     * threads do not get to run, and programs rely on that order); a contended one waits in a
     * blocking section.
     */
    @Primitive("caml_ml_mutex_lock")
    public static Object mutexLock(OCamlRuntime rt, Object m) {
        Mutex mu = (Mutex) m;
        if (mu.heldByCurrentThread()) throw MlError.sysError("Mutex.lock: Resource deadlock avoided");
        if (mu.tryTake()) return Values.UNIT;
        mu.enqueue(); // in the master lock's order
        int held = MasterLock.anyActive() ? MasterLock.releaseForC(rt) : 0;
        try {
            mu.awaitTurn();
        } finally {
            if (held != 0) MasterLock.acquireForC(rt, held);
        }
        return Values.UNIT;
    }

    @Primitive("caml_ml_mutex_unlock")
    public static Object mutexUnlock(Object m) {
        Mutex mu = (Mutex) m;
        if (!mu.heldByCurrentThread()) throw MlError.sysError("Mutex.unlock: Operation not permitted");
        mu.release();
        return Values.UNIT;
    }

    @Primitive("caml_ml_mutex_try_lock")
    public static Object mutexTryLock(Object m) {
        Mutex mu = (Mutex) m;
        if (mu.heldByCurrentThread()) return Values.FALSE;
        return Values.bool(mu.tryTake());
    }

    @Primitive("caml_ml_condition_new")
    public static Object conditionNew(Object unit) {
        return new Condition();
    }

    @Primitive("caml_ml_condition_wait")
    public static Object conditionWait(Object c, Object m) {
        Condition cond = (Condition) c;
        Mutex mu = (Mutex) m;
        cond.lock.lock();
        try {
            mu.release();
            cond.waiters.awaitUninterruptibly();
        } finally {
            cond.lock.unlock();
        }
        mu.take(); // in a blocking section (MasterLock.isBlocking): without the master lock
        return Values.UNIT;
    }

    @Primitive("caml_ml_condition_signal")
    public static Object conditionSignal(Object c) {
        Condition cond = (Condition) c;
        cond.lock.lock();
        try {
            cond.waiters.signal();
        } finally {
            cond.lock.unlock();
        }
        return Values.UNIT;
    }

    @Primitive("caml_ml_condition_broadcast")
    public static Object conditionBroadcast(Object c) {
        Condition cond = (Condition) c;
        cond.lock.lock();
        try {
            cond.waiters.signalAll();
        } finally {
            cond.lock.unlock();
        }
        return Values.UNIT;
    }

    // ---------------------------------------------------------------- GC

    private record Collector(java.lang.management.GarbageCollectorMXBean bean, boolean old) {}

    private static final class Collectors {
        private static final Collector[] ALL = ManagementFactory.getGarbageCollectorMXBeans().stream()
                .map(gc -> new Collector(gc, java.util.Arrays.stream(gc.getMemoryPoolNames())
                        .anyMatch(pool -> pool.contains("Old") || pool.contains("Tenured"))))
                .toArray(Collector[]::new);
        /** JVM collections caused by Gc.full_major and friends, counted by them instead. */
        private static final java.util.concurrent.atomic.AtomicLong INDUCED = new java.util.concurrent.atomic.AtomicLong();
    }

    /**
     * JVM collections that count as OCaml major collections: those of collectors that work on
     * the old generation. With G1 this includes young collections (they promote into the old
     * generation), so the count advances as a program allocates, as OCaml's does; but a young
     * collection does not clear weak pointers to old values.
     */
    private static long jvmMajorCollections() {
        long n = 0;
        for (Collector collector : Collectors.ALL) {
            if (collector.old()) n += Math.max(0, collector.bean().getCollectionCount());
        }
        return n;
    }

    /** Finalisers.fullCollection, not counting the JVM collections it causes. */
    private static void inducedFullCollection() {
        long before = jvmMajorCollections();
        Finalisers.fullCollection();
        Collectors.INDUCED.addAndGet(jvmMajorCollections() - before);
    }

    @Primitive({"caml_gc_stat", "caml_gc_quick_stat"})
    public static Object gcStat(OCamlRuntime rt, Object unit) {
        long heap = Runtime.getRuntime().totalMemory() / 8;
        long live = (Runtime.getRuntime().totalMemory() - Runtime.getRuntime().freeMemory()) / 8;
        long collections = minorCollections();
        long majorCollections = majorCollections(rt);
        return Block.of(0, GuestAllocations.floatResult(GuestAllocations.minorWords()),
                GuestAllocations.floatResult(0), GuestAllocations.floatResult(GuestAllocations.majorWords()),
                collections, majorCollections, heap, 1L, live, 0L,
                heap - live, 0L, 0L, 0L, rt.gcCompactions.get(), heap, 0L, 0L,
                0L); // live_stacks_words (OCaml 5.4+): fiber stacks live on the JVM's thread stacks
    }

    /** Gc.quick_stat's minor_collections, read without allocating. */
    public static long minorCollections() {
        long collections = 0;
        for (Collector collector : Collectors.ALL) collections += Math.max(0, collector.bean().getCollectionCount());
        return collections;
    }

    /** Gc.quick_stat's major_collections, read without allocating. */
    public static long majorCollections(OCamlRuntime rt) {
        return rt.majorCollections.get() + jvmMajorCollections() - Collectors.INDUCED.get();
    }

    @Primitive("caml_gc_counters")
    public static Object gcCounters(Object unit) {
        long minor = GuestAllocations.minorWords();
        long major = GuestAllocations.majorWords();
        return Block.of(0, GuestAllocations.floatResult(minor), GuestAllocations.floatResult(0),
                GuestAllocations.floatResult(major));
    }

    @Primitive("caml_gc_minor_words")
    public static Object gcMinorWords(Object unit) {
        return GuestAllocations.floatResult(GuestAllocations.minorWords());
    }

    /** Gc.control: remembered so that Gc.get returns what Gc.set stored (it has no effect on the JVM). */
    @Primitive("caml_gc_get")
    public static Object gcGet(OCamlRuntime rt, Object unit) {
        Object c = rt.namedValues.get("ocaml4j.gc_control");
        if (c instanceof Block b) return Block.of(0, b.toArray());
        return Block.of(0, 262144L, 15L, 120L, 0L, 500L, 134217728L, 2L, 1L, 44L, 100L, 70000L);
    }

    @Primitive("caml_gc_set")
    public static Object gcSet(OCamlRuntime rt, Object control) {
        rt.namedValues.put("ocaml4j.gc_control", Block.of(0, ((Block) control).toArray()));
        return Values.UNIT;
    }

    // Gc.Memprof (statistical allocation sampling, back in OCaml 5.3) is not supported: start
    // fails, as it did on OCaml 5.0-5.2, and libraries such as Core catch the failure.

    @Primitive("caml_memprof_is_sampling")
    public static Object memprofIsSampling(Object unit) {
        return Values.FALSE;
    }

    /**
     * Gc.ramp_up runs f; on OCaml it defers the major GC work of what f allocates. The JVM's
     * collector paces itself, so there is no work to suspend: the returned count is 0.
     */
    @Primitive("caml_ml_gc_ramp_up")
    public static Object gcRampUp(OCamlRuntime rt, Object f) {
        return Block.of(0, rt.callback(f, Values.UNIT), 0L);
    }

    @Primitive("caml_ml_gc_ramp_down")
    public static Object gcRampDown(Object work) {
        return Values.UNIT;
    }

    /** The GC tweaks of OCaml 5.5 (gc_ctrl.c gc_tweaks) and their initial values. */
    private static final java.util.Map<String, Long> GC_TWEAKS = java.util.Map.of(
            "mark_stack_prune_factor", 32L, "small_heap_limit", 262144L, "cache_stacks_per_class", 128L);
    private static final java.util.List<String> GC_TWEAK_ORDER =
            java.util.List.of("mark_stack_prune_factor", "small_heap_limit", "cache_stacks_per_class");

    @SuppressWarnings("unchecked")
    private static java.util.Map<String, Long> gcTweaks(OCamlRuntime rt) {
        return (java.util.Map<String, Long>) rt.namedValues.computeIfAbsent("ocaml4j.gc_tweaks",
                key -> new java.util.concurrent.ConcurrentHashMap<>(GC_TWEAKS));
    }

    private static String gcTweak(Object name) {
        String n = ((MlString) name).toString();
        if (!GC_TWEAKS.containsKey(n)) throw MlError.invalidArgument("Gc.Tweak: parameter not found");
        return n;
    }

    @Primitive("caml_gc_tweak_get")
    public static Object gcTweakGet(OCamlRuntime rt, Object name) {
        return gcTweaks(rt).get(gcTweak(name));
    }

    @Primitive("caml_gc_tweak_set")
    public static Object gcTweakSet(OCamlRuntime rt, Object name, Object v) {
        gcTweaks(rt).put(gcTweak(name), (Long) v);
        return Values.UNIT;
    }

    @Primitive("caml_gc_tweak_list_active")
    public static Object gcTweakListActive(OCamlRuntime rt, Object unit) {
        java.util.Map<String, Long> tweaks = gcTweaks(rt);
        Object list = Values.UNIT;
        for (int i = GC_TWEAK_ORDER.size() - 1; i >= 0; i--) {
            String n = GC_TWEAK_ORDER.get(i);
            long v = tweaks.get(n);
            if (v != GC_TWEAKS.get(n)) list = Block.of(0, Block.of(0, MlString.of(n), v), list);
        }
        return list;
    }

    @Primitive("caml_memprof_start")
    public static Object memprofStart(Object samplingRate, Object callstackSize, Object tracker) {
        throw MlError.failure("Gc.Memprof.start: not supported by ocaml4j");
    }

    @Primitive("caml_memprof_stop")
    public static Object memprofStop(Object unit) {
        throw MlError.failure("Gc.Memprof.stop: not supported by ocaml4j");
    }

    @Primitive("caml_memprof_discard")
    public static Object memprofDiscard(Object profile) {
        throw MlError.failure("Gc.Memprof.discard: not supported by ocaml4j");
    }

    /**
     * A minor collection. The JVM cannot collect only young values on request, so when finalisers
     * are registered (whose callbacks OCaml runs at the end of a minor collection for values that
     * died young) this is a full collection; otherwise only finalisers already due run.
     */
    @Primitive("caml_gc_minor")
    public static Object gcMinor(OCamlRuntime rt, Object unit) {
        if (rt.finalisers.anyRegistered()) inducedFullCollection();
        rt.finalisers.runDueAfterCollection();
        return Values.UNIT;
    }

    /**
     * A major collection: a full JVM collection that waits for weak references to be cleared
     * and finalisable values to be found (Finalisers.fullCollection), then runs the due
     * finalisers on this thread, so that the effects are visible when Gc.full_major returns.
     */
    @Primitive({"caml_gc_major", "caml_gc_full_major"})
    public static Object gcMajor(OCamlRuntime rt, Object unit) {
        inducedFullCollection();
        rt.majorCollections.incrementAndGet();
        rt.finalisers.runDueAfterCollection();
        return Values.UNIT;
    }

    /** Gc.compact: OCaml finishes three major cycles (counted as such) around the compaction. */
    @Primitive("caml_gc_compaction")
    public static Object gcCompact(OCamlRuntime rt, Object unit) {
        inducedFullCollection();
        rt.majorCollections.addAndGet(3);
        rt.gcCompactions.incrementAndGet();
        rt.finalisers.runDueAfterCollection();
        return Values.UNIT;
    }

    @Primitive("caml_gc_major_slice")
    public static Object gcMajorSlice(OCamlRuntime rt, Object n) {
        rt.finalisers.runDue();
        return 0L;
    }

    @Primitive({"caml_get_minor_free", "caml_gc_huge_fallback_count"})
    public static Object gcZero(Object unit) {
        return 0L;
    }

    // ---- finalisers (Finalisers)

    @Primitive("caml_final_register_called_without_value")
    public static Object finalRegisterLast(OCamlRuntime rt, Object f, Object v) {
        rt.finalisers.register(f, v, true);
        return Values.UNIT;
    }

    @Primitive("caml_final_register")
    public static Object finalRegister(OCamlRuntime rt, Object f, Object v) {
        rt.finalisers.register(f, v, false);
        return Values.UNIT;
    }

    @Primitive("caml_final_release")
    public static Object finalRelease(Object unit) {
        return Values.UNIT;
    }

    // ---------------------------------------------------------------- backtraces

    @Primitive("caml_record_backtrace")
    public static Object recordBacktrace(OCamlRuntime rt, Object flag) {
        boolean on = Values.isTrue(flag);
        if (org.ocaml4j.core.compiled.Backtraces.active) org.ocaml4j.core.OCamlException.captureJavaTraces = on;
        if (on != rt.backtraceActive) {
            rt.backtraceActive = on;
            rt.backtraceState().pos = 0;
            rt.backtraceState().lastExn = Values.UNIT;
        }
        return Values.UNIT;
    }

    @Primitive("caml_backtrace_status")
    public static Object backtraceStatus(OCamlRuntime rt, Object unit) {
        return Values.bool(rt.backtraceActive);
    }

    /** A raw backtrace is an array of slots; a slot is a code position (an int to OCaml). */
    @Primitive("caml_get_exception_raw_backtrace")
    public static Object rawBacktrace(OCamlRuntime rt, Object unit) {
        OCamlRuntime.BacktraceState st = rt.backtraceState();
        if (!rt.backtraceActive || st.pos == 0) return Block.atom(0);
        Object[] f = new Object[st.pos];
        for (int i = 0; i < st.pos; i++) f[i] = (long) st.buffer[i];
        return Block.array(0, f);
    }

    @Primitive("caml_get_current_callstack")
    public static Object currentCallstack(OCamlRuntime rt, Object maxFrames) {
        return rt.caller().currentCallstack((Long) maxFrames);
    }

    @Primitive("caml_restore_raw_backtrace")
    public static Object restoreRawBacktrace(OCamlRuntime rt, Object exn, Object bt) {
        OCamlRuntime.BacktraceState st = rt.backtraceState();
        st.lastExn = exn;
        Object[] f = ((Block) bt).toArray();
        int n = Math.min(f.length, OCamlRuntime.BACKTRACE_BUFFER_SIZE);
        for (int i = 0; i < n; i++) st.buffer[i] = (int) (long) (Long) f[i];
        st.pos = n;
        return Values.UNIT;
    }

    /** Printexc.backtrace_slot for a code position (caml_convert_debuginfo). */
    static Object convertSlot(OCamlRuntime rt, Object slot) {
        if (org.ocaml4j.core.compiled.Backtraces.active) return org.ocaml4j.core.compiled.Backtraces.convert((Long) slot);
        int pc = (int) (long) (Long) slot;
        int op = pc >= 0 && pc < rt.code.length ? rt.code[pc] : -1;
        Long isRaise = Values.bool(op == org.ocaml4j.core.Opcodes.RAISE || op == org.ocaml4j.core.Opcodes.RERAISE);
        org.ocaml4j.core.DebugInfo di = rt.debugInfo();
        org.ocaml4j.core.DebugInfo.Event ev = di == null ? null : di.eventFor(pc);
        if (ev == null) return Block.of(1, isRaise);
        return Block.of(0, isRaise, MlString.of(ev.filename()), (long) ev.startLnum(), (long) ev.startChr(),
                (long) ev.endOffset(), (long) ev.endLnum(), (long) ev.endChr(), Values.FALSE,
                MlString.of(ev.defname()));
    }

    /** The current backtrace formatted as Printexc.print_backtrace does (caml_print_exception_backtrace). */
    public static String formatCurrentBacktrace(OCamlRuntime rt) {
        if (!rt.debugInfoAvailable()) return "(Program not linked with -g, cannot print stack backtrace)\n";
        Object bt = rawBacktrace(rt, Values.UNIT);
        Object[] slots = expandInlined(((Block) bt).toArray());
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < slots.length; i++) {
            Block slot = (Block) convertSlot(rt, slots[i]);
            boolean isRaise = Values.isTrue(slot.get(0));
            String info = isRaise ? (i == 0 ? "Raised at" : "Re-raised at")
                    : (i == 0 ? "Raised by primitive operation at" : "Called from");
            if (slot.tag == 1) {
                // print_location skips a raise with no debug event (compiler-inserted). For the
                // others it prints loc_is_inlined, which caml_debuginfo_location leaves
                // uninitialised when there is no event (still in 5.5); ocamlrun prints " (inlined)".
                if (!isRaise) sb.append(info).append(" unknown location (inlined)\n");
                continue;
            }
            long startLnum = (Long) slot.get(2);
            long endLnum = (Long) slot.get(5);
            String lines = startLnum == endLnum ? " " + startLnum : "s " + startLnum + "-" + endLnum;
            sb.append(info).append(' ').append(((MlString) slot.get(8)).toJavaString())
                    .append(" in file \"").append(((MlString) slot.get(1)).toJavaString()).append('"')
                    .append(Values.isTrue(slot.get(7)) ? " (inlined)" : "")
                    .append(", line").append(lines).append(", characters ").append((long) (Long) slot.get(3))
                    .append('-').append((long) (Long) slot.get(6)).append('\n'); // end_char, as in C
        }
        return sb.toString();
    }

    /** Compiled code's slots followed by the frames they were inlined into (caml_debuginfo_next). */
    private static Object[] expandInlined(Object[] slots) {
        if (!org.ocaml4j.core.compiled.Backtraces.active) return slots;
        java.util.List<Object> all = new java.util.ArrayList<>();
        for (Object s : slots) {
            if (!org.ocaml4j.core.compiled.Backtraces.known((Long) s)) continue; // no debug information
            for (long x = (Long) s; x >= 0; x = org.ocaml4j.core.compiled.Backtraces.next(x)) {
                all.add(x);
                if (org.ocaml4j.core.compiled.Backtraces.next(x) < 0) break;
            }
        }
        return all.toArray();
    }

    @Primitive("caml_convert_raw_backtrace")
    public static Object convertRawBacktrace(OCamlRuntime rt, Object bt) {
        Object[] f = ((Block) bt).toArray();
        // ocamlrun always has debug-info entries for the main program, so an empty backtrace converts
        // even without -g (Printexc's uncaught-exception handler then prints nothing).
        if (f.length == 0) return Block.atom(0);
        if (!rt.debugInfoAvailable()) throw MlError.failure("No debug information available");
        f = expandInlined(f);
        Object[] out = new Object[f.length];
        for (int i = 0; i < f.length; i++) out[i] = convertSlot(rt, f[i]);
        return Block.array(0, out);
    }

    @Primitive("caml_convert_raw_backtrace_slot")
    public static Object convertRawBacktraceSlot(OCamlRuntime rt, Object slot) {
        if (!rt.debugInfoAvailable()) throw MlError.failure("No debug information available");
        return convertSlot(rt, slot);
    }

    @Primitive("caml_raw_backtrace_length")
    public static Object rawBacktraceLength(Object bt) {
        return (long) ((Block) bt).size();
    }

    @Primitive("caml_raw_backtrace_slot")
    public static Object rawBacktraceSlot(Object bt, Object index) {
        Object[] f = ((Block) bt).toArray();
        long i = (Long) index;
        if (i < 0 || i >= f.length) {
            throw MlError.invalidArgument("Printexc.get_raw_backtrace_slot: index out of bounds");
        }
        return f[(int) i];
    }

    @Primitive("caml_raw_backtrace_next_slot")
    public static Object rawBacktraceNextSlot(Object slot) {
        if (org.ocaml4j.core.compiled.Backtraces.active) {
            long next = org.ocaml4j.core.compiled.Backtraces.next((Long) slot);
            return next < 0 ? Values.UNIT : Block.of(0, next);
        }
        return Values.UNIT; // None: bytecode has no inlined frames
    }

    /** Legacy API: the current backtrace as an option of a slot array. */
    @Primitive("caml_get_exception_backtrace")
    public static Object exceptionBacktrace(OCamlRuntime rt, Object unit) {
        if (!rt.debugInfoAvailable()) return Values.UNIT;
        return Block.of(0, convertRawBacktrace(rt, rawBacktrace(rt, unit)));
    }

    @Primitive("caml_ml_debug_info_status")
    public static Object debugInfoStatus(OCamlRuntime rt, Object unit) {
        if (org.ocaml4j.core.compiled.Backtraces.active) return 1L;
        return (long) rt.debugInfoStatus();
    }

    // ---------------------------------------------------------------- misc

    @Primitive("caml_runtime_variant")
    public static Object runtimeVariant(Object unit) {
        return MlString.of("");
    }

    /**
     * OCAMLRUNPARAM's settings as gc_ctrl.c formats them: ocamlrun's defaults for the parameters
     * the JVM's collector has no use for, then the GC tweaks that differ from their initial value.
     */
    @Primitive("caml_runtime_parameters")
    public static Object runtimeParameters(OCamlRuntime rt, Object unit) {
        StringBuilder sb = new StringBuilder("b=").append(rt.backtraceActive ? 1 : 0)
                .append(",c=0,e=16,l=134217728,M=44,m=100,n=70000,o=120,p=0,s=262144,t=0,v=0,V=0,W=0");
        java.util.Map<String, Long> tweaks = gcTweaks(rt);
        for (String n : GC_TWEAK_ORDER) {
            long v = tweaks.get(n);
            if (v != GC_TWEAKS.get(n)) sb.append(",X").append(n).append('=').append(Long.toUnsignedString(v));
        }
        return MlString.of(sb.toString());
    }

    @Primitive("caml_ml_enable_runtime_warnings")
    public static Object enableRuntimeWarnings(Object flag) {
        return Values.UNIT;
    }

    @Primitive("caml_ml_runtime_warnings_enabled")
    public static Object runtimeWarningsEnabled(Object unit) {
        return Values.FALSE;
    }

    @Primitive("caml_install_signal_handler")
    public static Object installSignalHandler(OCamlRuntime rt, Object signo, Object behavior) {
        return rt.signals.install(((Long) signo).intValue(), behavior);
    }

    @Primitive("caml_process_pending_actions_with_root")
    public static Object processPendingActions(OCamlRuntime rt, Object v) {
        rt.signals.deliver(rt);
        return v;
    }

    @Primitive("caml_ml_domain_set_name")
    public static Object domainSetName(Object name) {
        return Values.UNIT;
    }

    @Primitive("caml_ensure_stack_capacity")
    public static Object ensureStackCapacity(Object words) {
        return Values.UNIT;
    }

    static void sleep(double seconds) {
        try {
            TimeUnit.NANOSECONDS.sleep((long) (seconds * 1e9));
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    static Cleaner cleaner() {
        return CLEANER;
    }
}
