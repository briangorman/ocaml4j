package org.ocaml4j.core.capi;

import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Java objects that C sees only as opaque values (closures, Java references,
 * channels, ...), by id. Handles created for one stub call are released when
 * the call ends unless a global root pinned them.
 */
final class Handles {
    private static final ConcurrentHashMap<Long, Object> TABLE = new ConcurrentHashMap<>();
    private static final AtomicLong NEXT = new AtomicLong(1);

    private Handles() {}

    static long add(Object o) {
        long id = NEXT.getAndIncrement();
        TABLE.put(id, o);
        return id;
    }

    static Object get(long id) {
        Object o = TABLE.get(id);
        if (o == null) throw new IllegalStateException("capi: stale handle " + id);
        return o;
    }

    static void release(long id) {
        TABLE.remove(id);
    }
}
