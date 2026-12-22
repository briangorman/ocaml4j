package org.ocaml4j.core.prims;

import org.ocaml4j.core.Block;
import org.ocaml4j.core.MlError;
import org.ocaml4j.core.MlString;
import org.ocaml4j.core.Primitive;

/**
 * Lexer and parser engines for ocamllex and ocamlyacc output: ports of
 * runtime/lexing.c and runtime/parsing.c. Tables are strings of little-endian
 * 16-bit entries; the lexbuf and parser env are records (Lexing.lexbuf,
 * Parsing.parser_env).
 */
public final class LexingPrims {
    private LexingPrims() {}

    // Lexing.lexbuf fields
    private static final int LEX_BUFFER = 1, LEX_BUFFER_LEN = 2, LEX_START_POS = 4, LEX_CURR_POS = 5,
            LEX_LAST_POS = 6, LEX_LAST_ACTION = 7, LEX_EOF_REACHED = 8, LEX_MEM = 9;
    // Lexing.lex_tables fields
    private static final int LEX_BASE = 0, LEX_BACKTRK = 1, LEX_DEFAULT = 2, LEX_TRANS = 3, LEX_CHECK = 4,
            LEX_BASE_CODE = 5, LEX_BACKTRK_CODE = 6, LEX_DEFAULT_CODE = 7, LEX_TRANS_CODE = 8,
            LEX_CHECK_CODE = 9, LEX_CODE = 10;

    private static int sh(Object tbl, int n) {
        byte[] b = ((MlString) tbl).bytes;
        return (short) ((b[2 * n] & 0xFF) | (b[2 * n + 1] << 8));
    }

    private static int ush(Object tbl, int n) {
        byte[] b = ((MlString) tbl).bytes;
        return (b[2 * n] & 0xFF) | ((b[2 * n + 1] & 0xFF) << 8);
    }

    private static long lng(Object v) {
        return (Long) v;
    }

    @Primitive("caml_lex_engine")
    public static Object lexEngine(Object vtbl, Object startState, Object vlexbuf) {
        return engine((Block) vtbl, (int) lng(startState), (Block) vlexbuf, false);
    }

    @Primitive("caml_new_lex_engine")
    public static Object newLexEngine(Object vtbl, Object startState, Object vlexbuf) {
        return engine((Block) vtbl, (int) lng(startState), (Block) vlexbuf, true);
    }

    // The engines work on arrays of the tables' and the lexbuf's (or parser env's) fields and
    // write the lexbuf (env) back: blocks are not arrays (Block). They call no OCaml code.
    private static Object engine(Block tbl, int state, Block lb, boolean withMem) {
        Object[] f = lb.toArray();
        try {
            return engine(tbl.toArray(), state, f, lb, withMem);
        } finally {
            for (int i = 0; i < f.length; i++) lb.set(i, f[i]);
        }
    }

    private static Object engine(Object[] t, int state, Object[] f, Block lb, boolean withMem) {
        if (state >= 0) {
            f[LEX_LAST_POS] = f[LEX_START_POS] = f[LEX_CURR_POS];
            f[LEX_LAST_ACTION] = -1L;
        } else {
            state = -state - 1;
        }
        while (true) {
            int base = sh(t[LEX_BASE], state);
            if (base < 0) {
                if (withMem) runTag(t[LEX_CODE], ush(t[LEX_BASE_CODE], state), (Block) f[LEX_MEM]);
                return (long) (-base - 1);
            }
            int backtrk = sh(t[LEX_BACKTRK], state);
            if (backtrk >= 0) {
                if (withMem) runTag(t[LEX_CODE], ush(t[LEX_BACKTRK_CODE], state), (Block) f[LEX_MEM]);
                f[LEX_LAST_POS] = f[LEX_CURR_POS];
                f[LEX_LAST_ACTION] = (long) backtrk;
            }
            int c;
            long curr = lng(f[LEX_CURR_POS]);
            if (curr >= lng(f[LEX_BUFFER_LEN])) {
                if (lng(f[LEX_EOF_REACHED]) == 0) return (long) (-state - 1);
                c = 256;
            } else {
                c = ((MlString) f[LEX_BUFFER]).bytes[(int) curr] & 0xFF;
                f[LEX_CURR_POS] = curr + 1;
            }
            int pstate = state;
            if (sh(t[LEX_CHECK], base + c) == state) {
                state = sh(t[LEX_TRANS], base + c);
            } else {
                state = sh(t[LEX_DEFAULT], state);
            }
            if (state < 0) {
                f[LEX_CURR_POS] = f[LEX_LAST_POS];
                if (lng(f[LEX_LAST_ACTION]) == -1) throw MlError.failure("lexing: empty token");
                return f[LEX_LAST_ACTION];
            }
            if (withMem) {
                int baseCode = ush(t[LEX_BASE_CODE], pstate);
                int pcOff = sh(t[LEX_CHECK_CODE], baseCode + c) == pstate
                        ? ush(t[LEX_TRANS_CODE], baseCode + c)
                        : ush(t[LEX_DEFAULT_CODE], pstate);
                if (pcOff > 0) runMem(t[LEX_CODE], pcOff, (Block) f[LEX_MEM], f[LEX_CURR_POS]);
            }
            if (c == 256) f[LEX_EOF_REACHED] = 0L;
        }
    }

