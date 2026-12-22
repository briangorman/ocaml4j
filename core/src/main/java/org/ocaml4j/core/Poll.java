package org.ocaml4j.core;

import java.lang.invoke.MethodHandles;
import java.lang.invoke.VarHandle;

/**
 * The flag compiled code tests at its poll points (loop back edges): set when a signal arrives,
 * at the master lock's tick, and when finalisers may be due.
 */
public final class Poll {
    private Poll() {}

    @SuppressWarnings("unused") // through FLAG
    private static boolean requested;
    private static final VarHandle FLAG;

    static {
        try {
            FLAG = MethodHandles.lookup().findStaticVarHandle(Poll.class, "requested", boolean.class);
        } catch (ReflectiveOperationException e) {
            throw new ExceptionInInitializerError(e);
        }
    }

    /** An opaque read: seen by a loop that runs until a signal handler stops it. */
    public static boolean requested() {
        return (boolean) FLAG.getOpaque();
    }

    public static void request() {
        FLAG.setVolatile(true);
    }

    /** Clears the flag before the pending work is done (work arriving meanwhile sets it again). */
    public static void clear() {
        FLAG.setVolatile(false);
    }
}
