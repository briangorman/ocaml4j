package org.ocaml4j.runtime;

import static org.ocaml4j.core.Opcodes.*;

import java.util.Arrays;
import java.util.function.Supplier;

import org.ocaml4j.core.MasterLock;
import org.ocaml4j.core.Block;
import org.ocaml4j.core.Block1;
import org.ocaml4j.core.Block2;
import org.ocaml4j.core.Block3;
import org.ocaml4j.core.Closure;
import org.ocaml4j.core.ClosureBlock;
import org.ocaml4j.core.CodePointer;
import org.ocaml4j.core.FloatBlock;
import org.ocaml4j.core.MlError;
import org.ocaml4j.core.MlString;
import org.ocaml4j.core.OCamlException;
import org.ocaml4j.core.OCamlExit;
import org.ocaml4j.core.OCamlFatalError;
import org.ocaml4j.core.Tags;
import org.ocaml4j.core.Values;

import com.oracle.truffle.api.CallTarget;
import com.oracle.truffle.api.CompilerAsserts;
import com.oracle.truffle.api.CompilerDirectives;
import com.oracle.truffle.api.CompilerDirectives.CompilationFinal;
import com.oracle.truffle.api.CompilerDirectives.TruffleBoundary;
import com.oracle.truffle.api.frame.FrameDescriptor;
import com.oracle.truffle.api.frame.FrameSlotKind;
import com.oracle.truffle.api.frame.VirtualFrame;
import com.oracle.truffle.api.frame.MaterializedFrame;
import com.oracle.truffle.api.nodes.BytecodeOSRNode;
import com.oracle.truffle.api.nodes.ExplodeLoop;
import com.oracle.truffle.api.nodes.Node;
import com.oracle.truffle.api.nodes.RootNode;

/**
 * One OCaml function (or the program's top-level code), executed by a
 * bytecode dispatch loop that Graal partially evaluates
 * ({@link ExplodeLoop.LoopExplosionKind#MERGE_EXPLODE}): the instruction
 * pointer and the operand-stack depth are compilation constants at every
 * instruction, so the operand stack becomes plain values in compiled code.
 *
 * <p>Arguments: {@code [Closure env, arg1, ..., argN]} (one array per call, see TailCall). The frame starts with the
 * function's {@code arity} arguments (first argument on top); arguments beyond
 * the arity are kept aside in {@code extras} and applied to the result when
 * the function returns, as the C interpreter does with extra_args. Fewer
 * arguments than the arity yields a partial application closure.
 *
 * <p>Returns the result or a {@link TailCall}: self tail calls
 * restart the loop in place; other tail calls go to the caller's trampoline.
 */
final class FunctionRootNode extends RootNode implements OCamlRoot, BytecodeOSRNode {
    static final Object[] NO_ARGS = new Object[0];
    /** -Docamlj.unboxedSlots=false: every function keeps boxed values in its frame (measurements). */
    private static final boolean UNBOXED_SLOTS = !"false".equals(System.getProperty("ocamlj.unboxedSlots"));
    /** -Docamlj.plainInterpreter=false: uncompiled calls also run the frame-based loop (measurements). */
    private static final boolean PLAIN_INTERPRETER = !"false".equals(System.getProperty("ocamlj.plainInterpreter"));

    private final Program program;
    private final OCamlLanguage language;
    @CompilationFinal(dimensions = 1) private final int[] code;
    private final Object[] globals;
    private final int entryPc;
    private final int bodyPc;
    private final int arity;

    // Per-instruction facts from FunctionAnalysis, indexed by pc - base.
    private final int base;
    @CompilationFinal(dimensions = 1) private final int[] depthAt;
    @CompilationFinal(dimensions = 1) private final int[] handlerPcAt;
    @CompilationFinal(dimensions = 1) private final int[] handlerDepthAt;
    @CompilationFinal(dimensions = 1) private final int[] siteAt;
    /** For each PUSH_RETADDR, the return address it pushes (null elsewhere). */
    @CompilationFinal(dimensions = 1) private final ReturnAddress[] returnAddresses;
    @CompilationFinal(dimensions = 1) private final boolean[] loopHeaders;
    @CompilationFinal private volatile Object osrMetadata;
    private final boolean unboxedSlots;
    /** Runs uncompiled calls in {@link #interpret} (see there). */
    private final boolean plainInterpreter;
    private final int maxDepth;
    /**
     * Stack words a call counts (CallDepth.words) against OCAMLRUNPARAM's l: for a frame of more than
     * LARGE_FRAME slots, its slots and ocamlrun's 3 words of frame; 0 for the others, which only the
     * call limit bounds, so that the common call path pays nothing for it (counting every call's
     * words cost 10-30% on fib and bdd). misc/pr7168 recurses through frames of 300 locals.
     */
    private final int frameWords;
    private static final int LARGE_FRAME = 64;
    private volatile CallTarget replayTarget;

    @Children private final Node[] sites;

    // Frame slots.
    private static final int ACCU = 0;
    private static final int ENV = 1;
    private static final int EXTRAS = 2;
    private static final int SAVED_PC = 3;
    private static final int STACK0 = 4;

    /**
     * The return address of the call this frame is in, or -1 if the call is a direct tail call
     * (APPTERM): ocamlrun has no frame for it, so call stacks and captured continuations skip it.
     */
    int savedPc(com.oracle.truffle.api.frame.Frame frame) {
        int pc = frame.getInt(SAVED_PC);
        if (isTailCall(code[pc])) return -1;
        return callerPc(pc);
    }

    private int callerPc(int pc) {
        return pc + 1 + FunctionAnalysis.operandCount(code, pc);
    }

    private void st(VirtualFrame frame, int i, Object v) {
        store(frame, STACK0 + i, v);
    }

    /**
     * Clears popped operand-stack slots [from, to): OCaml's GC does not scan above the stack
     * pointer, so a popped value must not stay reachable from the frame (weak pointers, finalisers).
     * In compiled code these stores to dead slots are removed.
     */
    private void clear(VirtualFrame frame, int from, int to) {
        for (int i = from; i < to; i++) {
            if (!unboxedSlots) {
                frame.setObject(STACK0 + i, null);
            } else {
                // Keep the slot's kind (see load): a long holds no reference, so it can stay.
                FrameSlotKind kind = frame.getFrameDescriptor().getSlotKind(STACK0 + i);
                if (kind == FrameSlotKind.Object) frame.setObject(STACK0 + i, null);
                else if (kind != FrameSlotKind.Long) frame.clear(STACK0 + i);
            }
        }
    }

    private Object ld(VirtualFrame frame, int i) {
        return load(frame, STACK0 + i);
    }

    /*
     * Value slots of functions with loops (unboxedSlots) speculate on their kind, which compiled
     * code reads as a constant from the frame descriptor: a slot starts Illegal, becomes Long while
     * it only ever holds ints, and becomes Object (for good) on the first other value, which
     * invalidates the compiled code. Without the speculation every access branched on the slot's
     * run-time tag, and functions mixing ints with floats or blocks compiled to huge code.
     */
    private Object load(VirtualFrame frame, int slot) {
        if (!unboxedSlots) return frame.getObject(slot);
        FrameSlotKind kind = frame.getFrameDescriptor().getSlotKind(slot);
        if (kind == FrameSlotKind.Long) {
            if (frame.isLong(slot)) return frame.getLong(slot);
        } else if (kind == FrameSlotKind.Object) {
            if (frame.isObject(slot)) return frame.getObject(slot);
        }
        // A cleared slot, or one written before its kind changed: rare, so not compiled.
        CompilerDirectives.transferToInterpreter();
        return frame.getValue(slot);
    }

    private void store(VirtualFrame frame, int slot, Object value) {
        if (!unboxedSlots) {
            frame.setObject(slot, value);
            return;
        }
        FrameDescriptor fd = frame.getFrameDescriptor();
        FrameSlotKind kind = fd.getSlotKind(slot);
        if (kind == FrameSlotKind.Long) {
            if (value instanceof Long number) {
                frame.setLong(slot, number);
                return;
            }
            CompilerDirectives.transferToInterpreterAndInvalidate();
            fd.setSlotKind(slot, FrameSlotKind.Object);
        } else if (kind != FrameSlotKind.Object) {
            CompilerDirectives.transferToInterpreterAndInvalidate();
            if (value instanceof Long number) {
                fd.setSlotKind(slot, FrameSlotKind.Long);
                frame.setLong(slot, number);
                return;
            }
            fd.setSlotKind(slot, FrameSlotKind.Object);
        }
        frame.setObject(slot, value);
    }

    private void storeInt(VirtualFrame frame, long value) {
        store(frame, ACCU, value);
    }

    private long loadInt(VirtualFrame frame, int slot) {
        if (unboxedSlots && frame.getFrameDescriptor().getSlotKind(slot) == FrameSlotKind.Long && frame.isLong(slot)) {
            return frame.getLong(slot);
        }
        return l(load(frame, slot));
    }

    private static FrameDescriptor descriptor(int stackSize, boolean unboxed) {
        FrameSlotKind valueKind = unboxed ? FrameSlotKind.Illegal : FrameSlotKind.Object;
        FrameDescriptor.Builder b = FrameDescriptor.newBuilder();
        b.addSlot(valueKind, null, null); // accumulator
        b.addSlots(SAVED_PC - 1, FrameSlotKind.Object);
        b.addSlot(FrameSlotKind.Int, null, null);
        b.addSlots(stackSize, valueKind);
        return b.build();
    }

    FunctionRootNode(OCamlLanguage language, Program program, int entryPc, int bodyPc, int arity) {
        this(language, program, entryPc, bodyPc, arity, FunctionAnalysis.analyze(program.rt.code, bodyPc, arity));
    }

    private FunctionRootNode(OCamlLanguage language, Program program, int entryPc, int bodyPc, int arity,
                             FunctionAnalysis a) {
        this(language, program, entryPc, bodyPc, arity, a, loopHeaders(program.rt.code, a));
    }

