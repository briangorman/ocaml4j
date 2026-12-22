package org.ocaml4j.core;

import static org.ocaml4j.core.Opcodes.*;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Facts about bytecode instructions shared by the interpreter and the tools. */
public final class Instructions {
    private Instructions() {}

    /** Number of operand words following the opcode at pc. */
    public static int operandCount(int[] code, int pc) {
        int op = code[pc];
        return switch (op) {
            case ACC, PUSHACC, POP, ASSIGN, ENVACC, PUSHENVACC, PUSH_RETADDR, APPLY,
                 APPTERM1, APPTERM2, APPTERM3, RETURN, GRAB, OFFSETCLOSURE, PUSHOFFSETCLOSURE,
                 GETGLOBAL, PUSHGETGLOBAL, SETGLOBAL, ATOM, PUSHATOM, MAKEBLOCK1, MAKEBLOCK2, MAKEBLOCK3,
                 MAKEFLOATBLOCK, GETFIELD, GETFLOATFIELD, SETFIELD, SETFLOATFIELD, BRANCH, BRANCHIF,
                 BRANCHIFNOT, PUSHTRAP, C_CALL1, C_CALL2, C_CALL3, C_CALL4, C_CALL5, CONSTINT,
                 PUSHCONSTINT, OFFSETINT, OFFSETREF, RESUMETERM, REPERFORMTERM -> 1;
            case APPTERM, CLOSURE, GETGLOBALFIELD, PUSHGETGLOBALFIELD, MAKEBLOCK, C_CALLN,
                 BEQ, BNEQ, BLTINT, BLEINT, BGTINT, BGEINT, BULTINT, BUGEINT, GETPUBMET -> 2;
            case CLOSUREREC -> 2 + code[pc + 1];
            case SWITCH -> {
                int sizes = code[pc + 1];
                yield 1 + (sizes & 0xFFFF) + (sizes >>> 16);
            }
            default -> 0;
        };
    }

    /**
     * The primitives a program calls, with the arity of their call sites (from C_CALL1..5 and
     * C_CALLN), in order of first use.
     */
    public static Map<String, Integer> primitiveCalls(int[] code, List<String> primitives) {
        Map<String, Integer> out = new LinkedHashMap<>();
        for (int pc = 0; pc < code.length; pc += 1 + operandCount(code, pc)) {
            int op = code[pc];
            int arity;
            int index;
            if (op >= C_CALL1 && op <= C_CALL5) {
                arity = op - C_CALL1 + 1;
                index = code[pc + 1];
            } else if (op == C_CALLN) {
                arity = code[pc + 1];
                index = code[pc + 2];
            } else {
                continue;
            }
            if (index >= 0 && index < primitives.size()) out.putIfAbsent(primitives.get(index), arity);
        }
        return out;
    }
}
