package org.ocaml4j.core;

import java.lang.ref.WeakReference;

/**
 * A weak array or ephemeron (runtime/weak.c; an Abstract_tag block in C).
 * Keys are held weakly; immediates are always alive. The data is reported absent once any set
 * key has died.
 *
 * <p>When every key that is set is a {@link Block} or {@link Closure}, the data is held by the
 * keys (in their {@link Sidecar}s) rather than by the ephemeron: it lives as long as the keys
 * and the ephemeron do, and data that refers to a key does not keep the key alive, as with
 * OCaml's ephemerons. With several keys, a full collection drops the data from the remaining keys
 * once one has died ({@link #releaseDeadData}). Otherwise (strings, floats and other keys) the
 * ephemeron holds the data, released the same way; such data keeps its keys alive. And data that
 * refers to its ephemeron keeps the ephemeron alive while the keys are.
 */
public final class Ephemeron {
    /** Each slot: null (unset), a WeakReference, or a strongly held immediate. */
    final Object[] keys;
    /** The data when held by the ephemeron itself (not {@link #placed}). */
    private Object data;
    private boolean hasData;
    /** Whether the data is held by the keys' sidecars. */
    private boolean placed;

    public Ephemeron(int n) {
        keys = new Object[n];
    }

    public int length() {
        return keys.length;
    }

    private static Object hold(Object v) {
        if (v instanceof Long) return new Strong(v);
        return new WeakReference<>(v);
    }

    private record Strong(Object value) {}

    private static Object deref(Object slot) {
        if (slot == null) return null;
        if (slot instanceof Strong s) return s.value();
        return ((WeakReference<?>) slot).get();
    }

    public synchronized void setKey(int i, Object v) {
        Object d = currentData();
        unplace();
        keys[i] = hold(v);
        if (hasData) place(d);
    }

    public synchronized void unsetKey(int i) {
        Object d = currentData();
        unplace();
        keys[i] = null;
        if (hasData) place(d);
    }

    /** The key, or null if unset or collected. */
    public synchronized Object getKey(int i) {
        Object v = deref(keys[i]);
        if (v == null) keys[i] = null;
        return v;
    }

    /** Whether all set keys are alive. */
    private boolean keysAlive() {
        for (int i = 0; i < keys.length; i++) {
            if (keys[i] != null && getKey(i) == null) return false;
        }
        return true;
    }

    /** The data, or null if unset or a key died (then the data is dropped). */
    private Object currentData() {
        if (!hasData) return null;
        if (placed) {
            Object found = null;
            boolean any = false;
            for (Object slot : keys) {
                if (slot == null || slot instanceof Strong) continue;
                Object k = deref(slot);
                if (k == null) {
                    found = null;
                    any = false;
                    break;
                }
                if (!any) {
                    Sidecar sc = Sidecar.peek(k);
                    if (sc != null) {
                        synchronized (sc) {
                            if (sc.ephemeronData != null && sc.ephemeronData.containsKey(this)) {
                                found = sc.ephemeronData.get(this);
                                any = true;
                            }
                        }
                    }
                }
            }
            if (!any) {
                unplace();
                hasData = false;
                return null;
            }
            return found;
        }
        if (!keysAlive()) {
            data = null;
            hasData = false;
            return null;
        }
        return data;
    }

    /** Stores d (hasData is set): in the keys' sidecars when they all have one. */
    private void place(Object d) {
        boolean heapKey = false;
        for (int i = 0; i < keys.length; i++) {
            Object slot = keys[i];
            if (slot == null || slot instanceof Strong) continue;
            Object k = deref(slot);
            if (k == null) { // a key has died: so has the data
                keys[i] = null;
                data = null;
                hasData = false;
                return;
            }
            if (!Sidecar.supports(k)) {
                heapKey = false;
                break;
            }
            heapKey = true;
        }
        if (!heapKey) {
            data = d;
            placed = false;
            register();
            return;
        }
        int heapKeys = 0;
        for (Object slot : keys) {
            if (slot == null || slot instanceof Strong) continue;
            heapKeys++;
            Sidecar sc = Sidecar.of(deref(slot));
            synchronized (sc) {
                if (sc.ephemeronData == null) sc.ephemeronData = new java.util.WeakHashMap<>(2);
                sc.ephemeronData.put(this, d);
            }
        }
        data = null;
        placed = true;
        // held by each key, the data lives while any key does: releaseDeadData drops it when one dies
        if (heapKeys > 1) register();
    }

    /** Removes the data from the keys' sidecars, if it is there. */
    private void unplace() {
        if (!placed) return;
        for (Object slot : keys) {
            if (slot == null || slot instanceof Strong) continue;
            Object k = deref(slot);
            Sidecar sc = k == null ? null : Sidecar.peek(k);
            if (sc == null) continue;
            synchronized (sc) {
                if (sc.ephemeronData != null) sc.ephemeronData.remove(this);
            }
        }
        placed = false;
    }

    public synchronized void setData(Object v) {
        unplace();
        hasData = true;
        place(v);
    }

    public synchronized void unsetData() {
        unplace();
        data = null;
        hasData = false;
    }

    /** The data, or null if unset or if a key has died. */
    public synchronized Object getData() {
        return currentData();
    }

    public void blitKeys(int ofs, Ephemeron dst, int dofs, int len) {
        Object[] copy;
        synchronized (this) {
            copy = java.util.Arrays.copyOfRange(keys, ofs, ofs + len);
        }
        synchronized (dst) {
            Object d = dst.currentData();
            dst.unplace();
            System.arraycopy(copy, 0, dst.keys, dofs, len);
            if (dst.hasData) dst.place(d);
        }
    }

    public void blitData(Ephemeron dst) {
        Object d = getData();
        if (d == null) dst.unsetData();
        else dst.setData(d);
    }

    // ------------------------------------------------------------------ data held by the ephemeron

    /** Ephemerons holding their own data, for {@link #releaseDeadData} (weakly; registered once). */
    private static final java.util.concurrent.ConcurrentLinkedQueue<WeakReference<Ephemeron>> WITH_DATA =
            new java.util.concurrent.ConcurrentLinkedQueue<>();
    private boolean registered;

    private void register() {
        if (!registered) {
            registered = true;
            WITH_DATA.add(new WeakReference<>(this));
        }
    }

    /**
     * After a full collection: drops the data that ephemerons hold themselves once a key died,
     * as OCaml's major GC does, so that it can be collected (and its finalisers run) by the next
     * collection. Returns whether any data was released.
     */
    public static boolean releaseDeadData() {
        boolean released = false;
        for (var it = WITH_DATA.iterator(); it.hasNext(); ) {
            Ephemeron e = it.next().get();
            if (e == null) {
                it.remove();
                continue;
            }
            synchronized (e) {
                if (!e.hasData) {
                    e.registered = false;
                    it.remove();
                } else if (!e.keysAlive()) {
                    e.unplace();
                    e.data = null;
                    e.hasData = false;
                    e.registered = false;
                    it.remove();
                    released = true;
                }
            }
        }
        return released;
    }
}