    private FunctionRootNode(OCamlLanguage language, Program program, int entryPc, int bodyPc, int arity,
                             FunctionAnalysis a, boolean[] loopHeaders) {
        super(language, descriptor(a.maxDepth, UNBOXED_SLOTS && hasLoopHeader(loopHeaders)));
        this.program = program;
        this.language = language;
        this.code = program.rt.code; // the current code, including Dynlink fragments
        this.globals = program.globals;
        this.entryPc = entryPc;
        this.bodyPc = bodyPc;
        this.arity = arity;
        this.base = a.base;
        this.depthAt = a.depth;
        this.handlerPcAt = a.handlerPc;
        this.handlerDepthAt = a.handlerDepth;
        this.siteAt = a.siteIndex;
        this.returnAddresses = new ReturnAddress[a.depth.length];
        for (int i = 0; i < a.depth.length; i++) {
            int at = a.base + i;
            if (a.depth[i] >= 0 && code[at] == PUSH_RETADDR) returnAddresses[i] = new ReturnAddress(at + 1 + code[at + 1]);
        }
        this.loopHeaders = loopHeaders;
        // Use primitive slots in loops where values stay in the interpreter frame.
        // Call-heavy functions exchange boxed values at their call boundaries.
        this.unboxedSlots = UNBOXED_SLOTS && hasLoopHeader(loopHeaders);
        this.plainInterpreter = PLAIN_INTERPRETER && !unboxedSlots;
        this.maxDepth = a.maxDepth;
        this.frameWords = a.maxDepth > LARGE_FRAME ? a.maxDepth + 3 : 0;
        this.sites = new Node[a.siteKinds.length];
        int primSite = 0;
        for (int pc = a.base; pc < a.base + a.depth.length; pc++) {
            int s = a.siteIndex[pc - a.base];
            if (s < 0) continue;
            if (a.siteKinds[s] == FunctionAnalysis.SITE_APPLY) {
                sites[s] = new ApplyNode();
            } else if (a.siteKinds[s] == FunctionAnalysis.SITE_TAIL) {
                sites[s] = ApplyNodeFactory.DispatchNodeGen.create();
            } else if (a.siteKinds[s] == FunctionAnalysis.SITE_METHOD) {
                sites[s] = MethodLookupNodeGen.create();
            } else {
                int op = code[pc];
                int primIndex = op == C_CALLN ? code[pc + 2] : code[pc + 1];
                sites[s] = new PrimitiveNode(primIndex);
                primSite++;
            }
        }
    }

    private static boolean hasLoopHeader(boolean[] headers) {
        for (boolean header : headers) if (header) return true;
        return false;
    }

    private static boolean[] loopHeaders(int[] code, FunctionAnalysis analysis) {
        boolean[] headers = new boolean[analysis.depth.length];
        for (int i = 0; i < analysis.depth.length; i++) {
            if (analysis.depth[i] < 0) continue;
            int pc = analysis.base + i;
            int target = switch (code[pc]) {
                case BRANCH, BRANCHIF, BRANCHIFNOT -> pc + 1 + code[pc + 1];
                case BEQ, BNEQ, BLTINT, BLEINT, BGTINT, BGEINT, BULTINT, BUGEINT -> pc + 2 + code[pc + 2];
                default -> pc + 1;
            };
            if (target <= pc) headers[target - analysis.base] = true;
        }
        return headers;
    }

    @Override
    public boolean isCloningAllowed() {
        return entryPc != 0;
    }

    @Override
    protected boolean isCloneUninitializedSupported() {
        return true;
    }

    @Override
    protected RootNode cloneUninitialized() {
        return new FunctionRootNode(language, program, entryPc, bodyPc, arity);
    }

    @Override
    public Object getOSRMetadata() {
        return osrMetadata;
    }

    @Override
    public void setOSRMetadata(Object metadata) {
        osrMetadata = metadata;
    }

    @Override
    public Object executeOSR(VirtualFrame frame, int target, Object state) {
        return dispatch(frame, NO_ARGS, target);
    }

    @Override
    public Program program() {
        return program;
    }

    @Override
    public String getName() {
        return entryPc == 0 ? "ocaml-toplevel" : "ocaml-fun@" + entryPc;
    }

    @Override
    public String toString() {
        return getName();
    }

    @Override
    public Object execute(VirtualFrame frame) {
        Object[] args = frame.getArguments(); // [env, arg1, ..., argN]
        Closure env = (Closure) args[0];
        if (args.length - 1 < arity) {
            return partialApplication(env, args);
        }
        CallDepth d = callDepth();
        boolean raiseByValue = d.raiseByValue;
        d.raiseByValue = false;
        if (++d.depth > d.limit) {
            d.depth--;
            throw stackOverflow();
        }
        if (frameWords != 0 && (d.words += frameWords) > d.wordLimit) {
            d.depth--;
            d.words -= frameWords;
            throw stackOverflow();
        }
        try {
            if (CompilerDirectives.inInterpreter() && plainInterpreter) return interpret(frame, env, args, d, raiseByValue);
            return run(frame, env, args);
        } finally {
            d.depth--;
            if (frameWords != 0) d.words -= frameWords;
        }
    }

    @TruffleBoundary
    private RuntimeException stackOverflow() {
        return program.rt.toOCaml(MlError.stackOverflow());
    }

    private CallDepth callDepth() {
        return language.callDepth.get().current;
    }

    /** Fewer arguments than the arity: build the closure a GRAB would build. args: [env, args...]. */
    private Object partialApplication(Closure env, Object[] call) {
        Object[] args = Arrays.copyOfRange(call, 1, call.length);
        Object[] f = new Object[args.length + 3];
        f[0] = new CodePointer(entryPc - 1); // the RESTART instruction before GRAB
        f[1] = Closure.closinfo(0, 2);
        f[2] = env;
        System.arraycopy(args, 0, f, 3, args.length);
        return new ClosureBlock(f, 1).closures[0];
    }

    /** The arguments of a call ([f, args...]) beyond the arity. */
    private static Object[] extrasOf(Object[] call, int arity) {
        if (call.length - 1 == arity) return NO_ARGS;
        return Arrays.copyOfRange(call, 1 + arity, call.length);
    }

    private static long l(Object v) {
        return (Long) v;
    }

    private static Object getField(Object v, int i) {
        if (v instanceof Block b) return b.get(i);
        return genericField(v, i);
    }

    @TruffleBoundary
    private static Object genericField(Object v, int i) {
        return Values.field(v, i);
    }

    private static void setField(Object v, int i, Object x) {
        if (v instanceof Block b) {
            b.set(i, x);
        } else {
            genericSetField(v, i, x);
        }
    }

    @TruffleBoundary
    private static void genericSetField(Object v, int i, Object x) {
        Values.setField(v, i, x);
    }

    private static int tagOf(Object v) {
        if (v instanceof Block b) return b.tag;
        return genericTag(v);
    }

    @TruffleBoundary
    private static int genericTag(Object v) {
        return Values.tagOf(v);
    }

    @TruffleBoundary
    private static long genericSize(Object v) {
        return Values.sizeOf(v);
    }

    @TruffleBoundary
    private static RuntimeException unsupported(String what) {
        return new OCamlFatalError(what);
    }

    private int idx(int pc) {
        return pc - base;
    }

    private Object run(VirtualFrame frame, Closure env0, Object[] args0) {
        // All interpreter state except pc lives in frame slots: MERGE_EXPLODE can only merge
        // paths whose Java locals agree, and pc is the only local carried between iterations.
        frame.setObject(ENV, env0);
        frame.setObject(EXTRAS, extrasOf(args0, arity));
        store(frame, ACCU, Values.UNIT);
        // MERGE_EXPLODE allows a single top-level loop, so copying the arguments into
        // the frame is a pseudo-instruction at pc -1 inside the dispatch loop.
        return dispatch(frame, args0, -1);
    }