    private static void runMem(Object code, int pc, Block mem, Object currPos) {
        byte[] b = ((MlString) code).bytes;
        while (true) {
            int dst = b[pc++] & 0xFF;
            if (dst == 0xFF) return;
            int src = b[pc++] & 0xFF;
            mem.set(dst, src == 0xFF ? currPos : mem.get(src));
        }
    }

    private static void runTag(Object code, int pc, Block mem) {
        byte[] b = ((MlString) code).bytes;
        while (true) {
            int dst = b[pc++] & 0xFF;
            if (dst == 0xFF) return;
            int src = b[pc++] & 0xFF;
            mem.set(dst, src == 0xFF ? (Object) (-1L) : mem.get(src));
        }
    }

    // ------------------------------------------------------------------ parser (parsing.c)

    // Parsing.parse_tables fields
    private static final int TRANSL_CONST = 1, TRANSL_BLOCK = 2, LHS = 3, LEN = 4, DEFRED = 5, DGOTO = 6,
            SINDEX = 7, RINDEX = 8, GINDEX = 9, TABLESIZE = 10, TABLE = 11, CHECK = 12, NAMES_CONST = 14,
            NAMES_BLOCK = 15;
    // Parsing.parser_env fields
    private static final int S_STACK = 0, V_STACK = 1, SYMB_START_STACK = 2, SYMB_END_STACK = 3, STACKSIZE = 4,
            STACKBASE = 5, CURR_CHAR = 6, LVAL = 7, SYMB_START = 8, SYMB_END = 9, ASP = 10, RULE_LEN = 11,
            RULE_NUMBER = 12, SP = 13, STATE = 14, ERRFLAG = 15;

    private static final int ERRCODE = 256;
    // commands from OCaml
    private static final int START = 0, TOKEN_READ = 1, STACKS_GROWN_1 = 2, STACKS_GROWN_2 = 3,
            SEMANTIC_ACTION_COMPUTED = 4, ERROR_DETECTED = 5;
    // results to OCaml
    private static final long READ_TOKEN = 0, RAISE_PARSE_ERROR = 1, GROW_STACKS_1 = 2, GROW_STACKS_2 = 3,
            COMPUTE_SEMANTIC_ACTION = 4, CALL_ERROR_FUNCTION = 5;

    // goto targets
    private static final int L_LOOP = 0, L_TESTSHIFT = 1, L_RECOVER = 2, L_SHIFT = 3, L_SHIFT_RECOVER = 4,
            L_PUSH = 5, L_REDUCE = 6, L_SEMANTIC_ACTION = 7;

    private static volatile boolean parserTrace;

    private static void trace(String fmt, Object... args) {
        if (parserTrace || OCamlRunParamTrace.ENABLED) {
            System.err.print(String.format(fmt, args));
            System.err.flush();
        }
    }

    /** 'p' in OCAMLRUNPARAM turns on parser tracing. */
    private static final class OCamlRunParamTrace {
        static final boolean ENABLED;
        static {
            String p = System.getenv("OCAMLRUNPARAM");
            if (p == null) p = System.getenv("CAMLRUNPARAM");
            boolean on = false;
            if (p != null) {
                for (String opt : p.split(",")) {
                    if (opt.equals("p") || opt.equals("p=1")) on = true;
                }
            }
            ENABLED = on;
        }
    }

