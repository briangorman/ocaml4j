package org.ocaml4j.runtime;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.function.Function;
import java.util.function.Supplier;

import com.oracle.truffle.api.RootCallTarget;
import com.oracle.truffle.api.Truffle;
import com.oracle.truffle.api.frame.Frame;
import com.oracle.truffle.api.frame.FrameInstance.FrameAccess;

import org.ocaml4j.core.Block;
import org.ocaml4j.core.Closure;
import org.ocaml4j.core.EffectStack;
import org.ocaml4j.core.OCamlException;
import org.ocaml4j.core.OCamlExit;
import org.ocaml4j.core.Tags;
import org.ocaml4j.core.Values;
import org.ocaml4j.core.prims.EffectPrims;

final class Fibers {
    record Suspension(Object effect, Block continuation) {}

    private record Active(EffectStack stack, FiberBackend backend, CallDepth depth) {}

    private final Program program;
    private final ThreadLocal<Active> active = new ThreadLocal<>();

    Fibers(Program program) {
        this.program = program;
    }

    Object atCallbackBoundary(Supplier<Object> action) {
        Active previous = active.get();
        if (previous == null) return action.get();
        CallDepth threadDepth = program.language.callDepth.get();
        active.remove();
        threadDepth.current = threadDepth;
        try {
            return action.get();
        } finally {
            active.set(previous);
            threadDepth.current = previous.depth();
        }
    }

    Object resume(Object value, Object fn, Object arg) {
        if (!(value instanceof EffectStack stack)) {
            throw new OCamlException(program.rt.namedValues.get("Effect.Continuation_already_resumed"));
        }
        return run(stack, () -> program.applyFiber(fn, arg));
    }

    private Object run(EffectStack stack, Supplier<Object> action) {
        Active previous = active.get();
        CallDepth threadDepth = program.language.callDepth.get();
        CallDepth previousDepth = threadDepth.current;
        Active fiber = (Active) stack.suspended;
        if (fiber == null) {
            CallDepth depth = new CallDepth();
            depth.limit = previousDepth.limit;
            depth.wordLimit = previousDepth.wordLimit;
            fiber = new Active(stack, newBackend(), depth);
            stack.suspended = fiber;
        }
        Object result;
        OCamlException failure = null;
        active.set(fiber);
        threadDepth.current = fiber.depth();
        try {
            result = fiber.backend().run(() -> program.finish(action.get()));
        } catch (OCamlException ex) {
            result = null;
            failure = ex;
        } finally {
            threadDepth.current = previousDepth;
            if (previous == null) active.remove();
            else active.set(previous);
        }
        if (failure != null) return new TailCall((Closure) stack.exnc, new Object[] {failure.value});
        if (result instanceof Suspension suspended) {
            return new TailCall((Closure) stack.effc,
                    new Object[] {suspended.effect(), suspended.continuation(), Values.UNIT});
        }
        return new TailCall((Closure) stack.retc, new Object[] {result});
    }

    Object perform(Object effect) {
        Active fiber = active.get();
        if (fiber == null) throw unhandled(effect);
        fiber.stack().callstack = new int[0];
        Block continuation = Block.of(Tags.CONT, fiber.stack(), Values.UNIT);
        return suspend(fiber, new Suspension(effect, continuation), Supplier::get);
    }

    Object reperform(Object effect, Block continuation) {
        EffectStack inner = (EffectStack) EffectPrims.take(continuation);
        Active outer = active.get();
        if (outer == null) {
            return program.finish(run(inner, () -> { throw unhandled(effect); }));
        }
        outer.stack().callstack = inner.callstack;
        continuation.set(0, outer.stack());
        return suspend(outer, new Suspension(effect, continuation),
                action -> program.finish(run(inner, action)));
    }

    private Object suspend(Active fiber, Suspension suspension, Function<Supplier<Object>, Object> resume) {
        if (fiber.backend() instanceof ContinuationFiberBackend) {
            appendFrames(suspension, frames(fiber.depth().depth));
        }
        return fiber.backend().suspend(suspension, resume);
    }

    List<Integer> frames(long maxFrames) {
        List<Integer> frames = new ArrayList<>();
        if (maxFrames <= 0) return frames;
        Truffle.getRuntime().iterateFrames(frame -> {
            if (frame.getCallTarget() instanceof RootCallTarget target) {
                if (target.getRootNode() instanceof FunctionRootNode root && root.program() == program) {
                    int pc = root.savedPc(frame.getFrame(FrameAccess.READ_ONLY));
                    if (pc >= 0) frames.add(pc); // -1: a direct tail call, no frame on ocamlrun
                } else if (target.getRootNode() instanceof ReplayRootNode replay
                        && replay.function().program() == program) {
                    Frame saved = (Frame) frame.getFrame(FrameAccess.READ_ONLY).getArguments()[0];
                    frames.add(replay.function().savedPc(saved));
                }
            }
            return frames.size() >= maxFrames ? Boolean.TRUE : null;
        });
        return frames;
    }

    static void appendFrames(Suspension suspension, List<Integer> frames) {
        EffectStack stack = (EffectStack) suspension.continuation().get(0);
        int offset = stack.callstack.length;
        stack.callstack = Arrays.copyOf(stack.callstack, offset + frames.size());
        for (int i = 0; i < frames.size(); i++) stack.callstack[offset + i] = frames.get(i);
    }

    private FiberBackend newBackend() {
        if (!"unwind".equals(System.getProperty("ocamlj.fibers"))
                && Object.class.getModule().isExported("jdk.internal.vm", Fibers.class.getModule())) {
            return new ContinuationFiberBackend();
        }
        return new UnwindFiberBackend(program);
    }

    private OCamlException unhandled(Object effect) {
        Object constructor = program.rt.namedValues.get("Effect.Unhandled");
        if (constructor == null) {
            program.rt.io.writeStderr("Fatal error: exception Effect.Unhandled\n");
            throw new OCamlExit(2);
        }
        return new OCamlException(Block.of(0, constructor, effect));
    }
}