    /**
     * The interpreter for uncompiled calls. {@link #dispatch} is written for partial evaluation:
     * all its state is in frame slots, which compiled code keeps in registers, but which the
     * interpreter accesses through the frame's tag checks on every instruction (about half the
     * time of cold code such as the compiler). This loop keeps the same state in Java locals and
     * the operand stack in a plain array, and is never partially evaluated (the call is behind
     * {@link CompilerDirectives#inInterpreter}). Compiled calls still run {@link #dispatch}.
     *
     * <p>Only functions without loops use it: functions with loops have speculating slot kinds
     * (see load) that only the frame-based loop records, and need OSR from the frame. Rare
     * instructions (effects) and direct tail calls copy the state into the frame ({@link #spill})
     * and continue the call in {@link #dispatch}. So do captured continuations and backtraces,
     * which read the frame. The frame's SAVED_PC is kept up to date at calls, as there.
     */
    private Object interpret(VirtualFrame frame, Closure env0, Object[] args0, CallDepth d, boolean raiseByValue) {
        final int[] code = this.code;
        final Object[] g = globals;
        final int[] depth = depthAt;
        final int base = this.base;
        final Object[] s = new Object[maxDepth];
        Closure env = env0;
        Object[] extras = extrasOf(args0, arity);
        for (int i = 0; i < arity; i++) s[arity - 1 - i] = args0[i + 1];
        Object accu = Values.UNIT;
        int pc = bodyPc;
        while (true) {
            final int curPc = pc;
            final int sp = depth[pc - base];
            final int op = code[pc];
            OCamlException raised;
            try {
                switch (op) {
                    case ACC0: accu = s[sp - 1]; pc += 1; continue;
                    case ACC1: accu = s[sp - 2]; pc += 1; continue;
                    case ACC2: accu = s[sp - 3]; pc += 1; continue;
                    case ACC3: accu = s[sp - 4]; pc += 1; continue;
                    case ACC4: accu = s[sp - 5]; pc += 1; continue;
                    case ACC5: accu = s[sp - 6]; pc += 1; continue;
                    case ACC6: accu = s[sp - 7]; pc += 1; continue;
                    case ACC7: accu = s[sp - 8]; pc += 1; continue;
                    case ACC: accu = s[sp - 1 - code[pc + 1]]; pc += 2; continue;
                    case PUSH:
                    case PUSHACC0: s[sp] = accu; pc += 1; continue;
                    case PUSHACC1: s[sp] = accu; accu = s[sp - 1]; pc += 1; continue;
                    case PUSHACC2: s[sp] = accu; accu = s[sp - 2]; pc += 1; continue;
                    case PUSHACC3: s[sp] = accu; accu = s[sp - 3]; pc += 1; continue;
                    case PUSHACC4: s[sp] = accu; accu = s[sp - 4]; pc += 1; continue;
                    case PUSHACC5: s[sp] = accu; accu = s[sp - 5]; pc += 1; continue;
                    case PUSHACC6: s[sp] = accu; accu = s[sp - 6]; pc += 1; continue;
                    case PUSHACC7: s[sp] = accu; accu = s[sp - 7]; pc += 1; continue;
                    case PUSHACC: s[sp] = accu; accu = s[sp - code[pc + 1]]; pc += 2; continue;
                    case POP: nul(s, sp - code[pc + 1], sp); pc += 2; continue;
                    case ASSIGN: s[sp - 1 - code[pc + 1]] = accu; accu = Values.UNIT; pc += 2; continue;

                    case ENVACC1: accu = env.field(1); pc += 1; continue;
                    case ENVACC2: accu = env.field(2); pc += 1; continue;
                    case ENVACC3: accu = env.field(3); pc += 1; continue;
                    case ENVACC4: accu = env.field(4); pc += 1; continue;
                    case ENVACC: accu = env.field(code[pc + 1]); pc += 2; continue;
                    case PUSHENVACC1: s[sp] = accu; accu = env.field(1); pc += 1; continue;
                    case PUSHENVACC2: s[sp] = accu; accu = env.field(2); pc += 1; continue;
                    case PUSHENVACC3: s[sp] = accu; accu = env.field(3); pc += 1; continue;
                    case PUSHENVACC4: s[sp] = accu; accu = env.field(4); pc += 1; continue;
                    case PUSHENVACC: s[sp] = accu; accu = env.field(code[pc + 1]); pc += 2; continue;

                    case PUSH_RETADDR:
                        s[sp] = returnAddresses[curPc - base];
                        s[sp + 1] = Values.UNIT;
                        s[sp + 2] = Values.UNIT;
                        pc += 2;
                        continue;
                    case APPLY: {
                        int n = code[pc + 1];
                        Object[] a = new Object[n + 1];
                        a[0] = accu;
                        for (int i = 0; i < n; i++) a[i + 1] = s[sp - 1 - i];
                        nul(s, sp - n - 3, sp);
                        frame.setInt(SAVED_PC, curPc);
                        accu = ((ApplyNode) sites[siteAt[curPc - base]]).executeInterpreted(a, d);
                        if (accu instanceof OCamlException) break;
                        pc += 2;
                        continue;
                    }
                    case APPLY1: {
                        Object[] a = {accu, s[sp - 1]};
                        s[sp - 1] = null;
                        frame.setInt(SAVED_PC, curPc);
                        accu = ((ApplyNode) sites[siteAt[curPc - base]]).executeInterpreted(a, d);
                        if (accu instanceof OCamlException) break;
                        pc += 1;
                        continue;
                    }
                    case APPLY2: {
                        Object[] a = {accu, s[sp - 1], s[sp - 2]};
                        s[sp - 1] = null;
                        s[sp - 2] = null;
                        frame.setInt(SAVED_PC, curPc);
                        accu = ((ApplyNode) sites[siteAt[curPc - base]]).executeInterpreted(a, d);
                        if (accu instanceof OCamlException) break;
                        pc += 1;
                        continue;
                    }
                    case APPLY3: {
                        Object[] a = {accu, s[sp - 1], s[sp - 2], s[sp - 3]};
                        nul(s, sp - 3, sp);
                        frame.setInt(SAVED_PC, curPc);
                        accu = ((ApplyNode) sites[siteAt[curPc - base]]).executeInterpreted(a, d);
                        if (accu instanceof OCamlException) break;
                        pc += 1;
                        continue;
                    }
                    case APPTERM:
                    case APPTERM1:
                    case APPTERM2:
                    case APPTERM3: {
                        if (CallDepth.DIRECT_TAIL_CALLS > 0) break; // in dispatch
                        int nargs = op == APPTERM ? code[pc + 1] : op - APPTERM1 + 1;
                        if (nargs == arity && extras.length == 0 && accu instanceof Closure target
                                && target.codePc() == entryPc) {
                            // A self tail call with exactly the arguments: move them down in place.
                            env = target;
                            System.arraycopy(s, sp - nargs, s, 0, nargs);
                            pollAtTailCall();
                            pc = bodyPc;
                            continue;
                        }
                        Object[] tail = new Object[1 + nargs + extras.length]; // [f, args..., extras...]
                        tail[0] = accu;
                        for (int i = 0; i < nargs; i++) tail[1 + i] = s[sp - 1 - i];
                        if (extras.length > 0) System.arraycopy(extras, 0, tail, 1 + nargs, extras.length);
                        if (accu instanceof Closure target && target.codePc() == entryPc && tail.length - 1 >= arity) {
                            env = target;
                            extras = extrasOf(tail, arity);
                            for (int i = 0; i < arity; i++) s[arity - 1 - i] = tail[i + 1];
                            pollAtTailCall();
                            pc = bodyPc;
                            continue;
                        }
                        return tailCall(accu, tail);
                    }
                    case RETURN: {
                        if (extras.length == 0) return accu;
                        Object[] tail = TailCall.arguments(accu, extras);
                        if (accu instanceof Closure target && target.codePc() == entryPc && tail.length - 1 >= arity) {
                            env = target;
                            extras = extrasOf(tail, arity);
                            for (int i = 0; i < arity; i++) s[arity - 1 - i] = tail[i + 1];
                            pc = bodyPc;
                            continue;
                        }
                        return tailCall(accu, tail);
                    }
                    case CLOSURE: accu = closure(s, sp, accu, pc); pc += 3; continue;
                    case CLOSUREREC: accu = closureRec(s, sp, accu, pc); pc += 3 + code[pc + 1]; continue;
                    case OFFSETCLOSUREM3: accu = env.offset(-3); pc += 1; continue;
                    case OFFSETCLOSURE0: accu = env; pc += 1; continue;
                    case OFFSETCLOSURE3: accu = env.offset(3); pc += 1; continue;
                    case OFFSETCLOSURE: accu = env.offset(code[pc + 1]); pc += 2; continue;
                    case PUSHOFFSETCLOSUREM3: s[sp] = accu; accu = env.offset(-3); pc += 1; continue;
                    case PUSHOFFSETCLOSURE0: s[sp] = accu; accu = env; pc += 1; continue;
                    case PUSHOFFSETCLOSURE3: s[sp] = accu; accu = env.offset(3); pc += 1; continue;
                    case PUSHOFFSETCLOSURE: s[sp] = accu; accu = env.offset(code[pc + 1]); pc += 2; continue;

                    case GETGLOBAL: accu = g[code[pc + 1]]; pc += 2; continue;
                    case PUSHGETGLOBAL: s[sp] = accu; accu = g[code[pc + 1]]; pc += 2; continue;
                    case GETGLOBALFIELD: accu = getField(g[code[pc + 1]], code[pc + 2]); pc += 3; continue;
                    case PUSHGETGLOBALFIELD: s[sp] = accu; accu = getField(g[code[pc + 1]], code[pc + 2]); pc += 3; continue;
                    case SETGLOBAL: g[code[pc + 1]] = accu; accu = Values.UNIT; pc += 2; continue;

                    case ATOM0: accu = Block.atom(0); pc += 1; continue;
                    case ATOM: accu = Block.atom(code[pc + 1]); pc += 2; continue;
                    case PUSHATOM0: s[sp] = accu; accu = Block.atom(0); pc += 1; continue;
                    case PUSHATOM: s[sp] = accu; accu = Block.atom(code[pc + 1]); pc += 2; continue;

                    case MAKEBLOCK: accu = makeBlock(s, sp, accu, code[pc + 1], code[pc + 2]); pc += 3; continue;
                    case MAKEBLOCK1: accu = new Block1(code[pc + 1], accu); pc += 2; continue;
                    case MAKEBLOCK2:
                        accu = new Block2(code[pc + 1], accu, s[sp - 1]);
                        s[sp - 1] = null;
                        pc += 2;
                        continue;
                    case MAKEBLOCK3:
                        accu = new Block3(code[pc + 1], accu, s[sp - 1], s[sp - 2]);
                        s[sp - 1] = null;
                        s[sp - 2] = null;
                        pc += 2;
                        continue;

                    case GETFIELD0: accu = getField(accu, 0); pc += 1; continue;
                    case GETFIELD1: accu = getField(accu, 1); pc += 1; continue;
                    case GETFIELD2: accu = getField(accu, 2); pc += 1; continue;
                    case GETFIELD3: accu = getField(accu, 3); pc += 1; continue;
                    case GETFIELD: accu = getField(accu, code[pc + 1]); pc += 2; continue;
                    case GETFLOATFIELD: accu = ((FloatBlock) accu).get(code[pc + 1]); pc += 2; continue;
                    case SETFIELD0: setField(accu, 0, s[sp - 1]); accu = Values.UNIT; s[sp - 1] = null; pc += 1; continue;
                    case SETFIELD1: setField(accu, 1, s[sp - 1]); accu = Values.UNIT; s[sp - 1] = null; pc += 1; continue;
                    case SETFIELD2: setField(accu, 2, s[sp - 1]); accu = Values.UNIT; s[sp - 1] = null; pc += 1; continue;
                    case SETFIELD3: setField(accu, 3, s[sp - 1]); accu = Values.UNIT; s[sp - 1] = null; pc += 1; continue;
                    case SETFIELD: setField(accu, code[pc + 1], s[sp - 1]); accu = Values.UNIT; s[sp - 1] = null; pc += 2; continue;

                    case VECTLENGTH:
                        accu = accu instanceof Block b ? (long) b.size()
                                : accu instanceof FloatBlock fb ? (long) fb.size() : genericSize(accu);
                        pc += 1;
                        continue;
                    case GETVECTITEM: {
                        int i = (int) l(s[sp - 1]);
                        accu = accu instanceof Block b ? b.get(i) : genericField(accu, i);
                        pc += 1;
                        continue;
                    }
                    case SETVECTITEM:
                        setField(accu, (int) l(s[sp - 1]), s[sp - 2]);
                        accu = Values.UNIT;
                        s[sp - 1] = null;
                        s[sp - 2] = null;
                        pc += 1;
                        continue;
                    case GETSTRINGCHAR:
                    case GETBYTESCHAR:
                        accu = (long) (((MlString) accu).bytes[(int) l(s[sp - 1])] & 0xFF);
                        pc += 1;
                        continue;
                    case SETBYTESCHAR:
                        ((MlString) accu).bytes[(int) l(s[sp - 1])] = (byte) l(s[sp - 2]);
                        accu = Values.UNIT;
                        pc += 1;
                        continue;

                    case BRANCH: pc = pc + 1 + code[pc + 1]; continue;
                    case BRANCHIF: pc = Values.isTrue(accu) ? pc + 1 + code[pc + 1] : pc + 2; continue;
                    case BRANCHIFNOT: pc = Values.isTrue(accu) ? pc + 2 : pc + 1 + code[pc + 1]; continue;
                    case SWITCH: pc = switchTarget(pc, accu); continue;
                    case BOOLNOT: accu = Values.bool(!Values.isTrue(accu)); pc += 1; continue;

                    case PUSHTRAP: pc += 2; continue;
                    case POPTRAP:
                    case EVENT:
                    case BREAK: pc += 1; continue;
                    case RAISE:
                    case RERAISE:
                        // Raised without a throw: handled below, here or by a caller in this loop.
                        if (program.rt.backtraceActive) stash(accu, curPc, op == RERAISE);
                        accu = new OCamlException(accu);
                        break;
                    case RAISE_NOTRACE:
                        accu = new OCamlException(accu, false);
                        break;
                    case CHECK_SIGNALS:
                        if (program.rt.signals.pending() || program.rt.finalisers.mayBeDue()
                                || MasterLock.yieldRequested()) deliverSignal();
                        pc += 1;
                        continue;

                    case C_CALL1:
                        frame.setInt(SAVED_PC, curPc);
                        accu = ((PrimitiveNode) sites[siteAt[curPc - base]]).call(program, new Object[] {accu});
                        pc += 2;
                        continue;
                    case C_CALL2: {
                        Object[] a = {accu, s[sp - 1]};
                        s[sp - 1] = null;
                        frame.setInt(SAVED_PC, curPc);
                        accu = ((PrimitiveNode) sites[siteAt[curPc - base]]).call(program, a);
                        pc += 2;
                        continue;
                    }
                    case C_CALL3: {
                        Object[] a = {accu, s[sp - 1], s[sp - 2]};
                        s[sp - 1] = null;
                        s[sp - 2] = null;
                        frame.setInt(SAVED_PC, curPc);
                        accu = ((PrimitiveNode) sites[siteAt[curPc - base]]).call(program, a);
                        pc += 2;
                        continue;
                    }
                    case C_CALL4:
                    case C_CALL5:
                    case C_CALLN: {
                        int nargs = op == C_CALLN ? code[pc + 1] : op - C_CALL1 + 1;
                        Object[] a = new Object[nargs];
                        a[0] = accu;
                        for (int i = 1; i < nargs; i++) a[i] = s[sp - i];
                        nul(s, sp - (nargs - 1), sp);
                        frame.setInt(SAVED_PC, curPc);
                        accu = ((PrimitiveNode) sites[siteAt[curPc - base]]).call(program, a);
                        pc += op == C_CALLN ? 3 : 2;
                        continue;
                    }

                    case CONST0: accu = 0L; pc += 1; continue;
                    case CONST1: accu = 1L; pc += 1; continue;
                    case CONST2: accu = 2L; pc += 1; continue;
                    case CONST3: accu = 3L; pc += 1; continue;
                    case CONSTINT: accu = (long) code[pc + 1]; pc += 2; continue;
                    case PUSHCONST0: s[sp] = accu; accu = 0L; pc += 1; continue;
                    case PUSHCONST1: s[sp] = accu; accu = 1L; pc += 1; continue;
                    case PUSHCONST2: s[sp] = accu; accu = 2L; pc += 1; continue;
                    case PUSHCONST3: s[sp] = accu; accu = 3L; pc += 1; continue;
                    case PUSHCONSTINT: s[sp] = accu; accu = (long) code[pc + 1]; pc += 2; continue;

                    case NEGINT: accu = Values.wrap(-l(accu)); pc += 1; continue;
                    case ADDINT: accu = Values.wrap(l(accu) + l(s[sp - 1])); pc += 1; continue;
                    case SUBINT: accu = Values.wrap(l(accu) - l(s[sp - 1])); pc += 1; continue;
                    case MULINT: accu = Values.wrap(l(accu) * l(s[sp - 1])); pc += 1; continue;
                    case DIVINT:
                    case MODINT: {
                        long divisor = l(s[sp - 1]);
                        if (divisor == 0) throw MlError.divisionByZero();
                        accu = op == DIVINT ? Values.wrap(l(accu) / divisor) : l(accu) % divisor;
                        pc += 1;
                        continue;
                    }
                    case ANDINT: accu = l(accu) & l(s[sp - 1]); pc += 1; continue;
                    case ORINT: accu = l(accu) | l(s[sp - 1]); pc += 1; continue;
                    case XORINT: accu = l(accu) ^ l(s[sp - 1]); pc += 1; continue;
                    case LSLINT: accu = Values.wrap(l(accu) << l(s[sp - 1])); pc += 1; continue;
                    case LSRINT: accu = (((l(accu) << 1 | 1) >>> l(s[sp - 1])) | 1) >> 1; pc += 1; continue;
                    case ASRINT: accu = l(accu) >> l(s[sp - 1]); pc += 1; continue;
                    case EQ: accu = Values.bool(Values.physEq(accu, s[sp - 1])); pc += 1; continue;
                    case NEQ: accu = Values.bool(!Values.physEq(accu, s[sp - 1])); pc += 1; continue;
                    case LTINT: accu = Values.bool(l(accu) < l(s[sp - 1])); pc += 1; continue;
                    case LEINT: accu = Values.bool(l(accu) <= l(s[sp - 1])); pc += 1; continue;
                    case GTINT: accu = Values.bool(l(accu) > l(s[sp - 1])); pc += 1; continue;
                    case GEINT: accu = Values.bool(l(accu) >= l(s[sp - 1])); pc += 1; continue;
                    case ULTINT: accu = Values.bool(Long.compareUnsigned(l(accu) << 1, l(s[sp - 1]) << 1) < 0); pc += 1; continue;
                    case UGEINT: accu = Values.bool(Long.compareUnsigned(l(accu) << 1, l(s[sp - 1]) << 1) >= 0); pc += 1; continue;
                    case OFFSETINT: accu = Values.wrap(l(accu) + code[pc + 1]); pc += 2; continue;
                    case OFFSETREF: {
                        Block b = (Block) accu;
                        b.set(0, Values.wrap(l(b.get(0)) + code[pc + 1]));
                        accu = Values.UNIT;
                        pc += 2;
                        continue;
                    }
                    case ISINT: accu = Values.bool(accu instanceof Long); pc += 1; continue;

                    case BEQ:
                    case BNEQ:
                    case BLTINT:
                    case BLEINT:
                    case BGTINT:
                    case BGEINT:
                    case BULTINT:
                    case BUGEINT:
                        pc = compareBranch(op, code[pc + 1], accu) ? pc + 2 + code[pc + 2] : pc + 3;
                        continue;

                    case GETMETHOD: accu = ((Block) ((Block) s[sp - 1]).get(0)).get((int) l(accu)); pc += 1; continue;
                    case GETPUBMET:
                        s[sp] = accu;
                        accu = ((MethodLookupNode) sites[siteAt[curPc - base]]).execute(accu, code[pc + 1]);
                        pc += 3;
                        continue;
                    case GETDYNMET:
                        accu = ((MethodLookupNode) sites[siteAt[curPc - base]]).execute(s[sp - 1], l(accu));
                        pc += 1;
                        continue;

                    case STOP:
                        return accu;
                    default:
                        break; // in dispatch
                }
                // A raise, or (null) an instruction this loop leaves to dispatch.
                raised = accu instanceof OCamlException e ? e : null;
            } catch (UnwindFiberBackend.Capture capture) {
                d.raiseByValue = false;
                spill(frame, accu, env, extras, s, sp);
                if (!isTailCall(op)) saveFrame(frame.materialize(), curPc, capture);
                throw capture;
            } catch (OCamlFatalError | OCamlExit e) {
                d.raiseByValue = false;
                throw e;
            } catch (RuntimeException | StackOverflowError e) {
                d.raiseByValue = false;
                raised = program.toOCamlException(e);
            }
            if (raised == null) {
                // The rest of the call runs in dispatch, outside this loop's handlers.
                spill(frame, accu, env, extras, s, sp);
                return dispatch(frame, NO_ARGS, curPc);
            }
            // An exception raised by the instruction at curPc, thrown or returned by a callee.
            if (program.rt.backtraceActive && raised.recordBacktrace && !isTailCall(op)) {
                recordFrame(raised.value, curPc);
                spill(frame, accu, env, extras, s, sp);
                recordPending(frame.materialize(), raised.value, curPc, sp);
            }
            int handler = handlerPcAt[curPc - base];
            if (handler < 0) {
                if (raiseByValue) return raised;
                throw raised;
            }
            nul(s, handlerDepthAt[curPc - base], sp);
            accu = raised.value;
            pc = handler;
        }
    }

