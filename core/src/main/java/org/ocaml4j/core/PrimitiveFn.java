package org.ocaml4j.core;

import java.lang.invoke.MethodHandle;

/** A bound primitive, callable with its arguments as an array. */
public final class PrimitiveFn {
    public final String name;
    public final int arity;
    private final MethodHandle spread;
    /** The Java member, for a typed binding's primitive (jvm:...), else null. */
    public final JavaMember javaMember;
    /** The runtime whose master lock this primitive releases while it runs, if it can block. */
    private OCamlRuntime blockingIn;

    PrimitiveFn(String name, int arity, MethodHandle spread) {
        this(name, arity, spread, null);
    }

    PrimitiveFn(String name, int arity, MethodHandle spread, JavaMember javaMember) {
        this.name = name;
        this.arity = arity;
        this.spread = spread;
        this.javaMember = javaMember;
    }

    /** Marks this primitive as one that releases rt's master lock while it runs (MasterLock.isBlocking). */
    PrimitiveFn blockingIn(OCamlRuntime rt) {
        if (MasterLock.ENABLED && MasterLock.isBlocking(name)) blockingIn = rt;
        return this;
    }

    public Object call(Object[] args) {
        OCamlRuntime rt = blockingIn;
        if (rt != null && MasterLock.anyActive()) return MasterLock.blocking(rt, this, args);
        return invoke(args);
    }

    Object invoke(Object[] args) {
        try {
            return (Object) spread.invokeExact(args);
        } catch (RuntimeException | Error e) {
            throw e;
        } catch (Throwable t) {
            throw new OCamlFatalError("primitive " + name + " failed", t);
        }
    }

    @Override
    public String toString() {
        return name + "/" + arity;
    }
}
