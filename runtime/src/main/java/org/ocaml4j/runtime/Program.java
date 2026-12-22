package org.ocaml4j.runtime;

import static org.ocaml4j.core.Opcodes.GRAB;
import static org.ocaml4j.core.Opcodes.RESTART;

import java.util.concurrent.ConcurrentHashMap;

import org.ocaml4j.core.Block;
import org.ocaml4j.core.Closure;
import org.ocaml4j.core.OCamlCaller;
import org.ocaml4j.core.OCamlException;
import org.ocaml4j.core.OCamlFatalError;
import org.ocaml4j.core.OCamlRuntime;
import org.ocaml4j.core.Values;

import com.oracle.truffle.api.CallTarget;
import com.oracle.truffle.api.CompilerDirectives.TruffleBoundary;
import com.oracle.truffle.api.TruffleContext;

/**
 * A loaded program: the runtime state plus one call target per function entry
 * point, created on first call. Also the {@link OCamlCaller} used when Java
 * code calls OCaml closures; Java threads that have not entered the Truffle
 * context enter it for the duration of the call.
 */
public final class Program implements OCamlCaller {
    final OCamlLanguage language;
    final OCamlRuntime rt;
    /** The code when the program was loaded; Dynlink appends fragments (rt.code is current). */
    final int[] code;
    /** The global data array; replaced if Dynlink grows it past its spare capacity. */
    volatile Object[] globals;
    final Fibers fibers = new Fibers(this);
    private final TruffleContext truffleContext;
    private final ConcurrentHashMap<Integer, CallTarget> targets = new ConcurrentHashMap<>();
    private volatile CallTarget main;

    Program(OCamlLanguage language, OCamlRuntime rt, TruffleContext truffleContext) {
        this.language = language;
        this.rt = rt;
        this.code = rt.code;
        this.globals = rt.globals.objects();
        rt.onGlobalsResized = () -> this.globals = rt.globals.objects();
        this.truffleContext = truffleContext;
        rt.setCaller(this);
    }

    /** The call target for the function whose code starts at pc. */
    @TruffleBoundary
    CallTarget target(int pc) {
        CallTarget t = targets.get(pc);
        if (t != null) return t;
        return targets.computeIfAbsent(pc, this::createTarget);
    }

    private CallTarget createTarget(int pc) {
        int[] code = rt.code; // includes fragments added by Dynlink
        if (code[pc] == RESTART) {
            return new RestartRootNode(language, this, pc).getCallTarget();
        }
        int arity = 1;
        int bodyPc = pc;
        if (code[pc] == GRAB) {
            arity = code[pc + 1] + 1;
            bodyPc = pc + 2;
        }
        return new FunctionRootNode(language, this, pc, bodyPc, arity).getCallTarget();
    }

    CallTarget mainTarget() {
        if (main == null) {
            main = new FunctionRootNode(language, this, 0, 0, 0).getCallTarget();
        }
        return main;
    }

    /** Runs the program's top-level code until STOP. */
    @TruffleBoundary
    Object runMain() {
        // An explicit array: call(null, ...) would select the call(Node, Object...) overload.
        return finish(mainTarget().call(new Object[] {null, FunctionRootNode.NO_ARGS}));
    }

    /** Applies a closure from Java code (primitives, callbacks), running tail calls to completion. */
    @Override
    @TruffleBoundary
    public Object apply(Object f, Object... args) {
        if (truffleContext != null && !truffleContext.isEntered()) {
            Object prev = truffleContext.enter(null);
            try {
                return fibers.atCallbackBoundary(() -> applyEntered(f, args));
            } finally {
                truffleContext.leave(null, prev);
            }
        }
        return fibers.atCallbackBoundary(() -> applyEntered(f, args));
    }

    Object applyFiber(Object f, Object... args) {
        return applyEntered(f, args);
    }

    @Override
    public Object currentCallstack(long maxFrames) {
        var frames = fibers.frames(maxFrames);
        if (frames.isEmpty()) return Block.atom(0);
        Object[] slots = new Object[frames.size()];
        for (int i = 0; i < slots.length; i++) slots[i] = (long) frames.get(i);
        return Block.array(0, slots);
    }

    /** Call-depth limits requested for threads created by Thread.create, applied once entered. */
    private static final ThreadLocal<Integer> PENDING_LIMIT = new ThreadLocal<>();

    @Override
    public void prepareThread(long stackBytes) {
        PENDING_LIMIT.set((int) Math.min(Integer.MAX_VALUE, stackBytes / 2048));
    }

    private Object applyEntered(Object f, Object[] args) {
        Integer pending = PENDING_LIMIT.get();
        if (pending != null) {
            PENDING_LIMIT.remove();
            language.callDepth.get().limit = pending;
        }
        if (!(f instanceof Closure c)) {
            throw new OCamlFatalError("apply: not a function: " + Values.debugString(f));
        }
        return finish(target(c.codePc()).call(TailCall.arguments(c, args)));
    }

    Object finish(Object r) {
        while (true) {
            if (r instanceof TailCall tc) {
                r = target(tc.closure().codePc()).call(tc.call);
            } else if (r instanceof FiberResume resume) {
                r = fibers.resume(resume.stack(), resume.function(), resume.argument());
            } else if (r instanceof FiberReperform forward) {
                r = fibers.reperform(forward.effect(), forward.continuation());
                if (forward.extras().length != 0) r = new TailCall((Closure) r, forward.extras());
            } else {
                return r;
            }
        }
    }

    /** Converts any throwable raised while running OCaml code into an OCaml exception, or rethrows it. */
    @TruffleBoundary
    OCamlException toOCamlException(Throwable t) {
        if (t instanceof OCamlException e) return e;
        RuntimeException r = rt.translate(t);
        if (r instanceof OCamlException e) return e;
        throw r;
    }
}