    /** Copies interpret's state into the frame, where dispatch and the backtrace code read it. */
    private void spill(VirtualFrame frame, Object accu, Closure env, Object[] extras, Object[] s, int sp) {
        frame.setObject(ENV, env);
        frame.setObject(EXTRAS, extras);
        store(frame, ACCU, accu);
        for (int i = 0; i < sp; i++) {
            if (s[i] != null) st(frame, i, s[i]);
        }
    }

    private static void nul(Object[] s, int from, int to) {
        for (int i = from; i < to; i++) s[i] = null;
    }

    private Object closure(Object[] s, int sp, Object accu, int pc) {
        int nvars = code[pc + 1];
        if (nvars > 0) s[sp++] = accu;
        Object[] f = new Object[2 + nvars];
        f[0] = new CodePointer(pc + 2 + code[pc + 2]);
        f[1] = Closure.closinfo(0, 2);
        for (int i = 0; i < nvars; i++) f[2 + i] = s[sp - 1 - i];
        return new ClosureBlock(f, 1).closures[0];
    }

    private Object closureRec(Object[] s, int sp, Object accu, int pc) {
        int nfuncs = code[pc + 1];
        int nvars = code[pc + 2];
        if (nvars > 0) s[sp++] = accu;
        int envofs = nfuncs * 3 - 1;
        Object[] f = new Object[envofs + nvars];
        for (int i = 0; i < nvars; i++) f[envofs + i] = s[sp - 1 - i];
        sp -= nvars;
        int table = pc + 3;
        f[0] = new CodePointer(table + code[table]);
        f[1] = Closure.closinfo(0, envofs);
        for (int i = 1; i < nfuncs; i++) {
            f[3 * i - 1] = (long) ((3 * i) << 10 | Tags.INFIX);
            f[3 * i] = new CodePointer(table + code[table + i]);
            f[3 * i + 1] = Closure.closinfo(0, envofs - 3 * i);
        }
        ClosureBlock blk = new ClosureBlock(f, nfuncs);
        for (int i = 0; i < nfuncs; i++) s[sp + i] = blk.closures[i];
        return blk.closures[0];
    }

