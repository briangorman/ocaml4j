package org.ocaml4j.core;

/** An effect handler and its suspended stack, whose representation is owned by the interpreter. */
public final class EffectStack {
    public Object retc;
    public Object exnc;
    public Object effc;
    public Object suspended;
    public int[] callstack = {};

    public EffectStack(Object retc, Object exnc, Object effc) {
        this.retc = retc;
        this.exnc = exnc;
        this.effc = effc;
    }
}
