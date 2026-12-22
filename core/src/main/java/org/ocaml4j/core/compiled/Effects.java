package org.ocaml4j.core.compiled;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Supplier;

import jdk.internal.vm.Continuation;
import jdk.internal.vm.ContinuationScope;

import org.ocaml4j.core.Block;
import org.ocaml4j.core.EffectStack;
import org.ocaml4j.core.OCamlException;
import org.ocaml4j.core.OCamlExit;
import org.ocaml4j.core.Tags;
import org.ocaml4j.core.Values;
import org.ocaml4j.core.prims.EffectPrims;

/**
 * Effect handlers for compiled code (%runstack, %perform, %resume, %reperform): each fiber is a
 * jdk.internal.vm.Continuation, so performing an effect suspends the JVM frames between the
 * perform and its handler, as OCaml 5 suspends a fiber's stack. Needs
 * --add-exports java.base/jdk.internal.vm=ALL-UNNAMED.
 *
 * Handlers run on the parent fiber and are called, not tail called: a handler that resumes the
 * continuation in tail position nests a few JVM frames per resumption (as the effect's handler
 * returns only when the fiber finishes or performs again).
 */
public final class Effects {
    private Effects() {}

    private static final ContinuationScope SCOPE = new ContinuationScope("OCaml fiber");

    private record Suspension(Object effect, Block continuation) {}

    /** A fiber: the continuation running its code, and what to evaluate when it resumes. */
    private static final class Fiber {
        final EffectStack stack;
        /** The fiber whose effect this one re-performed, suspended inside it (for call stacks). */
        Fiber inner;
        Supplier<Object> action;
        Object result;
        final Continuation continuation = new Continuation(SCOPE, () -> result = action.get());

        Fiber(EffectStack stack) {
            this.stack = stack;
        }

        Object run(Supplier<Object> next) {
            action = next;
            try {
                continuation.run();
                return result;
            } finally {
                action = null;
                result = null;
            }
        }

        /** Suspends this fiber with s; returns, inside it, the value it is resumed with. */
        Object suspend(Suspension s, java.util.function.Function<Supplier<Object>, Object> resume) {
            result = s;
            Continuation.yield(SCOPE);
            // the value perform returns in compiled code, or the exception it raises (returned,
            // as compiled code passes exceptions on)
            return resume.apply(action);
        }
    }

    private static final ThreadLocal<Fiber> ACTIVE = new ThreadLocal<>();

    /** %runstack stack f arg: f arg on a new fiber with stack's handlers. */
    public static Object runstack(Object stack, Object f, Object arg) {
        return run((EffectStack) stack, () -> Rt.trampolined(() -> Rt.apply1(f, arg)));
    }

    /** %resume stack f arg last_fiber: continues a fiber with f arg evaluated inside it. */
    public static Object resume(Object stack, Object f, Object arg, Object lastFiber) {
        if (!(stack instanceof EffectStack s)) {
            throw new OCamlException(Rt.rt.namedValues.get("Effect.Continuation_already_resumed"));
        }
        return run(s, () -> Rt.trampolined(() -> Rt.apply1(f, arg)));
    }

    private static Object run(EffectStack stack, Supplier<Object> action) {
        Fiber previous = ACTIVE.get();
        Fiber fiber = (Fiber) stack.suspended;
        if (fiber == null) {
            fiber = new Fiber(stack);
            stack.suspended = fiber;
        }
        Object result;
        ACTIVE.set(fiber);
        try {
            result = fiber.run(action);
        } catch (OCamlExit | Error e) {
            restore(previous);
            throw e;
        } catch (RuntimeException e) {
            restore(previous);
            Object exn = Rt.exn(e); // records the backtrace
            return handle(() -> Rt.apply1(stack.exnc, exn));
        }
        restore(previous);
        if (result instanceof OCamlException e) { // the fiber's code raised (returned it)
            Object exn = Rt.exn(e);
            return handle(() -> Rt.apply1(stack.exnc, exn));
        }
        if (result instanceof Suspension s) {
            return handle(() -> Rt.apply3(stack.effc, s.effect(), s.continuation(), Values.UNIT));
        }
        Object value = result;
        return handle(() -> Rt.apply1(stack.retc, value));
    }

    /**
     * Calls a handler, which OCaml does in tail position (the fiber's frame is gone): a tail call
     * (TailCall), so that a handler resuming its continuation in tail position, once per effect
     * of a long-running fiber, runs in bounded stack.
     */
    private static Object handle(Supplier<Object> handler) {
        if (Rt.tailDue()) throw new TailCall(handler);
        return handler.get();
    }

    private static void restore(Fiber previous) {
        if (previous == null) ACTIVE.remove();
        else ACTIVE.set(previous);
    }

    /** %perform effect: suspends the current fiber; its handler gets the effect and a continuation. */
    public static Object perform(Object effect) {
        Fiber fiber = ACTIVE.get();
        if (fiber == null) throw unhandled(effect);
        Block continuation = Block.of(Tags.CONT, fiber.stack, Values.UNIT);
        fiber.inner = null;
        return fiber.suspend(new Suspension(effect, continuation), Supplier::get);
    }

    /**
     * %reperform effect continuation last_fiber: a handler that does not handle the effect passes
     * it to the enclosing one; resuming the continuation resumes both fibers.
     */
    public static Object reperform(Object effect, Object cont, Object lastFiber) {
        Block continuation = (Block) cont;
        EffectStack inner = (EffectStack) EffectPrims.take(continuation);
        Fiber outer = ACTIVE.get();
        if (outer == null) return run(inner, () -> { throw unhandled(effect); });
        continuation.set(0, outer.stack);
        outer.inner = (Fiber) inner.suspended;
        return outer.suspend(new Suspension(effect, continuation), action -> Rt.trampolined(() -> run(inner, action)));
    }

    /**
     * caml_get_continuation_callstack: the frames of a suspended continuation's fibers, innermost
     * first (a re-performed effect's continuation spans several).
     */
    public static Object callstack(EffectStack stack, long max) {
        List<Fiber> chain = new ArrayList<>();
        for (Fiber f = (Fiber) stack.suspended; f != null; f = f.inner) chain.add(f);
        List<Object> slots = new ArrayList<>();
        for (int i = chain.size() - 1; i >= 0; i--) {
            Backtraces.addSlots(slots, chain.get(i).continuation.getStackTrace(), max);
        }
        return Backtraces.toBlock(slots);
    }

    private static RuntimeException unhandled(Object effect) {
        Object constructor = Rt.rt.namedValues.get("Effect.Unhandled");
        if (constructor == null) {
            Rt.rt.io.writeStderr("Fatal error: exception Effect.Unhandled\n");
            return new OCamlExit(2);
        }
        return new OCamlException(Block.of(0, constructor, effect));
    }
}