    private static String tokenName(Object names, int number) {
        byte[] b = ((MlString) names).bytes;
        int i = 0;
        for (; number > 0; number--) {
            if (i >= b.length || b[i] == 0) return "<unknown token>";
            while (b[i] != 0) i++;
            i++;
        }
        int j = i;
        while (j < b.length && b[j] != 0) j++;
        return new String(b, i, j - i, java.nio.charset.StandardCharsets.ISO_8859_1);
    }

    @Primitive("caml_parse_engine")
    public static Object parseEngine(Object vtables, Object venv, Object vcmd, Object arg) {
        Block envBlock = (Block) venv;
        Object[] env = envBlock.toArray();
        try {
            return parseEngine(((Block) vtables).toArray(), env, vcmd, arg);
        } finally {
            for (int i = 0; i < env.length; i++) envBlock.set(i, env[i]);
        }
    }

    private static Object parseEngine(Object[] t, Object[] env, Object vcmd, Object arg) {
        int state = 0;
        int sp = 0;
        int errflag = 0;
        int n = 0, n2 = 0;
        int label;
        switch ((int) lng(vcmd)) {
            case START -> {
                state = 0;
                sp = (int) lng(env[SP]);
                errflag = 0;
                label = L_LOOP;
            }
            case TOKEN_READ -> {
                sp = (int) lng(env[SP]);
                state = (int) lng(env[STATE]);
                errflag = (int) lng(env[ERRFLAG]);
                if (arg instanceof Block b) {
                    env[CURR_CHAR] = ((Block) t[TRANSL_BLOCK]).get(b.tag);
                    env[LVAL] = b.get(0);
                } else {
                    env[CURR_CHAR] = ((Block) t[TRANSL_CONST]).get((int) lng(arg));
                    env[LVAL] = 0L;
                }
                if (parserTrace || OCamlRunParamTrace.ENABLED) {
                    if (arg instanceof Block b) {
                        trace("State %d: read token %s(_)%n", state, tokenName(t[NAMES_BLOCK], b.tag));
                    } else {
                        trace("State %d: read token %s%n", state, tokenName(t[NAMES_CONST], (int) lng(arg)));
                    }
                }
                label = L_TESTSHIFT;
            }
            case ERROR_DETECTED -> {
                sp = (int) lng(env[SP]);
                state = (int) lng(env[STATE]);
                errflag = (int) lng(env[ERRFLAG]);
                label = L_RECOVER;
            }
            case STACKS_GROWN_1 -> {
                sp = (int) lng(env[SP]);
                state = (int) lng(env[STATE]);
                errflag = (int) lng(env[ERRFLAG]);
                label = L_PUSH;
            }
            case STACKS_GROWN_2 -> {
                sp = (int) lng(env[SP]);
                state = (int) lng(env[STATE]);
                errflag = (int) lng(env[ERRFLAG]);
                label = L_SEMANTIC_ACTION;
            }
            case SEMANTIC_ACTION_COMPUTED -> {
                sp = (int) lng(env[SP]);
                state = (int) lng(env[STATE]);
                errflag = (int) lng(env[ERRFLAG]);
                ((Block) env[S_STACK]).set(sp, (long) state);
                ((Block) env[V_STACK]).set(sp, arg);
                int asp = (int) lng(env[ASP]);
                Block endStack = (Block) env[SYMB_END_STACK];
                endStack.set(sp, endStack.get(asp));
                if (sp > asp) {
                    ((Block) env[SYMB_START_STACK]).set(sp, endStack.get(asp));
                }
                label = L_LOOP;
            }
            default -> {
                return RAISE_PARSE_ERROR;
            }
        }
        int tablesize = (int) lng(t[TABLESIZE]);
        while (true) {
            switch (label) {
                case L_LOOP -> {
                    n = sh(t[DEFRED], state);
                    if (n != 0) {
                        label = L_REDUCE;
                    } else if (lng(env[CURR_CHAR]) >= 0) {
                        label = L_TESTSHIFT;
                    } else {
                        save(env, sp, state, errflag);
                        return READ_TOKEN;
                    }
                }
                case L_TESTSHIFT -> {
                    int cc = (int) lng(env[CURR_CHAR]);
                    int n1 = sh(t[SINDEX], state);
                    n2 = n1 + cc;
                    if (n1 != 0 && n2 >= 0 && n2 <= tablesize && sh(t[CHECK], n2) == cc) {
                        label = L_SHIFT;
                        continue;
                    }
                    n1 = sh(t[RINDEX], state);
                    n2 = n1 + cc;
                    if (n1 != 0 && n2 >= 0 && n2 <= tablesize && sh(t[CHECK], n2) == cc) {
                        n = sh(t[TABLE], n2);
                        label = L_REDUCE;
                        continue;
                    }
                    if (errflag > 0) {
                        label = L_RECOVER;
                        continue;
                    }
                    save(env, sp, state, errflag);
                    return CALL_ERROR_FUNCTION;
                }
                case L_RECOVER -> {
                    if (errflag < 3) {
                        errflag = 3;
                        while (true) {
                            int state1 = (int) lng(((Block) env[S_STACK]).get(sp));
                            int n1 = sh(t[SINDEX], state1);
                            n2 = n1 + ERRCODE;
                            if (n1 != 0 && n2 >= 0 && n2 <= tablesize && sh(t[CHECK], n2) == ERRCODE) {
                                trace("Recovering in state %d%n", state1);
                                break;
                            }
                            trace("Discarding state %d%n", state1);
                            if (sp <= lng(env[STACKBASE])) {
                                trace("No more states to discard%n");
                                return RAISE_PARSE_ERROR;
                            }
                            sp--;
                        }
                        label = L_SHIFT_RECOVER;
                    } else {
                        if (lng(env[CURR_CHAR]) == 0) return RAISE_PARSE_ERROR;
                        trace("Discarding last token read%n");
                        env[CURR_CHAR] = -1L;
                        label = L_LOOP;
                    }
                }
                case L_SHIFT -> {
                    env[CURR_CHAR] = -1L;
                    if (errflag > 0) errflag--;
                    label = L_SHIFT_RECOVER;
                }
                case L_SHIFT_RECOVER -> {
                    trace("State %d: shift to state %d%n", state, sh(t[TABLE], n2));
                    state = sh(t[TABLE], n2);
                    sp++;
                    if (sp < lng(env[STACKSIZE])) {
                        label = L_PUSH;
                    } else {
                        save(env, sp, state, errflag);
                        return GROW_STACKS_1;
                    }
                }
                case L_PUSH -> {
                    ((Block) env[S_STACK]).set(sp, (long) state);
                    ((Block) env[V_STACK]).set(sp, env[LVAL]);
                    ((Block) env[SYMB_START_STACK]).set(sp, env[SYMB_START]);
                    ((Block) env[SYMB_END_STACK]).set(sp, env[SYMB_END]);
                    label = L_LOOP;
                }
                case L_REDUCE -> {
                    trace("State %d: reduce by rule %d%n", state, n);
                    int m = sh(t[LEN], n);
                    env[ASP] = (long) sp;
                    env[RULE_NUMBER] = (long) n;
                    env[RULE_LEN] = (long) m;
                    sp = sp - m + 1;
                    m = sh(t[LHS], n);
                    int state1 = (int) lng(((Block) env[S_STACK]).get(sp - 1));
                    int n1 = sh(t[GINDEX], m);
                    n2 = n1 + state1;
                    if (n1 != 0 && n2 >= 0 && n2 <= tablesize && sh(t[CHECK], n2) == state1) {
                        state = sh(t[TABLE], n2);
                    } else {
                        state = sh(t[DGOTO], m);
                    }
                    if (sp < lng(env[STACKSIZE])) {
                        label = L_SEMANTIC_ACTION;
                    } else {
                        save(env, sp, state, errflag);
                        return GROW_STACKS_2;
                    }
                }
                case L_SEMANTIC_ACTION -> {
                    save(env, sp, state, errflag);
                    return COMPUTE_SEMANTIC_ACTION;
                }
                default -> throw new IllegalStateException();
            }
        }
    }

    private static void save(Object[] env, int sp, int state, int errflag) {
        env[SP] = (long) sp;
        env[STATE] = (long) state;
        env[ERRFLAG] = (long) errflag;
    }

    @Primitive("caml_set_parser_trace")
    public static Object setParserTrace(Object flag) {
        boolean old = parserTrace || OCamlRunParamTrace.ENABLED;
        parserTrace = lng(flag) != 0;
        return old ? 1L : 0L;
    }
}