    private static Object makeBlock(Object[] s, int sp, Object accu, int size, int tag) {
        Object[] f = new Object[size];
        f[0] = accu;
        for (int i = 1; i < size; i++) {
            f[i] = s[sp - i];
            s[sp - i] = null;
        }
        return Block.of(tag, f);
    }

    private int switchTarget(int pc, Object accu) {
        int sizes = code[pc + 1];
        int n = (sizes & 0xFFFF) + (sizes >>> 16);
        int index = accu instanceof Long k ? (int) (long) k : (sizes & 0xFFFF) + tagOf(accu);
        if (index < 0 || index >= n) throw unsupported("SWITCH: index out of range");
        return pc + 2 + code[pc + 2 + index];
    }

    private static boolean compareBranch(int op, long v, Object accu) {
        // A block compares like the large positive word a heap pointer is in C.
        long a = accu instanceof Long n ? n : Long.MAX_VALUE;
        return switch (op) {
            case BEQ -> v == a;
            case BNEQ -> v != a;
            case BLTINT -> v < a;
            case BLEINT -> v <= a;
            case BGTINT -> v > a;
            case BGEINT -> v >= a;
            case BULTINT -> Long.compareUnsigned(v, a) < 0;
            default -> Long.compareUnsigned(v, a) >= 0;
        };
    }

