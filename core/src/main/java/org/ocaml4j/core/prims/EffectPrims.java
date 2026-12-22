package org.ocaml4j.core.prims;

import org.ocaml4j.core.Block;
import org.ocaml4j.core.EffectStack;
import org.ocaml4j.core.OCamlException;
import org.ocaml4j.core.OCamlRuntime;
import org.ocaml4j.core.Primitive;
import org.ocaml4j.core.Values;

public final class EffectPrims {
    private EffectPrims() {}

    @Primitive("caml_alloc_stack")
    public static Object allocate(Object retc, Object exnc, Object effc) {
        return new EffectStack(retc, exnc, effc);
    }

    @Primitive("caml_continuation_use_noexc")
    public static Object take(Object value) {
        Block continuation = (Block) value;
        synchronized (continuation) {
            Object stack = continuation.get(0);
            continuation.set(0, Values.UNIT);
            return stack;
        }
    }

    @Primitive("caml_continuation_use_and_update_handler_noexc")
    public static Object takeAndUpdate(Object value, Object retc, Object exnc, Object effc) {
        Object taken = take(value);
        if (taken instanceof EffectStack stack) {
            stack.retc = retc;
            stack.exnc = exnc;
            stack.effc = effc;
        }
        return taken;
    }

    @Primitive("caml_get_continuation_callstack")
    public static Object callstack(OCamlRuntime rt, Object value, Object maximum) {
        Block continuation = (Block) value;
        synchronized (continuation) {
            if (!(continuation.get(0) instanceof EffectStack stack)) {
                throw new OCamlException(rt.namedValues.get("Effect.Continuation_already_resumed"));
            }
            if (org.ocaml4j.core.compiled.Backtraces.active) {
                return org.ocaml4j.core.compiled.Effects.callstack(stack, (Long) maximum);
            }
            int count = (int) Math.clamp((Long) maximum, 0, stack.callstack.length);
            if (count == 0) return Block.atom(0);
            Object[] frames = new Object[count];
            for (int i = 0; i < count; i++) frames[i] = (long) stack.callstack[i];
            return Block.array(0, frames);
        }
    }
}
