package org.ocaml4j.runtime;

import static org.ocaml4j.core.Opcodes.*;

import java.util.Arrays;

import org.ocaml4j.core.OCamlFatalError;

/**
 * Static analysis of one OCaml function body, run once when its root node is
 * created. For every reachable instruction it computes:
 * <ul>
 *   <li>the operand-stack depth before the instruction (relative to the start
 *       of the function's frame, which holds its {@code arity} arguments);</li>
 *   <li>the innermost exception handler active at it, and the stack depth to
 *       restore when that handler runs;</li>
 *   <li>an index into the root's child nodes for call and primitive sites.</li>
 * </ul>
 * These are compilation constants for the partially evaluated dispatch loop.
 */
final class FunctionAnalysis {
    /** Smallest reachable pc; per-pc arrays are indexed by {@code pc - base}. */
    final int base;
    final int[] depth;
    final int[] handlerPc;
    final int[] handlerDepth;
    final int[] siteIndex;
    final int[] siteKinds;
    final int maxDepth;

    static final int SITE_APPLY = 1;
    static final int SITE_PRIM = 2;
    static final int SITE_METHOD = 3;
    static final int SITE_TAIL = 4;

    /** An immutable list of active exception handlers. */
    private record Traps(int handler, int depthBefore, Traps outer) {}

    private record State(int depth, Traps traps) {}

    private FunctionAnalysis(int base, int[] depth, int[] handlerPc, int[] handlerDepth, int[] siteIndex,
                             int[] siteKinds, int maxDepth) {
        this.base = base;
        this.depth = depth;
        this.handlerPc = handlerPc;
        this.handlerDepth = handlerDepth;
        this.siteIndex = siteIndex;
        this.siteKinds = siteKinds;
        this.maxDepth = maxDepth;
    }

    /**
     * The states of the instructions seen so far, in a window of the code that grows as needed (a
     * function is a small part of a program's code: an array for all of it, per function, made
     * creating root nodes a large part of a big program's start-up).
     */
    private static final class States {
        private State[] at = new State[256];
        private int lo;

        States(int pc) {
            lo = Math.max(0, pc - 16);
        }

        State get(int pc) {
            int i = pc - lo;
            return i >= 0 && i < at.length ? at[i] : null;
        }

        void put(int pc, State st) {
            if (pc < lo || pc >= lo + at.length) {
                int newLo = Math.max(0, Math.min(lo, pc - at.length / 2));
                int newEnd = Math.max(lo + at.length, pc + 1);
                State[] grown = new State[Math.max(2 * at.length, newEnd - newLo)];
                System.arraycopy(at, 0, grown, lo - newLo, at.length);
                at = grown;
                lo = newLo;
            }
            at[pc - lo] = st;
        }
    }

    /** A stack of pcs to visit. */
    private static final class Work {
        private int[] pcs = new int[64];
        private int size;

        void push(int pc) {
            if (size == pcs.length) pcs = Arrays.copyOf(pcs, size * 2);
            pcs[size++] = pc;
        }

        int pop() {
            return pcs[--size];
        }

        boolean isEmpty() {
            return size == 0;
        }
    }