    @ExplodeLoop(kind = ExplodeLoop.LoopExplosionKind.MERGE_EXPLODE)
    private Object dispatch(VirtualFrame frame, Object[] args0, int pc) {
        final int[] code = this.code;

        loop:
        while (true) {
            CompilerAsserts.partialEvaluationConstant(pc);
            if (pc == -1) {
                for (int i = 0; i < arity; i++) st(frame, arity - 1 - i, args0[i + 1]);
                pc = bodyPc;
                continue;
            }
            if (CompilerDirectives.inInterpreter() && loopHeaders[idx(pc)]
                    && BytecodeOSRNode.pollOSRBackEdge(this)) {
                Object result = BytecodeOSRNode.tryOSR(this, pc, null, null, frame);
                if (result != null) return result;
            }
            final int curPc = pc;
            int sp = depthAt[idx(pc)];
            final int op = code[pc];
            Object accu = load(frame, ACCU);
            Closure env = (Closure) frame.getObject(ENV);
            Object[] extras = (Object[]) frame.getObject(EXTRAS);
            try {
                switch (op) {
                    case ACC0: accu = ld(frame, sp - 1); pc += 1; store(frame, ACCU, accu); continue;
                    case ACC1: accu = ld(frame, sp - 2); pc += 1; store(frame, ACCU, accu); continue;
                    case ACC2: accu = ld(frame, sp - 3); pc += 1; store(frame, ACCU, accu); continue;
                    case ACC3: accu = ld(frame, sp - 4); pc += 1; store(frame, ACCU, accu); continue;
                    case ACC4: accu = ld(frame, sp - 5); pc += 1; store(frame, ACCU, accu); continue;
                    case ACC5: accu = ld(frame, sp - 6); pc += 1; store(frame, ACCU, accu); continue;
                    case ACC6: accu = ld(frame, sp - 7); pc += 1; store(frame, ACCU, accu); continue;
                    case ACC7: accu = ld(frame, sp - 8); pc += 1; store(frame, ACCU, accu); continue;
                    case ACC: accu = ld(frame, sp - 1 - code[pc + 1]); pc += 2; store(frame, ACCU, accu); continue;
                    case PUSH:
                    case PUSHACC0: st(frame, sp, accu); pc += 1; store(frame, ACCU, accu); continue;
                    case PUSHACC1: st(frame, sp, accu); accu = ld(frame, sp - 1); pc += 1; store(frame, ACCU, accu); continue;
                    case PUSHACC2: st(frame, sp, accu); accu = ld(frame, sp - 2); pc += 1; store(frame, ACCU, accu); continue;
                    case PUSHACC3: st(frame, sp, accu); accu = ld(frame, sp - 3); pc += 1; store(frame, ACCU, accu); continue;
                    case PUSHACC4: st(frame, sp, accu); accu = ld(frame, sp - 4); pc += 1; store(frame, ACCU, accu); continue;
                    case PUSHACC5: st(frame, sp, accu); accu = ld(frame, sp - 5); pc += 1; store(frame, ACCU, accu); continue;
                    case PUSHACC6: st(frame, sp, accu); accu = ld(frame, sp - 6); pc += 1; store(frame, ACCU, accu); continue;
                    case PUSHACC7: st(frame, sp, accu); accu = ld(frame, sp - 7); pc += 1; store(frame, ACCU, accu); continue;
                    case PUSHACC: st(frame, sp, accu); accu = ld(frame, sp - code[pc + 1]); pc += 2; store(frame, ACCU, accu); continue;
                    case POP: clear(frame, sp - code[pc + 1], sp); pc += 2; store(frame, ACCU, accu); continue;
                    case ASSIGN: st(frame, sp - 1 - code[pc + 1], accu); accu = Values.UNIT; pc += 2; store(frame, ACCU, accu); continue;

                    case ENVACC1: accu = env.field(1); pc += 1; store(frame, ACCU, accu); continue;
                    case ENVACC2: accu = env.field(2); pc += 1; store(frame, ACCU, accu); continue;
                    case ENVACC3: accu = env.field(3); pc += 1; store(frame, ACCU, accu); continue;
                    case ENVACC4: accu = env.field(4); pc += 1; store(frame, ACCU, accu); continue;
                    case ENVACC: accu = env.field(code[pc + 1]); pc += 2; store(frame, ACCU, accu); continue;
                    case PUSHENVACC1: st(frame, sp, accu); accu = env.field(1); pc += 1; store(frame, ACCU, accu); continue;
                    case PUSHENVACC2: st(frame, sp, accu); accu = env.field(2); pc += 1; store(frame, ACCU, accu); continue;
                    case PUSHENVACC3: st(frame, sp, accu); accu = env.field(3); pc += 1; store(frame, ACCU, accu); continue;
                    case PUSHENVACC4: st(frame, sp, accu); accu = env.field(4); pc += 1; store(frame, ACCU, accu); continue;
                    case PUSHENVACC: st(frame, sp, accu); accu = env.field(code[pc + 1]); pc += 2; store(frame, ACCU, accu); continue;

                    case PUSH_RETADDR:
                        // The return frame's three slots are never read: APPLY returns to the next instruction.
                        // The first holds the return address, for backtraces (as on ocamlrun's stack).
                        st(frame, sp, returnAddresses[idx(curPc)]);
                        st(frame, sp + 1, Values.UNIT);
                        st(frame, sp + 2, Values.UNIT);
                        pc += 2;
                        store(frame, ACCU, accu); continue;
                    case APPLY: {
                        int n = code[pc + 1];
                        Object[] a = new Object[n + 1];
                        a[0] = accu;
                        for (int i = 0; i < n; i++) a[i + 1] = ld(frame, sp - 1 - i);
                        clear(frame, sp - n - 3, sp);
                        frame.setInt(SAVED_PC, curPc);
                        accu = ((ApplyNode) sites[siteAt[idx(curPc)]]).execute(a);
                        pc += 2;
                        store(frame, ACCU, accu); continue;
                    }
                    case APPLY1: {
                        Object[] a = {accu, ld(frame, sp - 1)};
                        clear(frame, sp - 1, sp);
                        frame.setInt(SAVED_PC, curPc);
                        accu = ((ApplyNode) sites[siteAt[idx(curPc)]]).execute(a);
                        pc += 1;
                        store(frame, ACCU, accu); continue;
                    }
                    case APPLY2: {
                        Object[] a = {accu, ld(frame, sp - 1), ld(frame, sp - 2)};
                        clear(frame, sp - 2, sp);
                        frame.setInt(SAVED_PC, curPc);
                        accu = ((ApplyNode) sites[siteAt[idx(curPc)]]).execute(a);
                        pc += 1;
                        store(frame, ACCU, accu); continue;
                    }
                    case APPLY3: {
                        Object[] a = {accu, ld(frame, sp - 1), ld(frame, sp - 2), ld(frame, sp - 3)};
                        clear(frame, sp - 3, sp);
                        frame.setInt(SAVED_PC, curPc);
                        accu = ((ApplyNode) sites[siteAt[idx(curPc)]]).execute(a);
                        pc += 1;
                        store(frame, ACCU, accu); continue;
                    }
                    case APPTERM:
                    case APPTERM1:
                    case APPTERM2:
                    case APPTERM3: {
                        int nargs = op == APPTERM ? code[pc + 1] : op - APPTERM1 + 1;
                        Object[] tail = new Object[1 + nargs + extras.length]; // [f, args..., extras...]
                        tail[0] = accu;
                        for (int i = 0; i < nargs; i++) tail[1 + i] = ld(frame, sp - 1 - i);
                        if (extras.length > 0) System.arraycopy(extras, 0, tail, 1 + nargs, extras.length);
                        if (accu instanceof Closure target && target.codePc() == entryPc && tail.length - 1 >= arity) {
                            // Tier 1: a self tail call restarts the loop in place.
                            frame.setObject(ENV, target);
                            frame.setObject(EXTRAS, extrasOf(tail, arity));
                            for (int i = 0; i < arity; i++) st(frame, arity - 1 - i, tail[i + 1]);
                            pollAtTailCall();
                            pc = bodyPc;
                            store(frame, ACCU, accu); continue;
                        }
                        // Tier 3: call the target directly, so that the compiler can inline it, while
                        // the stack's budget of direct tail calls lasts. The callee's result, or the
                        // TailCall it returns once the budget is spent, is this function's result:
                        // the chain unwinds to the nearest non-tail call, whose trampoline goes on.
                        CallDepth d = CallDepth.DIRECT_TAIL_CALLS > 0 ? callDepth() : null;
                        if (d != null && d.tailBudget > 0 && accu instanceof Closure) {
                            d.tailBudget--;
                            frame.setInt(SAVED_PC, curPc);
                            try {
                                return ((ApplyNode.DispatchNode) sites[siteAt[idx(curPc)]]).execute(accu, tail);
                            } finally {
                                d.tailBudget++;
                            }
                        }
                        return tailCall(accu, tail);
                    }
                    case RETURN: {
                        if (extras.length > 0) {
                            Object[] tail = TailCall.arguments(accu, extras);
                            if (accu instanceof Closure target && target.codePc() == entryPc
                                    && tail.length - 1 >= arity) {
                                frame.setObject(ENV, target);
                                frame.setObject(EXTRAS, extrasOf(tail, arity));
                                for (int i = 0; i < arity; i++) st(frame, arity - 1 - i, tail[i + 1]);
                                pc = bodyPc;
                                store(frame, ACCU, accu); continue;
                            }
                            return tailCall(accu, tail);
                        }
                        return accu;
                    }
                    case CLOSURE: {
                        int nvars = code[pc + 1];
                        if (nvars > 0) st(frame, sp++, accu);
                        Object[] f = new Object[2 + nvars];
                        f[0] = new CodePointer(pc + 2 + code[pc + 2]);
                        f[1] = Closure.closinfo(0, 2);
                        for (int i = 0; i < nvars; i++) f[2 + i] = ld(frame, sp - 1 - i);
                        accu = new ClosureBlock(f, 1).closures[0];
                        pc += 3;
                        store(frame, ACCU, accu); continue;
                    }
                    case CLOSUREREC: {
                        int nfuncs = code[pc + 1];
                        int nvars = code[pc + 2];
                        if (nvars > 0) st(frame, sp++, accu);
                        int envofs = nfuncs * 3 - 1;
                        Object[] f = new Object[envofs + nvars];
                        for (int i = 0; i < nvars; i++) f[envofs + i] = ld(frame, sp - 1 - i);
                        sp -= nvars;
                        int table = pc + 3;
                        f[0] = new CodePointer(table + code[table]);
                        f[1] = Closure.closinfo(0, envofs);
                        for (int i = 1; i < nfuncs; i++) {
                            f[3 * i - 1] = (long) ((3 * i) << 10 | Tags.INFIX);
                            f[3 * i] = new CodePointer(table + code[table + i]);
                            f[3 * i + 1] = Closure.closinfo(0, envofs - 3 * i);
                        }
                        ClosureBlock blk = new ClosureBlock(f, nfuncs);
                        for (int i = 0; i < nfuncs; i++) st(frame, sp + i, blk.closures[i]);
                        accu = blk.closures[0];
                        pc += 3 + nfuncs;
                        store(frame, ACCU, accu); continue;
                    }
                    case OFFSETCLOSUREM3: accu = env.offset(-3); pc += 1; store(frame, ACCU, accu); continue;
                    case OFFSETCLOSURE0: accu = env; pc += 1; store(frame, ACCU, accu); continue;
                    case OFFSETCLOSURE3: accu = env.offset(3); pc += 1; store(frame, ACCU, accu); continue;
                    case OFFSETCLOSURE: accu = env.offset(code[pc + 1]); pc += 2; store(frame, ACCU, accu); continue;
                    case PUSHOFFSETCLOSUREM3: st(frame, sp, accu); accu = env.offset(-3); pc += 1; store(frame, ACCU, accu); continue;
                    case PUSHOFFSETCLOSURE0: st(frame, sp, accu); accu = env; pc += 1; store(frame, ACCU, accu); continue;
                    case PUSHOFFSETCLOSURE3: st(frame, sp, accu); accu = env.offset(3); pc += 1; store(frame, ACCU, accu); continue;
                    case PUSHOFFSETCLOSURE: st(frame, sp, accu); accu = env.offset(code[pc + 1]); pc += 2; store(frame, ACCU, accu); continue;

                    case GETGLOBAL: accu = globals[code[pc + 1]]; pc += 2; store(frame, ACCU, accu); continue;
                    case PUSHGETGLOBAL: st(frame, sp, accu); accu = globals[code[pc + 1]]; pc += 2; store(frame, ACCU, accu); continue;
                    case GETGLOBALFIELD: accu = getField(globals[code[pc + 1]], code[pc + 2]); pc += 3; store(frame, ACCU, accu); continue;
                    case PUSHGETGLOBALFIELD:
                        st(frame, sp, accu);
                        accu = getField(globals[code[pc + 1]], code[pc + 2]);
                        pc += 3;
                        store(frame, ACCU, accu); continue;
                    case SETGLOBAL: globals[code[pc + 1]] = accu; accu = Values.UNIT; pc += 2; store(frame, ACCU, accu); continue;

                    case ATOM0: accu = Block.atom(0); pc += 1; store(frame, ACCU, accu); continue;
                    case ATOM: accu = Block.atom(code[pc + 1]); pc += 2; store(frame, ACCU, accu); continue;
                    case PUSHATOM0: st(frame, sp, accu); accu = Block.atom(0); pc += 1; store(frame, ACCU, accu); continue;
                    case PUSHATOM: st(frame, sp, accu); accu = Block.atom(code[pc + 1]); pc += 2; store(frame, ACCU, accu); continue;

                    case MAKEBLOCK: {
                        int size = code[pc + 1];
                        Object[] f = new Object[size];
                        f[0] = accu;
                        for (int i = 1; i < size; i++) f[i] = ld(frame, sp - i);
                        clear(frame, sp - (size - 1), sp);
                        accu = Block.of(code[pc + 2], f);
                        pc += 3;
                        store(frame, ACCU, accu); continue;
                    }
                    case MAKEBLOCK1: accu = new Block1(code[pc + 1], accu); pc += 2; store(frame, ACCU, accu); continue;
                    case MAKEBLOCK2:
                        accu = new Block2(code[pc + 1], accu, ld(frame, sp - 1));
                        clear(frame, sp - 1, sp);
                        pc += 2;
                        store(frame, ACCU, accu); continue;
                    case MAKEBLOCK3:
                        accu = new Block3(code[pc + 1], accu, ld(frame, sp - 1), ld(frame, sp - 2));
                        clear(frame, sp - 2, sp);
                        pc += 2;
                        store(frame, ACCU, accu); continue;
                    case MAKEFLOATBLOCK: {
                        int size = code[pc + 1];
                        double[] d = new double[size];
                        d[0] = (Double) accu;
                        for (int i = 1; i < size; i++) d[i] = (Double) ld(frame, sp - i);
                        accu = new FloatBlock(d);
                        pc += 2;
                        store(frame, ACCU, accu); continue;
                    }

                    case GETFIELD0: accu = getField(accu, 0); pc += 1; store(frame, ACCU, accu); continue;
                    case GETFIELD1: accu = getField(accu, 1); pc += 1; store(frame, ACCU, accu); continue;
                    case GETFIELD2: accu = getField(accu, 2); pc += 1; store(frame, ACCU, accu); continue;
                    case GETFIELD3: accu = getField(accu, 3); pc += 1; store(frame, ACCU, accu); continue;
                    case GETFIELD: accu = getField(accu, code[pc + 1]); pc += 2; store(frame, ACCU, accu); continue;
                    case GETFLOATFIELD: accu = ((FloatBlock) accu).get(code[pc + 1]); pc += 2; store(frame, ACCU, accu); continue;
                    case SETFIELD0: setField(accu, 0, ld(frame, sp - 1)); accu = Values.UNIT; clear(frame, sp - 1, sp); pc += 1; store(frame, ACCU, accu); continue;
                    case SETFIELD1: setField(accu, 1, ld(frame, sp - 1)); accu = Values.UNIT; clear(frame, sp - 1, sp); pc += 1; store(frame, ACCU, accu); continue;
                    case SETFIELD2: setField(accu, 2, ld(frame, sp - 1)); accu = Values.UNIT; clear(frame, sp - 1, sp); pc += 1; store(frame, ACCU, accu); continue;
                    case SETFIELD3: setField(accu, 3, ld(frame, sp - 1)); accu = Values.UNIT; clear(frame, sp - 1, sp); pc += 1; store(frame, ACCU, accu); continue;
                    case SETFIELD: setField(accu, code[pc + 1], ld(frame, sp - 1)); accu = Values.UNIT; clear(frame, sp - 1, sp); pc += 2; store(frame, ACCU, accu); continue;
                    case SETFLOATFIELD:
                        ((FloatBlock) accu).set(code[pc + 1], (Double) ld(frame, sp - 1));
                        accu = Values.UNIT;
                        pc += 2;
                        store(frame, ACCU, accu); continue;

                    case VECTLENGTH:
                        if (accu instanceof Block b) accu = (long) b.size();
                        else if (accu instanceof FloatBlock fb) accu = (long) fb.size();
                        else accu = genericSize(accu);
                        pc += 1;
                        store(frame, ACCU, accu); continue;
                    case GETVECTITEM: {
                        int i = (int) l(ld(frame, sp - 1));
                        if (accu instanceof Block b) accu = b.get(i);
                        else accu = genericField(accu, i);
                        pc += 1;
                        store(frame, ACCU, accu); continue;
                    }
                    case SETVECTITEM: {
                        int i = (int) l(ld(frame, sp - 1));
                        setField(accu, i, ld(frame, sp - 2));
                        accu = Values.UNIT;
                        clear(frame, sp - 2, sp);
                        pc += 1;
                        store(frame, ACCU, accu); continue;
                    }
                    case GETSTRINGCHAR:
                    case GETBYTESCHAR:
                        accu = (long) (((MlString) accu).bytes[(int) l(ld(frame, sp - 1))] & 0xFF);
                        pc += 1;
                        store(frame, ACCU, accu); continue;
                    case SETBYTESCHAR:
                        ((MlString) accu).bytes[(int) l(ld(frame, sp - 1))] = (byte) l(ld(frame, sp - 2));
                        accu = Values.UNIT;
                        pc += 1;
                        store(frame, ACCU, accu); continue;

                    case BRANCH: pc = pc + 1 + code[pc + 1]; store(frame, ACCU, accu); continue;
                    case BRANCHIF:
                        if (Values.isTrue(accu)) {
                            pc = pc + 1 + code[pc + 1];
                            continue;
                        }
                        pc += 2;
                        continue;
                    case BRANCHIFNOT:
                        if (!Values.isTrue(accu)) {
                            pc = pc + 1 + code[pc + 1];
                            continue;
                        }
                        pc += 2;
                        continue;
                    case SWITCH: {
                        int sizes = code[pc + 1];
                        int nconst = sizes & 0xFFFF;
                        int nblock = sizes >>> 16;
                        int table = pc + 2;
                        int index = accu instanceof Long n ? (int) (long) n : nconst + tagOf(accu);
                        // One comparison per case, each continuing with its own constant pc.
                        for (int k = 0; k < nconst + nblock; k++) {
                            if (index == k) {
                                pc = table + code[table + k];
                                continue loop;
                            }
                        }
                        CompilerDirectives.transferToInterpreter();
                        throw unsupported("SWITCH: index out of range");
                    }
                    case BOOLNOT: accu = Values.bool(!Values.isTrue(accu)); pc += 1; store(frame, ACCU, accu); continue;

                    case PUSHTRAP:
                        // Handlers are resolved statically (FunctionAnalysis); the four slots are unused.
                        pc += 2;
                        store(frame, ACCU, accu); continue;
                    case POPTRAP: pc += 1; store(frame, ACCU, accu); continue;
                    case RAISE:
                    case RERAISE:
                        if (program.rt.backtraceActive) stash(accu, curPc, op == RERAISE);
                        throw new OCamlException(accu);
                    case RAISE_NOTRACE:
                        throw new OCamlException(accu, false);
                    case CHECK_SIGNALS:
                        if (program.rt.signals.pending() || program.rt.finalisers.mayBeDue()
                                || MasterLock.yieldRequested()) deliverSignal();
                        pc += 1;
                        continue;
                    case EVENT:
                    case BREAK:
                        pc += 1;
                        store(frame, ACCU, accu); continue;

                    case C_CALL1:
                        frame.setInt(SAVED_PC, curPc);
                        accu = ((PrimitiveNode) sites[siteAt[idx(curPc)]]).call(program, new Object[] {accu});
                        pc += 2;
                        store(frame, ACCU, accu); continue;
                    case C_CALL2:
                        frame.setInt(SAVED_PC, curPc);
                        accu = ((PrimitiveNode) sites[siteAt[idx(curPc)]]).call(program,
                                new Object[] {accu, ld(frame, sp - 1)});
                        clear(frame, sp - 1, sp);
                        pc += 2;
                        store(frame, ACCU, accu); continue;
                    case C_CALL3:
                        frame.setInt(SAVED_PC, curPc);
                        accu = ((PrimitiveNode) sites[siteAt[idx(curPc)]]).call(program,
                                new Object[] {accu, ld(frame, sp - 1), ld(frame, sp - 2)});
                        clear(frame, sp - 2, sp);
                        pc += 2;
                        store(frame, ACCU, accu); continue;
                    case C_CALL4:
                        frame.setInt(SAVED_PC, curPc);
                        accu = ((PrimitiveNode) sites[siteAt[idx(curPc)]]).call(program,
                                new Object[] {accu, ld(frame, sp - 1), ld(frame, sp - 2), ld(frame, sp - 3)});
                        clear(frame, sp - 3, sp);
                        pc += 2;
                        store(frame, ACCU, accu); continue;
                    case C_CALL5:
                        frame.setInt(SAVED_PC, curPc);
                        accu = ((PrimitiveNode) sites[siteAt[idx(curPc)]]).call(program,
                                new Object[] {accu, ld(frame, sp - 1), ld(frame, sp - 2), ld(frame, sp - 3), ld(frame, sp - 4)});
                        clear(frame, sp - 4, sp);
                        pc += 2;
                        store(frame, ACCU, accu); continue;
                    case C_CALLN: {
                        frame.setInt(SAVED_PC, curPc);
                        int nargs = code[pc + 1];
                        Object[] a = new Object[nargs];
                        a[0] = accu;
                        for (int i = 1; i < nargs; i++) a[i] = ld(frame, sp - i);
                        clear(frame, sp - (nargs - 1), sp);
                        accu = ((PrimitiveNode) sites[siteAt[idx(curPc)]]).call(program, a);
                        pc += 3;
                        store(frame, ACCU, accu); continue;
                    }

                    case CONST0: accu = 0L; pc += 1; store(frame, ACCU, accu); continue;
                    case CONST1: accu = 1L; pc += 1; store(frame, ACCU, accu); continue;
                    case CONST2: accu = 2L; pc += 1; store(frame, ACCU, accu); continue;
                    case CONST3: accu = 3L; pc += 1; store(frame, ACCU, accu); continue;
                    case CONSTINT: accu = (long) code[pc + 1]; pc += 2; store(frame, ACCU, accu); continue;
                    case PUSHCONST0: st(frame, sp, accu); accu = 0L; pc += 1; store(frame, ACCU, accu); continue;
                    case PUSHCONST1: st(frame, sp, accu); accu = 1L; pc += 1; store(frame, ACCU, accu); continue;
                    case PUSHCONST2: st(frame, sp, accu); accu = 2L; pc += 1; store(frame, ACCU, accu); continue;
                    case PUSHCONST3: st(frame, sp, accu); accu = 3L; pc += 1; store(frame, ACCU, accu); continue;
                    case PUSHCONSTINT: st(frame, sp, accu); accu = (long) code[pc + 1]; pc += 2; store(frame, ACCU, accu); continue;

                    case NEGINT: storeInt(frame, Values.wrap(-loadInt(frame, ACCU))); pc += 1; continue;
                    case ADDINT: storeInt(frame, Values.wrap(loadInt(frame, ACCU) + loadInt(frame, STACK0 + sp - 1))); pc += 1; continue;
                    case SUBINT: storeInt(frame, Values.wrap(loadInt(frame, ACCU) - loadInt(frame, STACK0 + sp - 1))); pc += 1; continue;
                    case MULINT: storeInt(frame, Values.wrap(loadInt(frame, ACCU) * loadInt(frame, STACK0 + sp - 1))); pc += 1; continue;
                    case DIVINT: {
                        long d = loadInt(frame, STACK0 + sp - 1);
                        if (d == 0) throw MlError.divisionByZero();
                        accu = Values.wrap(loadInt(frame, ACCU) / d);
                        pc += 1;
                        store(frame, ACCU, accu); continue;
                    }
                    case MODINT: {
                        long d = loadInt(frame, STACK0 + sp - 1);
                        if (d == 0) throw MlError.divisionByZero();
                        accu = loadInt(frame, ACCU) % d;
                        pc += 1;
                        store(frame, ACCU, accu); continue;
                    }
                    case ANDINT: storeInt(frame, loadInt(frame, ACCU) & loadInt(frame, STACK0 + sp - 1)); pc += 1; continue;
                    case ORINT: storeInt(frame, loadInt(frame, ACCU) | loadInt(frame, STACK0 + sp - 1)); pc += 1; continue;
                    case XORINT: storeInt(frame, loadInt(frame, ACCU) ^ loadInt(frame, STACK0 + sp - 1)); pc += 1; continue;
                    case LSLINT: storeInt(frame, Values.wrap(loadInt(frame, ACCU) << loadInt(frame, STACK0 + sp - 1))); pc += 1; continue;
                    case LSRINT: {
                        long t = (loadInt(frame, ACCU) << 1) | 1;
                        accu = ((t >>> loadInt(frame, STACK0 + sp - 1)) | 1) >> 1;
                        pc += 1;
                        store(frame, ACCU, accu); continue;
                    }
                    case ASRINT: storeInt(frame, loadInt(frame, ACCU) >> loadInt(frame, STACK0 + sp - 1)); pc += 1; continue;
                    case EQ: accu = Values.bool(Values.physEq(accu, ld(frame, sp - 1))); pc += 1; store(frame, ACCU, accu); continue;
                    case NEQ: accu = Values.bool(!Values.physEq(accu, ld(frame, sp - 1))); pc += 1; store(frame, ACCU, accu); continue;
                    case LTINT: accu = Values.bool(loadInt(frame, ACCU) < loadInt(frame, STACK0 + sp - 1)); pc += 1; store(frame, ACCU, accu); continue;
                    case LEINT: accu = Values.bool(loadInt(frame, ACCU) <= loadInt(frame, STACK0 + sp - 1)); pc += 1; store(frame, ACCU, accu); continue;
                    case GTINT: accu = Values.bool(loadInt(frame, ACCU) > loadInt(frame, STACK0 + sp - 1)); pc += 1; store(frame, ACCU, accu); continue;
                    case GEINT: accu = Values.bool(loadInt(frame, ACCU) >= loadInt(frame, STACK0 + sp - 1)); pc += 1; store(frame, ACCU, accu); continue;
                    case ULTINT:
                        accu = Values.bool(Long.compareUnsigned(loadInt(frame, ACCU) << 1, loadInt(frame, STACK0 + sp - 1) << 1) < 0);
                        pc += 1;
                        store(frame, ACCU, accu); continue;
                    case UGEINT:
                        accu = Values.bool(Long.compareUnsigned(loadInt(frame, ACCU) << 1, loadInt(frame, STACK0 + sp - 1) << 1) >= 0);
                        pc += 1;
                        store(frame, ACCU, accu); continue;
                    case OFFSETINT: storeInt(frame, Values.wrap(loadInt(frame, ACCU) + code[pc + 1])); pc += 2; continue;
                    case OFFSETREF: {
                        Block b = (Block) accu;
                        b.set(0, Values.wrap(l(b.get(0)) + code[pc + 1]));
                        accu = Values.UNIT;
                        pc += 2;
                        store(frame, ACCU, accu); continue;
                    }
                    case ISINT: accu = Values.bool(accu instanceof Long); pc += 1; store(frame, ACCU, accu); continue;

                    case BEQ:
                    case BNEQ:
                    case BLTINT:
                    case BLEINT:
                    case BGTINT:
                    case BGEINT:
                    case BULTINT:
                    case BUGEINT: {
                        long v = code[pc + 1];
                        // A block compares like the large positive word a heap pointer is in C.
                        long a = accu instanceof Long n ? n : Long.MAX_VALUE;
                        boolean taken = op == BEQ ? v == a
                                : op == BNEQ ? v != a
                                : op == BLTINT ? v < a
                                : op == BLEINT ? v <= a
                                : op == BGTINT ? v > a
                                : op == BGEINT ? v >= a
                                : op == BULTINT ? Long.compareUnsigned(v, a) < 0
                                : Long.compareUnsigned(v, a) >= 0;
                        if (taken) {
                            pc = pc + 2 + code[pc + 2];
                            continue;
                        }
                        pc += 3;
                        continue;
                    }

                    case GETMETHOD: {
                        Block meths = (Block) ((Block) ld(frame, sp - 1)).get(0);
                        accu = meths.get((int) l(accu));
                        pc += 1;
                        store(frame, ACCU, accu); continue;
                    }
                    case GETPUBMET:
                        st(frame, sp, accu);
                        accu = ((MethodLookupNode) sites[siteAt[idx(curPc)]]).execute(accu, code[pc + 1]);
                        pc += 3;
                        store(frame, ACCU, accu); continue;
                    case GETDYNMET:
                        accu = ((MethodLookupNode) sites[siteAt[idx(curPc)]]).execute(ld(frame, sp - 1), l(accu));
                        pc += 1;
                        store(frame, ACCU, accu); continue;

                    case STOP:
                        return accu;

                    case PERFORM:
                        frame.setInt(SAVED_PC, curPc);
                        accu = perform(accu);
                        pc += 1;
                        store(frame, ACCU, accu); continue;
                    case RESUME: {
                        Object fn = ld(frame, sp - 1);
                        Object arg = ld(frame, sp - 2);
                        clear(frame, sp - 3, sp);
                        frame.setInt(SAVED_PC, curPc);
                        accu = resume(accu, fn, arg);
                        pc += 1;
                        store(frame, ACCU, accu); continue;
                    }
                    case RESUMETERM: {
                        Object fn = ld(frame, sp - 1);
                        Object arg = ld(frame, sp - 2);
                        if (extras.length == 0) return new FiberResume(accu, fn, arg);
                        frame.setInt(SAVED_PC, curPc);
                        Object resumed = resume(accu, fn, arg);
                        return tailCall(resumed, TailCall.arguments(resumed, extras));
                    }
                    case REPERFORMTERM: {
                        return new FiberReperform(accu, (Block) ld(frame, sp - 1), extras);
                    }

                    default:
                        CompilerDirectives.transferToInterpreter();
                        throw unsupported("bad opcode " + op + " at pc " + curPc);
                }
            } catch (UnwindFiberBackend.Capture capture) {
                CompilerDirectives.transferToInterpreter();
                // A direct tail call (APPTERM) only returns its callee's result: like a real tail
                // call, it leaves no frame to resume.
                if (!isTailCall(op)) saveFrame(frame.materialize(), curPc, capture);
                throw capture;
            } catch (OCamlFatalError | OCamlExit e) {
                throw e;
            } catch (RuntimeException | StackOverflowError e) {
                OCamlException ex = program.toOCamlException(e);
                // A direct tail call's frame does not exist on ocamlrun's stack: no backtrace slot.
                if (program.rt.backtraceActive && ex.recordBacktrace && !isTailCall(op)) {
                    recordFrame(ex.value, curPc);
                    recordPending(frame.materialize(), ex.value, curPc, sp);
                }
                int handler = handlerPcAt[idx(curPc)];
                if (handler < 0) {
                    throw ex;
                }
                clear(frame, handlerDepthAt[idx(curPc)], sp);
                store(frame, ACCU, ex.value);
                pc = handler;
                continue;
            }
        }
    }

    @TruffleBoundary
    private void saveFrame(MaterializedFrame frame, int pc, UnwindFiberBackend.Capture capture) {
        capture.frames.add(callerPc(pc));
        var inner = capture.resume;
        CallTarget target = replayTarget();
        capture.resume = action -> target.call(frame, pc, (Supplier<Object>) () -> inner.apply(action));
    }

    private CallTarget replayTarget() {
        CallTarget target = replayTarget;
        if (target != null) return target;
        synchronized (this) {
            if (replayTarget == null) replayTarget = new ReplayRootNode(language, this).getCallTarget();
            return replayTarget;
        }
    }

    Object replay(VirtualFrame frame, int pc, Supplier<Object> action) {
        CallDepth depth = callDepth();
        if (++depth.depth > depth.limit) {
            depth.depth--;
            throw stackOverflow();
        }
        if (frameWords != 0 && (depth.words += frameWords) > depth.wordLimit) {
            depth.depth--;
            depth.words -= frameWords;
            throw stackOverflow();
        }
        try {
            return replayFrame(frame, pc, action);
        } finally {
            depth.depth--;
            if (frameWords != 0) depth.words -= frameWords;
        }
    }

    private Object replayFrame(VirtualFrame frame, int pc, Supplier<Object> action) {
        int next;
        Object result;
        int op = code[pc];
        try {
            result = program.finish(action.get());
            if (op == RESUMETERM) {
                Object[] extras = (Object[]) frame.getObject(EXTRAS);
                return extras.length == 0 ? result : tailCall(result, TailCall.arguments(result, extras));
            }
            next = pc + 1 + FunctionAnalysis.operandCount(code, pc);
        } catch (UnwindFiberBackend.Capture capture) {
            saveFrame(frame.materialize(), pc, capture);
            throw capture;
        } catch (OCamlFatalError | OCamlExit e) {
            throw e;
        } catch (RuntimeException | StackOverflowError e) {
            OCamlException ex = program.toOCamlException(e);
            if (program.rt.backtraceActive && ex.recordBacktrace) {
                recordFrame(ex.value, pc);
                recordPending(frame.materialize(), ex.value, pc, depthAt[idx(pc)]);
            }
            next = handlerPcAt[idx(pc)];
            if (next < 0) throw ex;
            clear(frame, handlerDepthAt[idx(pc)], depthAt[idx(pc)]);
            result = ex.value;
        }
        store(frame, ACCU, result);
        return dispatch(frame, NO_ARGS, next);
    }