    static FunctionAnalysis analyze(int[] code, int bodyPc, int initialDepth) {
        States states = new States(bodyPc);
        Work work = new Work();
        states.put(bodyPc, new State(initialDepth, null));
        work.push(bodyPc);
        int min = bodyPc;
        int max = bodyPc;
        int maxDepth = initialDepth;
        while (!work.isEmpty()) {
            int pc = work.pop();
            State st = states.get(pc);
            min = Math.min(min, pc);
            max = Math.max(max, pc);
            int d = st.depth;
            Traps traps = st.traps;
            int op = code[pc];
            int next = pc + 1 + operandCount(code, pc);
            int after; // depth after the instruction, for fall-through
            switch (op) {
                case ACC0, ACC1, ACC2, ACC3, ACC4, ACC5, ACC6, ACC7, ACC, ASSIGN,
                     ENVACC1, ENVACC2, ENVACC3, ENVACC4, ENVACC,
                     OFFSETCLOSUREM3, OFFSETCLOSURE0, OFFSETCLOSURE3, OFFSETCLOSURE,
                     GETGLOBAL, GETGLOBALFIELD, SETGLOBAL, ATOM0, ATOM,
                     MAKEBLOCK1, GETFIELD0, GETFIELD1, GETFIELD2, GETFIELD3, GETFIELD, GETFLOATFIELD,
                     VECTLENGTH, BOOLNOT, CHECK_SIGNALS, C_CALL1,
                     CONST0, CONST1, CONST2, CONST3, CONSTINT, NEGINT, OFFSETINT, OFFSETREF, ISINT,
                     GETMETHOD, GETDYNMET, EVENT, BREAK, PERFORM -> after = d;
                case PUSH, PUSHACC0, PUSHACC1, PUSHACC2, PUSHACC3, PUSHACC4, PUSHACC5, PUSHACC6, PUSHACC7,
                     PUSHACC, PUSHENVACC1, PUSHENVACC2, PUSHENVACC3, PUSHENVACC4, PUSHENVACC,
                     PUSHOFFSETCLOSUREM3, PUSHOFFSETCLOSURE0, PUSHOFFSETCLOSURE3, PUSHOFFSETCLOSURE,
                     PUSHGETGLOBAL, PUSHGETGLOBALFIELD, PUSHATOM0, PUSHATOM,
                     PUSHCONST0, PUSHCONST1, PUSHCONST2, PUSHCONST3, PUSHCONSTINT, GETPUBMET -> after = d + 1;
                case POP -> after = d - code[pc + 1];
                case PUSH_RETADDR -> after = d + 3;
                case APPLY -> after = d - code[pc + 1] - 3;
                case APPLY1 -> after = d - 1;
                case APPLY2 -> after = d - 2;
                case APPLY3, RESUME -> after = d - 3;
                case CLOSURE -> {
                    int nvars = code[pc + 1];
                    after = d + (nvars > 0 ? 1 : 0) - nvars;
                }
                case CLOSUREREC -> {
                    int nfuncs = code[pc + 1];
                    int nvars = code[pc + 2];
                    after = d + (nvars > 0 ? 1 : 0) - nvars + nfuncs;
                }
                case MAKEBLOCK -> after = d - (code[pc + 1] - 1);
                case MAKEBLOCK2 -> after = d - 1;
                case MAKEBLOCK3 -> after = d - 2;
                case MAKEFLOATBLOCK -> after = d - (code[pc + 1] - 1);
                case SETFIELD0, SETFIELD1, SETFIELD2, SETFIELD3, SETFIELD, SETFLOATFIELD,
                     GETVECTITEM, GETBYTESCHAR, GETSTRINGCHAR, C_CALL2,
                     ADDINT, SUBINT, MULINT, DIVINT, MODINT, ANDINT, ORINT, XORINT, LSLINT, LSRINT, ASRINT,
                     EQ, NEQ, LTINT, LEINT, GTINT, GEINT, ULTINT, UGEINT -> after = d - 1;
                case SETVECTITEM, SETBYTESCHAR, C_CALL3 -> after = d - 2;
                case C_CALL4 -> after = d - 3;
                case C_CALL5 -> after = d - 4;
                case C_CALLN -> after = d + 1 - code[pc + 1];
                case POPTRAP -> {
                    after = d - 4;
                    traps = traps == null ? null : traps.outer;
                }
                case PUSHTRAP -> {
                    int handler = pc + 1 + code[pc + 1];
                    // The handler runs with the trap frame popped and the outer handlers active.
                    flow(states, work, handler, new State(d, traps));
                    traps = new Traps(handler, d, traps);
                    after = d + 4;
                }
                case BRANCH -> {
                    flow(states, work, pc + 1 + code[pc + 1], new State(d, traps));
                    continue;
                }
                case BRANCHIF, BRANCHIFNOT -> {
                    flow(states, work, pc + 1 + code[pc + 1], new State(d, traps));
                    after = d;
                }
                case BEQ, BNEQ, BLTINT, BLEINT, BGTINT, BGEINT, BULTINT, BUGEINT -> {
                    flow(states, work, pc + 2 + code[pc + 2], new State(d, traps));
                    after = d;
                }
                case SWITCH -> {
                    int sizes = code[pc + 1];
                    int n = (sizes & 0xFFFF) + (sizes >>> 16);
                    int table = pc + 2;
                    for (int k = 0; k < n; k++) {
                        flow(states, work, table + code[table + k], new State(d, traps));
                    }
                    continue;
                }
                case APPTERM, APPTERM1, APPTERM2, APPTERM3, RETURN, RAISE, RERAISE, RAISE_NOTRACE, STOP,
                     RESUMETERM, REPERFORMTERM, RESTART, GRAB -> {
                    continue; // no fall-through
                }
                default -> throw new OCamlFatalError("bad opcode " + op + " at pc " + pc);
            }
            maxDepth = Math.max(maxDepth, Math.max(d, after));
            if (op == PUSHTRAP) maxDepth = Math.max(maxDepth, d + 4);
            // CLOSURE and CLOSUREREC with free variables push the accumulator before popping them.
            if ((op == CLOSURE && code[pc + 1] > 0) || (op == CLOSUREREC && code[pc + 2] > 0)) {
                maxDepth = Math.max(maxDepth, d + 1);
            }
            flow(states, work, next, new State(after, traps));
        }

        int size = max - min + 1;
        int[] depth = new int[size];
        int[] handlerPc = new int[size];
        int[] handlerDepth = new int[size];
        int[] siteIndex = new int[size];
        Arrays.fill(depth, -1);
        Arrays.fill(handlerPc, -1);
        Arrays.fill(siteIndex, -1);
        int sites = 0;
        int[] kinds = new int[16];
        for (int pc = min; pc <= max; pc++) {
            State st = states.get(pc);
            if (st == null) continue;
            int i = pc - min;
            depth[i] = st.depth;
            maxDepth = Math.max(maxDepth, st.depth);
            if (st.traps != null) {
                handlerPc[i] = st.traps.handler;
                handlerDepth[i] = st.traps.depthBefore;
            }
            int op = code[pc];
            int kind = switch (op) {
                case APPLY, APPLY1, APPLY2, APPLY3 -> SITE_APPLY;
                case C_CALL1, C_CALL2, C_CALL3, C_CALL4, C_CALL5, C_CALLN -> SITE_PRIM;
                case GETPUBMET, GETDYNMET -> SITE_METHOD;
                case APPTERM, APPTERM1, APPTERM2, APPTERM3 -> CallDepth.DIRECT_TAIL_CALLS > 0 ? SITE_TAIL : 0;
                default -> 0;
            };
            if (kind != 0) {
                if (sites == kinds.length) kinds = Arrays.copyOf(kinds, sites * 2);
                kinds[sites] = kind;
                siteIndex[i] = sites++;
            }
        }
        return new FunctionAnalysis(min, depth, handlerPc, handlerDepth, siteIndex,
                Arrays.copyOf(kinds, sites), maxDepth);
    }

    private static void flow(States states, Work work, int target, State st) {
        State old = states.get(target);
        if (old == null) {
            states.put(target, st);
            work.push(target);
        } else if (old.depth != st.depth) {
            throw new OCamlFatalError("inconsistent stack depth at pc " + target + ": " + old.depth + " vs " + st.depth);
        }
    }

    /** Number of operand words following the opcode at pc. */
    static int operandCount(int[] code, int pc) {
        return org.ocaml4j.core.Instructions.operandCount(code, pc);
    }
}