    /**
     * The poll of a self tail call, which loops: ocamlrun polls at every APPLY and APPTERM
     * (interp.c, check_stacks), and a loop written as a recursive function must let signal
     * handlers and other threads run too (tests/ocaml/stdlib/signal_spin.ml).
     */
    private void pollAtTailCall() {
        if (program.rt.signals.pending() || program.rt.finalisers.mayBeDue()
                || MasterLock.yieldRequested()) deliverSignal();
    }

    @TruffleBoundary
    private void deliverSignal() {
        program.rt.signals.deliver(program.rt);
        program.rt.finalisers.runDue();
        if (MasterLock.yieldRequested()) MasterLock.onTick(program.rt);
    }

    @TruffleBoundary
    private Object perform(Object effect) {
        return program.fibers.perform(effect);
    }

    @TruffleBoundary
    private Object resume(Object stack, Object fn, Object arg) {
        return program.finish(new FiberResume(stack, fn, arg));
    }

    @TruffleBoundary
    private void stash(Object exn, int pc, boolean reraise) {
        program.rt.stashBacktrace(exn, pc, reraise);
    }

    /**
     * Records this frame in the backtrace of an exception passing through the
     * instruction at pc, as caml_stash_backtrace would find it on the C stack:
     * a call records its return address; an exception raised by a primitive or
     * by the instruction itself starts the backtrace there.
     */
    @TruffleBoundary
    private void recordFrame(Object exn, int pc) {
        int op = code[pc];
        int next = pc + 1 + FunctionAnalysis.operandCount(code, pc);
        switch (op) {
            case RAISE, RERAISE, RAISE_NOTRACE -> { } // recorded (or not) when raised
            case APPLY, APPLY1, APPLY2, APPLY3 -> program.rt.appendBacktrace(exn, next);
            case PERFORM, RESUME, RESUMETERM -> program.rt.stashBacktrace(exn, next, true);
            default -> program.rt.stashBacktrace(exn, next, false);
        }
    }

    /**
     * Records the return addresses of calls whose arguments were being evaluated (PUSH_RETADDR
     * done, APPLY not yet), from the top of the stack down to the frame's trap or its base:
     * caml_stash_backtrace finds them on ocamlrun's stack between the raise and the trap.
     */
    @TruffleBoundary
    private void recordPending(MaterializedFrame frame, Object exn, int pc, int sp) {
        int lo = handlerPcAt[idx(pc)] >= 0 ? handlerDepthAt[idx(pc)] : 0;
        for (int i = Math.min(sp, frame.getFrameDescriptor().getNumberOfSlots() - STACK0) - 1; i >= lo; i--) {
            int slot = STACK0 + i;
            if (frame.isObject(slot) && frame.getObject(slot) instanceof ReturnAddress r) {
                program.rt.appendBacktrace(exn, r.pc());
            }
        }
    }

    /** The return address in a PUSH_RETADDR frame slot. */
    record ReturnAddress(int pc) {}

    private static boolean isTailCall(int op) {
        return op == APPTERM || op == APPTERM1 || op == APPTERM2 || op == APPTERM3;
    }

    /** A tail call of target; call is [target, args...]. */
    private Object tailCall(Object target, Object[] call) {
        if (target instanceof Closure) {
            return new TailCall(call);
        }
        throw notAFunction(target);
    }

    @TruffleBoundary
    private static RuntimeException notAFunction(Object v) {
        return new OCamlFatalError("apply: not a function: " + Values.debugString(v));
    }

    /** Converts Java-level errors to OCaml exceptions before leaving the function. */
    private RuntimeException rethrow(Throwable e) {
        if (e instanceof OCamlException oe) return oe;
        return program.toOCamlException(e);
    }
}
